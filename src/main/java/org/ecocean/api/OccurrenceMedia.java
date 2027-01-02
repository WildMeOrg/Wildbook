package org.ecocean.api;

import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;

import org.ecocean.Encounter;
import org.ecocean.LabeledKeyword;
import org.ecocean.Util;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;

/** One photo can show several animals. Only include annotations belonging to visible rows. */
final class OccurrenceMedia {
    static final String INDEX_FIELDS = "mediaAssets.id,mediaAssets.uuid,mediaAssets.url," +
        "mediaAssets.mimeTypeMajor,mediaAssets.userFilename,mediaAssets.width,mediaAssets.height";

    private OccurrenceMedia() {}

    private static class Photo {
        final int id;
        final long revision;
        final String uuid;
        final String status;
        final Set<String> parents = new TreeSet<>();
        final Set<String> keywords = new TreeSet<>();
        final List<JSONObject> boxes = new ArrayList<>();
        JSONObject indexed;
        boolean restricted;
        boolean starred;
        boolean imported;

        Photo(Object[] row) {
            id = ((Number)row[0]).intValue();
            revision = row[1] == null ? 0 : ((Number)row[1]).longValue();
            uuid = (String)row[2];
            status = (String)row[3];
        }
    }

    private static void lookup(Shepherd db, String select, List<?> ids, Consumer<Object[]> visit) {
        for (int start = 0; start < ids.size(); start += 250) {
            List<?> batch = ids.subList(start, Math.min(start + 250, ids.size()));
            String placeholders = String.join(",", Collections.nCopies(batch.size(), "?"));
            Query query = db.getPM().newQuery("javax.jdo.query.SQL", select + " IN (" + placeholders + ")");
            try {
                for (Object[] row : (List<Object[]>)query.executeWithArray(batch.toArray())) visit.accept(row);
            } finally {
                query.closeAll();
            }
        }
    }

    // Encounter index documents can contain annotations for *every* animal in a shared
    // photo. Never request that array. Resolve each live parent and its own first feature.
    static JSONArray gallery(List<Encounter> visible, Map<String, JSONObject> docs, Shepherd db,
        HttpServletRequest request, boolean editable) {
        Map<String, Integer> order = new LinkedHashMap<>();
        for (Encounter enc : visible) order.putIfAbsent(enc.getId(), order.size());
        Map<Integer, Photo> photos = new HashMap<>();
        lookup(db, "SELECT ma.\"ID\", ma.\"REVISION\", ma.\"UUID\", ma.\"DETECTIONSTATUS\", " +
            "ea.\"CATALOGNUMBER_OID\", a.\"ID\" AS annot_id, a.\"IACLASS\", a.\"VIEWPOINT\", f.\"PARAMETERS\"" +
            " FROM \"ENCOUNTER_ANNOTATIONS\" ea JOIN \"ANNOTATION\" a ON a.\"ID\" = ea.\"ID_EID\"" +
            " LEFT JOIN \"ANNOTATION_FEATURES\" af ON af.\"ID_OID\" = a.\"ID\" AND af.\"IDX\" = 0" +
            " LEFT JOIN \"MEDIAASSET_FEATURES\" mf ON mf.\"ID_EID\" = af.\"ID_EID\"" +
            " LEFT JOIN \"FEATURE\" f ON f.\"ID\" = af.\"ID_EID\" AND f.\"TYPE_ID_OID\" = 'org.ecocean.boundingBox'" +
            " JOIN \"MEDIAASSET\" ma ON ma.\"ID\" = CASE WHEN af.\"ID_EID\" IS NULL" +
            " THEN a.\"MEDIAASSET_ID_OID\" ELSE mf.\"ID_OID\" END WHERE ea.\"CATALOGNUMBER_OID\"",
            new ArrayList<>(order.keySet()), row -> {
                Photo p = photos.computeIfAbsent(((Number)row[0]).intValue(), key -> new Photo(row));
                String parent = (String)row[4];
                p.parents.add(parent);
                JSONObject box = row[8] == null ? null : box(Util.stringToJSONObject((String)row[8]));
                if (box != null)
                    p.boxes.add(box.put("encounterId", parent).put("id", row[5])
                        .put("iaClass", row[6]).put("viewpoint", row[7]));
            });
        if (photos.isEmpty()) return new JSONArray();

        // A recent encounter document supplies the master URL and dimensions. The asset
        // might have been unlinked or replaced since then, even with the same catalog ID.
        for (Map.Entry<String, JSONObject> entry : docs.entrySet()) {
            JSONObject doc = entry.getValue();
            JSONArray assets = doc.optJSONArray("mediaAssets");
            if (assets == null) continue;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject item = assets.optJSONObject(i);
                Photo p = item == null ? null : photos.get(item.optInt("id", -1));
                if (p == null || !p.parents.contains(entry.getKey())) continue;
                p.imported |= Util.stringExists(doc.optString("importTaskId"));
                if (p.indexed == null && doc.optLong("version") >= p.revision &&
                    p.uuid != null && p.uuid.equals(item.optString("uuid")) &&
                    Util.stringExists(item.optString("mimeTypeMajor")) && Util.stringExists(item.optString("url")))
                    p.indexed = item;
            }
        }
        List<Integer> ids = new ArrayList<>(photos.keySet());
        if (!request.isUserInRole("admin")) {
            // Whole-asset keywords and annotation editors can reveal other animals.
            // Check both feature links and the old direct link, including other sightings.
            Consumer<Object[]> restrict = row -> {
                if (!order.containsKey((String)row[1]))
                    photos.get(((Number)row[0]).intValue()).restricted = true;
            };
            lookup(db, "SELECT DISTINCT mf.\"ID_OID\", ea.\"CATALOGNUMBER_OID\" FROM \"MEDIAASSET_FEATURES\" mf" +
                " JOIN \"ANNOTATION_FEATURES\" af ON af.\"ID_EID\" = mf.\"ID_EID\"" +
                " JOIN \"ENCOUNTER_ANNOTATIONS\" ea ON ea.\"ID_EID\" = af.\"ID_OID\" WHERE mf.\"ID_OID\"",
                ids, restrict);
            lookup(db, "SELECT DISTINCT a.\"MEDIAASSET_ID_OID\", ea.\"CATALOGNUMBER_OID\" FROM \"ANNOTATION\" a" +
                " JOIN \"ENCOUNTER_ANNOTATIONS\" ea ON ea.\"ID_EID\" = a.\"ID\" WHERE a.\"MEDIAASSET_ID_OID\"",
                ids, restrict);
        }
        ids.removeIf(id -> photos.get(id).restricted);
        lookup(db, "SELECT mk.\"ID_OID\", k.\"READABLENAME\", k.\"INDEXNAME\", lk.\"LABEL\" FROM \"MEDIAASSET_KEYWORDS\" mk" +
            " JOIN \"KEYWORD\" k ON k.\"INDEXNAME\" = mk.\"INDEXNAME_EID\"" +
            " LEFT JOIN \"LABELEDKEYWORD\" lk ON lk.\"INDEXNAME\" = k.\"INDEXNAME\" WHERE mk.\"ID_OID\"", ids, row -> {
                Photo photo = photos.get(((Number)row[0]).intValue());
                String value = (String)row[1], label = (String)row[3];
                if (Util.stringExists(value)) photo.keywords.add(Util.stringExists(label) ?
                    label + LabeledKeyword.LABEL_SEPERATOR + value : value);
                photo.starred |= "ProfilePhoto".equalsIgnoreCase(value) ||
                    "ProfilePhoto".equalsIgnoreCase((String)row[2]);
            });

        JSONArray result = new JSONArray();
        long recent = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(5);
        Comparator<String> first = Comparator.comparingInt(order::get);
        photos.values().stream().sorted(Comparator.comparing((Photo p) -> !p.starred)
            .thenComparing(p -> Collections.min(p.parents, first), first).thenComparingInt(p -> p.id))
            .forEach(p -> {
                JSONObject image = image(p, db, request);
                if (image == null) return;
                List<String> parents = new ArrayList<>(p.parents);
                parents.sort(first);
                p.boxes.sort(Comparator.comparing(box -> box.getString("id")));
                if (p.restricted) image.remove("filename");
                else {
                    image.put("keywords", p.keywords);
                    String path = image.optString("filename");
                    int separator = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
                    if (separator >= 0) image.put("filename", path.substring(separator + 1));
                }
                // New uploads can commit before the master derivative exists. Never
                // substitute the private original. Let the client retry recent assets.
                if (!image.has("url") && p.revision >= recent) image.put("previewPending", true);
                result.put(image.put("assetId", p.id).put("encounterId", parents.get(0))
                    .put("encounterIds", parents).put("boxes", p.boxes)
                    .put("canAnnotate", editable && !p.restricted)
                    .put("detectionStatus", p.status).put("imported", p.imported));
            });
        return result;
    }

    private static JSONObject image(Photo p, Shepherd db, HttpServletRequest request) {
        JSONObject item = p.indexed;
        JSONObject photo = new JSONObject();
        if (item != null) {
            if (!"image".equalsIgnoreCase(item.optString("mimeTypeMajor"))) return null;
            photo.put("url", item.getString("url")).put("filename", item.optString("userFilename", null));
            int width = item.optInt("width"), height = item.optInt("height");
            if (width > 0 && height > 0) return photo.put("width", width).put("height", height);
            // Older search documents lack source dimensions. Never position boxes
            // against a downscaled master using its displayed pixel dimensions.
        }
        MediaAsset asset = MediaAssetFactory.load(p.id, db);
        if (asset == null) return null;
        if (asset.getVersion() != p.revision || (p.uuid != null && !p.uuid.equals(asset.getUUID()))) {
            db.getPM().refresh(asset);
            if (p.uuid != null && !p.uuid.equals(asset.getUUID())) return null;
        }
        if (Util.stringExists(asset.getMimeTypeMajor()) && !"image".equalsIgnoreCase(asset.getMimeTypeMajor()))
            return null;
        try {
            if (!photo.has("url")) {
                URL url = asset.safeURL(db, request, "master");
                if (url != null) photo.put("url", url.toExternalForm());
            }
            photo.put("width", (int)asset.getWidth()).put("height", (int)asset.getHeight());
            if (!p.restricted && !photo.has("filename")) photo.put("filename", asset.getUserFilename());
        } catch (RuntimeException brokenStore) {
            // Preserve the link to the encounter when an old image is unavailable.
        }
        return photo;
    }

    // Store geometry in source pixels. The viewer checks the upright image bounds
    // after EXIF rotation and omits full-image placeholder annotations.
    static JSONObject box(JSONObject params) {
        if (params == null) return null;
        double x = params.optDouble("x", 0), y = params.optDouble("y", 0);
        double w = params.optDouble("width"), h = params.optDouble("height");
        double theta = params.optDouble("theta", 0);
        if (w <= 0 || h <= 0 || !Double.isFinite(x + y + w + h + theta)) return null;
        return new JSONObject().put("x", x).put("y", y).put("width", w).put("height", h).put("theta", theta);
    }
}
