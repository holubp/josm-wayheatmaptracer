package org.openstreetmap.josm.plugins.wayheatmaptracer.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import javax.swing.SwingUtilities;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JScrollPane;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

import org.openstreetmap.josm.plugins.wayheatmaptracer.BenchmarkComparisonContract;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.AlignmentService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernSingleWayEditPlanAdapter;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernTracePipeline;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ImageSupportedLocalCleanup;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.LegacyRefinementWorkflow;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementAttemptDiagnostics;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.PreviewReviewState;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.ManualJunctionEligibility;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15ArchiveReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15ProductionBundleFactory;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentResult;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentSourceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupPreset;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoverySettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoveryPermissions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SelectionContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TracingSettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesisSet;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ValidationReport;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CandidateAssessment;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CenterlineCandidate;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CandidateGeometryCleanup;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.LocalMetricFrame;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ObservationOwnership;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesis;

import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CandidateEvidence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorCoverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.PreviewSessionController;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.ManagedModernPreviewSource;
import org.openstreetmap.josm.data.imagery.ImageryInfo;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.ManagedHeatmapLayer;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.IBaseDirectories;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;
/** Verifies action-level candidate selection before the modeless preview opens. */
class AlignWayActionTest {
    @Test
    void refinementProgressDistinguishesObservedShiftFromTheEditRadius() {
        var phase = RefinementAttemptDiagnostics.Phase.MATERIALIZATION;
        var snapshot = new LegacyRefinementWorkflow.LiveProgress(phase, OptionalLong.of(4096), OptionalLong.of(8000),
            2L << 20, 3L << 20, 256L << 20, OptionalLong.of(123),
            OptionalDouble.of(7), OptionalDouble.of(8.5), true, false);
        String displayed = AlignWayAction.formatRefinementProgress(snapshot, 3_500_000_000L);
        assertTrue(displayed.startsWith("Checking the proposed edit"));
        assertTrue(displayed.contains("Elapsed: 3 s"));
        assertTrue(displayed.contains("3 MiB session peak"));
        assertTrue(displayed.contains("Native transitions charged: 123"));
        assertTrue(displayed.contains("Original edit radius:"));
        assertTrue(displayed.contains("Largest trial node shift from the original:"));
        assertTrue(displayed.contains("A trial moved a node beyond the original edit radius."));

        var cancelling = new LegacyRefinementWorkflow.LiveProgress(phase, OptionalLong.empty(), OptionalLong.empty(),
            0, 0, 256L << 20, OptionalLong.empty(), OptionalDouble.of(7), OptionalDouble.empty(), false, true);
        String cancellingText = AlignWayAction.formatRefinementProgress(cancelling, 0);
        assertTrue(cancellingText.startsWith("Cancelling."));
        assertFalse(cancellingText.contains("Largest trial node shift"));
        assertFalse(cancellingText.contains("Native transitions"));
    }
    @Test
    void observingTheOrdinaryActionDoesNotSelectFrozenB() {
        String receiptKey = "wayheatmaptracer.benchmark.receipt";
        String intentKey = AlignWayAction.FROZEN_B_BENCHMARK_INTENT_PROPERTY;
        String oldReceipt = System.getProperty(receiptKey);
        String oldIntent = System.getProperty(intentKey);
        try {
            System.setProperty(receiptKey, "observer-only");
            System.clearProperty(intentKey);
            assertFalse(AlignWayAction.frozenBCaptureRequested());
            System.setProperty(intentKey, "current-production-preview");
            assertFalse(AlignWayAction.frozenBCaptureRequested());
            for (var contract : List.of(BenchmarkComparisonContract.STRICT, BenchmarkComparisonContract.RC10_APPROVED)) {
                System.setProperty(intentKey, contract.identity());
                assertTrue(AlignWayAction.frozenBCaptureRequested());
            }
        } finally {
            if (oldReceipt == null) System.clearProperty(receiptKey);
            else System.setProperty(receiptKey, oldReceipt);
            if (oldIntent == null) System.clearProperty(intentKey);
            else System.setProperty(intentKey, oldIntent);
        }
    }

    @Test
    void refinementApplyFailureDiagnosticsKeepBoundedSafeCauseAndBoundary() throws Exception {
        var method = AlignWayAction.class.getDeclaredMethod("recordRefinementApplyFailure", Throwable.class, boolean.class);
        method.setAccessible(true);
        var failure = new IllegalStateException("Cookie=synthetic-secret; coordinates=12,34",
            new IllegalArgumentException("signed-url=synthetic-secret"));
        failure.setStackTrace(new StackTraceElement[] {new StackTraceElement(
            "org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.AVeryLongNestedRefinementCommand$Guard",
            "lambda$validateCurrentSourceBeforeApply$123", "Private.java", 456)});
        failure.getCause().setStackTrace(new StackTraceElement[] {new StackTraceElement(
            "external.PrivateCookie", "synthetic-secret", "Private.java", 789)});
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.begin();
        try {
            method.invoke(null, failure, true);
            var values = org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.snapshot();
            assertEquals(1L, values.get("apply.refinementFailure.phase.COMMAND"));
            assertEquals(1L, values.get("apply.refinementFailure.cause0.IllegalState"));
            assertEquals(1L, values.get("apply.refinementFailure.cause1.IllegalArgument"));
            assertEquals(456L, values.get("apply.refinementFailure.line0"));
            assertTrue(values.keySet().stream().anyMatch(key -> key.startsWith("apply.refinementFailure.class0.AVeryLongNested")));
            assertTrue(values.keySet().stream().anyMatch(key -> key.startsWith("apply.refinementFailure.method0.lambda.validate")));
            assertEquals(1L, values.get("apply.refinementFailure.class1.unavailable"));
            assertTrue(values.keySet().stream().allMatch(key -> key.matches("[A-Za-z][A-Za-z0-9.]{0,80}")));
            assertFalse(values.toString().contains("synthetic-secret"));
            assertFalse(values.toString().contains("coordinates"));
        } finally {
            org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.end();
        }
    }

    @Test
    void obsoleteExperimentalFactoriesRefuseBeforeCreatingLiveActions() throws Exception {
        var content = org.openstreetmap.josm.gui.MainApplication.class.getDeclaredField("contentPanePrivate");
        content.setAccessible(true);
        Object previousContent = content.get(null);
        content.set(null, new javax.swing.JPanel());
        var session = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.PreviewSessionController<
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService.Computed>(Runnable::run);
        int checked = 0;
        try {
            for (var method : AlignWayAction.class.getDeclaredMethods()) {
                if (!method.getName().startsWith("experimental") || !method.getName().endsWith("Preview")) continue;
                checked++;
                Object[] args = method.getParameterCount() == 0 ? new Object[0] : new Object[] {session};
                try {
                    Object result = method.invoke(null, args);
                    if (result instanceof AlignWayAction action) action.destroy();
                    org.junit.jupiter.api.Assertions.fail("Factory created a standalone live action: " + method.getName());
                } catch (java.lang.reflect.InvocationTargetException exception) {
                    assertTrue(exception.getCause() instanceof UnsupportedOperationException);
                }
            }
            assertEquals(12, checked);
        } finally {
            session.close();
            content.set(null, previousContent);
        }
    }
    @Test
    void intervalRouteLabelsKeepTypedBeforeAfterAcrossSourceRebuild() throws Exception {
        List<ModernTracePipeline.Route> paired=smoothingLabelRoutes();
        List<ModernTracePipeline.Route> nativeOnly=List.of(paired.get(1));
        SwingUtilities.invokeAndWait(()->{
            var firstInterval=new javax.swing.JComboBox<String>();
            var secondInterval=new javax.swing.JComboBox<String>();
            AlignWayAction.populateIntervalRouteChoices(firstInterval,paired);
            AlignWayAction.populateIntervalRouteChoices(secondInterval,nativeOnly);
            assertEquals(2,firstInterval.getItemCount());
            assertEquals("Route 1 (recommended) — After smoothing",firstInterval.getItemAt(0));
            assertEquals("Route 2 — Before smoothing",firstInterval.getItemAt(1));
            assertEquals("Route 1 (recommended)",secondInterval.getItemAt(0));
            firstInterval.setSelectedIndex(1);
            // A source change rebuilds the same controls with that source's actual routes.
            AlignWayAction.populateIntervalRouteChoices(firstInterval,nativeOnly);
            AlignWayAction.populateIntervalRouteChoices(secondInterval,paired);
            assertEquals(1,firstInterval.getItemCount());
            assertEquals("Route 1 (recommended)",firstInterval.getItemAt(0));
            assertEquals(0,firstInterval.getSelectedIndex());
            assertEquals("Route 1 (recommended) — After smoothing",secondInterval.getItemAt(0));
            assertEquals("Route 2 — Before smoothing",secondInterval.getItemAt(1));
            AlignWayAction.populateIntervalRouteChoices(firstInterval,List.of());
            assertEquals("No production route",firstInterval.getItemAt(0));assertFalse(firstInterval.isEnabled());
        });
    }

    private static List<ModernTracePipeline.Route> smoothingLabelRoutes() {
        var points=List.of(new MetricPoint(0,0),new MetricPoint(1,.1),new MetricPoint(2,0));
        var raw=new TraceHypothesis("label-parent","branch",points,
                java.util.Collections.nCopies(3,ObservationOwnership.DIRECT_TWO_SIDED),1,.5,Map.of());
        List<ModernTracePipeline.Route> routes=new java.util.ArrayList<>();
        for(boolean child:List.of(false,true)) {
            String id=child?"label-child":raw.id();
            var geometry=child?List.of(points.get(0),new MetricPoint(1,.05),points.get(2)):points;
            var ids=java.util.stream.IntStream.range(0,3)
                    .mapToObj(i->(FinalRoutePointId)new FinalRoutePointId.GeneratedCandidatePoint(id,i)).toList();
            var assignments=new java.util.LinkedHashMap<FinalRoutePointId,MetricPoint>();
            var ownership=new java.util.LinkedHashMap<FinalRoutePointId,ObservationOwnership>();
            for(int i=0;i<3;i++){assignments.put(ids.get(i),geometry.get(i));ownership.put(ids.get(i),raw.support().get(i));}
            routes.add(new ModernTracePipeline.Route(raw,new TraceHypothesis(id,raw.branchSignature(),geometry,raw.support(),
                    raw.objective(),raw.posteriorProbability(),Map.of()),ids,assignments,ownership,
                    new FinalGeometryEvaluator.Result(id,child?FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED:
                        FinalGeometryEvaluator.Disposition.APPLICABLE,List.of(),2,2,0,.1,.1),
                    child?ImageSupportedLocalCleanup.Status.CLEANED:ImageSupportedLocalCleanup.Status.SKIPPED,child,
                    child?new ModernTracePipeline.RouteLineage(raw.id(),ModernTracePipeline.RouteVariant.LONG_SCALE_SMOOTHED,
                        Map.of(0,0,1,1,2,2)):ModernTracePipeline.RouteLineage.base(raw.id())));
        }
        return new ModernTracePipeline.Result(new TraceHypothesisSet(TrackerMode.CORRIDOR_AWARE,List.of(raw),
                TraceHypothesisSet.Status.COMPLETE,false,3,2,"native"),List.of(routes.get(1),routes.get(0))).routes();
    }

    @Test
    void sequentialHybridMoveNodesIsRejectedBeforeSourceWork() {
        ManagedHeatmapConfig hybrid = configuredCorridor()
                .withTrackerMode(TrackerMode.fromPreference("LEGACY_THEN_B"))
                .withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> AlignWayAction.effectiveConfig(hybrid, null, null));
        assertEquals("Hybrid requires Precise Shape. Select Precise Shape or another tracing method.",
                failure.getMessage());
        assertEquals(AlignmentMode.PRECISE_SHAPE,
                AlignWayAction.effectiveConfig(hybrid, AlignmentMode.PRECISE_SHAPE, null).alignmentMode());
    }

    @BeforeAll
    static void configureJosm() {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @Test
    void noRouteFromManualJunctionShowsInstructionWhileOrdinaryNoRouteKeepsItsReason(
            @TempDir Path directory)
            throws Exception {
        DataSet dataSet = new DataSet();
        Node start = loadedNode(101, 0.0, -40.0);
        Node junction = loadedNode(102, 0.0, 0.0);
        Node north = loadedNode(103, 40.0, 0.0);
        Node south = loadedNode(104, -40.0, 0.0);
        Way selected = loadedWay(110, start, junction);
        Way receiver = loadedWay(111, south, junction, north);
        selected.put("highway", "path");
        receiver.put("highway", "path");
        selected.setModified(false);
        receiver.setModified(false);
        for (Node node : List.of(start, junction, north, south)) dataSet.addPrimitive(node);
        dataSet.addPrimitive(selected);
        dataSet.addPrimitive(receiver);
        Relation route = new Relation();
        route.setMembers(List.of(new RelationMember("", receiver)));
        route.setOsmId(112, 1);
        route.setModified(false);
        dataSet.addPrimitive(route);
        SelectionContext selection = new SelectionContext(selected, 0, 1,
                List.of(start, junction), Set.of(start, junction));
        int[] pixels = new int[1200 * 1200];
        java.util.Arrays.fill(pixels, 0xff000000);
        LiveBPreviewService.VisibleRaster raster = new LiveBPreviewService.VisibleRaster(
                1200, 1200, pixels, -100.0, -100.0, 100.0, 100.0, 1.0, 1.0,
                OptionalDouble.of(1.0), "visible-test", "EPSG:3857");
        AlignmentConfig config = new AlignmentConfig(configuredCorridor()
                .withTrackerMode(TrackerMode.PROBABILISTIC)
                .withAlignmentMode(AlignmentMode.PRECISE_SHAPE), GeometryCleanupConfig.disabled());
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.REATTACH, true);
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                dataSet, selection, raster, config, true, permissions));

        assertTrue(AlignWayAction.noPreviewableRouteMessage(captured[0], TrackerMode.PROBABILISTIC)
                .contains("Adjust this junction manually, then run alignment again"));
        LiveBPreviewService.Computed computed = new LiveBPreviewService().compute(
                captured[0], CancellationProbe.NONE);
        assertTrue(computed.pipeline().routes().isEmpty());
        AlignWayAction.recordModernDiagnostics(computed, "blocked", 0, null, false, false,
                "manual-no-route");
        Path diagnostic = directory.resolve("manual-no-route.zip");
        DiagnosticsRegistry.writeLatest(diagnostic.toFile());
        String status = new String(Format15ArchiveReader.read(diagnostic)
                .artifact("attempt-status.json").orElseThrow().bytes(), StandardCharsets.UTF_8);
        assertTrue(status.contains("\"status\":\"blocked\""));
        assertTrue(status.contains("\"manualJunctionReason\":\"PARTICIPATING_RELATION\""));
        var noRouteArchive = Format15ArchiveReader.read(diagnostic);
        assertTrue(noRouteArchive.artifact("failure-summary.json").isPresent(),
                "A computed no-route failure must retain its phase and actual inference work");
        String noRouteSummary = new String(noRouteArchive.artifact("failure-summary.json")
                .orElseThrow().bytes(), StandardCharsets.UTF_8);
        assertTrue(noRouteSummary.contains("NO_PREVIEWABLE_ROUTE"));
        assertTrue(noRouteSummary.contains("\"scope\":\"SOURCE_RUN\""),
                "An empty selected detector is not proof that alternative detectors have no routes");
        assertTrue(noRouteSummary.contains("\"inferenceStatus\":\""
                + computed.pipeline().inference().status().name() + "\""));
        Map<String, Number> excessiveCounters = new java.util.HashMap<>();
        for (int i = 0; i < 129; i++) excessiveCounters.put("counter" + i, i);
        var cannotExport = new LiveBPreviewService.Computed(computed.captured(), computed.evidence(),
                computed.request(), computed.pipeline(), computed.options(), excessiveCounters);
        AlignWayAction.recordModernDiagnostics(cannotExport, "blocked", 0, null, false, false,
                "export-budget-fallback");
        Path fallbackFile = directory.resolve("export-budget-fallback.zip");
        DiagnosticsRegistry.writeLatest(fallbackFile.toFile());
        var fallback = Format15ArchiveReader.read(fallbackFile);
        String fallbackSummary = new String(fallback.artifact("failure-summary.json").orElseThrow().bytes(),
                StandardCharsets.UTF_8);
        assertTrue(fallbackSummary.contains("\"phase\":\"DIAGNOSTIC_EXPORT\""));
        assertTrue(fallbackSummary.contains("counter-budget"));
        assertTrue(fallbackSummary.contains("\"exceptionKind\":\"ILLEGAL_ARGUMENT\""));
        assertTrue(fallbackSummary.contains("\"boundary\":\"FULL_ROUTE_DIAGNOSTIC_BUNDLE\""));
        assertTrue(fallbackSummary.contains("\"evaluatedTransitions\":"
                + computed.pipeline().inference().evaluatedTransitions()));
        assertFalse(fallback.artifact("frozen-input.bin").isPresent());
        RecoveryPermissions fixed = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.FIXED, false);
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                dataSet, selection, raster, config, true, fixed));
        assertTrue(AlignWayAction.noPreviewableRouteMessage(captured[0], TrackerMode.PROBABILISTIC)
                .contains("no previewable final route"));
        dataSet.removePrimitive(route);
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                dataSet, selection, raster, config, true, permissions));
        assertTrue(AlignWayAction.noPreviewableRouteMessage(captured[0], TrackerMode.PROBABILISTIC)
                .contains("Adjust this junction manually, then run alignment again."));
        LiveBPreviewService.Computed simpleTNoRoute = new LiveBPreviewService().compute(
                captured[0], CancellationProbe.NONE);
        assertTrue(simpleTNoRoute.pipeline().routes().isEmpty());
        AlignWayAction.recordModernDiagnostics(simpleTNoRoute, "blocked", 0, null,
                false, false, "simple-t-dark-no-route");
        Path simpleDiagnostic = directory.resolve("simple-t-dark-no-route.zip");
        DiagnosticsRegistry.writeLatest(simpleDiagnostic.toFile());
        String simpleStatus = new String(Format15ArchiveReader.read(simpleDiagnostic)
                .artifact("attempt-status.json").orElseThrow().bytes(), StandardCharsets.UTF_8);
        assertTrue(simpleStatus.contains("\"status\":\"blocked\""));
        assertTrue(simpleStatus.contains(
                "\"manualJunctionReason\":\"MISSING_RECEIVER_EVIDENCE\""));
        dataSet.removePrimitive(receiver);
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                dataSet, selection, raster, config, true, permissions));
        assertTrue(AlignWayAction.noPreviewableRouteMessage(captured[0], TrackerMode.PROBABILISTIC)
                .contains("no previewable final route"));
    }

    @Test
    void resourceLimitedNoPreviewExplainsWorkLimitAndScopedRecoveryOptions() throws Exception {
        DataSet dataSet = new DataSet();
        Node start = loadedNode(301, 0.0, 0.0);
        Node end = loadedNode(302, 0.0, 80.0);
        Way selected = loadedWay(303, start, end);
        selected.put("highway", "path");
        selected.setModified(false);
        dataSet.addPrimitive(start);
        dataSet.addPrimitive(end);
        dataSet.addPrimitive(selected);
        SelectionContext selection = new SelectionContext(selected, 0, 1,
                List.of(start, end), Set.of(start, end));
        int[] pixels = new int[1200 * 1200];
        java.util.Arrays.fill(pixels, 0xff000000);
        LiveBPreviewService.VisibleRaster raster = new LiveBPreviewService.VisibleRaster(
                1200, 1200, pixels, -100.0, -100.0, 100.0, 100.0, 1.0, 1.0,
                OptionalDouble.of(1.0), "visible-test", "EPSG:3857");
        AlignmentConfig config = new AlignmentConfig(configuredCorridor()
                .withTrackerMode(TrackerMode.PROBABILISTIC)
                .withAlignmentMode(AlignmentMode.PRECISE_SHAPE), GeometryCleanupConfig.disabled());
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                dataSet, selection, raster, config, true));
        LiveBPreviewService.Computed capturedResult = new LiveBPreviewService().compute(
                captured[0], CancellationProbe.NONE);
        TraceHypothesisSet resourceLimited = new TraceHypothesisSet(TrackerMode.PROBABILISTIC,
                List.of(), TraceHypothesisSet.Status.RESOURCE_LIMIT, false, 0, 0,
                "weak-signal association work limit");
        LiveBPreviewService.Computed limitedResult = new LiveBPreviewService.Computed(
                capturedResult.captured(), capturedResult.evidence(), capturedResult.request(),
                new ModernTracePipeline.Result(resourceLimited, List.of()), capturedResult.options(),
                capturedResult.counters(), capturedResult.intervalBatch(),
                capturedResult.settingsResolutionJson(), List.of(new LiveBPreviewService.DetectorAttempt(
                        "blue", "selected-mapping-blue",
                        LiveBPreviewService.DetectorAttemptStatus.RESOURCE_LIMIT, null)),
                capturedResult.legacyB());

        String message = AlignWayAction.noPreviewableRouteMessage(limitedResult);

        assertTrue(message.contains(resourceLimited.explanation()),
                "The message must report the actual typed inference explanation: " + message);
        assertTrue(message.toLowerCase(java.util.Locale.ROOT).contains("shorter selected segment"),
                "The message must offer a shorter selection: " + message);
        assertTrue(message.contains("Search half-width"),
                "The message must identify the configured search width: " + message);
        assertTrue(message.toLowerCase(java.util.Locale.ROOT).contains("already aligned"),
                "The search-width suggestion must be scoped to already-aligned refinement: " + message);
        assertTrue(message.contains("blue") && message.contains("route availability is unknown"),
                "An uncompleted detector must not be described as having no route: " + message);
    }

    @Test
    void incompleteIncidentCaptureExportsTypedBlockedAttempt(@TempDir Path directory)
            throws Exception {
        String failure = "ManualJunctionCaptureException: INCOMPLETE_ARM: incomplete incident way. "
                + "Adjust this junction manually, then run alignment again.";
        var reason = AlignWayAction.manualCaptureReason(failure);
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .ManualJunctionEligibility.Reason.INCOMPLETE_ARM, reason);
        assertEquals(null, AlignWayAction.manualCaptureReason(
                "IllegalArgumentException: unrelated source capture failed"));
        AlignWayAction.recordModernUnavailable("blocked", "visible-layer",
                "incomplete-incident", reason);
        Path diagnostic = directory.resolve("incomplete-incident.zip");
        DiagnosticsRegistry.writeLatest(diagnostic.toFile());
        String status = new String(Format15ArchiveReader.read(diagnostic)
                .artifact("attempt-status.json").orElseThrow().bytes(), StandardCharsets.UTF_8);
        assertTrue(status.contains("\"status\":\"blocked\""));
        assertTrue(status.contains("\"manualJunctionReason\":\"INCOMPLETE_ARM\""));
    }

    @Test
    void incompleteRelationCaptureReasonExportsTypedBlockedAttempt(@TempDir Path directory)
            throws Exception {
        String failure = "ManualJunctionCaptureException: INCOMPLETE_CLOSURE: "
                + "incomplete relation member. Adjust this junction manually, then run alignment again.";
        var reason = AlignWayAction.manualCaptureReason(failure);
        assertEquals(ManualJunctionEligibility.Reason.INCOMPLETE_CLOSURE, reason);
        AlignWayAction.recordModernUnavailable("blocked", "visible-layer",
                "incomplete-relation", reason);
        Path diagnostic = directory.resolve("incomplete-relation.zip");
        DiagnosticsRegistry.writeLatest(diagnostic.toFile());
        String status = new String(Format15ArchiveReader.read(diagnostic)
                .artifact("attempt-status.json").orElseThrow().bytes(), StandardCharsets.UTF_8);
        assertTrue(status.contains("\"status\":\"blocked\""));
        assertTrue(status.contains("\"manualJunctionReason\":\"INCOMPLETE_CLOSURE\""));
    }

    private static Node loadedNode(long id, double northMeters, double eastMeters) {
        double degrees = 180.0 / Math.PI / 6_378_137.0;
        Node node = new Node(new LatLon(northMeters * degrees, eastMeters * degrees));
        node.setOsmId(id, 1);
        node.setModified(false);
        return node;
    }

    private static Way loadedWay(long id, Node... nodes) {
        Way way = new Way();
        way.setNodes(List.of(nodes));
        way.setOsmId(id, 1);
        way.setModified(false);
        return way;
    }

    @Test
    void managedRenderedCaptureCannotReachApplyWithoutAnAuthoritativePixelLease(@TempDir Path directory) {
        Config.setPreferencesInstance(new MemoryPreferences());
        Config.setBaseDirectoriesProvider(new IBaseDirectories() {
            @Override public java.io.File getPreferencesDirectory(boolean create) { return directory.toFile(); }
            @Override public java.io.File getUserDataDirectory(boolean create) { return directory.toFile(); }
            @Override public java.io.File getCacheDirectory(boolean create) { return directory.toFile(); }
        });
        ManagedHeatmapLayer layer = new ManagedHeatmapLayer(new ImageryInfo(
            "Test heatmap", "https://example.invalid/{zoom}/{x}/{y}.png", "tms"));
        try {
            LiveBPreviewService.VisibleRaster raster = new LiveBPreviewService.VisibleRaster(12, 12,
                new int[144], 0.0, 0.0, 2.0, 2.0, 1.0, 1.0, OptionalDouble.empty(),
                "test", "EPSG:3857");
            LiveBPreviewService.Captured captured = new LiveBPreviewService.Captured(raster,
                null, null, null, List.of(), List.of(), null, "hot", 1.0, 1.0,
                "settings", "parameters", GeometryCleanupConfig.disabled(),
                AlignmentMode.PRECISE_SHAPE, TrackerMode.CORRIDOR_AWARE, "EPSG:3857");

            IllegalStateException refusal = assertThrows(IllegalStateException.class,
                () -> AlignWayAction.requireSupportedApplySource(captured, layer));

            assertTrue(refusal.getMessage().contains("managed rendered"));
        } finally {
            layer.destroy();
        }
    }

    @Test
    void intervalApplyRequiresDirectManagedSourceUntilVisibleRevisionIsProved() {
        LiveBPreviewService.VisibleRaster visible = new LiveBPreviewService.VisibleRaster(
                12, 12, new int[144], 0.0, 0.0, 2.0, 2.0, 1.0, 1.0,
                OptionalDouble.empty(), "visible-test", "EPSG:3857");
        var direct = new ManagedModernPreviewSource.Raster(
                new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB),
                new boolean[] {true, true, true, true},
                org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence
                    .SupportedInputRasterTransform.webMercator(15, 0.0, 0.0, 2.0),
                "hot", 15, "managed-test", new org.openstreetmap.josm.plugins.wayheatmaptracer
                    .tile.ManagedTileGeneration(0L));
        LiveBPreviewService.Captured visibleCaptured = new LiveBPreviewService.Captured(
                visible, null, null, null, List.of(), List.of(), null, "hot", 1.0, 1.0,
                "settings", "parameters", GeometryCleanupConfig.disabled(),
                AlignmentMode.PRECISE_SHAPE, TrackerMode.CORRIDOR_AWARE, "EPSG:3857");
        LiveBPreviewService.Captured managedCaptured = new LiveBPreviewService.Captured(
                null, direct, null, null, List.of(), List.of(), null, "hot", 1.0, 1.0,
                "settings", "parameters", GeometryCleanupConfig.disabled(),
                AlignmentMode.PRECISE_SHAPE, TrackerMode.CORRIDOR_AWARE, "EPSG:3857");

        assertFalse(AlignWayAction.intervalApplySourceAvailable(visibleCaptured));
        assertTrue(AlignWayAction.intervalApplySourceAvailable(managedCaptured));
    }
    @Test
    void redoFailureUiUsesOnlyFixedRedactedText() throws Exception {
        java.util.concurrent.atomic.AtomicReference<String> shown = new java.util.concurrent.atomic.AtomicReference<>();
        AlignWayAction.redoFailureReporter(shown::set).accept("CloudFront-Signature=private-value");
        javax.swing.SwingUtilities.invokeAndWait(() -> { });

        assertTrue(shown.get().contains("Alignment Redo failed"));
        assertFalse(shown.get().contains("private-value"));
    }
    @Test
    void preCaptureFailureSupersedesPreviousExport(@TempDir Path directory) throws Exception {
        DiagnosticsRegistry.setLastModernBundle(Format15ProductionBundleFactory
            .createUnavailableLive("test", "applied", "visible-layer", "old-attempt"));
        String attemptIdentity = AlignWayAction.beginDiagnosticAttempt();
        AlignWayAction.recordModernUnavailable("failed", "unavailable", attemptIdentity);
        Path exported = directory.resolve("latest.zip");
        DiagnosticsRegistry.writeLatest(exported.toFile());
        String status = new String(Format15ArchiveReader.read(exported)
            .artifact("attempt-status.json").orElseThrow().bytes(), StandardCharsets.UTF_8);
        assertTrue(status.contains("\"status\":\"failed\""));
        assertFalse(status.contains("old-attempt"));
    }

    @Test
    void failedWorkerRetainsSafeReasonAndSnapshotForExportWithoutPublishingAStaleAttempt(@TempDir Path directory)
            throws Exception {
        var method = AlignWayAction.class.getDeclaredMethod("publishFailedWorkerIfCurrent",
                PreviewSessionController.class, PreviewSessionController.Owner.class,
                org.openstreetmap.josm.plugins.wayheatmaptracer.service.AlignmentJob.Attempt.class,
                String.class, String.class, java.util.function.Consumer.class);
        method.setAccessible(true);
        try (PreviewSessionController<LiveBPreviewService.Computed> session = new PreviewSessionController<>(Runnable::run)) {
            var owner = session.open(() -> { });
            var snapshot = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.AlignmentJob.AttemptSnapshot(
                    "captured-attempt", "managed-source", "settings", "content");
            session.start(owner, () -> snapshot, (frozen, cancellation) -> {
                throw new IllegalArgumentException("Valid scalar source must be normalized");
            }, attempt -> { throw new AssertionError("failed worker must never publish preview"); });
            for (int i = 0; i < 100 && !session.currentAttempt().state().terminal(); i++) Thread.sleep(10);
            var failed = session.currentAttempt();
            assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.service.AlignmentJob.State.FAILED, failed.state());
            AtomicInteger notices = new AtomicInteger();
            assertTrue((boolean) method.invoke(null, session, owner, failed, "managed-tiles", "failed-attempt",
                    (java.util.function.Consumer<String>) message -> {
                        assertTrue(message.contains("SCALAR_SOURCE_NOT_NORMALIZED")); notices.incrementAndGet();
                    }));
            Path exported = directory.resolve("worker-failure.zip"); DiagnosticsRegistry.writeLatest(exported.toFile());
            var archive = Format15ArchiveReader.read(exported);
            String failure = new String(archive.artifact("worker-failure.json").orElseThrow().bytes(), StandardCharsets.UTF_8);
            assertTrue(failure.contains("SCALAR_SOURCE_NOT_NORMALIZED"));
            assertTrue(failure.contains("\"phase\":\"INFERRING\""), failure);
            assertTrue(failure.contains("\"exceptionKind\":\"ILLEGAL_ARGUMENT\""), failure);
            assertTrue(failure.contains("\"firstPluginFrame\":\"AlignWayActionTest."), failure);
            assertTrue(failure.contains("\"applyAvailable\":false"));
            assertFalse(failure.contains("managed-source")); assertFalse(failure.contains("captured-attempt"));
            var next = session.open(() -> { });
            AlignWayAction.recordModernUnavailable("started", "visible-layer", "newer-attempt");
            assertFalse((boolean) method.invoke(null, session, owner, failed, "managed-tiles", "old-attempt",
                    (java.util.function.Consumer<String>) message -> notices.incrementAndGet()));
            assertTrue(session.isCurrent(next)); assertEquals(1, notices.get());
            DiagnosticsRegistry.writeLatest(exported.toFile());
            assertFalse(Format15ArchiveReader.read(exported).artifact("worker-failure.json").isPresent());
        }
    }

    @Test
    void workerFailureCodesNeverEchoArbitraryExceptionsOrSignedSourceText() {
        assertEquals("ALIGNMENT_WORKER_FAILURE", AlignWayAction.workerFailureCode(
                "IllegalArgumentException: https://example.invalid?Cookie=synthetic-secret&Signature=synthetic-secret"));
        assertEquals("RESOURCE_LIMIT", AlignWayAction.workerFailureCode("ResourceLimitException: budget"));
        assertEquals("SCALAR_SOURCE_NOT_NORMALIZED", AlignWayAction.workerFailureCode(
                "IllegalArgumentException: Valid scalar source must be normalized"));
        assertEquals("INCOMPLETE_RELATION_MEMBERS", AlignWayAction.workerFailureCode(
                "IllegalArgumentException: Required relation members are incomplete: private primitive identity"));
    }

    @Test
    void incompleteRequiredRelationHasExportableCaptureFailureWithoutInventingFrozenInput(@TempDir Path directory)
            throws Exception {
        var failure = new IllegalStateException("Required relation members are incomplete: "
                + "PrimitiveKey[type=RELATION, identityKind=OSM_UNIQUE, id=123456789]");
        AlignWayAction.recordCaptureFailure(failure, "managed-tiles", "synthetic-attempt");
        Path exported = directory.resolve("capture-failure.zip");
        DiagnosticsRegistry.writeLatest(exported.toFile());
        var archive = Format15ArchiveReader.read(exported);
        String summary = new String(archive.artifact("failure-summary.json").orElseThrow().bytes(),
                StandardCharsets.UTF_8);
        assertTrue(summary.contains("\"phase\":\"CAPTURE\""));
        assertTrue(summary.contains("INCOMPLETE_RELATION_MEMBERS"));
        assertFalse(summary.contains("123456789"));
        assertFalse(summary.contains("PrimitiveKey"));
        assertFalse(archive.artifact("frozen-input.bin").isPresent());
        assertFalse(archive.artifact("frozen-edit-plan.bin").isPresent());
        assertTrue(AlignWayAction.captureFailureMessage(failure).contains("Download the required relation members"));
        assertTrue(AlignWayAction.captureFailureMessage(failure).contains("Export Last Alignment Diagnostics"));
        assertFalse(AlignWayAction.captureFailureMessage(failure).contains("123456789"));
    }

    @Test
    void genericCaptureFailureExportsOnlyTypedFailureAndSafePluginFrame(@TempDir Path directory)
            throws Exception {
        var failure = new IllegalStateException("RESOURCE_LIMIT synthetic-private https://example.test/?cookie=synthetic");
        failure.setStackTrace(new StackTraceElement[] {
            new StackTraceElement("foreign.Failure", "method", "private-file", 1),
            new StackTraceElement("org.openstreetmap.josm.plugins.wayheatmaptracer.Invalid-Name", "api", "private-file", 2),
            new StackTraceElement("org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService",
                    "capture", "private-file", 33)
        });
        AlignWayAction.recordCaptureFailure(failure, "managed-tiles", "synthetic-attempt");
        Path exported = directory.resolve("capture-failure.zip");
        DiagnosticsRegistry.writeLatest(exported.toFile());
        var archive = Format15ArchiveReader.read(exported);
        var summary = jakarta.json.Json.createReader(new java.io.ByteArrayInputStream(
                archive.artifact("failure-summary.json").orElseThrow().bytes())).readObject();
        assertEquals("CAPTURE", summary.getString("phase"));
        assertEquals("ILLEGAL_STATE", summary.getString("exceptionKind"));
        assertEquals("LiveBPreviewService.capture:33", summary.getString("firstPluginFrame"));
        assertFalse("RESOURCE_LIMIT".equals(summary.getString("failureCode")));
        assertFalse(summary.toString().contains("synthetic-private"));
        assertFalse(summary.toString().contains("example.test"));
        assertFalse(summary.toString().contains("private-file"));
        assertFalse(summary.containsKey("inferenceStatus"));
    }

    @Test
    void staleWindowClosingCannotPublishCancellationOverNewerAttempt(@TempDir Path directory)
            throws Exception {
        PreviewSessionController<LiveBPreviewService.Computed> session =
            new PreviewSessionController<>(Runnable::run);
        var first = session.open(() -> { });
        var second = session.open(() -> { });
        AlignWayAction.recordModernUnavailable("started", "visible-layer", "newer-attempt");
        assertFalse(AlignWayAction.closeAndPublishIfCurrent(session, first,
            () -> AlignWayAction.recordModernUnavailable("cancelled", "visible-layer", "old-attempt")));
        Path newest = directory.resolve("newest.zip");
        DiagnosticsRegistry.writeLatest(newest.toFile());
        String status = new String(Format15ArchiveReader.read(newest)
            .artifact("attempt-status.json").orElseThrow().bytes(), StandardCharsets.UTF_8);
        assertTrue(status.contains("\"status\":\"started\""));
        assertTrue(session.isCurrent(second));
        assertTrue(AlignWayAction.closeAndPublishIfCurrent(session, second,
            () -> AlignWayAction.recordModernUnavailable("cancelled", "visible-layer", "newer-attempt")));
        assertFalse(session.isCurrent(second));
        session.close();
    }

    @Test
    void diagnosticBudgetFailureIsResolvedBeforePhysicalApply(@TempDir Path directory)
            throws Exception {
        AtomicInteger applied = new AtomicInteger();
        AlignWayAction.recordModernUnavailable("started", "visible-layer", "budget-attempt");
        assertThrows(IllegalArgumentException.class, () -> AlignWayAction.applyWithPreparedDiagnostics(
            () -> { throw new IllegalArgumentException("diagnostic budget"); },
            applied::incrementAndGet));
        assertEquals(0, applied.get());
        Path exported = directory.resolve("still-started.zip");
        DiagnosticsRegistry.writeLatest(exported.toFile());
        String status = new String(Format15ArchiveReader.read(exported)
            .artifact("attempt-status.json").orElseThrow().bytes(), StandardCharsets.UTF_8);
        assertTrue(status.contains("\"status\":\"started\""));
    }

    @Test
    void intervalReceiptUsesOnlyNumericManagedLineageAndHash() {
        String privateIdentity = "https://tiles.invalid/x?Cookie=private-secret";
        var direct = new ManagedModernPreviewSource.Raster(
                new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB),
                new boolean[] {true, true, true, true},
                org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence
                    .SupportedInputRasterTransform.webMercator(15, 0.0, 0.0, 2.0),
                "hot", 15, privateIdentity, new org.openstreetmap.josm.plugins.wayheatmaptracer
                    .tile.ManagedTileGeneration(41L));
        var captured = new LiveBPreviewService.Captured(null, direct, null, null,
                List.of(), List.of(), null, "hot", 1.0, 1.0, "settings", "parameters",
                GeometryCleanupConfig.disabled(), AlignmentMode.PRECISE_SHAPE,
                TrackerMode.CORRIDOR_AWARE, "EPSG:3857");

        var receipt = (Format15ProductionBundleFactory.ManagedTileSourceReceipt)
                AlignWayAction.intervalSourceReceipt(captured);

        assertEquals(41L, receipt.generation());
        assertEquals(15, receipt.zoom());
        assertEquals(64, receipt.sourceIdentityHash().length());
        assertFalse(receipt.sourceIdentityHash().contains(privateIdentity));
    }

    @Test
    void intervalAppliedArtifactPublishesOnlyAfterSuccessfulMutation(@TempDir Path directory)
            throws Exception {
        var prepared = new org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay
                .format15.Format15Bundle("build", "a".repeat(64), "b".repeat(64),
                    java.util.Map.of("interval-production.json",
                        org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
                            .Format15Artifact.text("interval-production.json",
                                "{\"status\":\"APPLIED_AFTER_REVIEW\",\"planIdentity\":\""
                                    + "c".repeat(64) + "\",\"appliedPlanIdentity\":\""
                                    + "c".repeat(64) + "\"}"),
                        "private/interval-composed-preview.json",
                        org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
                            .Format15Artifact.text("private/interval-composed-preview.json", "{}"),
                        "private/interval-point-provenance.json",
                        org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
                            .Format15Artifact.text("private/interval-point-provenance.json", "{}")));
        AlignWayAction.recordModernUnavailable("started", "managed-tiles", "current");
        assertThrows(IllegalStateException.class, () ->
            AlignWayAction.applyWithPreparedIntervalDiagnostics(() -> prepared,
                "c".repeat(64), () -> { throw new IllegalStateException("command failed"); },
                () -> true));
        Path failed = directory.resolve("failed.zip");
        DiagnosticsRegistry.writeLatest(failed.toFile());
        assertFalse(Format15ArchiveReader.read(failed).artifact("interval-production.json").isPresent());

        AtomicInteger staleApply = new AtomicInteger();
        assertThrows(IllegalStateException.class, () ->
            AlignWayAction.applyWithPreparedIntervalDiagnostics(() -> prepared,
                "c".repeat(64), staleApply::incrementAndGet, () -> false));
        assertEquals(0, staleApply.get());
        assertThrows(IllegalArgumentException.class, () ->
            AlignWayAction.applyWithPreparedIntervalDiagnostics(() -> prepared,
                "d".repeat(64), staleApply::incrementAndGet, () -> true));
        assertEquals(0, staleApply.get());

        AtomicInteger ownerChecks = new AtomicInteger();
        AlignWayAction.applyWithPreparedIntervalDiagnostics(() -> prepared,
            "c".repeat(64), staleApply::incrementAndGet,
            () -> ownerChecks.incrementAndGet() < 3);
        assertEquals(1, staleApply.get());
        Path superseded = directory.resolve("superseded.zip");
        DiagnosticsRegistry.writeLatest(superseded.toFile());
        assertFalse(Format15ArchiveReader.read(superseded)
                .artifact("interval-production.json").isPresent());

        AtomicInteger applied = new AtomicInteger();
        AlignWayAction.applyWithPreparedIntervalDiagnostics(() -> prepared,
            "c".repeat(64), applied::incrementAndGet, () -> true);
        assertEquals(1, applied.get());
        Path success = directory.resolve("applied.zip");
        DiagnosticsRegistry.writeLatest(success.toFile());
        assertTrue(Format15ArchiveReader.read(success).artifact("interval-production.json").isPresent());
    }

    @Test
    void intervalActionArtifactFollowsRouteSwitchAndNeverClaimsFullWayReplay(
            @TempDir Path directory) throws Exception {
        LiveBPreviewService.Computed computed = computedIntervalFixture();
        var state = new AlignWayAction.IntervalPreviewState(computed.intervalBatch());
        assertTrue(computed.intervalBatch().runs().get(0).routes().size() > 1);
        var first = AlignWayAction.createIntervalDiagnostics(computed, state,
                Format15ProductionBundleFactory.IntervalArtifactStatus.PREVIEW);
        String firstPreview = new String(first.artifact("private/interval-composed-preview.json")
                .bytes(), StandardCharsets.UTF_8);
        state.choose(0, 1);
        var switched = AlignWayAction.createIntervalDiagnostics(computed, state,
                Format15ProductionBundleFactory.IntervalArtifactStatus.PREVIEW);
        Path file = directory.resolve("switched.zip");
        org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
                .Format15BundleWriter.write(switched, file);
        var decoded = Format15ArchiveReader.read(file);
        String index = new String(decoded.artifact("interval-production.json").orElseThrow()
                .bytes(), StandardCharsets.UTF_8);
        String displayed = new String(decoded.artifact("private/interval-composed-preview.json")
                .orElseThrow().bytes(), StandardCharsets.UTF_8);

        assertTrue(index.contains("\"chosenRouteIndex\":1"));
        assertTrue(index.contains("\"revision\":null,\"zoom\":null"));
        assertTrue(index.contains("\"SCALAR_INFERENCE\":false"));
        assertTrue(index.contains("\"FULL_EDIT_PLAN\":false"));
        assertEquals(new String(switched.artifact("private/interval-composed-preview.json")
                .bytes(), StandardCharsets.UTF_8), displayed);
        assertFalse(firstPreview.equals(displayed));
        assertFalse(switched.artifactNames().contains("frozen-input.bin"));
        assertTrue(switched.artifactNames().contains("numerical-policy.json"));
        assertFalse(switched.artifactNames().contains("frozen-edit-plan.bin"));
        assertFalse(index.contains("stored-signature"));

        String planHash = state.assessment().plan().orElseThrow().canonicalHash();
        assertThrows(IllegalStateException.class, () -> AlignWayAction.createIntervalDiagnostics(
                computed, state, Format15ProductionBundleFactory.IntervalArtifactStatus.CONFIRMED));
        state.confirmReview();
        var confirmed = AlignWayAction.createIntervalDiagnostics(computed, state,
                Format15ProductionBundleFactory.IntervalArtifactStatus.CONFIRMED);
        String confirmedIndex = new String(confirmed.artifact("interval-production.json")
                .bytes(), StandardCharsets.UTF_8);
        assertTrue(confirmedIndex.contains("\"reviewedPlanIdentity\":\"" + planHash + "\""));
        var applied = AlignWayAction.createIntervalDiagnostics(computed, state,
                Format15ProductionBundleFactory.IntervalArtifactStatus.APPLIED_AFTER_REVIEW);
        String appliedIndex = new String(applied.artifact("interval-production.json")
                .bytes(), StandardCharsets.UTF_8);
        assertTrue(appliedIndex.contains("\"appliedPlanIdentity\":\"" + planHash + "\""));
        assertTrue(appliedIndex.contains("\"previewSha256\":"));
        var cancelled = AlignWayAction.createIntervalDiagnostics(computed, state,
                Format15ProductionBundleFactory.IntervalArtifactStatus.CANCELLED);
        String cancelledIndex = new String(cancelled.artifact("interval-production.json")
                .bytes(), StandardCharsets.UTF_8);
        assertTrue(cancelledIndex.contains("\"appliedPlanIdentity\":null"));
    }

    @Test
    void format15ResourceStatusUsesActualExportAdmissionRatherThanSubstringMatching() {
        var limit = assertThrows(IllegalArgumentException.class,
                () -> org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
                    .Format15Artifact.binary("large.bin", new byte[16 * 1024 * 1024 + 1]));
        assertEquals("resource-limited", AlignWayAction.format15ExportStatus(limit));
        assertEquals("failed", AlignWayAction.format15ExportStatus(
                new IllegalArgumentException("unrelated limit in an unrecognized exception")));
    }

    @Test
    void intervalExportFailureRetainsActualBatchWorkWithoutClaimingFullWayInference(@TempDir Path directory)
            throws Exception {
        var computed = computedIntervalFixture();
        var state = new AlignWayAction.IntervalPreviewState(computed.intervalBatch());
        var record = AlignWayAction.class.getDeclaredMethod("recordIntervalDiagnostics",
                LiveBPreviewService.Computed.class, AlignWayAction.IntervalPreviewState.class,
                Format15ProductionBundleFactory.IntervalArtifactStatus.class, String.class);
        record.setAccessible(true);
        // The real exporter refuses a confirmed artifact before the user confirms the plan.
        record.invoke(null, computed, state,
                Format15ProductionBundleFactory.IntervalArtifactStatus.CONFIRMED, "unconfirmed-export");
        Path file = directory.resolve("interval-export-failure.zip");
        DiagnosticsRegistry.writeLatest(file.toFile());
        var archive = Format15ArchiveReader.read(file);
        assertTrue(archive.artifact("failure-summary.json").isPresent());
        String summary = new String(archive.artifact("failure-summary.json").orElseThrow().bytes(),
                StandardCharsets.UTF_8);
        assertTrue(summary.contains("\"phase\":\"DIAGNOSTIC_EXPORT\""));
        assertTrue(summary.contains("\"scope\":\"INTERVAL_SOURCE_BATCH\""));
        assertTrue(summary.contains("\"exceptionKind\":\"ILLEGAL_STATE\""),summary);
        assertTrue(summary.contains("\"boundary\":\"INTERVAL_DIAGNOSTIC_BUNDLE\""));
        assertTrue(summary.matches("(?s).*\"firstPluginFrame\":\"[A-Za-z0-9_$.]+:[0-9]+\".*"), summary);
        assertTrue(summary.contains("\"impact\":\"EXPORT_ONLY\""), summary);
        assertTrue(summary.contains("\"intervalRuns\":" + computed.intervalBatch().runs().size()));
        assertTrue(summary.contains("\"intervalTransitions\":" + computed.intervalBatch().totalUsage().transitions()));
        assertFalse(summary.contains("\"inferenceStatus\":"), "There was no single full-way inference");
        assertFalse(archive.artifact("frozen-input.bin").isPresent());
        assertFalse(archive.artifact("frozen-edit-plan.bin").isPresent());
    }

    @Test
    void intervalPreviewCanSwitchFrozenSourceOwnersAndClearsReview() throws Exception {
        LiveBPreviewService.Computed nativeRun = computedIntervalFixture();
        var nativeBatch = nativeRun.intervalBatch();
        var alternativeOptions = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing
                .ModernTracePipeline.Options(nativeBatch.options().fieldName(),
                        nativeBatch.options().cleanup(), "selected-mapping-hot-corridor", 2);
        var alternativeBatch = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing
                .IntervalTraceBatch(nativeBatch.fullRequest(), nativeBatch.evidence(),
                        nativeBatch.network(), nativeBatch.partition(), nativeBatch.runs(),
                        alternativeOptions, nativeBatch.authoritySpecification());
        var alternative = LiveBPreviewService.Computed.partitioned(nativeRun.captured(),
                alternativeBatch, Map.of());
        var choices = nativeRun.withSourceAttempts(List.of(new LiveBPreviewService.DetectorAttempt(
                "hot-corridor", "selected-mapping-hot-corridor",
                LiveBPreviewService.DetectorAttemptStatus.PRODUCED, alternative)));

        var state = new AlignWayAction.IntervalPreviewState(choices);
        assertEquals(2, state.sourceRuns().size());
        assertSame(nativeBatch, state.batch());
        state.confirmReview();
        assertTrue(state.review().confirmed());
        state.chooseSource(1);
        assertSame(alternativeBatch, state.batch());
        assertFalse(state.review().confirmed());
        assertEquals(Map.of(), state.routeChoices());
        var diagnostic = AlignWayAction.createIntervalDiagnostics(choices, state,
                Format15ProductionBundleFactory.IntervalArtifactStatus.PREVIEW);
        assertTrue(diagnostic.artifactNames().contains("interval-production.json"));
        String sourceOwners = new String(diagnostic.artifact("source-choices.json").bytes(),
                StandardCharsets.UTF_8);
        assertTrue(sourceOwners.contains("\"selectedTier\":\"selected-mapping-hot-corridor\""));
        assertTrue(sourceOwners.contains("\"nativeTier\":\"selected-visible\""));
        assertTrue(sourceOwners.contains("\"evidenceHash\":\""
                + alternative.request().evidenceContentHash() + "\""));
    }

    @Test
    void optionalAggregateFailureHasSafeProminentWarningText() {
        var failure = new org.openstreetmap.josm.plugins.wayheatmaptracer.service
                .ManagedModernPreviewSource.AggregateFailure(15, "bluered",
                        org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus.AUTH_FAILURE);
        String warning = AlignWayAction.aggregateSourceWarning(failure);
        assertTrue(warning.contains("bluered"));
        assertTrue(warning.contains("15"));
        assertTrue(warning.contains("AUTH_FAILURE"));
        assertTrue(warning.contains("selected"));
    }

    private static LiveBPreviewService.Computed computedIntervalFixture() throws Exception {
        DataSet dataSet = new DataSet();
        double[] east = {-19, -14, -8, 0, 8, 14, 19};
        double[] north = {0, 0.2, 0.7, 1.0, 0.5, 0.1, 0};
        java.util.ArrayList<Node> nodes = new java.util.ArrayList<>();
        for (int i = 0; i < east.length; i++) {
            Node node = loadedNode(9100 + i, north[i], east[i]);
            nodes.add(node);
            dataSet.addPrimitive(node);
        }
        Way way = new Way();
        way.setNodes(nodes);
        way.setOsmId(9200, 1);
        way.setModified(false);
        dataSet.addPrimitive(way);
        SelectionContext selection = new SelectionContext(way, 1, 5, nodes.subList(1, 6),
                Set.of(nodes.get(1), nodes.get(5)));
        int width = 600;
        int[] pixels = new int[width * width];
        for (int y = 0; y < width; y++) {
            for (int x = 0; x < width; x++) {
                double one = (y - 296.0) / 6.0;
                double intensity = 0.02 + 0.80 * Math.exp(-0.5 * one * one / 1.44);
                if (x < width / 2) {
                    double other = (y - 270.0) / 6.0;
                    intensity = Math.max(intensity,
                            0.02 + 0.78 * Math.exp(-0.5 * other * other / 1.44));
                }
                int gray = (int) Math.round(255.0 * intensity);
                pixels[y * width + x] = 0xff000000 | gray << 16 | gray << 8 | gray;
            }
        }
        var raster = new LiveBPreviewService.VisibleRaster(width, width, pixels,
                -50.0, -50.0, 50.0, 50.0, 1.0, 1.0, OptionalDouble.of(1.0),
                "visible-test", "EPSG:3857");
        var config = new AlignmentConfig(configuredCorridor()
                .withAlignmentMode(AlignmentMode.PRECISE_SHAPE), GeometryCleanupConfig.disabled());
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(dataSet,
                selection, raster, config, true));
        var selected = (org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay)
                captured[0].network().primitives().get(captured[0].specification().selectedWayKey());
        var keys = selected.nodeKeys();
        var reason = ManualJunctionEligibility.Reason.AFFECTED_NODE_TAGGED;
        var endpoint1 = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .SelectedWayIntervalPartitioner.BoundaryConstraint(
                    org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                        .SelectedWayIntervalPartitioner.BoundaryKind.SELECTED_ENDPOINT,
                    1, keys.get(1), false, false, reason);
        var fixed = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .SelectedWayIntervalPartitioner.BoundaryConstraint(
                    org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                        .SelectedWayIntervalPartitioner.BoundaryKind.FIXED_ISLAND,
                    3, keys.get(3), false, false, reason);
        var endpoint5 = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .SelectedWayIntervalPartitioner.BoundaryConstraint(
                    org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                        .SelectedWayIntervalPartitioner.BoundaryKind.SELECTED_ENDPOINT,
                    5, keys.get(5), false, false, reason);
        var island = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .SelectedWayIntervalPartitioner.FixedIsland(
                    new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(3, 3),
                    List.of(keys.get(3)), Set.of(keys.get(3)), List.of(reason), fixed, fixed,
                    Set.of(), Set.of());
        var left = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .SelectedWayIntervalPartitioner.SlideInterval(
                    new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(1, 2),
                    keys.subList(1, 3), endpoint1, fixed);
        var right = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .SelectedWayIntervalPartitioner.SlideInterval(
                    new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(4, 5),
                    keys.subList(4, 6), fixed, endpoint5);
        var partition = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .SelectedWayIntervalPartitioner.Partition(
                    captured[0].specification().selectedWayKey(),
                    captured[0].specification().selectedRange(), List.of(island), List.of(left, right),
                    List.of(), Set.of(), captured[0].network().primitives(),
                    captured[0].network().incomingReferrerWatches(),
                    captured[0].network().datasetIdentity(), captured[0].network().sourceGeneration());
        var batch = service.computePartitioned(captured[0], partition, CancellationProbe.NONE);
        return new LiveBPreviewService.Computed(captured[0], batch.evidence(),
                batch.fullRequest(), null, batch.options(), java.util.Map.of(), batch);
    }

    @Test
    void modernAttemptStatusDistinguishesBlockedReviewAndResourceLimits() {
        assertEquals("preview-open", AlignWayAction.modernPreviewStatus(
            TraceHypothesisSet.Status.COMPLETE, ValidationReport.Disposition.APPLICABLE));
        assertEquals("review-required", AlignWayAction.modernPreviewStatus(
            TraceHypothesisSet.Status.COMPLETE, ValidationReport.Disposition.REVIEW_REQUIRED));
        assertEquals("blocked", AlignWayAction.modernPreviewStatus(
            TraceHypothesisSet.Status.NO_ROUTE, ValidationReport.Disposition.HARD_BLOCKED));
        assertEquals("resource-limited", AlignWayAction.modernPreviewStatus(
            TraceHypothesisSet.Status.RESOURCE_LIMIT, ValidationReport.Disposition.APPLICABLE));
    }

    @Test
    void benchmarkUsesDisplayedFinalRouteFromItsOwnSourceRunWithoutAnApplyPlan() {
        LocalMetricFrame firstFrame = benchmarkFrame(42.0, 19.0);
        LocalMetricFrame secondFrame = benchmarkFrame(43.0, 20.0);
        ModernTracePipeline.Route firstZero = benchmarkRoute("first-zero", 1.0, 2.0);
        ModernTracePipeline.Route firstOne = benchmarkRoute("first-one", 3.0, 4.0);
        ModernTracePipeline.Route secondZero = benchmarkRoute("second-zero", 5.0, 6.0);
        ModernTracePipeline.Route secondOne = benchmarkRoute("second-one", 7.0, 8.0);
        List<AlignWayAction.BenchmarkPreviewRoute> flattened = List.of(
                new AlignWayAction.BenchmarkPreviewRoute(firstZero, firstFrame),
                new AlignWayAction.BenchmarkPreviewRoute(firstOne, firstFrame),
                new AlignWayAction.BenchmarkPreviewRoute(secondZero, secondFrame),
                new AlignWayAction.BenchmarkPreviewRoute(secondOne, secondFrame));

        List<GeographicPoint> expected = secondOne.hypothesis().points().stream()
                .map(secondFrame::toGeographic).toList();
        List<GeographicPoint> observed = AlignWayAction.benchmarkDisplayedGeometry(
                flattened, 3, 3, null);
        assertEquals(expected, observed);
        assertFalse(observed.equals(secondOne.rawHypothesis().points().stream()
                .map(secondFrame::toGeographic).toList()));
        assertFalse(observed.equals(firstOne.hypothesis().points().stream()
                .map(firstFrame::toGeographic).toList()));
        assertFalse(observed.equals(secondZero.hypothesis().points().stream()
                .map(secondFrame::toGeographic).toList()));
        assertThrows(IllegalStateException.class, () -> AlignWayAction.benchmarkDisplayedGeometry(
                flattened, 3, 2, null), "selection change must not bind a different preview");
    }

    @Test
    void benchmarkUsesExactDisplayedPlanGeometryWhenAnApplyPlanExists() {
        LocalMetricFrame frame = benchmarkFrame(42.0, 19.0);
        ModernTracePipeline.Route route = benchmarkRoute("plan-route", 1.0, 2.0);
        List<GeographicPoint> planned = List.of(new GeographicPoint(42.0001, 19.0001),
                new GeographicPoint(42.0002, 19.0002));
        List<AlignWayAction.BenchmarkPreviewRoute> flattened = List.of(
                new AlignWayAction.BenchmarkPreviewRoute(route, frame));
        assertSame(planned, AlignWayAction.benchmarkDisplayedGeometry(flattened, 0, 0, planned));
        assertThrows(IllegalStateException.class, () -> AlignWayAction.benchmarkDisplayedGeometry(
                flattened, 0, 0, List.of(new GeographicPoint(42.0, 19.0))));
    }
    @Test
    void manualJunctionAssessmentBlocksApplicableRoutePresentationAndAttemptStatus() {
        var assessment = new ModernSingleWayEditPlanAdapter.Assessment(Optional.empty(),
                ModernSingleWayEditPlanAdapter.ApplyAvailability.MANUAL_JUNCTION,
                "Missing receiver evidence. Adjust this junction manually, then run alignment again.",
                ManualJunctionEligibility.Reason.MISSING_RECEIVER_EVIDENCE);
        ValidationReport.Disposition displayed = AlignWayAction.liveBDisplayedDisposition(
                FinalGeometryEvaluator.Disposition.APPLICABLE, assessment, null);
        assertEquals(ValidationReport.Disposition.HARD_BLOCKED, displayed);
        assertEquals("blocked", AlignWayAction.modernPreviewStatus(
                TraceHypothesisSet.Status.COMPLETE, displayed));
    }
    @Test
    void modernSourceIdentityHashesLayerNamesWithoutExportingSignedValues() {
        String first = AlignWayAction.safeLayerNameIdentity(
            "Heatmap?Signature=private-signature&Policy=private-policy");
        String second = AlignWayAction.safeLayerNameIdentity(
            "Heatmap?Signature=changed-signature&Policy=private-policy");
        assertTrue(first.matches("[0-9a-f]{64}"));
        assertFalse(first.contains("private"));
        assertFalse(first.equals(second));
    }

    @Test
    void previewFailureTextBoundsLongMessagesWithoutDiscardingThePrefix() {
        String suffix = "\u2026\n\nSee the JOSM log for full details.";
        String message = "failure-prefix " + "x".repeat(AlignWayAction.MAXIMUM_PREVIEW_FAILURE_CHARACTERS + 80);

        String displayed = AlignWayAction.previewFailureText(message);

        assertTrue(displayed.startsWith("failure-prefix "));
        assertTrue(displayed.endsWith(suffix));
        assertTrue(displayed.length() <= AlignWayAction.MAXIMUM_PREVIEW_FAILURE_CHARACTERS + suffix.length());
    }

    @Test
    void explicitAVisiblePreviewIsSessionLocalAndLeavesOrdinaryCorridorActionUnchanged() {
        ManagedHeatmapConfig configured = configuredCorridor();
        assertSame(configured, AlignWayAction.effectiveConfig(configured, null, null));
        ManagedHeatmapConfig preview = AlignWayAction.effectiveConfig(configured, null,
                TrackerMode.CORRIDOR_AWARE);
        assertEquals(TrackerMode.CORRIDOR_AWARE, preview.trackerMode());
        assertEquals(AlignmentMode.PRECISE_SHAPE, preview.alignmentMode());
        assertEquals(configured.keyPairId(), preview.keyPairId());
        ManagedHeatmapConfig previewB = AlignWayAction.effectiveConfig(configured, null,
                TrackerMode.PROBABILISTIC);
        assertEquals(TrackerMode.PROBABILISTIC, previewB.trackerMode());
        assertEquals(AlignmentMode.PRECISE_SHAPE, previewB.alignmentMode());
        assertEquals(configured.keyPairId(), previewB.keyPairId());

        AlignmentConfig persisted = new AlignmentConfig(configured, GeometryCleanupConfig.disabled());
        AlignmentConfig effective = new AlignmentConfig(preview, GeometryCleanupConfig.disabled());
        AlignmentConfig effectiveB = new AlignmentConfig(previewB, GeometryCleanupConfig.disabled());
        assertTrue(AlignWayAction.matchesLivePreviewSettings(persisted, effective, persisted,
                null, TrackerMode.CORRIDOR_AWARE));
        assertTrue(AlignWayAction.matchesLivePreviewSettings(persisted, effectiveB, persisted,
                null, TrackerMode.PROBABILISTIC));
        AlignmentConfig changedTracker = new AlignmentConfig(configured.withTrackerMode(
                TrackerMode.PROBABILISTIC), GeometryCleanupConfig.disabled());
        AlignmentConfig changedMode = new AlignmentConfig(configured.withAlignmentMode(
                AlignmentMode.PRECISE_SHAPE), GeometryCleanupConfig.disabled());
        assertFalse(AlignWayAction.matchesLivePreviewSettings(persisted, effective, changedTracker,
                null, TrackerMode.CORRIDOR_AWARE));
        assertFalse(AlignWayAction.matchesLivePreviewSettings(persisted, effective, changedMode,
                null, TrackerMode.CORRIDOR_AWARE));
    }

    @Test
    void explicitHybridPreviewConfigUsesTheSharedReadOnlyContract() {
        ManagedHeatmapConfig configured = configuredCorridor();
        ManagedHeatmapConfig preview = AlignWayAction.effectiveConfig(configured, null,
                TrackerMode.LEGACY_THEN_B);
        assertEquals(TrackerMode.LEGACY_THEN_B, preview.trackerMode());
        assertEquals(AlignmentMode.PRECISE_SHAPE, preview.alignmentMode());
        assertEquals(configured.keyPairId(), preview.keyPairId());
    }

    @Test
    void explicitDirectionalImagePreviewUsesTheSharedReadOnlyContract() {
        ManagedHeatmapConfig configured = configuredCorridor();
        ManagedHeatmapConfig preview = AlignWayAction.effectiveConfig(configured, null,
                TrackerMode.DIRECTIONAL_IMAGE);
        assertEquals(TrackerMode.DIRECTIONAL_IMAGE, preview.trackerMode());
        assertEquals(AlignmentMode.PRECISE_SHAPE, preview.alignmentMode());
        assertEquals(configured.keyPairId(), preview.keyPairId());
    }

    @Test
    void configurationPreflightKeepsBCleanupUnavailableWithoutBlockingACleanup() {
        ManagedHeatmapConfig precise = configuredCorridor().withAlignmentMode(AlignmentMode.PRECISE_SHAPE);
        AlignmentConfig disabled = new AlignmentConfig(precise, GeometryCleanupConfig.disabled());
        AlignmentConfig enabled = new AlignmentConfig(precise, GeometryCleanupPreset.BALANCED
                .apply(GeometryCleanupMode.REDUCE_POINTS_ONLY));
        LiveBPreviewService.VisibleRaster raster = new LiveBPreviewService.VisibleRaster(12, 12,
                new int[144], 0.0, 0.0, 2.0, 2.0, 1.0, 1.0, OptionalDouble.empty(), "test", "EPSG:3857");
        LiveBPreviewService.Captured captured = new LiveBPreviewService.Captured(raster, null, null, null,
                List.of(), List.of(), null, "hot", 1.0, 1.0, "settings", "parameters",
                GeometryCleanupConfig.disabled(), AlignmentMode.PRECISE_SHAPE,
                TrackerMode.PROBABILISTIC, "EPSG:3857");

        assertEquals(AlignWayAction.ModernApplyPreflight.READY,
                AlignWayAction.modernApplyPreflight(captured, disabled));
        assertEquals(AlignWayAction.ModernApplyPreflight.CLEANUP_UNAVAILABLE_FOR_ENGINE,
                AlignWayAction.modernApplyPreflight(captured, enabled));

        LiveBPreviewService.Captured engineA = new LiveBPreviewService.Captured(raster, null, null, null,
                List.of(), List.of(), null, "hot", 1.0, 1.0, "settings", "parameters",
                GeometryCleanupConfig.disabled(), AlignmentMode.PRECISE_SHAPE,
                TrackerMode.CORRIDOR_AWARE, "EPSG:3857");
        assertEquals(AlignWayAction.ModernApplyPreflight.READY,
                AlignWayAction.modernApplyPreflight(engineA, enabled));
    }

    @Test
    void ordinaryBRouteFreezesSupportedSettingsWithoutChangingRequestedPreferences() {
        ManagedHeatmapConfig saved = configuredCorridor().withTrackerMode(TrackerMode.PROBABILISTIC);
        saved = new ManagedHeatmapConfig(saved.keyPairId(), saved.policy(), saved.signature(),
                saved.sessionToken(), saved.activity(), saved.color(), saved.manualLayerName(),
                saved.layerRegex(), AlignmentMode.PRECISE_SHAPE, saved.trackerMode(),
                saved.verbose(), saved.debug(), saved.multiColorDetection(),
                saved.aggregateAllColorSchemes(), saved.showAggregateIntensityLayer(),
                saved.candidateRatingEnabled(), saved.parallelWayAwareness(),
                saved.allowUndownloadedAlignment(), saved.adjustJunctionNodes(), true,
                saved.crossSectionHalfWidthPx(), saved.crossSectionStepPx(),
                saved.simplifyTolerancePx(), saved.inferenceMode(), saved.inferenceZoom(),
                saved.validationZoom(), saved.searchHalfWidthMeters(), saved.sampleStepMeters(),
                saved.intensitySamplingMode(), saved.cacheBuster());
        for (GeometryCleanupPreset preset : List.of(GeometryCleanupPreset.CONSERVATIVE,
                GeometryCleanupPreset.BALANCED, GeometryCleanupPreset.STRONG,
                GeometryCleanupPreset.CUSTOM)) {
            AlignmentConfig requested = new AlignmentConfig(saved, preset.apply());
            TracingSettings tracing = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                    TrackerMode.PROBABILISTIC, RecoverySettings.defaults(7.01), false,
                    AlignmentSourceMode.MANAGED_TILES);
            AlignWayAction.OrdinaryRoute route = AlignWayAction.resolveOrdinaryRoute(tracing,
                    requested);
            AlignmentConfig effective = route.invocation().config();
            assertFalse(effective.heatmap().simplifyEnabled());
            assertTrue(effective.cleanup().isDisabled());
            assertEquals(preset, effective.cleanup().preset());
            assertTrue(requested.heatmap().simplifyEnabled());
            assertEquals(preset, requested.cleanup().preset());
        }
        ManagedHeatmapConfig savedA = saved.withTrackerMode(TrackerMode.CORRIDOR_AWARE)
                .withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES);
        AlignmentConfig persistedA = new AlignmentConfig(savedA,
                GeometryCleanupPreset.BALANCED.apply());
        TracingSettings tracingA = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                TrackerMode.CORRIDOR_AWARE, RecoverySettings.defaults(7.01), false,
                AlignmentSourceMode.MANAGED_TILES);
        assertEquals(persistedA.cleanup(), AlignWayAction.resolveOrdinaryRoute(tracingA,
                persistedA).invocation().config().cleanup());
        AlignmentConfig oneShotB = new AlignmentConfig(
                AlignWayAction.effectiveConfig(savedA, null, TrackerMode.PROBABILISTIC),
                persistedA.cleanup()).forEffectiveModernAttempt();
        assertEquals(AlignmentMode.PRECISE_SHAPE, oneShotB.heatmap().alignmentMode());
        assertTrue(oneShotB.cleanup().isDisabled());
        assertFalse(oneShotB.heatmap().simplifyEnabled());
        assertTrue(AlignWayAction.matchesLivePreviewSettings(persistedA, oneShotB,
                persistedA, null, TrackerMode.PROBABILISTIC));
        ManagedHeatmapConfig savedMove = saved.withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES);
        AlignmentConfig oneShotPrecise = new AlignmentConfig(
                AlignWayAction.effectiveConfig(savedMove, AlignmentMode.PRECISE_SHAPE, null),
                GeometryCleanupPreset.BALANCED.apply()).forEffectiveModernAttempt();
        assertEquals(AlignmentMode.PRECISE_SHAPE, oneShotPrecise.heatmap().alignmentMode());
        assertTrue(oneShotPrecise.cleanup().isDisabled());
        assertTrue(savedMove.simplifyEnabled());
        org.openstreetmap.josm.spi.preferences.IPreferences previousPreferences = Config.getPref();
        try {
            Config.setPreferencesInstance(new MemoryPreferences());
            Config.getPref().putBoolean("wayheatmaptracer.simplifyEnabled", true);
            ManagedHeatmapConfig legacyFresh = PluginPreferences.load()
                    .withTrackerMode(TrackerMode.PROBABILISTIC);
            assertTrue(legacyFresh.simplifyEnabled());
            AlignmentConfig legacyEffective = AlignWayAction.resolveOrdinaryRoute(
                    new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                            TrackerMode.PROBABILISTIC, RecoverySettings.defaults(7.01), false,
                            AlignmentSourceMode.VISIBLE_LAYER),
                    new AlignmentConfig(legacyFresh, GeometryCleanupConfig.disabled()))
                    .invocation().config();
            assertFalse(legacyEffective.heatmap().simplifyEnabled());
            assertTrue(Config.getPref().getBoolean("wayheatmaptracer.simplifyEnabled", false));
            PluginPreferences.save(saved);
            PluginPreferences.saveGeometryCleanup(GeometryCleanupPreset.STRONG.apply());
            ManagedHeatmapConfig loadedHeatmap = PluginPreferences.load();
            GeometryCleanupConfig loadedCleanup = PluginPreferences.loadGeometryCleanup();
            assertEquals(TrackerMode.PROBABILISTIC, loadedHeatmap.trackerMode());
            assertEquals(loadedHeatmap, PluginPreferences.load());
            assertEquals(loadedCleanup, PluginPreferences.loadGeometryCleanup());
            assertTrue(Config.getPref().getBoolean("wayheatmaptracer.simplifyEnabled", false));
        } finally {
            Config.setPreferencesInstance(previousPreferences);
        }
    }

    @Test
    void rejectedComputedPreviewRetainsItsFrozenEvidenceAndSafeFailure(@TempDir Path directory)
            throws Exception {
        var computed = new LiveBPreviewService().compute(computedIntervalFixture().captured(),
                CancellationProbe.NONE);
        assertFalse(computed.partitioned());
        assertFalse(computed.pipeline().routes().isEmpty());
        AlignWayAction.recordRejectedModernPreview(computed, "failed", "rejected-ordinary", null);
        Path exported = directory.resolve("rejected-ordinary.zip");
        DiagnosticsRegistry.writeLatest(exported.toFile());
        var archive = Format15ArchiveReader.read(exported);
        String summary = new String(archive.artifact("failure-summary.json").orElseThrow().bytes(),
                StandardCharsets.UTF_8);
        assertTrue(summary.contains("COMPUTED_PREVIEW_REJECTED"));
        assertTrue(summary.contains("\"finalRoutes\":" + computed.pipeline().routes().size()));
        assertTrue(archive.artifact("frozen-input.bin").isPresent());
        assertTrue(archive.artifact("final-route.json").isPresent());
        assertFalse(archive.artifact("frozen-edit-plan.bin").isPresent());
        String availability = new String(archive.artifact("plan-availability.json").orElseThrow().bytes(),
                StandardCharsets.UTF_8);
        assertTrue(availability.contains("\"status\":\"FAILED\""));
        assertTrue(availability.contains("ATTEMPT_FAILED"));

        Map<String, Number> excessiveCounters = new java.util.HashMap<>();
        for (int i = 0; i < 129; i++) excessiveCounters.put("counter" + i, i);
        var cannotExport = new LiveBPreviewService.Computed(computed.captured(), computed.evidence(),
                computed.request(), computed.pipeline(), computed.options(), excessiveCounters);
        AlignWayAction.recordRejectedModernPreview(cannotExport, "failed", "rejected-export-budget", null);
        DiagnosticsRegistry.writeLatest(exported.toFile());
        var fallback = Format15ArchiveReader.read(exported);
        String fallbackSummary = new String(fallback.artifact("failure-summary.json").orElseThrow().bytes(),
                StandardCharsets.UTF_8);
        assertTrue(fallbackSummary.contains("DIAGNOSTIC_EXPORT"));
        assertTrue(fallbackSummary.contains("counter-budget"));
        assertTrue(fallbackSummary.contains("\"finalRoutes\":" + computed.pipeline().routes().size()));
        assertFalse(fallback.artifact("frozen-edit-plan.bin").isPresent());
    }

    @Test
    void rejectedIntervalPreviewKeepsEvidenceAndCannotOverwriteNewerAttempt(@TempDir Path directory)
            throws Exception {
        LiveBPreviewService.Computed computed = computedIntervalFixture();
        try (PreviewSessionController<LiveBPreviewService.Computed> session =
                new PreviewSessionController<>(Runnable::run)) {
            var oldOwner = session.open(() -> { });
            var currentOwner = session.open(() -> { });
            AtomicInteger publications = new AtomicInteger();
            Runnable publish = () -> {
                AlignWayAction.recordRejectedModernPreview(computed, "failed", "rejected-preview", null);
                publications.incrementAndGet();
            };
            assertFalse(AlignWayAction.closeAndPublishIfCurrent(session, oldOwner, publish));
            assertEquals(0, publications.get());
            assertTrue(AlignWayAction.closeAndPublishIfCurrent(session, currentOwner, publish));
            Path exported = directory.resolve("rejected-computed.zip");
            DiagnosticsRegistry.writeLatest(exported.toFile());
            var archive = Format15ArchiveReader.read(exported);
            String summary = new String(archive.artifact("failure-summary.json").orElseThrow().bytes(),
                    StandardCharsets.UTF_8);
            assertTrue(summary.contains("\"phase\":\"PREVIEW_PUBLICATION\""));
            assertTrue(summary.contains("COMPUTED_PREVIEW_REJECTED"));
            assertTrue(summary.contains("\"intervalRuns\":2"));
            assertTrue(archive.artifact("private/interval-0-routes.json").isPresent());
            assertFalse(archive.artifact("frozen-edit-plan.bin").isPresent());
            String availability = new String(archive.artifact("plan-availability.json").orElseThrow().bytes(),
                    StandardCharsets.UTF_8);
            assertTrue(availability.contains("\"status\":\"FAILED\""));
            assertTrue(availability.contains("ATTEMPT_FAILED"));
        }
    }

    @Test
    void preciseRecoveryKeepsAttemptModeWhenOriginatingActionForcedMoveNodes() {
        for (AlignmentMode savedMode : AlignmentMode.values()) {
            AlignmentConfig persisted = new AlignmentConfig(configuredCorridor()
                    .withTrackerMode(TrackerMode.PROBABILISTIC).withAlignmentMode(savedMode),
                    GeometryCleanupConfig.disabled());
            TracingSettings tracing = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                    TrackerMode.PROBABILISTIC, RecoverySettings.defaults(7.01), false,
                    AlignmentSourceMode.MANAGED_TILES);
            AlignmentConfig precise = AlignWayAction.resolvePreciseRerun(tracing, persisted,
                    () -> "visible", () -> "legacy").route().invocation().config();
            assertTrue(AlignWayAction.matchesLivePreviewSettings(persisted, precise, persisted,
                    tracing, tracing, null),
                    "A computed Precise recovery owns its mode at publication and Apply");
            AlignmentConfig changed = new AlignmentConfig(persisted.heatmap()
                    .withAlignmentMode(savedMode == AlignmentMode.PRECISE_SHAPE
                            ? AlignmentMode.MOVE_EXISTING_NODES : AlignmentMode.PRECISE_SHAPE),
                    persisted.cleanup());
            assertFalse(AlignWayAction.matchesLivePreviewSettings(persisted, precise, changed,
                    tracing, tracing, null));
        }
    }

    @Test
    void preciseRecoveryNormalizesLegacyTrackerPreferenceToOrdinaryEngine() {
        AlignmentConfig persisted = new AlignmentConfig(configuredCorridor()
                .withTrackerMode(TrackerMode.CORRIDOR_AWARE), GeometryCleanupConfig.disabled());
        TracingSettings tracing = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                TrackerMode.PROBABILISTIC, RecoverySettings.defaults(7.01), false,
                AlignmentSourceMode.MANAGED_TILES);
        AlignmentConfig precise = AlignWayAction.resolvePreciseRerun(tracing, persisted,
                () -> "visible", () -> "legacy").route().invocation().config();
        assertEquals(TrackerMode.PROBABILISTIC, precise.heatmap().trackerMode());
        assertEquals(TrackerMode.CORRIDOR_AWARE, persisted.heatmap().trackerMode());
    }

    @Test
    void normalizedBPreviewStillMatchesUnchangedSavedSettings() {
        ManagedHeatmapConfig saved = configuredCorridor().withTrackerMode(TrackerMode.PROBABILISTIC);
        AlignmentConfig persisted = new AlignmentConfig(saved,
                GeometryCleanupPreset.BALANCED.apply());
        AlignmentConfig effective = persisted.forEffectiveModernAttempt();
        assertTrue(AlignWayAction.modernSettingsNotice(persisted, effective)
                .contains("cleanup"));
        TracingSettings tracing = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                TrackerMode.PROBABILISTIC, RecoverySettings.defaults(7.01), false,
                AlignmentSourceMode.MANAGED_TILES);
        assertTrue(AlignWayAction.matchesLivePreviewSettings(persisted, effective, persisted,
                tracing, tracing, null));
        AlignmentConfig changed = new AlignmentConfig(saved,
                GeometryCleanupPreset.STRONG.apply());
        assertFalse(AlignWayAction.matchesLivePreviewSettings(persisted, effective, changed,
                tracing, tracing, null));
    }

    @Test
    void configurationPreflightReturnsTypedSourceAndConfigurationReasons() {
        ManagedHeatmapConfig precise = configuredCorridor()
                .withAlignmentMode(AlignmentMode.PRECISE_SHAPE);
        LiveBPreviewService.VisibleRaster raster = new LiveBPreviewService.VisibleRaster(12, 12,
                new int[144], 0.0, 0.0, 2.0, 2.0, 1.0, 1.0,
                OptionalDouble.empty(), "test", "EPSG:3857");
        LiveBPreviewService.Captured captured = new LiveBPreviewService.Captured(raster, null,
                null, null, List.of(), List.of(), null, "hot", 1.0, 1.0,
                "settings", "parameters", GeometryCleanupConfig.disabled(),
                AlignmentMode.PRECISE_SHAPE, TrackerMode.CORRIDOR_AWARE, "EPSG:3857");
        ManagedHeatmapConfig directIntensity = new ManagedHeatmapConfig(
                precise.keyPairId(), precise.policy(), precise.signature(), precise.sessionToken(),
                precise.activity(), precise.color(), precise.manualLayerName(), precise.layerRegex(),
                precise.alignmentMode(), precise.trackerMode(), precise.verbose(), precise.debug(),
                true, true,
                precise.showAggregateIntensityLayer(), precise.candidateRatingEnabled(),
                precise.parallelWayAwareness(), precise.allowUndownloadedAlignment(),
                precise.adjustJunctionNodes(), precise.simplifyEnabled(),
                precise.crossSectionHalfWidthPx(), precise.crossSectionStepPx(),
                precise.simplifyTolerancePx(), precise.inferenceMode(), precise.inferenceZoom(),
                precise.validationZoom(), precise.searchHalfWidthMeters(),
                precise.sampleStepMeters(), IntensitySamplingMode.DIRECT_LUMINANCE,
                precise.cacheBuster());

        assertEquals(AlignWayAction.ModernApplyPreflight.SOURCE_LINEAGE_UNAVAILABLE,
                AlignWayAction.modernApplyPreflight(captured,
                        new AlignmentConfig(directIntensity, GeometryCleanupConfig.disabled())));
        var managed = new ManagedModernPreviewSource.Raster(
                new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB),
                new boolean[] {true, true, true, true},
                org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence
                    .SupportedInputRasterTransform.webMercator(15, 0.0, 0.0, 2.0),
                "hot", 15, "managed-direct", new org.openstreetmap.josm.plugins.wayheatmaptracer
                    .tile.ManagedTileGeneration(0L));
        LiveBPreviewService.Captured directCaptured = new LiveBPreviewService.Captured(null,
                managed, null, null, List.of(), List.of(), null, "hot", 1.0, 1.0,
                "settings", "parameters", GeometryCleanupConfig.disabled(),
                AlignmentMode.PRECISE_SHAPE, TrackerMode.CORRIDOR_AWARE, "EPSG:3857",
                null, null, IntensitySamplingMode.DIRECT_LUMINANCE);
        assertEquals(AlignWayAction.ModernApplyPreflight.READY,
                AlignWayAction.modernApplyPreflight(directCaptured,
                        new AlignmentConfig(directIntensity, GeometryCleanupConfig.disabled())));
        LiveBPreviewService.Captured wrongProjection = new LiveBPreviewService.Captured(raster,
                null, null, null, List.of(), List.of(), null, "hot", 1.0, 1.0,
                "settings", "parameters", GeometryCleanupConfig.disabled(),
                AlignmentMode.PRECISE_SHAPE, TrackerMode.CORRIDOR_AWARE, "EPSG:4326");
        assertEquals(AlignWayAction.ModernApplyPreflight.CONFIGURATION_UNSUPPORTED,
                AlignWayAction.modernApplyPreflight(wrongProjection,
                        new AlignmentConfig(precise, GeometryCleanupConfig.disabled())));
    }

    @Test
    void productionPreviewSummaryNamesAuthorityAndApplyState() {
        String summary = AlignWayAction.modernPreviewSummary("Corridor A", "visible layer",
                "REVIEW_REQUIRED", 2, List.of("AMBIGUOUS_BRANCH"), true,
                "review confirmed; Apply available");

        assertTrue(summary.contains("Engine: Corridor A"));
        assertTrue(summary.contains("Source: visible layer"));
        assertTrue(summary.contains("Disposition: REVIEW_REQUIRED"));
        assertTrue(summary.contains("Affected ways: 2"));
        assertTrue(summary.contains("Reasons: AMBIGUOUS_BRANCH"));
        assertTrue(summary.contains("Confirmation: confirmed"));
        assertTrue(summary.contains("Apply: review confirmed; Apply available"));
        assertFalse(summary.toLowerCase(java.util.Locale.ROOT).contains("experimental"));
    }

    @Test
    void finalReviewBoundsStayOnAnOffsetUsableMonitorAfterGrowing() {
        var usable = new java.awt.Rectangle(-800, 24, 800, 576);
        var owner = new java.awt.Rectangle(-700, 100, 760, 440);
        var bounds = AlignWayAction.reviewWindowBounds(owner, usable,
                new java.awt.Dimension(920, 760), new java.awt.Dimension(530, 400));
        assertEquals(usable, bounds);
        assertEquals(new java.awt.Rectangle(-576, 120, 512, 400),
                AlignWayAction.reviewWindowBounds(owner, usable,
                        new java.awt.Dimension(420, 210), new java.awt.Dimension(512, 400)));
    }

    @Test
    void longReviewActionsHaveTheirOwnRowAtLargerFonts() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var disconnect = new JButton("Disconnect selected way at shared nodes…");
            var apply = new JButton("Apply");
            var close = new JButton("Close preview");
            var confirm = new JButton("Confirm reviewed candidate");
            for (var button : List.of(disconnect, apply, close, confirm)) {
                button.setFont(button.getFont().deriveFont(18f));
            }
            var footer = AlignWayAction.reviewActions(List.of(apply, close), disconnect, confirm);
            footer.setSize(640, footer.getPreferredSize().height);
            footer.doLayout();
            apply.getParent().doLayout();
            assertTrue(disconnect.getWidth() >= disconnect.getPreferredSize().width);
            for (var button : List.of(apply, close, confirm)) {
                assertTrue(button.getWidth() >= button.getPreferredSize().width, button.getText());
            }
            assertTrue(confirm.getY() >= disconnect.getY() + disconnect.getHeight());
            assertEquals(disconnect.getWidth(), confirm.getWidth());
            assertTrue(apply.getParent().getY() >= disconnect.getY() + disconnect.getHeight());
        });
    }

    @Test
    void hundredsOfReasonsKeepButtonsReachable() {
        JTextArea summary = new JTextArea(String.join(", ", java.util.stream.IntStream.range(0, 250)
                .mapToObj(index -> "REASON_" + index + " × 1").toList()));
        summary.setLineWrap(true);
        summary.setWrapStyleWord(true);
        JButton apply = new JButton("Apply");
        JPanel footer = new JPanel();
        footer.add(apply);

        JPanel content = AlignWayAction.modernReviewContent(summary, footer);
        content.setSize(720, 380);
        content.doLayout();
        footer.setSize(content.getWidth(), footer.getPreferredSize().height);
        footer.doLayout();

        assertEquals(2, content.getComponentCount());
        assertTrue(content.getComponent(0) instanceof JScrollPane);
        assertTrue(apply.getY() + apply.getHeight() <= footer.getHeight());
        assertTrue(footer.getY() + footer.getHeight() <= content.getHeight());
    }

    @Test
    void reviewConfirmationEnablesOnlyAvailableSafePlan() {
        PreviewReviewState reviewRequired = PreviewReviewState.create("candidate", "plan",
                "permissions", "source", ValidationReport.Disposition.REVIEW_REQUIRED);

        assertFalse(AlignWayAction.modernApplyEnabled(false, reviewRequired, true, false));
        assertFalse(AlignWayAction.modernApplyEnabled(true, reviewRequired, false, false));
        assertTrue(AlignWayAction.modernApplyEnabled(true, reviewRequired.confirm(), false, false));
        assertFalse(AlignWayAction.modernApplyEnabled(true, reviewRequired.confirm(), false, true));
        assertFalse(AlignWayAction.modernApplyEnabled(false, reviewRequired.confirm(), false, false));
        assertFalse(reviewRequired.confirm().matches(reviewRequired.withCandidate("another-candidate")));
        assertFalse(reviewRequired.confirm().matches(PreviewReviewState.create("candidate",
                "changed-plan", "permissions", "source", ValidationReport.Disposition.REVIEW_REQUIRED)));
    }

    @Test
    void preciseShapeRecoveryIsOneShotAndPreservesSavedMode() {
        AlignmentConfig saved = new AlignmentConfig(configuredCorridor()
                .withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES), GeometryCleanupConfig.disabled());

        AlignmentConfig retry = AlignWayAction.oneShotPreciseConfig(saved);

        assertEquals(AlignmentMode.MOVE_EXISTING_NODES, saved.heatmap().alignmentMode());
        assertEquals(AlignmentMode.PRECISE_SHAPE, retry.heatmap().alignmentMode());
        assertEquals(saved, new AlignmentConfig(configuredCorridor()
                .withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES), GeometryCleanupConfig.disabled()));
    }

    @Test
    void noPlanSummaryDoesNotReportAnAffectedWayCount() {
        String summary = AlignWayAction.modernPreviewSummary("Corridor A", "visible layer",
                "REVIEW_REQUIRED", null, List.of("LOCAL_SHAPE_IMAGE_AMBIGUITY (REVIEW)"),
                false, "Apply unavailable: final plan is blocked");

        assertTrue(summary.contains("Affected ways: unavailable"));
        assertTrue(summary.contains("Confirmation: unavailable (no exact plan)"));
        assertTrue(summary.contains("Apply: Apply unavailable: final plan is blocked"));
        assertTrue(summary.contains("LOCAL_SHAPE_IMAGE_AMBIGUITY (REVIEW) × 1"));
    }

    @Test
    void planReasonDisplayGroupsRepeatedCodesInFirstOccurrenceOrder() {
        List<String> reasons = new java.util.ArrayList<>();
        for (int index = 0; index < 93; index++) {
            reasons.add("LOCAL_SHAPE_IMAGE_AMBIGUITY");
        }
        reasons.add("SEARCH_TRUNCATED");

        String summary = AlignWayAction.modernPreviewSummary("Corridor A", "managed tiles",
                "REVIEW_REQUIRED", 1, reasons, false, "Apply unavailable: review required");

        assertTrue(summary.contains("LOCAL_SHAPE_IMAGE_AMBIGUITY × 93"));
        assertTrue(summary.contains("SEARCH_TRUNCATED × 1"));
        assertTrue(summary.indexOf("LOCAL_SHAPE_IMAGE_AMBIGUITY")
                < summary.indexOf("SEARCH_TRUNCATED"));
    }

    @Test
    void typedPreflightStatusesHaveProductionUserMessages() {
        for (AlignWayAction.ModernApplyPreflight preflight
                : AlignWayAction.ModernApplyPreflight.values()) {
            String message = AlignWayAction.modernApplyPreflightMessage(preflight);

            assertFalse(message.isBlank());
            assertFalse(message.contains(preflight.name()), preflight.name());
            assertFalse(message.contains("_"), message);
        }
        assertTrue(AlignWayAction.modernApplyPreflightMessage(
                AlignWayAction.ModernApplyPreflight.CLEANUP_UNAVAILABLE_FOR_ENGINE)
                .contains("Probabilistic B"));
        assertTrue(AlignWayAction.modernApplyPreflightMessage(
                AlignWayAction.ModernApplyPreflight.SOURCE_LINEAGE_UNAVAILABLE)
                .contains("source lineage"));
    }

    @Test
    void persistedModernEnginesUseTheLivePipelineRatherThanLegacyProfileTracking() {
        assertTrue(AlignWayAction.requiresLiveModernPreview(TrackerMode.CORRIDOR_AWARE));
        assertTrue(AlignWayAction.requiresLiveModernPreview(TrackerMode.PROBABILISTIC));
        assertFalse(AlignWayAction.requiresLiveModernPreview(TrackerMode.HYBRID));
        assertTrue(AlignWayAction.requiresLiveModernPreview(TrackerMode.LEGACY_THEN_B));
        assertTrue(AlignWayAction.requiresLiveModernPreview(TrackerMode.DIRECTIONAL_IMAGE));
        assertFalse(AlignWayAction.requiresLiveModernPreview(TrackerMode.LEGACY_V02));
        assertTrue(AlignWayAction.supportsManagedModernSource(TrackerMode.CORRIDOR_AWARE));
        assertTrue(AlignWayAction.supportsManagedModernSource(TrackerMode.PROBABILISTIC));
        assertFalse(AlignWayAction.supportsManagedModernSource(TrackerMode.HYBRID));
        assertFalse(AlignWayAction.supportsManagedModernSource(TrackerMode.DIRECTIONAL_IMAGE));
    }

    @Test
    void automaticRoutingUsesManagedOnlyWhenTheProductionCaptureSupportsIt() {
        assertOrdinaryRoute(TrackerMode.CORRIDOR_AWARE, AlignmentSourceMode.AUTOMATIC,
                AlignWayAction.OrdinaryPipeline.MODERN_MANAGED);
        assertOrdinaryRoute(TrackerMode.PROBABILISTIC, AlignmentSourceMode.AUTOMATIC,
                AlignWayAction.OrdinaryPipeline.MODERN_MANAGED);
        assertOrdinaryRoute(TrackerMode.LEGACY_THEN_B, AlignmentSourceMode.AUTOMATIC,
                AlignWayAction.OrdinaryPipeline.MODERN_MANAGED);
        assertOrdinaryRoute(TrackerMode.DIRECTIONAL_IMAGE, AlignmentSourceMode.AUTOMATIC,
                AlignWayAction.OrdinaryPipeline.MODERN_VISIBLE);

        assertThrows(IllegalArgumentException.class, () -> ordinaryRoute(
                TrackerMode.HYBRID, AlignmentSourceMode.MANAGED_TILES));
        assertThrows(IllegalStateException.class, () -> ordinaryRoute(
                TrackerMode.DIRECTIONAL_IMAGE, AlignmentSourceMode.MANAGED_TILES));
    }

    @Test
    void legacyWithManagedCredentialsKeepsItsCompatibilitySourceResolver() {
        AlignWayAction.OrdinaryRoute route = ordinaryRoute(
                TrackerMode.LEGACY_V02, AlignmentSourceMode.AUTOMATIC);
        AtomicBoolean requiredVisibleUsed = new AtomicBoolean();
        AtomicBoolean optionalVisibleUsed = new AtomicBoolean();

        String selected = AlignWayAction.selectOrdinarySource(route, configuredCorridor(), () -> {
            requiredVisibleUsed.set(true);
            return "required-visible";
        }, () -> {
            optionalVisibleUsed.set(true);
            return null;
        });

        assertEquals(AlignWayAction.OrdinaryPipeline.LEGACY_COMPATIBILITY, route.pipeline());
        assertEquals(null, selected);
        assertFalse(requiredVisibleUsed.get());
        assertTrue(optionalVisibleUsed.get());
    }

    @Test
    void ordinaryPreviewFreshnessIncludesFrozenRecoveryAndJunctionPolicy() {
        ManagedHeatmapConfig heatmap = configuredCorridor();
        AlignmentConfig persisted = new AlignmentConfig(heatmap, GeometryCleanupConfig.disabled());
        RecoverySettings recovery = new RecoverySettings(RecoverySettings.CURRENT_SCHEMA_VERSION,
                true, 7.01, 14.0, JunctionPolicy.REATTACH, true);
        TracingSettings captured = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                TrackerMode.CORRIDOR_AWARE, recovery, false, AlignmentSourceMode.VISIBLE_LAYER);
        TracingSettings changed = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                TrackerMode.CORRIDOR_AWARE,
                new RecoverySettings(RecoverySettings.CURRENT_SCHEMA_VERSION, true, 7.01, 14.0,
                        JunctionPolicy.LEGACY_BOUNDED_MOVE, false),
                false, AlignmentSourceMode.VISIBLE_LAYER);

        assertTrue(AlignWayAction.matchesLivePreviewSettings(persisted, persisted, persisted,
                captured, captured, null));
        assertFalse(AlignWayAction.matchesLivePreviewSettings(persisted, persisted, persisted,
                captured, changed, null));
    }

    @Test
    void explicitVisibleSourceRequiresALayerBeforePreviewUiCanOpen() {
        AtomicBoolean ordinaryResolverUsed = new AtomicBoolean();

        assertThrows(NullPointerException.class, () -> ordinaryAction(
                TrackerMode.CORRIDOR_AWARE, AlignmentSourceMode.VISIBLE_LAYER,
                () -> null, () -> {
                    ordinaryResolverUsed.set(true);
                    return "ordinary";
                }));
        assertFalse(ordinaryResolverUsed.get());
        assertEquals("visible", AlignWayAction.selectVisibleSource(true, () -> "visible",
                () -> "ordinary"));
        assertEquals("ordinary", AlignWayAction.selectVisibleSource(false, () -> "visible",
                () -> "ordinary"));
    }

    @Test
    void closedOrSupersededLivePreviewCannotPublishLate() {
        try (PreviewSessionController<String> session =
                new PreviewSessionController<>(Runnable::run)) {
            PreviewSessionController.Owner first = session.open(() -> { });
            assertTrue(session.isCurrent(first));
            Object window = new Object();
            assertTrue(session.isCurrentWindow(first, window, window, true));
            assertTrue(!session.isCurrentWindow(first, window, new Object(), true));
            assertTrue(!session.isCurrentWindow(first, window, window, false));
            session.close(first);
            assertTrue(!session.isCurrent(first));
            PreviewSessionController.Owner second = session.open(() -> { });
            assertTrue(!session.isCurrent(first));
            assertTrue(session.isCurrent(second));
            session.closeAll();
            assertTrue(!session.isCurrent(second));
        }
    }

    @Test
    void staleOwnerCloseCannotAuthorizeSharedPreviewCleanup() {
        try (PreviewSessionController<String> session =
                new PreviewSessionController<>(Runnable::run)) {
            PreviewSessionController.Owner first = session.open(() -> { });
            PreviewSessionController.Owner second = session.open(() -> { });

            assertFalse(session.close(first));
            assertTrue(session.isCurrent(second));
            assertTrue(session.close(second));
            assertFalse(session.isCurrent(second));
        }
    }

    @Test
    void ordinaryRetryIsCappedAtFourteenMeters() {
        assertEquals(14.0, AlignWayAction.ordinaryRetryMaximumMeters(7.01, 80.0), 0.0);
        assertEquals(14.0, AlignWayAction.ordinaryRetryMaximumMeters(10.0, 80.0), 0.0);
        assertEquals(14.0, AlignWayAction.ordinaryRetryMaximumMeters(14.0, 80.0), 0.0);
        assertEquals(20.0, AlignWayAction.ordinaryRetryMaximumMeters(20.0, 80.0), 0.0);
        assertEquals(14.0, AlignWayAction.defaultRetryWidthMeters(7.01, 14.0), 0.0);
    }

    @Test
    void initiallySelectsApplicableCleanedSiblingAheadOfInspectionOnlyRawCandidate() {
        CenterlineCandidate raw = candidate("hot/ridge-1");
        CenterlineCandidate cleaned = candidate("hot/ridge-1#cleaned");
        AlignmentResult result = result(List.of(raw, cleaned), List.of(cleaned));

        assertSame(cleaned, AlignWayAction.initialCandidate(result));
    }

    @Test
    void explicitlyRequestedCleanupPrefersChangedCleanedSiblingWithoutReorderingCandidates() {
        CenterlineCandidate raw = candidate("hot/ridge-1").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.CLEANED_ALTERNATIVE_AVAILABLE, "hot/ridge-1"));
        CenterlineCandidate cleaned = candidate("hot/ridge-1#cleaned").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.CLEANED, "hot/ridge-1"));
        AlignmentResult result = result(List.of(raw, cleaned), List.of(raw, cleaned));

        assertSame(cleaned, AlignWayAction.initialCandidate(result));
        assertSame(raw, result.candidates().get(0));
    }

    @Test
    void explicitlyRequestedCleanupAlsoPrefersAChangedPartialSibling() {
        CenterlineCandidate raw = candidate("hot/ridge-1").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.CLEANED_ALTERNATIVE_AVAILABLE, "hot/ridge-1"));
        CenterlineCandidate partial = candidate("hot/ridge-1#cleaned").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.PARTIALLY_CLEANED, "hot/ridge-1"));

        assertSame(partial, AlignWayAction.initialCandidate(
            result(List.of(raw, partial), List.of(raw, partial))));
    }

    @Test
    void fallsBackToFirstInspectionCandidateOnlyWhenNoneAreApplicable() {
        CenterlineCandidate first = candidate("hot/ridge-1");
        CenterlineCandidate second = candidate("hot/ridge-2");

        assertSame(first, AlignWayAction.initialCandidate(result(List.of(first, second), List.of())));
    }


    @Test
    void initiallyPrefersReviewRequiredCandidateOverHardBlockedCandidate() {
        CenterlineCandidate blocked = candidate("hot/ridge-blocked");
        CenterlineCandidate reviewable = candidate("hot/ridge-review").withEvidence(
            new CandidateEvidence("hot", 4, 4, 0, 0, 3.2, 0.8, 0.2, 0.9, 0.5, 0.1, List.of())
                .withCorridorCoverage(coverage(true, false, 0, "unresolved-search-edge-censoring")));

        assertSame(reviewable, AlignWayAction.initialCandidate(
            result(List.of(blocked, reviewable), List.of())));
    }
    @Test
    void rejectsAnEmptyCandidateResult() {
        AlignmentResult result = result(List.of(), List.of());

        assertThrows(IllegalStateException.class, () -> AlignWayAction.initialCandidate(result));
    }

    @Test
    void cleanupDetailDescribesTheSelectedCandidateRatherThanTheCandidateList() {
        CenterlineCandidate raw = candidate("hot/ridge-1").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.CLEANED_ALTERNATIVE_AVAILABLE, "hot/ridge-1"));
        CenterlineCandidate cleaned = candidate("hot/ridge-1#cleaned").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.CLEANED, "hot/ridge-1"));

        String rawDetail = AlignWayAction.cleanupDetail(raw);
        String cleanedDetail = AlignWayAction.cleanupDetail(cleaned);

        assertTrue(rawDetail.contains("cleaned alternative available"));
        assertTrue(rawDetail.contains("before 3"));
        assertTrue(cleanedDetail.contains("fully applied"));
        assertTrue(cleanedDetail.contains("after 2"));
        assertTrue(!rawDetail.equals(cleanedDetail));
    }
    @Test
    void cleanupStatusMakesPartialAndSkippedProcessingVisible() {
        CenterlineCandidate partial = candidate("hot/ridge-1#cleaned").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.PARTIALLY_CLEANED, "hot/ridge-1"));
        CenterlineCandidate partialWithoutProtected = candidate("hot/ridge-3#cleaned").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.PARTIALLY_CLEANED, "hot/ridge-3")
            .withIntervalSummary(2, 1, 0));
        CenterlineCandidate unchangedAroundProtected = candidate("hot/ridge-4").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.UNCHANGED, "hot/ridge-4")
            .withIntervalSummary(1, 0, 1));
        CenterlineCandidate skipped = candidate("hot/ridge-2").withGeometryCleanup(cleanup(
            CandidateGeometryCleanup.Outcome.SKIPPED, "hot/ridge-2"));

        assertTrue(AlignWayAction.cleanupStatus(partial).contains("partially cleaned in 1 interval"));
        assertTrue(AlignWayAction.cleanupStatus(partial).contains("1 protected neighborhood"));
        assertTrue(AlignWayAction.cleanupStatus(partialWithoutProtected)
            .contains("other eligible geometry stayed unchanged for safety"));
        assertTrue(AlignWayAction.cleanupStatus(unchangedAroundProtected)
            .contains("1 protected neighborhood"));
        assertTrue(AlignWayAction.cleanupStatus(skipped).contains("skipped"));
        assertTrue(partial.displayName().contains("partially cleaned"));
    }


    @Test
    void offersWiderRetryForBridgedOrUnresolvedCorridorCoverageOnly() {
        CenterlineCandidate bridged = candidate("hot/ridge-1").withEvidence(CandidateEvidence.empty()
            .withCorridorCoverage(coverage(true, true, 1, "complete-with-search-edge-bridge")));
        CenterlineCandidate unresolved = candidate("hot/ridge-2").withEvidence(CandidateEvidence.empty()
            .withCorridorCoverage(coverage(true, false, 0, "unresolved-search-edge-censoring")));
        CenterlineCandidate complete = candidate("hot/ridge-3").withEvidence(CandidateEvidence.empty()
            .withCorridorCoverage(coverage(true, true, 0, "complete")));
        CenterlineCandidate genericBridge = candidate("hot/ridge-4").withEvidence(CandidateEvidence.empty()
            .withCorridorCoverage(coverage(true, true, 1, "complete")));

        assertTrue(AlignWayAction.canRetryWithWiderSearch(bridged));
        assertTrue(AlignWayAction.canRetryWithWiderSearch(unresolved));
        assertTrue(!AlignWayAction.canRetryWithWiderSearch(complete));
        assertTrue(!AlignWayAction.canRetryWithWiderSearch(genericBridge));
    }


    @Test
    void candidateCoverageMessagesExplainSearchEdgeStateWithoutRawEnums() {
        CenterlineCandidate bridged = candidate("hot/ridge-1").withEvidence(CandidateEvidence.empty()
            .withCorridorCoverage(coverage(true, true, 2, "complete-with-search-edge-bridge")));
        CenterlineCandidate unresolved = candidate("hot/ridge-2").withEvidence(CandidateEvidence.empty()
            .withCorridorCoverage(coverage(true, false, 0, "unresolved-search-edge-censoring")));
        CandidateAssessment applicable = new CandidateAssessment(
            CandidateAssessment.Disposition.APPLICABLE, List.of());
        CandidateAssessment review = new CandidateAssessment(
            CandidateAssessment.Disposition.REVIEW_REQUIRED,
            List.of(CandidateAssessment.Reason.INCOMPLETE_LONGITUDINAL_CORRIDOR));
        CandidateAssessment blocked = new CandidateAssessment(
            CandidateAssessment.Disposition.HARD_BLOCKED,
            List.of(CandidateAssessment.Reason.STRUCTURAL_SAFETY_FAILURE));

        assertTrue(AlignWayAction.candidateListLabel(bridged, applicable, false)
            .contains("search-edge gaps bridged"));
        assertTrue(AlignWayAction.candidateListLabel(unresolved, review, false)
            .contains("review required"));
        assertTrue(AlignWayAction.candidateListLabel(unresolved, review, true)
            .contains("review confirmed"));
        assertTrue(AlignWayAction.coverageStatus(bridged, 7.0, applicable, false)
            .contains("Search-edge gaps were interpolated"));
        assertTrue(AlignWayAction.coverageStatus(unresolved, 7.0, review, false).contains("7.0 m search boundary"));
        assertTrue(AlignWayAction.coverageStatus(unresolved, 7.0, review, false).contains("Review required"));
        assertTrue(AlignWayAction.canConfirmCandidate(review));
        assertTrue(!AlignWayAction.canConfirmCandidate(blocked));
    }

    private static ManagedHeatmapConfig configuredCorridor() {
        return new ManagedHeatmapConfig("stored-key", "stored-policy", "stored-signature", "stored-session",
            "all", "hot", ".", ".*", AlignmentMode.MOVE_EXISTING_NODES,
            TrackerMode.CORRIDOR_AWARE, false, false, false, false, false, false,
            false, false, false, false, 7, 4, 3.0, InferenceMode.RAW_HIGH_RESOLUTION,
            15, 15, 7.01, 1.56, IntensitySamplingMode.COLOR_MAPPING, 0L);
    }

    private static AlignWayAction.OrdinaryRoute ordinaryRoute(TrackerMode engine,
            AlignmentSourceMode sourceMode) {
        RecoverySettings recovery = RecoverySettings.defaults(7.01);
        TracingSettings settings = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                engine, recovery, false, sourceMode);
        ManagedHeatmapConfig heatmap = configuredCorridor().withTrackerMode(engine);
        return AlignWayAction.resolveOrdinaryRoute(settings,
                new AlignmentConfig(heatmap, GeometryCleanupConfig.disabled()));
    }

    private static void assertOrdinaryRoute(TrackerMode engine, AlignmentSourceMode sourceMode,
            AlignWayAction.OrdinaryPipeline expected) {
        assertEquals(expected, ordinaryRoute(engine, sourceMode).pipeline());
    }

    private static AlignWayAction.OrdinaryActionRouting<String> ordinaryAction(
            TrackerMode engine, AlignmentSourceMode sourceMode,
            java.util.function.Supplier<String> requiredVisible,
            java.util.function.Supplier<String> legacyVisible) {
        RecoverySettings recovery = RecoverySettings.defaults(7.01);
        TracingSettings settings = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                engine, recovery, false, sourceMode);
        ManagedHeatmapConfig heatmap = configuredCorridor().withTrackerMode(engine);
        return AlignWayAction.resolveOrdinaryAction(settings,
                new AlignmentConfig(heatmap, GeometryCleanupConfig.disabled()),
                requiredVisible, legacyVisible);
    }

    private static CenterlineCandidate candidate(String id) {
        return new CenterlineCandidate(id, 0.8, List.of(), List.of());
    }

    private static LocalMetricFrame benchmarkFrame(double latitude, double longitude) {
        GeographicPoint origin = new GeographicPoint(latitude, longitude);
        return LocalMetricFrame.certifiedEquirectangular(origin,
                new GeographicPoint(latitude - 0.001, longitude - 0.001),
                new GeographicPoint(latitude + 0.001, longitude + 0.001));
    }

    private static ModernTracePipeline.Route benchmarkRoute(String id, double rawNorth,
            double finalNorth) {
        List<MetricPoint> rawPoints = List.of(new MetricPoint(1, rawNorth),
                new MetricPoint(5, rawNorth), new MetricPoint(9, rawNorth));
        List<MetricPoint> finalPoints = List.of(new MetricPoint(1, finalNorth),
                new MetricPoint(5, finalNorth), new MetricPoint(9, finalNorth));
        List<ObservationOwnership> support = java.util.Collections.nCopies(3,
                ObservationOwnership.DIRECT_TWO_SIDED);
        TraceHypothesis raw = new TraceHypothesis(id, "main", rawPoints, support, 2.0, 0.8, Map.of());
        TraceHypothesis finalized = new TraceHypothesis(id, "main", finalPoints, support,
                2.0, 0.8, Map.of());
        List<FinalRoutePointId> ids = List.of(
                new FinalRoutePointId.GeneratedCandidatePoint(id, 0),
                new FinalRoutePointId.GeneratedCandidatePoint(id, 1),
                new FinalRoutePointId.GeneratedCandidatePoint(id, 2));
        FinalGeometryEvaluator.Result quality = new FinalGeometryEvaluator.Result(id,
                FinalGeometryEvaluator.Disposition.APPLICABLE, List.of(), 10.0, 10.0, 0.0, 0.1, 0.0);
        return new ModernTracePipeline.Route(raw, finalized, ids,
                Map.of(ids.get(0), finalPoints.get(0), ids.get(1), finalPoints.get(1),
                        ids.get(2), finalPoints.get(2)),
                Map.of(ids.get(0), support.get(0), ids.get(1), support.get(1),
                        ids.get(2), support.get(2)), quality,
                ImageSupportedLocalCleanup.Status.UNCHANGED, true);
    }

    private static CandidateGeometryCleanup cleanup(
        CandidateGeometryCleanup.Outcome outcome,
        String parentId
    ) {
        CandidateGeometryCleanup report = new CandidateGeometryCleanup(parentId, outcome, "test", List.of(),
            3, 3, outcome == CandidateGeometryCleanup.Outcome.CLEANED
                || outcome == CandidateGeometryCleanup.Outcome.PARTIALLY_CLEANED ? 2 : 3,
            0, 0, 0, 0, 0, 1.0, 1.0, 0.0,
            OptionalDouble.empty(), OptionalDouble.empty());
        return outcome == CandidateGeometryCleanup.Outcome.PARTIALLY_CLEANED
            ? report.withIntervalSummary(2, 1, 1) : report;
    }


    @Test
    void legacyPreflightAcceptsExactSharedAnchorWithoutCorridorAssignmentMap() {
        var fixture = legacySafetyFixture();
        assertTrue(fixture.candidate().proposedNodePositions().isEmpty());
        requireSafety(fixture, fixture.result(), fixture.candidate(), TrackerMode.LEGACY_V02);
    }

    @Test
    void legacyPreflightRejectsSafeButDifferentDisplayedPreview() {
        var fixture = legacySafetyFixture();
        var source = fixture.result().sourcePolyline();
        var different = List.of(source.get(0), new EastNorth(10, 2), source.get(2));
        var result = new AlignmentResult(fixture.selection(), null, List.of(fixture.candidate()),
            source, different, List.of(), null, null);
        assertThrows(IllegalStateException.class,
            () -> requireSafety(fixture, result, fixture.candidate(), TrackerMode.LEGACY_V02));
    }

    @Test
    void legacyPreflightRejectsStaleSourceBeforeCommandPreparation() {
        var fixture = legacySafetyFixture();
        fixture.selection().segmentNodes().get(1).setEastNorth(new EastNorth(10, 2));
        assertThrows(IllegalStateException.class,
            () -> requireSafety(fixture, fixture.result(), fixture.candidate(), TrackerMode.LEGACY_V02));
    }

    @Test
    void legacyPreflightRechecksUnannotatedUnsafeStoredGeometry() {
        var fixture = legacySafetyFixture();
        var unsafe = List.of(new EastNorth(0,0), new EastNorth(20,20),
            new EastNorth(0,20), new EastNorth(20,0));
        var candidate = fixture.candidate().withFinalPreviewPoints(unsafe);
        var result = new AlignmentResult(fixture.selection(), null, List.of(candidate),
            fixture.result().sourcePolyline(), unsafe, List.of(), null, null);
        assertThrows(IllegalStateException.class,
            () -> requireSafety(fixture, result, candidate, TrackerMode.LEGACY_V02));
    }

    @Test
    void corridorPreflightStillRequiresItsSharedNodeAssignmentMap() {
        var fixture = legacySafetyFixture();
        assertThrows(IllegalStateException.class,
            () -> requireSafety(fixture, fixture.result(), fixture.candidate(), TrackerMode.CORRIDOR_AWARE));
    }

    private static void requireSafety(LegacySafetyFixture fixture, AlignmentResult result,
            CenterlineCandidate candidate, TrackerMode mode) {
        AlignWayAction.requirePreviewSourceAndTopologySafe(new AlignmentService(), fixture.dataSet(),
            fixture.selection(), result, candidate, configuredCorridor().withTrackerMode(mode)
                .withAlignmentMode(AlignmentMode.PRECISE_SHAPE));
    }

    private static LegacySafetyFixture legacySafetyFixture() {
        DataSet dataSet = new DataSet();
        var coordinates = List.of(new EastNorth(0,0), new EastNorth(10,0), new EastNorth(20,0));
        var nodes = coordinates.stream().map(point -> new Node(
            ProjectionRegistry.getProjection().eastNorth2latlon(point))).toList();
        nodes.forEach(dataSet::addPrimitive);
        Way way = new Way();
        way.setNodes(nodes);
        dataSet.addPrimitive(way);
        Node branchEnd = new Node(ProjectionRegistry.getProjection().eastNorth2latlon(new EastNorth(10,10)));
        dataSet.addPrimitive(branchEnd);
        Way branch = new Way();
        branch.setNodes(List.of(nodes.get(1), branchEnd));
        dataSet.addPrimitive(branch);
        var selection = new SelectionContext(way, 0, 2, nodes, Set.copyOf(nodes));
        var source = nodes.stream().map(Node::getEastNorth).toList();
        var candidate = new CenterlineCandidate("legacy-safe", 1.0, List.of(), List.of())
            .withEastNorthPoints(source).withFinalPreviewPoints(source);
        var result = new AlignmentResult(selection, null, List.of(candidate), source, source,
            List.of(), null, null);
        return new LegacySafetyFixture(dataSet, selection, result, candidate);
    }

    private record LegacySafetyFixture(DataSet dataSet, SelectionContext selection,
            AlignmentResult result, CenterlineCandidate candidate) { }

    private static CorridorCoverage coverage(boolean measured, boolean complete, int bridges, String reason) {
        return new CorridorCoverage(measured, complete, 4, 4, 1.0, 0, 3,
            0.0, 0.0, 0, 0.0, bridges, false, reason);
    }
    private static AlignmentResult result(
        List<CenterlineCandidate> candidates,
        List<CenterlineCandidate> applicable
    ) {
        return new AlignmentResult(null, null, candidates, List.of(), List.of(), List.of(),
            null, null, List.of(), applicable);
    }
}
