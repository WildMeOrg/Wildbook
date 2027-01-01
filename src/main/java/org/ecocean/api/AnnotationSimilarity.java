package org.ecocean.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.ecocean.Embedding;
import org.ecocean.OpenSearch;
import org.ecocean.Util;
import org.json.JSONArray;
import org.json.JSONObject;

/** Exact, single-photo lookup on the existing annotation index. Never accepts a search DSL. */
final class AnnotationSimilarity {
    static final int MAX_CANDIDATES = 2000;
    static final int MAX_K = 100;
    private static final String INDEX = "annotation";
    private static final Set<String> OPTIONS = Set.of("annotationId", "method", "methodVersion",
        "locationId", "projectId", "candidateIds", "k");

    static final class Rejected extends Exception {
        final int status;

        Rejected(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final String annotationId, method, version, location, project;
    private final Set<String> requestedIds = new LinkedHashSet<>();
    private final int k;

    AnnotationSimilarity(JsonNode body) throws Rejected {
        if (body == null || !body.isObject() || !body.has("annotationId"))
            throw new Rejected(400, "annotationId is required");
        for (var keys = body.fieldNames(); keys.hasNext(); )
            if (!OPTIONS.contains(keys.next())) throw new Rejected(400, "unknown option");
        annotationId = text(body.get("annotationId"));
        method = text(body.get("method"));
        version = text(body.get("methodVersion"));
        location = text(body.get("locationId"));
        project = text(body.get("projectId"));
        k = body.has("k") ? body.get("k").intValue() : 20;
        if ((body.has("k") && !body.get("k").isInt()) || k < 1 || k > MAX_K)
            throw new Rejected(400, "k must be an integer from 1 to " + MAX_K);
        if (body.has("candidateIds")) {
            JsonNode ids = body.get("candidateIds");
            if (!ids.isArray() || ids.size() == 0 || ids.size() > MAX_CANDIDATES)
                throw new Rejected(400, "candidateIds must contain 1 to " + MAX_CANDIDATES + " IDs");
            for (JsonNode id : ids) requestedIds.add(text(id));
        }
    }

    private static String text(JsonNode value) throws Rejected {
        if (value == null) return null; // omitted option, distinct from JSON null
        if (!value.isTextual() || value.textValue().isBlank() || value.textValue().length() > 256)
            throw new Rejected(400, "IDs and model selectors must be nonblank strings of up to 256 characters");
        return value.textValue();
    }

    JSONObject lookup(OpenSearch os, String userId, boolean admin) throws IOException, Rejected {
        if (!Util.stringExists(userId)) throw new Rejected(401, "unauthorized");
        String viewer = admin ? null : userId;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        JSONObject seedQuery = OpenSearch.buildIdEligibilityQuery(Set.of(annotationId))
            .put("_source", new JSONArray().put("encounterId").put("encounterTaxonomy")
                .put("viewpoint").put("embeddings"));
        JSONArray seeds = search(os, viewer, seedQuery, 1, deadline).getJSONArray("hits");
        if (seeds.length() == 0) throw new Rejected(404, "annotation unavailable");
        JSONObject seed = seeds.getJSONObject(0).getJSONObject("_source");
        for (String key : new String[] {"encounterId", "encounterTaxonomy", "viewpoint"}) {
            if (!Util.stringExists(seed.optString(key, null)))
                throw new Rejected(422, "query annotation needs an encounter, taxonomy and viewpoint");
        }
        Model model = selectModel(seed.optJSONArray("embeddings"));
        JSONObject result = new JSONObject().put("annotationId", annotationId)
            .put("method", model.method).put("methodVersion", model.version);
        JSONArray neighbors = new JSONArray();
        result.put("neighbors", neighbors).put("candidateCount", 0);

        // Lock the *maximum* set of IDs before running any vector scoring. A count followed by
        // an unbounded search could exceed the cap if the index refreshed between requests.
        Set<String> ids = new LinkedHashSet<>(requestedIds);
        if (ids.isEmpty()) {
            JSONObject eligible = search(os, viewer, candidates(seed, model, null), MAX_CANDIDATES,
                deadline);
            if (total(eligible) > MAX_CANDIDATES)
                throw new Rejected(422, "more than " + MAX_CANDIDATES
                    + " eligible annotations. Narrow with locationId, projectId or candidateIds");
            for (Object hit : eligible.getJSONArray("hits")) ids.add(((JSONObject)hit).getString("_id"));
            if (ids.isEmpty()) return result;
        }
        // Reapply the entire predicate, including visibility, even for caller-supplied IDs.
        JSONObject ranked = search(os, viewer, candidates(seed, model, ids), k, deadline);
        result.put("candidateCount", total(ranked));
        for (Object hit : ranked.getJSONArray("hits")) {
            JSONObject h = (JSONObject)hit;
            double cosine = h.getDouble("_score") - 1.0;
            // OpenSearch scores use floats. Clamp roundoff near the endpoints only.
            if (!Double.isFinite(cosine) || Math.abs(cosine) > 1.001)
                throw new IOException("invalid similarity score");
            neighbors.put(new JSONObject().put("id", h.getString("_id"))
                .put("cosineSimilarity", Math.max(-1.0, Math.min(1.0, cosine))));
        }
        return result;
    }

    private static long total(JSONObject hits) {
        return hits.getJSONObject("total").getLong("value");
    }

    // Stateless single-page reads never touch the UI's cached point-in-time or saved queries.
    private static JSONObject search(OpenSearch os, String viewer, JSONObject query, int size,
        long deadline)
    throws IOException {
        if (viewer != null) query = OpenSearch.applyAclFilter(query, viewer, INDEX);
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (remaining < 1) throw new IOException("similarity search timed out");
        JSONObject res = os.querySearch(INDEX, query.put("timeout", remaining + "ms"), 0, size);
        if (res.getBoolean("timed_out") || res.optBoolean("terminated_early")
            || res.getJSONObject("_shards").getInt("failed") != 0)
            throw new IOException("partial similarity search");
        JSONObject hits = res.getJSONObject("hits");
        if (!"eq".equals(hits.getJSONObject("total").getString("relation"))
            || hits.getJSONArray("hits").length() != Math.min(size, total(hits)))
            throw new IOException("incomplete similarity search");
        return hits;
    }

    private static final class Model {
        final String method, version, field;
        final JSONArray vector;

        Model(String method, String version, String field, JSONArray vector) {
            this.method = method;
            this.version = version;
            this.field = "embeddings." + field;
            this.vector = vector;
        }
    }

    private Model selectModel(JSONArray embeddings) throws Rejected {
        Model selected = null;
        long created = Long.MIN_VALUE;
        String id = "";
        if (embeddings != null) for (Object item : embeddings) {
            JSONObject e = (JSONObject)item;
            String m = e.optString("method", null);
            String v = e.optString("methodVersion", null);
            if (!Util.stringExists(m) || !Util.stringExists(v)
                || (method != null && !method.equals(m)) || (version != null && !version.equals(v)))
                continue;
            for (Map.Entry<Integer, String> field : Embedding.VECTOR_FIELDS.entrySet()) {
                JSONArray vector = e.optJSONArray(field.getValue());
                if (vector == null || vector.length() != field.getKey()) continue;
                long timestamp = e.optLong("created", 0);
                String embeddingId = e.optString("id");
                if (selected != null) {
                    if (!selected.method.equals(m) || !selected.version.equals(v))
                        throw new Rejected(422, "multiple models. Select a single method and methodVersion");
                    if (selected.vector.length() != vector.length())
                        throw new Rejected(422, "inconsistent vector lengths for this model");
                    // Re-extraction of the same model. Prefer the newest, then the greatest ID.
                    if (timestamp < created || (timestamp == created && embeddingId.compareTo(id) <= 0))
                        continue;
                }
                selected = new Model(m, v, field.getValue(), vector);
                created = timestamp;
                id = embeddingId;
            }
        }
        if (selected == null) throw new Rejected(422, "no usable versioned embedding for this selection");
        return selected;
    }

    private static JSONObject term(String field, Object value) {
        return new JSONObject().put("term", new JSONObject().put(field, value));
    }

    private static JSONObject exists(String field) {
        return new JSONObject().put("exists", new JSONObject().put("field", field));
    }

    /** IDs absent means enumerate without scoring. IDs present means score exactly that bounded scope. */
    private JSONObject candidates(JSONObject seed, Model model, Set<String> ids) {
        JSONArray parent = new JSONArray().put(term("matchAgainst", true))
            .put(term("viewpoint", seed.getString("viewpoint")))
            .put(term("encounterTaxonomy", seed.getString("encounterTaxonomy")))
            .put(exists("encounterId"));
        if (location != null) parent.put(term("encounterLocationId", location));
        if (project != null) parent.put(term("encounterProjectIds", project));
        JSONObject root = new JSONObject().put("filter", parent).put("must_not", new JSONArray()
            .put(term("id", annotationId)).put(term("encounterId", seed.getString("encounterId"))));
        JSONObject child = new JSONObject().put("bool", new JSONObject().put("filter", new JSONArray()
            .put(term("embeddings.method", model.method))
            .put(term("embeddings.methodVersion", model.version)).put(exists(model.field))));
        JSONObject body = new JSONObject().put("_source", false)
            .put("query", new JSONObject().put("bool", root));
        if (ids != null) {
            parent.put(OpenSearch.buildIdEligibilityQuery(ids).getJSONObject("query"));
            // Define the score explicitly instead of relying on an engine's kNN score transform.
            // A nested scorer can only see vectors matching BOTH model terms on the same child.
            JSONObject script = new JSONObject().put("lang", "painless")
                .put("source", "Math.max(0.0, 1.0 + cosineSimilarity(params.v, doc[params.field]))")
                .put("params", new JSONObject().put("field", model.field).put("v", model.vector));
            child = new JSONObject().put("script_score", new JSONObject()
                .put("query", child).put("script", script));
            body.put("sort", new JSONArray().put("_score").put("id"));
        } else {
            body.put("sort", new JSONArray().put("_doc"));
        }
        root.put("must", new JSONObject().put("nested", new JSONObject().put("path", "embeddings")
            .put("query", child).put("score_mode", ids == null ? "none" : "max")));
        return body;
    }
}
