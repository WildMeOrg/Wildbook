package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.Occurrence;
import org.ecocean.OpenSearch;
import org.ecocean.Survey;
import org.ecocean.User;
import org.ecocean.movement.SurveyTrack;
import org.ecocean.security.Collaboration;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

class OccurrenceDetailTest {
    final HttpServletRequest request = mock(HttpServletRequest.class);
    final Shepherd db = mock(Shepherd.class);
    final javax.jdo.PersistenceManager pm = mock(javax.jdo.PersistenceManager.class);
    final User viewer = mock(User.class);
    final Occurrence occ = spy(new Occurrence("sighting"));
    final OccurrenceDetail api = new OccurrenceDetail();

    @BeforeEach void setup() {
        when(request.getUserPrincipal()).thenReturn(() -> "owner");
        when(request.isUserInRole("researcher")).thenReturn(true);
        when(request.getRemoteUser()).thenReturn("owner");
        when(viewer.getUsername()).thenReturn("owner");
        when(db.getPM()).thenReturn(pm);
        javax.jdo.Query lookup = mock(javax.jdo.Query.class);
        when(lookup.executeWithArray(any(Object[].class))).thenReturn(List.of());
        when(pm.newQuery(eq("javax.jdo.query.SQL"), anyString())).thenReturn(lookup);
        javax.jdo.Query tracks = mock(javax.jdo.Query.class);
        when(pm.newQuery(SurveyTrack.class, "occurrences.contains(:occ)")).thenReturn(tracks);
        when(tracks.execute(occ)).thenReturn(List.of());
        when(db.getContext()).thenReturn("context0");
        when(request.getParameter("number")).thenReturn("sighting");
        when(db.getOccurrence("sighting")).thenReturn(occ);
    }

    @Test void roleAndIdentifierChecksPrecedeDataLoading() {
        assertEquals(401, api.process(request, db, null, null).getInt("statusCode"));
        when(request.isUserInRole("researcher")).thenReturn(false);
        assertEquals(403, api.process(request, db, viewer, null).getInt("statusCode"));
        when(request.isUserInRole("researcher")).thenReturn(true);
        when(request.getParameter("number")).thenReturn(null);
        assertEquals(400, api.process(request, db, viewer, null).getInt("statusCode"));
        verify(db, never()).getOccurrence(anyString());
        when(request.getParameter("number")).thenReturn("absent");
        assertEquals(404, api.process(request, db, viewer, null).getInt("statusCode"));
    }

    @Test void partialAccessScopesRowsMediaSpeciesAndSurveyEdits() {
        Encounter allowed = mock(Encounter.class);
        when(allowed.getId()).thenReturn("allowed");
        when(allowed.getDate()).thenReturn("2016");
        when(allowed.getYear()).thenReturn(2016);
        when(allowed.getTaxonomyString()).thenReturn("Orcinus orca");
        Encounter hidden = mock(Encounter.class);
        when(hidden.getId()).thenReturn("hidden");
        when(allowed.getSubmitterID()).thenReturn("owner");
        when(hidden.getSubmitterID()).thenReturn("private");
        occ.setEncounters(new ArrayList<>(List.of(allowed, hidden)));
        occ.setComments("Sensitive reference");
        occ.setDecimalLatitude(14.123);
        occ.setGroupComposition("Restricted group");
        javax.jdo.Query grants = mock(javax.jdo.Query.class);
        when(pm.newQuery(eq(Collaboration.class), anyString())).thenReturn(grants);
        when(grants.execute("owner")).thenReturn(List.of());
        try (MockedStatic<CommonConfiguration> config = mockStatic(CommonConfiguration.class);
             MockedConstruction<OpenSearch> os = mockConstruction(OpenSearch.class, (mock, ctx) ->
                 when(mock.getRestResponse(any())).thenReturn("{\"hits\":{\"hits\":[]}}"))) {
            config.when(() -> CommonConfiguration.isCatalogEditable("context0")).thenReturn(true);
            config.when(() -> CommonConfiguration.getProperty("collaborationSecurityEnabled", "context0"))
                .thenReturn("true");
            JSONObject result = api.process(request, db, viewer, null);
            assertTrue(result.getBoolean("partial"));
            assertFalse(result.getBoolean("editable"));
            assertTrue(result.getBoolean("detailsRestricted"));
            assertFalse(result.has("latitude"));
            assertFalse(result.has("groupComposition"));
            assertFalse(result.has("comments"));
            assertFalse(result.toString().contains("Sensitive reference"));
            assertEquals(1, result.getJSONArray("encounters").length());
            assertEquals("Orcinus orca", result.getJSONArray("species").getJSONObject(0).getString("name"));
            assertFalse(result.toString().contains("hidden"));
            verify(hidden, never()).getMedia();
            JSONObject update = new JSONObject().put("version", occ.getVersion()).put("operation", "survey");
            assertEquals(403, api.process(request, db, viewer, update).getInt("statusCode"));
            assertEquals(403, api.process(request, db, viewer, update.put("operation", "position"))
                .getInt("statusCode"));
            occ.setSubmitterID("owner");
            result = api.process(request, db, viewer, null);
            assertTrue(result.getBoolean("editable"));
            assertFalse(result.getBoolean("detailsRestricted"));
            assertEquals(14.123, result.getDouble("latitude"));
            assertEquals("Sensitive reference", result.getString("comments"));
            assertFalse(result.getBoolean("dateEditable"));
            assertEquals(403, api.process(request, db, viewer, update.put("operation", "date"))
                .getInt("statusCode"));
            occ.setSubmitterID("private");
            when(allowed.getSubmitterID()).thenReturn("peer");
            assertEquals(403, api.process(request, db, viewer, null).getInt("statusCode"));
            when(grants.execute("owner")).thenReturn(
                List.<Object[]>of(new Object[] { "owner", "peer", Collaboration.STATE_APPROVED }));
            assertTrue(api.process(request, db, viewer, null).getBoolean("partial"));
            assertEquals(403, api.process(request, db, viewer, update.put("operation","property"))
                .getInt("statusCode"));
        }
    }

    @Test void emptyUnownedSightingIsRestrictedAndDuplicatePropertyWritesAreAmbiguous() {
        occ.addObservation(new org.ecocean.Observation("Weather", "Dry", occ, occ.getId()));
        occ.getObservationArrayList().add(new org.ecocean.Observation("Weather", "Wet", occ, occ.getId()));
        try (MockedStatic<CommonConfiguration> config = mockStatic(CommonConfiguration.class)) {
            config.when(() -> CommonConfiguration.isCatalogEditable("context0")).thenReturn(true);
            for (String enabled : List.of("true", "false")) {
                config.when(() -> CommonConfiguration.getProperty("collaborationSecurityEnabled", "context0"))
                    .thenReturn(enabled);
                assertEquals(403, api.process(request, db, viewer, null).getInt("statusCode"));
            }
            when(request.isUserInRole("admin")).thenReturn(true);
            JSONObject data = api.process(request, db, viewer, null);
            assertTrue(data.getBoolean("editable"));
            JSONObject edit = new JSONObject().put("operation","property").put("name","WEATHER")
                .put("version",data.getLong("version")).put("propertyRevision",data.getString("propertyRevision"));
            for (String value : List.of("New", ""))
                assertEquals("duplicate", api.process(request, db, viewer, edit.put("value",value)).getString("error"));
            assertEquals("Dry", occ.getObservationArrayList().get(0).getValue());
            assertEquals("Wet", occ.getObservationArrayList().get(1).getValue());
        }
    }

    @Test void patchRouteChecksVersionAndCommitsOnlyValidWrites() throws Exception {
        when(request.getMethod()).thenReturn("PATCH");
        when(request.getContextPath()).thenReturn("");
        when(request.getRequestURI()).thenReturn("/api/v3/occurrences/info/detail");
        when(request.getContentType()).thenReturn("application/json");
        when(request.isUserInRole("admin")).thenReturn(true);
        JSONObject edit = new JSONObject().put("version", -1).put("operation", "property")
            .put("name", "Weather").put("value", "Cloudy");
        try (MockedConstruction<Shepherd> shepherds = mockConstruction(Shepherd.class, (sh, context) -> {
            when(sh.getPM()).thenReturn(pm);
            when(sh.getContext()).thenReturn("context0");
            when(sh.getUser(request)).thenReturn(viewer);
            when(sh.getOccurrence("sighting")).thenReturn(occ);
            when(sh.commitDBTransactionWithStatus()).thenReturn(true);
        }); MockedStatic<CommonConfiguration> config = mockStatic(CommonConfiguration.class)) {
            config.when(() -> CommonConfiguration.isCatalogEditable("context0")).thenReturn(true);
            for (int status : List.of(409, 200)) {
                HttpServletResponse response = mock(HttpServletResponse.class);
                when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
                when(request.getReader()).thenReturn(new BufferedReader(new StringReader(edit.toString())));
                new BaseObject().doPatch(request, response);
                verify(response).setStatus(status);
                verify(response).setHeader("Cache-Control", "private, no-store");
                edit.put("version", occ.getVersion());
            }
            verify(shepherds.constructed().get(0), never()).commitDBTransactionWithStatus();
            verify(shepherds.constructed().get(1)).commitDBTransactionWithStatus();
            for (Shepherd sh : shepherds.constructed()) verify(sh).rollbackAndClose();
            assertEquals("Cloudy", occ.getObservationByName("weather").getValue());
        }
    }

    @Test void dateRequiresTheSameSoleMemberAndBothCurrentVersions() {
        when(request.isUserInRole("admin")).thenReturn(true);
        Encounter enc = new Encounter();
        enc.setCatalogNumber("one");
        enc.setYear(2012);
        occ.addEncounterAndUpdateIt(enc);
        JSONObject edit = new JSONObject().put("operation", "date").put("encounterId", "one")
            .put("date", "2020-04").put("verbatimEventDate", "After the storm")
            .put("version", occ.getVersion()).put("encounterVersion", enc.getVersion());
        try (MockedStatic<CommonConfiguration> config = mockStatic(CommonConfiguration.class)) {
            config.when(() -> CommonConfiguration.isCatalogEditable("context0")).thenReturn(true);
            assertEquals(409, api.process(request, db, viewer, edit.put("encounterId", "different"))
                .getInt("statusCode"));
            edit.put("encounterId", "one").put("encounterVersion", enc.getVersion() - 1);
            assertEquals(409, api.process(request, db, viewer, edit).getInt("statusCode"));
            assertEquals(2012, enc.getYear());
            edit.put("encounterVersion", enc.getVersion());
            assertEquals(200, api.process(request, db, viewer, edit).getInt("statusCode"));
            assertEquals("2020-04", enc.getDate());
            assertFalse(occ.getCommentsExport().contains("After the storm"));
            assertTrue(enc.getVersion() > edit.getLong("encounterVersion"));
            assertEquals(409, api.process(request, db, viewer, edit).getInt("statusCode"));
            Encounter second = new Encounter();
            second.setCatalogNumber("two");
            occ.addEncounterAndUpdateIt(second);
            edit.put("version", occ.getVersion()).put("encounterVersion", enc.getVersion());
            assertEquals(409, api.process(request, db, viewer, edit).getInt("statusCode"));
        }
    }

    @Test void positionValidationRejectsIncompleteAndInvalidCoordinatesBeforeMutating() {
        JSONObject edit = new JSONObject().put("latitude","0").put("longitude","0")
            .put("bearing","90").put("distance","0");
        OccurrenceDetail.updatePosition(occ, edit);
        assertEquals(0.0, occ.getDecimalLatitude());
        for (String invalid : List.of("NaN", "Infinity", "", "-91")) {
            edit.put("latitude", invalid);
            assertThrows(IllegalArgumentException.class, () -> OccurrenceDetail.updatePosition(occ, edit));
            assertEquals(0.0, occ.getDecimalLatitude());
        }
    }

    @Test void trackMoveValidatesSurveyAndMaintainsBothDirections() {
        Survey survey = new Survey();
        SurveyTrack first = new SurveyTrack();
        first.setID("first");
        SurveyTrack second = new SurveyTrack();
        second.setID("second");
        survey.addSurveyTrack(first);
        first.setOccurrences(new ArrayList<>(List.of(occ)));
        assertNull(occ.getCorrespondingSurveyTrackID());
        javax.jdo.Query query = mock(javax.jdo.Query.class);
        when(pm.newQuery(SurveyTrack.class, "occurrences.contains(:occ)")).thenReturn(query);
        when(query.execute(occ)).thenReturn(List.of(first));
        when(db.getSurvey("s")).thenReturn(survey);
        when(db.getSurveyTrack("first")).thenReturn(first);
        when(db.getSurveyTrack("second")).thenReturn(second);
        JSONObject edit = new JSONObject().put("surveyId", "s").put("surveyTrackId", "second");
        assertThrows(IllegalArgumentException.class, () -> OccurrenceDetail.updateSurvey(occ, edit, db));
        assertTrue(first.hasOccurrence(occ));
        survey.addSurveyTrack(second);
        assertThrows(IllegalArgumentException.class, () -> OccurrenceDetail.updateSurvey(occ,
            new JSONObject().put("surveyId", "s").put("surveyTrackId", ""), db));
        javax.jdo.Query parent = mock(javax.jdo.Query.class);
        when(pm.newQuery(Survey.class, "surveyTracks.contains(:track)")).thenReturn(parent);
        survey.setID("s");
        when(parent.execute(second)).thenReturn(List.of(survey));
        edit.put("surveyId", "");
        OccurrenceDetail.updateSurvey(occ, edit, db);
        assertTrue(second.hasOccurrence(occ));
        assertFalse(first.hasOccurrence(occ));
        assertEquals("s", occ.getCorrespondingSurveyID());
    }
}
