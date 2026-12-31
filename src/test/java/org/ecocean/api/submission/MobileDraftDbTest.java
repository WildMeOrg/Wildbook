package org.ecocean.api.submission;

import java.util.UUID;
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
    static Supplier<Shepherd> factory;
    static MobileDrafts phone;

    @BeforeAll static void setup() throws Exception {
        db = TestPostgresContext.open(postgres);
        factory = () -> new Shepherd("context0", db.properties);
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
            String second = phone.create("context0", owner, next(), input).getString("id");
            assertNotEquals(id, second);
            assertEquals(409, assertThrows(SubmissionException.class, () -> phone.create("context0", owner, next(), input)).status);
            assertEquals("cancelled", phone.lookup(owner, batch, null, key).getString("state"));
        }
    }
}
