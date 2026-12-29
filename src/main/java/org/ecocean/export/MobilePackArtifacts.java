package org.ecocean.export;

import java.io.*;
import java.net.HttpURLConnection;
import java.nio.file.*;
import org.apache.commons.codec.digest.DigestUtils;
import org.json.JSONObject;

/** Content-addressed cache for administrator-configured, immutable artifacts. */
public final class MobilePackArtifacts {
    private MobilePackArtifacts() {}

    // Only fixed messages, HTTP status codes and exception types may reach the job status or log.
    static final class ArtifactFailure extends IllegalArgumentException {
        final String artifact;
        final String reason;
        ArtifactFailure(String artifact, String message, Exception ex) {
            super(message);
            this.artifact = artifact;
            reason = ex instanceof DownloadFailure ? ex.getMessage() : ex.getClass().getSimpleName();
        }
    }

    private static final class DownloadFailure extends IOException {
        DownloadFailure(String reason) { super(reason); }
    }

    private static ArtifactFailure cacheFailure(IOException ex) {
        return new ArtifactFailure("artifactCache", "Check available space and permissions on mobilePackWorkDir", ex);
    }

    public static String sha256(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            return DigestUtils.sha256Hex(in);
        }
    }

    /** HEAD an administrator-released artifact and require the configured length before any expensive work. */
    public static void preflight(String url, long sizeBytes) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection)MobilePackConfiguration.https(url).toURL().openConnection();
            connection.setRequestMethod("HEAD");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(15000);
            int status = connection.getResponseCode();
            if (status != 200) throw new DownloadFailure("HTTP " + status);
            if (connection.getContentLengthLong() != sizeBytes) throw new DownloadFailure("Unexpected model size");
        } catch (IOException | IllegalArgumentException ex) {
            throw new ArtifactFailure("embeddingModel",
                "Check embeddingModel.downloadUrl and embeddingModel.sizeBytes in IA.json", ex);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static Path detectorModel(Path cache, JSONObject detector) {
        try {
            long size = detector.getLong("sizeBytes");
            Path file = fetch(cache, detector.getString("downloadUrl"), detector.getString("sha256"), size);
            if (Files.size(file) != size) throw new DownloadFailure("Unexpected detector size");
            return file;
        } catch (DownloadFailure ex) {
            throw new ArtifactFailure("detectorModel",
                "Check mobileDetector.downloadUrl, mobileDetector.sha256 and mobileDetector.sizeBytes in IA.json", ex);
        } catch (IOException ex) { throw cacheFailure(ex); }
    }

    static Path detectorConfig(Path cache, JSONObject detector) {
        try {
            Path file = fetch(cache, detector.getString("configUrl"), detector.getString("configSha256"), 65536);
            try {
                validateDetector(new JSONObject(Files.readString(file)));
            } catch (org.json.JSONException | IllegalArgumentException | java.nio.charset.CharacterCodingException ex) {
                throw new ArtifactFailure("detectorJson",
                    "The file at mobileDetector.configUrl must be a supported mobile YOLO configuration", ex);
            }
            return file;
        } catch (DownloadFailure ex) {
            throw new ArtifactFailure("detectorConfig",
                "Check mobileDetector.configUrl and mobileDetector.configSha256 in IA.json", ex);
        } catch (IOException ex) { throw cacheFailure(ex); }
    }

    public static Path fetch(Path cache, String url, String hash, long maxBytes) throws IOException {
        MobilePackConfiguration.hash(hash);
        java.net.URI source = MobilePackConfiguration.https(url);
        Files.createDirectories(cache);
        Path target = cache.resolve(hash);
        if (Files.isRegularFile(target) && Files.size(target) <= maxBytes && sha256(target).equals(hash)) return target;
        Path temporary = Files.createTempFile(cache, "download-", ".part");
        try {
            try (OutputStream out = Files.newOutputStream(temporary)) {
                download(source, out, maxBytes);
            }
            if (!sha256(temporary).equals(hash)) throw new DownloadFailure("Artifact checksum mismatch");
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    // Keep file I/O failures distinct from HTTP and verification failures.
    private static void download(java.net.URI source, OutputStream out, long maxBytes) throws DownloadFailure {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection)source.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(60000);
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(15);
            int status = connection.getResponseCode();
            if (status != 200) throw new DownloadFailure("HTTP " + status);
            try (InputStream in = connection.getInputStream()) {
                byte[] bytes = new byte[65536];
                long total = 0;
                int n;
                while ((n = in.read(bytes)) != -1) {
                    total += n;
                    if (total > maxBytes) throw new DownloadFailure("Artifact exceeds size limit");
                    if (System.nanoTime() > deadline || Thread.currentThread().isInterrupted())
                        throw new DownloadFailure("Artifact download timed out or was interrupted");
                    try { out.write(bytes, 0, n); }
                    catch (IOException ex) { throw cacheFailure(ex); }
                }
            }
        } catch (DownloadFailure ex) {
            throw ex;
        } catch (IOException ex) {
            throw new DownloadFailure(ex.getClass().getSimpleName());
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    public static void validateDetector(JSONObject config) {
        if (!"detector.onnx".equals(config.getString("modelFile")) ||
            !"yolo".equals(config.getString("outputFormat")) ||
            !"batch_attributes_detections".equals(config.getJSONObject("outputSpec").getString("layout")) ||
            config.getInt("inputChannels") != 3 || config.getJSONArray("classLabels").length() == 0)
            throw new IllegalArgumentException("Detector does not match the mobile YOLO contract");
        String architecture = config.getString("architecture");
        JSONObject spec = config.getJSONObject("outputSpec");
        if ("lightnet-yolov2-decoded".equals(architecture)) {
            // The ONNX graph must decode its anchors and combine objectness with
            // class confidence. Mobile has no decoder for raw YOLOv2 grid cells.
            if (!"cxcywh".equals(spec.getString("boxFormat")) ||
                !"normalized".equals(spec.getString("coordinateType")))
                throw new IllegalArgumentException("Decoded Lightnet requires normalized center-format boxes");
        } else if (!java.util.Arrays.asList("yolo11", "yolov8").contains(architecture)) {
            throw new IllegalArgumentException("Unsupported mobile detector architecture");
        }
        if (!java.util.Arrays.asList("xyxy", "xywh", "cxcywh").contains(spec.getString("boxFormat")) ||
            !java.util.Arrays.asList("normalized", "absolute").contains(spec.getString("coordinateType")) ||
            !java.util.Arrays.asList("RGB", "BGR").contains(config.getString("channelOrder")))
            throw new IllegalArgumentException("Unsupported detector preprocessing or coordinates");
        JSONObject normalization = config.getJSONObject("normalize");
        for (String field : java.util.Arrays.asList("mean", "std")) {
            org.json.JSONArray values = normalization.getJSONArray(field);
            if (values.length() != 3) throw new IllegalArgumentException("Detector normalization needs three channels");
            for (int i = 0; i < 3; i++) {
                double value = values.getDouble(i);
                if (!Double.isFinite(value) || ("std".equals(field) && value <= 0))
                    throw new IllegalArgumentException("Invalid detector normalization");
            }
        }
        double scale = normalization.getDouble("scale");
        if (!Double.isFinite(scale) || scale <= 0) throw new IllegalArgumentException("Invalid detector scale");
        for (String field : java.util.Arrays.asList("confidenceThreshold", "nmsThreshold")) {
            double value = config.getDouble(field);
            if (!Double.isFinite(value) || value < 0 || value > 1)
                throw new IllegalArgumentException("Invalid detector threshold");
        }
        if (config.getInt("maxDetections") <= 0 || config.getInt("maxDetections") > 1000)
            throw new IllegalArgumentException("Invalid detector maximum");
        for (Object label : config.getJSONArray("classLabels"))
            if (!(label instanceof String) || ((String)label).isBlank())
                throw new IllegalArgumentException("Invalid detector class label");
        if (config.getJSONArray("inputSize").length() != 2 ||
            config.getJSONArray("inputSize").getInt(0) <= 0 || config.getJSONArray("inputSize").getInt(1) <= 0)
            throw new IllegalArgumentException("Invalid detector dimensions");
    }
}
