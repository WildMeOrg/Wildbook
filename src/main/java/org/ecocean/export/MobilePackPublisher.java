package org.ecocean.export;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import org.ecocean.CommonConfiguration;
import org.json.JSONArray;
import org.json.JSONObject;

/** Thin service client: metadata uses publisher auth; ZIP bytes use a scoped Blob SAS. */
public final class MobilePackPublisher {
    private final String base;
    private final String token;
    private static final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NEVER).build();

    public MobilePackPublisher(String context) {
        this(validated(CommonConfiguration.getProperty("mobilePackServiceUrl", context)),
            CommonConfiguration.getApiAccessProperty("mobilePackPublisherToken", context));
    }

    /** Package-private: takes the base as given so tests can point at an in-process server. */
    MobilePackPublisher(String base, String token) {
        if (!validToken(token)) throw new IllegalArgumentException("Check mobilePackPublisherToken");
        this.base = base;
        this.token = token;
    }

    static boolean validToken(String token) {
        // A bearer token must be safe to send in an HTTP header.
        return token != null && token.matches("[!-~]+");
    }

    private static String validated(String base) {
        MobilePackConfiguration.https(base);
        return base;
    }

    public static boolean validPrefix(String prefix) {
        return prefix.matches("(?i:pk-)[a-zA-Z0-9_-]{0,37}|(?i:[A-HJ-NP-Z2-9]{2,8}|[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{0,4})");
    }

    public static boolean validTarget(String packId, String code, Object revision) {
        return packId.matches("pk-[a-zA-Z0-9_-]{1,37}") && code.matches("[A-HJ-NP-Z2-9]{8}") &&
            (revision instanceof Integer || revision instanceof Long) &&
            ((Number)revision).longValue() > 0 && ((Number)revision).longValue() < (1L << 53);
    }

    /** Only publisher-scoped, current release summaries may reach the admin's browser. */
    public JSONArray lookup(String instanceUrl, String prefix) throws IOException, InterruptedException {
        if (!validPrefix(prefix)) throw new IllegalArgumentException("Invalid pack prefix");
        JSONObject result = post("/api/v1/publications/lookup",
            new JSONObject().put("instanceUrl", instanceUrl).put("prefix", prefix));
        if (!instanceUrl.equals(result.getString("instanceUrl"))) throw new IOException("Registry instance mismatch");
        JSONArray packs = result.getJSONArray("packs");
        if (packs.length() > 10) throw new IOException("Too many pack suggestions");
        JSONArray matches = new JSONArray();
        for (int i = 0; i < packs.length(); i++) {
            JSONObject pack = packs.getJSONObject(i);
            if (!validTarget(pack.getString("packId"), pack.getString("code"), pack.get("revision")))
                throw new IOException("Invalid registry target");
            matches.put(new JSONObject().put("packId", pack.getString("packId")).put("code", pack.getString("code"))
                .put("revision", pack.getLong("revision")).put("displayName", pack.getString("displayName"))
                .put("species", pack.getString("species")).put("featureClass", pack.getString("featureClass")));
        }
        return matches;
    }

    private JSONObject post(String path, JSONObject body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base.replaceAll("/+$", "") + path))
            .timeout(Duration.ofSeconds(path.endsWith("/lookup") ? 15 : 60)).header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status >= 200 && status < 300) return new JSONObject(response.body());
        // Registry outcomes an administrator can act on are surfaced verbatim in the job status.
        if (path.endsWith("/update") && (status == 404 || status == 409))
            throw new IllegalArgumentException(
                "The selected pack changed, is unavailable or uses a different species or body region. Find it again before retrying.");
        if (status == 409)
            throw new IllegalArgumentException(
                "The pack registry reports a newer release for this pack; review the current publication before exporting again");
        if (status == 403)
            throw new IllegalArgumentException(
                "The pack registry rejected the publisher token or instance URL; check mobilePackPublisherToken and mobilePackInstanceUrl");
        if (status == 400)
            throw new IllegalArgumentException(
                "The pack registry rejected the release metadata; check the IA.json mobile profile");
        if (status == 422)
            throw new IllegalArgumentException(
                "The pack registry reports the uploaded archive or the released embedding model is missing; retry the export");
        throw new IOException("Pack registry returned HTTP " + status);
    }

    public JSONObject publish(JSONObject descriptor, Path archive) throws Exception {
        boolean update = descriptor.has("expectedCode") || descriptor.has("expectedRevision");
        JSONObject reservation = post(update ? "/api/v1/publications/update" : "/api/v1/publications", descriptor);
        if (update && !descriptor.getString("expectedCode").equals(reservation.optString("code")))
            throw new IOException("Registry returned a different pack");
        if (!reservation.optBoolean("alreadyUploaded", false)) {
            URI upload = URI.create(reservation.getString("uploadUrl"));
            if (!"https".equals(upload.getScheme()) || upload.getUserInfo() != null || upload.getFragment() != null)
                throw new IOException("Invalid artifact upload URL");
            HttpRequest request = HttpRequest.newBuilder(upload).timeout(Duration.ofMinutes(20))
                .header("x-ms-blob-type", "BlockBlob").header("Content-Type", "application/zip")
                .header("x-ms-blob-cache-control", "public, max-age=31536000, immutable")
                .header("If-None-Match", "*").PUT(HttpRequest.BodyPublishers.ofFile(archive)).build();
            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new IOException("Artifact upload returned HTTP " + response.statusCode());
        }
        return post("/api/v1/publications/" + descriptor.getString("packId") + "/" +
            descriptor.getString("version") + "/complete", new JSONObject());
    }
}
