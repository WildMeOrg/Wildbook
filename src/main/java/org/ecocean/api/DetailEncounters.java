package org.ecocean.api;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;

import org.apache.http.client.config.RequestConfig;
import org.ecocean.Encounter;
import org.ecocean.LocationID;
import org.ecocean.OpenSearch;
import org.ecocean.Util;
import org.ecocean.media.MediaAsset;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;
import org.opensearch.client.Request;
import org.opensearch.client.RequestOptions;

/** Read projections only for encounters already authorized by the caller in this transaction. */
final class DetailEncounters {
    private static final int BATCH_SIZE = 250;
    static final String ROW_FIELDS =
        "sex,verbatimLocality,lifeStage,taxonomy,otherCatalogNumbers,behavior,haplotype," +
        "numberMediaAssets,tissueSampleIds,measurements";
    static final String MEDIA_TYPES = "mediaAssets.id,mediaAssets.mimeTypeMajor";
    private static final String PHOTO_FIELDS = ",mediaAssetKeywords,mediaAssets.url,mediaAssets.mimeTypeMajor";

    /** Search by live IDs in bounded batches. Each batch fits in a single result window. */
    static Map<String, JSONObject> indexed(List<Encounter> visible, String fields) {
        Map<String, JSONObject> result = new HashMap<>();
        if (visible.isEmpty()) return result;
        try {
            OpenSearch search = new OpenSearch();
            for (int start = 0; start < visible.size(); start += BATCH_SIZE) {
                List<Encounter> batch = visible.subList(start,
                    Math.min(start + BATCH_SIZE, visible.size()));
                Map<String, Encounter> wanted = new HashMap<>();
                JSONArray ids = new JSONArray();
                for (Encounter enc : batch) {
                    wanted.put(enc.getId(), enc);
                    ids.put(enc.getId());
                }
                Request request = new Request("POST", "encounter/_search");
                request.addParameter("_source_includes",
                    "id,version,assignedUsername,individualId,occurrenceId,locationId," + fields);
                // Fetch many documents together in index order. Skip scoring and total counts.
                // Unrefreshed index writes fall back to the database via current() below.
                JSONObject onlyIds = new JSONObject().put("ids", new JSONObject().put("values", ids));
                request.setJsonEntity(new JSONObject().put("size", ids.length()).put("sort", "_doc")
                    .put("track_total_hits", false).put("query", onlyIds).toString());
                request.setOptions(RequestOptions.DEFAULT.toBuilder().setRequestConfig(
                    RequestConfig.custom().setConnectionRequestTimeout(1500)
                        .setConnectTimeout(1500).setSocketTimeout(3000).build()));
                JSONArray hits = new JSONObject(search.getRestResponse(request))
                    .getJSONObject("hits").getJSONArray("hits");
                for (int i = 0; i < hits.length(); i++) {
                    JSONObject hit = hits.optJSONObject(i);
                    if (hit == null) continue;
                    Encounter enc = wanted.get(hit.optString("_id", null));
                    if (enc == null) continue; // Never accept a hit outside this authorized batch.
                    JSONObject source = hit.optJSONObject("_source");
                    if (current(enc, source)) result.put(enc.getId(), source);
                }
            }
        } catch (IOException | RuntimeException unavailable) {
            // Keep successful batches. Missing, partial and older documents use live values.
            System.err.println("Detail encounter lookup unavailable: " +
                unavailable.getClass().getSimpleName());
        }
        return result;
    }

    static boolean coarseRevision(String modified) {
        return modified == null || modified.trim().length() <= 10;
    }

    static boolean current(Encounter enc, JSONObject doc) {
        // Some classic setters save just YYYY-MM-DD. That is not precise enough
        // to tell whether another edit on the same day has reached the index.
        if (coarseRevision(enc.getDWCDateLastModified())) return false;
        return doc != null && enc.getId().equals(doc.optString("id")) &&
            doc.optLong("version", -1) > 0 && enc.getVersion() == doc.optLong("version", -1) &&
            Objects.equals(enc.getLocationID(), doc.optString("locationId", null)) &&
            Objects.equals(enc.getSubmitterID(), doc.optString("assignedUsername", null)) &&
            Objects.equals(enc.getIndividualID(), doc.optString("individualId", null)) &&
            Objects.equals(enc.getOccurrenceID(), doc.optString("occurrenceId", null));
    }

    static Map<String, JSONObject> indexedRows(List<Encounter> visible, boolean profile) {
        return indexed(visible, ROW_FIELDS + (profile ?
            ",locationGeoPoint,livingStatus,distinguishingScar," + MEDIA_TYPES : PHOTO_FIELDS));
    }

    static JSONObject row(Encounter enc, JSONObject source, boolean anonymous) {
        JSONObject row = new JSONObject().put("id", enc.getId());
        // The index's ISO date can fill in a missing day or month. Keep recorded precision.
        if (enc.getYear() > 0) row.put("date", enc.getDate());
        row.put("occurrenceId", enc.getOccurrenceID());
        row.put("individualId", enc.getIndividualID());
        if (source != null && source.has("numberMediaAssets") &&
            source.optJSONArray("measurements") != null && source.optJSONArray("tissueSampleIds") != null) {
            for (String field : new String[] { "sex", "lifeStage", "taxonomy", "behavior",
                "haplotype", "otherCatalogNumbers" }) row.put(field, source.optString(field, null));
            if (!anonymous) {
                row.put("locationId", source.optString("locationId", null));
                row.put("verbatimLocality", source.optString("verbatimLocality", null));
            }
            row.put("hasMedia", source.optInt("numberMediaAssets") > 0);
            row.put("hasTissue", source.getJSONArray("tissueSampleIds").length() > 0);
            row.put("hasMeasurements", source.getJSONArray("measurements").length() > 0);
        } else {
            row.put("sex", enc.getSex());
            row.put("lifeStage", enc.getLifeStage());
            row.put("taxonomy", enc.getTaxonomyString());
            row.put("behavior", enc.getBehavior());
            row.put("haplotype", enc.getHaplotype());
            row.put("otherCatalogNumbers", enc.getAlternateID());
            if (!anonymous) {
                row.put("locationId", enc.getLocationID());
                row.put("verbatimLocality", enc.getLocation());
            }
            row.put("hasMedia", !Util.isEmpty(enc.getAnnotations()));
            row.put("hasTissue", !Util.isEmpty(enc.getTissueSamples()));
            row.put("hasMeasurements", enc.hasMeasurements());
        }
        if (row.optBoolean("hasMedia") && enc.getEventID() != null &&
            enc.getEventID().contains("youtube")) row.put("hasVideo", true);
        return row;
    }

    static JSONObject position(Encounter enc, JSONObject doc) {
        JSONObject indexed = doc == null ? null : doc.optJSONObject("locationGeoPoint");
        if (indexed != null) {
            JSONObject point = point(indexed.optDouble("lat"), indexed.optDouble("lon"), false);
            if (point != null) return point;
        }
        JSONObject exact = point(enc.getDecimalLatitudeAsDouble(), enc.getDecimalLongitudeAsDouble(), false);
        if (exact != null || !Util.stringExists(enc.getLocationID())) return exact;
        JSONObject tree = LocationID.getLocationIDStructure();
        if (tree == null) return null;
        String lat = LocationID.getLatitude(enc.getLocationID(), tree);
        String lon = LocationID.getLongitude(enc.getLocationID(), tree);
        if (lat == null || lon == null) return null;
        try {
            return point(Double.valueOf(lat), Double.valueOf(lon), true);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static JSONObject point(Double lat, Double lon, boolean approximate) {
        if (lat == null || lon == null || !Double.isFinite(lat) || !Double.isFinite(lon) ||
            Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
        return new JSONObject().put("lat", lat).put("lng", lon).put("approximate", approximate);
    }

    private static boolean mayHaveProfilePhoto(JSONObject doc) {
        if (doc == null || doc.optJSONArray("mediaAssetKeywords") == null) return true;
        JSONArray keywords = doc.getJSONArray("mediaAssetKeywords");
        for (int i = 0; i < keywords.length(); i++) {
            if ("ProfilePhoto".equalsIgnoreCase(keywords.optString(i))) return true;
        }
        return false;
    }

    static JSONArray gallery(List<Encounter> visible, Map<String, JSONObject> sources,
        Shepherd db, HttpServletRequest request, boolean profile) {
        if (!profile && (request == null || !request.isUserInRole("researcher")))
            return new JSONArray();
        List<JSONObject> featured = new ArrayList<>();
        List<JSONObject> others = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Encounter enc : visible) {
            JSONObject doc = sources.get(enc.getId());
            if (doc != null && doc.optInt("numberMediaAssets", -1) == 0) continue;
            // Only the researcher-only sighting gallery uses indexed master URLs. The profile
            // gallery needs mid-size assets and per-image ProfilePhoto / NoProfilePhoto rules.
            if (!profile && !mayHaveProfilePhoto(doc) && completeImages(doc)) {
                JSONArray media = doc.getJSONArray("mediaAssets");
                for (int i = 0; i < media.length(); i++) {
                    JSONObject asset = media.optJSONObject(i);
                    if (asset != null && "image".equals(asset.optString("mimeTypeMajor")))
                        addPhoto(others, seen, enc, asset.optString("url", null));
                }
                continue;
            }
            for (MediaAsset asset : enc.getMedia()) {
                if (asset == null) continue;
                // Older photos sometimes lack metadata. Allow those through the
                // normal safeURL path. The gallery hides images that fail to load.
                String type = asset.getMimeTypeMajor();
                if (Util.stringExists(type) && !"image".equals(type)) continue;
                boolean preferred = asset.hasKeyword("ProfilePhoto");
                if (profile && asset.hasKeyword("NoProfilePhoto")) continue;
                try {
                    URL url = asset.safeURL(db, request, profile ? "mid" : null);
                    if (url != null)
                        addPhoto(preferred ? featured : others, seen, enc, url.toString());
                } catch (RuntimeException missingAsset) {
                    // Some historical assets no longer have a resolvable store or parent.
                }
            }
        }
        featured.addAll(others);
        return new JSONArray(featured);
    }

    // Child images are generated asynchronously, sometimes after indexing.
    private static boolean completeImages(JSONObject doc) {
        JSONArray media = doc.optJSONArray("mediaAssets");
        if (media == null || media.length() != doc.optInt("numberMediaAssets", -1)) return false;
        for (int i = 0; i < media.length(); i++) {
            JSONObject asset = media.optJSONObject(i);
            if (asset == null || !Util.stringExists(asset.optString("mimeTypeMajor")) ||
                ("image".equals(asset.optString("mimeTypeMajor")) &&
                !Util.stringExists(asset.optString("url")))) return false;
        }
        return true;
    }

    private static void addPhoto(List<JSONObject> photos, Set<String> seen, Encounter enc, String url) {
        if (Util.stringExists(url) && seen.add(url))
            photos.add(new JSONObject().put("url", url).put("encounterId", enc.getId()));
    }
}
