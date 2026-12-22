package org.ecocean.servlet;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Properties;
import javax.servlet.ServletConfig;
import javax.servlet.ServletContext;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.User;
import org.ecocean.security.Collaboration;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.ShepherdProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** What UserSelfUpdate and Collaborate change, and refuse to change, when called as servlets. */
class AccountServletsTest {
    @TempDir Path webappRoot;

    private final StringWriter body = new StringWriter();

    private HttpServletRequest requestFrom(String username, String... params) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getUserPrincipal()).thenReturn(() -> username);
        for (int i = 0; i < params.length; i += 2)
            when(req.getParameter(params[i])).thenReturn(params[i + 1]);
        return req;
    }

    private HttpServletResponse response() throws Exception {
        HttpServletResponse resp = mock(HttpServletResponse.class);
        when(resp.getWriter()).thenReturn(new PrintWriter(body));
        return resp;
    }

    private User account() {
        String salt = ServletUtilities.getSalt().toHex();
        User user = new User("u", ServletUtilities.hashAndSaltPassword("old-pass", salt), salt);
        user.setEmailAddress("u@example.org");
        return user;
    }

    private HttpServletResponse selfUpdate(User user, HttpServletRequest req) throws Exception {
        ServletContext ctx = mock(ServletContext.class);
        when(ctx.getRealPath("/")).thenReturn(webappRoot.resolve("wildbook").toString());
        ServletConfig config = mock(ServletConfig.class);
        when(config.getServletContext()).thenReturn(ctx);
        HttpServletResponse resp = response();
        try (MockedStatic<ServletUtilities> util = mockStatic(ServletUtilities.class,
                CALLS_REAL_METHODS);
            MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class,
                (m, c) -> when(m.getUser("u")).thenReturn(user))) {
            util.when(() -> ServletUtilities.getHeader(any())).thenReturn("");
            util.when(() -> ServletUtilities.getFooter(any())).thenReturn("");
            UserSelfUpdate servlet = new UserSelfUpdate();
            servlet.init(config);
            servlet.doPost(req, resp);
        }
        return resp;
    }

    @Test void selfUpdateKeepsTheAccountWithoutTheCurrentPassword() throws Exception {
        User user = account();
        String before = user.getPassword();
        HttpServletResponse resp = selfUpdate(user, requestFrom("u", "password", "new-pass",
            "password2", "new-pass", "emailAddress", "other@example.org", "currentPassword",
            "wrong"));
        verify(resp).setStatus(HttpServletResponse.SC_FORBIDDEN);
        assertEquals(before, user.getPassword());
        assertEquals("u@example.org", user.getEmailAddress());
    }

    @Test void selfUpdateWithTheCurrentPassword() throws Exception {
        User user = account();
        selfUpdate(user, requestFrom("u", "password", "new-pass", "password2", "new-pass",
            "emailAddress", "other@example.org", "currentPassword", "old-pass"));
        assertTrue(user.checkPassword("new-pass"));
        assertEquals("other@example.org", user.getEmailAddress());
    }

    @Test void otherFieldsNeedNoPassword() throws Exception {
        User user = account();
        selfUpdate(user, requestFrom("u", "fullName", "New Name", "emailAddress",
            "u@example.org"));
        assertEquals("New Name", user.getFullName());
        assertTrue(user.checkPassword("old-pass"));
    }

    @Test void selfUpdateRefusesOtherSitesAndGet() throws Exception {
        User user = account();
        HttpServletRequest req = requestFrom("u", "fullName", "New Name");
        when(req.getHeader("Origin")).thenReturn("https://other.example");
        when(req.getHeader("Host")).thenReturn("wildbook.example");
        verify(selfUpdate(user, req)).sendError(HttpServletResponse.SC_FORBIDDEN);
        assertNull(user.getFullName());

        HttpServletResponse resp = response();
        new UserSelfUpdate().doGet(requestFrom("u"), resp);
        verify(resp).sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }

    private Collaboration collaboration(String state, String initiator) {
        Collaboration collab = new Collaboration("alice", "bob");
        collab.setState(state);
        collab.setEditInitiator(initiator);
        return collab;
    }

    // the state after username sends the request
    private String after(Collaboration collab, String username, String... params) throws Exception {
        HttpServletRequest req = requestFrom(username, params);
        when(req.getParameter("json")).thenReturn("1");
        try (MockedStatic<ServletUtilities> util = mockStatic(ServletUtilities.class);
            MockedStatic<ShepherdProperties> props = mockStatic(ShepherdProperties.class);
            MockedStatic<Collaboration> collabs = mockStatic(Collaboration.class,
                CALLS_REAL_METHODS);
            MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class,
                (m, c) -> when(m.getCollaboration("c1")).thenReturn(collab))) {
            props.when(() -> ShepherdProperties.getProperties(any(), any(), any())).thenReturn(
                new Properties());
            collabs.when(() -> Collaboration.collaborationBetweenUsers(any(Shepherd.class), any(),
                any())).thenReturn(collab);
            collabs.when(() -> Collaboration.collaborationBetweenUsers(anyString(), anyString(),
                any())).thenReturn(collab);
            new Collaborate().doPost(req, response());
        }
        return collab.getState();
    }

    private static String[] on(String action) {
        return new String[] { "collabId", "c1", "actionForExisting", action };
    }

    private static String[] approve(String which, String other) {
        return new String[] { "username", other, "approve", which };
    }

    @Test void oneSideAloneDoesNotReachApprovedOrEdit() throws Exception {
        for (String state : new String[] { Collaboration.STATE_INITIALIZED,
            Collaboration.STATE_REJECTED }) {
            Collaboration collab = collaboration(state, "alice");
            for (String[] step : new String[][] { on("invite_edit"), on("revoke"), on("invite"),
                approve("yes", "bob"), approve("edit", "bob"), on("invite_edit"),
                approve("no", "bob"), approve("yes", "bob"), on("invite"),
                approve("yes", "bob") }) {
                String now = after(collab, "alice", step);
                assertTrue(now.equals(Collaboration.STATE_INITIALIZED) ||
                    now.equals(Collaboration.STATE_REJECTED), String.join(" ", step) + " -> " + now);
            }
        }
    }

    @Test void theUsualFlow() throws Exception {
        Collaboration collab = collaboration(Collaboration.STATE_INITIALIZED, "alice");
        assertEquals(Collaboration.STATE_APPROVED, after(collab, "bob", approve("yes", "alice")));
        assertEquals(Collaboration.STATE_EDIT_PENDING_PRIV,
            after(collab, "alice", on("invite_edit")));
        assertEquals(Collaboration.STATE_EDIT_PENDING_PRIV,
            after(collab, "alice", approve("yes", "bob")));
        assertEquals(Collaboration.STATE_EDIT_PRIV, after(collab, "bob", approve("edit", "alice")));
        assertEquals(Collaboration.STATE_APPROVED, after(collab, "bob", approve("yes", "alice")));
        assertEquals(Collaboration.STATE_REJECTED, after(collab, "alice", on("revoke")));
    }

    @Test void changesNeedAPostFromThisSite() throws Exception {
        try (MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class)) {
            HttpServletResponse resp = response();
            new Collaborate().doGet(requestFrom("bob", approve("yes", "alice")), resp);
            verify(resp).sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);

            HttpServletRequest req = requestFrom("bob", approve("yes", "alice"));
            when(req.getHeader("Origin")).thenReturn("https://other.example");
            when(req.getHeader("Host")).thenReturn("wildbook.example");
            resp = response();
            new Collaborate().doPost(req, resp);
            verify(resp).sendError(HttpServletResponse.SC_FORBIDDEN);
            assertTrue(sh.constructed().isEmpty(), "refused before any database work");
        }
    }

    @Test void othersChangeNothing() throws Exception {
        for (String action : new String[] { "revoke", "invite", "invite_edit" }) {
            Collaboration collab = collaboration(Collaboration.STATE_APPROVED, "alice");
            assertEquals(Collaboration.STATE_APPROVED, after(collab, "mallory", on(action)));
        }
    }
}
