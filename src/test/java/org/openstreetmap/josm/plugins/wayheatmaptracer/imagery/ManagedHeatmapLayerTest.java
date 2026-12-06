package org.openstreetmap.josm.plugins.wayheatmaptracer.imagery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.gui.jmapviewer.Tile;
import org.openstreetmap.gui.jmapviewer.MemoryTileCache;
import org.openstreetmap.gui.jmapviewer.interfaces.CachedTileLoader;
import org.openstreetmap.gui.jmapviewer.interfaces.TileLoader;
import org.openstreetmap.gui.jmapviewer.interfaces.TileLoaderListener;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.imagery.ImageryInfo;
import org.openstreetmap.josm.gui.layer.AbstractTileSourceLayer;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.gui.layer.TMSLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileCache;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileTransport;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileCachePolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileDecoderClassifier;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TilePurpose;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileReliabilityPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileRequest;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TransportResponse;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.IBaseDirectories;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

class ManagedHeatmapLayerTest {
    @BeforeAll
    static void configureJosm() {
        Config.setPreferencesInstance(new MemoryPreferences());
        File testDirectory = new File(System.getProperty("java.io.tmpdir"), "josm-managed-layer-test");
        Config.setBaseDirectoriesProvider(new IBaseDirectories() {
            @Override public File getPreferencesDirectory(boolean create) { return testDirectory; }
            @Override public File getUserDataDirectory(boolean create) { return testDirectory; }
            @Override public File getCacheDirectory(boolean create) { return testDirectory; }
        });
    }

    private static final ManagedTileGeneration GENERATION = new ManagedTileGeneration(9);
    @TempDir Path root;

    @Test
    void filterChangeInvalidatesAVisibleSourceReceipt() {
        ManagedHeatmapLayer layer = new ManagedHeatmapLayer(new ImageryInfo(
            "Test heatmap", "https://example.invalid/{zoom}/{x}/{y}.png", "tms"));
        VisibleSourceEpoch.Receipt before = layer.sourceEpoch().captureStable();

        layer.filterChanged();

        assertThrows(IllegalStateException.class, () -> layer.sourceEpoch().requireCurrent(before));
    }

    @Test
    void opacityChangeInvalidatesAVisibleSourceReceipt() {
        ManagedHeatmapLayer layer = new ManagedHeatmapLayer(new ImageryInfo(
            "Test heatmap", "https://example.invalid/{zoom}/{x}/{y}.png", "tms"));
        VisibleSourceEpoch.Receipt before = layer.sourceEpoch().captureStable();

        layer.setOpacity(0.5);

        assertThrows(IllegalStateException.class, () -> layer.sourceEpoch().requireCurrent(before));
    }

    @Test
    void filterWriterWaitsForTheSourceLease() throws Exception {
        ManagedHeatmapLayer layer = new ManagedHeatmapLayer(new ImageryInfo(
            "Test heatmap", "https://example.invalid/{zoom}/{x}/{y}.png", "tms"));
        CountDownLatch attempted = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(1);
        Thread writer = new Thread(() -> {
            attempted.countDown();
            layer.filterChanged();
            completed.countDown();
        }, "managed-filter-writer");

        synchronized (layer.sourceEpoch()) {
            writer.start();
            assertTrue(attempted.await(2, TimeUnit.SECONDS));
            assertTrue(!completed.await(100, TimeUnit.MILLISECONDS));
        }
        assertTrue(completed.await(2, TimeUnit.SECONDS));
        writer.join(2000);
    }

    @Test
    void managedDisplaySettlesEachJobOnceAndRejectsAStaleCompletion() throws Exception {
        byte[] png = png();
        var requests = new LinkedBlockingQueue<Integer>();
        var releases = new LinkedBlockingQueue<Integer>();
        var completions = new LinkedBlockingQueue<Completion>();
        try (TileFetchCoordinator coordinator = coordinator((request, credentials) -> {
            requests.add(request.address().x());
            try {
                if (!Integer.valueOf(request.address().x()).equals(releases.poll(5, TimeUnit.SECONDS))) {
                    throw new AssertionError("Unexpected transport release");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return response(TileFetchStatus.SUCCESS_NETWORK, 200, png);
        })) {
            ManagedHeatmapLayer original = managedLayer(coordinator);
            TileLoader first = nativeLoader(original, completionQueue(completions));
            Tile stale = tile(original, 1);
            var staleJob = first.createTileLoaderJob(stale);
            SwingUtilities.invokeAndWait(() -> {
                staleJob.submit();
                staleJob.submit();
            });
            assertEquals(1, requests.poll(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> original.sourceEpoch().captureStable());
            coordinator.updateActiveGeneration(new ManagedTileGeneration(10));
            releases.add(1);
            assertCompletion(completions, stale, false);
            assertFalse(stale.isLoaded());
            assertFalse(stale.isLoading());
            assertNull(stale.getImage());
            original.sourceEpoch().captureStable();
            assertFalse(first.hasOutstandingTasks());

            coordinator.updateActiveGeneration(GENERATION);
            ManagedHeatmapLayer fresh = managedLayer(coordinator);
            TileLoader second = nativeLoader(fresh, completionQueue(completions));
            Tile cancelled = tile(fresh, 2);
            SwingUtilities.invokeAndWait(second.createTileLoaderJob(cancelled)::submit);
            assertEquals(2, requests.poll(5, TimeUnit.SECONDS));
            ((CachedTileLoader) second).clearCache(cancelled.getTileSource());
            assertCompletion(completions, cancelled, false);
            assertFalse(cancelled.isLoading());
            fresh.sourceEpoch().captureStable();
            releases.add(2);

            Tile loaded = tile(fresh, 3);
            SwingUtilities.invokeAndWait(second.createTileLoaderJob(loaded)::submit);
            assertEquals(3, requests.poll(5, TimeUnit.SECONDS));
            releases.add(3);
            assertCompletion(completions, loaded, true);
            assertTrue(loaded.isLoaded());
            assertEquals(0xffff7800, loaded.getImage().getRGB(9, 5));
            fresh.sourceEpoch().captureStable();

            Tile destroyed = tile(fresh, 4);
            SwingUtilities.invokeAndWait(second.createTileLoaderJob(destroyed)::submit);
            assertEquals(4, requests.poll(5, TimeUnit.SECONDS));
            fresh.destroy();
            fresh.destroy();
            assertCompletion(completions, destroyed, false);
            assertFalse(destroyed.isLoaded());
            assertFalse(destroyed.isLoading());
            releases.add(4);
            fresh.sourceEpoch().captureStable();
            assertFalse(second.hasOutstandingTasks());
            SwingUtilities.invokeAndWait(() -> { });
            assertTrue(completions.isEmpty());
            original.destroy();
        }
    }

    @Test
    void onlyConfirmedSpatialAbsenceBecomesDisplayTransparency() throws Exception {
        var responses = Map.of(
            1, TransportResponse.confirmedSpatialNoTile(404, "", Duration.ZERO),
            2, response(TileFetchStatus.NO_TILE, 404, null),
            3, response(TileFetchStatus.SUCCESS_NETWORK, 200,
                new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10}),
            4, response(TileFetchStatus.AUTH_FAILURE, 403, null),
            5, response(TileFetchStatus.NO_TILE, 204, null));
        var completions = new LinkedBlockingQueue<Completion>();
        try (TileFetchCoordinator coordinator = coordinator((request, credentials) -> responses.get(request.address().x()))) {
            ManagedHeatmapLayer layer = managedLayer(coordinator);
            TileLoader loader = nativeLoader(layer, completionQueue(completions));
            for (int x : new int[] {1, 1, 2, 3, 5, 4}) {
                Tile tile = tile(layer, x);
                SwingUtilities.invokeAndWait(loader.createTileLoaderJob(tile)::submit);
                boolean spatial = x == 1;
                assertCompletion(completions, tile, spatial);
                assertTrue(tile.isLoaded());
                assertEquals(!spatial, tile.hasError());
                if (spatial) assertEquals(0, tile.getImage().getRGB(0, 0));
                if (x == 2 || x == 5) assertEquals("Managed tile absence could not be confirmed.", tile.getErrorMessage());
            }
            var spatial = new ManagedTileAddress("all", "hot", 15, 1, 1);
            assertTrue(coordinator.readPrepared(GENERATION, spatial, new CancellationToken()).isEmpty());
            assertEquals(5, coordinator.stats().transportExecutions());
            layer.destroy();
        }
    }

    @Test
    void actualJosmZoomSetterCancelsQueuedDisplayWithoutEvictingSharedWork() throws Exception {
        byte[] png = png();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new LinkedBlockingQueue<Completion>();
        var started = new LinkedBlockingQueue<Integer>();
        try (var coordinator = singleWorker((request, credentials) -> {
            int x = request.address().x();
            started.add(x);
            if (x == 1) {
                entered.countDown();
                await(release);
            }
            return response(TileFetchStatus.SUCCESS_NETWORK, 200, png);
        })) {
            try {
                ManagedHeatmapLayer layer = managedLayer(coordinator);
                TileLoader loader = installHostLoader(layer, completed);
                Tile running = tile(layer, 1);
                Tile queued = tile(layer, 2);
                SwingUtilities.invokeAndWait(loader.createTileLoaderJob(running)::submit);
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                SwingUtilities.invokeAndWait(loader.createTileLoaderJob(queued)::submit);
                SwingUtilities.invokeAndWait(() -> assertTrue(layer.setZoomLevel(14)));
                assertCompletion(completed, queued, false);
                assertFalse(queued.isLoaded());
                release.countDown();
                assertCompletion(completed, running, true);
                assertEquals(List.of(1), List.copyOf(started));
                layer.destroy();
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void actualJosmPrecacheCancellationStopsItsOwnCoordinatorSubscriptions() throws Exception {
        byte[] png = png();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var result = new LinkedBlockingQueue<ManagedTileAddress>();
        try (var coordinator = singleWorker((request, credentials) -> {
            result.add(request.address());
            entered.countDown();
            await(release);
            return response(TileFetchStatus.SUCCESS_NETWORK, 200, png);
        })) {
            try {
                ManagedHeatmapLayer layer = managedLayer(coordinator);
                installHostLoader(layer, new LinkedBlockingQueue<>());
                assertTrue(layer.setZoomLevel(15));
                var task = layer.getDownloadAreaToCacheTask(NullProgressMonitor.INSTANCE,
                    List.of(new LatLon(49, 16)), 0, 0);
                assertTrue(task.getTotalCount() > 1);
                task.run();
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                SwingUtilities.invokeAndWait(task::cancel);
                SwingUtilities.invokeAndWait(() -> { });
                assertTrue(task.isFinished());
                release.countDown();
                var idle = new CountDownLatch(1);
                assertTrue(coordinator.dispatch(TilePurpose.ALIGNMENT_REQUIRED, idle::countDown));
                assertTrue(idle.await(5, TimeUnit.SECONDS));
                assertTrue(coordinator.readPrepared(GENERATION, result.remove(), new CancellationToken()).isEmpty());
                assertTrue(result.isEmpty());
                layer.sourceEpoch().captureStable();
                layer.destroy();
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void nativeCacheClearCancelsLayerPublicationAndKeepsSharedOriginals() throws Exception {
        byte[] png = png();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new LinkedBlockingQueue<Completion>();
        try (var coordinator = singleWorker((request, credentials) -> {
            if (request.address().x() == 2) {
                entered.countDown();
                await(release);
            }
            return response(TileFetchStatus.SUCCESS_NETWORK, 200, png);
        })) {
            try {
                var credentials = CredentialSnapshot.fromConfig(config());
                assertTrue(coordinator.fetch(alignmentRequest(1), credentials).toCompletableFuture()
                    .get(5, TimeUnit.SECONDS).usable());
                ManagedHeatmapLayer layer = managedLayer(coordinator);
                TileLoader loader = installHostLoader(layer, completed);
                Tile stale = tile(layer, 2);
                var renderCache = new MemoryTileCache();
                renderCache.addTile(stale);
                setNativeField(layer, "tileCache", renderCache);
                assertEquals(stale, renderCache.getTile(stale.getTileSource(), 2, 1, 15));
                SwingUtilities.invokeAndWait(loader.createTileLoaderJob(stale)::submit);
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var shared = coordinator.fetch(alignmentRequest(2), credentials).toCompletableFuture();
                SwingUtilities.invokeAndWait(layer::clearTileCache);
                assertNull(renderCache.getTile(stale.getTileSource(), 2, 1, 15));
                assertCompletion(completed, stale, false);
                assertFalse(stale.isLoaded());
                assertArrayEquals(png, coordinator.readPrepared(GENERATION, alignmentRequest(1).address(),
                    new CancellationToken()).orElseThrow().pngBytes());
                release.countDown();
                assertTrue(shared.get(5, TimeUnit.SECONDS).usable());
                assertArrayEquals(png, coordinator.readPrepared(GENERATION, alignmentRequest(2).address(),
                    new CancellationToken()).orElseThrow().pngBytes());
                assertNull(stale.getImage());
                layer.destroy();
            } finally {
                release.countDown();
            }
        }
    }

    private static TileRequest alignmentRequest(int x) {
        return new TileRequest(new ManagedTileAddress("all", "hot", 15, x, 1), GENERATION,
            TilePurpose.ALIGNMENT_REQUIRED, TileCachePolicy.USE_CACHE, Instant.now().plusSeconds(30),
            new CancellationToken());
    }

    private static TileLoader installHostLoader(ManagedHeatmapLayer layer, LinkedBlockingQueue<Completion> completed)
        throws Exception {
        TileLoader loader = nativeLoader(layer, completionQueue(completed));
        setNativeField(layer, "tileLoader", loader);
        setNativeField(layer, "tileSource", TMSLayer.getTileSourceStatic(layer.getInfo()));
        setNativeField(layer, "tileCache", new MemoryTileCache());
        return loader;
    }

    private static void setNativeField(ManagedHeatmapLayer layer, String name, Object value) throws Exception {
        var field = AbstractTileSourceLayer.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(layer, value);
    }

    private TileFetchCoordinator singleWorker(ManagedTileTransport transport) {
        var defaults = TileReliabilityPolicy.defaults();
        var single = new TileReliabilityPolicy(1, defaults.maximumQueueSize(), defaults.connectTimeoutMillis(),
            defaults.readTimeoutMillis(), defaults.maximumBodyBytes(), defaults.memoryCacheBytes(),
            defaults.negativeCacheEntries(), defaults.noTileTtl(), defaults.contentFailureTtl(),
            defaults.transientFailureTtl(), defaults.rateLimitFallback(), defaults.rateLimitMaximum());
        var classifier = new TileDecoderClassifier();
        var coordinator = new TileFetchCoordinator(transport, new ManagedTileCache(root, classifier), classifier, single);
        coordinator.updateActiveGeneration(GENERATION);
        return coordinator;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) throw new AssertionError("Timed out waiting to settle transport");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private ManagedHeatmapLayer managedLayer(TileFetchCoordinator coordinator) {
        return ManagedImageryService.createManagedLayer(config(), coordinator);
    }

    private static ManagedHeatmapConfig config() {
        return new ManagedHeatmapConfig("synthetic-key", "synthetic-policy", "synthetic-signature",
            "synthetic-session", "all", "hot", "", "", null, null, false, false, false, false, false,
            false, false, false, false, false, 8, 2, 1.0, null, 15, 15, 8.0, 2.0, null, GENERATION.value());
    }

    private static TileLoader nativeLoader(ManagedHeatmapLayer layer, TileLoaderListener listener) {
        return layer.getTileLoaderFactory().makeTileLoader((tile, success) -> {
            layer.tileLoadingFinished(tile, success);
            listener.tileLoadingFinished(tile, success);
        }, Map.of(), 0L);
    }

    private static Tile tile(ManagedHeatmapLayer layer, int x) {
        return new Tile(TMSLayer.getTileSourceStatic(layer.getInfo()), x, 1, 15, null);
    }

    private TileFetchCoordinator coordinator(ManagedTileTransport transport) {
        var classifier = new TileDecoderClassifier();
        var coordinator = new TileFetchCoordinator(transport, new ManagedTileCache(root, classifier), classifier,
            TileReliabilityPolicy.defaults());
        coordinator.updateActiveGeneration(GENERATION);
        return coordinator;
    }

    private static TransportResponse response(TileFetchStatus status, int code, byte[] png) {
        return new TransportResponse(status, code, "image/png", png, null, Duration.ZERO, "");
    }

    private static byte[] png() throws Exception {
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 512; y++) image.setRGB(9, y, 0xffff7800);
        var encoded = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", encoded));
        return encoded.toByteArray();
    }

    private static TileLoaderListener completionQueue(LinkedBlockingQueue<Completion> completions) {
        return (tile, success) -> completions.add(new Completion(tile, success, SwingUtilities.isEventDispatchThread()));
    }

    private static void assertCompletion(LinkedBlockingQueue<Completion> completions, Tile tile, boolean success)
        throws Exception {
        assertEquals(new Completion(tile, success, true), completions.poll(5, TimeUnit.SECONDS));
    }

    private record Completion(Tile tile, boolean success, boolean edt) { }
}
