package org.ecocean.export;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Vector;
import javax.servlet.http.HttpServletRequest;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.ecocean.Encounter;
import org.ecocean.EncounterQueryProcessor;
import org.ecocean.EncounterQueryResult;
import org.ecocean.media.MediaAsset;
import org.ecocean.servlet.export.ExportFileFormat;
import org.ecocean.shepherd.core.Shepherd;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class AnnotationExportVisibilityTest {
    @Test void hiddenMediaCannotAddCsvColumnsOrRows() throws Exception {
        checkVisibility(ExportFileFormat.CSV);
    }

    @Test void hiddenMediaCannotAddXlsxColumnsOrRows() throws Exception {
        checkVisibility(ExportFileFormat.XLSX);
    }

    private static void checkVisibility(ExportFileFormat format) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getScheme()).thenReturn("https");
        when(request.getServerName()).thenReturn("wildbook.example.test");
        when(request.getContextPath()).thenReturn("");
        when(request.getServerPort()).thenReturn(443);
        when(request.getRemoteUser()).thenReturn("researcher");
        Shepherd db = mock(Shepherd.class);
        Encounter visible = mock(Encounter.class);
        Encounter hidden = mock(Encounter.class);
        when(visible.getCatalogNumber()).thenReturn("visible");
        when(visible.canUserAccess(request)).thenReturn(true);
        MediaAsset visiblePhoto = mock(MediaAsset.class);
        when(visiblePhoto.getFilename()).thenReturn("visible.jpg");
        when(visible.getMedia()).thenReturn(new ArrayList<>(List.of(visiblePhoto)));
        when(hidden.getCatalogNumber()).thenReturn("hidden");
        when(hidden.canUserAccess(request)).thenReturn(false);
        ArrayList<MediaAsset> photos = new ArrayList<>();
        for (int i = 0; i < 3; i++) photos.add(mock(MediaAsset.class));
        when(hidden.getMedia()).thenReturn(photos);

        EncounterQueryResult query = mock(EncounterQueryResult.class);
        try (MockedStatic<EncounterQueryProcessor> processor =
            mockStatic(EncounterQueryProcessor.class)) {
            processor.when(() -> EncounterQueryProcessor.processQuery(same(db), same(request),
                anyString())).thenReturn(query);

            when(query.getResult()).thenReturn(new Vector<>(List.of(visible)));
            List<List<String>> baseline = exportRows(request, db, format, 0);
            assertEquals(2, baseline.size(), "header and one visible row");
            assertTrue(baseline.get(0).contains("Encounter.mediaAsset0"));

            when(query.getResult()).thenReturn(new Vector<>(List.of(hidden, visible)));
            List<List<String>> restricted = exportRows(request, db, format, 1);
            assertFalse(restricted.get(0).contains("Encounter.mediaAsset1"),
                "hidden photos must not add a second media column");
            assertEquals(baseline, restricted, "hidden encounters must not change the export");

            // The same photos should widen the export once the requester has access.
            when(hidden.canUserAccess(request)).thenReturn(true);
            List<List<String>> shared = exportRows(request, db, format, 0);
            assertEquals(3, shared.size(), "header and both encounter rows");
            assertTrue(shared.get(0).contains("Encounter.mediaAsset2"));
        }
    }

    private static List<List<String>> exportRows(HttpServletRequest req, Shepherd db,
        ExportFileFormat format, int hiddenCount) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        EncounterAnnotationExportFile export = new EncounterAnnotationExportFile(req, db, format);
        assertEquals(hiddenCount, export.writeToStream(bytes).size());
        List<List<String>> result = new ArrayList<>();
        if (format == ExportFileFormat.CSV) {
            try (CSVParser csv = CSVParser.parse(bytes.toString(StandardCharsets.UTF_8),
                CSVFormat.DEFAULT)) {
                for (CSVRecord record : csv) {
                    List<String> cells = new ArrayList<>();
                    for (String value : record) cells.add(value);
                    result.add(cells);
                }
            }
        } else {
            try (XSSFWorkbook workbook = new XSSFWorkbook(
                new ByteArrayInputStream(bytes.toByteArray()))) {
                for (Row row : workbook.getSheetAt(0)) {
                    List<String> cells = new ArrayList<>();
                    for (int col = 0; col < row.getLastCellNum(); col++) {
                        Cell cell = row.getCell(col);
                        cells.add(cell == null ? null : cell.getStringCellValue());
                    }
                    result.add(cells);
                }
            }
        }
        return result;
    }
}
