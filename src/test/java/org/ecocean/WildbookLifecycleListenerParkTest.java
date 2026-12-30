package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;

import javax.jdo.JDOHelper;
import javax.jdo.JDOUserException;
import javax.jdo.PersistenceManager;
import javax.jdo.PersistenceManagerFactory;
import javax.jdo.Transaction;
import javax.jdo.listener.InstanceLifecycleEvent;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.invocation.InvocationOnMock;

/**
 * postStore() fires on JDO flush, not on commit. It must PARK the reindex request against the
 * object's PersistenceManager (released by the transaction's completion callback), not enqueue
 * it -- enqueuing there is what let the background indexer read pre-commit state.
 */
class WildbookLifecycleListenerParkTest {
    private static PersistenceManager preparedPm() {
        PersistenceManager pm = mock(PersistenceManager.class);
        PersistenceManagerFactory pmf = mock(PersistenceManagerFactory.class);
        Transaction tx = mock(Transaction.class);
        final Map<Object, Object> userObjects = new HashMap<Object, Object>();

        when(tx.isActive()).thenReturn(true);
        when(pm.currentTransaction()).thenReturn(tx);
        when(pm.isClosed()).thenReturn(false);
        when(pm.getPersistenceManagerFactory()).thenReturn(pmf);
        when(pm.getUserObject(any())).thenAnswer((InvocationOnMock inv) ->
            userObjects.get(inv.getArgument(0)));
        when(pm.putUserObject(any(), any())).thenAnswer((InvocationOnMock inv) ->
            userObjects.put(inv.getArgument(0), inv.getArgument(1)));
        IndexingManager.installPendingBucket(pm);
        return pm;
    }

    private static int parked(PersistenceManager pm) {
        return ((IndexingManager.PendingBucket)pm.getUserObject(
            IndexingManager.PENDING_USER_OBJECT_KEY)).size();
    }

    private static InstanceLifecycleEvent storeEventFor(Object source) {
        InstanceLifecycleEvent event = mock(InstanceLifecycleEvent.class);

        when(event.getSource()).thenReturn(source);
        return event;
    }

    @Test void postStore_parksAgainstTheObjectsPersistenceManager_insteadOfEnqueuing() {
        PersistenceManager pm = preparedPm();
        Encounter enc = new Encounter();

        enc.setCatalogNumber("enc-store-1");
        enc.setSkipAutoIndexing(false);
        IndexingManager im = mock(IndexingManager.class);

        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
            MockedStatic<JDOHelper> jdo = mockStatic(JDOHelper.class)) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            os.when(OpenSearch::skipAutoIndexing).thenReturn(false);
            jdo.when(() -> JDOHelper.getPersistenceManager(enc)).thenReturn(pm);

            new WildbookLifecycleListener().postStore(storeEventFor(enc));
        }
        verify(im, never()).addIndexingQueueEntry(any(Base.class), anyBoolean());
        verify(im, never()).addIndexingQueueEntry(anyString(), any(), anyBoolean());
        assertEquals(1, parked(pm), "the request waits for the transaction to complete");
    }

    // The park then hands the request over by identity when the transaction commits.
    @Test void postStore_parkedRequest_isEnqueuedByIdentityOnCommit() {
        PersistenceManager pm = preparedPm();
        Encounter enc = new Encounter();

        enc.setCatalogNumber("enc-store-2");
        enc.setSkipAutoIndexing(false);
        IndexingManager im = mock(IndexingManager.class);

        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
            MockedStatic<JDOHelper> jdo = mockStatic(JDOHelper.class)) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            os.when(OpenSearch::skipAutoIndexing).thenReturn(false);
            jdo.when(() -> JDOHelper.getPersistenceManager(enc)).thenReturn(pm);

            new WildbookLifecycleListener().postStore(storeEventFor(enc));
            IndexingManager.completePendingEntries(pm, IndexingManager.Outcome.COMMITTED);
        }
        verify(im).addIndexingQueueEntry(eq("enc-store-2"), eq(Encounter.class), eq(false));
    }

    // Both skip guards still apply before anything is parked.
    @Test void postStore_honorsSkipAutoIndexing() {
        PersistenceManager pm = preparedPm();
        Encounter enc = new Encounter();

        enc.setCatalogNumber("enc-skip-1");
        enc.setSkipAutoIndexing(true);
        IndexingManager im = mock(IndexingManager.class);

        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<OpenSearch> os = mockStatic(OpenSearch.class);
            MockedStatic<JDOHelper> jdo = mockStatic(JDOHelper.class)) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            os.when(OpenSearch::skipAutoIndexing).thenReturn(false);
            jdo.when(() -> JDOHelper.getPersistenceManager(enc)).thenReturn(pm);

            new WildbookLifecycleListener().postStore(storeEventFor(enc));
        }
        assertEquals(0, parked(pm));
        verify(im, never()).addIndexingQueueEntry(anyString(), any(), anyBoolean());
    }

    // ---- deletes ------------------------------------------------------------------------------

    // Real events, not mocks: JDO's getDetachedInstance() is null for a DELETE event, which is
    // what made the previous postDelete() a silent no-op. Only getSource() carries the instance.
    private static InstanceLifecycleEvent deleteEventFor(Object source) {
        return new InstanceLifecycleEvent(source, InstanceLifecycleEvent.DELETE);
    }

    private static Encounter deletable(String id) {
        Encounter enc = new Encounter();

        enc.setCatalogNumber(id);
        enc.setSkipAutoIndexing(false);
        return enc;
    }

    // postDelete fires on flush. It parks the unindex; the document delete is handed over only
    // once the transaction commits, by the id and index name captured in preDelete.
    @Test void delete_parksOnPostDelete_andHandsOverADocumentDeleteOnCommit() {
        PersistenceManager pm = preparedPm();
        Encounter enc = deletable("enc-del-1");
        IndexingManager im = mock(IndexingManager.class);
        WildbookLifecycleListener listener = new WildbookLifecycleListener();

        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<JDOHelper> jdo = mockStatic(JDOHelper.class)) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            jdo.when(() -> JDOHelper.getPersistenceManager(enc)).thenReturn(pm);

            listener.preDelete(deleteEventFor(enc));
            assertEquals(0, parked(pm), "preDelete only captures: the delete may still fail");
            listener.postDelete(deleteEventFor(enc));
            assertEquals(1, parked(pm), "the unindex waits for the transaction to complete");
            verify(im, never()).addUnindexQueueEntry(anyString(), any(), anyString());

            IndexingManager.completePendingEntries(pm, IndexingManager.Outcome.COMMITTED);
        }
        verify(im).addUnindexQueueEntry("enc-del-1", Encounter.class, "encounter");
        verify(im, never()).addIndexingQueueEntry(anyString(), any(), anyBoolean());
    }

    // #1828: the row survives a rolled-back delete, so its document must survive too.
    @Test void delete_rolledBack_neverUnindexes() {
        PersistenceManager pm = preparedPm();
        Encounter enc = deletable("enc-del-rb");
        IndexingManager im = mock(IndexingManager.class);
        WildbookLifecycleListener listener = new WildbookLifecycleListener();

        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<JDOHelper> jdo = mockStatic(JDOHelper.class)) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            jdo.when(() -> JDOHelper.getPersistenceManager(enc)).thenReturn(pm);

            listener.preDelete(deleteEventFor(enc));
            listener.postDelete(deleteEventFor(enc));
            assertEquals(1, parked(pm), "precondition: something was actually parked");
            IndexingManager.completePendingEntries(pm, IndexingManager.Outcome.ROLLED_BACK);
        }
        verifyNoInteractions(im);
    }

    // Once deleted, the instance throws on any field read. Nothing after the first preDelete may
    // call into it: not DataNucleus's second preDelete at flush (fired on the already-deleted
    // instance when the delete was deferred), not postDelete, not the drain after commit.
    @Test void delete_neverTouchesTheInstanceAfterTheDelete() {
        PersistenceManager pm = preparedPm();
        Encounter enc = spy(deletable("enc-del-2"));
        IndexingManager im = mock(IndexingManager.class);
        WildbookLifecycleListener listener = new WildbookLifecycleListener();

        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<JDOHelper> jdo = mockStatic(JDOHelper.class)) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            jdo.when(() -> JDOHelper.getPersistenceManager(enc)).thenReturn(pm);

            listener.preDelete(deleteEventFor(enc)); // inside deletePersistent(): still readable

            // from here on the instance is deleted
            jdo.when(() -> JDOHelper.isDeleted(enc)).thenReturn(true);
            JDOUserException deleted =
                new JDOUserException("Cannot read fields from a deleted object");
            doThrow(deleted).when(enc).getId();
            doThrow(deleted).when(enc).opensearchIndexName();
            doThrow(deleted).when(enc).getSkipAutoIndexing();
            clearInvocations(enc);

            listener.preDelete(deleteEventFor(enc)); // DataNucleus's flush-time repeat
            listener.postDelete(deleteEventFor(enc));
            IndexingManager.completePendingEntries(pm, IndexingManager.Outcome.COMMITTED);
        }
        verifyNoInteractions(enc);
        verify(im).addUnindexQueueEntry("enc-del-2", Encounter.class, "encounter");
    }

    // a deleted object must leave the index even if it was told not to index itself
    @Test void delete_unindexesEvenWithSkipAutoIndexing() {
        PersistenceManager pm = preparedPm();
        Encounter enc = deletable("enc-del-skip");
        IndexingManager im = mock(IndexingManager.class);
        WildbookLifecycleListener listener = new WildbookLifecycleListener();

        enc.setSkipAutoIndexing(true);
        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class);
            MockedStatic<JDOHelper> jdo = mockStatic(JDOHelper.class)) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            jdo.when(() -> JDOHelper.getPersistenceManager(enc)).thenReturn(pm);

            listener.preDelete(deleteEventFor(enc));
            listener.postDelete(deleteEventFor(enc));
            IndexingManager.completePendingEntries(pm, IndexingManager.Outcome.COMMITTED);
        }
        verify(im).addUnindexQueueEntry("enc-del-skip", Encounter.class, "encounter");
    }

    // A postDelete with nothing captured for that instance (no preDelete seen) has nothing it
    // could safely read, so it does nothing.
    @Test void postDeleteWithoutACapture_doesNothing() {
        PersistenceManager pm = preparedPm();
        IndexingManager im = mock(IndexingManager.class);

        try (MockedStatic<IndexingManagerFactory> factory = mockStatic(IndexingManagerFactory.class)) {
            factory.when(IndexingManagerFactory::getIndexingManager).thenReturn(im);
            new WildbookLifecycleListener().postDelete(deleteEventFor(deletable("enc-del-none")));
        }
        assertEquals(0, parked(pm));
        verifyNoInteractions(im);
    }
}
