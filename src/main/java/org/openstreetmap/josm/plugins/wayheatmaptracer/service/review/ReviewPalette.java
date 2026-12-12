package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;

/** Decode only recognised, ordered display ramps from original managed review tiles. */
final class ReviewPalette {
    // The short Blue-red ramp omits the lowest tenth. Its index 1 corresponds to 26
    // on the other four ramps. The omitted band cannot support a cross-colour comparison.
    private static final int CROP = 25;
    // Lowest shared, non-transparent band observed in the native tiles.
    private static final int FIRST_SHARED_BAND = 36;
    static final int FAINT_FLOOR = (int) Math.ceil(255 * ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS.minimumPeak);

    private ReviewPalette() { }

    /** Returns null for a rendered or unfamiliar image, where an index has no defined meaning. */
    static byte[] levels(ScanSource source, BufferedImage image, ReviewScanOptions.TraceSensitivity sensitivity) {
        if (!"strava".equals(source.scope().provider()) || !"global-heatmap".equals(source.scope().series())
                || !(image.getColorModel() instanceof IndexColorModel model)
                || model.getPixelSize() != 8 || image.getRaster().getNumBands() != 1) return null;
        int offset = "bluered".equals(source.palette()) ? CROP : 0;
        int last = 255 - offset;
        if (model.getMapSize() < last + 1 || model.getMapSize() > 256 || model.getAlpha(0) != 0
                || !matchesEnds(source.palette(), model.getRGB(0) & 0xffffff, model.getRGB(last))) return null;

        // Native PNGs use a fifth-root opacity ramp, rounded to bytes. Check the
        // whole ramp: ordinary indexed PNG encoders may freely reorder colours.
        // On the cropped ramp the first 25.6 levels have been removed.
        double fraction = offset == 0 ? 0 : .6;
        byte[] levels = new byte[256];
        for (int i = 1; i <= last; i++) {
            double opacity = 255 * Math.pow((i - fraction) / (last - fraction), .2);
            if (model.getAlpha(i) < model.getAlpha(i - 1) || Math.abs(model.getAlpha(i) - opacity) > 1
                    || Math.abs(model.getRed(i) - model.getRed(i - 1)) > 5
                    || Math.abs(model.getGreen(i) - model.getGreen(i - 1)) > 5
                    || Math.abs(model.getBlue(i) - model.getBlue(i - 1)) > 5) return null;
            int rank = i + offset;
            // Keep the weak 50/255 band between Faint and Standard, while
            // preserving the order of the high-intensity core and shoulders.
            if (rank <= CROP) continue;
            int strength = (int) Math.round(255 * Math.pow(rank / 255.0, 1.1));
            if (sensitivity == ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS && rank >= FIRST_SHARED_BAND) {
                strength = Math.max(FAINT_FLOOR, strength);
            }
            levels[i] = (byte) strength;
        }
        // ImageIO can pad a 231-entry PLTE to 256 entries with black.
        for (int i = last + 1; i < model.getMapSize(); i++) {
            if ((model.getRGB(i) & 0xffffff) != 0) return null;
        }
        return levels;
    }

    private static boolean matchesEnds(String palette, int first, int last) {
        return switch (palette) {
            case "hot" -> first == 0x310026 && last == 0xffffffff;
            case "bluered" -> first == 0xcbeff9 && last == 0xffff0f1d;
            case "purple" -> first == 0x1e006f && last == 0xfff7f4ff;
            case "blue" -> first == 0x10004b && last == 0xffffffff;
            case "gray" -> first == 0xc7d5a4 && last == 0xff4b699d;
            default -> false;
        };
    }
}
