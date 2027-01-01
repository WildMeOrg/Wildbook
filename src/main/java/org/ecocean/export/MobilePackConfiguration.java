package org.ecocean.export;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** An explicitly released mobile pipeline, selected by taxonomy and feature class in IA.json. */
public final class MobilePackConfiguration {
    private final JSONObject value;

    public MobilePackConfiguration(JSONObject source) {
        this(source, null);
    }

    public MobilePackConfiguration(JSONObject source, String featureClass) {
        List<String> issues = invalidFields(source, featureClass);
        if (!issues.isEmpty())
            throw new IllegalArgumentException("Check " + String.join(", ", issues) + " in IA.json");
        value = new JSONObject(source.toString());
    }

    /** The dialog and worker use the same checks. Only fixed field names may leave the server. */
    public static List<String> invalidFields(JSONObject profile, String featureClass) {
        if (profile == null) return List.of("_mobile_packs");
        List<String> issues = new ArrayList<>();
        if (text(profile, "species").isBlank()) issues.add("species");
        String configuredClass = text(profile, "featureClass");
        if (configuredClass.isBlank() || configuredClass.length() > 200 ||
            (featureClass != null && !featureClass.equals(configuredClass)))
            issues.add("featureClass");

        JSONObject detector = profile.optJSONObject("mobileDetector");
        if (detector == null) {
            issues.add("mobileDetector");
        } else {
            for (String field : List.of("id", "version"))
                if (text(detector, field).isBlank()) issues.add("mobileDetector." + field);
            checkArtifact(detector, "mobileDetector.", issues);
            if (!validUrl(text(detector, "configUrl"))) issues.add("mobileDetector.configUrl");
            if (!validHash(text(detector, "configSha256"))) issues.add("mobileDetector.configSha256");
        }
        JSONObject model = profile.optJSONObject("embeddingModel");
        if (model == null) {
            issues.add("embeddingModel");
        } else {
            checkArtifact(model, "embeddingModel.", issues);
            for (String field : List.of("name", "method", "methodVersion"))
                if (text(model, field).isBlank()) issues.add("embeddingModel." + field);
            if (!text(model, "version").matches("v?[0-9]+\\.[0-9]+(?:\\.[0-9]+)?"))
                issues.add("embeddingModel.version");
            if (!"onnx".equals(text(model, "format"))) issues.add("embeddingModel.format");
            if (integer(model.opt("embeddingDim")) != 2152) issues.add("embeddingModel.embeddingDim");
            JSONArray size = model.optJSONArray("inputSize");
            if (size == null || size.length() != 2 || integer(size.opt(0)) != 440 || integer(size.opt(1)) != 440)
                issues.add("embeddingModel.inputSize");
            JSONObject norm = model.optJSONObject("normalize");
            if (norm == null) {
                issues.add("embeddingModel.normalize");
            } else {
                for (String field : List.of("mean", "std"))
                    if (!validChannels(norm.optJSONArray(field), "std".equals(field)))
                        issues.add("embeddingModel.normalize." + field);
            }
        }
        return issues;
    }

    public JSONObject json() { return new JSONObject(value.toString()); }
    public JSONObject model() { return json().getJSONObject("embeddingModel"); }
    public JSONObject detector() { return json().getJSONObject("mobileDetector"); }
    public String species() { return value.getString("species"); }
    public String featureClass() { return value.getString("featureClass"); }

    private static void checkArtifact(JSONObject artifact, String prefix, List<String> issues) {
        if (!validUrl(text(artifact, "downloadUrl"))) issues.add(prefix + "downloadUrl");
        if (!validHash(text(artifact, "sha256"))) issues.add(prefix + "sha256");
        if (integer(artifact.opt("sizeBytes")) <= 0) issues.add(prefix + "sizeBytes");
    }

    public static void artifact(JSONObject artifact) {
        List<String> issues = new ArrayList<>();
        checkArtifact(artifact, "", issues);
        if (!issues.isEmpty()) throw new IllegalArgumentException("Check " + String.join(", ", issues));
    }

    public static URI https(String text) {
        URI uri = permanentUrl(text);
        if (uri == null) throw new IllegalArgumentException("Configure a permanent HTTPS artifact URL");
        return uri;
    }

    static boolean validUrl(String value) {
        return permanentUrl(value) != null;
    }

    private static URI permanentUrl(String text) {
        if (text == null) return null;
        try {
            URI uri = new URI(text);
            if ("https".equals(uri.getScheme()) && uri.getHost() != null &&
                uri.getPort() != 0 && uri.getPort() <= 65535 &&
                uri.getUserInfo() == null && uri.getFragment() == null && uri.getQuery() == null)
                return uri;
        } catch (URISyntaxException ignored) {
            // Syntax exceptions include the configured URL.
        }
        return null;
    }

    public static void hash(String hash) {
        if (!validHash(hash)) throw new IllegalArgumentException("Expected lowercase SHA-256");
    }

    private static boolean validHash(String hash) {
        return hash != null && hash.matches("[a-f0-9]{64}");
    }

    // org.json's optString, getLong and getDouble can coerce values the phone and registry reject.
    private static String text(JSONObject obj, String key) {
        Object value = obj.opt(key);
        return value instanceof String ? (String)value : "";
    }

    private static long integer(Object value) {
        if (!(value instanceof Number)) return -1;
        try { return new BigDecimal(value.toString()).longValueExact(); }
        catch (ArithmeticException | NumberFormatException ex) { return -1; }
    }

    private static boolean validChannels(JSONArray values, boolean positive) {
        if (values == null || values.length() != 3) return false;
        for (Object value : values) {
            if (!(value instanceof Number)) return false;
            double n = ((Number)value).doubleValue();
            if (!Double.isFinite(n) || (positive && n <= 0)) return false;
        }
        return true;
    }
}
