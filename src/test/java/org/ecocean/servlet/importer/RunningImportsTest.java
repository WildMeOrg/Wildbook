package org.ecocean.servlet.importer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class RunningImportsTest {
    final String id = UUID.randomUUID().toString();

    @Test void runningFromStartToFinish() {
        assertFalse(RunningImports.isRunning("context0", id));
        RunningImports.Mark mark = RunningImports.start("context0", id);
        assertTrue(RunningImports.isRunning("context0", id));
        mark.finish();
        mark.finish(); // a repeat does nothing
        assertFalse(RunningImports.isRunning("context0", id));
    }

    @Test void onlyThatImportInThatContext() {
        RunningImports.Mark mark = RunningImports.start("context0", id);
        try {
            assertFalse(RunningImports.isRunning("context1", id));
            assertFalse(RunningImports.isRunning("context0", UUID.randomUUID().toString()));
            assertFalse(RunningImports.isRunning("context0", null));
        } finally {
            mark.finish();
        }
    }

    @Test void paddedIdIsTheSameImport() {
        // Shepherd.getImportTask trims, so " id " would load (and delete) the running task
        RunningImports.Mark mark = RunningImports.start("context0", id);
        try {
            assertTrue(RunningImports.isRunning("context0", " " + id + " "));
        } finally {
            mark.finish();
        }
    }

    @Test void finishingOneMarkLeavesAnother() {
        RunningImports.Mark refused = RunningImports.start("context0", id);
        RunningImports.Mark running = RunningImports.start("context0", id);
        refused.finish();
        assertTrue(RunningImports.isRunning("context0", id));
        running.finish();
        assertFalse(RunningImports.isRunning("context0", id));
    }
}
