package org.ecocean.servlet.importer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.List;
import javax.jdo.PersistenceManager;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.Encounter;
import org.ecocean.User;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/** An import is deleted by its creator, an admin, or someone who may edit all its encounters. */
class ImportTaskDeletePermissionTest {
    private final Shepherd sh = mock(Shepherd.class);
    private final PersistenceManager pm = mock(PersistenceManager.class);
    private final User bob = mock(User.class);
    private final Encounter mine = mock(Encounter.class);
    private final Encounter other = mock(Encounter.class);
    private final ImportTask task = mock(ImportTask.class, CALLS_REAL_METHODS);

    @BeforeEach void setUp() {
        doReturn(Arrays.asList(mine, other)).when(task).getEncounters();
        doReturn(null).when(task).getCreator();
        when(mine.canUserEdit(any(), any())).thenReturn(true);
        when(mine.canUserView(any(), any())).thenReturn(true);
        when(other.canUserView(any(), any())).thenReturn(true);
        when(sh.getImportTask("t")).thenReturn(task);
        when(sh.getPM()).thenReturn(pm);
    }

    @Test void theRule() {
        assertFalse(task.canUserDelete(bob, sh)); // may edit one, only view the other
        when(other.canUserEdit(any(), any())).thenReturn(true);
        assertTrue(task.canUserDelete(bob, sh));
        when(other.canUserEdit(any(), any())).thenReturn(false);
        doReturn(bob).when(task).getCreator();
        assertTrue(task.canUserDelete(bob, sh));
        assertFalse(task.canUserDelete(null, sh));
        doReturn(null).when(task).getCreator();
        when(bob.isAdmin(sh)).thenReturn(true);
        assertTrue(task.canUserDelete(bob, sh));
        when(bob.isAdmin(sh)).thenReturn(false);
        doReturn(List.of()).when(task).getEncounters();
        assertFalse(task.canUserDelete(bob, sh));
    }

    @Test void theApiPathDeletesNothingOnRefusal() {
        assertThrows(IOException.class, () -> ImportTask.deleteWithRelated("t", bob, sh));
        verify(sh, never()).throwAwayEncounter(any());
        verify(pm, never()).deletePersistent(any());
    }

    @Test void theServletDeletesNothingOnRefusal() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getParameter("taskID")).thenReturn("t");
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
        try (MockedStatic<ServletUtilities> su = mockStatic(ServletUtilities.class);
            MockedConstruction<Shepherd> made = mockConstruction(Shepherd.class, (m, c) -> {
                when(m.getImportTask("t")).thenReturn(task);
                when(m.getUser(any(HttpServletRequest.class))).thenReturn(bob);
                when(m.getPM()).thenReturn(pm);
            })) {
            su.when(() -> ServletUtilities.getContext(any())).thenReturn("context0");
            new DeleteImportTask().doPost(request, response);
            verify(made.constructed().get(0), never()).throwAwayEncounter(any());
            verify(made.constructed().get(0), never()).commitDBTransaction();
            verify(made.constructed().get(0), never()).updateDBTransaction();
        }
        verify(pm, never()).deletePersistent(any());
    }
}
