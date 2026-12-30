package org.ecocean.servlet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.Encounter;
import org.ecocean.Project;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/**
 * Removing encounters through ProjectUpdate (#1531): the project owner can remove any encounter of
 * the project, its other users only the ones they have access to.
 */
class ProjectUpdateRemoveEncounterTest {
    private final User owner = user("owner");
    private final User member = user("member");
    private final User outsider = user("outsider");
    private Project project;
    private Encounter inProject;
    private Encounter elsewhere;

    private static User user(String name) {
        User user = mock(User.class);

        when(user.getId()).thenReturn(name + "-uuid");
        when(user.getUsername()).thenReturn(name);
        return user;
    }

    private static Encounter encounter(String id) {
        Encounter enc = new Encounter();

        enc.setId(id);
        enc.setSubmitterID("someone-else");
        return enc;
    }

    @BeforeEach void setUp() {
        inProject = encounter("in-project");
        elsewhere = encounter("elsewhere");
        project = new Project("PRJ");
        project.setOwner(owner);
        project.addUser(member);
        project.addEncounter(inProject);
    }

    // hasAccess: what the per-encounter check says about the caller
    private void remove(User caller, boolean hasAccess, String encounterId) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);

        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
        when(request.getReader()).thenReturn(new BufferedReader(new StringReader(
            "{\"projects\":[{\"id\":\"" + project.getId() + "\",\"encountersToRemove\":[\"" +
            encounterId + "\"]}]}")));
        try (MockedConstruction<Shepherd> sh = mockConstruction(Shepherd.class, (mock, ctx) -> {
                 when(mock.getProject(project.getId())).thenReturn(project);
                 when(mock.getUser(any(HttpServletRequest.class))).thenReturn(caller);
                 when(mock.getEncounter("in-project")).thenReturn(inProject);
                 when(mock.getEncounter("elsewhere")).thenReturn(elsewhere);
             });
             MockedStatic<ServletUtilities> util = mockStatic(ServletUtilities.class,
                 CALLS_REAL_METHODS)) {
            util.when(() -> ServletUtilities.isUserAuthorizedForEncounter(any(Encounter.class),
                any(HttpServletRequest.class))).thenReturn(hasAccess);
            new ProjectUpdate().doPost(request, response);
        }
    }

    @Test void theOwnerRemovesAnEncounterTheyCannotEdit() throws Exception {
        remove(owner, false, "in-project");
        assertTrue(project.getEncounters().isEmpty());
        assertTrue(inProject.getRComments().contains("removed this encounter from Project"));
    }

    @Test void anEncounterSentTwiceIsRemovedOnce() throws Exception {
        remove(owner, false, "in-project\",\"in-project");
        assertTrue(project.getEncounters().isEmpty());
        assertEquals(2, inProject.getRComments().split("removed this encounter", -1).length,
            "one comment");
    }

    @Test void theOwnerCannotTouchAnEncounterOutsideTheProject() throws Exception {
        remove(owner, false, "elsewhere");
        assertEquals(List.of(inProject), project.getEncounters());
        assertEquals("None", elsewhere.getRComments(), "nothing is written on it");
    }

    @Test void aMemberRemovesOnlyEncountersTheyHaveAccessTo() throws Exception {
        remove(member, false, "in-project");
        assertEquals(List.of(inProject), project.getEncounters());
        remove(member, true, "in-project");
        assertTrue(project.getEncounters().isEmpty());
    }

    @Test void someoneOutsideTheProjectRemovesNothing() throws Exception {
        remove(outsider, true, "in-project");
        assertEquals(List.of(inProject), project.getEncounters());
    }
}
