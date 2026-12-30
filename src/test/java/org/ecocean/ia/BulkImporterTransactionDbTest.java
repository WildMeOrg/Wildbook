package org.ecocean.ia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mockStatic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.ecocean.Encounter;
import org.ecocean.api.bulk.BulkImporter;
import org.ecocean.api.bulk.BulkValidator;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
import org.ecocean.servlet.importer.ImportTask;
import org.ecocean.shepherd.core.Shepherd;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The bulk-import servlet writes the ImportTask's final status on the Shepherd it gave the
 * importer, then checks commitDBTransactionWithStatus(): false means "not saved", and the import
 * is then reported failed and never handed to detection. A non-deferred createImport() saves
 * through Shepherd.persistAndCommit, which commits the caller's transaction as it goes, so it
 * must return with an active transaction, or an import that saved anything reads as unsaved.
 * A deferred import (the submissions API) must never commit the caller's transaction at all.
 */
@Testcontainers
class BulkImporterTransactionDbTest extends IdentificationDbTestSupport {
    static final String RESERVED = "processing-foreground";

    static Map<String, Object> row(Shepherd sh, String file) throws Exception {
        Map<String, Object> m = new HashMap<String, Object>();
        put(m, sh, "Encounter.genus", "Pseudobatos");
        put(m, sh, "Encounter.specificEpithet", "lentiginosus");
        put(m, sh, "Encounter.year", 2020);
        put(m, sh, "Encounter.submitterID", "public");
        put(m, sh, "Encounter.mediaAsset0", file);
        return m;
    }

    static void put(Map<String, Object> m, Shepherd sh, String name, Object value) throws Exception {
        m.put(name, new BulkValidator(name, value, sh));
    }

    // the task as BulkImport.reserveImportTask leaves it: committed before the import starts
    static void reserve(String importId) {
        Shepherd sh = open("reserve");
        try {
            ImportTask task = new ImportTask(null, importId);
            task.setStatus(RESERVED);
            task.setEncounters(new ArrayList<Encounter>());
            sh.storeNewImportTask(task);
            sh.commitDBTransaction();
        } finally {
            sh.rollbackAndClose();
        }
    }

    // runs a real non-deferred import on sh and marks its task "imported", as the servlet does
    static List<String> importAndMark(Shepherd sh, String importId) throws Exception {
        MediaAsset ma = boxedAsset(sh);
        Map<String, MediaAsset> maMap = new HashMap<String, MediaAsset>();
        maMap.put("a.jpg", ma);
        List<Map<String, Object> > rows = new ArrayList<Map<String, Object> >();
        rows.add(row(sh, "a.jpg"));
        List<String> encIds = new ArrayList<String>();
        try (MockedStatic<MediaAsset> media = mockStatic(MediaAsset.class, CALLS_REAL_METHODS)) {
            media.when(() -> MediaAsset.updateStandardChildrenBackground(anyString(), any(List.class), any(Runnable.class))).thenAnswer(inv -> null);
            BulkImporter imp = new BulkImporter(importId, rows, maMap, null, sh);
            imp.createImport();
            for (Encounter enc : imp.getEncounters()) encIds.add(enc.getId());
            assertTrue(sh.isDBTransactionActive(), "createImport returns with an active transaction when entered with one");
            ImportTask task = sh.getImportTask(importId);
            assertNotNull(task, importId);
            task.setEncounters(imp.getEncounters());
            task.setStatus("imported");
            sh.storeNewImportTask(task);
        }
        return encIds;
    }

    // the task as a fresh Shepherd sees it: its status, then its encounter ids
    static List<String> reloadTask(String importId) {
        Shepherd check = open("check");
        try {
            ImportTask task = check.getImportTask(importId);
            assertNotNull(task, importId);
            List<String> seen = new ArrayList<String>();
            seen.add(task.getStatus());
            if (task.getEncounters() != null) for (Encounter enc : task.getEncounters()) seen.add(enc.getId());
            return seen;
        } finally {
            check.rollbackAndClose();
        }
    }

    static void assertEncountersSaved(List<String> encIds) {
        assertEquals(1, encIds.size());
        Shepherd check = open("check-encounters");
        try {
            for (String id : encIds) assertNotNull(check.getEncounter(id), id);
        } finally {
            check.rollbackAndClose();
        }
    }

    @Test void finalTaskUpdateCommitsAfterAnImport() throws Exception {
        String importId = nextImportId();
        reserve(importId);
        Shepherd sh = open("import");
        List<String> encIds;
        boolean committed;
        try {
            encIds = importAndMark(sh, importId);
            committed = sh.commitDBTransactionWithStatus();
        } finally {
            sh.rollbackAndClose();
        }
        assertTrue(committed, "the servlet's final commit reports the import saved");
        List<String> expected = new ArrayList<String>();
        expected.add("imported");
        expected.addAll(encIds);
        assertEquals(expected, reloadTask(importId), "status and encounters of the saved task");
        assertEncountersSaved(encIds);
    }

    @Test void finalTaskUpdateRollsBackWithItsTransaction() throws Exception {
        String importId = nextImportId();
        reserve(importId);
        Shepherd sh = open("import");
        List<String> encIds;
        try {
            encIds = importAndMark(sh, importId);
        } finally {
            sh.rollbackAndClose();
        }
        // the task update belongs to the caller's transaction, not to a write outside it
        assertEquals(List.of(RESERVED), reloadTask(importId), "the reserved task, unchanged");
        // the import's own rows were committed by persistAndCommit
        assertEncountersSaved(encIds);
    }

    @Test void aSightingThatCannotBeSavedFailsTheImport() throws Exception {
        Shepherd sh = open("import-unsaved-sighting");
        try {
            Map<String, Object> tooLong = row(sh, "a.jpg");
            tooLong.remove("Encounter.mediaAsset0");
            put(tooLong, sh, "Encounter.sightingID", "s".repeat(150)); // the column holds 100 characters
            List<Map<String, Object> > rows = new ArrayList<Map<String, Object> >();
            rows.add(tooLong);
            BulkImporter imp = new BulkImporter(nextImportId(), rows, null, null, sh);
            javax.servlet.ServletException ex = org.junit.jupiter.api.Assertions.assertThrows(
                javax.servlet.ServletException.class, imp::createImport);
            // the first commit fails, which is the encounter's
            assertTrue(ex.getMessage().contains("could not save"), ex.getMessage());
            assertTrue(ex.getMessage().contains("maximum length of 100"), ex.getMessage());
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void anEncounterIdAlreadyInTheDatabaseIsRefused() throws Exception {
        String existingId = java.util.UUID.randomUUID().toString();
        Shepherd setup = open("existing-encounter");
        try {
            Encounter existing = new Encounter();
            existing.setId(existingId);
            existing.setGenus("Manta");
            existing.setSpecificEpithet("birostris");
            existing.setSubmitterID("someone-else");
            assertEquals(existingId, setup.storeNewEncounter(existing, existingId));
        } finally {
            setup.rollbackAndClose();
        }
        String importId = nextImportId();
        Shepherd sh = open("import-existing-id");
        try {
            MediaAsset ma = boxedAsset(sh);
            Map<String, MediaAsset> maMap = new HashMap<String, MediaAsset>();
            maMap.put("a.jpg", ma);
            Map<String, Object> taken = row(sh, "a.jpg");
            put(taken, sh, "Encounter.id", existingId.toUpperCase()); // matched case-insensitively
            List<Map<String, Object> > rows = new ArrayList<Map<String, Object> >();
            rows.add(taken);
            BulkImporter imp = new BulkImporter(importId, rows, maMap, null, sh);
            javax.servlet.ServletException ex = org.junit.jupiter.api.Assertions.assertThrows(
                javax.servlet.ServletException.class, imp::createImport);
            assertTrue(ex.getMessage().contains("Encounter ID unavailable"), ex.getMessage());
            assertTrue(imp.getEncounters().isEmpty(), "no row was processed");
        } finally {
            sh.rollbackAndClose();
        }
        Shepherd check = open("check-existing");
        try {
            Encounter stored = check.getEncounter(existingId);
            assertNotNull(stored);
            assertEquals("Manta", stored.getGenus());
            assertEquals("someone-else", stored.getSubmitterID());
            assertTrue(stored.getAnnotations() == null || stored.getAnnotations().isEmpty(),
                "no photo was added");
        } finally {
            check.rollbackAndClose();
        }
    }

    @Test void deferredImportLeavesTheCallersTransactionUncommitted() throws Exception {
        String importId = nextImportId();
        Shepherd sh = open("deferred-import");
        List<String> encIds = new ArrayList<String>();
        int maId;
        try {
            MediaAsset ma = boxedAsset(sh);
            maId = ma.getIdInt();
            Map<String, MediaAsset> maMap = new HashMap<String, MediaAsset>();
            maMap.put("a.jpg", ma);
            List<Map<String, Object> > rows = new ArrayList<Map<String, Object> >();
            rows.add(row(sh, "a.jpg"));
            BulkImporter imp = new BulkImporter(importId, rows, maMap, null, sh).deferSideEffects((i, enc) -> {});
            imp.createImport();
            for (Encounter enc : imp.getEncounters()) encIds.add(enc.getId());
            assertTrue(sh.isDBTransactionActive(), "the caller's transaction is still open");
        } finally {
            sh.rollbackAndClose();
        }
        assertEquals(1, encIds.size());
        // a commit followed by a reopen would leave these behind
        Shepherd check = open("check-deferred");
        try {
            assertNull(check.getEncounter(encIds.get(0)), "the encounter went with the rollback");
            assertNull(MediaAssetFactory.load(maId, check), "the photo went with the rollback");
        } finally {
            check.rollbackAndClose();
        }
    }
}
