package org.ecocean.shepherd.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import javax.jdo.PersistenceManager;
import javax.jdo.PersistenceManagerFactory;
import javax.jdo.Query;
import org.ecocean.extensions.StaticFieldClearExtension;
import org.ecocean.shepherd.utils.ShepherdState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

/** Project and owner ids are bound as query parameters, whatever characters they contain. */
class ShepherdProjectQueryTest {
    @RegisterExtension
    static StaticFieldClearExtension clearExtension =
        new StaticFieldClearExtension(ShepherdState.class, "shepherds");

    private static final String QUOTED = "it\"s a \"quoted\" id";
    private MockedStatic<ShepherdPMF> pmfs;
    private PersistenceManager pm;
    private Query query;

    @BeforeEach void setUp() {
        pm = mock(PersistenceManager.class, RETURNS_DEEP_STUBS);
        query = mock(Query.class);
        when(pm.newQuery(anyString())).thenReturn(query);
        when(query.execute(any())).thenReturn(new ArrayList<Object>());
        PersistenceManagerFactory pmf = mock(PersistenceManagerFactory.class);
        when(pmf.getPersistenceManager()).thenReturn(pm);
        pmfs = mockStatic(ShepherdPMF.class);
        pmfs.when(() -> ShepherdPMF.getPMF(anyString(), any())).thenReturn(pmf);
    }

    @AfterEach void tearDown() {
        pmfs.close();
    }

    private String filterSentFor(Runnable call) {
        call.run();
        ArgumentCaptor<String> filter = ArgumentCaptor.forClass(String.class);
        verify(pm).newQuery(filter.capture());
        return filter.getValue();
    }

    @Test void projectIdPrefixIsBound() {
        Shepherd sh = new Shepherd("context0");
        String filter = filterSentFor(() -> sh.getProjectByProjectIdPrefix(QUOTED));
        assertFalse(filter.contains(QUOTED.trim()), filter);
        verify(query).execute(QUOTED.trim());
    }

    @Test void projectIdPrefixPrefixIsBound() {
        Shepherd sh = new Shepherd("context0");
        String filter = filterSentFor(() -> sh.getProjectByProjectIdPrefixPrefix(QUOTED));
        assertFalse(filter.contains(QUOTED.trim().toLowerCase()), filter);
        verify(query).execute(QUOTED.trim().toLowerCase());
    }

    @Test void ownerIdIsBound() {
        Shepherd sh = new Shepherd("context0");
        String filter = filterSentFor(() -> sh.getOwnedProjectsForUserId(QUOTED));
        assertFalse(filter.contains(QUOTED), filter);
        verify(query).execute(QUOTED);
    }
}
