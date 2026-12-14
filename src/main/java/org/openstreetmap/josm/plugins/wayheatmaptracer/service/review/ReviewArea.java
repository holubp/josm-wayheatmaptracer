package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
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
                                 Optional<RoadSample> closest, Optional<DecisionSummary> decision) {
        public RoadComparison(double supportedMetres, int direct, int compared, int withinTolerance,
                Optional<RoadSample> closest) {
            this(supportedMetres, direct, compared, withinTolerance, closest, Optional.empty());
        }
        public RoadComparison { Objects.requireNonNull(closest); Objects.requireNonNull(decision); }
    }

    enum DecisionRule {
        UNAVAILABLE, NO_COMPATIBLE_ROAD, INSUFFICIENT_ROAD_OVERLAP,
        FINITE_ROAD_OVERLAP, FINITE_FULL_COVERAGE, CONTINUOUS_ROAD, DIRECT_TERMINAL_SPAN,
        JOINED_SHORT_END, FINITE_ROAD_BOUNDARY, SHARED_BAND, SHORT_ROAD_SHADOW,
        NO_ON_ROAD_RIDGE, INSUFFICIENT_ON_ROAD_OVERLAP, SEPARATE_ON_ROAD_RIDGE, BROAD_ROAD_CORE
    }

    /** Scan-local references and measured facts; empty values were not measured. */
    public record DecisionSummary(int originalRow, int originalPart, String rule, OptionalLong explainingWay,
            OptionalDouble observedOverlapMetres, OptionalDouble outsideMetres,
            OptionalDouble minOffsetMetres, OptionalDouble maxOffsetMetres) {
        public DecisionSummary {
            if (originalRow < 1 || originalPart < 1)
                throw new IllegalArgumentException("Invalid decision reference");
            DecisionRule.valueOf(rule);
            Objects.requireNonNull(explainingWay); Objects.requireNonNull(observedOverlapMetres);
            Objects.requireNonNull(outsideMetres); Objects.requireNonNull(minOffsetMetres); Objects.requireNonNull(maxOffsetMetres);
        }
    }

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
