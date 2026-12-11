package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.util.Objects;

/** Mapper-adjusted trace sensitivity and separate distance thresholds in ground metres. */
public record ReviewScanOptions(double minimumOutsideLengthMetres, double highwayToleranceMetres,
        TraceSensitivity traceSensitivity) {
    public enum TraceSensitivity {
        STANDARD("Standard"), FAINT_CONTINUOUS("Faint continuous traces");

        private final String label;

        TraceSensitivity(String label) { this.label = label; }

        @Override public String toString() { return label; }
    }

    public ReviewScanOptions(double minimumOutsideLengthMetres, double highwayToleranceMetres) {
        this(minimumOutsideLengthMetres, highwayToleranceMetres, TraceSensitivity.STANDARD);
    }

    public ReviewScanOptions {
        if (!Double.isFinite(minimumOutsideLengthMetres) || minimumOutsideLengthMetres <= 0
                || !Double.isFinite(highwayToleranceMetres) || highwayToleranceMetres <= 0)
            throw new IllegalArgumentException("Review distances must be positive and finite");
        Objects.requireNonNull(traceSensitivity);
    }
}
