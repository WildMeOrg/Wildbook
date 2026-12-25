package org.ecocean.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.http.util.EntityUtils;
import org.ecocean.Encounter;
import org.ecocean.OpenSearch;
import org.ecocean.media.MediaAsset;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.opensearch.client.Request;

class DetailEncountersTest {
    private Encounter encounter(String id) {
        Encounter e = mock(Encounter.class);
        when(e.getId()).thenReturn(id);
        when(e.getVersion()).thenReturn(123L);
        when(e.getDWCDateLastModified()).thenReturn("1970-01-01 00:00:00.123");
        when(e.getYear()).thenReturn(2021);
        when(e.getDate()).thenReturn("2021-02");
        return e;
    }

    private JSONObject doc(String id) {
        return new JSONObject().put("id", id).put("version", 123).put("date", "2021-02-01")
            .put("numberMediaAssets", 3).put("measurements", new JSONArray())
            .put("tissueSampleIds", new JSONArray().put("s"))
            .put("haplotype", "H1").put("assignedUsername", JSONObject.NULL);
    }

    @Test void onlyCurrentDocumentsCanSupplyRows() {
        Encounter e = encounter("one");
        assertTrue(DetailEncounters.current(e, doc("one")));
        for (String field : List.of("individualId", "occurrenceId", "assignedUsername", "locationId",
            "id", "version"))
            assertFalse(DetailEncounters.current(e, doc("one").put(field, "changed")), field);
        JSONObject row = DetailEncounters.row(e, doc("one").put("viewUsers", "private")
            .put("verbatimLocality", "private"), true);
        assertEquals("2021-02", row.getString("date"));
        assertFalse(row.toString().contains("private"));
        assertTrue(row.getBoolean("hasTissue"));
        assertEquals("H1", row.getString("haplotype"));
        when(e.getDWCDateLastModified()).thenReturn(null);
        assertFalse(DetailEncounters.current(e, doc("one")));
        when(e.getDWCDateLastModified()).thenReturn("2023-10-12");
        assertFalse(DetailEncounters.current(e, doc("one")));
        verify(e, never()).getTissueSamples();
        verify(e, never()).getHaplotype();
        when(e.getSex()).thenReturn("female");
        assertEquals("female", DetailEncounters.row(e, null, false).getString("sex"));
        assertEquals("female", DetailEncounters.row(e, new JSONObject(), false).getString("sex"));
    }

    @Test void idSearchIsBoundedAndRetainsOnlyAuthorizedHitsWhenALaterBatchFails() throws Exception {
        List<Encounter> visible = new ArrayList<>();
        for (int i = 0; i < 251; i++) visible.add(encounter("e" + i));
        List<Integer> sizes = new ArrayList<>();
        try (MockedConstruction<OpenSearch> search = mockConstruction(OpenSearch.class,
            (mock, context) -> when(mock.getRestResponse(any())).thenAnswer(call -> {
                Request request = call.getArgument(0);
                assertEquals("encounter/_search", request.getEndpoint());
                assertFalse(request.getParameters().get("_source_includes").contains("viewUsers"));
                JSONObject body = new JSONObject(EntityUtils.toString(request.getEntity()));
                JSONArray ids = body.getJSONObject("query").getJSONObject("ids").getJSONArray("values");
                assertEquals(ids.length(), body.getInt("size"));
                assertFalse(body.getBoolean("track_total_hits"));
                sizes.add(ids.length());
                if (sizes.size() == 2) throw new IOException();
                JSONArray docs = new JSONArray();
                // Omit e0, spoof e1, include an unrequested hit, and return the rest in reverse.
                docs.put(new JSONObject().put("_id", "hidden").put("_source", doc("hidden")));
                for (int i = ids.length() - 1; i >= 1; i--) {
                    String id = ids.getString(i);
                    docs.put(new JSONObject().put("_id", id)
                        .put("_source", doc(i == 1 ? "other" : id)));
                }
                return new JSONObject().put("hits", new JSONObject().put("hits", docs)).toString();
            }))) {
            Map<String, JSONObject> rows = DetailEncounters.indexedRows(visible, true);
            assertEquals(List.of(250, 1), sizes);
            assertEquals(248, rows.size());
            assertTrue(rows.containsKey("e249"));
            assertFalse(rows.containsKey("e1"));
            assertFalse(rows.containsKey("hidden"));
        }
    }

    @Test void absentIndexedUrlsAreResolvedLiveForResearchersOnly() throws Exception {
        Encounter e = encounter("e");
        MediaAsset asset = mock(MediaAsset.class);
        when(asset.getMimeTypeMajor()).thenReturn("image");
        javax.servlet.http.HttpServletRequest request = mock(javax.servlet.http.HttpServletRequest.class);
        when(asset.safeURL(null, request, null)).thenReturn(new URL("https://example.org/image"));
        when(e.getMedia()).thenReturn(new ArrayList<>(List.of(asset)));
        Map<String, JSONObject> docs = Map.of("e", doc("e").put("numberMediaAssets", 1)
            .put("mediaAssetKeywords", new JSONArray())
            .put("mediaAssets", new JSONArray().put(new JSONObject().put("mimeTypeMajor", "image"))));
        assertEquals(0, DetailEncounters.gallery(List.of(e), docs, null, request, false).length());
        when(request.isUserInRole("researcher")).thenReturn(true);
        assertEquals(1, DetailEncounters.gallery(List.of(e), docs, null, request, false).length());
        when(asset.getMimeTypeMajor()).thenReturn(null);
        assertEquals(1, DetailEncounters.gallery(List.of(e), docs, null, request, false).length());
        when(asset.getMimeTypeMajor()).thenReturn("video");
        assertEquals(0, DetailEncounters.gallery(List.of(e), docs, null, request, false).length());
    }

    @Test void changedChildDataInvalidatesAnIndexedVersionImmediately() {
        Encounter e = new Encounter();
        e.touchForIndexing();
        long previous = e.getVersion();
        assertTrue(previous > 0);
        e.touchForIndexing();
        assertTrue(e.getVersion() > previous);
    }

    @Test void profilePhotosUseSafeMidSizesAndRespectPerAssetKeywords() throws Exception {
        Encounter e = encounter("one");
        ArrayList<MediaAsset> assets = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            MediaAsset asset = mock(MediaAsset.class);
            when(asset.getMimeTypeMajor()).thenReturn("image");
            when(asset.hasKeyword("NoProfilePhoto")).thenReturn(i == 0);
            when(asset.hasKeyword("ProfilePhoto")).thenReturn(i == 7);
            when(asset.safeURL(null, null, "mid")).thenReturn(new URL("https://example.org/" + i));
            assets.add(asset);
        }
        when(e.getMedia()).thenReturn(assets);
        JSONArray photos = DetailEncounters.gallery(List.of(e), Map.of(), null, null, true);
        assertEquals(7, photos.length());
        assertTrue(photos.getJSONObject(0).getString("url").endsWith("/7"));
        assertTrue(photos.getJSONObject(1).getString("url").endsWith("/1"));
    }
}
