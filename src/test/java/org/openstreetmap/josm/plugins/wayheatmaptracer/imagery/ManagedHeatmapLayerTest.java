package org.openstreetmap.josm.plugins.wayheatmaptracer.imagery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.gui.jmapviewer.Tile;
import org.openstreetmap.gui.jmapviewer.MemoryTileCache;
import org.openstreetmap.gui.jmapviewer.interfaces.CachedTileLoader;
import org.openstreetmap.gui.jmapviewer.interfaces.TileLoader;
import org.openstreetmap.gui.jmapviewer.interfaces.TileLoaderListener;
import org.openstreetmap.gui.jmapviewer.tilesources.TMSTileSource;
import org.openstreetmap.josm.data.ProjectionBounds;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.imagery.ImageryInfo;
import org.openstreetmap.josm.data.imagery.OffsetBookmark;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MainMenu;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.layer.MapViewGraphics;
import org.openstreetmap.josm.gui.MapViewState;
import org.openstreetmap.josm.gui.NavigatableComponent;
import org.openstreetmap.josm.gui.dialogs.LayerListDialog;
import org.openstreetmap.josm.gui.layer.AbstractTileSourceLayer;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.layer.MapViewPaintable.LayerPainter;
import org.openstreetmap.josm.gui.layer.MapViewPaintable.MapViewEvent;
import org.openstreetmap.josm.gui.layer.imagery.TileCoordinateConverter;
import org.openstreetmap.josm.gui.preferences.ToolbarPreferences;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.gui.layer.TMSLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.RenderedHeatmapSampler;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ManagedReviewRasterReader;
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
                if (spatial) {
                    assertEquals(1, tile.getImage().getWidth());
                    assertEquals(1, tile.getImage().getHeight());
                    assertEquals(0, tile.getImage().getRGB(0, 0));
                }
                if (x == 2 || x == 5) assertEquals("Managed tile absence could not be confirmed.", tile.getErrorMessage());
            }
            var spatial = new ManagedTileAddress("all", "hot", 15, 1, 1);
            assertTrue(coordinator.readPrepared(GENERATION, spatial, new CancellationToken()).isEmpty());
            assertEquals(5, coordinator.stats().transportExecutions());
            layer.destroy();
        }
    }

    @Test
    void reviewCapturesOnlyVisibleNativeOriginalsAndReadsTheirUncompositedBytes() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        byte[] ridge = png();
        var transparentImage = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        var encoded = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(transparentImage, "png", encoded));
        byte[] blank = encoded.toByteArray();
        var completed = new LinkedBlockingQueue<Completion>();
        try (TileFetchCoordinator coordinator = coordinator((request, credentials) ->
                request.address().x() == 8194
                    ? TransportResponse.confirmedSpatialNoTile(404, "", Duration.ZERO)
                    : response(TileFetchStatus.SUCCESS_NETWORK, 200, request.address().x() == 8195 ? blank : ridge))) {
            var layer = managedLayer(coordinator);
            var loader = installHostLoader(layer, completed);
            var tileSource = TMSLayer.getTileSourceStatic(layer.getInfo(), null);
            setNativeField(layer, "tileSource", tileSource);
            var renderCache = new MemoryTileCache();
            setNativeField(layer, "tileCache", renderCache);
            try (var nativePaint = new NativeReviewPaint(layer, tileSource)) {
                verifyReviewDisplay(layer, tileSource, renderCache, loader, completed, coordinator, nativePaint);
            }
        }
    }

    private static void verifyReviewDisplay(ManagedHeatmapLayer layer, TMSTileSource tileSource,
            MemoryTileCache renderCache, TileLoader loader, LinkedBlockingQueue<Completion> completed,
            TileFetchCoordinator coordinator, NativeReviewPaint nativePaint) throws Exception {
        var projection = Projections.getProjectionByCode("EPSG:3857");
        SwingUtilities.invokeAndWait(() -> assertTrue(layer.setZoomLevel(14)));

        int[] xs = {8191, 8192, 4096, 16386, 8194, 8195};
        int[] ys = {8192, 8192, 4096, 16384, 8192, 8192};
        int[] zooms = {14, 14, 13, 15, 14, 14};
        for (int i = 0; i < xs.length; i++) {
            var tile = layer.createTile(tileSource, xs[i], ys[i], zooms[i]);
            renderCache.addTile(tile);
            SwingUtilities.invokeAndWait(loader.createTileLoaderJob(tile)::submit);
            assertCompletion(completed, tile, true);
        }

        var westSouth = projection.latlon2eastNorth(new LatLon(-0.02, 0.01));
        var eastNorth = projection.latlon2eastNorth(new LatLon(-0.01, 0.06));
        var viewport = new ProjectionBounds(westSouth, eastNorth);
        var captured = new AtomicReference<ManagedHeatmapLayer.ReviewDisplay>();
        SwingUtilities.invokeAndWait(() -> {
            nativePaint.setViewport(viewport);
            assertTrue(nativePaint.capture().isEmpty());
            nativePaint.paint();
            captured.set(nativePaint.capture().orElseThrow());
        });
        assertEquals(14, captured.get().source().zoom());
        assertEquals(List.of(8192), captured.get().tiles().keySet().stream().map(ManagedTileAddress::x).toList());
        var visible = captured.get().tiles().values().iterator().next();
        assertTrue(visible.footprint().area().contains(0.012, -0.015));
        assertFalse(visible.footprint().area().contains(0.005, -0.015));
        assertFalse(visible.footprint().area().contains(0.03, -0.015));
        var reader = new ManagedReviewRasterReader(coordinator);
        SwingUtilities.invokeAndWait(() -> {
            nativePaint.paint(new Rectangle(170, 2, 8, 8));
            var afterDirtyPaint = nativePaint.capture().orElseThrow().tiles().get(visible.identity().address());
            assertTrue(visible.footprint().area().equals(afterDirtyPaint.footprint().area()));
            var unresolved = layer.createTile(tileSource, 8193, 8192, 14);
            unresolved.setImage(Tile.LOADING_IMAGE);
            unresolved.setLoaded(true);
            renderCache.addTile(unresolved);
            nativePaint.paint();
            assertEquals(captured.get().tiles().keySet(), nativePaint.capture().orElseThrow().tiles().keySet());
            unresolved.setError("Synthetic supported test error");
            nativePaint.paint();
            assertEquals(captured.get().tiles().keySet(), nativePaint.capture().orElseThrow().tiles().keySet());
        });
        try (var lease = reader.openScan(captured.get().source())) {
            var image = lease.read(visible.identity(), new CancellationToken()).orElseThrow();
            assertEquals(0xffff7800, image.getRGB(9, 5));
            assertEquals(0, image.getRGB(10, 5));
        }
        assertEquals(xs.length, coordinator.stats().transportExecutions());

        // Offset the displayed ridge across the next native tile's west boundary.
        var topLeft = tileSource.tileXYToLatLon(8192, 8192, 14);
        var bottomRight = tileSource.tileXYToLatLon(8193, 8193, 14);
        var top = projection.latlon2eastNorth(new LatLon(topLeft.getLat(), topLeft.getLon()));
        var bottom = projection.latlon2eastNorth(new LatLon(bottomRight.getLat(), bottomRight.getLon()));
        var projectedRidge = top.add((bottom.east() - top.east()) * 9.5 / 512,
            (bottom.north() - top.north()) * 5.5 / 512);
        var expected = projection.eastNorth2latlon(projectedRidge);
        var displacedRidge = projectedRidge.add(2500, -250);
        var offsetViewport = new ProjectionBounds(displacedRidge.add(-10, -10),
            displacedRidge.add(10, 10));
        SwingUtilities.invokeAndWait(() -> {
            ProjectionRegistry.setProjection(projection);
            layer.getDisplaySettings().setOffsetBookmark(new OffsetBookmark("EPSG:3857", "test", "test", "test", 2500, -250));
            assertFalse(layer.isReviewDisplayCurrent(captured.get(), projection));
            nativePaint.setViewport(offsetViewport);
            assertTrue(nativePaint.capture().isEmpty());
            nativePaint.paint();
            captured.set(nativePaint.capture().orElseThrow());
            assertTrue(layer.isReviewDisplayCurrent(captured.get(), projection));
            layer.setZoomLevel(15);
            assertTrue(layer.isReviewDisplayCurrent(captured.get(), projection));
            layer.setZoomLevel(14);
        });
        var registered = captured.get();
        assertEquals(List.of(8192), registered.tiles().keySet().stream().map(ManagedTileAddress::x).toList());
        var displaced = registered.registration().toMap(expected);
        assertEquals(displacedRidge.east(), projection.latlon2eastNorth(displaced).east(), 1e-8);
        assertEquals(displacedRidge.north(), projection.latlon2eastNorth(displaced).north(), 1e-8);
        var back = registered.registration().toRaster(displaced);
        assertEquals(expected.lon(), back.lon(), 1e-10);
        assertEquals(expected.lat(), back.lat(), 1e-10);
        assertTrue(registered.tiles().get(visible.identity().address()).footprint().area()
            .contains(displaced.lon(), displaced.lat()));
        assertFalse(registered.viewport().area().contains(expected.lon(), expected.lat()));
        SwingUtilities.invokeAndWait(() -> layer.getDisplaySettings().setOffsetBookmark(null));

        var blankViewport = new ProjectionBounds(
            projection.latlon2eastNorth(new LatLon(-0.02, 0.067)),
            projection.latlon2eastNorth(new LatLon(-0.01, 0.08)));
        SwingUtilities.invokeAndWait(() -> {
            nativePaint.setViewport(blankViewport);
            assertTrue(nativePaint.capture().isEmpty());
            nativePaint.paint();
            captured.set(nativePaint.capture().orElseThrow());
        });
        var blankTile = captured.get().tiles().values().iterator().next();
        assertEquals(8195, blankTile.identity().address().x());
        try (var lease = reader.openScan(captured.get().source())) {
            assertEquals(0, lease.read(blankTile.identity(), new CancellationToken()).orElseThrow().getRGB(9, 5));
        }
        SwingUtilities.invokeAndWait(() -> {
            layer.setVisible(false);
            assertTrue(nativePaint.capture().isEmpty());
            assertTrue(layer.ownsReviewSource(captured.get(), projection));
            layer.setVisible(true);
            assertFalse(layer.isReviewDisplayCurrent(captured.get(), projection));
            assertTrue(layer.ownsReviewSource(captured.get(), projection));
            assertFalse(layer.ownsReviewSource(captured.get(), Projections.getProjectionByCode("EPSG:4326")));
            assertFalse(layer.isReviewDisplayCurrent(captured.get(), Projections.getProjectionByCode("EPSG:4326")));
            coordinator.updateActiveGeneration(new ManagedTileGeneration(GENERATION.value() + 1));
            coordinator.updateActiveGeneration(GENERATION);
            assertFalse(layer.ownsReviewSource(captured.get(), projection));
            assertTrue(nativePaint.capture().isEmpty());
        });
        assertEquals(xs.length, coordinator.stats().transportExecutions());
    }

    @Test
    void reviewUsesBaseZoomActuallyPaintedDuringNativeAutoZoom() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        byte[] png = png();
        var originals = Set.of(new ManagedTileAddress("all", "hot", 14, 8192, 8192),
                new ManagedTileAddress("all", "hot", 15, 16384, 16384));
        var completed = new LinkedBlockingQueue<Completion>();
        // Fall-back jobs can still be active when the asserted original finishes.
        // Only the two awaited addresses have bytes in this fixture.
        try (TileFetchCoordinator coordinator = coordinator((request, credentials) ->
                originals.contains(request.address())
                    ? response(TileFetchStatus.SUCCESS_NETWORK, 200, png)
                    : TransportResponse.confirmedSpatialNoTile(404, "", Duration.ZERO))) {
            var layer = managedLayer(coordinator);
            var layerCache = new MemoryTileCache();
            var tileSource = TMSLayer.getTileSourceStatic(layer.getInfo(), null);
            var projection = Projections.getProjectionByCode("EPSG:3857");
            var loader = installHostLoader(layer, completed);
            setNativeField(layer, "tileCache", layerCache);
            setNativeField(layer, "tileSource", tileSource);
            try (var nativePaint = new NativeReviewPaint(layer, tileSource)) {
                Tile parent = layer.createTile(tileSource, 8192, 8192, 14);
                Tile preferred = layer.createTile(tileSource, 16384, 16384, 15);
                layerCache.addTile(parent);
                layerCache.addTile(preferred);
                SwingUtilities.invokeAndWait(loader.createTileLoaderJob(parent)::submit);
                assertCompletion(completed, parent, true);

                SwingUtilities.invokeAndWait(() -> {
                    // The view straddles two z15 tiles inside one z14 parent.
                    var center = projection.latlon2eastNorth(new LatLon(-0.005, 360d / (1 << 15)));
                    nativePaint.setViewport(center, 2.4, 300, 240);
                    assertEquals(15, layer.getBestZoom());
                    layer.getDisplaySettings().setAutoZoom(true);
                    layer.getDisplaySettings().setAutoLoad(true);
                    nativePaint.paint();
                    assertEquals(15, layer.getZoomLevel());
                    assertFalse(preferred.isLoaded());
                    // Complete the visible higher native tile before any subsequent paint.
                    loader.createTileLoaderJob(preferred).submit();
                });
                Completion next;
                do {
                    next = completed.poll(5, TimeUnit.SECONDS);
                    assertTrue(next != null, "The preferred native tile did not finish loading");
                } while (next.tile() != preferred);
                assertTrue(next.success());

                SwingUtilities.invokeAndWait(() -> {
                    assertTrue(preferred.isLoaded() && !preferred.hasError());
                    var display = nativePaint.capture().orElseThrow();
                    assertEquals(14, display.source().zoom());
                    assertEquals(List.of(new ManagedTileAddress("all", "hot", 14, 8192, 8192)),
                        List.copyOf(display.tiles().keySet()));
                    layer.getDisplaySettings().setAutoZoom(false);
                    layer.getDisplaySettings().setAutoLoad(false);
                    var offscreen = new RenderedHeatmapSampler().captureLayer(layer, nativePaint.frame.mapView);
                    assertEquals(1800, offscreen.getWidth());
                    assertEquals(display, nativePaint.capture().orElseThrow(),
                        "An offscreen alignment capture cannot certify the newly loaded z15 original.");
                    nativePaint.paint();
                    assertEquals(15, nativePaint.capture().orElseThrow().source().zoom());
                });
            }
        }
    }

    /** Uses JOSM's actual tile-source painter with a deterministic view and synthetic managed originals. */
    private static final class NativeReviewPaint implements AutoCloseable {
        private final ManagedHeatmapLayer layer;
        private final Map<Field, Object> oldHostState = new LinkedHashMap<>();
        private MapFrame frame;
        private MapViewEvent event;
        private LayerPainter painter;

        NativeReviewPaint(ManagedHeatmapLayer layer, TMSTileSource tileSource) throws Exception {
            this.layer = layer;
            SwingUtilities.invokeAndWait(() -> {
                try {
                    ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
                    setHostField("contentPanePrivate", new JPanel());
                    setHostField("toolbar", new ToolbarPreferences());
                    setHostField("menu", new MainMenu());
                    var dialog = LayerListDialog.class.getDeclaredField("instance");
                    dialog.setAccessible(true);
                    oldHostState.put(dialog, dialog.get(null));
                    dialog.set(null, null);
                    frame = new MapFrame(null);
                    LayerListDialog.getInstance().showNotify();
                    setHostField("map", frame);
                    setNativeField(layer, "coordinateConverter", new TileCoordinateConverter(
                        frame.mapView, tileSource, layer.getDisplaySettings()));
                    event = new MapViewEvent(frame.mapView, false);
                    painter = layer.attachToMapView(event);
                    registeredPainters().put(layer, painter);
                    layer.getDisplaySettings().setAutoZoom(false);
                    layer.getDisplaySettings().setAutoLoad(false);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            });
        }

        @SuppressWarnings("unchecked")
        private Map<Layer, LayerPainter> registeredPainters() {
            try {
                var field = frame.mapView.getClass().getDeclaredField("registeredLayers");
                field.setAccessible(true);
                return (Map<Layer, LayerPainter>) field.get(frame.mapView);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

        private void setHostField(String name, Object value) throws ReflectiveOperationException {
            var field = MainApplication.class.getDeclaredField(name);
            field.setAccessible(true);
            oldHostState.put(field, field.get(null));
            field.set(null, value);
        }

        void setViewport(ProjectionBounds bounds) {
            double scale = (bounds.maxEast - bounds.minEast) / 300;
            int height = (int) Math.round((bounds.maxNorth - bounds.minNorth) / scale);
            setViewport(bounds.getCenter(), scale, 300, height);
        }

        void setViewport(EastNorth center, double scale, int width, int height) {
            try {
                frame.mapView.setSize(width, height);
                var state = NavigatableComponent.class.getDeclaredField("state");
                state.setAccessible(true);
                state.set(frame.mapView, MapViewState.createDefaultState(width, height)
                    .usingScale(scale).usingCenter(center));
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

        void paint() {
            var state = frame.mapView.getState();
            paint(new Rectangle((int) state.getViewWidth(), (int) state.getViewHeight()));
        }

        void paint(Rectangle clip) {
            var view = frame.mapView;
            int width = (int) view.getState().getViewWidth();
            int height = (int) view.getState().getViewHeight();
            var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            var graphics = image.createGraphics();
            try {
                graphics.setClip(clip);
                painter.paint(new MapViewGraphics(view, graphics, view.getState().getViewArea(clip)));
            } finally {
                graphics.dispose();
            }
        }

        java.util.Optional<ManagedHeatmapLayer.ReviewDisplay> capture() {
            return layer.captureReviewDisplay(frame.mapView);
        }

        @Override public void close() throws Exception {
            SwingUtilities.invokeAndWait(() -> {
                if (painter != null) {
                    registeredPainters().remove(layer);
                    painter.detachFromMapView(event);
                }
                if (frame != null) {
                    LayerListDialog.getInstance().destroy();
                    frame.destroy();
                }
                layer.destroy();
                oldHostState.forEach((field, value) -> {
                    try {
                        field.set(null, value);
                    } catch (IllegalAccessException e) {
                        throw new AssertionError(e);
                    }
                });
            });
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
            defaults.transientFailureTtl(), defaults.rateLimitFallback());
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
