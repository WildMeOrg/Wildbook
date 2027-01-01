package org.ecocean.servlet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.Encounter;
import org.ecocean.MarkedIndividual;
import org.ecocean.Project;
import org.ecocean.shepherd.core.Shepherd;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/**
 * Issue #1128: a project ID saved on the individual page has to be stored under the project
 * prefix, because that is the key the project page reads.
 */
class IndividualSetNameProjectIdTest {
    private static final String PREFIX = "TT-####";
    private static final String PROJECT_NAME = "Bottlenose dolphins";

    private Project project;
    private MarkedIndividual individual;

    @BeforeEach void setUp() {
        project = new Project(PREFIX);
        project.setResearchProjectName(PROJECT_NAME);
        individual = new MarkedIndividual();
        individual.addName("Flipper");
        Encounter enc = new Encounter();
        enc.setIndividual(individual);
        project.addEncounter(enc);
    }

    /** What the Update button of the project row on individuals.jsp sends. */
    private void updateProjectRow(String oldValue, String newValue)
    throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);

        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
        when(request.getParameter("individualID")).thenReturn("indiv-1");
        when(request.getParameter("oldKey")).thenReturn(individual.getProjectIdKey(project));
        when(request.getParameter("oldValue")).thenReturn(oldValue);
        when(request.getParameter("newKey")).thenReturn(project.getProjectIdPrefix());
        when(request.getParameter("newValue")).thenReturn(newValue);
        try (MockedStatic<ServletUtilities> utils = mockStatic(ServletUtilities.class);
        MockedConstruction<Shepherd> shepherds = mockConstruction(Shepherd.class,
                (shepherd, ctx) -> {
            when(shepherd.isMarkedIndividual(anyString())).thenReturn(true);
            when(shepherd.getMarkedIndividual(anyString())).thenReturn(individual);
        })) {
            utils.when(() -> ServletUtilities.getContext(any())).thenReturn("context0");
            new IndividualSetName().doPost(request, response);
        }
    }

    @Test void newIdCountsForTheProject()
    throws Exception {
        assertEquals(PREFIX, individual.getProjectIdKey(project));
        updateProjectRow("No ID", "TT-0001");
        assertEquals("TT-0001", individual.getName(PREFIX));
        assertEquals(100.0, project.getPercentWithIncrementalIds());
    }

    @Test void updateMovesAnIdSavedUnderTheProjectName()
    throws Exception {
        individual.addNameByKey(PROJECT_NAME, "TT-0001");
        assertEquals(PROJECT_NAME, individual.getProjectIdKey(project));
        assertEquals(0.0, project.getPercentWithIncrementalIds());

        updateProjectRow("TT-0001", "TT-0001");
        assertEquals("TT-0001", individual.getName(PREFIX));
        assertNull(individual.getName(PROJECT_NAME));
        assertEquals(100.0, project.getPercentWithIncrementalIds());
    }

    @Test void correctingAnIdSavedUnderTheProjectNameReplacesIt()
    throws Exception {
        individual.addNameByKey(PROJECT_NAME, "OITT-0001");
        updateProjectRow("OITT-0001", "TT-0001");
        assertEquals("TT-0001", individual.getName(PREFIX));
        assertFalse(individual.getNames().getKeys().contains(PROJECT_NAME));
    }

    @Test void updateKeepsASecondIdSavedUnderTheProjectName()
    throws Exception {
        individual.addNameByKey(PROJECT_NAME, "TT-0001");
        individual.addNameByKey(PROJECT_NAME, "TT-0007");
        updateProjectRow("TT-0001", "TT-0001");
        assertEquals("TT-0001", individual.getName(PREFIX));
        assertEquals(List.of("TT-0007"), individual.getNames().getValuesByKey(PROJECT_NAME));
    }

    /** Static read: the project row on the page has to submit the prefix, not the project name. */
    @Test void pageSubmitsThePrefix()
    throws Exception {
        String jsp = Files.readString(Path.of("src/main/webapp/individuals.jsp"));

        assertTrue(jsp.contains("id=\"nameKey\" value=\"<%=prefixKey%>\""));
        assertFalse(jsp.contains("id=\"nameKey\" value=\"<%= researchProjName%>\""));
    }

    @Test void prefixWinsWhenBothKeysHaveAnId() {
        individual.addNameByKey(PROJECT_NAME, "TT-0001");
        individual.addNameByKey(PREFIX, "TT-0002");
        assertEquals(PREFIX, individual.getProjectIdKey(project));
    }
}
