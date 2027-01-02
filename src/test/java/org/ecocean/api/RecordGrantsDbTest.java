package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.DriverManager;
import java.util.List;
import java.util.Properties;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.Organization;
import org.ecocean.User;
import org.ecocean.security.Collaboration;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class RecordGrantsDbTest {
    @Container static final PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine");
    static final String CTX = "context0";

    @AfterAll static void close() {
        TestPMFUtil.closePMF(CTX);
    }

    static Properties database() {
        Properties site = new Properties();
        site.setProperty("collaborationSecurityEnabled", "true");
        CommonConfiguration.initialize(CTX, site);
        TestPMFUtil.closePMF(CTX);
        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        return props;
    }

    @Test void conflictingPairsKeepOnlyTheirCommonPermissions() {
        assertEquals("approved", RecordGrants.commonGrant("approved", "edit"));
        assertEquals("approved", RecordGrants.commonGrant("edit", "approved"));
        assertEquals("rejected", RecordGrants.commonGrant("rejected", "edit"));
        assertEquals("initialized", RecordGrants.commonGrant("edit_pending", "approved"));
    }

    @Test void classicLinksReadPendingInvitationsInsideTheHeaderTransaction() {
        Properties props = database();
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            Collaboration pending = new Collaboration("sender", "recipient");
            db.getPM().makePersistent(pending);
            Collaboration incomplete = new Collaboration("other", "recipient");
            incomplete.setState(null);
            db.getPM().makePersistent(incomplete);
            Collaboration edit = new Collaboration("recipient", "editor");
            edit.setState(Collaboration.STATE_EDIT_PENDING_PRIV);
            edit.setEditInitiator("editor");
            db.getPM().makePersistent(edit);
            db.getPM().flush();
            assertEquals(java.util.Map.of("sender", "initialized", "editor", "edit_pending"),
                Collaboration.incomingInvitations(db, "recipient"));
            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.getUserPrincipal()).thenReturn(() -> "recipient");
            assertTrue(Collaboration.getNotificationsWidgetHtml(request, db).contains(">2</span>"));
            when(request.getUserPrincipal()).thenReturn(() -> "sender");
            assertEquals("", Collaboration.getNotificationsWidgetHtml(request, db));
        } finally {
            db.rollbackAndClose();
        }
    }

    @Test void aNewRequestSeesGrantChangesMadeOutsideThisServer() throws Exception {
        Properties props = database();
        Shepherd seed = new Shepherd(CTX, props);
        try {
            seed.beginDBTransaction();
            Collaboration grant = new Collaboration("owner", "collaborator");
            grant.setState(Collaboration.STATE_EDIT_PRIV);
            seed.getPM().makePersistent(grant);
            assertTrue(seed.commitDBTransactionWithStatus());
        } finally {
            seed.rollbackAndClose();
        }
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getUserPrincipal()).thenReturn(() -> "collaborator");
        when(request.getRemoteUser()).thenReturn("collaborator");
        User viewer = mock(User.class);
        when(viewer.getUsername()).thenReturn("collaborator");
        Encounter enc = new Encounter();
        enc.setSubmitterID("owner");
        // Simulate another server changing the grant without evicting this PMF's cache.
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
            var update = connection.prepareStatement(
                "UPDATE \"COLLABORATIONS\" SET \"STATE\" = ? WHERE \"USERNAME1\" = 'owner'")) {
            for (String state : List.of("edit", "approved", "rejected", "edit")) {
                update.setString(1, state);
                assertEquals(1, update.executeUpdate());
                Shepherd db = new Shepherd(CTX, props);
                try {
                    db.beginDBTransaction();
                    RecordGrants grants = new RecordGrants(request, db, viewer);
                    assertEquals(state, grants.state("owner"));
                    assertEquals(!"rejected".equals(state), grants.canView(enc));
                    assertEquals("edit".equals(state), grants.authorized(enc));
                    assertEquals("edit".equals(state), grants.canEdit("owner"));
                    assertFalse(grants.canViewOwner("unrelated"));
                } finally {
                    db.rollbackAndClose();
                }
            }
        }
    }

    @Test void organizationAdminsLoseAccessWhenEitherUserLeaves() throws Exception {
        Properties props = database();
        String managerId, memberId, orgId;
        Shepherd seed = new Shepherd(CTX, props);
        try {
            seed.beginDBTransaction();
            User manager = new User("manager", "pw", "salt");
            User member = new User("member", "pw", "salt");
            Organization org = new Organization("team");
            org.addMember(manager);
            org.addMember(member);
            seed.getPM().makePersistent(org);
            managerId = manager.getId();
            memberId = member.getId();
            orgId = org.getId();
            assertTrue(seed.commitDBTransactionWithStatus());
        } finally {
            seed.rollbackAndClose();
        }
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getUserPrincipal()).thenReturn(() -> "manager");
        when(request.getRemoteUser()).thenReturn("manager");
        when(request.isUserInRole("orgAdmin")).thenReturn(true);
        Encounter enc = new Encounter();
        enc.setSubmitterID("member");
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
            var remove = connection.prepareStatement(
                "DELETE FROM \"ORGANIZATION_MEMBERS\" WHERE \"USER_ID\" = ?");
            var restore = connection.prepareStatement(
                "INSERT INTO \"ORGANIZATION_MEMBERS\" (\"USER_ID\", \"ORGANIZATION_ID\") VALUES (?, ?)")) {
            for (String userId : List.of(memberId, managerId)) {
                assertOrganizationAccess(props, request, enc, true);
                remove.setString(1, userId);
                assertEquals(1, remove.executeUpdate());
                assertOrganizationAccess(props, request, enc, false);
                restore.setString(1, userId);
                restore.setString(2, orgId);
                assertEquals(1, restore.executeUpdate());
            }
        }
    }

    private static void assertOrganizationAccess(Properties props, HttpServletRequest request,
        Encounter enc, boolean expected) {
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            User manager = db.getUser("manager");
            // Populate both JDO collections before the external change.
            if (expected) {
                manager.getOrganizations();
                db.getUser("member").getOrganizations();
            }
            RecordGrants grants = new RecordGrants(request, db, manager);
            assertEquals(expected, grants.canView(enc));
            assertEquals(expected, grants.authorized(enc));
            assertEquals(expected, grants.canEdit("member"));
            assertFalse(grants.canEdit("unrelated"));
        } finally {
            db.rollbackAndClose();
        }
    }
}
