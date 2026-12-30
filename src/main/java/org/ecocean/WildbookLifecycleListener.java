package org.ecocean;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import javax.jdo.JDOHelper;
import javax.jdo.PersistenceManager;
import javax.jdo.listener.*;
import org.datanucleus.enhancement.Persistable;
import org.ecocean.Base;
import org.ecocean.media.MediaAsset;
import org.ecocean.OpenSearch;
import org.ecocean.Organization;
import org.ecocean.Role;
import org.ecocean.security.Collaboration;

// https://www.datanucleus.org/products/accessplatform_4_1/jdo/lifecycle_callbacks.html#listeners

public class WildbookLifecycleListener implements StoreLifecycleListener, DeleteLifecycleListener,
    CreateLifecycleListener, LoadLifecycleListener {
    // what preDelete() read from each instance being deleted, keyed by identity so that
    // postDelete() never has to call into a deleted object. there is one listener per
    // PersistenceManager, so this goes away with it
    private final Map<Object, DeleteCapture> deleting = Collections.synchronizedMap(
        new IdentityHashMap<Object, DeleteCapture>());

    private static final class DeleteCapture {
        final PersistenceManager pm;
        final String objectID;
        final Class myClass;
        final String indexName;

        DeleteCapture(PersistenceManager pm, String objectID, Class myClass, String indexName) {
            this.pm = pm;
            this.objectID = objectID;
            this.myClass = myClass;
            this.indexName = indexName;
        }
    }

    // the last point where the instance can be read (afterwards it throws "Cannot read fields from a
    // deleted object"), so keep what the unindex needs. nothing is unindexed here
    public void preDelete(InstanceLifecycleEvent event) {
        Object obj = event.getSource();

        if (!Base.class.isInstance(obj)) return;
        try {
            // DataNucleus can fire this again on flush, when the instance is already deleted
            if (JDOHelper.isDeleted(obj)) return;
            deleting.remove(obj);
            Base base = (Base)obj;
            // skipAutoIndexing is about indexing: a deleted object has to leave the index either way.
            // assets are never indexed automatically, so they have nothing to remove
            if (base instanceof MediaAsset) return;
            String objectID = base.getId();
            if (objectID == null) return;
            deleting.put(obj, new DeleteCapture(JDOHelper.getPersistenceManager(obj), objectID,
                base.getClass(), base.opensearchIndexName()));
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    // fires on flush, not on commit, so the unindex is parked until the transaction completes: it
    // runs on commit and is dropped on rollback. getDetachedInstance() is null for delete events
    public void postDelete(InstanceLifecycleEvent event) {
        DeleteCapture captured = deleting.remove(event.getSource());

        if (captured == null) return;
        try {
            IndexingManager.addPendingUnindex(captured.pm, captured.objectID, captured.myClass,
                captured.indexName);
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public void preStore(InstanceLifecycleEvent event) {}

    public void postStore(InstanceLifecycleEvent event) {
        Persistable obj = (Persistable)event.getSource();
/*
        System.out.println("WildbookLifecycleListener postStore() event type=" +
            event.getEventType() + "; source=" + obj + "; target=" + event.getTarget() +
            "; detachedInstance=" + event.getDetachedInstance() + "; persistentInstance=" +
            event.getPersistentInstance());
 */
        if (Base.class.isInstance(obj)) {
            if (OpenSearch.skipAutoIndexing()) {
                System.out.println("WildbookLifecycleListener skipAutoIndexing set");
                return;
            }
            Base base = (Base)obj;
            if (base.getSkipAutoIndexing()) return;
            System.out.println("WildbookLifecycleListener postStore() event on " + base);
            try {
                // base.opensearchIndexDeep();
                // new way - put indexing in managed queue
                //
                // ...but not yet. postStore fires on JDO flush/store, not on commit, and the
                // indexing job runs on its own connection: enqueuing here let it load the row
                // before this transaction committed and index pre-change state (silently -- an
                // existing row reloads fine, so nothing looked wrong). Park it against this
                // PersistenceManager instead; the transaction's completion callback
                // (IndexingTransactionSynchronization) queues it once the commit is done.
                IndexingManager.addPendingEntry(JDOHelper.getPersistenceManager(obj), base, false);
            } catch (Exception ex) {
                ex.printStackTrace();
            }
        }
    }

    // required but we do not use

    public void postCreate(InstanceLifecycleEvent event) {}

    public void postLoad(InstanceLifecycleEvent event) {}
}
