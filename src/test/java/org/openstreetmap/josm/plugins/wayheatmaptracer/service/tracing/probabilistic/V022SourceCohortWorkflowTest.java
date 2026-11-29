package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.ReplayLevel;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15ArchiveReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15BundleWriter;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15ProductionBundleFactory;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15ReplayRunner;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.FrozenReplayInput;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CorridorEngineAdapter;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernTracePipeline;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

class V022SourceCohortWorkflowTest {
    @Test void normalDirectBUsesOneCurrentAcquisitionAndOneConditionalSolve(@TempDir Path directory) throws Exception {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var cancel = CancellationProbe.NONE;
            var fixture = balancedSource(owner);
            var evidence = fixture.evidence();
            var network = fixture.network();
            var request = fixture.request();
            var options = new ModernTracePipeline.Options("scalar", GeometryCleanupConfig.disabled(), "native", 0);
            TraceHypothesisSet inference;
            ModernDiagnosticCounters.begin();
            try {
                var pipeline = new ModernTracePipeline(new CorridorEngineAdapter("scalar"));
                var result = pipeline.run(request, evidence, network, options, cancel);
                inference = result.inference();
                assertTrue(inference.workAccounting().orElseThrow()
                    .hasPolicy(ProbabilisticExecutionPolicy.BALANCED_COHORT_VERSION), inference.explanation());
                assertEquals(TraceHypothesisSet.Status.AMBIGUOUS, inference.status());
                assertFalse(inference.hypotheses().isEmpty());
                assertTrue(inference.hypotheses().stream().allMatch(route -> route.posteriorProbability().isEmpty()
                    && route.diagnostics().containsKey("conditionalPathMass")
                    && route.diagnostics().size() == ProbabilisticTraceEngine.diagnosticEntryCount(true)));
                assertTrue(result.routes().stream().anyMatch(route ->
                    route.quality().disposition() == FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED));
                assertTrue(result.routes().stream().noneMatch(route ->
                    route.quality().disposition() == FinalGeometryEvaluator.Disposition.APPLICABLE));
                var counters = ModernDiagnosticCounters.snapshot();
                assertEquals(1, counters.get("b.sourceCohort.factoryEntries").longValue());
                assertEquals(1, counters.get("b.sourceCohort.nativeEntries").longValue());
                assertEquals(3_480_361, inference.evaluatedTransitions());
                assertEquals(685_900L, counters.get("b.sourceCohort.originalPairSlotsReserved").longValue());
                assertEquals(21_964L, counters.get("b.sourceCohort.hardPairsEntered").longValue());
                assertEquals(21_964L, counters.get("b.sourceCohort.hardPairsAdmitted").longValue());
                assertEquals(3_072_988L, counters.get("b.sourceCohort.preparation").longValue());
            } finally {
                ModernDiagnosticCounters.end();
            }
            var frozen = new FrozenReplayInput(request, evidence, network, options);
            var bundle = Format15ProductionBundleFactory.withCurrentNumericalPolicy(
                Format15ProductionBundleFactory.create("balanced-public", frozen), frozen,
                TrackerMode.PROBABILISTIC, List.of(inference));
            String receipt = new String(bundle.artifact("numerical-policy.json").bytes(), StandardCharsets.UTF_8);
            assertTrue(receipt.contains(ProbabilisticExecutionPolicy.BALANCED_COHORT_VERSION));
            Path file = directory.resolve("balanced-public.zip");
            Format15BundleWriter.write(bundle, file);
            var replayed = Format15ReplayRunner.replay(Format15ArchiveReader.read(file),
                ReplayLevel.SCALAR_INFERENCE, frozen.canonicalHash(), request.parameterHash());
            assertEquals(inference, replayed.inference());
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void nativeFailureReceiptRefusalPreservesChargedHardPairPrefix() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var fixture = balancedSource(owner);
            long earlierBytes = ledger.currentBytes();
            try (var pressureOwner = owner.child("test-native-receipt-pressure")) {
                // The sealed kernel forwards cancelled() after the admitted native entry.
                // Leave insufficient room for both execution accounting and its failure receipt.
                var pressure = new CancellationProbe() {
                    private AttemptMemoryLedger.Reservation hold;

                    @Override public void checkpoint() { }

                    @Override public boolean cancelled() {
                        if (hold == null) {
                            hold = pressureOwner.reserve(ledger.limitBytes() - ledger.currentBytes() - 64);
                        }
                        return false;
                    }
                };
                ModernDiagnosticCounters.begin();
                try {
                    var result = ProbabilisticTraceEngine.current("scalar").traceWithUsage(
                        fixture.request(), fixture.evidence(), fixture.network(), pressure, owner);
                    try (var resultOwner = result.owner()) {
                        var run = result.value();
                        var counters = ModernDiagnosticCounters.snapshot();
                        assertEquals(1L, counters.get("b.sourceCohort.nativeEntries").longValue());
                        assertEquals(21_964L, counters.get("b.sourceCohort.hardPairsEntered").longValue());
                        assertEquals(TraceHypothesisSet.Status.RESOURCE_LIMIT, run.result().status());
                        assertTrue(run.result().explanation().contains("execution accounting")
                            && run.result().explanation().contains("prevented a native RESOURCE_LIMIT result"));
                        assertEquals(21_964L, run.usage().pairVisits());
                        assertEquals(0L, run.usage().transitions());
                    }
                } finally {
                    ModernDiagnosticCounters.end();
                }
            }
            assertEquals(earlierBytes, ledger.currentBytes());
        }
        assertEquals(0L, ledger.currentBytes());
    }

    @Test void preSolverRefusalSurvivesTheEngineBoundaryWithoutInventingAWorkReceipt() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var fixture = balancedSource(owner);
            var interval = new ProbabilisticProfileFactory.RasterIntervalEvidence(null, null, null, null);
            interval.accept(7_999_999L);
            CancellationProbe stopAtPreparation = () -> {
                interval.accept(2);
                return false;
            };
            var result = ProbabilisticTraceEngine.current("scalar").traceWithUsage(
                fixture.request(), fixture.evidence(), fixture.network(), stopAtPreparation, owner);
            try (var output = result.owner()) {
                var run = result.value();
                assertEquals(TraceHypothesisSet.Status.RESOURCE_LIMIT, run.result().status());
                assertEquals(0L, run.usage().transitions());
                assertTrue(run.result().workAccounting().isEmpty());
                var refusal = run.result().preparationRefusal().orElseThrow();
                assertEquals(ProbabilisticPreparationRefusal.Phase.PROFILE_SAMPLING, refusal.phase());
                assertEquals(ProbabilisticPreparationRefusal.Resource.BRIDGE_FEATURES, refusal.debit().resource());
                assertEquals(7_999_999L, refusal.debit().acceptedUnits());
                assertEquals(2L, refusal.debit().requestedUnits());
            }
            CancellationProbe unknownLimit = () -> { throw new LongitudinalModeReliability.ResourceLimitException(); };
            var generic = ProbabilisticTraceEngine.current("scalar").traceWithUsage(
                fixture.request(), fixture.evidence(), fixture.network(), unknownLimit, owner);
            try (var output = generic.owner()) {
                assertEquals(TraceHypothesisSet.Status.RESOURCE_LIMIT, generic.value().result().status());
                assertTrue(generic.value().result().preparationRefusal().isEmpty());
            }
        }
        assertEquals(0L, ledger.currentBytes());
    }

    private record BalancedSource(TraceRequest request, EvidenceSnapshot evidence, NetworkSnapshot network) { }

    private static BalancedSource balancedSource(AttemptMemoryLedger.Owner owner) {
        var geometry = EnsembleSourceRecipes.geometry("Resolved3");
        var evidence = EnsembleSourceRecipes.render(geometry, CancellationProbe.NONE, owner).evidence();
        var way = PrimitiveKey.existing(PrimitiveKey.Type.WAY, 1);
        var keys = new ArrayList<PrimitiveKey>();
        Map<PrimitiveKey, DetachedPrimitive> primitives = new LinkedHashMap<>();
        var original = new ArrayList<MetricPoint>();
        for (MetricPoint point : geometry.source()) {
            var key = PrimitiveKey.existing(PrimitiveKey.Type.NODE, keys.size() + 1);
            var geographic = evidence.coordinateFrame().toGeographic(point);
            primitives.put(key, new DetachedNode(key, geographic, Map.of(), false, false));
            keys.add(key);
            original.add(evidence.coordinateFrame().toMetric(geographic));
        }
        primitives.put(way, new DetachedWay(way, keys, Map.of("highway", "path"), false, false));
        var range = new OccurrenceRange(0, keys.size() - 1);
        var region = evidence.decisionRegion();
        var closure = new ClosureDescriptor(ClosureDescriptor.Scope.SELECTION_SAFETY, "cohort-direct",
            primitives.keySet(), primitives.keySet(), Set.copyOf(keys), Set.of(), Set.of(),
            Map.of(way, List.of(range)),
            List.of(), region, region, false, true, true, true);
        var network = new NetworkSnapshot("cohort-network", SnapshotRole.CAPTURED_BEFORE, "cohort-data", 1,
            closure, primitives, V022SnapshotFixtures.closedWorldReferrerWatches(primitives));
        var request = new TraceRequest(way, range, TrackerMode.PROBABILISTIC, AlignmentMode.PRECISE_SHAPE,
            new RecoveryPermissions(false, 25, 25, JunctionPolicy.LEGACY_BOUNDED_MOVE, false),
            TraceBudgets.defaults(), evidence.snapshotId(), evidence.canonicalHash(), network.snapshotId(),
            network.canonicalHash(), "a".repeat(64), "b".repeat(64), "direct-b", 1,
            new ProbabilisticProfileFactory().profileChainage(original, 1), evidence.resolution());
        return new BalancedSource(request, evidence, network);
    }

}
