package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.StrictScalarSampler;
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

    @Test void unsupportedCohortReusesItsAcquiredProfilesForExactHistoricalB() {
        var evidence = evidence();
        var source = List.of(new MetricPoint(0, 0), new MetricPoint(6, 0));
        var nodeA = PrimitiveKey.existing(PrimitiveKey.Type.NODE, 1);
        var nodeB = PrimitiveKey.existing(PrimitiveKey.Type.NODE, 2);
        var way = PrimitiveKey.existing(PrimitiveKey.Type.WAY, 1);
        var nodes = List.of(nodeA, nodeB);
        Map<PrimitiveKey, DetachedPrimitive> primitives = Map.of(
            nodeA, new DetachedNode(nodeA, evidence.coordinateFrame().toGeographic(source.get(0)), Map.of(), false, false),
            nodeB, new DetachedNode(nodeB, evidence.coordinateFrame().toGeographic(source.get(1)), Map.of(), false, false),
            way, new DetachedWay(way, nodes, Map.of("highway", "path"), false, false));
        var range = new OccurrenceRange(0, 1);
        var region = evidence.decisionRegion();
        var closure = new ClosureDescriptor(ClosureDescriptor.Scope.SELECTION_SAFETY, "single-corridor",
            primitives.keySet(), primitives.keySet(), Set.copyOf(nodes), Set.of(), Set.of(),
            Map.of(way, List.of(range)), List.of(), region, region, false, true, true, true);
        var network = new NetworkSnapshot("single-corridor", SnapshotRole.CAPTURED_BEFORE, "public", 1,
            closure, primitives, V022SnapshotFixtures.closedWorldReferrerWatches(primitives));
        var factory = new ProbabilisticProfileFactory();
        var request = new TraceRequest(way, range, TrackerMode.PROBABILISTIC, AlignmentMode.PRECISE_SHAPE,
            new RecoveryPermissions(false, 4, 4, JunctionPolicy.LEGACY_BOUNDED_MOVE, false), TraceBudgets.defaults(),
            evidence.snapshotId(), evidence.canonicalHash(), network.snapshotId(), network.canonicalHash(),
            "settings", "parameters", "direct-b", 1, factory.profileChainage(source, 1), evidence.resolution());
        var baseline = new ProbabilisticTraceEngine("scalar")
            .traceWithUsage(request, evidence, network, CancellationProbe.NONE);
        ModernDiagnosticCounters.begin();
        try {
            var actual = ProbabilisticTraceEngine.current("scalar")
                .traceWithUsage(request, evidence, network, CancellationProbe.NONE);
            assertEquals(baseline.result(), actual.result());
            assertEquals(baseline.usage(), actual.usage());
            assertTrue(actual.result().workAccounting().orElseThrow()
                .hasPolicy(ProbabilisticExecutionPolicy.CURRENT_VERSION));
            var work = ModernDiagnosticCounters.snapshot();
            assertEquals(1L, work.get("b.sourceCohort.factoryEntries").longValue());
            assertFalse(work.containsKey("b.sourceCohort.nativeEntries"));
        } finally {
            ModernDiagnosticCounters.end();
        }
    }

    @Test void unsupportedGridAndBudgetsNeverEnterCohortPreparation() {
        assertTrue(SourceBalancedB.supports(TraceBudgets.defaults()));
        assertTrue(SourceBalancedB.supports(new TraceBudgets(48, 100, 100, 3, 2)));
        assertFalse(SourceBalancedB.supports(new TraceBudgets(97, 8_000_000, 128_000_000, 32, 8)));
        assertFalse(SourceBalancedB.supports(new TraceBudgets(96, 8_000_001, 128_000_000, 32, 8)));
        assertFalse(SourceBalancedB.supports(new TraceBudgets(96, 8_000_000, 128_000_001, 32, 8)));
        assertFalse(SourceBalancedB.supports(new TraceBudgets(96, 8_000_000, 128_000_000, 33, 8)));
        assertFalse(SourceBalancedB.supports(new TraceBudgets(96, 8_000_000, 128_000_000, 32, 9)));
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var evidence = evidence();
            var source = List.of(new MetricPoint(0, 0), new MetricPoint(6, 0));
            var parameters = EvidenceModelParameters.defaults();
            var factory = new ProbabilisticProfileFactory();
            var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
            var produced = factory.createWithMeasuredFootprints(source, factory.profileChainage(source, 1), 4, false,
                evidence, evidence.fields().get("scalar"), parameters, budget,
                ProbabilisticStateBuilder.OriginalStatePolicy.BASELINE);
            long previous = budget.consumed();
            var work = new SourceCoarsenedLocalizationCostView.PreparationWork();
            assertTrue(SourceBalancedB.prepare(produced, SourceBalancedB.Role.BALANCED, parameters,
                TraceBudgets.defaults(), budget, work).isEmpty());
            assertEquals(previous, budget.consumed());
            assertEquals(0, work.entered);
            assertEquals(0, work.hardAdmitted);
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void orderedProposalRefusesUnfundedContainersBeforeBandTraversal() {
        var normal = new MetricPoint(0, 1);
        var first = new SourceCoarsenedObservationHistory.Band(new SourceContinuitySnapshot.SourceBandRef(0, 0),
            0, new MetricPoint(0, 0), normal, -.25, .25, -.5, .5, .25);
        var next = new SourceCoarsenedObservationHistory.Band(new SourceContinuitySnapshot.SourceBandRef(1, 0),
            1, new MetricPoint(1, 0), normal, -.25, .25, -.5, .5, .25);
        var ledger = new AttemptMemoryLedger(767);
        try (var owner = ledger.rootOwner()) {
            var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
            assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () ->
                SourceCoarsenedObservationHistory.orderedProposal(List.of(List.of(first), List.of(next)), budget));
            assertEquals(1L, budget.consumed(), "A refused outer inventory must never visit either band");
            assertEquals(0L, ledger.currentBytes());
        }
    }

    @Test void fixedPortQueryCanLoseTheChartProvedOnlyOverObservedFlanks() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
            var samples = List.of(new ProbabilisticProfile.Sample(3, .9, true),
                new ProbabilisticProfile.Sample(4, .9, true));
            var fixed = new ProbabilisticProfile(0, 0, new MetricPoint(0, 0), new MetricPoint(0, 1),
                -1, 5, .25, true, .1, samples, List.of(), List.of(), OptionalDouble.of(0), List.of(), 0);
            var inward = new ProbabilisticProfile(1, 1, new MetricPoint(1, 0), new MetricPoint(-.6, .8),
                -1, 5, .25, true, .1, samples, List.of(), List.of(), OptionalDouble.empty(), List.of(), 0);
            assertDoesNotThrow(() -> ProbabilisticProfileFactory.SourceEndpointScope
                .requireChart(fixed, inward, 3, 4, budget));
            var failure = assertThrowsExactly(SourceCoarsenedObservationHistory.UnprovedChart.class,
                () -> ProbabilisticProfileFactory.SourceEndpointScope.requireChart(
                    fixed, inward, fixed.exactAnchorOffsetMeters().orElseThrow(), 3, budget));
            assertEquals("Source chart determinant changes sign", failure.getMessage());
        }
        assertEquals(0L, ledger.currentBytes());
    }

    @Test void meteredScalarReadPreservesBilinearEdgesAndHonoursCancellation() {
        var evidence = evidence();
        var field = evidence.fields().get("scalar");
        var transform = evidence.transform();
        var region = evidence.evidenceRegion();
        var work = new java.util.concurrent.atomic.AtomicLong();
        for (var point : List.of(new MetricPoint(0, .125), new MetricPoint(-3, -6),
                new MetricPoint(9, 6), new MetricPoint(9.01, 6))) {
            var old = StrictScalarSampler
                .sample(field, transform, region, point);
            var metered = StrictScalarSampler
                .sample(field, transform, region, point, CancellationProbe.NONE, work::addAndGet);
            assertEquals(old, metered);
        }
        assertTrue(work.get() > 0);
        assertThrows(java.util.concurrent.CancellationException.class, () ->
            StrictScalarSampler
                .sample(field, transform, region, new MetricPoint(0, .125), () -> true, work::addAndGet));
    }

    @Test void queryInventoryReservationIsReleasedOnCancellationAndDeniedBeforeAllocation() {
        var evidence = evidence();
        var field = evidence.fields().get("scalar");
        var parameters = EvidenceModelParameters.defaults().localization();
        var ledger = new AttemptMemoryLedger(512);
        try (var owner = ledger.rootOwner()) {
            var admissions = new java.util.concurrent.atomic.AtomicInteger();
            var budget = new SourceContinuitySnapshot.Budget(() -> admissions.incrementAndGet() == 2, owner);
            var context = new ProbabilisticProfileFactory.RasterIntervalEvidence.DiagnosticIntervalEvidence(
                evidence, field, parameters, owner);
            assertThrows(java.util.concurrent.CancellationException.class, () -> context.admitQueries(List.of(), budget));
            assertEquals(0, ledger.currentBytes(), "No incomplete frozen query index survives cancellation");
            try (var held = owner.reserve(257)) {
                var second = new ProbabilisticProfileFactory.RasterIntervalEvidence.DiagnosticIntervalEvidence(
                    evidence, field, parameters, owner);
                var ordinary = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
                assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                    () -> second.admitQueries(List.of(), ordinary));
                assertEquals(257, ledger.currentBytes());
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
