package org.ecocean.export;

import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.jdo.JDOException;
import javax.jdo.Query;
import org.ecocean.Annotation;
import org.ecocean.Keyword;
import org.ecocean.media.Feature;
import org.ecocean.media.MediaAsset;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** A reference candidate from an eligible annotation. No persistent objects survive the search transaction. */
final class MobilePackPhoto {
    private static final String[] COORDINATES = {"x", "y", "width", "height"};
    private static final String EXCLUDED = "NoProfilePhoto";
    final int assetId;
    final String annotationId, viewpoint;
    final boolean preferred;
    final float[] vector;
    final double magnitude;
    private final Path source;
    private final String rotationInfo;
    private final ReferenceCrop.PackBox box;

    private MobilePackPhoto(Annotation annotation, float[] vector, double magnitude, MediaAsset asset, Path source,
        ReferenceCrop.PackBox box, boolean preferred) {
        this.annotationId = annotation.getId();
        String label = annotation.getViewpoint();
        this.viewpoint = label == null ? "" : label.strip().toLowerCase(Locale.ROOT);
        this.preferred = preferred;
        this.vector = vector;
        this.magnitude = magnitude;
        this.source = source;
        this.assetId = asset.getIdInt();
        this.rotationInfo = asset.getRotationInfo();
        this.box = box;
    }

    static MobilePackPhoto from(Annotation annotation, float[] vector) {
        double magnitude = MobilePackArchive.magnitude(vector);
        List<Feature> features = annotation.getFeatures();
        if (features == null) return null;
        Feature geometry = null;
        for (Feature feature : features) {
            if (feature == null) return null;
            if (!feature.isUnity() && !"org.ecocean.boundingBox".equals(feature.getType().getId())) continue;
            if (geometry != null) return null;
            geometry = feature;
        }
        if (geometry == null) return null;
        MediaAsset asset = geometry.getMediaAsset();
        if (asset == null || asset != annotation.getMediaAsset()) return null;
        ReferenceCrop.PackBox box = readBox(geometry);
        if (box == null) return null;
        // These are asset keywords. An exclusion takes precedence even on a starred asset.
        boolean preferred = false;
        List<Keyword> keywords = asset.getKeywords();
        if (keywords != null) for (Keyword keyword : keywords) {
            if (keyword == null) continue;
            String readable = keyword.getReadableName(), index = keyword.getIndexname();
            if (matches(EXCLUDED, readable, index)) return null;
            if (matches("ProfilePhoto", readable, index)) preferred = true;
        }
        Path path;
        try { path = asset.localPath(); }
        catch (JDOException ex) { throw ex; }
        catch (RuntimeException ex) { return null; }
        return path == null ? null : new MobilePackPhoto(annotation, vector, magnitude, asset, path, box, preferred);
    }

    private static boolean matches(String name, String readable, String index) {
        return (readable != null && name.equalsIgnoreCase(readable.strip())) || name.equalsIgnoreCase(index);
    }

    /** Read current exclusions and asset existence in batches, bypassing cached media and keywords. */
    static boolean stillPublishable(Shepherd db, Set<Integer> selected) {
        if (selected.isEmpty()) return false;
        List<Integer> ids = new ArrayList<>(selected);
        for (int start = 0; start < ids.size(); start += 250) {
            List<Integer> batch = ids.subList(start, Math.min(start + 250, ids.size()));
            Set<Integer> missing = new HashSet<>(batch);
            String parameters = String.join(",", Collections.nCopies(batch.size(), "?"));
            Query query = db.getPM().newQuery("javax.jdo.query.SQL",
                "SELECT ma.\"ID\", k.\"READABLENAME\", mk.\"INDEXNAME_EID\" FROM \"MEDIAASSET\" ma" +
                " LEFT JOIN \"MEDIAASSET_KEYWORDS\" mk ON mk.\"ID_OID\" = ma.\"ID\"" +
                " LEFT JOIN \"KEYWORD\" k ON k.\"INDEXNAME\" = mk.\"INDEXNAME_EID\"" +
                " WHERE ma.\"ID\" IN (" + parameters + ")");
            try {
                for (Object[] row : (List<Object[]>)query.executeWithArray(batch.toArray())) {
                    missing.remove(((Number)row[0]).intValue());
                    if (matches(EXCLUDED, (String)row[1], (String)row[2])) return false;
                }
                if (!missing.isEmpty()) return false;
            } finally { query.closeAll(); }
        }
        return true;
    }

    private static ReferenceCrop.PackBox readBox(Feature geometry) {
        // Feature.getParameters() returns null for both absent and corrupt saved JSON.
        String saved = geometry.getParametersAsString();
        JSONObject parameters = null;
        if (saved != null) {
            try {
                JSONTokener input = new JSONTokener(saved);
                parameters = new JSONObject(input);
                if (input.nextClean() != 0) return null;
            } catch (JSONException ex) { return null; }
        }
        if (geometry.isUnity())
            return parameters == null || parameters.isEmpty() ? ReferenceCrop.PackBox.WHOLE_IMAGE : null;
        if (parameters == null || parameters.has("transformMatrix")) return null;
        // Annotation.getBbox() substitutes zero for missing coordinates. Require all four here.
        double[] values = new double[COORDINATES.length];
        for (int i = 0; i < values.length; i++) values[i] = parameters.optDouble(COORDINATES[i], Double.NaN);
        double theta = parameters.isNull("theta") ? 0 : parameters.optDouble("theta", Double.NaN);
        return ReferenceCrop.PackBox.from(values, theta);
    }

    static final class Crop {
        final BufferedImage image;
        final double sharpness;

        Crop(BufferedImage image, double sharpness) {
            this.image = image;
            this.sharpness = sharpness;
        }
    }

    Crop crop(String context, Set<Path> unreadable, boolean score) throws Exception {
        if (unreadable.contains(source)) return null;
        if (!available(context)) {
            unreadable.add(source);
            return null;
        }
        BufferedImage image;
        try { image = read(); }
        catch (IOException | RuntimeException ex) {
            // Damaged images can trigger unchecked exceptions in ImageIO readers.
            unreadable.add(source);
            return null;
        }
        // A failed crop does not invalidate other annotations on the same source.
        if (image == null) return null;
        try {
            Shape content = score ? box.content(image.getWidth(), image.getHeight(), rotationInfo) : null;
            image = box.crop(image, rotationInfo);
            if (image == null) return null;
            double sharpness = score ? ReferenceSharpness.variance(image, content) : 0;
            return new Crop(ReferenceCrop.fit(image, 640), sharpness);
        } catch (RuntimeException ex) {
            // A damaged raster or colour profile can fail during pixel conversion after decoding.
            return null;
        }
    }

    /** Fetch an uncached asset only when it might still fill a reference slot. */
    private boolean available(String context) throws Exception {
        if (Files.isRegularFile(source)) return true;
        Shepherd shepherd = new Shepherd(context);
        shepherd.beginDBTransaction();
        try {
            MediaAsset asset = shepherd.getMediaAsset(Integer.toString(assetId));
            if (asset == null || !Objects.equals(rotationInfo, asset.getRotationInfo())) return false;
            try {
                return source.equals(asset.localPath()) && source.equals(MobilePackJobs.localFile(asset));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw ex;
            } catch (JDOException ex) {
                throw ex;
            } catch (Exception ex) {
                // Asset stores may also throw unchecked exceptions for unavailable source files.
                return false;
            }
        } finally { shepherd.rollbackAndClose(); }
    }

    private BufferedImage read() throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(source.toFile())) {
            if (input == null) throw new IOException("Unreadable reference image");
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Unsupported reference image");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input);
                if (!box.usable(reader.getWidth(0), reader.getHeight(0), rotationInfo)) return null;
                return reader.read(0);
            } finally { reader.dispose(); }
        }
    }
}
