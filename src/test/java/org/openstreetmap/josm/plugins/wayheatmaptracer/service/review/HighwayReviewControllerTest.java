package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.AreaKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Context;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Failure;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ResetScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ScanState;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.SupportedPortion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.PreparationInput;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.PreparationSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.State;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileCache;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileCachePolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileDecoderClassifier;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TilePurpose;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileReliabilityPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileRequest;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TransportResponse;

class HighwayReviewControllerTest {
    private static final ScanSource SOURCE = new ScanSource(new FeatureScope("fixture", "heatmap", "ride"),
            new ManagedTileGeneration(10), "hot", 16);
    private static final ManagedTileAddress LEFT = new ManagedTileAddress("ride", "hot", 16, 32768, 32768);
    private static final ManagedTileAddress RIGHT = new ManagedTileAddress("ride", "hot", 16, 32769, 32768);
    private static final Footprint LEFT_AREA = new Footprint(new Area(ReviewScanSnapshot.tileBounds(LEFT)));
    private static final Footprint RIGHT_AREA = new Footprint(new Area(ReviewScanSnapshot.tileBounds(RIGHT)));
    private static final Footprint DOWNLOAD = union(LEFT_AREA, RIGHT_AREA);
    private static final TileIdentity LEFT_ID = new TileIdentity(SOURCE, LEFT, "0".repeat(64));
    private static final TileIdentity RIGHT_ID = new TileIdentity(SOURCE, RIGHT, "1".repeat(64));
    private static final Map<ManagedTileAddress, TileIdentity> BOTH = Map.of(LEFT, LEFT_ID, RIGHT, RIGHT_ID);
    private static final ReviewSourceCapabilities ALLOWED = new ReviewSourceCapabilities(
            ReviewSourceCapabilities.Permission.allow(), ReviewSourceCapabilities.Permission.allow(),
            ReviewSourceCapabilities.Permission.allow());

    @TempDir Path directory;
    private ReviewAreaStore store;
    private HighwayReviewController controller;
    private final FakePreparation preparation = new FakePreparation();
    private final ArrayDeque<Runnable> workers = new ArrayDeque<>();
    private final ArrayDeque<Runnable> presentation = new ArrayDeque<>();
    private final BlockingQueue<Runnable> ownerEvents = new LinkedBlockingQueue<>();
    private final Map<ManagedTileAddress, TileIdentity> identities = new java.util.HashMap<>();
    private final Object layer = new Object();
    private int detections;
    private int captures;
    private int storeOpens;
    private int notifications;
    private ReviewArea finding = finding();
    private ReviewScanResult fixedResult;
    private RuntimeException captureFailure;
    private ReviewScanResult.Coverage exclusion;
    private ReviewSourceCapabilities resolvedCapabilities;

    @AfterEach void close() {
        if (controller != null) controller.close();
        if (store != null) store.drain().join();
    }

    @Test void readyImageryDoesNotStartScanWithoutManualRequest() throws Exception {
        open(ALLOWED);
        prepare(State.READY, BOTH);
        assertTrue(workers.isEmpty());
        assertEquals(0, captures);
        assertEquals(ScanState.IDLE, controller.view().scanState());
        assertMask(DOWNLOAD, controller.view().preparationCovered());
        assertMask(empty(), controller.view().preparationUncovered());
    }

    @Test void scanRunsImmediatelyWhilePreparationIsActiveAndArrivalDoesNotRerunIt() throws Exception {
        open(ALLOWED);
        identities.remove(RIGHT);
        prepare(State.PREPARING, Map.of(LEFT, LEFT_ID));
        controller.requestScan();
        assertEquals(ScanState.SCANNING, controller.view().scanState());
        runWorker();
        assertEquals(ScanState.PARTIAL, controller.view().scanState());
        assertEquals(1, detections);
        assertMask(RIGHT_AREA, controller.view().coverage().get(ReviewScanResult.Coverage.UNKNOWN_IMAGERY));
        identities.put(RIGHT, RIGHT_ID);
        notifyPreparation(State.READY, BOTH);
        assertTrue(workers.isEmpty());
        assertEquals(1, detections);
        controller.requestScan();
        runWorker();
        assertEquals(2, detections);
        assertEquals(ScanState.COMPLETE, controller.view().scanState());
    }

    @Test void queuedProgressBelongsOnlyToTheCurrentScan() throws Exception {
        open(ALLOWED);
        prepare(State.READY, BOTH);
        var updates = new java.util.ArrayList<Integer>();
        controller.setProgressListener(ownerEvents::add, updates::add);
        controller.requestScan();
        workers.removeFirst().run(); // Progress and completion remain queued.
        controller.cancelScan();
        controller.requestScan();
        pump();
        assertEquals(List.of(0, 0), updates);
        runWorker();
        assertEquals(List.of(0, 0, 45), updates);
        assertEquals(ScanState.COMPLETE, controller.view().scanState());
    }

    @Test void cancellingPreparationDoesNotCancelLocalScan() throws Exception {
        open(ALLOWED);
        prepare(State.PREPARING, Map.of());
        controller.requestScan();
        controller.cancelPreparation();
        runWorker();
        assertEquals(1, detections);
        assertEquals(ScanState.COMPLETE, controller.view().scanState());
    }

    @Test void sourceAndAddressBindingRejectQueuedEventsFromAnotherPreparation() throws Exception {
        open(ALLOWED);
        prepare(State.PREPARING, Map.of());
        var previous = preparation.current;
        controller.requestScan();
        var newSource = new ScanSource(new FeatureScope("fixture", "heatmap", "run"), SOURCE.generation(), "blue", 16);
        controller.setContext(new Context(layer, Optional.of(newSource), DOWNLOAD, 1, options(), Set.of(),
                ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
        preparation.publish(snapshot(previous.runId(), previous.input(), State.READY, BOTH));
        pump();
        runWorker();
        assertEquals(0, detections);
    }

    @Test void staleOrCanceledResultCannotRestoreClearedMarks() throws Exception {
        open(ALLOWED);
        store.mark(SOURCE.scope(), finding.footprint(), ReviewStatus.IGNORED).join();
        controller.requestScan();
        runWorker();
        assertTrue(controller.view().rows().isEmpty());
        controller.requestScan();
        var reset = controller.previewReset(ResetScope.ALL).orElseThrow();
        controller.confirmReset(reset);
        pumpUntil(() -> controller.view().savedAreas().isEmpty());
        runWorker();
        assertEquals(ReviewStatus.TO_REVIEW, controller.view().rows().get(0).status());

        controller.requestScan();
        workers.removeFirst().run();
        controller.cancelScan();
        pump();
        assertEquals(ScanState.CANCELLED, controller.view().scanState());
        assertEquals(ReviewStatus.TO_REVIEW, controller.view().rows().get(0).status());
    }

    @Test void qualifiedFindingLeavesItsShortNewTipAfterGeographicStatusCut() throws Exception {
        open(ALLOWED);
        Rectangle2D full = finding.footprint().area().getBounds2D();
        Rectangle2D marked = new Rectangle2D.Double(full.getX(), full.getY(), full.getWidth() * .9, full.getHeight());
        store.mark(SOURCE.scope(), new Footprint(new Area(marked)), ReviewStatus.DONE).join();
        controller.requestScan();
        runWorker();
        var row = controller.view().rows().get(0);
        assertEquals(Set.of(Reason.MISSING_WAY, Reason.SUSPICIOUS_DEVIATION), row.reasons());
        assertEquals(2, row.portions().size());
        assertTrue(row.portions().stream().allMatch(portion ->
                Math.abs(portion.points().get(0).lon() - marked.getMaxX()) < 1e-12));
        Area expected = finding.footprint().area();
        expected.subtract(new Area(marked));
        assertMask(new Footprint(expected), row.footprint());
        assertMask(new Footprint(new Area(marked)), controller.view().savedAreas().get(0).footprint());
    }

    @Test void multipleAreaSelectionIsReadOnlyAndDropsOnFilterOrStaleContext() throws Exception {
        open(ALLOWED);
        store.mark(SOURCE.scope(), LEFT_AREA, ReviewStatus.DONE).join();
        store.mark(SOURCE.scope(), RIGHT_AREA, ReviewStatus.IGNORED).join();
        controller.setFilter(Optional.empty());
        settlePresentation();
        var rows = controller.view().rows();
        assertEquals(2, rows.size());
        var keys = rows.stream().map(HighwayReviewController.Row::key).toList();
        controller.selectAreas(keys, keys.get(1));
        assertEquals(rows, controller.view().selectedRows());
        assertEquals(keys.get(1), controller.view().selectedArea().orElseThrow().key());
        assertFalse(controller.view().actions().canMarkSelected());
        long revision = store.view().revision();
        controller.markSelected(ReviewStatus.TO_REVIEW);
        assertEquals(revision, store.view().revision());

        controller.navigate(1);
        assertEquals(List.of(rows.get(0)), controller.view().selectedRows());
        controller.selectAreas(keys, keys.get(1));
        controller.setFilter(Optional.of(ReviewStatus.DONE));
        assertEquals(1, controller.view().selectedRows().size());
        assertEquals(ReviewStatus.DONE, controller.view().selectedArea().orElseThrow().status());

        controller.setFilter(Optional.empty());
        controller.requestScan();
        runWorker();
        controller.selectAreas(keys, keys.get(1));
        assertEquals(2, controller.view().selectedRows().size());
        controller.setContext(context(layer, SOURCE, DOWNLOAD, 2));
        assertTrue(controller.view().stale());
        assertTrue(controller.view().selectedRows().isEmpty());
        controller.selectAreas(keys, keys.get(1));
        assertTrue(controller.view().selectedRows().isEmpty());
        controller.selectAreas(List.of(), null);
        assertTrue(controller.view().selectedArea().isEmpty());
    }

    @Test void hiddenStatusSelectionCannotBeMarkedAgain() throws Exception {
        open(ALLOWED);
        controller.requestScan();
        runWorker();
        var area = controller.view().rows().get(0);
        controller.select(area.key());
        controller.markSelected(ReviewStatus.IGNORED);
        pumpUntil(() -> controller.view().rows().isEmpty());
        assertTrue(controller.view().selectedArea().isEmpty());
        assertFalse(controller.view().actions().canMarkSelected());
        controller.select(controller.view().savedAreas().get(0).key());
        controller.markSelected(ReviewStatus.DONE);
        assertEquals(ReviewStatus.IGNORED, store.view().marks().get(0).status());
        assertMask(area.footprint(), store.view().marks().get(0).footprint());
    }

    @Test void debugReportIsBoundToOneSelectedFindingAndItsCompletedScan() throws Exception {
        open(ALLOWED);
        controller.requestScan();
        runWorker();
        var key = controller.view().rows().get(0).key();
        controller.select(key);
        String text = controller.findingReport(key).orElseThrow();
        assertTrue(text.contains("MISSING_WAY") && text.contains("SUSPICIOUS_DEVIATION"), text);
        assertTrue(text.contains("minimum=50.0 m") && text.contains("tolerance=8.0 m"), text);
        assertTrue(text.contains("palette=" + SOURCE.palette()) && text.contains("zoom=" + SOURCE.zoom()), text);
        assertTrue(text.contains("lat,lon") && text.contains("unavailable"), text);
        assertFalse(text.contains("fixture"), "Do not print arbitrary source metadata");
        assertTrue(controller.findingReport(new AreaKey("other")).isEmpty());
        controller.selectAreas(List.of(), null);
        assertTrue(controller.findingReport(key).isEmpty());
        controller.select(key);
        controller.requestScan();
        assertTrue(controller.findingReport(key).isEmpty());
    }

    @Test void reportUsesFrozenRunAfterEdit() throws Exception {
        open(ALLOWED);
        controller.requestScan();
        runWorker();
        var row = controller.view().rows().get(0);
        controller.select(row.key());
        String original = controller.findingReport(row.key()).orElseThrow();
        String report = controller.findingReport(row.key(), true).orElseThrow();
        assertTrue(report.contains("Original scan: result is stale"));
        assertTrue(report.contains("tolerance=8.0 m"));
        assertEquals(original.lines().filter(line -> line.startsWith("Original scan ID:")).findFirst(),
                report.lines().filter(line -> line.startsWith("Original scan ID:")).findFirst());
        assertFalse(controller.view().stale());
        assertFalse(report.contains("\\"));
    }

    @Test void mixedAndClippedReportsKeepSourceIndices() throws Exception {
        var area = finding();
        var numbered = new java.util.ArrayList<SupportedPortion>();
        for (int i = 0; i < area.portions().size(); i++) {
            var p = area.portions().get(i);
            var d = new ReviewArea.DecisionSummary(3, i + 1, "UNAVAILABLE", java.util.OptionalLong.empty(),
                    java.util.OptionalDouble.empty(), java.util.OptionalDouble.empty(),
                    java.util.OptionalDouble.empty(), java.util.OptionalDouble.empty());
            var c = new ReviewArea.RoadComparison(100, 1, 0, 0, Optional.empty(), Optional.of(d));
            numbered.add(new SupportedPortion(p.reason(), p.supportedLengthMetres(), p.points(), p.footprint(), Optional.of(c)));
        }
        var nativeResult = new ReviewScanResult(List.of(new ReviewArea(area.footprint(), numbered)), Map.of());
        var mapResult = new ReviewRasterRegistration("EPSG:3857", 0, 0).toMap(nativeResult);
        var mapped = mapResult.areas().get(0);
        var method = HighwayReviewController.class.getDeclaredMethod("clippedRow", FeatureScope.class,
                ReviewStatus.class, Footprint.class, List.class);
        method.setAccessible(true);
        var b = mapped.footprint().area().getBounds2D();
        var half = new Footprint(new Area(new Rectangle2D.Double(b.getMinX(), b.getMinY(), b.getWidth() / 2, b.getHeight())));
        var row = (HighwayReviewController.Row) method.invoke(null, SOURCE.scope(), ReviewStatus.TO_REVIEW, half, mapped.portions());
        assertEquals(2, row.portions().size());
        assertEquals(List.of(1, 2), row.portions().stream().map(p -> p.comparison().orElseThrow().decision().orElseThrow().originalPart()).toList());
        assertTrue(row.portions().stream().allMatch(p -> p.comparison().orElseThrow().decision().orElseThrow().originalRow() == 3));
    }

    @Test void reportIdentifiesItsPublishedScanAcrossReplacement() throws Exception {
        open(ALLOWED);
        controller.requestScan(); runWorker();
        var key = controller.view().rows().get(0).key();
        controller.select(key);
        String first = controller.findingReport(key).orElseThrow();
        assertTrue(first.contains("Original scan ID: "), first);
        controller.requestScan(); runWorker();
        controller.select(controller.view().rows().get(0).key());
        String second = controller.findingReport(key).orElseThrow();
        assertNotEquals(first, second);
    }

    @Test void copyAllPartsBeyondTwelve() throws Exception {
        open(ALLOWED);
        controller.requestScan();
        runWorker();
        var row = controller.view().rows().get(0);
        var parts = java.util.stream.IntStream.range(0, 13).mapToObj(i -> row.portions().get(0)).toList();
        var many = new HighwayReviewController.Row(row.key(), row.scope(), row.status(), row.footprint(), row.reasons(), parts);
        String report = ReviewFindingReport.format(many, context(layer, SOURCE, DOWNLOAD, 1), ScanState.COMPLETE);
        assertTrue(report.contains("13. MISSING_WAY"), report);
        assertFalse(report.contains("omitted"));
        assertEquals(report.stripTrailing(), report);
    }

    @Test void mixedFindingInViewMustHaveMatchingLineInView() throws Exception {
        open(ALLOWED);
        controller.requestScan();
        runWorker();
        var mixed = controller.view().rows().get(0);
        var bounds = mixed.footprint().area().getBounds2D();
        var missing = mixed.portions().stream().filter(portion -> portion.reason() == Reason.MISSING_WAY)
                .findFirst().orElseThrow().points();
        double width = bounds.getWidth() / 4;
        double height = bounds.getHeight() / 10;
        // The missing-way segment crosses the upper edge with both endpoints outside.
        var viewport = new Rectangle2D.Double(bounds.getCenterX() - width / 2,
                missing.get(0).lat() - height, width, height);
        controller.setInViewOnly(true, ReviewFindingViewport.geographic(viewport));
        controller.setReasonFilter(Optional.of(Reason.MISSING_WAY));
        assertEquals(List.of(mixed), controller.view().rows());
        controller.select(mixed.key());
        controller.setReasonFilter(Optional.of(Reason.SUSPICIOUS_DEVIATION));
        assertTrue(controller.view().rows().isEmpty(), "Another reason's line in view must not match");
        assertEquals(1, controller.view().totalFindings());
        assertTrue(controller.view().canShowAllLocations());
        assertTrue(controller.view().selectedRows().isEmpty());
        assertFalse(controller.view().actions().canMarkSelected());
        controller.setInViewOnly(false, null);
        assertEquals(List.of(mixed), controller.view().rows());
        assertTrue(controller.view().selectedRows().isEmpty(), "Filtered-out selections must not resurrect");
        assertEquals(1, detections);
        assertTrue(workers.isEmpty());
        assertTrue(presentation.isEmpty());
    }

    @Test void savedAreasUseTheirFootprintAndRemainUnclassifiedWithoutTraceEvidence() throws Exception {
        open(ALLOWED);
        store.mark(SOURCE.scope(), LEFT_AREA, ReviewStatus.DONE).join();
        store.mark(SOURCE.scope(), RIGHT_AREA, ReviewStatus.IGNORED).join();
        controller.setFilter(Optional.empty());
        settlePresentation();
        var all = controller.view().rows();
        assertEquals(2, all.size());
        var keys = all.stream().map(HighwayReviewController.Row::key).toList();
        var right = all.stream().filter(row -> row.status() == ReviewStatus.IGNORED).findFirst().orElseThrow();
        controller.selectAreas(keys, right.key());
        controller.setInViewOnly(true, ReviewFindingViewport.geographic(innerViewport(right.footprint())));
        assertEquals(List.of(right), controller.view().selectedRows());
        assertEquals(right, controller.view().selectedArea().orElseThrow());
        controller.navigate(1);
        assertEquals(right, controller.view().selectedArea().orElseThrow());
        var left = all.stream().filter(row -> row.status() == ReviewStatus.DONE).findFirst().orElseThrow();
        controller.setFindingViewport(ReviewFindingViewport.geographic(innerViewport(left.footprint())));
        assertEquals(List.of(left), controller.view().rows());
        assertTrue(controller.view().selectedArea().isEmpty());
        controller.select(right.key());
        assertTrue(controller.view().selectedArea().isEmpty());
        controller.setFilter(Optional.of(ReviewStatus.IGNORED));
        assertTrue(controller.view().rows().isEmpty());
        assertTrue(controller.view().canShowAllLocations());
        controller.setReasonFilter(Optional.of(Reason.MISSING_WAY));
        assertFalse(controller.view().canShowAllLocations());
        controller.setInViewOnly(false, null);
        assertTrue(controller.view().rows().isEmpty());
    }

    @Test void projectedViewportAtAntimeridianDoesNotInventAnotherWorldCopy() throws Exception {
        var traceArea = new Footprint(new Area(new Rectangle2D.Double(-179.9, .1, .2, .2)));
        finding = new ReviewArea(traceArea, List.of(new SupportedPortion(Reason.MISSING_WAY, 250,
                List.of(new GeographicPoint(-179.8, .15), new GeographicPoint(-179.7, .15)), traceArea)));
        open(ALLOWED);
        store.mark(SOURCE.scope(), new Footprint(new Area(new Rectangle2D.Double(-179.9, .4, .2, .2))),
                ReviewStatus.DONE).join();
        controller.setFilter(Optional.empty());
        controller.requestScan();
        runWorker();
        var mercator = mercator();
        var easternEdge = mercator.latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(0, 180));
        var oneDegreeEast = mercator.latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(1, 1));
        var viewport = new Rectangle2D.Double(easternEdge.east() - oneDegreeEast.east() / 2, 0,
                oneDegreeEast.east(), oneDegreeEast.north());
        assertEquals(2, controller.view().rows().size());
        controller.setInViewOnly(true, ReviewFindingViewport.projected(viewport, mercator));
        assertTrue(controller.view().rows().isEmpty(), "JOSM draws only raw projected longitude positions");
        viewport.setRect(-easternEdge.east() - oneDegreeEast.east() / 2, 0,
                oneDegreeEast.east(), oneDegreeEast.north());
        controller.setFindingViewport(ReviewFindingViewport.projected(viewport, mercator));
        assertEquals(2, controller.view().rows().size());
        controller.setReasonFilter(Optional.of(Reason.MISSING_WAY));
        assertEquals(1, controller.view().rows().size());
        assertEquals(Set.of(Reason.MISSING_WAY), controller.view().rows().get(0).reasons());
    }

    @Test void projectedViewportFollowsTheDrawnSegmentAcrossNonlinearLatitude() throws Exception {
        var traceArea = new Footprint(new Area(new Rectangle2D.Double(-2, 39, 4, 42)));
        finding = new ReviewArea(traceArea, List.of(new SupportedPortion(Reason.MISSING_WAY, 250,
                List.of(new GeographicPoint(-1, 40), new GeographicPoint(1, 80)), traceArea)));
        open(ALLOWED);
        controller.requestScan();
        runWorker();
        var mercator = mercator();
        var a = mercator.latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(40, -1));
        var b = mercator.latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(80, 1));
        var drawnMidpoint = a.getCenter(b);
        var geographicMidpoint = mercator.latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(60, 0));
        controller.setInViewOnly(true, ReviewFindingViewport.projected(new Rectangle2D.Double(
                drawnMidpoint.east() - 10, drawnMidpoint.north() - 10, 20, 20), mercator));
        assertEquals(1, controller.view().rows().size(), "The displayed segment crosses with both ends outside");
        controller.setFindingViewport(ReviewFindingViewport.projected(new Rectangle2D.Double(
                geographicMidpoint.east() - 10, geographicMidpoint.north() - 10, 20, 20), mercator));
        assertTrue(controller.view().rows().isEmpty(), "The geographic midpoint is off the rendered line");
    }

    private static org.openstreetmap.josm.data.projection.Projection mercator() {
        return org.openstreetmap.josm.data.projection.Projections.getProjectionByCode("EPSG:3857");
    }

    private static Rectangle2D innerViewport(Footprint footprint) {
        var bounds = footprint.area().getBounds2D();
        return new Rectangle2D.Double(bounds.getX() + bounds.getWidth() / 4,
                bounds.getY() + bounds.getHeight() / 4, bounds.getWidth() / 2, bounds.getHeight() / 2);
    }

    @Test void resetConfirmsScopeAndCountAndRejectsChangedFootprintOrStoreView() throws Exception {
        open(ALLOWED);
        store.mark(SOURCE.scope(), DOWNLOAD, ReviewStatus.DONE).join();
        var reset = controller.previewReset(ResetScope.DOWNLOADED_AREA).orElseThrow();
        assertEquals(1, reset.affectedCount());
        assertMask(DOWNLOAD, reset.footprint().orElseThrow());
        controller.setContext(new Context(layer, Optional.of(SOURCE), LEFT_AREA, 1, options(), Set.of(LEFT),
                ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
        controller.confirmReset(reset);
        assertEquals(Failure.STALE_RESET, controller.view().failure());

        var staleView = controller.previewReset(ResetScope.DOWNLOADED_AREA).orElseThrow();
        store.mark(new FeatureScope("fixture", "heatmap", "run"), RIGHT_AREA, ReviewStatus.IGNORED).join();
        controller.confirmReset(staleView);
        assertEquals(Failure.STALE_RESET, controller.view().failure());
        var current = controller.previewReset(ResetScope.DOWNLOADED_AREA).orElseThrow();
        controller.confirmReset(current);
        pumpUntil(() -> store.view().revision() == 3 && controller.view().failure() == Failure.NONE);
        assertMask(RIGHT_AREA, store.view().marks().get(0).footprint());
        assertEquals(2, store.view().marks().size());
    }

    @Test void deniedRetentionNeverOpensANewStoreAndExistingMarksStillClear() throws Exception {
        store = new ReviewAreaStore(directory.resolve("review"));
        store.mark(SOURCE.scope(), DOWNLOAD, ReviewStatus.DONE).join();
        var denied = ReviewSourceCapabilities.Permission.deny("Provider permission is unknown.");
        open(new ReviewSourceCapabilities(denied, denied, denied));
        assertEquals(1, storeOpens);
        assertFalse(controller.view().actions().canPrepare());
        assertFalse(controller.view().actions().canScan());
        assertTrue(controller.view().actions().canClearAll());
        controller.requestScan();
        controller.prepare(new ReviewTilePreparation.ViewportPriority(0, 0));
        assertEquals(0, preparation.starts);
        assertEquals(0, captures);
        assertTrue(workers.isEmpty());
        assertEquals("Provider permission is unknown.", controller.view().capabilities().orElseThrow().localAnalysis().reason());
        controller.confirmReset(controller.previewReset(ResetScope.ALL).orElseThrow());
        pumpUntil(() -> controller.view().savedAreas().isEmpty());
        assertTrue(store.view().marks().isEmpty());
    }

    @Test void unknownOsmCoverageStaysSeparateFromImageryAndTypedFailuresRetainResults() throws Exception {
        open(ALLOWED);
        exclusion = ReviewScanResult.Coverage.UNKNOWN_OSM;
        finding = null;
        controller.requestScan();
        runWorker();
        assertMask(DOWNLOAD, controller.view().coverage().get(ReviewScanResult.Coverage.UNKNOWN_OSM));
        assertMask(empty(), controller.view().scanUncovered());
        captureFailure = new ReviewScanSnapshot.CoordinateSupportException();
        controller.requestScan();
        runWorker();
        assertEquals(Failure.UNSUPPORTED_COORDINATES, controller.view().failure());
        assertMask(DOWNLOAD, controller.view().coverage().get(ReviewScanResult.Coverage.UNKNOWN_OSM));
    }

    @Test void localOnlyScanReportsTheLocallyVerifiedCoverageWithoutBackgroundAcquisition() throws Exception {
        open(new ReviewSourceCapabilities(ReviewSourceCapabilities.Permission.allow(),
                ReviewSourceCapabilities.Permission.allow(),
                ReviewSourceCapabilities.Permission.deny("Background acquisition unavailable.")));
        assertFalse(controller.view().actions().canPrepare());
        controller.prepare(new ReviewTilePreparation.ViewportPriority(0, 0));
        assertEquals(0, preparation.starts);
        controller.requestScan();
        runWorker();
        assertEquals(State.IDLE, controller.view().preparationState());
        identities.put(LEFT, new TileIdentity(SOURCE, LEFT, "3".repeat(64)));
        controller.requestScan();
        runWorker();
        assertEquals(ScanState.COMPLETE, controller.view().scanState(), "Another manual local scan takes a fresh binding");
    }

    @Test void savedAreaSelectionWithoutScanCannotCarryAStatusActionAcrossLayers() throws Exception {
        open(ALLOWED);
        store.mark(SOURCE.scope(), finding.footprint(), ReviewStatus.DONE).join();
        controller.setFilter(Optional.empty());
        settlePresentation();
        controller.select(controller.view().savedAreas().get(0).key());
        assertTrue(controller.view().actions().canMarkSelected());
        controller.setContext(context(new Object(), SOURCE, DOWNLOAD, 2));
        assertFalse(controller.view().actions().canMarkSelected());
        controller.markSelected(ReviewStatus.TO_REVIEW);
        assertEquals(ReviewStatus.DONE, store.view().marks().get(0).status());
    }

    @Test void partialAndEmptyLocalScansRemainIndependentOfAcquisition() throws Exception {
        open(new ReviewSourceCapabilities(ReviewSourceCapabilities.Permission.allow(),
                ReviewSourceCapabilities.Permission.allow(),
                ReviewSourceCapabilities.Permission.deny("Background acquisition unavailable.")));
        identities.remove(RIGHT);
        controller.requestScan();
        runWorker();
        assertEquals(ScanState.PARTIAL, controller.view().scanState());
        assertMask(RIGHT_AREA, controller.view().scanUncovered());
        identities.clear();
        controller.requestScan();
        runWorker();
        assertEquals(ScanState.NO_LOCAL_IMAGERY, controller.view().scanState());
        assertMask(DOWNLOAD, controller.view().scanUncovered());
        assertTrue(controller.view().stale());
        assertEquals(1, detections);
        identities.putAll(BOTH);
        controller.requestScan();
        runWorker();
        assertEquals(ScanState.COMPLETE, controller.view().scanState());
        assertFalse(controller.view().stale());
        assertEquals(0, preparation.starts);
    }

    @Test void clearingWithoutSavedDecisionsCannotCreateAStoreAfterRetentionIsRevoked() throws Exception {
        open(ALLOWED);
        var denied = ReviewSourceCapabilities.Permission.deny("Retention unavailable.");
        resolvedCapabilities = new ReviewSourceCapabilities(ReviewSourceCapabilities.Permission.allow(), denied, denied);
        controller.setContext(context(layer, SOURCE, DOWNLOAD, 1));
        assertFalse(controller.view().actions().canClearAll());
        assertTrue(controller.previewReset(ResetScope.ALL).isEmpty());
        assertFalse(Files.exists(directory.resolve("review")));
    }

    @Test void queuedResultIsDiscardedAfterRelevantEdit() throws Exception {
        open(ALLOWED);
        controller.requestScan();
        runWorker();
        assertEquals(1, controller.view().rows().size());
        finding = null;
        controller.requestScan();
        workers.removeFirst().run();
        controller.setContext(context(layer, SOURCE, DOWNLOAD, 2));
        pump();
        assertTrue(controller.view().stale());
        assertEquals(Failure.CONTEXT_CHANGED, controller.view().failure());
        assertEquals(1, controller.view().rows().size());
    }

    @Test void savedAreasFollowCurrentSourceWhileStaleFindingsKeepTheirSource() throws Exception {
        open(ALLOWED);
        controller.requestScan();
        runWorker();
        var oldRow = controller.view().rows().get(0);
        var nextSource = new ScanSource(new FeatureScope("fixture", "heatmap", "run"),
                SOURCE.generation(), "blue", 16);
        store.mark(nextSource.scope(), RIGHT_AREA, ReviewStatus.DONE).join();
        controller.setContext(new Context(layer, Optional.of(nextSource), DOWNLOAD, 2, options(), Set.of(),
                ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
        settlePresentation();
        assertTrue(controller.view().stale());
        assertEquals(SOURCE.scope(), controller.view().rows().get(0).scope());
        assertEquals(nextSource.scope(), controller.view().savedAreas().get(0).scope());
        assertMask(RIGHT_AREA, controller.view().savedAreas().get(0).footprint());
        controller.select(oldRow.key());
        assertFalse(controller.view().actions().canMarkSelected());
    }

    @Test void geographicRowsRequireDetachedCompositionBeforePublication() throws Exception {
        open(ALLOWED);
        controller.requestScan();
        workers.removeFirst().run();
        pump();
        assertEquals(ScanState.SCANNING, controller.view().scanState());
        assertTrue(controller.view().rows().isEmpty());
        assertFalse(presentation.isEmpty(), "Publication composition was not dispatched off the owner");
        settlePresentation();
        assertEquals(ScanState.COMPLETE, controller.view().scanState());
        assertEquals(1, controller.view().rows().size());
    }

    private enum CacheEvent { REPLACE, REMOVE, SAME_DIGEST, UNRELATED, GENERATION_ROUND_TRIP, COORDINATOR_CLOSE, CANCEL, CONTROLLER_CLOSE }

    @ParameterizedTest
    @EnumSource(CacheEvent.class)
    void consumedOriginalStaysBoundUntilDetachedRowsArePublished(CacheEvent event) throws Exception {
        byte[] original = png(9);
        byte[] changed = png(11);
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("tiles"), classifier);
        var transports = new AtomicInteger();
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            transports.incrementAndGet();
            return new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png",
                    event == CacheEvent.SAME_DIGEST ? original : changed, null, Duration.ZERO, "");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), original);
            cache.write(cacheRequest(RIGHT, TileCachePolicy.USE_CACHE), original);
            open(ALLOWED, new ManagedReviewRasterReader(coordinator), true);
            controller.requestScan();
            runWorker();
            assertEquals(ScanState.COMPLETE, controller.view().scanState());
            var previous = controller.view().rows();
            assertFalse(previous.isEmpty());
            finding = null; // Distinguish a new empty result from the prior published finding.
            controller.requestScan();
            workers.removeFirst().run();
            pump();
            assertEquals(ScanState.SCANNING, controller.view().scanState());
            while (!presentation.isEmpty()) presentation.removeFirst().run();
            assertEquals(previous, controller.view().rows());

            switch (event) {
                case REPLACE, SAME_DIGEST, UNRELATED -> {
                    ManagedTileAddress address = event == CacheEvent.UNRELATED
                            ? new ManagedTileAddress("ride", "hot", 16, LEFT.x() - 1, LEFT.y()) : LEFT;
                    assertTrue(coordinator.fetch(cacheRequest(address, TileCachePolicy.BYPASS_READ_ALLOW_WRITE),
                            CredentialSnapshot.fromConfig(null)).toCompletableFuture()
                            .get(5, TimeUnit.SECONDS).usable());
                    assertEquals(1, transports.get());
                }
                case REMOVE -> {
                    Path path = cache.path(SOURCE.generation(), LEFT);
                    Files.write(path, new byte[] {1, 2, 3});
                    assertTrue(cache.read(cacheRequest(LEFT, TileCachePolicy.USE_CACHE)).isEmpty());
                    assertFalse(Files.exists(path));
                }
                case GENERATION_ROUND_TRIP -> {
                    coordinator.updateActiveGeneration(new ManagedTileGeneration(SOURCE.generation().value() + 1));
                    coordinator.updateActiveGeneration(SOURCE.generation());
                }
                case COORDINATOR_CLOSE -> coordinator.close();
                case CANCEL -> controller.cancelScan();
                case CONTROLLER_CLOSE -> controller.close();
            }

            settlePresentation();
            switch (event) {
                case REPLACE, REMOVE, GENERATION_ROUND_TRIP, COORDINATOR_CLOSE -> {
                    assertEquals(ScanState.FAILED, controller.view().scanState());
                    assertEquals(Failure.CHANGED_IMAGERY, controller.view().failure());
                    assertTrue(controller.view().stale());
                    assertEquals(previous, controller.view().rows());
                }
                case SAME_DIGEST, UNRELATED -> {
                    assertEquals(ScanState.COMPLETE, controller.view().scanState());
                    assertTrue(controller.view().rows().isEmpty());
                }
                case CANCEL -> {
                    assertEquals(ScanState.CANCELLED, controller.view().scanState());
                    assertEquals(previous, controller.view().rows());
                }
                case CONTROLLER_CLOSE -> assertEquals(previous, controller.view().rows());
            }
            assertEquals(2, detections);
            assertEquals(switch (event) { case REPLACE, SAME_DIGEST, UNRELATED -> 1; default -> 0; },
                    transports.get());
        }
    }

    @Test void emptyResultCannotPublishAfterGenerationRoundTrip() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("empty-tiles"), classifier);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Local scan must not use transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            open(ALLOWED, new ManagedReviewRasterReader(coordinator), true);
            controller.requestScan();
            workers.removeFirst().run();
            coordinator.updateActiveGeneration(new ManagedTileGeneration(SOURCE.generation().value() + 1));
            coordinator.updateActiveGeneration(SOURCE.generation());
            settlePresentation();
            assertEquals(ScanState.FAILED, controller.view().scanState());
            assertEquals(Failure.CHANGED_IMAGERY, controller.view().failure());
            assertEquals(0, detections);
        }
    }

    @Test void emptySnapshotRemainsValidWhenMissingTileArrivesBeforePublication() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("arrival-tiles"), classifier);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Local scan must not use transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            open(ALLOWED, new ManagedReviewRasterReader(coordinator), true);
            controller.requestScan();
            workers.removeFirst().run();
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), png(9));
            settlePresentation();
            assertEquals(ScanState.NO_LOCAL_IMAGERY, controller.view().scanState());
            assertEquals(0, detections);
        }
    }

    @Test void displayedOriginalsRunTheDetectorAndRescanWithSessionMarksOnly() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("live-tiles"), classifier);
        var transports = new AtomicInteger();
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            transports.incrementAndGet();
            throw new AssertionError("Review scan must not use transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), png(256));
            var reader = new ManagedReviewRasterReader(coordinator);
            startLiveController(reader);
            var registration = new ReviewRasterRegistration("EPSG:3857", 250, -90);
            var clicked = new Footprint(registration.toMap(DOWNLOAD.area()));
            var context = context(layer, SOURCE, clicked, 1);
            requestLive(context, registration, DOWNLOAD, Set.of(LEFT, RIGHT), Set.of(LEFT), () -> true);
            runWorker();
            assertEquals(ScanState.PARTIAL, controller.view().scanState());
            assertEquals(1, detections);
            var missing = controller.view().coverage().get(ReviewScanResult.Coverage.UNKNOWN_IMAGERY).area();
            var right = registration.toMap(RIGHT_AREA.area()).getBounds2D();
            var left = registration.toMap(LEFT_AREA.area()).getBounds2D();
            assertTrue(missing.contains(right.getCenterX(), right.getCenterY()));
            assertFalse(missing.contains(left.getCenterX(), left.getCenterY()));
            assertFalse(controller.view().rows().isEmpty());
            var nativeLongitude = ReviewScanSnapshot.tileBounds(LEFT).getCenterX();
            var expected = registration.toMap(new org.openstreetmap.josm.data.coor.LatLon(0, nativeLongitude));
            var row = controller.view().rows().get(0);
            assertEquals(expected.lon(), row.portions().get(0).points().get(0).lon(), 0.00002);
            controller.navigate(1);
            assertTrue(controller.view().selectedArea().isPresent());
            assertMask(clicked, controller.view().scanFootprint());
            controller.markSelected(ReviewStatus.DONE);
            settlePresentation();
            assertTrue(controller.view().rows().isEmpty());

            requestLive(context, registration, DOWNLOAD, Set.of(LEFT, RIGHT), Set.of(LEFT), () -> true);
            runWorker();
            assertEquals(2, detections);
            assertTrue(controller.view().rows().isEmpty());
            assertEquals(ReviewStatus.DONE, controller.view().savedAreas().get(0).status());
            controller.confirmReset(controller.previewReset(ResetScope.DOWNLOADED_AREA).orElseThrow());
            settlePresentation();
            assertFalse(controller.view().rows().isEmpty());

            cache.write(cacheRequest(RIGHT, TileCachePolicy.USE_CACHE), blankPng());
            requestLive(context, registration, DOWNLOAD, Set.of(LEFT, RIGHT), Set.of(LEFT, RIGHT), () -> true);
            runWorker();
            assertEquals(ScanState.COMPLETE, controller.view().scanState());
            assertFalse(controller.view().rows().isEmpty());

            requestLive(context(layer, SOURCE, new Footprint(registration.toMap(RIGHT_AREA.area())), 1),
                    registration, RIGHT_AREA, Set.of(RIGHT), Set.of(RIGHT), () -> true);
            runWorker();
            assertEquals(ScanState.COMPLETE, controller.view().scanState());
            assertEquals(4, detections);
            assertTrue(controller.view().rows().isEmpty());
            assertEquals(0, transports.get());
            assertEquals(0, storeOpens);
            assertEquals(0, preparation.starts);
            assertFalse(Files.exists(directory.resolve("review")));
        }
    }

    @Test void recordedScanCopiesOnlyBoundOriginalBytesAndReportsActualPublication() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("live-tiles"), classifier);
        byte[] original = png(256);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Recording must not use transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), original);
            startLiveController(new ManagedReviewRasterReader(coordinator));
            var outcomes = new java.util.ArrayList<ReviewScanEvidence.Outcome>();
            var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
            var context = context(layer, SOURCE, DOWNLOAD, 1);
            Path spool = directory.resolve("recorded");
            requestLive(context, registration, DOWNLOAD, Set.of(LEFT, RIGHT), Set.of(LEFT), () -> true,
                    new DataSet(), recording(spool, outcomes));
            workers.removeFirst().run();
            assertTrue(outcomes.isEmpty());
            settlePresentation();
            assertEquals(List.of(new ReviewScanEvidence.Outcome(ScanState.PARTIAL, Failure.NONE, true, true)),
                    outcomes);
            try (var originals = Files.list(spool.resolve("tiles"))) {
                var files = originals.toList();
                assertEquals(1, files.size());
                org.junit.jupiter.api.Assertions.assertArrayEquals(original, Files.readAllBytes(files.get(0)));
            }
            assertTrue(Files.readString(spool.resolve("tiles.json")).contains("not-identified"));
            assertTrue(Files.readString(spool.resolve("scan.json")).contains("source-native"));

            requestLive(context, registration, DOWNLOAD, Set.of(LEFT), Set.of(LEFT), () -> false,
                    new DataSet(), recording(directory.resolve("stale"), outcomes));
            runWorker();
            assertEquals(new ReviewScanEvidence.Outcome(ScanState.CANCELLED, Failure.CONTEXT_CHANGED, false, true),
                    outcomes.get(1));
        }
    }

    @Test void changingScanSettingsCancelsOnlyTheOldAttemptAndPreservesItsRecording() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("live-settings"), classifier);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Unexpected transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), png(256));
            startLiveController(new ManagedReviewRasterReader(coordinator));
            var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
            var original = context(layer, SOURCE, LEFT_AREA, 1);
            var next = new Context(original.layerKey(), original.source(), original.downloaded(),
                    original.osmRevision(), new ReviewScanOptions(50, 8, ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS),
                    original.requiredAddresses(), original.provenance());
            var oldOutcomes = new java.util.ArrayList<ReviewScanEvidence.Outcome>();
            var newOutcomes = new java.util.ArrayList<ReviewScanEvidence.Outcome>();
            var oldSpool = directory.resolve("old-settings");
            var newSpool = directory.resolve("new-settings");
            var data = new DataSet();
            requestLive(original, registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), () -> true,
                    data, recording(oldSpool, oldOutcomes));
            workers.removeFirst().run();  // Completion still awaits the owner.
            controller.setLiveContext(original);
            assertEquals(ScanState.SCANNING, controller.view().scanState());

            controller.setLiveContext(next);
            assertEquals(ScanState.CANCELLED, controller.view().scanState());
            assertTrue(workers.isEmpty(), "Changing settings cannot start a scan");
            requestLive(next, registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), () -> true,
                    data, recording(newSpool, newOutcomes));
            runWorker();

            assertEquals(List.of(new ReviewScanEvidence.Outcome(ScanState.CANCELLED, Failure.CONTEXT_CHANGED,
                    false, true)), oldOutcomes);
            assertEquals(List.of(new ReviewScanEvidence.Outcome(ScanState.COMPLETE, Failure.NONE,
                    true, true)), newOutcomes);
            String originalInput = Files.readString(oldSpool.resolve("input.json"));
            String currentInput = Files.readString(newSpool.resolve("input.json"));
            assertTrue(originalInput.contains("\"traceSensitivity\":\"STANDARD\""));
            assertTrue(originalInput.contains("\"traceSensitivityPolicy\":\"ridge-standard-018-v4\""));
            assertTrue(currentInput.contains("\"traceSensitivity\":\"FAINT_CONTINUOUS\""));
            assertTrue(currentInput.contains("\"traceSensitivityPolicy\":\"ridge-faint-continuity-v5\""));
        }
    }

    @Test void recordingReportsQueuedCancellationAndCaptureFailureOnTheOwner() {
        var reader = new PreparedRasterReader() {
            @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                    CancellationToken token) { return Optional.empty(); }
            @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken token) {
                return Optional.empty();
            }
        };
        startLiveController(reader);
        var order = new java.util.ArrayList<String>();
        var outcomes = new java.util.ArrayList<ReviewScanEvidence.Outcome>();
        var ownerThread = Thread.currentThread();
        var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
        var clicked = context(layer, SOURCE, DOWNLOAD, 1);
        var captureFailure = new IllegalStateException("private synthetic sentinel");
        var first = directory.resolve("queued-cancelled");
        controller.requestLiveScan(clicked, registration, (context, lease, token) -> {
            throw new AssertionError("A cancelled queued scan must never capture input");
        }, () -> true, () -> true, new DataSet(), recording(first, outcomes));
        controller.cancelScan();
        runWorker();
        assertFalse(Files.exists(first));
        assertEquals(new ReviewScanEvidence.Outcome(ScanState.CANCELLED, Failure.NONE, false, false), outcomes.get(0));

        var failed = directory.resolve("snapshot-failed");
        controller.requestLiveScan(clicked, registration, (context, lease, token) -> {
            throw captureFailure;
        }, () -> true, () -> true, new DataSet(), new ReviewScanEvidence.Recording() {
            @Override public Path directory() { return failed; }
            @Override public void phase(String stage) { order.add(stage); }
            @Override public void problem(String stage, Throwable error) {
                assertTrue(error == captureFailure);
                order.add(stage + "-problem");
            }
            @Override public void finished(ReviewScanEvidence.Outcome outcome) {
                assertTrue(Thread.currentThread() == ownerThread);
                outcomes.add(outcome);
                order.add("recording-finished");
            }
        });
        runWorker();
        assertEquals(new ReviewScanEvidence.Outcome(ScanState.FAILED, Failure.SNAPSHOT_FAILED, false, true),
                outcomes.get(1));
        assertEquals(List.of("opening-local-raster-lease", "scan-queued", "worker-started", "capturing-input",
                "capturing-input-problem", "worker-stopped", "owner-received-scan", "recording-finished"), order);
    }

    private static ReviewScanEvidence.Recording recording(Path path,
            List<ReviewScanEvidence.Outcome> outcomes) {
        return new ReviewScanEvidence.Recording() {
            @Override public Path directory() { return path; }
            @Override public void finished(ReviewScanEvidence.Outcome outcome) { outcomes.add(outcome); }
        };
    }

    @Test void ownerResolvesCancellationWhileTheRecordingWorkerIsStillInCapture() throws Exception {
        var reader = new PreparedRasterReader() {
            @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                    CancellationToken token) { return Optional.empty(); }
            @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken token) {
                return Optional.empty();
            }
        };
        startLiveController(reader);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var immediate = new java.util.ArrayList<ReviewScanEvidence.Outcome>();
        var quiescent = new java.util.ArrayList<ReviewScanEvidence.Outcome>();
        var path = directory.resolve("cancel-in-capture");
        var ownerThread = Thread.currentThread();
        var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
        controller.requestLiveScan(context(layer, SOURCE, DOWNLOAD, 1), registration, (context, lease, token) -> {
            entered.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException stopped) {
                throw new AssertionError(stopped);
            }
            throw new java.util.concurrent.CancellationException();
        }, () -> true, () -> true, new DataSet(), new ReviewScanEvidence.Recording() {
            @Override public Path directory() { return path; }
            @Override public void resolved(ReviewScanEvidence.Outcome outcome) {
                assertSame(ownerThread, Thread.currentThread());
                immediate.add(outcome);
            }
            @Override public void finished(ReviewScanEvidence.Outcome outcome) {
                assertSame(ownerThread, Thread.currentThread());
                quiescent.add(outcome);
            }
        });
        var background = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var pending = background.submit(workers.removeFirst());
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                controller.cancelScan();
                assertEquals(List.of(new ReviewScanEvidence.Outcome(ScanState.CANCELLED, Failure.NONE, false, false)),
                        immediate);
                assertTrue(quiescent.isEmpty());
                assertFalse(Files.exists(path));
            } finally {
                release.countDown();
            }
            pending.get(5, TimeUnit.SECONDS);
            pump();
            assertEquals(List.of(new ReviewScanEvidence.Outcome(ScanState.CANCELLED, Failure.NONE, false, true)),
                    quiescent);
            assertEquals(1, immediate.size());
        } finally {
            background.shutdownNow();
        }
    }

    @Test void outOfOrderLiveAttemptsAndCloseNeverPublishTheOldRows() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("live-tiles"), classifier);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Unexpected transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), png(256));
            cache.write(cacheRequest(RIGHT, TileCachePolicy.USE_CACHE), blankPng());
            startLiveController(new ManagedReviewRasterReader(coordinator));
            var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
            var first = context(layer, SOURCE, LEFT_AREA, 1);
            var second = context(layer, SOURCE, RIGHT_AREA, 1);
            requestLive(first, registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), () -> true);
            workers.removeFirst().run(); // Hold the first completion until the second attempt takes ownership.
            var late = ownerEvents.remove();
            requestLive(second, registration, RIGHT_AREA, Set.of(RIGHT), Set.of(RIGHT), () -> true);
            runWorker();
            late.run();
            assertMask(RIGHT_AREA, controller.view().scanFootprint());
            assertTrue(controller.view().rows().isEmpty());

            var current = new java.util.concurrent.atomic.AtomicBoolean(true);
            requestLive(first, registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), current::get);
            workers.removeFirst().run();
            pump();
            current.set(false); // The active layer was swapped before rows could publish.
            settlePresentation();
            assertEquals(ScanState.CANCELLED, controller.view().scanState());
            assertMask(RIGHT_AREA, controller.view().scanFootprint());

            requestLive(first, registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), () -> true);
            workers.removeFirst().run();
            int beforeClose = notifications;
            controller.close();
            settlePresentation();
            assertEquals(beforeClose, notifications);
        }
    }

    @Test void aBlankScanWithOnlyBoundaryMarginRemainsUnassessed() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("live-tiles"), classifier);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Unexpected transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), blankPng());
            startLiveController(new ManagedReviewRasterReader(coordinator));
            var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
            var narrow = new Footprint(new Area(new Rectangle2D.Double(.001, -.003, .00002, .002)));
            controller.requestLiveScan(context(layer, SOURCE, narrow, 1), registration, (context, reader, token) -> {
                var identity = reader.identify(SOURCE, LEFT, token).orElseThrow();
                return new ReviewScanInput(SOURCE, options(), narrow, empty(), empty(), empty(), narrow, empty(),
                        Optional.of(HighwayGapDetector.comparisonSupport(options())), List.of(),
                        Set.of(LEFT), Map.of(LEFT, identity), "verified-strip");
            }, () -> true, () -> true, new DataSet());
            runWorker();
            assertEquals(ScanState.PARTIAL, controller.view().scanState());
            assertMask(narrow, controller.view().coverage().get(ReviewScanResult.Coverage.BOUNDARY_MARGIN));
            assertTrue(controller.view().coverage().get(ReviewScanResult.Coverage.ASSESSED).area().isEmpty());

            requestLive(context(layer, SOURCE, LEFT_AREA, 1), registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), () -> true);
            runWorker();
            assertEquals(ScanState.COMPLETE, controller.view().scanState());
            assertFalse(controller.view().coverage().get(ReviewScanResult.Coverage.ASSESSED).area().isEmpty());
            assertTrue(controller.view().rows().isEmpty());
        }
    }

    @Test void rejectedReplacementLeavesThePreviousLiveReviewInspectable() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("live-replacement"), classifier);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Unexpected transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), png(256));
            cache.write(cacheRequest(RIGHT, TileCachePolicy.USE_CACHE), blankPng());
            startLiveController(new ManagedReviewRasterReader(coordinator));
            var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
            var first = context(layer, SOURCE, DOWNLOAD, 1);
            requestLive(first, registration, DOWNLOAD, Set.of(LEFT, RIGHT), Set.of(LEFT), () -> true);
            runWorker();
            var key = controller.view().rows().get(0).key();
            controller.select(key);
            var original = controller.findingReport(key).orElseThrow();
            assertTrue(original.contains("scan=PARTIAL"));
            // Reject once at the final dataset lock and once at the earlier owner check.
            for (boolean validOnOwner : List.of(true, false)) {
                requestLive(context(layer, SOURCE, RIGHT_AREA, 2), registration, RIGHT_AREA,
                        Set.of(RIGHT), Set.of(RIGHT), () -> validOnOwner, new DataSet(), null, () -> false);
                assertTrue(controller.findingReport(key).isEmpty());
                runWorker();
                assertEquals(ScanState.CANCELLED, controller.view().scanState());
                assertEquals(Failure.CONTEXT_CHANGED, controller.view().failure());
                assertFalse(controller.view().stale());
                assertEquals(first, controller.retainedLiveReview().orElseThrow());
                assertTrue(controller.view().actions().canMarkSelected());
                assertEquals(original, controller.findingReport(key).orElseThrow());
            }
            controller.invalidateLiveCoverage(LEFT_AREA);
            assertTrue(controller.retainedLiveReview().isEmpty());
            assertTrue(controller.findingReport(key).isEmpty());
        }
    }

    @Test void livePublicationRechecksTheOsmRevisionInsideTheRasterLease() {
        var current = new java.util.concurrent.atomic.AtomicBoolean(true);
        var released = new java.util.concurrent.atomic.AtomicBoolean();
        var enteredPublication = new java.util.concurrent.atomic.AtomicBoolean();
        PreparedRasterReader reader = new PreparedRasterReader.ScanLease() {
            @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                    CancellationToken token) {
                return Optional.of(LEFT_ID);
            }

            @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken token) {
                return Optional.of(new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB));
            }

            @Override public ScanLease openScan(ScanSource source) { return this; }

            @Override public boolean publishIfCurrent(Runnable commit) {
                enteredPublication.set(true);
                current.set(false); // The edit arrived while acquiring the imagery lease's publication lock.
                commit.run();
                return true;
            }

            @Override public void close() { released.set(true); }
        };
        startLiveController(reader);
        var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
        requestLive(context(layer, SOURCE, LEFT_AREA, 1), registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), current::get);
        runWorker();
        assertTrue(enteredPublication.get());
        assertTrue(released.get());
        assertEquals(ScanState.CANCELLED, controller.view().scanState());
        assertEquals(Failure.CONTEXT_CHANGED, controller.view().failure());
        assertTrue(controller.view().scanFootprint().area().isEmpty());
    }

    @Test void livePublicationRefusesAnInProgressDatasetWriteBeforeItsEvents() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("live-tiles"), classifier);
        var data = new DataSet();
        var writeHeld = new CountDownLatch(1);
        var releaseWrite = new CountDownLatch(1);
        var background = java.util.concurrent.Executors.newFixedThreadPool(2);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Unexpected transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), blankPng());
            startLiveController(new ManagedReviewRasterReader(coordinator));
            var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
            var view = context(layer, SOURCE, LEFT_AREA, 1);
            requestLive(view, registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), () -> true, data);
            workers.removeFirst().run();
            pump();
            presentation.removeFirst().run();
            var finishPublication = ownerEvents.remove();

            var writer = background.submit(() -> {
                data.beginUpdate();
                try {
                    writeHeld.countDown();
                    assertTrue(releaseWrite.await(5, TimeUnit.SECONDS));
                } finally {
                    data.endUpdate();
                }
                return null;
            });
            assertTrue(writeHeld.await(5, TimeUnit.SECONDS));
            try {
                // Both revision guards remain true while beginUpdate has yet to emit its events.
                background.submit(finishPublication).get(2, TimeUnit.SECONDS);
                assertEquals(ScanState.CANCELLED, controller.view().scanState());
                assertEquals(Failure.CONTEXT_CHANGED, controller.view().failure());
                assertTrue(controller.view().scanFootprint().area().isEmpty());
            } finally {
                releaseWrite.countDown();
                writer.get(5, TimeUnit.SECONDS);
            }

            requestLive(view, registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), () -> true, data);
            runWorker();
            assertEquals(ScanState.COMPLETE, controller.view().scanState());
            assertMask(LEFT_AREA, controller.view().scanFootprint());
        } finally {
            releaseWrite.countDown();
            background.shutdownNow();
        }
    }

    @Test void closingLivePanelDuringAnOriginalReadReleasesTheLeaseAndDiscardsCompletion() throws Exception {
        var enteredRead = new java.util.concurrent.CountDownLatch(1);
        var continueRead = new java.util.concurrent.CountDownLatch(1);
        var leaseClosed = new java.util.concurrent.atomic.AtomicBoolean();
        PreparedRasterReader reader = new PreparedRasterReader() {
            @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                    CancellationToken token) {
                return Optional.of(LEFT_ID);
            }

            @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken token) {
                throw new AssertionError("The live attempt must read through its lease");
            }

            @Override public ScanLease openScan(ScanSource source) {
                return new ScanLease() {
                    @Override public Optional<TileIdentity> identify(ScanSource scanSource, ManagedTileAddress address,
                            CancellationToken token) {
                        return Optional.of(LEFT_ID);
                    }

                    @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken token) {
                        enteredRead.countDown();
                        try {
                            if (!continueRead.await(5, TimeUnit.SECONDS)) throw new AssertionError("Read was not released");
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(interrupted);
                        }
                        return Optional.empty();
                    }

                    @Override public boolean publishIfCurrent(Runnable commit) {
                        throw new AssertionError("The closed session must not publish");
                    }

                    @Override public void close() { leaseClosed.set(true); }
                };
            }
        };
        startLiveController(reader);
        var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
        requestLive(context(layer, SOURCE, LEFT_AREA, 1), registration, LEFT_AREA, Set.of(LEFT), Set.of(LEFT), () -> true);
        var background = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var pending = background.submit(workers.removeFirst());
            assertTrue(enteredRead.await(5, TimeUnit.SECONDS));
            int beforeClose = notifications;
            controller.close();
            assertTrue(leaseClosed.get());
            continueRead.countDown();
            pending.get(5, TimeUnit.SECONDS);
            settlePresentation();
            assertEquals(beforeClose, notifications);
        } finally {
            continueRead.countDown();
            background.shutdownNow();
        }
    }

    @Test void registeredLiveScanPublishesOnlyRetainedFindingsAndRecordsPartialCoverage() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("live-capacity"), classifier);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Unexpected transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), png(256));
            cache.write(cacheRequest(RIGHT, TileCachePolicy.USE_CACHE), png(256));
            startLiveController(new ManagedReviewRasterReader(coordinator), new HighwayGapDetector(64, 1));
            var registration = new ReviewRasterRegistration("EPSG:3857", 18, -24);
            var clicked = context(layer, SOURCE, new Footprint(registration.toMap(DOWNLOAD.area())), 1);
            Path spool = directory.resolve("partial-recording");
            var outcomes = new java.util.ArrayList<ReviewScanEvidence.Outcome>();
            requestLive(clicked, registration, DOWNLOAD, Set.of(LEFT, RIGHT), Set.of(LEFT, RIGHT), () -> true,
                    new DataSet(), recording(spool, outcomes));
            runWorker();

            var view = controller.view();
            assertEquals(ScanState.PARTIAL, view.scanState());
            assertEquals(1, view.rows().size());
            var skipped = view.coverage().get(ReviewScanResult.Coverage.CAPACITY).area().getBounds2D();
            assertTrue(controller.explainAt(skipped.getCenterX(), skipped.getCenterY()).startsWith("Unassessed here."));
            assertEquals(List.of(new ReviewScanEvidence.Outcome(ScanState.PARTIAL, Failure.NONE, true, true)), outcomes);
            assertTrue(Files.readString(spool.resolve("map-result.json")).contains("\"CAPACITY\""));
        }
    }

    private void startLiveController(PreparedRasterReader reader) {
        startLiveController(reader, new HighwayGapDetector());
    }

    private void startLiveController(PreparedRasterReader reader, HighwayGapDetector detector) {
        controller = new HighwayReviewController(preparation, ReviewSourceCapabilities::resolve, reader,
                (context, lease, token) -> { throw new AssertionError("Prepared capture is unrelated"); },
                (input, lease, token, progress) -> {
                    detections++;
                    return detector.detect(input, lease, token, progress);
                }, allowCreation -> {
                    storeOpens++;
                    throw new AssertionError("A session scan must never open the persistent store");
                }, workers::add, presentation::add, ownerEvents::add, view -> notifications++);
    }

    private void requestLive(Context clicked, ReviewRasterRegistration registration, Footprint nativeBounds,
            Set<ManagedTileAddress> eligible, Set<ManagedTileAddress> displayed, java.util.function.BooleanSupplier current) {
        requestLive(clicked, registration, nativeBounds, eligible, displayed, current, new DataSet());
    }

    private void requestLive(Context clicked, ReviewRasterRegistration registration, Footprint nativeBounds,
            Set<ManagedTileAddress> eligible, Set<ManagedTileAddress> displayed, java.util.function.BooleanSupplier current,
            DataSet data) {
        requestLive(clicked, registration, nativeBounds, eligible, displayed, current, data, null);
    }

    private void requestLive(Context clicked, ReviewRasterRegistration registration, Footprint nativeBounds,
            Set<ManagedTileAddress> eligible, Set<ManagedTileAddress> displayed, java.util.function.BooleanSupplier current,
            DataSet data, ReviewScanEvidence.Recording recording) {
        requestLive(clicked, registration, nativeBounds, eligible, displayed, current, data, recording, current);
    }

    private void requestLive(Context clicked, ReviewRasterRegistration registration, Footprint nativeBounds,
            Set<ManagedTileAddress> eligible, Set<ManagedTileAddress> displayed, java.util.function.BooleanSupplier current,
            DataSet data, ReviewScanEvidence.Recording recording, java.util.function.BooleanSupplier publicationCurrent) {
        controller.requestLiveScan(clicked, registration, (context, lease, token) -> {
            var manifest = new java.util.HashMap<ManagedTileAddress, TileIdentity>();
            Area missing = nativeBounds.area();
            for (var address : displayed) {
                manifest.put(address, lease.identify(SOURCE, address, token).orElseThrow());
                missing.subtract(new Area(ReviewScanSnapshot.tileBounds(address)));
            }
            var assessed = nativeBounds.area();
            assessed.subtract(missing);
            return new ReviewScanInput(SOURCE, context.options(), nativeBounds, new Footprint(assessed),
                    new Footprint(missing), empty(), empty(), empty(),
                    Optional.of(HighwayGapDetector.comparisonSupport(context.options())), List.of(),
                    eligible, manifest, "detached-live-revision");
        }, current, publicationCurrent, data, recording);
    }

    private static byte[] blankPng() throws Exception {
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }

    private static TileRequest cacheRequest(ManagedTileAddress address, TileCachePolicy policy) {
        return new TileRequest(address, SOURCE.generation(), TilePurpose.MANAGED_DISPLAY,
                policy, Instant.now().plusSeconds(20), new CancellationToken());
    }

    private static byte[] png(int x) throws Exception {
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) image.setRGB(x, y, 0xffff7800);
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }

    @Test void staleDetachedRowsCannotPublishAfterTheStatusRevisionChanges() throws Exception {
        open(ALLOWED);
        store.mark(SOURCE.scope(), finding.footprint(), ReviewStatus.IGNORED).join();
        controller.requestScan();
        workers.removeFirst().run();
        pump();
        presentation.removeFirst().run();
        pump();
        assertEquals(ScanState.SCANNING, controller.view().scanState());
        var reset = controller.previewReset(ResetScope.ALL).orElseThrow();
        controller.confirmReset(reset);
        // Hold the older geometry callback until the actual store write completed.
        Runnable statusCallback = ownerEvents.poll(5, TimeUnit.SECONDS);
        assertNotNull(statusCallback);
        statusCallback.run();
        settlePresentation();
        assertEquals(ScanState.COMPLETE, controller.view().scanState());
        assertEquals(ReviewStatus.TO_REVIEW, controller.view().rows().get(0).status());
        assertTrue(controller.view().savedAreas().isEmpty());
    }

    @Test void preparationCoverageIsDetachedAndLateMasksCannotCrossLayers() throws Exception {
        open(ALLOWED);
        controller.prepare(new ReviewTilePreparation.ViewportPriority(0, 0));
        settlePresentation();
        preparation.publish(snapshot(preparation.current.runId(), preparation.current.input(), State.READY, BOTH));
        pump();
        assertEquals(State.CHECKING_LOCAL, controller.view().preparationState());
        assertMask(empty(), controller.view().preparationCovered());
        assertMask(empty(), controller.view().preparationUncovered());
        assertFalse(presentation.isEmpty());
        settlePresentation();
        assertEquals(State.READY, controller.view().preparationState());
        assertMask(DOWNLOAD, controller.view().preparationCovered());
        assertMask(empty(), controller.view().preparationUncovered());

        preparation.publish(snapshot(preparation.current.runId(), preparation.current.input(), State.INCOMPLETE,
                Map.of(LEFT, LEFT_ID)));
        pump();
        assertEquals(State.CHECKING_LOCAL, controller.view().preparationState());
        assertEquals(ReviewTilePreparation.Reason.NONE, controller.view().preparationReason());
        assertMask(empty(), controller.view().preparationCovered());
        assertMask(empty(), controller.view().preparationUncovered());
        controller.setContext(context(new Object(), SOURCE, DOWNLOAD, 2));
        settlePresentation();
        assertEquals(State.IDLE, controller.view().preparationState());
        assertMask(empty(), controller.view().preparationCovered());
        assertMask(DOWNLOAD, controller.view().preparationUncovered());
    }

    @Test void unknownRequiredAddressesCannotStartCaptureOrPreparation() throws Exception {
        open(ALLOWED);
        controller.setContext(new Context(layer, Optional.of(SOURCE), DOWNLOAD, 2, options(), Set.of(),
                ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
        assertFalse(controller.view().actions().canPrepare());
        assertFalse(controller.view().actions().canScan());
        controller.prepare(new ReviewTilePreparation.ViewportPriority(0, 0));
        controller.requestScan();
        assertEquals(0, preparation.starts);
        assertTrue(workers.isEmpty());
    }

    @Test void identicalDetachedFindingsStillCompleteEachManualAttempt() throws Exception {
        open(ALLOWED);
        fixedResult = new ReviewScanResult(List.of(finding), Map.of(ReviewScanResult.Coverage.ASSESSED, DOWNLOAD));
        controller.requestScan();
        runWorker();
        controller.requestScan();
        runWorker();
        assertEquals(2, detections);
        assertEquals(ScanState.COMPLETE, controller.view().scanState());
        assertFalse(controller.view().actions().canCancelScan());
    }

    @Test void outputCapacityWithAssessedGroundPublishesPartialEvenWithoutFindings() throws Exception {
        open(ALLOWED);
        fixedResult = new ReviewScanResult(List.of(), Map.of(
                ReviewScanResult.Coverage.ASSESSED, LEFT_AREA,
                ReviewScanResult.Coverage.CAPACITY, RIGHT_AREA));
        controller.requestScan();
        runWorker();

        assertEquals(ScanState.PARTIAL, controller.view().scanState());
        assertEquals(Failure.NONE, controller.view().failure());
        assertMask(LEFT_AREA, controller.view().coverage().get(ReviewScanResult.Coverage.ASSESSED));
        assertMask(RIGHT_AREA, controller.view().coverage().get(ReviewScanResult.Coverage.CAPACITY));
    }

    @Test void outputCapacityWithNoAssessedGroundRemainsARefusal() throws Exception {
        open(ALLOWED);
        fixedResult = new ReviewScanResult(List.of(), Map.of(
                ReviewScanResult.Coverage.ASSESSED, empty(),
                ReviewScanResult.Coverage.CAPACITY, DOWNLOAD));
        controller.requestScan();
        runWorker();

        assertEquals(ScanState.FAILED, controller.view().scanState());
        assertEquals(Failure.CAPACITY, controller.view().failure());
    }

    @Test void hostScopeFailureRetainsDownloadedFootprintForReset() throws Exception {
        open(ALLOWED);
        store.mark(SOURCE.scope(), RIGHT_AREA, ReviewStatus.DONE).join();
        controller.setContext(new Context(layer, Optional.of(SOURCE), DOWNLOAD, 2, options(), Set.of(),
                ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
        controller.scopeUnavailable(Failure.CAPACITY);
        assertEquals(Failure.CAPACITY, controller.view().failure());
        assertFalse(controller.view().actions().canScan());
        var reset = controller.previewReset(ResetScope.DOWNLOADED_AREA).orElseThrow();
        assertEquals(1, reset.affectedCount());
        assertMask(DOWNLOAD, reset.footprint().orElseThrow());
        controller.scopeUnavailable(Failure.NONE);
        assertEquals(Failure.NONE, controller.view().failure());
    }

    @Test void closeUnsubscribesAndDiscardsQueuedCallbacks() throws Exception {
        open(ALLOWED);
        controller.requestScan();
        workers.removeFirst().run();
        int beforeClose = notifications;
        controller.close();
        assertNull(preparation.listener);
        pump();
        assertEquals(beforeClose, notifications);
    }

    private void open(ReviewSourceCapabilities capabilities) throws Exception {
        identities.putAll(BOTH);
        PreparedRasterReader reader = new PreparedRasterReader() {
            @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                    CancellationToken token) {
                return Optional.ofNullable(identities.get(address));
            }
            @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken token) {
                throw new AssertionError("The fake detector owns no raster");
            }
        };
        open(capabilities, reader, false);
    }

    private void open(ReviewSourceCapabilities capabilities, PreparedRasterReader reader, boolean readOriginals) throws Exception {
        boolean existing = store != null;
        if (!existing) store = new ReviewAreaStore(directory.resolve("review"));
        resolvedCapabilities = capabilities;
        controller = new HighwayReviewController(preparation, source -> resolvedCapabilities, reader,
                (context, selectedReader, token) -> {
                    captures++;
                    if (captureFailure != null) throw captureFailure;
                    Map<ManagedTileAddress, TileIdentity> manifest = new java.util.HashMap<>();
                    for (var address : context.requiredAddresses())
                        selectedReader.identify(context.source().orElseThrow(), address, token)
                                .ifPresent(identity -> manifest.put(address, identity));
                    Area missing = context.downloaded().area();
                    for (var address : manifest.keySet()) missing.subtract(new Area(ReviewScanSnapshot.tileBounds(address)));
                    Area covered = context.downloaded().area();
                    covered.subtract(missing);
                    return new ReviewScanInput(context.source().orElseThrow(), options(), context.downloaded(),
                            new Footprint(covered), new Footprint(missing), empty(), empty(), empty(),
                            Optional.of(HighwayGapDetector.comparisonSupport(options())), List.of(),
                            context.requiredAddresses(), manifest, "detached-revision");
                }, (input, selectedReader, token, progress) -> {
                    detections++;
                    progress.accept(45);
                    if (readOriginals) for (var identity : input.tileManifest().values()) {
                        assertTrue(selectedReader.read(identity, token).isPresent());
                    }
                    if (fixedResult != null) return fixedResult;
                    var coverage = new java.util.EnumMap<ReviewScanResult.Coverage, Footprint>(ReviewScanResult.Coverage.class);
                    coverage.put(ReviewScanResult.Coverage.ASSESSED, exclusion == null ? input.assessable() : empty());
                    if (exclusion != null) coverage.put(exclusion, input.downloaded());
                    coverage.put(ReviewScanResult.Coverage.UNKNOWN_IMAGERY, input.unknownImagery());
                    return new ReviewScanResult(finding == null ? List.of() : List.of(finding), coverage);
                }, allowCreation -> {
                    storeOpens++;
                    assertEquals(!existing, allowCreation);
                    assertTrue(allowCreation || Files.exists(directory.resolve("review")));
                    return Optional.of(store);
                }, workers::add, presentation::add, ownerEvents::add, view -> notifications++);
        controller.setContext(context(layer, SOURCE, DOWNLOAD, 1));
        runWorker();
    }

    private void prepare(State state, Map<ManagedTileAddress, TileIdentity> manifest) {
        controller.prepare(new ReviewTilePreparation.ViewportPriority(0, 0));
        notifyPreparation(state, manifest);
    }

    private void notifyPreparation(State state, Map<ManagedTileAddress, TileIdentity> manifest) {
        preparation.publish(snapshot(preparation.current.runId(), preparation.current.input(), state, manifest));
        settlePresentation();
    }

    private void runWorker() {
        workers.removeFirst().run();
        settlePresentation();
    }

    private void settlePresentation() {
        pump();
        while (!presentation.isEmpty()) {
            presentation.removeFirst().run();
            pump();
        }
    }

    private void pump() {
        Runnable event;
        while ((event = ownerEvents.poll()) != null) event.run();
    }

    private void pumpUntil(java.util.function.BooleanSupplier condition) throws Exception {
        settlePresentation();
        while (!condition.getAsBoolean()) {
            var event = ownerEvents.poll(5, TimeUnit.SECONDS);
            assertNotNull(event, "No owner event advanced the test");
            event.run();
            settlePresentation();
        }
    }

    private static Context context(Object layer, ScanSource source, Footprint footprint, long osmRevision) {
        return new Context(layer, Optional.of(source), footprint, osmRevision, options(), Set.of(LEFT, RIGHT),
                ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
    }

    private static ReviewScanOptions options() { return new ReviewScanOptions(50, 8); }

    private static ReviewArea finding() {
        Rectangle2D rectangle = DOWNLOAD.area().getBounds2D();
        double x = rectangle.getX(), y = rectangle.getY(), w = rectangle.getWidth(), h = rectangle.getHeight();
        Footprint footprint = new Footprint(new Area(new Rectangle2D.Double(x + w / 4, y + h / 4, w / 2, h / 2)));
        return new ReviewArea(footprint, List.of(
                new SupportedPortion(Reason.MISSING_WAY, 100,
                        List.of(new GeographicPoint(x + w / 4, y + h / 3), new GeographicPoint(x + 3 * w / 4, y + h / 3)), footprint),
                new SupportedPortion(Reason.SUSPICIOUS_DEVIATION, 100,
                        List.of(new GeographicPoint(x + w / 4, y + 2 * h / 3), new GeographicPoint(x + 3 * w / 4, y + 2 * h / 3)), footprint)));
    }

    private static Footprint empty() { return new Footprint(new Area()); }

    private static Footprint union(Footprint left, Footprint right) {
        Area result = left.area();
        result.add(right.area());
        return new Footprint(result);
    }

    private static void assertMask(Footprint expected, Footprint actual) {
        assertNotNull(actual);
        assertTrue(expected.area().equals(actual.area()), "The geographic mask differs");
    }

    private static PreparationSnapshot snapshot(long run, Optional<PreparationInput> input,
            State state, Map<ManagedTileAddress, TileIdentity> manifest) {
        var missing = new java.util.HashSet<>(input.map(PreparationInput::eligibleAddresses).orElse(Set.of()));
        missing.removeAll(manifest.keySet());
        return new PreparationSnapshot(run, input, state,
                state == State.INCOMPLETE ? ReviewTilePreparation.Reason.IMAGERY_UNAVAILABLE
                        : ReviewTilePreparation.Reason.NONE,
                manifest, missing, Optional.empty());
    }

    private static final class FakePreparation implements HighwayReviewController.Preparation {
        private PreparationSnapshot current = HighwayReviewControllerTest.snapshot(0, Optional.empty(), State.IDLE, Map.of());
        private Consumer<PreparationSnapshot> listener;
        private int starts;

        @Override public PreparationSnapshot snapshot() { return current; }
        @Override public AutoCloseable subscribe(Consumer<PreparationSnapshot> callback) {
            listener = callback;
            return () -> listener = null;
        }
        @Override public void start(PreparationInput input) {
            starts++;
            publish(HighwayReviewControllerTest.snapshot(starts, Optional.of(input), State.CHECKING_LOCAL, Map.of()));
        }
        @Override public void viewportChanged(ReviewTilePreparation.ViewportPriority viewport) { }
        @Override public void cancel() {
            if (!current.state().active()) return;
            publish(HighwayReviewControllerTest.snapshot(current.runId(), current.input(), State.CANCELLED, current.readable()));
        }
        void publish(PreparationSnapshot update) {
            current = update;
            if (listener != null) listener.accept(update);
        }
    }
}
