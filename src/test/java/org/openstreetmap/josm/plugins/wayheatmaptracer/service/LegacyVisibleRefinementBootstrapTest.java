package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.coor.*;
import org.openstreetmap.josm.data.osm.*;
import org.openstreetmap.josm.data.projection.*;
import org.openstreetmap.josm.spi.preferences.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.VisibleSourceEpoch;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.*;

class LegacyVisibleRefinementBootstrapTest {
    /** Explicit synthetic painted pixels; never used by historical production readers. */
    static LegacyVisibleSource factualFrame(LegacyVisibleSource metadata,int width,int height,double eastShift,double northShift) {
        double pitch=metadata.projectionUnitsPerViewPixel()/6,left=metadata.minimumEast()+eastShift,top=metadata.maximumNorth()+northShift;
        var chunk=new LegacyVisibleSource.PaintedChunk(0,0,width,height,left,top-height*pitch,left+width*pitch,top,metadata.projectionUnitsPerViewPixel(),metadata.groundMetersPerViewPixel(),metadata.nativePitchMeters(),15,metadata.projectionCode());
        return metadata.withPaintedFrame(LegacyVisibleSource.PaintedFrame.common(width,height,List.of(chunk)).orElseThrow());
    }
    @TempDir Path temp;
    @BeforeAll static void setup(){var preferences=new org.openstreetmap.josm.data.Preferences();preferences.enableSaveOnPut(false);Config.setPreferencesInstance(preferences);ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));}
    private static AlignmentConfig config(AlignmentMode mode,boolean managed) {
        return config(mode,managed,false);
    }
    private static AlignmentConfig config(AlignmentMode mode,boolean managed,boolean aggregate) {
        return config(mode,managed,aggregate,IntensitySamplingMode.COLOR_MAPPING);
    }
    private static AlignmentConfig config(AlignmentMode mode,boolean managed,boolean aggregate,IntensitySamplingMode intensity) {
        return AlignmentConfig.withoutCleanup(new ManagedHeatmapConfig(managed?"key":"",managed?"policy":"",managed?"signature":"",managed?"session":"","all","hot","",".*",
            mode,TrackerMode.LEGACY_V02,false,false,true,aggregate,false,false,false,true,false,false,7,4,3,InferenceMode.RAW_HIGH_RESOLUTION,15,15,7.01,1.56,intensity,7));
    }
    private static SelectionContext selection(DataSet data) {
        return selection(data,50);
    }
    private static SelectionContext selection(DataSet data,double latitude) {
        var nodes=new ArrayList<Node>();for(int i=0;i<5;i++){var node=new Node(new LatLon(latitude,14+(i-2)*.0002));data.addPrimitive(node);nodes.add(node);}
        var way=new Way();way.setNodes(nodes);way.put("highway","path");data.addPrimitive(way);data.allPrimitives().forEach(p->p.setModified(false));
        return new SelectionContext(way,0,4,nodes,Set.of(nodes.get(0),nodes.get(4)));
    }
    @Test void alternateDetectorReplacesOnlyASuccessfulBranchAndReleasesTheOldPreciseAuthority() throws Exception {
        var fixture = V022LiveBPreviewServiceTest.fiveNodeFixture();
        var raster = V022LiveBPreviewServiceTest.raster();
        int width = 320, start = 140;
        var image = new BufferedImage(width,width,BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0,0,width,width,raster.argb(),start*raster.width()+start,raster.width());
        var epoch = new VisibleSourceEpoch();
        double extent = width / 12.0;
        var metadata = factualFrame(new LegacyVisibleSource(-extent,-extent,extent,extent,1,1,OptionalDouble.of(1),
            "EPSG:3857",epoch.captureStable(),OptionalDouble.of(3),OptionalDouble.of(1.56)),width,width,0,0);
        var config = AlignmentConfig.withoutCleanup(new ManagedHeatmapConfig("","","","","all","hot","",".*",
            AlignmentMode.MOVE_EXISTING_NODES,TrackerMode.LEGACY_V02,false,false,true,false,false,false,false,true,true,false,
            7,4,3,InferenceMode.RAW_HIGH_RESOLUTION,15,15,7.01,1.56,IntensitySamplingMode.COLOR_MAPPING,0));
        var source = fixture.selection().segmentNodes().stream().map(Node::getEastNorth).toList();
        var signal = new CandidateEvidence("hot",10,10,0,0,2.4,.8,.2,1,.4,0,List.of());
        var first = new CenterlineCandidate("initial-hot",2,List.of(),List.of()).withEastNorthPoints(source)
            .withFinalPreviewPoints(source).withEvidence(signal);
        var alternatePoints = new ArrayList<>(source);
        alternatePoints.set(2,source.get(2).add(0,-.6));
        var alternate = new CenterlineCandidate("alternate-hot-corridor",1,List.of(),List.of()).withEastNorthPoints(alternatePoints)
            .withFinalPreviewPoints(alternatePoints).withEvidence(signal);
        var detectors = List.of(
            new DetectorAttempt("hot","hot",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(first.id()),"",""),
            new DetectorAttempt("hot","hot-corridor",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(alternate.id()),"",""));
        var workers = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
        var publications = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
        var workflow = new AtomicReference<LegacyRefinementWorkflow>();
        var review = new AtomicReference<LegacyReviewOwner>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                var owner=LegacyReviewOwner.begin(fixture.dataSet(),fixture.selection(),config);
                review.set(owner);
                owner.captured(new AlignmentResult(fixture.selection(),image,List.of(first,alternate),source,source,
                    List.of(),null,null,detectors,List.of(first,alternate)),metadata);
                owner.select(first);
                var flow=new LegacyRefinementWorkflow(owner,null,owner::select,display -> {},status -> {},
                    workers::add,publications::add,(request,work) -> { throw new AssertionError("Original visible raster covers both choices"); });
                workflow.set(flow);
                flow.refine(TrackerMode.CORRIDOR_AWARE,AlignmentMode.PRECISE_SHAPE);
            });
            var flow = workflow.get();
            VisibleRefinementWorkflowTest.drain(workers,publications,flow);
            var original = VisibleRefinementWorkflowTest.stage(flow);
            assertEquals(StageKind.REFINE_A,original.kind(),flow.computationEvidence());
            var owner = original.targetAuthority().orElseThrow();
            var sessionField = LegacyRefinementWorkflow.class.getDeclaredField("session");
            sessionField.setAccessible(true);
            var logicalHistory = (RefinementSession) sessionField.get(flow);
            var limits = RefinementSession.class.getDeclaredField("limits");
            limits.setAccessible(true);
            var originalLimits = limits.get(logicalHistory);
            SwingUtilities.invokeAndWait(() -> {
                ((javax.swing.JButton) VisibleRefinementWorkflowTest.find(flow.controls(),"undo")).doClick();
                ((javax.swing.JComboBox<?>) VisibleRefinementWorkflowTest.find(flow.controls(),"candidate")).setSelectedIndex(1);
                assertSame(alternate,review.get().selectedCandidate());
                try {
                    limits.set(logicalHistory,new RefinementLimits(8,32,logicalHistory.retainedBytes()+65_536L));
                    flow.refine(TrackerMode.CORRIDOR_AWARE,AlignmentMode.PRECISE_SHAPE);
                    assertFalse(flow.busy());
                    assertEquals(Outcome.RESOURCE_LIMIT,logicalHistory.lastFailure().orElseThrow().outcome());
                    assertSame(alternate,review.get().selectedCandidate());
                    assertSame(original,logicalHistory.history().get(1));
                } catch (IllegalAccessException failure) { throw new AssertionError(failure); }
                finally {
                    try { limits.set(logicalHistory,originalLimits); }
                    catch (IllegalAccessException failure) { throw new AssertionError(failure); }
                }
                flow.refine(TrackerMode.CORRIDOR_AWARE,AlignmentMode.PRECISE_SHAPE);
            });
            workers.remove().run();
            SwingUtilities.invokeAndWait(() -> {
                review.get().select(first);
                publications.remove().run();
                assertEquals(RefinementAttemptDiagnostics.Cause.STALE,flow.latestAttemptDiagnostics().orElseThrow().cause());
                assertSame(original,logicalHistory.history().get(1));
                assertEquals(AlignmentMode.MOVE_EXISTING_NODES,flow.effectiveMode());
                review.get().select(alternate);
                flow.refine(TrackerMode.CORRIDOR_AWARE,AlignmentMode.PRECISE_SHAPE);
            });
            // Tighten only the optional receipt slot while leaving the native/result owners intact.
            var progressField = LegacyRefinementWorkflow.class.getDeclaredField("activeProgress");
            progressField.setAccessible(true);
            var progress = progressField.get(flow);
            var slotField = progress.getClass().getDeclaredField("slot");
            slotField.setAccessible(true);
            var slot = slotField.get(progress);
            assertNotNull(slot);
            var slotCapacity = slot.getClass().getDeclaredField("bytes");
            slotCapacity.setAccessible(true);
            slotCapacity.setLong(slot,8192);
            VisibleRefinementWorkflowTest.drain(workers,publications,flow);
            SwingUtilities.invokeAndWait(() -> {
                var replacement = flow.currentStage();
                assertEquals(StageKind.REFINE_A,replacement.kind(),flow.computationEvidence());
                assertNotSame(original,replacement);
                assertNotSame(owner,replacement.targetAuthority().orElseThrow());
                assertEquals(review.get().choiceId(alternate),replacement.parentChoice().orElseThrow().value());
                assertEquals("hot-corridor",flow.currentNative().orElseThrow().sources().get(0).mapping());
                assertEquals(List.of(logicalHistory.history().get(0),replacement),logicalHistory.history());
                var nativeReview = flow.currentNative().orElseThrow();
                assertTrue(nativeReview.operation().isEmpty(),"The optional receipt did not fit its slot");
                var plan = nativeReview.plan();
                assertEquals(ValidationReport.Disposition.REVIEW_REQUIRED,plan.validation().disposition());
                assertFalse(flow.canApplyNative());
                assertThrows(IllegalStateException.class,flow::command);
                var before = fixture.selection().way().getNodes();
                assertFalse(fixture.dataSet().isModified());
                flow.confirm();
                assertTrue(flow.canApplyNative());
                var command = flow.command();
                assertTrue(command.executeCommand());
                assertEquals(plan.finalPreviewWays().get(plan.selectedWayKey()),fixture.selection().way().getNodes().stream()
                    .map(node -> new GeographicPoint(node.lat(),node.lon())).toList());
                command.undoCommand();
                assertEquals(before,fixture.selection().way().getNodes());
                assertFalse(fixture.dataSet().isModified());
            });
            var rootMemory = LegacyRefinementWorkflow.class.getDeclaredField("rootMemory");
            rootMemory.setAccessible(true);
            var retained = (AttemptMemoryLedger.Owner) rootMemory.get(flow);
            try (var probe = retained.child("discard-check")) {
                assertThrows(IllegalArgumentException.class,() -> probe.retainIfAbsent(owner));
            }
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (workflow.get() != null) workflow.get().close();
                if (review.get() != null) review.get().close();
            });
            while (!workers.isEmpty()) workers.remove().run();
            while (!publications.isEmpty()) SwingUtilities.invokeAndWait(publications.remove());
        }
    }

    @Test
    void selectedClosedLegacyParentRunsNativeBWithBothSeamOccurrencesAndApplies() throws Exception {
        verifyLegacyRingFixture(AlignmentMode.PRECISE_SHAPE, RingFixture.CLOSED_INSIDE);
    }

    @ParameterizedTest @EnumSource(AlignmentMode.class)
    void selectedClosedLegacyChordOutsideEditRegionCanGuideAllActionsAndSafeApply(AlignmentMode mode) throws Exception {
        verifyLegacyRingFixture(mode, RingFixture.CLOSED_OUTSIDE_CHORD);
    }

    @Test
    void selectedOpenLegacyChordOutsideEditRegionIsStillRefused() throws Exception {
        verifyLegacyRingFixture(AlignmentMode.MOVE_EXISTING_NODES, RingFixture.OPEN_OUTSIDE_CHORD);
    }

    private enum RingFixture { CLOSED_INSIDE, CLOSED_OUTSIDE_CHORD, OPEN_OUTSIDE_CHORD }

    private void verifyLegacyRingFixture(AlignmentMode mode, RingFixture fixture) throws Exception {
        boolean closed = fixture != RingFixture.OPEN_OUTSIDE_CHORD;
        boolean chordOutside = fixture != RingFixture.CLOSED_INSIDE;
        int side = 384;
        double viewPixel = chordOutside ? 1.5 : 1;
        double extent = side * viewPixel / 12.0;
        var image = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        double ridgeRadius = chordOutside ? 11.5 : 14.0;
        for (int y = 0; y < side; y++) for (int x = 0; x < side; x++) {
            double offset = Math.hypot(x + .5 - side / 2.0, y + .5 - side / 2.0) * viewPixel / 6.0 - ridgeRadius;
            int gray = (int) Math.round(255 * (.02 + .86 * Math.exp(-.5 * offset * offset)));
            image.setRGB(x, y, 0xff000000 | gray << 16 | gray << 8 | gray);
        }
        var epoch = new VisibleSourceEpoch();
        var review = new AtomicReference<LegacyReviewOwner>();
        var seed = new AtomicReference<LegacyRefinementBootstrap.Seed>();
        var bootstrap = new LegacyRefinementBootstrap();
        try (var memory = AttemptMemoryLedger.production().rootOwner()) {
            var work = new GeometryWorkContext(8_000_000, AttemptMemoryLedger.MAX_BYTES,
                Long.MAX_VALUE, CancellationProbe.NONE, memory);
            SwingUtilities.invokeAndWait(() -> {
                var data = new DataSet();
                var way = new Way();
                var nodes = new ArrayList<Node>();
                var selectedParent = new ArrayList<EastNorth>();
                var projection = ProjectionRegistry.getProjection();
                for (int i = 0; i < 24; i++) {
                    double angle = i * Math.PI / 12.0;
                    double sourceRadius = !chordOutside && i == 0 ? 14 : 12;
                    var node = new Node(projection.eastNorth2latlon(
                        new EastNorth(sourceRadius * Math.cos(angle), sourceRadius * Math.sin(angle))));
                    data.addPrimitive(node);
                    nodes.add(node);
                    // Two neighboring vertices sit between original vertices, just inside the
                    // inner boundary. Their chord cuts across the gap between source rectangles.
                    boolean nearBoundary = chordOutside && (i == 11 || i == 12);
                    double parentAngle = angle + (nearBoundary ? Math.PI / 24.0 : 0);
                    double parentRadius = nearBoundary ? 9.04 : chordOutside ? 10.8 : 13;
                    if (chordOutside && i == 10) {
                        parentAngle = Math.toRadians(162);
                        parentRadius = 11.5;
                    } else if (chordOutside && i == 13) {
                        parentAngle = Math.toRadians(192);
                        parentRadius = 11.6;
                    }
                    selectedParent.add(i == 0 || !closed && i == 23 ? node.getEastNorth()
                        : new EastNorth(parentRadius * Math.cos(parentAngle), parentRadius * Math.sin(parentAngle)));
                }
                if (closed) {
                    nodes.add(nodes.get(0));
                    selectedParent.add(selectedParent.get(0));
                    way.put("junction", "roundabout");
                }
                way.setNodes(nodes);
                way.put("highway", "residential");
                data.addPrimitive(way);
                data.setSelected(way);
                data.allPrimitives().forEach(primitive -> primitive.setModified(false));
                var selection = SelectionResolver.resolve(data);
                var config = AlignmentConfig.withoutCleanup(new ManagedHeatmapConfig("", "", "", "",
                    "all", "hot", "", ".*", mode, TrackerMode.LEGACY_V02,
                    false, false, false, false, false, false, false, true, false, false,
                    7, 4, 3, InferenceMode.RAW_HIGH_RESOLUTION, 15, 15, 7.01, 1.56,
                    IntensitySamplingMode.COLOR_MAPPING, 0));
                var owner = LegacyReviewOwner.begin(data, selection, config);
                review.set(owner);
                var source = nodes.stream().map(Node::getEastNorth).toList();
                var selected = new CenterlineCandidate("closed-legacy-parent", 1.0, List.of(), List.of())
                    .withEastNorthPoints(selectedParent).withFinalPreviewPoints(selectedParent)
                    .withEvidence(new CandidateEvidence("hot", 24, 24, 0, 0, 2.4, .8, .2, 1, .4, 0, List.of()));
                var result = new AlignmentResult(selection, image, List.of(selected), source, selectedParent,
                    List.of(), null, null, List.of(new DetectorAttempt("hot", "hot", TrackerMode.LEGACY_V02,
                    DetectorAttemptStatus.APPLICABLE, List.of(selected.id()), "", "")), List.of(selected));
                var metadata = new LegacyVisibleSource(-extent, -extent, extent, extent, viewPixel, viewPixel,
                    OptionalDouble.of(1), "EPSG:3857", epoch.captureStable(),
                    OptionalDouble.of(chordOutside ? 3 : 6), OptionalDouble.of(1.56));
                owner.captured(result, factualFrame(metadata, side, side, 0, 0));
                owner.select(selected);
                seed.set(bootstrap.capture(owner, null, work));
            });
            var root = bootstrap.complete(seed.get(), null, work);
            var frame = root.authority().evidence().coordinateFrame();
            var region = root.authority().network().closure().editRegion();
            var projection = Projections.getProjectionByCode(root.authority().projectionCode());
            var candidate = root.stage().candidates().get(0);
            var selectedPoints = candidate.payload().finalPreviewGeometry().stream().map(point -> {
                var geographic = projection.eastNorth2latlon(point);
                return frame.toMetric(new GeographicPoint(geographic.lat(), geographic.lon()));
            }).toList();
            assertTrue(selectedPoints.stream().allMatch(region::contains));
            var outside = java.util.stream.IntStream.range(1, selectedPoints.size()).filter(i ->
                !region.containsSegment(selectedPoints.get(i - 1), selectedPoints.get(i))).boxed().toList();
            assertEquals(chordOutside ? List.of(12) : List.of(), outside);
            if (!closed) {
                var failure = assertThrows(IllegalArgumentException.class,
                    () -> new ParentReferenceBinder().bind(root.authority(), root.stage().id(), candidate));
                assertEquals("Parent exceeds original edit envelope", failure.getMessage());
                return;
            }
            var parent = new ParentReferenceBinder().bind(root.authority(), root.stage().id(),
                candidate);
            assertEquals(selectedPoints.subList(1, selectedPoints.size() - 1),
                parent.points().subList(1, parent.points().size() - 1));
            int last = parent.originalRange().lastIndex();
            assertEquals(parent.occurrencePosition(0), parent.occurrencePosition(last));
            assertEquals(0.0, parent.occurrenceChainage(0));
            assertTrue(parent.occurrenceChainage(last) > (chordOutside ? 60.0 : 70.0));
            assertTrue(new RefinementIntervalPlanner().plan(parent).stream().anyMatch(interval ->
                interval.range().equals(parent.originalRange()) && interval.eligible()));
            if (chordOutside) {
                assertGuideEligibility(root, seed.get().original(), candidate, parent);
                assertUnhealedChordCannotBePlanned(parent);
                if (mode == AlignmentMode.PRECISE_SHAPE) assertReadOnlySubdivisionCanCutOutsideChord(root, candidate);
                else assertPromotedChordCanGuideButCannotBePlanned(review.get(), root, parent, work);
            }
            var raster = new LiveBPreviewService.VisibleRaster(side, side,
                image.getRGB(0, 0, side, side, null, 0, side), -extent, -extent, extent, extent,
                viewPixel, viewPixel, OptionalDouble.of(1), root.authority().sourceIdentity(), "EPSG:3857", epoch.captureStable());
            var engines = chordOutside ? List.of(TrackerMode.CORRIDOR_AWARE, TrackerMode.PROBABILISTIC)
                : List.of(TrackerMode.PROBABILISTIC);
            for (var engine : engines) try (var action = memory.child("closed-way-" + engine)) {
                var ticket = new OperationTicket(new SessionId(UUID.randomUUID()), 1, parent.parentStage(),
                    parent.parentChoice(), engine, mode);
                var plan = RefinementSourcePlanner.plan(ticket, seed.get().settings(), parent);
                var acquired = RefinementAcquisition.captureVisible(plan, raster, "hot", CancellationProbe.NONE, action);
                var evidence = acquired.value().evidence();
                var sources = RefinementPipeline.visibleSources(Map.of("hot", acquired.value()));
                var result = new RefinementPipeline().run(ticket, parent, plan,
                    new RefinementPipeline.Adapters(sources, RefinementPipeline.productionRunner(), action),
                    RefinementPipeline.OperationBudget.production(root.authority().request().budgets()), CancellationProbe.NONE);
                var run = result.attempts().stream().flatMap(value -> value.run().stream()).findFirst().orElseThrow();
                assertEquals(1, run.nativeCalls(), () -> result.outcome() + " " + run.unavailable());
                assertEquals(engine, run.request().engine());
                assertTrue(result.actualWork().orElseThrow().transitions() > 0);
                var chosen = result.candidates().stream().findFirst().orElseThrow(
                    () -> new AssertionError(engine + " " + result.outcome() + " " + result.rejected().stream()
                        .map(rejected -> rejected.quality().findings()).toList()));
                var edit = new ModernSingleWayEditPlanAdapter().adaptRefinement(parent, chosen.assessed(), evidence);
                assertSafeClosedApply(review.get(), root, edit, mode);
            }
            if (chordOutside) try (var action = memory.child("closed-way-smoothing")) {
                var smoothWork = new GeometryWorkContext(64_000_000, AttemptMemoryLedger.MAX_BYTES,
                    Long.MAX_VALUE, CancellationProbe.NONE, action);
                var input = new SmoothingInput(parent.parentStage(), parent.parentChoice(), parent.parentStage(),
                    parent.parentChoice(), "Strong");
                var ticket = new OperationTicket(new SessionId(UUID.randomUUID()), 1, parent.parentStage(),
                    parent.parentChoice(), TrackerMode.LEGACY_V02, mode, StageKind.SMOOTH, Optional.of(input));
                var smoothing = new SmoothingParentBinder().bind(root.authority(), ticket, candidate,
                    root.originalConversion(), smoothWork);
                assertEquals(parent.points(), smoothing.reference().points());
                try (var result = new RefinementSmoothingAdapter().smooth(smoothing, SmoothingModels.Preset.STRONG_2PX,
                        smoothWork, CancellationProbe.NONE)) {
                    assertEquals(RefinementSmoothingAdapter.Outcome.CHANGED, result.receipt().outcome(),
                        () -> result.receipt().reason() + " " + result.receipt().workVisits());
                    assertSafeClosedApply(review.get(), root, result.plan().orElseThrow(), mode);
                }
            }
        } finally {
            if (review.get() != null) SwingUtilities.invokeAndWait(review.get()::close);
        }
    }

    private static void assertGuideEligibility(LegacyRefinementBootstrap.Root root, AlignmentResult original,
            Candidate candidate, ParentTraceReference parent) {
        var selected = original.candidates().get(0);
        var blocked = selected.withId("blocked-sibling").withSafetyWarnings(List.of("test-structural-block"));
        var outsidePoints = new ArrayList<>(selected.finalPreviewPoints());
        outsidePoints.set(11, new EastNorth(0, 0));
        assertFalse(root.authority().network().closure().editRegion().contains(
            root.authority().evidence().coordinateFrame().toMetric(new GeographicPoint(0, 0))));
        var outside = selected.withId("outside-vertex-sibling").withFinalPreviewPoints(outsidePoints);
        var reviewable = selected.withId("review-required-sibling").withEvidence(selected.evidence().withCorridorCoverage(
            new CorridorCoverage(true, false, 24, 24, 1, 0, 23, 0, 1, 0, 0, 0, false, "incomplete")));
        assertTrue(AlignmentService.assessCandidate(reviewable).reviewRequired());
        var attempt = new DetectorAttempt("hot", "hot", TrackerMode.LEGACY_V02, DetectorAttemptStatus.APPLICABLE,
            List.of(selected.id(), outside.id(), blocked.id(), reviewable.id()), "", "");
        var siblings = new AlignmentResult(original.selection(), null, List.of(selected, outside, blocked, reviewable),
            original.sourcePolyline(), original.previewPolyline(), List.of(), null, null, List.of(attempt), List.of(selected, outside));
        var binder = new ParentReferenceBinder();
        for (var refused : List.of(outside, blocked)) {
            var choice = new Candidate(new CandidateId(refused.id()), siblings, candidate.correspondence(), refused.id());
            var error = assertThrows(IllegalArgumentException.class,
                () -> binder.bind(root.authority(), root.stage().id(), choice));
            assertEquals("Parent exceeds original edit envelope", error.getMessage());
        }
        var reviewChoice = new Candidate(new CandidateId(reviewable.id()), siblings, candidate.correspondence(), reviewable.id());
        assertEquals(parent.points(), binder.bind(root.authority(), root.stage().id(), reviewChoice).points());
    }

    private static void assertUnhealedChordCannotBePlanned(ParentTraceReference parent) {
        var composer = new ParentBackedComposer();
        var unhealed = composer.compose("retained-outside-chord", parent, List.of());
        var evidence = parent.root().evidence();
        var assessed = composer.assess(parent, unhealed, evidence, "native", CancellationProbe.NONE);
        assertEquals(parent.points(), unhealed.points());
        assertEquals(FinalGeometryEvaluator.Disposition.HARD_BLOCKED, assessed.quality().disposition());
        assertTrue(assessed.quality().has(FinalGeometryEvaluator.FindingCode.PROTECTED_ASSIGNMENT_MISMATCH));
        var adapter = new ModernSingleWayEditPlanAdapter();
        assertThrows(IllegalArgumentException.class, () -> adapter.adaptRefinement(parent, assessed, evidence));

        // The immutable edit-plan constructor must independently refuse the same geometry.
        var quality = assessed.quality();
        var withoutBlock = new FinalGeometryEvaluator.Result(quality.id(), FinalGeometryEvaluator.Disposition.APPLICABLE,
            List.of(), quality.totalLengthMeters(), quality.directlySupportedLengthMeters(),
            quality.worstUnsupportedSpanMeters(), 0, quality.bendPreservingRoughness());
        var bypassedAssessment = new ParentBackedComposer.Assessed(unhealed, withoutBlock, List.of());
        var refusal = assertThrows(IllegalArgumentException.class,
            () -> adapter.adaptRefinement(parent, bypassedAssessment, evidence));
        assertEquals(parent.root().request().geometryMode() == AlignmentMode.MOVE_EXISTING_NODES
                ? "Refinement materialization exceeds node displacement authority"
                : "Changed way segment leaves the authorized edit region", refusal.getMessage());
    }

    private static void assertPromotedChordCanGuideButCannotBePlanned(LegacyReviewOwner review,
            LegacyRefinementBootstrap.Root root, ParentTraceReference original, GeometryWorkContext work) throws Exception {
        var bound = new AtomicReference<RefinementOperationBinding>();
        SwingUtilities.invokeAndWait(() -> {
            var authority = root.authority();
            var stage = root.stage();
            var service = new LiveBPreviewService();
            try (var session = new RefinementSession(stage, authority.effectiveConfig(), authority.sourceIdentity(),
                    authority, RefinementLimits.defaults())) {
                var ordinary = session.begin(TrackerMode.CORRIDOR_AWARE);
                assertThrows(IllegalArgumentException.class, () -> service.capturePreciseRefinement(
                    review.dataSet(), review.selection(), session, authority, root.receipt(), stage, ordinary,
                    review::requireAuthorityCurrent, work));
                session.fail(ordinary, Outcome.CANCELLED);
                var ticket = session.begin(TrackerMode.CORRIDOR_AWARE, AlignmentMode.PRECISE_SHAPE);
                var ordinaryCopy = new OperationTicket(ticket.session(), ticket.sequence(), ticket.parent(),
                    ticket.choice(), ticket.engine(), ticket.mode());
                assertThrows(IllegalArgumentException.class, () -> service.capturePreciseRefinement(
                    review.dataSet(), review.selection(), session, authority, root.receipt(), stage, ordinaryCopy,
                    review::requireAuthorityCurrent, work));
                var copy = new OperationTicket(ticket.session(), ticket.sequence(), ticket.parent(), ticket.choice(),
                    ticket.engine(), ticket.mode(), ticket.kind(), ticket.smoothingInput(), true);
                assertEquals(ticket, copy);
                assertThrows(IllegalArgumentException.class, () -> service.capturePreciseRefinement(
                    review.dataSet(), review.selection(), session, authority, root.receipt(), stage, copy,
                    review::requireAuthorityCurrent, work));
                var stale = service.capturePreciseRefinement(review.dataSet(), review.selection(), session,
                    authority, root.receipt(), stage, ticket, review::requireAuthorityCurrent, work);
                try (var staleOwner = stale.owner()) {
                    session.fail(ticket, Outcome.CANCELLED);
                    assertThrows(IllegalArgumentException.class, () -> RefinementOperationBinding.switchToPrecise(
                        session, authority, stage, ticket, stale.value(), work));
                    assertThrows(IllegalArgumentException.class, () -> service.capturePreciseRefinement(
                        review.dataSet(), review.selection(), session, authority, root.receipt(), stage, ticket,
                        review::requireAuthorityCurrent, work));
                }
                var retry = session.begin(TrackerMode.CORRIDOR_AWARE, AlignmentMode.PRECISE_SHAPE);
                var capture = service.capturePreciseRefinement(review.dataSet(), review.selection(), session,
                    authority, root.receipt(), stage, retry, review::requireAuthorityCurrent, work);
                try (var owner = capture.owner()) {
                    assertThrows(IllegalArgumentException.class, () -> RefinementOperationBinding.switchToPrecise(
                        session, authority, stage, copy, capture.value(), work));
                    bound.set(RefinementOperationBinding.switchToPrecise(session, authority, stage, retry, capture.value(), work));
                }
            }
        });
        var binding = bound.get();
        var reference = new ParentReferenceBinder().bind(binding);
        assertEquals(original.points(), reference.points());
        assertEquals(reference.points().get(0), reference.points().get(reference.points().size() - 1));
        var before = binding.targetNetwork();
        var request = binding.targetRequest();
        var way = (DetachedWay) before.primitives().get(request.selectedWayKey());
        var frame = binding.receipt().specification().metricFrame();
        var proposed = new LinkedHashMap<>(before.primitives());
        for (int i = 1; i < way.nodeKeys().size() - 1; i++) {
            var node = (DetachedNode) before.primitives().get(way.nodeKeys().get(i));
            proposed.put(node.key(), new DetachedNode(node.key(), frame.toGeographic(reference.points().get(i)),
                node.tags(), false, true));
        }
        var after = new NetworkSnapshot(before.snapshotId() + "-outside-chord", SnapshotRole.PROPOSED_AFTER,
            before.datasetIdentity(), before.sourceGeneration(), before.closure(), proposed, before.incomingReferrerWatches());
        var finalPreview = way.nodeKeys().stream().map(key -> ((DetachedNode) proposed.get(key)).coordinate()).toList();
        var refusal = assertThrows(IllegalArgumentException.class, () -> new AlignmentEditPlan(way.key(),
            request.selectedRange(), before, after, frame, request.permissions(), request.settingsHash(), request.evidenceContentHash(),
            request.parameterHash(), "uncorrected-chord", Map.of(way.key(), finalPreview),
            new ValidationReport(ValidationReport.Disposition.APPLICABLE, List.of())));
        assertEquals("Changed way segment leaves the authorized edit region", refusal.getMessage());
    }

    private static void assertReadOnlySubdivisionCanCutOutsideChord(LegacyRefinementBootstrap.Root root, Candidate candidate) {
        var arcs = new ArrayList<>(candidate.correspondence());
        arcs.set(11, new ParentArc(11, 11, .5));
        var choice = new Candidate(candidate.id(), candidate.payload(), arcs, candidate.immutableIdentity(),
            candidate.nativeCandidateId(), candidate.sourcePalette());
        var reference = new ParentReferenceBinder().bind(root.authority(), root.stage().id(), choice);
        var outsideCut = reference.occurrencePosition(11);
        assertFalse(root.authority().network().closure().editRegion().contains(outsideCut));
        var interval = reference.slice(new OccurrenceRange(11, 13)).forOperation("outside-chord-subdivision");
        assertEquals(outsideCut, interval.points().get(0));
        assertSame(root.authority(), interval.root());
    }

    private static void assertSafeClosedApply(LegacyReviewOwner owner, LegacyRefinementBootstrap.Root root,
            AlignmentEditPlan edit, AlignmentMode mode) throws Exception {
        var region = root.authority().network().closure().editRegion();
        var frame = edit.metricFrame();
        var proposed = (DetachedWay) edit.after().primitives().get(edit.selectedWayKey());
        var points = proposed.nodeKeys().stream().map(key -> (DetachedNode) edit.after().primitives().get(key))
            .map(node -> frame.toMetric(node.coordinate())).toList();
        for (int i = 1; i < points.size(); i++) assertTrue(region.containsSegment(points.get(i - 1), points.get(i)));
        SwingUtilities.invokeAndWait(() -> {
            var way = owner.selection().way();
            var nodes = new ArrayList<>(way.getNodes());
            var coordinates = nodes.stream().map(Node::getCoor).toList();
            var validator = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.LiveNetworkSnapshotValidator(
                root.receipt(), edit, () -> edit.before().sourceGeneration());
            var command = new org.openstreetmap.josm.plugins.wayheatmaptracer.util.ApplyAlignmentEditPlanCommand(
                owner.dataSet(), edit, validator, "Apply selected-parent closed-way preview");
            assertTrue(command.executeCommand());
            var applied = new ArrayList<>(way.getNodes());
            var appliedCoordinates = applied.stream().map(Node::getCoor).toList();
            assertNotEquals(coordinates, appliedCoordinates);
            if (mode == AlignmentMode.MOVE_EXISTING_NODES) assertEquals(nodes, applied);
            assertSame(nodes.get(0), way.firstNode());
            assertSame(nodes.get(0), way.lastNode());
            assertEquals(coordinates.get(0), way.firstNode().getCoor());
            command.undoCommand();
            assertEquals(nodes, way.getNodes());
            assertEquals(coordinates, way.getNodes().stream().map(Node::getCoor).toList());
            assertTrue(command.executeCommand());
            assertEquals(applied, way.getNodes());
            assertEquals(appliedCoordinates, way.getNodes().stream().map(Node::getCoor).toList());
            command.undoCommand();
        });
    }

    @ParameterizedTest @EnumSource(AlignmentMode.class)
    void visibleBothModesBindOriginalFactsAndChosenParent(AlignmentMode mode) throws Exception {
        var epoch=new VisibleSourceEpoch();var decoder=new TileDecoderClassifier();
        try(var coordinator=new TileFetchCoordinator((r,c)->{fail("Smoothing must not fetch an image");return null;},new ManagedTileCache(temp,decoder),decoder,TileReliabilityPolicy.defaults())) {
            var review=new AtomicReference<LegacyReviewOwner>();var seed=new AtomicReference<LegacyRefinementBootstrap.Seed>();var ledger=AttemptMemoryLedger.production();
            try(var owner=ledger.rootOwner()) {
                var work=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,owner);
                SwingUtilities.invokeAndWait(()->{
                    var data=new DataSet();var selected=selection(data);var cfg=config(mode,false);var current=LegacyReviewOwner.begin(data,selected,cfg);review.set(current);
                    var points=selected.segmentNodes().stream().map(Node::getEastNorth).toList();var center=Projections.getProjectionByCode("EPSG:3857").latlon2eastNorth(new LatLon(50,14));
                    var image=new BufferedImage(600,600,BufferedImage.TYPE_INT_ARGB);for(int y=0;y<600;y++)for(int x=0;x<600;x++)image.setRGB(x,y,0xffffffff);
                    var candidate=new CenterlineCandidate("visible-lower",1,List.of(),List.of(),points,points,Map.of(),List.of(),1,CandidateEvidence.empty(),CandidateCleanupEvidence.empty(),List.of());
                    var shortDiagnostic=new CenterlineCandidate("short",0,List.of(),List.of(),List.of(),List.of(),Map.of(),List.of(),0,CandidateEvidence.empty(),CandidateCleanupEvidence.empty(),List.of());
                    var top=new CenterlineCandidate("visible-top",1,List.of(),List.of(),points,points,Map.of(),List.of(),1,CandidateEvidence.empty(),CandidateCleanupEvidence.empty(),List.of());
                    var result=new AlignmentResult(selected,image,List.of(shortDiagnostic,top,candidate),points,points,List.of(),null,null,List.of(new DetectorAttempt("hot","hot",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(shortDiagnostic.id(),top.id()),"",""),new DetectorAttempt("hot","hot-corridor",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(candidate.id()),"","")),List.of(candidate));
                    var metadata=new LegacyVisibleSource(center.east()-300,center.north()-300,center.east()+300,center.north()+300,6,3.86,OptionalDouble.empty(),"EPSG:3857",epoch.captureStable(),OptionalDouble.of(3.5),OptionalDouble.of(1.2));
                    current.captured(result,factualFrame(metadata,600,600,12,-18));current.select(candidate);seed.set(new LegacyRefinementBootstrap().capture(current,coordinator,work));
                });
                assertFalse(seed.get().originalSource().managed());
                assertThrows(IllegalStateException.class,seed.get()::receipt);
                var alien=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,owner);
                assertThrows(IllegalArgumentException.class,()->new LegacyRefinementBootstrap().complete(seed.get(),coordinator,alien));
                var root=new LegacyRefinementBootstrap().complete(seed.get(),coordinator,work);
                var actual=root.originalConversion().referenceTransform().toRasterCenter(new GeographicPoint(50,14));
                assertEquals(288,actual.x(),1e-6);assertEquals(282,actual.y(),1e-6);
                assertEquals(3.5,root.authority().request().permissions().ordinaryRadiusMeters());
                assertEquals(1.2,root.authority().request().configuredSampleStepMeters());
                var selected=root.stage().candidates().stream().filter(c->c.id().equals(root.stage().selected())).findFirst().orElseThrow();
                assertEquals("legacy-choice-2",selected.id().value());
                assertEquals(1,root.stage().candidates().size());
                assertEquals(1,selected.payload().result().applicableCandidates().size());
                assertSame(seed.get().facts().receipt(),root.receipt());
                assertSame(seed.get().facts().network(),root.authority().network());
                assertEquals(seed.get().facts().specification().selectedRange(),root.authority().request().selectedRange());
                assertEquals(seed.get().facts().specification().permissions(),root.authority().request().permissions());
                assertTrue(root.authority().frozenGeometryProof().isPresent());
                assertEquals("visible-lower",selected.nativeCandidateId());
                assertEquals(seed.get().original().candidates().get(2).finalPreviewPoints(),selected.payload().finalPreviewGeometry());
                assertEquals(mode,root.authority().request().geometryMode());
                assertEquals(5,selected.correspondence().size());
                assertEquals("hot-corridor",root.originalConversion().source().mapping());
                assertEquals(independentInput(seed.get().original().capturedHeatmap()),root.originalConversion().inputByteHash());
                var transform=(org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.SupportedInputRasterTransform.VisibleWebMercator)root.originalConversion().referenceTransform();
                var pixel=transform.toRasterCenter(new GeographicPoint(50,14));
                assertEquals(288,pixel.x(),1e-8);assertEquals(282,pixel.y(),1e-8);
                var compatibility=((LegacyRefinementBootstrap.VisibleOriginalSource)seed.get().originalSource()).metadata();
                var oldPixel=org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.SupportedInputRasterTransform.visibleWebMercator(compatibility.minimumEast(),compatibility.maximumNorth(),compatibility.projectionUnitsPerViewPixel(),6).toRasterCenter(new GeographicPoint(50,14));
                assertEquals(300,oldPixel.x(),1e-8);assertEquals(300,oldPixel.y(),1e-8);
                epoch.sourceChanged();assertThrows(IllegalStateException.class,()->seed.get().originalSource().requireCurrent(coordinator));
                SwingUtilities.invokeAndWait(()->assertFalse(review.get().dataSet().isModified()));
            }finally{if(review.get()!=null)SwingUtilities.invokeAndWait(review.get()::close);}
            assertEquals(0,ledger.currentBytes());
        }
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"copy","hash","root"})
    void visibleCancellationReleasesPreparationAndPreservesCallerOwner(String phase) throws Exception {
        var decoder=new TileDecoderClassifier();var review=new AtomicReference<LegacyReviewOwner>();var seed=new AtomicReference<LegacyRefinementBootstrap.Seed>();
        var checks=new AtomicInteger();var observed=new AtomicBoolean();var previousBoundary=new AtomicLong(-1);var workRef=new AtomicReference<GeometryWorkContext>();var ledger=AttemptMemoryLedger.production();
        try(var coordinator=new TileFetchCoordinator((r,c)->{fail("No acquisition");return null;},new ManagedTileCache(temp,decoder),decoder,TileReliabilityPolicy.defaults());var owner=ledger.rootOwner()) {
            var sentinel=new Object();owner.reserve(1024).adopt(sentinel);
            var work=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,()->{
                int n=checks.incrementAndGet();var current=workRef.get();if(current==null)return false;
                if(phase.equals("copy")||phase.equals("hash")) {
                    var counts=current.counters();long copied=counts.get(GeometryWorkContext.Kind.COPY),hashed=counts.get(GeometryWorkContext.Kind.HASH);
                    if(phase.equals("copy")?copied>0&&hashed==0:hashed>1024&&copied>0&&copied<360_000){observed.set(true);return true;}
                } else {
                    var counts=current.counters();long boundary=(counts.get(GeometryWorkContext.Kind.BIND)<<32)|counts.get(GeometryWorkContext.Kind.RESERVATION);
                    long previous=previousBoundary.getAndSet(boundary);
                    if(counts.get(GeometryWorkContext.Kind.MAP)>0&&boundary!=previous)
                        for(var frame:Thread.currentThread().getStackTrace())if(frame.getMethodName().equals("materializeSmoothingRoot")){observed.set(true);return true;}
                }
                return false;
            },owner);workRef.set(work);
            try {
                SwingUtilities.invokeAndWait(()->{
                    var data=new DataSet();var selected=selection(data);var current=LegacyReviewOwner.begin(data,selected,config(AlignmentMode.PRECISE_SHAPE,false));review.set(current);
                    var points=selected.segmentNodes().stream().map(Node::getEastNorth).toList();var center=Projections.getProjectionByCode("EPSG:3857").latlon2eastNorth(new LatLon(50,14));
                    var image=new BufferedImage(600,600,BufferedImage.TYPE_INT_ARGB);
                    var candidate=new CenterlineCandidate("visible",1,List.of(),List.of(),points,points,Map.of(),List.of(),1,CandidateEvidence.empty(),CandidateCleanupEvidence.empty(),List.of());
                    var result=new AlignmentResult(selected,image,List.of(candidate),points,points,List.of(),null,null,List.of(new DetectorAttempt("hot","hot",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(candidate.id()),"","")),List.of(candidate));
                    current.captured(result,factualFrame(new LegacyVisibleSource(center.east()-300,center.north()-300,center.east()+300,center.north()+300,6,3.86,OptionalDouble.empty(),"EPSG:3857",new VisibleSourceEpoch().captureStable(),OptionalDouble.of(3.5),OptionalDouble.of(1.2)),600,600,0,0));current.select(candidate);
                    seed.set(new LegacyRefinementBootstrap().capture(current,coordinator,work));
                });
                assertThrows(java.util.concurrent.CancellationException.class,()->new LegacyRefinementBootstrap().complete(seed.get(),coordinator,work));
                assertTrue(observed.get(),"Cancellation reached the requested phase: "+phase);assertEquals(1024,ledger.currentBytes());assertFalse(owner.isClosed());assertEquals(1024,owner.retainIfAbsent(sentinel).bytes());
                SwingUtilities.invokeAndWait(()->{review.get().requireLegacyAuthorityCurrent();assertSame(seed.get().original().candidates().get(0),review.get().selectedCandidate());});
            } finally {if(review.get()!=null)SwingUtilities.invokeAndWait(review.get()::close);}
        }
        assertEquals(0,ledger.currentBytes());
    }
    @Test void cancellationWhileFinalEdtValidationWaitsRefusesAndReleasesPreparation() throws Exception {
        var decoder=new TileDecoderClassifier();var ledger=AttemptMemoryLedger.production();var review=new AtomicReference<LegacyReviewOwner>();var seed=new AtomicReference<LegacyRefinementBootstrap.Seed>();
        var cancelled=new AtomicBoolean();var scheduled=new AtomicBoolean();var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var checks=new AtomicInteger();
        var workerFailure=new AtomicReference<Throwable>();var result=new AtomicReference<LegacyRefinementBootstrap.Root>();
        try(var coordinator=new TileFetchCoordinator((r,c)->{fail("No acquisition");return null;},new ManagedTileCache(temp,decoder),decoder,TileReliabilityPolicy.defaults());var owner=ledger.rootOwner()) {
            var sentinel=new Object();owner.reserve(1024).adopt(sentinel);
            var work=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,()->{
                if(!scheduled.get()&&checks.incrementAndGet()%128==0) {
                    for(var frame:Thread.currentThread().getStackTrace())if(frame.getMethodName().equals("materializeSmoothingRoot")&&scheduled.compareAndSet(false,true)) {
                        SwingUtilities.invokeLater(()->{entered.countDown();try {if(!release.await(30,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("EDT release timed out");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}});
                        try {if(!entered.await(30,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("EDT did not block");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}
                        break;
                    }
                }
                return cancelled.get();
            },owner);
            try {
                SwingUtilities.invokeAndWait(()->{
                    var data=new DataSet();var selected=selection(data);var current=LegacyReviewOwner.begin(data,selected,config(AlignmentMode.PRECISE_SHAPE,false));review.set(current);
                    var points=selected.segmentNodes().stream().map(Node::getEastNorth).toList();var center=Projections.getProjectionByCode("EPSG:3857").latlon2eastNorth(new LatLon(50,14));
                    var candidate=new CenterlineCandidate("visible",1,List.of(),List.of(),points,points,Map.of(),List.of(),1,CandidateEvidence.empty(),CandidateCleanupEvidence.empty(),List.of());
                    current.captured(new AlignmentResult(selected,new BufferedImage(600,600,BufferedImage.TYPE_INT_ARGB),List.of(candidate),points,points,List.of(),null,null,List.of(new DetectorAttempt("hot","hot",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(candidate.id()),"","")),List.of(candidate)),factualFrame(new LegacyVisibleSource(center.east()-300,center.north()-300,center.east()+300,center.north()+300,6,3.86,OptionalDouble.empty(),"EPSG:3857",new VisibleSourceEpoch().captureStable(),OptionalDouble.of(3.5),OptionalDouble.of(1.2)),600,600,0,0));current.select(candidate);
                    seed.set(new LegacyRefinementBootstrap().capture(current,coordinator,work));
                });
                var worker=new Thread(()->{try{result.set(new LegacyRefinementBootstrap().complete(seed.get(),coordinator,work));}catch(Throwable failure){workerFailure.set(failure);}},"unit1-final-validation-worker");
                worker.start();
                try {
                    assertTrue(entered.await(30,java.util.concurrent.TimeUnit.SECONDS),"Materialization must block EDT");
                    long deadline=System.nanoTime()+30_000_000_000L;boolean waiting=false;
                    while(System.nanoTime()<deadline&&!waiting&&worker.isAlive()) {
                        boolean guard=false,invoke=false;for(var frame:worker.getStackTrace()){guard|=frame.getMethodName().equals("requireReviewCurrentOnEdt");invoke|=frame.getMethodName().equals("invokeAndWait");}
                        waiting=guard&&invoke;Thread.yield();
                    }
                    assertTrue(waiting,"Worker must be queued at the final EDT validation");cancelled.set(true);
                } finally {release.countDown();worker.join(30000);}
                assertFalse(worker.isAlive());assertInstanceOf(java.util.concurrent.CancellationException.class,workerFailure.get());assertNull(result.get());
                assertEquals(1024,ledger.currentBytes());assertFalse(owner.isClosed());assertEquals(1024,owner.retainIfAbsent(sentinel).bytes());
                SwingUtilities.invokeAndWait(()->{review.get().requireLegacyAuthorityCurrent();assertSame(seed.get().original().candidates().get(0),review.get().selectedCandidate());});
            } finally {release.countDown();if(review.get()!=null)SwingUtilities.invokeAndWait(review.get()::close);}
        }
        assertEquals(0,ledger.currentBytes());
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"raster","radius","step","epoch","projection","mapping","aggregate","direct","actual-frame"})
    void visibleMissingFactsRefusesBeforeOptionalPixelsOrAuthority(String missing) throws Exception {
        var decoder=new TileDecoderClassifier();
        try(var coordinator=new TileFetchCoordinator((r,c)->{fail("Missing source facts must not acquire");return null;},new ManagedTileCache(temp,decoder),decoder,TileReliabilityPolicy.defaults());var owner=AttemptMemoryLedger.production().rootOwner()) {
            var reads=new AtomicInteger();var image=new BufferedImage(8,8,BufferedImage.TYPE_INT_ARGB){
                @Override public int[] getRGB(int x,int y,int width,int height,int[] values,int offset,int scan){reads.incrementAndGet();return super.getRGB(x,y,width,height,values,offset,scan);}
            };
            SwingUtilities.invokeAndWait(()->{
                var data=new DataSet();var selected=selection(data);var cfg=config(AlignmentMode.PRECISE_SHAPE,false,false,missing.equals("direct")?IntensitySamplingMode.DIRECT_ALPHA:IntensitySamplingMode.COLOR_MAPPING);var review=LegacyReviewOwner.begin(data,selected,cfg);
                try {
                    var points=selected.segmentNodes().stream().map(Node::getEastNorth).toList();var candidate=new CenterlineCandidate("historical-visible",1,List.of(),List.of(),points,points,Map.of(),List.of(),1,CandidateEvidence.empty(),CandidateCleanupEvidence.empty(),List.of());
                    var attempts=missing.equals("mapping")?List.of(new DetectorAttempt("hot","hot",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(candidate.id()),"",""),new DetectorAttempt("hot","hot-corridor",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(candidate.id()),"","")):
                        List.of(new DetectorAttempt("hot",missing.equals("aggregate")?"all-colors-combined":"hot-corridor",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(candidate.id()),"",""));
                    var result=new AlignmentResult(selected,missing.equals("raster")?null:image,List.of(candidate),points,points,List.of(),null,null,attempts,List.of(candidate));
                    var metadata=new LegacyVisibleSource(0,0,8,8,1,1,OptionalDouble.empty(),missing.equals("projection")?"EPSG:4326":"EPSG:3857",missing.equals("epoch")?null:new VisibleSourceEpoch().captureStable(),missing.equals("radius")?OptionalDouble.empty():OptionalDouble.of(3.5),missing.equals("step")?OptionalDouble.empty():OptionalDouble.of(1.2));
                    review.captured(result,metadata);review.select(candidate);
                    var work=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,owner);
                    var unavailable=assertThrows(LegacyRefinementBootstrap.SmoothingUnavailable.class,()->new LegacyRefinementBootstrap().capture(review,coordinator,work));
                    var reason=switch(missing) {
                        case "raster","aggregate" -> LegacyRefinementBootstrap.SmoothingUnavailableReason.ORIGINAL_SOURCE_UNAVAILABLE;
                        case "radius","step" -> LegacyRefinementBootstrap.SmoothingUnavailableReason.VISIBLE_SAMPLING_METADATA_UNAVAILABLE;
                        case "epoch" -> LegacyRefinementBootstrap.SmoothingUnavailableReason.VISIBLE_EPOCH_UNAVAILABLE;
                        case "projection" -> LegacyRefinementBootstrap.SmoothingUnavailableReason.VISIBLE_PROJECTION_TRANSFORM_UNAVAILABLE;
                        case "actual-frame" -> LegacyRefinementBootstrap.SmoothingUnavailableReason.VISIBLE_PAINTED_FRAME_UNAVAILABLE;
                        default -> LegacyRefinementBootstrap.SmoothingUnavailableReason.SOURCE_MAPPING_UNAVAILABLE;
                    };
                    assertEquals(reason,unavailable.reason());
                    assertEquals(0,reads.get());assertEquals(0,owner.currentBytes());assertFalse(data.isModified());
                    review.requireLegacyAuthorityCurrent();assertSame(candidate,review.selectedCandidate());assertEquals(List.of(candidate),result.applicableCandidates());
                }finally{review.close();}
            });
        }
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"visits","bytes"})
    void visibleLimitsConsumedAfterCaptureReleaseOnlyPreparation(String limit) throws Exception {
        var decoder=new TileDecoderClassifier();var ledger=AttemptMemoryLedger.production();var review=new AtomicReference<LegacyReviewOwner>();var seed=new AtomicReference<LegacyRefinementBootstrap.Seed>();
        try(var coordinator=new TileFetchCoordinator((r,c)->{fail("No acquisition");return null;},new ManagedTileCache(temp,decoder),decoder,TileReliabilityPolicy.defaults());var owner=ledger.rootOwner()) {
            var sentinel=new Object();owner.reserve(1024).adopt(sentinel);long maxVisits=2_000_000,maxBytes=64L*1024*1024;
            var work=new GeometryWorkContext(maxVisits,maxBytes,Long.MAX_VALUE,CancellationProbe.NONE,owner);
            try {
                SwingUtilities.invokeAndWait(()->{
                    var data=new DataSet();var selected=selection(data);var current=LegacyReviewOwner.begin(data,selected,config(AlignmentMode.PRECISE_SHAPE,false));review.set(current);
                    var points=selected.segmentNodes().stream().map(Node::getEastNorth).toList();var center=Projections.getProjectionByCode("EPSG:3857").latlon2eastNorth(new LatLon(50,14));
                    var candidate=new CenterlineCandidate("visible",1,List.of(),List.of(),points,points,Map.of(),List.of(),1,CandidateEvidence.empty(),CandidateCleanupEvidence.empty(),List.of());
                    current.captured(new AlignmentResult(selected,new BufferedImage(600,600,BufferedImage.TYPE_INT_ARGB),List.of(candidate),points,points,List.of(),null,null,List.of(new DetectorAttempt("hot","hot",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(candidate.id()),"","")),List.of(candidate)),factualFrame(new LegacyVisibleSource(center.east()-300,center.north()-300,center.east()+300,center.north()+300,6,3.86,OptionalDouble.empty(),"EPSG:3857",new VisibleSourceEpoch().captureStable(),OptionalDouble.of(3.5),OptionalDouble.of(1.2)),600,600,0,0));current.select(candidate);
                    seed.set(new LegacyRefinementBootstrap().capture(current,coordinator,work));
                });
                if(limit.equals("visits")) {
                    while(work.visits()<maxVisits)work.visit(GeometryWorkContext.Kind.BIND,Math.min(256,maxVisits-work.visits()));
                    assertThrows(GeometryWorkContext.LimitReached.class,()->new LegacyRefinementBootstrap().complete(seed.get(),coordinator,work));
                } else {
                    try(var occupied=work.reserve("test-caller-held-bytes",maxBytes-ledger.currentBytes())) {
                        assertThrows(AttemptMemoryLedger.ResourceLimitException.class,()->new LegacyRefinementBootstrap().complete(seed.get(),coordinator,work));
                    }
                }
                assertEquals(1024,ledger.currentBytes());assertFalse(owner.isClosed());assertEquals(1024,owner.retainIfAbsent(sentinel).bytes());
                SwingUtilities.invokeAndWait(()->{review.get().requireLegacyAuthorityCurrent();assertSame(seed.get().original().candidates().get(0),review.get().selectedCandidate());});
            }finally{if(review.get()!=null)SwingUtilities.invokeAndWait(review.get()::close);}
        }
        assertEquals(0,ledger.currentBytes());
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"visits","bytes","deadline"})
    void visibleWorkLimitsPreserveCallerOwnedSentinel(String limit) throws Exception {
        var decoder=new TileDecoderClassifier();var ledger=AttemptMemoryLedger.production();
        try(var coordinator=new TileFetchCoordinator((r,c)->{fail("No acquisition");return null;},new ManagedTileCache(temp,decoder),decoder,TileReliabilityPolicy.defaults());var owner=ledger.rootOwner()) {
            var sentinel=new Object();owner.reserve(1024).adopt(sentinel);
            SwingUtilities.invokeAndWait(()->{
                var data=new DataSet();var selected=selection(data);var review=LegacyReviewOwner.begin(data,selected,config(AlignmentMode.PRECISE_SHAPE,false));
                try {
                    var points=selected.segmentNodes().stream().map(Node::getEastNorth).toList();var image=new BufferedImage(8,8,BufferedImage.TYPE_INT_ARGB);
                    var candidate=new CenterlineCandidate("visible",1,List.of(),List.of(),points,points,Map.of(),List.of(),1,CandidateEvidence.empty(),CandidateCleanupEvidence.empty(),List.of());
                    review.captured(new AlignmentResult(selected,image,List.of(candidate),points,points,List.of(),null,null,List.of(new DetectorAttempt("hot","hot",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(candidate.id()),"","")),List.of(candidate)),factualFrame(new LegacyVisibleSource(0,0,8,8,1,1,OptionalDouble.empty(),"EPSG:3857",new VisibleSourceEpoch().captureStable(),OptionalDouble.of(3.5),OptionalDouble.of(1.2)),8,8,0,0));review.select(candidate);
                    var work=new GeometryWorkContext(limit.equals("visits")?2:8_000_000,limit.equals("bytes")?1024:AttemptMemoryLedger.MAX_BYTES,limit.equals("deadline")?0:Long.MAX_VALUE,CancellationProbe.NONE,owner);
                    if(limit.equals("bytes"))assertThrows(AttemptMemoryLedger.ResourceLimitException.class,()->new LegacyRefinementBootstrap().capture(review,coordinator,work));
                    else assertThrows(GeometryWorkContext.LimitReached.class,()->new LegacyRefinementBootstrap().capture(review,coordinator,work));
                    assertEquals(1024,ledger.currentBytes());assertFalse(owner.isClosed());assertEquals(1024,owner.retainIfAbsent(sentinel).bytes());review.requireLegacyAuthorityCurrent();
                } finally {review.close();}
            });
        }
        assertEquals(0,ledger.currentBytes());
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"settings","geometry","epoch"})
    void visibleKnownInvalidationIsStaleNotMissingCapability(String change) throws Exception {
        var decoder=new TileDecoderClassifier();var epoch=new VisibleSourceEpoch();var ledger=AttemptMemoryLedger.production();
        try(var coordinator=new TileFetchCoordinator((r,c)->{fail("No acquisition");return null;},new ManagedTileCache(temp,decoder),decoder,TileReliabilityPolicy.defaults());var owner=ledger.rootOwner()) {
            SwingUtilities.invokeAndWait(()->{
                var data=new DataSet();var selected=selection(data);var review=LegacyReviewOwner.begin(data,selected,config(AlignmentMode.PRECISE_SHAPE,false));
                try {
                    var points=selected.segmentNodes().stream().map(Node::getEastNorth).toList();var candidate=new CenterlineCandidate("visible",1,List.of(),List.of(),points,points,Map.of(),List.of(),1,CandidateEvidence.empty(),CandidateCleanupEvidence.empty(),List.of());
                    review.captured(new AlignmentResult(selected,new BufferedImage(8,8,BufferedImage.TYPE_INT_ARGB),List.of(candidate),points,points,List.of(),null,null,List.of(new DetectorAttempt("hot","hot",TrackerMode.LEGACY_V02,DetectorAttemptStatus.APPLICABLE,List.of(candidate.id()),"","")),List.of(candidate)),factualFrame(new LegacyVisibleSource(0,0,8,8,1,1,OptionalDouble.empty(),"EPSG:3857",epoch.captureStable(),OptionalDouble.of(3.5),OptionalDouble.of(1.2)),8,8,0,0));review.select(candidate);
                    if(change.equals("epoch"))epoch.sourceChanged();else if(change.equals("geometry"))selected.segmentNodes().get(2).setCoor(new LatLon(50.0001,14));else {String before=Config.getPref().get("wayheatmaptracer.activity","all");Config.getPref().put("wayheatmaptracer.activity","ride");Config.getPref().put("wayheatmaptracer.activity",before);}
                    var work=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,owner);
                    var failure=assertThrows(IllegalStateException.class,()->new LegacyRefinementBootstrap().capture(review,coordinator,work));
                    assertFalse(failure instanceof LegacyRefinementBootstrap.SmoothingUnavailable);assertEquals(0,ledger.currentBytes());
                } finally {review.close();if(change.equals("settings"))Config.getPref().put("wayheatmaptracer.activity",null);}
            });
        }
    }
    @ParameterizedTest @EnumSource(AlignmentMode.class)
    void managedContextOverloadRetainsOldChoiceAndOriginalSource(AlignmentMode mode) throws Exception {
        var calls=new AtomicInteger();var decoder=new TileDecoderClassifier();var review=new AtomicReference<LegacyReviewOwner>();
        var oldSeed=new AtomicReference<LegacyRefinementBootstrap.Seed>();var newSeed=new AtomicReference<LegacyRefinementBootstrap.Seed>();
        try(var coordinator=new TileFetchCoordinator((r,c)->{calls.incrementAndGet();return new TransportResponse(TileFetchStatus.SUCCESS_NETWORK,200,"image/png",ridge(r.address()),null,Duration.ZERO,"");},new ManagedTileCache(temp,decoder),decoder,TileReliabilityPolicy.defaults());var owner=AttemptMemoryLedger.production().rootOwner()) {
            var work=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,owner);
            try {
                SwingUtilities.invokeAndWait(()->{
                    var data=new DataSet();var selected=selection(data);var cfg=config(mode,true,true);var current=LegacyReviewOwner.begin(data,selected,cfg);review.set(current);
                    var receipt=new AtomicReference<TileHeatmapSampler.AcquisitionReceipt>();
                    var result=new AlignmentService(new TileHeatmapSampler(coordinator)).alignLegacyReviewed(selected,null,null,cfg,new AlignmentService.LegacyCaptureObserver(){public void managed(TileHeatmapSampler.AcquisitionReceipt actual){receipt.set(actual);}});
                    current.captured(result,null,receipt.get());
                    current.select(result.candidates().stream().filter(candidate->result.detectorAttempts().stream()
                            .anyMatch(attempt->attempt.sourcePalette().equals("hot")&&attempt.mappingName().equals("hot")
                                    &&attempt.candidateIds().contains(candidate.id()))).findFirst().orElseThrow());
                    assertEquals(0,work.visits());assertEquals(0,owner.currentBytes());
                    oldSeed.set(new LegacyRefinementBootstrap().capture(current,coordinator,owner));
                    newSeed.set(new LegacyRefinementBootstrap().capture(current,coordinator,work));
                    assertSame(receipt.get(),newSeed.get().receipt());assertTrue(newSeed.get().originalSource().managed());assertFalse(data.isModified());
                });
                int before=calls.get();var oldRoot=new LegacyRefinementBootstrap().complete(oldSeed.get(),coordinator,CancellationProbe.NONE);
                var newRoot=new LegacyRefinementBootstrap().complete(newSeed.get(),coordinator,work);
                assertEquals(before,calls.get());assertEquals(oldRoot.stage().selected(),newRoot.stage().selected());
                assertEquals(oldRoot.stage().candidates().stream().map(c->c.id().value()).toList(),newRoot.stage().candidates().stream().map(c->c.id().value()).toList());
                var oldCandidate=oldRoot.stage().candidates().stream().filter(c->c.id().equals(oldRoot.stage().selected())).findFirst().orElseThrow();
                var newCandidate=newRoot.stage().candidates().stream().filter(c->c.id().equals(newRoot.stage().selected())).findFirst().orElseThrow();
                assertEquals(oldCandidate.payload().finalPreviewGeometry(),newCandidate.payload().finalPreviewGeometry());
                assertEquals(independentInput(newSeed.get().original().tileMosaics().require(newSeed.get().factualSeed().selectedSource().palette()).image()),newRoot.originalConversion().inputByteHash());
                assertNull(oldRoot.originalConversion(),"This regression preserves the historical managed root without a smoothing descriptor");
                assertNull(oldSeed.get().factualSeed());var authority=oldRoot.authority();var request=authority.request();var frozen=authority.frozenGeometryProof().orElseThrow();
                var laterWork=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,owner);
                var later=new AtomicReference<LegacyRefinementBootstrap.SmoothingSeed>();
                SwingUtilities.invokeAndWait(()->later.set(new LegacyRefinementBootstrap().captureForSmoothingFromOriginal(review.get(),coordinator,laterWork,oldSeed.get())));
                assertSame(oldSeed.get().facts(),later.get().facts());assertSame(oldSeed.get().facts().network(),later.get().facts().network());assertSame(oldRoot.receipt(),later.get().facts().receipt());
                var bound=new LegacyRefinementBootstrap().completeForSmoothing(later.get(),coordinator,laterWork,oldRoot);
                assertSame(oldRoot,bound.root());assertSame(authority,bound.root().authority());assertSame(request,bound.root().authority().request());assertSame(frozen,bound.root().authority().frozenGeometryProof().orElseThrow());
                assertEquals(oldCandidate.nativeCandidateId(),bound.source().legacyDisposition().orElseThrow().nativeCandidateId());assertEquals(before,calls.get());
                var alternativeWork=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,owner);var alternative=new AtomicReference<LegacyRefinementBootstrap.SmoothingSeed>();
                SwingUtilities.invokeAndWait(()->{
                    var current=review.get();var selectedSource=later.get().selectedSource();var other=current.originalResult().candidates().stream().filter(candidate->candidate.finalPreviewPoints().size()>=2&&current.originalResult().detectorAttempts().stream().anyMatch(attempt->attempt.candidateIds().contains(candidate.id())&&(!attempt.mappingName().equals(selectedSource.mapping())||!attempt.sourcePalette().equals(selectedSource.palette())))).findFirst().orElseThrow();
                    current.select(other);alternative.set(new LegacyRefinementBootstrap().captureForSmoothingFromOriginal(current,coordinator,alternativeWork,oldSeed.get()));
                });
                assertSame(oldSeed.get().facts(),alternative.get().facts());assertNotEquals(later.get().selectedSource(),alternative.get().selectedSource());
                var alternateCandidate=new LegacyRefinementBootstrap().materializeLegacyChoice(
                        oldSeed.get(),alternative.get().selectedChoice(),owner);
                var alternateRoot=new LegacyRefinementBootstrap.Root(authority,
                        org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.Stage.root(
                                List.of(alternateCandidate),alternateCandidate.id()),oldRoot.receipt(),oldRoot.originalConversion());
                var alternativeBound=new LegacyRefinementBootstrap().completeForSmoothing(alternative.get(),coordinator,alternativeWork,alternateRoot);
                assertSame(alternateRoot,alternativeBound.root());assertSame(authority,alternativeBound.root().authority());
                assertEquals(alternative.get().selectedSource(),alternativeBound.source().source());assertEquals(before,calls.get());
                coordinator.updateActiveGeneration(new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(coordinator.activeGenerationValue()+1));
                assertThrows(IllegalStateException.class,alternativeBound.source()::requireCurrent);
                SwingUtilities.invokeAndWait(()->assertThrows(IllegalStateException.class,()->new LegacyRefinementBootstrap().captureForSmoothingFromOriginal(review.get(),coordinator,alternativeWork,oldSeed.get())));
                assertSame(request,oldRoot.authority().request());assertSame(frozen,oldRoot.authority().frozenGeometryProof().orElseThrow());
            }finally{if(review.get()!=null)SwingUtilities.invokeAndWait(review.get()::close);}
        }
    }
    private static byte[] ridge(ManagedTileAddress address) {
        try {var image=new BufferedImage(512,512,BufferedImage.TYPE_INT_ARGB);
            for(int y=0;y<512;y++){double world=(address.y()*512.+y+.5)/(512.*(1<<address.zoom()));double latitude=Math.toDegrees(Math.atan(Math.sinh(Math.PI*(1-2*world))));
                int value=(int)Math.round(250*Math.exp(-.5*Math.pow((latitude-50)*111195/2,2)));for(int x=0;x<512;x++)image.setRGB(x,y,value==0?0:0xff000000|value<<16|value<<8|value);}
            var bytes=new ByteArrayOutputStream();ImageIO.write(image,"png",bytes);return bytes.toByteArray();
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }
    private static String independentInput(BufferedImage image) throws Exception {
        var digest=java.security.MessageDigest.getInstance("SHA-256");
        try(var out=new java.io.DataOutputStream(new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(),digest))){for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++)out.writeInt(image.getRGB(x,y));}
        return HexFormat.of().formatHex(digest.digest());
    }
}
