package org.ecocean.servlet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.Encounter;
import org.ecocean.Project;
import org.ecocean.User;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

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
}
