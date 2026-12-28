package org.ecocean.security;

import java.nio.file.Path;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.shiro.config.Ini;
import org.apache.shiro.util.AntPathMatcher;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import static org.junit.jupiter.api.Assertions.*;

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

    @Test void bookmarkedPagesKeepTheirRoleRequirements() throws Exception {
        Ini ini = configuration();
        Ini.Section main = ini.getSection("main");
        assertEquals(PageAuthenticationFilter.class.getName(), main.get("authcPage"));
        assertEquals(main.get("authc.loginUrl"), main.get("authcPage.loginUrl"));

        Ini.Section urls = ini.getSection("urls");
        assertEquals("authcPage", firstRule(urls, "/myAccount.jsp"));
        assertEquals("authcPage, roles[researcher]", firstRule(urls, "/projects/projectList.jsp"));
        assertEquals("authcPage, roles[researcher]", firstRule(urls, "/individualSearch.jsp"));
        assertEquals(3L, urls.values().stream().filter(chain -> chain.contains("authcPage")).count());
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
