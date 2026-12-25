package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.Annotation;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.Keyword;
import org.ecocean.LabeledKeyword;
import org.ecocean.media.Feature;
import org.ecocean.media.FeatureType;
import org.ecocean.media.LocalAssetStore;
import org.ecocean.media.MediaAsset;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class OccurrenceMediaTest {
    @Container static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");
    static final String CTX = "context0";

    @Test void incompleteOrNonFiniteBoxesAreSkipped() {
        assertNull(OccurrenceMedia.box(null));
        assertNull(OccurrenceMedia.box(new JSONObject()));
        assertNotNull(OccurrenceMedia.box(new JSONObject().put("width", 800)
            .put("height", 100).put("x", -350).put("y", 450).put("theta", Math.PI / 2)));
        assertNull(OccurrenceMedia.box(new JSONObject().put("width", 0).put("height", 5)));
        assertNull(OccurrenceMedia.box(new JSONObject().put("width", "NaN").put("height", 5)));
    }

    @Test void sharedAssetHasOneImageAndOnlyLiveAuthorizedAnnotations(@TempDir Path root) throws Exception {
        CommonConfiguration.initialize(CTX, new Properties());
        TestPMFUtil.closePMF(CTX);
        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            LocalAssetStore store = new LocalAssetStore("sighting", root, "https://example.org/", false);
            db.getPM().makePersistent(store);
            Path path = java.nio.file.Files.copy(Path.of("src/test/bulk-images/image-ok-0.jpg"),
                root.resolve("shared.jpg"));
            MediaAsset asset = store.create(path.toFile());
            asset.setId(200201);
            org.ecocean.media.MediaAssetMetadata dimensions = new org.ecocean.media.MediaAssetMetadata();
            dimensions.getData().put("attributes", new JSONObject().put("width", 4608)
                .put("height", 3456).put("contentType", "image/jpeg"));
            asset.setMetadata(dimensions);
            asset.setSkipAutoIndexing(true);
            asset.addKeyword(new Keyword("colony"));
            asset.addKeyword(new LabeledKeyword("side", "left"));
            asset.setDetectionStatus("complete");
            db.getPM().makePersistent(asset);
            FeatureType type = new FeatureType("org.ecocean.boundingBox");
            db.getPM().makePersistent(type);
            for (String id : List.of("one", "two")) {
                Feature feature = asset.generateFeatureFromBbox(type, 20, 30, "one".equals(id) ? 10 : 60,
                    10, new JSONObject().put("theta", 0.5));
                Annotation annotation = new Annotation(null, feature, "class-" + id);
                feature.setAnnotation(annotation);
                annotation.setSkipAutoIndexing(true);
                Encounter enc = new Encounter();
                enc.setSkipAutoIndexing(true);
                enc.setCatalogNumber(id);
                enc.addAnnotation(annotation);
                db.getPM().makePersistent(enc);
            }
            String uuid = asset.getUUID();
            assertTrue(db.commitDBTransactionWithStatus());
            db.beginDBTransaction();
            Encounter one = db.getEncounter("one"), two = db.getEncounter("two");
            HttpServletRequest request = mock(HttpServletRequest.class);
            JSONObject indexed = new JSONObject().put("id", asset.getIdInt()).put("uuid", uuid)
                .put("mimeTypeMajor", "image").put("url", "/indexed.jpg").put("userFilename", "group.jpg")
                .put("annotations", new JSONArray().put("do-not-forward"));
            Map<String, JSONObject> docs = Map.of("one", new JSONObject().put("version", System.currentTimeMillis())
                .put("mediaAssets", new JSONArray().put(indexed)));
            JSONArray photos = OccurrenceMedia.gallery(List.of(one, two), docs, db, request, true);
            assertEquals(1, photos.length());
            JSONObject photo = photos.getJSONObject(0);
            assertEquals("/indexed.jpg", photo.getString("url"));
            assertEquals(4608, photo.getInt("width"));
            assertEquals(3456, photo.getInt("height"));
            assertEquals("complete", photo.getString("detectionStatus"));
            assertEquals(List.of("colony", "side: left"), photo.getJSONArray("keywords").toList());
            assertEquals(2, photo.getJSONArray("encounterIds").length());
            assertEquals(2, photo.getJSONArray("boxes").length());
            assertTrue(photo.getBoolean("canAnnotate"));
            assertFalse(photo.toString().contains("do-not-forward"));
            JSONObject partial = OccurrenceMedia.gallery(List.of(one), docs, db, request, true).getJSONObject(0);
            assertEquals(1, partial.getJSONArray("boxes").length());
            JSONObject box = partial.getJSONArray("boxes").getJSONObject(0);
            assertEquals(10, box.getInt("x"));
            assertEquals(0.5, box.getDouble("theta"));
            assertEquals("one", box.getString("encounterId"));
            assertFalse(partial.toString().contains("two"));
            assertFalse(partial.has("keywords"));
            assertFalse(partial.has("filename"));
            assertFalse(partial.getBoolean("canAnnotate"));
            // A stale or recycled asset ID cannot redirect the browser to the old image.
            indexed.put("uuid", "stale");
            JSONObject fallback = OccurrenceMedia.gallery(List.of(one, two), docs, db, request, false)
                .getJSONObject(0);
            assertNotEquals("/indexed.jpg", fallback.optString("url"));
            assertFalse(fallback.getBoolean("canAnnotate"));
        } finally {
            db.rollbackAndClose();
            TestPMFUtil.closePMF(CTX);
        }
    }
}
