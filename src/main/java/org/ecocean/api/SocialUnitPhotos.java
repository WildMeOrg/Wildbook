package org.ecocean.api;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.jdo.Query;
import javax.servlet.http.HttpServletRequest;
import org.ecocean.SystemValue;
import org.ecocean.Util;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;

/** Resolve at most one thumbnail per displayed individual, from visible encounters only. */
final class SocialUnitPhotos {
    private static final int MAX_ATTEMPTS = 20;
    private SocialUnitPhotos() {}

    static JSONArray page(HttpServletRequest request, Shepherd db, Map<String, Set<String>> eligible) {
        Map<String, Set<Integer>> photos = new HashMap<>();
        Map<Integer, Long> revisions = new HashMap<>();
        Set<String> all = new HashSet<>();
        eligible.values().forEach(all::addAll);

        // Annotation.getMediaAsset uses its first feature, or the direct link on old annotations.
        SocialUnitRoster.batches(db, "SELECT DISTINCT ea.\"CATALOGNUMBER_OID\", ma.\"ID\", ma.\"REVISION\"" +
            " FROM \"ENCOUNTER_ANNOTATIONS\" ea JOIN \"ANNOTATION\" a ON a.\"ID\" = ea.\"ID_EID\"" +
            " LEFT JOIN \"ANNOTATION_FEATURES\" af ON af.\"ID_OID\" = a.\"ID\" AND af.\"IDX\" = 0" +
            " LEFT JOIN \"MEDIAASSET_FEATURES\" mf ON mf.\"ID_EID\" = af.\"ID_EID\"" +
            " JOIN \"MEDIAASSET\" ma ON ma.\"ID\" = CASE WHEN af.\"ID_EID\" IS NULL" +
            " THEN a.\"MEDIAASSET_ID_OID\" ELSE mf.\"ID_OID\" END WHERE ea.\"CATALOGNUMBER_OID\"",
            all, row -> {
                int asset = ((Number)row[1]).intValue();
                revisions.put(asset, row[2] == null ? 0L : ((Number)row[2]).longValue());
                photos.computeIfAbsent((String)row[0], k -> new HashSet<>()).add(asset);
            });
        JSONArray out = new JSONArray();
        if (revisions.isEmpty()) return out;
        Set<Integer> excluded = new HashSet<>();
        Set<Integer> starred = new HashSet<>();
        SocialUnitRoster.batches(db, "SELECT mk.\"ID_OID\", k.\"READABLENAME\", k.\"INDEXNAME\"" +
            " FROM \"MEDIAASSET_KEYWORDS\" mk JOIN \"KEYWORD\" k ON k.\"INDEXNAME\" = mk.\"INDEXNAME_EID\"" +
            " WHERE mk.\"ID_OID\"", revisions.keySet(), row -> {
                int id = ((Number)row[0]).intValue();
                if (matches("NoProfilePhoto", row)) excluded.add(id);
                if (matches("ProfilePhoto", row)) starred.add(id);
            });

        // Filter known non-images before resolving any stores. Older metadata can
        // be malformed, so do not cast it to JSON. Recheck on the loaded asset.
        SocialUnitRoster.batches(db, "SELECT ma.\"ID\", substring(md.\"DATA\" from " +
            "'\"contentType\"\\s*\\x3a\\s*\"([^/\"]+)')" +
            " FROM \"MEDIAASSET\" ma JOIN \"MEDIAASSETMETADATA\" md" +
            " ON md.\"MEDIAASSETMETADATA_ID\" = ma.\"METADATA_MEDIAASSETMETADATA_ID_OID\" WHERE ma.\"ID\"",
            revisions.keySet(), row -> {
                if (row[1] != null && !"image".equalsIgnoreCase((String)row[1]))
                    excluded.add(((Number)row[0]).intValue());
            });

        Map<String, Integer> pins = portraits(db, eligible.keySet());
        eligible.forEach((animal, encounters) -> {
            Set<Integer> candidates = new HashSet<>();
            for (String id : encounters) candidates.addAll(photos.getOrDefault(id, Set.of()));
            candidates.removeAll(excluded);
            Comparator<Integer> rank = Comparator.comparing((Integer id) -> !id.equals(pins.get(animal)))
                .thenComparing(id -> !starred.contains(id)).thenComparing(Comparator.reverseOrder());
            candidates.stream().sorted(rank).limit(MAX_ATTEMPTS).map(id -> url(request, db, id, revisions.get(id)))
                .filter(Util::stringExists).findFirst()
                .ifPresent(url -> out.put(new JSONObject().put("id", animal).put("url", url)));
        });
        return out;
    }

    private static boolean matches(String label, Object[] row) {
        return label.equalsIgnoreCase(String.valueOf(row[1]).trim()) ||
            label.equalsIgnoreCase(String.valueOf(row[2]).trim());
    }

    // Honor the profile selection when the installation has the React Individual editor.
    // The ID is only a preference among eligible assets, never an access grant.
    private static Map<String, Integer> portraits(Shepherd db, Set<String> animals) {
        Map<String, String> keys = new HashMap<>();
        for (String id : animals)
            keys.put("individual.portrait." + UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)), id);
        Query query = db.getPM().newQuery(SystemValue.class, ":keys.contains(this.key)");
        try {
            Map<String, Integer> pins = new HashMap<>();
            query.setResult("this.key, this.value");
            query.setIgnoreCache(true);
            for (Object[] row : (Collection<Object[]>)query.execute(new ArrayList<>(keys.keySet()))) {
                JSONObject json = Util.stringToJSONObject((String)row[1]);
                if (json != null) pins.put(keys.get(row[0]), json.optInt("value", -1));
            }
            return pins;
        } finally {
            query.closeAll();
        }
    }

    private static String url(HttpServletRequest request, Shepherd db, int id, long revision) {
        try {
            MediaAsset asset = MediaAssetFactory.load(id, db);
            if (asset == null) return null;
            if (asset.getVersion() != revision) db.getPM().refresh(asset);
            String type = asset.getMimeTypeMajor();
            if (Util.stringExists(type) && !"image".equalsIgnoreCase(type)) return null;
            URL url = asset.safeURL(db, request, "thumb");
            return url == null ? null : url.toExternalForm();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
