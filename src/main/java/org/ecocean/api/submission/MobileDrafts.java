package org.ecocean.api.submission;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.ecocean.auth.FreshObjects;
import org.ecocean.servlet.importer.ImportTask;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.submission.Submission;
import org.json.JSONArray;
import org.json.JSONObject;

/** Owner-only views. A unique retained reservation prevents replay beyond staging expiry. */
public final class MobileDrafts extends SubmissionJobs {
    private final MobileSite site;

    public MobileDrafts(MobileSite site) { this(site, () -> new Shepherd(MobileSite.CONTEXT)); }
    MobileDrafts(MobileSite site, Supplier<Shepherd> factory) { super(factory); this.site = site; }

    @Override protected boolean visibleChannel(Submission draft, String ownerId) {
        JSONObject mobile = MobileObservation.evidence(draft);
        return mobile != null && draft.getOwnerId().equals(ownerId) &&
            site.installation.equals(mobile.opt("installationId")) && site.instance.equals(mobile.opt("instanceUrl"));
    }

    // No username or client-selected operation key in this constraint. Another user or device
    // cannot start a second lineage for the same observation in this database.
    static String reservation(String context, String observation, String predecessor) {
        return SubmissionJson.hash(new JSONArray().put("mobile").put(context).put(observation).put(predecessor).toString());
    }

    // For internal callers. The HTTP route always preserves the request bytes.
    @Override public JSONObject create(String context, String ownerId, String key, JSONObject input) {
        if (!MobileSite.CONTEXT.equals(context)) throw conflict();
        return createMobile(ownerId, key, SubmissionJson.canonical(input).getBytes(StandardCharsets.UTF_8));
    }

    // Pin the exact UTF-8 the phone saved. Java and JavaScript can serialize
    // the same Unicode and decimal numbers differently. A lost response must
    // still be verifiable by the phone after a read-only lookup.
    public JSONObject createMobile(String ownerId, String key, byte[] bytes) {
        JSONObject input = SubmissionJson.parse(bytes);
        return reserve(ownerId, key, input, SubmissionJson.hash(new String(bytes, StandardCharsets.UTF_8)), false);
    }

    /** Only on explicit cancellation of a create with an unknown outcome. Never store the
        photo, decisions or location. If creation won the race, return its real state instead. */
    public JSONObject withdraw(String ownerId, String key, JSONObject request) {
        SubmissionJson.keys(request, "observationId", "previousId", "requestSha256");
        String hash = SubmissionJson.requiredString(request, "requestSha256", 64);
        if (!hash.matches("[0-9a-f]{64}")) throw MobileObservation.invalid();
        JSONObject input = new JSONObject(request.toString());
        input.remove("requestSha256");
        input.put("instanceUrl", site.instance).put("installationId", site.installation);
        return reserve(ownerId, key, input, hash, true);
    }

    private JSONObject reserve(String ownerId, String key, JSONObject input, String wireHash, boolean withdraw) {
        String context = MobileSite.CONTEXT;
        String observation = MobileObservation.uuid(input.optString("observationId"));
        String previous = input.has("previousId") ? MobileObservation.uuid(input.optString("previousId")) : "";
        MobileObservation.uuid(key);
        JSONObject envelope = MobileObservation.normalized(input).put("mobileAttempt", key).put("requestSha256", wireHash);
        if (withdraw) envelope.put("withdrawn", true);
        String keyHash = reservation(context, observation, previous);
        String hash = SubmissionJson.hash(SubmissionJson.canonical(envelope));
        Shepherd sh = open();
        try {
            lock(sh, "owner:" + context + ":" + ownerId);
            lock(sh, "mobile:" + context + ":" + observation);
            Submission existing = find(sh, "createKeyHash == :key", keyHash);
            if (existing != null) {
                if (!visibleChannel(existing, ownerId)) throw conflict();
                if (withdraw) {
                    JSONObject prior = new JSONObject(existing.getCreateJson());
                    if (!wireHash.equals(prior.opt("requestSha256")) || !key.equals(prior.opt("mobileAttempt")))
                        throw conflict();
                } else if (!hash.equals(existing.getCreateHash())) throw conflict();
                return existing.json(false);
            }
            if (!previous.isEmpty()) {
                lock(sh, "submission:" + previous);
                Submission parent = owned(sh, context, ownerId, previous, false);
                if (!observation.equals(MobileObservation.evidence(parent).getString("observationId")) ||
                        !Set.of("cancelled", "expired", "failed").contains(parent.effectiveState()) ||
                        parent.getResultJson() != null) throw conflict();
                if ("failed".equals(parent.getState())) requireDefiniteFailure(sh, parent);
                else if (parent.getJobId() != null) throw conflict();
            }
            checkQuota(sh, context, ownerId);
            long now = System.currentTimeMillis();
            Submission draft = new Submission(UUID.randomUUID().toString(), context, ownerId, keyHash,
                hash, SubmissionJson.canonical(envelope), now, now + SubmissionPolicy.DRAFT_TTL_MILLIS);
            if (withdraw) {
                MobileSite.human(sh, ownerId);
                if (!SubmissionPolicy.enrolled(sh, ownerId)) throw MobileSite.roleRequired();
                draft.cancel();
            } else {
                JSONObject release = MobileObservation.check(site, ownerId, input, sh);
                JSONArray rows = MobileObservation.rows(input, release);
                MobileLinks.resolve(input, release, sh, false);
                draft.replaceRows(SubmissionJson.canonical(rows));
            }
            sh.getPM().makePersistent(draft);
            JSONObject response = draft.json(false);
            commit(sh);
            return response;
        } finally { sh.rollbackAndClose(); }
    }

    // Only a definite refusal (or an operator-confirmed rollback) completes a
    // failed Submission. Keep that proof even if the empty ImportTask is deleted.
    private static void requireDefiniteFailure(Shepherd sh, Submission parent) {
        if (parent.getCompletedAt() <= 0 || parent.getJobId() == null || parent.getJobId().isBlank() ||
                parent.getErrorCode() == null || parent.getErrorCode().isBlank())
            throw conflict();
        // If the task still exists it must agree. Bypass caches and propagate lookup errors.
        ImportTask task = FreshObjects.load(sh.getPM(), ImportTask.class, "id == :id", parent.getJobId());
        if (task != null && (!"failed".equals(task.getStatus()) || task.getEncounters() == null ||
                !task.getEncounters().isEmpty())) throw conflict();
    }

    /** Recover a lost create response without turning a read into a write. */
    public JSONObject lookup(String owner, String observation, String previous, String attempt) {
        String key = reservation(MobileSite.CONTEXT, MobileObservation.uuid(observation),
            previous == null ? "" : MobileObservation.uuid(previous));
        MobileObservation.uuid(attempt);
        Shepherd sh = open();
        try {
            Submission s = find(sh, "createKeyHash == :key", key);
            if (s == null || !visibleChannel(s, owner))
                throw new SubmissionException(404, "NOT_FOUND", "Submission not found");
            if (!attempt.equals(new JSONObject(s.getCreateJson()).opt("mobileAttempt"))) throw conflict();
            return s.json(false);
        } finally { sh.rollbackAndClose(); }
    }

    static SubmissionException conflict() {
        return new SubmissionException(409, "OBSERVATION_CONFLICT", "Check the original observation before retrying");
    }

    @Override public JSONObject replaceRows(String context, String actor, String id, boolean admin, long rev, JSONObject rows) {
        throw conflict();
    }

    /** Check the immutable payload again after transfer. Later import reuses this exact check. */
    static JSONObject checkedRelease(Submission draft, Shepherd sh) {
        JSONObject input = MobileObservation.evidence(draft);
        String hash = SubmissionJson.hash(SubmissionJson.canonical(new JSONObject(draft.getCreateJson())));
        JSONObject job = MobileObservation.check(MobileSite.config(), draft.getOwnerId(), input, sh);
        if (!hash.equals(draft.getCreateHash()) || !"import-only".equals(draft.getProcessingMode()) ||
                !SubmissionJson.canonical(MobileObservation.rows(input, job)).equals(draft.getRowsJson()))
            throw conflict();
        JSONArray files = new JSONArray(draft.getFilesJson());
        if (files.length() != 1) throw MobileObservation.invalid();
        MobileObservation.requirePhoto(input, files.getJSONObject(0));
        return job;
    }
}
