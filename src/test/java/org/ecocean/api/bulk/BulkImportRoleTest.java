package org.ecocean.api;

import javax.jdo.PersistenceManager;
import javax.jdo.PersistenceManagerFactory;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.ServletException;

import org.ecocean.servlet.importer.ImportTask;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.ShepherdPMF;
import org.ecocean.User;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Starting a bulk import takes researcher or admin; deleting also allows orgAdmin; reading takes no role. */
class BulkImportRoleTest {
    static final String TASK_URI = "/api/v3/bulk-import/00000000-0000-0000-0000-000000000000";
    PersistenceManagerFactory mockPMF;
    HttpServletRequest mockRequest;
    HttpServletResponse mockResponse;
    BulkImport apiServlet;
    StringWriter responseOut;

    @BeforeEach void setUp()
    throws IOException {
        mockRequest = mock(HttpServletRequest.class);
        mockResponse = mock(HttpServletResponse.class);
        mockPMF = mock(PersistenceManagerFactory.class);
        apiServlet = new BulkImport();
        responseOut = new StringWriter();
        when(mockResponse.getWriter()).thenReturn(new PrintWriter(responseOut));
    }

    // a user holding only the named roles (none for an empty list)
    static User userWith(String... roles) {
        User user = mock(User.class);
        when(user.getId()).thenReturn("00000000-0000-4000-8000-0000000000aa");
        when(user.getUsername()).thenReturn("someone");
        for (String role : roles) {
            if ("admin".equals(role)) when(user.isAdmin(any())).thenReturn(true);
            when(user.hasRoleByName(eq(role), any())).thenReturn(true);
        }
        return user;
    }

    private JSONObject run(User user, String method)
    throws ServletException, IOException {
        return run(user, method, false);
    }

    // deletes: whether the request should reach the task delete
    private JSONObject run(User user, String method, boolean deletes)
    throws ServletException, IOException {
        try (MockedConstruction<Shepherd> shepherds = mockConstruction(Shepherd.class,
                (mock, context) -> {
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(user);
            when(mock.getPM()).thenReturn(mock(PersistenceManager.class));
            doNothing().when(mock).beginDBTransaction();
        });
             MockedStatic<ShepherdPMF> pmf = mockStatic(ShepherdPMF.class);
             MockedStatic<ImportTask> tasks = mockStatic(ImportTask.class)) {
            pmf.when(() -> ShepherdPMF.getPMF(any(String.class))).thenReturn(mockPMF);
            tasks.when(() -> ImportTask.deleteWithRelated(anyString(), any(), any())).thenReturn(
                new java.util.LinkedHashSet<String>());
            if ("POST".equals(method)) apiServlet.doPost(mockRequest, mockResponse);
            if ("GET".equals(method)) apiServlet.doGet(mockRequest, mockResponse);
            if ("DELETE".equals(method)) apiServlet.doDelete(mockRequest, mockResponse);
            tasks.verify(() -> ImportTask.deleteWithRelated(anyString(), any(), any()),
                deletes ? times(1) : never());
        }
        responseOut.flush();
        return new JSONObject(responseOut.toString());
    }

    private void postRows() throws IOException {
        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
        when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader(
            "{\"bulkImportId\": \"00000000-0000-4000-8000-000000000001\", \"rows\": []}")));
    }

    @Test void postWithoutAnyRoleIs403BeforeReadingThePayload()
    throws Exception {
        postRows();
        JSONObject out = run(userWith(), "POST");
        verify(mockResponse).setStatus(403);
        assertFalse(out.getBoolean("success"));
        assertEquals("bulk import requires the researcher or admin role", out.getString("error"));
        verify(mockRequest, never()).getReader();
        verify(mockRequest, never()).getInputStream();
    }

    @Test void postAsOrgAdminOnlyIs403()
    throws Exception {
        postRows();
        run(userWith("orgAdmin"), "POST");
        verify(mockResponse).setStatus(403);
        verify(mockRequest, never()).getReader();
    }

    @Test void postAsResearcherOrAdminPassesTheRoleCheck()
    throws Exception {
        for (String role : new String[] { "researcher", "admin" }) {
            setUp();
            when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import");
            when(mockRequest.getReader()).thenReturn(new BufferedReader(new StringReader("{}")));
            // the next check is the payload's: proof the role check let the request through
            ServletException ex = assertThrows(ServletException.class,
                () -> run(userWith(role), "POST"));
            assertEquals("no rows in payload", ex.getMessage(), role);
            verify(mockResponse, never()).setStatus(403);
        }
    }

    @Test void getWithoutAnyRoleIsLeftToTheTaskChecks()
    throws Exception {
        when(mockRequest.getRequestURI()).thenReturn(TASK_URI);
        run(userWith(), "GET");
        verify(mockResponse).setStatus(404); // no such task: nothing refused it before the lookup
        verify(mockResponse, never()).setStatus(403);
    }

    // the encounter search filters load this for every logged-in user, retrying until it succeeds
    @Test void sourceNamesWithoutAnyRoleIs200()
    throws Exception {
        when(mockRequest.getRequestURI()).thenReturn("/api/v3/bulk-import/sourceNames");
        JSONObject out = run(userWith(), "GET");
        verify(mockResponse).setStatus(200);
        assertEquals(0, out.getJSONArray("sourceNames").length());
    }

    @Test void deleteWithoutAnyRoleIs403AndDeletesNothing()
    throws Exception {
        when(mockRequest.getRequestURI()).thenReturn(TASK_URI);
        JSONObject out = run(userWith(), "DELETE");
        verify(mockResponse).setStatus(403);
        assertFalse(out.getBoolean("success"));
    }

    @Test void deleteWithoutAUserIs400AndDeletesNothing()
    throws Exception {
        when(mockRequest.getRequestURI()).thenReturn(TASK_URI);
        JSONObject out = run(null, "DELETE");
        verify(mockResponse).setStatus(400);
        assertEquals("java.io.IOException: must provide id and user", out.getString("error"));
    }

    @Test void deleteAsOrgAdminReachesTheTaskCheck()
    throws Exception {
        when(mockRequest.getRequestURI()).thenReturn(TASK_URI);
        run(userWith("orgAdmin"), "DELETE", true); // per-task permission is checked in there
        verify(mockResponse, never()).setStatus(403);
    }
}
