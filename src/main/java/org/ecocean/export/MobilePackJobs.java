package org.ecocean.export;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import org.apache.commons.codec.digest.DigestUtils;
import org.ecocean.*;
import org.ecocean.media.MediaAsset;
import org.ecocean.api.EncounterExport;
import org.ecocean.queue.Queue;
import org.ecocean.queue.QueueMessageHandler;
import org.ecocean.queue.QueueUtil;
import org.ecocean.shepherd.core.Shepherd;
import org.json.*;

/** Serial background exports reuse Wildbook's supervised file queue. */
public final class MobilePackJobs {
    private static final Map<String, Queue> QUEUES = new HashMap<>();
    private static final int MAX_ENCOUNTERS = 1000;
    private static final int MAX_EMBEDDINGS = 5000;

    public static boolean enabled(String context) {
        return publisherIssues(context).isEmpty();
    }

    /** Static checks only. Return setting names, never URLs, tokens or filesystem paths. */
    public static List<String> publisherIssues(String context) {
        List<String> issues = new ArrayList<>();
        for (String key : List.of("mobilePackInstanceUrl", "mobilePackServiceUrl")) {
            if (!MobilePackConfiguration.validUrl(publisherSetting(key, context)))
                issues.add(key);
        }
        String path = publisherSetting("mobilePackWorkDir", context);
        try {
            if (path == null || !Path.of(path).isAbsolute()) issues.add("mobilePackWorkDir");
        } catch (InvalidPathException ex) { issues.add("mobilePackWorkDir"); }
        if (!MobilePackPublisher.validToken(publisherSetting("mobilePackPublisherToken", context)))
            issues.add("mobilePackPublisherToken");
        return issues;
    }

    private static String publisherSetting(String key, String context) {
        try {
            return "mobilePackPublisherToken".equals(key) ? CommonConfiguration.getApiAccessProperty(key, context)
                : CommonConfiguration.getProperty(key, context);
        } catch (RuntimeException ex) {
            return null; // Unreadable settings should disable only mobile publishing.
        }
    }

    /** The asset's bytes on local disk, fetched through the asset store when localPath() names a file not present yet. */
    static Path localFile(MediaAsset asset) throws Exception {
        if (asset == null) throw new IllegalArgumentException("Reference photos must be available locally for export");
        Path local = asset.localPath();
        if (local == null || !Files.isRegularFile(local)) {
            // URL-backed stores can name a /tmp file before it has been fetched.
            if (!asset.cacheLocal()) throw new IllegalArgumentException("Reference photo could not be fetched");
            local = asset.localPath();
        }
        if (local == null || !Files.isRegularFile(local))
            throw new IllegalArgumentException("Reference photos must be available locally for export");
        return local;
    }

    public static Path root(String context) throws IOException {
        String configured = CommonConfiguration.getProperty("mobilePackWorkDir", context);
        if (configured == null || !Path.of(configured).isAbsolute())
            throw new IOException("Configure an absolute private mobilePackWorkDir outside the web root");
        Path root = Path.of(configured);
        Files.createDirectories(root);
        return root;
    }

    public static synchronized void start(String context) throws IOException {
        if (QUEUES.containsKey(context)) return;
        if (!enabled(context)) return;
        root(context);
        Queue queue = QueueUtil.getBest(context, "mobile-packs-" + context);
        if (queue == null) throw new IOException("Pack export queue unavailable");
        // FileQueue is at-most-once. Surface interrupted work instead of leaving a permanent spinner.
        try (java.util.stream.Stream<Path> jobs = Files.list(root(context))) {
            for (Path path : (Iterable<Path>)jobs.filter(file -> file.getFileName().toString().matches("[a-f0-9-]{36}\\.json"))::iterator) {
                try {
                    JSONObject pending = new JSONObject(Files.readString(path));
                    String id = pending.getString("jobId");
                    if ("queued".equals(pending.optString("status"))) {
                        queue.publish(id);
                    } else if (java.util.Arrays.asList("building", "publishing").contains(pending.optString("status"))) {
                        pending.put("status", "failed").put("message", "Server restarted during export. Check the current release before submitting again.");
                        save(context, id, pending);
                    }
                } catch (Exception ex) {
                    // One unreadable job file must not keep every other export from starting.
                    System.err.println("Mobile pack job file skipped during startup: " + path.getFileName() + " " + ex);
                }
            }
        }
        queue.consume(new QueueMessageHandler() {
            @Override public boolean handler(String id) throws IOException {
                run(context, id);
                return true;
            }
        });
        QUEUES.put(context, queue);
    }

    public static synchronized String submit(String context, JSONObject request) throws IOException {
        start(context);
        Queue queue = QUEUES.get(context);
        if (queue == null) throw new IOException("Mobile pack publishing is not configured");
        String id = UUID.randomUUID().toString();
        request.put("jobId", id).put("status", "queued").put("createdAt", java.time.Instant.now().toString());
        save(context, id, request, queue);
        return id;
    }

    public static JSONObject read(String context, String id) throws IOException {
        if (!id.matches("[a-f0-9-]{36}")) throw new IOException("Invalid job identity");
        return new JSONObject(Files.readString(root(context).resolve(id + ".json")));
    }

    private static void save(String context, String id, JSONObject job) throws IOException {
        save(context, id, job, null);
    }

    private static void save(String context, String id, JSONObject job, Queue queue) throws IOException {
        Path temporary = null;
        String stage = "writing job record";
        try {
            Path directory = root(context);
            temporary = Files.createTempFile(directory, "job-", ".tmp");
            Files.writeString(temporary, job.toString());
            // Startup requeues *.json records. Only make a new record visible after handoff succeeds.
            if (queue != null) {
                stage = "sending job to file queue";
                queue.publish(id);
                stage = "committing job record";
            }
            Files.move(temporary, directory.resolve(id + ".json"), StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException ex) {
            if (queue != null) System.err.println("Mobile pack job " + id + " failed while " + stage +
                " (" + ex.getClass().getSimpleName() + ")");
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); }
                catch (IOException cleanup) { ex.addSuppressed(cleanup); }
            }
            throw ex;
        }
    }

    private static void run(String context, String id) throws IOException {
        JSONObject job;
        // An eager consumer must wait for submit() to promote the job file.
        synchronized (MobilePackJobs.class) {
            try { job = read(context, id); }
            catch (NoSuchFileException missing) { return; } // Handoff without a committed job.
        }
        if (!"queued".equals(job.optString("status"))) return;
        Path work = null;
        try {
            work = Files.createTempDirectory(root(context), "build-");
            job.put("status", "building"); save(context, id, job);
            build(context, job, work);
            job.put("status", "ready");
        } catch (Exception ex) {
            // No artifact URLs, tokens, or sensitive search filters in public status/errors.
            job.put("status", "failed").put("message", ex instanceof IllegalArgumentException ?
                ex.getMessage() : "Pack export failed. Check the current release and the server logs before submitting again.");
            if (ex instanceof MobilePackArtifacts.ArtifactFailure) {
                MobilePackArtifacts.ArtifactFailure failure = (MobilePackArtifacts.ArtifactFailure)ex;
                job.put("failedArtifact", failure.artifact);
                System.err.println("Mobile pack job " + id + " failed: " + failure.artifact + " (" + failure.reason + ")");
            } else {
                System.err.println("Mobile pack job " + id + " failed: " + ex);
            }
        } finally {
            try {
                save(context, id, job);
            } finally {
                if (work != null) removeTree(work);
            }
        }
    }

    private static void removeTree(Path work) {
        try (java.util.stream.Stream<Path> files = Files.walk(work)) {
            for (Path file : (Iterable<Path>)files.sorted(Comparator.reverseOrder())::iterator)
                Files.deleteIfExists(file);
        } catch (IOException ex) {
            System.err.println("Mobile pack build directory could not be removed: " + work + " " + ex);
        }
    }

    private static void build(String context, JSONObject job, Path work) throws Exception {
        Gallery gallery = new Gallery(job.getString("instanceUrl"));
        Shepherd shepherd = new Shepherd(context);
        MobilePackArchive.Exporter exporter;
        MobilePackConfiguration profile;
        List<String> encounterIds = new ArrayList<>();
        shepherd.beginDBTransaction();
        try {
            User owner = shepherd.getUser(job.getString("owner"));
            if (owner == null || !owner.isAdmin(shepherd)) throw new IllegalArgumentException("Publication requires an administrator");
            exporter = confirmedExporter(job, owner);
            JSONObject stored = OpenSearch.queryLoad(job.getString("searchQueryId"), shepherd);
            if (stored == null || stored.optJSONObject("query") == null || !"encounter".equals(stored.optString("indexName")))
                throw new IllegalArgumentException("An Encounter Search is required");
            JSONObject sanitized = OpenSearch.querySanitize(OpenSearch.queryScrubStored(stored), owner, shepherd);
            List<Encounter> encounters = new ArrayList<>();
            int[] stale = {0}, pendingReview = {0};
            OpenSearch search = new OpenSearch();
            try (OpenSearch.DocValuesSnapshot snapshot = search.openDocValuesSnapshot(List.of("encounter"), "5m")) {
                snapshot.scanQuery("encounter", sanitized, Collections.emptyList(), 500, true, hits -> {
                    for (int n = 0; n < hits.length(); n++) {
                        JSONObject hit = hits.getJSONObject(n);
                        if (!Encounter.opensearchAccess(hit.getJSONObject("_source"), owner, shepherd)) continue;
                        Encounter encounter = shepherd.getEncounter(hit.getString("_id"));
                        // The index can lag deletions; a vanished record is counted, not fatal.
                        if (encounter == null) { stale[0]++; continue; }
                        if (!owner.isAdmin(shepherd) && !encounter.canUserAccess(owner, shepherd)) continue;
                        if (encounter.awaitingMobileReview()) { pendingReview[0]++; continue; }
                        encounters.add(encounter); encounterIds.add(encounter.getCatalogNumber());
                        if (encounters.size() > MAX_ENCOUNTERS)
                            throw new IllegalArgumentException("Narrow the search to at most " + MAX_ENCOUNTERS + " encounters");
                    }
                });
            }
            job.put("pendingReviewCount", pendingReview[0]);
            if (encounters.isEmpty() && pendingReview[0] > 0)
                throw new IllegalArgumentException("The mobile encounters in this search need independent approval.");
            if (encounters.isEmpty()) throw new IllegalArgumentException("No accessible encounters match this search");
            Encounter first = encounters.get(0);
            String taxonomy = first.getTaxonomyString();
            if (taxonomy == null || first.getTaxonomy(shepherd) == null)
                throw new IllegalArgumentException("All search records must have a configured species");
            for (Encounter encounter : encounters) {
                if (!taxonomy.equals(encounter.getTaxonomyString()))
                    throw new IllegalArgumentException("Choose a search containing one species");
            }
            // The dialog shows "taxonomy — feature class"; the worker must not silently use another species profile.
            String selected = job.optString("taxonomy", null);
            if (selected == null || !selected.equals(taxonomy))
                throw new IllegalArgumentException("The search species does not match the selected mobile pipeline");
            profile = IAJsonProperties.iaConfig().getMobilePackConfiguration(first.getTaxonomy(shepherd), job.getString("featureClass"));
            Map<String, MarkedIndividual> identities = EncounterExport.buildEncounterIndividualMap(shepherd, encounters);
            Set<String> annotationIds = new HashSet<>();
            int skipped = 0;
            int vectors = 0;
            JSONObject model = profile.model();
            for (Encounter encounter : encounters) {
                MarkedIndividual identity = identities.get(encounter.getCatalogNumber());
                if (identity == null) { skipped++; continue; }
                for (Annotation annotation : encounter.getAnnotations()) {
                    if (!profile.featureClass().equals(annotation.getIAClass()) || !annotation.getMatchAgainst() ||
                        !annotationIds.add(annotation.getId())) continue;
                    Embedding embedding = annotation.getEmbeddingByMethod(model.getString("method"), model.getString("methodVersion"));
                    if (embedding == null) { skipped++; continue; }
                    float[] vector = embedding.vectorToFloatArray();
                    if (vector == null || vector.length != model.getInt("embeddingDim"))
                        throw new IllegalArgumentException("An embedding does not match the configured mobile dimensions");
                    if (++vectors > MAX_EMBEDDINGS) throw new IllegalArgumentException("Narrow the search to fewer embeddings");
                    gallery.add(identity, annotation, vector);
                }
            }
            job.put("skippedCount", skipped + stale[0]);
        } finally { shepherd.rollbackAndClose(); }
        // Fail before decoding or uploading anything if the released model is not where the profile says.
        JSONObject released = profile.model();
        MobilePackArtifacts.preflight(released.getString("downloadUrl"), released.getLong("sizeBytes"));
        JSONObject detector = profile.detector();
        Path cache = root(context).resolve("artifact-cache");
        Path config = MobilePackArtifacts.detectorConfig(cache, detector);
        Path onnx = MobilePackArtifacts.detectorModel(cache, detector);
        // Image decoding never holds a database connection or persistent objects.
        List<MobilePackArchive.Individual> individuals = gallery.withReferences(context, work, job);
        Path archive = work.resolve("pack.zip");
        JSONObject manifest = MobilePackArchive.write(archive, profile, job.getString("displayName"),
            job.getString("instanceUrl"), exporter, individuals, onnx, config);
        JSONObject descriptor = new JSONObject().put("schemaVersion", 1).put("packId", job.getString("packId"))
            .put("version", job.getString("jobId")).put("displayName", job.getString("displayName"))
            .put("species", profile.species()).put("featureClass", profile.featureClass())
            .put("wildbookInstanceUrl", job.getString("instanceUrl"))
            .put("individualCount", manifest.getInt("individualCount")).put("embeddingCount", manifest.getInt("embeddingCount"))
            .put("archive", new JSONObject().put("sha256", MobilePackArtifacts.sha256(archive)).put("sizeBytes", Files.size(archive)))
            .put("embeddingModel", profile.model());
        if (job.has("expectedCode") || job.has("expectedRevision"))
            descriptor.put("expectedCode", job.getString("expectedCode")).put("expectedRevision", job.getLong("expectedRevision"));
        // Save with the private publishing record. Only a confirmed ready job can authorize links.
        job.put("mobileMembers", gallery.members());
        publishRelease(context, job, descriptor, archive, encounterIds, gallery.selectedAssets);
    }

    static void publishRelease(String context, JSONObject job, JSONObject descriptor, Path archive,
        List<String> encounterIds, Set<Integer> selectedAssets) throws Exception {
        // Recheck the publishing administrator and release consent after building the ZIP.
        Shepherd recheck = new Shepherd(context);
        recheck.beginDBTransaction();
        try {
            User owner = recheck.getUser(job.getString("owner"));
            if (owner == null || !owner.isAdmin(recheck)) throw new IllegalArgumentException("Publication permission changed");
            for (String encounterId : encounterIds) {
                Encounter current = recheck.getEncounter(encounterId);
                if (current == null || current.awaitingMobileReview())
                    throw new IllegalArgumentException("Search records changed; export again");
            }
            confirmedExporter(job, owner);
            if (!MobilePackPhoto.stillPublishable(recheck, selectedAssets)) {
                job.put("referencesChanged", true);
                throw new IllegalArgumentException("A reference photo was removed or excluded. Start a new export.");
            }
        } finally { recheck.rollbackAndClose(); }
        job.put("status", "publishing").put("archiveSha256", descriptor.getJSONObject("archive").getString("sha256"));
        save(context, job.getString("jobId"), job);
        job.put("publication", new MobilePackPublisher(context).publish(descriptor, archive));
        job.put("publicationConfirmedAt", java.time.Instant.now().toString());
    }

    static MobilePackArchive.Exporter confirmedExporter(JSONObject job, User owner) {
        MobilePackArchive.Exporter exporter = MobilePackArchive.Exporter.forAccount(
            owner.getUsername(), owner.getEmailAddress());
        // Legacy jobs did not authorize disclosure. A changed address needs fresh consent too.
        if (exporter == null || !job.getString("owner").equals(owner.getUsername()) ||
            owner.getId() == null || !owner.getId().equals(job.opt("ownerId")) ||
            !exporter.emailHash().equals(job.optString("exporterEmailHash")))
            throw new IllegalArgumentException("Review your account email and confirm a new export.");
        if (!Integer.valueOf(MobilePackArchive.MAX_REFERENCE_PHOTOS).equals(job.opt("confirmedReferenceLimit")))
            throw new IllegalArgumentException("Review the reference photo limit and confirm a new export.");
        return exporter;
    }

    static final class Gallery {
        private final String instance;
        private final Map<String, MobilePackArchive.Individual> groups = new LinkedHashMap<>();
        private final MobilePackReferences references = new MobilePackReferences();
        private Set<Integer> selectedAssets = Collections.emptySet();

        Gallery(String instance) { this.instance = instance; }

        JSONObject members() {
            JSONObject members = new JSONObject();
            for (String id : groups.keySet()) members.put(scopedIdentity(instance, id), id);
            return members;
        }

        void add(MarkedIndividual identity, Annotation annotation, float[] vector) {
            MobilePackArchive.Individual individual = groupIndividual(groups, instance, identity);
            individual.embeddings.add(vector);
            MobilePackPhoto candidate = MobilePackPhoto.from(annotation, vector);
            if (candidate != null) references.add(individual, candidate);
        }

        List<MobilePackArchive.Individual> withReferences(String context, Path work, JSONObject job) throws Exception {
            selectedAssets = references.select(context, work, groups.size());
            // The source IDs are only for the publishing admin's job status.
            JSONArray missing = new JSONArray();
            groups.forEach((id, individual) -> {
                if (individual.photos.isEmpty())
                    missing.put(new JSONObject().put("individualId", id).put("displayName", individual.name));
            });
            if (!missing.isEmpty()) {
                job.put("missingReferences", missing);
                throw new IllegalArgumentException("Publication stopped. Each individual needs a usable reference photo.");
            }
            return new ArrayList<>(groups.values());
        }
    }

    static MobilePackArchive.Individual groupIndividual(Map<String, MobilePackArchive.Individual> groups,
        String instance, MarkedIndividual identity) {
        return groups.computeIfAbsent(identity.getId(),
            id -> new MobilePackArchive.Individual(scopedIdentity(instance, id), identity.getDisplayName(), identity.getSex()));
    }

    // Stable across releases of this source. Prevents cross-instance bare-ID collisions.
    public static String scopedIdentity(String instance, String source) {
        return "wb-" + DigestUtils.sha256Hex(instance + "\n" + source);
    }
}
