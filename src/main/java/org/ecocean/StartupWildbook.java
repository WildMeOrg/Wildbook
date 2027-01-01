package org.ecocean;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.net.URL;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.ServletContext;
import javax.servlet.ServletContextEvent;
import javax.servlet.ServletContextListener;

import org.ecocean.grid.GridManager;
import org.ecocean.grid.MatchGraphCreationThread;
import org.ecocean.grid.SharkGridThreadExecutorService;
import org.ecocean.ia.IAPluginManager;
import org.ecocean.identity.IBEISIA;
import org.ecocean.media.AssetStore;
import org.ecocean.media.AssetStoreConfig;
import org.ecocean.media.LocalAssetStore;

import org.ecocean.media.MediaAsset;

import org.ecocean.queue.*;
import org.ecocean.scheduled.WildbookScheduledTask;
import org.ecocean.servlet.IAGateway;
import org.ecocean.servlet.ServletUtilities;

import java.util.concurrent.ThreadPoolExecutor;

import org.ecocean.shepherd.core.Shepherd;
import org.ecocean.shepherd.core.ShepherdProperties;
import org.json.JSONObject;

import java.io.IOException;
import java.lang.Runnable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

// This little collection of functions will be called on webapp start. static Its main purpose is to check that certain
// global variables are initialized, and do so if necessary.

public class StartupWildbook implements ServletContextListener {
    // ml-service migration v2 §commit #11: handle to the WBIA-registration
    // poller so contextDestroyed can shut it down cleanly. Without this the
    // executor leaks across redeploys and a new poll thread starts on top
    // of any zombie that survived undeploy.
    private static volatile ScheduledExecutorService wbiaRegisterExecutor;

    // this function is automatically run on webapp init
    // it is attached via web.xml's <listener></listener>
    public static void initializeWildbook(HttpServletRequest request, Shepherd myShepherd) {
        ensureTomcatUserExists(myShepherd);
        ensureAssetStoreExists(request, myShepherd);
        ensureServerInfo(myShepherd);
        ensureProfilePhotoKeywordExists(myShepherd);
    }

    /*
        right now this *only* uses SERVER_URL env variable TODO: make this work in the more general case where it isnt e.g.
           CommonConfiguration.checkServerInfo(myShepherd, request)
     */
    public static void ensureServerInfo(Shepherd myShepherd) {
        String urlString = System.getenv("SERVER_URL");

        if (urlString == null) return;
        URL url = null;
        try {
            url = new URL(urlString);
        } catch (java.net.MalformedURLException mal) {
            System.out.println("StartupWildbook.ensureServerInfo failed on " + urlString + ": " +
                mal.toString());
            return;
        }
        JSONObject info = new JSONObject();
        info.put("scheme", url.getProtocol());
        info.put("serverName", url.getHost());
        int port = url.getPort();
        if (port > 0) info.put("serverPort", port);
        info.put("contextPath", url.getFile());
        // if (!isValidServerName(req.getServerName())) return false;  //dont update if we got wonky name like "localhost"
        info.put("timestamp", System.currentTimeMillis());
        info.put("context", myShepherd.getContext());
        CommonConfiguration.setServerInfo(myShepherd, info);
        System.out.println("StartupWildbook.ensureServerInfo updated server info to: " +
            info.toString());
        updateAssetStore(myShepherd); // piggyback here, thus we ensure we have a *good* SERVER_URL
    }

    // note: this (currently) is ONLY for docker-based deployment (hence reliance on SERVER_URL)
    public static void updateAssetStore(Shepherd myShepherd) {
        String urlString = System.getenv("SERVER_URL");

        if (urlString == null) return;
        AssetStore as = AssetStore.getDefault(myShepherd); // should exist either (or both) cuz of ensureAssetStore and/or sql
        if (as == null) return;
        AssetStoreConfig newConfig = new AssetStoreConfig();
        newConfig.put("root", "/usr/local/tomcat/webapps/wildbook_data_dir"); // docker-specific
        newConfig.put("webroot", urlString + "/wildbook_data_dir");
        System.out.println("StartupWildbook.updateAssetStore() changing " + as + " config from [" +
            as.getConfig() + "] to [" + newConfig + "]");
        as.setConfig(newConfig);
    }

    public static void ensureTomcatUserExists(Shepherd myShepherd) {
        List<User> users = myShepherd.getAllUsers();

        if (users.size() == 0) {
            System.out.println("");
            String salt = ServletUtilities.getSalt().toHex();
            String hashedPassword = ServletUtilities.hashAndSaltPassword("tomcat123", salt);
            User newUser = new User("tomcat", hashedPassword, salt);
            myShepherd.getPM().makePersistent(newUser);
            System.out.println(
                "StartupWildbook: No users found on Wildbook. Creating tomcat user account...");
            myShepherd.commitDBTransaction();
            List<Role> roles = myShepherd.getAllRoles();
            if (roles.size() == 0) {
                myShepherd.beginDBTransaction();
                System.out.println("Creating tomcat roles...");

                // seeded in hierarchy order; the order these rows are written is not significant
                for (String rolename : Role.SYSTEM_ROLES) {
                    Role newRole = new Role("tomcat", rolename);
                    newRole.setContext("context0");
                    myShepherd.getPM().makePersistent(newRole);
                }
                myShepherd.commitDBTransaction();
                System.out.println("Creating tomcat user account...");
            }
        }
    }

    public static void ensureAssetStoreExists(HttpServletRequest request, Shepherd myShepherd) {
        String rootDir = request.getSession().getServletContext().getRealPath("/");
        String dataDir = ServletUtilities.dataDir("context0", rootDir);
        String urlLoc = request.getScheme() + "://" + CommonConfiguration.getURLLocation(request);
        String dataUrl = urlLoc + "/wildbook_data_dir";

        myShepherd.beginDBTransaction();
        LocalAssetStore as = new LocalAssetStore("Default Local AssetStore",
            new File(dataDir).toPath(), dataUrl, true);
        myShepherd.getPM().makePersistent(as);
        myShepherd.commitDBTransaction();
    }

    public static void ensureProfilePhotoKeywordExists(Shepherd myShepherd) {
        int numKeywords = myShepherd.getNumKeywords();

        if (numKeywords == 0) {
            String readableName = "ProfilePhoto";
            Keyword newword = new Keyword(readableName);
            myShepherd.storeNewKeyword(newword);
        }
    }

    // these get run with each tomcat startup/shutdown, if web.xml is configured accordingly.  see, e.g. https://stackoverflow.com/a/785802
    private org.ecocean.api.submission.SubmissionWorker submissionWorker;

    public void contextInitialized(ServletContextEvent sce) {
        ServletContext sContext = sce.getServletContext();
        String context = "context0";

        System.out.println(new org.joda.time.DateTime() + " ### StartupWildbook initialized for: " +
            servletContextInfo(sContext));
        if (skipInit(sce, null)) {
            System.out.println("- SKIPPED initialization due to skipInit()");
            return;
        }
        Setting.initialize(context);
        OrganizationMembershipSchema.check(context); // logs an ERROR if the membership migration was skipped
        // Eagerly build the shared OpenSearch REST client BEFORE any consumer threads start, so no
        // match thread ever hits the (now double-checked, synchronized) cold init concurrently.
        // Constructing the client does not contact OpenSearch, so this is safe here.
        new OpenSearch();
        // initialize the plugin (instances)
        IAPluginManager.initPlugins(context);
        // this should be handling all plugin startups
        IAPluginManager.startup(sce);
        // NOTE! this is whaleshark-specific (and maybe other spot-matchers?) ... should be off on any other trees
        if (CommonConfiguration.useSpotPatternRecognition(context)) {
            loadMatchGraphOrRebuild(sContext, context);
        }
        // TODO: set strategy for the following (genericize starting "all" consumers, make configurable, move to WildbookIAM.startup, move to plugins, or other)
        startIAQueues(context);
        MetricsBot.startServices(context);
        AcmIdBot.startServices(context);
        AnnotationLite.startup(sContext, context);
        OpenSearch.unsetActiveIndexingBackground(); // since tomcat is just starting, these reset to false
        OpenSearch.unsetActiveIndexingForeground();
        OpenSearch.backgroundStartup(context);

        try {
            startWildbookScheduledTaskThread(context);
        } catch (Exception e) {
            e.printStackTrace();
        }
        // ml-service migration v2 §commit #11: DB-backed WBIA registration
        // polling. Replaces v1's plan to use a separate "wbiaRegister"
        // FileQueue with manual reconcile servlet. The polling thread reads
        // Annotation.wbiaRegistered/wbiaRegisterAttempts directly so state
        // survives JVM restarts without queue infrastructure.
        try {
            startWbiaRegistrationPollingThread(context);
        } catch (Exception e) {
            e.printStackTrace();
        }
        // ml-service migration v2 §commit #12: at-most-once delivery on the
        // FileQueue means a JVM crash mid-detection can leave a MediaAsset
        // in processing-mlservice forever. Once at startup, walk assets
        // stuck past a threshold and re-enqueue them.
        try {
            runStaleMlServiceReconciliation(context);
        } catch (Exception e) {
            e.printStackTrace();
        }
        // Bulk-import boxes (spec 4.4): the same at-most-once gap for imported-box extraction
        // children; republish the stale ones' queue messages once at startup.
        try {
            org.ecocean.ia.ImportedBoxReplay.replay(context,
                System.currentTimeMillis() - STALE_MLSERVICE_THRESHOLD_MS);
        } catch (Exception e) {
            e.printStackTrace();
        }
        // Bulk-import boxes (spec 4.1): build the labeled-keyword map now so a configured label
        // that collides with a reserved box-column suffix is warned about at startup.
        try {
            org.ecocean.api.bulk.BulkImportUtil.getLabeledKeywordMap();
        } catch (Exception e) {
            e.printStackTrace();
        }
        // initialize the MarkedIndividual names cache
        // moved initNamesCache here
        Shepherd myShepherd = new Shepherd(context);
        myShepherd.setAction("MarkedIndividual.initNamesCache");
        myShepherd.beginDBTransaction();
        try {
            boolean cached = org.ecocean.MarkedIndividual.initNamesCache(myShepherd);
        } catch (Exception f) {
            f.printStackTrace();
        } finally { myShepherd.rollbackAndClose(); }
        if (org.ecocean.api.submission.SubmissionPolicy.workerEnabled(context))
            submissionWorker = new org.ecocean.api.submission.SubmissionWorker(sContext);
    }

    private void startIAQueues(String context) {
        class IAMessageHandler extends QueueMessageHandler {
            public boolean handler(String msg) {
                try {
                    org.ecocean.servlet.IAGateway.processQueueMessage(msg); // yeah we need to move this somewhere else...
                } catch (Exception ex) {
                    System.out.println("WARNING: IAMessageHandler processQueueMessage() threw " +
                        ex.toString());
                    ex.printStackTrace();
                }
                return true;
            }
        }
        
        //instructions on what to do if a message is published to the acmid queue
        //which handles ACM ID registration for MediaAssets
        class AcmIdMessageHandler extends QueueMessageHandler {
            public boolean handler(String mediaAssetID) {
            	Shepherd myShepherd = new Shepherd(context);
            	myShepherd.setAction("AcmIdMessageHandler.handler."+mediaAssetID);
            	myShepherd.beginDBTransaction();
            	try {
            		MediaAsset asset=myShepherd.getMediaAsset(mediaAssetID);
            		if(asset!=null) {
		                ArrayList<MediaAsset> fixMe = new ArrayList<MediaAsset>();
	            		fixMe.add(asset);
		                IBEISIA.sendMediaAssetsNew(fixMe, context);
		                myShepherd.updateDBTransaction();
            		}
            	}
            	//RuntimeExceptions include an array of timeout and connectivitivity issues
            	//indicating WBIA may be overloaded or restarting
            	//therefore this exception includes a simple sleep function to pause ACM ID registration
            	//to give WBIA time to restart or be less busy.
            	//This implementation is temporary until ACM ID registration is removed entirely
                catch (java.lang.RuntimeException ex) {
                    System.out.println("\r\n\r\nWARNING: AcmIdMessageHandler processQueueMessage() threw " +
                        ex.toString()+"\r\n\r\n");
                    ex.printStackTrace();
                    
                    long timeoutMilliseconds=60000;
                    Properties props = ShepherdProperties.getProperties("queue.properties", "", context);
                    if(props!=null && props.getProperty("timeoutMilliseconds")!=null) {
                    	String millis = props.getProperty("timeoutMilliseconds");
                    	Long millisAsLong = Long.getLong(millis);
                    	if(millisAsLong!=null)timeoutMilliseconds=millisAsLong.longValue();
                    }
                    
                    try {
                    	Thread.sleep(timeoutMilliseconds);
                    	Queue acmIdQueue=IAGateway.getAcmIdQueue(context);
                    	acmIdQueue.publish(mediaAssetID);
                    }
                    catch(Exception ioe) {
                    	ioe.printStackTrace();
                    }
                    return false;
                }
                catch (Exception ex) {
                    System.out.println("\r\n\r\nWARNING: AcmIdMessageHandler processQueueMessage() threw " +
                        ex.toString()+"\r\n\r\n");
                    ex.printStackTrace();
                    
                    try {
                    	Queue acmIdQueue=IAGateway.getAcmIdQueue(context);
                    	acmIdQueue.publish(mediaAssetID);
                    }
                    catch(Exception ioe) {
                    	ioe.printStackTrace();
                    }
                    return false;
                }
            	finally {
            		myShepherd.rollbackAndClose();
            	}
                return true;
            }
        }

        class IACallbackMessageHandler extends QueueMessageHandler {
            public boolean handler(String msg) {
                try {
                    org.ecocean.servlet.IAGateway.processCallbackQueueMessage(msg); // yeah we need to move this somewhere else...
                } catch (Exception ex) {
                    System.out.println(
                        "WARNING: IACallbackMessageHandler processCallbackQueueMessage() threw " +
                        ex.toString());
                    ex.printStackTrace();
                }
                return true;
            }
        }
        try {
            org.ecocean.export.MobilePackJobs.start(context);
        } catch (Exception ex) {
            System.err.println("Mobile pack export queue could not start: " + ex);
        }
        if (!IBEISIA.iaEnabled()) {
            System.out.println("+ INFO: IA not enabled; IA queue service not started");
            return;
        }
        Queue queue = null;
        try {
            queue = QueueUtil.getBest(context, "IA");
        } catch (IOException ex) {
            System.out.println("+ ERROR: IA queue startup exception: " + ex.toString());
        }
        Queue queueCallback = null;
        try {
            queueCallback = QueueUtil.getBest(context, "IACallback");
        } catch (IOException ex) {
            System.out.println("+ ERROR: IACallback queue startup exception: " + ex.toString());
        }
        Queue detectionQ = null;
        try {
            detectionQ = QueueUtil.getBest(context, "detection");
        } catch (IOException ex) {
            System.out.println("+ ERROR: detection queue startup exception: " + ex.toString());
        }
        //MediaAsset ACM ID registration queue
        Queue acmidQ = null;
        try {
            acmidQ = QueueUtil.getBest(context, "acmid");
        } catch (IOException ex) {
            System.out.println("+ ERROR: acmid queue startup exception: " + ex.toString());
        }
        // Interactive ("fastlane") match lane. Deliberately OUTSIDE the all-queues-required
        // check below: it is optional, and failing to start it must degrade to the previous
        // behaviour (fastlane work published to the detection queue) rather than abort IA.
        Queue fastlaneQ = null;
        try {
            fastlaneQ = QueueUtil.getBest(context, "iafastlane");
        } catch (IOException ex) {
            System.out.println("+ ERROR: iafastlane queue startup exception: " + ex.toString());
        }
        if ((queue == null) || (queueCallback == null) || (detectionQ == null) || (acmidQ == null)) {
            System.out.println("+ WARNING: IA queue service(s) NOT started");
            return;
        }
        IAMessageHandler qh = new IAMessageHandler();
        // Concurrent IA match-consumer threads, applied to the IA queue ONLY (detection stays serial)
        // so the aggregate stays <= N+1. The queue's consume(handler,int) is the authoritative gate:
        // it probes the filesystem and clamps to 1 (serial) if atomic moves are unsupported, so a
        // misconfigured value can never start unsafe concurrent consumers.
        int iaWorkers = 1;
        String cfg = CommonConfiguration.getProperty("iaMatchConsumerThreads", context);
        if ((cfg != null) && (cfg.trim().length() > 0)) {
            try { iaWorkers = Integer.parseInt(cfg.trim()); } catch (NumberFormatException nfe) {
                System.out.println("+ WARNING: iaMatchConsumerThreads not an int ('" + cfg +
                    "'); using 1");
            }
        }
        try {
            queue.consume(qh, iaWorkers);
            System.out.println("+ StartupWildbook.startIAQueues() queue.consume() started on " +
                queue.toString() + " (requested " + iaWorkers + " worker(s))");
        } catch (IOException iox) {
            System.out.println("+ StartupWildbook.startIAQueues() queue.consume() FAILED on " +
                queue.toString() + ": " + iox.toString());
        }
        IACallbackMessageHandler qh2 = new IACallbackMessageHandler();
        try {
            queueCallback.consume(qh2);
            System.out.println(
                "+ StartupWildbook.startIAQueues() queueCallback.consume() started on " +
                queueCallback.toString());
        } catch (IOException iox) {
            System.out.println(
                "+ StartupWildbook.startIAQueues() queueCallback.consume() FAILED on " +
                queueCallback.toString() + ": " + iox.toString());
        }
        IAMessageHandler qh3 = new IAMessageHandler();
        try {
            detectionQ.consume(qh3);
            System.out.println(
                "+ StartupWildbook.startIAQueues() detectionQ.consume() started on " +
                detectionQ.toString());
        } catch (IOException iox) {
            System.out.println("+ StartupWildbook.startIAQueues() detectionQ.consume() FAILED on " +
                detectionQ.toString() + ": " + iox.toString());
        }
        // Interactive match lane. CONCURRENT, unlike detection: its work is OpenSearch kNN
        // rather than a blocking ml-service round trip. Consumers start regardless of
        // iaFastlaneQueueEnabled so that an install which later disables the flag still
        // drains whatever it already published. FileQueue.consume(handler,int) remains the
        // authoritative gate -- it probes for atomic moves and clamps to 1 when unsupported.
        if (fastlaneQ == null) {
            System.out.println(
                "+ WARNING: iafastlane queue unavailable; interactive matches stay on the detection queue");
            org.ecocean.servlet.IAGateway.setFastlaneReady(false);
        } else {
            int fastWorkers = 2;
            String fastCfg = CommonConfiguration.getProperty("iaFastlaneConsumerThreads", context);
            if ((fastCfg != null) && (fastCfg.trim().length() > 0)) {
                try { fastWorkers = Integer.parseInt(fastCfg.trim()); } catch (
                    NumberFormatException nfe) {
                    System.out.println("+ WARNING: iaFastlaneConsumerThreads not an int ('" +
                        fastCfg + "'); using 2");
                }
            }
            try {
                fastlaneQ.consume(new IAMessageHandler(), fastWorkers);
                // Consume-return flag only -- see IAGateway.setFastlaneReady. This does NOT
                // prove the workers are alive, only that registration did not throw.
                org.ecocean.servlet.IAGateway.setFastlaneReady(true);
                System.out.println(
                    "+ StartupWildbook.startIAQueues() fastlaneQ.consume() started on " +
                    fastlaneQ.toString() + " (requested " + fastWorkers + " worker(s))");
            } catch (IOException iox) {
                org.ecocean.servlet.IAGateway.setFastlaneReady(false);
                System.out.println(
                    "+ StartupWildbook.startIAQueues() fastlaneQ.consume() FAILED on " +
                    fastlaneQ.toString() + ": " + iox.toString());
            }
        }
        //ACM ID queue handler
        AcmIdMessageHandler qh4 = new AcmIdMessageHandler();
        try {
            acmidQ.consume(qh4);
            System.out.println(
                "+ StartupWildbook.startIAQueues() acmidQ.consume() started on " +
                acmidQ.toString());
        } catch (IOException iox) {
            System.out.println("+ StartupWildbook.startIAQueues() acmidQ.consume() FAILED on " +
                acmidQ.toString() + ": " + iox.toString());
        }
    }

    private static void startWildbookScheduledTaskThread(String context) {
        System.out.println("STARTING: StartupWildbook.startWildbookScheduledTaskThread()");
        ScheduledExecutorService ses = Executors.newSingleThreadScheduledExecutor();
        ses.scheduleAtFixedRate(new Runnable() {
            @Override public void run() {
                System.out.println("[INFO]: checking for scheduled tasks to execute...");
                Shepherd myShepherd = new Shepherd(context);
                myShepherd.setAction("WildbookScheduledTaskThread");
                try {
                    runScheduledTasks(myShepherd);
                } catch (Exception e) {
                    e.printStackTrace();
                } finally {
                    // each task commits its own work, so whatever is left open here is empty
                    myShepherd.rollbackAndClose();
                }
            }
        }, 0, 1, TimeUnit.HOURS);
    }

    // a task's execute() commits its work or rolls it back, which only works inside a transaction:
    // without one every write is committed on its own as it happens
    public static void runScheduledTasks(Shepherd myShepherd) {
        myShepherd.beginDBTransaction();
        ArrayList<WildbookScheduledTask> scheduledTasks =
            myShepherd.getAllIncompleteWildbookScheduledTasks();
        for (WildbookScheduledTask scheduledTask : scheduledTasks) {
            if (scheduledTask.isTaskEligibleForExecution()) {
                scheduledTask.execute(myShepherd);
            }
        }
    }

    /**
     * ml-service migration v2 §commit #11. Background polling thread that
     * registers ml-service-created annotations with WBIA so HotSpotter is
     * available on demand for them. State is on the Annotation row itself
     * ({@code wbiaRegistered} + {@code wbiaRegisterAttempts}); no separate
     * queue or reconcile servlet is needed.
     *
     * <p>Per cycle (~30s): query annotations with
     * {@code wbiaRegistered == false AND wbiaRegisterAttempts < MAX},
     * up to a small batch limit. For each, call
     * {@link org.ecocean.ia.plugin.WildbookIAM#sendAnnotationsForceId} in a
     * per-annotation Shepherd transaction (so one slow WBIA call blocks
     * only one slot, not the entire batch). On success: set
     * {@code wbiaRegistered = TRUE} (terminal). On failure: increment
     * {@code wbiaRegisterAttempts}; the next cycle retries until cutoff.</p>
     *
     * <p>Legacy annotations are excluded from the query because the DDL
     * migration in {@code archive/sql/ml_service_idempotency.sql} backfills
     * their {@code wbiaRegistered} to {@code TRUE} on deploy.</p>
     */
    // package-visible so AcmIdBot's annotation reconciliation sweep can define its scope as
    // the exact complement of this poller's queue instead of racing it for the same rows
    static final int WBIA_REGISTER_MAX_ATTEMPTS = 10;
    private static final int WBIA_REGISTER_BATCH_LIMIT = 50;
    private static final long WBIA_REGISTER_POLL_SECONDS = 30L;

    private static void startWbiaRegistrationPollingThread(final String context) {
        // Refuse to start a second poller if one is already running; this
        // also matters when contextInitialized fires more than once for
        // the same JVM (e.g., context reload).
        if (wbiaRegisterExecutor != null) {
            System.out.println(
                "WARN: startWbiaRegistrationPollingThread() called with existing executor; skipping");
            return;
        }
        System.out.println("STARTING: StartupWildbook.startWbiaRegistrationPollingThread()");
        ScheduledExecutorService ses = Executors.newSingleThreadScheduledExecutor(
            new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "WbiaRegistrationPoll");
                    t.setDaemon(true);
                    return t;
                }
            });
        ses.scheduleAtFixedRate(new Runnable() {
            @Override public void run() {
                try {
                    runWbiaRegistrationPoll(context);
                } catch (Throwable t) {
                    // Catch Throwable here: ScheduledExecutorService silently
                    // stops re-firing the task on any uncaught exception.
                    // We want the thread to keep ticking through transient
                    // failures.
                    System.out.println("WARN: WbiaRegistrationPoll uncaught: " + t);
                    t.printStackTrace();
                }
            }
        }, WBIA_REGISTER_POLL_SECONDS, WBIA_REGISTER_POLL_SECONDS, TimeUnit.SECONDS);
        wbiaRegisterExecutor = ses;
    }

    private static void runWbiaRegistrationPoll(String context) {
        // Phase 1: query the pending list (Shepherd open, no network). Capture
        // annotation IDs and release before any WBIA calls.
        java.util.List<String> pendingIds = new ArrayList<String>();
        Shepherd shep = new Shepherd(context);
        shep.setAction("StartupWildbook.WbiaRegistrationPoll.fetch");
        shep.beginDBTransaction();
        try {
            javax.jdo.Query q = shep.getPM().newQuery(
                org.ecocean.Annotation.class,
                "wbiaRegistered == false && wbiaRegisterAttempts < "
                + WBIA_REGISTER_MAX_ATTEMPTS);
            q.setOrdering("wbiaRegisterAttempts ascending");
            q.setRange(0, WBIA_REGISTER_BATCH_LIMIT);
            @SuppressWarnings("unchecked")
            java.util.List<org.ecocean.Annotation> pending =
                (java.util.List<org.ecocean.Annotation>) q.execute();
            if (pending != null) {
                for (org.ecocean.Annotation a : pending) pendingIds.add(a.getId());
            }
            q.closeAll();
            shep.commitDBTransaction();
        } catch (Exception ex) {
            System.out.println("WARN: WbiaRegistrationPoll fetch failed: " + ex);
            shep.rollbackDBTransaction();
        } finally {
            shep.closeDBTransaction();
        }

        if (pendingIds.isEmpty()) return;
        System.out.println("[INFO] WbiaRegistrationPoll: " + pendingIds.size() + " pending");

        // Phase 2: per-annotation registration. Each runs in its own short
        // Shepherd tx so a slow WBIA call blocks only that one slot.
        // The interrupted-check makes shutdownNow() effective at bounding
        // the per-tick work even if the in-flight Phase B HTTP call ran
        // past awaitTermination.
        for (String annId : pendingIds) {
            if (Thread.currentThread().isInterrupted() ||
                wbiaRegisterExecutor == null) {
                System.out.println("[INFO] WbiaRegistrationPoll: stopping mid-batch (interrupted)");
                return;
            }
            registerOneAnnotationWithWbia(context, annId);
        }
    }

    /**
     * ml-service migration v2 §commit #12. Once-at-startup pass that
     * detects MediaAssets stuck in {@code processing-mlservice} past a
     * threshold (worker presumably died mid-detection due to the
     * at-most-once FileQueue semantics) and re-enqueues them through
     * the normal routing layer.
     *
     * <p>Safe under any active worker because:</p>
     * <ul>
     *   <li>The re-check inside reconcileOneStaleAsset uses the fresh
     *       Shepherd's current state; if another worker has already
     *       progressed the asset, the status will no longer be
     *       {@code processing-mlservice} and the reconciler skips.</li>
     *   <li>MlServiceProcessor's persist-time duplicate check
     *       (findExistingAnnotation: Feature bbox + theta on the
     *       MediaAsset) prevents duplicate annotation creation if the
     *       dead worker had already persisted some results.</li>
     *   <li>The reconciler intentionally does NOT bump REVISION after a
     *       successful re-enqueue, because doing so from the stale
     *       managed MediaAsset instance could overwrite progress made by
     *       a fast queue consumer between enqueue and commit. REVISION
     *       advances naturally when MlServiceProcessor's Phase 1 calls
     *       setDetectionStatus on the picked-up job. A restart that
     *       happens between enqueue and consumer pickup can re-enqueue
     *       a duplicate job; the persist-time duplicate check (see
     *       previous bullet) bounds the impact to wasted work, not data
     *       corruption.</li>
     * </ul>
     *
     * <p>Threshold default: 1 hour. Longer than any healthy detection
     * job's worst-case duration; short enough that operators don't wait
     * days for recovery.</p>
     */
    private static final long STALE_MLSERVICE_THRESHOLD_MS = 60L * 60L * 1000L;

    private static void runStaleMlServiceReconciliation(String context) {
        System.out.println(
            "STARTING: StartupWildbook.runStaleMlServiceReconciliation()");
        long revisionCutoff = System.currentTimeMillis() - STALE_MLSERVICE_THRESHOLD_MS;
        java.util.List<String> staleIds = fetchStaleMlServiceAssetIds(context, revisionCutoff);
        if (staleIds.isEmpty()) {
            System.out.println(
                "[INFO] StaleMlServiceReconciliation: no stuck assets older than threshold");
            return;
        }
        System.out.println("[INFO] StaleMlServiceReconciliation: " + staleIds.size() +
            " stuck assets older than " + STALE_MLSERVICE_THRESHOLD_MS + "ms");
        for (String maId : staleIds) {
            reconcileOneStaleAsset(context, maId);
        }
    }

    private static java.util.List<String> fetchStaleMlServiceAssetIds(String context,
        long revisionCutoff) {
        java.util.List<String> ids = new ArrayList<String>();
        Shepherd shep = new Shepherd(context);
        shep.setAction("StartupWildbook.StaleMlServiceReconciliation.fetch");
        shep.beginDBTransaction();
        try {
            javax.jdo.Query q = shep.getPM().newQuery(
                org.ecocean.media.MediaAsset.class,
                "detectionStatus == 'processing-mlservice' && revision < "
                + revisionCutoff);
            // Oldest-first so the most-stuck assets get recovered before
            // newer ones in the same batch.
            q.setOrdering("revision ascending");
            @SuppressWarnings("unchecked")
            java.util.List<org.ecocean.media.MediaAsset> stale =
                (java.util.List<org.ecocean.media.MediaAsset>) q.execute();
            if (stale != null) {
                for (org.ecocean.media.MediaAsset ma : stale) {
                    ids.add(String.valueOf(ma.getId()));
                }
            }
            q.closeAll();
            shep.commitDBTransaction();
        } catch (Exception ex) {
            System.out.println(
                "WARN: StaleMlServiceReconciliation fetch failed: " + ex);
            shep.rollbackDBTransaction();
        } finally {
            shep.closeDBTransaction();
        }
        return ids;
    }

    private static void reconcileOneStaleAsset(String context, String maId) {
        Shepherd shep = new Shepherd(context);
        shep.setAction("StartupWildbook.StaleMlServiceReconciliation." + maId);
        shep.beginDBTransaction();
        try {
            org.ecocean.media.MediaAsset ma = shep.getMediaAsset(maId);
            if (ma == null) {
                shep.commitDBTransaction();
                return;
            }
            // Re-check: another worker may have progressed it since fetch.
            if (!org.ecocean.identity.IBEISIA.STATUS_PROCESSING_MLSERVICE.equals(
                    ma.getDetectionStatus())) {
                shep.commitDBTransaction();
                return;
            }
            // Derive taxonomy.
            java.util.List<org.ecocean.Taxonomy> taxies = ma.getTaxonomies(shep);
            org.ecocean.Taxonomy taxy = null;
            if (taxies != null && !taxies.isEmpty()) taxy = taxies.get(0);

            org.ecocean.IAJsonProperties iac = org.ecocean.IAJsonProperties.iaConfig();
            boolean stillVectorRouted = iac != null && taxy != null
                && iac.getActiveMlServiceConfigs(taxy) != null;
            if (!stillVectorRouted) {
                // Species is no longer configured for ml-service (or no taxy).
                // Flip to error so the operator sees it; don't re-enqueue.
                ma.setDetectionStatus(org.ecocean.identity.IBEISIA.STATUS_ERROR);
                System.out.println("[INFO] StaleMlServiceReconciliation: " + maId +
                    " no longer vector-routed; marking error");
                shep.commitDBTransaction();
                return;
            }
            // Call the per-asset enqueue helper directly. This bypasses
            // handleMissingAcmids (which would otherwise fire WBIA HTTP
            // inside this Shepherd transaction) and passes null for
            // topTask so the helper creates a root task internally. The
            // reconciler doesn't need an aggregator parent.
            //
            // The helper commits the child Task with status before it
            // publishes (IA.enqueueMlServiceJob). So when we get here, either:
            //   - enqueue succeeded: the child Task + queue file are durable;
            //   - the queue write failed: the child Task IS still persisted
            //     (orphan, unreachable without a queued job) but the asset
            //     remains in processing-mlservice for next-startup retry;
            //   - the persist or commit failed: nothing was published and
            //     the asset remains in processing-mlservice as well.
            boolean enqueued = org.ecocean.ia.IA.enqueueOneAssetForMlService(
                shep, ma, taxy, /* topTask */ null, context, /* baseUrl */ null);
            if (!enqueued) {
                System.out.println("WARN: StaleMlServiceReconciliation: enqueue FAILED for " +
                    maId + "; leaving processing-mlservice intact for next-startup retry");
                shep.rollbackDBTransaction();
                return;
            }
            // No status update after a successful enqueue. The queued
            // MlServiceProcessor job will set processing-mlservice itself
            // (bumping REVISION) when its Phase 1 picks the work up. We
            // intentionally do NOT mutate ma here: a fast queue consumer
            // could already have advanced detectionStatus to
            // complete-mlservice before our commit lands, and writing
            // back from this stale managed instance would overwrite it.
            //
            // We still need a successful commit so the storeNewTask done
            // inside the helper is finalized (it is already committed via
            // updateDBTransaction, so this commit is essentially a no-op).
            shep.commitDBTransaction();
            System.out.println("[INFO] StaleMlServiceReconciliation: re-enqueued " + maId);
        } catch (Exception ex) {
            System.out.println("WARN: StaleMlServiceReconciliation registerOne failed for " +
                maId + ": " + ex);
            shep.rollbackDBTransaction();
        } finally {
            shep.closeDBTransaction();
        }
    }

    /**
     * Phase A/B/C split per Codex c11 fix-review.
     * <ul>
     *   <li>Phase A: Shepherd open, re-check state, build DTO, close.
     *   <li>Phase B: no Shepherd held; WBIA HTTP via
     *       {@link org.ecocean.ia.plugin.WildbookIAM#registerOneByDto}.
     *   <li>Phase C: Shepherd open, re-load, persist outcome, close.
     * </ul>
     * Ineligible annotations (see
     * {@link org.ecocean.ia.plugin.WildbookIAM#wbiaEligibilityReason}) are
     * parked at MAX_ATTEMPTS so they fall out of the polling query.
     */
    private static void registerOneAnnotationWithWbia(String context, String annId) {
        // ---- Phase A: load DTO under a short transaction. ----
        org.ecocean.ia.plugin.WildbookIAM.WbiaRegisterRequest dto =
            loadWbiaRegisterDto(context, annId);
        if (dto == null) return;  // ineligible / already registered / parked

        // Bail out before starting the non-interruptible HTTP call if
        // shutdown was requested while Phase A was running. Otherwise we
        // would start a 300s WBIA POST that contextDestroyed can't cancel.
        if (Thread.currentThread().isInterrupted() ||
            wbiaRegisterExecutor == null) {
            System.out.println("[INFO] WbiaRegistrationPoll: skipping Phase B for " + annId +
                " (shutdown requested)");
            return;
        }

        // ---- Phase B: no Shepherd held; call WBIA. ----
        org.ecocean.ia.plugin.WildbookIAM iam =
            new org.ecocean.ia.plugin.WildbookIAM(context);
        org.ecocean.ia.plugin.WildbookIAM.WbiaRegisterOutcome outcome =
            iam.registerOneByDto(dto);

        // Skip Phase C if shutdown has been requested while Phase B ran.
        // RestClient is not interruptible mid-IO, so Phase B can outlive
        // awaitTermination; this prevents Phase C from racing the rest of
        // contextDestroyed's cleanup (Shepherd / IndexingManager / etc.).
        if (Thread.currentThread().isInterrupted() ||
            wbiaRegisterExecutor == null) {
            System.out.println("[INFO] WbiaRegistrationPoll: skipping Phase C for " + annId +
                " (shutdown requested)");
            return;
        }

        // ---- Phase C: persist outcome under a short transaction. ----
        persistWbiaRegisterResult(context, annId, outcome);
    }

    /**
     * Phase A. Returns a detached DTO ready for Phase B, or null if the
     * annotation does not need (or cannot get) a Phase-B network call.
     * Null cases: missing annotation, already registered, parked at max
     * attempts, or ineligible (missing media asset / acmId / bbox / etc.).
     * Ineligible annotations are parked here so they stop being polled.
     */
    private static org.ecocean.ia.plugin.WildbookIAM.WbiaRegisterRequest
        loadWbiaRegisterDto(String context, String annId) {
        Shepherd shep = new Shepherd(context);
        shep.setAction("StartupWildbook.WbiaRegistrationPoll.loadDto." + annId);
        shep.beginDBTransaction();
        try {
            org.ecocean.Annotation ann = shep.getAnnotation(annId);
            if (ann == null) {
                shep.commitDBTransaction();
                return null;
            }
            if (Boolean.TRUE.equals(ann.getWbiaRegistered())) {
                shep.commitDBTransaction();
                return null;
            }
            if (ann.getWbiaRegisterAttempts() >= WBIA_REGISTER_MAX_ATTEMPTS) {
                shep.commitDBTransaction();
                return null;
            }
            org.ecocean.media.MediaAsset ma = ann.getMediaAsset();
            // Issue #1787: one eligibility chain shared with the identify-time registration
            // (WildbookIAM.wbiaEligibilityReason). Any failure is permanent for this
            // annotation under its current state, so park it.
            String reason = org.ecocean.ia.plugin.WildbookIAM.wbiaEligibilityReason(ann);
            if (reason != null) {
                System.out.println("WARN: WbiaRegistrationPoll parking " + annId +
                    " (ineligible: " + reason + ")");
                ann.setWbiaRegisterAttempts(WBIA_REGISTER_MAX_ATTEMPTS);
                shep.commitDBTransaction();
                return null;
            }
            // Resolve the individual name now while the Shepherd is open;
            // Phase B has no DB access.
            String name = ann.findIndividualId(shep);
            // Copy bbox into a fresh array so the DTO is fully detached.
            int[] bb = ann.getBbox();
            int[] bbCopy = (bb == null) ? null : new int[] { bb[0], bb[1], bb[2], bb[3] };
            // Capture image-side fields for Phase 0 (image registration).
            // mediaAssetToUri returns null on null webURL — Phase A's
            // validMediaAsset check above already rejected that case, so a
            // null here would be a contract violation we'd want to see.
            String imageUri = org.ecocean.ia.plugin.WildbookIAM.mediaAssetToUri(ma);
            Double imageLatitude = ma.getLatitude();
            Double imageLongitude = ma.getLongitude();
            org.joda.time.DateTime dt = ma.getDateTime();
            Long imageDateTimeMillis = (dt == null) ? null : dt.getMillis();
            org.ecocean.ia.plugin.WildbookIAM.WbiaRegisterRequest dto =
                new org.ecocean.ia.plugin.WildbookIAM.WbiaRegisterRequest(
                    ann.getId(), ann.getAcmId(), ma.getAcmId(), bbCopy,
                    ann.getTheta(), ann.getIAClass(), name,
                    imageUri, imageLatitude, imageLongitude, imageDateTimeMillis);
            shep.commitDBTransaction();
            return dto;
        } catch (Exception ex) {
            System.out.println("WARN: WbiaRegistrationPoll loadWbiaRegisterDto failed for " +
                annId + ": " + ex);
            shep.rollbackDBTransaction();
            return null;
        } finally {
            shep.closeDBTransaction();
        }
    }

    /**
     * Phase C. Re-loads the annotation and writes the outcome of the
     * Phase-B network call. On terminal-success outcomes the annotation
     * is marked registered; on retryable outcomes the attempts counter
     * is bumped and we WARN-log when we hit the abandonment threshold.
     */
    private static void persistWbiaRegisterResult(String context, String annId,
        org.ecocean.ia.plugin.WildbookIAM.WbiaRegisterOutcome outcome) {
        Shepherd shep = new Shepherd(context);
        shep.setAction("StartupWildbook.WbiaRegistrationPoll.persist." + annId);
        shep.beginDBTransaction();
        try {
            org.ecocean.Annotation ann = shep.getAnnotation(annId);
            if (ann == null) {
                shep.commitDBTransaction();
                return;
            }
            if (Boolean.TRUE.equals(ann.getWbiaRegistered())) {
                // Some other path flipped it while Phase B ran; respect that.
                shep.commitDBTransaction();
                return;
            }
            switch (outcome) {
                case REGISTERED_OK:
                case REGISTERED_ALREADY_PRESENT:
                    // Always honor a success outcome even if the row was
                    // parked by a racing poller: stuck-at-attempts==MAX
                    // would otherwise become permanent.
                    ann.setWbiaRegistered(Boolean.TRUE);
                    break;
                case NETWORK_FAIL:
                case RESPONSE_BAD:
                default:
                    if (ann.getWbiaRegisterAttempts() >= WBIA_REGISTER_MAX_ATTEMPTS) {
                        // Already parked by another path; do not increment past MAX.
                        break;
                    }
                    ann.incrementWbiaRegisterAttempts();
                    if (ann.getWbiaRegisterAttempts() >= WBIA_REGISTER_MAX_ATTEMPTS) {
                        System.out.println("WARN: WbiaRegistrationPoll abandoning " + annId +
                            " after " + WBIA_REGISTER_MAX_ATTEMPTS +
                            " attempts (last outcome=" + outcome + "); will not retry");
                    }
                    break;
            }
            shep.commitDBTransaction();
        } catch (Exception ex) {
            System.out.println("WARN: WbiaRegistrationPoll persistWbiaRegisterResult failed for " +
                annId + ": " + ex);
            shep.rollbackDBTransaction();
        } finally {
            shep.closeDBTransaction();
        }
    }

    public void contextDestroyed(ServletContextEvent sce) {
        ServletContext sContext = sce.getServletContext();
        String context = "context0";

        System.out.println("* StartupWildbook destroyed called for: " +
            servletContextInfo(sContext));

        // Stop the WBIA poller first so it does not race teardown of
        // Shepherd / IndexingManager / QueueUtil while a poll cycle is in
        // flight. shutdownWbiaRegisterExecutor signals shutdown by
        // nulling the executor handle and waits up to 15s for in-flight
        // ticks; any tick still running after that gets shutdownNow().
        // The poll loop's interrupt/null checks make subsequent work bail.
        if (submissionWorker != null) submissionWorker.close();
        shutdownWbiaRegisterExecutor();
        OpenSearch.shutdownBackground();
        AnnotationLite.cleanup(sContext, context);
        QueueUtil.cleanup();
        org.ecocean.ia.ParallelIdentify.shutdown();
        MetricsBot.cleanup();
        AcmIdBot.cleanup();
        IndexingManagerFactory.getIndexingManager().shutdown();
    }

    // ml-service migration v2 §commit #11 fix-pass. The polling executor
    // was previously held only in a local variable, which meant redeploys
    // could leak a zombie thread that re-armed on next contextInitialized.
    private static void shutdownWbiaRegisterExecutor() {
        ScheduledExecutorService ses = wbiaRegisterExecutor;
        if (ses == null) return;
        wbiaRegisterExecutor = null;
        System.out.println("STOPPING: StartupWildbook.wbiaRegisterExecutor");
        ses.shutdown();
        try {
            // 15s gives a healthy Phase B WBIA call time to finish so we
            // do not skip its Phase C unnecessarily. RestClient HTTP isn't
            // truly interruptible, so a hung call will still outlive this
            // wait; the per-id and pre-Phase-C interrupt checks in the
            // poller handle that case by bailing out before doing more DB
            // work.
            if (!ses.awaitTermination(15L, TimeUnit.SECONDS)) ses.shutdownNow();
        } catch (InterruptedException ie) {
            ses.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public static void createMatchGraph() {
        System.out.println("Entering createMatchGraph StartupWildbook method.");
        ThreadPoolExecutor es = SharkGridThreadExecutorService.getExecutorService();
        es.execute(new MatchGraphCreationThread());
    }

    /**
     * Try loading the matchGraph from disk cache. If the cache exists and loads
     * successfully, use it directly. Otherwise fall back to the full DB rebuild
     * via MatchGraphCreationThread.
     */
    public static void loadMatchGraphOrRebuild(ServletContext sContext, String context) {
        // Always rebuild the match graph from the database at startup. The match
        // graph is the candidate set for Modified-Groth scans; rebuilding from the
        // DB on every startup guarantees deleted spot maps / encounters cannot
        // reappear as match candidates (issue #1608). The former
        // WEB-INF/MatchGraphCache.json startup cache was only refreshed on a
        // graceful shutdown, so a crash/kill left it stale and the next startup
        // resurrected deleted spots. setMatchGraphReady(false) up front keeps
        // scans gated until the rebuild completes.
        GridManager.setMatchGraphReady(false);
        createMatchGraph();
    }

    public static boolean skipInit(ServletContextEvent sce, String extra) {
        ServletContext sc = sce.getServletContext();

/*   WARNING!  this bad hackery to try to work around "double deployment" ... yuck!
     see:  https://octopus.com/blog/defining-tomcat-context-paths
 */
        String fname = "/tmp/WB_SKIP_INIT" + ((extra == null) ? "" : "_" + extra);
        boolean skip = new File(fname).exists();

        System.out.println("++ StartupWildbook.skipInit() test on " + extra + " [" + fname +
            "] --> " + skip);
        return skip;
    }

    public static String servletContextInfo(ServletContext sc) {
        if (sc == null) return null;
        try {
            return sc.getServletContextName() + " [" + sc.getContextPath() + " via " +
                       sc.getRealPath("/") + "]";
        } catch (Exception ex) {
            System.out.println("WARNING: StartupWildbook.servletContextInfo() threw " +
                ex.toString());
            return "<unknown>";
        }
    }
    
    
    
}
