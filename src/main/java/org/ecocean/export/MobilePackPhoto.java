package org.ecocean.export;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.jdo.JDOException;
import org.ecocean.Annotation;
import org.ecocean.media.Feature;
import org.ecocean.media.MediaAsset;
import org.ecocean.shepherd.core.Shepherd;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** A reference candidate from an eligible annotation. No persistent objects survive the search transaction. */
final class MobilePackPhoto {
    private static final String[] COORDINATES = {"x", "y", "width", "height"};
    private final MobilePackArchive.Individual individual;
    private final Path source;
    private final String assetId, rotationInfo;
    private final ReferenceCrop.PackBox box;

    private MobilePackPhoto(MobilePackArchive.Individual individual, MediaAsset asset, Path source,
        ReferenceCrop.PackBox box) {
        this.individual = individual;
        this.source = source;
        this.assetId = asset.getId();
        this.rotationInfo = asset.getRotationInfo();
        this.box = box;
    }

    static MobilePackPhoto from(MobilePackArchive.Individual individual, Annotation annotation) {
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
        Path path;
        try { path = asset.localPath(); }
        catch (JDOException ex) { throw ex; }
        catch (RuntimeException ex) { return null; }
        return path == null ? null : new MobilePackPhoto(individual, asset, path, box);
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

    void addReference(String context, Path work, Set<Path> unreadable) throws Exception {
        if (individual.photos.size() >= 2 || unreadable.contains(source)) return;
        if (!available(context)) {
            unreadable.add(source);
            return;
        }
        BufferedImage image;
        try { image = read(); }
        catch (IOException | RuntimeException ex) {
            // Damaged images can trigger unchecked exceptions in ImageIO readers.
            unreadable.add(source);
            return;
        }
        if (image == null) return; // Another annotation on this image may still have a usable crop.
        BufferedImage crop = box.crop(image, rotationInfo);
        if (crop == null) return;
        Path output = work.resolve(individual.id + "-" + individual.photos.size() + ".jpg");
        try (OutputStream stream = Files.newOutputStream(output)) {
            if (!ImageIO.write(ReferenceCrop.fit(crop, 640), "jpg", stream))
                throw new IOException("Could not encode reference photo");
        }
        individual.photos.add(output);
    }

    /** Fetch an uncached asset only when it might still fill a reference slot. */
    private boolean available(String context) throws Exception {
        if (Files.isRegularFile(source)) return true;
        if (assetId == null) return false;
        Shepherd shepherd = new Shepherd(context);
        shepherd.beginDBTransaction();
        try {
            MediaAsset asset = shepherd.getMediaAsset(assetId);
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
