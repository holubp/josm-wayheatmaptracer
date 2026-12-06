package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.util.List;
import java.util.Map;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;

/** Detached geographic findings and assessed or excluded parts of the downloaded area. */
public record ReviewScanResult(List<ReviewArea> areas, Map<Coverage, Footprint> coverage) {
    public ReviewScanResult {
        areas = List.copyOf(areas);
        coverage = Map.copyOf(coverage);
    }

    public enum Coverage {
        ASSESSED, CHANGED_IMAGERY, UNKNOWN_IMAGERY, UNKNOWN_OSM, UNKNOWN_COMPARISON_SUPPORT,
        BOUNDARY_MARGIN, CAPACITY
    }
}
