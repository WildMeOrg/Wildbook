package org.ecocean.export;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import org.ecocean.Annotation;
import org.ecocean.MarkedIndividual;
import org.ecocean.media.Feature;
import org.ecocean.media.FeatureType;
import org.ecocean.media.MediaAsset;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;

class MobilePackPhotoTest {
    @TempDir Path work;
    private final MobilePackJobs.Gallery gallery = new MobilePackJobs.Gallery("https://wildbook.example.org");
    private final JSONObject job = new JSONObject();

    private static MobilePackPhoto candidate(Annotation annotation) {
        return MobilePackPhoto.from(annotation, new float[] {1});
    }

    private MediaAsset asset(String name) {
        MediaAsset asset = spy(new MediaAsset());
        doReturn(work.resolve(name)).when(asset).localPath();
        return asset;
    }

    private void writePhoto(Path path) throws IOException {
        BufferedImage image = new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 40; x++) for (int y = 0; y < 20; y++)
            image.setRGB(x, y, (x < 20 ? Color.RED : Color.BLUE).getRGB());
        ImageIO.write(image, "png", path.toFile());
    }

    private static JSONObject box(int x) {
        return new JSONObject().put("x", x).put("y", 0).put("width", 20).put("height", 20);
    }

    private static Annotation annotation(MediaAsset asset, JSONObject parameters) {
        Feature feature = new Feature(new FeatureType("org.ecocean.boundingBox"), parameters);
        asset.addFeature(feature);
        return new Annotation("species", feature);
    }

    private static MarkedIndividual identity(String id) {
        MarkedIndividual identity = mock(MarkedIndividual.class);
        when(identity.getId()).thenReturn(id);
        when(identity.getDisplayName()).thenReturn("Example");
        return identity;
    }

    @Test void requiresEveryCoordinateAndValidatesStoredValuesBeforeTruncating() {
        MediaAsset asset = asset("photo.png");
        for (String key : List.of("x", "y", "width", "height")) {
            JSONObject missing = box(0);
            missing.remove(key);
            assertNull(candidate(annotation(asset, missing)));
            for (Object value : List.of(JSONObject.NULL, "bad", "NaN", "Infinity", 1L << 32, true))
                assertNull(candidate(annotation(asset, box(0).put(key, value))));
        }
        assertNull(candidate(annotation(asset, box(0).put("width", 0.9))));
        assertNull(candidate(annotation(asset, box(0).put("theta", "bad"))));
        assertNull(candidate(annotation(asset, null)));
        assertNotNull(candidate(annotation(asset, box(0).put("x", "1.5").put("width", 10.7))));
    }

    @Test void distinguishesUnityFromMissingAmbiguousOrMalformedGeometry() {
        MediaAsset asset = asset("photo.png");
        assertNull(candidate(new Annotation("species", new ArrayList<Feature>())));
        Annotation unity = new Annotation("species", asset);
        assertNotNull(candidate(unity));
        unity.getFeature().setParameters(box(5));
        assertNull(candidate(unity));
        unity.getFeature().setParametersAsString("not JSON");
        assertNull(candidate(unity));
        Annotation cropped = annotation(asset, box(0));
        Feature other = new Feature(new FeatureType("other"), null);
        asset.addFeature(other);
        cropped.addFeature(other);
        assertNotNull(candidate(cropped));
        cropped.addFeature(asset.generateUnityFeature());
        assertNull(candidate(cropped));
    }

    @Test void keepsEveryVectorAndSelectsOnlySuccessfulViews() throws Exception {
        MediaAsset asset = asset("photo.png");
        writePhoto(asset.localPath());
        MediaAsset broken = asset("unreadable.png");
        Files.writeString(broken.localPath(), "not an image");
        MarkedIndividual identity = identity("first");
        float[] vector = {1};
        gallery.add(identity, annotation(asset, null), vector);
        for (Annotation unusable : List.of(annotation(asset, box(40)), annotation(broken, box(0)))) {
            unusable.setViewpoint("left");
            gallery.add(identity, unusable, vector);
        }
        Annotation substitute = annotation(asset, box(0));
        substitute.setViewpoint("frontleft");
        gallery.add(identity, substitute, vector);
        Annotation rightView = annotation(asset, box(20));
        rightView.setViewpoint("right");
        gallery.add(identity, rightView, vector);
        gallery.add(identity, annotation(asset("unused.png"), box(0)), vector);
        try (MockedConstruction<Shepherd> db = mockConstruction(Shepherd.class)) {
            MobilePackArchive.Individual result = gallery.withReferences("test", work, job).get(0);
            assertTrue(db.constructed().isEmpty(), "No fallback fetch when a retained view is usable");
            assertEquals(6, result.embeddings.size());
            gallery.recordMembers(job);
            assertEquals(identity.getId(), job.getJSONObject("mobileMembers").getString(result.id));
            assertEquals(result.name, job.getJSONObject("mobileNames").getString(result.id));
            assertEquals(2, result.photos.size());
            BufferedImage left = ImageIO.read(result.photos.get(0).toFile());
            BufferedImage right = ImageIO.read(result.photos.get(1).toFile());
            assertEquals(20, left.getWidth());
            assertEquals(20, right.getWidth());
            assertTrue(new Color(left.getRGB(15, 0)).getRed() > 240);
            assertTrue(new Color(right.getRGB(0, 0)).getBlue() > 240);
        }
    }

    @Test void oneIntentionalWholePhotoCanBeFetchedAndRotated() throws Exception {
        MediaAsset asset = asset("remote.png");
        doReturn("Rotate 90 CW").when(asset).getRotationInfo();
        doAnswer(invocation -> { writePhoto(asset.localPath()); return true; }).when(asset).cacheLocal();
        gallery.add(identity("first"), new Annotation("species", asset), new float[] {1});
        verify(asset, never()).cacheLocal();
        try (MockedConstruction<Shepherd> db = mockConstruction(Shepherd.class,
                (s, c) -> when(s.getMediaAsset(asset.getId())).thenReturn(asset))) {
            MobilePackArchive.Individual result = gallery.withReferences("test", work, job).get(0);
            verify(asset).cacheLocal();
            verify(db.constructed().get(0)).rollbackAndClose();
            assertEquals(1, result.photos.size());
            BufferedImage whole = ImageIO.read(result.photos.get(0).toFile());
            assertEquals(20, whole.getWidth());
            assertEquals(40, whole.getHeight());
        }
    }

    @Test void triesAnotherAnnotationAfterFailedDownloads() throws Exception {
        MediaAsset unavailable = asset("unavailable.png");
        unavailable.setId(1);
        doThrow(new IllegalStateException("Unavailable")).when(unavailable).cacheLocal();
        MediaAsset incomplete = asset("partial.png");
        incomplete.setId(2);
        doAnswer(invocation -> { writePhoto(incomplete.localPath()); return false; }).when(incomplete).cacheLocal();
        MediaAsset local = asset("photo.png");
        writePhoto(local.localPath());
        MarkedIndividual first = identity("first");
        int index = 0;
        for (MediaAsset asset : List.of(unavailable, incomplete, incomplete, local)) {
            Annotation annotation = annotation(asset, box(0));
            annotation.setId("annotation-" + index++);
            gallery.add(first, annotation, new float[] {1});
        }
        try (MockedConstruction<Shepherd> db = mockConstruction(Shepherd.class, (s, c) -> {
            when(s.getMediaAsset("1")).thenReturn(unavailable);
            when(s.getMediaAsset("2")).thenReturn(incomplete);
        })) {
            MobilePackArchive.Individual result = gallery.withReferences("test", work, job).get(0);
            assertEquals(4, result.embeddings.size());
            assertEquals(1, result.photos.size());
            assertEquals(2, db.constructed().size());
            for (Shepherd session : db.constructed()) verify(session).rollbackAndClose();
        }
    }

    @Test void aFailureWritingTheJpegStopsTheExport() throws Exception {
        MediaAsset asset = asset("photo.png");
        writePhoto(asset.localPath());
        gallery.add(identity("first"), annotation(asset, box(0)), new float[] {1});
        assertThrows(IOException.class, () -> gallery.withReferences("test", work.resolve("absent"), job));
        assertFalse(job.has("missingReferences"));
    }

    @Test void reportsAllAnimalsWithoutReferencesEvenWhenAnotherAnimalHasTheSameName() throws Exception {
        MediaAsset asset = asset("photo.png");
        writePhoto(asset.localPath());
        float[] vector = {1};
        gallery.add(identity("first"), annotation(asset, box(40)), vector);
        gallery.add(identity("second"), annotation(asset, box(0)), vector);
        gallery.add(identity("third"), annotation(asset, null), vector);
        Exception failure = assertThrows(IllegalArgumentException.class, () -> gallery.withReferences("test", work, job));
        assertFalse(failure.getMessage().contains("first"));
        JSONArray missing = job.getJSONArray("missingReferences");
        assertEquals(2, missing.length());
        assertEquals("first", missing.getJSONObject(0).getString("individualId"));
        assertEquals("third", missing.getJSONObject(1).getString("individualId"));
        assertEquals("Example", missing.getJSONObject(0).getString("displayName"));
    }
}
