package org.ecocean.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;

import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.LocationID;
import org.ecocean.MarkedIndividual;
import org.ecocean.MultiValue;
import org.ecocean.Project;
import org.ecocean.User;
import org.ecocean.Util;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;

/** GET and PATCH /api/v3/individuals/info/detail. All sections recheck live ownership. */
final class IndividualDetail extends RecordDetail {
    static final String LOCK =
        "SELECT \"INDIVIDUALID\" FROM \"MARKEDINDIVIDUAL\" WHERE \"INDIVIDUALID\" = ? FOR UPDATE";

    @Override JSONObject process(HttpServletRequest request, Shepherd db, User viewer, JSONObject edit) {
        String id = request.getParameter("id");
        boolean legacy = id == null && edit == null;
        if (legacy) id = request.getParameter("number");
        if (!Util.stringExists(id)) return status(400);
        id = id.trim();
        String section = request.getParameter("section");
        if (edit == null && "relationshipAccess".equals(section)) {
            if (viewer == null) return status(401);
            if (!catalogEditable(request, db, viewer)) return status(403);
            String other = request.getParameter("partnerId");
            if (legacy || !Util.stringExists(other) || id.equals(other.trim())) return status(400);
            return IndividualNetwork.relationshipAccess(db, new RecordGrants(request, db, viewer),
                id, other.trim());
        }
        boolean relationship = edit != null && "relationship".equals(edit.optString("operation"));
        if (edit != null) {
            // Lock in stable order for edits made concurrently from opposite profiles.
            String partner = relationship ? required(edit, "partnerId") : id;
            if (partner.compareTo(id) < 0) lock(db, LOCK, partner);
            lock(db, LOCK, id);
            if (partner.compareTo(id) > 0) lock(db, LOCK, partner);
        }
        if (edit == null) db.getPM().getFetchPlan().setMaxFetchDepth(1);
        MarkedIndividual animal = db.getMarkedIndividual(id);
        if (animal == null && legacy) animal = byLegacyNumber(db, id);
        if (animal == null) return status(404);
        if (edit != null) db.getPM().refresh(animal);

        IndividualAccess access = new IndividualAccess(request, db, viewer);
        List<Encounter> visible = access.visible(animal);
        if (visible.isEmpty() && !access.view(animal))
            return relationship ? status(403).put("error", "relationshipFocal") :
                denied(viewer, animal.getAllAssignedUsers(), db, access.grants);

        boolean partial = animal.getEncounters() != null && visible.size() < animal.getEncounters().size();
        boolean editable = catalogEditable(request, db, viewer) && access.edit(animal);
        boolean fullEdit = editable && !partial && visible.stream().allMatch(access::edit);
        boolean researchDetails = access.researchDetails(animal);
        if (edit != null) {
            if (!editable) return relationship ? status(403).put("error", "relationshipFocal") : status(403);
            if (edit.getLong("version") != animal.getVersion()) return status(409);
            switch (required(edit, "operation")) {
                case "portrait":
                case "tag":
                case "representative":
                    return IndividualMedia.edit(animal, visible, access, edit, fullEdit);
            }
            return IndividualEditor.update(animal, edit, access, fullEdit, researchDetails);
        }
        JSONObject result = status(200).put("id", animal.getId()).put("version", animal.getVersion())
            .put("editable", editable).put("partial", partial).put("anonymous", viewer == null);
        if (section == null) return profile(animal, visible, access, result, fullEdit, researchDetails);
        if ("gallery".equals(section))
            return IndividualMedia.page(animal, visible, Map.of(), access, result, false, fullEdit);
        if ("photo".equals(section)) return IndividualMedia.read(animal, visible, access, result);
        if ("companions".equals(section))
            return result.put("companions", IndividualSightings.companions(animal, visible, access));
        if ("network".equals(section) || "connections".equals(section) || "memberships".equals(section)) {
            if (viewer == null) return status(401);
            return IndividualNetwork.read(animal, access, result, section);
        }
        if ("samples".equals(section)) {
            visible.removeIf(enc -> !access.samples(enc));
            if (visible.isEmpty() && !access.admin) return status(viewer == null ? 401 : 403);
            return result.put("samples", IndividualSamples.read(visible));
        }
        return status(400);
    }

    // Canonical IDs win over legacy IDs, then exact alternate IDs, then complete tokens in legacy lists.
    // '%' and '_' are literal. Never pick a random animal for an ambiguous bookmark.
    static MarkedIndividual byLegacyNumber(Shepherd db, String number) {
        Set<String> ids = legacyIds(db, "\"LEGACYINDIVIDUALID\" = ?", number);
        if (ids.isEmpty()) {
            ids = legacyIds(db, "\"ALTERNATEID\" = ?", number);
            // setAlternateID now writes MultiValue instead of ALTERNATEID. A name in
            // another context must not redirect a historical bookmark to a different animal.
            Query names = db.getPM().newQuery("javax.jdo.query.SQL",
                "SELECT m.\"INDIVIDUALID\", n.\"VALUES\" FROM \"MARKEDINDIVIDUAL\" m " +
                "JOIN \"MULTIVALUE\" n ON n.\"ID\" = m.\"NAMES_ID_OID\" WHERE strpos(n.\"VALUES\", ?) > 0");
            try {
                for (Object[] row : (List<Object[]>)names.execute(JSONObject.quote(number))) {
                    JSONObject values;
                    try {
                        values = new JSONObject((String)row[1]);
                    } catch (org.json.JSONException malformed) {
                        continue;
                    }
                    JSONArray aliases = values.optJSONArray(MarkedIndividual.NAMES_KEY_ALTERNATEID);
                    if (aliases != null && aliases.toList().contains(number)) ids.add((String)row[0]);
                    if (ids.size() > 1) return null;
                }
            } finally {
                names.closeAll();
            }
        }
        // Do not split within names or hyphenated identifiers. A bookmark for
        // 12 must never select A-3125, even when it is the only such record.
        if (ids.isEmpty()) ids = legacyIds(db, "? = ANY(regexp_split_to_array(" +
            "btrim(\"ALTERNATEID\"), '\\s*[,;|]\\s*'))", number);
        return ids.size() == 1 ? db.getMarkedIndividual(ids.iterator().next()) : null;
    }

    private static Set<String> legacyIds(Shepherd db, String predicate, String number) {
        Query query = db.getPM().newQuery("javax.jdo.query.SQL",
            "SELECT \"INDIVIDUALID\" FROM \"MARKEDINDIVIDUAL\" WHERE " + predicate + " LIMIT 2");
        try {
            return new LinkedHashSet<>((List<String>)query.execute(number));
        } finally {
            query.closeAll();
        }
    }

    private JSONObject profile(MarkedIndividual animal, List<Encounter> visible, IndividualAccess access,
        JSONObject result, boolean fullEdit, boolean researchDetails) {
        String context = access.db.getContext();
        boolean anonymous = access.user == null;
        boolean nicknames = CommonConfiguration.allowNicknames(context);
        // The individual comment board is shared with everyone who can see
        // at least one encounter. Only an admin sees it on an empty profile.
        boolean showComments = access.admin || !visible.isEmpty();
        result.put("displayName", access.name(animal)).put("sex", animal.getSex())
            .put("birth", IndividualEditor.lifeDate(animal, IndividualEditor.BIRTH))
            .put("death", IndividualEditor.lifeDate(animal, IndividualEditor.DEATH))
            .put("allowNicknames", nicknames).put("researcher", access.researcher)
            .put("showComments", showComments).put("names", names(animal, anonymous, nicknames));
        if (!anonymous) result.put("legacyId", animal.getLegacyIndividualID())
            .put("alternateId", animal.getAlternateID());
        if (showComments) result.put("comments", animal.getComments());
        if (researchDetails) {
            if (access.edit(animal)) result.put("files", animal.getDataFiles())
                .put("fileSizes", IndividualFiles.sizes(animal, access))
                .put("maxFileMB", CommonConfiguration.getMaxMediaSizeInMegabytes(context));
            List<Project> projects = access.db.getAllProjectsForMarkedIndividual(animal);
            Set<String> keys = new LinkedHashSet<>();
            if (projects != null) {
                for (Project project : projects) {
                    if (Util.stringExists(project.getResearchProjectName())) keys.add(project.getResearchProjectName());
                    if (Util.stringExists(project.getProjectIdPrefix())) keys.add(project.getProjectIdPrefix());
                }
            }
            result.put("projectNames", keys);
        }
        if (!anonymous) {
            JSONArray observations = properties(animal.getDynamicProperties());
            for (int i = observations.length() - 1; i >= 0; i--) {
                if (IndividualEditor.dateObservation(animal, observations.getJSONObject(i).getString("name")))
                    observations.remove(i); // Already displayed and edited in the profile.
            }
            result.put("properties", observations);
        }
        if (CommonConfiguration.showProperty("showTaxonomy", context))
            taxonomy(animal, visible, result, fullEdit, context);

        visible.sort(Comparator.comparing((Encounter e) -> e.getYear() > 0 ? e.getDate() : "").reversed());
        Map<String, JSONObject> docs = DetailEncounters.indexedRows(visible, true);
        result.put("showSamples", access.admin || visible.stream().anyMatch(access::samples));
        Map<String, String> sightings = IndividualSightings.links(visible, access.db);
        Set<String> owners = new LinkedHashSet<>();
        JSONArray rows = new JSONArray();
        Set<String> scars = new LinkedHashSet<>();
        boolean dead = result.has("death");
        boolean alive = false;
        for (Encounter enc : visible) {
            JSONObject doc = docs.get(enc.getId());
            JSONObject row = DetailEncounters.row(enc, doc, anonymous);
            row.put("occurrenceId", sightings.get(enc.getId()));
            if (!access.samples(enc)) row.remove("haplotype");
            if (access.position(enc)) {
                row.put("point", position(enc, doc));
                Double size = enc.getSizeAsDouble();
                if (size != null && Double.isFinite(size) && size > 0) row.put("size", size);
            } else if (!anonymous) row.put("positionRestricted", true);
            // A missing death date is not evidence of life. Ignore other or
            // site-specific status values and scars from inaccessible encounters.
            String living = doc != null && doc.has("livingStatus") ? doc.optString("livingStatus")
                : enc.getLivingStatus();
            alive |= "alive".equalsIgnoreCase(living);
            dead |= "dead".equalsIgnoreCase(living);
            if (!anonymous) {
                String scar = doc != null && doc.has("distinguishingScar") ? doc.optString("distinguishingScar")
                    : enc.getDistinguishingScar();
                if (Util.stringExists(scar)) scars.add(scar.trim());
            }
            rows.put(row);
            if (Util.stringExists(enc.getSubmitterID())) owners.add(enc.getSubmitterID());
        }
        if (CommonConfiguration.showUsersToPublic(context))
            result.put("researchers", researchers(owners, access.db, anonymous));
        result.put("encounters", rows).put("livingStatus", dead ? "dead" : alive ? "alive" : "unknown");
        if (!anonymous) result.put("scars", scars);
        return IndividualMedia.page(animal, visible, docs, access, result, true, fullEdit);
    }

    private static JSONArray researchers(Set<String> owners, Shepherd db, boolean anonymous) {
        JSONArray users = new JSONArray();
        for (String username : owners) {
            User owner = db.getUser(username);
            if (owner == null || (anonymous && !Util.stringExists(owner.getFullName()))) continue;
            users.put(owner.infoJSONObject(db).put("affiliation", owner.getAffiliation())
                .put("project", owner.getUserProject()).put("statement", owner.getUserStatement())
                .put("website", owner.getUserURL()));
        }
        return users;
    }

    private static JSONArray names(MarkedIndividual animal, boolean anonymous, boolean nicknames) {
        JSONArray entries = new JSONArray();
        MultiValue names = animal.getNames();
        if (names == null) return entries;
        for (String key : names.getSortedKeys()) {
            if (!Util.stringExists(key) || MarkedIndividual.NAMES_KEY_LEGACYINDIVIDUALID.equals(key) ||
                (!nicknames && MarkedIndividual.NAMES_KEY_NICKNAME.equals(key))) continue;
            if (anonymous && !MultiValue.isDefault(key) && !MarkedIndividual.NAMES_KEY_NICKNAME.equals(key)
                && !MarkedIndividual.NAMES_KEY_ALTERNATEID.equals(key)) continue;
            entries.put(new JSONObject().put("key", key).put("values", names.getValuesByKey(key)));
        }
        return entries;
    }

    static JSONArray properties(String serialized) {
        JSONArray entries = new JSONArray();
        if (serialized != null) {
            for (String item : serialized.split(";")) {
                int sep = item.indexOf('=');
                if (sep > 0) entries.put(new JSONObject().put("name", item.substring(0, sep))
                    .put("value", item.substring(sep + 1)));
            }
        }
        return entries;
    }

    private static void taxonomy(MarkedIndividual animal, List<Encounter> visible, JSONObject result,
        boolean editable, String context) {
        String tax = animal.hasNoTaxonomyOfItsOwn() ? null : animal.getTaxonomyString();
        JSONObject field = new JSONObject().put("value", tax).put("editable", editable);
        if (editable || tax == null) {
            String[] derived = MarkedIndividual.unanimousTaxonomyFromEncounters(visible);
            if (derived != null) field.put("derived", Util.taxonomyString(derived[0], derived[1]));
            else if (tax == null) {
                Set<String> recorded = new LinkedHashSet<>();
                for (Encounter enc : visible)
                    if (Util.stringExists(enc.getTaxonomyString())) recorded.add(enc.getTaxonomyString());
                if (recorded.size() > 1) field.put("mixed", recorded);
            }
        }
        if (editable) {
            boolean common = "true".equals(CommonConfiguration.getProperty("showCommonSpeciesNames", context));
            List<String> options = CommonConfiguration.getIndexedPropertyValues("genusSpecies", context);
            JSONArray choices = new JSONArray();
            for (int i = 0; i < options.size(); i++) {
                String value = options.get(i).replace('_', ' ');
                String label = common ? CommonConfiguration.getProperty("commonName" + i, context) : null;
                choices.put(new JSONObject().put("value", value)
                    .put("label", Util.stringExists(label) ? value + " (" + label + ")" : value));
            }
            field.put("options", choices);
        }
        result.put("taxonomy", field);
    }

    static JSONObject position(Encounter enc, JSONObject doc) {
        JSONObject indexed = doc == null ? null : doc.optJSONObject("locationGeoPoint");
        if (indexed != null) {
            JSONObject point = point(indexed.optDouble("lat"), indexed.optDouble("lon"), false);
            if (point != null) return point;
        }
        JSONObject exact = point(enc.getDecimalLatitudeAsDouble(), enc.getDecimalLongitudeAsDouble(), false);
        if (exact != null || !Util.stringExists(enc.getLocationID())) return exact;
        JSONObject tree = LocationID.getLocationIDStructure();
        if (tree == null) return null;
        String lat = LocationID.getLatitude(enc.getLocationID(), tree);
        String lon = LocationID.getLongitude(enc.getLocationID(), tree);
        if (lat == null || lon == null) return null;
        try {
            return point(Double.valueOf(lat), Double.valueOf(lon), true);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static JSONObject point(Double lat, Double lon, boolean approximate) {
        if (lat == null || lon == null || !Double.isFinite(lat) || !Double.isFinite(lon) ||
            Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
        return new JSONObject().put("lat", lat).put("lng", lon).put("approximate", approximate);
    }

    @Override void afterCommit(JSONObject result, HttpServletRequest request, Shepherd db) {
        if (Boolean.TRUE.equals(result.remove("refreshNames"))) {
            db.beginDBTransaction();
            db.getMarkedIndividual(request.getParameter("id").trim()).refreshNamesCache();
        }
        // Match IndividualSetTaxonomy, IndividualSetSex and IndividualAddComment notifications.
        String notification = (String)result.remove("notify");
        if (notification != null) org.ecocean.servlet.ServletUtilities.informInterestedIndividualParties(
            request, request.getParameter("id").trim(),
            org.apache.commons.lang3.StringEscapeUtils.escapeHtml4(notification), db.getContext());
    }
}
