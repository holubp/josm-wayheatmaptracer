package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

class V022SourceBoundPreparationTest {
    @Test void capturingOriginalFootprintsPreservesFallbackProfilesAndSharesOrdinaryMeter() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var cancellation = CancellationProbe.NONE;
            var evidence = evidence();
            var field = evidence.fields().get("scalar");
            var source = List.of(new MetricPoint(0, 0), new MetricPoint(6, 0));
            var parameters = EvidenceModelParameters.defaults();
            var factory = new ProbabilisticProfileFactory();
            var chainage = factory.profileChainage(source, 1);
            try (var fallback = owner.child("historical-factory"); var candidate = owner.child("measured-factory")) {
                var baseline = factory.create(source, chainage, 4, false, evidence, field, parameters,
                    cancellation, true, fallback);
                var budget = new SourceContinuitySnapshot.Budget(cancellation, candidate);
                budget.step();
                var actual = factory.createWithMeasuredFootprints(source, chainage, 4, false, evidence, field,
                    parameters, budget, ProbabilisticStateBuilder.OriginalStatePolicy.EXPERIMENTAL_AXIS_ZERO_REQUIRED_V1);
                assertSame(field, actual.source().snapshot().field());
                assertTrue(actual.footprints().factoryCharges().featureUnits() > 0);
                assertEquals(baseline, actual.source().profiles());
                assertTrue(budget.consumed() > 1, "The source collector must charge the same ordinary preparation");
                assertEquals(SourceBandFootprints.Status.MEASURED,
                    actual.footprints().status(new SourceContinuitySnapshot.SourceBandRef(0, 0)));
                assertTrue(actual.footprints().contexts().stream().anyMatch(c ->
                    c.kind() == SourceContinuitySnapshot.QueryKind.MODE_CENTRE && c.result() > 0
                        && c.evidence() == evidence && c.field() == field));
            }
        }
        assertEquals(0, ledger.currentBytes());
    }

    private static EvidenceSnapshot evidence() {
        var decision = MetricRegion.rectangle(-2, -5, 8, 5);
        var capture = MetricRegion.rectangle(-3, -6, 9, 6);
        var frame = LocalMetricFrame.certifiedEquirectangular(new GeographicPoint(0, 0),
            new GeographicPoint(-1, -1), new GeographicPoint(1, 1));
        var transform = new RasterMetricTransform("source-bound-unit",
            RasterMetricTransform.OriginKind.VISIBLE_FIRST_PIXEL_CENTER, new MetricPoint(-3, -6), .25, 0, 0, .25, 1);
        var lineage = new EvidenceFieldLineage(EvidenceFieldLineage.AcquisitionKind.SYNTHETIC,
            EvidenceFieldLineage.DerivationKind.DIRECT_INTENSITY, "source-bound-unit",
            EvidenceCorrelationGroup.SYNTHETIC_TRUTH, false);
        int width = 49;
        double[] values = new double[width * width];
        boolean[] valid = new boolean[values.length];
        Arrays.fill(valid, true);
        for (int y = 0; y < width; y++) {
            double lateral = -6 + .25 * y;
            Arrays.fill(values, y * width, (y + 1) * width, .01 + .8 * StrictMath.exp(-2 * lateral * lateral));
        }
        var field = new ScalarEvidenceField(width, width, values, valid, lineage);
        return new EvidenceSnapshot("source-bound-unit", frame, transform, EvidenceResolution.nativeSource(1, .25),
            decision, capture, Map.of("scalar", field), "source-bound-unit");
    }
}
