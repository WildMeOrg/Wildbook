package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import javax.servlet.http.HttpServletRequest;

import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.Occurrence;
import org.ecocean.OpenSearch;
import org.ecocean.Survey;
import org.ecocean.User;
import org.ecocean.movement.SurveyTrack;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** An ordinary ArrayList does not reproduce the behavior of a JDO-managed track. */
@Testcontainers
class OccurrenceSurveyDbTest {
    @Container static final PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine");
    static final String CTX = "context0";

    @AfterAll static void close() {
        TestPMFUtil.closePMF(CTX);
    }

    private static Properties database(Properties site) {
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

    @Test void importedTrackAppearsAndMovingItPersistsBothSidesOfTheJoin() {
        Properties props = database(new Properties());
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            Survey survey = new Survey();
            survey.setID("survey");
            SurveyTrack first = new SurveyTrack();
            first.setID("first");
            SurveyTrack second = new SurveyTrack();
            second.setID("second");
            survey.addSurveyTrack(first);
            survey.addSurveyTrack(second);
            // This test reopens the PMF to check the stored joins. An indexer
            // opening a background PM during closePMF can deadlock DataNucleus.
            Occurrence moving = new Occurrence("moving");
            Occurrence staying = new Occurrence("staying");
            moving.setSkipAutoIndexing(true);
            staying.setSkipAutoIndexing(true);
            first.setOccurrences(new ArrayList<>(List.of(moving, staying)));
            db.getPM().makePersistent(survey);
            assertTrue(db.commitDBTransactionWithStatus());
        } finally {
            db.rollbackAndClose();
        }
        db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            Occurrence occ = db.getOccurrence("moving");
            occ.setSkipAutoIndexing(true);
            JSONObject links = new JSONObject();
            OccurrenceDetail.surveyLinks(links, occ, db);
            assertEquals("first", links.getString("surveyTrackId"));
            assertEquals("survey", links.getString("surveyId"));
            assertNull(occ.getCorrespondingSurveyTrackID());
            assertNull(occ.getCorrespondingSurveyID());
            OccurrenceDetail.updateSurvey(occ,
                new JSONObject().put("surveyId", "").put("surveyTrackId", "second"), db);
            assertTrue(db.commitDBTransactionWithStatus());
        } finally {
            db.rollbackAndClose();
        }
        // Reopen with a fresh persistence manager and no second-level cache.
        TestPMFUtil.closePMF(CTX);
        db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            Occurrence occ = db.getOccurrence("moving");
            assertEquals("survey", occ.getCorrespondingSurveyID());
            assertEquals("second", occ.getCorrespondingSurveyTrackID());
            assertTrue(db.getSurveyTrack("second").hasOccurrence(occ));
            SurveyTrack first = db.getSurveyTrack("first");
            assertFalse(first.hasOccurrence(occ));
            assertTrue(first.hasOccurrence(db.getOccurrence("staying")));
        } finally {
            db.rollbackAndClose();
        }
    }

    @Test void reassignmentAndUnlinkingOnAnotherServerRevokeAccessBeforeIndexRefresh() throws Exception {
        Properties site = new Properties();
        site.setProperty("collaborationSecurityEnabled", "true");
        Properties props = database(site);
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            Occurrence occ = new Occurrence("access-check");
            occ.setSubmitterID("owner");
            occ.addObservation(new org.ecocean.Observation("Weather", "Dry", occ, occ.getId()));
            occ.setSkipAutoIndexing(true);
            for (String id : List.of("transferred", "retained")) {
                Encounter enc = new Encounter();
                enc.setCatalogNumber(id);
                enc.setSubmitterID("owner");
                enc.setSkipAutoIndexing(true);
                occ.addEncounterAndUpdateIt(enc);
            }
            db.getPM().makePersistent(occ);
            assertTrue(db.commitDBTransactionWithStatus());
        } finally {
            db.rollbackAndClose();
        }

        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getUserPrincipal()).thenReturn(() -> "owner");
        when(request.getRemoteUser()).thenReturn("owner");
        when(request.isUserInRole("researcher")).thenReturn(true);
        when(request.getParameter("number")).thenReturn("access-check");
        User viewer = mock(User.class);
        when(viewer.getUsername()).thenReturn("owner");

        // Keep the PMF warm. Do not advance either modification timestamp.
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
            var update = connection.createStatement();
            var config = mockStatic(CommonConfiguration.class, CALLS_REAL_METHODS);
            var search = mockConstruction(OpenSearch.class, (mock, ctx) ->
                when(mock.getRestResponse(any())).thenReturn("{\"hits\":{\"hits\":[]}}"))) {
            config.when(() -> CommonConfiguration.loadProps(request)).thenReturn(site);
            config.when(() -> CommonConfiguration.isCatalogEditable(CTX)).thenReturn(true);
            JSONObject full = process(props, request, viewer, null);
            assertEquals(2, full.getJSONArray("encounters").length());
            assertFalse(full.getBoolean("partial"));
            assertEquals(1, update.executeUpdate("UPDATE \"OBSERVATION\" SET \"VALUE\" = 'Rain' " +
                "WHERE \"PARENTOBJECTID\" = 'access-check' AND \"NAME\" = 'Weather'"));
            JSONObject current = process(props, request, viewer, null);
            assertEquals(full.getLong("version"), current.getLong("version"));
            assertEquals("Rain", current.getJSONArray("properties").getJSONObject(0).getString("value"));
            JSONObject correction = new JSONObject().put("operation", "property")
                .put("name", "Weather").put("value", "Wind")
                .put("version", full.getLong("version")).put("legacyRevision", full.optString("legacyRevision"))
                .put("propertyRevision", full.getString("propertyRevision"));
            assertEquals(409, process(props, request, viewer, correction).getInt("statusCode"));
            correction.put("propertyRevision", current.getString("propertyRevision"));
            assertEquals(200, process(props, request, viewer, correction).getInt("statusCode"));
            assertEquals(1, update.executeUpdate("UPDATE \"ENCOUNTER\" SET \"SUBMITTERID\" = 'other' " +
                "WHERE \"CATALOGNUMBER\" = 'transferred'"));
            JSONObject partial = process(props, request, viewer, null);
            assertTrue(partial.getBoolean("partial"));
            assertEquals(1, partial.getJSONArray("encounters").length());
            assertEquals("retained", partial.getJSONArray("encounters").getJSONObject(0).getString("id"));
            JSONObject edit = new JSONObject().put("version", full.getLong("version")).put("operation", "survey");
            assertEquals(403, process(props, request, viewer, edit).getInt("statusCode"));

            // A location role grants access independently of ownership.
            when(request.isUserInRole("covered-site")).thenReturn(true);
            assertEquals(1, update.executeUpdate("UPDATE \"ENCOUNTER\" SET \"LOCATIONID\" = 'covered-site' " +
                "WHERE \"CATALOGNUMBER\" = 'transferred'"));
            assertFalse(process(props, request, viewer, null).getBoolean("partial"));
            assertEquals(1, update.executeUpdate("UPDATE \"ENCOUNTER\" SET \"LOCATIONID\" = NULL " +
                "WHERE \"CATALOGNUMBER\" = 'transferred'"));
            assertTrue(process(props, request, viewer, null).getBoolean("partial"));

            assertEquals(1, update.executeUpdate("DELETE FROM \"OCCURRENCE_ENCOUNTERS\" " +
                "WHERE \"OCCURRENCEID_OID\" = 'access-check' AND \"CATALOGNUMBER_EID\" = 'retained'"));
            JSONObject overview = process(props, request, viewer, null);
            assertEquals(0, overview.getJSONArray("encounters").length());
            assertFalse(overview.getBoolean("editable"));
            // Legacy setters only store the day. A second write on another server
            // that same day must invalidate both warm reads and the original draft.
            assertEquals(1, update.executeUpdate("UPDATE \"ENCOUNTER\" SET \"SUBMITTERID\" = 'owner', " +
                "\"MODIFIED\" = '2021-01-01', \"SEX\" = 'male' WHERE \"CATALOGNUMBER\" = 'transferred'"));
            JSONObject first = process(props, request, viewer, null);
            JSONObject firstRow = first.getJSONArray("encounters").getJSONObject(0);
            assertEquals("male", firstRow.getString("sex"));
            assertEquals(1, update.executeUpdate("UPDATE \"ENCOUNTER\" SET \"SEX\" = 'female' " +
                "WHERE \"CATALOGNUMBER\" = 'transferred'"));
            JSONObject second = process(props, request, viewer, null);
            assertEquals("female", second.getJSONArray("encounters").getJSONObject(0).getString("sex"));
            assertNotEquals(first.getString("legacyRevision"), second.getString("legacyRevision"));
            edit = new JSONObject().put("operation", "date").put("date", "1999")
                .put("encounterId", "transferred").put("encounterVersion", firstRow.getLong("version"))
                .put("version", first.getLong("version")).put("legacyRevision", first.getString("legacyRevision"));
            assertEquals(409, process(props, request, viewer, edit).getInt("statusCode"));

            assertEquals(1, update.executeUpdate("DELETE FROM \"OCCURRENCE_ENCOUNTERS\" " +
                "WHERE \"OCCURRENCEID_OID\" = 'access-check'"));
            assertTrue(process(props, request, viewer, null).getBoolean("editable"));
            assertEquals(1, update.executeUpdate("UPDATE \"OCCURRENCE\" SET \"SUBMITTERID\" = 'other' " +
                "WHERE \"OCCURRENCEID\" = 'access-check'"));
            assertEquals(403, process(props, request, viewer, null).getInt("statusCode"));
        }
    }

    private static JSONObject process(Properties props, HttpServletRequest request, User viewer, JSONObject edit) {
        Shepherd db = new Shepherd(CTX, props);
        try {
            db.beginDBTransaction();
            return new OccurrenceDetail().process(request, db, viewer, edit);
        } finally {
            db.rollbackAndClose();
        }
    }
}
