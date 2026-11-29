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
            var fixture = prepare(owner, false);
            var budget = fixture.budget();
            var evidence = fixture.evidence();
            var parameters = fixture.parameters();
            var evaluated = fixture.evaluated();
            var costs = fixture.costs();
            int[] widths = fixture.widths();
            int[] path = fixture.path();
            var solver = new ProbabilisticInference();
            var permuted = new ArrayList<>(evaluated);
            Collections.swap(permuted, 0, 1);
            assertThrows(IllegalArgumentException.class, () -> solver.solveSealedCosts(permuted, parameters,
                TraceBudgets.defaults(), evidence.decisionRegion(), CancellationProbe.NONE, owner,
                costs, ProbabilisticInference.WorkProgress.NONE));
            long beforeForeignWorker = budget.consumed();
            java.util.concurrent.CompletableFuture.runAsync(() ->
                assertThrows(IllegalStateException.class, () -> costs.requireAttemptOwner(owner))).join();
            assertEquals(beforeForeignWorker, budget.consumed());
            long total = 0;
            for (int row = 1; row < widths.length; row++) total += (long) widths[row - 1] * widths[row];
            var remaining = new TraceBudgets(96, total - 1, 128_000_000, 32, 8);
            long beforeRefusal = budget.consumed();
            var refused = solver.solveSealedCosts(evaluated, parameters, remaining, evidence.decisionRegion(),
                CancellationProbe.NONE, owner, costs, (pairs, scores) -> fail("Must refuse before native work"));
            assertEquals(ProbabilisticInferenceResult.Status.RESOURCE_LIMIT, refused.status());
            assertEquals(0, refused.evaluatedPairVisits());
            assertEquals(beforeRefusal, budget.consumed(), "Must refuse before sealed validation or cursor work");
            var equal = new TraceBudgets(96, total, 128_000_000, 32, 8);
            var actual = solver.solveSealedCosts(evaluated, parameters, equal, evidence.decisionRegion(),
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

    @Test void complexSegmentGeometryIsCancellableWithOwnedScratch() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var fixture = prepare(owner, true);
            long before = ledger.currentBytes();
            CancellationProbe cancel = V022SealedKernelTest::insideSegmentAuthority;
            assertThrows(java.util.concurrent.CancellationException.class, () -> solve(fixture, owner, cancel));
            assertTrue(ledger.currentBytes() <= before + AttemptMemoryLedger.objectBytes(16),
                "Cancellation must release segment and cache scratch");
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void complexSegmentAdmissionExhaustionReturnsTypedResourceAndNoNativePrefix() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var fixture = prepare(owner, true);
            var reached = new java.util.concurrent.atomic.AtomicBoolean();
            var budget = fixture.budget();
            var result = solve(fixture, owner, () -> {
                if (insideSegmentAuthority() && reached.compareAndSet(false, true)) {
                    budget.charge(budget.limit() - budget.consumed());
                }
                return false;
            });
            assertTrue(reached.get());
            assertEquals(ProbabilisticInferenceResult.Status.RESOURCE_LIMIT, result.status());
            assertEquals(0, result.evaluatedPairVisits());
            assertEquals(0, result.evaluatedTransitions());
            assertEquals(budget.limit(), budget.consumed());
            assertTrue(result.explanation().contains(Long.toString(budget.consumed())));
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void reportsTheRealCohortDebitWhenSealedValidationRefusesBeforeEntry() throws Exception {
        try (var owner = AttemptMemoryLedger.production().rootOwner()) {
            var fixture = prepare(owner, false);
            var budget = fixture.budget();
            budget.charge(budget.limit() - budget.consumed());
            var observed = new java.util.concurrent.atomic.AtomicReference<ProbabilisticPreparationRefusal>();
            var refusal = new ProbabilisticInference().solveSealedCosts(fixture.evaluated(), fixture.parameters(),
                TraceBudgets.defaults(), fixture.evidence().decisionRegion(), CancellationProbe.NONE, owner,
                fixture.costs(), refusalObserver(observed));
            assertEquals(ProbabilisticInferenceResult.Status.RESOURCE_LIMIT, refusal.status());
            assertEquals(0, refusal.evaluatedPairVisits());
            assertEquals(0, refusal.evaluatedTransitions());
            assertSealedBudgetRefusal(observed.get(), "SEALED_COST_ADMISSION", false);
        }
    }

    @Test void reportsTheRealCohortDebitAfterNativeEntryWithoutInventingScoredWork() throws Exception {
        try (var owner = AttemptMemoryLedger.production().rootOwner()) {
            var fixture = prepare(owner, true);
            var budget = fixture.budget();
            var stopped = new java.util.concurrent.atomic.AtomicBoolean();
            CancellationProbe saturateDuringOwnedKernel = () -> {
                if (insideSegmentAuthority() && stopped.compareAndSet(false, true)) {
                    budget.charge(budget.limit() - budget.consumed());
                }
                return false;
            };
            var observed = new java.util.concurrent.atomic.AtomicReference<ProbabilisticPreparationRefusal>();
            var refusal = new ProbabilisticInference().solveSealedCosts(fixture.evaluated(), fixture.parameters(),
                TraceBudgets.defaults(), fixture.evidence().decisionRegion(), saturateDuringOwnedKernel, owner,
                fixture.costs(), refusalObserver(observed));
            assertTrue(stopped.get());
            assertEquals(ProbabilisticInferenceResult.Status.RESOURCE_LIMIT, refusal.status());
            assertEquals(0, refusal.evaluatedPairVisits());
            assertEquals(0, refusal.evaluatedTransitions());
            assertSealedBudgetRefusal(observed.get(), "NATIVE_INFERENCE", true);
        }
    }

    private static ProbabilisticInference.WorkProgress refusalObserver(
            java.util.concurrent.atomic.AtomicReference<ProbabilisticPreparationRefusal> observed) {
        return (ProbabilisticInference.WorkProgress) java.lang.reflect.Proxy.newProxyInstance(
            ProbabilisticInference.WorkProgress.class.getClassLoader(),
            new Class<?>[]{ProbabilisticInference.WorkProgress.class}, (proxy, method, values) -> {
                if (method.getName().equals("preparationRefused")) {
                    observed.set((ProbabilisticPreparationRefusal) values[0]);
                }
                return null;
            });
    }

    private static void assertSealedBudgetRefusal(ProbabilisticPreparationRefusal refusal, String phase, boolean entered)
            throws Exception {
        assertNotNull(refusal, "The failed cohort debit must survive this production solver boundary");
        assertEquals(phase, refusal.phase().name());
        assertEquals(entered, refusal.getClass().getMethod("nativeSolverEntered").invoke(refusal));
        assertEquals(ProbabilisticPreparationRefusal.Resource.SOURCE_COHORT_UNITS, refusal.debit().resource());
        assertEquals(8_000_000, refusal.debit().acceptedUnits());
        assertEquals(8_000_000, refusal.debit().limitUnits());
        assertTrue(refusal.debit().requestedUnits()>0, "The refusal retains the actual attempted cost, not a guessed delta");
        assertTrue(refusal.rasterWork().isEmpty());
    }

    private record Fixture(SourceContinuitySnapshot.Budget budget, EvidenceSnapshot evidence,
            EvidenceModelParameters parameters, List<InferenceProfile> evaluated,
            BExperimentalCostView costs, int[] widths, int[] path) { }

    private static Fixture prepare(AttemptMemoryLedger.Owner owner, boolean complex) {
        var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
        var evidence = evidence(complex);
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
        var collector = new SourceContinuitySnapshot.Collector(budget,
            ProbabilisticStateBuilder.OriginalStatePolicy.BASELINE);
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
        var bound = source.bind(domains, lattices, evaluated, budget);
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
        return new Fixture(budget, evidence, parameters, evaluated, costs, widths, path);
    }

    private static ProbabilisticInferenceResult solve(Fixture fixture, AttemptMemoryLedger.Owner owner,
            CancellationProbe cancellation) {
        return new ProbabilisticInference().solveSealedCosts(fixture.evaluated(), fixture.parameters(),
            TraceBudgets.defaults(), fixture.evidence().decisionRegion(), cancellation, owner,
            fixture.costs(), ProbabilisticInference.WorkProgress.NONE);
    }

    private static boolean insideSegmentAuthority() {
        return Arrays.stream(Thread.currentThread().getStackTrace()).anyMatch(frame ->
            frame.getClassName().equals(MetricRegion.class.getName())
                && frame.getMethodName().equals("containsSegmentWithBoundedEvents"));
    }

    private static EvidenceSnapshot evidence(boolean complex) {

        var capture = MetricRegion.rectangle(-3, -3, 7, 7);
        var region = complex ? new MetricRegion(List.of(
            MetricRegion.rectangle(-3, -3, 1.5, 7).polygons().get(0),
            MetricRegion.rectangle(1, -3, 4, 7).polygons().get(0),
            MetricRegion.rectangle(5, -3, 7, 7).polygons().get(0))) : capture;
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
            region, capture, Map.of("scalar", field), "sealed-unit");
    }
}
