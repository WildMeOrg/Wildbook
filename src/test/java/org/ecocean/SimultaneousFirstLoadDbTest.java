package org.ecocean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import org.ecocean.media.AssetStore;
import org.ecocean.media.LocalAssetStore;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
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
 * Lookups an encounter page makes, through real DataNucleus and Postgres, including requests that
 * make the same lookup for the first time at the same moment.
 */
@Testcontainers
class SimultaneousFirstLoadDbTest {
    static final int RECORDS = 300;
    static final int REQUESTS = 8;

    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("wildbook_test")
            .withUsername("wildbook")
            .withPassword("wildbook");

    @TempDir static Path files;

    // one photo with two children, and one encounter in one project and one sighting, at each index;
    // the last photo has no children and the last encounter no project or sighting
    static final List<Integer> photoIds = new ArrayList<>();
    static final List<String> photoUuids = new ArrayList<>();
    static final List<String> encounterIds = new ArrayList<>();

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
            for (int i = 0; i <= RECORDS; i++) {
                MediaAsset photo = asset(store, "photo" + i + ".jpg");
                photo.addKeyword(kw);
                Encounter enc = new Encounter(false);
                enc.setSkipAutoIndexing(true);
                sh.getPM().makePersistentAll(photo, enc);
                sh.getPM().flush();
                photoIds.add(photo.getIdInt());
                photoUuids.add(photo.getUUID());
                encounterIds.add(enc.getId());
                if (i == RECORDS) break;
                MediaAsset a = asset(store, "a" + i + ".jpg");
                a.setParentId(photo.getIdInt());
                a.addKeyword(kw);
                MediaAsset b = asset(store, "b" + i + ".jpg");
                b.setParentId(photo.getIdInt());
                Project project = new Project("P" + i, "project" + i);
                project.addEncounter(enc);
                Occurrence sighting = new Occurrence("sighting" + i, enc);
                sighting.setSkipAutoIndexing(true);
                sighting.addObservation(new Observation("weather", "sun" + i, sighting,
                    sighting.getOccurrenceID()));
                sh.getPM().makePersistentAll(a, b, project, sighting);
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

    private static String describe(MediaAsset ma) {
        List<String> names = new ArrayList<>();
        if (ma.getKeywords() != null)
            for (Keyword k : ma.getKeywords()) names.add(k.getReadableName());
        return ma.getParameters().getString("path") + " " + names + " of " + ma.getParentId();
    }

    /** Each lookup: what a request sees at this index, and what it should see. */
    enum Lookup {
        CHILDREN {
            List<String> find(int index, Shepherd sh, CyclicBarrier together) throws Exception {
                MediaAsset photo = MediaAssetFactory.load(photoIds.get(index), sh);
                meet(together);
                List<String> found = new ArrayList<>();
                for (MediaAsset kid : photo.getStore().findAllChildren(photo, sh))
                    found.add(describe(kid));
                Collections.sort(found);
                return found;
            }

            List<String> expected(int index) {
                int id = photoIds.get(index);
                return Arrays.asList("a" + index + ".jpg [kw] of " + id,
                    "b" + index + ".jpg [] of " + id);
            }
        },
        PHOTO_BY_UUID {
            List<String> find(int index, Shepherd sh, CyclicBarrier together) throws Exception {
                meet(together);
                MediaAsset photo = MediaAssetFactory.loadByUuid(photoUuids.get(index), sh);
                return Arrays.asList(photo == null ? "nothing" : describe(photo));
            }

            List<String> expected(int index) {
                return Arrays.asList("photo" + index + ".jpg [kw] of null");
            }
        },
        PROJECTS {
            List<String> find(int index, Shepherd sh, CyclicBarrier together) throws Exception {
                Encounter enc = sh.getEncounter(encounterIds.get(index));
                meet(together);
                List<String> found = new ArrayList<>();
                List<Project> projects = sh.getProjectsForEncounter(enc);
                if (projects == null) return found;
                for (Project project : projects) {
                    List<String> encs = new ArrayList<>();
                    for (Encounter member : project.getEncounters()) encs.add(member.getId());
                    found.add(project.getResearchProjectName() + " " + encs);
                }
                return found;
            }

            List<String> expected(int index) {
                return Arrays.asList("project" + index + " [" + encounterIds.get(index) + "]");
            }
        },
        SIGHTING {
            List<String> find(int index, Shepherd sh, CyclicBarrier together) throws Exception {
                meet(together);
                Occurrence sighting = sh.getOccurrenceForEncounter(encounterIds.get(index));
                List<String> found = new ArrayList<>();
                if (sighting == null) return found;
                found.add(sighting.getOccurrenceID());
                for (Observation obs : sighting.getObservationArrayList())
                    found.add(obs.getName() + " " + obs.getValue());
                return found;
            }

            List<String> expected(int index) {
                return Arrays.asList("sighting" + index, "weather sun" + index);
            }
        };

        abstract List<String> find(int index, Shepherd sh, CyclicBarrier together) throws Exception;
        abstract List<String> expected(int index);

        static void meet(CyclicBarrier together) throws Exception {
            if (together != null) together.await(10, TimeUnit.SECONDS);
        }
    }

    // one request, in its own Shepherd
    private static List<String> request(Lookup lookup, int index, CyclicBarrier together)
    throws Exception {
        Shepherd sh = new Shepherd("context0");
        sh.beginDBTransaction();
        try {
            return lookup.find(index, sh, together);
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test @Timeout(120) void simultaneousFirstLookupsOfChildren()
    throws Exception { simultaneousFirstLookupsAllFindTheRecord(Lookup.CHILDREN); }

    @Test @Timeout(120) void simultaneousFirstLookupsOfAPhotoByUuid()
    throws Exception { simultaneousFirstLookupsAllFindTheRecord(Lookup.PHOTO_BY_UUID); }

    @Test @Timeout(120) void simultaneousFirstLookupsOfProjects()
    throws Exception { simultaneousFirstLookupsAllFindTheRecord(Lookup.PROJECTS); }

    @Test @Timeout(120) void simultaneousFirstLookupsOfASighting()
    throws Exception { simultaneousFirstLookupsAllFindTheRecord(Lookup.SIGHTING); }

    private static void simultaneousFirstLookupsAllFindTheRecord(Lookup lookup)
    throws Exception {
        ExecutorService requests = Executors.newFixedThreadPool(REQUESTS);
        List<String> wrong = new ArrayList<>();
        try {
            for (int i = 0; i < RECORDS; i++) {
                int index = i;
                CyclicBarrier together = new CyclicBarrier(REQUESTS);
                List<Future<List<String>>> running = new ArrayList<>();
                for (int r = 0; r < REQUESTS; r++)
                    running.add(requests.submit(() -> request(lookup, index, together)));
                for (Future<List<String>> request : running) {
                    try {
                        List<String> found = request.get(30, TimeUnit.SECONDS);
                        if (!lookup.expected(index).equals(found))
                            wrong.add(index + " found " + found);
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

    // the race above needs a shared compilation: these queries must never leave one behind
    @Test void theChildrenLookupIsNotCached()
    throws Exception { theLookupIsNotCached(Lookup.CHILDREN); }

    @Test void thePhotoByUuidLookupIsNotCached()
    throws Exception { theLookupIsNotCached(Lookup.PHOTO_BY_UUID); }

    @Test void theProjectsLookupIsNotCached()
    throws Exception { theLookupIsNotCached(Lookup.PROJECTS); }

    @Test void theSightingLookupIsNotCached()
    throws Exception { theLookupIsNotCached(Lookup.SIGHTING); }

    private static void theLookupIsNotCached(Lookup lookup)
    throws Exception {
        Shepherd sh = new Shepherd("context0");
        sh.beginDBTransaction();
        try {
            QueryManager queries = ((JDOPersistenceManager)sh.getPM()).getExecutionContext()
                    .getStoreManager().getQueryManager();
            queries.getQueryDatastoreCompilationCache().clear();
            assertEquals(lookup.expected(0), request(lookup, 0, null));
            assertTrue(queries.getQueryDatastoreCompilationCache().isEmpty());
        } finally {
            sh.rollbackAndClose();
        }
    }

    @Test void eachRecordGetsOnlyItsOwn()
    throws Exception {
        for (Lookup lookup : Lookup.values()) {
            assertEquals(lookup.expected(0), request(lookup, 0, null));
            assertEquals(lookup.expected(1), request(lookup, 1, null));
            assertEquals(lookup.expected(0), request(lookup, 0, null), "and again");
        }
    }

    @Test void nothingToFind()
    throws Exception {
        assertEquals(new ArrayList<String>(), request(Lookup.CHILDREN, RECORDS, null));
        assertEquals(new ArrayList<String>(), request(Lookup.PROJECTS, RECORDS, null));
        assertEquals(new ArrayList<String>(), request(Lookup.SIGHTING, RECORDS, null));
        Shepherd sh = new Shepherd("context0");
        sh.beginDBTransaction();
        try {
            assertNull(MediaAssetFactory.loadByUuid(Util.generateUUID(), sh));
            assertNull(sh.getOccurrenceForEncounter(null));
        } finally {
            sh.rollbackAndClose();
        }
    }
}
