package org.ecocean.api.submission;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.IAJsonProperties;
import org.ecocean.LocationID;
import org.ecocean.MarkedIndividual;
import org.ecocean.OpenSearch;
import org.ecocean.export.MobilePackJobs;
import org.json.JSONArray;
import java.util.function.Supplier;
import org.ecocean.Organization;
import org.ecocean.Role;
import org.ecocean.security.Collaboration;
import org.ecocean.User;
import org.ecocean.servlet.importer.ImportTask;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPostgresContext;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers
class MobileDraftDbTest {
    @Container static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");
    static TestPostgresContext db;
    static final MobileSite site = MobileObservationTest.SITE;
    static final String owner = MobileObservationTest.OWNER;
    static final String curator = next();
    static Supplier<Shepherd> factory;
    static MobileDrafts phone;

    @BeforeAll static void setup() throws Exception {
        db = TestPostgresContext.open(postgres);
        factory = () -> new Shepherd("context0", db.properties) {
            @Override public boolean isValidTaxonomyName(String name) { return "Giraffa giraffa giraffa".equals(name); }
        };
        phone = new MobileDrafts(site, factory);
        Shepherd sh = factory.get();
        try {
            sh.beginDBTransaction();
            User user = new User("field", owner);
            user.setUsername("field");
            sh.getPM().makePersistent(user);
            Role grant = new Role("field", Role.API_SUBMISSION);
            grant.setContext("context0");
            sh.getPM().makePersistent(grant);
            User other = new User("curator", curator);
            other.setUsername("curator");
            sh.getPM().makePersistent(other);
            Role admin = new Role("curator", "admin");
            admin.setContext("context0");
            sh.getPM().makePersistent(admin);
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally { sh.rollbackAndClose(); }
    }

    @AfterAll static void cleanup() { if (db != null) db.close(); }
    static String next() { return UUID.randomUUID().toString(); }

    @Test void profileEditUsesExistingMembershipInsteadOfReadAccess() {
        String actor = next(), peer = next();
        String shared, visible, empty, publicOnly;
        Shepherd sh = factory.get();
        try {
            sh.beginDBTransaction();
            User manager = new User("manager",actor), teammate = new User("peer",peer);
            manager.setUsername("manager");
            teammate.setUsername("peer");
            sh.getPM().makePersistent(manager);
            sh.getPM().makePersistent(teammate);
            Organization group = new Organization("Pilot");
            sh.getPM().makePersistent(group);
            manager.addOrganization(group);
            teammate.addOrganization(group);
            for (String role : new String[]{Organization.ROLE_MANAGER,"area-1",Role.API_SUBMISSION}) {
                Role grant = new Role("manager",role);
                grant.setContext("context0");
                sh.getPM().makePersistent(grant);
            }
            // Classic orgAdmin edit access takes precedence over explicit view collaboration
            // for fellow organization members only.
            for (String ownerName : new String[]{"peer","curator"}) {
                Collaboration read = new Collaboration("manager",ownerName);
                read.setState(Collaboration.STATE_APPROVED);
                sh.getPM().makePersistent(read);
            }
            shared = profile(sh,"peer");
            visible = profile(sh,"curator");
            publicOnly = profile(sh,"public");
            empty = profile(sh,null);
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally { sh.rollbackAndClose(); }

        sh = factory.get();
        try {
            sh.beginDBTransaction();
            var ids = new TreeSet<>(Set.of(shared,visible,publicOnly,empty));
            JSONObject input = new JSONObject().put("ownerId",actor).put("username","manager");
            assertEquals(Set.of(shared),MobileLinks.editableProfiles(sh,input,ids,true));
            input.put("ownerId",curator).put("username","curator");
            assertEquals(ids,MobileLinks.editableProfiles(sh,input,ids,false));
            // Admin profile access alone never authorizes an import.
            Shepherd transaction = sh;
            assertEquals("MOBILE_ROLE_REQUIRED", assertThrows(SubmissionException.class,
                () -> MobileLinks.editableProfiles(transaction,input,ids,true)).code);
        } finally { sh.rollbackAndClose(); }
    }

    private static String profile(Shepherd sh, String ownerName) {
        MarkedIndividual animal = new MarkedIndividual();
        animal.setSkipAutoIndexing(true);
        if (ownerName != null) {
            Encounter reference = new Encounter(false);
            reference.setSkipAutoIndexing(true);
            reference.setSubmitterID(ownerName);
            reference.setLocationID("area-1");
            animal.addEncounter(reference);
            reference.setIndividual(animal);
        }
        sh.getPM().makePersistent(animal);
        return animal.getId();
    }

    @Test void ownerOnlyReplayAndOneSuccessorAfterCancellation() {
        try (var m = mockStatic(MobileObservation.class, CALLS_REAL_METHODS)) {
            m.when(() -> MobileObservation.release(site, MobileObservationTest.PACK, MobileObservationTest.RELEASE,
                MobileObservationTest.SHA)).thenReturn(MobileObservationTest.release());
            String key = next(), stranger = next();
            JSONObject input = MobileObservationTest.input();
            String batch = input.getString("observationId");
            JSONObject first = phone.create("context0", owner, key, input);
            String id = first.getString("id");
            assertEquals(2, first.getInt("rowCount"));
            assertEquals(id, phone.lookup(owner, batch, null, key).getString("id"));
            assertEquals(id, phone.create("context0", owner, key, input).getString("id"));
            assertEquals(404, assertThrows(SubmissionException.class, () -> phone.lookup(stranger, batch, null, key)).status);
            assertEquals(404, assertThrows(SubmissionException.class, () -> phone.get("context0", stranger, id, true, false)).status);
            assertEquals(404, assertThrows(SubmissionException.class,
                () -> new SubmissionStore(factory).get("context0", owner, id, true, false)).status);
            assertEquals(409, assertThrows(SubmissionException.class, () -> phone.create("context0", stranger, key, input)).status);
            input.put("notes", "Changed");
            assertEquals(409, assertThrows(SubmissionException.class, () -> phone.create("context0", owner, key, input)).status);
            input.put("previousId", id);
            assertEquals(409, assertThrows(SubmissionException.class, () -> phone.create("context0", owner, next(), input)).status);
            phone.cancel("context0", owner, id, false, first.getLong("revision"));
            String raw = " " + input.put("notes", "caf\u00e9 and \u65e5").toString() + "\n";
            String newKey = next();
            JSONObject successor = phone.createMobile(owner, newKey, raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String second = successor.getString("id");
            JSONObject replay = phone.createMobile(owner, newKey, raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(second, replay.getString("id"));
            assertEquals(successor.getString("mobileDigest"), replay.getString("mobileDigest"));
            assertEquals(SubmissionJson.hash(raw), replay.getString("requestSha256"));
            assertEquals(SubmissionJson.hash(raw), successor.getString("requestSha256"));
            assertEquals(SubmissionJson.hash(raw), phone.lookup(owner, batch, id, newKey).getString("requestSha256"));
            assertEquals(409, assertThrows(SubmissionException.class, () -> phone.createMobile(owner,
                newKey, raw.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8))).status);
            assertNotEquals(id, second);
            assertEquals(409, assertThrows(SubmissionException.class, () -> phone.create("context0", owner, next(), input)).status);
            assertEquals("cancelled", phone.lookup(owner, batch, null, key).getString("state"));
            unknownCreateOutcome();
        }
    }

    private void unknownCreateOutcome() {
        String attempt = next();
        JSONObject body = MobileObservationTest.input().put("observationId",next());
        String id = body.getString("observationId");
        JSONObject request = new JSONObject().put("observationId",id)
            .put("requestSha256",SubmissionJson.hash(SubmissionJson.canonical(body)));
        JSONObject stop = phone.withdraw(owner, attempt, request);
        assertEquals("cancelled",stop.getString("state"));
        assertEquals(0,stop.getInt("rowCount"));
        assertTrue(stop.getBoolean("withdrawn"));
        assertWireReservation(stop, id, attempt, request);
        assertEquals(409, assertThrows(SubmissionException.class,
            () -> phone.withdraw(curator,attempt,request)).status);
        assertEquals(409, assertThrows(SubmissionException.class,
            () -> phone.withdraw(owner,attempt,new JSONObject(request.toString())
                .put("requestSha256", "0".repeat(64)))).status);
        assertEquals(stop.getString("id"),phone.lookup(owner,id,null,attempt).getString("id"));
        assertEquals(stop.getString("id"),phone.withdraw(owner,attempt,request).getString("id"));
        assertEquals(409,assertThrows(SubmissionException.class,() -> phone.create("context0",owner,attempt,body)).status);
        assertEquals(409,assertThrows(SubmissionException.class,() -> phone.withdraw(owner,next(),request)).status);
        String successor = next();
        String parent = stop.getString("id");
        JSONObject draft = phone.create("context0",owner,successor,body.put("previousId",parent));
        request.put("previousId",parent).put("requestSha256",draft.getString("requestSha256"));
        JSONObject won = phone.withdraw(owner,successor,request);
        assertEquals(draft.getString("id"),won.getString("id"));
        assertEquals("draft",won.getString("state"));
        assertFalse(won.optBoolean("withdrawn"));
        assertEquals(2, won.getInt("rowCount"));
        assertWireReservation(won, id, successor, request);
        assertEquals(won.getString("mobileDigest"), phone.lookup(owner,id,parent,successor).getString("mobileDigest"));
    }

    private void assertWireReservation(JSONObject reply, String id, String attempt, JSONObject request) {
        assertEquals("1", reply.getString("contractVersion"));
        assertEquals(owner, reply.getString("draftOwnerId"));
        assertEquals(attempt, reply.getString("attempt"));
        assertEquals(request.getString("requestSha256"), reply.getString("requestSha256"));
        assertEquals(id, reply.getJSONObject("source").getString("batchId"));
        assertEquals("wildbook-mobile", reply.getJSONObject("source").getString("name"));
        assertEquals("import-only", reply.getJSONObject("processing").getString("mode"));
        assertTrue(reply.getString("mobileDigest").matches("[0-9a-f]{64}"));
        assertTrue(reply.getInt("revision") > 0);
    }

    @Test void fullPhotoTwoEncountersWithOneLinkAndLostAcknowledgement(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        String target = setupImport(root);
        JSONObject job = MobileObservationTest.release();
        String handle = MobilePackJobs.scopedIdentity(site.instance, target);
        JSONObject in = MobileObservationTest.input().put("time","13:09").put("utcOffsetMinutes",-420)
            .put("coordinates",new JSONObject().put("latitude",-2.5).put("longitude",36.321).put("source","photo"))
            .put("notes","East <water> & herd");
        in.getJSONArray("animals").getJSONObject(0).put("decision","confirmed").put("individual",handle)
            .put("similarity",0.87).put("sex","female").put("boxSource","detector").put("confidence",0.92);
        var image = new java.awt.image.BufferedImage(50,30,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "jpg", bytes);
        byte[] jpg = bytes.toByteArray();
        in.put("photoSha256", org.apache.commons.codec.digest.DigestUtils.sha256Hex(jpg));
        SubmissionFiles storage = new SubmissionFiles(Files.createDirectories(root.resolve("staging")));
        String version = in.getString("packVersion");
        Path file = root.resolve(version + ".json");
        try (var locations = mockStatic(LocationID.class);
             var settings = mockStatic(CommonConfiguration.class, CALLS_REAL_METHODS)) {
            locations.when(LocationID::getLocationIDStructure).thenReturn(new JSONObject("{\"locationID\":[{\"id\":\"area-1\"}]}"));
            locations.when(() -> LocationID.isValidLocationID("area-1")).thenReturn(true);
            settings.when(() -> CommonConfiguration.getProperty("mobilePackInstanceUrl","context0")).thenReturn(site.instance);
            settings.when(() -> CommonConfiguration.getProperty("mobilePackWorkDir","context0")).thenReturn(root.toString());
            settings.when(() -> CommonConfiguration.getProperty("encounterState0","context0")).thenReturn("approved");
            settings.when(() -> CommonConfiguration.getApiAccessProperty("mobileSubmissions.installationId","context0")).thenReturn(site.installation);
            settings.when(() -> CommonConfiguration.getApiAccessProperty("mobileSubmissions.releases","context0")).thenReturn(version);
            for (String key : new String[]{"mobileSubmissions.enabled","submissions.enabled","submissions.workerEnabled","submissions.commitEnabled"})
                settings.when(() -> CommonConfiguration.getApiAccessProperty(key,"context0")).thenReturn("true");

            Files.writeString(file, job.toString());
            String attempt = next();
            SubmissionException refused = assertThrows(SubmissionException.class,
                () -> phone.create("context0",owner,attempt,in));
            assertEquals("MOBILE_ID_UNAVAILABLE", refused.code);
            assertEquals(422, refused.status);
            JSONObject unsupported = new JSONObject(in.toString()).put("packVersion", next());
            assertRefused("RELEASE_UNAVAILABLE", attempt, unsupported);
            job.put("mobileMembers",new JSONObject().put(handle,target));
            Files.writeString(file, job.toString());
            JSONObject duplicate = new JSONObject(in.toString());
            duplicate.getJSONArray("animals").getJSONObject(1).put("decision","manual").put("individual",handle);
            assertRefused("DUPLICATE_ANIMAL", attempt, duplicate);
            JSONObject created = phone.create("context0",owner,attempt,in);
            String id = created.getString("id");
            SubmissionStore.Receiver receive = limit -> storage.write("photo.jpg", new java.io.ByteArrayInputStream(jpg), limit);
            byte[] replacement = java.util.Arrays.copyOf(jpg, jpg.length + 1);
            assertEquals("PHOTO_CHANGED", assertThrows(SubmissionException.class,
                () -> phone.upload("context0",owner,id,false,created.getLong("revision"),storage,
                    limit -> storage.write("photo.jpg", new java.io.ByteArrayInputStream(replacement), limit))).code);
            long rev = phone.upload("context0",owner,id,false,created.getLong("revision"),storage,receive).getLong("revision");
            JSONObject report = phone.validate("context0",owner,id,false,rev,storage);
            assertTrue(report.getBoolean("valid"),report.toString());
            assertTrue(report.getJSONArray("warnings").isEmpty());
            assertTrue(report.getJSONArray("errors").isEmpty());
            for (int index = 0; index < 2; index++) {
                JSONObject row = report.getJSONArray("normalizedRows").getJSONObject(index);
                JSONObject animal = in.getJSONArray("animals").getJSONObject(index);
                assertEquals(animal.getString("clientRowId"),row.getString("clientRowId"));
                JSONObject fields = row.getJSONObject("fields");
                assertEquals("photo.jpg",fields.get("Encounter.mediaAsset0"));
                assertEquals(in.getString("locationId"),fields.get("Encounter.locationID"));
                assertEquals(in.getString("featureClass"),fields.get("Encounter.mediaAsset0.iaClass"));
            }
            assertEquals("unapproved",report.getString("stateAtImport"));
            assertEquals(owner,report.getString("draftOwnerId"));
            assertEquals(owner,report.getString("effectiveOwnerId"));
            assertFalse(report.toString().contains(target));
            String commit = next();
            JSONObject payload = new JSONObject().put("validationId",report.getString("id"));
            Files.delete(file);
            assertEquals("RELEASE_UNAVAILABLE",assertThrows(SubmissionException.class,
                () -> phone.enqueue("context0",owner,id,false,rev,commit,payload)).code);
            Files.writeString(file, job.toString());
            JSONObject accepted = phone.enqueue("context0",owner,id,false,rev,commit,payload);
            String operation = accepted.getString("operationId");
            String task = taskId(id);
            assertEquals(operation, UUID.fromString(operation).toString());
            assertNotEquals(id, operation);
            assertNotEquals(task, operation);
            assertFalse(accepted.toString().contains(task));
            assertTrue(accepted.similar(phone.enqueue("context0",owner,id,false,rev,commit,payload)));
            assertEquals(operation, phone.get("context0",owner,id,false,false).getString("operationId"));
            assertEquals(operation, phone.create("context0",owner,attempt,in).getString("operationId"));
            assertEquals("queued",accepted.getString("state"));
            assertEquals(MobileSite.API+"/"+id,accepted.getString("statusUrl"));
            SubmissionJobs worker = new SubmissionJobs(factory);
            assertEquals(id,worker.claimNext("context0"));
            // Lose the DB acknowledgement *after* the transaction has committed.
            // The worker must re-read the durable result and evict the stale inverse list.
            var imported = new java.util.concurrent.atomic.AtomicReference<org.ecocean.submission.Submission>();
            var lostAck = new java.util.concurrent.atomic.AtomicBoolean(false);
            SubmissionJobs interrupted = new SubmissionJobs(factory) {
                @Override protected void commit(Shepherd sh) {
                    var completed = imported.getAndSet(null);
                    boolean resultWritten = completed != null && id.equals(completed.getId()) &&
                        "imported".equals(completed.getState()) && completed.getResultJson() != null;
                    super.commit(sh);
                    if (resultWritten && lostAck.compareAndSet(false, true))
                        throw new IllegalStateException("Simulated acknowledgement loss");
                }
            };
            runWorker(interrupted, id, storage, target, imported::set);
            assertTrue(lostAck.get());
            assertEquals("imported",phone.lookup(owner,in.getString("observationId"),null,attempt).getString("state"));
            // Check the inverse list through a new PM before dropping the shared cache.
            verifyEncounters(target, phone.results("context0",owner,id,false,0,200));
            clearSharedCache();
            JSONObject recovered = phone.lookup(owner,in.getString("observationId"),null,attempt);
            assertEquals("imported",recovered.getString("state"),recovered.toString());
            assertEquals(operation, recovered.getString("operationId"));
            assertFalse(recovered.toString().contains(task));
            JSONObject result = phone.results("context0",owner,id,false,0,100);
            assertFalse(result.toString().contains(target));
            assertFalse(result.toString().contains(task));
            assertEquals(2,result.getJSONArray("rows").length(),result.toString());
            verifyEncounters(target, result);
            assertEquals(409, assertThrows(SubmissionException.class,
                () -> phone.create("context0",owner,next(),new JSONObject(in.toString()).put("previousId",id))).status);
            assertNull(worker.claimNext("context0"));
            knownRollbackThenNormalImport(in, storage, receive, worker);
            profilePermissionChanges(in, file, job, storage, receive, worker);
            mergedMember(in, file, job, storage, receive, worker);
            lockTimeout(in, target, storage, receive, worker, false);
            lockTimeout(in, target, storage, receive, worker, true);
            revokedBeforeImport(in, storage, receive, worker);
        } finally {
            org.ecocean.TestIAJsonPropertiesUtil.override(null);
            org.ecocean.media.AssetStore.init(java.util.Collections.emptyList());
        }
    }

    private void assertRefused(String code, String attempt, JSONObject input) {
        SubmissionException error = assertThrows(SubmissionException.class,
            () -> phone.create("context0", owner, attempt, input));
        assertEquals(code, error.code);
        assertEquals(422, error.status);
    }

    private String queue(JSONObject input, SubmissionFiles storage, SubmissionStore.Receiver receiver) throws Exception {
        return queueDraft(phone.create("context0",owner,next(),input), storage, receiver);
    }

    private String queueDraft(JSONObject created, SubmissionFiles storage, SubmissionStore.Receiver receiver) throws Exception {
        String id = created.getString("id");
        long rev = phone.upload("context0",owner,id,false,created.getLong("revision"),storage,receiver).getLong("revision");
        JSONObject report = phone.validate("context0",owner,id,false,rev,storage);
        phone.enqueue("context0",owner,id,false,rev,next(),new JSONObject().put("validationId",report.getString("id")));
        return id;
    }

    private String taskId(String id) {
        Shepherd sh = phone.open();
        try { return phone.find(sh, "id == :id", id).getJobId(); }
        finally { sh.rollbackAndClose(); }
    }

    private void deleteTask(String id) throws Exception {
        Shepherd sh = phone.open();
        try {
            String task = phone.find(sh, "id == :id", id).getJobId();
            ImportTask.deleteWithRelated(task, sh.getUserByUUID(owner), sh);
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally { sh.rollbackAndClose(); }
    }

    private void lockTimeout(JSONObject original, String target, SubmissionFiles storage,
            SubmissionStore.Receiver receiver, SubmissionJobs worker, boolean persistent) throws Exception {
        JSONObject in = new JSONObject(original.toString()).put("observationId", next());
        String id = queue(in, storage, receiver);
        String operation = phone.get("context0", owner, id, false, false).getString("operationId");
        assertEquals(id, worker.claimNext("context0"));
        AtomicInteger attempts = new AtomicInteger();
        try (var blocker = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             var lock = blocker.prepareStatement("SELECT 1 FROM \"MARKEDINDIVIDUAL\" WHERE \"INDIVIDUALID\" = ? FOR UPDATE")) {
            blocker.setAutoCommit(false);
            lock.setString(1, target);
            try (var result = lock.executeQuery()) { assertTrue(result.next()); }
            worker.execute("context0", id, (draft, sh) -> {
                assertEquals("importing", draft.getState());
                if (attempts.incrementAndGet() == 2 && !persistent) blocker.rollback();
                // Abort the actual transaction on contention without waiting ten seconds per attempt.
                var connection = sh.getPM().getDataStoreConnection();
                try (var stmt = ((java.sql.Connection)connection.getNativeConnection()).createStatement()) {
                    stmt.execute("SET LOCAL lock_timeout = '100ms'");
                } finally { connection.close(); }
                return new SubmissionImporter().execute(draft, draft.getJobId(), sh, storage);
            });
            blocker.rollback();
        }
        JSONObject result = phone.results("context0", owner, id, false, 0, 100);
        assertEquals(operation, phone.get("context0", owner, id, false, false).getString("operationId"));
        if (!persistent) {
            assertEquals(2, attempts.get());
            assertEquals("imported", result.getString("state"), result.toString());
            assertEquals(2, result.getJSONArray("rows").length());
            assertTrue(result.getJSONArray("rows").getJSONObject(0).getBoolean("linked"));
            assertTrue(result.getJSONArray("errors").isEmpty());
            return;
        }
        assertEquals(3, attempts.get());
        assertEquals("failed", result.getString("state"));
        assertEquals("MOBILE_LOCK_UNAVAILABLE", result.getJSONArray("errors").getJSONObject(0).getString("code"));
        assertTrue(result.getJSONArray("errors").getJSONObject(0).getString("message").contains("same observation"));
        assertTrue(result.getJSONArray("rows").isEmpty());
        deleteTask(id);
        String successor = queueDraft(oneSuccessor(in.put("previousId", id)), storage, receiver);
        assertEquals(successor, worker.claimNext("context0"));
        worker.execute("context0", successor, (draft, sh) -> new SubmissionImporter().execute(draft, draft.getJobId(), sh, storage));
        JSONObject receipt = phone.results("context0", owner, successor, false, 0, 100);
        assertEquals("imported", receipt.getString("state"), receipt.toString());
        assertEquals(2, receipt.getJSONArray("rows").length());
        assertNull(worker.claimNext("context0"));
    }

    // Competing attempts must still share a single reservation after the supporting task is removed.
    private JSONObject oneSuccessor(JSONObject in) throws Exception {
        JSONObject release = MobileObservation.release(site, in.getString("packId"), in.getString("packVersion"),
            in.getString("artifactSha256"));
        var ready = new CountDownLatch(2);
        var pool = Executors.newFixedThreadPool(2);
        java.util.concurrent.Callable<JSONObject> retry = () -> {
            // Static test settings are thread-local. Share only the verified release.
            try (var m = mockStatic(MobileObservation.class, CALLS_REAL_METHODS)) {
                m.when(() -> MobileObservation.release(site, MobileObservationTest.PACK, MobileObservationTest.RELEASE,
                    MobileObservationTest.SHA)).thenReturn(release);
                ready.countDown();
                assertTrue(ready.await(10, TimeUnit.SECONDS));
                return phone.create("context0", owner, next(), in);
            } catch (SubmissionException conflict) {
                assertEquals("OBSERVATION_CONFLICT", conflict.code);
                return null;
            }
        };
        try {
            var a = pool.submit(retry);
            var b = pool.submit(retry);
            JSONObject first = a.get(30, TimeUnit.SECONDS), second = b.get(30, TimeUnit.SECONDS);
            assertNotEquals(first == null, second == null);
            JSONObject winner = first == null ? second : first;
            assertEquals(winner.getString("id"), phone.create("context0", owner, winner.getString("attempt"), in).getString("id"));
            return winner;
        } finally { pool.shutdownNow(); }
    }

    // Exercise the offline operator procedure only where we can independently prove
    // no effects. The separate post-copy failure below stays in quarantine.
    private void knownRollbackThenNormalImport(JSONObject data, SubmissionFiles storage,
            SubmissionStore.Receiver receiver, SubmissionJobs worker) throws Exception {
        JSONArray original = data.getJSONArray("animals");
        JSONObject in = new JSONObject(data.toString()).put("observationId",next())
            .put("animals",new JSONArray().put(original.get(1)).put(original.get(0)));
        String id = queue(in,storage,receiver);
        assertEquals(id,worker.claimNext("context0"));
        worker.execute("context0",id,(draft,sh) -> {
            throw new IllegalStateException("Injected before calling the importer");
        });
        in.put("previousId",id);
        assertEquals(409,assertThrows(SubmissionException.class,
            () -> phone.create("context0",owner,next(),in)).status);
        Shepherd check = factory.get();
        try {
            check.beginDBTransaction();
            worker.lock(check,"submission:" + id);
            var draft = worker.find(check,"id == :id",id);
            assertEquals("context0",draft.getContext());
            assertEquals(owner,draft.getOwnerId());
            assertEquals(in.getString("observationId"),MobileObservation.evidence(draft).getString("observationId"));
            var task = check.getImportTask(draft.getJobId());
            check.getPM().refresh(task);
            assertEquals("needs_reconciliation",draft.getState());
            assertEquals("needs_reconciliation",task.getStatus());
            assertTrue(task.getEncounters().isEmpty());
            assertNull(draft.getResultJson());
            assertNull(check.getOccurrence("wbm-" + in.getString("observationId")));
            // The fault above proves that no import ran. Empty results alone do not.
            draft.fail("IMPORT_FAILED",false);
            task.setStatus("failed");
            assertTrue(check.commitDBTransactionWithStatus());
        } finally { check.rollbackAndClose(); }
        String retry = queue(in,storage,receiver);
        assertEquals(retry,worker.claimNext("context0"));
        worker.execute("context0",retry,(draft,sh) ->
            new SubmissionImporter().execute(draft,draft.getJobId(),sh,storage));
        JSONObject result = phone.results("context0",owner,retry,false,0,100);
        assertEquals("imported",result.getString("state"),result.toString());
        JSONArray rows = result.getJSONArray("rows");
        assertFalse(rows.getJSONObject(0).getBoolean("linked"));
        assertTrue(rows.getJSONObject(1).getBoolean("linked"));
        Shepherd warm = factory.get();
        try {
            warm.beginDBTransaction();
            Encounter linked = warm.getEncounter(rows.getJSONObject(1).getJSONArray("encounterIds").getString(0));
            assertTrue(linked.getIndividual().getEncounters().contains(linked));
            assertEquals("unapproved", linked.getState());
        } finally { warm.rollbackAndClose(); }
    }

    // Closing a shared PMF mid-test can deadlock a background indexer. Use a
    // fresh PM after clearing just the L2 objects to test committed membership.
    private void clearSharedCache() {
        Shepherd clear = factory.get();
        try { clear.getPM().getPersistenceManagerFactory().getDataStoreCache().evictAll(); }
        finally { clear.rollbackAndClose(); }
    }

    private void mergedMember(JSONObject original, Path file, JSONObject published, SubmissionFiles storage,
            SubmissionStore.Receiver receive, SubmissionJobs worker) throws Exception {
        // One member is already gone at create. The editor's other member is
        // still linkable at queue time, then merged away before execution.
        JSONObject job = new JSONObject(published.toString());
        String absent = next(), moving;
        Shepherd sh = phone.open();
        try {
            moving = profile(sh, "field");
            MarkedIndividual editorProfile = sh.getMarkedIndividual(moving);
            editorProfile.addName("Current name");
            editorProfile.setTaxonomyString(job.getString("taxonomy"));
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally { sh.rollbackAndClose(); }
        String kept = job.getJSONObject("mobileMembers")
            .getString(original.getJSONArray("animals").getJSONObject(0).getString("individual"));
        JSONObject in = new JSONObject(original.toString()).put("observationId", next());
        String movingKey = MobilePackJobs.scopedIdentity(site.instance, moving);
        String absentKey = MobilePackJobs.scopedIdentity(site.instance, absent);
        job.getJSONObject("mobileMembers").put(movingKey, moving).put(absentKey, absent);
        job.put("mobileNames", new JSONObject().put(movingKey, "Released name"));
        Files.writeString(file, job.toString());
        in.getJSONArray("animals").getJSONObject(0).put("individual", movingKey);
        in.getJSONArray("animals").getJSONObject(1).put("decision", "manual").put("individual", absentKey);
        String id = queue(in, storage, receive);
        sh = phone.open();
        try (var os = mockStatic(OpenSearch.class); var client = mockConstruction(OpenSearch.class)) {
            MarkedIndividual primary = sh.getMarkedIndividual(kept), other = sh.getMarkedIndividual(moving);
            // Initialize the fixture's foreign keys before updates lock the profile table.
            sh.getAllRelationshipsReferencing(other);
            sh.getAllIncompleteScheduledIndividualMerges();
            for (MarkedIndividual profile : new MarkedIndividual[]{primary, other}) {
                profile.setSkipAutoIndexing(true);
                for (Encounter enc : profile.getEncounters()) enc.setSkipAutoIndexing(true);
            }
            primary.mergeAndThrowawayIndividual(other, "field", sh);
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally { sh.rollbackAndClose(); }
        assertEquals(id, worker.claimNext("context0"));
        worker.execute("context0", id, (draft, tx) -> new SubmissionImporter().execute(draft, draft.getJobId(), tx, storage));
        JSONObject result = phone.results("context0", owner, id, false, 0, 100);
        assertEquals("imported", result.getString("state"), result.toString());
        assertEquals(2, result.getJSONArray("rows").length());
        sh = phone.open();
        try {
            for (int i = 0; i < 2; i++) {
                JSONObject row = result.getJSONArray("rows").getJSONObject(i);
                assertFalse(row.getBoolean("linked"));
                assertTrue(row.getBoolean("proposed"));
                Encounter enc = sh.getEncounter(row.getJSONArray("encounterIds").getString(0));
                assertNull(enc.getIndividualID());
                String comments = enc.getRComments();
                assertTrue(comments.contains(i == 0 ? movingKey : absentKey));
                assertEquals(i == 0, comments.contains("Released name"));
                assertFalse(comments.contains("Current name"));
                for (String key : new String[]{kept, moving, absent}) {
                    assertFalse(comments.contains(key));
                    assertFalse(result.toString().contains(key));
                }
            }
        } finally { sh.rollbackAndClose(); }
        Files.writeString(file, published.toString());
    }

    // Same photo, three independent outcomes. A change of edit access after queueing
    // must change only the link, never lose a sighting or grant access through a new row.
    private void profilePermissionChanges(JSONObject original, Path file, JSONObject job,
            SubmissionFiles storage, SubmissionStore.Receiver receive, SubmissionJobs worker) throws Exception {
        String protectedId;
        Shepherd seed = factory.get();
        try {
            seed.beginDBTransaction();
            Encounter ref = new Encounter(false);
            ref.setSkipAutoIndexing(true);
            ref.setTaxonomyFromString("Giraffa giraffa giraffa");
            ref.setSubmitterID("curator");
            MarkedIndividual protectedAnimal = new MarkedIndividual("Private current name", ref);
            protectedAnimal.setSkipAutoIndexing(true);
            ref.setIndividual(protectedAnimal);
            seed.getPM().makePersistent(protectedAnimal);
            protectedId = protectedAnimal.getId();
            Collaboration c = new Collaboration("curator","field");
            c.setState(Collaboration.STATE_EDIT_PRIV);
            seed.getPM().makePersistent(c);
            assertTrue(seed.commitDBTransactionWithStatus());
        } finally { seed.rollbackAndClose(); }

        String key = MobilePackJobs.scopedIdentity(site.instance, protectedId);
        job.getJSONObject("mobileMembers").put(key, protectedId);
        job.put("mobileNames", new JSONObject().put(key, "Pack <Gerry> & calf"));
        Files.writeString(file, job.toString());
        JSONObject input = new JSONObject(original.toString());
        input.getJSONArray("animals").put(MobileObservationTest.animal(0).put("individual",key)
            .put("decision","manual").put("box",new JSONArray().put(0).put(20).put(20).put(10)));

        // First downgrade edit to view, then remove view, finally grant edit while queued.
        for (String access : new String[]{Collaboration.STATE_APPROVED, Collaboration.STATE_REJECTED, Collaboration.STATE_EDIT_PRIV}) {
            boolean allow = Collaboration.STATE_EDIT_PRIV.equals(access);
            boolean notes = Collaboration.STATE_APPROVED.equals(access);
            if (!notes) input.remove("notes");
            input.put("observationId",next());
            String id = queue(input,storage,receive);
            assertEquals(id,worker.claimNext("context0"));
            changeCollaboration(access);
            checkTaxonomyForLink(input,job,allow);
            worker.execute("context0",id,(draft,sh) -> {
                JSONObject imported = new SubmissionImporter().execute(draft,draft.getJobId(),sh,storage);
                if (allow) checkEditLock();
                return imported;
            });
            clearSharedCache();
            JSONObject result = phone.results("context0",owner,id,false,0,100);
            assertEquals("imported",result.getString("state"),result.toString());
            assertFalse(result.toString().contains(protectedId));
            JSONArray rows = result.getJSONArray("rows");
            assertEquals(3, rows.length());
            assertTrue(rows.getJSONObject(0).getBoolean("linked"));
            assertFalse(rows.getJSONObject(0).getBoolean("proposed"));
            assertFalse(rows.getJSONObject(1).getBoolean("linked"));
            assertFalse(rows.getJSONObject(1).getBoolean("proposed"));
            JSONObject row = rows.getJSONObject(2);
            assertEquals(allow, row.getBoolean("linked"));
            assertEquals(!allow, row.getBoolean("proposed"));
            assertEquals("unapproved",row.getString("stateAtImport"));
            assertTrue(rows.similar(phone.results("context0",owner,id,false,0,100).getJSONArray("rows")));
            Shepherd sh = factory.get();
            try {
                sh.beginDBTransaction();
                Encounter enc = sh.getEncounter(row.getJSONArray("encounterIds").getString(0));
                assertEquals("field",enc.getSubmitterID());
                assertEquals("unapproved",enc.getState());
                assertEquals(allow ? protectedId : null, enc.getIndividualID());
                MarkedIndividual profile = sh.getMarkedIndividual(protectedId);
                assertEquals(allow ? 2 : 1, profile.getEncounters().size());
                String comments = enc.getRComments();
                assertEquals(notes, comments.contains("East &lt;water&gt; &amp; herd"));
                if (!allow) {
                    assertEquals(1,comments.split(key, -1).length - 1);
                    assertTrue(comments.contains("Pack &lt;Gerry&gt; &amp; calf"));
                    assertTrue(comments.contains(job.getString("jobId")));
                    assertFalse(comments.contains(protectedId));
                    assertFalse(comments.contains("Private current name"));
                } else assertFalse(comments.contains(key));
                // Same submitter may use the site's ordinary state transition.
                enc.setSkipAutoIndexing(true);
                JSONObject edit = new JSONObject().put("op","replace").put("path","state").put("value","approved");
                User submitter = sh.getUserByUUID(owner);
                assertTrue(enc.canUserEdit(submitter, sh));
                assertTrue(enc.processPatch(new JSONArray().put(edit),submitter,sh).getBoolean("success"));
                assertEquals("approved",enc.getState());
            } finally { sh.rollbackAndClose(); }
        }
        // With the normal profile rules, the linked sighting is now itself
        // an owned encounter, even after the initial edit grant is withdrawn.
        changeCollaboration(Collaboration.STATE_REJECTED);
        Shepherd sh = factory.get();
        try {
            sh.beginDBTransaction();
            assertEquals(Set.of(protectedId),
                MobileLinks.editableProfiles(sh,input,new TreeSet<>(Set.of(protectedId)),false));
        } finally { sh.rollbackAndClose(); }
    }

    private void checkTaxonomyForLink(JSONObject input, JSONObject job, boolean canEdit) {
        // A proposal uses only the published pack. Never disclose a more recent
        // change to a protected profile. An actual link requires live agreement.
        String species = "Giraffa reticulata";
        JSONObject other = new JSONObject(job.toString()).put("taxonomy",species);
        JSONObject row = input.getJSONArray("animals").getJSONObject(2);
        JSONObject one = new JSONObject(input.toString()).put("animals",new JSONArray().put(row)).put("taxonomy",species);
        Shepherd sh = factory.get();
        try {
            sh.beginDBTransaction();
            if (canEdit) assertEquals("MOBILE_ID_UNAVAILABLE", assertThrows(SubmissionException.class,
                () -> MobileLinks.resolve(one,other,sh,false)).code);
            else assertNotNull(MobileLinks.resolve(one,other,sh,false));
        } finally { sh.rollbackAndClose(); }
    }

    private void changeCollaboration(String state) {
        Shepherd sh = factory.get();
        try {
            sh.beginDBTransaction();
            Collaboration.persistedCollaborationsForUser(sh,"field").stream()
                .filter(c -> "curator".equals(c.getUsername1())).findFirst().orElseThrow().setState(state);
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally { sh.rollbackAndClose(); }
    }

    private void checkEditLock() throws Exception {
        try (var db = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
             var stmt = db.prepareStatement("SELECT 1 FROM \"COLLABORATIONS\" WHERE \"USERNAME1\" = ? FOR UPDATE NOWAIT")) {
            stmt.setString(1,"curator");
            assertEquals("55P03",assertThrows(java.sql.SQLException.class,stmt::executeQuery).getSQLState());
        }
    }

    private void revokedBeforeImport(JSONObject data, SubmissionFiles storage, SubmissionStore.Receiver receiver,
            SubmissionJobs worker) throws Exception {
        JSONObject in = new JSONObject(data.toString()).put("observationId",next());
        JSONObject created = phone.create("context0",owner,next(),in);
        String id = created.getString("id");
        long rev = phone.upload("context0",owner,id,false,created.getLong("revision"),storage,receiver).getLong("revision");
        JSONObject report = phone.validate("context0",owner,id,false,rev,storage);
        phone.enqueue("context0",owner,id,false,rev,next(),new JSONObject().put("validationId",report.getString("id")));
        assertEquals(id,worker.claimNext("context0"));
        Shepherd sh = factory.get();
        try {
            AtomicInteger attempts = new AtomicInteger();
            worker.execute("context0",id,(draft,transaction) -> {
                if (attempts.incrementAndGet() == 1) {
                    sh.beginDBTransaction();
                    sh.getPM().deletePersistentAll(sh.getAllRolesForUserInContext("field","context0"));
                    assertTrue(sh.commitDBTransactionWithStatus());
                    throw new SubmissionImporter.PreImportRejection(503, "MOBILE_LOCK_UNAVAILABLE", "Temporary refusal");
                }
                return new SubmissionImporter().execute(draft,draft.getJobId(),transaction,storage);
            });
            assertEquals(2, attempts.get());
            JSONObject result = phone.results("context0",owner,id,false,0,100);
            assertEquals("failed",result.getString("state"),result.toString());
            assertEquals("MOBILE_ROLE_REQUIRED",result.getJSONArray("errors").getJSONObject(0).getString("code"));
            assertTrue(result.getJSONArray("rows").isEmpty());
        } finally {
            sh.rollbackAndClose();
            Shepherd restore = factory.get();
            try {
                restore.beginDBTransaction();
                Role grant = new Role("field", Role.API_SUBMISSION);
                grant.setContext("context0");
                restore.getPM().makePersistent(grant);
                assertTrue(restore.commitDBTransactionWithStatus());
            } finally { restore.rollbackAndClose(); }
        }
        JSONObject retry = phone.create("context0",owner,next(),in.put("previousId",id));
        String retryId = retry.getString("id");
        assertNotEquals(id,retryId);
        rev = phone.upload("context0",owner,retryId,false,retry.getLong("revision"),storage,receiver).getLong("revision");
        report = phone.validate("context0",owner,retryId,false,rev,storage);
        phone.enqueue("context0",owner,retryId,false,rev,next(),new JSONObject().put("validationId",report.getString("id")));
        assertEquals(retryId,worker.claimNext("context0"));
        AtomicInteger writes = new AtomicInteger();
        worker.execute("context0",retryId,(draft,transaction) -> {
            assertEquals(1, writes.incrementAndGet());
            new SubmissionImporter().execute(draft,draft.getJobId(),transaction,storage);
            throw new SubmissionException(503,"CAPABILITY_UNAVAILABLE","Simulate uncertainty after media copy");
        });
        JSONObject held = phone.results("context0",owner,retryId,false,0,100);
        assertEquals("needs_reconciliation",held.getString("state"));
        assertTrue(held.getJSONArray("rows").isEmpty());
        assertEquals(409,assertThrows(SubmissionException.class,
            () -> phone.create("context0",owner,next(),in.put("previousId",retryId))).status);
        deleteTask(retryId);
        assertEquals(409,assertThrows(SubmissionException.class,
            () -> phone.create("context0",owner,next(),in)).status);
        Shepherd check = factory.get();
        try {
            check.beginDBTransaction();
            assertNull(check.getOccurrence("wbm-" + in.getString("observationId")));
        } finally { check.rollbackAndClose(); }
    }

    private void runWorker(SubmissionJobs worker, String id, SubmissionFiles storage, String target,
            java.util.function.Consumer<org.ecocean.submission.Submission> afterImport) {
        worker.execute("context0",id,(draft,sh) -> {
            JSONObject result = new SubmissionImporter().execute(draft,draft.getJobId(),sh,storage);
            assertFalse(draft.requestsAi());
            try (var db = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
                for (var row : java.util.Map.of(
                        "SELECT 1 FROM \"USER_ROLES\" WHERE \"USERNAME\" = ? FOR UPDATE NOWAIT", "field",
                        "SELECT 1 FROM \"USERS\" WHERE \"UUID\" = ? FOR UPDATE NOWAIT", owner,
                        "SELECT 1 FROM \"MARKEDINDIVIDUAL\" WHERE \"INDIVIDUALID\" = ? FOR UPDATE NOWAIT", target
                    ).entrySet()) {
                    try (var s = db.prepareStatement(row.getKey())) {
                        s.setString(1,row.getValue());
                        assertEquals("55P03",assertThrows(java.sql.SQLException.class,s::executeQuery).getSQLState());
                    }
                }
            }
            afterImport.accept(draft);
            return result;
        });
    }

    private String setupImport(Path root) throws Exception {
        IAJsonProperties ia = IAJsonProperties.iaConfig();
        JSONObject profiles = new JSONObject().put("giraffe_whole",
            new JSONObject().put("_id_conf",new JSONArray().put(new JSONObject().put("default",true))));
        ia.setJson(new JSONObject().put("Giraffa",new JSONObject()
            .put("giraffa",new JSONObject().put("giraffa",profiles))));
        org.ecocean.TestIAJsonPropertiesUtil.override(ia);
        Shepherd sh = factory.get();
        try {
            org.ecocean.media.FeatureType.initAll(sh);
            sh.beginDBTransaction();
            sh.getPM().makePersistent(new org.ecocean.media.LocalAssetStore("pilot",
                Files.createDirectories(root.resolve("assets")),"http://localhost/assets",true));
            Encounter reference = new Encounter(false);
            reference.setSkipAutoIndexing(true);
            reference.setTaxonomyFromString("Giraffa giraffa giraffa");
            reference.setSubmitterID("field");
            reference.setYear(2024);
            MarkedIndividual identity = new MarkedIndividual("Field animal", reference);
            identity.setSkipAutoIndexing(true);
            reference.setIndividual(identity);
            sh.getPM().makePersistent(identity);
            String target = identity.getId();
            assertTrue(sh.commitDBTransactionWithStatus());
            return target;
        } finally { sh.rollbackAndClose(); }
    }

    private void verifyEncounters(String target, JSONObject result) {
        Shepherd sh = factory.get();
        try {
            sh.beginDBTransaction();
            int mediaId = -1;
            String sighting = null;
            for (int i = 0; i < 2; i++) {
                JSONObject row = result.getJSONArray("rows").getJSONObject(i);
                assertEquals(i == 0,row.getBoolean("linked"));
                assertEquals("field",row.getString("submitterAtImport"));
                assertEquals("unapproved",row.getString("stateAtImport"));
                Encounter enc = sh.getEncounter(row.getJSONArray("encounterIds").getString(0));
                assertEquals("field",enc.getSubmitterID());
                assertEquals("unapproved",enc.getState());
                assertFalse(row.getBoolean("proposed"));
                assertEquals(i == 0 ? target : null,enc.getIndividualID());
                assertEquals("Giraffa giraffa giraffa",enc.getTaxonomyString());
                assertEquals("area-1",enc.getLocationID());
                assertEquals(2025,enc.getYear());
                assertEquals(1,enc.getMonth());
                assertEquals(5,enc.getDay());
                assertEquals(13,enc.getHour());
                assertEquals(9,Integer.parseInt(enc.getMinutes()));
                assertEquals(-2.5,enc.getDecimalLatitudeAsDouble(),0.00001);
                assertEquals(36.321,enc.getDecimalLongitudeAsDouble(),0.00001);
                assertTrue(enc.getRComments().contains("East &lt;water&gt; &amp; herd"));
                assertEquals(1,enc.getAnnotations().size());
                var ann = enc.getAnnotations().get(0);
                assertTrue(ann.getMatchAgainst());
                assertEquals("giraffe_whole",ann.getIAClass());
                if (i == 0) {
                    sighting = enc.getOccurrenceID();
                    mediaId = ann.getMediaAsset().getIdInt();
                    assertEquals("female",enc.getSex());
                    assertTrue(enc.getIndividual().getEncounters().contains(enc));
                    assertEquals(2, enc.getIndividual().refreshNumberEncounters());
                } else {
                    assertEquals(sighting,enc.getOccurrenceID());
                    assertEquals(mediaId,ann.getMediaAsset().getIdInt());
                }
            }
        } finally { sh.rollbackAndClose(); }
    }
}
