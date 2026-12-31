package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.servlet.ServletInputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.CommonConfiguration;
import org.ecocean.IAJsonProperties;
import org.ecocean.Taxonomy;
import org.ecocean.User;
import org.ecocean.export.MobilePackArchive.Exporter;
import org.ecocean.export.MobilePackArchiveTest;
import org.ecocean.export.MobilePackJobs;
import org.ecocean.export.MobilePackPublisher;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

class MobilePackExportTest {
    private IAJsonProperties configuration() {
        IAJsonProperties ia = mock(IAJsonProperties.class, CALLS_REAL_METHODS);
        JSONObject giraffe = MobilePackArchiveTest.profile()
            .put("featureClass", "giraffe_whole").put("species", "giraffe");
        JSONObject zebra = MobilePackArchiveTest.profile()
            .put("featureClass", "zebra").put("species", "zebra");
        zebra.getJSONObject("mobileDetector").remove("configUrl");
        ia.setJson(new JSONObject()
            .put("Giraffa", new JSONObject().put("giraffa", new JSONObject()
                .put("giraffa", new JSONObject().put("_mobile_packs", new JSONObject().put("giraffe_whole", giraffe)))))
            .put("Equus", new JSONObject().put("grevyi", new JSONObject()
                .put("_mobile_packs", new JSONObject().put("zebra", zebra)))));
        return ia;
    }

    @Test void separatesValidMissingAndIncompleteProfilesUsingFullSiteNames() {
        IAJsonProperties ia = configuration();
        JSONObject choices = MobilePackExport.profiles(ia,
            List.of("Giraffa giraffa giraffa", "Equus grevyi", "Salamandra salamandra"));
        JSONArray profiles = choices.getJSONArray("profiles");
        assertEquals(1, profiles.length());
        JSONObject profile = profiles.getJSONObject(0);
        assertEquals("giraffe", profile.getString("species"));
        assertEquals("Giraffa giraffa giraffa — giraffe_whole", profile.getString("label"));
        assertEquals("giraffe", ia.getMobilePackConfiguration(new Taxonomy(profile.getString("taxonomy")),
            profile.getString("featureClass")).species());
        JSONArray unavailable = choices.getJSONArray("unavailableProfiles");
        assertEquals(1, unavailable.length());
        assertEquals("Equus grevyi — zebra", unavailable.getJSONObject(0).getString("label"));
        assertEquals(List.of("mobileDetector.configUrl"), unavailable.getJSONObject(0).getJSONArray("fields").toList());
        assertEquals(List.of("Salamandra salamandra"), choices.getJSONArray("missingTaxonomies").toList());
        assertFalse(choices.toString().contains("https://"));
    }

    @Test void followsLinksAndIsolatesMalformedEntriesWithoutSiteSettings() {
        IAJsonProperties ia = configuration();
        ia.getJson().getJSONObject("Giraffa").put("alias", "@Giraffa.giraffa.giraffa");
        ia.getJson().getJSONObject("Equus").put("quagga", new JSONObject().put("_mobile_packs", true));
        JSONObject choices = MobilePackExport.profiles(ia, List.of());
        assertEquals("Giraffa alias", choices.getJSONArray("profiles").getJSONObject(0).getString("taxonomy"));
        assertEquals("giraffe", ia.getMobilePackConfiguration(new Taxonomy("Giraffa alias"), "giraffe_whole").species());
        assertEquals(2, choices.getJSONArray("unavailableProfiles").length());
        assertEquals(List.of("_mobile_packs"),
            choices.getJSONArray("unavailableProfiles").getJSONObject(1).getJSONArray("fields").toList());
    }

    @Test void onlyAdminsReceiveDiagnosticsOrJobStatus() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter out = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(out));
        User user = mock(User.class);
        try (MockedStatic<ServletUtilities> util = mockStatic(ServletUtilities.class);
            MockedStatic<MobilePackJobs> jobs = mockStatic(MobilePackJobs.class);
            MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class,
                (m, c) -> when(m.getUser(request)).thenReturn(user))) {
            util.when(() -> ServletUtilities.getContext(request)).thenReturn("context0");
            MobilePackExport api = new MobilePackExport();
            api.doGet(request, response);
            verify(response).setCharacterEncoding("UTF-8");
            assertEquals("{\"enabled\":false}", out.toString());
            when(request.getParameter("jobId")).thenReturn("0".repeat(36));
            api.doGet(request, response);
            verify(response).sendError(403);
            jobs.verifyNoInteractions();

            out.getBuffer().setLength(0);
            when(request.getParameter("jobId")).thenReturn(null);
            when(user.isAdmin(any(Shepherd.class))).thenReturn(true);
            jobs.when(() -> MobilePackJobs.publisherIssues("context0")).thenReturn(List.of("mobilePackPublisherToken"));
            api.doGet(request, response);
            assertEquals(List.of("mobilePackPublisherToken"), new JSONObject(out.toString()).getJSONArray("setupIssues").toList());

            out.getBuffer().setLength(0);
            String id = "0".repeat(36);
            when(request.getParameter("jobId")).thenReturn(id);
            JSONObject job = new JSONObject().put("status", "failed").put("packId", "pk-one")
                .put("owner", "owner").put("failedArtifact", "detectorModel").put("searchQueryId", "private")
                .put("referencesChanged", true).put("missingReferences", new JSONArray().put(new JSONObject().put("individualId", "animal-1")))
                .put("mobileMembers", new JSONObject().put("wb-key", "private-record"))
                .put("mobileNames", new JSONObject().put("wb-key", "private-release-name"))
                .put("ownerId", "user-1").put("exporterEmailHash", "private-hash");
            jobs.when(() -> MobilePackJobs.read("context0", id)).thenReturn(job);
            when(user.getUsername()).thenReturn("another-admin");
            api.doGet(request, response);
            verify(response, times(2)).sendError(403);
            assertEquals("", out.toString());
            when(user.getUsername()).thenReturn("owner");
            when(user.getId()).thenReturn("replacement-user");
            api.doGet(request, response);
            verify(response, times(3)).sendError(403);
            when(user.getId()).thenReturn("user-1");
            when(user.getEmailAddress()).thenReturn("private@example.org");
            api.doGet(request, response);
            assertEquals("detectorModel", new JSONObject(out.toString()).getString("failedArtifact"));
            assertTrue(new JSONObject(out.toString()).getBoolean("referencesChanged"));
            assertEquals("animal-1", new JSONObject(out.toString()).getJSONArray("missingReferences")
                .getJSONObject(0).getString("individualId"));
            assertFalse(out.toString().contains("private"));
        }
    }

    @Test void lookupRequiresAnAdminAndUsesOnlyTheConfiguredInstance() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getHeader("X-Requested-With")).thenReturn("XMLHttpRequest");
        ServletInputStream in = mock(ServletInputStream.class);
        when(request.getInputStream()).thenReturn(in);
        JSONObject body = new JSONObject().put("action", "lookup").put("prefix", " abcd-2 ")
            .put("instanceUrl", "https://other.example");
        when(in.readNBytes(4097)).thenReturn(body.toString().getBytes(StandardCharsets.UTF_8));
        StringWriter out = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(out));
        User user = mock(User.class);
        try (MockedStatic<ServletUtilities> util = mockStatic(ServletUtilities.class);
            MockedStatic<MobilePackJobs> jobs = mockStatic(MobilePackJobs.class);
            MockedStatic<CommonConfiguration> props = mockStatic(CommonConfiguration.class);
            MockedConstruction<MobilePackPublisher> publishers = mockConstruction(MobilePackPublisher.class,
                (m, c) -> when(m.lookup("https://site.example", "abcd-2")).thenReturn(new JSONArray()));
            MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class,
                (m, c) -> when(m.getUser(request)).thenReturn(user))) {
            util.when(() -> ServletUtilities.getContext(request)).thenReturn("context0");
            MobilePackExport api = new MobilePackExport();
            api.doPost(request, response);
            verify(response).sendError(403);
            assertTrue(publishers.constructed().isEmpty());
            jobs.verifyNoInteractions();

            when(user.isAdmin(any(Shepherd.class))).thenReturn(true);
            props.when(() -> CommonConfiguration.getProperty("mobilePackInstanceUrl", "context0"))
                .thenReturn("https://site.example");
            jobs.when(() -> MobilePackJobs.enabled("context0")).thenReturn(true);
            api.doPost(request, response);
            verify(publishers.constructed().get(0)).lookup("https://site.example", "abcd-2");
            verify(response, times(2)).setHeader("Cache-Control", "no-store");
            assertEquals(0, new JSONObject(out.toString()).getJSONArray("packs").length());
            jobs.verify(() -> MobilePackJobs.submit(anyString(), any()), never());
        }
    }

    @Test void clearsAStaleChoiceButStillAcceptsAValidOne() throws Exception {
        IAJsonProperties ia = configuration();
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter out = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(out));
        when(request.getHeader("X-Requested-With")).thenReturn("XMLHttpRequest");
        ServletInputStream in = mock(ServletInputStream.class);
        when(request.getInputStream()).thenReturn(in);
        JSONObject body = new JSONObject().put("confirmPublic", true).put("searchQueryId", "saved")
            .put("taxonomy", "Equus grevyi").put("featureClass", "zebra").put("displayName", "Zebras");
        when(in.readNBytes(4097)).thenReturn(body.toString().getBytes(StandardCharsets.UTF_8));
        User user = mock(User.class);
        when(user.isAdmin(any(Shepherd.class))).thenReturn(true);
        when(user.getUsername()).thenReturn("admin-login");
        when(user.getId()).thenReturn("user-1");
        String email = "Researcher+packs@example.org";
        when(user.getEmailAddress()).thenReturn(" " + email + " ");
        try (MockedStatic<ServletUtilities> util = mockStatic(ServletUtilities.class);
            MockedStatic<MobilePackJobs> jobs = mockStatic(MobilePackJobs.class);
            MockedStatic<CommonConfiguration> props = mockStatic(CommonConfiguration.class);
            MockedStatic<IAJsonProperties> config = mockStatic(IAJsonProperties.class);
            MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class,
                (m, c) -> when(m.getUser(request)).thenReturn(user))) {
            util.when(() -> ServletUtilities.getContext(request)).thenReturn("context0");
            config.when(IAJsonProperties::iaConfig).thenReturn(null);
            new MobilePackExport().doPost(request, response);
            verify(response).setStatus(503);
            assertEquals(List.of("IA.json"), new JSONObject(out.toString()).getJSONArray("setupIssues").toList());
            out.getBuffer().setLength(0);
            config.when(IAJsonProperties::iaConfig).thenReturn(ia);
            props.when(() -> CommonConfiguration.getProperty("mobilePackInstanceUrl", "context0"))
                .thenReturn("https://wildbook.example");
            props.when(() -> CommonConfiguration.getIndexedPropertyValues("genusSpecies", "context0"))
                .thenReturn(List.of("Giraffa giraffa giraffa", "Equus grevyi"));
            new MobilePackExport().doPost(request, response);
            verify(response).setStatus(422);
            jobs.verify(() -> MobilePackJobs.submit(anyString(), any()), never());
            assertTrue(out.toString().contains("mobileDetector.configUrl"));
            assertFalse(new JSONObject(out.toString()).has("jobId"));
            assertFalse(out.toString().contains(email));

            out.getBuffer().setLength(0);
            new MobilePackExport().doGet(request, response);
            assertEquals(email, new JSONObject(out.toString()).getString("exporterEmail"));
            assertEquals(6, new JSONObject(out.toString()).getInt("maxReferencePhotos"));
            assertFalse(out.toString().contains("admin-login"));

            body.put("taxonomy", "Giraffa giraffa giraffa").put("featureClass", "giraffe_whole");
            // Old clients and callers substituting someone else's address cannot publish.
            for (String address : new String[] { null, "other@example.org" }) {
                out.getBuffer().setLength(0);
                body.put("confirmedExporterEmail", address);
                when(in.readNBytes(4097)).thenReturn(body.toString().getBytes(StandardCharsets.UTF_8));
                new MobilePackExport().doPost(request, response);
                assertEquals("confirmExporterEmail", new JSONObject(out.toString()).getString("error"));
                assertFalse(out.toString().contains(email));
            }
            verify(response, times(2)).setStatus(409);
            jobs.verify(() -> MobilePackJobs.submit(anyString(), any()), never());
            out.getBuffer().setLength(0);
            body.put("searchQueryId", " ");
            when(in.readNBytes(4097)).thenReturn(body.toString().getBytes(StandardCharsets.UTF_8));
            new MobilePackExport().doPost(request, response);
            verify(response).sendError(400);
            jobs.verify(() -> MobilePackJobs.submit(anyString(), any()), never());
            body.put("searchQueryId", "saved").put("confirmedExporterEmail", email);
            // An old client must not silently publish a larger gallery.
            for (Object limit : new Object[] { null, 2, "6", 6.1 }) {
                body.put("confirmedReferenceLimit", limit);
                when(in.readNBytes(4097)).thenReturn(body.toString().getBytes(StandardCharsets.UTF_8));
                new MobilePackExport().doPost(request, response);
                assertEquals("confirmReferenceLimit", new JSONObject(out.toString()).getString("error"));
                out.getBuffer().setLength(0);
            }
            verify(response, times(6)).setStatus(409);
            jobs.verify(() -> MobilePackJobs.submit(anyString(), any()), never());
            body.put("confirmedReferenceLimit", 6).put("exportedBy", "ignored@example.org")
                .put("publishedAt", "2000-01-01T00:00:00Z");
            when(in.readNBytes(4097)).thenReturn(body.toString().getBytes(StandardCharsets.UTF_8));
            jobs.when(() -> MobilePackJobs.submit(eq("context0"), any())).thenReturn("job-id");
            new MobilePackExport().doPost(request, response);
            verify(response).setStatus(202);
            assertEquals("job-id", new JSONObject(out.toString()).getString("jobId"));
            String hash = Exporter.forAccount("admin-login", email).emailHash();
            jobs.verify(() -> MobilePackJobs.submit(eq("context0"), argThat(job ->
                hash.equals(job.optString("exporterEmailHash")) && "user-1".equals(job.optString("ownerId")) &&
                job.getInt("confirmedReferenceLimit") == 6 && !job.toString().contains("@") && !job.has("publishedAt"))));

            // A bare or mistyped ID must not fall through to a fresh registration.
            body.put("packId", "pk-one");
            when(in.readNBytes(4097)).thenReturn(body.toString().getBytes(StandardCharsets.UTF_8));
            new MobilePackExport().doPost(request, response);
            verify(response, times(2)).sendError(400);
            // An updated ZIP belongs to the admin publishing that release.
            when(user.getUsername()).thenReturn("second-admin");
            when(user.getId()).thenReturn("user-2");
            when(user.getEmailAddress()).thenReturn("second@example.org");
            body.put("confirmedExporterEmail", "second@example.org");
            body.put("expectedCode", "ABCD2345").put("expectedRevision", 2);
            when(in.readNBytes(4097)).thenReturn(body.toString().getBytes(StandardCharsets.UTF_8));
            new MobilePackExport().doPost(request, response);
            verify(response, times(2)).setStatus(202);
            jobs.verify(() -> MobilePackJobs.submit(eq("context0"), argThat(job ->
                "pk-one".equals(job.optString("packId")) && "ABCD2345".equals(job.optString("expectedCode")) &&
                job.getInt("confirmedReferenceLimit") == 6 && job.optLong("expectedRevision") == 2 && "user-2".equals(job.optString("ownerId")) &&
                Exporter.forAccount("second-admin", "second@example.org").emailHash().equals(job.optString("exporterEmailHash")))));

            out.getBuffer().setLength(0);
            jobs.when(() -> MobilePackJobs.submit(eq("context0"), any()))
                .thenThrow(new java.nio.file.AccessDeniedException("/private/server/path"));
            new MobilePackExport().doPost(request, response);
            verify(response, times(2)).setStatus(503);
            assertEquals("queueUnavailable", new JSONObject(out.toString()).getString("error"));
            assertFalse(out.toString().contains("private"));
            assertFalse(out.toString().contains("example.org"));
        }
    }
}
