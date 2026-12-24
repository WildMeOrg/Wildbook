package org.ecocean.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import javax.jdo.Query;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.Util;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;

/** The indexed companion list has no per-encounter ACLs. Use narrow, batched live joins. */
final class IndividualSightings {
    private IndividualSightings() {}

    private static void lookup(Shepherd db, String select, List<String> ids, Consumer<Object[]> visit) {
        for (int start = 0; start < ids.size(); start += 250) {
            List<String> batch = ids.subList(start, Math.min(start + 250, ids.size()));
            String parameters = String.join(",", Collections.nCopies(batch.size(), "?"));
            Query query = db.getPM().newQuery("javax.jdo.query.SQL", select + " IN (" + parameters + ")");
            try {
                for (Object[] row : (List<Object[]>)query.executeWithArray(batch.toArray())) visit.accept(row);
            } finally {
                query.closeAll();
            }
        }
    }

    // Older imports populate only the sighting's encounter list. Resolve both directions
    // without loading entire sightings. A valid back-reference takes priority.
    static Map<String, String> links(List<Encounter> visible, Shepherd db) {
        List<String> ids = new ArrayList<>();
        for (Encounter enc : visible) ids.add(enc.getId());
        Map<String, String> links = new HashMap<>();
        lookup(db, "SELECT e.\"CATALOGNUMBER\", COALESCE(o.\"OCCURRENCEID\", j.\"OCCURRENCEID_OID\")" +
            " FROM \"ENCOUNTER\" e LEFT JOIN \"OCCURRENCE\" o ON o.\"OCCURRENCEID\" = e.\"OCCURRENCEID\"" +
            " LEFT JOIN \"OCCURRENCE_ENCOUNTERS\" j ON j.\"CATALOGNUMBER_EID\" = e.\"CATALOGNUMBER\"" +
            " WHERE e.\"CATALOGNUMBER\"", ids, row -> {
                if (row[1] == null) return;
                String id = (String)row[0];
                String sighting = (String)row[1];
                // Ambiguous, contradictory legacy links cannot support a unique observation.
                if (!links.containsKey(id)) links.put(id, sighting);
                else if (!sighting.equals(links.get(id))) links.put(id, null);
            });
        return links;
    }

    static JSONArray companions(MarkedIndividual animal, List<Encounter> visible, IndividualAccess access) {
        Map<String, String> links = links(visible, access.db);
        Map<String, Set<String>> focal = new LinkedHashMap<>();
        for (Encounter enc : visible) {
            String id = links.get(enc.getId());
            if (id == null) continue;
            Set<String> locations = focal.computeIfAbsent(id, ignored -> new LinkedHashSet<>());
            if (access.user != null && Util.stringExists(enc.getLocationID())) locations.add(enc.getLocationID());
        }
        Map<String, Map<String, Set<String>>> peers = new LinkedHashMap<>();
        // Query only membership, owner and location. Never expand each peer's full history.
        // Use a back-reference where it exists and a unique join-table link otherwise.
        String select = "SELECT e.\"CATALOGNUMBER\", e.\"SUBMITTERID\", e.\"LOCATIONID\"," +
            " m.\"INDIVIDUALID_OID\", ";
        String from = " FROM \"ENCOUNTER\" e JOIN \"MARKEDINDIVIDUAL_ENCOUNTERS\" m" +
            " ON m.\"CATALOGNUMBER_EID\" = e.\"CATALOGNUMBER\"";
        Consumer<Object[]> visit = row -> {
            String id = (String)row[3];
            String sighting = (String)row[4];
            String location = (String)row[2];
            if (animal.getId().equals(id) || !access.view((String)row[0], (String)row[1], location)) return;
            Set<String> places = peers.computeIfAbsent(id, key -> new LinkedHashMap<>())
                .computeIfAbsent(sighting, key -> new LinkedHashSet<>(focal.get(key)));
            if (access.user != null && Util.stringExists(location)) places.add(location);
        };
        List<String> ids = new ArrayList<>(focal.keySet());
        lookup(access.db, select + "e.\"OCCURRENCEID\"" + from + " WHERE e.\"OCCURRENCEID\"", ids, visit);
        lookup(access.db, select + "j.\"OCCURRENCEID_OID\"" + from +
            " JOIN \"OCCURRENCE_ENCOUNTERS\" j ON j.\"CATALOGNUMBER_EID\" = e.\"CATALOGNUMBER\"" +
            " WHERE NOT EXISTS (SELECT 1 FROM \"OCCURRENCE\" o WHERE o.\"OCCURRENCEID\" = e.\"OCCURRENCEID\")" +
            " AND NOT EXISTS (SELECT 1 FROM \"OCCURRENCE_ENCOUNTERS\" j2 WHERE " +
            "j2.\"CATALOGNUMBER_EID\" = j.\"CATALOGNUMBER_EID\" AND j2.\"OCCURRENCEID_OID\" <> j.\"OCCURRENCEID_OID\")" +
            " AND j.\"OCCURRENCEID_OID\"", ids, visit);
        JSONArray rows = new JSONArray();
        peers.forEach((id, shared) -> {
            MarkedIndividual peer = access.db.getMarkedIndividual(id);
            if (peer == null) return;
            JSONArray sightings = new JSONArray();
            shared.forEach((sighting, places) ->
                sightings.put(new JSONObject().put("id", sighting).put("locations", places)));
            rows.put(IndividualNetwork.identity(peer, access).put("sightings", sightings));
        });
        return rows;
    }
}
