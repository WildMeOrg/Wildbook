package org.ecocean;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import javax.jdo.Query;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import org.ecocean.media.MediaAsset;
import org.ecocean.SystemValue;

import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.ShepherdProperties;

import org.json.JSONArray;
import org.json.JSONObject;

import org.apache.http.HttpHost;
import org.apache.http.client.config.RequestConfig;
import org.opensearch.client.json.jackson.JacksonJsonpMapper;
import org.opensearch.client.Request;
import org.opensearch.client.RequestOptions;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.client.RestClient;
import org.opensearch.client.transport.rest_client.RestClientTransport;

import org.opensearch.client.opensearch.core.IndexRequest;
import org.opensearch.client.opensearch.indices.CreateIndexRequest;
import org.opensearch.client.opensearch.indices.DeleteIndexRequest;
import org.opensearch.client.opensearch.indices.IndexSettings;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.transport.OpenSearchTransport;

import java.lang.Runnable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

// https://opensearch.org/docs/latest/clients/java/
// https://github.com/opensearch-project/opensearch-java/blob/main/USER_GUIDE.md

public class OpenSearch {
    public static volatile OpenSearchClient client = null;
    public static volatile RestClient restClient = null;
    public static Map<String, Boolean> INDEX_EXISTS_CACHE = new ConcurrentHashMap<String, Boolean>();
    // indexes known to have every vector field of their mapping (created or upgraded by this JVM)
    private static final Set<String> VECTOR_FIELDS_READY = ConcurrentHashMap.newKeySet();
    // ConcurrentHashMap: PIT_CACHE is read/mutated from concurrent request threads (SearchApi,
    // EncounterQueryProcessor, MediaResolveApi) and, once IA match consumers can run concurrently,
    // from those too. This only removes the structural-corruption hazard of an unsynchronized
    // HashMap; it does NOT make the shared one-PIT-per-index lifecycle request-safe (a deletePit on
    // one caller can still drop another's snapshot; queryPit's retry self-heals it). Match read
    // paths avoid PIT entirely via querySearch(); proper per-request PIT scoping is a separate change.
    public static Map<String, String> PIT_CACHE = new java.util.concurrent.ConcurrentHashMap<String, String>();
    public static final int DEFAULT_MAX_RESULT_WINDOW = 10000;
    // per-index max_result_window: {value, expiresAtMillis}; read live (briefly cached)
    // because Wildbook raises the setting on indexes that grow past the default
    private static final Map<String, long[]> MAX_RESULT_WINDOW_CACHE =
        new java.util.concurrent.ConcurrentHashMap<String, long[]>();
    private static final long MAX_RESULT_WINDOW_CACHE_MILLIS = 60000L;
    public static String SEARCH_SCROLL_TIME = (String)getConfigurationValue("searchScrollTime",
        "10m");
    public static String SEARCH_PIT_TIME = (String)getConfigurationValue("searchPitTime", "10m");
    public static String INDEX_TIMESTAMP_PREFIX = "OpenSearch_index_timestamp_";
    public static String[] VALID_INDICES = {
        "encounter", "individual", "occurrence", "annotation", "media_asset"
    };
    public static int BACKGROUND_DELAY_MINUTES = (Integer)getConfigurationValue(
        "backgroundDelayMinutes", 20);
    public static int BACKGROUND_SLICE_SIZE = (Integer)getConfigurationValue("backgroundSliceSize",
        2500);
    // The permissions audit (org.ecocean.security.PermissionsAudit) is scheduled, not signalled:
    // it runs this many minutes after the previous audit completed, sooner (bounded) after an
    // incomplete one, and only in the JVM configured as the runner. Nothing is acknowledged.
    public static int BACKGROUND_PERMISSIONS_MINUTES = (Integer)getConfigurationValue(
        "backgroundPermissionsMinutes", 10);
    public static int BACKGROUND_PERMISSIONS_RETRY_MINUTES = (Integer)getConfigurationValue(
        "backgroundPermissionsRetryMinutes", 2);
    public static int BACKGROUND_PERMISSIONS_MAX_RETRY_STREAK = 5;
    public static int BACKGROUND_PERMISSIONS_INITIAL_DELAY_MINUTES = 8;
    public static boolean BACKGROUND_PERMISSIONS_RUNNER = (Boolean)getConfigurationValue(
        "backgroundPermissionsRunner", Boolean.TRUE);
    public static int BACKGROUND_PERMISSIONS_PAGE_SIZE = (Integer)getConfigurationValue(
        "backgroundPermissionsPageSize", 1000);
    public static int BACKGROUND_PERMISSIONS_MAX_REPAIRS = (Integer)getConfigurationValue(
        "backgroundPermissionsMaxRepairsPerPass", 20000);
    public static int BACKGROUND_PERMISSIONS_MAX_REBUILDS = (Integer)getConfigurationValue(
        "backgroundPermissionsMaxRebuildsPerPass", 500);
    public static String BACKGROUND_PERMISSIONS_SCROLL_KEEP_ALIVE = (String)getConfigurationValue(
        "backgroundPermissionsScrollKeepAlive", "5m");
    public static String PERMISSIONS_LAST_RUN_KEY = "OpenSearch_permissions_last_run_timestamp";
    // kNN match warmup: after startup, load the faiss/kNN native graph for the match index into
    // off-heap memory (and warm the filter/segment paths) so the FIRST user match doesn't pay the
    // cold-load, which can exceed the socket timeout and surface to the user as an empty result.
    public static String WARMUP_INDEX = (String)getConfigurationValue("matchWarmupIndex",
        "annotation");
    // Retry cadence while OpenSearch is still coming up / the index isn't built yet (e.g. a
    // `docker compose up` where both containers start at once). Kept short so we warm as soon as
    // OpenSearch is reachable.
    public static int WARMUP_RETRY_MINUTES = (Integer)getConfigurationValue("matchWarmupRetryMinutes",
        1);
    // Re-warm cadence once warmed, to survive segment merges / native-cache eviction. 0 disables
    // re-warming (warm once at startup only).
    public static int WARMUP_REWARM_MINUTES = (Integer)getConfigurationValue(
        "matchWarmupRewarmMinutes", 20);
    // True while the match kNN graph is warmed into native memory in THIS JVM: set on a successful
    // warm pass, reset if a later (re)warm fails (e.g. OpenSearch restarted under us). In-memory,
    // so correctly starts false on restart. Exposed for health/readiness use; not a gate on matching.
    private static volatile boolean matchWarmupReady = false;
    // Ensures a single self-rescheduling warmup chain, even if backgroundStartup is ever called twice.
    private static final java.util.concurrent.atomic.AtomicBoolean warmupChainStarted =
        new java.util.concurrent.atomic.AtomicBoolean(false);

    public static boolean isMatchWarmupReady() {
        return matchWarmupReady;
    }
    // stored search queries (see queryStore): pruned opportunistically at most this often
    static final long QUERY_PRUNE_INTERVAL_MILLIS = 3600000L; // 1 hour
    static final int QUERY_TTL_DAYS_DEFAULT = 90;
    private static volatile long queryLastPruneMillis = 0L;
    static String ACTIVE_TYPE_FOREGROUND = "opensearch_indexing_foreground";
    static String ACTIVE_TYPE_BACKGROUND = "opensearch_indexing_background";


    public OpenSearch() {
        // Double-checked, synchronized one-time init: concurrent first-callers (e.g. parallel match
        // consumers hitting cold init) must not each build and overwrite the shared static client.
        // client/restClient are volatile; initializeClient sets restClient before client, so any
        // thread that observes client != null also observes a fully-built restClient.
        if (client != null) return;
        synchronized (OpenSearch.class) {
            if (client != null) return;
            initializeClientOnce();
        }
    }

    private static void initializeClientOnce() {
        // System.setProperty("javax.net.ssl.trustStore", "/full/path/to/keystore");
        // System.setProperty("javax.net.ssl.trustStorePassword", "password-to-keystore");

        // final HttpHost host = new HttpHost("http", "opensearch", 9200);
        final HttpHost host = new HttpHost("opensearch", 9200, "http");
/*
    final BasicCredentialsProvider credentialsProvider = new BasicCredentialsProvider();
    // Only for demo purposes. Don't specify your credentials in code.
    credentialsProvider.setCredentials(new AuthScope(host), new UsernamePasswordCredentials("admin", "admin".toCharArray()));

    final SSLContext sslcontext = SSLContextBuilder
      .create()
      .loadTrustMaterial(null, (chains, authType) -> true)
      .build();
 */

        //////final ApacheHttpClient5TransportBuilder builder = ApacheHttpClient5TransportBuilder.builder(host);
/*
    builder.setHttpClientConfigCallback(httpClientBuilder -> {
      final TlsStrategy tlsStrategy = ClientTlsStrategyBuilder.create()
        .setSslContext(sslcontext)
        // See https://issues.apache.org/jira/browse/HTTPCLIENT-2219
        .setTlsDetailsFactory(new Factory<SSLEngine, TlsDetails>() {
          @Override
          public TlsDetails create(final SSLEngine sslEngine) {
            return new TlsDetails(sslEngine.getSession(), sslEngine.getApplicationProtocol());
          }
        })
        .build();

      final PoolingAsyncClientConnectionManager connectionManager = PoolingAsyncClientConnectionManagerBuilder
        .create()
        .setTlsStrategy(tlsStrategy)
        .build();

      return httpClientBuilder
        .setDefaultCredentialsProvider(credentialsProvider)
        .setConnectionManager(connectionManager);
    });
 */

        /////final OpenSearchTransport transport = builder.build();
        ///final RestClient restClient = RestClient.builder(host).build();
        initializeClient(host);
    }

    public static void initializeClient(HttpHost host) {
        // Raise the socket timeout well above the 30s default. A slow query (e.g. a
        // cold/large kNN, or a match over a big candidate set) otherwise throws
        // SocketTimeoutException, which the match path surfaces to users as an empty
        // "0 matches" result -- and a failed match reads as "no match found", which is
        // WORSE for a user than a slow one. 240s gives cold/large matches room to
        // complete rather than silently returning empty. (The batch-load + top-N cap in
        // Annotation.getMatches keep normal matches to a few seconds; this is the safety
        // net for the cold/outlier case.)
        restClient = RestClient.builder(host)
            .setRequestConfigCallback(
                rc -> rc.setConnectTimeout(10000).setSocketTimeout(240000))
            .build();
        final OpenSearchTransport transport = new RestClientTransport(restClient,
            new JacksonJsonpMapper());

        client = new OpenSearchClient(transport);
        VECTOR_FIELDS_READY.clear(); // known only for the cluster we were connected to
    }

    // Stateless single-page search (no PIT, no shared static state) -- safe under concurrency.
    // Used by the match read paths (getMatches / getMatchingSet), which fetch one page (from=0) and
    // never paginate across pages. track_total_hits=true keeps hits.total.value exact so callers
    // that read it (e.g. getMatchingSet hitSize) are unaffected.
    public JSONObject querySearch(String indexName, final JSONObject query, int from, int size)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        Request searchRequest = new Request("POST", indexName + "/_search?track_total_hits=true");
        query.put("from", from);
        query.put("size", size);
        searchRequest.setJsonEntity(query.toString());
        return new JSONObject(getRestResponse(searchRequest));
    }

    public static boolean isValidIndexName(String indexName) {
        return Arrays.asList(VALID_INDICES).contains(indexName);
    }

    public static boolean skipAutoIndexing() {
        return new java.io.File("/tmp/skipAutoIndexing").exists();
    }

// http://localhost:9200/encounter/_search?pretty=true&q=*:*
// http://localhost:9200/_cat/indices?v

    // Every OpenSearch background task runs on this executor, kept here so that undeploy can
    // stop it (contextDestroyed -> shutdownBackground()); a redeploy gets a fresh one.
    private static ScheduledExecutorService backgroundExecutor;
    private static final java.util.concurrent.atomic.AtomicInteger PERMISSIONS_INCOMPLETE_STREAK =
        new java.util.concurrent.atomic.AtomicInteger(0);
    // Every executor is a generation. The audit chain, its incomplete streak and the warmup
    // chain belong to one generation: a task that outlives its executor (shutdown while it ran)
    // finds the generation changed and leaves the replacement's state alone.
    private static long backgroundGeneration = 0;
    private static long permissionsChainGeneration = -1; // generation that carries the audit chain
    private static final java.util.concurrent.atomic.AtomicBoolean permissionsChainStarted =
        new java.util.concurrent.atomic.AtomicBoolean(false);

    public static synchronized ScheduledExecutorService backgroundExecutor() {
        return backgroundExecutor;
    }

    public static synchronized long backgroundGeneration() {
        return backgroundGeneration;
    }

    private static synchronized ScheduledExecutorService ensureBackgroundExecutor() {
        if ((backgroundExecutor == null) || backgroundExecutor.isShutdown()) {
            backgroundExecutor = Executors.newScheduledThreadPool(8);
            backgroundGeneration++;
        }
        return backgroundExecutor;
    }

    public static synchronized void backgroundStartup(final String context) {
        final ScheduledExecutorService schedExec = ensureBackgroundExecutor();
        schedExec.scheduleWithFixedDelay(new Runnable() {
                public void run() {
                    updateEncounterIndexes(context);
                }
            }, 2, // initial delay
            BACKGROUND_DELAY_MINUTES, // period delay *after* execution finishes
            TimeUnit.MINUTES); // unit of delays above
        startPermissionsAuditScheduler(context);
        System.out.println("OpenSearch.backgroundStartup(" + context + ") backgrounded");

        // Warm the match kNN graph so the first user match after this restart isn't cold. Self-
        // reschedules: retry quickly while OpenSearch/the index are still coming up, then re-warm
        // on a slow cadence to survive merges/eviction. Guarded so only one chain ever runs.
        if (warmupChainStarted.compareAndSet(false, true)) {
            scheduleMatchWarmup(schedExec, context, WARMUP_RETRY_MINUTES);
        }
    }

    // Self-rescheduling warmup. Reschedules itself on the same executor: WARMUP_RETRY_MINUTES until
    // the first successful warm (OpenSearch may still be starting on a `docker compose up`), then
    // WARMUP_REWARM_MINUTES thereafter (0 = warm once only). Never throws out of the task.
    private static void scheduleMatchWarmup(final ScheduledExecutorService schedExec,
        final String context, long delayMinutes) {
        try {
            schedExec.schedule(new Runnable() {
                public void run() {
                    boolean warmed = false;
                    try {
                        warmed = warmupMatching(context);
                    } catch (Throwable t) { // belt-and-suspenders: a task must never die silently
                        System.out.println("OpenSearch.warmupMatching threw (will retry): " + t);
                    }
                    long next = warmed ? WARMUP_REWARM_MINUTES : WARMUP_RETRY_MINUTES;
                    if (next > 0) scheduleMatchWarmup(schedExec, context, next);
                }
            }, delayMinutes, TimeUnit.MINUTES);
        } catch (Exception ex) {
            // e.g. executor shutting down on tomcat stop -- nothing to do, warmup simply ends.
            System.out.println("OpenSearch.scheduleMatchWarmup: could not schedule (" + ex + ")");
        }
    }

    // Warm the match index. Returns true only if the graph was actually warmed this pass. Any
    // failure (OpenSearch unreachable, index not built yet) is treated as "not ready, retry" -- it
    // logs and returns false rather than throwing, so a racing startup degrades gracefully.
    public static boolean warmupMatching(String context) {
        OpenSearch os;
        try {
            os = new OpenSearch(); // client is lazy; ctor won't fail if OpenSearch is still down
        } catch (Exception ex) {
            System.out.println("warmupMatching: OpenSearch client not available yet (will retry): " +
                ex);
            matchWarmupReady = false;
            return false;
        }
        String indexName = WARMUP_INDEX;
        try {
            if (!os.existsIndex(indexName)) {
                System.out.println("warmupMatching: '" + indexName +
                    "' index not ready yet (OpenSearch may still be starting / reindexing); will retry");
                matchWarmupReady = false;
                return false;
            }
            long t = System.currentTimeMillis();
            System.out.println("warmupMatching: warming kNN graph for '" + indexName + "' ...");
            os.warmupKnn(indexName);
            // Also warm the filter/segment/doc-value paths a real match query touches (the graph
            // warmup alone doesn't). A cheap _count with the matchAgainst filter is enough.
            try {
                JSONObject warmQuery = new JSONObject(
                    "{\"query\":{\"bool\":{\"filter\":[{\"term\":{\"matchAgainst\":true}}]}}}");
                os.queryCount(indexName, warmQuery);
            } catch (Exception ex) {
                System.out.println("warmupMatching: filter-path warm query failed (non-fatal): " +
                    ex);
            }
            matchWarmupReady = true;
            System.out.println("warmupMatching: kNN warmup complete in " +
                (System.currentTimeMillis() - t) + "ms; matchWarmupReady=true");
            return true;
        } catch (Exception ex) {
            System.out.println("warmupMatching: warmup failed (OpenSearch may still be starting); " +
                "will retry: " + ex);
            matchWarmupReady = false;
            return false;
        }
    }

    // Load an index's kNN native graphs into off-heap memory ahead of the first query.
    // https://docs.opensearch.org/latest/vector-search/api/knn/#warmup
    public void warmupKnn(String indexName) throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        Request req = new Request("GET", "/_plugins/_knn/warmup/" + indexName);
        String rtn = getRestResponse(req);
        System.out.println("OpenSearch.warmupKnn(" + indexName + "): " + rtn);
        // Treat the warmup as failed only if a shard actually errored (failed>0) or nothing warmed
        // at all (successful<1). Do NOT require successful==total: on a single-node cluster the
        // index's replica shards are unassigned, so warmup legitimately reports e.g.
        // total=2,successful=1,failed=0 -- the primary (which serves queries) is warmed. Requiring
        // successful==total would make warmup throw forever and never latch on single-node.
        JSONObject shards = new JSONObject(rtn).optJSONObject("_shards");
        int successful = (shards == null) ? 0 : shards.optInt("successful", 0);
        int failed = (shards == null) ? 0 : shards.optInt("failed", 0);
        if ((failed > 0) || (successful < 1)) {
            throw new IOException("kNN warmup incomplete for '" + indexName + "': " + rtn);
        }
    }

    /**
     * Schedule the self-rescheduling permissions audit. False (and nothing scheduled) when this
     * JVM is not the designated runner: a deployment with more than one Tomcat against one
     * database sets backgroundPermissionsRunner=false on all but one.
     */
    public static boolean startPermissionsAuditScheduler(final String context) {
        return startPermissionsAuditScheduler(context, BACKGROUND_PERMISSIONS_INITIAL_DELAY_MINUTES);
    }

    /** Atomic with shutdownBackground(): the executor, the chain guard and the first scheduling
     *  are decided under one lock, so a shutdown cannot slip between them. */
    public static synchronized boolean startPermissionsAuditScheduler(final String context,
        long initialDelayMinutes) {
        if (!BACKGROUND_PERMISSIONS_RUNNER) {
            System.out.println("OpenSearch: backgroundPermissionsRunner=false; the permissions audit " +
                "does not run in this JVM");
            return false;
        }
        ScheduledExecutorService exec = ensureBackgroundExecutor();
        long generation = backgroundGeneration;
        if (permissionsChainStarted.get() && (permissionsChainGeneration == generation)) {
            System.out.println("OpenSearch: the permissions audit is already scheduled");
            return false;
        }
        if (!schedulePermissionsAudit(context, exec, generation, initialDelayMinutes)) {
            permissionsChainStarted.set(false);
            System.out.println("OpenSearch: WARNING could not schedule the permissions audit");
            return false;
        }
        permissionsChainStarted.set(true);
        permissionsChainGeneration = generation;
        return true;
    }

    /** One audit tick on the current executor generation. */
    public static int permissionsAuditTick(String context) {
        return permissionsAuditTick(context, backgroundGeneration());
    }

    /** One audit tick: run, treat an exception as an incomplete audit, keep the incomplete streak
     *  (unless this tick belongs to a retired executor generation), and return the delay (minutes)
     *  before the next tick. */
    public static int permissionsAuditTick(String context, long generation) {
        boolean completed = false;
        try {
            completed = runPermissionsAudit(context);
        } catch (Throwable t) {
            System.out.println("OpenSearch: permissions audit threw: " + t);
            t.printStackTrace();
        }
        synchronized (OpenSearch.class) {
            if (generation != backgroundGeneration) {
                System.out.println("OpenSearch: a permissions audit from a retired executor finished; " +
                    "its outcome does not count");
                return BACKGROUND_PERMISSIONS_MINUTES;
            }
            int streak = completed ? 0 : PERMISSIONS_INCOMPLETE_STREAK.incrementAndGet();
            if (completed) PERMISSIONS_INCOMPLETE_STREAK.set(0);
            int next = nextPermissionsDelayMinutes(completed, streak);
            if (!completed && (streak == BACKGROUND_PERMISSIONS_MAX_RETRY_STREAK)) {
                System.out.println("OpenSearch: WARNING the permissions audit has been incomplete " +
                    streak + " times in a row; back to the normal delay of " + next + " minutes");
            }
            return next;
        }
    }

    public static int permissionsIncompleteStreak() {
        return PERMISSIONS_INCOMPLETE_STREAK.get();
    }

    // One-shot scheduling that re-arms itself from a finally block with a delay chosen by the
    // outcome (scheduleWithFixedDelay cannot vary its delay per run). Never throws out of the
    // task. False when the executor refused the task (shut down).
    private static boolean schedulePermissionsAudit(final String context,
        final ScheduledExecutorService exec, final long generation, long delayMinutes) {
        try {
            exec.schedule(new Runnable() {
                public void run() {
                    long next = BACKGROUND_PERMISSIONS_MINUTES;
                    try {
                        next = permissionsAuditTick(context, generation);
                    } finally {
                        rearmPermissionsAudit(context, exec, generation, next);
                    }
                }
            }, delayMinutes, TimeUnit.MINUTES);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException rex) {
            System.out.println("OpenSearch: permissions audit not scheduled (executor shut down)");
            return false;
        }
    }

    /** The re-arm step of the audit chain: schedules the next tick, unless this executor
     *  generation has been retired. */
    public static synchronized void rearmPermissionsAudit(String context,
        ScheduledExecutorService exec, long generation, long delayMinutes) {
        if ((generation != backgroundGeneration) || exec.isShutdown()) {
            System.out.println("OpenSearch: permissions audit chain of a retired executor ends here");
            return;
        }
        if (!schedulePermissionsAudit(context, exec, generation, delayMinutes))
            permissionsChainStarted.set(false);
    }

    /** The delay before the next audit: the normal one after a completion, the shorter retry
     *  after an incomplete run, but at most BACKGROUND_PERMISSIONS_MAX_RETRY_STREAK retries in a
     *  row so a permanently failing document cannot turn the audit into a tight loop. */
    public static int nextPermissionsDelayMinutes(boolean completed, int consecutiveIncomplete) {
        if (completed) return BACKGROUND_PERMISSIONS_MINUTES;
        if (consecutiveIncomplete >= BACKGROUND_PERMISSIONS_MAX_RETRY_STREAK)
            return BACKGROUND_PERMISSIONS_MINUTES;
        return BACKGROUND_PERMISSIONS_RETRY_MINUTES;
    }

    public static org.ecocean.security.PermissionsAudit.Config permissionsAuditConfig() {
        return new org.ecocean.security.PermissionsAudit.Config(BACKGROUND_PERMISSIONS_PAGE_SIZE,
            BACKGROUND_PERMISSIONS_MAX_REPAIRS, BACKGROUND_PERMISSIONS_MAX_REBUILDS,
            BACKGROUND_PERMISSIONS_SCROLL_KEEP_ALIVE);
    }

    /** One audit now. The last-run timestamp is stamped whatever the outcome; it is for the log
     *  only. Returns whether the audit completed (which only selects the next delay). */
    public static boolean runPermissionsAudit(String context) {
        System.out.println("OpenSearch background permissions audit running...");
        org.ecocean.security.PermissionsAudit.Result result =
            org.ecocean.security.PermissionsAudit.run(context, permissionsAuditConfig());
        Shepherd myShepherd = null;
        try {
            myShepherd = new Shepherd(context);
            myShepherd.setAction("OpenSearch.permissionsAuditStamp");
            myShepherd.beginDBTransaction();
            setPermissionsTimestamp(myShepherd);
            myShepherd.commitDBTransaction();
        } catch (Exception ex) {
            ex.printStackTrace();
        } finally {
            if (myShepherd != null) myShepherd.rollbackAndClose();
        }
        System.out.println("OpenSearch background permissions audit finished: completed=" +
            result.completed);
        return result.completed;
    }

    /** Stop every OpenSearch background task (undeploy). An active audit is interrupted and stops
     *  before its next page, repair or rebuild; nothing is rescheduled afterwards, and a task that
     *  outlives this call belongs to a retired generation and cannot touch the replacement's
     *  state. The wait for termination happens outside the lock so a finishing task that needs
     *  the lock cannot deadlock with it. */
    public static void shutdownBackground() {
        ScheduledExecutorService exec;
        synchronized (OpenSearch.class) {
            backgroundGeneration++; // whatever is still running belongs to the past
            permissionsChainStarted.set(false); // a fresh executor gets a fresh chain
            permissionsChainGeneration = -1;
            PERMISSIONS_INCOMPLETE_STREAK.set(0);
            warmupChainStarted.set(false);
            exec = backgroundExecutor;
            backgroundExecutor = null;
            if (exec != null) {
                System.out.println("STOPPING: OpenSearch background tasks");
                exec.shutdownNow();
            }
        }
        if (exec == null) return;
        try {
            if (!exec.awaitTermination(15L, TimeUnit.SECONDS))
                System.out.println("OpenSearch background tasks still running after 15s");
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    public static void updateEncounterIndexes(String context) {
        Shepherd myShepherd = null;
        try {
            myShepherd = new Shepherd(context);
            myShepherd.setAction("OpenSearch.backgroundIndexing");
            myShepherd.beginDBTransaction();
            System.out.println("OpenSearch background indexing running...");
            Base.opensearchSyncIndex(myShepherd, Encounter.class, BACKGROUND_SLICE_SIZE);
            Base.opensearchSyncIndex(myShepherd, Annotation.class, BACKGROUND_SLICE_SIZE);
            Base.opensearchSyncIndex(myShepherd, MarkedIndividual.class, BACKGROUND_SLICE_SIZE);
            Base.opensearchSyncIndex(myShepherd, Occurrence.class, BACKGROUND_SLICE_SIZE);
            Base.opensearchSyncIndex(myShepherd, MediaAsset.class, BACKGROUND_SLICE_SIZE);
            System.out.println("OpenSearch background indexing finished.");
        } catch (Exception ex) {
            ex.printStackTrace();
        } finally {
            if (myShepherd != null) myShepherd.rollbackAndClose();
            unsetActiveIndexingBackground();
        }
    }

    public void createIndex(String indexName, JSONObject mapping)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        IndexSettings indexSettings = null;
        // a little hacky but meh
        if (indexName.equals("annotation")) {
            // also? "knn.algo_param.ef_search": 100
            indexSettings = IndexSettings.of(is -> is.knn(true));
        }
        CreateIndexRequest createIndexRequest = new CreateIndexRequest.Builder().index(
            indexName).settings(indexSettings).build();

        client.indices().create(createIndexRequest);
        // TODO fold in this settings-change into indexSettings above
        indexClose(indexName);
        JSONObject analysis = new JSONObject(
            "{\"analysis\": {\"normalizer\": {\"wildbook_keyword_normalizer\": {\"type\": \"custom\", \"char_filter\": [], \"filter\": [\"lowercase\", \"asciifolding\"]} } } }");
        putSettings(indexName, analysis);
        createMapping(indexName, mapping);
        indexOpen(indexName);
        INDEX_EXISTS_CACHE.put(indexName, true);
        VECTOR_FIELDS_READY.add(indexName); // created with the full mapping
        System.out.println(indexName + " OpenSearch index created");
    }

    public void ensureIndex(String indexName, JSONObject mapping)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        if (existsIndex(indexName)) {
            ensureVectorFields(indexName, mapping);
            return;
        }
        createIndex(indexName, mapping);
    }

    // An index created before a vector length was supported lacks that length's knn_vector field,
    // and the nested "embeddings" mapping is dynamic:false, so such vectors would be silently
    // stored unindexed. OpenSearch allows adding fields to a live mapping (only changing an
    // existing one is refused), so add them before this JVM writes its first doc. Idempotent, so
    // racing writers may each PUT; READY is set only after success, and a failure propagates to the
    // caller (the doc is not written and is retried later) rather than being cached.
    private void ensureVectorFields(String indexName, JSONObject mapping)
    throws IOException {
        if (VECTOR_FIELDS_READY.contains(indexName)) return;
        JSONObject added = vectorFieldsUpgradeMapping(mapping);
        if (added != null) {
            Request req = new Request("PUT", indexName + "/_mapping");
            req.addParameter("timeout", "30s");
            req.addParameter("cluster_manager_timeout", "30s");
            req.setOptions(RequestOptions.DEFAULT.toBuilder().setRequestConfig(
                RequestConfig.custom().setConnectTimeout(10000).setSocketTimeout(45000).build()));
            req.setJsonEntity(new JSONObject().put("properties", added).toString());
            String rtn = getRestResponse(req);
            System.out.println("ensureVectorFields(" + indexName + "): " + added + " => " + rtn);
        }
        VECTOR_FIELDS_READY.add(indexName);
    }

    // The mapping-PUT properties adding mapping's nested embeddings vector fields, other than the
    // legacy one every existing index already has (and whose params may differ across the fleet,
    // so it is never replayed); null if there is nothing to add (e.g. indexes without embeddings).
    static JSONObject vectorFieldsUpgradeMapping(JSONObject mapping) {
        JSONObject embProps = (mapping == null) ? null : mapping.optJSONObject("embeddings");
        embProps = (embProps == null) ? null : embProps.optJSONObject("properties");
        if (embProps == null) return null;
        JSONObject vectorFields = new JSONObject();
        for (String field : embProps.keySet()) {
            JSONObject def = embProps.getJSONObject(field);
            if (!"knn_vector".equals(def.optString("type")) ||
                Embedding.LEGACY_VECTOR_FIELD.equals(field)) continue;
            vectorFields.put(field, def);
        }
        if (vectorFields.length() == 0) return null;
        return new JSONObject().put("embeddings", new JSONObject().put("type", "nested").put(
            "properties", vectorFields));
    }

    public void deleteIndex(String indexName)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        DeleteIndexRequest deleteIndexRequest = new DeleteIndexRequest.Builder().index(
            indexName).build();

        // DeleteIndexResponse deleteIndexResponse = client.indices().delete(deleteIndexRequest);
        client.indices().delete(deleteIndexRequest);
        INDEX_EXISTS_CACHE.remove(indexName);
        VECTOR_FIELDS_READY.remove(indexName);
        System.out.println(indexName + " OpenSearch index deleted");
    }

    public boolean existsIndex(String indexName) {
        if (!isValidIndexName(indexName)) return false;
        if (INDEX_EXISTS_CACHE.get(indexName) != null) return true;
        try {
            client.indices().get(i -> i.index(indexName));
            INDEX_EXISTS_CACHE.put(indexName, true);
            return true;
        } catch (Exception ex) {
            System.out.println("existsIndex(" + indexName + "): " + ex.toString());
        }
        return false;
    }

    public void index(String indexName, Base obj)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        String id = obj.getId();
        if (!Util.stringExists(id))
            throw new RuntimeException("must have id property to index: " + obj);
        // Central gate: objects that opt out (e.g. non-candidate/"trivial" annotations)
        // must not have an index doc. Delete any stale doc (covers matchAgainst->false or
        // last-embedding-removed transitions) and skip indexing. This makes BOTH
        // Base.opensearchIndex() and the reconciler's direct os.index(obj) honor the
        // predicate. Synchronous delete: callers are already on background threads.
        if (!obj.shouldIndexInOpenSearch()) {
            delete(indexName, id);   // delete() no-ops if the index/doc is absent
            return;
        }
        ensureIndex(indexName, obj.opensearchMapping());
        IndexRequest<Base> indexRequest = new IndexRequest.Builder<Base>()
                .index(indexName)
                .id(id)
                .document(obj)
                .build();
        client.index(indexRequest);
/*
        IndexResponse indexResponse = client.index(indexRequest);
        System.out.println(id + ": " + String.format("Document %s.",
            indexResponse.result().toString().toLowerCase()));
 */
    }

/*
    a mapping cannot be changed after data has been indexed, so we allow mapping to be made
    only right after index is created. any properties we do not define will be autoset upon first document creation.
    https://opensearch.org/docs/latest/api-reference/index-apis/put-mapping/
 */
    private JSONObject createMapping(String indexName, final JSONObject mapProperties)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        if (!existsIndex(indexName)) throw new IOException("non-existent index: " + indexName);
        if (mapProperties == null) return null;
        JSONObject set = new JSONObject();
        set.put("properties", mapProperties);
        Request req = new Request("PUT", indexName + "/_mapping");
        req.setJsonEntity(set.toString());
        String rtn = getRestResponse(req);
        System.out.println("createMapping(" + indexName + "): " + set + " => " + rtn);
        return set;
    }

/*
    // https://github.com/opensearch-project/opensearch-java/issues/824
    // https://forum.opensearch.org/t/how-can-i-create-a-simple-match-query-using-java-client/7748/2
    // https://forum.opensearch.org/t/java-client-searchrequest-query-building-for-neural-plugin/15895/4
    public List<Base> queryx(String indexName, String query)
    throws IOException {
        List<Base> results = new ArrayList<Base>();
        final SearchRequest request = new SearchRequest.Builder()
                .index(indexName)
                .from(0)
                .size(200)
            // .sort(sortOptions)
                .trackScores(true)
            // .query(q -> q.queryString("{}"))
                .build();

   // Unnecessary casting/deserialisation imo
   // final var response = openSearchClient.search(request, ObjectNode.class);

   // Unnecessary conversion
   // final var str = objectMapper.writeValueAsString(response);

        // SearchResponse<Base> searchResponse = client.search(request, Base.class);
        SearchResponse<Base> searchResponse = client.search(s -> s.index(indexName), Base.class);

        for (int i = 0; i < searchResponse.hits().hits().size(); i++) {
            System.out.println(searchResponse.hits().hits().get(i).source());
        }
        return results;
    }

 */

    // https://opensearch.org/docs/latest/search-plugins/searching-data/point-in-time-api/
    public String createPit(String indexName)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        if (PIT_CACHE.containsKey(indexName)) return PIT_CACHE.get(indexName);
        Request searchRequest = new Request("POST",
            indexName + "/_search/point_in_time?keep_alive=" + SEARCH_PIT_TIME);
        String rtn = getRestResponse(searchRequest);
        JSONObject jrtn = new JSONObject(rtn);
        String id = jrtn.optString("pit_id", null);
        if (id == null) throw new IOException("failed to get PIT id");
        PIT_CACHE.put(indexName, id);
        return id;
    }

    public void deleteAllPits()
    throws IOException {
        Request searchRequest = new Request("DELETE", "/_search/point_in_time/_all");

        getRestResponse(searchRequest);
        PIT_CACHE.clear();
        System.out.println("OpenSearch.deleteAllPits() completed");
    }

    public void deletePit(String indexName)
    throws IOException {
        String pitId = PIT_CACHE.get(indexName);

        if (pitId == null) return;
        deletePitId(pitId);
        PIT_CACHE.remove(indexName);
        System.out.println("OpenSearch.deletePit(" + indexName + ") [" + pitId + "] completed");
    }

    // server-side delete of one specific PIT id; no cache interaction
    void deletePitId(String pitId)
    throws IOException {
        Request req = new Request("DELETE", "/_search/point_in_time");
        JSONObject body = new JSONObject();

        body.put("pit_id", pitId);
        req.setJsonEntity(body.toString());
        getRestResponse(req);
    }

    public JSONObject queryPit(String indexName, final JSONObject query, int numFrom, int pageSize,
        String sort, String sortOrder)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        query.put("from", numFrom);
        query.put("size", pageSize);
        // "sort": [ {"@timestamp": {"order": "asc"}} ]
        if (sort != null) {
            JSONArray sortArr = new JSONArray();
            if ((sortOrder == null) || !"desc".equals(sortOrder)) sortOrder = "asc";
            sortArr.put(new JSONObject("{\"" + sort + "\":{\"order\":\"" + sortOrder + "\"}}"));
            query.put("sort", sortArr);
        }
        int attempt = 0;
        while (true) {
            String pitId = createPit(indexName);
            JSONObject jpit = new JSONObject();
            jpit.put("id", pitId);
            jpit.put("keep_alive", SEARCH_PIT_TIME);
            query.put("pit", jpit);
            Request searchRequest = new Request("POST", "/_search?track_total_hits=true");
            searchRequest.setJsonEntity(query.toString());
            try {
                return new JSONObject(getRestResponse(searchRequest));
            } catch (ResponseException ex) {
                // always drop OUR cached PIT: a possibly-bad cached id would otherwise
                // poison every subsequent search on this index
                discardPitQuietly(indexName, pitId);
                if (!isStaleSearchContextError(ex.getMessage())) {
                    // deterministic rejection (bad query, result window exceeded, ...):
                    // retrying cannot succeed and would burn a new server-side PIT per attempt
                    throw ex;
                }
                attempt++;
                System.out.println("queryPit() using pitId=" + pitId + " failed[" + attempt +
                    "] with: " + ex);
                if (attempt > 5) {
                    ex.printStackTrace();
                    throw new IOException("queryPit() failed to POST query");
                }
                // we try again with a fresh PIT
            }
        }
    }

    // queryPit()'s cached PIT can expire server-side; ONLY that failure class is worth
    // a retry with a fresh PIT, matched on the typed OpenSearch cause. Anything else
    // (including a bare 404) is deterministic - retrying cannot succeed.
    static boolean isStaleSearchContextError(String message) {
        if (message == null) return false;
        return message.contains("search_context_missing")
            || message.contains("No search context found");
    }

    // best-effort: drop the pit THIS request used from cache, then delete it server-side.
    // The atomic remove(key, value) detaches ONLY our pit, so we never destroy a fresh
    // PIT installed by a concurrent request between our failure and this cleanup.
    void discardPitQuietly(String indexName, String pitId) {
        if ((pitId == null) || !PIT_CACHE.remove(indexName, pitId)) return;
        try {
            deletePitId(pitId);
        } catch (Exception ex) {
            // best-effort only: the stale id is already out of the cache; the server
            // expires the orphaned PIT at keep_alive
        }
    }

    // the effective pagination ceiling (from + size limit) for queries on this index
    public int getMaxResultWindow(String indexName) {
        if (indexName == null) return DEFAULT_MAX_RESULT_WINDOW;
        long[] cached = MAX_RESULT_WINDOW_CACHE.get(indexName);
        if ((cached != null) && (cached[1] > System.currentTimeMillis())) return (int)cached[0];
        try {
            int window = parseMaxResultWindow(getSettings(indexName));
            MAX_RESULT_WINDOW_CACHE.put(indexName,
                new long[] { window, System.currentTimeMillis() + MAX_RESULT_WINDOW_CACHE_MILLIS });
            return window;
        } catch (Exception ex) {
            // do NOT cache the fallback: retry the settings read on the next request
            System.out.println("OpenSearch.getMaxResultWindow(" + indexName +
                ") settings unavailable, using default: " + ex);
            return DEFAULT_MAX_RESULT_WINDOW;
        }
    }

    static int parseMaxResultWindow(JSONObject indexSettings) {
        if (indexSettings == null) return DEFAULT_MAX_RESULT_WINDOW;
        try {
            // _settings returns values as strings; tolerate numbers too
            int window = Integer.parseInt(indexSettings.opt("max_result_window").toString());
            // a broken/misconfigured value must never lock search out entirely
            return (window < 1) ? DEFAULT_MAX_RESULT_WINDOW : window;
        } catch (Exception ex) {
            return DEFAULT_MAX_RESULT_WINDOW;
        }
    }

    // just return the actual hit results
    // note: each object in the array has _id but actual doc is in _source!!
    public static JSONArray getHits(JSONObject queryResults) {
        JSONArray failed = new JSONArray();

        if (queryResults == null) return failed;
        JSONObject outerHits = queryResults.optJSONObject("hits");
        if (outerHits == null) {
            System.out.println("could not find (outer) hits");
            return failed;
        }
        JSONArray hits = outerHits.optJSONArray("hits");
        if (hits == null) {
            System.out.println("could not find hits");
            return failed;
        }
        return hits;
    }

    // https://opensearch.org/docs/2.3/opensearch/search/paginate/
    public JSONObject queryRawScroll(String indexName, final JSONObject query, int pageSize)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        Request searchRequest = new Request("POST",
            indexName + "/_search?scroll=" + SEARCH_SCROLL_TIME);

        query.put("size", pageSize);
        searchRequest.setJsonEntity(query.toString());
        String rtn = getRestResponse(searchRequest);
        return new JSONObject(rtn);
    }

    // this expects only json passed in, which is to continue paging on results from above
    public JSONObject queryRawScroll(JSONObject scrollData)
    throws IOException {
        if (scrollData == null) throw new IOException("null data passed");
        String scrollId = scrollData.optString("_scroll_id", null);
        if (scrollData == null) throw new IOException("no _scroll_id");
        JSONObject data = new JSONObject();
        data.put("scroll", SEARCH_SCROLL_TIME);
        data.put("scroll_id", scrollId);
        Request searchRequest = new Request("POST", "_search/scroll");
        searchRequest.setJsonEntity(data.toString());
        String rtn = getRestResponse(searchRequest);
        return new JSONObject(rtn);
    }

    // ml-service migration v2 (commit #7): force pending writes in `indexName`
    // through Lucene's refresh boundary so they are searchable. Synchronous;
    // returns after targeted shards have completed the refresh. NOT a Wildbook
    // queue drain — IndexingManager may still have unindexed entities queued.
    // Callers (typically waitForVisibility) follow with a visibility poll.
    public void indexRefresh(final String indexName)
    throws IOException {
        if (!isValidIndexName(indexName))
            throw new IOException("invalid index name: " + indexName);
        Request req = new Request("POST", indexName + "/_refresh");
        getRestResponse(req);   // discard body; non-2xx surfaces as IOException
    }

    // ml-service migration v2 (commit #7): bounded poll-and-wait until OpenSearch
    // can see every id in `ids` in `indexName`. Used by MlServiceProcessor
    // (commit #9) post-persist to avoid running findMatchProspects against an
    // index that doesn't yet contain the freshly-written annotations.
    //
    // On entry:
    //   - normalizes `ids` to a Set (drops nulls and duplicates so they can't
    //     prevent the count check from ever succeeding);
    //   - calls _refresh once (synchronous; pushes pending writes through
    //     Lucene's refresh boundary);
    //   - WARNs if /tmp/skipAutoIndexing is set, since that flag will make
    //     every poll return zero hits regardless of how long we wait.
    //
    // Then polls a _count eligibility query with exponential backoff (start
    // 100ms, double, cap 1s) until count >= |normalized ids| OR the total
    // wait reaches timeoutMs. Returns true on visible-success, false on
    // timeout. Caller decides what to do on false (e.g. enqueue a deferred-
    // match job rather than match against a partial index).
    //
    // Does NOT try to drain the Wildbook IndexingManager queue. That queue
    // may contain unrelated entities; queue-depth zero doesn't imply the
    // specific IDs are queryable. Polling visibility IS the correctness gate.
    public boolean waitForVisibility(String indexName, Collection<String> ids,
        long timeoutMs)
    throws IOException {
        if (!isValidIndexName(indexName))
            throw new IOException("invalid index name: " + indexName);
        if (ids == null || ids.isEmpty()) return true;

        // Normalize: drop nulls + duplicates so the count comparison is
        // against the true number of distinct documents we expect to see.
        Set<String> targetIds = new LinkedHashSet<String>();
        for (String id : ids) {
            if (id != null) targetIds.add(id);
        }
        if (targetIds.isEmpty()) return true;

        if (skipAutoIndexing()) {
            System.out.println(
                "WARN: OpenSearch.waitForVisibility called with /tmp/skipAutoIndexing set " +
                "— every poll will return zero hits regardless of wait time.");
        }

        indexRefresh(indexName);

        JSONObject query = buildIdEligibilityQuery(targetIds);
        long deadline = System.currentTimeMillis() + timeoutMs;
        long sleepMs = 100;
        while (true) {
            int seen = queryCount(indexName, query);
            if (seen >= targetIds.size()) return true;
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) return false;
            try {
                Thread.sleep(Math.min(sleepMs, remaining));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
            sleepMs = Math.min(sleepMs * 2, 1000);
        }
    }

    // Returns a query body that filters on _id ∈ ids, using OpenSearch's idiomatic `ids` query.
    // Public so the media-resolve endpoint (org.ecocean.api) can reuse the exact id-eligibility shape.
    public static JSONObject buildIdEligibilityQuery(Set<String> ids) {
        JSONArray idArr = new JSONArray();
        for (String id : ids) idArr.put(id);
        JSONObject query = new JSONObject();
        query.put("query",
            new JSONObject().put("ids",
                new JSONObject().put("values", idArr)));
        return query;
    }

    // ml-service migration v2 / empty-match-prospects design Track 2 C8.
    //
    // Stronger visibility predicate than waitForVisibility for the annotation
    // index. A doc that exists by _id but is missing nested
    // embeddings.method/methodVersion would pass _id-only and then knn-fail
    // at match time. This helper polls a predicate that mirrors the matching
    // constraints in Annotation.getMatchQuery: id ∈ ids AND matchAgainst=true
    // AND acmId exists AND a nested embedding for this method/version is
    // indexed. Scope is intentionally narrower than getMatchingSetQuery
    // (no taxonomy/viewpoint/encounter/dead-animal filters) — this helper
    // answers "doc has fresh embedding metadata", which is the visibility
    // race the Track 2 batch gate cares about.
    //
    // method/methodVersion follow the strict-when-present convention of
    // Annotation.getMatchQuery at Annotation.java:1205-1209: if either is
    // null/blank, the corresponding nested predicate is omitted.
    //
    // Like waitForVisibility: _refresh on entry, then exponential-backoff
    // poll of _count until count >= |normalized ids| OR timeout. Empty
    // wait set short-circuits to true.
    public boolean waitForAnnotationMatchableIds(Collection<String> ids,
        String method, String methodVersion, long timeoutMs)
    throws IOException {
        if (ids == null || ids.isEmpty()) return true;

        Set<String> targetIds = new LinkedHashSet<String>();
        for (String id : ids) {
            if (id != null) targetIds.add(id);
        }
        if (targetIds.isEmpty()) return true;

        if (skipAutoIndexing()) {
            System.out.println(
                "WARN: OpenSearch.waitForAnnotationMatchableIds called with " +
                "/tmp/skipAutoIndexing set — every poll will return zero hits " +
                "regardless of wait time.");
        }

        indexRefresh("annotation");

        JSONObject query = buildAnnotationMatchableQuery(targetIds, method,
            methodVersion);
        long deadline = System.currentTimeMillis() + timeoutMs;
        long sleepMs = 100;
        while (true) {
            int seen = queryCount("annotation", query);
            if (seen >= targetIds.size()) return true;
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) return false;
            try {
                Thread.sleep(Math.min(sleepMs, remaining));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
            sleepMs = Math.min(sleepMs * 2, 1000);
        }
    }

    // Package-visible for testing. Returns the _count-shaped query body
    // matching the annotation-matchable predicate documented on
    // waitForAnnotationMatchableIds. Uses the same `ids` query shape as
    // buildIdEligibilityQuery for consistency with queryCount's
    // expectations (no `size`, no `track_total_hits`).
    static JSONObject buildAnnotationMatchableQuery(Set<String> ids,
        String method, String methodVersion) {
        JSONArray idArr = new JSONArray();
        for (String id : ids) idArr.put(id);

        JSONArray filterArr = new JSONArray();
        filterArr.put(new JSONObject().put("ids",
            new JSONObject().put("values", idArr)));
        filterArr.put(new JSONObject().put("term",
            new JSONObject().put("matchAgainst", true)));
        filterArr.put(new JSONObject().put("exists",
            new JSONObject().put("field", "acmId")));

        // Nested embedding clause. Match Annotation.getMatchQuery at
        // Annotation.java:1205-1209 exactly: omit a predicate only when
        // the value is `null`. A non-null blank string would be a strict
        // term on "" (matching no docs), preserving consistency with the
        // matcher rather than silently broadening the wait predicate.
        // Codex round-1 C8 review surfaced this — empty vs null asymmetry
        // would let the gate green-light docs the matcher then rejects.
        JSONArray nestedMust = new JSONArray();
        if (method != null) {
            nestedMust.put(new JSONObject().put("term",
                new JSONObject().put("embeddings.method", method)));
        }
        if (methodVersion != null) {
            nestedMust.put(new JSONObject().put("term",
                new JSONObject().put("embeddings.methodVersion", methodVersion)));
        }
        // The same nested embedding must also carry an INDEXED vector in one of the
        // per-length fields: metadata alone is not matchable (an unsupported-length
        // vector is indexed without its vector). Both method and version null waits
        // only on this. (Legacy api_endpoint-only configs that can't derive a method.)
        JSONArray vectorExists = new JSONArray();
        for (String field : Embedding.VECTOR_FIELDS.values()) {
            vectorExists.put(new JSONObject().put("exists",
                new JSONObject().put("field", "embeddings." + field)));
        }
        nestedMust.put(new JSONObject().put("bool",
            new JSONObject().put("should", vectorExists).put("minimum_should_match", 1)));
        JSONObject nestedQuery = new JSONObject().put("bool",
            new JSONObject().put("must", nestedMust));
        filterArr.put(new JSONObject().put("nested",
            new JSONObject().put("path", "embeddings").put("query", nestedQuery)));

        JSONObject query = new JSONObject();
        query.put("query",
            new JSONObject().put("bool",
                new JSONObject().put("filter", filterArr)));
        return query;
    }

    // when you only care about how many this would return
    public int queryCount(String indexName, final JSONObject query)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        Request searchRequest = new Request("POST", indexName + "/_count");
        JSONObject cleanedQuery = new JSONObject(query.toString());
        cleanedQuery.remove("_source"); // invalid for a _count query
        searchRequest.setJsonEntity(cleanedQuery.toString());
        JSONObject res = new JSONObject();
        try {
            res = new JSONObject(getRestResponse(searchRequest));
        } catch (Exception ex) {
            System.out.println("queryCount() on index " + indexName + " using query=" + query +
                " failed with: " + ex);
            ex.printStackTrace();
            throw new IOException("queryCount() failed");
        }
        return res.optInt("count", -1);
    }

    public Map<String, Long> getAllVersions(String indexName)
    throws IOException {
        Map<String, Long> versions = new HashMap<String, Long>();
        boolean reachedEnd = false;
        JSONObject query = new JSONObject("{\"sort\":[{\"version\": \"asc\"}]}");
        JSONObject res = queryRawScroll(indexName, query, 2000);

        while (!reachedEnd) {
            JSONObject outerHits = res.optJSONObject("hits");
            if (outerHits == null) throw new IOException("outer hits failed");
            JSONArray hits = outerHits.optJSONArray("hits");
            if (hits == null) throw new IOException("hits failed");
            if (hits.length() < 1) {
                reachedEnd = true;
            } else {
                for (int i = 0; i < hits.length(); i++) {
                    String id = hits.optJSONObject(i).optString("_id", "__FAIL__");
                    Long version = hits.optJSONObject(i).optJSONObject("_source").optLong("version",
                        -999L);
                    versions.put(id, version);
                }
                // continue with next scroll...
                query = new JSONObject();
                query.put("_scroll_id", res.optString("_scroll_id", "__FAIL__"));
                res = queryRawScroll(query);
            }
        }
        // keep deep paging (from + size) able to reach everything we have indexed
        ensureMaxResultWindow(indexName, versions.size());
        return versions;
    }

    /**
     * The index.max_result_window a sync pass should store for an index holding indexedDocCount
     * top-level documents: 1.2x the count (headroom for growth between passes), or -1 when the
     * index fits inside the default window and the setting should be left alone.
     */
    static int targetMaxResultWindow(long indexedDocCount) {
        if (indexedDocCount <= DEFAULT_MAX_RESULT_WINDOW) return -1;
        return (int)Math.min(Integer.MAX_VALUE, Math.round(1.2d * indexedDocCount));
    }

    /**
     * Grow-only: raise index.max_result_window to targetMaxResultWindow() when that exceeds the
     * value stored on the index. The stored value is read fresh and strictly (never the 60 s cache
     * or the tolerant default), and any read failure skips the update, so a transient error can
     * never lower a window, e.g. one an operator raised by hand. Grow-only assumes serialized
     * settings writers: the GET and the PUT are not atomic, so a concurrent manual increase can
     * be overwritten and is not automatically restored.
     */
    void ensureMaxResultWindow(String indexName, long indexedDocCount)
    throws IOException {
        int target = targetMaxResultWindow(indexedDocCount);
        if (target < 0) return;
        int current;
        try {
            current = readMaxResultWindow(indexName);
        } catch (Exception ex) {
            System.out.println("OpenSearch.ensureMaxResultWindow(" + indexName +
                ") skipped: could not read current setting: " + ex);
            return;
        }
        if (target <= current) return;
        putSettings(indexName, new JSONObject().put("index.max_result_window", target));
        MAX_RESULT_WINDOW_CACHE.remove(indexName);
    }

    // strict read for update decisions: throws on transport or response-shape errors and on a
    // value that is not an integer; only a settings response that omits the key means the default
    private int readMaxResultWindow(String indexName)
    throws IOException {
        JSONObject index = new JSONObject(getRestResponse(new Request("GET",
            indexName + "/_settings"))).getJSONObject(indexName).getJSONObject("settings")
            .getJSONObject("index");
        if (!index.has("max_result_window")) return DEFAULT_MAX_RESULT_WINDOW;
        return Integer.parseInt(index.get("max_result_window").toString());
    }

    public JSONObject getSettings(final String indexName)
    throws IOException {
        Request settingsRequest = new Request("GET", indexName + "/_settings");
        String rtn = getRestResponse(settingsRequest);

        try {
            JSONObject jrtn = new JSONObject(rtn);
            // since we are asking for a specific index's settings, let go ahead and dig down
            return jrtn.getJSONObject(indexName).getJSONObject("settings").getJSONObject("index");
        } catch (Exception ex) {
            System.out.println("OpenSearch.getSettings() failed with rtn=" + rtn);
            ex.printStackTrace();
        }
        // lets just avoid null return for simplicity
        return new JSONObject();
    }

    public void putSettings(final String indexName, final JSONObject settings)
    throws IOException {
        if (settings == null) throw new IOException("null data passed");
        // no preserve_existing: that flag leaves an already-stored setting untouched, which made
        // every max_result_window raise after the first one a silent no-op. The other caller is
        // createIndex(), whose wildbook_keyword_normalizer definition is authoritative, so an
        // index template that pre-populated that key is overwritten by design.
        Request settingsRequest = new Request("PUT", indexName + "/_settings");
        settingsRequest.setJsonEntity(settings.toString());
        String rtn = getRestResponse(settingsRequest);
        System.out.println("OpenSearch.putSettings() on " + indexName + ": " + settings + " => " +
            rtn);
    }

    public void indexOpen(final String indexName)
    throws IOException {
        Request searchRequest = new Request("POST", indexName + "/_open");
        String rtn = getRestResponse(searchRequest);

        System.out.println("OpenSearch.indexOpen() on " + indexName + ": " + rtn);
    }

    public void indexClose(final String indexName)
    throws IOException {
        Request searchRequest = new Request("POST", indexName + "/_close");
        String rtn = getRestResponse(searchRequest);

        System.out.println("OpenSearch.indexClose() on " + indexName + ": " + rtn);
    }

    // updateData is { field0: value0, field1: value1, ... }
    public void indexUpdate(final String indexName, String id, JSONObject updateData)
    throws IOException {
        if (!existsIndex(indexName)) throw new IOException("index does not exist: " + indexName);
        if ((id == null) || (updateData == null)) throw new IOException("missing id or updateData");
        updateData.put("indexTimestamp", System.currentTimeMillis());
        JSONObject doc = new JSONObject();
        doc.put("doc", updateData);
        Request updateRequest = new Request("POST", indexName + "/_update/" + id);
        updateRequest.setJsonEntity(doc.toString());
        getRestResponse(updateRequest);
    }

    // ---- helpers for the permissions audit (skeleton; see PermissionsAudit) ----

    /** Result of a conditional write: applied with the document's new concurrency metadata, or a
     *  version conflict (HTTP 409: the document changed since it was read). */
    public static final class ConditionalWrite {
        public final boolean applied;
        public final long seqNo;
        public final long primaryTerm;

        private ConditionalWrite(boolean applied, long seqNo, long primaryTerm) {
            this.applied = applied;
            this.seqNo = seqNo;
            this.primaryTerm = primaryTerm;
        }

        public static ConditionalWrite applied(long seqNo, long primaryTerm) {
            return new ConditionalWrite(true, seqNo, primaryTerm);
        }

        public static ConditionalWrite conflict() {
            return new ConditionalWrite(false, -1, -1);
        }
    }

    /** Receives one page of doc-values hits; throw to abort the scroll. */
    public interface DocValuesPageConsumer {
        void accept(JSONArray hits) throws IOException;
    }

    /** An uncached index snapshot owned by one audit, established BEFORE its database snapshot. */
    public DocValuesSnapshot openDocValuesSnapshot(java.util.List<String> indices, String keepAlive)
    throws IOException {
        if ((indices == null) || indices.isEmpty()) throw new IOException("no snapshot indices");
        for (String index : indices) {
            if (!isValidIndexName(index)) throw new IOException("invalid index name: " + index);
        }
        if (Thread.currentThread().isInterrupted())
            throw new java.io.InterruptedIOException("interrupted before the index snapshot");
        Request request = new Request("POST", "/" + String.join(",", indices) + "/_search/point_in_time");
        request.addParameter("keep_alive", keepAlive);
        request.addParameter("allow_partial_pit_creation", "false");
        JSONObject response = new JSONObject(getRestResponse(request));
        String id = response.optString("pit_id", null);
        if ((id == null) || id.isEmpty()) throw new IOException("index snapshot has no PIT id");
        DocValuesSnapshot snapshot = new DocValuesSnapshot(id, indices, keepAlive);
        JSONObject shards = response.optJSONObject("_shards");
        if ((shards == null) || (shards.optInt("total", -1) <= 0) ||
            (shards.optInt("failed", -1) != 0) ||
            (shards.optInt("successful", -1) != shards.optInt("total", -2))) {
            snapshot.close();
            throw new IOException("incomplete index snapshot: " + response);
        }
        return snapshot;
    }

    public final class DocValuesSnapshot implements AutoCloseable {
        private String pitId;
        private final java.util.List<String> indices;
        private final String keepAlive;

        private DocValuesSnapshot(String pitId, java.util.List<String> indices, String keepAlive) {
            this.pitId = pitId;
            this.indices = new java.util.ArrayList<String>(indices);
            this.keepAlive = keepAlive;
        }

        /** Read one index from the SAME PIT; expiration is an error, never a reason to reopen it. */
        public void scan(String index, java.util.List<String> fields, int pageSize,
            DocValuesPageConsumer consumer)
        throws IOException {
            scanQuery(index, new JSONObject().put("query", new JSONObject().put("term",
                new JSONObject().put("_index", index))), fields, pageSize, false, consumer);
        }

        /** Scan a server-sanitized search with an isolated PIT and fail-closed pagination. */
        public void scanQuery(String index, JSONObject sanitized, java.util.List<String> fields,
            int pageSize, boolean includeSource, DocValuesPageConsumer consumer)
        throws IOException {
            if ((pitId == null) || !indices.contains(index))
                throw new IOException("index is outside the audit snapshot: " + index);
            JSONObject body = new JSONObject(sanitized.toString()).put("_source", includeSource)
                .put("docvalue_fields", new JSONArray(fields)).put("seq_no_primary_term", true)
                .put("size", pageSize).put("track_total_hits", false)
                .put("sort", new JSONArray().put(new JSONObject().put("id", "asc")));
            body.remove("from");
            body.remove("search_after");
            // A snapshot may span multiple indices; this scan must stay within the selected one.
            body.put("query", new JSONObject().put("bool", new JSONObject().put("filter", new JSONArray()
                .put(new JSONObject().put("term", new JSONObject().put("_index", index)))
                .put(body.optJSONObject("query") == null ? new JSONObject().put("match_all", new JSONObject()) : body.getJSONObject("query")))));
            JSONArray after = null;
            while (true) {
                if (Thread.currentThread().isInterrupted())
                    throw new java.io.InterruptedIOException("interrupted while reading " + index);
                body.put("pit", new JSONObject().put("id", pitId).put("keep_alive", keepAlive));
                if (after != null) body.put("search_after", after);
                Request request = new Request("POST", "/_search");
                request.addParameter("allow_partial_search_results", "false");
                request.setJsonEntity(body.toString());
                JSONObject page = new JSONObject(getRestResponse(request));
                String returnedId = page.optString("pit_id", null);
                if ((returnedId != null) && !returnedId.isEmpty()) pitId = returnedId;
                String problem = org.ecocean.security.PermissionsAudit.validateSearchPage(page);
                if (problem != null) throw new IOException("snapshot page rejected: " + problem);
                JSONArray hits = page.getJSONObject("hits").getJSONArray("hits");
                if (hits.length() == 0) return;
                // id is a unique keyword in each index. Refuse missing/invalid sort keys rather
                // than skipping documents when search_after cannot advance unambiguously.
                String previous = (after == null) ? null : after.getString(0);
                for (int i = 0; i < hits.length(); i++) {
                    JSONObject hit = hits.getJSONObject(i);
                    JSONArray sort = hit.optJSONArray("sort");
                    if ((sort == null) ||
                        (sort.length() != 1) || !(sort.opt(0) instanceof String) ||
                        !sort.getString(0).equals(hit.optString("_id")) ||
                        ((previous != null) && previous.equals(sort.getString(0))))
                        throw new IOException("unusable snapshot pagination key in " + index);
                    previous = sort.getString(0);
                }
                after = hits.getJSONObject(hits.length() - 1).getJSONArray("sort");
                consumer.accept(hits);
            }
        }

        @Override public void close() {
            if (pitId == null) return;
            String id = pitId;
            pitId = null;
            try {
                deletePitId(id);
            } catch (Exception ex) {
                System.out.println("Permissions audit: clearing the PIT failed: " + ex);
                if ((ex instanceof java.io.InterruptedIOException) &&
                    !(ex instanceof java.net.SocketTimeoutException)) Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Forward-only scroll of a whole index reading ONLY doc values (no _source: source filtering
     * would still parse every annotation's embeddings) plus each hit's _seq_no/_primary_term.
     * Every page is validated (PermissionsAudit.validatePage) and the scroll context is cleared on
     * every exit. Partial results are refused by the request itself.
     */
    public void scrollDocValues(String indexName, java.util.List<String> fields, int pageSize,
        String keepAlive, DocValuesPageConsumer consumer)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        if ((fields == null) || fields.isEmpty() || (consumer == null))
            throw new IOException("scrollDocValues: fields and consumer are required");
        JSONObject body = new JSONObject();
        body.put("query", new JSONObject().put("match_all", new JSONObject()));
        body.put("_source", false);
        body.put("docvalue_fields", new JSONArray(fields));
        body.put("seq_no_primary_term", true);
        body.put("sort", new JSONArray().put("_doc"));
        body.put("size", pageSize);
        // (track_total_hits cannot be disabled in a scroll context: OpenSearch rejects the request)
        Request first = new Request("POST", "/" + indexName + "/_search");
        first.addParameter("scroll", keepAlive);
        first.addParameter("allow_partial_search_results", "false");
        first.setJsonEntity(body.toString());
        String scrollId = null;
        try {
            if (Thread.currentThread().isInterrupted())
                throw new java.io.InterruptedIOException("interrupted before the scroll");
            JSONObject page = new JSONObject(getRestResponse(first));
            while (true) {
                // remember the latest id BEFORE judging the page, so a rejected page's context is
                // still the one cleared below
                Object returnedId = page.opt("_scroll_id");
                if ((returnedId instanceof String) && !((String)returnedId).isEmpty())
                    scrollId = (String)returnedId;
                String problem = org.ecocean.security.PermissionsAudit.validatePage(page);
                if (problem != null) throw new IOException("scroll page rejected: " + problem);
                JSONArray hits = page.getJSONObject("hits").getJSONArray("hits");
                if (hits.length() == 0) break;
                consumer.accept(hits);
                if (Thread.currentThread().isInterrupted())
                    throw new java.io.InterruptedIOException("interrupted before the next page");
                Request next = new Request("POST", "/_search/scroll");
                next.setJsonEntity(new JSONObject().put("scroll", keepAlive).put("scroll_id",
                    scrollId).toString());
                page = new JSONObject(getRestResponse(next));
            }
        } finally {
            if (scrollId != null) {
                try {
                    Request clear = new Request("DELETE", "/_search/scroll");
                    clear.setJsonEntity(new JSONObject().put("scroll_id",
                        new JSONArray().put(scrollId)).toString());
                    getRestResponse(clear);
                } catch (Exception ex) {
                    System.out.println("scrollDocValues(" + indexName + "): clearing the scroll failed: " + ex);
                    // an interrupted clear (a socket timeout is not one) must keep the interruption
                    if ((ex instanceof java.io.InterruptedIOException) &&
                        !(ex instanceof java.net.SocketTimeoutException)) Thread.currentThread().interrupt();
                }
            }
        }
    }

    /** Partial update applied only if the document still has the given _seq_no/_primary_term. */
    public ConditionalWrite updateIfUnchanged(String indexName, String id, JSONObject doc,
        long seqNo, long primaryTerm)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        if ((id == null) || (doc == null)) throw new IOException("missing id or doc");
        Request req = new Request("POST", "/" + indexName + "/_update/" + id);
        req.addParameter("if_seq_no", String.valueOf(seqNo));
        req.addParameter("if_primary_term", String.valueOf(primaryTerm));
        req.setJsonEntity(new JSONObject().put("doc", doc).toString());
        return conditionalWrite(req);
    }

    /** Whole-document replace applied only if the document still has the given _seq_no/_primary_term. */
    public ConditionalWrite putIfUnchanged(String indexName, String id, String documentJson,
        long seqNo, long primaryTerm)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        if ((id == null) || (documentJson == null)) throw new IOException("missing id or document");
        Request req = new Request("PUT", "/" + indexName + "/_doc/" + id);
        req.addParameter("if_seq_no", String.valueOf(seqNo));
        req.addParameter("if_primary_term", String.valueOf(primaryTerm));
        req.setJsonEntity(documentJson);
        return conditionalWrite(req);
    }

    private ConditionalWrite conditionalWrite(Request req)
    throws IOException {
        try {
            JSONObject res = new JSONObject(getRestResponse(req));
            return ConditionalWrite.applied(res.getLong("_seq_no"), res.getLong("_primary_term"));
        } catch (ResponseException ex) {
            if (ex.getResponse().getStatusLine().getStatusCode() == 409) return ConditionalWrite.conflict();
            throw ex;
        }
    }

    /** Field name -> its concrete mapping (type, doc_values, ...) as deployed on the cluster. */
    public java.util.Map<String, JSONObject> fieldMappings(String indexName)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        JSONObject res = new JSONObject(getRestResponse(new Request("GET", "/" + indexName + "/_mapping")));
        java.util.Map<String, JSONObject> out = new HashMap<String, JSONObject>();
        for (String key : res.keySet()) { // the concrete index name (an alias resolves to it)
            JSONObject mappings = res.getJSONObject(key).optJSONObject("mappings");
            JSONObject properties = (mappings == null) ? null : mappings.optJSONObject("properties");
            if (properties == null) continue;
            for (String field : properties.keySet()) out.put(field, properties.getJSONObject(field));
        }
        return out;
    }

    // returns 2 lists: (1) items needing (re-)indexing; (2) items needing removal
    public static List<List<String> > resolveVersions(Map<String, Long> objVersions,
        Map<String, Long> indexVersions) {
        List<List<String> > rtn = new ArrayList<List<String> >(2);
        List<String> needIndexing = new ArrayList<String>();

        for (String objId : objVersions.keySet()) {
            Long oVer = objVersions.get(objId); // i think these should never be null but we be careful anyway
            Long iVer = indexVersions.get(objId);
            if ((iVer == null) || (oVer == null) || (oVer > iVer)) needIndexing.add(objId);
        }
        rtn.add(needIndexing);

        List<String> needRemoval = new ArrayList<String>();
        for (String idxId : indexVersions.keySet()) {
            if (!objVersions.containsKey(idxId)) needRemoval.add(idxId);
        }
        rtn.add(needRemoval);

        return rtn;
    }

    public List<Base> queryResultsToObjects(Shepherd myShepherd, String indexName,
        final JSONObject results)
    throws IOException {
        JSONArray jarr = null;

        try {
            jarr = results.getJSONObject("hits").getJSONArray("hits");
        } catch (Exception ex) {
            System.out.println(ex);
            throw new IOException("could not parse results");
        }
        List<Base> list = new ArrayList<Base>();
        for (int i = 0; i < jarr.length(); i++) {
            Base obj = null;
            if ("encounter".equals(indexName)) {
                obj = myShepherd.getEncounter(jarr.optJSONObject(i).optString("_id", "__FAIL__"));
            } else if ("occurrence".equals(indexName)) {
                obj = myShepherd.getEncounter(jarr.optJSONObject(i).optString("_id", "__FAIL__"));
            } else if ("individual".equals(indexName)) {
                obj = myShepherd.getEncounter(jarr.optJSONObject(i).optString("_id", "__FAIL__"));
            }
            if (obj == null) {
                System.out.println("failed to load " + indexName + " object: " + jarr.get(i));
            } else {
                list.add(obj);
            }
        }
        return list;
    }

/*
    public JSONObject queryRaw(String indexName, String query)
    throws IOException {
        Request searchRequest = new Request("POST", indexName + "/_search");

        searchRequest.setJsonEntity("{\"query\": { \"match_all\": {} }}");
        String rtn = getRestResponse(searchRequest);
        System.out.println(rtn);
        return new JSONObject(rtn);
    }
 */
    public String getRestResponse(Request request)
    throws IOException {
        Response response = restClient.performRequest(request);
        BufferedReader reader = new BufferedReader(new InputStreamReader(
            response.getEntity().getContent(), "UTF-8"), 8);
        StringBuilder sb = new StringBuilder();
        String line = null;

        while ((line = reader.readLine()) != null) {
            sb.append(line);
        }
        return sb.toString();
    }

    public void delete(String indexName, String id)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        if (!existsIndex(indexName)) return;
        client.delete(b -> b.index(indexName).id(id));
        System.out.println("deleted id=" + id + " from OpenSearch index " + indexName);
    }

    public void delete(String indexName, Base obj)
    throws IOException {
        if (!isValidIndexName(indexName)) throw new IOException("invalid index name: " + indexName);
        String id = obj.getId();
        if (id == null) throw new RuntimeException("must have id property to delete");
        delete(indexName, id);
    }

    public long setIndexTimestamp(Shepherd myShepherd, String indexName) {
        long now = System.currentTimeMillis();

        SystemValue.set(myShepherd, INDEX_TIMESTAMP_PREFIX + indexName, now);
        return now;
    }

    public Long getIndexTimestamp(Shepherd myShepherd, String indexName) {
        return SystemValue.getLong(myShepherd, INDEX_TIMESTAMP_PREFIX + indexName);
    }

    public static long setPermissionsTimestamp(Shepherd myShepherd) {
        long now = System.currentTimeMillis();

        SystemValue.set(myShepherd, PERMISSIONS_LAST_RUN_KEY, now);
        return now;
    }

    public static Long getPermissionsTimestamp(Shepherd myShepherd) {
        return SystemValue.getLong(myShepherd, PERMISSIONS_LAST_RUN_KEY);
    }

    public static JSONObject querySanitize(JSONObject query, User user, Shepherd myShepherd)
    throws IOException {
        if ((query == null) || (user == null)) throw new IOException("empty query or user");
        // see issue 958 - now we let query pass as-is for anyone, results are scrubbed later e.g. sanitizeDoc() below
        return query;
    }

    /**
     * Wrap a search query's top-level "query" clause in a bool whose filter enforces the
     * encounter ACL (mirrors Encounter.opensearchAccess for a non-admin user). Applied on the
     * token-authenticated path BEFORE execution so totals, pagination, and hits are all scoped.
     * Admins are not passed through here (caller skips the call for admins).
     *
     * Decision (documented, safe): a request with no inner "query" yields a filter-only bool,
     * i.e. "all encounters this user may see" — still fully scoped, never a bypass. A truly
     * malformed (non-JSON) body fails earlier in ServletUtilities.jsonFromHttpServletRequest,
     * before reaching this method, so the spec's "fail closed on malformed" is satisfied upstream.
     */
    public static JSONObject applyEncounterAclFilter(JSONObject query, String userId)
    throws IOException {
        return applyAclFilter(query, userId, "encounter");
    }

    public static JSONObject applyAclFilter(JSONObject query, String userId, String indexName)
    throws IOException {
        if ((query == null) || !Util.stringExists(userId))
            throw new IOException("applyAclFilter: null query or userId");
        // encounter docs carry a single submitterUserId; annotation/individual carry the union set submitterUserIds
        String submitterField = "encounter".equals(indexName) ? "submitterUserId" : "submitterUserIds";
        JSONArray should = new JSONArray();
        should.put(new JSONObject().put("term", new JSONObject().put("publiclyReadable", true)));
        should.put(new JSONObject().put("term", new JSONObject().put(submitterField, userId)));
        should.put(new JSONObject().put("term", new JSONObject().put("viewUsers", userId)));
        JSONObject aclBool = new JSONObject();
        aclBool.put("should", should);
        aclBool.put("minimum_should_match", 1);
        JSONObject acl = new JSONObject().put("bool", aclBool);

        JSONObject wrapBool = new JSONObject();
        JSONObject inner = query.optJSONObject("query");
        if (inner != null) {
            JSONArray must = new JSONArray();
            must.put(inner);
            wrapBool.put("must", must);
        }
        wrapBool.put("filter", new JSONArray().put(acl));

        JSONObject out = new JSONObject(query.toString()); // shallow copy via re-parse
        out.put("query", new JSONObject().put("bool", wrapBool));
        return out;
    }

    private static final String[] ACL_FIELDS = {
        "publiclyReadable", "submitterUserId", "submitterUserIds", "viewUsers", "editUsers"
    };
    // identity fields kept for a non-admin token individual hit; everything else dropped (allowlist).
    // NOTE: socialUnits/relationships/cooccurrence*/users/encounterIds/number* and all other
    // cross-encounter aggregates are DELIBERATELY excluded — they reveal data from encounters the
    // viewer may not see. Out of scope for v1 (agent gets per-viewer detail via the scoped encounter index).
    private static final String[] INDIVIDUAL_TOKEN_KEEP = {
        "id", "version", "indexTimestamp", "displayName", "names", "nameMap",
        "sex", "taxonomy", "timeOfBirth", "timeOfDeath"
    };
    // Set form of the individual identity allowlist, for query-side field validation.
    public static final java.util.Set<String> INDIVIDUAL_TOKEN_KEEP_SET =
        new java.util.HashSet<>(java.util.Arrays.asList(INDIVIDUAL_TOKEN_KEEP));

    // Structural/operator keys in the OpenSearch query DSL whose CHILD object keys are NOT field names.
    private static final java.util.Set<String> DSL_STRUCTURAL = new java.util.HashSet<>(java.util.Arrays.asList(
        "query","bool","must","should","filter","must_not","minimum_should_match","boost",
        "match_all","match_none","constant_score","dis_max","queries","tie_breaker",
        "term","terms","match","match_phrase","match_phrase_prefix","range",
        "prefix","wildcard","regexp","fuzzy","ids","exists"));
    // Leaf-operator keys whose CHILD OBJECT's keys ARE field names (e.g. term/range/match -> {field:...}).
    // NOTE: "terms" is intentionally absent — it is handled separately in nodeAllowed because the
    // terms-lookup form (object value) must be rejected while the plain-array form is allowed.
    private static final java.util.Set<String> FIELD_BEARING = new java.util.HashSet<>(java.util.Arrays.asList(
        "term","match","match_phrase","match_phrase_prefix","range","prefix","wildcard","regexp","fuzzy"));
    // Keys that are DISALLOWED outright (can reference arbitrary fields / execute code).
    private static final java.util.Set<String> DENY_FEATURES = new java.util.HashSet<>(java.util.Arrays.asList(
        "script","script_score","aggs","aggregations","sort","_source","fields","docvalue_fields",
        "runtime_mappings","function_score","more_like_this","percolate","field",
        // nested/path let a caller probe nested aggregate fields (socialUnits/relationships) -> deny
        "nested","path",
        // free-text/Lucene operators carry field references the validator can't parse -> fail-closed
        "query_string","simple_query_string","multi_match"));

    // The ONLY top-level body keys a non-admin token individual search may carry.
    // Anything else (post_filter, collapse, rescore, suggest, highlight, aggs, sort, _source,
    // fields, script_fields, search_after, pit, runtime_mappings, ...) is rejected fail-closed.
    private static final java.util.Set<String> ALLOWED_TOP_LEVEL_KEYS =
        new java.util.HashSet<>(java.util.Arrays.asList("query", "from", "size"));

    // ---- Token search aggregations (deny-by-default; see docs/superpowers/specs/2026-06-28-token-search-aggregations.md)
    /** Max terms buckets a caller may request. */
    public static final int AGG_MAX_BUCKETS = 1000;
    // Only these top-level body keys may accompany an aggregation request (blocks runtime_mappings,
    // post_filter, script_fields, fields, _source, body sort/from/size, collapse, rescore, suggest,
    // caller pit, ...). Pagination is via the ?from=/?size= URL params (queryPit ignores body
    // from/size), so reject body from/size on an agg request rather than silently dropping it; for a
    // counts-only request pass ?size=0 on the URL.
    private static final java.util.Set<String> AGG_BODY_TOP_LEVEL = new java.util.HashSet<>(
        java.util.Arrays.asList("query", "aggs", "aggregations"));
    // Per-index allow-list of fields a terms aggregation may bucket on. ONLY fields confirmed to be
    // explicitly keyword-mapped (terms-aggregatable) in opensearchMapping(); never identity/PII/ACL.
    private static final java.util.Map<String, java.util.Set<String>> AGG_ALLOWED_FIELDS;
    static {
        java.util.Map<String, java.util.Set<String>> m = new java.util.HashMap<>();
        m.put("encounter", new java.util.HashSet<>(java.util.Arrays.asList(
            "locationId", "taxonomy", "country", "lifeStage")));
        m.put("annotation", new java.util.HashSet<>(java.util.Arrays.asList(
            "viewpoint", "iaClass", "encounterLocationId", "encounterTaxonomy")));
        m.put("individual", new java.util.HashSet<>(java.util.Arrays.asList(
            "taxonomy", "sex")));
        AGG_ALLOWED_FIELDS = java.util.Collections.unmodifiableMap(m);
    }

    /**
     * Validate an aggregation-bearing token-search body, deny-by-default. Returns null when the body
     * has NO aggregation (a normal search) OR a fully-valid one; otherwise returns a human-readable
     * reason to reject with HTTP 400 (so an unsupported aggregation is an explicit error, never a
     * silent empty result). Permits ONLY a direct `terms` aggregation on an allow-listed keyword field
     * with an optional bounded integer `size` — no wrappers (global/filter/nested/...), no
     * sub-aggregations, no pipeline/metric/script aggregations, no extra terms params, and no other
     * top-level body keys. The caller surfaces `aggregations` from the response only on success.
     */
    public static String aggregationError(JSONObject body, String indexName) {
        if (body == null) return null;
        boolean hasAggs = body.has("aggs");
        boolean hasAggregations = body.has("aggregations");
        if (!hasAggs && !hasAggregations) return null; // no aggregation requested
        if (hasAggs && hasAggregations) return "specify only one of 'aggs' or 'aggregations'";
        // (A) strict whole-body top-level allow-list
        for (String key : body.keySet()) {
            if (!AGG_BODY_TOP_LEVEL.contains(key)) {
                return "top-level field '" + key + "' is not allowed alongside an aggregation";
            }
        }
        JSONObject aggs = body.optJSONObject(hasAggs ? "aggs" : "aggregations");
        if ((aggs == null) || (aggs.length() == 0)) return "aggregation must be a non-empty object";
        java.util.Set<String> allowedFields = AGG_ALLOWED_FIELDS.get(indexName);
        if (allowedFields == null) return "aggregations are not supported for this index";
        for (String name : aggs.keySet()) {
            JSONObject named = aggs.optJSONObject(name);
            if (named == null) return "aggregation '" + name + "' must be an object";
            // (B) exactly one direct 'terms' — no sub-aggs, no wrapper/other agg type
            if ((named.length() != 1) || !named.has("terms")) {
                return "aggregation '" + name
                    + "' must be exactly a 'terms' aggregation (no sub-aggregations or other types)";
            }
            JSONObject terms = named.optJSONObject("terms");
            if (terms == null) return "aggregation '" + name + "' has an invalid 'terms' body";
            // (C) terms params allow-list: field (required) + optional bounded integer size
            for (String tk : terms.keySet()) {
                if (!"field".equals(tk) && !"size".equals(tk)) {
                    return "terms parameter '" + tk + "' is not allowed (only 'field' and 'size')";
                }
            }
            Object field = terms.opt("field");
            if (!(field instanceof String) || !allowedFields.contains((String) field)) {
                return "terms field '" + field + "' is not allowed for index '" + indexName + "'";
            }
            if (terms.has("size")) {
                Object sz = terms.opt("size");
                long size;
                if (sz instanceof Integer) size = (Integer) sz;
                else if (sz instanceof Long) size = (Long) sz;
                else return "terms 'size' must be an integer";
                if ((size < 1) || (size > AGG_MAX_BUCKETS)) {
                    return "terms 'size' must be between 1 and " + AGG_MAX_BUCKETS;
                }
            }
        }
        return null;
    }

    /**
     * Fail-closed: returns true ONLY if every field the query/sort/aggs could reference is in `allowed`.
     * Used to constrain non-admin token individual searches to identity fields (so a caller can't
     * probe hidden cross-encounter aggregates via range/sort/aggs/etc.).
     */
    public static boolean queryReferencesOnlyAllowedFields(JSONObject body, java.util.Set<String> allowed) {
        if (body == null) return true;
        // Strict top-level allowlist (fail-closed): ONLY query/from/size are permitted. Any other
        // top-level key (post_filter, collapse, rescore, suggest, highlight, aggs, sort, _source,
        // fields, script_fields, search_after, pit, ...) is an unvetted field-bearing/feature key.
        for (String key : body.keySet()) {
            if (!ALLOWED_TOP_LEVEL_KEYS.contains(key)) return false;
        }
        // from/size are pagination scalars; only `query` needs recursive field validation.
        return nodeAllowed(body.opt("query"), allowed, false);
    }

    // expectField=true means: the CURRENT object's KEYS are field names to check against the allowlist.
    private static boolean nodeAllowed(Object node, java.util.Set<String> allowed, boolean expectField) {
        if (node == null) return true;
        if (node instanceof org.json.JSONArray) {
            org.json.JSONArray arr = (org.json.JSONArray) node;
            for (int i = 0; i < arr.length(); i++) if (!nodeAllowed(arr.opt(i), allowed, expectField)) return false;
            return true;
        }
        if (!(node instanceof JSONObject)) return true; // scalar value
        JSONObject obj = (JSONObject) node;
        for (String key : obj.keySet()) {
            if (DENY_FEATURES.contains(key)) return false; // script/field/etc. anywhere -> reject
            if (expectField) {
                // current level keys are FIELD NAMES
                if (!allowed.contains(rootField(key))) return false;
                // values under a field (e.g. range bounds) are leaf params; don't recurse for fields
            } else if ("terms".equals(key)) {
                // Special-case: the terms operator has two legal forms:
                //   plain:  {"terms": {"field": ["v1","v2"]}}   -> array/scalar value  -> allowed (if field allowlisted)
                //   lookup: {"terms": {"field": {"index":"...","path":"..."}}} -> object value -> REJECT
                // The lookup form lets a caller probe hidden nested fields via "path"; reject it fail-closed.
                Object tv = obj.opt(key);
                if (!(tv instanceof JSONObject)) return false; // terms body must be a JSONObject
                JSONObject to = (JSONObject) tv;
                for (String f : to.keySet()) {
                    if (!allowed.contains(rootField(f))) return false; // field must be allowlisted
                    if (to.opt(f) instanceof JSONObject) return false;  // object value = terms-lookup -> reject
                }
            } else if (FIELD_BEARING.contains(key)) {
                // the child object's keys are field names
                if (!nodeAllowed(obj.opt(key), allowed, true)) return false;
            } else if (DSL_STRUCTURAL.contains(key)) {
                if (!nodeAllowed(obj.opt(key), allowed, false)) return false;
            } else {
                // unknown key in a structural position -> fail closed
                return false;
            }
        }
        return true;
    }

    // allow nested subfields under an allowlisted root (e.g. nameMap.foo, names.keyword)
    private static String rootField(String field) {
        int dot = field.indexOf('.');
        return (dot >= 0) ? field.substring(0, dot) : field;
    }

    private static void scrubAclFields(JSONObject doc) {
        for (String f : ACL_FIELDS) doc.remove(f);
    }

    // 4-arg overload preserved for the existing caller (non-token path) until SearchApi passes tokenAuth.
    public static JSONObject sanitizeDoc(final JSONObject sourceDoc, String indexName,
        Shepherd myShepherd, User user)
    throws IOException {
        return sanitizeDoc(sourceDoc, indexName, myShepherd, user, false);
    }

    // takes raw search result doc and presents only data user should see
    public static JSONObject sanitizeDoc(final JSONObject sourceDoc, String indexName,
        Shepherd myShepherd, User user, boolean tokenAuth)
    throws IOException {
        if ((user == null) || (sourceDoc == null)) throw new IOException("null user or sourceDoc");
        if ("annotation".equals(indexName)) {
            JSONObject clean = new JSONObject(sourceDoc.toString());
            scrubAclFields(clean);             // never leak the internal ACL fields
            return clean;                      // content (incl. embeddings) returned as-is
        }
        if ("individual".equals(indexName)) {
            boolean admin = user.isAdmin(myShepherd);
            if (tokenAuth && !admin) {
                JSONObject clean = new JSONObject();
                for (String f : INDIVIDUAL_TOKEN_KEEP) {
                    if (sourceDoc.has(f)) clean.put(f, sourceDoc.get(f));
                }
                return clean;                  // allowlist: identity only, aggregates dropped
            }
            JSONObject clean = new JSONObject(sourceDoc.toString());
            scrubAclFields(clean);
            // search-only: these come from every encounter, including ones the user can't see
            clean.remove("encounterAlternateIds");
            return clean;
        }
        // these we return some kinda cleaned value
        JSONObject clean = new JSONObject();
        if ("encounter".equals(indexName)) {
            boolean hasAccess = Encounter.opensearchAccess(sourceDoc, user, myShepherd);
            if (hasAccess) {
                clean = new JSONObject(sourceDoc.toString());
                scrubAclFields(clean);
                clean.put("access", "full");
                return clean;
            }
            clean.put("access", "none");
            String[] okFields = new String[] {
                "id", "version", "indexTimestamp", "version", "individualId",
                    "individualDisplayName", "occurrenceId", "otherCatalogNumbers", "dateSubmitted",
                    "date", "locationId", "locationName", "taxonomy", "assignedUsername",
                    "numberAnnotations"
            };
            for (String fieldName : okFields) {
                if (sourceDoc.has(fieldName)) clean.put(fieldName, sourceDoc.get(fieldName));
            }
        } else if ("occurrence".equals(indexName)) {
            // right now, we only search occurrences for finding based on name, so we punt on
            // this quite a bit. we basically only show as access=full when the user can
            // (in theory) edit the occurrence
            boolean hasAccess = user.isAdmin(myShepherd) || hasAccessOccurrence(user, sourceDoc);
            if (hasAccess) {
                clean = new JSONObject(sourceDoc.toString());
                scrubAclFields(clean);
                clean.put("access", "full");
            } else {
                clean = new JSONObject();
                clean.put("id", sourceDoc.optString("id", "unknown"));
                clean.put("access", "none");
            }
        }
        // if we fall through (e.g. future classes) clean will just be empty
        return clean;
    }

    private static boolean hasAccessOccurrence(User user, JSONObject doc) {
        if ((user == null) || (doc == null)) return false;
        String username = user.getUsername();
        if (username == null) return false;
        if (username.equals(doc.optString("submitterId", "__FAIL__"))) return true;
        JSONArray earr = doc.optJSONArray("encounters");
        if ((earr == null) || (earr.length() < 1)) return false;
        for (int i = 0; i < earr.length(); i++) {
            JSONObject enc = earr.optJSONObject(i);
            if (enc == null) continue;
            if (username.equals(enc.optString("submitterId", "__FAIL__"))) return true;
        }
        return false;
    }

    public static boolean indexingActive() {
        return indexingActiveBackground() || indexingActiveForeground();
    }

    public static boolean indexingActiveForeground() {
        return getActive(ACTIVE_TYPE_FOREGROUND);
    }

    public static void setActiveIndexingForeground() {
        setActive(ACTIVE_TYPE_FOREGROUND);
    }

    public static void unsetActiveIndexingForeground() {
        unsetActive(ACTIVE_TYPE_FOREGROUND);
    }

    public static boolean indexingActiveBackground() {
        return getActive(ACTIVE_TYPE_BACKGROUND);
    }

    public static void setActiveIndexingBackground() {
        setActive(ACTIVE_TYPE_BACKGROUND);
    }

    public static void unsetActiveIndexingBackground() {
        unsetActive(ACTIVE_TYPE_BACKGROUND);
    }

    static void setActive(String type) {
        // we want our own shepherd as the main shepherd may not persist this til later
        Shepherd myShepherd = null;
        try {
            myShepherd = new Shepherd("context0");
            myShepherd.setAction("OpenSearch.setActive");
            myShepherd.beginDBTransaction();
            SystemValue.set(myShepherd, type, true);
            myShepherd.commitDBTransaction();
        } catch (Exception ex) {
            ex.printStackTrace();
        } finally {
            if (myShepherd != null) myShepherd.rollbackAndClose();
        }
    }

    static void unsetActive(String type) {
        Shepherd myShepherd = null;
        try {
            myShepherd = new Shepherd("context0");
            myShepherd.setAction("OpenSearch.unsetActive");
            myShepherd.beginDBTransaction();
            SystemValue.set(myShepherd, type, false);
            myShepherd.commitDBTransaction();
        } catch (Exception ex) {
            ex.printStackTrace();
        } finally {
            if (myShepherd != null) myShepherd.rollbackAndClose();
        }
    }

    // TODO probably should get in some sort of expire/stale check here
    static boolean getActive(String type) {
        Boolean active = false;
        Shepherd myShepherd = new Shepherd("context0");

        myShepherd.setAction("OpenSearch.getActive");
        myShepherd.beginDBTransaction();
        try {
            active = SystemValue.getBoolean(myShepherd, type);
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        myShepherd.rollbackAndClose();
        if (active == null) return false;
        return active;
    }

    // TODO: right now this respects index timestamp and only indexes objects with versions > timestamp.
    // want to make an option to index everything and ignore version/timestamp.
    public void indexAll(Shepherd myShepherd, Base obj)
    throws IOException {
        String clause = "";
        String indexName = obj.opensearchIndexName();
        Long last = getIndexTimestamp(myShepherd, indexName);

        if (last != null) {
            // hacky. we dont have a 'version' property on all tables.... SIGH
            if (Encounter.class.isInstance(obj)) {
                // LocalDateTime date = LocalDateTime.ofInstant(Instant.ofEpochMilli(last), ZoneId.systemDefault());
                String lastString = java.time.Instant.ofEpochMilli(last).toString();
                clause = "this.modified > \"" + lastString + "\"";
            }
        }
        // we set this *before* we index, cuz then it wont miss any stuff indexed after we started, as this can take a while
        Long now = setIndexTimestamp(myShepherd, indexName);

        System.out.println("indexAll() >>>>> querying using clause: " + clause);
        Query query = myShepherd.getPM().newQuery(obj.getClass(), clause);
        List<Base> all = null;
        try {
            all = (List)query.execute();
        } catch (Exception ex) {
            System.out.println("OpenSearch.indexAll(" + obj.getClass() + ") failed: " + ex);
            ex.printStackTrace();
            query.closeAll();
            return;
        }
        query.closeAll();
        long initTime = System.currentTimeMillis();
        System.out.println("OpenSearch.indexAll() [" +
            java.time.Instant.ofEpochMilli(now).toString() + "] indexing " + indexName + ": size=" +
            all.size() + " (" + obj.getClass() + ")");
        int ct = 0;
        for (Base item : all) {
            ct++;
            index(indexName, item);
            if (ct % 500 == 0)
                System.out.println("OpenSearch.indexAll() [" +
                    (System.currentTimeMillis() - initTime) + "] indexed " + indexName + ": " + ct +
                    " of " + all.size());
        }
        System.out.println("OpenSearch.indexAll() [" + (System.currentTimeMillis() - initTime) +
            "] completed indexing " + indexName);
    }

    /**
     * Persist a stored query durably (OPENSEARCHQUERY table). Uses the CALLER's
     * Shepherd/connection: commits the caller's open transaction (which must hold no other
     * uncommitted writes -- SearchApi's is read-only) via commitDBTransactionWithStatus() so a
     * commit failure is detectable, then re-begins a transaction for the remainder of the
     * request. Returns the new id ONLY after a confirmed commit; null means durability was not
     * confirmed. A confirmed commit followed by a failed re-begin still returns the id --
     * callers needing further DB reads must check myShepherd.isDBTransactionActive().
     */
    public static String queryStore(final JSONObject query, final String indexName,
        final User user, final Shepherd myShepherd) {
        if ((query == null) || (user == null) || (myShepherd == null)) return null;
        JSONObject stored = new JSONObject(query.toString());
        String id = Util.generateUUID();
        long now = System.currentTimeMillis();
        stored.put("id", id);
        stored.put("indexName", indexName);
        stored.put("created", now);
        stored.put("creator", user.getUUID());
        boolean committed = false;
        try {
            myShepherd.getPM().makePersistent(new OpenSearchQuery(id, stored, now));
            committed = myShepherd.commitDBTransactionWithStatus();
        } catch (Exception ex) {
            System.out.println("OpenSearch.queryStore() failed to store " + id + ": " + ex);
            ex.printStackTrace();
        }
        if (!committed) {
            try {
                myShepherd.rollbackDBTransaction();
                myShepherd.beginDBTransaction();
            } catch (Exception ex) {
                System.out.println("OpenSearch.queryStore() transaction recovery failed: " + ex);
            }
            return null;
        }
        // the id is durable from here on: nothing below may throw past this method
        try {
            myShepherd.beginDBTransaction(); // recover a transaction for the rest of the request
            queryPruneMaybe(myShepherd, now);
        } catch (Exception ex) {
            System.out.println("OpenSearch.queryStore() post-commit recovery failed (id " + id +
                " IS stored): " + ex);
        }
        return id;
    }

    /**
     * Opportunistic TTL prune, run AFTER a stored query is durably committed, in its own
     * best-effort commit cycle so a prune/database failure can never affect the stored id
     * (only rolls back the prune itself). Non-positive searchQueryTtlDays disables pruning.
     */
    private static void queryPruneMaybe(final Shepherd myShepherd, final long now) {
        if ((now - queryLastPruneMillis) <= QUERY_PRUNE_INTERVAL_MILLIS) return;
        queryLastPruneMillis = now;
        int ttlDays = QUERY_TTL_DAYS_DEFAULT;
        try {
            ttlDays = (Integer)getConfigurationValue("searchQueryTtlDays",
                QUERY_TTL_DAYS_DEFAULT);
        } catch (Exception ex) {}
        if (ttlDays <= 0) return;
        try {
            if (queryPrune(myShepherd, now - ttlDays * 86400000L) > 0) {
                if (!myShepherd.commitDBTransactionWithStatus())
                    myShepherd.rollbackDBTransaction();
                myShepherd.beginDBTransaction();
            }
        } catch (Exception ex) {
            System.out.println("OpenSearch.queryPruneMaybe() failed: " + ex);
            try {
                myShepherd.rollbackDBTransaction();
                myShepherd.beginDBTransaction();
            } catch (Exception ex2) {
                System.out.println(
                    "OpenSearch.queryPruneMaybe() transaction recovery failed: " + ex2);
            }
        }
    }

    // deletes stored queries with created < cutoffMillis; runs in the caller's transaction,
    // which the caller must commit -- propagates failures (callers own transaction recovery)
    public static long queryPrune(final Shepherd myShepherd, final long cutoffMillis) {
        javax.jdo.Query q = myShepherd.getPM().newQuery(OpenSearchQuery.class,
            "created < " + cutoffMillis);
        long ct = q.deletePersistentAll();

        if (ct > 0)
            System.out.println("OpenSearch.queryPrune() deleted " + ct +
                " stored queries older than " + new java.util.Date(cutoffMillis));
        return ct;
    }

    public static JSONObject queryLoad(String id, Shepherd myShepherd) {
        OpenSearchQuery osq = OpenSearchQuery.load(myShepherd, id);

        if (osq == null) return null;
        return osq.getValue();
    }

    public static JSONObject queryScrubStored(final JSONObject query) {
        if (query == null) return null;
        JSONObject scrubbed = new JSONObject();
        scrubbed.put("query", query.optJSONObject("query"));
        return scrubbed;
    }

    public static Object getConfigurationValue(String key, Object defaultValue) {
        return getConfigurationValue("context0", key, defaultValue);
    }

    public static Object getConfigurationValue(String context, String key, Object defaultValue) {
        if (key == null) return null;
        Properties props = getConfigurationProperties(context);
        if (props == null) {
            System.out.println(
                "OpenSearch.getConfigurationValue(): WARNING could not get properties file; using defaultValue ["
                + defaultValue + "] for " + key);
            return defaultValue;
        }
        String propValue = props.getProperty(key);
        // TODO can we actually set a NULL from a properties file? if so: we need to return that as null here
        if (propValue == null) return defaultValue;
        if (defaultValue instanceof Integer) { // get int from string
            try {
                return Integer.parseInt(propValue);
            } catch (NumberFormatException nfe) {
                return defaultValue;
            }
        }
        if (defaultValue instanceof Double) { // get int from string
            try {
                return Double.parseDouble(propValue);
            } catch (NumberFormatException nfe) {
                return defaultValue;
            }
        }
        if (defaultValue instanceof Boolean) {
            String value = propValue.trim();
            if ("true".equalsIgnoreCase(value)) return Boolean.TRUE;
            if ("false".equalsIgnoreCase(value)) return Boolean.FALSE;
            System.out.println("OpenSearch.getConfigurationValue(): WARNING invalid Boolean for " +
                key + "; using defaultValue [" + defaultValue + "]");
            return defaultValue;
        }
        // guess we are just a string
        return propValue;
    }

    static Properties getConfigurationProperties(String context) {
        return ShepherdProperties.getProperties("OpenSearch.properties", "", context);
    }
}
