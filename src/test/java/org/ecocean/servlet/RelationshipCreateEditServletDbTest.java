package org.ecocean.servlet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.security.Principal;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import javax.jdo.JDOHelper;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.User;
import org.ecocean.api.RelationshipPermissions;
import org.ecocean.security.Collaboration;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.ecocean.social.Relationship;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * RelationshipCreate's EDIT path (persistenceID present) had the same datastore-identity bug as
 * RelationshipDelete: the "<n>[OID]org.ecocean.social.Relationship" id the UI posts hit
 * Long.parseLong and threw, so every edit failed. Worse, rel was pre-initialized to
 * new Relationship(), so a null lookup would silently "edit" an unpersisted throwaway object.
 *
 * Contract: valid persistenceID -> the persisted row is updated, 200; stale/unknown
 * persistenceID -> 404 Failure, nothing changed, transaction rolled back.
 */
@Testcontainers
@ResourceLock("wildbook.context0.pmf") // all classes share the static context0 PMF cache
class RelationshipCreateEditServletDbTest {
    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("wildbook_test")
            .withUsername("wildbook")
            .withPassword("wildbook");

    static String oidString;
    static String ind1Id; // real (UUID) individual PKs -- the constructor's string arg is a NAME
    static String ind2Id;
    static String readOnlyId;
    static String mixedId;
    static String publicId;

    @BeforeAll
    static void setUp() throws Exception {
        Properties site = new Properties();
        site.setProperty("collaborationSecurityEnabled", "true");
        CommonConfiguration.initialize("context0", site);

        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        TestPMFUtil.closePMF("context0");

        Shepherd sh = new Shepherd("context0", props);
        try {
            sh.beginDBTransaction();
            sh.getPM().makePersistent(new User("alice", "pw", "salt"));
            sh.getPM().makePersistent(new User("admin", "pw", "salt"));
            Collaboration edit = new Collaboration("alice", "bob");
            edit.setState(Collaboration.STATE_EDIT_PRIV);
            sh.getPM().makePersistent(edit);
            Collaboration view = new Collaboration("alice", "carol");
            view.setState(Collaboration.STATE_APPROVED);
            sh.getPM().makePersistent(view);
            ind1Id = storeIndividual(sh, "rel-ind-1", "alice");
            ind2Id = storeIndividual(sh, "rel-ind-2", "bob");
            readOnlyId = storeIndividual(sh, "rel-ind-3", "carol");
            mixedId = storeIndividual(sh, "rel-ind-4", "alice", "stranger");
            publicId = storeIndividual(sh, "rel-ind-5", "public");
            Relationship rel = new Relationship();
            rel.setType("familial");
            rel.setMarkedIndividualName1(ind1Id);
            rel.setMarkedIndividualName2(ind2Id);
            sh.getPM().makePersistent(rel);
            oidString = JDOHelper.getObjectId(rel).toString();
            assertTrue(sh.commitDBTransactionWithStatus());
        } catch (Exception e) {
            sh.rollbackDBTransaction();
            throw e;
        } finally {
            sh.closeDBTransaction();
        }
    }

    @AfterAll
    static void tearDown() {
        TestPMFUtil.closePMF("context0");
    }

    private static String storeIndividual(Shepherd sh, String name, String... owners) {
        // keep postStore from enqueueing IndexingManager work: its worker PMs hold open
        // transactions that make tearDown's closePMF fail and leak this class's PMF into
        // whatever Testcontainers class runs next
        MarkedIndividual indiv = new MarkedIndividual();
        indiv.addName(name);
        indiv.setSkipAutoIndexing(true);
        for (String owner : owners) {
            Encounter enc = new Encounter();
            enc.setSubmitterID(owner);
            enc.setEncounterNumber(name + "-" + owner);
            enc.setLocationID("rel-site");
            enc.setSkipAutoIndexing(true);
            indiv.addEncounter(enc);
        }
        sh.getPM().makePersistent(indiv);
        return indiv.getId();
    }

    private static class Response {
        int status = HttpServletResponse.SC_OK;
        String body;
    }

    private Response postEdit(String persistenceID, String newType) throws Exception {
        return post("admin", false, persistenceID, newType, ind1Id, ind2Id);
    }

    private HttpServletRequest request(String username) {
        HttpServletRequest request = mock(HttpServletRequest.class);

        when(request.getParameter("context")).thenReturn("context0");
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn(username);
        when(principal.toString()).thenReturn(username);
        when(request.getUserPrincipal()).thenReturn(principal);
        when(request.isUserInRole("admin")).thenReturn("admin".equals(username));
        when(request.isUserInRole("researcher")).thenReturn(true);
        return request;
    }

    private Response post(String username, boolean delete, String persistenceID, String newType,
        String first, String second) throws Exception {
        HttpServletRequest request = request(username);
        when(request.getParameter("persistenceID")).thenReturn(persistenceID);
        when(request.getParameter("type")).thenReturn(newType);
        when(request.getParameter("markedIndividualName1")).thenReturn(first);
        when(request.getParameter("markedIndividualName2")).thenReturn(second);

        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter out = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(out));
        Response result = new Response();
        doAnswer(inv -> {
            result.status = inv.getArgument(0);
            return null;
        }).when(response).setStatus(anyInt());

        if (delete) new RelationshipDelete().doPost(request, response);
        else new RelationshipCreate().doPost(request, response);
        result.body = out.toString();
        return result;
    }

    private String persistedType() {
        Shepherd sh = new Shepherd("context0");

        sh.setAction("RelationshipCreateEditServletDbTest");
        sh.beginDBTransaction();
        try {
            Relationship rel = sh.getRelationship(oidString);
            assertNotNull(rel, "the seeded relationship exists");
            return rel.getType();
        } finally {
            sh.rollbackDBTransaction();
            sh.closeDBTransaction();
        }
    }

    private static String seedIds(String first, String second, String notes) {
        Shepherd sh = new Shepherd("context0");
        try {
            sh.beginDBTransaction();
            Relationship row = new Relationship();
            row.setType("social");
            row.setMarkedIndividualName1(first);
            row.setMarkedIndividualName2(second);
            row.setRelatedComments(notes);
            sh.getPM().makePersistent(row);
            String id = JDOHelper.getObjectId(row).toString();
            assertTrue(sh.commitDBTransactionWithStatus());
            return id;
        } finally {
            sh.rollbackAndClose();
        }
    }

    private static void assertRow(String id, String first, String second, String type, String notes) {
        Shepherd sh = new Shepherd("context0");
        try {
            sh.beginDBTransaction();
            Relationship row = sh.getRelationship(id);
            assertNotNull(row);
            sh.getPM().refresh(row);
            assertEquals(first, row.getMarkedIndividualName1());
            assertEquals(second, row.getMarkedIndividualName2());
            assertEquals(type, row.getType());
            assertEquals(notes, row.getRelatedComments());
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void aViewOnlyCollaborationCannotCreateInEitherDirection() throws Exception {
        assertEquals(403, post("alice", false, null, "denied", ind1Id, readOnlyId).status);
        assertEquals(403, post("alice", false, null, "denied", readOnlyId, ind1Id).status);
        assertEquals(403, post("alice", false, null, "denied", ind1Id, publicId).status);
        Shepherd sh = new Shepherd("context0");
        try {
            sh.beginDBTransaction();
            assertTrue(sh.getAllRelationshipsReferencing(sh.getMarkedIndividual(ind1Id)).stream()
                .noneMatch(row -> "denied".equals(row.getType())));
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void oneEditableEncounterOnEachAnimalPermitsCreateEditAndDelete() throws Exception {
        assertEquals(200, post("alice", false, null, "created", mixedId, ind2Id).status);
        Shepherd sh = new Shepherd("context0");
        String id;
        try {
            sh.beginDBTransaction();
            Relationship row = sh.getRelationship("created", mixedId, ind2Id);
            assertNotNull(row);
            id = JDOHelper.getObjectId(row).toString();
        } finally {
            sh.rollbackAndClose();
        }
        assertEquals(200, post("alice", false, id, "updated", mixedId, ind2Id).status);
        assertRow(id, mixedId, ind2Id, "updated", null);
        assertEquals(200, post("alice", true, id, "updated", mixedId, ind2Id).status);
        assertEquals(404, post("alice", true, id, "updated", mixedId, ind2Id).status);
    }

    @Test void changingPartnersRequiresTheOriginalAndTheProposedPair() throws Exception {
        String old = seedIds(ind1Id, readOnlyId, null);
        assertEquals(403, post("alice", false, old, "changed", ind1Id, ind2Id).status);
        assertRow(old, ind1Id, readOnlyId, "social", null);

        String editable = seedIds(ind1Id, ind2Id, null);
        assertEquals(403, post("alice", false, editable, "changed", readOnlyId, ind2Id).status);
        assertRow(editable, ind1Id, ind2Id, "social", null);
        assertEquals(200, post("alice", false, editable, "changed", mixedId, ind2Id).status);
        assertRow(editable, mixedId, ind2Id, "changed", null);
    }

    @Test void editAndDeleteRequireBothStoredIndividualsInEitherOrder() throws Exception {
        for (String[] pair : new String[][] {{ind1Id, readOnlyId}, {readOnlyId, ind1Id}}) {
            String id = seedIds(pair[0], pair[1], null);
            assertEquals(403, post("alice", false, id, "changed", pair[0], pair[1]).status);
            assertEquals(403, post("alice", true, id, "social", ind1Id, ind2Id).status);
            assertRow(id, pair[0], pair[1], "social", null);
        }
    }

    @Test void aLocationRoleAloneDoesNotGrantIndividualEdits() {
        Shepherd sh = new Shepherd("context0");
        try {
            sh.beginDBTransaction();
            HttpServletRequest researcher = request("alice");
            when(researcher.isUserInRole("rel-site")).thenReturn(true);
            assertFalse(RelationshipPermissions.canSave(researcher, sh, null,
                sh.getMarkedIndividual(ind1Id), sh.getMarkedIndividual(readOnlyId)));
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void concurrentDeletionBeforeLockingReportsNotFound() throws Exception {
        // A second server deletes the row between the servlet's lookup and permission check.
        for (boolean delete : new boolean[] { false, true }) {
            String id = seedIds(ind1Id, ind2Id, null);
            try (var checks = mockStatic(RelationshipPermissions.class, CALLS_REAL_METHODS)) {
                var call = delete ?
                    checks.when(() -> RelationshipPermissions.canDelete(any(), any(), any())) :
                    checks.when(() -> RelationshipPermissions.canSave(any(), any(), any(), any(), any()));
                call.thenAnswer(invocation -> {
                    try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(),
                            postgres.getUsername(), postgres.getPassword());
                        var erase = conn.prepareStatement(
                            "DELETE FROM \"RELATIONSHIP\" WHERE \"RELATIONSHIP_ID\" = ?")) {
                        erase.setQueryTimeout(5);
                        erase.setLong(1, Shepherd.parseRelationshipKey(id));
                        assertEquals(1, erase.executeUpdate());
                    }
                    return invocation.callRealMethod();
                });
                assertEquals(404, post("alice", delete, id, "social", ind1Id, ind2Id).status);
            }
        }
    }

    @Test void missingStoredIndividualPreventsDeletionOrChangingPartners() throws Exception {
        String id = seedIds(ind1Id, "missing", null);
        for (String user : new String[] {"alice", "admin"}) {
            assertEquals(403, post(user, true, id, "social", ind1Id, ind2Id).status);
            assertEquals(403, post(user, false, id, "changed", ind1Id, ind2Id).status);
        }
        assertRow(id, ind1Id, "missing", "social", null);
    }

    @Test void unreadableNotesSurviveMetadataEditsAndCannotBeMovedOrDeleted() throws Exception {
        String id = seedIds(mixedId, ind2Id, "restricted");
        assertEquals(200, post("alice", false, id, "updated", mixedId, ind2Id).status);
        assertEquals(403, post("alice", true, id, "updated", mixedId, ind2Id).status);
        assertEquals(403, post("alice", false, id, "changed", ind1Id, ind2Id).status);
        assertRow(id, mixedId, ind2Id, "updated", "restricted");
        assertEquals(200, post("admin", true, id, "updated", mixedId, ind2Id).status);
    }

    @Test void theAuthorizedPairCannotChangeUntilTheTransactionEnds() throws Exception {
        String id = seedIds(ind1Id, ind2Id, null);
        Shepherd sh = new Shepherd("context0");
        try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
            postgres.getPassword());
            var lock = conn.prepareStatement("SELECT * FROM \"RELATIONSHIP\" " +
                "WHERE \"RELATIONSHIP_ID\" = ? FOR UPDATE NOWAIT")) {
            sh.beginDBTransaction();
            assertTrue(RelationshipPermissions.canDelete(request("alice"), sh, sh.getRelationship(id)));
            lock.setLong(1, Shepherd.parseRelationshipKey(id));
            assertEquals("55P03", assertThrows(SQLException.class, lock::executeQuery).getSQLState());
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void aSaveProtectsBothTargetIndividualsUntilCommit() throws Exception {
        Shepherd sh = new Shepherd("context0");
        try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
            postgres.getPassword());
            var lock = conn.prepareStatement("SELECT \"INDIVIDUALID\" FROM \"MARKEDINDIVIDUAL\" " +
                "WHERE \"INDIVIDUALID\" = ? FOR UPDATE NOWAIT")) {
            sh.beginDBTransaction();
            assertTrue(RelationshipPermissions.canSave(request("alice"), sh, null,
                sh.getMarkedIndividual(ind2Id), sh.getMarkedIndividual(ind1Id)));
            for (String id : new String[]{ind1Id, ind2Id}) {
                lock.setString(1, id);
                assertEquals("55P03", assertThrows(SQLException.class, lock::executeQuery).getSQLState());
            }
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void aRevokedEditGrantTakesEffectOnTheNextWrite() throws Exception {
        String id = seedIds(ind1Id, ind2Id, null);
        assertEquals(200, post("alice", false, id, "before", ind1Id, ind2Id).status);
        try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
            postgres.getPassword());
            var change = conn.prepareStatement("UPDATE \"COLLABORATIONS\" SET \"STATE\" = ?" +
                " WHERE \"USERNAME1\" = 'alice' AND \"USERNAME2\" = 'bob'")) {
            change.setString(1, Collaboration.STATE_APPROVED);
            assertEquals(1, change.executeUpdate());
            try {
                assertEquals(403, post("alice", false, id, "after", ind1Id, ind2Id).status);
                assertEquals(403, post("alice", true, id, "before", ind1Id, ind2Id).status);
                assertRow(id, ind1Id, ind2Id, "before", null);
            } finally {
                change.setString(1, Collaboration.STATE_EDIT_PRIV);
                assertEquals(1, change.executeUpdate());
            }
        }
    }

    @Test void cachedReferencesCannotAuthorizeADifferentPairSavedByAnotherServer() throws Exception {
        String id = seedIds(ind1Id, ind2Id, null);
        assertEquals(200, post("alice", false, id, "before", ind1Id, ind2Id).status);
        assertRow(id, ind1Id, ind2Id, "before", null);
        // Change both the object reference and the legacy ID without evicting this PMF's cache.
        try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
            postgres.getPassword());
            var move = conn.prepareStatement("UPDATE \"RELATIONSHIP\" SET \"MARKEDINDIVIDUALNAME2\" = ?, " +
                "\"INDIVIDUAL2_INDIVIDUALID_OID\" = ? WHERE \"RELATIONSHIP_ID\" = ?")) {
            move.setString(1, readOnlyId);
            move.setString(2, readOnlyId);
            move.setLong(3, Shepherd.parseRelationshipKey(id));
            assertEquals(1, move.executeUpdate());
        }
        assertEquals(403, post("alice", false, id, "after", ind1Id, ind2Id).status);
        assertEquals(403, post("alice", true, id, "before", ind1Id, ind2Id).status);
        assertRow(id, ind1Id, readOnlyId, "before", null);
    }

    @Test void notesAddedByAnotherServerCannotBeDeletedByAPartialViewer() throws Exception {
        String id = seedIds(mixedId, ind2Id, null);
        assertRow(id, mixedId, ind2Id, "social", null);
        try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
            postgres.getPassword());
            var change = conn.prepareStatement("UPDATE \"RELATIONSHIP\" SET \"RELATEDCOMMENTS\" = " +
                "'restricted' WHERE \"RELATIONSHIP_ID\" = ?")) {
            change.setLong(1, Shepherd.parseRelationshipKey(id));
            assertEquals(1, change.executeUpdate());
        }
        assertEquals(403, post("alice", true, id, "social", mixedId, ind2Id).status);
        assertRow(id, mixedId, ind2Id, "social", "restricted");
    }

    @Test void editWithValidPersistenceIdUpdatesThePersistedRow() throws Exception {
        Response r = postEdit(oidString, "matriline");

        assertEquals(HttpServletResponse.SC_OK, r.status, "body: " + r.body);
        assertEquals("matriline", persistedType(),
            "the edit reaches the persisted row, not a detached throwaway object");
    }

    // the seeded row only has stored ids, so this fails if an edit leaves the objects behind
    @Test void editKeepsTheIndividualsInStepWithTheStoredIds() throws Exception {
        Response r = postEdit(oidString, "matriline");

        assertEquals(HttpServletResponse.SC_OK, r.status, "body: " + r.body);
        Shepherd sh = new Shepherd("context0");
        sh.setAction("RelationshipCreateEditServletDbTest");
        sh.beginDBTransaction();
        try {
            Relationship rel = sh.getRelationship(oidString);
            assertEquals(ind1Id, rel.getMarkedIndividualName1());
            assertEquals(ind2Id, rel.getMarkedIndividualName2());
            assertNotNull(rel.getMarkedIndividual1());
            assertNotNull(rel.getMarkedIndividual2());
            assertEquals(ind1Id, rel.getMarkedIndividual1().getId());
            assertEquals(ind2Id, rel.getMarkedIndividual2().getId());
        } finally {
            sh.rollbackDBTransaction();
            sh.closeDBTransaction();
        }
    }

    @Test void editWithStalePersistenceIdReports404AndChangesNothing() throws Exception {
        String before = persistedType();
        Response r = postEdit("999999999[OID]org.ecocean.social.Relationship", "poisoned");

        assertEquals(HttpServletResponse.SC_NOT_FOUND, r.status, "body: " + r.body);
        assertTrue(r.body.contains("Failure"), "failure body routes to the JSP .fail(): "
            + r.body);
        assertEquals(before, persistedType(), "a failed edit must not alter the row");
    }

    @Test void editWithMalformedPersistenceIdReports400AndChangesNothing() throws Exception {
        String before = persistedType();
        Response r = postEdit("abc", "poisoned");

        assertEquals(HttpServletResponse.SC_BAD_REQUEST, r.status,
            "malformed input is a bad request, not a stale record; body: " + r.body);
        assertEquals(before, persistedType(), "a failed edit must not alter the row");
    }
}
