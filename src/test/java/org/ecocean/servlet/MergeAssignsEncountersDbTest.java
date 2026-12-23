package org.ecocean.servlet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.Principal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import javax.servlet.ServletConfig;
import javax.servlet.ServletContext;
import javax.servlet.RequestDispatcher;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.OpenSearch;
import org.ecocean.StartupWildbook;
import org.ecocean.User;
import org.ecocean.scheduled.ScheduledIndividualMerge;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.ecocean.social.Membership;
import org.ecocean.social.Relationship;
import org.ecocean.social.SocialUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Unnamed encounters picked together with two individuals join the kept individual as part of the
 * merge: with it, or not at all. Runs the servlet and the scheduled task through real DataNucleus
 * against real Postgres, and reads the result back through a fresh Shepherd.
 */
@Testcontainers
@Timeout(60)
@ResourceLock("wildbook.context0.pmf") // all classes share the static context0 PMF cache
class MergeAssignsEncountersDbTest {
    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("wildbook_test")
            .withUsername("wildbook")
            .withPassword("wildbook");

    private static final String RESEARCHER = "researcher";
    private static final String SOMEONE_ELSE = "someone-else";

    private String primaryId;
    private String secondaryId;
    private String otherId;
    private String looseId;
    private String looseId2;
    private int status;
    private String body;
    private String locationRole;

    private interface Work { void run(Shepherd sh) throws Exception; }

    @BeforeAll static void setUpDb() throws Exception {
        CommonConfiguration.initialize("context0", new Properties());
        openDb();
        // create these tables now: on a new database that needs locks a running merge would hold
        for (Class<?> type : new Class<?>[] { MarkedIndividual.class, Relationship.class,
            Membership.class, SocialUnit.class, ScheduledIndividualMerge.class }) {
            inTransaction(sh -> sh.getPM().newQuery(type).executeList());
        }
        inTransaction(sh -> {
            for (String name : new String[] { RESEARCHER, SOMEONE_ELSE }) {
                sh.getPM().makePersistent(new User(name, "x", "x"));
            }
        });
    }

    private static void openDb() {
        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateAll", "true"); // as in jdoconfig.properties
        TestPMFUtil.closePMF("context0");
        new Shepherd("context0", props).closeDBTransaction();
    }

    @AfterAll static void tearDownDb() {
        TestPMFUtil.closePMF("context0");
    }

    @BeforeEach void storeRecords() throws Exception {
        inTransaction(sh -> {
            primaryId = storeIndividual(sh, "Primary", RESEARCHER);
            secondaryId = storeIndividual(sh, "Secondary", RESEARCHER);
            otherId = storeIndividual(sh, "Other", RESEARCHER);
            looseId = storeEncounter(sh, RESEARCHER).getId();
            looseId2 = storeEncounter(sh, RESEARCHER).getId();
        });
    }

    // ---- merging right away ----

    @Test void encountersJoinTheKeptIndividualWithTheMerge() throws Exception {
        post(false, looseId, looseId2);
        assertEquals(200, status, body);
        inTransaction(sh -> {
            assertNull(sh.getMarkedIndividual(secondaryId));
            assertEquals(4, sh.getMarkedIndividual(primaryId).getEncounters().size());
            assertEquals(primaryId, sh.getEncounter(looseId).getIndividualID());
            assertEquals(primaryId, sh.getEncounter(looseId2).getIndividualID());
        });
    }

    @Test void mergeWithoutEncountersStillWorks() throws Exception {
        post(false);
        assertEquals(200, status, body);
        inTransaction(sh -> assertEquals(2,
            sh.getMarkedIndividual(primaryId).getEncounters().size()));
    }

    @Test void aRefusedMergeAssignsNothing() throws Exception {
        inTransaction(sh -> {
            SocialUnit unit = new SocialUnit("unit-" + primaryId);
            unit.addMember(new Membership(sh.getMarkedIndividual(primaryId), "matriarch"));
            unit.addMember(new Membership(sh.getMarkedIndividual(secondaryId), "calf"));
            sh.getPM().makePersistent(unit);
        });
        post(false, looseId);
        assertEquals(409, status, body);
        assertNothingChanged();
    }

    @Test void anEncounterNamedMeanwhileStopsTheMerge() throws Exception {
        inTransaction(sh -> assign(sh, looseId2, otherId));
        post(false, looseId, looseId2);
        assertEquals(409, status, body);
        assertTrue(body.contains(looseId2), body);
        inTransaction(sh -> {
            assertNotNull(sh.getMarkedIndividual(secondaryId));
            assertNull(sh.getEncounter(looseId).getIndividualID());
            assertEquals(otherId, sh.getEncounter(looseId2).getIndividualID());
        });
    }

    @Test void anEncounterAlreadyOnEitherIndividualIsFine() throws Exception {
        inTransaction(sh -> assign(sh, looseId, secondaryId));
        post(false, looseId);
        assertEquals(200, status, body);
        inTransaction(sh -> assertEquals(primaryId, sh.getEncounter(looseId).getIndividualID()));
    }

    @Test void anUnknownEncounterStopsTheMerge() throws Exception {
        post(false, looseId, "no-such-encounter");
        assertEquals(400, status, body);
        assertNothingChanged();
    }

    // ---- permission ----

    @Test void anEncounterTheUserMayNotEditStopsTheMerge() throws Exception {
        String[] theirs = new String[1];
        inTransaction(sh -> theirs[0] = storeEncounter(sh, SOMEONE_ELSE).getId());
        post(false, looseId, theirs[0]);
        assertEquals(403, status, body);
        assertNothingChanged();
        inTransaction(sh -> assertNull(sh.getEncounter(theirs[0]).getIndividualID()));
    }

    @Test void assigningNeedsAnIndividualTheUserCanSee() throws Exception {
        String[] hidden = new String[1];
        inTransaction(sh -> hidden[0] = storeIndividual(sh, "Hidden", SOMEONE_ELSE));
        String visible = primaryId;
        primaryId = hidden[0];
        post(false, looseId);
        assertEquals(403, status, body);
        primaryId = visible;
        assertNothingChanged();
        assertEquals(0, pendingMerges().size());
    }

    // a location role lets the user edit this encounter, but its owner still gets a say
    @Test void anotherOwnersEncounterMakesTheMergeWaitForThem() throws Exception {
        String[] theirs = new String[1];
        inTransaction(sh -> {
            Encounter enc = storeEncounter(sh, SOMEONE_ELSE);
            enc.setLocationID("site-1");
            theirs[0] = enc.getId();
        });
        locationRole = "site-1";
        post(false, looseId, theirs[0]);
        assertEquals(200, status, body);
        assertTrue(body.contains("Pending"), body);
        assertNothingChanged();
        inTransaction(sh -> {
            assertNull(sh.getEncounter(theirs[0]).getIndividualID());
            ScheduledIndividualMerge merge = null;
            for (ScheduledIndividualMerge m : sh.getAllIncompleteScheduledIndividualMerges()) {
                if (m.getSecondaryIndividual().getId().equals(secondaryId)) merge = m;
            }
            assertNotNull(merge);
            assertTrue(merge.isUserParticipent(SOMEONE_ELSE), "the owner can object");
            merge.setTaskDeniedStateForUser(SOMEONE_ELSE, true);
            assertTrue(merge.isDenied());
        });
    }

    // ---- merging after the waiting period ----

    @Test void aScheduledMergeAssignsWhenItRuns() throws Exception {
        String taskId = scheduleWith(looseId, looseId2);
        assertNothingChanged();
        // while it waits, one encounter is named and must keep that name
        inTransaction(sh -> assign(sh, looseId2, otherId));
        runTask(taskId);
        inTransaction(sh -> {
            assertTrue(sh.getWildbookScheduledTask(taskId).isTaskComplete());
            assertNull(sh.getMarkedIndividual(secondaryId));
            assertEquals(primaryId, sh.getEncounter(looseId).getIndividualID());
            assertEquals(otherId, sh.getEncounter(looseId2).getIndividualID());
            assertEquals(3, sh.getMarkedIndividual(primaryId).getEncounters().size());
        });
    }

    @Test void aScheduledMergeSkipsDeletedEncounters() throws Exception {
        String taskId = scheduleWith(looseId, looseId2);
        inTransaction(sh -> sh.getPM().deletePersistent(sh.getEncounter(looseId2)));
        runTask(taskId);
        inTransaction(sh -> {
            assertTrue(sh.getWildbookScheduledTask(taskId).isTaskComplete());
            assertEquals(primaryId, sh.getEncounter(looseId).getIndividualID());
        });
    }

    @Test void aScheduledMergeThatFailsAssignsNothing() throws Exception {
        String taskId = scheduleWith(looseId);
        inTransaction(sh -> {
            SocialUnit unit = new SocialUnit("unit-" + primaryId);
            unit.addMember(new Membership(sh.getMarkedIndividual(primaryId), "matriarch"));
            unit.addMember(new Membership(sh.getMarkedIndividual(secondaryId), "calf"));
            sh.getPM().makePersistent(unit);
        });
        runTask(taskId);
        assertNothingChanged();
        inTransaction(sh -> assertFalse(sh.getWildbookScheduledTask(taskId).isTaskComplete()));
    }

    // a merge that was already waiting when the server was upgraded: its table has no such column
    @Test void aMergeScheduledBeforeTheUpgradeRuns() throws Exception {
        String taskId = scheduleWith();
        TestPMFUtil.closePMF("context0");
        try (Connection db = DriverManager.getConnection(postgres.getJdbcUrl(),
            postgres.getUsername(), postgres.getPassword());
        Statement sql = db.createStatement()) {
            sql.execute(
                "ALTER TABLE \"WILDBOOKSCHEDULEDTASK\" DROP COLUMN \"ENCOUNTERIDSTOASSIGN\"");
        }
        openDb();
        // the hourly job is what meets the old table first, and adds the column
        Shepherd job = new Shepherd("context0");
        try (MockedStatic<OpenSearch> os = quietOpenSearch();
        MockedConstruction<OpenSearch> oc = mockConstruction(OpenSearch.class)) {
            StartupWildbook.runScheduledTasks(job);
        } finally {
            job.rollbackAndClose();
        }
        runTask(taskId); // not due for two weeks, so run it directly
        inTransaction(sh -> {
            assertTrue(sh.getWildbookScheduledTask(taskId).isTaskComplete());
            assertNull(sh.getMarkedIndividual(secondaryId));
        });
    }

    // ---- the page ----

    @Test void thePageOnlyReads() throws Exception {
        String jsp = new String(Files.readAllBytes(Paths.get("src/main/webapp/merge.jsp")), "UTF-8");
        assertFalse(jsp.contains("setIndividual("), "opening the page must not assign encounters");
        assertFalse(jsp.contains("commitDBTransaction"), "opening the page must not save anything");
        assertTrue(jsp.contains("\"encounterId\": encounterIds"), "confirming sends the encounters");
    }

    // ---- helpers ----

    private static void inTransaction(Work work) throws Exception {
        Shepherd sh = new Shepherd("context0");
        sh.setAction("MergeAssignsEncountersDbTest");
        sh.beginDBTransaction();
        try (MockedStatic<OpenSearch> os = quietOpenSearch();
        MockedConstruction<OpenSearch> oc = mockConstruction(OpenSearch.class)) {
            work.run(sh);
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally {
            sh.rollbackAndClose();
        }
    }

    // no indexing work, whose worker threads would outlive the test's database
    private static MockedStatic<OpenSearch> quietOpenSearch() {
        MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
        os.when(OpenSearch::skipAutoIndexing).thenReturn(true);
        return os;
    }

    private static Encounter storeEncounter(Shepherd sh, String owner) {
        Encounter enc = new Encounter();
        enc.setSkipAutoIndexing(true);
        enc.setId(java.util.UUID.randomUUID().toString());
        enc.setSubmitterID(owner);
        sh.getPM().makePersistent(enc);
        return enc;
    }

    private static String storeIndividual(Shepherd sh, String name, String owner) {
        MarkedIndividual indiv = new MarkedIndividual(name, storeEncounter(sh, owner));
        indiv.setSkipAutoIndexing(true);
        sh.getPM().makePersistent(indiv);
        return indiv.getId();
    }

    private static void assign(Shepherd sh, String encId, String indivId) {
        sh.getEncounter(encId).setIndividual(sh.getMarkedIndividual(indivId));
    }

    private void assertNothingChanged() throws Exception {
        inTransaction(sh -> {
            assertEquals(1, sh.getMarkedIndividual(primaryId).getEncounters().size());
            assertEquals(1, sh.getMarkedIndividual(secondaryId).getEncounters().size());
            assertNull(sh.getEncounter(looseId).getIndividualID());
            assertNull(sh.getEncounter(looseId2).getIndividualID());
        });
    }

    private List<ScheduledIndividualMerge> pendingMerges() throws Exception {
        List<ScheduledIndividualMerge> found = new ArrayList<>();
        inTransaction(sh -> {
            for (ScheduledIndividualMerge m : sh.getAllIncompleteScheduledIndividualMerges()) {
                if (m.getSecondaryIndividual().getId().equals(secondaryId)) found.add(m);
            }
        });
        return found;
    }

    // someone else's encounter on the secondary individual is what makes the merge wait
    private String scheduleWith(String... encIds) throws Exception {
        String[] id = new String[1];
        inTransaction(sh -> secondaryId = storeIndividual(sh, "TheirSecondary", SOMEONE_ELSE));
        post(false, encIds);
        assertEquals(200, status, body);
        assertTrue(body.contains("Pending"), body);
        inTransaction(sh -> {
            for (ScheduledIndividualMerge m : sh.getAllIncompleteScheduledIndividualMerges()) {
                if (m.getSecondaryIndividual().getId().equals(secondaryId)) id[0] = m.getId();
            }
        });
        assertNotNull(id[0], "the merge should be waiting");
        return id[0];
    }

    private void runTask(String taskId) throws Exception {
        inTransaction(sh -> sh.getWildbookScheduledTask(taskId).execute(sh));
    }

    private void post(boolean admin, String... encIds) throws Exception {
        Principal user = mock(Principal.class);
        when(user.getName()).thenReturn(RESEARCHER);
        when(user.toString()).thenReturn(RESEARCHER); // what Shepherd.getUsername reads
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("context")).thenReturn("context0");
        when(request.getParameter("id1")).thenReturn(primaryId);
        when(request.getParameter("id2")).thenReturn(secondaryId);
        when(request.getParameterValues("encounterId")).thenReturn(
            encIds.length == 0 ? null : encIds);
        when(request.getUserPrincipal()).thenReturn(user);
        when(request.getRemoteUser()).thenReturn(RESEARCHER);
        when(request.isUserInRole("admin")).thenReturn(admin);
        if (locationRole != null) when(request.isUserInRole(locationRole)).thenReturn(true);

        StringWriter out = new StringWriter();
        int[] sent = { 200, -1 }; // closing the writer sends the response
        PrintWriter writer = new PrintWriter(out) {
            @Override public void close() {
                if (sent[1] < 0) sent[1] = sent[0];
                super.close();
            }
        };
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(writer);
        doAnswer(inv -> { sent[0] = inv.getArgument(0); return null; }).when(response)
            .setStatus(anyInt());
        ServletContext sc = mock(ServletContext.class);
        when(sc.getRequestDispatcher(ArgumentMatchers.anyString())).thenReturn(
            mock(RequestDispatcher.class));
        ServletConfig config = mock(ServletConfig.class);
        when(config.getServletContext()).thenReturn(sc);

        try (MockedStatic<OpenSearch> os = quietOpenSearch();
        MockedConstruction<OpenSearch> oc = mockConstruction(OpenSearch.class)) {
            MergeIndividual servlet = new MergeIndividual();
            servlet.init(config);
            servlet.doPost(request, response);
        }
        status = sent[1] < 0 ? sent[0] : sent[1];
        body = out.toString();
    }
}
