package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.sql.DriverManager;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.servlet.ServletInputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.ecocean.Organization;
import org.ecocean.Role;
import org.ecocean.User;
import org.ecocean.shepherd.core.AdvisoryLock;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class OrganizationMembershipsDbTest {
    @Container static final PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine");
    private static final String CTX = "context0";
    private static final Properties props = new Properties();
    private static final Map<String, String> anonymousIds = new LinkedHashMap<>();
    private static String adminId, researcherId, serviceId, orgId, managerId;

    @BeforeAll static void seed() {
        TestPMFUtil.closePMF(CTX);
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        props.setProperty("datanucleus.RestoreValues", "true");
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            adminId = user(db, "root").getId();
            role(db, "root", "admin", CTX);
            for (int i = 0; i < 23; i++) user(db, "tri-" + i + "-zoe");
            user(db, "zoe");
            for (int i = 0; i < 21; i++) {
                User bot = user(db, "a-bot-" + i);
                bot.setFullName("Marine Scientist");
                bot.setServiceOrganizationId(java.util.UUID.randomUUID().toString());
            }
            for (String name : new String[] { "N/A", "public" }) {
                User anon = user(db, name);
                anon.setFullName("Marine Scientist");
                anonymousIds.put(name, anon.getId());
            }
            User researcher = user(db, "researcher");
            researcher.setFullName("Marine Scientist");
            researcherId = researcher.getId();
            User manager = user(db, "manager");
            managerId = manager.getId();
            role(db, "manager", "orgAdmin", CTX);
            role(db, "manager", "admin", "context1");
            Organization org = new Organization("Center");
            orgId = org.getId();
            User service = user(db, "service");
            service.setServiceOrganizationId(orgId);
            serviceId = service.getId();
            role(db, "service", "admin", CTX);
            org.addMember(service);
            org.addMember(manager);
            db.getPM().makePersistent(org);
            assertTrue(db.commitDBTransactionWithStatus());
        } finally {
            db.rollbackAndClose();
        }
    }

    private static User user(Shepherd db, String name) {
        User user = new User(name, "pw", "salt");
        db.getPM().makePersistent(user);
        return user;
    }

    private static void role(Shepherd db, String name, String role, String context) {
        Role r = new Role(name, role);
        r.setContext(context);
        db.getPM().makePersistent(r);
    }

    @AfterAll static void close() {
        TestPMFUtil.closePMF(CTX);
    }

    private static JSONObject call(String account, Map<String, String> params, JSONObject body,
        boolean failCommit) throws Exception {
        // Simulate even a stale role in the request. The database grant must agree.
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getUserPrincipal()).thenReturn(() -> account);
        when(request.isUserInRole("admin")).thenReturn(true);
        params.forEach((key, value) -> when(request.getParameter(key)).thenReturn(value));
        Subject subject = mock(Subject.class);
        when(subject.isAuthenticated()).thenReturn(true);
        when(subject.getPrincipal()).thenReturn(account);
        Shepherd db = new Shepherd(CTX, props);
        ThreadContext.bind(subject);
        try {
            db.beginDBTransaction();
            if (failCommit) {
                db = spy(db);
                doReturn(false).when(db).commitDBTransactionWithStatus();
            }
            return OrganizationMemberships.execute(request, db, body);
        } finally {
            ThreadContext.unbindSubject();
            db.rollbackAndClose();
        }
    }

    private static JSONObject get(Map<String, String> params) throws Exception {
        return call("root", params, null, false);
    }

    private static JSONObject post(JSONObject edit) throws Exception {
        return call("root", Map.of(), edit, false);
    }

    private static JSONObject edit(String action, String id, String name) {
        return new JSONObject().put("context", CTX).put("actorId", adminId)
            .put("action", action).put("organizationId", id).put("name", name)
            .put("userId", researcherId).put("username", "researcher").put("orgAdmin", false);
    }

    private static JSONArray members(String id) throws Exception {
        return get(Map.of("id", id)).getJSONArray("members");
    }

    @Test void onlySiteAdminsInTheCurrentContextCanReadOrEdit() throws Exception {
        for (String account : new String[] { "manager", "researcher", "missing", "service" }) {
            assertEquals(403, call(account, Map.of(), null, false).getInt("statusCode"));
            assertEquals(403, call(account, Map.of(), edit("add", orgId, "Center"), false).getInt("statusCode"));
        }
        assertEquals(409, post(edit("add", orgId, "Center").put("context", "context1")).getInt("statusCode"));
        assertEquals(409, post(edit("add", orgId, "Center").put("actorId", managerId)).getInt("statusCode"));
        assertEquals(2, members(orgId).length());
    }

    @Test void searchIsLiteralAndDoesNotOfferServiceAccounts() throws Exception {
        JSONObject limited = get(Map.of("q", "tri-"));
        assertTrue(limited.getBoolean("more"));
        assertEquals(20, limited.getJSONArray("users").length());
        JSONObject exact = get(Map.of("q", "Zoe"));
        assertTrue(exact.getBoolean("more"));
        assertEquals(20, exact.getJSONArray("users").length());
        assertEquals("zoe", exact.getJSONArray("users").getJSONObject(0).getString("username"));
        assertEquals(400, get(Map.of("q", "a\0b")).getInt("statusCode"));
        assertEquals(400, get(Map.of("id", "a\0b")).getInt("statusCode"));
        JSONObject matches = get(Map.of("q", "sCIEntiST"));
        assertFalse(matches.getBoolean("more"));
        JSONArray users = matches.getJSONArray("users");
        assertEquals(1, users.length());
        assertEquals(researcherId, users.getJSONObject(0).getString("id"));
        assertFalse(users.getJSONObject(0).has("email"));
        for (var entry : anonymousIds.entrySet()) {
            assertEquals("ineligible", post(edit("add", orgId, "Center")
                .put("userId", entry.getValue()).put("username", entry.getKey())).getString("error"));
        }
        assertTrue(get(Map.of("q", "%_")).getJSONArray("users").isEmpty());
        assertTrue(get(Map.of("q", "service")).getJSONArray("users").isEmpty());
        assertTrue(get(Map.of("q", "manager")).getJSONArray("users").getJSONObject(0).getBoolean("orgAdmin"));
        assertEquals(400, post(edit("remove", orgId, "Center").put("userId", serviceId)).getInt("statusCode"));
        assertEquals(409, post(edit("remove", orgId, "Center").put("userId", managerId)
            .put("username", "manager")).getInt("statusCode"));
    }

    @Test void createAddAndRemoveAreCommittedOnlyAsRequested() throws Exception {
        JSONObject create = edit("create", null, "  Réserve + Coast  ");
        String name = "Réserve + Coast";
        String id = post(create).getJSONObject("organization").getString("id");
        assertEquals(1, members(id).length());
        assertEquals(researcherId, members(id).getJSONObject(0).getString("id"));
        assertEquals(409, post(edit("create", null, "RÉSERVE + COAST")).getInt("statusCode"));
        assertEquals(409, post(edit("create", null, "Re\u0301serve + Coast")).getInt("statusCode"));
        assertFalse(post(edit("add", id, name)).getBoolean("changed"));
        assertTrue(post(edit("remove", id, name)).getBoolean("changed"));
        assertFalse(post(edit("remove", id, name)).getBoolean("changed"));
        assertTrue(members(id).isEmpty());
        assertTrue(post(edit("add", id, name)).getBoolean("changed"));
        assertEquals(1, members(id).length());
        assertEquals(409, post(edit("remove", id, "Other center")).getInt("statusCode"));
        assertEquals(400, post(edit("delete", id, name)).getInt("statusCode"));
        assertEquals(1, members(id).length());
    }

    @Test void aLegacyMemberWithoutAUsernameCanBeRemovedById() throws Exception {
        String name = "Old Accounts";
        String id;
        String account;
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            User legacy = user(db, null);
            Organization org = new Organization(name);
            org.addMember(legacy);
            db.getPM().makePersistent(org);
            account = legacy.getId();
            id = org.getId();
            assertTrue(db.commitDBTransactionWithStatus());
        } finally {
            db.rollbackAndClose();
        }
        assertEquals("", members(id).getJSONObject(0).getString("username"));
        JSONObject remove = edit("remove", id, name).put("userId", account).put("username", "");
        assertTrue(post(remove).getBoolean("changed"));
        assertTrue(members(id).isEmpty());
    }

    @Test void validationFailuresAndCommitFailuresLeaveNoNewOrganization() throws Exception {
        JSONObject create = edit("create", null, "Uncommitted");
        assertEquals(500, call("root", Map.of(), create, true).getInt("statusCode"));
        assertEquals(404, post(create.put("userId", "missing")).getInt("statusCode"));
        assertEquals(400, post(create.put("name", " ")).getInt("statusCode"));
        String orgs = get(Map.of("create", "1", "commit", "1", "organization", "Uncommitted"))
            .getJSONArray("organizations").toString();
        assertFalse(orgs.contains("Uncommitted"));
    }

    @Test void revokedAdminFailsEvenIfSessionStillHasRole() throws Exception {
        try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            var change = conn.prepareStatement("UPDATE \"USER_ROLES\" SET \"ROLE_NAME\"=? WHERE \"USERNAME\"='root'")) {
            try {
                assertTrue(get(Map.of()).getBoolean("success"));
                change.setString(1, "researcher");
                assertEquals(1, change.executeUpdate());
                assertEquals(403, post(edit("add", orgId, "Center")).getInt("statusCode"));
            } finally {
                change.setString(1, "admin");
                change.executeUpdate();
            }
        }
        assertEquals(2, members(orgId).length());
    }

    @Test void pendingEditChecksTheRoleAgainAfterWaitingForAnotherEditor() throws Exception {
        var editor = Executors.newSingleThreadExecutor();
        try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            var sql = conn.createStatement();
            var change = conn.prepareStatement("UPDATE \"USER_ROLES\" SET \"ROLE_NAME\"=? WHERE \"USERNAME\"='root'")) {
            // Commit the role change and release the lock at the same time.
            conn.setAutoCommit(false);
            sql.execute("SELECT pg_advisory_xact_lock(" + AdvisoryLock.key("org:members:" + orgId) + ")");
            try {
                var pending = editor.submit(() -> post(edit("add", orgId, "Center")));
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                boolean waiting = false;
                while (!waiting && System.nanoTime() < until) {
                    try (var rs = sql.executeQuery("SELECT 1 FROM pg_locks WHERE locktype='advisory' AND NOT granted")) {
                        waiting = rs.next();
                    }
                    if (!waiting) Thread.sleep(20);
                }
                assertTrue(waiting, "Edit did not reach the membership lock");
                change.setString(1, "researcher");
                assertEquals(1, change.executeUpdate());
                conn.commit();
                assertEquals(403, pending.get(12, TimeUnit.SECONDS).getInt("statusCode"));
            } finally {
                conn.rollback();
                change.setString(1, "admin");
                change.executeUpdate();
                conn.commit();
            }
        } finally {
            editor.shutdownNow();
        }
        assertEquals(2, members(orgId).length());
    }

    private static JSONObject responseFor(String account, boolean profile, JSONObject body) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        Principal principal = new Principal() {
            public String getName() { return account; }
            public String toString() { return account; }
        };
        when(request.getUserPrincipal()).thenReturn(principal);
        when(request.isUserInRole("admin")).thenReturn(true);
        when(request.getServerName()).thenReturn("wildbook.example");
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(account);
        when(subject.isAuthenticated()).thenReturn(true);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter output = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(output));
        ThreadContext.bind(subject);
        try {
            if (profile) {
                new UserInfo().doGet(request, response);
            } else {
                when(request.getServletPath()).thenReturn("/api/v3/organizations");
                when(request.getPathInfo()).thenReturn("/memberships");
                if (body == null) new ServiceKeys().doGet(request, response);
                else {
                    when(request.getHeader("X-Requested-With")).thenReturn("XMLHttpRequest");
                    when(request.getContentType()).thenReturn("application/json;charset=utf-8");
                    ServletInputStream input = mock(ServletInputStream.class);
                    when(request.getInputStream()).thenReturn(input);
                    when(input.readNBytes(anyInt())).thenReturn(body.toString().getBytes(StandardCharsets.UTF_8));
                    new ServiceKeys().doPost(request, response);
                }
            }
            verify(response).setStatus(200);
            verify(response, atLeastOnce()).setHeader("Cache-Control", "no-store");
            return new JSONObject(output.toString());
        } finally {
            ThreadContext.unbindSubject();
        }
    }

    @Test void menuCapabilityBelongsOnlyToASiteAdminInThisContext() throws Exception {
        assertTrue(responseFor("root", true, null).getBoolean("canManageOrganizations"));
        assertFalse(responseFor("manager", true, null).getBoolean("canManageOrganizations"));
    }

    @Test void servletListsAndCreatesWithAReviewedManager() throws Exception {
        JSONObject listing = responseFor("root", false, null);
        assertEquals(adminId, listing.getString("actorId"));
        assertTrue(listing.getJSONArray("organizations").toString().contains("Center"));
        JSONObject create = edit("create", null, "North Bay").put("userId", managerId)
            .put("username", "manager").put("orgAdmin", true);
        JSONObject result = responseFor("root", false, create);
        assertTrue(result.getBoolean("changed"));
        String id = result.getJSONObject("organization").getString("id");
        assertEquals(managerId, members(id).getJSONObject(0).getString("id"));
        assertTrue(members(id).getJSONObject(0).getBoolean("orgAdmin"));
    }

    @Test void editsSeeMembershipChangesFromAnotherServer() throws Exception {
        String name = "Shared";
        String id = post(edit("create", null, name)).getJSONObject("organization").getString("id");
        assertEquals(1, members(id).length());
        try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            var statement = conn.prepareStatement("DELETE FROM \"ORGANIZATION_MEMBERS\" WHERE \"ORGANIZATION_ID\"=?")) {
            statement.setString(1, id);
            assertEquals(1, statement.executeUpdate());
        }
        assertTrue(members(id).isEmpty());
        assertTrue(post(edit("add", id, name)).getBoolean("changed"));
        assertEquals(1, members(id).length());
    }

    @Test void concurrentEditorsCannotBothCreateTheSameOrganization() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        try {
            var a = executor.submit(() -> post(edit("create", null, "Concurrent")));
            var b = executor.submit(() -> post(edit("create", null, "concurrent")));
            var first = a.get(20, TimeUnit.SECONDS);
            var second = b.get(20, TimeUnit.SECONDS);
            assertNotEquals(first.getBoolean("success"), second.getBoolean("success"));
            assertEquals("duplicate", (first.getBoolean("success") ? second : first).getString("error"));
            assertEquals(first.getJSONObject("organization").getString("id"), second.getJSONObject("organization").getString("id"));
        } finally {
            executor.shutdownNow();
        }
    }
}
