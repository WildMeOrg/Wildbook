package org.ecocean.ia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.ecocean.Encounter;
import org.ecocean.api.bulk.BulkImporter;
import org.ecocean.api.bulk.BulkValidator;
import org.ecocean.media.MediaAsset;
import org.ecocean.shepherd.core.Shepherd;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

/** A bulk-import row creates an encounter; it never loads or changes an existing one. */
@Testcontainers
class BulkImporterEncounterIdDbTest extends IdentificationDbTestSupport {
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
}
