package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrganizationMembershipsTest {
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final HttpServletResponse response = mock(HttpServletResponse.class);
    private final Subject subject = mock(Subject.class);

    @BeforeEach void signIn() throws Exception {
        when(request.getServletPath()).thenReturn("/api/v3/organizations");
        when(request.getPathInfo()).thenReturn("/memberships");
        when(request.getUserPrincipal()).thenReturn(() -> "root");
        when(subject.isAuthenticated()).thenReturn(true);
        when(subject.getPrincipal()).thenReturn("root");
        ThreadContext.bind(subject);
        when(request.isUserInRole("admin")).thenReturn(true);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
    }

    @AfterEach void signOut() {
        ThreadContext.unbindSubject();
    }

    @Test void sessionAndMatchingSiteAdminPrincipalAreMandatory() throws Exception {
        assertTrue(OrganizationMemberships.adminSession(request));
        when(subject.isAuthenticated()).thenReturn(false);
        assertFalse(OrganizationMemberships.adminSession(request));
        when(subject.isAuthenticated()).thenReturn(true);
        when(subject.getPrincipal()).thenReturn("other");
        assertFalse(OrganizationMemberships.adminSession(request));
        when(subject.getPrincipal()).thenReturn("root");
        when(request.getHeader("Authorization")).thenReturn("Basic unrelated");
        assertFalse(OrganizationMemberships.adminSession(request));
        when(request.getHeader("Authorization")).thenReturn(null);
        when(request.isUserInRole("admin")).thenReturn(false);
        when(request.isUserInRole("orgAdmin")).thenReturn(true);
        new ServiceKeys().doGet(request, response);
        verify(response).setStatus(403);
        when(request.getUserPrincipal()).thenReturn(null);
        new ServiceKeys().doPost(request, response);
        verify(response).setStatus(401);
        verify(request, never()).getInputStream();
    }

    @Test void rememberedAdminMustSignInAgainBeforeReadingOrWriting() throws Exception {
        when(subject.isAuthenticated()).thenReturn(false);
        when(subject.isRemembered()).thenReturn(true);
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        ServiceKeys servlet = new ServiceKeys();
        servlet.doGet(request, response);
        assertEquals(401, new org.json.JSONObject(body.toString()).getInt("statusCode"));
        body.getBuffer().setLength(0);
        servlet.doPost(request, response);
        assertEquals(401, new org.json.JSONObject(body.toString()).getInt("statusCode"));
        verify(response, times(2)).setStatus(401);
        verify(response, never()).sendRedirect(anyString());
        verify(request, never()).getInputStream();
    }

    @Test void rejectsForeignOrFormWritesBeforeReading() throws Exception {
        when(request.getHeader("Host")).thenReturn("wildbook.example");
        when(request.getHeader("Origin")).thenReturn("https://other.example");
        when(request.getHeader("X-Requested-With")).thenReturn("XMLHttpRequest");
        when(request.getContentType()).thenReturn("application/json");
        new ServiceKeys().doPost(request, response);
        when(request.getHeader("Origin")).thenReturn("https://wildbook.example");
        when(request.getHeader("X-Requested-With")).thenReturn(null);
        new ServiceKeys().doPost(request, response);
        verify(response, times(2)).setStatus(403);
        when(request.getHeader("X-Requested-With")).thenReturn("XMLHttpRequest");
        when(request.getContentType()).thenReturn("text/plain");
        new ServiceKeys().doPost(request, response);
        verify(response).setStatus(415);
        new ServiceKeys().doDelete(request, response);
        verify(response).setStatus(405);
        verify(request, never()).getInputStream();
    }

    @Test void invalidAndOversizeBodiesAreRejected() throws Exception {
        when(request.getHeader("X-Requested-With")).thenReturn("XMLHttpRequest");
        when(request.getContentType()).thenReturn("application/json");
        javax.servlet.ServletInputStream input = mock(javax.servlet.ServletInputStream.class);
        when(request.getInputStream()).thenReturn(input);
        when(input.readNBytes(anyInt())).thenReturn(new byte[] { '{' }, new byte[8193]);
        new ServiceKeys().doPost(request, response);
        verify(response).setStatus(400);
        new ServiceKeys().doPost(request, response);
        verify(response).setStatus(413);
    }

    @Test void membershipHandlerDoesNotClaimAnyOtherRoute() throws Exception {
        when(request.getPathInfo()).thenReturn("/memberships/");
        new ServiceKeys().doGet(request, response);
        when(request.getServletPath()).thenReturn("/api/v3/service-keys");
        when(request.getPathInfo()).thenReturn("/memberships");
        new ServiceKeys().doGet(request, response);
        verify(response, times(2)).setStatus(404);
    }

    @Test void bookmarksOnlyPrefillEncodedFields() {
        when(request.getContextPath()).thenReturn("/wildbook");
        when(request.getParameter("organization")).thenReturn("Équipe A & B");
        when(request.getParameter("username")).thenReturn("a+b");
        when(request.getParameter("commit")).thenReturn("1");
        when(request.getParameter("remove")).thenReturn("false");
        String url = OrganizationMemberships.editorUrl(request);
        assertEquals("/wildbook/react/admin/organizations?review=1&organization=%C3%89quipe+A+%26+B&username=a%2Bb", url);
        when(request.getParameter("remove")).thenReturn("");
        assertTrue(OrganizationMemberships.editorUrl(request).endsWith("&remove=1"));
    }
}
