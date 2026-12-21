package org.ecocean.api.bulk;

import java.util.*;
import javax.jdo.PersistenceManager;
import javax.servlet.ServletException;
import org.ecocean.*;
import org.ecocean.media.MediaAsset;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** An import only creates encounters: an ID that already names one fails the import, untouched. */
class BulkImporterExistingEncounterTest {
    private static final String TAKEN = "3f6a1c2e-0b7d-4e5f-9a8b-1c2d3e4f5a6b";

    private static JSONObject row() {
        return new JSONObject().put("Encounter.year", 2026).put("Encounter.genus", "Manta")
            .put("Encounter.specificEpithet", "birostris").put("Encounter.submitterID", "importer")
            .put("Encounter.sex", "female");
    }

    @Test void existingEncounterIdFailsTheImportAndLeavesTheEncounterAlone() throws Exception {
        Shepherd sh = mock(Shepherd.class);
        when(sh.getContext()).thenReturn("context0");
        PersistenceManager pm = mock(PersistenceManager.class);
        when(sh.getPM()).thenReturn(pm);
        when(sh.getUser(anyString())).thenReturn(mock(User.class));
        when(sh.isValidTaxonomyName(anyString())).thenReturn(true);
        when(sh.getOrCreateOccurrence(any())).thenAnswer(inv -> new Occurrence(Util.generateUUID()));
        Encounter existing = new Encounter();
        existing.setId(TAKEN);
        existing.setSubmitterID("owner");
        existing.setYear(2001);
        existing.setSex("male");
        when(sh.getEncounter(TAKEN)).thenReturn(existing);

        // a new encounter first, so the failure comes after a row was already processed
        List<Map<String, Object> > validated = new ArrayList<Map<String, Object> >();
        validated.add(BulkImportUtil.validateRow(row(), sh));
        validated.add(BulkImportUtil.validateRow(row().put("Encounter.id", TAKEN), sh));
        try (MockedStatic<MediaAsset> media = mockStatic(MediaAsset.class)) {
            BulkImporter importer = new BulkImporter(null, validated, null, null, sh);
            ServletException ex = assertThrows(ServletException.class, importer::createImport);
            assertTrue(ex.getMessage().contains("Encounter ID unavailable"), ex.getMessage());
        }
        assertEquals("owner", existing.getSubmitterID());
        assertEquals(2001, existing.getYear());
        assertEquals("male", existing.getSex());
        assertTrue(existing.getAnnotations() == null || existing.getAnnotations().isEmpty());
        // nothing reached persistence
        verify(pm, never()).makePersistent(any());
        verify(sh, never()).storeNewEncounter(any());
        verify(sh, never()).storeNewEncounter(any(), any());
        verify(sh, never()).storeNewOccurrence(any());
    }

    // a tolerant import: the validator's own output goes to the importer, as BulkImport does
    @Test void aTakenIdToleratedByValidationNeverReachesTheExistingEncounter() throws Exception {
        for (String field : new String[] { "Encounter.id", "Encounter.catalogNumber" }) {
            Shepherd sh = mock(Shepherd.class);
            when(sh.getContext()).thenReturn("context0");
            when(sh.getPM()).thenReturn(mock(PersistenceManager.class));
            when(sh.getUser(anyString())).thenReturn(mock(User.class));
            when(sh.isValidTaxonomyName(anyString())).thenReturn(true);
            when(sh.getOrCreateOccurrence(any())).thenAnswer(inv -> new Occurrence(Util.generateUUID()));
            Encounter existing = new Encounter();
            existing.setId(TAKEN);
            existing.setSubmitterID("owner");
            when(sh.getEncounter(anyString())).thenReturn(existing); // any lookup would find it
            GroupedRows g;
            try (MockedStatic<BulkImportUtil> util = mockStatic(BulkImportUtil.class, CALLS_REAL_METHODS)) {
                util.when(() -> BulkImportUtil.encounterIdsInUse(anyCollection(), any())).thenReturn(
                    new HashSet<String>(List.of(TAKEN)));
                g = GroupCollapse.collapse(List.of(row().put(field, TAKEN.toUpperCase())), sh, true, 4);
            }
            Object cell = g.mergedRows().get(0).get(field);
            assertTrue(cell instanceof BulkValidatorException, field + " -> " + cell);
            assertTrue(((BulkValidatorException)cell).isType(BulkValidatorException.TYPE_ID_UNAVAILABLE),
                field + " -> " + cell);
            try (MockedStatic<MediaAsset> media = mockStatic(MediaAsset.class)) {
                BulkImporter importer = new BulkImporter(null, g.mergedRows(), null, null, sh);
                importer.createImport();
                assertEquals(1, importer.getEncounters().size(), field);
                assertNotEquals(TAKEN, importer.getEncounters().get(0).getId().toLowerCase(), field);
            }
            verify(sh, never()).getEncounter(anyString());
            assertEquals("owner", existing.getSubmitterID(), field);
        }
    }

    @Test void aNewIdRepeatedInOneImportIsOneEncounter() throws Exception {
        Shepherd sh = mock(Shepherd.class);
        when(sh.getContext()).thenReturn("context0");
        when(sh.getPM()).thenReturn(mock(PersistenceManager.class));
        when(sh.getUser(anyString())).thenReturn(mock(User.class));
        when(sh.isValidTaxonomyName(anyString())).thenReturn(true);
        when(sh.getOrCreateOccurrence(any())).thenAnswer(inv -> new Occurrence(Util.generateUUID()));
        List<Map<String, Object> > validated = new ArrayList<Map<String, Object> >();
        validated.add(BulkImportUtil.validateRow(row().put("Encounter.id", TAKEN), sh));
        validated.add(BulkImportUtil.validateRow(row().put("Encounter.id", TAKEN), sh));
        try (MockedStatic<MediaAsset> media = mockStatic(MediaAsset.class)) {
            BulkImporter importer = new BulkImporter(null, validated, null, null, sh);
            importer.createImport();
            assertEquals(1, importer.getEncounters().size());
            assertEquals(TAKEN, importer.getEncounters().get(0).getId());
        }
        verify(sh, times(1)).getEncounter(TAKEN); // looked up once, then served from the import
    }
}
