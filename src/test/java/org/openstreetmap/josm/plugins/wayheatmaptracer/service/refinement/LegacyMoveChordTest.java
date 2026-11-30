package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.FrozenReplayCodec;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.SelectionResolver;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.LiveNetworkSnapshotValidator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernSingleWayEditPlanAdapter;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.ProbabilisticProfileFactory;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.ApplyAlignmentEditPlanCommand;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.LockedApplyValidator;

import static org.junit.jupiter.api.Assertions.*;

class LegacyMoveChordTest {
    private static final double RADIUS = 5;

    @Test void exactReviewedMoveChordRoundTripsAndBindsWithoutPassingOnTheEditOverride() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try (var memory = AttemptMemoryLedger.production().rootOwner()) {
                var fixture = fixture(memory, AlignmentMode.MOVE_EXISTING_NODES);
                var original = fixture.original();
                var choice = fixture.choice("original", original, null);
                var stage = Stage.root(List.of(choice), choice.id());
                var session = new RefinementSession(stage, fixture.root().effectiveConfig(),
                        fixture.root().sourceIdentity(), fixture.root(), RefinementLimits.defaults());
                var binder = new ParentReferenceBinder();
                var parent = binder.bind(fixture.root(), stage.id(), choice);
                var ticket = session.begin(TrackerMode.CORRIDOR_AWARE);
                var proposed = fixture.chord(6);
                var grant = Optional.of(RefinementEditOverride.authorize(ticket, parent));
                var assessed = assess(parent, proposed, ticket, grant);
                assertEquals(FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED, assessed.quality().disposition(),
                        assessed.quality().findings().toString());
                var adapter = new ModernSingleWayEditPlanAdapter();
                var plan = adapter.adaptRefinement(parent, assessed, fixture.root().evidence(), ticket, grant);
                assertEquals(List.of(1, 2), plan.writePrimitiveKeys().stream()
                        .map(fixture.way().nodeKeys()::indexOf).sorted().toList());
                assertTrue(plan.validation().findingCodes().contains(LegacyMoveChordAuthority.REVIEW_FINDING));
                assertTrue(plan.validation().findingCodes().contains(RefinementEditOverride.REVIEW_FINDING));
                var reviewText = LegacyRefinementWorkflow.planQuality(plan, assessed.quality());
                assertTrue(reviewText.contains("leaves the original edit corridor"));
                assertTrue(reviewText.contains("Nodes moved: 2"));
                assertTrue(reviewText.contains("Nodes added: 0"));
                assertTrue(reviewText.contains("Nodes removed: 0"));
                assertTrue(reviewText.contains("REVIEW_REQUIRED"));
                assertTrue(reviewText.contains("MOVE_CHORD_OUTSIDE_EDIT_CORRIDOR"));
                assertStandardCaptureCannotAuthorizeTheChord(fixture, plan);
                var decoded = FrozenReplayCodec.decodeEditPlan(FrozenReplayCodec.encodeEditPlan(plan));
                assertEquals(plan.canonicalHash(), decoded.canonicalHash());
                assertEquals(new LegacyMoveChordAuthority.Facts(List.of(1), List.of(1, 2)), decoded.moveChordFacts());
                assertNull(decoded.moveChordPermit());
                assertThrows(IllegalArgumentException.class, () -> new AlignmentEditPlan(plan.selectedWayKey(),
                        plan.selectedRange(), plan.before(), plan.after(), plan.metricFrame(), plan.permissions(),
                        plan.settingsHash(), plan.evidenceHash(), plan.parameterHash(), plan.routeIdentity(),
                        plan.finalPreviewWays(), plan.validation()));
                assertThrows(IllegalArgumentException.class, () -> new LiveNetworkSnapshotValidator(
                        fixture.receipt(), decoded, decoded.before()::sourceGeneration));
                assertThrows(IllegalArgumentException.class, () -> new LiveNetworkSnapshotValidator(
                        fixture.receipt(), plan, plan.before()::sourceGeneration));
                var dataset = fixture.selection().way().getDataSet();
                assertThrows(IllegalArgumentException.class, () -> new ApplyAlignmentEditPlanCommand(dataset, plan,
                        plan.before().datasetIdentity(), plan.before()::sourceGeneration, "Compatibility bypass"));
                assertThrows(IllegalArgumentException.class, () -> adapter.adaptRefinement(
                        parent, assessed, fixture.root().evidence(), ticket, Optional.empty()));
                var foreignGrant = RefinementEditOverride.authorize(ticket(parent), parent);
                assertThrows(IllegalArgumentException.class, () -> adapter.adaptRefinement(
                        parent, assessed, fixture.root().evidence(), ticket, Optional.of(foreignGrant)));
                assertThrows(IllegalArgumentException.class, () -> new AlignmentEditPlan(plan.selectedWayKey(),
                        plan.selectedRange(), plan.before(), plan.after(), plan.metricFrame(), plan.permissions(),
                        plan.settingsHash(), plan.evidenceHash(), plan.parameterHash(), plan.routeIdentity(),
                        plan.finalPreviewWays(), plan.validation(), null, Map.of(), null,
                        new LegacyMoveChordAuthority.Facts(List.of(1), List.of(1)), null));
                var next = fixture.choice(proposed.id(), proposed, nativeReview(plan, assessed, Optional.of(proposed.pointIds())));
                assertThrows(IllegalArgumentException.class, () -> binder.bind(fixture.root(),
                        new StageId(UUID.randomUUID()), next));
                var published = Stage.child(ticket, List.of(next), next.id());
                assertThrows(IllegalArgumentException.class, () -> binder.bind(fixture.root(), published.id(), next));
                session.reserve(ticket, 1, 2 * 1024 * 1024);
                assertTrue(session.publish(ticket, published));
                var pretendValidator = new LockedApplyValidator() {
                    @Override public String datasetIdentity() { return plan.before().datasetIdentity(); }
                    @Override public boolean returnsNormallyAfterCompletedTransaction() { return true; }
                    @Override public void validateLocked(DataSet data, AlignmentEditPlan proposedPlan, boolean generation) { }
                };
                assertThrows(IllegalArgumentException.class, () -> new ApplyAlignmentEditPlanCommand(
                        dataset, plan, pretendValidator, "Unauthenticated validator"));
                var missingIds = fixture.choice(proposed.id(), proposed, nativeReview(plan, assessed, Optional.empty()));
                assertThrows(IllegalArgumentException.class, () -> binder.bind(fixture.root(), published.id(), missingIds));
                var wrongIds = new ArrayList<>(proposed.pointIds());
                wrongIds.set(1, proposed.pointIds().get(2));
                var wrong = fixture.choice(proposed.id(), proposed, nativeReview(plan, assessed, Optional.of(wrongIds)));
                assertThrows(IllegalArgumentException.class, () -> binder.bind(fixture.root(), published.id(), wrong));
                var rebound = binder.bind(fixture.root(), published.id(), next);
                assertTrue(rebound.points().get(1).distanceTo(proposed.points().get(1)) < 1e-7);
                assertEquals(2, rebound.slice(new OccurrenceRange(1, 2)).points().size());
                assertEquals(FinalGeometryEvaluator.Disposition.HARD_BLOCKED,
                        assess(rebound, proposed, ticket(rebound), Optional.empty()).quality().disposition());
                assertThrows(IllegalArgumentException.class, () -> binder.bind(fixture.root(),
                        new StageId(UUID.randomUUID()), fixture.choice("unproved", proposed, null)));
                assertApplyUndoRedoAndStaleStrip(fixture, plan);
            }
        });
    }

    @Test void toleranceEdgeChordNeedsReviewAndOwnedPublicationWithoutAnEditLimitGrant() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try (var memory = AttemptMemoryLedger.production().rootOwner()) {
                var fixture = fixture(memory, AlignmentMode.MOVE_EXISTING_NODES);
                var choice = fixture.choice("original", fixture.original(), null);
                var stage = Stage.root(List.of(choice), choice.id());
                var session = new RefinementSession(stage, fixture.root().effectiveConfig(),
                        fixture.root().sourceIdentity(), fixture.root(), RefinementLimits.defaults());
                var parent = new ParentReferenceBinder().bind(fixture.root(), stage.id(), choice);
                var ticket = session.begin(TrackerMode.CORRIDOR_AWARE);
                var proposed = fixture.chord(RADIUS + 5e-8);
                var assessed = assess(parent, proposed, ticket, Optional.empty());
                assertEquals(FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED, assessed.quality().disposition());
                assertFalse(assessed.overridableEditRefusal());
                var adapter = new ModernSingleWayEditPlanAdapter();
                var plan = adapter.adaptRefinement(parent, assessed, fixture.root().evidence(), ticket, Optional.empty());
                assertEquals(new LegacyMoveChordAuthority.Facts(List.of(1), List.of()), plan.moveChordFacts());
                assertFalse(plan.validation().findingCodes().contains(RefinementEditOverride.REVIEW_FINDING));
                var nativeChoice = fixture.choice(proposed.id(), proposed,
                        nativeReview(plan, assessed, Optional.of(proposed.pointIds())));
                var published = Stage.child(ticket, List.of(nativeChoice), nativeChoice.id());
                session.reserve(ticket, 1, 2 * 1024 * 1024);
                assertTrue(session.publish(ticket, published));
                assertApplyUndoRedoAndStaleStrip(fixture, plan);
            }
        });
    }

    @Test void actualOutOfCorridorVertexAndPreciseChordStayBlocked() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try (var memory = AttemptMemoryLedger.production().rootOwner()) {
                var move = fixture(memory, AlignmentMode.MOVE_EXISTING_NODES);
                var precise = fixture(memory, AlignmentMode.PRECISE_SHAPE);
                for (var fixture : List.of(move, precise)) {
                    var parent = new ParentReferenceBinder().bind(fixture.root(), new StageId(UUID.randomUUID()),
                            fixture.choice("original", fixture.original(), null));
                    var ticket = ticket(parent);
                    var proposed = fixture == move ? fixture.outsideVertex() : fixture.chord(6);
                    var grant = Optional.of(RefinementEditOverride.authorize(ticket, parent));
                    var assessed = assess(parent, proposed, ticket, grant);
                    assertEquals(FinalGeometryEvaluator.Disposition.HARD_BLOCKED, assessed.quality().disposition());
                    assertTrue(assessed.quality().findings().stream().anyMatch(f ->
                            f.code() == FinalGeometryEvaluator.FindingCode.PROTECTED_ASSIGNMENT_MISMATCH));
                    assertThrows(IllegalArgumentException.class, () -> new ModernSingleWayEditPlanAdapter()
                            .adaptRefinement(parent, assessed, fixture.root().evidence(), ticket, grant));
                }
            }
        });
    }

    private static OperationTicket ticket(ParentTraceReference parent) {
        return new OperationTicket(new SessionId(UUID.randomUUID()), 1, parent.parentStage(), parent.parentChoice(),
                TrackerMode.CORRIDOR_AWARE, parent.root().request().geometryMode());
    }

    private static RefinementPayload.NativeReview nativeReview(AlignmentEditPlan plan,
            ParentBackedComposer.Assessed assessed, Optional<List<FinalRoutePointId>> ids) {
        return new RefinementPayload.NativeReview(plan, assessed.quality(), Optional.empty(), List.of(),
                java.util.OptionalInt.empty(), Map.of(), List.of(), ids);
    }

    private static void assertApplyUndoRedoAndStaleStrip(Fixture fixture, AlignmentEditPlan plan) {
        var dataset = fixture.selection().way().getDataSet();
        var nodes = fixture.selection().segmentNodes();
        var originalCoordinates = nodes.stream().map(Node::getCoor).toList();
        var expectedCoordinates = plan.finalPreviewWays().get(fixture.way().key()).stream()
                .map(LegacyMoveChordTest::latLon).toList();
        var validator = new LiveNetworkSnapshotValidator(fixture.receipt(), plan, plan.before()::sourceGeneration);
        var command = new ApplyAlignmentEditPlanCommand(dataset, plan, validator, "Move test chord");
        assertTrue(command.executeCommand());
        assertEquals(expectedCoordinates, nodes.stream().map(Node::getCoor).toList());
        command.undoCommand();
        assertEquals(originalCoordinates, nodes.stream().map(Node::getCoor).toList());
        assertTrue(command.executeCommand());
        assertEquals(expectedCoordinates, nodes.stream().map(Node::getCoor).toList());
        command.undoCommand();

        var region = plan.before().closure().editRegion();
        var left = fixture.source().get(1);
        var strip = List.of(new MetricPoint(left.xMeters() + 12, left.yMeters() + 6),
                new MetricPoint(left.xMeters() + 17, left.yMeters() + 6));
        assertTrue(strip.stream().noneMatch(region::contains));
        var entering = new Way();
        var enteringNodes = strip.stream().map(plan.metricFrame()::toGeographic).map(LegacyMoveChordTest::latLon)
                .map(Node::new).toList();
        enteringNodes.forEach(dataset::addPrimitive);
        entering.setNodes(enteringNodes);
        dataset.addPrimitive(entering);
        assertThrows(IllegalStateException.class, command::executeCommand);
        var staleApply = new ApplyAlignmentEditPlanCommand(dataset, plan, validator, "Move stale test chord");
        assertThrows(IllegalStateException.class, staleApply::executeCommand);
        assertEquals(originalCoordinates, nodes.stream().map(Node::getCoor).toList());
    }

    private static void assertStandardCaptureCannotAuthorizeTheChord(Fixture fixture, AlignmentEditPlan plan) {
        var dataset = fixture.selection().way().getDataSet();
        var standard = NetworkSnapshotCapture.capture(dataset, fixture.receipt().specification());
        assertEquals(plan.before().closure().collisionEnvelope(), standard.closure().collisionEnvelope());
        var after = new NetworkSnapshot("standard-proposed", SnapshotRole.PROPOSED_AFTER,
                standard.datasetIdentity(), standard.sourceGeneration(), standard.closure(),
                plan.after().primitives(), plan.after().incomingReferrerWatches());
        assertThrows(IllegalArgumentException.class, () -> new AlignmentEditPlan(plan.selectedWayKey(),
                plan.selectedRange(), standard, after, plan.metricFrame(), plan.permissions(), plan.settingsHash(),
                plan.evidenceHash(), plan.parameterHash(), plan.routeIdentity(), plan.finalPreviewWays(), plan.validation()));
    }

    private static ParentBackedComposer.Assessed assess(ParentTraceReference parent, ParentBackedComposer.Composed proposal,
            OperationTicket ticket, Optional<RefinementEditOverride> grant) {
        return new ParentBackedComposer().assess(parent, proposal, parent.root().evidence(), "native",
                CancellationProbe.NONE, null, ticket, grant);
    }

    private static Fixture fixture(AttemptMemoryLedger.Owner memory, AlignmentMode mode) {
        var config = RefinementSessionTest.config(mode);
        var projection = Projections.getProjectionByCode("EPSG:3857");
        ProjectionRegistry.setProjection(projection);
        var dataset = new DataSet();
        var origin = new GeographicPoint(50, 14);
        var frame = LocalMetricFrame.certifiedEquirectangular(origin,
                new GeographicPoint(49.99, 13.99), new GeographicPoint(50.01, 14.01));
        var coordinates = List.of(new MetricPoint(0, 24), new MetricPoint(0, 0),
                new MetricPoint(30, 0), new MetricPoint(30, 24));
        var nodes = new ArrayList<Node>();
        for (var point : coordinates) {
            var node = new Node(latLon(frame.toGeographic(point)));
            dataset.addPrimitive(node);
            nodes.add(node);
        }
        var way = new Way();
        way.setNodes(nodes);
        way.put("highway", "path");
        dataset.addPrimitive(way);
        dataset.setSelected(way);
        var selection = SelectionResolver.resolve(dataset);
        var seed = new LiveBPreviewService().captureLegacyRootSeed(dataset, selection, config,
                RADIUS, 1.5, "synthetic-move-source", memory).value();
        var region = MetricRegion.rectangle(-64, -64, 64, 64);
        int side = 129;
        double[] intensity = new double[side * side];
        boolean[] valid = new boolean[intensity.length];
        Arrays.fill(intensity, 0.8);
        Arrays.fill(valid, true);
        var field = new ScalarEvidenceField(side, side, intensity, valid, new EvidenceFieldLineage(
                EvidenceFieldLineage.AcquisitionKind.SYNTHETIC, EvidenceFieldLineage.DerivationKind.DIRECT_INTENSITY,
                "native", EvidenceCorrelationGroup.SYNTHETIC_TRUTH, false));
        var evidence = new EvidenceSnapshot("synthetic-move-evidence", seed.frame(),
                RasterMetricTransform.metricGrid(new MetricPoint(-64, -64), 1, 0, 0, 1),
                EvidenceResolution.nativeSource(1, 1), region, region, Map.of("native", field), seed.sourceIdentity());
        var network = seed.network();
        var spec = seed.specification();
        var chainage = new ProbabilisticProfileFactory().profileChainage(seed.sourceMetric(), seed.sampleStepMeters());
        var request = new TraceRequest(spec.selectedWayKey(), spec.selectedRange(), TrackerMode.LEGACY_V02, mode,
                spec.permissions(), TraceBudgets.defaults(), evidence.snapshotId(), evidence.canonicalHash(), network.snapshotId(),
                network.canonicalHash(), seed.settingsHash(), "parameters", "capture", seed.sampleStepMeters(),
                chainage, evidence.resolution());
        var root = new RefinementRootAuthority(network, request, evidence, config, seed.projectionCode(),
                seed.sourceIdentity(), seed.partition());
        return new Fixture(root, selection, (DetachedWay) network.primitives().get(spec.selectedWayKey()),
                seed.sourceMetric(), seed.receipt());
    }

    private static LatLon latLon(GeographicPoint point) {
        return new LatLon(point.latitudeDegrees(), point.longitudeDegrees());
    }

    private record Fixture(RefinementRootAuthority root, SelectionContext selection, DetachedWay way,
            List<MetricPoint> source, NetworkSnapshotCapture.CapturedSnapshot receipt) {
        private static final List<ParentArc> ARCS = List.of(new ParentArc(0, 0, 0),
                new ParentArc(1, 1, 0), new ParentArc(2, 2, 0), new ParentArc(3, 2, 1));

        ParentBackedComposer.Composed original() { return composition("original", source); }
        ParentBackedComposer.Composed chord(double delta) {
            return composition("chord", List.of(source.get(0), shifted(source.get(1), 0, delta),
                    shifted(source.get(2), 0, delta), source.get(3)));
        }
        ParentBackedComposer.Composed outsideVertex() {
            return composition("outside", List.of(source.get(0), shifted(source.get(1), 6, 6),
                    shifted(source.get(2), 0, 6), source.get(3)));
        }
        private MetricPoint shifted(MetricPoint point, double x, double y) {
            return new MetricPoint(point.xMeters() + x, point.yMeters() + y);
        }
        private ParentBackedComposer.Composed composition(String id, List<MetricPoint> points) {
            var ids = new ArrayList<FinalRoutePointId>();
            var assignments = new LinkedHashMap<FinalRoutePointId, MetricPoint>();
            for (int i = 0; i < points.size(); i++) {
                var idAtPoint = new FinalRoutePointId.ExistingWayNodeOccurrence(way.key(), way.nodeKeys().get(i), i);
                ids.add(idAtPoint);
                assignments.put(idAtPoint, points.get(i));
            }
            return new ParentBackedComposer.Composed(id, points, ids, assignments, ARCS, List.of());
        }
        Candidate choice(String id, ParentBackedComposer.Composed composed, RefinementPayload.NativeReview review) {
            var projection = Projections.getProjectionByCode(root.projectionCode());
            var frame = root.evidence().coordinateFrame();
            var sourcePoints = source.stream().map(frame::toGeographic).map(LegacyMoveChordTest::latLon)
                    .map(projection::latlon2eastNorth).toList();
            List<EastNorth> points = composed.points().stream().map(frame::toGeographic)
                    .map(LegacyMoveChordTest::latLon).map(projection::latlon2eastNorth).toList();
            var displayed = new CenterlineCandidate(id, 0, List.of(), List.of(), points, points,
                    Map.of(), List.of(), 0, CandidateEvidence.empty(), CandidateCleanupEvidence.empty(), List.of());
            var detector = new DetectorAttempt("hot", "hot", review == null ? TrackerMode.LEGACY_V02
                    : TrackerMode.CORRIDOR_AWARE, DetectorAttemptStatus.REVIEW_REQUIRED, List.of(id), "", "");
            var result = new AlignmentResult(selection, null, List.of(displayed), sourcePoints,
                    points, List.of(), null, null, List.of(detector), List.of(displayed));
            var choice = new Candidate(new CandidateId(id), result, ARCS, id);
            if (review == null) return choice;
            var payload = RefinementPayload.captureNative(result, choice.payload(), review, 1024 * 1024);
            return new Candidate(new CandidateId(id), payload, ARCS, review.plan().canonicalHash(), id, "hot");
        }
    }
}
