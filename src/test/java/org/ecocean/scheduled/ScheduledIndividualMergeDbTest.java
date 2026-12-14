package org.ecocean.scheduled;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;

import java.util.List;
import java.util.Properties;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.OpenSearch;
import org.ecocean.StartupWildbook;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.ecocean.social.Relationship;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Runs scheduled merges the way the scheduler thread does, through real DataNucleus against real
 * Postgres. Merging used to delete every scheduled merge pointing at the secondary individual,
 * including the running task, so the task threw before the secondary individual was thrown away
 * and left it behind with no encounters (#1893). The cleanup now lives in throwAwayMarkedIndividual
 * and the running task lets go of the secondary individual first. The tests run in order because
 * the scheduler runs every pending task, so the failing merge is only scheduled once the first
 * one is done.
 */
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ScheduledIndividualMergeDbTest {
    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("wildbook_test")
            .withUsername("wildbook")
            .withPassword("wildbook");

    static String primaryId;
    static String secondaryId;
    static String taskId;
    static String completedPrimaryId;
    static String completedTaskId;

    @BeforeAll
    static void setUp() throws Exception {
        CommonConfiguration.initialize("context0", new Properties());

        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        TestPMFUtil.closePMF("context0");

        Shepherd sh = new Shepherd("context0", props);
        MarkedIndividual primary;
        MarkedIndividual secondary;
        MarkedIndividual completedPrimary;
        MarkedIndividual completedSecondary;
        try {
            sh.beginDBTransaction();
            primary = storeIndividual(sh, "Primary");
            secondary = storeIndividual(sh, "Secondary");
            primaryId = primary.getId();
            secondaryId = secondary.getId();
            completedPrimary = storeIndividual(sh, "CompletedPrimary");
            completedSecondary = storeIndividual(sh, "CompletedSecondary");
            completedPrimaryId = completedPrimary.getId();
            sh.commitDBTransaction();
        } catch (Exception e) {
            sh.rollbackDBTransaction();
            sh.closeDBTransaction();
            throw e;
        }
        try {
            ScheduledIndividualMerge task = new ScheduledIndividualMerge(primary, secondary,
                System.currentTimeMillis(), "researcher");
            assertTrue(sh.storeNewScheduledIndividualMerge(task));
            taskId = task.getId();

            // a merge that already ran keeps its row, like denied merges do
            ScheduledIndividualMerge completed = new ScheduledIndividualMerge(completedPrimary,
                completedSecondary, System.currentTimeMillis(), "researcher");
            completed.setTaskComplete();
            assertTrue(sh.storeNewScheduledIndividualMerge(completed));
            completedTaskId = completed.getId();
        } finally {
            sh.closeDBTransaction();
        }
    }

    @AfterAll
    static void tearDown() {
        TestPMFUtil.closePMF("context0");
    }

    // skip auto indexing so no IndexingManager worker PMs keep transactions open past tearDown.
    // the scheduler loads these same instances, since one PersistenceManager holds one per object
    private static void skipIndexing(MarkedIndividual indiv) {
        if (indiv == null) return;
        indiv.setSkipAutoIndexing(true);
        for (Encounter enc : indiv.getEncounters()) enc.setSkipAutoIndexing(true);
    }

    private static MarkedIndividual storeIndividual(Shepherd sh, String name) {
        Encounter enc = new Encounter();

        enc.setSkipAutoIndexing(true);
        sh.storeNewEncounter(enc);
        MarkedIndividual indiv = new MarkedIndividual(name, enc);
        indiv.setSkipAutoIndexing(true);
        sh.storeNewMarkedIndividual(indiv);
        return indiv;
    }

    // unindexing a thrown away object builds a real OpenSearch and runs it in the background
    @Test @Order(1) void executeMergesEncountersAndThrowsAwaySecondary() {
        Shepherd sh = new Shepherd("context0");

        sh.setAction("ScheduledIndividualMergeDbTest");
        try (MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
        MockedConstruction<OpenSearch> oc = mockConstruction(OpenSearch.class)) {
            skipIndexing(sh.getMarkedIndividual(primaryId));
            skipIndexing(sh.getMarkedIndividual(secondaryId));
            StartupWildbook.runScheduledTasks(sh);
        } finally {
            sh.rollbackAndClose();
        }

        Shepherd check = new Shepherd("context0");
        check.setAction("ScheduledIndividualMergeDbTest.check");
        check.beginDBTransaction();
        try {
            assertNull(check.getMarkedIndividual(secondaryId),
                "secondary individual should be thrown away after the merge");

            MarkedIndividual primary = check.getMarkedIndividual(primaryId);
            assertNotNull(primary);
            assertEquals(2, primary.getEncounters().size());

            WildbookScheduledTask task = check.getWildbookScheduledTask(taskId);
            assertNotNull(task, "the running task should not delete itself");
            assertTrue(task.isTaskComplete());
            assertNull(((ScheduledIndividualMerge)task).getSecondaryIndividual());
        } finally {
            check.rollbackDBTransaction();
            check.closeDBTransaction();
        }
    }

    @Test @Order(2) void failedMergeRollsBackAndKeepsTheTaskPending() throws Exception {
        String failPrimaryId;
        String failSecondaryId;
        String failTaskId;
        String failSecondaryIndividualId;
        Shepherd setup = new Shepherd("context0");
        setup.setAction("ScheduledIndividualMergeDbTest.fail.setup");
        try {
            setup.beginDBTransaction();
            MarkedIndividual primary = storeIndividual(setup, "FailPrimary");
            MarkedIndividual secondary = storeIndividual(setup, "FailSecondary");
            failPrimaryId = primary.getId();
            failSecondaryId = secondary.getId();
            failSecondaryIndividualId = secondary.getIndividualID();
            // mergeIndividual used to commit as soon as it moved a relationship
            MarkedIndividual partner = storeIndividual(setup, "FailPartner");
            setup.getPM().makePersistent(new Relationship("social", secondary, partner));
            setup.commitDBTransaction();
            ScheduledIndividualMerge task = new ScheduledIndividualMerge(primary, secondary,
                System.currentTimeMillis() - 1, "researcher");
            assertTrue(setup.storeNewScheduledIndividualMerge(task));
            failTaskId = task.getId();
        } finally {
            setup.rollbackAndClose();
        }

        Shepherd sh = spy(new Shepherd("context0"));
        sh.setAction("ScheduledIndividualMergeDbTest.fail");
        doThrow(new RuntimeException("throwing away failed")).when(sh)
            .throwAwayMarkedIndividual(any(MarkedIndividual.class));
        try (MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
        MockedConstruction<OpenSearch> oc = mockConstruction(OpenSearch.class)) {
            skipIndexing(sh.getMarkedIndividual(failPrimaryId));
            skipIndexing(sh.getMarkedIndividual(failSecondaryId));
            StartupWildbook.runScheduledTasks(sh);
        } finally {
            sh.rollbackAndClose();
        }

        Shepherd check = new Shepherd("context0");
        check.setAction("ScheduledIndividualMergeDbTest.fail.check");
        check.beginDBTransaction();
        try {
            ScheduledIndividualMerge task =
                (ScheduledIndividualMerge)check.getWildbookScheduledTask(failTaskId);
            assertNotNull(task);
            assertFalse(task.isTaskComplete(), "a failed merge should stay pending");
            assertNotNull(task.getSecondaryIndividual(),
                "a failed merge should keep the individual it was meant to merge");

            MarkedIndividual secondary = check.getMarkedIndividual(failSecondaryId);
            assertNotNull(secondary);
            assertEquals(1, secondary.getEncounters().size());
            assertEquals(1, check.getMarkedIndividual(failPrimaryId).getEncounters().size());
            List<Relationship> rels =
                check.getAllRelationshipsForMarkedIndividual(failSecondaryIndividualId);
            assertEquals(1, rels.size(), "the relationship should still point at the secondary");
        } finally {
            check.rollbackDBTransaction();
            check.closeDBTransaction();
        }
    }

    @Test @Order(3) void throwingAwayAnIndividualRemovesMergesThatPointAtIt() {
        Shepherd sh = new Shepherd("context0");

        sh.setAction("ScheduledIndividualMergeDbTest.throwAway");
        sh.beginDBTransaction();
        try (MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
        MockedConstruction<OpenSearch> oc = mockConstruction(OpenSearch.class)) {
            MarkedIndividual indiv = sh.getMarkedIndividual(completedPrimaryId);
            skipIndexing(indiv);
            Encounter enc = indiv.getEncounters().get(0);
            indiv.removeEncounter(enc);
            enc.setIndividual(null);
            sh.throwAwayMarkedIndividual(indiv);
            sh.commitDBTransaction();
        } finally {
            sh.rollbackAndClose();
        }

        Shepherd check = new Shepherd("context0");
        check.setAction("ScheduledIndividualMergeDbTest.throwAway.check");
        check.beginDBTransaction();
        try {
            assertNull(check.getMarkedIndividual(completedPrimaryId));
            assertNull(check.getWildbookScheduledTask(completedTaskId));
        } finally {
            check.rollbackDBTransaction();
            check.closeDBTransaction();
        }
    }
}
