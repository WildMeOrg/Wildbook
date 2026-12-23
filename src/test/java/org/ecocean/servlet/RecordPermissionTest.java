package org.ecocean.servlet;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.Occurrence;
import org.ecocean.Project;
import org.ecocean.User;
import org.ecocean.genetics.TissueSample;
import org.ecocean.media.MediaAsset;
import org.ecocean.servlet.importer.ImportTask;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.social.Relationship;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.Timeout;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/** Servlets that change a record answer 403, and change nothing, unless the user may edit it. */
@Timeout(60)
class RecordPermissionTest {
    private HttpServletRequest request;
    private HttpServletResponse response;
    private final Encounter enc = mock(Encounter.class);
    private final MarkedIndividual indiv = mock(MarkedIndividual.class);
    private final Occurrence occ = mock(Occurrence.class);
    private final Project project = mock(Project.class);
    private final Relationship rel = mock(Relationship.class);
    private final User bob = mock(User.class);
    private final MarkedIndividual notMine = mock(MarkedIndividual.class);
    private boolean mayEdit = false; // the encounter, individual and occurrence

    @BeforeEach void setUp() throws Exception {
        request = mock(HttpServletRequest.class);
        response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
        when(request.getUserPrincipal()).thenReturn(() -> "bob");
        when(request.getRemoteUser()).thenReturn("bob");
        // every parameter is present; the few read as numbers get one
        when(request.getParameter(anyString())).thenReturn("1");
        when(request.getParameter(startsWith("allele"))).thenReturn(null); // numbered, ends at a gap
        when(request.getParameter("context")).thenReturn("context0");
        when(rel.getMarkedIndividual1()).thenReturn(indiv);
        when(rel.getMarkedIndividual2()).thenReturn(indiv);
    }

    private Shepherd postTo(String servletName) throws Exception {
        clearInvocations(response); // a test may post twice
        try (MockedStatic<ServletUtilities> su = mockStatic(ServletUtilities.class,
                CALLS_REAL_METHODS);
            MockedStatic<CommonConfiguration> cc = mockStatic(CommonConfiguration.class);
            MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class, (mock, ctx) -> {
                when(mock.getContext()).thenReturn("context0");
                when(mock.getUser(any(HttpServletRequest.class))).thenReturn(bob);
                when(mock.isEncounter(any())).thenReturn(true);
                when(mock.isMarkedIndividual(anyString())).thenReturn(true);
                when(mock.isOccurrence(anyString())).thenReturn(true);
                when(mock.isSurvey(anyString())).thenReturn(true);
                when(mock.isTissueSample(any(), any())).thenReturn(true);
                when(mock.getTissueSample(any(), any())).thenReturn(mock(TissueSample.class));
                when(mock.getEncounter(anyString())).thenReturn(enc);
                when(mock.getMarkedIndividual(anyString())).thenReturn(indiv);
                when(mock.getOccurrence(anyString())).thenReturn(occ);
                when(mock.getProjectByProjectIdPrefix(anyString())).thenReturn(project);
                when(mock.getRelationship(anyString())).thenReturn(rel);
            })) {
            su.when(() -> ServletUtilities.getContext(any())).thenReturn("context0");
            su.when(() -> ServletUtilities.isUserAuthorizedForEncounter(any(), any(), any()))
                .thenAnswer(inv -> mayEdit);
            su.when(() -> ServletUtilities.isUserAuthorizedForIndividual(any(), any(), any()))
                .thenAnswer(inv -> mayEdit && (inv.getArgument(0) != notMine));
            su.when(() -> ServletUtilities.isUserAuthorizedForOccurrence(any(), any(), any()))
                .thenAnswer(inv -> mayEdit);
            HttpServlet servlet = (HttpServlet)Class.forName("org.ecocean.servlet." + servletName)
                .getDeclaredConstructor().newInstance();
            java.lang.reflect.Method post = servlet.getClass().getDeclaredMethod("doPost",
                HttpServletRequest.class, HttpServletResponse.class);
            post.setAccessible(true);
            try {
                post.invoke(servlet, request, response);
            } catch (InvocationTargetException ex) {
                throw (Exception)ex.getCause();
            }
            return sh.constructed().get(0);
        }
    }

    private void assertRefused(Shepherd s) {
        verify(response, atLeastOnce()).setStatus(HttpServletResponse.SC_FORBIDDEN);
        verify(s, never()).commitDBTransaction();
        verify(s, never()).updateDBTransaction();
        verify(s, never()).storeNewMarkedIndividual(any());
    }

    @TestFactory Stream<DynamicTest> refusesSomeoneWhoMayNotEditTheRecord() {
        return Stream.of(
        "EncounterSetTissueSample", "EncounterRemoveTissueSample", "TissueSampleSetHaplotype",
        "TissueSampleSetMeasurement", "TissueSampleSetMicrosatelliteMarkers",
        "TissueSampleSetSexAnalysis", "TissueSampleRemoveHaplotype",
        "TissueSampleRemoveBiologicalMeasurement", "TissueSampleRemoveMicrosatelliteMarkers",
        "TissueSampleRemoveSexAnalysis", "EncounterRemoveSpots", "IndividualSetName",
        "IndividualSetAlternateID", "IndividualRemoveDataFile", "IndividualSetSex",
        "IndividualSetYearOfBirth", "IndividualSetYearOfDeath", "IndividualAddEncounter",
        "OccurrenceSetIndividualCount", "OccurrenceSetGroupBehavior",
        "OccurrenceSetLatitudeLongitude", "OccurrenceSetObservation",
        "OccurrenceSetSurveyAndTrack", "RelationshipCreate", "RelationshipDelete"
        ).map(name -> DynamicTest.dynamicTest(name, () -> {
            setUp(); // dynamic tests share one instance: start each from a fresh response
            assertRefused(postTo(name));
            verify(enc, never()).addComments(any());
            verify(indiv, never()).addComments(any());
        }));
    }

    private void body(String json) throws Exception {
        when(request.getReader()).thenReturn(new BufferedReader(new StringReader(json)));
    }

    @Test void refusesProjectNamingWithoutRights() throws Exception {
        body("{\"projectIdPrefix\":\"PRJ\",\"individualId\":\"i1\",\"encounterId\":\"e1\"}");
        assertRefused(postTo("IndividualAddIncrementalProjectId"));
        verify(indiv, never()).addIncrementalProjectId(any());
        body("{\"projectIdPrefix\":\"PRJ\",\"individualId\":\"i1\",\"encounterId\":\"e1\"}");
        assertRefused(postTo("IndividualCreateForProject"));
        verify(project, never()).getNextIncrementalIndividualId();
    }

    // edit rights on the records are not enough: the project has its own participants
    @Test void refusesProjectNamingToNonParticipants() throws Exception {
        mayEdit = true;
        when(project.getUsers()).thenReturn(new java.util.ArrayList<User>());
        body("{\"projectIdPrefix\":\"PRJ\",\"individualId\":\"i1\",\"encounterId\":\"e1\"}");
        assertRefused(postTo("IndividualAddIncrementalProjectId"));
        verify(indiv, never()).addIncrementalProjectId(any());
        body("{\"projectIdPrefix\":\"PRJ\",\"individualId\":\"i1\",\"encounterId\":\"e1\"}");
        assertRefused(postTo("IndividualCreateForProject"));
        verify(project, never()).getNextIncrementalIndividualId();
    }

    // ...and neither is taking part in the project
    @Test void refusesProjectNamingOfARecordAParticipantMayNotEdit() throws Exception {
        when(project.getUsers()).thenReturn(new java.util.ArrayList<User>(List.of(bob)));
        body("{\"projectIdPrefix\":\"PRJ\",\"individualId\":\"i1\",\"encounterId\":\"e1\"}");
        assertRefused(postTo("IndividualAddIncrementalProjectId"));
        body("{\"projectIdPrefix\":\"PRJ\",\"individualId\":\"i1\",\"encounterId\":\"e1\"}");
        assertRefused(postTo("IndividualCreateForProject"));
    }

    @Test void anEditorStillChangesTheRecord() throws Exception {
        mayEdit = true;
        Shepherd s = postTo("OccurrenceSetObservation");
        verify(response, never()).setStatus(HttpServletResponse.SC_FORBIDDEN);
        verify(s, atLeastOnce()).commitDBTransaction();
    }

    @Test void editingARelationshipNeedsRightsOnTheStoredIndividuals() throws Exception {
        mayEdit = true; // on the individuals named in the request
        when(rel.getMarkedIndividual1()).thenReturn(notMine);
        when(rel.getMarkedIndividual2()).thenReturn(notMine);
        assertRefused(postTo("RelationshipCreate"));
        verify(rel, never()).setIndividual1(any());
    }

    @Test void aRelationshipNeedsRightsOnOneOfItsOwnIndividuals() {
        MarkedIndividual mine = mock(MarkedIndividual.class);
        Relationship idsOnly = mock(Relationship.class);
        when(idsOnly.getMarkedIndividualName2()).thenReturn("mine");
        Shepherd sh = mock(Shepherd.class);
        when(sh.getMarkedIndividual("mine")).thenReturn(mine);
        try (MockedStatic<ServletUtilities> su = mockStatic(ServletUtilities.class)) {
            su.when(() -> ServletUtilities.isUserAuthorizedForIndividual(mine, request, sh))
                .thenReturn(true);
            assertFalse(RelationshipDelete.canEdit(rel, request, sh));
            when(rel.getMarkedIndividual2()).thenReturn(mine);
            assertTrue(RelationshipDelete.canEdit(rel, request, sh));
            assertTrue(RelationshipDelete.canEdit(idsOnly, request, sh));
        }
    }

    @Test void refusesAnUploadAttachedToSomeoneElsesEncounter() throws Exception {
        body("{\"MediaAssetCreate\":[{\"attachToEncounter\":{\"id\":\"e1\"}," +
            "\"assets\":[{\"filename\":\"a.jpg\"}]}]}");
        assertRefused(postTo("MediaAssetCreate"));
        verifyNoMoreInteractions(enc);
    }

    @Test void anAssetNeedsOneEditableEncounterUnlessItIsInNone() {
        MediaAsset ma = mock(MediaAsset.class);
        Encounter other = mock(Encounter.class);
        Shepherd sh = mock(Shepherd.class);
        try (MockedStatic<Encounter> encs = mockStatic(Encounter.class);
            MockedStatic<ServletUtilities> su = mockStatic(ServletUtilities.class,
                CALLS_REAL_METHODS)) {
            su.when(() -> ServletUtilities.isUserAuthorizedForEncounter(enc, request, sh))
                .thenReturn(true);
            su.when(() -> ServletUtilities.isUserAuthorizedForEncounter(other, request, sh))
                .thenReturn(false);
            encs.when(() -> Encounter.findAllShowing(ma, sh)).thenReturn(List.of(other, enc));
            assertTrue(ServletUtilities.isUserAuthorizedForMediaAsset(ma, request, sh));
            encs.when(() -> Encounter.findAllShowing(ma, sh)).thenReturn(List.of(other));
            assertFalse(ServletUtilities.isUserAuthorizedForMediaAsset(ma, request, sh));
            encs.when(() -> Encounter.findAllShowing(ma, sh)).thenReturn(List.of());
            assertTrue(ServletUtilities.isUserAuthorizedForMediaAsset(ma, request, sh));
        }
    }

    @Test void anImportIsDeletedByItsCreatorOrAnEditorOfAllOfIt() {
        Shepherd sh = mock(Shepherd.class);
        Encounter other = mock(Encounter.class);
        ImportTask task = mock(ImportTask.class, CALLS_REAL_METHODS);
        org.mockito.Mockito.doReturn(Arrays.asList(enc, other)).when(task).getEncounters();
        org.mockito.Mockito.doReturn(null).when(task).getCreator();
        when(enc.canUserEdit(bob, sh)).thenReturn(true);
        assertFalse(task.canUserDelete(bob, sh));
        when(other.canUserEdit(bob, sh)).thenReturn(true);
        assertTrue(task.canUserDelete(bob, sh));
        when(other.canUserEdit(bob, sh)).thenReturn(false);
        org.mockito.Mockito.doReturn(bob).when(task).getCreator();
        assertTrue(task.canUserDelete(bob, sh));
        assertFalse(task.canUserDelete(null, sh));
        org.mockito.Mockito.doReturn(null).when(task).getCreator();
        org.mockito.Mockito.doReturn(List.of()).when(task).getEncounters();
        assertFalse(task.canUserDelete(bob, sh));
    }
}
