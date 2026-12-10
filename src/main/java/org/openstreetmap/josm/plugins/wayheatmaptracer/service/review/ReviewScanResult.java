package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;

/** Detached geographic findings and assessed or excluded parts of the downloaded area. */
public record ReviewScanResult(List<ReviewArea> areas, Map<Coverage, Footprint> coverage, RidgeLookup ridges) {
    public ReviewScanResult(List<ReviewArea> areas, Map<Coverage, Footprint> coverage) {
        this(areas, coverage, (lon, lat) -> Optional.empty());
    }

    public ReviewScanResult {
        areas = List.copyOf(areas);
        coverage = Map.copyOf(coverage);
        java.util.Objects.requireNonNull(ridges);
    }

    @FunctionalInterface
    public interface RidgeLookup {
        Optional<RidgeMeasurement> nearest(double lon, double lat);
    }

    public enum RidgeDecision { MATCHED, SHORT, MISSING, DEVIATION, SHADOWED }
    public record RidgeMeasurement(RidgeDecision decision, double supportedMetres) { }

    /** Explain this point using only the coverage and measurements from the completed scan. */
    public String explain(double lon, double lat, ReviewScanOptions options) {
        for (Coverage reason : Coverage.values()) {
            if (reason == Coverage.ASSESSED || !contains(reason, lon, lat)) continue;
            return switch (reason) {
                case UNKNOWN_OSM -> "Unassessed here. Verify OSM coverage and scan again.";
                case CHANGED_IMAGERY, UNKNOWN_IMAGERY -> "Unassessed here. Let the heatmap load and scan again.";
                case UNKNOWN_COMPARISON_SUPPORT, BOUNDARY_MARGIN -> "Unassessed here. The scan lacked enough surrounding imagery or map context.";
                case CAPACITY -> "Unassessed here. Zoom in and scan a smaller view.";
                case ASSESSED -> throw new AssertionError();
            };
        }
        if (!contains(Coverage.ASSESSED, lon, lat)) return "This point is outside the assessed scan area.";
        return ridges.nearest(lon, lat).map(note -> switch (note.decision()) {
            case MATCHED -> "A nearby heatmap line follows a mapped highway within the " + metres(options.highwayToleranceMetres()) + " tolerance.";
            case SHADOWED -> "A stronger heatmap trace follows the mapped highway here. The weaker side band has insufficient evidence of a separate path.";
            case SHORT -> "Only " + metres(note.supportedMetres()) + " of supported line on this stretch. Reporting requires " + metres(options.minimumOutsideLengthMetres()) + ".";
            case MISSING -> "Missing way. " + metres(note.supportedMetres()) + " of heatmap line lacks a matching highway. The scan compares against OSM ways tagged highway=*.";
            case DEVIATION -> "Suspicious deviation. " + metres(note.supportedMetres()) + " of supported line runs outside the highway tolerance here.";
        }).orElse("Assessed. No linked heatmap line was measured within 5 m of this point. Faint, broad or interrupted marks may be visible here.");
    }

    private boolean contains(Coverage kind, double lon, double lat) {
        Footprint region = coverage.get(kind);
        return region != null && region.contains(lon, lat);
    }

    private static String metres(double value) { return String.format(java.util.Locale.ROOT, "%.1f m", value); }

    public enum Coverage {
        ASSESSED, CHANGED_IMAGERY, UNKNOWN_IMAGERY, UNKNOWN_OSM, UNKNOWN_COMPARISON_SUPPORT,
        BOUNDARY_MARGIN, CAPACITY
    }
}
