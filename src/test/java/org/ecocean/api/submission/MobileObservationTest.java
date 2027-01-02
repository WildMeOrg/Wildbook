package org.ecocean.api.submission;

import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MobileObservationTest {
    static String uuid() { return UUID.randomUUID().toString(); }
    static final MobileSite SITE = new MobileSite("https://example.org", uuid());
    static final String OWNER = uuid(), RELEASE = uuid(), PACK = "pk-" + uuid(), SHA = "a".repeat(64);

    static JSONObject release() {
        return new JSONObject().put("jobId", RELEASE).put("packId", PACK).put("archiveSha256", SHA)
            .put("instanceUrl", SITE.instance).put("publication", new JSONObject().put("code","ABCDEFGH")).put("status", "ready")
            .put("taxonomy","Giraffa giraffa giraffa").put("featureClass", "giraffe_whole");
    }

    static JSONObject animal(int x) {
        return new JSONObject().put("clientRowId", uuid()).put("decision", "unknown")
            .put("boxSource", "manual").put("box", new JSONArray().put(x).put(0).put(20).put(20));
    }

    static JSONObject input() {
        return new JSONObject().put("mobileProtocol", 1).put("installationId", SITE.installation)
            .put("instanceUrl", SITE.instance).put("ownerId", OWNER).put("username", "field")
            .put("packId", PACK).put("packVersion", RELEASE).put("artifactSha256", SHA)
            .put("photoSha256", SHA).put("observationId", uuid()).put("appVersion", "1.0")
            .put("date", "2025-01-05").put("locationId","area-1").put("notes","Alongside another giraffe")
            .put("taxonomy", "Giraffa giraffa giraffa").put("featureClass", "giraffe_whole")
            .put("animals", new JSONArray().put(animal(0)).put(animal(22)));
    }

    @Test void proposalNeverUsesAPrivateLookupOrAnUnsafeName() {
        String id = uuid(), key = org.ecocean.export.MobilePackJobs.scopedIdentity(SITE.instance,id);
        JSONObject job = release().put("mobileMembers",new JSONObject().put(key,id));
        String legacy = MobileLinks.proposal(job, id);
        assertTrue(legacy.contains(key));
        assertTrue(legacy.contains(RELEASE));
        assertFalse(legacy.contains(id));
        for (String name : new String[]{"",key,id,"a\u202Eb","a\nb","x".repeat(257)}) {
            job.put("mobileNames",new JSONObject().put(key,name));
            assertEquals(legacy,MobileLinks.proposal(job,id));
        }
        job.put("mobileNames",new JSONObject().put(key,"Gerry & <kin>"));
        assertTrue(MobileLinks.proposal(job,id).contains("Gerry &amp; &lt;kin&gt;"));
    }

    @Test void oneSightingWithTwoAnimalsAndNoHiddenLocation() {
        JSONObject in = input();
        JSONArray rows = MobileObservation.rows(in, release());
        assertEquals(2, rows.length());
        JSONObject f = rows.getJSONObject(0).getJSONObject("fields");
        assertEquals("giraffa giraffa", f.getString("Encounter.specificEpithet"));
        assertEquals("0,0,20,20", f.getString("Encounter.mediaAsset0.bbox"));
        assertEquals("photo.jpg", f.getString("Encounter.mediaAsset0"));
        assertEquals(f.get("Encounter.sightingID"),rows.getJSONObject(1).getJSONObject("fields").get("Encounter.sightingID"));
        for (String key : f.keySet()) assertTrue(SubmissionValidator.supported(key), key);
        assertFalse(f.has("Encounter.groupKey"));
        assertFalse(f.has("Encounter.decimalLatitude"));
        assertFalse(f.has("Encounter.hour"));
    }

    @Test void neverAcceptsOwnershipStateOrRawIdentities() {
        for (String extra : new String[]{"onBehalfOf","submitterID","state","individualID","user"}) {
            JSONObject in = input().put(extra,"unexpected");
            assertThrows(SubmissionException.class, () -> MobileObservation.rows(in, release()));
        }
        JSONObject in = input();
        JSONObject animal = in.getJSONArray("animals").getJSONObject(0);
        for (String id : new String[]{uuid(), "FIELD-1", "Giraffe A"}) {
            animal.put("decision", "manual").put("individual", id);
            assertThrows(SubmissionException.class, () -> MobileObservation.rows(in, release()));
        }
    }

    @Test void ordinarySubmissionCannotImpersonateTheMobileChannel() {
        JSONObject envelope = MobileObservation.normalized(input());
        assertEquals(400, assertThrows(SubmissionException.class, () -> SubmissionJson.create(envelope)).status);
        envelope.remove("mobile");
        JSONObject accepted = SubmissionJson.create(envelope);
        var integration = new org.ecocean.submission.Submission(uuid(),"context0",OWNER,"key","hash",
            accepted.toString(),1,2);
        assertNull(MobileObservation.evidence(integration));
        JSONObject update = new JSONObject().put("rows",MobileObservation.rows(input(),release()));
        assertNotNull(SubmissionJson.rows(update));
        update.put("mobile",input());
        assertEquals(400, assertThrows(SubmissionException.class, () -> SubmissionJson.rows(update)).status);
    }

    @Test void legacyBoxedJobsStillRequestExtractionWithoutMobileEvidence() {
        var draft = new org.ecocean.submission.Submission(uuid(),"context0",OWNER,"key","hash",null,1,2);
        draft.boxed(true);
        assertTrue(draft.requestsAi());
    }

    @Test void olderMobileAcceptancesHaveAStablePublicAlias() {
        JSONObject envelope = MobileObservation.normalized(input()).put("mobileAttempt", uuid());
        var draft = new org.ecocean.submission.Submission(uuid(), "context0", OWNER, "key", "hash",
            envelope.toString(), 1, 2);
        String task = uuid();
        JSONObject older = new JSONObject().put("operationId", task).put("importTaskId", task).put("state", "queued");
        draft.queue(task, "key", "hash", older.toString());
        for (JSONObject response : new JSONObject[]{draft.mobileAcceptance(), draft.json(false)}) {
            assertEquals(draft.getId(), response.getString("operationId"));
            assertFalse(response.toString().contains(task));
        }
        assertEquals(task, draft.getJobId());
        assertTrue(older.similar(new JSONObject(draft.getAcceptedJson())));
    }

    @Test void onlyTheVerifiedJobMatches() {
        for (String key : new String[]{"packId","archiveSha256","instanceUrl","jobId","status","publication"}) {
            JSONObject bad = release(); bad.remove(key);
            assertThrows(SubmissionException.class, () -> MobileObservation.checkJob(SITE, PACK, RELEASE, SHA, bad));
        }
        assertNotNull(MobileObservation.checkJob(SITE, PACK, RELEASE, SHA, release()));
        JSONObject profile = MobileObservation.profile(release().put("mobileMembers",new JSONObject().put("a","private"))
            .put("mobileNames",new JSONObject().put("a","Published name")));
        assertFalse(profile.has("mobileNames"));
        assertTrue(profile.getBoolean("canLink"));
        assertFalse(profile.has("mobileMembers"));
    }

    @Test void rejectInvalidCalendarValuesAndPreserveDetectorConfidenceAsEvidenceOnly() {
        for (String date : new String[]{"0000","2025-00","2025-02-29","2024-06-31"}) {
            assertThrows(SubmissionException.class, () -> MobileObservation.rows(input().put("date",date), release()));
        }
        assertThrows(SubmissionException.class, () -> MobileObservation.rows(input().put("time","24:00"), release()));
        JSONObject in = input().put("date","2024-02-29").put("time","23:59").put("utcOffsetMinutes",-420);
        in.getJSONArray("animals").getJSONObject(0).put("boxSource","detector").put("confidence",0.92);
        JSONObject fields = MobileObservation.rows(in,release()).getJSONObject(0).getJSONObject("fields");
        assertFalse(fields.has("Encounter.quality0"));
        assertEquals(59, fields.getInt("Encounter.minutes"));
    }
}
