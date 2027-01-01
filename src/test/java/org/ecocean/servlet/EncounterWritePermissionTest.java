package org.ecocean.servlet;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import javax.servlet.ServletConfig;
import javax.servlet.ServletContext;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.CommonConfiguration;
import org.ecocean.Encounter;
import org.ecocean.User;
import org.ecocean.shepherd.core.Shepherd;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/**
 * EncounterDelete must refuse a caller who cannot edit the persisted
 * encounter (Encounter.canUserEdit), before anything is changed.
 */
class EncounterWritePermissionTest {
    private HttpServletRequest request;
    private HttpServletResponse response;
    private Encounter enc;
    private User bob;

    @BeforeEach void setUp() throws Exception {
        request = mock(HttpServletRequest.class);
        response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
        when(request.getRemoteUser()).thenReturn("bob");
        when(request.getParameter("number")).thenReturn("enc-1");
        enc = mock(Encounter.class);
        bob = mock(User.class);
    }

    private MockedConstruction<Shepherd> shepherds(boolean canEdit) {
        when(enc.canUserEdit(any(User.class), any(Shepherd.class))).thenReturn(canEdit);
        return mockConstruction(Shepherd.class, (mock, ctx) -> {
            when(mock.getContext()).thenReturn("context0");
            when(mock.isEncounter("enc-1")).thenReturn(true);
            when(mock.getEncounter("enc-1")).thenReturn(enc);
            when(mock.getUser(any(HttpServletRequest.class))).thenReturn(bob);
        });
    }

    @Test void encounterDeleteRefusesANonEditor(@TempDir File tmp) throws Exception {
        ServletContext sc = mock(ServletContext.class);
        when(sc.getRealPath("/")).thenReturn(new File(tmp, "ROOT").getPath());
        ServletConfig config = mock(ServletConfig.class);
        when(config.getServletContext()).thenReturn(sc);
        EncounterDelete servlet = new EncounterDelete();
        servlet.init(config);
        try (MockedStatic<CommonConfiguration> cc = mockStatic(CommonConfiguration.class);
            MockedConstruction<Shepherd> sh = shepherds(false)) {
            cc.when(() -> CommonConfiguration.getDataDirectoryName(anyString())).thenReturn("data");
            when(enc.getIndividualID()).thenReturn(null);
            servlet.doPost(request, response);
            Shepherd s = sh.constructed().get(0);
            verify(enc).canUserEdit(bob, s);
            verify(response).setStatus(HttpServletResponse.SC_FORBIDDEN);
            verify(s, never()).throwAwayEncounter(any(Encounter.class));
            verify(s, never()).commitDBTransaction();
            verify(s).closeDBTransaction();
        }
    }

    // an individual is still assigned, so the servlet stops later, without a 403
    @Test void encounterDeleteLetsAnEditorPastTheCheck(@TempDir File tmp) throws Exception {
        ServletContext sc = mock(ServletContext.class);
        when(sc.getRealPath("/")).thenReturn(new File(tmp, "ROOT").getPath());
        ServletConfig config = mock(ServletConfig.class);
        when(config.getServletContext()).thenReturn(sc);
        EncounterDelete servlet = new EncounterDelete();
        servlet.init(config);
        try (MockedStatic<CommonConfiguration> cc = mockStatic(CommonConfiguration.class);
            MockedStatic<ServletUtilities> su = mockStatic(ServletUtilities.class);
            MockedConstruction<Shepherd> sh = shepherds(true)) {
            su.when(() -> ServletUtilities.getContext(any())).thenReturn("context0");
            cc.when(() -> CommonConfiguration.getDataDirectoryName(anyString())).thenReturn("data");
            when(enc.getIndividualID()).thenReturn("indiv-1");
            servlet.doPost(request, response);
            verify(response, never()).setStatus(HttpServletResponse.SC_FORBIDDEN);
            verify(sh.constructed().get(0), never()).throwAwayEncounter(any(Encounter.class));
        }
    }
}
