package org.ecocean.security;

import java.io.IOException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;
import org.apache.shiro.web.filter.authc.FormAuthenticationFilter;
import org.apache.shiro.web.util.WebUtils;

/** Shiro form authentication that keeps session IDs out of login redirect URLs. */
public final class PageAuthenticationFilter extends FormAuthenticationFilter {
    @Override protected void redirectToLogin(ServletRequest request, ServletResponse response) throws IOException {
        // On a first visit Tomcat can append ;jsessionid to the redirect before it knows
        // whether the browser accepts cookies. Shiro then rejects its own login URL.
        super.redirectToLogin(request, new HttpServletResponseWrapper(WebUtils.toHttp(response)) {
            @Override public String encodeRedirectURL(String url) {
                return url;
            }
        });
    }
}
