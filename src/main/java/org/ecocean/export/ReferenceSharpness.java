package org.ecocean.export;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;

/** Variance of the four-neighbour Laplacian at a common scale, before JPEG encoding. */
final class ReferenceSharpness {
    private ReferenceSharpness() {}

    static double variance(BufferedImage crop, Shape content) {
        double scale = 256.0 / Math.max(crop.getWidth(), crop.getHeight());
        int width = (int)Math.round(crop.getWidth() * scale);
        int height = (int)Math.round(crop.getHeight() * scale);
        if (width < 3 || height < 3) return 0;
        BufferedImage image = grayscale(crop);
        // Halve large images progressively to reduce aliasing. Upscale small crops for scoring only.
        while (image.getWidth() != width || image.getHeight() != height) {
            int w = Math.max(width, image.getWidth() / 2);
            int h = Math.max(height, image.getHeight() / 2);
            BufferedImage resized = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
            Graphics2D graphics = resized.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(image, 0, 0, w, h, null);
            } finally { graphics.dispose(); }
            image = resized;
        }
        int[] gray = image.getRaster().getSamples(0, 0, width, height, 0, (int[])null);
        double dx = crop.getWidth() / (double)width, dy = crop.getHeight() / (double)height;
        // Allow for neighbouring samples and bilinear interpolation on both sides of a padded edge.
        double marginX = 3 * dx + 1, marginY = 3 * dy + 1;
        int count = 0;
        long sum = 0, squares = 0;
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                if (content != null && !content.contains((x + 0.5) * dx - marginX,
                    (y + 0.5) * dy - marginY, 2 * marginX, 2 * marginY)) continue;
                count++;
                int i = y * width + x;
                int value = gray[i - width] + gray[i + width] + gray[i - 1] + gray[i + 1] - 4 * gray[i];
                sum += value;
                squares += value * value;
            }
        }
        if (count == 0) return 0;
        double mean = sum / (double)count;
        return Math.max(0, squares / (double)count - mean * mean);
    }

    private static BufferedImage grayscale(BufferedImage source) {
        int width = source.getWidth(), height = source.getHeight();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        byte[] gray = ((DataBufferByte)image.getRaster().getDataBuffer()).getData();
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            source.getRGB(0, y, width, 1, row, 0, width);
            for (int x = 0; x < width; x++) {
                int argb = row[x];
                int luma = 299 * ((argb >> 16) & 255) + 587 * ((argb >> 8) & 255) + 114 * (argb & 255);
                // Composite transparency on black, as in the RGB export.
                gray[y * width + x] = (byte)((luma * (argb >>> 24) + 127_500) / 255_000);
            }
        }
        return image;
    }
}
