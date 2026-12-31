package org.ecocean.api.submission;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.IAJsonProperties;
import org.ecocean.LocationID;
import org.ecocean.MarkedIndividual;
import org.ecocean.export.MobilePackJobs;
import org.json.JSONArray;
import java.util.function.Supplier;
import org.ecocean.Role;
import org.ecocean.User;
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
    static final String reviewer = next();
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
            User admin = new User("reviewer", reviewer);
            admin.setUsername("reviewer");
            Role review = new Role("reviewer", "admin");
            review.setContext("context0");
            sh.getPM().makePersistent(admin);
            sh.getPM().makePersistent(review);
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally { sh.rollbackAndClose(); }
    }

    @AfterAll static void cleanup() { if (db != null) db.close(); }
    static String next() { return UUID.randomUUID().toString(); }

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
            () -> phone.withdraw(reviewer,attempt,request)).status);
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
            assertEquals(accepted.getString("operationId"),phone.enqueue("context0",owner,id,false,rev,commit,payload).getString("operationId"));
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
            JSONObject result = phone.results("context0",owner,id,false,0,100);
            assertFalse(result.toString().contains(target));
            assertEquals(2,result.getJSONArray("rows").length(),result.toString());
            verifyEncounters(target, result);
            reviewAndWithdraw(result.getJSONArray("rows").getJSONObject(0).getJSONArray("encounterIds").getString(0));
            assertEquals(409, assertThrows(SubmissionException.class,
                () -> phone.create("context0",owner,next(),new JSONObject(in.toString()).put("previousId",id))).status);
            assertNull(worker.claimNext("context0"));
            knownRollbackThenNormalImport(in, storage, receive, worker);
            revokedBeforeImport(in, storage, receive, worker);
            verifySchemaUpgrade();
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

    private void reviewAndWithdraw(String id) throws Exception {
        for (String state : new String[]{"approved", "unapproved"}) {
            Shepherd sh = factory.get();
            try {
                sh.beginDBTransaction();
                Encounter enc = sh.getEncounter(id);
                enc.setSkipAutoIndexing(true);
                enc.getIndividual().setSkipAutoIndexing(true);
                enc.getAnnotations().get(0).setSkipAutoIndexing(true);
                assertEquals("approved".equals(state),enc.awaitingMobileReview());
                JSONObject patch = new JSONObject().put("op","replace").put("path","state").put("value",state)
                    .put("mobileReviewRevision",enc.mobileReviewRevision());
                if ("approved".equals(state))
                    assertThrows(org.ecocean.api.ApiException.class, () -> enc.processPatch(
                        new JSONArray().put(patch).put(patch), sh.getUserByUUID(reviewer), sh));
                assertTrue(enc.processPatch(new JSONArray().put(patch),sh.getUserByUUID(reviewer),sh).getBoolean("success"));
                try (java.sql.Connection other = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(),
                        postgres.getUsername(), postgres.getPassword());
                     java.sql.PreparedStatement s = other.prepareStatement(
                        "SELECT 1 FROM \"ENCOUNTER\" WHERE \"CATALOGNUMBER\" = ? FOR UPDATE NOWAIT")) {
                    s.setString(1,id);
                    assertEquals("55P03",assertThrows(java.sql.SQLException.class,s::executeQuery).getSQLState());
                }
                assertEquals("approved".equals(state),enc.getAnnotations().get(0).getMatchAgainst());
                assertEquals("approved".equals(state) ? 2 : 1,enc.getIndividual().refreshNumberEncounters());
                assertTrue(sh.commitDBTransactionWithStatus());
            } finally { sh.rollbackAndClose(); }
        }
    }

    private String queue(JSONObject input, SubmissionFiles storage, SubmissionStore.Receiver receiver) throws Exception {
        JSONObject created = phone.create("context0",owner,next(),input);
        String id = created.getString("id");
        long rev = phone.upload("context0",owner,id,false,created.getLong("revision"),storage,receiver).getLong("revision");
        JSONObject report = phone.validate("context0",owner,id,false,rev,storage);
        phone.enqueue("context0",owner,id,false,rev,next(),new JSONObject().put("validationId",report.getString("id")));
        return id;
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
            assertTrue(linked.awaitingMobileReview());
        } finally { warm.rollbackAndClose(); }
        String encounter = rows.getJSONObject(1).getJSONArray("encounterIds").getString(0);
        for (Move mode : Move.values()) moveApprovedEncounter(encounter, mode);
    }

    // Closing a shared PMF mid-test can deadlock a background indexer. Use a
    // fresh PM after clearing just the L2 objects to test committed membership.
    private void clearSharedCache() {
        Shepherd clear = factory.get();
        try { clear.getPM().getPersistenceManagerFactory().getDataStoreCache().evictAll(); }
        finally { clear.rollbackAndClose(); }
    }

    private enum Move { REMOVE_FIRST, ADD_FIRST, UNLINK }

    private void moveApprovedEncounter(String encounterId, Move mode) throws Exception {
        String source, destination;
        Shepherd sh = factory.get();
        try {
            sh.beginDBTransaction();
            Encounter enc = sh.getEncounter(encounterId);
            source = enc.getIndividualID();
            enc.setSkipAutoIndexing(true);
            enc.getIndividual().setSkipAutoIndexing(true);
            enc.getAnnotations().get(0).setSkipAutoIndexing(true);
            enc.approveMobile(sh.getUserByUUID(reviewer), sh);
            assertFalse(enc.awaitingMobileReview());
            assertTrue(enc.getAnnotations().get(0).getMatchAgainst());
            destination = null;
            if (mode != Move.UNLINK) {
                MarkedIndividual other = new MarkedIndividual();
                other.setSkipAutoIndexing(true);
                sh.getPM().makePersistent(other);
                destination = other.getId();
            }
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally { sh.rollbackAndClose(); }
        clearSharedCache();
        // Existing Wildbook callers can change the inverse collections without
        // calling Encounter.setIndividual. Preserve that managed relation.
        sh = factory.get();
        try {
            sh.beginDBTransaction();
            Encounter enc = sh.getEncounter(encounterId);
            MarkedIndividual from = sh.getMarkedIndividual(source);
            MarkedIndividual to = destination == null ? null : sh.getMarkedIndividual(destination);
            enc.setSkipAutoIndexing(true);
            enc.getAnnotations().get(0).setSkipAutoIndexing(true);
            from.setSkipAutoIndexing(true);
            if (to != null) to.setSkipAutoIndexing(true);
            if (mode == Move.ADD_FIRST) assertTrue(to.addEncounter(enc));
            assertTrue(from.removeEncounter(enc));
            assertTrue(enc.awaitingMobileReview());
            assertFalse(enc.getAnnotations().get(0).getMatchAgainst());
            if (mode == Move.REMOVE_FIRST) assertTrue(to.addEncounter(enc));
            assertTrue(sh.commitDBTransactionWithStatus());
        } finally { sh.rollbackAndClose(); }
        clearSharedCache();
        sh = factory.get();
        try {
            sh.beginDBTransaction();
            Encounter enc = sh.getEncounter(encounterId);
            assertEquals(destination,enc.getIndividualID());
            assertTrue(enc.awaitingMobileReview());
            assertEquals("unapproved",enc.getState());
            assertFalse(enc.getAnnotations().get(0).getMatchAgainst());
            assertFalse(sh.getMarkedIndividual(source).getEncounters().contains(enc));
            if (destination != null) {
                assertTrue(enc.getIndividual().getEncounters().contains(enc));
                assertEquals(0,enc.getIndividual().refreshNumberEncounters());
            }
        } finally { sh.rollbackAndClose(); }
    }

    private void verifySchemaUpgrade() throws Exception {
        String upgrade = Files.readString(Path.of("docs/design/submissions/mobile-columns.sql"));
        try (var conn = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
                var statement = conn.createStatement()) {
            // Assert the actual JDO-created names, types and nullability before applying any ALTER.
            statement.execute(upgrade.substring(upgrade.indexOf("DO $verify$"),upgrade.indexOf("COMMIT;")));
            statement.execute(upgrade);
            // Temporary tables take precedence over the populated application tables.
            for (String table : new String[]{"\"ENCOUNTER\"","\"ANNOTATION\""}) {
                statement.execute("CREATE TEMP TABLE " + table + " (id integer PRIMARY KEY)");
                statement.execute("INSERT INTO " + table + " VALUES (1)");
            }
            statement.execute(upgrade);
            statement.execute(upgrade);
            try (var r = statement.executeQuery("SELECT count(*) FROM \"ENCOUNTER\" JOIN \"ANNOTATION\" USING (id)" +
                    " WHERE id=1 AND \"MOBILEORIGINATORID\" IS NULL AND \"MOBILEREVIEWERID\" IS NULL" +
                    " AND \"MOBILEHELDBY\" IS NULL AND \"MOBILEMATCHINTENT\" IS NULL")) {
                assertTrue(r.next());
                assertEquals(1,r.getInt(1));
            }
            statement.execute("ALTER TABLE \"ANNOTATION\" ALTER COLUMN \"MOBILEMATCHINTENT\" SET DEFAULT true");
            assertEquals("P0001",assertThrows(java.sql.SQLException.class,() -> statement.execute(upgrade)).getSQLState());
            statement.execute("ROLLBACK");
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
            sh.beginDBTransaction();
            sh.getPM().deletePersistentAll(sh.getAllRolesForUserInContext("field","context0"));
            assertTrue(sh.commitDBTransactionWithStatus());
            worker.execute("context0",id,(draft,transaction) ->
                new SubmissionImporter().execute(draft,draft.getJobId(),transaction,storage));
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
        worker.execute("context0",retryId,(draft,transaction) -> {
            new SubmissionImporter().execute(draft,draft.getJobId(),transaction,storage);
            throw new IllegalStateException("Simulate uncertainty after media copy");
        });
        JSONObject held = phone.results("context0",owner,retryId,false,0,100);
        assertEquals("needs_reconciliation",held.getString("state"));
        assertTrue(held.getJSONArray("rows").isEmpty());
        assertEquals(409,assertThrows(SubmissionException.class,
            () -> phone.create("context0",owner,next(),in.put("previousId",retryId))).status);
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
                assertTrue(enc.awaitingMobileReview());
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
                assertFalse(ann.getMatchAgainst());
                assertEquals("giraffe_whole",ann.getIAClass());
                if (i == 0) {
                    sighting = enc.getOccurrenceID();
                    mediaId = ann.getMediaAsset().getIdInt();
                    assertEquals("female",enc.getSex());
                    assertTrue(enc.getIndividual().getEncounters().contains(enc));
                    assertEquals(1, enc.getIndividual().refreshNumberEncounters());
                    assertNotEquals("female",enc.getIndividual().setSexFromEncounters(true));
                } else {
                    assertEquals(sighting,enc.getOccurrenceID());
                    assertEquals(mediaId,ann.getMediaAsset().getIdInt());
                }
            }
        } finally { sh.rollbackAndClose(); }
    }
}
