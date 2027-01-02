package org.ecocean.api.submission;

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import org.ecocean.CommonConfiguration;
import org.ecocean.User;
import org.ecocean.export.MobilePackJobs;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.submission.Submission;
import org.json.JSONArray;
import org.json.JSONObject;

/** Protocol 1 keeps the evidence and the corresponding rows immutable from draft creation. */
public final class MobileObservation {
    public static final String PHOTO = "photo.jpg";
    private MobileObservation() {}

    public static JSONObject evidence(Submission draft) {
        String json = draft.getCreateJson();
        return json == null ? null : new JSONObject(json).optJSONObject("mobile");
    }

    static String uuid(String value) {
        try {
            if (!UUID.fromString(value).toString().equals(value)) throw invalid();
            return value;
        } catch (IllegalArgumentException | NullPointerException e) { throw invalid(); }
    }

    static SubmissionException invalid() {
        return new SubmissionException(422, "INVALID_MOBILE_OBSERVATION", "Review the observation before submitting");
    }

    private static SubmissionException unknownRelease() {
        return new SubmissionException(422, "RELEASE_UNAVAILABLE", "This Wildbook cannot verify or accept the source pack release");
    }

    public static JSONObject release(MobileSite site, String pack, String version, String sha256) {
        uuid(version);
        String allowed = CommonConfiguration.getApiAccessProperty("mobileSubmissions.releases", MobileSite.CONTEXT);
        if (allowed == null || Arrays.stream(allowed.split(",")).noneMatch(id -> version.equals(id.trim())))
            throw unknownRelease();
        try {
            JSONObject job = MobilePackJobs.read(MobileSite.CONTEXT, version);
            return checkJob(site, pack, version, sha256, job);
        } catch (IOException | org.json.JSONException e) { throw unknownRelease(); }
    }

    static JSONObject checkJob(MobileSite site, String pack, String version, String sha256, JSONObject job) {
        JSONObject published = job.optJSONObject("publication");
        if (pack == null || !pack.matches("pk-[0-9a-f-]{36}") || sha256 == null || !sha256.matches("[0-9a-f]{64}") ||
                !pack.equals(job.opt("packId")) || !version.equals(job.opt("jobId")) ||
                !site.instance.equals(job.opt("instanceUrl")) || !sha256.equals(job.opt("archiveSha256")) ||
                !"ready".equals(job.opt("status")) || published == null ||
                !published.optString("code").matches("[A-Z0-9]{8}") ||
                job.optString("taxonomy").indexOf(' ') < 1 || job.optString("featureClass").isBlank())
            throw unknownRelease();
        return job;
    }

    /** Never send the job, its operator or its private individual IDs to a phone. */
    public static JSONObject profile(JSONObject job) {
        return new JSONObject().put("taxonomy", job.getString("taxonomy")).put("featureClass", job.getString("featureClass"))
            .put("canLink", job.optJSONObject("mobileMembers") != null);
    }

    static JSONObject check(MobileSite site, String ownerId, JSONObject input, Shepherd sh) {
        User owner = MobileSite.human(sh, ownerId);
        if (!SubmissionPolicy.enrolled(sh, ownerId)) throw MobileSite.roleRequired();
        if (!site.instance.equals(input.opt("instanceUrl")) || !site.installation.equals(input.opt("installationId")) ||
                !ownerId.equals(input.opt("ownerId")) || !owner.getUsername().equals(input.opt("username")))
            throw new SubmissionException(409, "ACCOUNT_CHANGED", "Verify the original site and account");
        return release(site, text(input, "packId", 39), text(input, "packVersion", 36), text(input, "artifactSha256", 64));
    }

    static JSONObject normalized(JSONObject input) {
        String batch = uuid(text(input, "observationId", 36));
        return new JSONObject().put("contractVersion", "1").put("source", new JSONObject()
            .put("name", MobileSite.CLIENT).put("batchId", batch))
            .put("processing", new JSONObject().put("mode", "import-only")).put("mobile", input);
    }

    static void requirePhoto(JSONObject input, JSONObject file) {
        if (!PHOTO.equals(file.opt("name")) || !input.getString("photoSha256").equals(file.opt("sha256")))
            throw new SubmissionException(409, "PHOTO_CHANGED", "Photo differs from the reviewed file");
    }

    static JSONArray rows(JSONObject in, JSONObject job) {
        SubmissionJson.keys(in, "mobileProtocol", "installationId", "instanceUrl", "ownerId", "username", "observationId",
            "packId", "packVersion", "artifactSha256", "photoSha256", "appVersion", "taxonomy", "featureClass",
            "date", "time", "utcOffsetMinutes", "locationId", "coordinates", "notes", "animals", "previousId");
        if (!Integer.valueOf(1).equals(in.opt("mobileProtocol")) ||
                !text(in, "photoSha256", 64).matches("[a-f0-9]{64}")) throw invalid();
        text(in, "appVersion", 100);
        String taxon = job.getString("taxonomy"), feature = job.getString("featureClass");
        if (!taxon.equals(in.opt("taxonomy")) || !feature.equals(in.opt("featureClass"))) throw unknownRelease();
        int split = taxon.indexOf(' ');
        if (split <= 0) throw unknownRelease();
        JSONObject common = new JSONObject().put("Encounter.genus", taxon.substring(0, split))
            .put("Encounter.specificEpithet", taxon.substring(split + 1))
            .put("Encounter.locationID", text(in, "locationId", 500))
            .put("Encounter.sightingID", "wbm-" + uuid(text(in, "observationId", 36)))
            .put("Encounter.mediaAsset0", PHOTO).put("Encounter.mediaAsset0.iaClass", feature);
        time(in, common);
        if (in.has("coordinates")) {
            JSONObject gps = in.getJSONObject("coordinates");
            SubmissionJson.keys(gps, "latitude", "longitude", "accuracy", "source");
            if (!Set.of("manual", "photo", "device_fallback").contains(text(gps, "source", 16))) throw invalid();
            if (gps.has("accuracy")) number(gps.get("accuracy"), 0, 100_000_000);
            common.put("Encounter.decimalLatitude", number(gps.get("latitude"), -90, 90));
            common.put("Encounter.decimalLongitude", number(gps.get("longitude"), -180, 180));
        }
        if (in.has("notes")) {
            // Wildbook's historical comments also support HTML. Keep phone notes plain text.
            String safe = text(in, "notes", 4000).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            common.put("Encounter.researcherComments", safe);
        }
        JSONArray animals = in.getJSONArray("animals");
        if (animals.isEmpty() || animals.length() > SubmissionPolicy.MAX_ROWS) throw invalid();
        JSONArray rows = new JSONArray();
        for (int i = 0; i < animals.length(); i++) {
            JSONObject decision = animals.getJSONObject(i);
            JSONObject fields = new JSONObject(common.toString());
            animal(decision, fields);
            rows.put(new JSONObject().put("clientRowId", uuid(text(decision, "clientRowId", 36))).put("fields", fields));
        }
        if (rows.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > SubmissionPolicy.MAX_BODY_BYTES)
            throw new SubmissionException(413, "LIMIT_EXCEEDED", "Mobile rows exceed draft limit");
        return SubmissionJson.rows(new JSONObject().put("rows", rows));
    }

    private static void time(JSONObject in, JSONObject fields) {
        String date = text(in, "date", 10);
        if (!date.matches("[0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?")) throw invalid();
        String[] parts = date.split("-");
        try {
            if (date.startsWith("0000")) throw invalid();
            if (parts.length == 2) java.time.YearMonth.parse(date);
            if (parts.length == 3) java.time.LocalDate.parse(date);
        } catch (java.time.DateTimeException e) { throw invalid(); }
        String[] names = {"year", "month", "day"};
        for (int i = 0; i < parts.length; i++) fields.put("Encounter." + names[i], Integer.parseInt(parts[i]));
        if (in.has("time")) {
            String time = text(in, "time", 5);
            if (parts.length != 3 || !time.matches("[0-9]{2}:[0-9]{2}")) throw invalid();
            try { java.time.LocalTime.parse(time); }
            catch (java.time.DateTimeException e) { throw invalid(); }
            fields.put("Encounter.hour", Integer.parseInt(time.substring(0, 2)));
            fields.put("Encounter.minutes", Integer.parseInt(time.substring(3)));
        }
        if (in.has("utcOffsetMinutes") && (!in.has("time") || !(in.get("utcOffsetMinutes") instanceof Integer) ||
                Math.abs((long)in.getInt("utcOffsetMinutes")) > 840)) throw invalid();
    }

    private static void animal(JSONObject in, JSONObject fields) {
        SubmissionJson.keys(in, "clientRowId", "decision", "individual", "similarity", "box", "boxSource", "confidence", "sex");
        String decision = text(in, "decision", 16), source = text(in, "boxSource", 16);
        if ("unknown".equals(decision)) {
            if (in.has("individual")) throw invalid();
        } else if (!Set.of("confirmed", "manual").contains(decision) ||
                !text(in, "individual", 67).matches("wb-[0-9a-f]{64}")) throw invalid();
        if (in.has("similarity")) {
            if (!"confirmed".equals(decision)) throw invalid();
            number(in.get("similarity"), -1, 1);
        }
        if (!Set.of("detector", "manual").contains(source)) throw invalid();
        if (in.has("confidence")) {
            if (!"detector".equals(source)) throw invalid();
            number(in.get("confidence"), 0, 1);
        }
        if (in.has("sex")) {
            String sex = text(in, "sex", 7);
            if (!Set.of("male","female","unknown").contains(sex)) throw invalid();
            fields.put("Encounter.sex", sex);
        }
        JSONArray box = in.getJSONArray("box");
        if (box.length() != 4) throw invalid();
        for (int i = 0; i < 4; i++) {
            if (!(box.get(i) instanceof Integer) || box.getInt(i) < (i < 2 ? 0 : 1) || box.getInt(i) > 16000)
                throw invalid();
        }
        fields.put("Encounter.mediaAsset0.bbox", box.join(","));
        fields.put("Encounter.mediaAsset0.bboxSource", "mobile-" + source);
    }

    private static String text(JSONObject in, String key, int max) {
        return SubmissionJson.requiredString(in, key, max);
    }

    private static Number number(Object value, double min, double max) {
        if (!(value instanceof Number)) throw invalid();
        double d = ((Number)value).doubleValue();
        if (!Double.isFinite(d) || d < min || d > max) throw invalid();
        return (Number)value;
    }
}
