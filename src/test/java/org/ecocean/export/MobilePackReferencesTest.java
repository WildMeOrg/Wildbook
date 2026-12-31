package org.ecocean.export;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;
import org.ecocean.Annotation;
import org.ecocean.Keyword;
import org.ecocean.MarkedIndividual;
import org.ecocean.export.MobilePackArchive.Individual;
import org.ecocean.export.MobilePackReferences.View;
import org.ecocean.media.MediaAsset;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;

class MobilePackReferencesTest {
    @TempDir Path work;
    private static final float[] SAME = {1, 0};
    private static final String SITE = "https://wildbook.example.org";
    private final MobilePackJobs.Gallery gallery = new MobilePackJobs.Gallery(SITE);
    private final MarkedIndividual animal = new MarkedIndividual();

    private MediaAsset file(String name, String... keywords) {
        MediaAsset asset = spy(new MediaAsset());
        doReturn(work.resolve(name + ".png")).when(asset).localPath();
        for (String keyword : keywords) asset.addKeyword(new Keyword(keyword));
        return asset;
    }

    private static BufferedImage checker(int size, int contrast) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++)
                image.setRGB(x, y, (x + y) % 2 == 0 ? 0 : contrast * 0x010101);
        return image;
    }

    private MediaAsset photo(int contrast, String... keywords) throws Exception {
        MediaAsset asset = file("checker-" + contrast, keywords);
        ImageIO.write(checker(256, contrast), "png", asset.localPath().toFile());
        return asset;
    }

    private static Annotation annotation(MediaAsset asset, String label) {
        Annotation annotation = new Annotation("species", asset);
        annotation.setViewpoint(label);
        return annotation;
    }

    private static void assertPhoto(Path path, int contrast) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(checker(256, contrast), "jpg", bytes);
        assertArrayEquals(bytes.toByteArray(), Files.readAllBytes(path));
    }

    private Individual result() throws Exception {
        return gallery.withReferences("test", work, new JSONObject()).get(0);
    }

    @Test void recognizesTheWildbookLabelsAndNoArbitrarySuffixes() {
        Set<String> labels = new HashSet<>(Annotation.getAllValidViewpoints());
        assertEquals(26, labels.size());
        for (String label : labels) {
            String axis = label.contains("left") ? "LEFT" : label.contains("right") ? "RIGHT"
                : label.contains("down") ? "DOWN" : label.contains("up") ? "UP"
                : label.equals("front") ? "FRONT" : "BACK";
            assertEquals(View.valueOf(axis), View.of(label), label);
        }
        for (String other : new String[] {null, "", "fluke", "looksleft", "upside", "backward"})
            assertEquals(View.UNKNOWN, View.of(other));
    }

    @Test void publishesAllSixViewsInStableOrderWithTheCuratedDefaultFirst() throws Exception {
        gallery.add(animal, annotation(photo(160), "back"), SAME);
        gallery.add(animal, annotation(photo(128), "front"), SAME);
        gallery.add(animal, annotation(photo(96), "downfront"), SAME);
        gallery.add(animal, annotation(photo(64), "up"), SAME);
        gallery.add(animal, annotation(photo(32), " RIGHT "), SAME);
        gallery.add(animal, annotation(photo(0, " pRoFiLePhOtO "), "back"), SAME);
        gallery.add(animal, annotation(photo(192), "upfrontleft"), SAME);
        Individual result = result();
        assertEquals(7, result.embeddings.size());
        assertEquals(6, result.photos.size());
        int i = 0;
        for (int contrast : List.of(0, 192, 32, 64, 96, 128))
            assertPhoto(result.photos.get(i++), contrast);
    }

    @Test void exactOutranksAStarredCompoundAndExclusionOutranksAStar() throws Exception {
        gallery.add(animal, annotation(photo(200, "ProfilePhoto"), "frontleft"), SAME);
        gallery.add(animal, annotation(photo(80), "left"), SAME);
        gallery.add(animal, annotation(photo(255, "ProfilePhoto", " nOpRoFiLePhOtO "), "left"), SAME);
        Individual result = result();
        assertEquals(3, result.embeddings.size());
        assertEquals(1, result.photos.size());
        assertPhoto(result.photos.get(0), 80);
    }

    @Test void anAnimalWithOnlyExcludedPhotosIsReportedPrivately() throws Exception {
        JSONObject job = new JSONObject();
        gallery.add(animal, annotation(photo(240, "NoProfilePhoto"), null), SAME);
        assertThrows(IllegalArgumentException.class, () -> gallery.withReferences("test", work, job));
        assertEquals(animal.getId(), job.getJSONArray("missingReferences").getJSONObject(0).getString("individualId"));
    }

    @Test void countsAnimalsOnceAndKeepsExactlyTenPercent() throws Exception {
        MediaAsset left = photo(64), right = photo(128);
        for (int count : List.of(10, 11, 20, 21, 30)) {
            MobilePackJobs.Gallery pack = new MobilePackJobs.Gallery(SITE);
            for (int n = 0; n < count; n++) {
                MarkedIndividual identity = new MarkedIndividual();
                // The more prevalent view should come first even if it follows left in the enum.
                pack.add(identity, annotation(right, "right"), SAME);
                if (n < count / 10) {
                    pack.add(identity, annotation(left, "frontleft"), SAME);
                    pack.add(identity, annotation(left, "left"), SAME);
                }
            }
            Individual first = pack.withReferences("test", work, new JSONObject()).get(0);
            assertEquals(count % 10 == 0 ? 2 : 1, first.photos.size(), "Pack size " + count);
            assertPhoto(first.photos.get(0), 128);
        }
    }

    @Test void dropsAViewBelowThresholdAfterFailedDecodingAndReusesItForFallback() throws Exception {
        MediaAsset right = photo(64), left = photo(128, "ProfilePhoto"), damaged = file("damaged");
        Files.writeString(damaged.localPath(), "invalid image");
        // Left has three nominal animals but only two usable references out of 21.
        for (int n = 0; n < 21; n++) {
            MarkedIndividual identity = new MarkedIndividual();
            if (n < 3) gallery.add(identity, annotation(n == 2 ? damaged : left, "left"), SAME);
            if (n == 0) gallery.add(identity, annotation(photo(192), "other"), SAME);
            else gallery.add(identity, annotation(right, "right"), SAME);
        }
        List<Individual> results = gallery.withReferences("test", work, new JSONObject());
        for (Individual result : results) assertEquals(1, result.photos.size());
        assertPhoto(results.get(0).photos.get(0), 128);
        assertPhoto(results.get(1).photos.get(0), 64);
        try (var files = Files.list(work)) {
            assertEquals(21, files.filter(f -> f.toString().endsWith(".jpg")).count());
        }
    }

    @Test void withoutViewLabelsTheSharperOfTwoWinsEvenForDissimilarEmbeddings() throws Exception {
        gallery.add(animal, annotation(photo(0), null), SAME);
        gallery.add(animal, annotation(photo(200), "unknown"), new float[] {-500, 0});
        Individual result = result();
        assertEquals(1, result.photos.size());
        assertPhoto(result.photos.get(0), 200);
    }

    private static float[] vector(double degrees, int length) {
        double theta = Math.toRadians(degrees);
        return new float[] {(float)(length * Math.cos(theta)), (float)(length * Math.sin(theta))};
    }

    @Test void comparesTheMostTypicalHalfRoundedUpAndKeepsOriginalVectorOrderAndMagnitudes() throws Exception {
        for (int size : List.of(3, 4, 5)) {
            MobilePackJobs.Gallery pack = new MobilePackJobs.Gallery(SITE);
            List<float[]> originals = new ArrayList<>();
            // In a pool of five, 35, 20 and 10 degrees are closest to the mean direction.
            // The sharp outlier at 110 degrees has a much greater norm.
            int[] angles = {110, 0, 10, 20, 35};
            int[] contrasts = {255, 20, 160, 40, 60};
            for (int i = 0; i < size; i++) {
                float[] v = vector(angles[i], i == 0 ? 10_000 : 1);
                originals.add(v.clone());
                pack.add(animal, annotation(photo(contrasts[i]), "left"), v);
            }
            Individual found = pack.withReferences("test", work, new JSONObject()).get(0);
            assertPhoto(found.photos.get(0), 160);
            for (int i = 0; i < size; i++) assertArrayEquals(originals.get(i), found.embeddings.get(i));
        }
    }

    @Test void advancesPastAnUnreadableTypicalPhotoWithoutFetchingTheOutlier() throws Exception {
        MediaAsset damaged = file("corrupt");
        Files.writeString(damaged.localPath(), "not an image");
        gallery.add(animal, annotation(damaged, "left"), vector(20, 1));
        gallery.add(animal, annotation(photo(0), "left"), vector(10, 1));
        gallery.add(animal, annotation(photo(120), "left"), vector(0, 1));
        MediaAsset remote = file("outlier");
        remote.setId(10);
        gallery.add(animal, annotation(remote, "left"), vector(110, 1));
        try (MockedConstruction<Shepherd> db = mockConstruction(Shepherd.class)) {
            assertPhoto(result().photos.get(0), 120);
            assertTrue(db.constructed().isEmpty());
        }
    }

    @Test void breaksTypicalityTiesWithSharpnessAndFocusTiesWithAnnotationId() throws Exception {
        List<Annotation> pool = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Annotation ann = annotation(photo(i < 2 ? 0 : 160, "ProfilePhoto"), "left");
            ann.setId("a" + i);
            pool.add(ann);
        }
        // Negating a pattern gives it the same variance but a distinguishable JPEG.
        MediaAsset negative = file("negative", "ProfilePhoto");
        BufferedImage image = checker(256, 160);
        for (int y = 0; y < 256; y++)
            for (int x = 0; x < 256; x++) image.setRGB(x, y, ~image.getRGB(x, y));
        ImageIO.write(image, "png", negative.localPath().toFile());
        pool.set(3, annotation(negative, "left"));
        pool.get(3).setId("a3");
        for (int run = 0; run < 2; run++) {
            MobilePackJobs.Gallery pack = new MobilePackJobs.Gallery(SITE);
            for (Annotation a : pool) pack.add(animal, a, SAME);
            assertPhoto(pack.withReferences("test", work, new JSONObject()).get(0).photos.get(0), 160);
            Collections.reverse(pool);
        }
    }

    @Test void aBadColourProfileAfterDecodingDoesNotPreventUsingAnotherPhoto() throws Exception {
        Annotation broken = annotation(photo(200), "left"), valid = annotation(photo(90), "left");
        broken.setId("first");
        valid.setId("second");
        gallery.add(animal, broken, SAME);
        gallery.add(animal, valid, SAME);
        try (var focus = mockStatic(ReferenceSharpness.class)) {
            focus.when(() -> ReferenceSharpness.variance(any(), any()))
                .thenThrow(new java.awt.color.CMMException("Invalid image colour profile"));
            assertPhoto(result().photos.get(0), 90);
            focus.verify(() -> ReferenceSharpness.variance(any(), any()));
        }
    }

    @Test void invalidVectorsCannotEnterTheRankingEvenIfThePhotoIsExcluded() {
        Annotation hidden = annotation(file("hidden", "NoProfilePhoto"), null);
        for (float value : new float[] {0, Float.NaN, Float.POSITIVE_INFINITY})
            assertThrows(IllegalArgumentException.class, () -> gallery.add(animal, hidden, new float[] {value}));
    }

    @Test void measuresTheFourNeighbourLaplacianAt256PixelsWithoutCountingTheBorder() {
        double sharp = ReferenceSharpness.variance(checker(256, 255), null);
        assertEquals(1020.0 * 1020, sharp);
        assertEquals(0, ReferenceSharpness.variance(checker(256, 0), null));
        assertTrue(ReferenceSharpness.variance(checker(32, 255), null) < sharp / 10);
        assertEquals(0, ReferenceSharpness.variance(checker(1024, 255), null));
        assertEquals(0, ReferenceSharpness.variance(new BufferedImage(1, 256, BufferedImage.TYPE_INT_RGB), null));
        BufferedImage transparent = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        transparent.setRGB(70, 90, 0x00ffffff);
        assertEquals(0, ReferenceSharpness.variance(transparent, null));
    }

    @Test void excludesWhitePaddingFromARotatedCropAtAnyScale() {
        for (int side : List.of(100, 256, 550)) {
            BufferedImage image = new BufferedImage(side * 2, side, BufferedImage.TYPE_INT_RGB);
            String exif = "Rotate 90 CW";
            ReferenceCrop.PackBox box = ReferenceCrop.PackBox.from(
                new double[] {-side / 4, side / 2, side, side}, Math.PI / 7);
            BufferedImage crop = box.crop(image, exif);
            assertTrue(ReferenceSharpness.variance(crop, null) > 0);
            assertEquals(0, ReferenceSharpness.variance(crop, box.content(side * 2, side, exif)));
        }
    }
}
