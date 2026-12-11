package org.ecocean.scheduled;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Properties;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Runs a scheduled merge through real DataNucleus against real Postgres. mergeIndividual deletes
 * every scheduled merge still pointing at the secondary individual, which used to include the
 * running task itself, so the task threw before the secondary individual was thrown away and
 * left it behind with no encounters (#1893).
 */
@Testcontainers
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

    // skip auto indexing so no IndexingManager worker PMs keep transactions open past tearDown
    private static MarkedIndividual storeIndividual(Shepherd sh, String name) {
        Encounter enc = new Encounter();

        enc.setSkipAutoIndexing(true);
        sh.storeNewEncounter(enc);
        MarkedIndividual indiv = new MarkedIndividual(name, enc);
        indiv.setSkipAutoIndexing(true);
        sh.storeNewMarkedIndividual(indiv);
        return indiv;
    }

    @Test void executeMergesEncountersAndThrowsAwaySecondary() {
        Shepherd sh = new Shepherd("context0");

        sh.setAction("ScheduledIndividualMergeDbTest");
        sh.beginDBTransaction();
        try {
            ScheduledIndividualMerge task =
                (ScheduledIndividualMerge)sh.getWildbookScheduledTask(taskId);
            assertNotNull(task);
            task.execute(sh);
            sh.commitDBTransaction();
        } finally {
            sh.closeDBTransaction();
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

    @Test void throwingAwayAnIndividualRemovesMergesThatPointAtIt() {
        Shepherd sh = new Shepherd("context0");

        sh.setAction("ScheduledIndividualMergeDbTest.throwAway");
        sh.beginDBTransaction();
        try {
            MarkedIndividual indiv = sh.getMarkedIndividual(completedPrimaryId);
            Encounter enc = indiv.getEncounters().get(0);
            indiv.removeEncounter(enc);
            enc.setIndividual(null);
            sh.throwAwayMarkedIndividual(indiv);
            sh.commitDBTransaction();
        } finally {
            sh.closeDBTransaction();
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
