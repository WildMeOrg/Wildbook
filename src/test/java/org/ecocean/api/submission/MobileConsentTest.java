package org.ecocean.api.submission;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.subject.Subject;
import org.ecocean.User;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MobileConsentTest {
    final MobileSite site = new MobileSite("https://example.org", UUID.randomUUID().toString());
    final HttpServletRequest req = mock(HttpServletRequest.class);

    void validRequest() {
        when(req.getLocale()).thenReturn(java.util.Locale.ENGLISH);
        when(req.getParameter("redirect_uri")).thenReturn(site.redirect());
        when(req.getParameter("client_id")).thenReturn("wildbook-mobile");
        when(req.getParameter("state")).thenReturn(MobileCodes.random());
        when(req.getParameter("code_challenge")).thenReturn(MobileCodes.random());
        when(req.getParameter("code_challenge_method")).thenReturn("S256");
        when(req.getParameter("response_type")).thenReturn("code");
    }

    @Test void missingRoleNeverHidesBehindDisabledServiceAndReceiptsStayReadable() {
        User user = mock(User.class);
        when(user.getUsername()).thenReturn("field");
        String id = UUID.randomUUID().toString();
        try (var config = mockStatic(MobileSite.class, CALLS_REAL_METHODS);
             var role = mockStatic(SubmissionPolicy.class);
             var db = mockConstruction(Shepherd.class)) {
            config.when(() -> MobileSite.human(any(Shepherd.class), eq(id))).thenReturn(user);
            config.when(MobileSite::enabled).thenReturn(false);
            JSONObject read = site.account(id, false, false);
            assertFalse(read.getBoolean("hasRole"));
            assertFalse(read.getBoolean("mobileEnabled"));
            assertEquals("field", read.getString("username"));
            assertEquals("MOBILE_ROLE_REQUIRED", assertThrows(SubmissionException.class,
                () -> site.account(id, true, true)).code);
            role.when(() -> SubmissionPolicy.enrolled(any(Shepherd.class), eq(id))).thenReturn(true);
            assertEquals("RENEW_SIGN_IN", assertThrows(SubmissionException.class,
                () -> site.account(id, false, true)).code);
            assertEquals("MOBILE_UNAVAILABLE", assertThrows(SubmissionException.class,
                () -> site.account(id, true, true)).code);
        }
    }

    @Test void exactRedirectAndPkceOnly() {
        validRequest();
        assertEquals("en", MobileAuthorization.parameters(site, req).getString("lang"));
        when(req.getParameter("redirect_uri")).thenReturn(site.redirect() + "?other");
        assertThrows(SubmissionException.class, () -> MobileAuthorization.parameters(site, req));
        validRequest();
        when(req.getParameter("code_challenge_method")).thenReturn("plain");
        assertThrows(SubmissionException.class, () -> MobileAuthorization.parameters(site, req));
    }

    @Test void onlyExplicitSameOriginConsentReleasesACode() throws Exception {
        validRequest();
        HttpSession browser = mock(HttpSession.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        User user = mock(User.class);
        String id = UUID.randomUUID().toString();
        when(user.getId()).thenReturn(id);
        when(user.getUsername()).thenReturn("a<b");
        Subject subject = mock(Subject.class);
        when(subject.isAuthenticated()).thenReturn(true);
        when(req.getServletPath()).thenReturn(MobileAuthorization.AUTHORIZE);
        when(req.getSession()).thenReturn(browser);
        when(req.getSession(false)).thenReturn(browser);
        StringWriter body = new StringWriter();
        when(res.getWriter()).thenReturn(new PrintWriter(body));
        try (var config = mockStatic(MobileSite.class, CALLS_REAL_METHODS);
             var security = mockStatic(SecurityUtils.class);
             var db = mockConstruction(Shepherd.class, (s, c) -> when(s.getUser(req)).thenReturn(user))) {
            config.when(() -> MobileSite.forRequest(req)).thenReturn(site);
            config.when(() -> MobileSite.human(any(Shepherd.class), eq(id))).thenReturn(user);
            security.when(SecurityUtils::getSubject).thenReturn(subject);
            MobileAuthorization auth = new MobileAuthorization();
            when(req.getMethod()).thenReturn("GET");
            auth.service(req, res);
            assertTrue(body.toString().contains("a&lt;b"));
            assertTrue(body.toString().contains("api-submission"));
            ArgumentCaptor<String> saved = ArgumentCaptor.forClass(String.class);
            verify(browser).setAttribute(anyString(), saved.capture());
            when(browser.getAttribute(anyString())).thenReturn(saved.getValue());
            when(req.getMethod()).thenReturn("POST");
            when(req.getParameter("action")).thenReturn("allow");
            when(req.getHeader("Origin")).thenReturn("https://example.net");
            auth.service(req, res);
            when(req.getHeader("Origin")).thenReturn(site.instance);
            auth.service(req, res);
            verify(res, never()).setHeader(eq("Location"), anyString());
            when(req.getParameter("proof")).thenReturn(new JSONObject(saved.getValue()).getString("proof"));
            auth.service(req, res);
            verify(browser).removeAttribute(anyString());
            verify(res).setHeader(eq("Location"), startsWith(site.redirect() + "#code="));
        }
    }
}
