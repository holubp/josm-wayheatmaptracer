package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;

/** Geographic review group qualified before any saved status is applied. */
public record ReviewArea(Footprint footprint, List<SupportedPortion> portions) {
    public ReviewArea {
        Objects.requireNonNull(footprint);
        portions = List.copyOf(portions);
        if (portions.isEmpty()) throw new IllegalArgumentException("A review area needs supported evidence");
    }

    public Set<Reason> reasons() {
        EnumSet<Reason> reasons = EnumSet.noneOf(Reason.class);
        for (SupportedPortion portion : portions) reasons.add(portion.reason());
        return Set.copyOf(reasons);
    }

    public enum Reason { MISSING_WAY, SUSPICIOUS_DEVIATION }

    /** A centreline point in geographic coordinates. */
    public record GeographicPoint(double lon, double lat) { }

    /** A road considered by the detector. The angle is measured against the local edge, not its smoothed direction. */
    public record RoadSample(long wayId, int segment, double distanceMetres, double edgeAngleDegrees) { }

    /** Original run measurements, even if a review status subsequently clips the displayed line. */
    public record RoadComparison(double supportedMetres, int direct, int compared, int withinTolerance,
                                 Optional<RoadSample> closest) { }

    /** A single independently qualified stretch and its assessed review footprint. */
    public record SupportedPortion(Reason reason, double supportedLengthMetres,
            List<GeographicPoint> points, Footprint footprint, Optional<RoadComparison> comparison) {
        public SupportedPortion(Reason reason, double supportedLengthMetres,
                List<GeographicPoint> points, Footprint footprint) {
            this(reason, supportedLengthMetres, points, footprint, Optional.empty());
        }

        public SupportedPortion {
            Objects.requireNonNull(comparison);
            Objects.requireNonNull(reason);
            Objects.requireNonNull(footprint);
            points = List.copyOf(points);
            if (points.size() < 2 || !Double.isFinite(supportedLengthMetres) || supportedLengthMetres <= 0) {
                throw new IllegalArgumentException("A supported portion needs a measured stretch");
            }
        }
    }
}
