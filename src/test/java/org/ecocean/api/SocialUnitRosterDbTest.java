package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.ecocean.Annotation;
import org.ecocean.CommonConfiguration;
import org.ecocean.Keyword;
import org.ecocean.Organization;
import org.ecocean.Project;
import org.ecocean.SystemValue;
import org.ecocean.media.URLAssetStore;
import org.ecocean.security.Collaboration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.User;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.ecocean.social.Membership;
import org.ecocean.social.SocialUnit;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class SocialUnitRosterDbTest {
    @Container static final PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine");
    private static final String CTX = "context0";
    private static final Properties props = new Properties();
    static final String NAME = "Pod A & B + #1 / 守 20%";

    @BeforeAll static void initialize() {
        Properties site = new Properties();
        site.setProperty("collaborationSecurityEnabled", "true");
        CommonConfiguration.initialize(CTX, site);
        TestPMFUtil.closePMF(CTX);
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            MarkedIndividual whale = new MarkedIndividual("A07", encounter("first", "anna", 2013, "Bay"));
            whale.setId("visible");
            whale.setSkipAutoIndexing(true);
            whale.addEncounter(encounter("second", "anna", 2016, "Bay"));
            whale.addEncounter(encounter("unknown-date", "anna", -1, null));
            Encounter hidden = encounter("private", "bob", 1980, "Harbor");
            whale.addEncounter(hidden);
            URLAssetStore store = new URLAssetStore("roster-test");
            db.getPM().makePersistent(store);
            photo(db, store, whale.getEncounters().get(0), "show", "ProfilePhoto");
            photo(db, store, whale.getEncounters().get(0), "excluded", "NoProfilePhoto");
            int pin = photo(db, store, hidden, "restricted", null);
            String key = "individual.portrait." + UUID.nameUUIDFromBytes("visible".getBytes(StandardCharsets.UTF_8));
            db.getPM().makePersistent(new SystemValue(key, new JSONObject().put("value", pin)));
            SocialUnit unit = new SocialUnit(NAME);
            unit.addMember(new Membership(whale, "calf", 1400000000000L, 1600000000000L));
            unit.addMember(new Membership(whale, "adult"));
            MarkedIndividual other = new MarkedIndividual("B07", encounter("other", "bob", 2018, "Bay"));
            other.setSkipAutoIndexing(true);
            other.setId("other");
            photo(db, store, other.getEncounters().get(0), "other-photo", null);
            unit.addMember(new Membership(other, "mother"));
            MarkedIndividual orphan = new MarkedIndividual();
            orphan.setSkipAutoIndexing(true);
            unit.addMember(new Membership(orphan));
            SocialUnit publicUnit = new SocialUnit("public group");
            MarkedIndividual shared = new MarkedIndividual("P01", encounter("public-id", "public", 2010, "Bay"));
            shared.setSkipAutoIndexing(true);
            publicUnit.addMember(new Membership(shared));
            publicUnit.addMember(new Membership(other));
            db.getPM().makePersistent(publicUnit);
            db.getPM().makePersistent(unit);
            db.getPM().makePersistent(new SocialUnit("empty"));
            User anna = new User("anna", "pw", "salt");
            User manager = new User("manager", "pw", "salt");
            Organization org = new Organization("team");
            org.addMember(anna);
            org.addMember(manager);
            db.getPM().makePersistent(org);
            // Organization manager access is independent of personal collaborations.
            Collaboration rejection = new Collaboration("manager", "anna");
            rejection.setState(Collaboration.STATE_REJECTED);
            db.getPM().makePersistent(rejection);
            Project project = new Project("tagged");
            project.setOwner(anna);
            db.getPM().makePersistent(project);
            whale.addName("tagged", "Local name");
            anna.setProjectIdForPreferredContext(project.getId());
            manager.setProjectIdForPreferredContext(project.getId());
            for (String state : List.of("approved", "edit", "rejected")) {
                db.getPM().makePersistent(new User(state, "pw", "salt"));
                Collaboration collab = new Collaboration(state, "anna");
                collab.setState(state);
                db.getPM().makePersistent(collab);
            }
            assertTrue(db.commitDBTransactionWithStatus());
        } finally {
            db.rollbackAndClose();
        }
    }

    @AfterAll static void close() {
        TestPMFUtil.closePMF(CTX);
    }

    static Encounter encounter(String id, String owner, int year, String location) {
        Encounter enc = new Encounter();
        enc.setSkipAutoIndexing(true);
        enc.setEncounterNumber(id);
        enc.setSubmitterID(owner);
        enc.setYear(year);
        enc.setLocationID(location);
        return enc;
    }

    private static int photo(Shepherd db, URLAssetStore store, Encounter enc, String name, String keyword) {
        var ma = store.create("https://example.invalid/" + name + ".jpg");
        ma.setSkipAutoIndexing(true);
        ma.addLabel("_original");
        if (keyword != null) ma.addKeyword(new Keyword(keyword));
        db.getPM().makePersistent(ma);
        var feature = ma.generateUnityFeature();
        Annotation annotation = new Annotation(null, feature);
        feature.setAnnotation(annotation);
        annotation.setSkipAutoIndexing(true);
        db.getPM().makePersistent(annotation);
        enc.addAnnotation(annotation);
        return ma.getIdInt();
    }

    static JSONObject read(String name, String username, String role, String... members) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("name")).thenReturn(name);
        if (members.length > 0) when(request.getParameterValues("member")).thenReturn(members);
        if (role != null) when(request.isUserInRole(role)).thenReturn(true);
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            return SocialUnitRoster.read(request, db, username == null ? null : db.getUser(username));
        } finally {
            db.rollbackAndClose();
        }
    }

    @Test void reusedMembershipAndPartialHistoryDoNotMultiplyOrDiscloseEncounters() {
        JSONObject data = read(NAME, "anna", null);
        assertEquals(NAME, data.getString("name"));
        var members = data.getJSONArray("members");
        assertEquals(1, members.length());
        JSONObject row = members.getJSONObject(0);
        assertEquals("Local name", row.getString("displayName"));
        assertEquals(2, row.getJSONArray("periods").length());
        Membership period = new Membership(new MarkedIndividual(), "calf", 1400000000000L, 1600000000000L);
        JSONObject first = row.getJSONArray("periods").getJSONObject(0);
        assertEquals(period.getStartDate(), first.getString("startDate"));
        assertEquals(period.getEndDate(), first.getString("endDate"));
        assertEquals(3, row.getInt("numberEncounters"));
        assertEquals(1, row.getInt("numberLocations"));
        assertEquals("2013", row.getString("firstSeen"));
        assertEquals(List.of(2013, 2016), row.getJSONArray("years").toList());
        for (String hidden : List.of("1980", "Harbor", "bob", "mother", "B07"))
            assertFalse(data.toString().contains(hidden), hidden);
    }

    @Test void conflictingCollaborationsKeepOnlySharedRights() {
        assertEquals("approved", RecordGrants.commonGrant("approved", "edit"));
        assertEquals("rejected", RecordGrants.commonGrant("edit", "rejected"));
    }

    @Test void acceptsPublicCollaborationOrganizationAndLocationGrants() {
        assertEquals(1, read("public group", "anna", null).getJSONArray("members").length());
        for (String viewer : List.of("approved", "edit", "manager")) {
            String role = "manager".equals(viewer) ? "orgAdmin" : null;
            var rows = read(NAME, viewer, role).getJSONArray("members");
            assertEquals(1, rows.length());
            assertEquals("A07", rows.getJSONObject(0).getString("displayName"));
        }
        assertEquals(2, read(NAME, "rejected", "Bay").getJSONArray("members").length());
        assertEquals(3, read(NAME, "anna", "admin").getJSONArray("members").length());
        assertTrue(read("empty", "anna", "admin").getJSONArray("members").isEmpty());
    }

    @Test void missingAccountCannotReadEvenPublicMembersOrTheirPhotos() {
        JSONObject denied = read("missing", null, null);
        assertEquals(401, denied.getInt("statusCode"));
        assertTrue(denied.similar(read("public group", null, null)));
        assertTrue(denied.similar(read(NAME, null, "admin", "visible")));
    }

    @Test void doesNotDistinguishPrivateUnitsFromMissingOnes() {
        JSONObject missing = read("missing", "anna", null);
        assertEquals(404, missing.getInt("statusCode"));
        assertTrue(missing.similar(read(NAME, "rejected", null)));
        assertTrue(missing.similar(read("empty", "approved", null)));
        assertEquals(400, read(" ", "anna", null).getInt("statusCode"));
        assertEquals(400, read("bad\0name", "anna", null).getInt("statusCode"));
        assertEquals(400, read(NAME, "anna", null, "bad\0id").getInt("statusCode"));
        assertEquals(400, read(NAME, "anna", null, new String[11]).getInt("statusCode"));
    }

    @Test void photosRequireCurrentUnitMembershipAndVisibleParentEvenForPinnedAssets() {
        assertEquals(404, read(NAME, "anna", null, "visible", "other").getInt("statusCode"));
        String selected = read(NAME, "anna", null, "visible").getJSONArray("photos").toString();
        assertTrue(selected.contains("show.jpg"), selected);
        assertFalse(selected.contains("restricted"));
        assertFalse(selected.contains("excluded"));
        assertFalse(selected.contains("other-photo"));
        var admin = read(NAME, "anna", "admin", "visible").getJSONArray("photos");
        assertTrue(admin.toString().contains("restricted.jpg"));
        assertEquals(404, read("public group", "anna", "admin", "visible").getInt("statusCode"));
    }

    @Test void aDeletedOrChangedRepresentativeHasNoCacheableDecision() {
        Shepherd db = mock(Shepherd.class);
        when(db.getPM()).thenReturn(mock(javax.jdo.PersistenceManager.class));
        when(db.getEncounter("changed")).thenReturn(encounter("changed", "bob", 2000, "Bay"));
        assertNull(SocialUnitRoster.visible(db, null, "changed", "anna", "Bay"));
        assertNull(SocialUnitRoster.visible(db, null, "deleted", "anna", "Bay"));
    }

    @Test void servletRejectsRememberedAndMismatchedIdentities() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        when(request.getMethod()).thenReturn("GET");
        when(request.getPathInfo()).thenReturn("/social-unit");
        when(request.getUserPrincipal()).thenReturn(() -> "anna");
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn("anna");
        when(subject.isRemembered()).thenReturn(true);
        ThreadContext.bind(subject);
        try {
            new MarkedIndividualInfo().service(request, response);
            verify(response).setHeader("Cache-Control", "no-store");
            verify(response).setStatus(401);
            assertFalse(new JSONObject(body.toString()).getBoolean("success"));
            when(subject.isAuthenticated()).thenReturn(true);
            when(subject.getPrincipal()).thenReturn("someone-else");
            new MarkedIndividualInfo().service(request, response);
            verify(response, times(2)).setStatus(401);
            verify(response, never()).sendRedirect(anyString());
        } finally {
            ThreadContext.unbindSubject();
        }
    }

    @Test void servletIsReadOnlyAndNeverCachesTheRoster() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getMethod()).thenReturn("POST");
        when(request.getPathInfo()).thenReturn("/social-unit");
        when(request.getUserPrincipal()).thenReturn(() -> "anna");
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn("anna");
        when(subject.isAuthenticated()).thenReturn(true);
        ThreadContext.bind(subject);
        try {
            new MarkedIndividualInfo().service(request, response);
            verify(response).setStatus(405);
            verify(response).setHeader("Cache-Control", "no-store");
        } finally {
            ThreadContext.unbindSubject();
        }
    }

    @Test void aRevokedGrantCannotAuthorizeTheNextPhotoPage() throws Exception {
        assertTrue(read(NAME, "approved", null).getBoolean("success"));
        try (var c = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            var change = c.prepareStatement("UPDATE \"COLLABORATIONS\" SET \"STATE\"=? WHERE \"USERNAME1\"='approved'")) {
            try {
                change.setString(1, "rejected");
                assertEquals(1, change.executeUpdate());
                assertEquals(404, read(NAME, "approved", null, "visible").getInt("statusCode"));
            } finally {
                change.setString(1, "approved");
                change.executeUpdate();
            }
        }
    }
}
