package org.ecocean.api;

import java.io.IOException;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import javax.jdo.JDOObjectNotFoundException;
import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.MultiValue;
import org.ecocean.User;
import org.ecocean.Util;
import org.ecocean.auth.FreshObjects;
import org.ecocean.shepherd.core.Shepherd;
import org.joda.time.LocalDate;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A social unit has no independent visibility grant. Build both the roster and
 * photo pages from current memberships and the same encounter grants as a profile.
 * Indexed individual totals describe complete histories and cannot be used here.
 */
final class SocialUnitRoster {
    private SocialUnitRoster() {}

    static void serve(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        Subject subject = ThreadContext.getSubject();
        String username = request.getUserPrincipal() == null ? null : request.getUserPrincipal().getName();
        if (subject == null || !subject.isAuthenticated() || User.isUsernameAnonymous(username) ||
            !username.equals(subject.getPrincipal())) {
            response.setStatus(401);
            response.getWriter().write(failure(401).toString());
            return;
        }
        if (!"GET".equals(request.getMethod())) {
            response.setHeader("Allow", "GET");
            response.setStatus(405);
            return;
        }
        Shepherd db = new Shepherd(request);
        JSONObject result;
        try {
            db.setAction("api.SocialUnitRoster");
            db.beginDBTransaction();
            User viewer = FreshObjects.load(db.getPM(), User.class, "username == :u", username);
            result = read(request, db, viewer);
        } catch (RuntimeException e) {
            request.getServletContext().log("Could not load social unit", e);
            result = failure(500);
        } finally {
            db.rollbackAndClose();
        }
        response.setStatus(result.optInt("statusCode", 200));
        response.getWriter().write(result.toString());
    }

    private static JSONObject failure(int status) {
        return new JSONObject().put("success", false).put("statusCode", status);
    }

    static JSONObject read(HttpServletRequest request, Shepherd db, User viewer) {
        if (viewer == null) return failure(401);
        String name = request.getParameter("name");
        if (name == null || name.isBlank() || name.length() > 200 || name.indexOf('\0') >= 0)
            return failure(400);
        String[] ids = request.getParameterValues("member");
        if (ids != null && (ids.length == 0 || ids.length > 10)) return failure(400);
        boolean admin = request.isUserInRole("admin");
        Map<String, History> members = new LinkedHashMap<>();
        List<String> args = new ArrayList<>();
        args.add(name);
        String scope = "";
        if (ids != null) {
            for (String id : ids)
                if (id == null || id.isBlank() || id.indexOf('\0') >= 0) return failure(400);
            scope = " AND a.\"INDIVIDUALID\" IN (" + placeholders(ids.length) + ")";
            Collections.addAll(args, ids);
        }
        // Keep membership periods separate from encounters. A return to a unit
        // must not multiply the animal's encounter counts.
        boolean exists = select(db, "SELECT a.\"INDIVIDUALID\", m.\"ROLE\", m.\"STARTDATE\", m.\"ENDDATE\"" +
            " FROM \"SOCIALUNIT\" s LEFT JOIN \"SOCIALUNIT_MEMBERS\" sm ON sm.\"SOCIALUNITNAME_OID\" = s.\"SOCIALUNITNAME\"" +
            " LEFT JOIN \"MEMBERSHIP\" m ON m.\"ID\" = sm.\"ID_EID\"" +
            " LEFT JOIN \"MARKEDINDIVIDUAL\" a ON a.\"INDIVIDUALID\" = m.\"MI_INDIVIDUALID_OID\"" +
            " WHERE s.\"SOCIALUNITNAME\" = ?" + scope + " ORDER BY sm.\"IDX\"", args, row -> {
                if (row[0] == null) return;
                History h = members.computeIfAbsent((String)row[0], History::new);
                h.periods.put(new JSONObject().put("role", row[1]).put("startDate", date(row[2]))
                    .put("endDate", date(row[3])));
            });
        if (!exists) return failure(404);

        RecordGrants grants = new RecordGrants(request, db, viewer);
        Map<List<String>, Boolean> checks = new HashMap<>();
        batches(db, "SELECT DISTINCT m.\"INDIVIDUALID_OID\", e.\"CATALOGNUMBER\", e.\"SUBMITTERID\"," +
            " e.\"LOCATIONID\", e.\"YEAR\", e.\"MONTH\", e.\"DAY\"" +
            " FROM \"MARKEDINDIVIDUAL_ENCOUNTERS\" m JOIN \"ENCOUNTER\" e ON e.\"CATALOGNUMBER\" = m.\"CATALOGNUMBER_EID\"" +
            " WHERE m.\"INDIVIDUALID_OID\"", members.keySet(), row -> {
                String id = (String)row[1], owner = (String)row[2], location = (String)row[3];
                // Verify the owner and location once per distinct pair against the live join.
                if (!admin && !Boolean.TRUE.equals(checks.computeIfAbsent(Arrays.asList(owner, location),
                    key -> visible(db, grants, id, owner, location)))) return;
                History h = members.get(row[0]);
                h.add(id, location, integer(row[4]), integer(row[5]), integer(row[6]), ids != null);
            });
        if (!admin) members.values().removeIf(h -> h.count == 0);
        if (!admin && members.isEmpty()) return failure(404);

        JSONObject result = new JSONObject().put("name", name).put("success", true);
        if (ids != null) {
            // A member may have disappeared or become private since the roster was read.
            // Signal the client to refresh even when other members on this page remain visible.
            if (!members.keySet().containsAll(Arrays.asList(ids))) return failure(404);
            Map<String, Set<String>> eligible = new LinkedHashMap<>();
            members.forEach((id, h) -> eligible.put(id, h.encounterIds));
            return result.put("photos", SocialUnitPhotos.page(request, db, eligible));
        }
        String key = preferredKey(db, viewer, admin);
        boolean nicknames = CommonConfiguration.allowNicknames(db.getContext());
        JSONArray roster = new JSONArray();
        batches(db, "SELECT a.\"INDIVIDUALID\", a.\"SEX\", n.\"VALUES\" FROM \"MARKEDINDIVIDUAL\" a" +
            " LEFT JOIN \"MULTIVALUE\" n ON n.\"ID\" = a.\"NAMES_ID_OID\" WHERE a.\"INDIVIDUALID\"",
            members.keySet(), row -> {
                History h = members.get(row[0]);
                MultiValue names = new MultiValue();
                names.setValuesAsString((String)row[2]);
                String nickname = nicknames ? first(names, MarkedIndividual.NAMES_KEY_NICKNAME) : null;
                String label = first(names, key);
                if (label == null) label = first(names, MultiValue.DEFAULT_KEY_VALUE);
                if (label == null) label = nickname;
                if (label == null) label = first(names, MarkedIndividual.NAMES_KEY_ALTERNATEID);
                if (label == null) label = Util.isUUID(h.id) ? h.id.substring(0, 8) : h.id;
                roster.put(h.json().put("displayName", label).put("nickname", nickname).put("sex", row[1]));
            });
        return result.put("members", roster).put("nicknames", nicknames);
    }

    private static String first(MultiValue names, String key) {
        if (key == null) return null;
        List<String> values = names.getValuesByKey(key);
        return values == null ? null : values.stream().filter(Util::stringExists).findFirst().orElse(null);
    }

    private static String preferredKey(Shepherd db, User viewer, boolean admin) {
        if (!Util.stringExists(viewer.getProjectIdForPreferredContext())) return null;
        Query q = db.getPM().newQuery(org.ecocean.Project.class,
            admin ? "id == :id" : "id == :id && users.contains(u) && u.uuid == :viewer");
        try {
            q.setResult("distinct projectIdPrefix");
            q.setIgnoreCache(true);
            String id = viewer.getProjectIdForPreferredContext();
            Collection<?> keys = (Collection<?>)(admin ? q.execute(id) : q.execute(id, viewer.getId()));
            return keys.size() == 1 ? (String)keys.iterator().next() : null;
        } finally {
            q.closeAll();
        }
    }

    // A changed or removed row is inconclusive. Do not cache it as a denial for the pair.
    static Boolean visible(Shepherd db, RecordGrants grants, String id, String owner, String location) {
        try {
            Encounter enc = db.getEncounter(id);
            if (enc == null) return null;
            if (!Objects.equals(owner, enc.getSubmitterID()) || !Objects.equals(location, enc.getLocationID()))
                db.getPM().refresh(enc);
            if (!Objects.equals(owner, enc.getSubmitterID()) || !Objects.equals(location, enc.getLocationID()))
                return null;
            return grants.canView(enc);
        } catch (JDOObjectNotFoundException deleted) {
            return null;
        }
    }

    private static int integer(Object value) {
        return value == null ? 0 : ((Number)value).intValue();
    }

    private static String date(Object value) {
        return value == null ? null : new LocalDate(((Number)value).longValue()).toString();
    }

    private static final class History {
        final String id;
        final JSONArray periods = new JSONArray();
        final Set<String> locations = new HashSet<>();
        final Set<String> encounterIds = new HashSet<>();
        final TreeSet<Integer> years = new TreeSet<>();
        int count;
        String first;

        History(String id) {
            this.id = id;
        }

        void add(String enc, String location, int year, int month, int day, boolean photos) {
            count++;
            if (photos) {
                encounterIds.add(enc);
                return;
            }
            if (Util.stringExists(location)) locations.add(location);
            if (year < 1 || year > 9999) return;
            years.add(year);
            YearMonth ym = YearMonth.of(year, Math.max(1, Math.min(month, 12)));
            String seen = month < 1 || month > 12 ? ym.toString().substring(0, 4)
                : ym.isValidDay(day) ? ym.atDay(day).toString() : ym.toString();
            // A partial date sorts first within its period. Do not invent a month or day.
            if (first == null || seen.compareTo(first) < 0) first = seen;
        }

        JSONObject json() {
            return new JSONObject().put("id", id).put("periods", periods)
                .put("numberEncounters", count).put("numberLocations", locations.size())
                .put("firstSeen", first).put("years", new JSONArray(years));
        }
    }

    private static String placeholders(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }

    static void batches(Shepherd db, String sql, Collection<?> ids, Consumer<Object[]> visit) {
        List<?> all = new ArrayList<>(ids);
        for (int i = 0; i < all.size(); i += 250) {
            List<?> batch = all.subList(i, Math.min(all.size(), i + 250));
            select(db, sql + " IN (" + placeholders(batch.size()) + ")", batch, visit);
        }
    }

    private static boolean select(Shepherd db, String sql, List<?> args, Consumer<Object[]> visit) {
        Query query = db.getPM().newQuery("javax.jdo.query.SQL", sql);
        try {
            Collection<?> rows = (Collection<?>)query.executeWithArray(args.toArray());
            for (Object row : rows) visit.accept((Object[])row);
            return !rows.isEmpty();
        } finally {
            query.closeAll();
        }
    }
}
