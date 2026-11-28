package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.CoarsenedObservationPublicFixture;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.ProbabilisticExecutionPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.ProbabilisticProfileFactory;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.ProbabilisticTraceEngine;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters;

class RefinementSourceCohortBTest {
    @Test void realParentRefineUsesOneFixedPortSparseSourceAndOneConditionalSolve() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var scene = CoarsenedObservationPublicFixture.render(owner);
            var parent = parent(scene, 25, 1);
            var evidence = scene.evidence();
            var entries = new AtomicInteger();
            ModernDiagnosticCounters.begin();
            try {
                var run = new RefinementEngineAdapter(TrackerMode.PROBABILISTIC, "scalar", entries::incrementAndGet)
                    .run(parent, evidence, TraceBudgets.defaults(), CancellationProbe.NONE, owner).value();
                var nativeRun = run.nativeRun().orElseThrow(() -> new AssertionError(
                    "Refine outcome " + run.outcome() + " (" + run.unavailable() + ")"));
                var inference = nativeRun.result();
                assertTrue(inference.workAccounting().orElseThrow()
                    .hasPolicy(ProbabilisticExecutionPolicy.SPARSE_COHORT_VERSION), inference.explanation());
                assertEquals(TraceHypothesisSet.Status.AMBIGUOUS, inference.status());
                assertFalse(inference.hypotheses().isEmpty());
                assertTrue(inference.hypotheses().stream().allMatch(route -> route.posteriorProbability().isEmpty()
                    && route.diagnostics().containsKey("conditionalPathMass")));
                for (var hypothesis : inference.hypotheses()) {
                    assertEquals(parent.points().get(0), hypothesis.points().get(0));
                    assertEquals(parent.points().get(parent.points().size() - 1),
                        hypothesis.points().get(hypothesis.points().size() - 1));
                }
                var finalized = run.finalized().orElseThrow();
                assertTrue(finalized.routes().stream().anyMatch(route ->
                    route.quality().disposition() == FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED));
                assertTrue(finalized.routes().stream().noneMatch(route ->
                    route.quality().disposition() == FinalGeometryEvaluator.Disposition.APPLICABLE));
                var counters = ModernDiagnosticCounters.snapshot();
                assertEquals(1, entries.get());
                assertEquals(686_490, nativeRun.usage().pairVisits());
                assertEquals(1_317_275, nativeRun.usage().transitions());
                assertEquals(32, nativeRun.usage().rawAlternatives());
                assertEquals(677_778L, counters.get("b.sourceCohort.originalPairSlotsReserved").longValue());
                assertEquals(8_712L, counters.get("b.sourceCohort.hardPairsEntered").longValue());
                assertEquals(8_712L, counters.get("b.sourceCohort.hardPairsAdmitted").longValue());
                assertEquals(1L, counters.get("b.sourceCohort.factoryEntries").longValue());
                assertEquals(1L, counters.get("b.sourceCohort.nativeEntries").longValue());
                assertEquals(2_021_113L, counters.get("b.sourceCohort.preparation").longValue());
            } finally {
                ModernDiagnosticCounters.end();
            }
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void unprovedFixedPortChartUsesHistoricalRefineWithOneSourceCapture() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var scene = foldingPortChart();
            var parent = parent(scene, 18, .25);
            var evidence = scene.evidence();
            RefinementEngineAdapter.Run run;
            ModernDiagnosticCounters.begin();
            try {
                run = new RefinementEngineAdapter(TrackerMode.PROBABILISTIC, "scalar")
                    .run(parent, evidence, TraceBudgets.defaults(), CancellationProbe.NONE, owner).value();
                var counters = ModernDiagnosticCounters.snapshot();
                assertEquals(1L, counters.get("b.sourceCohort.factoryEntries").longValue());
                assertFalse(counters.containsKey("b.sourceCohort.nativeEntries"));
                assertEquals(1, run.nativeCalls());
            } finally {
                ModernDiagnosticCounters.end();
            }
            var actual = run.nativeRun().orElseThrow();
            assertTrue(actual.result().workAccounting().orElseThrow()
                .hasPolicy(ProbabilisticExecutionPolicy.CURRENT_VERSION));
            var historical = new ProbabilisticTraceEngine("scalar").traceRefinedWithUsage(
                run.reference(), run.request(), evidence, parent.root().network(), CancellationProbe.NONE, owner);
            try (var historicalOwner = historical.owner()) {
                assertEquals(historical.value().result(), actual.result());
                assertEquals(historical.value().usage(), actual.usage());
            }
        }
        assertEquals(0L, ledger.currentBytes());
    }

    /** Both observed ridges lie beyond the tight turn's focal radius. The fixed offset zero does not. */
    private static CoarsenedObservationPublicFixture.Scene foldingPortChart() {
        String sourceId = "folding-port-chart";
        double pitch = .25;
        int side = 257;
        double[] values = new double[side * side];
        boolean[] valid = new boolean[values.length];
        Arrays.fill(valid, true);
        for (int y = 0; y < side; y++) {
            double north = -32 + pitch * y;
            for (int x = 0; x < side; x++) {
                double east = -32 + pitch * x;
                double first = StrictMath.exp(-2 * StrictMath.pow(north - 9, 2));
                // Turn on a second separate ridge as the cross-sections move west.
                double extent = Math.max(0, Math.min(1, -(east + 2)));
                double second = extent * StrictMath.exp(-2 * StrictMath.pow(north - 13, 2));
                values[y * side + x] = Math.min(1, .01 + .9 * first + .9 * second);
            }
        }
        var field = new ScalarEvidenceField(side, side, values, valid,
            new EvidenceFieldLineage(EvidenceFieldLineage.AcquisitionKind.SYNTHETIC,
                EvidenceFieldLineage.DerivationKind.DIRECT_INTENSITY, sourceId,
                EvidenceCorrelationGroup.SYNTHETIC_TRUTH, false));
        var frame = LocalMetricFrame.certifiedEquirectangular(new GeographicPoint(0, 0),
            new GeographicPoint(-1, -1), new GeographicPoint(1, 1));
        var transform = new RasterMetricTransform(sourceId, RasterMetricTransform.OriginKind.VISIBLE_FIRST_PIXEL_CENTER,
            new MetricPoint(-32, -32), pitch, 0, 0, pitch, 1);
        var evidence = new EvidenceSnapshot(sourceId, frame, transform, EvidenceResolution.nativeSource(1, pitch),
            MetricRegion.rectangle(-31, -31, 31, 31), MetricRegion.rectangle(-32, -32, 32, 32),
            Map.of("scalar", field), sourceId);
        var curve = new ArrayList<MetricPoint>();
        for (int i = 0; i <= 40; i++) {
            double angle = .8 * i / 40;
            curve.add(new MetricPoint(4 * StrictMath.sin(angle), 4 * (1 - StrictMath.cos(angle))));
        }
        return new CoarsenedObservationPublicFixture.Scene(evidence, List.copyOf(curve));
    }

    private static ParentTraceReference parent(CoarsenedObservationPublicFixture.Scene scene, double radius, double step) {
        var evidence = scene.evidence();
        var frame = evidence.coordinateFrame();
        var way = PrimitiveKey.existing(PrimitiveKey.Type.WAY, 1);
        var keys = new ArrayList<PrimitiveKey>();
        var original = new ArrayList<MetricPoint>();
        Map<PrimitiveKey, DetachedPrimitive> data = new LinkedHashMap<>();
        for (var point : scene.source()) {
            var key = PrimitiveKey.existing(PrimitiveKey.Type.NODE, keys.size() + 1);
            var geographic = frame.toGeographic(point);
            data.put(key, new DetachedNode(key, geographic, Map.of(), false, false));
            keys.add(key);
            original.add(frame.toMetric(geographic));
        }
        data.put(way, new DetachedWay(way, keys, Map.of("highway", "path"), false, false));
        int last = keys.size() - 1;
        var range = new OccurrenceRange(0, last);
        var fixed = Set.of(keys.get(0), keys.get(last));
        var removable = new HashSet<>(keys);
        removable.removeAll(fixed);
        var editable = new HashSet<>(removable);
        editable.add(way);
        var region = evidence.decisionRegion();
        var closure = new ClosureDescriptor(ClosureDescriptor.Scope.EDIT_COMPONENT, "cohort-fixed-ports",
            data.keySet(), editable, Set.of(), fixed, removable, Map.of(way, List.of(range)),
            List.of(), region, region, true, true, true, true);
        var network = new NetworkSnapshot("fixed-port-network", SnapshotRole.CAPTURED_BEFORE, "cohort-data", 1,
            closure, data, V022SnapshotFixtures.closedWorldReferrerWatches(data));
        var request = new TraceRequest(way, range, TrackerMode.LEGACY_V02, AlignmentMode.PRECISE_SHAPE,
            RecoveryPermissions.disabled(radius), TraceBudgets.defaults(), evidence.snapshotId(), evidence.canonicalHash(),
            network.snapshotId(), network.canonicalHash(), "settings", "parameters", "refine-b", step,
            new ProbabilisticProfileFactory().profileChainage(original, step), evidence.resolution());
        var root = new RefinementRootAuthority(network, request, evidence,
            RefinementSessionTest.config(AlignmentMode.PRECISE_SHAPE), "EPSG:3857", evidence.sourceIdentity());
        List<ParentArc> arcs = new ArrayList<>();
        for (int i = 0; i <= last; i++) arcs.add(new ParentArc(i, Math.min(i, last - 1), i == last ? 1 : 0));
        return new ParentTraceReference(root, new StageId(UUID.randomUUID()), new CandidateId("fixed-parent"),
            "fixed-parent", "blue", "parent", original, arcs);
    }
}
