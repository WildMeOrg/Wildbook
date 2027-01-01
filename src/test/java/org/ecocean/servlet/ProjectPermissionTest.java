package org.ecocean.servlet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.MultiValue;
import org.ecocean.Project;
import org.ecocean.User;
import org.ecocean.security.Collaboration;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/**
 * ProjectGet only returns projects the caller takes part in (or all of them to an admin).
 */
class ProjectPermissionTest {
    private HttpServletRequest request;
    private HttpServletResponse response;
    private StringWriter body;
    private User bob;
    private Project project;
    private Encounter enc;

    @BeforeEach void setUp() throws Exception {
        request = mock(HttpServletRequest.class);
        response = mock(HttpServletResponse.class);
        body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        bob = mock(User.class);
        project = mock(Project.class);
        when(project.getEncounters()).thenReturn(new ArrayList<Encounter>());
        when(project.asJSONObject()).thenReturn(new JSONObject().put("id", "p1"));
        when(project.asJSONObjectWithEncounterMetadata(any(Shepherd.class), any(
            HttpServletRequest.class))).thenReturn(new JSONObject().put("id", "p1"));
        enc = mock(Encounter.class);
    }

    private void payload(String json) throws Exception {
        when(request.getReader()).thenReturn(new BufferedReader(new StringReader(json)));
    }

    private void bobTakesPart(boolean yes) {
        List<User> users = new ArrayList<User>();
        users.add(mock(User.class));
        if (yes) users.add(bob);
        when(project.getUsers()).thenReturn(users);
    }

    private MockedConstruction<Shepherd> shepherds() {
        return mockConstruction(Shepherd.class, (mock, ctx) -> {
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(bob);
            when(mock.getProjectByProjectIdPrefix("PRJ")).thenReturn(project);
            when(mock.getProject("p1")).thenReturn(project);
            when(mock.getEncounter("enc-1")).thenReturn(enc);
            when(mock.getAllProjectsForEncounter(enc)).thenReturn(
                new ArrayList<Project>(List.of(project)));
        });
    }

    private JSONObject json() {
        String out = body.toString().trim();
        return new JSONObject(out.substring(0, out.indexOf('\n') > 0 ? out.indexOf('\n') : out.length()));
    }

    @Test void projectGetByIdHidesAProjectFromANonParticipant() throws Exception {
        payload("{\"projectUUID\":\"p1\",\"getEncounterMetadata\":\"true\"}");
        bobTakesPart(false);
        try (MockedConstruction<Shepherd> sh = shepherds()) {
            new ProjectGet().doPost(request, response);
        }
        assertEquals(0, json().getJSONArray("projects").length());
    }

    @Test void projectGetByIdShowsAProjectToAParticipant() throws Exception {
        payload("{\"projectUUID\":\"p1\",\"getEncounterMetadata\":\"true\"}");
        bobTakesPart(true);
        try (MockedConstruction<Shepherd> sh = shepherds()) {
            new ProjectGet().doPost(request, response);
        }
        assertEquals(1, json().getJSONArray("projects").length());
    }

    @Test void projectGetByEncounterHidesAProjectFromANonParticipant() throws Exception {
        payload("{\"encounterId\":\"enc-1\"}");
        bobTakesPart(false);
        try (MockedConstruction<Shepherd> sh = shepherds()) {
            new ProjectGet().doPost(request, response);
        }
        assertEquals(0, json().getJSONArray("projects").length());
    }

    @Test void projectGetNextIdNeedsParticipation() throws Exception {
        payload("{\"action\":\"getNextIdForProject\",\"projectIdPrefix\":\"PRJ\"}");
        when(project.getNextIncrementalIndividualId()).thenReturn("PRJ-7");
        bobTakesPart(false);
        try (MockedConstruction<Shepherd> sh = shepherds()) {
            new ProjectGet().doPost(request, response);
        }
        assertFalse(json().has("nextId"));
    }

    @Test void adminSeesEveryProject() {
        bobTakesPart(false);
        assertTrue(ProjectGet.canUserViewProject(project, bob, true));
        assertFalse(ProjectGet.canUserViewProject(project, bob, false));
        assertFalse(ProjectGet.canUserViewProject(project, null, true));
    }

    private MarkedIndividual named(String... keysAndNames) {
        MultiValue names = new MultiValue();
        for (int i = 0; i < keysAndNames.length; i += 2) {
            names.addValuesByKey(keysAndNames[i], keysAndNames[i + 1]);
        }
        MarkedIndividual indiv = mock(MarkedIndividual.class);
        when(indiv.getNameKeys()).thenReturn(names.getKeyList());
        when(indiv.getNamesList(any())).thenAnswer(a -> names.getValuesAsList(a.getArgument(0)));
        return indiv;
    }

    // "Alternate ID" is a name both have too, but no project
    private List<MarkedIndividual> pair() {
        return List.of(named("PRJ", "PRJ-1", "Alternate ID", "a"),
                named("Alternate ID", "b", "PRJ", "PRJ-2"));
    }

    @Test void hiddenConflictNeedsTwoIdsInAProjectTheUserCannotSee() {
        Shepherd sh = mock(Shepherd.class);
        when(sh.getProjectsByPrefixes(any())).thenAnswer(a ->
            ((Collection)a.getArgument(0)).contains("PRJ") ? List.of(project) : List.of());
        bobTakesPart(false);
        assertTrue(ProjectGet.hasHiddenProjectConflict(pair(), bob, false, sh));
        assertFalse(ProjectGet.hasHiddenProjectConflict(pair(), bob, true, sh));
        assertTrue(ProjectGet.hasHiddenProjectConflict(pair(), null, true, sh)); // as the page does
        // a blank first ID does not hide the one after it
        assertTrue(ProjectGet.hasHiddenProjectConflict(List.of(named("PRJ", "", "PRJ", "PRJ-1"),
            named("PRJ", "PRJ-2")), bob, false, sh));
        assertFalse(ProjectGet.hasHiddenProjectConflict(List.of(named("PRJ", "PRJ-1"),
            named("Alternate ID", "b")), bob, false, sh));
        assertFalse(ProjectGet.hasHiddenProjectConflict(List.of(named("Alternate ID", "a"),
            named("Alternate ID", "b")), bob, false, sh));
        assertTrue(ProjectGet.hasHiddenProjectConflict(List.of(named("PRJ", "PRJ-1"),
            mock(MarkedIndividual.class), named("PRJ", "PRJ-3")), bob, false, sh));
        bobTakesPart(true);
        assertFalse(ProjectGet.hasHiddenProjectConflict(pair(), bob, false, sh));
    }

    private MockedConstruction<Shepherd> shepherdsFor(List<MarkedIndividual> indivs) {
        when(project.getProjectIdPrefix()).thenReturn("PRJ");
        return mockConstruction(Shepherd.class, (mock, ctx) -> {
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(bob);
            for (int i = 0; i < 2; i++) {
                when(mock.getMarkedIndividual("i" + i)).thenReturn(indivs.get(i));
                when(mock.getMarkedIndividualQuiet("i" + i)).thenReturn(indivs.get(i));
            }
            when(mock.getProjectsByPrefixes(any())).thenAnswer(a ->
                ((Collection)a.getArgument(0)).contains("PRJ") ? List.of(project) : List.of());
        });
    }

    @Test void projectGetReportsAHiddenConflictWithoutNamingTheProject() throws Exception {
        payload("{\"individualIdsForProj\":[{\"indId\":\"i0\"},{\"indId\":\"i1\"}]}");
        bobTakesPart(false);
        try (MockedConstruction<Shepherd> sh = shepherdsFor(pair())) {
            new ProjectGet().doPost(request, response);
        }
        assertTrue(json().getBoolean("hiddenProjectConflict"));
        assertEquals("[[],[]]", json().getJSONArray("projectByIndividArr").toString());
        assertFalse(body.toString().contains("PRJ"));
    }

    @Test void mergeIsRefusedAndNothingScheduledOnAHiddenConflict() throws Exception {
        when(request.getParameter("id1")).thenReturn("i0");
        when(request.getParameter("id2")).thenReturn("i1");
        when(request.getUserPrincipal()).thenReturn(() -> "bob");
        bobTakesPart(false);
        List<MarkedIndividual> both = pair();
        try (MockedConstruction<Shepherd> sh = shepherdsFor(both)) {
            new MergeIndividual().doPost(request, response);
            Shepherd s = sh.constructed().get(0);
            verify(s).rollbackAndClose();
            verify(s, never()).storeNewScheduledIndividualMerge(any());
            verify(s, never()).commitDBTransaction();
        }
        verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
        verify(both.get(0), never()).mergeAndThrowawayIndividual(any(), any(), any());
        assertFalse(body.toString().contains("PRJ"));
    }

    @Test void aMergeWithNoConflictGoesAhead() throws Exception {
        when(request.getParameter("id1")).thenReturn("i0");
        when(request.getParameter("id2")).thenReturn("i1");
        when(request.getUserPrincipal()).thenReturn(() -> "bob");
        List<MarkedIndividual> two = List.of(mock(MarkedIndividual.class),
            mock(MarkedIndividual.class));
        when(two.get(0).getIndividualID()).thenReturn("i0");
        when(two.get(1).getIndividualID()).thenReturn("i1");
        bobTakesPart(false);
        try (MockedStatic<Collaboration> collab = mockStatic(Collaboration.class);
            MockedConstruction<Shepherd> sh = shepherdsFor(two)) {
            collab.when(() -> Collaboration.canUserFullyEditMarkedIndividual(any(), any()))
                .thenReturn(false);
            new MergeIndividual().doPost(request, response);
            verify(sh.constructed().get(0)).storeNewScheduledIndividualMerge(any());
        }
        verify(response, never()).setStatus(HttpServletResponse.SC_FORBIDDEN);
    }
}
