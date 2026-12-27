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
import org.ecocean.social.Membership;
import org.ecocean.social.Relationship;
import org.ecocean.social.SocialUnit;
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

    private static Encounter encounter(String id, String owner) {
        Encounter enc = new Encounter();
        enc.setSkipAutoIndexing(true);
        enc.setSubmitterID(owner);
        enc.setEncounterNumber(id + "-" + owner);
        return enc;
    }

    private static MarkedIndividual profile(Shepherd db, String id, String owner, String... others) {
        MarkedIndividual animal = new MarkedIndividual(id, encounter(id, owner));
        animal.setId(id);
        animal.setSkipAutoIndexing(true);
        for (String other : others) animal.addEncounter(encounter(id, other));
        db.getPM().makePersistent(animal);
        return animal;
    }

    @Test void relationshipWritesOnEitherProfileRequireEditGrantsOnBoth() {
        Shepherd db = new Shepherd(CTX, properties());
        try {
            db.beginDBTransaction();
            profile(db, "alice", "alice");
            profile(db, "bob", "bob", "private-owner");
            profile(db, "private-owner", "private-owner");
            Collaboration grant = new Collaboration("alice", "bob");
            grant.setState(Collaboration.STATE_EDIT_PRIV);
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
            when(request.getParameter("section")).thenReturn("relationshipAccess");
            db.beginDBTransaction();
            when(request.getParameter("id")).thenReturn("alice");
            when(request.getParameter("partnerId")).thenReturn("bob");
            assertTrue(detail.process(request, db, alice, null).getBoolean("partnerEditable"));
            // A check from a previous request cannot authorize a write after an owner revokes editing.
            grant.setState(Collaboration.STATE_APPROVED);
            assertTrue(db.commitDBTransactionWithStatus());
            for (String focal : List.of("alice", "bob")) {
                db.beginDBTransaction();
                when(request.getParameter("id")).thenReturn(focal);
                String other = focal.equals("alice") ? "bob" : "alice";
                when(request.getParameter("partnerId")).thenReturn(other);
                JSONObject access = detail.process(request, db, alice, null);
                assertEquals(focal.equals("alice"), access.getBoolean("editable"));
                assertFalse(access.getBoolean("partnerEditable"));
                JSONObject change = new JSONObject().put("operation", "relationship")
                    .put("version", db.getMarkedIndividual(focal).getVersion()).put("partnerId", other);
                JSONObject refusal = detail.process(request, db, alice, change);
                assertEquals(403, refusal.getInt("statusCode"));
                assertEquals(focal.equals("alice") ? "relationshipPartner" : "relationshipFocal",
                    refusal.getString("error"));
                change.put("relationshipId", id);
                assertEquals(403, detail.process(request, db, alice, change).getInt("statusCode"));
                change.put("remove", true);
                assertEquals(403, detail.process(request, db, alice, change).getInt("statusCode"));
                db.rollbackDBTransaction();
            }
            db.beginDBTransaction();
            assertEquals("family", db.getRelationship(id).getType());
            when(request.getParameter("id")).thenReturn("alice");
            assertEquals(401, detail.process(request, db, null, null).getInt("statusCode"));
            when(request.getParameter("partnerId")).thenReturn("alice");
            assertEquals(400, detail.process(request, db, alice, null).getInt("statusCode"));
            for (String partner : List.of("private-owner", "absent", "bob")) {
                when(request.getParameter("partnerId")).thenReturn(partner);
                JSONObject check = detail.process(request, db, alice, null);
                // No names, contacts or other evidence that a hidden partner exists.
                assertTrue(check.similar(RecordDetail.status(200).put("id", "alice")
                    .put("partnerId", partner).put("editable", true).put("partnerEditable", false)));
            }
            when(request.getParameter("id")).thenReturn("private-owner");
            JSONObject hidden = new JSONObject().put("operation", "relationship").put("partnerId", "alice");
            assertTrue(detail.process(request, db, alice, hidden)
                .similar(RecordDetail.status(403).put("error", "relationshipFocal")));
            grant.setState(Collaboration.STATE_EDIT_PRIV);
            assertTrue(db.commitDBTransactionWithStatus());
            db.beginDBTransaction();
            when(request.getParameter("id")).thenReturn("bob");
            when(request.getParameter("partnerId")).thenReturn("alice");
            JSONObject allowed = detail.process(request, db, alice, null);
            assertTrue(allowed.getBoolean("editable"));
            assertTrue(allowed.getBoolean("partnerEditable"));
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

    @Test void notesAndUnitRefusalsAreDistinctFromPartnerAccess() {
        Shepherd db = new Shepherd(CTX, properties());
        try {
            db.beginDBTransaction();
            MarkedIndividual one = profile(db, "one-editable", "researcher");
            MarkedIndividual two = profile(db, "partly-editable", "researcher", "other-owner");
            Relationship rel = new Relationship("family", one, two);
            rel.setRelatedComments("protected");
            db.getPM().makePersistent(rel);
            String id = MarkedIndividualInfo.relationshipDatastoreId(rel);
            SocialUnit unit = new SocialUnit("hidden");
            unit.addMember(new Membership(profile(db, "private-member", "other-owner")));
            db.getPM().makePersistent(unit);
            assertTrue(db.commitDBTransactionWithStatus());

            db.beginDBTransaction();
            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.isUserInRole("researcher")).thenReturn(true);
            when(request.getParameter("id")).thenReturn(one.getId());
            User viewer = new User("researcher", "pw", "salt");
            IndividualDetail detail = new IndividualDetail();
            JSONObject edit = new JSONObject().put("operation", "relationship").put("relationshipId", id)
                .put("partnerId", two.getId()).put("version", one.getVersion()).put("remove", true);
            JSONObject notesDenied = RecordDetail.status(403).put("error", "relationshipNotes");
            assertTrue(detail.process(request, db, viewer, edit).similar(notesDenied));
            edit.put("remove", false).put("type", "family").put("direction", "both")
                .put("start", "").put("end", "")
                .put("descriptor", "").put("partnerDescriptor", "").put("role", "").put("partnerRole", "")
                .put("group", "").put("comments", "");
            assertTrue(detail.process(request, db, viewer, edit).similar(notesDenied));
            edit.remove("comments");
            edit.put("group", "hidden");
            assertTrue(detail.process(request, db, viewer, edit)
                .similar(RecordDetail.status(403).put("error", "relationshipUnit")));
            assertEquals("protected", db.getRelationship(id).getRelatedComments());
        } finally {
            db.rollbackAndClose();
        }
    }
}
