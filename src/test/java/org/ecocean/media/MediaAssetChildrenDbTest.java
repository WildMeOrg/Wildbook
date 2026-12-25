package org.ecocean.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.datanucleus.api.jdo.JDOPersistenceManager;
import org.datanucleus.store.query.QueryManager;
import org.ecocean.CommonConfiguration;
import org.ecocean.Keyword;
import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.TestPMFUtil;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * AssetStore.findAllChildren through real DataNucleus and Postgres, including requests that
 * look up the children of the same asset for the first time at the same moment.
 */
@Testcontainers
class MediaAssetChildrenDbTest {
    static final int PARENTS = 300;
    static final int REQUESTS = 8;

    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("wildbook_test")
            .withUsername("wildbook")
            .withPassword("wildbook");

    @TempDir static Path files;

    static final List<Integer> parentIds = new ArrayList<>();

    @BeforeAll
    static void setUp() throws Exception {
        CommonConfiguration.initialize("context0", new Properties());
        Properties props = new Properties();
        props.setProperty("datanucleus.ConnectionUserName", postgres.getUsername());
        props.setProperty("datanucleus.ConnectionPassword", postgres.getPassword());
        props.setProperty("datanucleus.ConnectionDriverName", postgres.getDriverClassName());
        props.setProperty("datanucleus.ConnectionURL", postgres.getJdbcUrl());
        props.setProperty("datanucleus.schema.autoCreateTables", "true");
        TestPMFUtil.closePMF("context0");
        Shepherd sh = new Shepherd("context0", props);
        sh.beginDBTransaction();
        try {
            LocalAssetStore store = new LocalAssetStore("test", files,
                "http://localhost/", true);
            sh.getPM().makePersistent(store);
            Keyword kw = new Keyword("kw");
            sh.getPM().makePersistent(kw);
            for (int i = 0; i <= PARENTS; i++) {
                MediaAsset parent = asset(store, "parent" + i + ".jpg");
                sh.getPM().makePersistent(parent);
                sh.getPM().flush();
                parentIds.add(parent.getIdInt());
                if (i == PARENTS) break; // the last one has no children
                MediaAsset a = asset(store, "a" + i + ".jpg");
                a.setParentId(parent.getIdInt());
                a.addKeyword(kw);
                MediaAsset b = asset(store, "b" + i + ".jpg");
                b.setParentId(parent.getIdInt());
                sh.getPM().makePersistentAll(a, b);
            }
            sh.commitDBTransaction();
        } finally {
            sh.rollbackAndClose();
        }
    }

    @AfterAll
    static void tearDown() {
        TestPMFUtil.closePMF("context0");
    }

    private static MediaAsset asset(AssetStore store, String path) {
        return new MediaAsset(store, new JSONObject().put("path", path));
    }

    // the children of the parent at this index, as children() lists them
    private static List<String> expected(int index) {
        int id = parentIds.get(index);
        return Arrays.asList("a" + index + ".jpg [kw] of " + id, "b" + index + ".jpg [] of " + id);
    }

    // what one request sees, in its own Shepherd: each child's file, keywords and parent
    private static List<String> children(int index, CyclicBarrier together)
    throws Exception {
        Shepherd sh = new Shepherd("context0");
        sh.beginDBTransaction();
        try {
            MediaAsset parent = MediaAssetFactory.load(parentIds.get(index), sh);
            if (together != null) together.await(10, TimeUnit.SECONDS);
            List<String> found = new ArrayList<>();
            for (MediaAsset kid : parent.getStore().findAllChildren(parent, sh)) {
                List<String> names = new ArrayList<>();
                if (kid.getKeywords() != null)
                    for (Keyword k : kid.getKeywords()) names.add(k.getReadableName());
                found.add(kid.getParameters().getString("path") + " " + names + " of " +
                    kid.getParentId());
            }
            Collections.sort(found);
            return found;
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test @Timeout(120) void simultaneousFirstLookupsAllFindTheChildren()
    throws Exception {
        ExecutorService requests = Executors.newFixedThreadPool(REQUESTS);
        List<String> wrong = new ArrayList<>();
        try {
            for (int i = 0; i < PARENTS; i++) {
                int index = i;
                CyclicBarrier together = new CyclicBarrier(REQUESTS);
                List<Future<List<String>>> running = new ArrayList<>();
                for (int r = 0; r < REQUESTS; r++)
                    running.add(requests.submit(() -> children(index, together)));
                for (Future<List<String>> request : running) {
                    try {
                        List<String> found = request.get(30, TimeUnit.SECONDS);
                        if (!expected(index).equals(found)) wrong.add(index + " found " + found);
                    } catch (ExecutionException ex) {
                        // a request that never reached the lookup is a broken test setup
                        if (ex.getCause() instanceof BrokenBarrierException ||
                            ex.getCause() instanceof TimeoutException) throw ex;
                        wrong.add(index + " threw " + ex.getCause());
                    }
                }
            }
        } finally {
            requests.shutdownNow();
            requests.awaitTermination(30, TimeUnit.SECONDS);
        }
        assertEquals(new ArrayList<String>(), wrong);
    }

    // the race above needs a shared compilation: this query must never leave one behind
    @Test void theLookupIsNotCached()
    throws Exception {
        Shepherd sh = new Shepherd("context0");
        sh.beginDBTransaction();
        try {
            QueryManager queries = ((JDOPersistenceManager)sh.getPM()).getExecutionContext()
                    .getStoreManager().getQueryManager();
            queries.getQueryDatastoreCompilationCache().clear();
            assertEquals(expected(0), children(0, null));
            assertTrue(queries.getQueryDatastoreCompilationCache().isEmpty());
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void findsOnlyTheChildrenOfThatParent()
    throws Exception {
        assertEquals(expected(0), children(0, null));
        assertEquals(expected(1), children(1, null));
        assertEquals(expected(0), children(0, null), "and again");
        assertEquals(new ArrayList<String>(), children(PARENTS, null));
    }
}
