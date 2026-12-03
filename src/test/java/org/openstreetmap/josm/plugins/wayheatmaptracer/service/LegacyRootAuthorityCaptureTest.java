package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.*;
import org.openstreetmap.josm.data.projection.*;
import org.openstreetmap.josm.spi.preferences.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.VisibleSourceEpoch;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.LiveNetworkSnapshotValidator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;

class LegacyRootAuthorityCaptureTest {
    @BeforeAll static void setup() {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }
    @Test void explicitRootCaptureRetainsOptedInInteriorSharedMovementAndUnfrozenPartition() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var f = fixture(true);
            try (var memory = AttemptMemoryLedger.production().rootOwner()) {
                var seed = new LiveBPreviewService().captureLegacyRootSeed(f.data(), f.selection(), f.config(),
                        10.114, 1.56, "original-legacy-test", memory).value();
                var shared = PrimitiveKey.existing(PrimitiveKey.Type.NODE, f.selection().segmentNodes().get(2).getUniqueId());
                assertTrue(seed.network().closure().movableExistingNodeKeys().contains(shared), "Original opt-in rights must precede refinement restrictions");
                assertFalse(seed.network().closure().protectedExistingNodeKeys().contains(shared));
                assertNotNull(seed.partition());
                assertTrue(seed.partition().fixedIslands().stream().anyMatch(i -> i.occurrenceKeys().contains(shared)));
                assertFalse(f.data().isModified());
            }
        });
    }
    @Test void optedOutSharedOccurrenceCannotGainMovementAtBootstrap() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var f = fixture(false);
            try (var memory = AttemptMemoryLedger.production().rootOwner()) {
                var seed = new LiveBPreviewService().captureLegacyRootSeed(f.data(), f.selection(), f.config(),
                        10.114, 1.56, "original-legacy-test", memory).value();
                var shared = PrimitiveKey.existing(PrimitiveKey.Type.NODE, f.selection().segmentNodes().get(2).getUniqueId());
                assertFalse(seed.network().closure().movableExistingNodeKeys().contains(shared));
                assertTrue(seed.network().closure().protectedExistingNodeKeys().contains(shared));
            }
        });
    }
    @Test void rootSnapshotAdmissionRefusesBeforeCaptureWithAnInsufficientLedger() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var f = fixture(true);
            try (var memory = new AttemptMemoryLedger(1024).rootOwner()) {
                assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                    () -> new LiveBPreviewService().captureLegacyRootSeed(f.data(), f.selection(), f.config(),
                        10.114, 1.56, "original-legacy-test", memory));
                assertFalse(f.data().isModified());
            }
        });
    }
    @Test void moveCaptureWatchesNewWaysInTheWiderCollisionStrip() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var f = fixture(false, AlignmentMode.MOVE_EXISTING_NODES);
            try (var memory = AttemptMemoryLedger.production().rootOwner()) {
                var seed = new LiveBPreviewService().captureLegacyRootSeed(f.data(), f.selection(), f.config(),
                        10.114, 1.56, "original-legacy-test", memory).value();
                var stripPoint = seed.frame().toMetric(new GeographicPoint(50.000135, 13.9998));
                assertFalse(seed.network().closure().editRegion().contains(stripPoint));
                assertTrue(seed.network().closure().collisionEnvelope().contains(stripPoint));
                assertEquals(seed.network(), seed.receipt().requireCurrent(f.data()));
                var first = new Node(new LatLon(50.000135, 13.99978));
                var last = new Node(new LatLon(50.000135, 13.99981));
                f.data().addPrimitive(first);
                f.data().addPrimitive(last);
                Way entering = new Way();
                entering.setNodes(List.of(first, last));
                f.data().addPrimitive(entering);
                assertThrows(IllegalStateException.class, () -> seed.receipt().requireCurrent(f.data()));
            }
        });
    }

    @Test void preciseCaptureUsesTheUnchangedLegacyMoveGraphAndPairedReceipt() throws Exception {
        var bootstrap = new LegacyRefinementBootstrap();
        record Setup(Fixture fixture, List<Node> nodes, List<LatLon> geometry,
            List<org.openstreetmap.josm.command.Command> undo, LegacyReviewOwner review,
            LegacyRefinementBootstrap.PrecisePreparation precise) { }
        var setup = new java.util.concurrent.atomic.AtomicReference<Setup>();
        try (var memory = AttemptMemoryLedger.production().rootOwner()) {
            var work = new GeometryWorkContext(Long.MAX_VALUE, Long.MAX_VALUE,
                Long.MAX_VALUE, CancellationProbe.NONE, memory);
            SwingUtilities.invokeAndWait(() -> {
                var f = fixture(false, AlignmentMode.MOVE_EXISTING_NODES);
                var service = new LiveBPreviewService();
                var nodes = List.copyOf(f.selection().way().getNodes());
                for (int i = 0; i < nodes.size(); i++) {
                    nodes.get(i).setCoor(new LatLon(50, 14 + (i - 2) * .0005));
                    nodes.get(i).setModified(false);
                }
                var remote = new Node(new LatLon(50.00045, 14));
                f.data().addPrimitive(remote);
                var branch = new Way();
                branch.setNodes(List.of(nodes.get(2), remote));
                branch.put("highway", "path");
                f.data().addPrimitive(branch);
                branch.setModified(false);
                remote.setModified(false);
                nodes.get(2).put("barrier", "gate");
                nodes.get(2).setModified(false);
                var geometry = nodes.stream().map(Node::getCoor).toList();
                var undo = List.copyOf(UndoRedoHandler.getInstance().getUndoCommands());
                var review = originalReview(f, f.selection());
                var move = service.captureLegacyRootSeed(f.data(), f.selection(), f.config(),
                    10.114, 1.56, review.sourceIdentity(), memory).value();
                var wrongRange = new SelectionContext(f.selection().way(), 1, 3, nodes.subList(1, 4),
                    Set.of(nodes.get(1), nodes.get(3)));
                try (var other = originalReview(f, wrongRange)) {
                    assertThrows(LiveBPreviewService.PreciseRefinementUnavailable.class,
                        () -> capturePrecise(service, other, move, TrackerMode.CORRIDOR_AWARE, work));
                }
                var precise = bootstrap.captureForPrecise(review, null, TrackerMode.CORRIDOR_AWARE, work);
                setup.set(new Setup(f, nodes, geometry, undo, review, precise));
            });
            try (var precise = setup.get().precise()) {
                var root = bootstrap.complete(precise, null, work);
                var f = setup.get().fixture();
                var nodes = setup.get().nodes();
                var geometry = setup.get().geometry();
                var undo = setup.get().undo();
                var move = precise.original().facts();
                SwingUtilities.invokeAndWait(() -> {
                    NetworkSnapshotCapture.CapturedSnapshot target;
                    try (var session = liveSession(root)) {
                        var ticket = session.begin(TrackerMode.CORRIDOR_AWARE, AlignmentMode.PRECISE_SHAPE);
                        target = RefinementOperationBinding.switchToPrecise(session, root.authority(), root.stage(),
                            ticket, precise.target().value(), work).receipt();
                    }
                    assertFalse(move.network().closure().mayCreateNodes());
                    assertTrue(target.snapshot().closure().mayCreateNodes());
                    assertTrue(target.snapshot().closure().removableExistingNodeKeys().isEmpty());
                    var shared = PrimitiveKey.existing(PrimitiveKey.Type.NODE, nodes.get(2).getUniqueId());
                    assertTrue(precise.target().value().partition().fixedIslands().stream()
                        .anyMatch(island -> island.occurrenceKeys().contains(shared)));
                    assertTrue(precise.target().value().partition().slideIntervals().stream()
                        .anyMatch(interval -> interval.range().firstIndex() == 0));
                    assertEquals(move.frame(), target.specification().metricFrame());
                    assertEquals(move.specification().permissions(), target.specification().permissions());
                    assertTrue(target.snapshot().closure().protectedExistingNodeKeys()
                        .containsAll(move.network().closure().protectedExistingNodeKeys()));
                    assertNotEquals(move.network().canonicalHash(), target.snapshot().canonicalHash());
                    assertEquals(target.snapshot(), target.requireCurrent(f.data()));
                    assertThrows(IllegalStateException.class, () -> target.requireCurrent(new DataSet()));
                    assertThrows(IllegalArgumentException.class, () -> insertionPlan(move.receipt()));
                    var plan = insertionPlan(target);
                    assertEquals(plan.before().primitives().get(shared), plan.after().primitives().get(shared));
                    var before = target.snapshot();
                    var sameValue = new NetworkSnapshot(before.snapshotId(), before.role(), before.datasetIdentity(),
                        before.sourceGeneration(), before.closure(), before.primitives(), before.incomingReferrerWatches(),
                        before.semanticWitness());
                    assertEquals(before, sameValue);
                    assertNotSame(before, sameValue);
                    var detachedPlan = insertionPlan(target, sameValue);
                    assertThrows(IllegalArgumentException.class, () ->
                        new LiveNetworkSnapshotValidator(target, detachedPlan, before::sourceGeneration));
                    assertSame(target.snapshot(), plan.before());
                    var validator = new LiveNetworkSnapshotValidator(target, plan, target.snapshot()::sourceGeneration);
                    f.data().update(() -> validator.validateLocked(f.data(), plan, true));
                    var sameValuePlan = insertionPlan(target);
                    assertEquals(plan, sameValuePlan);
                    assertThrows(IllegalStateException.class, () -> f.data().update(() ->
                        validator.validateLocked(f.data(), sameValuePlan, true)));
                    assertThrows(IllegalArgumentException.class,
                        () -> new LiveNetworkSnapshotValidator(move.receipt(), plan, target.snapshot()::sourceGeneration));
                    // The old Move collision strip is wider than the target edit region here.
                    // A new way there leaves the Precise target unchanged but stales the pair.
                    var stripStart = new Node(new LatLon(50.000135, 13.99924));
                    var stripEnd = new Node(new LatLon(50.000135, 13.99927));
                    var stripWay = new Way();
                    stripWay.setNodes(List.of(stripStart, stripEnd));
                    f.data().update(() -> {
                        f.data().addPrimitive(stripStart);
                        f.data().addPrimitive(stripEnd);
                        f.data().addPrimitive(stripWay);
                    });
                    try {
                        assertEquals(target.snapshot(), target.requireCurrent(f.data()));
                        assertThrows(IllegalStateException.class, () -> f.data().update(() ->
                            validator.validateLocked(f.data(), plan, false)));
                    } finally {
                        f.data().update(() -> {
                            f.data().removePrimitive(stripWay);
                            f.data().removePrimitive(stripStart);
                            f.data().removePrimitive(stripEnd);
                        });
                    }
                    assertEquals(undo, UndoRedoHandler.getInstance().getUndoCommands());
                    assertEquals(nodes, f.selection().way().getNodes());
                    assertEquals(geometry, nodes.stream().map(Node::getCoor).toList());
                    assertFalse(f.data().isModified());
                    nodes.get(2).setCoor(new LatLon(50.000001, 14));
                    assertThrows(IllegalStateException.class, () -> target.requireCurrent(f.data()));
                    nodes.get(2).setCoor(geometry.get(2));
                    nodes.get(2).setModified(false);
                    target.requireCurrent(f.data());
                    nodes.get(2).setOsmId(nodes.get(2).getUniqueId(), 2);
                    assertThrows(IllegalStateException.class, () -> target.requireCurrent(f.data()));
                });
            }
        } finally {
            if (setup.get() != null) SwingUtilities.invokeAndWait(setup.get().review()::close);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void legacyBootstrapPinsTheSelectedMovePreviewAndRetainsSimplificationSetting(boolean partial) throws Exception {
        var bootstrap = new LegacyRefinementBootstrap();
        var review = new java.util.concurrent.atomic.AtomicReference<LegacyReviewOwner>();
        var preparation = new java.util.concurrent.atomic.AtomicReference<LegacyRefinementBootstrap.PrecisePreparation>();
        var epoch = new VisibleSourceEpoch();
        try (var memory = AttemptMemoryLedger.production().rootOwner()) {
            var work = new GeometryWorkContext(12_000_000, AttemptMemoryLedger.MAX_BYTES, Long.MAX_VALUE, CancellationProbe.NONE, memory);
            SwingUtilities.invokeAndWait(() -> {
                var f = fixture(false, AlignmentMode.MOVE_EXISTING_NODES, true);
                var nodes = f.selection().way().getNodes();
                if (partial) f.data().setSelected(List.of(f.selection().way(), nodes.get(1), nodes.get(3)));
                var selection = SelectionResolver.resolve(f.data());
                var original = selection.segmentNodes().stream().map(Node::getEastNorth).toList();
                var shifted = new ArrayList<>(original);
                var middle = original.get(1);
                shifted.set(1, new EastNorth(middle.east(), middle.north() + 1));
                var top = new CenterlineCandidate("top", 2, List.of(), List.of()).withFinalPreviewPoints(shifted);
                var chosen = new CenterlineCandidate("chosen", 1, List.of(), List.of()).withFinalPreviewPoints(shifted);
                int size = 384;
                var image = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var center = nodes.get(2).getEastNorth();
                var metadata = new LegacyVisibleSource(center.east() - 96, center.north() - 96,
                    center.east() + 96, center.north() + 96, 3, 1.9, OptionalDouble.of(1.56), "EPSG:3857",
                    epoch.captureStable(), OptionalDouble.of(10.114), OptionalDouble.of(1.56));
                var owner = LegacyReviewOwner.begin(f.data(), selection, f.config());
                review.set(owner);
                owner.captured(new AlignmentResult(selection, image, List.of(top, chosen), original, original, List.of(),
                    null, null, List.of(new DetectorAttempt("hot", "hot", TrackerMode.LEGACY_V02,
                        DetectorAttemptStatus.APPLICABLE, List.of("top", "chosen"), "", "")), List.of(top, chosen)),
                    LegacyVisibleRefinementBootstrapTest.factualFrame(metadata, size, size, 0, 0));
                owner.select(chosen);
                preparation.set(bootstrap.captureForPrecise(owner, null, TrackerMode.CORRIDOR_AWARE, work));
            });
            try (var abandoned = preparation.get()) {
                SwingUtilities.invokeAndWait(() -> {
                    review.get().select(review.get().candidateForChoice("legacy-choice-0"));
                    assertEquals(abandoned.target().value().parentPreview(), review.get().selectedFinalGeometry());
                    review.get().select(review.get().candidateForChoice("legacy-choice-1"));
                });
                var stale = assertThrows(LiveBPreviewService.PreciseRefinementUnavailable.class,
                    () -> bootstrap.complete(abandoned, null, work));
                assertEquals(LiveBPreviewService.PreciseRefinementRefusal.STALE_ORIGINAL_SOURCE, stale.reason());
            }
            SwingUtilities.invokeAndWait(() -> preparation.set(bootstrap.captureForPrecise(
                review.get(), null, TrackerMode.CORRIDOR_AWARE, work)));
            try (var pinned = preparation.get()) {
                var root = bootstrap.complete(pinned, null, work);
                var stage = root.stage();
                var bound = new java.util.concurrent.atomic.AtomicReference<RefinementOperationBinding>();
                SwingUtilities.invokeAndWait(() -> {
                    try (var session = liveSession(root)) {
                        var ticket = session.begin(TrackerMode.CORRIDOR_AWARE, AlignmentMode.PRECISE_SHAPE);
                        var equivalentStage = new Stage(stage.id(), stage.parent(), stage.parentChoice(), stage.kind(),
                            stage.engine(), stage.candidates(), stage.selected(), stage.smoothingInput());
                        assertEquals(stage, equivalentStage);
                        assertThrows(IllegalArgumentException.class, () -> RefinementOperationBinding.switchToPrecise(
                            session, root.authority(), equivalentStage, ticket, pinned.target().value(), work));
                        bound.set(RefinementOperationBinding.switchToPrecise(
                            session, root.authority(), stage, ticket, pinned.target().value(), work));

                        var selected = review.get().selectedCandidate();
                        review.get().select(review.get().candidateForChoice("legacy-choice-0"));
                        assertEquals(pinned.target().value().parentPreview(), review.get().selectedFinalGeometry());
                        review.get().select(selected);
                        assertThrows(LiveBPreviewService.PreciseRefinementUnavailable.class,
                            () -> RefinementOperationBinding.switchToPrecise(
                                session, root.authority(), stage, ticket, pinned.target().value(), work));
                    }
                });
                var binding = bound.get();
                assertEquals(TrackerMode.CORRIDOR_AWARE, binding.targetRequest().engine());
                assertEquals(new OccurrenceRange(partial ? 1 : 0, partial ? 3 : 4), binding.targetRequest().selectedRange());
                assertTrue(root.authority().effectiveConfig().heatmap().simplifyEnabled());
                assertEquals(root.authority().effectiveConfig().heatmap(),
                    binding.editAuthority().effectiveConfig().heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES));
                assertEquals("chosen", binding.parent().nativeCandidateId());
                var reference = new ParentReferenceBinder().bind(binding);
                assertSame(root.authority(), reference.root());
                assertSame(binding.editAuthority(), reference.editAuthority());
                assertDoesNotThrow(() -> RefinementSourcePlanner.plan(binding.ticket(), pinned.original().settings(), reference));
                assertNotEquals(pinned.original().facts().sourceMetric().get(1), reference.points().get(1));
                SwingUtilities.invokeAndWait(() -> {
                    binding.requireCurrent(review.get().dataSet(), review.get()::requireAuthorityCurrent);
                    epoch.sourceChanged();
                    assertThrows(IllegalStateException.class, () -> binding.requireCurrent(
                        review.get().dataSet(), review.get()::requireAuthorityCurrent));
                });
            }
        } finally {
            if (review.get() != null) SwingUtilities.invokeAndWait(review.get()::close);
        }
    }

    @ParameterizedTest
    @EnumSource(value = TrackerMode.class, names = {"CORRIDOR_AWARE", "PROBABILISTIC"})
    void preciseGuideUsesOriginalFrozenIslandAndRetainsEditableMovePreview(TrackerMode engine) throws Exception {
        var bootstrap = new LegacyRefinementBootstrap();
        var preparation = new LegacyRefinementBootstrap.PrecisePreparation[1];
        var review = new LegacyReviewOwner[1];
        var fixture = new Fixture[1];
        try (var memory = AttemptMemoryLedger.production().rootOwner()) {
            var work = new GeometryWorkContext(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE,
                CancellationProbe.NONE, memory);
            SwingUtilities.invokeAndWait(() -> {
                var f = fixture(false, AlignmentMode.MOVE_EXISTING_NODES, false, 7);
                fixture[0] = f;
                var nodes = f.selection().segmentNodes();
                for (int i = 0; i < nodes.size(); i++) {
                    nodes.get(i).setCoor(new LatLon(50, 14 + (i - 3) * .0005));
                    nodes.get(i).setModified(false);
                }
                var junction = nodes.get(3);
                junction.put("barrier", "gate");
                junction.setModified(false);
                var remote = new Node(new LatLon(50.00045, 14));
                f.data().addPrimitive(remote);
                var branch = new Way();
                branch.setNodes(List.of(junction, remote));
                branch.put("highway", "path");
                f.data().addPrimitive(branch);
                branch.setModified(false);
                remote.setModified(false);
                review[0] = originalReview(f, f.selection(), Set.of(1, 2, 4, 5));
                preparation[0] = bootstrap.captureForPrecise(review[0], null, engine, work);
            });
            try (var precise = preparation[0]) {
                var root = bootstrap.complete(precise, null, work);
                SwingUtilities.invokeAndWait(() -> {
                    var binder = new ParentReferenceBinder();
                    var stage = root.stage();
                    var candidate = stage.candidates().stream().filter(c -> c.id().equals(stage.selected()))
                        .findFirst().orElseThrow();
                    var move = binder.bind(root.authority(), stage.id(), candidate);
                    try (var session = liveSession(root)) {
                        var ticket = session.begin(engine, AlignmentMode.PRECISE_SHAPE);
                        var operation = RefinementOperationBinding.switchToPrecise(session, root.authority(), stage,
                            ticket, precise.target().value(), work);
                        var target = operation.editAuthority();
                        var way = (DetachedWay) target.network().primitives().get(target.request().selectedWayKey());
                        var frame = target.evidence().coordinateFrame();
                        var originals = way.nodeKeys().stream()
                            .map(key -> ((DetachedNode) target.network().primitives().get(key)).coordinate())
                            .map(frame::toMetric).toList();
                        var island = precise.target().value().partition().fixedIslands().get(0).range();
                        assertEquals(new OccurrenceRange(2, 4), island);
                        assertTrue(root.authority().network().closure().movableExistingNodeKeys().contains(way.nodeKeys().get(2)));
                        assertTrue(target.network().closure().protectedExistingNodeKeys().contains(way.nodeKeys().get(2)));
                        assertNotEquals(originals.get(2), move.occurrencePosition(2));
                        assertNotEquals(originals.get(4), move.occurrencePosition(4));

                        var guide = binder.bind(operation);
                        for (int i = 0; i < originals.size(); i++) {
                            assertEquals(i >= 2 && i <= 4 ? originals.get(i) : move.occurrencePosition(i),
                                guide.occurrencePosition(i), "Occurrence " + i);
                        }
                        assertEquals(move.parentIdentity(), guide.parentIdentity());
                        assertEquals(move.parentChoice(), guide.parentChoice());
                        assertEquals(move.parentStage(), guide.parentStage());
                        assertNotEquals(move.canonicalIdentity(), guide.canonicalIdentity());
                        assertSame(candidate, operation.parent());
                        assertSame(operation, guide.operationBinding().orElseThrow());
                        assertSame(operation.receipt().snapshot(), guide.editAuthority().network());
                        assertEquals(ParentTraceReference.Unavailable.FROZEN_GEOMETRY_SPAN,
                            assertThrows(ParentTraceReference.UnavailableException.class, guide::requireRefinementGeometryAuthority).reason());
                        assertDoesNotThrow(() -> RefinementSourcePlanner.plan(ticket, precise.original().settings(), guide));
                        var interval = guide.slice(new OccurrenceRange(0, island.firstIndex()));
                        var edited = new ArrayList<>(interval.points());
                        var midpoint = ParentTraceReference.interpolate(edited.get(0), edited.get(1), .5);
                        edited.add(1, new MetricPoint(midpoint.xMeters(), midpoint.yMeters() - .25));
                        List<FinalRoutePointId> ids = java.util.stream.IntStream.range(0, edited.size())
                            .mapToObj(index -> (FinalRoutePointId) new FinalRoutePointId.GeneratedCandidatePoint("child", index)).toList();
                        var replacement = new ParentBackedComposer.Choice(interval, edited, ids,
                            List.of(new ParentArc(0, 0, 0), new ParentArc(1, 2, 0), new ParentArc(2, 2, 1)), "child", "hot");
                        var composed = new ParentBackedComposer().compose("composed-test", guide, List.of(replacement));
                        assertEquals(guide.points().size() + 1, composed.points().size());
                        assertEquals(edited.get(1), composed.points().get(1));
                        ParentBackedComposer.requireFrozenGeometryPreserved(guide, composed);
                        for (int occurrence = island.firstIndex(); occurrence <= island.lastIndex(); occurrence++) {
                            var id = new FinalRoutePointId.ExistingWayNodeOccurrence(way.key(), way.nodeKeys().get(occurrence), occurrence);
                            assertEquals(originals.get(occurrence), composed.assignments().get(id));
                        }
                        var changed = new FinalRoutePointId.ExistingWayNodeOccurrence(way.key(), way.nodeKeys().get(2), 2);
                        var tamperedPoints = new ArrayList<>(composed.points());
                        tamperedPoints.set(composed.pointIds().indexOf(changed), move.occurrencePosition(2));
                        var tamperedAssignments = new LinkedHashMap<>(composed.assignments());
                        tamperedAssignments.put(changed, move.occurrencePosition(2));
                        var tampered = new ParentBackedComposer.Composed(composed.id(), tamperedPoints, composed.pointIds(),
                            tamperedAssignments, composed.correspondence(), composed.spans());
                        assertThrows(IllegalArgumentException.class,
                            () -> ParentBackedComposer.requireFrozenGeometryPreserved(guide, tampered));
                        assertNotEquals(originals.get(2), move.occurrencePosition(2));
                        assertFalse(fixture[0].data().isModified());
                    }
                });
            }
        } finally {
            if (review[0] != null) SwingUtilities.invokeAndWait(review[0]::close);
        }
    }

    @Test void preciseCaptureAndRevalidationSettleOperationMemoryOnCancellationOrRefusal() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var fixture = fixture(false, AlignmentMode.MOVE_EXISTING_NODES);
            var service = new LiveBPreviewService();
            var ledger = AttemptMemoryLedger.production();
            // Give inventory traversal enough steps to cancel inside a closure scan.
            for (int i = 0; i < 300; i++) {
                var isolated = new Node(new LatLon(50.005, 14 + i * .0001));
                fixture.data().addPrimitive(isolated);
                isolated.setModified(false);
            }
            try (var memory = ledger.rootOwner(); var review = originalReview(fixture, fixture.selection())) {
                var move = service.captureLegacyRootSeed(fixture.data(), fixture.selection(), fixture.config(),
                    10.114, 1.56, review.sourceIdentity(), memory).value();
                long baseline = ledger.currentBytes();
                var settings = assertThrows(LiveBPreviewService.PreciseRefinementUnavailable.class, () ->
                    capturePrecise(service, review, move, TrackerMode.LEGACY_V02,
                        new GeometryWorkContext(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, CancellationProbe.NONE, memory)));
                assertEquals(LiveBPreviewService.PreciseRefinementRefusal.INCOMPATIBLE_SETTINGS, settings.reason());
                assertEquals(baseline, ledger.currentBytes());
                var tooSmall = new GeometryWorkContext(Long.MAX_VALUE, baseline + 16L * 1024 * 1024,
                    Long.MAX_VALUE, CancellationProbe.NONE, memory);
                assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () ->
                    capturePrecise(service, review, move, TrackerMode.CORRIDOR_AWARE, tooSmall));
                assertEquals(baseline, ledger.currentBytes());

                var polls = new java.util.concurrent.atomic.AtomicInteger();
                var cancelDuringScan = new GeometryWorkContext(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE,
                    () -> polls.incrementAndGet() == 40, memory);
                assertThrows(java.util.concurrent.CancellationException.class, () ->
                    capturePrecise(service, review, move, TrackerMode.CORRIDOR_AWARE, cancelDuringScan));
                assertTrue(cancelDuringScan.counters().get(GeometryWorkContext.Kind.BIND) > 25);
                assertEquals(baseline, ledger.currentBytes());

                var work = new GeometryWorkContext(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, CancellationProbe.NONE, memory);
                var capture = capturePrecise(service, review, move, TrackerMode.CORRIDOR_AWARE, work);
                try (var owner = capture.owner()) {
                    long targetRetained = ledger.currentBytes();
                    assertTrue(targetRetained > baseline);
                    polls.set(0);
                    var sourceChecks = new java.util.concurrent.atomic.AtomicInteger();
                    assertThrows(java.util.concurrent.CancellationException.class, () ->
                        capture.value().requireCurrent(fixture.data(), sourceChecks::incrementAndGet, cancelDuringScan));
                    assertEquals(1, sourceChecks.get());
                    assertEquals(targetRetained, ledger.currentBytes());
                    long visits = work.visits();
                    capture.value().requireCurrent(fixture.data(), sourceChecks::incrementAndGet, work);
                    assertTrue(work.visits() - visits > 600);
                    assertEquals(3, sourceChecks.get());
                    assertEquals(targetRetained, ledger.currentBytes());
                }
                assertEquals(baseline, ledger.currentBytes());
                assertFalse(fixture.data().isModified());
            }
            assertEquals(0, ledger.currentBytes());
        });
    }

    private static LegacyReviewOwner originalReview(Fixture fixture, SelectionContext selection) {
        return originalReview(fixture, selection, Set.of());
    }

    private static LegacyReviewOwner originalReview(Fixture fixture, SelectionContext selection, Set<Integer> moved) {
        var projection = ProjectionRegistry.getProjection();
        var original = selection.segmentNodes().stream().map(node -> node.getEastNorth(projection)).toList();
        var preview = new ArrayList<>(original);
        for (int occurrence : moved) {
            var point = original.get(occurrence);
            preview.set(occurrence, new EastNorth(point.east(), point.north() - 3));
        }
        var candidate = new CenterlineCandidate("original", 1, List.of(), List.of()).withFinalPreviewPoints(preview);
        var review = LegacyReviewOwner.begin(fixture.data(), selection, fixture.config());
        int size = 768;
        var image = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var center = selection.segmentNodes().get(selection.segmentNodes().size() / 2).getEastNorth(projection);
        var metadata = new LegacyVisibleSource(center.east() - 192, center.north() - 192,
            center.east() + 192, center.north() + 192, 3, 1.9, OptionalDouble.of(1.56), "EPSG:3857",
            new VisibleSourceEpoch().captureStable(), OptionalDouble.of(10.114), OptionalDouble.of(1.56));
        var detector = new DetectorAttempt("hot", "hot", TrackerMode.LEGACY_V02, DetectorAttemptStatus.APPLICABLE,
            List.of(candidate.id()), "", "");
        review.captured(new AlignmentResult(selection, image, List.of(candidate), original, preview,
            List.of(), null, null, List.of(detector), List.of(candidate)),
            LegacyVisibleRefinementBootstrapTest.factualFrame(metadata, size, size, 0, 0));
        return review;
    }

    private static RefinementSession liveSession(LegacyRefinementBootstrap.Root root) {
        var authority = root.authority();
        return new RefinementSession(root.stage(), authority.effectiveConfig(), authority.sourceIdentity(),
            authority, RefinementLimits.defaults());
    }

    private static Accounted<LiveBPreviewService.PreciseRefinementCapture> capturePrecise(LiveBPreviewService service,
            LegacyReviewOwner review, LiveBPreviewService.LegacyRootSeed move, TrackerMode engine, GeometryWorkContext work) {
        return service.capturePreciseRefinement(review, move.receipt(), engine, review.selectedCandidate(),
            review.selectionRevision(), review.selectedFinalGeometry(), work);
    }

    static AlignmentEditPlan insertionPlan(
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture.CapturedSnapshot receipt) {
        return insertionPlan(receipt, receipt.snapshot());
    }

    static AlignmentEditPlan insertionPlan(
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture.CapturedSnapshot receipt,
            NetworkSnapshot before) {
        var spec = receipt.specification();
        var way = (DetachedWay) before.primitives().get(spec.selectedWayKey());
        var generated = PrimitiveKey.planned(PrimitiveKey.Type.NODE, 1);
        var nodes = new ArrayList<>(way.nodeKeys());
        nodes.add(spec.selectedRange().firstIndex() + 1, generated);
        var a = ((DetachedNode) before.primitives().get(way.nodeKeys().get(spec.selectedRange().firstIndex()))).coordinate();
        var b = ((DetachedNode) before.primitives().get(way.nodeKeys().get(spec.selectedRange().firstIndex() + 1))).coordinate();
        var midpoint = new GeographicPoint((a.latitudeDegrees() + b.latitudeDegrees()) / 2,
            (a.longitudeDegrees() + b.longitudeDegrees()) / 2);
        var primitives = new LinkedHashMap<>(before.primitives());
        primitives.put(generated, new DetachedNode(generated, midpoint, Map.of(), false, true));
        primitives.put(way.key(), new DetachedWay(way.key(), nodes, way.tags(), false, true));
        var watches = new LinkedHashMap<>(before.incomingReferrerWatches());
        watches.put(generated, Set.of(way.key()));
        var after = new NetworkSnapshot(before.snapshotId() + "-proposed", SnapshotRole.PROPOSED_AFTER,
            before.datasetIdentity(), before.sourceGeneration(), before.closure(), primitives, watches);
        var preview = nodes.stream().map(key -> ((DetachedNode) primitives.get(key)).coordinate()).toList();
        return new AlignmentEditPlan(way.key(), spec.selectedRange(), before, after, spec.metricFrame(), spec.permissions(),
            "test-settings", "test-evidence", "test-parameters", "generated-point", Map.of(way.key(), preview),
            new ValidationReport(ValidationReport.Disposition.APPLICABLE, List.of()));
    }

    private record Fixture(DataSet data, SelectionContext selection, AlignmentConfig config) { }
    private static Fixture fixture(boolean adjust) {
        return fixture(adjust, AlignmentMode.PRECISE_SHAPE);
    }
    private static Fixture fixture(boolean adjust, AlignmentMode mode) {
        return fixture(adjust, mode, false);
    }
    private static Fixture fixture(boolean adjust, AlignmentMode mode, boolean simplify) {
        return fixture(adjust, mode, simplify, 5);
    }
    private static Fixture fixture(boolean adjust, AlignmentMode mode, boolean simplify, int count) {
        DataSet data = new DataSet(); var nodes = new ArrayList<Node>();
        for (int i=0;i<count;i++) {var n=new Node(new LatLon(50,14+(i-count/2)*.0001));n.setOsmId(101+i,1);data.addPrimitive(n);nodes.add(n);}
        Way way=new Way();way.setNodes(nodes);way.put("highway","path");data.addPrimitive(way);
        if (mode == AlignmentMode.PRECISE_SHAPE) {
            Node north=new Node(new LatLon(50.0002,14));data.addPrimitive(north);
            Way branch=new Way();branch.setNodes(List.of(nodes.get(2),north));branch.put("highway","path");data.addPrimitive(branch);
        }
        data.getNodes().forEach(n->n.setModified(false));data.getWays().forEach(w->w.setModified(false));data.setSelected(way);
        var config = new ManagedHeatmapConfig("k","p","s","t","all","hot","",".*",mode,
            TrackerMode.LEGACY_V02,false,false,false,false,false,false,false,false,adjust,simplify,7,4,3,
            InferenceMode.RAW_HIGH_RESOLUTION,15,15,10,1.56,IntensitySamplingMode.COLOR_MAPPING,7);
        return new Fixture(data,SelectionResolver.resolve(data,adjust),AlignmentConfig.withoutCleanup(config));
    }
}
