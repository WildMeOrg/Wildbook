package org.ecocean.api;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.ecocean.Organization;
import org.ecocean.User;
import org.ecocean.Util;
import org.ecocean.auth.FreshObjects;
import org.ecocean.security.SameOriginCheck;
import org.ecocean.shepherd.core.AdvisoryLock;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Site administration of direct memberships. Service keys have separate routes and credentials. */
public final class OrganizationMemberships {
    private static final int MAX_BODY_BYTES = 8192;
    private static final List<String> MANAGER = List.of(Organization.ROLE_MANAGER);

    private OrganizationMemberships() {}

    // Presentation guard for both menus and the classic redirects. Each API call also
    // checks the current account and its role in the same database that it will use.
    public static boolean adminSession(HttpServletRequest request) {
        return sessionStatus(request) == 200;
    }

    private static int sessionStatus(HttpServletRequest request) {
        Subject subject = ThreadContext.getSubject();
        String username = request.getUserPrincipal() == null ? null : request.getUserPrincipal().getName();
        if (subject == null || !subject.isAuthenticated() || User.isUsernameAnonymous(username) ||
            !username.equals(subject.getPrincipal())) return 401;
        return request.getHeader("Authorization") == null && request.isUserInRole("admin") ? 200 : 403;
    }

    public static boolean canManage(HttpServletRequest request, Shepherd db, User actor) {
        return actor != null && !actor.isServiceAccount() && adminSession(request) &&
            request.getUserPrincipal().getName().equals(actor.getUsername()) &&
            db.doesUserHaveAnyRole(actor.getUsername(), List.of("admin"), db.getContext());
    }

    public static String editorUrl(HttpServletRequest request) {
        StringBuilder url = new StringBuilder(request.getContextPath() + "/react/admin/organizations?review=1");
        for (String key : List.of("organization", "username")) {
            String value = request.getParameter(key);
            if (value != null && value.length() <= 255)
                url.append("&").append(key).append("=").append(URLEncoder.encode(value.trim(), StandardCharsets.UTF_8));
        }
        if (Util.requestParameterSet(request.getParameter("remove"))) url.append("&remove=1");
        else if (Util.requestHasVal(request, "create")) url.append("&create=1");
        return url.toString();
    }

    static void serve(String method, HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        JSONObject body = null;
        int status = sessionStatus(request);
        if (status != 200) {
            write(response, failure(status, "denied"));
            return;
        }
        if ("POST".equals(method)) {
            if (!SameOriginCheck.allows(request) ||
                !"XMLHttpRequest".equals(request.getHeader("X-Requested-With"))) {
                write(response, failure(403, "denied"));
                return;
            }
            String type = request.getContentType();
            if (type == null || !"application/json".equalsIgnoreCase(type.split(";", 2)[0].trim())) {
                write(response, failure(415, "invalid"));
                return;
            }
            byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                write(response, failure(413, "invalid"));
                return;
            }
            try {
                body = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            } catch (JSONException invalid) {
                write(response, failure(400, "invalid"));
                return;
            }
        } else if (!"GET".equals(method)) {
            response.setHeader("Allow", "GET, POST");
            write(response, failure(405, "method"));
            return;
        }
        Shepherd db = new Shepherd(request);
        JSONObject result;
        try {
            db.setAction("api.OrganizationMemberships." + method);
            db.beginDBTransaction();
            result = execute(request, db, body);
        } catch (RuntimeException | SQLException e) {
            request.getServletContext().log("Organization membership request failed", e);
            result = failure(500, "failed");
        } finally {
            db.rollbackAndClose();
        }
        write(response, result);
    }

    private static void write(HttpServletResponse response, JSONObject result) throws IOException {
        response.setStatus(result.optInt("statusCode", 200));
        response.getWriter().write(result.toString());
    }

    private static JSONObject failure(int status, String error) {
        return new JSONObject().put("success", false).put("statusCode", status).put("error", error);
    }

    static JSONObject execute(HttpServletRequest request, Shepherd db, JSONObject edit) throws SQLException {
        if (!adminSession(request)) return failure(403, "denied");
        String principal = request.getUserPrincipal().getName();
        User admin = FreshObjects.load(db.getPM(), User.class, "username == :u", principal);
        if (!canManage(request, db, admin)) return failure(403, "denied");
        JSONObject result = new JSONObject().put("success", true).put("actorId", admin.getId())
            .put("context", db.getContext());
        if (edit != null) {
            if (!db.getContext().equals(edit.opt("context")) || !admin.getId().equals(edit.opt("actorId")))
                return failure(409, "sessionChanged");
            return change(db, principal, edit, result);
        }
        String term = request.getParameter("q");
        if (term != null) {
            if (text(term) == null) return failure(400, "invalid");
            term = term.strip().toLowerCase(Locale.ROOT);
            JSONArray users = users(db, term, true);
            boolean more = users.length() > 20;
            if (more) users.remove(20);
            return result.put("users", users).put("more", more);
        }
        String id = request.getParameter("id");
        if (id == null) return result.put("organizations", organizations(db));
        if (text(id) == null) return failure(400, "invalid");
        Organization org = FreshObjects.load(db.getPM(), Organization.class, "id == :id", id);
        if (org == null) return failure(404, "missing");
        return result.put("organization", organization(org.getId(), org.getName()))
            .put("members", users(db, id, false));
    }

    private static JSONObject organization(String id, String name) {
        return new JSONObject().put("id", id).put("name", name == null ? "" : name);
    }

    private static JSONArray organizations(Shepherd db) {
        Query q = db.getPM().newQuery(Organization.class);
        try {
            q.setResult("id, name");
            q.setOrdering("name ascending, id ascending");
            q.setIgnoreCache(true);
            JSONArray all = new JSONArray();
            for (Object[] row : (Collection<Object[]>)q.execute())
                all.put(organization((String)row[0], (String)row[1]));
            return all;
        } finally {
            q.closeAll();
        }
    }

    private static JSONArray users(Shepherd db, String value, boolean search) {
        JSONArray users = new JSONArray();
        Set<String> managers = new HashSet<>(db.getUsernamesWithAnyRole(MANAGER, db.getContext()));
        if (!search) {
            collectUsers(db, users, managers, "organizations.contains(org) && org.id == :v", value, false);
            return users;
        }
        String eligible = "serviceOrganizationId == null && username != null && " +
            "username.trim() != '' && username != 'N/A' && username != 'public' && ";
        // A short exact username must remain selectable even when hundreds of
        // names contain it. Reserve the first places before filling the page.
        collectUsers(db, users, managers, eligible + "username.toLowerCase() == :v", value, true);
        if (value.length() > 1 && users.length() < 21) {
            collectUsers(db, users, managers, eligible + "username.toLowerCase() != :v && " +
                "(username.toLowerCase().indexOf(:v) >= 0 || fullName.toLowerCase().indexOf(:v) >= 0)",
                value, true);
        }
        return users;
    }

    private static void collectUsers(Shepherd db, JSONArray users, Set<String> managers, String filter,
        String value, boolean search) {
        Query q = db.getPM().newQuery(User.class, filter);
        try {
            q.setResult("uuid, username, fullName, serviceOrganizationId");
            q.setOrdering("username ascending, uuid ascending");
            q.setIgnoreCache(true);
            if (search) q.setRange(0, 21 - users.length());
            for (Object[] row : (Collection<Object[]>)q.execute(value)) {
                String username = (String)row[1];
                if (search && User.isUsernameAnonymous(username)) continue;
                users.put(new JSONObject().put("id", row[0]).put("username", Objects.toString(username, ""))
                    .put("fullName", row[2]).put("orgAdmin", managers.contains(username))
                    .put("serviceAccount", row[3] != null));
            }
        } finally {
            q.closeAll();
        }
    }

    private static String text(Object s) {
        if (!(s instanceof String) || ((String)s).isBlank() || ((String)s).length() > 255 ||
            ((String)s).chars().anyMatch(Character::isISOControl)) return null;
        return (String)s;
    }

    private static JSONObject change(Shepherd db, String principal, JSONObject edit, JSONObject result)
        throws SQLException {
        String action = text(edit.opt("action"));
        boolean create = "create".equals(action);
        boolean remove = "remove".equals(action);
        if (!create && !remove && !"add".equals(action)) return failure(400, "invalid");
        String userId = text(edit.opt("userId"));
        String name = text(edit.opt("name"));
        String orgId = text(edit.opt("organizationId"));
        if (userId == null || (create ? name == null || edit.has("organizationId") : orgId == null))
            return failure(400, "invalid");

        // Serialize creates and edits from this editor across application servers.
        // Always reload both sides of the membership after taking the locks.
        AdvisoryLock.xact(db, AdvisoryLock.key(create ? "org:create" : "org:members:" + orgId));
        AdvisoryLock.xact(db, AdvisoryLock.key("org:user:" + userId));
        if (!db.doesUserHaveAnyRole(principal, List.of("admin"), db.getContext()))
            return failure(403, "denied");
        User user = FreshObjects.load(db.getPM(), User.class, "uuid == :id", userId);
        if (user == null) return failure(404, "missing");
        if (user.isServiceAccount() || (!remove && User.isUsernameAnonymous(user.getUsername())))
            return failure(400, "ineligible");
        boolean manager = db.doesUserHaveAnyRole(user.getUsername(), MANAGER, db.getContext());
        if (!Objects.equals(Objects.toString(user.getUsername(), ""), edit.opt("username")) ||
            !Objects.equals(manager, edit.opt("orgAdmin"))) return failure(409, "changed");

        Organization org;
        if (create) {
            name = normalizedName(name);
            JSONArray all = organizations(db);
            for (int i = 0; i < all.length(); i++) {
                JSONObject existing = all.getJSONObject(i);
                if (name.equalsIgnoreCase(normalizedName(existing.getString("name"))))
                    return failure(409, "duplicate").put("organization", existing);
            }
            org = new Organization(name);
            db.getPM().makePersistent(org);
        } else {
            org = FreshObjects.load(db.getPM(), Organization.class, "id == :id", orgId);
            if (org == null) return failure(404, "missing");
            if (!Objects.toString(org.getName(), "").equals(edit.opt("name")))
                return failure(409, "changed");
        }
        String id = org.getId();
        result.put("organization", organization(id, org.getName())).put("userId", userId);
        boolean present = !create && member(db, id, userId);
        if (present == !remove) return result.put("changed", false);
        if (!create && org.hasMember(user) != present) return failure(409, "changed");
        if (remove) org.removeMember(user);
        else org.addMember(user);
        db.getPM().flush();
        if (member(db, id, userId) == remove || !db.commitDBTransactionWithStatus())
            return failure(500, "failed");
        System.out.println("OrganizationMemberships: " + new JSONObject().put("action", action)
            .put("context", result.getString("context")).put("actorId", result.getString("actorId"))
            .put("organizationId", id).put("userId", userId));
        return result.put("changed", true);
    }

    private static String normalizedName(String name) {
        return java.text.Normalizer.normalize(name.strip(), java.text.Normalizer.Form.NFC);
    }

    private static boolean member(Shepherd db, String orgId, String userId) {
        Query q = db.getPM().newQuery(User.class, "uuid == :userId && organizations.contains(org) && org.id == :orgId");
        try {
            q.setResult("uuid");
            q.setIgnoreCache(true);
            return !((Collection<?>)q.execute(userId, orgId)).isEmpty();
        } finally {
            q.closeAll();
        }
    }
}
