package org.ecocean.export;

import javax.servlet.http.HttpServletRequest;
import org.ecocean.servlet.export.EncounterAnnotationExportExcelFile;
import org.ecocean.servlet.export.ExportFileFormat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AnnotationExportFilenameTest {
    private static final String DATE = "\\d{4}-\\d{2}-\\d{2}";

    private static void assertFilename(String username, ExportFileFormat format, String pattern) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteUser()).thenReturn(username);
        String name = new EncounterAnnotationExportFile(request, null, format).getName();
        assertTrue(name.matches(pattern), name);
    }

    @Test void quotesAndPathSeparatorsCannotTruncateEitherDownloadName() {
        String username = "River\"Jo/Lee";
        assertFilename(username, EncounterAnnotationExportExcelFile.DEFAULT_FORMAT,
            "AnnotnExp_River_Jo_Lee_" + DATE + "\\.xlsx");
        assertFilename(username, ExportFileFormat.CSV,
            "AnnotnExp_River_Jo_Lee_" + DATE + "\\.csv");
    }

    @Test void missingOrBlankUsernameKeepsTheDateOnlyName() {
        assertFilename(null, ExportFileFormat.XLSX, "AnnotnExp_" + DATE + "\\.xlsx");
        assertFilename("  ", ExportFileFormat.CSV, "AnnotnExp_" + DATE + "\\.csv");
    }
}
