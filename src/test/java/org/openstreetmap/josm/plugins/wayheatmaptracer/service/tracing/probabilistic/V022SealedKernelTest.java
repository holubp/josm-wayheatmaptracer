package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

class V022SealedKernelTest {
    private record Edge(int row, int from, int to, boolean authorized) implements PackedFinalAdmission.Edge { }

    @Test void oneSealedViewBindsEveryOriginalCellAndUsesEachIntegratedFactor() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
            var evidence = evidence();
            var parameters = EvidenceModelParameters.defaults();
            var anchors = List.of(new MetricPoint(0, 0), new MetricPoint(1, 0),
                new MetricPoint(2, 0), new MetricPoint(3, 0));
            var profiles = new ArrayList<ProbabilisticProfile>();
            var samples = List.of(new ProbabilisticProfile.Sample(-2, .1, true),
                new ProbabilisticProfile.Sample(-1, .1, true), new ProbabilisticProfile.Sample(0, 1, true),
                new ProbabilisticProfile.Sample(1, .1, true), new ProbabilisticProfile.Sample(2, .1, true));
            for (int row = 0; row < anchors.size(); row++) {
                var mode = new ProbabilisticProfile.Mode("m", "fixture", -.25, .25,
                    .5, 1, 1, List.of(0.0), List.of(0.0), false);
                profiles.add(new ProbabilisticProfile(row, row, anchors.get(row), new MetricPoint(0, 1),
                    -2, 2, 1, true, .1, samples, List.of(mode), List.of(),
                    OptionalDouble.empty(), List.of(), 0));
            }
            var collector = new SourceContinuitySnapshot.Collector(CancellationProbe.NONE, owner);
            var source = collector.freeze(evidence, evidence.fields().get("scalar"), anchors, profiles, 2, owner);
            var domains = new ArrayList<ProbabilisticStateBuilder.OriginalDomain>();
            var evaluated = new ArrayList<InferenceProfile>();
            int[] widths = new int[profiles.size()];
            int[] path = new int[profiles.size()];
            for (int row = 0; row < profiles.size(); row++) {
                var domain = new ProbabilisticStateBuilder().buildOriginalDomain(source, row, 96,
                    CancellationProbe.NONE, owner);
                domains.add(domain);
                var lattice = domain.lattice();
                var actual = new ProbabilisticObservationModel().evaluate(profiles.get(row), lattice,
                    parameters, true, owner);
                evaluated.add(actual);
                widths[row] = actual.cells().size();
                int index = 0;
                while (actual.cells().get(index).offsetMeters() != 0.0) index++;
                path[row] = index;
            }
            var lattices = domains.stream().map(ProbabilisticStateBuilder.OriginalDomain::lattice).toList();
            var bound = source.bind(domains, lattices, evaluated, CancellationProbe.NONE, owner);
            var edges = List.of(new Edge(0, path[0], path[1], true), new Edge(1, path[1], path[2], true),
                new Edge(2, path[2], path[3], true));
            var relation = PackedFinalAdmission.build(widths, edges, budget, new PackedFinalAdmission.Progress());
            String model = "sealed-unit-model";
            var binding = relation.bind(bound, evaluated, parameters, model);
            var costs = new BExperimentalCostView(model, bound, evaluated, parameters, budget, binding) {
                @Override protected double integratedUnary(int row, int index) {
                    return index == path[row] ? .5 : Double.POSITIVE_INFINITY;
                }
                @Override protected double integratedPair(int row, int from, int to, double heading) {
                    assertTrue(edges.contains(new Edge(row, from, to, true)));
                    assertEquals(0, heading);
                    return .25;
                }
                @Override protected double integratedTurn(int row, double first, double second) { return .125; }
            };
            var solver = new ProbabilisticInference();
            var permuted = new ArrayList<>(evaluated);
            Collections.swap(permuted, 0, 1);
            assertThrows(IllegalArgumentException.class, () -> solver.solveSealedCosts(permuted, parameters,
                TraceBudgets.defaults(), evidence.decisionRegion(), CancellationProbe.NONE, owner,
                costs, ProbabilisticInference.WorkProgress.NONE));
            var actual = solver.solveSealedCosts(evaluated, parameters, TraceBudgets.defaults(), evidence.decisionRegion(),
                CancellationProbe.NONE, owner, costs, ProbabilisticInference.WorkProgress.NONE);
            assertEquals(1, actual.rawPaths().size());
            assertArrayEquals(path, actual.mapPath().orElseThrow().stateIndices());
            assertEquals(3.0, actual.mapPath().orElseThrow().energy());
            assertEquals(ProbabilisticExecutionPolicy.Mode.CACHED_EXACT_V4.version(),
                actual.workAccounting().orElseThrow().executionPolicy());
            assertThrows(IllegalStateException.class, () -> solver.solveSealedCosts(evaluated, parameters,
                TraceBudgets.defaults(), evidence.decisionRegion(), CancellationProbe.NONE, owner,
                costs, ProbabilisticInference.WorkProgress.NONE));
        }
        assertEquals(0, ledger.currentBytes());
    }

    private static EvidenceSnapshot evidence() {
        var region = MetricRegion.rectangle(-3, -3, 7, 7);
        var origin = new GeographicPoint(0, 0);
        var frame = LocalMetricFrame.certifiedEquirectangular(origin, new GeographicPoint(-1, -1),
            new GeographicPoint(1, 1));
        var transform = new RasterMetricTransform("sealed-unit", RasterMetricTransform.OriginKind.VISIBLE_FIRST_PIXEL_CENTER,
            new MetricPoint(-3, -3), 1, 0, 0, 1, 1);
        var lineage = new EvidenceFieldLineage(EvidenceFieldLineage.AcquisitionKind.SYNTHETIC,
            EvidenceFieldLineage.DerivationKind.DIRECT_INTENSITY, "sealed-unit",
            EvidenceCorrelationGroup.SYNTHETIC_TRUTH, false);
        boolean[] valid = new boolean[121];
        Arrays.fill(valid, true);
        var field = new ScalarEvidenceField(11, 11, new double[121], valid, lineage);
        return new EvidenceSnapshot("sealed-unit", frame, transform, EvidenceResolution.nativeSource(1, 1),
            region, region, Map.of("scalar", field), "sealed-unit");
    }
}
