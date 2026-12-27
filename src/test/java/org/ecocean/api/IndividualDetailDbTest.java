package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.DriverManager;
import java.util.List;
import java.util.Properties;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.User;
import org.ecocean.security.Collaboration;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.ecocean.social.Relationship;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class IndividualDetailDbTest {
    @Container static final PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine");
    static final String CTX = "context0";

    @AfterAll static void close() {
        TestPMFUtil.closePMF(CTX);
    }

    private static Properties properties() {
        Properties site = new Properties();
        site.setProperty("collaborationSecurityEnabled", "true");
        CommonConfiguration.initialize(CTX, site);
        TestPMFUtil.closePMF(CTX);
        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        return props;
    }

    @Test void legacyListsResolveCompleteUnambiguousIdentifiersOnly() throws Exception {
        Properties props = properties();
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            for (String id : List.of("one", "two")) {
                MarkedIndividual animal = new MarkedIndividual();
                animal.setId(id);
                animal.setSkipAutoIndexing(true);
                animal.setAlternateID("modern-" + id);
                db.getPM().makePersistent(animal);
            }
            assertTrue(db.commitDBTransactionWithStatus());
        } finally {
            db.rollbackAndClose();
        }
        // Populate the historic column directly. Current setters use MultiValue.
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
            var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE \"MARKEDINDIVIDUAL\" SET \"ALTERNATEID\" = " +
                "'A-3125, 54; Jack Smith | shared' WHERE \"INDIVIDUALID\" = 'one'");
            statement.executeUpdate("UPDATE \"MARKEDINDIVIDUAL\" SET \"ALTERNATEID\" = " +
                "'other; shared' WHERE \"INDIVIDUALID\" = 'two'");
        }
        db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            for (String id : List.of("12", "Jack", "shared", "%", "_"))
                assertNull(IndividualDetail.byLegacyNumber(db, id), id);
            for (String id : List.of("A-3125", "54", "Jack Smith", "modern-one"))
                assertEquals("one", IndividualDetail.byLegacyNumber(db, id).getId(), id);
        } finally {
            db.rollbackAndClose();
        }
    }

    @Test void relationshipWritesOnEitherProfileRequireEditGrantsOnBoth() {
        Shepherd db = new Shepherd(CTX, properties());
        try {
            db.beginDBTransaction();
            for (String owner : List.of("alice", "bob")) {
                Encounter enc = new Encounter();
                enc.setSkipAutoIndexing(true);
                enc.setSubmitterID(owner);
                enc.setEncounterNumber("enc-" + owner);
                MarkedIndividual animal = new MarkedIndividual(owner, enc);
                animal.setId(owner);
                animal.setSkipAutoIndexing(true);
                db.getPM().makePersistent(animal);
            }
            Collaboration grant = new Collaboration("alice", "bob");
            grant.setState(Collaboration.STATE_APPROVED);
            db.getPM().makePersistent(grant);
            Relationship rel = new Relationship("family", db.getMarkedIndividual("alice"),
                db.getMarkedIndividual("bob"));
            db.getPM().makePersistent(rel);
            String id = MarkedIndividualInfo.relationshipDatastoreId(rel);
            assertTrue(db.commitDBTransactionWithStatus());

            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.isUserInRole("researcher")).thenReturn(true);
            User alice = new User("alice", "pw", "salt");
            IndividualDetail detail = new IndividualDetail();
            for (String focal : List.of("alice", "bob")) {
                db.beginDBTransaction();
                when(request.getParameter("id")).thenReturn(focal);
                String other = focal.equals("alice") ? "bob" : "alice";
                JSONObject change = new JSONObject().put("operation", "relationship")
                    .put("version", db.getMarkedIndividual(focal).getVersion()).put("partnerId", other);
                assertEquals(403, detail.process(request, db, alice, change).getInt("statusCode"));
                change.put("relationshipId", id);
                assertEquals(403, detail.process(request, db, alice, change).getInt("statusCode"));
                change.put("remove", true);
                assertEquals(403, detail.process(request, db, alice, change).getInt("statusCode"));
                db.rollbackDBTransaction();
            }
            db.beginDBTransaction();
            assertEquals("family", db.getRelationship(id).getType());
            grant.setState(Collaboration.STATE_EDIT_PRIV);
            assertTrue(db.commitDBTransactionWithStatus());
            db.beginDBTransaction();
            when(request.getParameter("id")).thenReturn("bob");
            JSONObject remove = new JSONObject().put("operation", "relationship").put("remove", true)
                .put("version", db.getMarkedIndividual("bob").getVersion())
                .put("partnerId", "alice").put("relationshipId", id);
            assertEquals(200, detail.process(request, db, alice, remove).getInt("statusCode"));
            assertTrue(db.commitDBTransactionWithStatus());
            db.beginDBTransaction();
            assertNull(db.getRelationship(id));
        } finally {
            db.rollbackAndClose();
        }
    }
}
