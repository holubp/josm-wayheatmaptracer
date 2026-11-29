package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ClosureDescriptor;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedNode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedPrimitive;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceCorrelationGroup;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceFieldLineage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceResolution;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.LocalMetricFrame;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricRegion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.NetworkSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ObservationOwnership;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.PrimitiveKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ProfileChainage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RasterMetricTransform;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoveryPermissions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ScalarEvidenceField;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SnapshotRole;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceBudgets;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesis;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesisSet;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceRequest;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.CorridorAwareTracker;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.DetachedProfileSamplingLocation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.DetachedScalarProfileSampler;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.EndpointConstraint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.JunctionContext;

/** Production-boundary regressions for corridor-aware Engine A. */
class V022CorridorEngineAdapterTest {
    private static final String FIELD = "native";

    @Test
    void longFourTrackMoveFitsSeparateProductionWorkCaps() {
        var fixture = longFixture(250, AlignmentMode.MOVE_EXISTING_NODES, 20,
            List.of(34, 44, 56, 66), CorridorTraceInput.ExecutionPolicy.R8_DIRECT_MOVE_SPLIT_WORK_V1);
        var input = fixture.request().corridorInput().orElseThrow();
        var historical = withInput(fixture.request(),
            input.withPolicy(CorridorTraceInput.ExecutionPolicy.HISTORICAL_V1, Set.of()));
        var old = new CorridorEngineAdapter(FIELD).traceWithUsage(historical, fixture.evidence(),
            fixture.network(), CancellationProbe.NONE);
        assertEquals(TraceHypothesisSet.Status.RESOURCE_LIMIT, old.result().status());
        assertEquals(4, old.usage().rawAlternatives());
        var run = trace(fixture);
        assertEquals(TraceHypothesisSet.Status.AMBIGUOUS, run.result().status(), run.result().explanation());
        assertEquals(4, run.result().hypotheses().size());
        assertEquals(4, run.usage().rawAlternatives());
        var receipt = run.corridorReceipt().orElseThrow();
        assertEquals(4, receipt.visitedTracks());
        assertTrue(receipt.trackDiagnosticsTruncated());
        assertTrue(run.usage().pairVisits() > 0 && run.usage().pairVisits() < run.usage().transitions());
        assertTrue(run.usage().pairVisits() <= TraceBudgets.defaults().maximumPairVisits());
        assertTrue(run.usage().transitions() <= TraceBudgets.defaults().maximumTransitions());
    }

    @Test
    void longPreciseSamplesOnlyRetainedRowsUnderTheProductionComponentCap() {
        var fixture = longFixture(700, AlignmentMode.PRECISE_SHAPE, 25, List.of(53),
            CorridorTraceInput.ExecutionPolicy.R8_OWNED_MEASURED_CORE_RETAINED_ROWS_V1);
        var input = fixture.request().corridorInput().orElseThrow();
        var historical = withInput(fixture.request(), input.withPolicy(
            CorridorTraceInput.ExecutionPolicy.R7_OWNED_MEASURED_CORE_COST_V1, Set.of()));
        var oldRefusal = assertThrows(IllegalArgumentException.class, () -> new CorridorEngineAdapter(FIELD)
            .traceWithUsage(historical, fixture.evidence(), fixture.network(), CancellationProbe.NONE));
        assertTrue(oldRefusal.getMessage().contains("temporary profile materialization"));
        var run = trace(fixture);
        assertEquals(TraceHypothesisSet.Status.COMPLETE, run.result().status(), run.result().explanation());
        assertEquals(700, run.result().hypotheses().get(0).points().size());
        var work = run.corridorReceipt().orElseThrow().sampling().orElseThrow();
        assertEquals(700, work.originalAnchorCount());
        assertEquals(700, work.temporaryAnchorCount());
        assertEquals(2100, work.sampledProfileCount());
        assertEquals(work.sampledProfileCount(), work.retainedProfileCount());
    }

    @Test
    void realSamplingOverflowRefusesBeforeAnySamplerWork() {
        var fixture = longFixture(1800, AlignmentMode.PRECISE_SHAPE, 25, List.of(53),
            CorridorTraceInput.ExecutionPolicy.R8_OWNED_MEASURED_CORE_RETAINED_ROWS_V1);
        var run = trace(fixture);
        assertEquals(TraceHypothesisSet.Status.RESOURCE_LIMIT, run.result().status());
        assertTrue(run.result().explanation().contains("stage=SAMPLING"), run.result().explanation());
        assertTrue(run.result().explanation().contains("LIMIT_COMPONENT_BYTES=134217728_bytes"), run.result().explanation());
        assertTrue(run.result().explanation().contains("RESERVED_SAMPLING_BYTES=0_bytes"), run.result().explanation());
        var receipt = run.corridorReceipt().orElseThrow();
        assertTrue(receipt.sampling().isEmpty());
        var refusal = receipt.samplingRefusal().orElseThrow();
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.service.CorridorResourceLimitException.Reason.COMPONENT_BYTES_CAP,
            refusal.reason());
        assertEquals(0, receipt.totals().solverStarts());
        var options = new ModernTracePipeline.Options(FIELD, GeometryCleanupConfig.disabled(), "synthetic", 0);
        var input = new org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.FrozenReplayInput(
            fixture.request(), fixture.evidence(), fixture.network(), options);
        var bundle = org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
            .Format15ProductionBundleFactory.create("sampling-cap-test", input);
        var withReceipt = org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
            .CorridorExecutionArtifacts.attach(bundle, input, run.result(), receipt);
        var csv = new String(withReceipt.artifact("corridor-execution.csv").bytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.contains("COMPONENT_BYTES_CAP"));
        assertTrue(csv.contains("requested_sampling_bytes"));
        assertTrue(csv.contains("1800"));
    }

    @Test
    void moveAdmitsEqualityAndRefusesOneBelowEitherDeclaredBound() {
        var fixture = longFixture(6, AlignmentMode.MOVE_EXISTING_NODES, 8, List.of(53),
            CorridorTraceInput.ExecutionPolicy.R8_DIRECT_MOVE_SPLIT_WORK_V1);
        var adapter = new CorridorEngineAdapter(FIELD);
        var exact = withBudgets(fixture.request(), new TraceBudgets(96, 2_205L, 37_485L, 32, 8));
        var accepted = adapter.traceWithUsage(exact, fixture.evidence(), fixture.network(), CancellationProbe.NONE);
        assertEquals(TraceHypothesisSet.Status.COMPLETE, accepted.result().status(), accepted.result().explanation());
        for (var budget : List.of(new TraceBudgets(96, 2_204L, 37_485L, 32, 8),
                new TraceBudgets(96, 2_205L, 37_484L, 32, 8))) {
            var refused = adapter.traceWithUsage(withBudgets(exact, budget), fixture.evidence(),
                fixture.network(), CancellationProbe.NONE);
            assertEquals(TraceHypothesisSet.Status.RESOURCE_LIMIT, refused.result().status());
            assertTrue(refused.result().explanation().contains("DECLARED_PAIRS=2205_count"), refused.result().explanation());
            assertTrue(refused.result().explanation().contains("DECLARED_TRANSITIONS=37485_count"), refused.result().explanation());
            assertEquals(0, refused.usage().pairVisits());
            assertEquals(0, refused.usage().transitions());
            var receipt = refused.corridorReceipt().orElseThrow();
            assertEquals(1, receipt.discoveredTracks().orElseThrow());
            assertEquals(0, receipt.visitedTracks());
            assertFalse(receipt.trackDiagnosticsTruncated());
        }
    }

    @Test
    void shortMoveRetainsFullHistoricalHypothesesAndTransitionCount() {
        var fixture = longFixture(24, AlignmentMode.MOVE_EXISTING_NODES, 8, List.of(53),
            CorridorTraceInput.ExecutionPolicy.R8_DIRECT_MOVE_SPLIT_WORK_V1);
        var current = trace(fixture);
        var oldRequest = withInput(fixture.request(), fixture.request().corridorInput().orElseThrow()
            .withPolicy(CorridorTraceInput.ExecutionPolicy.HISTORICAL_V1, Set.of()));
        var old = new CorridorEngineAdapter(FIELD).traceWithUsage(oldRequest, fixture.evidence(),
            fixture.network(), CancellationProbe.NONE);
        assertFalse(old.result().hypotheses().isEmpty());
        assertEquals(old.result(), current.result());
        assertEquals(old.usage().transitions(), current.usage().transitions());
        assertEquals(old.usage().transitions(), old.usage().pairVisits());
        assertTrue(current.usage().pairVisits() < current.usage().transitions());
        assertEquals(current.usage().pairVisits(),
            current.corridorReceipt().orElseThrow().totals().adjacentObjectiveEntries());
    }

    @Test
    void interruptedMoveReportsActualPartialWorkAndNoHypotheses() {
        var fixture = longFixture(80, AlignmentMode.MOVE_EXISTING_NODES, 8, List.of(53),
            CorridorTraceInput.ExecutionPolicy.R8_DIRECT_MOVE_SPLIT_WORK_V1);
        var full = trace(fixture);
        var rowChecks = new java.util.concurrent.atomic.AtomicInteger();
        CancellationProbe stopDuringDp = () -> StackWalker.getInstance().walk(frames -> {
            var methods = frames.map(StackWalker.StackFrame::getMethodName).toList();
            return methods.contains("solveExactInternal") && !methods.contains("buildStateTables");
        }) && rowChecks.incrementAndGet() == 8;
        var partial = new CorridorEngineAdapter(FIELD).traceWithUsage(fixture.request(), fixture.evidence(),
            fixture.network(), stopDuringDp);
        assertEquals(TraceHypothesisSet.Status.CANCELLED, partial.result().status());
        assertTrue(partial.result().hypotheses().isEmpty());
        assertTrue(partial.usage().pairVisits() > 0 && partial.usage().pairVisits() < full.usage().pairVisits());
        assertTrue(partial.usage().transitions() > 0 && partial.usage().transitions() < full.usage().transitions());
        var receipt = partial.corridorReceipt().orElseThrow();
        assertEquals(CorridorExecutionReceipt.Phase.TRACKING, receipt.phase());
        assertEquals(1, receipt.visitedTracks());
        assertTrue(receipt.trackDiagnosticsTruncated());
        receipt.requireBinding(fixture.request(), fixture.evidence(), fixture.network(), partial.result());
        assertEquals(receipt.totals().attemptedTransitions(), partial.usage().transitions());
    }

    @Test
    void completeNoSignalMoveRetainsFactualSamplingAndZeroSolverWork() {
        var fixture = longFixture(24, AlignmentMode.MOVE_EXISTING_NODES, 8, List.of(),
            CorridorTraceInput.ExecutionPolicy.R8_DIRECT_MOVE_SPLIT_WORK_V1);
        var run = trace(fixture);
        assertEquals(TraceHypothesisSet.Status.NO_ROUTE, run.result().status());
        assertEquals(TraceWorkUsage.none(), run.usage());
        var receipt = run.corridorReceipt().orElseThrow();
        assertEquals(0, receipt.discoveredTracks().orElseThrow());
        assertEquals(72, receipt.sampling().orElseThrow().sampledProfileCount());
    }

    private static TraceEngineRun trace(Fixture fixture) {
        return new CorridorEngineAdapter(FIELD).traceWithUsage(fixture.request(), fixture.evidence(),
            fixture.network(), CancellationProbe.NONE);
    }

    private static Fixture longFixture(int count, AlignmentMode mode, double radius,
            List<Integer> ridges, CorridorTraceInput.ExecutionPolicy policy) {
        int width = count + 40, height = 101;
        double[] values = new double[width * height];
        Arrays.fill(values, 0.02);
        for (int center : ridges) {
            for (int y = center - 1; y <= center + 1; y++) {
                Arrays.fill(values, y * width, (y + 1) * width, y == center ? 1.0 : 0.6);
            }
        }
        var xs = java.util.stream.IntStream.range(20, 20 + count).mapToDouble(x -> x).boxed().toList();
        var chainage = java.util.stream.IntStream.range(0, count).mapToDouble(x -> x).boxed().toList();
        return fixture(width, height, values, xs, chainage, mode, radius, 1.0, policy);
    }

    @Test
    void explicitNewPolicyRunsRadiusThreeOwnedAllTrackPath() {
        var f = fixture(true); var r = f.request();
        var input = r.corridorInput().orElseThrow().withPolicy(
            CorridorTraceInput.ExecutionPolicy.R3_OWNED_BOUNDED_BRIDGE_V1, Set.of());
        var request = new TraceRequest(r.selectedWayKey(), r.selectedRange(), r.engine(), r.geometryMode(),
            r.permissions(), r.budgets(), r.evidenceSnapshotId(), r.evidenceContentHash(), r.networkSnapshotId(),
            r.networkContentHash(), r.settingsHash(), r.parameterHash(), r.samplerId(), r.configuredSampleStepMeters(),
            r.profileChainage(), r.evidenceResolution(), Optional.of(input));
        var run = new CorridorEngineAdapter(FIELD).traceWithUsage(request, f.evidence(), f.network(), CancellationProbe.NONE);
        assertFalse(run.result().hypotheses().isEmpty());
        for (var hypothesis : run.result().hypotheses())
            assertEquals(Double.valueOf(3.0), hypothesis.diagnostics().get("sourceSecantRadiusProfiles"));
        var receipt=run.corridorReceipt().orElseThrow();
        assertEquals(CorridorExecutionReceipt.Availability.COMPLETE,receipt.samplingAvailability());
        assertTrue(receipt.discoveredTracks().isPresent());
        assertTrue(receipt.totals().solverStarts()>0);
        assertEquals(receipt.totals().unaryEvaluations(),run.result().evaluatedStates());
        assertEquals(receipt.totals().pairVisits(),run.usage().pairVisits());
        assertEquals(receipt.totals().attemptedTransitions(),run.result().evaluatedTransitions());
        receipt.requireBinding(request,f.evidence(),f.network(),run.result());
    }

    @Test
    void ownedPreAdmissionRefusalExplainsTypedResourceCauseBeforeSolverStarts() throws Exception {
        var f = fixture(true);
        var input = f.request().corridorInput().orElseThrow().withPolicy(
            CorridorTraceInput.ExecutionPolicy.R3_OWNED_BOUNDED_BRIDGE_V1, Set.of());
        var request = withBudgets(withInput(f.request(), input), new TraceBudgets(1, 1, 1, 1, 1));
        var run = new CorridorEngineAdapter(FIELD).traceWithUsage(request, f.evidence(), f.network(), CancellationProbe.NONE);
        assertEquals(TraceHypothesisSet.Status.RESOURCE_LIMIT, run.result().status());
        assertTrue(run.result().explanation().contains("family=CORRIDOR_RESOURCE_LIMIT"), run.result().explanation());
        assertTrue(run.result().explanation().contains("stage=TRACKER_ADMISSION reason=DECLARED_WORK_CAP"), run.result().explanation());
        assertTrue(run.result().explanation().contains("LIMIT_STATES=1_count"), run.result().explanation());
        assertTrue(run.result().explanation().contains("DECLARED_TRANSITIONS="), run.result().explanation());
        assertEquals(0, run.corridorReceipt().orElseThrow().totals().solverStarts());
        var append = org.openstreetmap.josm.plugins.wayheatmaptracer.actions.AlignWayAction.class.getDeclaredMethod(
            "appendOriginalRunWork", StringBuilder.class, TraceRequest.class, ModernTracePipeline.Result.class,
            Optional.class, Optional.class);
        append.setAccessible(true);
        var export = new StringBuilder();
        append.invoke(null, export, request, new ModernTracePipeline.Result(run.result(), List.of()),
            Optional.empty(), run.corridorReceipt());
        var json = jakarta.json.Json.createReader(new java.io.StringReader("{" + export + "}")).readObject();
        var refusal = json.getJsonObject("corridorWork").getJsonObject("admissionRefusal");
        assertNotNull(refusal);
        assertEquals("TRACKER_ADMISSION", refusal.getString("stage"));
        assertEquals("DECLARED_WORK_CAP", refusal.getString("reason"));
        assertEquals(1L, refusal.getJsonObject("facts").getJsonNumber("LIMIT_STATES").longValueExact());
    }

    @Test
    void resourceExplanationNeverUsesExceptionTextAndKeepsUnknownUnavailable() {
        var failure = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.CorridorResourceLimitException("Cookie: synthetic-secret");
        var explanation = CorridorEngineAdapter.resourceExplanation(failure);
        assertFalse(explanation.contains("synthetic-secret"));
        assertTrue(explanation.contains("stage=UNAVAILABLE"));
        assertTrue(explanation.contains("reason=UNAVAILABLE"));
        assertFalse(explanation.contains("rawAlternatives"));
    }

    @Test
    void productionAdapterMatchesDirectSamplerAndTrackerOnFrozenIrregularAnchors() {
        Fixture fixture = fixture(true);
        TraceHypothesisSet actual = new CorridorEngineAdapter(FIELD).trace(
            fixture.request(), fixture.evidence(), fixture.network());
        var input = fixture.request().corridorInput().orElseThrow();
        var profiles = new DetachedScalarProfileSampler().sample(fixture.evidence(), FIELD,
            input.profileLocations(), fixture.request().permissions().ordinaryRadiusMeters(),
            input.lateralStepMeters(), CancellationProbe.NONE);
        double sourcePixels = fixture.evidence().resolution().effectivePitchMeters()
            / fixture.evidence().resolution().outputRasterPitchMeters();
        var fixedPorts = new JunctionContext(List.of(
            new EndpointConstraint(0, 1, true, false, 0.0, 0.0, 0),
            new EndpointConstraint(input.profileLocations().size() - 1, 2,
                true, false, 0.0, 0.0, 0)));
        var reference = new CorridorAwareTracker().trackDetailed(profiles, sourcePixels,
            fixedPorts, FIELD, GeometryCleanupConfig.disabled(),
            fixture.evidence().resolution().outputRasterPitchMeters());
        var expected = reference.candidates().stream().filter(candidate -> candidate.evidence().hasSignal()).toList();

        assertFalse(expected.isEmpty());
        assertEquals(expected.stream().map(candidate -> candidate.id()).toList(),
            actual.hypotheses().stream().map(TraceHypothesis::branchSignature).toList());
        assertEquals(expected.get(0).screenPoints().stream().map(point -> fixture.evidence().transform()
            .pixelCenterToMetric(point.x, point.y)).toList(), actual.hypotheses().get(0).points());
        assertEquals(50.0, actual.hypotheses().get(0).points().get(0).yMeters(), 1.0e-9);
        assertEquals(50.0, actual.hypotheses().get(0).points()
            .get(actual.hypotheses().get(0).points().size() - 1).yMeters(), 1.0e-9);
        assertTrue(actual.hypotheses().get(0).points().subList(1,
            actual.hypotheses().get(0).points().size() - 1).stream()
            .allMatch(point -> Math.abs(point.yMeters() - 53.0) < 1.0));
        assertEquals(ObservationOwnership.FIXED_TOPOLOGY_ONLY,
            actual.hypotheses().get(0).support().get(0));
        assertEquals(ObservationOwnership.FIXED_TOPOLOGY_ONLY, actual.hypotheses().get(0).support()
            .get(actual.hypotheses().get(0).support().size() - 1));
        assertTrue(actual.hypotheses().get(0).support().subList(1,
            actual.hypotheses().get(0).support().size() - 1).stream()
            .allMatch(value -> value == ObservationOwnership.DIRECT_TWO_SIDED));
        assertTrue(actual.hypotheses().get(0).posteriorProbability().isEmpty());
        assertTrue(actual.evaluatedStates() > 0);
        assertTrue(actual.evaluatedTransitions() > 0);
    }

    @Test
    void missingInputChangedSnapshotAndChangedFrozenEndpointFailClosed() {
        Fixture fixture = fixture(true);
        TraceRequest missing = withoutInput(fixture.request());
        assertThrows(IllegalArgumentException.class, () -> new CorridorEngineAdapter(FIELD).trace(
            missing, fixture.evidence(), fixture.network()));
        EvidenceSnapshot changed = new EvidenceSnapshot("changed", fixture.evidence().coordinateFrame(),
            fixture.evidence().transform(), fixture.evidence().resolution(), fixture.evidence().decisionRegion(),
            fixture.evidence().evidenceRegion(), fixture.evidence().fields(), fixture.evidence().sourceIdentity());
        assertThrows(IllegalArgumentException.class, () -> new CorridorEngineAdapter(FIELD).trace(
            fixture.request(), changed, fixture.network()));
        var locations = fixture.request().corridorInput().orElseThrow().profileLocations();
        var shifted = new java.util.ArrayList<>(locations);
        shifted.set(shifted.size() - 1, DetachedProfileSamplingLocation.at(
            fixture.evidence().coordinateFrame().toGeographic(new MetricPoint(139.0, 50.0)),
            fixture.evidence().coordinateFrame(), fixture.evidence().transform(), 120.0));
        TraceRequest badEndpoint = withInput(fixture.request(), new CorridorTraceInput(shifted, 1.0));
        assertThrows(IllegalArgumentException.class, () -> new CorridorEngineAdapter(FIELD).trace(
            badEndpoint, fixture.evidence(), fixture.network()));
    }

    @Test
    void noSignalAndCancellationPublishNoRoutes() {
        Fixture noSignal = fixture(false);
        TraceHypothesisSet empty = new CorridorEngineAdapter(FIELD).trace(
            noSignal.request(), noSignal.evidence(), noSignal.network());
        assertEquals(TraceHypothesisSet.Status.NO_ROUTE, empty.status());
        assertTrue(empty.hypotheses().isEmpty());
        TraceHypothesisSet cancelled = new CorridorEngineAdapter(FIELD).trace(
            noSignal.request(), noSignal.evidence(), noSignal.network(), () -> true);
        assertEquals(TraceHypothesisSet.Status.CANCELLED, cancelled.status());
        assertTrue(cancelled.hypotheses().isEmpty());
    }

    @Test
    void solverBudgetThatCannotAdmitTheProductionStateSpaceFailsBeforePublishingRoutes() {
        Fixture fixture = fixture(true);
        TraceRequest constrained = withBudgets(fixture.request(), new TraceBudgets(3, 1, 1, 1, 1));
        TraceEngineRun run = new CorridorEngineAdapter(FIELD).traceWithUsage(
            constrained, fixture.evidence(), fixture.network(), CancellationProbe.NONE);
        TraceHypothesisSet result = run.result();
        assertEquals(TraceHypothesisSet.Status.RESOURCE_LIMIT, result.status());
        assertTrue(result.alternativesTruncated());
        assertTrue(result.hypotheses().isEmpty());
        assertEquals(0, result.evaluatedStates());
        assertEquals(0, result.evaluatedTransitions());
        assertEquals(0, run.usage().pairVisits());
        assertEquals(0, run.usage().transitions());
        assertEquals(1, run.usage().rawAlternatives());
        assertEquals(0, run.usage().distinctAlternatives());
    }

    @Test
    void unavailablePosteriorRemainsDistinctFromMeasuredZeroAndMassChecksIgnoreOnlyUnavailable() {
        List<MetricPoint> points = List.of(new MetricPoint(0, 0), new MetricPoint(1, 0));
        List<ObservationOwnership> support = List.of(
            ObservationOwnership.DIRECT_TWO_SIDED, ObservationOwnership.DIRECT_TWO_SIDED);
        TraceHypothesis unavailable = new TraceHypothesis("u", "u", points, support, 1.0,
            OptionalDouble.empty(), Map.of());
        TraceHypothesis zero = new TraceHypothesis("z", "z", points, support, 2.0, 0.0, Map.of());
        assertTrue(unavailable.posteriorProbability().isEmpty());
        assertEquals(0.0, zero.posteriorProbability().orElseThrow());
        assertEquals(2, new TraceHypothesisSet(TrackerMode.HYBRID, List.of(unavailable, zero),
            TraceHypothesisSet.Status.AMBIGUOUS, false, 2, 1, "mixed availability")
            .hypotheses().size());
        assertEquals(0, new TraceHypothesisSet(TrackerMode.DIRECTIONAL_IMAGE, List.of(unavailable),
            TraceHypothesisSet.Status.COMPLETE, false, 0, 0, "route with unavailable counters")
            .evaluatedStates());
        TraceHypothesis tooMuch = new TraceHypothesis("m", "m", points, support, 3.0, 0.6, Map.of());
        TraceHypothesis alsoTooMuch = new TraceHypothesis("n", "n", points, support, 4.0, 0.6, Map.of());
        assertThrows(IllegalArgumentException.class, () -> new TraceHypothesisSet(TrackerMode.PROBABILISTIC,
            List.of(tooMuch, alsoTooMuch), TraceHypothesisSet.Status.AMBIGUOUS,
            false, 2, 1, "invalid mass"));
    }

    private static Fixture fixture(boolean ridge) {
        int width = 161;
        int height = 101;
        double[] values = new double[width * height];
        Arrays.fill(values, 0.02);
        if (ridge) {
            for (int y = 52; y <= 54; y++) {
                Arrays.fill(values, y * width, (y + 1) * width, y == 53 ? 1.0 : 0.6);
            }
        }
        return fixture(width, height, values,
            List.of(20.0, 35.0, 58.0, 90.0, 115.0, 140.0), List.of(0.0, 15.0, 38.0, 70.0, 95.0, 120.0),
            AlignmentMode.PRECISE_SHAPE, 8.0, 20.0, CorridorTraceInput.ExecutionPolicy.HISTORICAL_V1);
    }

    private static Fixture fixture(int width, int height, double[] values, List<Double> xs,
            List<Double> chainage, AlignmentMode mode, double radius, double step,
            CorridorTraceInput.ExecutionPolicy policy) {
        GeographicPoint origin = new GeographicPoint(50, 14);
        LocalMetricFrame frame = LocalMetricFrame.certifiedEquirectangular(origin,
            new GeographicPoint(49.98, 13.98), new GeographicPoint(50.02, 14.04));
        RasterMetricTransform transform = RasterMetricTransform.metricGrid(
            new MetricPoint(0, 0), 1, 0, 0, 1);
        boolean[] valid = new boolean[values.length];
        Arrays.fill(valid, true);
        ScalarEvidenceField field = new ScalarEvidenceField(width, height, values, valid,
            new EvidenceFieldLineage(EvidenceFieldLineage.AcquisitionKind.SYNTHETIC,
                EvidenceFieldLineage.DerivationKind.DIRECT_INTENSITY, FIELD,
                EvidenceCorrelationGroup.SYNTHETIC_TRUTH, false));
        EvidenceResolution resolution = EvidenceResolution.nativeSource(2.0, 1.0).resampledTo(1.0);
        MetricRegion region = MetricRegion.rectangle(1, 1, width - 2, height - 2);
        EvidenceSnapshot evidence = new EvidenceSnapshot("evidence", frame, transform, resolution,
            region, MetricRegion.rectangle(-0.5, -0.5, width - 0.5, height - 0.5), Map.of(FIELD, field), "source");
        List<DetachedProfileSamplingLocation> locations = new java.util.ArrayList<>();
        for (int index = 0; index < xs.size(); index++) {
            locations.add(DetachedProfileSamplingLocation.at(
                frame.toGeographic(new MetricPoint(xs.get(index), 50.0)), frame, transform,
                chainage.get(index)));
        }
        PrimitiveKey first = PrimitiveKey.existing(PrimitiveKey.Type.NODE, 1);
        PrimitiveKey last = PrimitiveKey.existing(PrimitiveKey.Type.NODE, 2);
        PrimitiveKey way = PrimitiveKey.existing(PrimitiveKey.Type.WAY, 3);
        Map<PrimitiveKey, DetachedPrimitive> primitives = new LinkedHashMap<>();
        primitives.put(first, new DetachedNode(first, locations.get(0).geographicPoint(), Map.of(), false, false));
        primitives.put(last, new DetachedNode(last, locations.get(locations.size() - 1).geographicPoint(),
            Map.of(), false, false));
        primitives.put(way, new DetachedWay(way, List.of(first, last), Map.of("highway", "path"), false, false));
        ClosureDescriptor closure = new ClosureDescriptor(ClosureDescriptor.Scope.SELECTION_SAFETY,
            "corridor-adapter-v1", primitives.keySet(), Set.of(way), Set.of(), Set.of(first, last), Set.of(),
            Map.of(way, List.of(new OccurrenceRange(0, 1))), List.of(), region, region,
            false, true, true, true);
        NetworkSnapshot network = new NetworkSnapshot("network", SnapshotRole.CAPTURED_BEFORE,
            "dataset", 1, closure, primitives,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.V022SnapshotFixtures
                .closedWorldReferrerWatches(primitives));
        var profileChainage = new ProfileChainage(chainage, step);
        var input = new CorridorTraceInput(locations, 1.0);
        if (policy == CorridorTraceInput.ExecutionPolicy.R8_OWNED_MEASURED_CORE_RETAINED_ROWS_V1) {
            var geographic = List.of(locations.get(0).geographicPoint(), locations.get(locations.size() - 1).geographicPoint());
            var metric = geographic.stream().map(frame::toMetric).toList();
            var measuredChainage = new java.util.ArrayList<>(chainage);
            measuredChainage.set(measuredChainage.size() - 1, metric.get(0).distanceTo(metric.get(1)));
            profileChainage = new ProfileChainage(measuredChainage, step);
            input = IntervalTraceRequestFactory.corridorForAnchors(profileChainage, metric, geographic, evidence);
        }
        TraceRequest request = new TraceRequest(way, new OccurrenceRange(0, 1), TrackerMode.CORRIDOR_AWARE,
            mode, RecoveryPermissions.disabled(radius), TraceBudgets.defaults(),
            evidence.snapshotId(), evidence.canonicalHash(), network.snapshotId(), network.canonicalHash(),
            "1".repeat(64), "2".repeat(64), "sampler", step,
            profileChainage, resolution, Optional.of(input.withPolicy(policy, Set.of())));
        return new Fixture(request, evidence, network);
    }

    private static TraceRequest withoutInput(TraceRequest request) {
        return new TraceRequest(request.selectedWayKey(), request.selectedRange(), request.engine(),
            request.geometryMode(), request.permissions(), request.budgets(), request.evidenceSnapshotId(),
            request.evidenceContentHash(), request.networkSnapshotId(), request.networkContentHash(),
            request.settingsHash(), request.parameterHash(), request.samplerId(),
            request.configuredSampleStepMeters(), request.profileChainage(), request.evidenceResolution());
    }

    private static TraceRequest withInput(TraceRequest request, CorridorTraceInput input) {
        return new TraceRequest(request.selectedWayKey(), request.selectedRange(), request.engine(),
            request.geometryMode(), request.permissions(), request.budgets(), request.evidenceSnapshotId(),
            request.evidenceContentHash(), request.networkSnapshotId(), request.networkContentHash(),
            request.settingsHash(), request.parameterHash(), request.samplerId(),
            request.configuredSampleStepMeters(), request.profileChainage(), request.evidenceResolution(),
            Optional.of(input));
    }

    private static TraceRequest withBudgets(TraceRequest request, TraceBudgets budgets) {
        return new TraceRequest(request.selectedWayKey(), request.selectedRange(), request.engine(),
            request.geometryMode(), request.permissions(), budgets, request.evidenceSnapshotId(),
            request.evidenceContentHash(), request.networkSnapshotId(), request.networkContentHash(),
            request.settingsHash(), request.parameterHash(), request.samplerId(),
            request.configuredSampleStepMeters(), request.profileChainage(), request.evidenceResolution(),
            request.corridorInput());
    }

    private record Fixture(TraceRequest request, EvidenceSnapshot evidence, NetworkSnapshot network) { }
}
