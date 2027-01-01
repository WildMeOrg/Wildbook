package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.ecocean.OpenSearch;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

class AnnotationSimilarityTest {
    private final OpenSearch os = mock(OpenSearch.class);

    private AnnotationSimilarity parse(JSONObject input) throws Exception {
        return new AnnotationSimilarity(new ObjectMapper().readTree(input.toString()));
    }

    private JSONObject run() throws Exception {
        return parse(new JSONObject().put("annotationId", "seed")).lookup(os, "member", false);
    }

    private static JSONObject page(int total, JSONArray hits) {
        return new JSONObject().put("timed_out", false).put("_shards", new JSONObject().put("failed", 0))
            .put("hits", new JSONObject().put("hits", hits)
                .put("total", new JSONObject().put("value", total).put("relation", "eq")));
    }

    private static JSONObject seed(String version) {
        float[] vector = new float[2152];
        vector[0] = 1;
        JSONObject embedding = new JSONObject().put("method", "miewid").put("methodVersion", version)
            .put("vector", new JSONArray(vector));
        JSONObject doc = new JSONObject().put("encounterId", "enc").put("viewpoint", "left")
            .put("encounterTaxonomy", "Fish").put("embeddings", new JSONArray().put(embedding));
        return page(1, new JSONArray().put(new JSONObject().put("_id", "seed").put("_source", doc)));
    }

    @Test void rejectsInvalidSelectorsAndNeverAcceptsRawSearchBodies() {
        for (String invalid : new String[] {"{}", "{annotationId:null}", "{annotationId:7}",
            "{annotationId:' '}", "{query:{}}", "{k:0}", "{k:101}", "{k:1.5}", "{k:'3'}",
            "{k:4294967297}", "{methodVersion:null}", "{candidateIds:[]}", "{candidateIds:[true]}",
            "{locationId:[]}", "{vector:[1,2]}"}) {
            JSONObject input = new JSONObject(invalid);
            if (input.length() > 0 && !input.has("annotationId")) input.put("annotationId", "seed");
            assertEquals(400, assertThrows(AnnotationSimilarity.Rejected.class, () -> parse(input)).status);
        }
    }

    @Test void neverComparesAnUnversionedSeed() throws Exception {
        when(os.querySearch(anyString(), any(), anyInt(), anyInt())).thenReturn(seed(null));
        assertEquals(422, assertThrows(AnnotationSimilarity.Rejected.class, this::run).status);
        verify(os).querySearch(anyString(), any(), anyInt(), anyInt());
    }

    @Test void acceptsExactlyTheIdLimitAndRejectsOneMore() throws Exception {
        JSONArray ids = new JSONArray();
        for (int i = 0; i < AnnotationSimilarity.MAX_CANDIDATES; i++) ids.put("photo-" + i);
        JSONObject body = new JSONObject().put("annotationId", "seed").put("candidateIds", ids);
        parse(body);
        ids.put("extra");
        assertEquals(400, assertThrows(AnnotationSimilarity.Rejected.class, () -> parse(body)).status);
    }

    @Test void neverScoresAnOversizedSetOrReturnsAnArbitraryPrefix() throws Exception {
        int limit = AnnotationSimilarity.MAX_CANDIDATES;
        JSONArray ids = new JSONArray();
        for (int i = 0; i < limit; i++) ids.put(new JSONObject().put("_id", "photo-" + i));
        when(os.querySearch(anyString(), any(), anyInt(), anyInt()))
            .thenReturn(seed("v1"), page(limit + 1, ids));
        assertEquals(422, assertThrows(AnnotationSimilarity.Rejected.class, this::run).status);
        verify(os, times(2)).querySearch(anyString(), argThat(q -> !q.toString().contains("script_score")),
            anyInt(), anyInt());
        verifyNoMoreInteractions(os);
    }

    @Test void canScoreExactlyTheDiscoveryLimit() throws Exception {
        int limit = AnnotationSimilarity.MAX_CANDIDATES;
        JSONArray ids = new JSONArray();
        for (int i = 0; i < limit; i++) ids.put(new JSONObject().put("_id", "photo-" + i));
        JSONArray best = new JSONArray().put(new JSONObject().put("_id", "photo-7").put("_score", 2.00002));
        when(os.querySearch(anyString(), any(), anyInt(), anyInt()))
            .thenReturn(seed("v1"), page(limit, ids), page(limit, best));
        JSONObject result = parse(new JSONObject().put("annotationId", "seed").put("k", 1))
            .lookup(os, "member", false);
        assertEquals(limit, result.getInt("candidateCount"));
        assertEquals(1.0, result.getJSONArray("neighbors").getJSONObject(0).getDouble("cosineSimilarity"));
    }

    @Test void boundsScoringByEnumeratedIdsAndRechecksVisibility() throws Exception {
        JSONArray ids = new JSONArray().put(new JSONObject().put("_id", "photo"));
        when(os.querySearch(anyString(), any(), anyInt(), anyInt()))
            .thenReturn(seed("v1"), page(1, ids)).thenAnswer(call -> {
                JSONObject body = call.getArgument(1);
                JSONObject outer = body.getJSONObject("query").getJSONObject("bool");
                assertTrue(outer.getJSONArray("filter").toString().contains("member"));
                JSONArray filters = outer.getJSONArray("must").getJSONObject(0)
                    .getJSONObject("bool").getJSONArray("filter");
                assertEquals(new JSONArray().put("photo").toString(), filters.getJSONObject(filters.length() - 1)
                    .getJSONObject("ids").getJSONArray("values").toString());
                assertFalse(body.getBoolean("_source"));
                return page(0, new JSONArray()); // photo revoked between enumeration and scoring
            });
        JSONObject result = run();
        assertEquals(0, result.getInt("candidateCount"));
        assertEquals(0, result.getJSONArray("neighbors").length());
    }

    @Test void neverReportsPartialSearchesAsNoMatches() throws Exception {
        JSONObject timeout = page(0, new JSONArray()).put("timed_out", true);
        JSONObject failed = page(0, new JSONArray()).put("_shards", new JSONObject().put("failed", 1));
        for (JSONObject partial : new JSONObject[] {timeout, failed, page(1, new JSONArray())}) {
            when(os.querySearch(anyString(), any(), anyInt(), anyInt())).thenReturn(seed("v1"), partial);
            assertThrows(IOException.class, this::run);
        }
    }
}
