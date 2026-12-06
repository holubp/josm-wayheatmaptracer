package org.openstreetmap.josm.plugins.wayheatmaptracer.imagery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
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
import org.openstreetmap.gui.jmapviewer.interfaces.TileLoader;
import org.openstreetmap.gui.jmapviewer.interfaces.TileLoaderListener;
import org.openstreetmap.josm.data.imagery.ImageryInfo;
import org.openstreetmap.josm.gui.layer.TMSLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileCache;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileTransport;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileDecoderClassifier;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileReliabilityPolicy;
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
            second.cancelOutstandingTasks();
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
            4, response(TileFetchStatus.AUTH_FAILURE, 403, null));
        var completions = new LinkedBlockingQueue<Completion>();
        try (TileFetchCoordinator coordinator = coordinator((request, credentials) -> responses.get(request.address().x()))) {
            ManagedHeatmapLayer layer = managedLayer(coordinator);
            TileLoader loader = nativeLoader(layer, completionQueue(completions));
            for (int x : new int[] {1, 1, 2, 3, 4}) {
                Tile tile = tile(layer, x);
                SwingUtilities.invokeAndWait(loader.createTileLoaderJob(tile)::submit);
                boolean spatial = x == 1;
                assertCompletion(completions, tile, spatial);
                assertTrue(tile.isLoaded());
                assertEquals(!spatial, tile.hasError());
                if (spatial) assertEquals(0, tile.getImage().getRGB(0, 0));
            }
            var spatial = new ManagedTileAddress("all", "hot", 15, 1, 1);
            assertTrue(coordinator.readPrepared(GENERATION, spatial, new CancellationToken()).isEmpty());
            assertEquals(4, coordinator.stats().transportExecutions());
            layer.destroy();
        }
    }

    private ManagedHeatmapLayer managedLayer(TileFetchCoordinator coordinator) {
        var config = new ManagedHeatmapConfig("synthetic-key", "synthetic-policy", "synthetic-signature",
            "synthetic-session", "all", "hot", "", "", null, null, false, false, false, false, false,
            false, false, false, false, false, 8, 2, 1.0, null, 15, 15, 8.0, 2.0, null, GENERATION.value());
        return ManagedImageryService.createManagedLayer(config, coordinator);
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
