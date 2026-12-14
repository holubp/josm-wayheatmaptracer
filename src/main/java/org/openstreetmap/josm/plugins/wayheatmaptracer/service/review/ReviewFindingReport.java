package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.util.Formatter;
import java.util.Locale;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Context;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Row;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ScanState;

/** Bounded plain text from the selected finding and its frozen scan, with no live map or network reads. */
final class ReviewFindingReport {

    private ReviewFindingReport() { }

    private static String metres(java.util.OptionalDouble value) {
        return value.isPresent() ? String.format(Locale.ROOT, "%.2f m", value.getAsDouble()) : "unavailable";
    }

    static String format(Row row, Context context, ScanState state) {
        return format(row, context, state, false);
    }

    static String format(Row row, Context context, ScanState state, boolean stale) {
        return format(row, context, state, stale, null);
    }

    static String format(Row row, Context context, ScanState state, boolean stale, String scanIdentity) {
        try (var out = new Formatter(Locale.ROOT)) {
            var options = context.options();
            out.format("Missing Highway Review | scan=%s status=%s%n", state, row.status());
            if (scanIdentity != null) out.format("Original scan ID: %s%n", scanIdentity);
            if (stale) out.format("Original scan: result is stale after changes.%n");
            context.source().ifPresent(source -> out.format("activity=%s palette=%s zoom=%d%n",
                    source.scope().activity(), source.palette(), source.zoom()));
            out.format("profile=%s minimum=%s m tolerance=%s m%n", options.traceSensitivity().policyId(),
                    options.minimumOutsideLengthMetres(), options.highwayToleranceMetres());
            out.format("Displayed parts=%d. Coordinates in lat,lon. Measurements refer to the original scan runs.%n",
                    row.portions().size());
            int count = 0;
            for (var part : row.portions()) {
                var points = part.points();
                out.format("%d. %s (%d points)%n", ++count, part.reason(), points.size());
                if (!points.isEmpty()) {
                    var first = points.get(0);
                    var middle = points.get(points.size() / 2);
                    var last = points.get(points.size() - 1);
                    out.format("Start %.7f,%.7f | middle %.7f,%.7f | end %.7f,%.7f%n",
                            first.lat(), first.lon(), middle.lat(), middle.lon(), last.lat(), last.lon());
                }
                part.comparison().ifPresentOrElse(run -> {
                    run.decision().ifPresent(d -> {
                        out.format("Original scan row %d part %d | decision=%s%n", d.originalRow(),
                                d.originalPart(), "UNAVAILABLE".equals(d.rule()) ? "unavailable" : d.rule());
                        out.format("Explaining way=%s | observed overlap=%s | length outside tolerance=%s%n",
                                d.explainingWay().isPresent() ? d.explainingWay().getAsLong() : "unavailable",
                                metres(d.observedOverlapMetres()), metres(d.outsideMetres()));
                        if (d.minOffsetMetres().isPresent() && d.maxOffsetMetres().isPresent())
                            out.format("Observed candidate offsets %.2f to %.2f m%n", d.minOffsetMetres().getAsDouble(),
                                    d.maxOffsetMetres().getAsDouble());
                    });
                    out.format("Supported %.1f m | direct edges=%d with road candidate=%d within tolerance=%d%n",
                            run.supportedMetres(), run.direct(), run.compared(), run.withinTolerance());
                    run.closest().ifPresentOrElse(hit -> out.format(
                            "Closest candidate: way=%d segment=%d distance=%.2f m local edge angle=%.1f°%n",
                            hit.wayId(), hit.segment(), hit.distanceMetres(), hit.edgeAngleDegrees()),
                            () -> out.format("No road candidate recorded on direct edges.%n"));
                }, () -> out.format("Road measurements unavailable.%n"));
            }
            return out.toString().stripTrailing();
        }
    }
}
