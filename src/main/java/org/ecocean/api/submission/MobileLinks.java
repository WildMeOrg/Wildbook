package org.ecocean.api.submission;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.jdo.datastore.JDOConnection;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.Organization;
import org.ecocean.Role;
import org.ecocean.User;
import org.ecocean.Util;
import org.ecocean.auth.FreshObjects;
import org.ecocean.export.MobilePackJobs;
import org.ecocean.security.Collaboration;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.submission.Submission;
import org.json.JSONArray;
import org.json.JSONObject;

/** Resolve only members of this exact, privately recorded release. No name lookup or creation. */
final class MobileLinks {
    private final JSONObject input;
    private final Map<String, MarkedIndividual> targets = new LinkedHashMap<>();
    private final Map<String, String> proposals = new LinkedHashMap<>();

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
        Set<String> editable = editableProfiles(sh, input, ids, importing);
        User owner = MobileSite.human(sh, input.getString("ownerId"));
        if (!owner.getUsername().equals(input.getString("username"))) throw MobileDrafts.conflict();
        for (var entry : selected.entrySet()) {
            MarkedIndividual target = FreshObjects.load(sh.getPM(), MarkedIndividual.class,
                "individualID == :id", entry.getValue());
            if (target == null) throw unavailable();
            // Every qualifying edit grant also grants view. A separate canUserView
            // opens another Shepherd and may see a stale collaboration.
            if (!editable.contains(entry.getValue())) {
                // Do not consult a protected profile's live name or taxonomy. The public release
                // is authoritative only for the suggestion. Never change this individual.
                links.proposals.put(entry.getKey(), proposal(job, entry.getValue()));
                continue;
            }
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

    // The phone sees the same name and key in embeddings/index.json. Older jobs may
    // contain just a membership map. Never put the private lookup value in comments.
    static String proposal(JSONObject job, String source) {
        String key = MobilePackJobs.scopedIdentity(job.getString("instanceUrl"), source);
        JSONObject names = job.optJSONObject("mobileNames");
        String name = names != null && names.opt(key) instanceof String ? names.getString(key).strip() : "";
        String label = key;
        if (!name.isEmpty() && !name.equals(key) && !name.equals(source) && name.length() <= 256 &&
                !name.matches("(?s).*[\\p{Cc}\\p{Cf}].*")) {
            label = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + " (" + key + ")";
        }
        return "<p>Wildbook Mobile proposed ID " + label + " from pack release " +
            MobileObservation.uuid(job.getString("jobId")) + ". No individual was assigned.</p>";
    }

    /** Apply the partial-edit rule used by the individual profile before adding any new
     * encounters. Use the worker's transaction, not a browser session or cached grants. */
    static Set<String> editableProfiles(Shepherd sh, JSONObject in, TreeSet<String> ids, boolean importing) {
        Set<String> editable = new TreeSet<>();
        if (!importing && ids.isEmpty()) return editable;
        JDOConnection connection = sh.getPM().getDataStoreConnection();
        try {
            Connection db = (Connection) connection.getNativeConnection();
            String username = in.getString("username"), actor = in.getString("ownerId");
            String share = importing ? " FOR SHARE" : "";
            String role = "SELECT 1 FROM \"USER_ROLES\" WHERE \"USERNAME\" = ? AND \"ROLE_NAME\" = ? AND \"CONTEXT\" = ?" + share;
            if (importing && (!exists(db, "SELECT 1 FROM \"USERS\" WHERE \"UUID\" = ? FOR SHARE", actor) ||
                    !exists(db, role, username, Role.API_SUBMISSION, sh.getContext()))) throw MobileSite.roleRequired();
            if (ids.isEmpty()) return editable;
            boolean admin = exists(db, role, username, "admin", sh.getContext());
            boolean orgAdmin = !admin && exists(db, role, username, Organization.ROLE_MANAGER, sh.getContext());
            for (String id : ids) {
                if (importing && !exists(db,
                        "SELECT 1 FROM \"MARKEDINDIVIDUAL\" WHERE \"INDIVIDUALID\" = ? FOR UPDATE", id))
                    throw unavailable();
                if (admin || canEditProfile(db, id, username, actor, orgAdmin, share)) editable.add(id);
            }
            return editable;
        } catch (SQLException ex) {
            throw new SubmissionException(503, "MOBILE_LOCK_UNAVAILABLE", "Wildbook could not check profile access");
        } finally { connection.close(); }
    }

    // Collaboration.canUserPartiallyEditMarkedIndividual requires one existing encounter
    // owned by the actor or an edit collaborator (including an orgAdmin in the same org).
    // Lock the qualifying rows during import so a concurrent revocation cannot slip past
    // the check. View-only collaborations, public encounters and location roles don't suffice.
    private static boolean canEditProfile(Connection db, String id, String username, String actor,
            boolean orgAdmin, String share) throws SQLException {
        String refs = "SELECT 1 FROM \"MARKEDINDIVIDUAL_ENCOUNTERS\" me JOIN \"ENCOUNTER\" e " +
            "ON me.\"CATALOGNUMBER_EID\" = e.\"CATALOGNUMBER\" ";
        String where = "WHERE me.\"INDIVIDUALID_OID\" = ? AND e.\"SUBMITTERID\" NOT IN ('public', 'N/A', '') ";
        String limit = " LIMIT 1" + share;
        if (exists(db, refs + where + "AND e.\"SUBMITTERID\" = ?" + limit, id, username)) return true;
        if (exists(db, refs + "JOIN \"COLLABORATIONS\" c ON " +
                "((c.\"USERNAME1\" = ? AND c.\"USERNAME2\" = e.\"SUBMITTERID\") OR " +
                "(c.\"USERNAME2\" = ? AND c.\"USERNAME1\" = e.\"SUBMITTERID\")) " +
                where + "AND c.\"STATE\" = ?" + limit, username, username, id, Collaboration.STATE_EDIT_PRIV)) return true;
        return orgAdmin && exists(db, refs + "JOIN \"USERS\" u ON u.\"USERNAME\" = e.\"SUBMITTERID\" " +
            "JOIN \"ORGANIZATION_MEMBERS\" theirs ON theirs.\"USER_ID\" = u.\"UUID\" " +
            "JOIN \"ORGANIZATION_MEMBERS\" mine ON mine.\"ORGANIZATION_ID\" = theirs.\"ORGANIZATION_ID\" " +
            where + "AND mine.\"USER_ID\" = ?" + limit, id, actor);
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
        String proposal = proposals.get(row);
        boolean identified = !"unknown".equals(animal.getString("decision"));
        if (!row.equals(receipt.opt("clientRowId")) || enc.getIndividual() != null ||
                !MobileSite.INITIAL_STATE.equals(enc.getState()) || !input.get("username").equals(enc.getSubmitterID()) ||
                !input.get("taxonomy").equals(enc.getTaxonomyString()) || enc.getAnnotations().size() != 1 ||
                !input.get("featureClass").equals(enc.getAnnotations().get(0).getIAClass()) ||
                (target != null && proposal != null) || identified != (target != null || proposal != null))
            throw new IllegalStateException("Inconsistent mobile import");
        if (target != null) {
            target.setSkipAutoIndexing(true);
            target.addEncounter(enc);
            enc.setIndividual(target);
            enc.setMatchedBy("Wildbook Mobile (" + animal.getString("decision") + ")");
            receipt.getJSONArray("individualIds").put(target.getId());
        } else if (proposal != null) {
            enc.addComments(proposal);
        }
        receipt.put("linked", target != null).put("proposed", proposal != null).put("stateAtImport", enc.getState())
            .put("submitterAtImport", enc.getSubmitterID());
    }
}
