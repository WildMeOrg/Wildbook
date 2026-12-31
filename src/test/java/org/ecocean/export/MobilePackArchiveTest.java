package org.ecocean.export;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class MobilePackArchiveTest {
    @TempDir Path directory;
    private static final String LOGIN = "private-admin-login";
    private static final String EMAIL = "Researcher+packs@example.org";
    private static final MobilePackArchive.Exporter EXPORTER = MobilePackArchive.Exporter.forAccount(LOGIN, " " + EMAIL + " ");
    public static JSONObject profile() {
        JSONObject artifact = new JSONObject().put("downloadUrl", "https://assets.example.org/model.onnx")
            .put("sha256", "a".repeat(64)).put("sizeBytes", 100);
        JSONObject model = new JSONObject(artifact.toString()).put("name", "miewid")
            .put("version", "4.1.0").put("method", "miewid-msv4.1").put("methodVersion", "raw")
            .put("format", "onnx").put("embeddingDim", 2152)
            .put("inputSize", new JSONArray("[440,440]"))
            .put("normalize", new JSONObject("{\"mean\":[0,0,0],\"std\":[1,1,1]}"));
        JSONObject detector = new JSONObject(artifact.toString()).put("id", "horse-face").put("version", "1.0.0")
            .put("configUrl", "https://assets.example.org/detector.json").put("configSha256", "b".repeat(64));
        return new JSONObject().put("species", "horse").put("featureClass", "horse+face")
            .put("mobileDetector", detector).put("embeddingModel", model);
    }

    private Path config() throws Exception {
        JSONObject config = new JSONObject().put("modelFile", "detector.onnx").put("architecture", "yolo11")
            .put("outputFormat", "yolo").put("inputChannels", 3).put("channelOrder", "RGB")
            .put("classLabels", new JSONArray().put("horse")).put("inputSize", new JSONArray().put(640).put(640))
            .put("normalize", new JSONObject().put("mean", new JSONArray().put(0).put(0).put(0))
                .put("std", new JSONArray().put(1).put(1).put(1)).put("scale", 1.0 / 255))
            .put("confidenceThreshold", 0.25).put("nmsThreshold", 0.45).put("maxDetections", 100)
            .put("outputSpec", new JSONObject().put("layout", "batch_attributes_detections")
                .put("boxFormat", "cxcywh").put("coordinateType", "absolute"));
        return Files.writeString(directory.resolve("detector.json"), config.toString());
    }

    @Test void detectorRejectsUnsupportedPreprocessingBeforePublication() throws Exception {
        JSONObject detector = new JSONObject(Files.readString(config()));
        MobilePackArtifacts.validateDetector(detector);
        detector.getJSONObject("normalize").put("std", new JSONArray().put(1).put(0).put(1));
        assertThrows(IllegalArgumentException.class, () -> MobilePackArtifacts.validateDetector(detector));
    }

    @Test void lightnetRequiresAnExplicitlyDecodedOutput() throws Exception {
        JSONObject detector = new JSONObject(Files.readString(config()));
        MobilePackArtifacts.validateDetector(detector.put("architecture", "yolov8"));
        detector.put("architecture", "lightnet-yolov2-decoded");
        JSONObject spec = detector.getJSONObject("outputSpec").put("coordinateType", "normalized");
        MobilePackArtifacts.validateDetector(detector);
        for (String wrongBox : List.of("xyxy", "xywh")) {
            spec.put("boxFormat", wrongBox);
            assertThrows(IllegalArgumentException.class, () -> MobilePackArtifacts.validateDetector(detector));
        }
        spec.remove("boxFormat");
        assertThrows(JSONException.class, () -> MobilePackArtifacts.validateDetector(detector));
        spec.put("boxFormat", "cxcywh").remove("coordinateType");
        assertThrows(JSONException.class, () -> MobilePackArtifacts.validateDetector(detector));
        spec.put("coordinateType", "absolute");
        assertThrows(IllegalArgumentException.class, () -> MobilePackArtifacts.validateDetector(detector));
        spec.put("coordinateType", "normalized").put("layout", "grid");
        assertThrows(IllegalArgumentException.class, () -> MobilePackArtifacts.validateDetector(detector));
        spec.put("layout", "batch_attributes_detections");
        for (String unsupported : List.of("lightnet", "yolov2", "densenet")) {
            detector.put("architecture", unsupported);
            assertThrows(IllegalArgumentException.class, () -> MobilePackArtifacts.validateDetector(detector));
        }
    }

    @Test void archiveUsesLittleEndianVectorsAndExactOffsetsAndPinnedDependencies() throws Exception {
        Path detector = Files.write(directory.resolve("detector.onnx"), new byte[] {1, 2, 3});
        List<MobilePackArchive.Individual> individuals = new ArrayList<>();
        String[] recordedSex = {" MaLe ", "FEMALE", null};
        for (int i = 0; i < recordedSex.length; i++) {
            MobilePackArchive.Individual individual = new MobilePackArchive.Individual("animal-" + i, "Example", recordedSex[i]);
            float[] vector = new float[2152]; vector[0] = i + 1.25f;
            individual.embeddings.add(vector);
            individual.photos.add(Files.write(directory.resolve("photo-" + i), new byte[] {4, 5}));
            individuals.add(individual);
        }
        Path output = directory.resolve("pack.zip");
        Instant start = Instant.now();
        MobilePackArchive.write(output, new MobilePackConfiguration(profile()), "Example",
            "https://wildbook.example.org", EXPORTER, individuals, detector, config());
        try (ZipFile zip = new ZipFile(output.toFile())) {
            byte[] binary = zip.getInputStream(zip.getEntry("embeddings/embeddings.bin")).readAllBytes();
            assertEquals(3 * 2152 * 4, binary.length);
            assertEquals(1.25f, ByteBuffer.wrap(binary).order(ByteOrder.LITTLE_ENDIAN).getFloat());
            assertEquals(2.25f, ByteBuffer.wrap(binary).order(ByteOrder.LITTLE_ENDIAN).getFloat(2152 * 4));
            JSONObject index = new JSONObject(new String(zip.getInputStream(zip.getEntry("embeddings/index.json")).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            JSONArray entries = index.getJSONArray("individuals");
            List<String> expectedSex = List.of("male", "female", "unknown");
            assertEquals(expectedSex.size(), entries.length());
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                assertEquals("animal-" + i, entry.getString("id"));
                assertEquals(expectedSex.get(i), entry.getString("sex"));
                assertEquals(i, entry.getInt("embeddingOffset"));
            }
            JSONObject manifest = new JSONObject(new String(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            assertEquals("a".repeat(64), manifest.getJSONObject("embeddingModel").getString("sha256"));
            assertEquals(EMAIL, manifest.getString("exportedBy"));
            Instant export = Instant.parse(manifest.getString("exportDate"));
            Instant published = Instant.parse(manifest.getString("publishedAt"));
            assertFalse(export.isBefore(start));
            assertFalse(published.isBefore(export));
            assertFalse(published.isAfter(Instant.now()));
            assertTrue(manifest.getString("publishedAt").endsWith("Z"));
            assertFalse(manifest.toString().contains(LOGIN));
            assertFalse(manifest.has("searchQuery"));
            assertFalse(index.toString().contains(EMAIL));
            assertFalse(index.toString().contains(LOGIN));
            assertNotNull(zip.getEntry("reference_photos/animal-0/ref_0.jpg"));
        }
    }

    @Test void theArchivePreservesAllSixPhotoPositionsAndRejectsMore() throws Exception {
        MobilePackArchive.Individual animal = new MobilePackArchive.Individual("animal", "Example");
        float[] vector = new float[2152];
        vector[0] = 1;
        animal.embeddings.add(vector);
        for (int i = 0; i < 6; i++)
            animal.photos.add(Files.write(directory.resolve("photo-" + i), new byte[] {(byte)i}));
        Path detector = Files.write(directory.resolve("detector.onnx"), new byte[] {1, 2, 3});
        Path config = config();
        Path output = directory.resolve("pack.zip");
        MobilePackConfiguration profile = new MobilePackConfiguration(profile());
        String site = "https://wildbook.example.org";
        MobilePackArchive.write(output, profile, "Pack", site, EXPORTER, List.of(animal), detector, config);
        try (ZipFile zip = new ZipFile(output.toFile())) {
            byte[] json = zip.getInputStream(zip.getEntry("embeddings/index.json")).readAllBytes();
            JSONObject index = new JSONObject(new String(json, java.nio.charset.StandardCharsets.UTF_8));
            JSONArray refs = index.getJSONArray("individuals").getJSONObject(0).getJSONArray("referencePhotos");
            assertEquals("1.0", index.getString("formatVersion"));
            assertEquals(6, refs.length());
            for (int i = 0; i < 6; i++) {
                assertEquals("ref_" + i + ".jpg", refs.getString(i));
                ZipEntry entry = zip.getEntry("reference_photos/animal/" + refs.getString(i));
                assertArrayEquals(new byte[] {(byte)i}, zip.getInputStream(entry).readAllBytes());
            }
        }
        animal.photos.add(animal.photos.get(0));
        Path invalid = directory.resolve("overflow.zip");
        assertThrows(IllegalArgumentException.class, () ->
            MobilePackArchive.write(invalid, profile, "Pack", site, EXPORTER, List.of(animal), detector, config));
        assertFalse(Files.exists(invalid));
    }

    @Test void onlyADistinctSingleAccountEmailCanBePublished() {
        assertNull(MobilePackArchive.Exporter.forAccount(null, EMAIL));
        assertNull(MobilePackArchive.Exporter.forAccount(EMAIL.toUpperCase(Locale.ROOT), " " + EMAIL));
        for (String address : Arrays.asList(null, "  ", LOGIN, "Name <me@example.org>", "a@b", "a..b@example.org",
            "me@example.org,other@example.org", "me\n@example.org", "x".repeat(65) + "@example.org")) {
            assertNull(MobilePackArchive.Exporter.forAccount(LOGIN, address));
        }
        assertEquals(EMAIL, EXPORTER.email);
    }

    @Test void missingOrUnrecognizedSexIsUnknown() {
        assertEquals("unknown", new MobilePackArchive.Individual("animal", "Example").sex);
        for (String value : List.of("", "  ", "unknown", "possibly female")) {
            assertEquals("unknown", new MobilePackArchive.Individual("animal", "Example", value).sex);
        }
    }

    @Test void rejectsWrongDimensionsAndUnsafeIdsAndNonMobileModels() {
        assertThrows(IllegalArgumentException.class, () -> new MobilePackArchive.Individual("../unsafe", "x"));
        JSONObject wrong = profile(); wrong.getJSONObject("embeddingModel").put("embeddingDim", 1536);
        assertThrows(IllegalArgumentException.class, () -> new MobilePackConfiguration(wrong));
        JSONObject insecure = profile(); insecure.getJSONObject("mobileDetector").put("downloadUrl", "http://example.org/model");
        assertThrows(IllegalArgumentException.class, () -> new MobilePackConfiguration(insecure));
    }

    @Test void rejectsEmptyPacks() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> MobilePackArchive.write(directory.resolve("empty.zip"),
            new MobilePackConfiguration(profile()), "Example", "https://wildbook.example.org", EXPORTER, Collections.emptyList(),
            directory.resolve("model"), directory.resolve("config")));
    }

    @Test void identitiesAreStableAndScopedToSource() throws Exception {
        String one = MobilePackJobs.scopedIdentity("https://one.example", "A-001");
        assertEquals(one, MobilePackJobs.scopedIdentity("https://one.example", "A-001"));
        assertNotEquals(one, MobilePackJobs.scopedIdentity("https://two.example", "A-001"));
        assertTrue(one.matches("wb-[a-f0-9]{64}"));
    }
}
