package org.ecocean.social;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.OpenSearch;
import org.ecocean.Project;
import org.ecocean.User;
import org.ecocean.scheduled.ScheduledIndividualMerge;
import org.ecocean.scheduled.WildbookScheduledTask;
import org.ecocean.servlet.MergeIndividual;
import org.ecocean.servlet.ProjectGet;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * What a merge does to relationships and social units, through real DataNucleus against real
 * Postgres (#1897). Merging used to move every one of them over as is, which could tie an
 * individual to itself, repeat a relationship, or hide one of two memberships in the same unit.
 *
 * Each case runs through both merge paths on its own individuals: "secondary" is merged into
 * "primary", and the result is read back through a fresh Shepherd.
 */
@Testcontainers
@ResourceLock("wildbook.context0.pmf") // all classes share the static context0 PMF cache
class IndividualMergeSocialDataDbTest {
    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("wildbook_test")
            .withUsername("wildbook")
            .withPassword("wildbook");

    private enum Path { IMMEDIATE, SCHEDULED }

    private interface Work {
        void run(Shepherd sh)
        throws Exception;
    }

    private String primaryId;
    private String secondaryId;
    private String partnerId;
    private String otherPartnerId;
    private String taskId;

    @BeforeAll
    static void setUp() {
        CommonConfiguration.initialize("context0", new Properties());

        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        TestPMFUtil.closePMF("context0");
        new Shepherd("context0", props).closeDBTransaction();
    }

    @AfterAll
    static void tearDown() {
        TestPMFUtil.closePMF("context0");
    }

    // ---- cases ----

    @Test void siblingsDoNotBecomeTheirOwnSibling()
    throws Exception {
        for (Path path : Path.values()) {
            storeIndividuals();
            inTransaction(sh -> {
                sh.getPM().makePersistent(new Relationship("sibling", primary(sh), secondary(sh)));
                sh.getPM().makePersistent(new Relationship("sibling", secondary(sh), primary(sh)));
            });
            assertNull(merge(path), path.toString());
            inTransaction(sh -> {
                assertSecondaryIsGone(sh, path);
                assertEquals(0, relationships(sh).size(), path.toString());
            });
        }
    }

    // IDs but no encounters in the projects; the two projects share a prefix with a stray space, and
    // the user takes part in only one of them
    @Test void aProjectTheUserCannotSeeIsFoundByItsIds()
    throws Exception {
        storeIndividuals();
        String prefix = "PRJ-" + primaryId + " ";
        String username = "user-" + primaryId;
        inTransaction(sh -> {
            User user = new User(username, "x", "y");
            sh.getPM().makePersistent(user);
            primary(sh).addName(prefix, "1");
            secondary(sh).addName(prefix, "2");
            Project seen = new Project(prefix);
            seen.addUser(user);
            sh.getPM().makePersistent(seen);
        });
        inTransaction(sh -> assertFalse(ProjectGet.hasHiddenProjectConflict(
            List.of(primary(sh), secondary(sh)), sh.getUser(username), false, sh)));
        inTransaction(sh -> sh.getPM().makePersistent(new Project(prefix)));
        inTransaction(sh -> assertTrue(ProjectGet.hasHiddenProjectConflict(
            List.of(primary(sh), secondary(sh)), sh.getUser(username), false, sh)));
    }

    @Test void repeatedRelationshipsAreDroppedAndDifferentOnesMove()
    throws Exception {
        for (Path path : Path.values()) {
            storeIndividuals();
            inTransaction(sh -> {
                MarkedIndividual partner = sh.getMarkedIndividual(partnerId);
                sh.getPM().makePersistent(new Relationship("familial", primary(sh), partner,
                    "mother", "calf"));
                // the same thing from the secondary individual, on either end
                sh.getPM().makePersistent(new Relationship("familial", secondary(sh), partner,
                    "mother", "calf"));
                sh.getPM().makePersistent(new Relationship("familial", partner, secondary(sh),
                    "calf", "mother"));
                // not the same: another role, and another partner on the other end
                sh.getPM().makePersistent(new Relationship("familial", secondary(sh), partner,
                    "aunt", "calf"));
                sh.getPM().makePersistent(new Relationship("familial",
                    sh.getMarkedIndividual(otherPartnerId), secondary(sh), "calf", "mother"));
            });
            assertNull(merge(path), path.toString());
            inTransaction(sh -> {
                assertSecondaryIsGone(sh, path);
                List<String> found = new ArrayList<>();
                for (Relationship rel : relationships(sh)) {
                    assertEndsMatch(rel);
                    found.add(rel.getRoleFor(primary(sh)) + " of " +
                        rel.getOtherMarkedIndividual(primary(sh)).getId());
                }
                found.sort(null);
                List<String> expected = new ArrayList<>(List.of("mother of " + partnerId,
                    "aunt of " + partnerId, "mother of " + otherPartnerId));
                expected.sort(null);
                assertEquals(expected, found, path.toString());
            });
        }
    }

    @Test void membershipsMoveAndMatchingOnesAreDropped()
    throws Exception {
        for (Path path : Path.values()) {
            storeIndividuals();
            String shared = "shared-" + path;
            String onlySecondary = "only-secondary-" + path;
            inTransaction(sh -> {
                storeUnit(sh, shared, new Membership(primary(sh), "matriarch", 1000L, 2000L),
                    new Membership(secondary(sh), "matriarch", 1000L, 2000L),
                    new Membership(sh.getMarkedIndividual(partnerId), "calf"));
                storeUnit(sh, onlySecondary, new Membership(secondary(sh), "calf", 3000L));
            });
            assertNull(merge(path), path.toString());
            inTransaction(sh -> {
                assertSecondaryIsGone(sh, path);
                SocialUnit unit = sh.getSocialUnit(shared);
                assertEquals(2, unit.getAllMembers().size(), path.toString());
                List<Membership> ours = unit.getMembershipsForMarkedIndividual(primary(sh));
                assertEquals(1, ours.size(), path.toString());
                assertEquals("matriarch", ours.get(0).getRole());
                assertEquals(1000L, ours.get(0).getStartDateLong());
                assertEquals(2000L, ours.get(0).getEndDateLong());

                List<Membership> moved = sh.getSocialUnit(
                    onlySecondary).getMembershipsForMarkedIndividual(primary(sh));
                assertEquals(1, moved.size(), path.toString());
                assertEquals("calf", moved.get(0).getRole());
                assertEquals(3000L, moved.get(0).getStartDateLong());
                assertEquals(2, sh.getAllMembershipsReferencing(primary(sh)).size(),
                    path.toString());
            });
        }
    }

    @Test void differentMembershipsStopTheWholeMerge()
    throws Exception {
        for (Path path : Path.values()) {
            storeIndividuals();
            String role = "role-differs-" + path;
            String dates = "dates-differ-" + path;
            String fine = "fine-" + path;
            storeConflict(role, dates, fine);

            RuntimeException failure = merge(path);
            if (path == Path.IMMEDIATE) {
                assertTrue(failure instanceof SocialDataConflictException, "was " + failure);
                assertTrue(failure.getMessage().contains(role), failure.getMessage());
                assertTrue(failure.getMessage().contains(dates), failure.getMessage());
                assertFalse(failure.getMessage().contains(fine), failure.getMessage());
            }
            assertNothingMerged(role, dates, fine);
            if (path == Path.SCHEDULED) {
                inTransaction(sh -> {
                    WildbookScheduledTask task = sh.getWildbookScheduledTask(taskId);
                    assertFalse(task.isTaskComplete(), "a conflict should leave the task pending");
                    assertNotNull(((ScheduledIndividualMerge)task).getSecondaryIndividual());
                });
            }
        }
    }

    // the stored id and the object can differ on rows edited before this was fixed
    @Test void mismatchedEndpointsAreRepairedInsteadOfLeftDangling()
    throws Exception {
        for (Path path : Path.values()) {
            storeIndividuals();
            inTransaction(sh -> {
                MarkedIndividual partner = sh.getMarkedIndividual(partnerId);
                // edited from the secondary individual to the other partner, on either end
                Relationship first = new Relationship("edited1", secondary(sh), partner);
                first.setMarkedIndividualName1(otherPartnerId);
                sh.getPM().makePersistent(first);
                Relationship second = new Relationship("edited2", partner, secondary(sh));
                second.setMarkedIndividualName2(otherPartnerId);
                sh.getPM().makePersistent(second);
                // edited to the secondary individual
                Relationship third = new Relationship("edited3",
                    sh.getMarkedIndividual(otherPartnerId), partner);
                third.setMarkedIndividualName1(secondaryId);
                sh.getPM().makePersistent(third);
                // the stored id belongs to nobody
                Relationship fourth = new Relationship("edited4", secondary(sh), partner);
                fourth.setMarkedIndividualName1("nobody");
                sh.getPM().makePersistent(fourth);
            });
            assertNull(merge(path), path.toString());
            inTransaction(sh -> {
                assertSecondaryIsGone(sh, path);
                List<String> found = new ArrayList<>();
                for (Relationship rel : sh.getAllRelationshipsReferencing(
                    sh.getMarkedIndividual(partnerId))) {
                    assertEndsMatch(rel);
                    found.add(rel.getType() + " " + rel.getOtherMarkedIndividual(
                        sh.getMarkedIndividual(partnerId)).getId());
                }
                found.sort(null);
                assertEquals(List.of("edited1 " + otherPartnerId, "edited2 " + otherPartnerId,
                    "edited3 " + primaryId, "edited4 " + primaryId), found, path.toString());
            });
        }
    }

    @Test void theMergePageIsToldAboutAConflict()
    throws Exception {
        storeIndividuals();
        storeConflict("servlet-role", "servlet-dates", "servlet-fine");

        Principal user = mock(Principal.class);
        when(user.getName()).thenReturn("researcher");
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("context")).thenReturn("context0");
        when(request.getParameter("id1")).thenReturn(primaryId);
        when(request.getParameter("id2")).thenReturn(secondaryId);
        when(request.getUserPrincipal()).thenReturn(user);
        when(request.isUserInRole("admin")).thenReturn(true);

        // closing the writer sends the response, so only a status set before that counts
        int[] status = { HttpServletResponse.SC_OK, -1 };
        StringWriter body = new StringWriter();
        PrintWriter writer = new PrintWriter(body) {
            @Override public void close() {
                if (status[1] < 0) status[1] = status[0];
                super.close();
            }
        };
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(writer);
        doAnswer(inv -> {
            status[0] = inv.getArgument(0);
            return null;
        }).when(response).setStatus(anyInt());

        try (MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
        MockedConstruction<OpenSearch> oc = mockConstruction(OpenSearch.class)) {
            new MergeIndividual().doPost(request, response);
        }
        assertEquals(HttpServletResponse.SC_CONFLICT, status[1], body.toString());
        assertTrue(body.toString().contains("servlet-role"), body.toString());
        assertTrue(body.toString().contains("servlet-dates"), body.toString());
        assertNothingMerged("servlet-role", "servlet-dates", "servlet-fine");
    }

    // ---- helpers ----

    private MarkedIndividual primary(Shepherd sh) {
        return sh.getMarkedIndividual(primaryId);
    }

    private MarkedIndividual secondary(Shepherd sh) {
        return sh.getMarkedIndividual(secondaryId);
    }

    private static void inTransaction(Work work)
    throws Exception {
        Shepherd sh = new Shepherd("context0");

        sh.setAction("IndividualMergeSocialDataDbTest");
        sh.beginDBTransaction();
        try {
            work.run(sh);
            assertTrue(sh.commitDBTransactionWithStatus(), "the test's own commit should work");
        } finally {
            sh.rollbackAndClose();
        }
    }

    private void storeIndividuals() {
        Shepherd sh = new Shepherd("context0");

        sh.setAction("IndividualMergeSocialDataDbTest.store");
        try {
            primaryId = storeIndividual(sh, "Primary");
            secondaryId = storeIndividual(sh, "Secondary");
            partnerId = storeIndividual(sh, "Partner");
            otherPartnerId = storeIndividual(sh, "OtherPartner");
        } finally {
            sh.rollbackAndClose();
        }
    }

    private static String storeIndividual(Shepherd sh, String name) {
        Encounter enc = new Encounter();

        // keep postStore from enqueueing IndexingManager work, whose worker PMs outlive the test
        enc.setSkipAutoIndexing(true);
        sh.storeNewEncounter(enc);
        MarkedIndividual indiv = new MarkedIndividual(name, enc);
        indiv.setSkipAutoIndexing(true);
        assertTrue(sh.storeNewMarkedIndividual(indiv));
        return indiv.getId();
    }

    private static void storeUnit(Shepherd sh, String name, Membership... members) {
        SocialUnit unit = new SocialUnit(name);

        for (Membership member : members) unit.addMember(member);
        sh.getPM().makePersistent(unit);
    }

    // two units the individuals disagree on, one they don't, and a relationship that would move
    private void storeConflict(String role, String dates, String fine)
    throws Exception {
        inTransaction(sh -> {
            storeUnit(sh, role, new Membership(primary(sh), "matriarch"),
                new Membership(secondary(sh), "calf"));
            storeUnit(sh, dates, new Membership(primary(sh), "calf", 1000L),
                new Membership(secondary(sh), "calf", 2000L));
            storeUnit(sh, fine, new Membership(secondary(sh), "calf"));
            sh.getPM().makePersistent(new Relationship("social", secondary(sh),
                sh.getMarkedIndividual(partnerId)));
        });
    }

    private void assertNothingMerged(String role, String dates, String fine)
    throws Exception {
        inTransaction(sh -> {
            MarkedIndividual secondary = secondary(sh);
            assertNotNull(secondary, "a conflict should keep the secondary individual");
            assertEquals(1, secondary.getEncounters().size());
            assertEquals(1, primary(sh).getEncounters().size());
            assertEquals(1, sh.getAllRelationshipsReferencing(secondary).size());
            assertEquals(0, relationships(sh).size());
            assertEquals("calf", sh.getSocialUnit(role).getMembershipForMarkedIndividual(
                secondary).getRole());
            assertEquals("matriarch", sh.getSocialUnit(role).getMembershipForMarkedIndividual(
                primary(sh)).getRole());
            assertEquals(2000L, sh.getSocialUnit(dates).getMembershipForMarkedIndividual(
                secondary).getStartDateLong());
            assertEquals(1, sh.getSocialUnit(fine).getMembershipsForMarkedIndividual(
                secondary).size(), "units without a conflict should be left alone too");
        });
    }

    private List<Relationship> relationships(Shepherd sh) {
        return sh.getAllRelationshipsReferencing(primary(sh));
    }

    private static void assertEndsMatch(Relationship rel) {
        assertEquals(rel.getMarkedIndividual1().getId(), rel.getMarkedIndividualName1());
        assertEquals(rel.getMarkedIndividual2().getId(), rel.getMarkedIndividualName2());
    }

    private void assertSecondaryIsGone(Shepherd sh, Path path) {
        assertNull(secondary(sh), path + " should throw the secondary individual away");
        assertEquals(2, primary(sh).getEncounters().size(), path.toString());
        assertEquals(0, sh.getAllRelationshipsForMarkedIndividual(secondaryId).size(),
            path + " should leave no relationship with the secondary individual's id");
        if (path == Path.SCHEDULED) {
            assertTrue(sh.getWildbookScheduledTask(taskId).isTaskComplete());
        }
    }

    // the exception that stopped an immediate merge, or null. a scheduled merge handles its own
    private RuntimeException merge(Path path) {
        if (path == Path.SCHEDULED) scheduleMerge();
        Shepherd sh = new Shepherd("context0");
        sh.setAction("IndividualMergeSocialDataDbTest.merge");
        sh.beginDBTransaction();
        // unindexing a thrown away object builds a real OpenSearch and runs it in the background
        try (MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
        MockedConstruction<OpenSearch> oc = mockConstruction(OpenSearch.class)) {
            MarkedIndividual primary = primary(sh);
            MarkedIndividual secondary = secondary(sh);
            skipIndexing(primary);
            skipIndexing(secondary);
            if (path == Path.SCHEDULED) {
                sh.getWildbookScheduledTask(taskId).execute(sh);
            } else {
                primary.mergeAndThrowawayIndividual(secondary, "researcher", sh);
            }
            assertTrue(sh.commitDBTransactionWithStatus(), path + " should commit");
            return null;
        } catch (RuntimeException e) {
            return e;
        } finally {
            sh.rollbackAndClose();
        }
    }

    private void scheduleMerge() {
        Shepherd sh = new Shepherd("context0");

        sh.setAction("IndividualMergeSocialDataDbTest.schedule");
        try {
            ScheduledIndividualMerge task = new ScheduledIndividualMerge(primary(sh),
                secondary(sh), System.currentTimeMillis() - 1, "researcher");
            assertTrue(sh.storeNewScheduledIndividualMerge(task));
            taskId = task.getId();
        } finally {
            sh.rollbackAndClose();
        }
    }

    private static void skipIndexing(MarkedIndividual indiv) {
        indiv.setSkipAutoIndexing(true);
        for (Encounter enc : indiv.getEncounters()) enc.setSkipAutoIndexing(true);
    }
}
