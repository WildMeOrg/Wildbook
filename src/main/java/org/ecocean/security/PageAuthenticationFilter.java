package org.ecocean.security;

import java.io.IOException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;
import org.apache.shiro.web.filter.authc.FormAuthenticationFilter;
import org.apache.shiro.web.util.WebUtils;

/** Use Shiro's standard login and bookmark handling with cookie-based redirects. */
public final class PageAuthenticationFilter extends FormAuthenticationFilter {
    @Override protected boolean onAccessDenied(ServletRequest request, ServletResponse response) throws Exception {
        // A background request must never replace the page saved for return after sign-in.
        String path = WebUtils.getPathWithinApplication(WebUtils.toHttp(request));
        if (path != null && path.startsWith("/api/v3/")) {
            HttpServletResponse reply = WebUtils.toHttp(response);
            reply.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            reply.setHeader("Cache-Control", "no-store");
            reply.setContentType("application/json");
            reply.setCharacterEncoding("UTF-8");
            reply.getWriter().write("{\"success\":false,\"statusCode\":401}");
            return false;
        }
        return super.onAccessDenied(request, response);
    }

    @Override protected void redirectToLogin(ServletRequest request, ServletResponse response) throws IOException {
        // A first visit has no session cookie yet. Keep the new session ID out of the login URL.
        super.redirectToLogin(request, new HttpServletResponseWrapper(WebUtils.toHttp(response)) {
            @Override public String encodeRedirectURL(String url) {
                return url;
            }
        });
    }
}
