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
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Context;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Failure;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ResetScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ScanMode;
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

    @Test void manualWaitStartsOnceOrEndsAtTerminalPreparationFailure() throws Exception {
        open(ALLOWED);
        prepare(State.PREPARING, Map.of());
        controller.requestScan(ScanMode.FULL);
        controller.requestScan(ScanMode.FULL);
        assertEquals(ScanState.WAITING_FOR_IMAGERY, controller.view().scanState());
        assertTrue(workers.isEmpty());
        notifyPreparation(State.READY, BOTH);
        notifyPreparation(State.READY, BOTH);
        assertEquals(1, workers.size());
        runWorker();
        assertEquals(1, detections);
        assertEquals(ScanState.COMPLETE, controller.view().scanState());

        prepare(State.PREPARING, Map.of(LEFT, LEFT_ID));
        controller.requestScan(ScanMode.FULL);
        notifyPreparation(State.INCOMPLETE, Map.of(LEFT, LEFT_ID));
        assertEquals(ScanState.PREPARATION_INCOMPLETE, controller.view().scanState());
        assertMask(LEFT_AREA, controller.view().preparationCovered());
        assertMask(RIGHT_AREA, controller.view().preparationUncovered());
        assertTrue(workers.isEmpty());
        assertTrue(controller.view().actions().canScanCoveredOnly());
        controller.requestScan(ScanMode.FULL);
        assertTrue(workers.isEmpty());
        notifyPreparation(State.READY, BOTH);
        assertTrue(workers.isEmpty(), "The terminal failure must consume the pending request");
    }

    @Test void coveredOnlyIsExplicitAndUsesTheExactTerminalManifest() throws Exception {
        open(ALLOWED);
        prepare(State.PREPARING, Map.of(LEFT, LEFT_ID));
        controller.requestScan(ScanMode.FULL);
        notifyPreparation(State.INCOMPLETE, Map.of(LEFT, LEFT_ID));
        assertTrue(workers.isEmpty());
        controller.requestScan(ScanMode.COVERED_ONLY);
        runWorker();
        assertEquals(ScanState.PARTIAL, controller.view().scanState());
        assertMask(RIGHT_AREA, controller.view().coverage().get(ReviewScanResult.Coverage.UNKNOWN_IMAGERY));
        assertMask(LEFT_AREA, controller.view().coverage().get(ReviewScanResult.Coverage.ASSESSED));
        assertEquals(1, detections);
    }

    @Test void pendingRunUsesExactPreparationIdentityAndUndoDoesNotRestoreIt() throws Exception {
        open(ALLOWED);
        prepare(State.PREPARING, Map.of());
        controller.requestScan(ScanMode.FULL);
        controller.setContext(context(layer, SOURCE, DOWNLOAD, 2));
        controller.setContext(context(layer, SOURCE, DOWNLOAD, 3));
        notifyPreparation(State.READY, BOTH);
        assertTrue(workers.isEmpty());
        controller.requestScan(ScanMode.FULL);
        identities.put(LEFT, new TileIdentity(SOURCE, LEFT, "2".repeat(64)));
        runWorker();
        assertEquals(Failure.CHANGED_IMAGERY, controller.view().failure());
        assertEquals(0, detections);
    }

    @Test void sourceAndAddressBindingRejectQueuedEventsFromAnotherPreparation() throws Exception {
        open(ALLOWED);
        prepare(State.PREPARING, Map.of());
        var previous = preparation.current;
        controller.requestScan(ScanMode.FULL);
        var newSource = new ScanSource(new FeatureScope("fixture", "heatmap", "run"), SOURCE.generation(), "blue", 16);
        controller.setContext(new Context(layer, Optional.of(newSource), DOWNLOAD, 1, options(), Set.of(),
                ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
        preparation.publish(snapshot(previous.runId(), previous.input(), State.READY, BOTH));
        pump();
        assertTrue(workers.isEmpty());
        assertEquals(0, detections);
    }

    @Test void staleOrCanceledResultCannotRestoreClearedMarks() throws Exception {
        open(ALLOWED);
        store.mark(SOURCE.scope(), finding.footprint(), ReviewStatus.IGNORED).join();
        controller.requestScan(ScanMode.FULL);
        runWorker();
        assertTrue(controller.view().rows().isEmpty());
        controller.requestScan(ScanMode.FULL);
        var reset = controller.previewReset(ResetScope.ALL).orElseThrow();
        controller.confirmReset(reset);
        pumpUntil(() -> controller.view().savedAreas().isEmpty());
        runWorker();
        assertEquals(ReviewStatus.TO_REVIEW, controller.view().rows().get(0).status());

        controller.requestScan(ScanMode.FULL);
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
        controller.requestScan(ScanMode.FULL);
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

    @Test void selectedAreaCanBeMarkedAfterAnEditEvenWhenFilterHidesIt() throws Exception {
        open(ALLOWED);
        controller.requestScan(ScanMode.FULL);
        runWorker();
        var area = controller.view().rows().get(0);
        controller.select(area.key());
        controller.markSelected(ReviewStatus.IGNORED);
        pumpUntil(() -> controller.view().rows().isEmpty());
        assertEquals(ReviewStatus.IGNORED, controller.view().selectedArea().orElseThrow().status());
        controller.setContext(context(layer, SOURCE, DOWNLOAD, 2));
        assertTrue(controller.view().stale());
        assertTrue(controller.view().actions().canMarkSelected());
        controller.markSelected(ReviewStatus.DONE);
        pumpUntil(() -> controller.view().selectedArea().orElseThrow().status() == ReviewStatus.DONE);
        assertMask(area.footprint(), store.view().marks().get(0).footprint());

        controller.setContext(context(new Object(), SOURCE, DOWNLOAD, 2));
        assertFalse(controller.view().actions().canMarkSelected());
        controller.markSelected(ReviewStatus.IGNORED);
        assertEquals(ReviewStatus.DONE, store.view().marks().get(0).status());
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
        controller.requestScan(ScanMode.FULL);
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
        controller.requestScan(ScanMode.FULL);
        runWorker();
        assertMask(DOWNLOAD, controller.view().coverage().get(ReviewScanResult.Coverage.UNKNOWN_OSM));
        assertMask(empty(), controller.view().scanUncovered());
        captureFailure = new ReviewScanSnapshot.CoordinateSupportException();
        controller.requestScan(ScanMode.FULL);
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
        controller.requestScan(ScanMode.FULL);
        runWorker();
        assertEquals(State.READY, controller.view().preparationState());
        assertMask(DOWNLOAD, controller.view().preparationCovered());
        assertMask(empty(), controller.view().preparationUncovered());
        identities.put(LEFT, new TileIdentity(SOURCE, LEFT, "3".repeat(64)));
        controller.requestScan(ScanMode.FULL);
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

    @Test void capturedPartialWithoutPreparationCanBeExplicitlyScannedButCanNeverPassAsComplete() throws Exception {
        open(ALLOWED);
        identities.remove(RIGHT);
        controller.requestScan(ScanMode.FULL);
        runWorker();
        assertEquals(0, detections);
        assertMask(LEFT_AREA, controller.view().preparationCovered());
        assertMask(RIGHT_AREA, controller.view().preparationUncovered());
        controller.requestScan(ScanMode.COVERED_ONLY);
        runWorker();
        assertMask(RIGHT_AREA, controller.view().scanUncovered());
        assertEquals(ScanState.PARTIAL, controller.view().scanState());
    }

    @Test void explicitLocalRecheckCanRecoverWhenOrdinaryDisplayMadeOriginalsReadable() throws Exception {
        open(new ReviewSourceCapabilities(ReviewSourceCapabilities.Permission.allow(),
                ReviewSourceCapabilities.Permission.allow(),
                ReviewSourceCapabilities.Permission.deny("Background acquisition unavailable.")));
        identities.clear();
        controller.requestScan(ScanMode.FULL);
        runWorker();
        assertEquals(ScanState.PREPARATION_INCOMPLETE, controller.view().scanState());
        assertFalse(controller.view().actions().canScanCoveredOnly());
        assertTrue(controller.view().actions().canScan());
        identities.putAll(BOTH);
        controller.requestScan(ScanMode.FULL);
        runWorker();
        assertEquals(ScanState.COMPLETE, controller.view().scanState());
        assertEquals(1, detections);
        assertEquals(0, preparation.starts);
    }

    @Test void incompletePreparationWithoutReadableOriginalsCannotBeUsedForCoveredOnly() throws Exception {
        open(ALLOWED);
        prepare(State.INCOMPLETE, Map.of());
        controller.requestScan(ScanMode.COVERED_ONLY);
        assertTrue(workers.isEmpty());
        assertFalse(controller.view().actions().canScanCoveredOnly());
        assertMask(DOWNLOAD, controller.view().preparationUncovered());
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
        controller.requestScan(ScanMode.FULL);
        runWorker();
        assertEquals(1, controller.view().rows().size());
        finding = null;
        controller.requestScan(ScanMode.FULL);
        workers.removeFirst().run();
        controller.setContext(context(layer, SOURCE, DOWNLOAD, 2));
        pump();
        assertTrue(controller.view().stale());
        assertEquals(Failure.CONTEXT_CHANGED, controller.view().failure());
        assertEquals(1, controller.view().rows().size());
    }

    @Test void cancellingPreparationConsumesTheManualRequestBeforeAnAlreadyQueuedReadyNotice() throws Exception {
        open(ALLOWED);
        prepare(State.PREPARING, Map.of());
        controller.requestScan(ScanMode.FULL);
        preparation.publish(snapshot(preparation.current.runId(), preparation.current.input(), State.READY, BOTH));
        controller.cancelPreparation();
        pump();
        assertTrue(workers.isEmpty());
        assertEquals(0, detections);
    }

    @Test void savedAreasFollowCurrentSourceWhileStaleFindingsKeepTheirSource() throws Exception {
        open(ALLOWED);
        controller.requestScan(ScanMode.FULL);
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
        controller.requestScan(ScanMode.FULL);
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
            controller.requestScan(ScanMode.FULL);
            runWorker();
            assertEquals(ScanState.COMPLETE, controller.view().scanState());
            var previous = controller.view().rows();
            assertFalse(previous.isEmpty());
            finding = null; // Distinguish a new empty result from the prior published finding.
            controller.requestScan(ScanMode.FULL);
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

    @Test void coveredOnlyDoesNotBindAnExcludedReadableOriginal() throws Exception {
        byte[] original = png(9);
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(directory.resolve("tiles"), classifier);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("Covered-only review must stay local");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(SOURCE.generation());
            cache.write(cacheRequest(LEFT, TileCachePolicy.USE_CACHE), original);
            cache.write(cacheRequest(RIGHT, TileCachePolicy.USE_CACHE), original);
            var reader = new ManagedReviewRasterReader(coordinator);
            var left = reader.identify(SOURCE, LEFT, new CancellationToken()).orElseThrow();
            open(ALLOWED, reader, true);
            prepare(State.INCOMPLETE, Map.of(LEFT, left));
            controller.requestScan(ScanMode.COVERED_ONLY);
            workers.removeFirst().run();
            pump();
            while (!presentation.isEmpty()) presentation.removeFirst().run();
            cache.write(cacheRequest(RIGHT, TileCachePolicy.USE_CACHE), png(11));
            settlePresentation();
            assertEquals(ScanState.PARTIAL, controller.view().scanState());
            assertMask(RIGHT_AREA, controller.view().scanUncovered());
        }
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
        controller.requestScan(ScanMode.FULL);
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
        controller.requestScan(ScanMode.FULL);
        assertEquals(0, preparation.starts);
        assertTrue(workers.isEmpty());
    }

    @Test void identicalDetachedFindingsStillCompleteEachManualAttempt() throws Exception {
        open(ALLOWED);
        fixedResult = new ReviewScanResult(List.of(finding), Map.of(ReviewScanResult.Coverage.ASSESSED, DOWNLOAD));
        controller.requestScan(ScanMode.FULL);
        runWorker();
        controller.requestScan(ScanMode.FULL);
        runWorker();
        assertEquals(2, detections);
        assertEquals(ScanState.COMPLETE, controller.view().scanState());
        assertFalse(controller.view().actions().canCancelScan());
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
        controller.requestScan(ScanMode.FULL);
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
                }, (input, selectedReader, token) -> {
                    detections++;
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
