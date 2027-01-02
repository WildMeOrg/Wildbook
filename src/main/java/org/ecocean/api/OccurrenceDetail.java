package org.ecocean.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import javax.jdo.JDOHelper;
import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;

import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.Observation;
import org.ecocean.Occurrence;
import org.ecocean.Survey;
import org.ecocean.Taxonomy;
import org.ecocean.User;
import org.ecocean.Util;
import org.ecocean.datacollection.Instant;
import org.ecocean.media.MediaAsset;
import org.ecocean.movement.SurveyTrack;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;

/** GET and PATCH /api/v3/occurrences/info/detail?number=... */
final class OccurrenceDetail extends RecordDetail {
    @Override JSONObject process(HttpServletRequest request, Shepherd db, User viewer,
        JSONObject edit) {
        // The React shell and v3 mapping do not inherit occurrence.jsp's Shiro rules.
        if (viewer == null) return status(401);
        if (!request.isUserInRole("researcher")) return status(403);
        String number = request.getParameter("number");
        if (!Util.stringExists(number)) return status(400);
        if (edit != null) lock(db,
            "SELECT \"OCCURRENCEID\" FROM \"OCCURRENCE\" WHERE \"OCCURRENCEID\" = ? FOR UPDATE",
            number.trim());
        Occurrence occ = db.getOccurrence(number.trim());
        if (occ == null) return status(404);
        if (edit != null) db.getPM().refresh(occ);
        String legacyRevision = verifyMembers(db, occ);
        if (legacyRevision == null) return status(409);
        RecordGrants grants = new RecordGrants(request, db, viewer);
        // A sighting owner or an accessible encounter grants access to the
        // overview. A blank owner on an import must not expose private members.
        boolean admin = request.isUserInRole("admin");
        String owner = occ.getSubmitterID();
        boolean ownerAccess = !User.isUsernameAnonymous(owner) && grants.canViewOwner(owner);
        boolean readable = admin || ownerAccess;
        List<Encounter> visible = new ArrayList<>();
        if (occ.getEncounters() != null) {
            for (Encounter enc : occ.getEncounters()) {
                if (enc == null) continue;
                if (!readable && grants.canView(enc)) readable = true;
                // The classic table applies the stricter per-encounter authorization check.
                if (grants.authorized(enc)) visible.add(enc);
            }
        }
        if (!readable) return denied(viewer, occ.getAllAssignedUsers(), db, grants);
        boolean partial = occ.getEncounters() != null && visible.size() < occ.getEncounters().size();
        // Imports can copy comments, coordinates and other fields from any member.
        // A grant on one encounter alone must not reveal or overwrite those values.
        boolean restricted = partial && !admin && !ownerAccess;
        boolean writeEnabled = catalogEditable(request, db, viewer);
        boolean canAnnotate = writeEnabled && !visible.isEmpty();
        boolean ownerEdit = ownerAccess && grants.canEdit(owner);
        boolean editable = writeEnabled && (admin || (!partial && ownerEdit) ||
            (!visible.isEmpty() && (!partial || ownerEdit)));
        if (edit != null) {
            if (!editable) return status(403);
            if (partial && ("date".equals(edit.optString("operation")) ||
                "survey".equals(edit.optString("operation")))) return status(403);
            if (edit.getLong("version") != occ.getVersion() ||
                !legacyRevision.equals(edit.optString("legacyRevision"))) return status(409);
            return update(occ, edit, viewer, request, db);
        }

        JSONObject result = status(200).put("id", occ.getId()).put("version", occ.getVersion())
            .put("editable", editable).put("partial", partial).put("detailsRestricted", restricted)
            .put("dateEditable", editable && !partial && soleMember(occ) != null);
        if (editable && !legacyRevision.isEmpty()) result.put("legacyRevision", legacyRevision);
        if (restricted) {
            result.put("behaviors", new JSONArray()).put("properties", new JSONArray())
                .put("visibilityEnabled", false);
        } else {
            addDetails(result, occ, visible, partial, editable, request, db);
        }
        return addEncounters(result, visible, partial, occ, request, db, viewer, canAnnotate);
    }

    private void addDetails(JSONObject result, Occurrence occ, List<Encounter> visible, boolean partial,
        boolean editable, HttpServletRequest request, Shepherd db) {
        result.put("groupBehavior", occ.getGroupBehavior()).put("groupComposition", occ.getGroupComposition())
            .put("individualCount", occ.getIndividualCount()).put("numAdults", occ.getNumAdults())
            .put("bestEstimate", occ.getBestGroupSizeEstimate())
            .put("minimumEstimate", occ.getMinGroupSizeEstimate())
            .put("maximumEstimate", occ.getMaxGroupSizeEstimate())
            .put("latitude", occ.getDecimalLatitude()).put("longitude", occ.getDecimalLongitude())
            .put("bearing", occ.getBearing()).put("distance", occ.getDistance())
            .put("comments", occ.getCommentsExport());
        // Legacy sightings can have their own timestamp with no dated encounter.
        // It may otherwise have been copied from a member this viewer cannot see.
        if (!partial && occ.getDateTimeLong() != null && visible.stream().noneMatch(e -> e.getYear() > 0))
            result.put("date", new org.joda.time.DateTime(occ.getDateTimeLong(), org.joda.time.DateTimeZone.UTC)
                .toString("yyyy-MM-dd HH:mm"));
        surveyLinks(result, occ, db);
        boolean visibilityEnabled = "true".equals(CommonConfiguration.getProperty("useVisibilityIndex", request));
        result.put("visibilityEnabled", visibilityEnabled);
        if (visibilityEnabled) result.put("visibilityIndex", occ.getVisibilityIndex());
        if (editable) {
            result.put("groupBehaviors", CommonConfiguration.getIndexedPropertyValues("groupBehavior", request));
            if (visibilityEnabled)
                result.put("visibilityOptions", CommonConfiguration.getIndexedPropertyValues("visibilityIndex", request));
        }
        JSONArray behaviors = new JSONArray();
        if (occ.getBehaviors() != null) {
            for (Instant behavior : occ.getBehaviors()) {
                if (behavior == null) continue;
                behaviors.put(new JSONObject().put("name", behavior.getName())
                    .put("date", behavior.getValue() == null ? null :
                    behavior.getValue().toString("yyyy-MM-dd HH:mm:ss")));
            }
        }
        result.put("behaviors", behaviors);
        JSONArray properties = OccurrenceFields.properties(occ, db, false);
        result.put("properties", properties);
        if (editable && properties.length() > 0)
            result.put("propertyRevision", OccurrenceFields.propertyRevision(properties));
    }

    // Other servers can change the join or reassign an encounter without invalidating
    // DataNucleus's shared cache. Check the sighting and its members in one scalar
    // query before deciding which records to request from OpenSearch or allow edits to.
    private static String verifyMembers(Shepherd db, Occurrence occ) {
        if (!JDOHelper.isPersistent(occ)) return "";
        Map<String, Object[]> members = new LinkedHashMap<>();
        Query query = db.getPM().newQuery("javax.jdo.query.SQL",
            "SELECT o.\"SUBMITTERID\", o.\"MODIFIED\", e.\"CATALOGNUMBER\", " +
            "e.\"SUBMITTERID\" AS enc_owner, e.\"MODIFIED\" AS enc_modified, e.\"LOCATIONID\", " +
            "e.\"OCCURRENCEID\", m.\"CATALOGNUMBER_EID\", CAST(o.xmin AS text) AS parent_revision, " +
            "CAST(e.xmin AS text) AS encounter_revision FROM \"OCCURRENCE\" o " +
            "LEFT JOIN \"OCCURRENCE_ENCOUNTERS\" m ON m.\"OCCURRENCEID_OID\" = o.\"OCCURRENCEID\" " +
            "LEFT JOIN \"ENCOUNTER\" e ON e.\"CATALOGNUMBER\" = m.\"CATALOGNUMBER_EID\" " +
            "WHERE o.\"OCCURRENCEID\" = ?");
        try {
            for (Object[] row : (List<Object[]>)query.execute(occ.getId())) {
                if (row[2] == null && row[7] != null) return null; // Dangling link.
                members.put((String)row[2], row);
            }
        } finally {
            query.closeAll();
        }
        if (members.isEmpty()) return null; // Sighting removed during this request.
        Object[] parent = members.values().iterator().next();
        members.remove(null); // An empty sighting still has an owner and revision.
        // PostgreSQL's row transaction ID supplements missing/day-only revisions.
        // It changes on same-day writes by other servers, even through classic pages.
        boolean coarse = DetailEncounters.coarseRevision((String)parent[1]);
        String revision = coarse ? (String)parent[8] : "";
        if (coarse || !matches(occ, parent, members.keySet())) {
            db.getPM().refresh(occ);
            if (!matches(occ, parent, members.keySet())) return null;
        }
        if (occ.getEncounters() == null) return revision;
        for (Encounter enc : occ.getEncounters()) {
            if (enc == null) return null;
            Object[] row = members.get(enc.getId());
            if (row == null) return null;
            boolean coarseMember = DetailEncounters.coarseRevision((String)row[4]);
            if (coarseMember && members.size() == 1) revision += "/" + row[9];
            if (coarseMember || !matches(enc, row)) {
                db.getPM().refresh(enc);
                if (!matches(enc, row)) return null;
            }
        }
        return revision;
    }

    private static boolean matches(Occurrence occ, Object[] parent, Set<String> members) {
        if (!Objects.equals(occ.getSubmitterID(), parent[0]) ||
            !Objects.equals(occ.getDWCDateLastModified(), parent[1])) return false;
        Set<String> ids = new LinkedHashSet<>();
        if (occ.getEncounters() != null)
            for (Encounter enc : occ.getEncounters()) if (enc != null) ids.add(enc.getId());
        return ids.equals(members);
    }

    private static boolean matches(Encounter enc, Object[] row) {
        return row != null && Objects.equals(enc.getSubmitterID(), row[3]) &&
            Objects.equals(enc.getDWCDateLastModified(), row[4]) &&
            Objects.equals(enc.getLocationID(), row[5]) &&
            Objects.equals(enc.getOccurrenceID(), row[6]);
    }

    private JSONObject addEncounters(JSONObject result, List<Encounter> visible, boolean partial,
        Occurrence occ, HttpServletRequest request, Shepherd db, User viewer, boolean canAnnotate) {
        visible.sort(Comparator.comparing((Encounter enc) -> enc.getYear() > 0 ? enc.getDate() : "")
            .reversed().thenComparing(Encounter::getId));
        Map<String, JSONObject> docs = DetailEncounters.indexed(visible, DetailEncounters.ROW_FIELDS +
            ",locationGeoPoint,verbatimEventDate,occurrenceRemarks,importTaskId," + OccurrenceMedia.INDEX_FIELDS);
        Map<String, Boolean> species = new LinkedHashMap<>();
        Set<String> submitters = new LinkedHashSet<>();
        Set<String> contributors = new LinkedHashSet<>();
        if (!partial) {
            addNames(submitters, occ.getSubmitters());
            addNames(contributors, occ.getInformOthers());
        }
        String project = nameKey(viewer, db);
        JSONArray rows = new JSONArray();
        for (Encounter enc : visible) {
            JSONObject doc = docs.get(enc.getId());
            JSONObject row = DetailEncounters.row(enc, doc, false)
                .put("verbatimEventDate", doc != null && doc.has("verbatimEventDate") ?
                    doc.optString("verbatimEventDate", null) : enc.getVerbatimEventDate())
                .put("remarks", doc != null && doc.has("occurrenceRemarks") ?
                    doc.optString("occurrenceRemarks", null) : enc.getOccurrenceRemarks())
                .put("point", DetailEncounters.position(enc, doc));
            if (result.getBoolean("dateEditable")) row.put("version", enc.getVersion());
            if (enc.getIndividual() != null)
                row.put("individualName", enc.getIndividual().getDisplayName(project));
            if (Util.stringExists(row.optString("taxonomy"))) species.put(row.getString("taxonomy"), false);
            if (partial) {
                addNames(submitters, enc.getSubmitters());
                addNames(contributors, enc.getInformOthers());
            }
            rows.put(row);
        }
        if (occ.getTaxonomies() != null) {
            for (Taxonomy tx : occ.getTaxonomies()) {
                if (tx != null && (!partial || species.containsKey(tx.getScientificName())))
                    species.put(tx.getScientificName(), tx.getNonSpecific());
            }
        }
        JSONArray taxonomies = new JSONArray();
        species.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(entry ->
            taxonomies.put(new JSONObject().put("name", entry.getKey()).put("nonSpecific", entry.getValue())));
        return result.put("species", taxonomies).put("submitters", submitters).put("contributors", contributors)
            .put("encounters", rows)
            .put("photos", OccurrenceMedia.gallery(visible, docs, db, request, canAnnotate));
    }

    private static void addNames(Set<String> names, List<User> users) {
        if (users == null) return;
        for (User user : users) {
            if (user != null && Util.stringExists(user.getDisplayName())) names.add(user.getDisplayName());
        }
    }

    private static Encounter soleMember(Occurrence occ) {
        if (occ.getEncounters() == null || occ.getEncounters().size() != 1) return null;
        Encounter enc = occ.getEncounters().get(0);
        // Imports can leave a stale or one-way join. Keep the member visible,
        // but require a matching reverse link before changing its stored date.
        return enc != null && occ.getId().equals(enc.getOccurrenceID()) ? enc : null;
    }

    private JSONObject update(Occurrence occ, JSONObject edit, User viewer,
        HttpServletRequest request, Shepherd db) {
        long version = occ.getVersion();
        String message;
        String operation = required(edit, "operation");
        if ("observations".equals(operation) || "property".equals(operation)) {
            JSONArray rows = OccurrenceFields.properties(occ, db, true);
            if (!OccurrenceFields.propertyRevision(rows).equals(edit.optString("propertyRevision")))
                return status(409);
            if (JDOHelper.isPersistent(occ) && !occ.getObservationArrayList().isEmpty())
                db.getPM().refreshAll(occ.getObservationArrayList());
        }
        switch (operation) {
            case "date":
                Encounter enc = soleMember(occ);
                if (enc == null || !enc.getId().equals(required(edit, "encounterId"))) return status(409);
                lock(db, "SELECT \"CATALOGNUMBER\" FROM \"ENCOUNTER\" WHERE \"CATALOGNUMBER\" = ? FOR UPDATE",
                    enc.getId());
                db.getPM().refresh(enc);
                if (!edit.optString("legacyRevision").equals(verifyMembers(db, occ)) ||
                    occ.getVersion() != version || soleMember(occ) != enc ||
                    edit.getLong("encounterVersion") != enc.getVersion()) return status(409);
                if (!new RecordGrants(request, db, viewer).authorized(enc)) return status(403);
                OccurrenceFields.date(occ, enc, edit, viewer);
                // Keep private encounter values in that encounter's own history.
                message = "Updated the sighting date fields.";
                break;
            case "observations":
                JSONObject outcome = OccurrenceFields.observations(occ, edit, viewer);
                if (!outcome.optBoolean("success")) return outcome;
                message = null; // The batch appends its own history.
                break;
            case "group":
                message = updateGroup(occ, edit, request);
                break;
            case "position":
                message = updatePosition(occ, edit);
                break;
            case "survey":
                // A survey change also updates media on every encounter.
                message = updateSurvey(occ, edit, db);
                break;
            case "property":
                String name = required(edit, "name");
                String value = text(edit, "value");
                Observation existing = null;
                for (Observation item : occ.getObservationArrayList()) {
                    if (item == null || !OccurrenceFields.normalized(name)
                        .equals(OccurrenceFields.normalized(item.getName()))) continue;
                    if (existing != null) return status(409).put("error", "duplicate");
                    existing = item;
                }
                if (edit.optBoolean("create") && existing != null)
                    return status(409).put("error", "duplicate");
                message = change("Observation " + name, existing == null ? null : existing.getValue(), value);
                if (value == null) occ.getObservationArrayList().remove(existing);
                else if (existing != null) {
                    existing.setValue(value);
                    existing.setDateLastModifiedMilli();
                }
                else occ.addObservation(new Observation(name, value, occ, occ.getId()));
                break;
            default:
                return status(400);
        }
        if (message != null) occ.addComments(history(viewer, message));
        occ.setDWCDateLastModified(new org.joda.time.DateTime(Math.max(System.currentTimeMillis(), version + 1))
            .toString("yyyy-MM-dd HH:mm:ss.SSS"));
        return status(200);
    }

    private static String updateGroup(Occurrence occ, JSONObject edit, HttpServletRequest request) {
        String behavior = text(edit, "groupBehavior");
        List<String> choices = CommonConfiguration.getIndexedPropertyValues("groupBehavior", request);
        if (behavior != null && !behavior.equals(occ.getGroupBehavior()) &&
            (behavior.length() > 500 || (!choices.isEmpty() && !choices.contains(behavior))))
            throw new IllegalArgumentException();
        Integer estimate = OccurrenceFields.count(edit, "individualCount");
        Integer adults = edit.has("numAdults") ? OccurrenceFields.count(edit, "numAdults") : occ.getNumAdults();
        String message = change("Group behavior", occ.getGroupBehavior(), behavior) + ". " +
            change("Estimated individuals", occ.getIndividualCount(), estimate);
        if (edit.has("visibilityIndex")) {
            if (!"true".equals(CommonConfiguration.getProperty("useVisibilityIndex", request)))
                throw new IllegalArgumentException();
            Double index = number(edit, "visibilityIndex", -Double.MAX_VALUE, Double.MAX_VALUE);
            List<String> allowed = CommonConfiguration.getIndexedPropertyValues("visibilityIndex", request);
            if (index != null && !index.equals(occ.getVisibilityIndex()) && !allowed.isEmpty() &&
                allowed.stream().noneMatch(s -> index.equals(Double.valueOf(s))))
                throw new IllegalArgumentException();
            message += ". " + change("Visibility index", occ.getVisibilityIndex(), index);
            occ.setVisibilityIndex(index);
        }
        if (!Objects.equals(occ.getNumAdults(), adults)) {
            message += ". " + change("Adults", occ.getNumAdults(), adults);
            occ.setNumAdults(adults);
        }
        occ.setIndividualCount(estimate);
        occ.setGroupBehavior(behavior);
        return message;
    }

    static String updatePosition(Occurrence occ, JSONObject edit) {
        Double lat = positionValue(edit, "latitude", occ.getDecimalLatitude(), -90, 90);
        Double lon = positionValue(edit, "longitude", occ.getDecimalLongitude(), -180, 180);
        // Preserve an incomplete historical pair when editing distance or bearing.
        if ((lat == null) != (lon == null) &&
            (!Objects.equals(lat, occ.getDecimalLatitude()) || !Objects.equals(lon, occ.getDecimalLongitude())))
            throw new IllegalArgumentException();
        Double bearing = positionValue(edit, "bearing", occ.getBearing(), 0, 360);
        Double distance = positionValue(edit, "distance", occ.getDistance(), 0, Double.MAX_VALUE);
        String message = change("Latitude", occ.getDecimalLatitude(), lat) + ". " +
            change("Longitude", occ.getDecimalLongitude(), lon) + ". " +
            change("Bearing", occ.getBearing(), bearing) + ". " +
            change("Distance", occ.getDistance(), distance);
        occ.setDecimalLatitude(lat);
        occ.setDecimalLongitude(lon);
        occ.setBearing(bearing);
        occ.setDistance(distance);
        return message;
    }

    private static Double positionValue(JSONObject edit, String field, Double old, double min, double max) {
        String value = text(edit, field);
        if (value != null && old != null && Double.isFinite(old) && Double.parseDouble(value) == old)
            return old;
        return number(edit, field, min, max);
    }

    private static Double number(JSONObject edit, String field, double min, double max) {
        String value = text(edit, field);
        if (value == null) return null;
        double n = Double.parseDouble(value);
        if (!Double.isFinite(n) || n < min || n > max) throw new IllegalArgumentException(field);
        return n;
    }

    // Some imports write only the join table. Resolve a unique inverse link
    // without writing to the record on GET or choosing between ambiguous tracks.
    static void surveyLinks(JSONObject result, Occurrence occ, Shepherd db) {
        String trackId = occ.getCorrespondingSurveyTrackID();
        String surveyId = occ.getCorrespondingSurveyID();
        List<SurveyTrack> tracks = containing(db, SurveyTrack.class, "occurrences.contains(:occ)", occ);
        Set<String> ids = new LinkedHashSet<>();
        if (Util.stringExists(trackId)) ids.add(trackId);
        for (SurveyTrack track : tracks) ids.add(track.getID());
        if (ids.size() > 1) result.put("linkedTracks", ids);
        if (ids.size() == 1) {
            trackId = ids.iterator().next();
            if (!Util.stringExists(surveyId)) {
                SurveyTrack track = tracks.isEmpty() ? db.getSurveyTrack(trackId) : tracks.get(0);
                if (track != null) {
                    List<Survey> parents = containing(db, Survey.class, "surveyTracks.contains(:track)", track);
                    if (parents.size() == 1) surveyId = parents.get(0).getID();
                }
            }
        }
        result.put("surveyTrackId", trackId).put("surveyId", surveyId);
    }

    static String updateSurvey(Occurrence occ, JSONObject edit, Shepherd db) {
        String surveyId = text(edit, "surveyId");
        String trackId = text(edit, "surveyTrackId");
        if (surveyId == null && trackId == null) throw new IllegalArgumentException();
        SurveyTrack track = trackId == null ? null : db.getSurveyTrack(trackId);
        if (trackId != null && track == null) throw new IllegalArgumentException();
        if (surveyId == null) {
            List<Survey> parents = containing(db, Survey.class, "surveyTracks.contains(:track)", track);
            if (parents.size() != 1) throw new IllegalArgumentException();
            surveyId = parents.get(0).getID();
        }
        Survey survey = db.getSurvey(surveyId);
        if (survey == null || (track != null && survey.getSurveyTrackByID(trackId) == null))
            throw new IllegalArgumentException();

        // Spotter imports can populate the track without setting the reverse ID.
        List<SurveyTrack> previous = containing(db, SurveyTrack.class, "occurrences.contains(:occ)", occ);
        if (track == null && (!previous.isEmpty() || occ.getCorrespondingSurveyTrackID() != null))
            throw new IllegalArgumentException();
        // Different sightings can be moved onto the same track simultaneously.
        // Lock the shared lists in a stable order and reload after waiting.
        Map<String, SurveyTrack> affected = new TreeMap<>();
        if (track != null) affected.put(trackId, track);
        for (SurveyTrack old : previous) affected.put(old.getID(), old);
        affected.forEach((id, value) -> {
            lock(db, "SELECT \"SURVEYTRACKID\" FROM \"SURVEYTRACK\" WHERE \"SURVEYTRACKID\" = ? FOR UPDATE", id);
            db.getPM().refresh(value);
        });
        String previousId = occ.getCorrespondingSurveyTrackID();
        if (previousId == null && previous.size() == 1) previousId = previous.get(0).getID();
        String message = change("Survey", occ.getCorrespondingSurveyID(), surveyId) + ". " +
            change("Track", previousId, trackId);
        if (track != null) {
            for (SurveyTrack old : previous) {
                if (!trackId.equals(old.getID())) {
                    // removeIf bypasses DataNucleus's tracked ArrayList mutations.
                    while (old.hasOccurrence(occ)) old.getOccurrences().remove(occ);
                    old.setDWCDateLastModified();
                }
            }
            track.addOccurrence(occ);
            if (!track.hasOccurrence(occ)) throw new IllegalStateException();
            occ.setCorrespondingSurveyTrackID(trackId);
        }
        occ.setCorrespondingSurveyID(surveyId);
        if (occ.getEncounters() != null) {
            for (Encounter enc : occ.getEncounters()) {
                for (MediaAsset asset : enc.getMedia()) {
                    asset.setCorrespondingSurveyID(surveyId);
                    asset.setCorrespondingSurveyTrackID(trackId);
                }
            }
        }
        return message;
    }

    private static <T> List<T> containing(Shepherd db, Class<T> type, String filter, Object value) {
        javax.jdo.Query<T> query = db.getPM().newQuery(type, filter);
        try {
            return new ArrayList<>((List<T>)query.execute(value));
        } finally {
            query.closeAll();
        }
    }
}
