package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.invocation.InvocationOnMock;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The deferred unindex of a delete against REAL DataNucleus and REAL Postgres (#1828).
 *
 * The unit tests drive the listener with hand-made events. This one deletes an Encounter through
 * a real Shepherd, so it covers what only DataNucleus can show: which lifecycle callbacks fire
 * and when, that the deleted instance is never read after the delete, and that the request is
 * released by the real transaction's completion. A mocked IndexingManager records what it was
 * asked to do; the row is checked over plain JDBC.
 */
@Testcontainers
class IndexingDeferredUnindexDbTest {
    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("wildbook_test")
            .withUsername("wildbook")
            .withPassword("wildbook");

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
        // the first Shepherd built with these props creates the PMF every later Shepherd reuses
        new Shepherd("context0", props).closeDBTransaction();
    }

    @AfterAll
    static void tearDown() {
        TestPMFUtil.closePMF("context0");
    }

    // ---- helpers ------------------------------------------------------------------------------

    // A fresh committed encounter per test, since a test that commits its delete consumes it.
    private static String seedEncounter() {
        Shepherd sh = new Shepherd("context0");

        sh.setAction("IndexingDeferredUnindexDbTest.seed");
        try {
            sh.beginDBTransaction();
            Encounter enc = new Encounter();
            // keep seeding out of the indexing path entirely
            enc.setSkipAutoIndexing(true);
            String id = sh.storeNewEncounter(enc); // commits
            assertNotEquals("fail", id, "precondition: the encounter was stored");
            sh.commitDBTransaction();
            return id;
        } catch (RuntimeException e) {
            sh.rollbackDBTransaction();
            throw e;
        } finally {
            sh.closeDBTransaction();
        }
    }

    private static boolean rowExists(String encId) {
        String sql = "SELECT 1 FROM \"ENCOUNTER\" WHERE \"CATALOGNUMBER\" = ?";

        try (Connection c = DriverManager.getConnection(postgres.getJdbcUrl(),
            postgres.getUsername(), postgres.getPassword());
            PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, encId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new AssertionError("could not read the encounter row over JDBC", e);
        }
    }

    /** Records each document-delete handoff with whether the writer's tx was still active. */
    private static final class Recorder {
        final IndexingManager im = mock(IndexingManager.class);
        final List<String> handoffs = new ArrayList<String>();
        final List<Boolean> writerActiveAtHandoff = new ArrayList<Boolean>();

        Recorder(final Shepherd writer) {
            doAnswer((InvocationOnMock inv) -> {
                handoffs.add(inv.getArgument(2) + "/" + inv.getArgument(0) + "/" +
                    ((Class)inv.getArgument(1)).getSimpleName());
                writerActiveAtHandoff.add(writer.getPM().currentTransaction().isActive());
                return null;
            }).when(im).addUnindexQueueEntry(anyString(), any(), anyString());
        }
    }

    // Load and delete the encounter. DataNucleus fires preDelete here, and postDelete either here
    // or at the flush below, depending on whether it defers the datastore delete.
    private static void deleteEncounter(Shepherd sh, String encId) {
        Encounter enc = sh.getEncounter(encId);

        sh.throwAwayEncounter(enc);
        sh.getPM().flush();
    }

    // ---- the contract ---------------------------------------------------------------------------

    @Test void deleteCommits_unindexIsHandedOverOnceAfterCommit_byCapturedIndexAndId() {
        String encId = seedEncounter();
        Shepherd sh = new Shepherd("context0");
        Recorder rec = new Recorder(sh);

        sh.setAction("IndexingDeferredUnindexDbTest.commit");
        try (MockedStatic<IndexingManagerFactory> f = mockStatic(IndexingManagerFactory.class);
            MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class)) {
            f.when(IndexingManagerFactory::getIndexingManager).thenReturn(rec.im);
            os.when(OpenSearch::skipAutoIndexing).thenReturn(false);

            sh.beginDBTransaction();
            deleteEncounter(sh, encId);
            verifyNoInteractions(rec.im); // the delete is flushed but not committed

            sh.commitDBTransaction();
        } finally {
            sh.closeDBTransaction();
        }
        verify(rec.im, times(1)).addUnindexQueueEntry(encId, Encounter.class, "encounter");
        verify(rec.im, never()).addIndexingQueueEntry(anyString(), any(), anyBoolean());
        assertEquals(List.of("encounter/" + encId + "/Encounter"), rec.handoffs);
        assertEquals(List.of(false), rec.writerActiveAtHandoff,
            "the handoff must happen after the deleting transaction has ended");
        assertFalse(rowExists(encId), "the delete committed");
    }

    // #1828: before, the document was removed on flush and a rollback left a row with no
    // document until the reconciler's next sweep.
    @Test void deleteRollsBack_nothingIsUnindexed_andTheRowStays() {
        String encId = seedEncounter();
        Shepherd sh = new Shepherd("context0");
        Recorder rec = new Recorder(sh);

        sh.setAction("IndexingDeferredUnindexDbTest.rollback");
        try (MockedStatic<IndexingManagerFactory> f = mockStatic(IndexingManagerFactory.class);
            MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class)) {
            f.when(IndexingManagerFactory::getIndexingManager).thenReturn(rec.im);
            os.when(OpenSearch::skipAutoIndexing).thenReturn(false);

            sh.beginDBTransaction();
            deleteEncounter(sh, encId);
            sh.rollbackDBTransaction();
        } finally {
            sh.closeDBTransaction();
        }
        verifyNoInteractions(rec.im);
        assertTrue(rowExists(encId), "the rolled-back delete left the row in place");
    }
}
