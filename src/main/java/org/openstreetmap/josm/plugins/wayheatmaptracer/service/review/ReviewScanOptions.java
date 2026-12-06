package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

/** Mapper-adjusted thresholds, both in ground metres. */
public record ReviewScanOptions(double minimumOutsideLengthMetres, double highwayToleranceMetres) {
    public ReviewScanOptions {
        if (!Double.isFinite(minimumOutsideLengthMetres) || minimumOutsideLengthMetres <= 0
                || !Double.isFinite(highwayToleranceMetres) || highwayToleranceMetres <= 0)
            throw new IllegalArgumentException("Review distances must be positive and finite");
    }
}
