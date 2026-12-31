package org.ecocean.export;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.jdo.PersistenceManager;
import javax.jdo.Query;
import org.ecocean.CommonConfiguration;
import org.ecocean.MarkedIndividual;
import org.ecocean.User;
import org.ecocean.media.MediaAsset;
import org.ecocean.queue.Queue;
import org.ecocean.queue.QueueMessageHandler;
import org.ecocean.queue.QueueUtil;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

class MobilePackJobsTest {
    @TempDir Path directory;

    @Test void rechecksConsentAndSelectedAssetsBeforeUploadAndRecordsConfirmationPrivately() throws Exception {
        User admin = mock(User.class);
        when(admin.getId()).thenReturn("account-1");
        when(admin.getUsername()).thenReturn("admin-login");
        when(admin.isAdmin(any(Shepherd.class))).thenReturn(true);
        when(admin.getEmailAddress()).thenReturn("first@example.org");
        JSONObject job = new JSONObject().put("jobId", java.util.UUID.randomUUID().toString())
            .put("owner", admin.getUsername()).put("ownerId", admin.getId())
            .put("confirmedReferenceLimit", 6)
            .put("exporterEmailHash", MobilePackArchive.Exporter.forAccount(admin.getUsername(), admin.getEmailAddress()).emailHash());
        MobilePackJobs.confirmedExporter(job, admin);
        Path archive = directory.resolve("pack.zip");
        String hash = "a".repeat(64);
        JSONObject descriptor = new JSONObject().put("archive", new JSONObject().put("sha256", hash));
        Set<Integer> selected = Set.of(7);
        PersistenceManager pm = mock(PersistenceManager.class);
        Query query = mock(Query.class);
        when(pm.newQuery(eq("javax.jdo.query.SQL"), anyString())).thenReturn(query);
        try (MockedConstruction<Shepherd> db = mockConstruction(Shepherd.class, (s, c) -> {
                when(s.getUser("admin-login")).thenReturn(admin);
                when(s.getPM()).thenReturn(pm);
                org.ecocean.Encounter pending = new org.ecocean.Encounter(false);
                pending.recordMobileOrigin("operator");
                when(s.getEncounter("pending")).thenReturn(pending);
            });
            MockedStatic<CommonConfiguration> settings = mockStatic(CommonConfiguration.class);
            MockedConstruction<MobilePackPublisher> registry = mockConstruction(MobilePackPublisher.class,
                (p, c) -> when(p.publish(descriptor, archive)).thenReturn(new JSONObject().put("code", "ABCD2345")))) {
            settings.when(() -> CommonConfiguration.getProperty("mobilePackWorkDir", "test")).thenReturn(directory.toString());
            when(admin.getEmailAddress()).thenReturn("changed@example.org");
            assertThrows(IllegalArgumentException.class, () ->
                MobilePackJobs.publishRelease("test", job, descriptor, archive, List.of(), selected));
            assertTrue(registry.constructed().isEmpty());
            assertFalse(job.has("publicationConfirmedAt"));

            when(admin.getEmailAddress()).thenReturn("first@example.org");
            job.remove("confirmedReferenceLimit");
            assertThrows(IllegalArgumentException.class, () ->
                MobilePackJobs.publishRelease("test", job, descriptor, archive, List.of(), selected));
            assertTrue(registry.constructed().isEmpty());
            job.put("confirmedReferenceLimit", 6);
            // The selected file has since disappeared or acquired an exclusion alongside its star.
            for (List<Object[]> rows : List.of(List.<Object[]>of(), List.of(
                new Object[] {7, "ProfilePhoto", "star"}, new Object[] {7, " nOpRoFiLePhOtO ", "hidden"}))) {
                when(query.executeWithArray(7)).thenReturn(rows);
                JSONObject refused = new JSONObject(job.toString());
                assertThrows(IllegalArgumentException.class, () ->
                    MobilePackJobs.publishRelease("test", refused, descriptor, archive, List.of(), selected));
                assertTrue(registry.constructed().isEmpty());
                assertTrue(refused.getBoolean("referencesChanged"));
                assertFalse(refused.has("archiveSha256"));
            }
            assertThrows(IllegalArgumentException.class, () ->
                MobilePackJobs.publishRelease("test", job, descriptor, archive, List.of("pending"), selected));
            assertTrue(registry.constructed().isEmpty());
            when(query.executeWithArray(7)).thenReturn(List.<Object[]>of(new Object[] {7, null, null}));
            MobilePackJobs.publishRelease("test", job, descriptor, archive, List.of(), selected);
            verify(query, times(3)).closeAll();
            assertEquals(hash, job.getString("archiveSha256"));
            assertEquals("ABCD2345", job.getJSONObject("publication").getString("code"));
            assertNotNull(java.time.Instant.parse(job.getString("publicationConfirmedAt")));
            assertFalse(job.toString().contains("@"));
        }
    }

    @Test void publicationRequiresTheSameAccountAndExplicitlyConfirmedEmail() {
        User admin = mock(User.class);
        String email = "original@example.org";
        when(admin.getUsername()).thenReturn("admin-login");
        when(admin.getId()).thenReturn("account-1");
        when(admin.getEmailAddress()).thenReturn(email);
        JSONObject job = new JSONObject().put("owner", admin.getUsername()).put("ownerId", admin.getId());
        assertThrows(IllegalArgumentException.class, () -> MobilePackJobs.confirmedExporter(job, admin));
        job.put("exporterEmailHash", MobilePackArchive.Exporter.forAccount(admin.getUsername(), email).emailHash());
        assertThrows(IllegalArgumentException.class, () -> MobilePackJobs.confirmedExporter(job, admin));
        job.put("confirmedReferenceLimit", 2);
        assertThrows(IllegalArgumentException.class, () -> MobilePackJobs.confirmedExporter(job, admin));
        job.put("confirmedReferenceLimit", 6);
        assertEquals(email, MobilePackJobs.confirmedExporter(job, admin).email);
        when(admin.getEmailAddress()).thenReturn("changed@example.org");
        Exception ex = assertThrows(IllegalArgumentException.class, () -> MobilePackJobs.confirmedExporter(job, admin));
        assertFalse(ex.getMessage().contains("@"));
        when(admin.getEmailAddress()).thenReturn(email);
        when(admin.getId()).thenReturn("reassigned");
        assertThrows(IllegalArgumentException.class, () -> MobilePackJobs.confirmedExporter(job, admin));
    }

    @Test void repeatedAnnotationsShareTheMarkedIndividualsRecordedSex() throws Exception {
        MarkedIndividual identity = mock(MarkedIndividual.class);
        when(identity.getId()).thenReturn("animal");
        when(identity.getDisplayName()).thenReturn("Example");
        when(identity.getSex()).thenReturn("Female");
        Map<String, MobilePackArchive.Individual> groups = new LinkedHashMap<>();
        String instance = "https://wildbook.example.org";

        MobilePackArchive.Individual individual = MobilePackJobs.groupIndividual(groups, instance, identity);
        assertSame(individual, MobilePackJobs.groupIndividual(groups, instance, identity));
        assertEquals(MobilePackJobs.scopedIdentity(instance, "animal"), individual.id);
        assertEquals("female", individual.sex);
        verify(identity).getSex();

        MarkedIndividual namesake = mock(MarkedIndividual.class);
        when(namesake.getId()).thenReturn("another-animal");
        when(namesake.getDisplayName()).thenReturn("Example");
        when(namesake.getSex()).thenReturn("male");
        MobilePackArchive.Individual other = MobilePackJobs.groupIndividual(groups, instance, namesake);
        assertNotEquals(individual.id, other.id);
        assertEquals("male", other.sex);
        assertEquals(2, groups.size());
    }

    @Test void unsuccessfulQueueHandoffCannotBeReplayedOnStartup() throws Exception {
        String context = "test-handoff-" + java.util.UUID.randomUUID();
        Queue queue = mock(Queue.class);
        try (MockedStatic<CommonConfiguration> config = mockStatic(CommonConfiguration.class);
             MockedStatic<QueueUtil> queues = mockStatic(QueueUtil.class)) {
            config.when(() -> CommonConfiguration.getProperty("mobilePackServiceUrl", context)).thenReturn("https://packs.example");
            config.when(() -> CommonConfiguration.getProperty("mobilePackInstanceUrl", context)).thenReturn("https://wildbook.example");
            config.when(() -> CommonConfiguration.getApiAccessProperty("mobilePackPublisherToken", context)).thenReturn("test");
            config.when(() -> CommonConfiguration.getProperty("mobilePackWorkDir", context)).thenReturn(directory.toString());
            queues.when(() -> QueueUtil.getBest(context, "mobile-packs-" + context)).thenReturn(queue);
            doAnswer(invocation -> {
                String id = invocation.getArgument(0);
                assertFalse(Files.exists(directory.resolve(id + ".json")));
                try (var files = Files.list(directory)) {
                    assertEquals(1, files.filter(path -> path.toString().endsWith(".tmp")).count());
                }
                throw new IOException("queue unavailable");
            }).when(queue).publish(anyString());
            JSONObject request = new JSONObject();
            assertThrows(IOException.class, () -> MobilePackJobs.submit(context, request));
            try (var files = Files.list(directory)) { assertEquals(0, files.count()); }

            // Even if a message got through, a consumer cannot run it without a committed job.
            var consumer = org.mockito.ArgumentCaptor.forClass(QueueMessageHandler.class);
            verify(queue).consume(consumer.capture());
            assertTrue(consumer.getValue().handler(request.getString("jobId")));

            // The queue accepted a message, but promoting the record fails.
            doAnswer(invocation -> {
                try (var files = Files.list(directory)) { Files.delete(files.findFirst().orElseThrow()); }
                return null;
            }).when(queue).publish(anyString());
            assertThrows(IOException.class, () -> MobilePackJobs.submit(context, request));
            assertTrue(consumer.getValue().handler(request.getString("jobId")));
            try (var files = Files.list(directory)) { assertEquals(0, files.count()); }

            doNothing().when(queue).publish(anyString());
            String id = MobilePackJobs.submit(context, new JSONObject());
            assertEquals("queued", MobilePackJobs.read(context, id).getString("status"));
            verify(queue).publish(id);

            // Unavailable job storage stops before dispatch.
            config.when(() -> CommonConfiguration.getProperty("mobilePackWorkDir", context))
                .thenReturn(directory.resolve(id + ".json").toString());
            assertThrows(IOException.class, () -> MobilePackJobs.submit(context, new JSONObject()));
            verify(queue, times(3)).publish(anyString());
        }
    }

    @Test void siteChecksNameOnlyBadSettingsAndDoNotCreateDirectories() {
        String ctx = "test";
        Path work = directory.resolve("missing");
        try (MockedStatic<CommonConfiguration> config = mockStatic(CommonConfiguration.class)) {
            config.when(() -> CommonConfiguration.getProperty("mobilePackServiceUrl", ctx)).thenReturn("https://packs.example");
            config.when(() -> CommonConfiguration.getProperty("mobilePackInstanceUrl", ctx)).thenReturn("https://private/path?key=private");
            config.when(() -> CommonConfiguration.getProperty("mobilePackWorkDir", ctx)).thenReturn("private");
            config.when(() -> CommonConfiguration.getApiAccessProperty("mobilePackPublisherToken", ctx)).thenReturn("private\n");
            assertFalse(MobilePackJobs.enabled(ctx));
            assertEquals(List.of("mobilePackInstanceUrl", "mobilePackWorkDir", "mobilePackPublisherToken"),
                MobilePackJobs.publisherIssues(ctx));
            config.when(() -> CommonConfiguration.getProperty("mobilePackInstanceUrl", ctx)).thenReturn("https://wildbook.example");
            config.when(() -> CommonConfiguration.getProperty("mobilePackWorkDir", ctx)).thenReturn(work.toString());
            config.when(() -> CommonConfiguration.getApiAccessProperty("mobilePackPublisherToken", ctx)).thenReturn("private");
            assertTrue(MobilePackJobs.enabled(ctx));
            assertFalse(Files.exists(work));
        }
    }

    @Test void distinguishesCacheFailuresFromMalformedDetectorJson() throws Exception {
        JSONObject detector = MobilePackArchiveTest.profile().getJSONObject("mobileDetector");
        Path notADirectory = Files.writeString(directory.resolve("private"), "invalid json");
        MobilePackArtifacts.ArtifactFailure model = assertThrows(MobilePackArtifacts.ArtifactFailure.class,
            () -> MobilePackArtifacts.detectorModel(notADirectory, detector));
        assertEquals("artifactCache", model.artifact);
        assertFalse(model.getMessage().contains("private"));
        assertFalse(model.reason.contains("private"));
        MobilePackArtifacts.ArtifactFailure config = assertThrows(MobilePackArtifacts.ArtifactFailure.class,
            () -> MobilePackArtifacts.detectorConfig(notADirectory, detector));
        assertEquals("artifactCache", config.artifact);
        assertFalse(config.getMessage().contains("https://"));

        String hash = MobilePackArtifacts.sha256(notADirectory);
        Files.move(notADirectory, directory.resolve(hash));
        detector.put("configSha256", hash);
        assertEquals("detectorJson", assertThrows(MobilePackArtifacts.ArtifactFailure.class,
            () -> MobilePackArtifacts.detectorConfig(directory, detector)).artifact);
    }

    @Test void reportsDownloadAndVerificationFailuresWithoutLeakingUrls() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/wrong-model", exchange -> {
            exchange.sendResponseHeaders(200, 1);
            exchange.getResponseBody().write(1);
            exchange.close();
        });
        server.start();
        // Map only the test URLs to this loopback server. Production always requires HTTPS.
        try (MockedStatic<MobilePackConfiguration> settings = mockStatic(MobilePackConfiguration.class, CALLS_REAL_METHODS)) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            JSONObject detector = MobilePackArchiveTest.profile().getJSONObject("mobileDetector");
            String configUrl = detector.getString("configUrl");
            String downloadUrl = detector.getString("downloadUrl");
            settings.when(() -> MobilePackConfiguration.https(configUrl)).thenReturn(URI.create(base + "/missing"));
            settings.when(() -> MobilePackConfiguration.https(downloadUrl)).thenReturn(URI.create(base + "/wrong-model"));
            MobilePackArtifacts.ArtifactFailure embedding = assertThrows(MobilePackArtifacts.ArtifactFailure.class,
                () -> MobilePackArtifacts.preflight(configUrl, 100));
            assertEquals("embeddingModel", embedding.artifact);
            assertEquals("HTTP 404", embedding.reason);
            MobilePackArtifacts.ArtifactFailure config = assertThrows(MobilePackArtifacts.ArtifactFailure.class,
                () -> MobilePackArtifacts.detectorConfig(directory, detector));
            assertEquals("detectorConfig", config.artifact);
            assertEquals("HTTP 404", config.reason);
            assertFalse(config.getMessage().contains(configUrl));
            MobilePackArtifacts.ArtifactFailure model = assertThrows(MobilePackArtifacts.ArtifactFailure.class,
                () -> MobilePackArtifacts.detectorModel(directory, detector));
            assertEquals("detectorModel", model.artifact);
            assertEquals("Artifact checksum mismatch", model.reason);
            try (java.util.stream.Stream<Path> files = Files.list(directory)) {
                assertEquals(0, files.count());
            }
            detector.put("sha256", org.apache.commons.codec.digest.DigestUtils.sha256Hex(new byte[] {1}));
            assertEquals("Unexpected detector size", assertThrows(MobilePackArtifacts.ArtifactFailure.class,
                () -> MobilePackArtifacts.detectorModel(directory, detector)).reason);
        } finally { server.stop(0); }
    }

    @Test void cachesRemoteAssetsWhoseLocalPathDoesNotExistYet() throws Exception {
        // URLAssetStore.localPath() names a /tmp file whether or not it has been fetched.
        Path missing = directory.resolve("not-yet-fetched.jpg");
        MediaAsset asset = mock(MediaAsset.class);
        when(asset.localPath()).thenReturn(missing);
        when(asset.cacheLocal()).thenAnswer(invocation -> { Files.write(missing, new byte[] {1}); return true; });
        assertEquals(missing, MobilePackJobs.localFile(asset));
        verify(asset).cacheLocal();
    }

    @Test void doesNotRefetchAssetsAlreadyOnDisk() throws Exception {
        Path present = Files.write(directory.resolve("present.jpg"), new byte[] {1});
        MediaAsset asset = mock(MediaAsset.class);
        when(asset.localPath()).thenReturn(present);
        assertEquals(present, MobilePackJobs.localFile(asset));
        verify(asset, never()).cacheLocal();
    }

    @Test void failsTheExportWhenNoLocalFileCanBeMaterialised() throws Exception {
        MediaAsset asset = mock(MediaAsset.class);
        when(asset.localPath()).thenReturn(directory.resolve("never.jpg"));
        when(asset.cacheLocal()).thenReturn(false);
        assertThrows(IllegalArgumentException.class, () -> MobilePackJobs.localFile(asset));
        assertThrows(IllegalArgumentException.class, () -> MobilePackJobs.localFile(null));
    }
}
