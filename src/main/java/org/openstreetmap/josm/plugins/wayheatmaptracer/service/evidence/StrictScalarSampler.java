package org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence;

import java.util.OptionalDouble;
import java.util.function.LongConsumer;

import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricRegion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RasterMetricTransform;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RasterPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ScalarEvidenceField;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

/** Central strict bilinear sampler for immutable scalar evidence. */
public final class StrictScalarSampler {
    private StrictScalarSampler() {
        // Utility class.
    }

    /**
     * Samples one metric point only when it is authorized and every contributing corner is observed.
     * No valid neighbor is renormalized across an invalid or out-of-raster corner.
     */
    public static OptionalDouble sample(ScalarEvidenceField field, RasterMetricTransform transform,
            MetricRegion region, MetricPoint point) {
        if (field == null || transform == null || region == null || point == null) {
            throw new IllegalArgumentException("Strict scalar sampling inputs are incomplete");
        }
        if (!region.contains(point)) {
            return OptionalDouble.empty();
        }
        return sampleAuthorized(field, transform, point);
    }

    /** Uses the identical bilinear rule with explicitly metered original membership. */
    public static OptionalDouble sample(ScalarEvidenceField field, RasterMetricTransform transform,
            MetricRegion region, MetricPoint point, CancellationProbe cancellation, LongConsumer admission) {
        if (field == null || transform == null || region == null || point == null
                || cancellation == null || admission == null) {
            throw new IllegalArgumentException("Strict scalar sampling or admission inputs are incomplete");
        }
        if (!region.contains(point, cancellation, admission)) return OptionalDouble.empty();
        return sampleAuthorized(field, transform, point);
    }

    private static OptionalDouble sampleAuthorized(ScalarEvidenceField field, RasterMetricTransform transform,
            MetricPoint point) {
        RasterPoint raster = transform.metricToPixelCenter(point);
        return field.sampleBilinear(raster.x(), raster.y());
    }
}
