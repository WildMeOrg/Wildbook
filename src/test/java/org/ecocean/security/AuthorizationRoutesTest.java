package org.ecocean.security;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.shiro.config.Ini;
import org.apache.shiro.util.AntPathMatcher;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthorizationRoutesTest {
    private Ini configuration() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList filters = factory.newDocumentBuilder()
            .parse(Path.of("src/main/webapp/WEB-INF/web.xml").toFile()).getElementsByTagName("filter");
        for (int i = 0; i < filters.getLength(); i++) {
            Element filter = (Element)filters.item(i);
            if ("ShiroFilter".equals(filter.getElementsByTagName("filter-name").item(0).getTextContent())) {
                Ini ini = new Ini();
                ini.load(filter.getElementsByTagName("param-value").item(0).getTextContent());
                return ini;
            }
        }
        throw new AssertionError("Shiro configuration missing");
    }

    private Ini.Section routes() throws Exception {
        return configuration().getSection("urls");
    }

    @Test void pageLoginKeepsTheContextPathAndUsesTheSessionCookie() throws Exception {
        Ini.Section main = configuration().getSection("main");
        assertEquals(PageAuthenticationFilter.class.getName(), main.get("authcPage"));
        assertEquals(main.get("authc.loginUrl"), main.get("authcPage.loginUrl"));
        PageAuthenticationFilter filter = new PageAuthenticationFilter();
        filter.setLoginUrl(main.get("authcPage.loginUrl"));
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getContextPath()).thenReturn("/wildbook");
        filter.redirectToLogin(request, response);
        verify(response).sendRedirect("/wildbook/react/login");
        verify(response, never()).encodeRedirectURL(anyString());
    }

    @Test void expiredPageApiRequestsReturnJsonWithoutSavingTheRequest() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getContextPath()).thenReturn("/wildbook");
        when(request.getServletPath()).thenReturn("/api/v3");
        when(request.getPathInfo()).thenReturn("/test");
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        assertFalse(new PageAuthenticationFilter().onAccessDenied(request, response));
        verify(response).setStatus(401);
        verify(response).setHeader("Cache-Control", "no-store");
        verify(response).setContentType("application/json");
        verify(response, never()).sendRedirect(anyString());
        assertFalse(new org.json.JSONObject(body.toString()).getBoolean("success"));
    }

    private String firstRule(Ini.Section routes, String path) {
        AntPathMatcher matcher = new AntPathMatcher();
        for (Map.Entry<String, String> rule : routes.entrySet()) {
            if (matcher.matches(rule.getKey(), path)) return rule.getValue();
        }
        return null;
    }

    @Test void sensitiveWriteRoutesRequireAuthenticationBeforeHandlerChecks() throws Exception {
        Ini.Section routes = routes();
        for (String path : new String[] {"/EncounterSetBehavior", "/OccurrenceAddComment", "/EncounterAddComment", "/MediaAssetModify"}) {
            assertEquals("authc, roles[researcher]", firstRule(routes, path), path);
        }
        assertEquals("authc", firstRule(routes, "/ProjectDelete"));
        assertEquals("authc, roles[admin]", firstRule(routes, "/UserDelete"));
    }

    @Test void legacyGridScanRoutesAreAdminOnly() throws Exception {
        Ini.Section routes = routes();
        for (String path : new String[] {"/ScanWorkItemResultsHandler2", "/scanWorkItemResultsHandler2",
                "/ScanResultsServlet", "/WriteOutScanTask", "/GridHeartbeatReceiver",
                "/gridHeartbeatReceiver", "/ScanAppletSupport", "/scanAppletSupport"}) {
            assertEquals("authc, roles[admin]", firstRule(routes, path), path);
        }
    }

    @Test void organizationEditorRoutesRequireASignedInSiteAdmin() throws Exception {
        Ini.Section routes = routes();
        for (String path : new String[] {"/react/admin/organizations", "/react/admin/organizations/",
                "/appadmin/editOrg.jsp", "/editOrg.jsp"}) {
            assertEquals("authcPage, roles[admin]", firstRule(routes, path), path);
        }
        assertNotEquals("authcPage, roles[admin]", firstRule(routes, "/react/login"));
        assertEquals("authcPage", firstRule(routes, "/api/v3/organizations/memberships"));
    }

    @Test void legacyRestRoutesRequireARole() throws Exception {
        Ini.Section routes = routes();
        for (String path : new String[] {"/api", "/api/jdoql", "/api/org.ecocean.Encounter/1"}) {
            assertEquals("authcBasicWildbook, roles[researcher]", firstRule(routes, path), path);
        }
        assertEquals("authc, roles[admin]", firstRule(routes, "/LightRest/jdoql"));
    }

    @Test void v3RoutesAreNotCaughtByTheLegacyApiRule() throws Exception {
        Ini.Section routes = routes();
        for (String path : new String[] {"/api/v3/login", "/api/v3/site-settings",
                "/api/v3/encounters/1", "/api/v3/user/1"}) {
            assertEquals("anon", firstRule(routes, path), path);
        }
        assertEquals("authc", firstRule(routes, "/api/v3/bulk-import/1"));
        assertEquals("submissionAuth", firstRule(routes, "/api/v3/submissions/1"));
        assertEquals("tokenAuthSearch", firstRule(routes, "/api/v3/search/encounter"));
        assertEquals("tokenAuthSearch", firstRule(routes, "/api/v3/media/resolve"));
        assertEquals("authc, roles[researcher]", firstRule(routes, "/api/v3/bulk-export/1"));
        assertEquals("authc", firstRule(routes, "/api/v3/match-inspection/1"));
        assertEquals("authc", firstRule(routes, "/api/v3/organizations"));
        assertEquals("authc", firstRule(routes, "/api/v3/organizations/1"));
        assertEquals("anon", firstRule(routes, "/api/v3/organizations/1/service-keys/2"));
        assertEquals("authcBasicWildbook, roles[admin]",
            firstRule(routes, "/api/v3/can-user-access"));
    }

    @Test void scanResultPagesRequireResearcher() throws Exception {
        Ini.Section routes = routes();
        for (String path : new String[] {"/encounters/scanEndApplet.jsp",
                "/encounters/i3sScanEndApplet.jsp"}) {
            assertEquals("authc, roles[researcher]", firstRule(routes, path), path);
        }
    }
}
