package org.ecocean.api;

import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import javax.jdo.Query;
import org.ecocean.Encounter;
import org.ecocean.Keyword;
import org.ecocean.LabeledKeyword;
import org.ecocean.MarkedIndividual;
import org.ecocean.SystemValue;
import org.ecocean.Util;
import org.ecocean.media.MediaAsset;
import org.ecocean.media.MediaAssetFactory;
import org.ecocean.servlet.RestKeyword;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONArray;
import org.json.JSONObject;

import static org.ecocean.api.IndividualSightings.lookup;
import static org.ecocean.api.RecordDetail.*;

/** Bounded photo pages. Indexed encounter projections never decide ownership or photo exclusions. */
final class IndividualMedia {
    private static final int PAGE_SIZE = 24;
    private static final String STAR = "ProfilePhoto";
    private static final String EXCLUDE = "NoProfilePhoto";
    private static final Comparator<Encounter> NEWEST = Comparator
        .comparing((Encounter e) -> e.getYear() > 0 ? e.getDate() : "").reversed()
        .thenComparing(Encounter::getId);

    private IndividualMedia() {}

    private static class Photo {
        final int id;
        final long revision;
        final Encounter encounter;
        final Set<String> annotations = new TreeSet<>();
        boolean starred;
        boolean hidden;
        boolean editable;
        boolean tagsVisible;

        Photo(int id, long revision, Encounter encounter) {
            this.id = id;
            this.revision = revision;
            this.encounter = encounter;
        }
    }

    // A portrait is a per-individual choice. Avoid storing URLs, exposing a private
    // asset ID in indexed observations, or consuming the 255-character observation field.
    private static String portraitKey(MarkedIndividual animal) {
        return "individual.portrait." + UUID.nameUUIDFromBytes(animal.getId().getBytes(StandardCharsets.UTF_8));
    }

    // Read a scalar so a portrait changed or cleared on another server takes effect immediately.
    private static Integer pinnedId(MarkedIndividual animal, Shepherd db) {
        Query query = db.getPM().newQuery(SystemValue.class, "this.key == :portrait");
        query.setResult("this.value");
        query.setUnique(true);
        query.setIgnoreCache(true);
        try {
            String raw = (String)query.execute(portraitKey(animal));
            JSONObject data = raw == null ? null : Util.stringToJSONObject(raw);
            return data == null ? null : data.optInt("value", -1);
        } finally {
            query.closeAll();
        }
    }

    private static boolean matches(String name, String readable, String index) {
        return (readable != null && name.equalsIgnoreCase(readable.trim())) || name.equalsIgnoreCase(index);
    }

    // Match Annotation.getMediaAsset(): first feature, with a legacy direct link
    // only on a featureless annotation. When several visible encounters contain
    // the same image, use the newest and only its own annotations and metadata.
    private static Map<Integer, Photo> directory(List<Encounter> visible, Shepherd db,
        Map<Integer, Set<String>> previewLinks) {
        Map<String, Encounter> parents = new HashMap<>();
        visible.forEach(e -> parents.put(e.getId(), e));
        Map<Integer, Photo> photos = new HashMap<>();
        lookup(db, "SELECT ea.\"CATALOGNUMBER_OID\", a.\"ID\", ma.\"ID\", ma.\"REVISION\"" +
            " FROM \"ENCOUNTER_ANNOTATIONS\" ea JOIN \"ANNOTATION\" a ON a.\"ID\" = ea.\"ID_EID\"" +
            " LEFT JOIN \"ANNOTATION_FEATURES\" af ON af.\"ID_OID\" = a.\"ID\" AND af.\"IDX\" = 0" +
            " LEFT JOIN \"MEDIAASSET_FEATURES\" mf ON mf.\"ID_EID\" = af.\"ID_EID\"" +
            " JOIN \"MEDIAASSET\" ma ON ma.\"ID\" = CASE WHEN af.\"ID_EID\" IS NULL" +
            " THEN a.\"MEDIAASSET_ID_OID\" ELSE mf.\"ID_OID\" END WHERE ea.\"CATALOGNUMBER_OID\"",
            new ArrayList<>(parents.keySet()), row -> {
                Encounter enc = parents.get((String)row[0]);
                int id = ((Number)row[2]).intValue();
                if (previewLinks != null)
                    previewLinks.computeIfAbsent(id, key -> new LinkedHashSet<>()).add(enc.getId());
                Photo photo = photos.get(id);
                if (photo == null || NEWEST.compare(enc, photo.encounter) < 0) {
                    photo = new Photo(id, row[3] == null ? 0L : ((Number)row[3]).longValue(), enc);
                    photos.put(id, photo);
                }
                if (enc == photo.encounter) photo.annotations.add((String)row[1]);
            });
        lookup(db, "SELECT mk.\"ID_OID\", k.\"READABLENAME\", k.\"INDEXNAME\"" +
            " FROM \"MEDIAASSET_KEYWORDS\" mk JOIN \"KEYWORD\" k ON k.\"INDEXNAME\" = mk.\"INDEXNAME_EID\"" +
            " WHERE mk.\"ID_OID\"", new ArrayList<>(photos.keySet()), row -> {
                Photo photo = photos.get(((Number)row[0]).intValue());
                photo.hidden |= matches(EXCLUDE, (String)row[1], (String)row[2]);
                photo.starred |= matches(STAR, (String)row[1], (String)row[2]);
            });
        photos.values().removeIf(p -> p.hidden);
        return photos;
    }

    // Use only current encounter projections. Fetch missing MIME types in batches,
    // without deserializing the entire gallery or sending EXIF to the browser.
    private static void filterTypes(Map<Integer, Photo> photos, Map<String, JSONObject> docs, Shepherd db) {
        Map<Integer, String> types = new HashMap<>();
        for (JSONObject doc : docs.values()) {
            JSONArray assets = doc.optJSONArray("mediaAssets");
            if (assets == null) continue;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset != null && Util.stringExists(asset.optString("mimeTypeMajor")))
                    types.put(asset.optInt("id", -1), asset.getString("mimeTypeMajor"));
            }
        }
        List<Integer> missing = new ArrayList<>(photos.keySet());
        missing.removeIf(types::containsKey);
        // Old metadata may be empty or malformed. A failed JSON cast would abort
        // the transaction. Avoid colons in the regex: DataNucleus parses named
        // parameters even inside SQL strings. Recheck the type on the loaded asset.
        lookup(db, "SELECT ma.\"ID\", substring(md.\"DATA\" from " +
            "'\"contentType\"\\s*\\x3a\\s*\"([^/\"]+)')" +
            " FROM \"MEDIAASSET\" ma JOIN \"MEDIAASSETMETADATA\" md" +
            " ON md.\"MEDIAASSETMETADATA_ID\" = ma.\"METADATA_MEDIAASSETMETADATA_ID_OID\" WHERE ma.\"ID\"",
            missing, row -> types.put(((Number)row[0]).intValue(), (String)row[1]));
        photos.keySet().removeIf(id -> !image(types.get(id)));
    }

    private static boolean image(String major) {
        return !Util.stringExists(major) || "image".equalsIgnoreCase(major);
    }

    static JSONObject page(MarkedIndividual animal, List<Encounter> visible, Map<String, JSONObject> docs,
        IndividualAccess access, JSONObject result, boolean profile, boolean fullEdit) {
        int page = 0;
        if (!profile && access.request.getParameter("page") != null) {
            try {
                page = Integer.parseInt(access.request.getParameter("page"));
                if (page < 0) return status(400);
            } catch (NumberFormatException badPage) {
                return status(400);
            }
        }
        Map<Integer, Photo> directory = directory(visible, access.db, null);
        if (!profile) {
            // Narrower than the initial table projection. Skip encounters with no eligible media.
            Set<Encounter> parents = new LinkedHashSet<>();
            directory.values().forEach(p -> parents.add(p.encounter));
            docs = DetailEncounters.indexed(new ArrayList<>(parents), DetailEncounters.MEDIA_TYPES);
        }
        filterTypes(directory, docs, access.db);
        List<Photo> ordered = new ArrayList<>(directory.values());
        ordered.sort(Comparator.comparing((Photo p) -> p.encounter, NEWEST).thenComparingInt(p -> p.id));
        // A new encounter can move an open photo onto a different page.
        // Resolve its ID only inside the live, authorized directory.
        String anchor = profile ? null : access.request.getParameter("anchor");
        StringBuilder order = new StringBuilder();
        for (int i = 0; i < ordered.size(); i++) {
            String id = Integer.toString(ordered.get(i).id);
            order.append(id).append(',');
            if (id.equals(anchor)) page = i / PAGE_SIZE;
        }
        // A small order token allows clients to detect shifted page boundaries
        // without sending or materializing more thumbnails.
        result.put("photoOrder", org.apache.commons.codec.digest.DigestUtils.sha256Hex(order.toString()));
        page = Math.min(page, Math.max(0, (ordered.size() - 1) / PAGE_SIZE));
        int start = page * PAGE_SIZE;
        List<Photo> selected = ordered.subList(start, Math.min(ordered.size(), start + PAGE_SIZE));
        permissions(selected, access, result.optBoolean("editable"));
        Map<String, JSONObject> geometry = boxes(selected, access);
        JSONArray photos = new JSONArray();
        for (Photo p : selected) photos.put(thumbnail(p, geometry, access));
        if (profile && !ordered.isEmpty()) {
            Photo pin = directory.get(pinnedId(animal, access.db));
            result.put("canPickPortrait", fullEdit).put("pinned", pin != null);
            // Try the pin and the newest star. If a store has lost the file,
            // fall back to a usable photo without fetching unbounded assets.
            Set<Photo> choices = new LinkedHashSet<>();
            if (pin != null) choices.add(pin);
            ordered.stream().filter(p -> p.starred).findFirst().ifPresent(choices::add);
            choices.addAll(selected);
            for (Photo portrait : choices) {
                int index = selected.indexOf(portrait);
                // A pin or star may be on any page. Look up only that candidate's
                // visible annotations and keep the same guest redaction as the gallery.
                JSONObject thumb = index < 0 ? thumbnail(portrait, boxes(List.of(portrait), access), access)
                    : photos.getJSONObject(index);
                if (!thumb.has("url")) continue;
                result.put("portrait", new JSONObject().put("assetId", portrait.id).put("url", thumb.get("url"))
                    .put("width", thumb.opt("width")).put("height", thumb.opt("height"))
                    .put("boxes", thumb.opt("boxes")));
                break;
            }
        }
        return result.put("photos", photos).put("photoCount", ordered.size())
            .put("photoPage", page).put("photoPageSize", PAGE_SIZE);
    }

    static void previews(Map<String, JSONObject> peers, IndividualAccess access) {
        List<Encounter> visible = new ArrayList<>();
        for (String id : peers.keySet()) {
            Encounter enc = access.db.getEncounter(id);
            if (access.view(enc)) visible.add(enc);
        }
        // A group image can be the only available photo for several peers.
        Map<Integer, Set<String>> links = new HashMap<>();
        Map<Integer, Photo> media = directory(visible, access.db, links);
        filterTypes(media, Map.of(), access.db);
        List<Photo> ordered = new ArrayList<>(media.values());
        ordered.sort(Comparator.comparing((Photo p) -> !p.starred).thenComparingInt(p -> p.id));
        Map<JSONObject, Integer> attempts = new HashMap<>();
        for (Photo p : ordered) {
            JSONObject thumb = null;
            Set<JSONObject> candidates = new LinkedHashSet<>();
            for (String parent : links.get(p.id)) candidates.add(peers.get(parent));
            for (JSONObject peer : candidates) {
                // A missing preview shouldn't mask every alternative. Bound
                // extra store reads for each of the eight displayed avatars.
                if (peer.has("image") || attempts.getOrDefault(peer, 0) >= 3) continue;
                attempts.merge(peer, 1, Integer::sum);
                if (thumb == null) thumb = thumbnail(p, Map.of(), access);
                if (thumb.has("url")) peer.put("image", thumb.get("url"));
            }
        }
    }

    // Stars and tags affect the whole asset. Include ALL feature links and the
    // legacy column, even if a link was not used for display on this profile.
    private static void permissions(List<Photo> page, IndividualAccess access, boolean editable) {
        if (!access.researcher || page.isEmpty()) return;
        Map<Integer, Photo> targets = new HashMap<>();
        for (Photo photo : page) {
            photo.editable = editable && access.edit(photo.encounter);
            photo.tagsVisible = true;
            targets.put(photo.id, photo);
        }
        if (access.admin) return;
        List<Integer> ids = new ArrayList<>(targets.keySet());
        Consumer<Object[]> check = row -> {
            Photo photo = targets.get(((Number)row[3]).intValue());
            String owner = (String)row[1];
            if (!access.view((String)row[0], owner, (String)row[2])) photo.tagsVisible = false;
            photo.editable &= photo.tagsVisible && access.grants.canEdit(owner);
        };
        String fields = "SELECT DISTINCT e.\"CATALOGNUMBER\", e.\"SUBMITTERID\", e.\"LOCATIONID\", ";
        String from = " FROM \"ENCOUNTER_ANNOTATIONS\" ea JOIN \"ENCOUNTER\" e" +
            " ON e.\"CATALOGNUMBER\" = ea.\"CATALOGNUMBER_OID\"";
        lookup(access.db, fields + "mf.\"ID_OID\"" + from +
            " JOIN \"ANNOTATION_FEATURES\" af ON af.\"ID_OID\" = ea.\"ID_EID\"" +
            " JOIN \"MEDIAASSET_FEATURES\" mf ON mf.\"ID_EID\" = af.\"ID_EID\" WHERE mf.\"ID_OID\"", ids, check);
        lookup(access.db, fields + "a.\"MEDIAASSET_ID_OID\"" + from +
            " JOIN \"ANNOTATION\" a ON a.\"ID\" = ea.\"ID_EID\" WHERE a.\"MEDIAASSET_ID_OID\"", ids, check);
    }

    private static Map<String, JSONObject> boxes(List<Photo> photos, IndividualAccess access) {
        if (access.user == null) return Collections.emptyMap();
        Map<String, Integer> ids = new HashMap<>();
        for (Photo p : photos) p.annotations.forEach(a -> ids.put(a, p.id));
        Map<String, JSONObject> geometry = new HashMap<>();
        lookup(access.db, "SELECT af.\"ID_OID\", mf.\"ID_OID\", f.\"PARAMETERS\" FROM \"ANNOTATION_FEATURES\" af" +
            " JOIN \"FEATURE\" f ON f.\"ID\" = af.\"ID_EID\" JOIN \"MEDIAASSET_FEATURES\" mf" +
            " ON mf.\"ID_EID\" = f.\"ID\" WHERE af.\"IDX\" = 0 AND f.\"TYPE_ID_OID\" = 'org.ecocean.boundingBox'" +
            " AND af.\"ID_OID\"", new ArrayList<>(ids.keySet()), row -> {
                String annotation = (String)row[0];
                if (ids.get(annotation) == ((Number)row[1]).intValue() && row[2] != null)
                    geometry.put(annotation, Util.stringToJSONObject((String)row[2]));
            });
        return geometry;
    }

    // Coordinates and angles refer to the upright source image, never the thumbnail.
    static JSONObject box(JSONObject params, double width, double height) {
        if (params == null || !(width > 0 && height > 0)) return null;
        double x = params.optDouble("x", 0), y = params.optDouble("y", 0);
        double w = params.optDouble("width"), h = params.optDouble("height");
        double theta = params.optDouble("theta", 0);
        if (!(w > 0 && h > 0) || !Double.isFinite(x + y + w + h + theta) ||
            (x == 0 && y == 0 && w == width && h == height && theta == 0)) return null;
        // Test the same rotated shape the viewer draws. Its unrotated origin
        // can be negative even if every corner lies inside the image.
        Rectangle2D rect = new Rectangle2D.Double(x, y, w, h);
        if (!AffineTransform.getRotateInstance(theta, rect.getCenterX(), rect.getCenterY())
            .createTransformedShape(rect).intersects(0, 0, width, height)) return null;
        return new JSONObject().put("x", x).put("y", y).put("width", w).put("height", h).put("theta", theta);
    }

    private static String url(MediaAsset asset, String type, IndividualAccess access) {
        try {
            URL url = asset.safeURL(access.db, access.request, type);
            return url == null ? null : url.toExternalForm();
        } catch (RuntimeException brokenStore) {
            return null;
        }
    }

    private static JSONObject thumbnail(Photo p, Map<String, JSONObject> geometry, IndividualAccess access) {
        JSONObject thumb = new JSONObject().put("assetId", p.id).put("encounterId", p.encounter.getId());
        MediaAsset asset = MediaAssetFactory.load(p.id, access.db);
        if (asset == null) return thumb;
        // Another host can edit a shared image without changing this individual's version.
        if (asset.getVersion() != p.revision) access.db.getPM().refresh(asset);
        if (!image(asset.getMimeTypeMajor())) return thumb;
        thumb.put("url", url(asset, "mid", access)).put("representative", p.starred)
            .put("editable", p.editable).put("assetVersion", p.revision);
        if (geometry.isEmpty()) return thumb;
        boolean rotated = asset.isRotated90Or270();
        double w = rotated ? asset.getHeight() : asset.getWidth();
        double h = rotated ? asset.getWidth() : asset.getHeight();
        if (!Double.isFinite(w) || !Double.isFinite(h) || w <= 0 || h <= 0) return thumb;
        JSONArray rects = new JSONArray();
        for (String id : p.annotations) {
            JSONObject rect = box(geometry.get(id), w, h);
            if (rect != null) rects.put(rect);
        }
        return thumb.put("width", w).put("height", h).put("boxes", rects);
    }

    private static Photo find(List<Encounter> visible, IndividualAccess access, String parent, int id) {
        for (Encounter e : visible)
            if (e.getId().equals(parent)) return directory(List.of(e), access.db, null).get(id);
        return null;
    }

    static JSONObject read(MarkedIndividual animal, List<Encounter> visible, IndividualAccess access,
        JSONObject result) {
        int id;
        try {
            id = Integer.parseInt(access.request.getParameter("assetId"));
        } catch (NumberFormatException invalid) {
            return status(400);
        }
        Photo photo = find(visible, access, access.request.getParameter("encounterId"), id);
        if (photo == null) return status(404);
        MediaAsset asset = MediaAssetFactory.load(id, access.db);
        if (asset == null) return status(404);
        access.db.getPM().refresh(asset);
        if (!image(asset.getMimeTypeMajor())) return status(404);
        permissions(List.of(photo), access, result.optBoolean("editable"));
        JSONObject item = thumbnail(photo, boxes(List.of(photo), access), access);
        if (access.researcher) {
            String master = url(asset, "master", access);
            if (master != null) item.put("url", master);
        }
        if (photo.tagsVisible) {
            JSONArray tags = new JSONArray();
            Set<String> seen = new LinkedHashSet<>();
            if (asset.getKeywords() != null) for (Keyword kw : asset.getKeywords()) {
                String name = kw.getDisplayName();
                if (Util.stringExists(name) && !reserved(kw) && seen.add(name))
                    tags.put(new JSONObject().put("name", name)
                        .put("editable", photo.editable && !(kw instanceof LabeledKeyword) && plainTag(name)));
            }
            item.put("tags", tags);
        }
        Encounter enc = photo.encounter;
        String sighting = IndividualSightings.links(List.of(enc), access.db).get(enc.getId());
        if (enc.getYear() > 0) item.put("date", enc.getDate());
        if (access.user != null) item.put("locationId", enc.getLocationID())
            .put("verbatimEventDate", enc.getVerbatimEventDate());
        item.put("occurrenceId", sighting)
            .put("companions", IndividualSightings.inPhotoSighting(animal.getId(), enc, sighting, access));
        return result.put("photo", item);
    }

    private static boolean reserved(Keyword kw) {
        return matches(STAR, kw.getReadableName(), kw.getIndexname()) ||
            matches(EXCLUDE, kw.getReadableName(), kw.getIndexname());
    }

    // Labeled keywords and viewpoint changes have their own encounter workflow.
    static boolean plainTag(String name) {
        return Util.stringExists(name) && name.length() <= 120 && !name.matches("(?s).*[<>\\p{Cntrl}].*") &&
            !STAR.equalsIgnoreCase(name) && !EXCLUDE.equalsIgnoreCase(name) &&
            RestKeyword.getViewpoint(name) == null;
    }

    private static Keyword keyword(Shepherd db, String name) {
        // Avoid Shepherd.getOrCreateKeyword, which commits independently of the edit.
        lock(db, "SELECT 1 FROM pg_advisory_xact_lock(hashtext('Keyword'), hashtext(?))", name);
        Query<Keyword> query = db.getPM().newQuery(Keyword.class);
        query.setFilter("readableName == :name");
        try {
            for (Keyword kw : (List<Keyword>)query.execute(name)) {
                if (!(kw instanceof LabeledKeyword) && (STAR.equals(name) || !reserved(kw))) return kw;
            }
        } finally {
            query.closeAll();
        }
        return db.getPM().makePersistent(new Keyword(name));
    }

    static JSONObject edit(MarkedIndividual animal, List<Encounter> visible, IndividualAccess access,
        JSONObject edit, boolean fullEdit) {
        if ("portrait".equals(edit.getString("operation")) && edit.optBoolean("automatic")) {
            if (!fullEdit) return status(403);
            SystemValue pin = SystemValue.load(access.db, portraitKey(animal));
            if (pin != null) {
                access.db.getPM().deletePersistent(pin);
                animal.setVersion();
            }
            return status(200);
        }
        int id = edit.getInt("assetId");
        String parent = required(edit, "encounterId");
        if (visible.stream().noneMatch(e -> parent.equals(e.getId()) && access.edit(e))) return status(403);
        Shepherd db = access.db;
        lock(db, "SELECT \"ID\" FROM \"MEDIAASSET\" WHERE \"ID\" = CAST(? AS integer) FOR UPDATE",
            Integer.toString(id));
        Photo photo = find(visible, access, parent, id);
        if (photo == null) return status(404);
        MediaAsset asset = MediaAssetFactory.load(id, db);
        if (asset == null) return status(404);
        db.getPM().refresh(asset);
        if (!image(asset.getMimeTypeMajor())) return status(404);
        String operation = edit.getString("operation");
        if ("portrait".equals(operation)) {
            if (!fullEdit) return status(403);
            SystemValue pin = SystemValue.obtain(db, portraitKey(animal));
            if (javax.jdo.JDOHelper.isPersistent(pin)) db.getPM().refresh(pin);
            pin.setValue(new JSONObject().put("type", "Integer").put("value", id));
            db.getPM().makePersistent(pin);
            animal.setVersion();
            return status(200);
        }
        permissions(List.of(photo), access, true);
        if (!photo.editable) return status(403);
        if (asset.getVersion() != edit.getLong("assetVersion")) return status(409);
        boolean representative = "representative".equals(operation);
        String name = representative ? STAR : required(edit, "tag");
        if (!representative && !plainTag(name)) return status(400).put("error", "invalidTag");
        boolean add = edit.getBoolean("add");
        ArrayList<Keyword> keywords = asset.getKeywords() == null ? new ArrayList<>()
            : new ArrayList<>(asset.getKeywords());
        boolean found = keywords.removeIf(kw -> representative ?
            matches(STAR, kw.getReadableName(), kw.getIndexname()) :
            !(kw instanceof LabeledKeyword) && !reserved(kw) && kw.getReadableName() != null &&
                name.equals(kw.getReadableName().trim()));
        if (found == add) return status(200);
        if (add) keywords.add(keyword(db, name));
        asset.setKeywords(keywords);
        asset.setRevision();
        Encounter.touchEncountersOf(List.of(asset), db);
        animal.setVersion();
        return status(200);
    }
}
