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
            var geometry = EnsembleSourceRecipes.geometry("Resolved3");
            var evidence = EnsembleSourceRecipes.render(geometry, cancel, owner).evidence();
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
                    && route.diagnostics().containsKey("conditionalPathMass")));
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
                assertTrue(counters.get("b.sourceCohort.preparation").longValue() <= SourceContinuitySnapshot.Budget.MAX_UNITS);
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

}
