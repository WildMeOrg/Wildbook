package org.ecocean.api.submission;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;
import javax.jdo.datastore.JDOConnection;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.Role;
import org.ecocean.User;
import org.ecocean.Util;
import org.ecocean.auth.FreshObjects;
import org.ecocean.export.MobilePackJobs;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.submission.Submission;
import org.json.JSONArray;
import org.json.JSONObject;

/** Resolve only members of this exact, privately recorded release. No name lookup or creation. */
final class MobileLinks {
    private final JSONObject input;
    private final Map<String, MarkedIndividual> targets = new LinkedHashMap<>();

    private MobileLinks(JSONObject input) { this.input = input; }

    private static SubmissionException unavailable() {
        return new SubmissionException(422, "MOBILE_ID_UNAVAILABLE",
            "Wildbook cannot verify this identity. Review the selection or explicitly submit it as unidentified.");
    }

    static MobileLinks resolve(JSONObject input, JSONObject job, Shepherd sh, boolean importing) {
        MobileLinks links = new MobileLinks(input);
        JSONObject members = job.optJSONObject("mobileMembers");
        JSONArray animals = input.getJSONArray("animals");
        Map<String, String> selected = new LinkedHashMap<>();
        for (int i = 0; i < animals.length(); i++) {
            JSONObject animal = animals.getJSONObject(i);
            if ("unknown".equals(animal.getString("decision"))) continue;
            String scoped = animal.getString("individual");
            String id = members == null ? "" : members.optString(scoped);
            if (id.isBlank() || !MobilePackJobs.scopedIdentity(job.getString("instanceUrl"), id).equals(scoped))
                throw unavailable();
            selected.put(animal.getString("clientRowId"), id);
        }
        TreeSet<String> ids = new TreeSet<>(selected.values());
        if (ids.size() != selected.size())
            throw new SubmissionException(422, "DUPLICATE_ANIMAL", "Select each identified animal only once per photo");
        if (importing) lockRows(sh, input, ids);
        User owner = MobileSite.human(sh, input.getString("ownerId"));
        if (!owner.getUsername().equals(input.getString("username"))) throw MobileDrafts.conflict();
        for (var entry : selected.entrySet()) {
            MarkedIndividual target = FreshObjects.load(sh.getPM(), MarkedIndividual.class,
                "individualID == :id", entry.getValue());
            if (target == null || !target.canUserView(owner, sh)) throw unavailable();
            String taxonomy = target.getTaxonomyString();
            if (target.hasNoTaxonomyOfItsOwn()) {
                String[] parts = MarkedIndividual.unanimousTaxonomyFromEncounters(target.getEncounters());
                taxonomy = parts == null ? null : Util.taxonomyString(parts[0], parts[1]);
            }
            if (!job.getString("taxonomy").equals(taxonomy)) throw unavailable();
            links.targets.put(entry.getKey(), target);
        }
        return links;
    }

    /** Called before queue acceptance and again in the worker, before any media is copied. */
    static MobileLinks verify(Submission draft, JSONObject approved, Shepherd sh, boolean importing) {
        JSONObject in = MobileObservation.evidence(draft);
        if (in == null) return null;
        if (!MobileSite.enabled() || !SubmissionPolicy.enabled(draft.getContext()) ||
                !SubmissionPolicy.commitEnabled(draft.getContext()) || !SubmissionPolicy.workerEnabled(draft.getContext()))
            throw MobileSite.unavailable();
        if (!draft.getCreateHash().equals(approved.opt("mobileDigest")) ||
                !MobileSite.INITIAL_STATE.equals(approved.opt("stateAtImport")) ||
                !in.get("username").equals(approved.opt("submitterAtImport")))
            throw new SubmissionException(409, "VALIDATION_STALE", "Review the current validation");
        return resolve(in, MobileDrafts.checkedRelease(draft, sh), sh, importing);
    }

    /** The same PostgreSQL transaction protects the username, grant, target and imported receipt. */
    private static void lockRows(Shepherd sh, JSONObject in, TreeSet<String> ids) {
        JDOConnection connection = sh.getPM().getDataStoreConnection();
        try {
            Connection jdbc = (Connection) connection.getNativeConnection();
            if (!exists(jdbc, "SELECT 1 FROM \"USERS\" WHERE \"UUID\" = ? FOR SHARE", in.getString("ownerId")) ||
                !exists(jdbc, "SELECT 1 FROM \"USER_ROLES\" WHERE \"USERNAME\" = ? AND \"ROLE_NAME\" = ? AND \"CONTEXT\" = ? FOR SHARE",
                    in.getString("username"), Role.API_SUBMISSION, sh.getContext())) throw MobileSite.roleRequired();
            for (String id : ids)
                if (!exists(jdbc, "SELECT 1 FROM \"MARKEDINDIVIDUAL\" WHERE \"INDIVIDUALID\" = ? FOR UPDATE", id))
                    throw unavailable();
        } catch (SQLException ex) {
            throw new SubmissionException(503, "MOBILE_LOCK_UNAVAILABLE", "Mobile import could not reserve the records");
        } finally { connection.close(); }
    }

    private static boolean exists(Connection db, String sql, String... values) throws SQLException {
        try (PreparedStatement s = db.prepareStatement(sql)) {
            s.setQueryTimeout(10);
            for (int i = 0; i < values.length; i++) s.setString(i + 1, values[i]);
            try (var r = s.executeQuery()) { return r.next(); }
        }
    }

    // DataNucleus can cache the pre-import inverse list even after the Encounter's
    // foreign key commits. Use its internal identity (as in IndexingManager). A
    // cache problem must never turn a durable import into a retryable failure.
    static void evictIndividuals(Shepherd sh, String submissionId, JSONObject imported) {
        JSONArray rows = imported.optJSONArray("rows");
        if (rows == null) return;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            JSONArray ids = row == null ? null : row.optJSONArray("individualIds");
            if (ids == null) continue;
            for (int j = 0; j < ids.length(); j++) {
                try {
                    var key = new org.datanucleus.identity.StringId(MarkedIndividual.class, ids.getString(j));
                    sh.getPM().getPersistenceManagerFactory().getDataStoreCache().evict(key);
                } catch (RuntimeException error) {
                    System.err.println("Mobile cache refresh failed for submission " + submissionId +
                        " (" + error.getClass().getSimpleName() + ")");
                }
            }
        }
    }

    void attach(int source, Encounter enc, JSONObject receipt) {
        JSONObject animal = input.getJSONArray("animals").getJSONObject(source);
        String row = animal.getString("clientRowId");
        MarkedIndividual target = targets.get(row);
        if (!row.equals(receipt.opt("clientRowId")) || enc.getIndividual() != null || !enc.awaitingMobileReview() ||
                !MobileSite.INITIAL_STATE.equals(enc.getState()) || !input.get("username").equals(enc.getSubmitterID()) ||
                !input.get("taxonomy").equals(enc.getTaxonomyString()) || enc.getAnnotations().size() != 1 ||
                !input.get("featureClass").equals(enc.getAnnotations().get(0).getIAClass()) ||
                enc.getAnnotations().get(0).getMatchAgainst() ||
                (target == null) != "unknown".equals(animal.getString("decision")))
            throw new IllegalStateException("Inconsistent mobile import");
        if (target != null) {
            target.setSkipAutoIndexing(true);
            target.addEncounter(enc);
            enc.setIndividual(target);
            enc.setMatchedBy("Wildbook Mobile (" + animal.getString("decision") + ")");
            receipt.getJSONArray("individualIds").put(target.getId());
        }
        receipt.put("linked", target != null).put("stateAtImport", enc.getState())
            .put("submitterAtImport", enc.getSubmitterID());
    }
}
