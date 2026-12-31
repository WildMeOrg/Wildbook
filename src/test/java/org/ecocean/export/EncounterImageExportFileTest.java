package org.ecocean.export;

import org.ecocean.Annotation;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.media.Feature;
import org.ecocean.media.MediaAsset;
import org.ecocean.security.HiddenEncReporter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Vector;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EncounterImageExportFileTest {
    @Test
    void writeTo_skipsEncountersFlaggedByHiddenEncReporter() throws Exception {
        Encounter hidden = mock(Encounter.class);
        when(hidden.getCatalogNumber()).thenReturn("hidden-enc");

        Encounter visible = mock(Encounter.class);
        when(visible.getCatalogNumber()).thenReturn("visible-enc");
        when(visible.getAnnotations()).thenReturn(new java.util.ArrayList<>());

        Vector<Encounter> encs = new Vector<>();
        encs.add(hidden);
        encs.add(visible);

        HiddenEncReporter reporter = mock(HiddenEncReporter.class);
        when(reporter.contains(hidden)).thenReturn(true);
        when(reporter.contains(visible)).thenReturn(false);

        EncounterImageExportFile sut = new EncounterImageExportFile(
            encs,
            new HashMap<String, MarkedIndividual>(),
            -1,
            EnumSet.noneOf(EncounterImageExportFile.ExportOptions.class),
            reporter);

        try (ZipOutputStream zos = new ZipOutputStream(new ByteArrayOutputStream())) {
            assertDoesNotThrow(() -> sut.writeTo(zos));
        }

        // Hidden encounter must short-circuit before any annotation/media access.
        verify(hidden, never()).getAnnotations();
        // Visible encounter is examined for annotations (none here, so the inner loop is empty).
        verify(visible, times(1)).getAnnotations();
    }

    @Test
    void writeTo_exportsTheWholePhotoForAWholePhotoAnnotationOnARotatedAsset(@TempDir Path dir)
    throws Exception {
        Path photo = dir.resolve("photo.png");
        ImageIO.write(new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB), "png", photo.toFile());
        MediaAsset asset = mock(MediaAsset.class);
        when(asset.webURL()).thenReturn(photo.toUri().toURL());
        when(asset.getRotationInfo()).thenReturn("Right side, top (Rotate 90 CW)");
        when(asset.getWidth()).thenReturn(40d);
        when(asset.getHeight()).thenReturn(20d);
        Feature wholePhoto = mock(Feature.class);
        when(wholePhoto.isUnity()).thenReturn(true);
        when(wholePhoto.getMediaAsset()).thenReturn(asset);
        Annotation annotation = new Annotation("Testus testus", wholePhoto);
        annotation.setMatchAgainst(true);
        annotation.setViewpoint("left");
        Encounter encounter = mock(Encounter.class);
        when(encounter.getAnnotations()).thenReturn(new ArrayList<>(List.of(annotation)));

        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(zip)) {
            new EncounterImageExportFile(List.of(encounter), new HashMap<>(), -1,
                EnumSet.of(EncounterImageExportFile.ExportOptions.IncludeUnidentifiedEncounters),
                null).writeTo(zos);
        }

        ZipInputStream entries = new ZipInputStream(new ByteArrayInputStream(zip.toByteArray()));
        entries.getNextEntry();
        BufferedImage exported = ImageIO.read(entries);
        assertEquals(20, exported.getWidth());
        assertEquals(40, exported.getHeight());
    }
}
