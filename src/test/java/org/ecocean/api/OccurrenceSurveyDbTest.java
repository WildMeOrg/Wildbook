package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.ecocean.CommonConfiguration;
import org.ecocean.Occurrence;
import org.ecocean.Survey;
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

    @Test void importedTrackAppearsAndMovingItPersistsBothSidesOfTheJoin() {
        CommonConfiguration.initialize(CTX, new Properties());
        TestPMFUtil.closePMF(CTX);
        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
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
}
