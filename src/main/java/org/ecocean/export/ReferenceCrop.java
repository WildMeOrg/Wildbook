package org.ecocean.export;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;

/**
 * Crops annotations the way Wildbook stores them. For assets whose EXIF orientation is 90 or 270
 * ({@link org.ecocean.media.MediaAsset#getRotationInfo()}), stored boxes are pixel coordinates of the
 * upright frame, not of the raw raster that ImageIO decodes. A rotated box (theta, radians) is cut the
 * way ml-service's crop_rect does: rotate the image about the box centre, then take the axis-aligned
 * window. Contains no database or asset-store dependencies.
 */
public final class ReferenceCrop {
    static final long MAX_PACK_PIXELS = 40_000_000L;

    private ReferenceCrop() {}

    /** Rotates a decoded raster to the upright frame; null or non-quadrant rotation info returns it unchanged. */
    public static BufferedImage upright(BufferedImage raster, String rotationInfo) {
        if (rotationInfo == null) return raster;
        boolean clockwise270 = rotationInfo.contains("270");
        if (!clockwise270 && !rotationInfo.contains("90")) return raster;
        int width = raster.getWidth();
        int height = raster.getHeight();
        BufferedImage out = new BufferedImage(height, width, BufferedImage.TYPE_INT_RGB);
        AffineTransform transform = new AffineTransform();
        if (clockwise270) {
            transform.translate(0, width);
            transform.rotate(-Math.PI / 2);
        } else {
            transform.translate(height, 0);
            transform.rotate(Math.PI / 2);
        }
        Graphics2D graphics = out.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            graphics.drawImage(raster, transform, null);
        } finally {
            graphics.dispose();
        }
        return out;
    }

    /**
     * bbox is {x, y, width, height} in the upright frame; theta in radians as stored on the Feature.
     * A missing or empty box, one entirely outside the image, or a rotated one larger than the image
     * yields the whole upright image.
     */
    public static BufferedImage crop(BufferedImage raster, String rotationInfo, int[] bbox, double theta) {
        BufferedImage image = upright(raster, rotationInfo);
        // A rotated window is allocated at the size of the box, so that size needs a limit.
        if (theta != 0 && bbox != null && bbox.length == 4 &&
            (long)bbox[2] * bbox[3] > (long)image.getWidth() * image.getHeight()) return image;
        BufferedImage crop = cropBox(image, bbox, theta);
        return crop == null ? image : crop;
    }

    /** A public reference must have explicit geometry. Only a unity feature selects WHOLE_IMAGE. */
    static final class PackBox {
        static final PackBox WHOLE_IMAGE = new PackBox(null, 0, true);
        private final int[] pixels;
        private final double theta;
        private final boolean integral;

        private PackBox(int[] pixels, double theta, boolean integral) {
            this.pixels = pixels;
            this.theta = theta;
            this.integral = integral;
        }

        static PackBox from(double[] values, double theta) {
            if (values == null || values.length != 4 || !Double.isFinite(theta)) return null;
            int[] pixels = new int[4];
            boolean integral = true;
            for (int i = 0; i < pixels.length; i++) {
                double value = values[i];
                if (!Double.isFinite(value) || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) return null;
                pixels[i] = (int)value;
                if (value != pixels[i]) integral = false;
            }
            if (pixels[2] < 1 || pixels[3] < 1 || (long)pixels[2] * pixels[3] > MAX_PACK_PIXELS) return null;
            return new PackBox(pixels, theta, integral);
        }

        boolean usable(int rawWidth, int rawHeight, String rotationInfo) {
            if (rawWidth < 1 || rawHeight < 1 || (long)rawWidth * rawHeight > MAX_PACK_PIXELS) return false;
            if (this == WHOLE_IMAGE) return true;
            boolean rotated = rotationInfo != null && (rotationInfo.contains("90") || rotationInfo.contains("270"));
            int width = rotated ? rawHeight : rawWidth;
            int height = rotated ? rawWidth : rawHeight;
            Rectangle2D box = new Rectangle2D.Double(pixels[0], pixels[1], pixels[2], pixels[3]);
            if (integral && pixels[0] == 0 && pixels[1] == 0 && pixels[2] == width && pixels[3] == height) return true;
            // Invert the drawing rotation. Check pixel centres so a subpixel overhang cannot mask full coverage.
            Shape region = theta == 0 ? box : AffineTransform.getRotateInstance(theta,
                box.getCenterX(), box.getCenterY()).createTransformedShape(box);
            double insetX = width > 1 ? 0.5 : 0;
            double insetY = height > 1 ? 0.5 : 0;
            Rectangle2D centres = new Rectangle2D.Double(insetX, insetY, width - 2 * insetX, height - 2 * insetY);
            return region.intersects(centres) && !region.contains(centres);
        }

        /** Source coverage in crop coordinates. Null means the crop has no rotation padding. */
        Shape content(int rawWidth, int rawHeight, String rotationInfo) {
            if (theta == 0) return null;
            boolean rotated = rotationInfo != null && (rotationInfo.contains("90") || rotationInfo.contains("270"));
            Shape frame = new Rectangle2D.Double(-(double)pixels[0], -(double)pixels[1],
                rotated ? rawHeight : rawWidth, rotated ? rawWidth : rawHeight);
            Shape content = AffineTransform.getRotateInstance(-theta, pixels[2] / 2.0, pixels[3] / 2.0)
                .createTransformedShape(frame);
            return content.contains(0, 0, pixels[2], pixels[3]) ? null : content;
        }

        BufferedImage crop(BufferedImage raster, String rotationInfo) {
            if (!usable(raster.getWidth(), raster.getHeight(), rotationInfo)) return null;
            BufferedImage image = upright(raster, rotationInfo);
            return this == WHOLE_IMAGE ? image : cropBox(image, pixels, theta);
        }
    }

    private static BufferedImage cropBox(BufferedImage image, int[] bbox, double theta) {
        if (bbox == null || bbox.length != 4 || bbox[2] <= 0 || bbox[3] <= 0) return null;
        int width = bbox[2];
        int height = bbox[3];
        if (theta == 0.0) {
            int x = Math.max(0, bbox[0]);
            int y = Math.max(0, bbox[1]);
            int clampedWidth = Math.min(bbox[0] + width, image.getWidth()) - x;
            int clampedHeight = Math.min(bbox[1] + height, image.getHeight()) - y;
            if (clampedWidth <= 0 || clampedHeight <= 0) return null;
            return image.getSubimage(x, y, clampedWidth, clampedHeight);
        }
        // cv2's positive angle is counter-clockwise while AWT's is clockwise, hence -theta. Drawing the
        // whole source through the transform into the window pads overhang with white like crop_rect.
        double centreX = bbox[0] + width / 2.0;
        double centreY = bbox[1] + height / 2.0;
        BufferedImage window = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = window.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            AffineTransform transform = new AffineTransform();
            transform.translate(width / 2.0 - centreX, height / 2.0 - centreY);
            transform.rotate(-theta, centreX, centreY);
            graphics.drawImage(image, transform, null);
        } finally {
            graphics.dispose();
        }
        return window;
    }

    /** Scales so the longer edge is at most maxEdge (never upscales) and returns an RGB image fit for JPEG. */
    public static BufferedImage fit(BufferedImage image, int maxEdge) {
        double scale = Math.min(1.0, maxEdge / (double)Math.max(image.getWidth(), image.getHeight()));
        if (scale == 1.0 && image.getType() == BufferedImage.TYPE_INT_RGB) return image;
        int width = Math.max(1, (int)Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int)Math.round(image.getHeight() * scale));
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = out.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return out;
    }
}
