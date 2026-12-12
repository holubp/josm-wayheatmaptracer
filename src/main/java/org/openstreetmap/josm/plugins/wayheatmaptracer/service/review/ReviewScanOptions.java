package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.util.Objects;

/** Mapper-adjusted trace sensitivity and separate distance thresholds in ground metres. */
public record ReviewScanOptions(double minimumOutsideLengthMetres, double highwayToleranceMetres,
        TraceSensitivity traceSensitivity) {
    public enum TraceSensitivity {
        STANDARD("Standard", "ridge-standard-018-v4", .18, .15),
        FAINT_CONTINUOUS("Faint continuous traces", "ridge-faint-continuity-v5", .16, .075);

        private final String label;
        private final String policyId;
        final double minimumPeak;
        // Absolute contrast on the weaker side when the line has longitudinal support.
        final double corroboratedDip;

        TraceSensitivity(String label, String policyId, double minimumPeak, double corroboratedDip) {
            this.label = label;
            this.policyId = policyId;
            this.minimumPeak = minimumPeak;
            this.corroboratedDip = corroboratedDip;
        }

        /** Stable detector policy identifier for recordings. */
        public String policyId() { return policyId; }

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
