package org.ecocean.security;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.shiro.session.mgt.SimpleSession;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.apache.shiro.web.util.WebUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PageAuthenticationFilterTest {
    private final PageAuthenticationFilter filter = new PageAuthenticationFilter();
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final HttpServletResponse response = mock(HttpServletResponse.class);
    private final Subject subject = mock(Subject.class);

    @BeforeEach void setUp() {
        filter.setLoginUrl("/react/login");
        when(request.getMethod()).thenReturn("GET");
        when(request.getServletPath()).thenReturn("/myAccount.jsp");
        ThreadContext.bind(subject);
    }

    @AfterEach void unbind() {
        ThreadContext.unbindSubject();
    }

    private void checkBookmark(String context) throws Exception {
        SimpleSession session = new SimpleSession();
        when(subject.getSession()).thenReturn(session);
        when(subject.getSession(false)).thenReturn(session);
        when(request.getContextPath()).thenReturn(context);
        when(request.getRequestURI()).thenReturn(context + "/myAccount.jsp");
        when(request.getQueryString()).thenReturn("label=A%26B&lang=fr");
        // Simulate a container rewriting the URL before the first cookie round trip.
        when(response.encodeRedirectURL(anyString())).thenAnswer(call -> call.getArgument(0) + ";jsessionid=test");

        assertFalse(filter.onPreHandle(request, response, null));
        verify(response).sendRedirect(context + "/react/login");
        verify(response, never()).encodeRedirectURL(anyString());
        assertEquals(context + "/myAccount.jsp?label=A%26B&lang=fr",
            WebUtils.getSavedRequest(request).getRequestUrl());
    }

    @Test void firstVisitSavesTheBookmarkAndRedirectsWithoutASessionId() throws Exception {
        checkBookmark("");
    }

    @Test void rememberedUserStillHasToSignInUnderANonRootContext() throws Exception {
        when(subject.isRemembered()).thenReturn(true);
        when(subject.getPrincipal()).thenReturn("reader");
        checkBookmark("/wildbook");
    }

    @Test void authenticatedRequestContinuesToTheRemainingFilters() throws Exception {
        when(subject.getPrincipal()).thenReturn("reader");
        when(subject.isAuthenticated()).thenReturn(true);
        assertTrue(filter.onPreHandle(request, response, null));
        verify(response, never()).sendRedirect(anyString());
    }
}
