package org.ecocean.api;

import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;

import org.apache.http.client.config.RequestConfig;
import org.ecocean.Encounter;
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
    private static final String ROW_FIELDS =
        "sex,verbatimLocality,lifeStage,taxonomy,otherCatalogNumbers,behavior,haplotype," +
        "numberMediaAssets,mediaAssetKeywords,tissueSampleIds,measurements";
    private static final String PHOTO_FIELDS = ",mediaAssets.url,mediaAssets.mimeTypeMajor";

    /** Multi-get avoids result-window limits and never uses indexed ACLs or parent membership. */
    static Map<String, JSONObject> indexed(List<Encounter> visible, String fields) {
        Map<String, JSONObject> result = new HashMap<>();
        if (visible.isEmpty()) return result;
        try {
            OpenSearch search = new OpenSearch();
            for (int start = 0; start < visible.size(); start += BATCH_SIZE) {
                List<Encounter> batch = visible.subList(start,
                    Math.min(start + BATCH_SIZE, visible.size()));
                JSONArray ids = new JSONArray();
                for (Encounter enc : batch) ids.put(enc.getId());
                Request request = new Request("POST", "encounter/_mget");
                request.addParameter("_source_includes",
                    "id,version,assignedUsername,individualId,occurrenceId,locationId," + fields);
                request.setJsonEntity(new JSONObject().put("ids", ids).toString());
                request.setOptions(RequestOptions.DEFAULT.toBuilder().setRequestConfig(
                    RequestConfig.custom().setConnectionRequestTimeout(1500)
                        .setConnectTimeout(1500).setSocketTimeout(3000).build()));
                JSONArray docs = new JSONObject(search.getRestResponse(request)).getJSONArray("docs");
                // _mget preserves request order. Verify identities as well as versions.
                for (int i = 0; i < batch.size(); i++) {
                    Encounter enc = batch.get(i);
                    JSONObject hit = docs.optJSONObject(i);
                    if (hit == null || !hit.optBoolean("found") ||
                        !enc.getId().equals(hit.optString("_id"))) continue;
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

    static boolean current(Encounter enc, JSONObject doc) {
        // Some classic setters save just YYYY-MM-DD. That is not precise enough
        // to tell whether another edit on the same day has reached the index.
        String modified = enc.getDWCDateLastModified();
        if (modified != null && modified.trim().length() <= 10) return false;
        return doc != null && enc.getId().equals(doc.optString("id")) &&
            doc.optLong("version", -1) > 0 && enc.getVersion() == doc.optLong("version", -1) &&
            Objects.equals(enc.getLocationID(), doc.optString("locationId", null)) &&
            Objects.equals(enc.getSubmitterID(), doc.optString("assignedUsername", null)) &&
            Objects.equals(enc.getIndividualID(), doc.optString("individualId", null)) &&
            Objects.equals(enc.getOccurrenceID(), doc.optString("occurrenceId", null));
    }

    static Map<String, JSONObject> indexedRows(List<Encounter> visible, boolean profile) {
        return indexed(visible, ROW_FIELDS + (profile ? ",locationGeoPoint" : PHOTO_FIELDS));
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

    private static boolean mayHaveProfilePhoto(JSONObject doc) {
        if (doc == null || doc.optJSONArray("mediaAssetKeywords") == null) return true;
        JSONArray keywords = doc.getJSONArray("mediaAssetKeywords");
        for (int i = 0; i < keywords.length(); i++) {
            if ("ProfilePhoto".equalsIgnoreCase(keywords.optString(i))) return true;
        }
        return false;
    }

    // During an index outage look up just the IDs with featured photos. This
    // avoids walking every animal's media graph to find five ordinary pictures.
    static Set<String> featuredCandidates(List<Encounter> visible, Map<String, JSONObject> docs,
        Shepherd db) {
        Set<String> ids = new HashSet<>();
        List<String> missing = new ArrayList<>();
        for (Encounter enc : visible) {
            JSONObject doc = docs.get(enc.getId());
            if (doc == null || doc.optJSONArray("mediaAssetKeywords") == null) missing.add(enc.getId());
            else if (mayHaveProfilePhoto(doc)) ids.add(enc.getId());
        }
        if (missing.size() <= 5) ids.addAll(missing);
        else {
            for (int start = 0; start < missing.size(); start += BATCH_SIZE) {
                List<String> batch = missing.subList(start, Math.min(start + BATCH_SIZE, missing.size()));
                collectFeatured(db, batch, ids, false);
                collectFeatured(db, batch, ids, true);
            }
        }
        return ids;
    }

    // Annotation.getMediaAsset falls back to a direct asset on older featureless
    // annotations. Check both routes. Per-image keywords are still validated below.
    private static void collectFeatured(Shepherd db, List<String> batch, Set<String> ids, boolean legacy) {
        String assets = legacy ? "a.mediaAsset" : "a.features.contains(f) && f.asset";
        javax.jdo.Query query = db.getPM().newQuery(Encounter.class,
            "ids.contains(catalogNumber) && annotations.contains(a) && " + assets +
            ".keywords.contains(k) && k.readableName == 'ProfilePhoto'");
        query.declareVariables("org.ecocean.Annotation a; org.ecocean.Keyword k" +
            (legacy ? "" : "; org.ecocean.media.Feature f"));
        query.declareParameters("java.util.Collection ids");
        query.setResult("distinct catalogNumber");
        try {
            ids.addAll((List<String>)query.execute(batch));
        } finally {
            query.closeAll();
        }
    }

    static JSONArray gallery(List<Encounter> visible, Map<String, JSONObject> sources,
        Shepherd db, HttpServletRequest request, boolean profile) {
        if (!profile && (request == null || !request.isUserInRole("researcher")))
            return new JSONArray();
        List<Encounter> candidates = new ArrayList<>(visible);
        Set<String> featuredIds = profile ? featuredCandidates(visible, sources, db) : new HashSet<>();
        if (profile) candidates.sort(Comparator.comparing(e -> !featuredIds.contains(e.getId())));
        List<JSONObject> featured = new ArrayList<>();
        List<JSONObject> others = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int limit = profile ? 5 : Integer.MAX_VALUE;
        for (Encounter enc : candidates) {
            JSONObject doc = sources.get(enc.getId());
            boolean checkKeywords = profile ? featuredIds.contains(enc.getId()) : mayHaveProfilePhoto(doc);
            if (featured.size() >= limit ||
                (!checkKeywords && featured.size() + others.size() >= limit)) break;
            if (doc != null && doc.optInt("numberMediaAssets", -1) == 0) continue;
            // Only the researcher-only sighting gallery uses indexed master URLs. The profile
            // gallery needs mid-size assets and per-image ProfilePhoto / NoProfilePhoto rules.
            if (!profile && !checkKeywords && completeImages(doc)) {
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
                if (!preferred && others.size() >= limit) continue;
                try {
                    URL url = asset.safeURL(db, request, profile ? "mid" : null);
                    if (url != null)
                        addPhoto(preferred ? featured : others, seen, enc, url.toString());
                } catch (RuntimeException missingAsset) {
                    // Some historical assets no longer have a resolvable store or parent.
                }
                if (featured.size() >= limit) break;
            }
        }
        featured.addAll(others.subList(0, Math.min(others.size(), limit - featured.size())));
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
