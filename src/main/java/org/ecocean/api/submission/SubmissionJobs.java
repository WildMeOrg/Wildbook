package org.ecocean.api.submission;

import java.util.*;
import java.util.function.Supplier;
import javax.jdo.Query;
import org.ecocean.*;
import org.ecocean.servlet.importer.ImportTask;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.submission.Submission;
import org.json.*;

/** Durable queue, one installation-wide active writer, no automatic uncertain replay. */
public class SubmissionJobs extends SubmissionStore {
    public SubmissionJobs(String context) { super(context); }
    public SubmissionJobs(Supplier<Shepherd> shepherds) { super(shepherds); }
    public JSONObject enqueue(String context, String actor, String id, boolean admin, long revision, String key, JSONObject input) {
        SubmissionJson.keys(input, "validationId");
        String validation = SubmissionJson.requiredString(input, "validationId", 36);
        if (!Util.isUUID(validation) || key == null || key.isEmpty() || key.length() > 128)
            throw new SubmissionException(400, "BAD_REQUEST", "Valid validationId and Idempotency-Key required");
        String keyHash = SubmissionJson.hash(new JSONArray().put(context).put(actor).put(id).put(key).toString());
        String hash = SubmissionJson.hash(SubmissionJson.canonical(input) + ":" + revision);
        Shepherd sh = open();
        try {
            lock(sh, "submission:" + id);
            Submission draft = owned(sh, context, actor, id, admin);
            boolean mobile = MobileObservation.evidence(draft) != null;
            if (draft.getJobId() != null) {
                if (!keyHash.equals(draft.getCommitKeyHash())) throw new SubmissionException(409, "ALREADY_COMMITTED", "Submission already has an accepted execution");
                if (!hash.equals(draft.getCommitHash())) throw new SubmissionException(409, "IDEMPOTENCY_KEY_REUSED", "Commit key was used with different input");
                return mobile ? draft.mobileAcceptance() : new JSONObject(draft.getAcceptedJson());
            }
            if (mobile) MobileObservation.uuid(key);
            if (!SubmissionPolicy.commitEnabled(context)) throw new SubmissionException(503, "CAPABILITY_UNAVAILABLE", "Commit is disabled");
            editable(draft); checkRevision(draft, revision);
            if (draft.getValidationJson() != null) {
                JSONObject lastValidation = new JSONObject(draft.getValidationJson());
                if (validation.equals(lastValidation.optString("id")) && !lastValidation.optBoolean("valid", false))
                    throw new SubmissionException(422, "VALIDATION_INVALID", "Validation contains errors");
            }
            if (!"validated".equals(draft.getState()) || draft.getValidationJson() == null
                    || !validation.equals(new JSONObject(draft.getValidationJson()).getString("id")))
                throw new SubmissionException(409, "VALIDATION_STALE", "Validate the current revision before commit");
            JSONObject approved = new JSONObject(draft.getValidationJson());
            String configDigest = SubmissionJson.hash(SubmissionJson.canonical(SubmissionValidator.configuration(context)));
            if (!configDigest.equals(approved.optString("configDigest"))) throw new SubmissionException(409, "VALIDATION_STALE", "Configuration changed; validate again");
            lock(sh, "owner-jobs:" + context + ":" + draft.getOwnerId());
            Query<?> jobs = sh.getPM().newQuery(Submission.class,
                "context == :ctx && ownerId == :owner && (state == 'queued' || state == 'importing' || state == 'needs_reconciliation')");
            try {
                jobs.setResult("count(this)");
                if (((Number)jobs.execute(context, draft.getOwnerId())).longValue() > 0)
                    throw new SubmissionException(429, "LIMIT_EXCEEDED", "One active job per owner; reconcile existing work first");
            } finally { jobs.closeAll(); }
            if (mobile) MobileLinks.verify(draft, approved, sh, false);
            User owner = sh.getUserByUUID(draft.getOwnerId());
            if (owner == null || (!mobile && !SubmissionPolicy.enrolled(context, draft.getOwnerId()))) throw new SubmissionException(403, "ACCESS_DENIED", "Owner is not eligible");
            // the named collector must still resolve to the approved one; a member owns the import
            User creator = owner;
            if (SubmissionAttribution.requested(draft) != null) {
                JSONObject collector = SubmissionAttribution.resolve(sh, draft);
                JSONObject approvedOwner = approved.optJSONObject("effectiveOwner");
                if (collector == null || approvedOwner == null
                        || !SubmissionJson.canonical(collector).equals(SubmissionJson.canonical(approvedOwner)))
                    throw new SubmissionException(409, "VALIDATION_STALE", "The named collector changed; validate again");
                if (!collector.isNull("userId")) {
                    creator = sh.getUserByUUID(collector.getString("userId"));
                    if (creator == null) throw new SubmissionException(409, "VALIDATION_STALE", "The named collector changed; validate again");
                }
            }
            String job = UUID.randomUUID().toString();
            JSONObject accepted = new JSONObject().put("submissionId", id)
                .put("operationId", mobile ? UUID.randomUUID().toString() : job)
                .put("revision", revision).put("acceptedRevision", revision).put("state", "queued")
                .put("statusUrl", (mobile ? MobileSite.API : "/api/v3/submissions") + "/" + id);
            if (!mobile) accepted.put("importTaskId", job);
            // bulk-import boxes (spec 4.9): a boxed draft never detects; its boxes are extracted and identified unless import-only
            boolean boxed = hasBoxes(approved.optJSONArray("normalizedRows"));
            draft.boxed(boxed);
            ImportTask task = new ImportTask(creator, job); task.setStatus("queued"); task.setProcessingProgress(0.0D);
            task.setEncounters(new ArrayList<>()); // readable and deletable before (or without) an import
            task.setPassedParameters(new JSONObject().put("submissionId", id).put("processing", draft.getProcessingMode())
                .put("skipDetection", !draft.requestsIdentification() || boxed).put("skipIdentification", !draft.requestsIdentification())
                .put(ImportTask.PARAM_ANNOTATIONS_IMPORTED, boxed));
            sh.getPM().makePersistent(task);
            draft.queue(job, keyHash, hash, accepted.toString()); commit(sh); return accepted;
        } finally { sh.rollbackAndClose(); }
    }
    /** Bulk-import boxes: any approved row holding a non-empty Encounter.mediaAsset{N}.bbox value. Null-safe (older reports). */
    static boolean hasBoxes(JSONArray normalizedRows) {
        if (normalizedRows == null) return false;
        for (int i = 0; i < normalizedRows.length(); i++) {
            JSONObject row = normalizedRows.optJSONObject(i);
            JSONObject fields = row == null ? null : row.optJSONObject("fields");
            if (fields == null) continue;
            for (String name : fields.keySet()) {
                String prefix;
                try { prefix = org.ecocean.api.bulk.BulkValidator.indexPrefixValue(name); }
                catch (org.ecocean.api.bulk.BulkValidatorException unknown) { continue; }
                Object value = fields.opt(name);
                if ("Encounter.mediaAsset.bbox".equals(prefix) && value instanceof String && !((String)value).isEmpty()) return true;
            }
        }
        return false;
    }
    public String claimNext(String context) {
        Shepherd sh = open();
        try {
            lock(sh, "submission-worker:" + context);
            Query<?> active = sh.getPM().newQuery(Submission.class, "context == :ctx && state == 'importing'");
            try { active.setResult("count(this)"); if (((Number)active.execute(context)).longValue() > 0) return null; }
            finally { active.closeAll(); }
            Query<?> query = sh.getPM().newQuery(Submission.class, "context == :ctx && state == 'queued'");
            try {
                query.setOrdering("createdAt ascending"); query.setRange(0, 1); query.setIgnoreCache(true);
                List<?> rows = (List<?>)query.execute(context); if (rows.isEmpty()) return null;
                Submission draft = (Submission)rows.get(0); sh.getPM().refresh(draft); draft.claim();
                String id = draft.getId(); commit(sh); return id;
            } finally { query.closeAll(); }
        } finally { sh.rollbackAndClose(); }
    }
    @FunctionalInterface public interface Execution { JSONObject run(Submission draft, Shepherd sh) throws Exception; }

    private static final long[] MOBILE_RETRY_DELAYS_MS = { 250, 1000 };

    public void execute(String context, String id, Execution execution) {
        // Keep the claim because the phone cannot move from importing back to queued.
        // Release the transaction and its locks before waiting. A crash still leaves
        // the ordinary stale claim for reconciliation, never a replayable queue entry.
        for (int retry = 0; ; retry++) {
            String refusal = executeAttempt(context, id, execution);
            if (refusal == null) return;
            if (retry == MOBILE_RETRY_DELAYS_MS.length) {
                fail(context, id, refusal, false);
                return;
            }
            try {
                Thread.sleep(MOBILE_RETRY_DELAYS_MS[retry]);
            } catch (InterruptedException stop) {
                try { fail(context, id, refusal, false); }
                finally { Thread.currentThread().interrupt(); }
                return;
            }
        }
    }

    /** Returns a code only for a temporary mobile refusal before any media or record writes. */
    private String executeAttempt(String context, String id, Execution execution) {
        Shepherd sh = open();
        boolean attempted = false, started = false, mobile = false;
        try {
            lock(sh, "submission:" + id);
            Submission draft = find(sh, "id == :id", id);
            if (draft == null || !context.equals(draft.getContext()) || !"importing".equals(draft.getState())) return null;
            started = true;
            mobile = MobileObservation.evidence(draft) != null;
            JSONObject result = execution.run(draft, sh);
            draft.imported(result.toString());
            attempted = true;
            try { commit(sh); }
            finally {
                // A lost acknowledgement may still mean the commit succeeded.
                if (mobile) MobileLinks.evictIndividuals(sh, id, result);
            }
        } catch (Exception ex) {
            sh.rollbackAndClose(); sh = null;
            if (!started) throw new SubmissionException(503, "CAPABILITY_UNAVAILABLE", "Execution claim unavailable; inspect status before retrying");
            // Re-read after rollback/acknowledgment failure. A durable imported row wins.
            if (!attempted && ex instanceof SubmissionImporter.PreImportRejection) {
                SubmissionException refusal = (SubmissionException)ex;
                // Honor the operator's off switch immediately.
                if (mobile && refusal.status == 503 && !"MOBILE_UNAVAILABLE".equals(refusal.code))
                    return refusal.code;
                fail(context, id, refusal.code, false);
            } else {
                fail(context, id, attempted ? "COMMIT_OUTCOME_UNCERTAIN" : "IMPORT_FAILED", true);
            }
        } finally { if (sh != null) sh.rollbackAndClose(); }
        return null;
    }
    private void fail(String context, String id, String code, boolean uncertain) {
        Shepherd sh = open();
        try {
            lock(sh, "submission:" + id); Submission draft = find(sh, "id == :id", id);
            if (draft != null && context.equals(draft.getContext()) && "importing".equals(draft.getState())) {
                draft.fail(code, uncertain); ImportTask task = sh.getImportTask(draft.getJobId());
                if (task != null) task.setStatus(uncertain ? "needs_reconciliation" : "failed"); commit(sh);
            }
        } finally { sh.rollbackAndClose(); }
    }
    public JSONObject results(String context, String actor, String id, boolean admin, int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 200) throw new SubmissionException(400, "BAD_REQUEST", "Invalid result page");
        Shepherd sh = open();
        try {
            Submission draft = owned(sh, context, actor, id, admin);
            JSONArray all = draft.getResultJson() == null ? new JSONArray() : new JSONObject(draft.getResultJson()).getJSONArray("rows");
            User user = sh.getUserByUUID(actor);
            boolean mobile = MobileObservation.evidence(draft) != null;
            boolean receipt = SubmissionAttribution.requested(draft) != null && actor.equals(draft.getOwnerId());
            JSONArray rows = new JSONArray();
            for (int i = offset; i < Math.min(all.length(), (long)offset + limit); i++) {
                // the account that sent an attributed submission keeps its receipt of the IDs it created
                JSONObject row = all.getJSONObject(i);
                boolean visible = !mobile && (admin || receipt);
                if (!visible && user != null) {
                    visible = true; JSONArray ids = row.getJSONArray("encounterIds");
                    for (int n = 0; n < ids.length(); n++) {
                        Encounter enc = sh.getEncounter(ids.getString(n));
                        if (enc == null || !(mobile ? enc.canUserView(user, sh) :
                                org.ecocean.security.Collaboration.canUserAccessEncounter(enc, user.getUsername(), sh))) {
                            visible = false;
                            break;
                        }
                    }
                }
                if (visible && mobile) {
                    // Allowlist the receipt. In particular, never return internal individual IDs.
                    rows.put(new JSONObject().put("clientRowId", row.getString("clientRowId"))
                        .put("encounterIds", row.getJSONArray("encounterIds"))
                        .put("linked", row.getBoolean("linked")).put("proposed", row.optBoolean("proposed", false))
                        .put("stateAtImport", row.getString("stateAtImport"))
                        .put("submitterAtImport", row.getString("submitterAtImport")));
                } else if (visible) rows.put(row);
            }
            JSONObject result = new JSONObject().put("submissionId", id).put("state", draft.effectiveState()).put("rows", rows)
                .put("indexing", new JSONObject().put("state", draft.getPhase()).put("message", "unknown means dispatched; completion is not acknowledged"))
                .put("derivatives", new JSONObject().put("state", draft.getDerivatives()))
                .put("detection", draft.detectionPhase()).put("identification", draft.identificationPhase())
                .put("errors", draft.getErrorCode() == null ? new JSONArray() : new JSONArray().put(new JSONObject().put("code", draft.getErrorCode()).put("message", draft.getErrorMessage())));
            if (mobile) result.put("omittedRows", Math.max(0, Math.min(limit, all.length() - offset)) - rows.length());
            if ((long)offset + limit < all.length()) result.put("nextCursor", String.valueOf(offset + limit));
            if (!mobile && draft.getJobId() != null) result.put("links", new JSONObject().put("importTask", "/react/bulk-import-task?id=" + draft.getJobId()));
            return result;
        } finally { sh.rollbackAndClose(); }
    }
    public List<String> pendingPostprocessing(String context) {
        Shepherd sh = open();
        try {
            Query<?> query = sh.getPM().newQuery(Submission.class, "context == :ctx && state == 'imported' && (derivatives == 'pending' || (derivatives == 'complete' && phase == 'pending'))");
            try {
                query.setResult("id"); query.setOrdering("createdAt ascending"); query.setRange(0, 10);
                return new ArrayList<>((List<String>)query.execute(context));
            } finally { query.closeAll(); }
        } finally { sh.rollbackAndClose(); }
    }
    public List<String> replayBatch(String context, long startup, String after) {
        Shepherd sh = open();
        try {
            Query<?> query = sh.getPM().newQuery(Submission.class,
                "context == :ctx && state == 'imported' && derivatives == 'complete' && phase == 'unknown' && createdAt <= :startup && id > :after");
            try {
                query.setResult("id"); query.setOrdering("id ascending"); query.setRange(0, 5);
                return new ArrayList<>((List<String>)query.execute(context, startup, after));
            } finally { query.closeAll(); }
        } finally { sh.rollbackAndClose(); }
    }
    public boolean postprocess(String context, String id) throws Exception {
        boolean generate = false;
        Shepherd sh = open();
        try {
            lock(sh, "submission:" + id); Submission draft = find(sh, "id == :id", id);
            if (draft == null || !context.equals(draft.getContext()) || !"imported".equals(draft.getState())) return false;
            if ("pending".equals(draft.getDerivatives())) { draft.derivatives("running"); commit(sh); generate = true; }
            else if (!"complete".equals(draft.getDerivatives())) return false;
        } finally { sh.rollbackAndClose(); }
        if (generate) {
            sh = open();
            try {
                lock(sh, "submission:" + id); Submission draft = find(sh, "id == :id", id);
                if (!"running".equals(draft.getDerivatives())) return false;
                JSONArray ids = new JSONObject(draft.getResultJson()).getJSONObject("records").getJSONArray("mediaAssets");
                for (int i = 0; i < ids.length(); i++) {
                    org.ecocean.media.MediaAsset parent = sh.getMediaAsset(String.valueOf(ids.getInt(i)));
                    if (parent == null || parent.getStore() == null) throw new IllegalStateException("Missing imported media");
                    for (String type : parent.getStore().standardChildTypes()) {
                        org.ecocean.media.MediaAsset child = parent.updateChild(type);
                        if (child == null) throw new IllegalStateException("Derivative unavailable");
                        child.setSkipAutoIndexing(true); sh.getPM().makePersistent(child);
                    }
                }
                draft.derivatives("complete"); commit(sh);
            } finally { sh.rollbackAndClose(); }
        }
        // Queue only committed objects. The durable intent remains replayable after process restart.
        sh = open();
        try {
            lock(sh, "submission:" + id); Submission draft = find(sh, "id == :id", id);
            if (!"complete".equals(draft.getDerivatives())) return false;
            IndexingManager indexing = IndexingManagerFactory.getIndexingManager();
            if (indexing == null) throw new IllegalStateException("Indexing unavailable");
            JSONObject records = new JSONObject(draft.getResultJson()).getJSONObject("records");
            JSONArray encounters = records.getJSONArray("encounters");
            boolean mobile = MobileObservation.evidence(draft) != null;
            for (int i = 0; i < encounters.length(); i++) {
                Encounter enc = sh.getEncounter(encounters.getString(i));
                if (enc == null) continue;
                indexing.addIndexingQueueEntry(enc, false);
                if (mobile && enc.getIndividual() != null)
                    indexing.addIndexingQueueEntry(enc.getIndividual(), false);
                if (enc.getAnnotations() != null) for (Annotation ann : enc.getAnnotations()) indexing.addIndexingQueueEntry(ann, false);
            }
            JSONArray sightings = records.getJSONArray("sightings");
            for (int i = 0; i < sightings.length(); i++) {
                Occurrence occ = sh.getOccurrence(sightings.getString(i)); if (occ != null) indexing.addIndexingQueueEntry(occ, false);
            }
            draft.phase("unknown"); commit(sh); return true; // dispatched; no completion acknowledgment API exists
        } finally { sh.rollbackAndClose(); }
    }
    /** A stale claim is held, never rerun. Taking its lock fences a delayed worker. */
    public void reconcileStaleClaims(String context) {
        Shepherd sh = open();
        try {
            Query<?> query = sh.getPM().newQuery(Submission.class,
                "context == :ctx && ((state == 'importing' && workStartedAt < :cutoff) || (state == 'imported' && derivatives == 'running' && derivativesStartedAt < :cutoff))");
            List<String> ids;
            try { query.setResult("id"); query.setRange(0, 20); ids = new ArrayList<>((List<String>)query.execute(context, System.currentTimeMillis() - 60 * 60 * 1000)); }
            finally { query.closeAll(); }
            for (String id : ids) {
                try { tryLock(sh, "submission:" + id); }
                catch (SubmissionException busy) { continue; }
                Submission draft = find(sh, "id == :id", id);
                if ("importing".equals(draft.getState())) {
                    draft.fail("INTERRUPTED_EXECUTION", true);
                    ImportTask task = sh.getImportTask(draft.getJobId()); if (task != null) task.setStatus("needs_reconciliation");
                }
                else if ("imported".equals(draft.getState()) && "running".equals(draft.getDerivatives())) draft.derivatives("unknown");
            }
            commit(sh);
        } finally { sh.rollbackAndClose(); }
    }

    public void holdFailedIndexing(String context, String id) {
        Shepherd sh = open();
        try {
            lock(sh, "submission:" + id); Submission draft = find(sh, "id == :id", id);
            if (draft != null && context.equals(draft.getContext()) && "imported".equals(draft.getState()) && "complete".equals(draft.getDerivatives())) {
                draft.phase("failed"); commit(sh);
            }
        } finally { sh.rollbackAndClose(); }
    }
    public void cleanup(String context, SubmissionFiles storage) throws java.io.IOException {
        Set<String> retained = new HashSet<>(); long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        String after = "";
        while (true) {
            Shepherd sh = open(); List<Object[]> page;
            try {
                Query<?> query = sh.getPM().newQuery(Submission.class, "context == :ctx && filesJson != '[]' && id > :after");
                try {
                    query.setResult("id, state, expiresAt, filesJson, completedAt"); query.setOrdering("id ascending"); query.setRange(0, 100);
                    page = new ArrayList<>((List<Object[]>)query.execute(context, after));
                } finally { query.closeAll(); }
            } finally { sh.rollbackAndClose(); }
            for (Object[] row : page) {
                if (System.nanoTime() > deadline) { System.err.println("Submission cleanup paused: inventory deadline exceeded; released references remain saved"); return; }
                after = (String)row[0]; String state = (String)row[1]; String files = (String)row[3];
                long completed = ((Number)row[4]).longValue();
                if ("cancelled".equals(state) || (("draft".equals(state) || "validated".equals(state)) && ((Number)row[2]).longValue() <= System.currentTimeMillis())
                        || (("imported".equals(state) || "failed".equals(state)) && completed > 0 && completed < System.currentTimeMillis() - SubmissionPolicy.DRAFT_TTL_MILLIS))
                    files = cleanupReference(context, (String)row[0], files);
                JSONArray manifest = new JSONArray(files);
                for (int i = 0; i < manifest.length(); i++) retained.add(manifest.getJSONObject(i).getString("blob"));
            }
            if (page.size() < 100) { storage.cleanup(retained); return; }
        }
    }
    /** One short transaction per candidate; released references are never scanned again. */
    private String cleanupReference(String context, String id, String fallback) {
        Shepherd sh = open();
        try {
            try { tryLock(sh, "submission:" + id); } catch (SubmissionException busy) { return fallback; }
            Submission draft = find(sh, "id == :id", id);
            if (draft == null || !context.equals(draft.getContext())) return fallback;
            boolean completed = ("imported".equals(draft.getState()) || "failed".equals(draft.getState()))
                && draft.getCompletedAt() > 0 && draft.getCompletedAt() < System.currentTimeMillis() - SubmissionPolicy.DRAFT_TTL_MILLIS;
            if ("cancelled".equals(draft.effectiveState()) || "expired".equals(draft.effectiveState()) || completed) {
                draft.releaseFiles(); commit(sh); return "[]";
            }
            return draft.getFilesJson();
        } finally { sh.rollbackAndClose(); }
    }
}
