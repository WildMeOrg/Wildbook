package org.ecocean.servlet.importer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.UUID;
import javax.jdo.PersistenceManager;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.ecocean.Encounter;
import org.ecocean.servlet.ServletUtilities;
import org.ecocean.shepherd.core.Shepherd;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/** The classic import page's delete (issue #1879): refused while the import is running. */
class DeleteImportTaskTest {
    final String id = UUID.randomUUID().toString();
    final PersistenceManager pm = mock(PersistenceManager.class);
    final HttpServletResponse response = mock(HttpServletResponse.class);
    final ImportTask task = mock(ImportTask.class);

    /** Posts one delete of the task, and returns the page. */
    String delete() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("taskID")).thenReturn(id);
        StringWriter page = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(page));
        when(task.getEncounters()).thenReturn(new ArrayList<Encounter>());
        when(task.canUserDelete(any(), any())).thenReturn(true);
        try (MockedConstruction<Shepherd> shepherds = mockConstruction(Shepherd.class, (mock, ctx) -> {
                 when(mock.getImportTask(any())).thenReturn(task);
                 when(mock.getPM()).thenReturn(pm);
             });
             MockedStatic<ServletUtilities> utilities = mockStatic(ServletUtilities.class)) {
            utilities.when(() -> ServletUtilities.getContext(any(HttpServletRequest.class))).thenReturn("context0");
            new DeleteImportTask().doPost(request, response);
            verify(shepherds.constructed().get(0)).closeDBTransaction();
        }
        return page.toString();
    }

    @Test void refusedWhileImporting() throws Exception {
        RunningImports.Mark mark = RunningImports.start("context0", id);
        try {
            String page = delete();
            assertTrue(page.contains("still running"), page);
            assertFalse(page.contains("Success"), page);
            verify(response).setStatus(409);
            verify(pm, never()).deletePersistent(any());
        } finally {
            mark.finish();
        }
    }

    @Test void deletedOnceNotRunning() throws Exception {
        // also a task left "processing" by a server restart: nothing is running it any more
        when(task.getStatus()).thenReturn("processing-background");
        String page = delete();
        assertTrue(page.contains("Success"), page);
        verify(response).setStatus(200);
        verify(pm).deletePersistent(task);
    }
}
