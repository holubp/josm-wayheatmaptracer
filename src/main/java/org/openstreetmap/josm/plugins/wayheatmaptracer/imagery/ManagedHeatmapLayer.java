package org.openstreetmap.josm.plugins.wayheatmaptracer.imagery;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Graphics2D;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Consumer;

import javax.swing.SwingUtilities;

import org.openstreetmap.gui.jmapviewer.Tile;
import org.openstreetmap.gui.jmapviewer.interfaces.TileJob;
import org.openstreetmap.gui.jmapviewer.interfaces.TileSource;
import org.openstreetmap.gui.jmapviewer.interfaces.TileLoaderListener;
import org.openstreetmap.gui.jmapviewer.tilesources.TMSTileSource;
import org.openstreetmap.josm.data.ProjectionBounds;
import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.imagery.ImageryInfo;
import org.openstreetmap.josm.data.imagery.TMSCachedTileLoader;
import org.openstreetmap.josm.data.imagery.TileLoaderFactory;
import org.openstreetmap.josm.data.projection.Projection;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.MapViewGraphics;
import org.openstreetmap.josm.gui.layer.TMSLayer;
import org.openstreetmap.josm.gui.layer.imagery.TilePosition;
import org.openstreetmap.josm.gui.layer.imagery.TileSourceDisplaySettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewRasterRegistration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileCachePolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchResult;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TilePurpose;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileRequest;

/** JOSM TMS rendering backed by the plugin-owned managed tile source. */
public final class ManagedHeatmapLayer extends TMSLayer {
    private static final long MAX_REVIEW_VIEW_TILES = 4_096;

    private Object reviewIdentity = new Object();
    private long reviewRevision;
    // The painter and click are EDT-owned. TileSet.visitTiles may invoke its callbacks in parallel.
    private boolean offscreenPaint;
    private PrimaryPaint activeReviewPaint;
    private PaintedView paintedReviewView;
    private final VisibleSourceEpoch sourceEpoch = new VisibleSourceEpoch();
    private final DisplaySource source;
    // JOSM can create a separate loader for its explicit precache command. All loads share this layer's ownership.
    private final Map<Tile, Submission> pending = new IdentityHashMap<>();
    private boolean destroyed;

    /** Creates a non-acquiring managed layer for offline rendered imagery fixtures. */
    public ManagedHeatmapLayer(ImageryInfo info) {
        this(info, null);
    }

    ManagedHeatmapLayer(ImageryInfo info, DisplaySource source) {
        super(info);
        this.source = source;
    }

    /** Returns the source owner whose revisions guard rendered alignment evidence. */
    public VisibleSourceEpoch sourceEpoch() {
        return sourceEpoch;
    }

    private void mutateVisibleSource(Runnable mutation) {
        VisibleSourceEpoch epoch = sourceEpoch;
        if (epoch == null) {
            mutation.run();
            return;
        }
        synchronized (epoch) {
            epoch.sourceChanged();
            try {
                mutation.run();
            } finally {
                epoch.sourceChanged();
            }
        }
    }

    @Override
    public void setOpacity(double opacity) {
        mutateVisibleSource(() -> {
            if ((getOpacity() > 0) != (opacity > 0)) reviewRevision++;
            super.setOpacity(opacity);
        });
    }

    @Override
    public void setVisible(boolean visible) {
        mutateVisibleSource(() -> {
            if (isVisible() != visible) reviewRevision++;
            super.setVisible(visible);
        });
    }

    @Override
    public void setName(String name) {
        mutateVisibleSource(() -> super.setName(name));
    }

    @Override
    public void filterChanged() {
        mutateVisibleSource(super::filterChanged);
    }

    @Override
    public void displaySettingsChanged(TileSourceDisplaySettings.DisplaySettingsChangeEvent event) {
        mutateVisibleSource(() -> {
            if ("displacement".equals(event.getChangedSetting())) invalidateReviewSource();
            super.displaySettingsChanged(event);
        });
    }

    /**
     * Clears the layer's rendered tile cache and cancels unfinished submissions owned by this layer.
     * Shared original source bytes remain available to tracing and review. A forced tile reload can refresh them.
     */
    @Override
    public void clearTileCache() {
        mutateVisibleSource(() -> {
            invalidateReviewSource();
            List.copyOf(pending.values()).forEach(submission -> submission.cancellation().cancel());
            super.clearTileCache();
        });
    }

    @Override
    public void destroy() {
        List<Submission> abandoned;
        synchronized (sourceEpoch) {
            if (destroyed) return;
            destroyed = true;
            abandoned = new ArrayList<>(pending.values());
            mutateVisibleSource(super::destroy);
        }
        abandoned.forEach(submission -> submission.cancellation().cancel());
    }

    @Override
    public void tileLoadingFinished(Tile tile, boolean success) {
        mutateVisibleSource(() -> super.tileLoadingFinished(tile, success));
    }

    /** A loaded native tile and its visible, displaced part in geographic map coordinates. */
    public record VisibleReviewTile(TileIdentity identity, Footprint footprint) { }

    /** Detached, credential-free snapshot of one visible managed imagery layer. */
    public record ReviewDisplay(Object layerIdentity, long revision, ScanSource source, Footprint viewport,
            ReviewRasterRegistration registration, Map<ManagedTileAddress, VisibleReviewTile> tiles) {
        public ReviewDisplay {
            tiles = Map.copyOf(tiles);
        }
    }

    /** Returns the painted native base evidence for the current view, without consulting the tile cache. */
    public Optional<ReviewDisplay> captureReviewDisplay(MapView view) {
        requireReviewEdt();
        var painted = paintedReviewView;
        if (painted == null || painted.view() != view) return Optional.empty();
        return sameBounds(view.getProjectionBounds(), painted.bounds())
            && isReviewDisplayCurrent(painted.display(), view.getProjection())
            ? Optional.of(painted.display()) : Optional.empty();
    }

    /** Paints alignment imagery without publishing or clearing the on-screen review evidence. */
    public void paintOffscreen(MapView view, Graphics2D graphics) {
        if (!SwingUtilities.isEventDispatchThread()) {
            view.paintLayer(this, graphics);
            return;
        }
        boolean previous = offscreenPaint;
        offscreenPaint = true;
        try {
            view.paintLayer(this, graphics);
        } finally {
            offscreenPaint = previous;
        }
    }

    @Override
    protected LayerPainter createMapViewPainter(MapViewEvent event) {
        var nativePainter = super.createMapViewPainter(event);
        if (source == null || event.isTemporaryLayer()) return nativePainter;
        return new LayerPainter() {
            @Override
            public void paint(MapViewGraphics graphics) {
                if (!SwingUtilities.isEventDispatchThread() || offscreenPaint || activeReviewPaint != null) {
                    nativePainter.paint(graphics);
                    return;
                }
                var previous = paintedReviewView;
                paintedReviewView = null;
                var view = graphics.getMapView();
                var projection = view.getProjection();
                PrimaryPaint capture = startReviewPaint(projection);
                if (capture == null) {
                    nativePainter.paint(graphics);
                    return;
                }
                var bounds = view.getProjectionBounds();
                activeReviewPaint = capture;
                try {
                    nativePainter.paint(graphics);
                } finally {
                    activeReviewPaint = null;
                }
                var clip = graphics.getClipBounds().getProjectionBounds();
                finishReviewPaint(view, projection, bounds, clip, capture, previous);
            }

            @Override
            public void detachFromMapView(MapViewEvent event) {
                if (paintedReviewView != null && paintedReviewView.view() == event.getMapView()) paintedReviewView = null;
                nativePainter.detachFromMapView(event);
            }
        };
    }

    private PrimaryPaint startReviewPaint(Projection projection) {
        synchronized (sourceEpoch) {
            return reviewSourceVisible() && ReviewRasterRegistration.supports(projection.toCode())
                ? new PrimaryPaint(reviewRevision, reviewRegistration(projection)) : null;
        }
    }

    private void finishReviewPaint(MapView view, Projection projection, ProjectionBounds bounds,
            ProjectionBounds clip, PrimaryPaint capture, PaintedView previous) {
        if (capture.zoom < 0) return;
        var viewport = geographicRectangle(projection, bounds);
        if (viewport.isEmpty()) return;
        var paintArea = viewport.createIntersection(geographicRectangle(projection, clip));
        var descriptor = new ScanSource(new FeatureScope("strava", "global-heatmap", source.layer().activity()),
            source.generation(), source.layer().color(), capture.zoom);
        Map<ManagedTileAddress, VisibleReviewTile> visible = new LinkedHashMap<>();
        if (previous != null && previous.view() == view && sameBounds(previous.bounds(), bounds)
                && previous.display().source().equals(descriptor)
                && isReviewDisplayCurrent(previous.display(), projection)) {
            // MapView's offscreen buffers preserve pixels outside this Swing repaint clip.
            // Retain their proof only for the same view, source registration and base zoom.
            var dirty = new Area(paintArea);
            previous.display().tiles().forEach((address, tile) -> {
                var untouched = tile.footprint().area();
                untouched.subtract(dirty);
                if (!untouched.isEmpty()) visible.put(address, new VisibleReviewTile(tile.identity(), new Footprint(untouched)));
            });
        }
        capture.originals.forEach((address, digest) -> {
            var southwest = tileSource.tileXYToLatLon(address.x(), address.y() + 1, capture.zoom);
            var northeast = tileSource.tileXYToLatLon(address.x() + 1, address.y(), capture.zoom);
            var geographic = rectangle(
                capture.registration.toMap(new LatLon(southwest.getLat(), southwest.getLon())),
                capture.registration.toMap(new LatLon(northeast.getLat(), northeast.getLon())));
            var supported = geographic.createIntersection(paintArea);
            if (!supported.isEmpty()) {
                var identity = new TileIdentity(descriptor, address, digest);
                var footprint = new Area(supported);
                var older = visible.get(address);
                if (older != null && identity.equals(older.identity())) footprint.add(older.footprint().area());
                visible.put(address, new VisibleReviewTile(identity, new Footprint(footprint)));
            }
        });
        if (visible.size() > MAX_REVIEW_VIEW_TILES) return;
        var display = new ReviewDisplay(reviewIdentity, capture.revision, descriptor,
            new Footprint(new Area(viewport)), capture.registration, visible);
        if (isReviewDisplayCurrent(display, projection)) paintedReviewView = new PaintedView(view, bounds, display);
    }

    private static boolean sameBounds(ProjectionBounds a, ProjectionBounds b) {
        return a.getMin().equals(b.getMin()) && a.getMax().equals(b.getMax());
    }

    private static Rectangle2D geographicRectangle(Projection projection, ProjectionBounds bounds) {
        var southwest = projection.eastNorth2latlon(bounds.getMin());
        var northeast = projection.eastNorth2latlon(bounds.getMax());
        return southwest.isValid() && northeast.isValid()
            ? rectangle(southwest, northeast) : new Rectangle2D.Double();
    }

    private static Rectangle2D.Double rectangle(ILatLon southwest, ILatLon northeast) {
        return new Rectangle2D.Double(southwest.lon(), southwest.lat(),
            northeast.lon() - southwest.lon(), northeast.lat() - southwest.lat());
    }

    @Override
    protected TileSet getTileSet(ProjectionBounds bounds, int zoom) {
        var nativeSet = super.getTileSet(bounds, zoom);
        return !SwingUtilities.isEventDispatchThread() || offscreenPaint || activeReviewPaint == null || zoom <= 0
            ? nativeSet : new ReviewTileSet(nativeSet, activeReviewPaint);
    }

    private final class ReviewTileSet extends TileSet {
        private final PrimaryPaint capture;

        private ReviewTileSet(TileSet nativeSet, PrimaryPaint capture) {
            super(nativeSet);
            this.capture = capture;
        }

        /** JOSM 19555 calls visitTiles for the base pass. Its parent/child fallback uses allTilesCreate instead. */
        @Override
        public void visitTiles(Consumer<Tile> draw, Consumer<TilePosition> missing) {
            if (capture.zoom != -1) {
                capture.zoom = -2;
                super.visitTiles(draw, missing);
                return;
            }
            capture.zoom = zoom;
            if (!bounded()) {
                capture.zoom = -2;
                super.visitTiles(draw, missing);
                return;
            }
            super.visitTiles(tile -> {
                draw.accept(tile);
                if (tile instanceof ReviewTile original && original.isLoaded() && !original.isLoading()
                        && !original.hasError() && original.getImage() != null && original.originalDigest != null) {
                    capture.originals.put(source.address(original), original.originalDigest);
                }
            }, missing);
        }

        private boolean bounded() {
            try {
                return size() <= MAX_REVIEW_VIEW_TILES;
            } catch (ArithmeticException tooLarge) {
                return false;
            }
        }
    }

    private record PaintedView(MapView view, ProjectionBounds bounds, ReviewDisplay display) { }

    private static final class PrimaryPaint {
        private final long revision;
        private final ReviewRasterRegistration registration;
        private final Map<ManagedTileAddress, String> originals = new ConcurrentHashMap<>();
        private int zoom = -1;

        private PrimaryPaint(long revision, ReviewRasterRegistration registration) {
            this.revision = revision;
            this.registration = registration;
        }
    }

    private void invalidateReviewSource() {
        reviewIdentity = new Object();
        reviewRevision++;
    }

    /** A finished review may be inspected while hidden. This does not authorize reading imagery. */
    public boolean ownsReviewSource(ReviewDisplay display, Projection projection) {
        requireReviewEdt();
        synchronized (sourceEpoch) {
            return display.layerIdentity() == reviewIdentity && reviewSourceCurrent()
                && ReviewRasterRegistration.supports(projection.toCode())
                && display.registration().equals(reviewRegistration(projection));
        }
    }

    /** The frozen view may outlive pans/zooms, but remains owned by the same visible registered source. */
    public boolean isReviewDisplayCurrent(ReviewDisplay display, Projection projection) {
        requireReviewEdt();
        synchronized (sourceEpoch) {
            return display.revision() == reviewRevision && isVisible() && getOpacity() > 0
                && ownsReviewSource(display, projection);
        }
    }

    private boolean reviewSourceVisible() {
        return isVisible() && getOpacity() > 0 && reviewSourceCurrent();
    }

    private boolean reviewSourceCurrent() {
        return !destroyed && source != null && source.coordinator().isCurrent(source.stamp());
    }

    private ReviewRasterRegistration reviewRegistration(Projection projection) {
        var offset = getDisplaySettings().getDisplacement();
        return new ReviewRasterRegistration(projection.toCode(), offset.east(), offset.north());
    }

    private static void requireReviewEdt() {
        if (!SwingUtilities.isEventDispatchThread())
            throw new IllegalStateException("The visible review source belongs to the event dispatch thread.");
    }

    @Override
    public Tile createTile(TMSTileSource nativeSource, int x, int y, int zoom) {
        return new ReviewTile(nativeSource, x, y, zoom);
    }

    private static final class ReviewTile extends Tile {
        private String originalDigest;

        private ReviewTile(TileSource nativeSource, int x, int y, int zoom) {
            super(nativeSource, x, y, zoom);
        }

        @Override public void setImage(BufferedImage image) {
            originalDigest = null;
            super.setImage(image);
        }
    }

    @Override
    protected TileLoaderFactory getTileLoaderFactory() {
        return (listener, headers, minimumExpire) -> new CoordinatedLoader(listener);
    }

    record DisplaySource(ManagedTileAddress layer, ManagedTileGeneration generation, CredentialSnapshot credentials,
        TileFetchCoordinator coordinator, TileFetchCoordinator.GenerationStamp stamp) {
        DisplaySource(ManagedTileAddress layer, ManagedTileGeneration generation, CredentialSnapshot credentials,
            TileFetchCoordinator coordinator) {
            this(layer, generation, credentials, coordinator, coordinator.captureGenerationStamp(generation));
        }

        ManagedTileAddress address(Tile tile) {
            return new ManagedTileAddress(layer.activity(), layer.color(), tile.getZoom(), tile.getXtile(), tile.getYtile());
        }
    }

    private record Submission(Tile tile, CoordinatedLoader loader, CancellationToken cancellation) { }

    // JOSM 19555 uses the TMS loader type in private zoom and precache callbacks.
    // All overridden work goes through the shared coordinator. The supertype's required cache is never accessed.
    private final class CoordinatedLoader extends TMSCachedTileLoader {
        private boolean stopped;

        private CoordinatedLoader(TileLoaderListener listener) {
            super(listener, TMSLayer.getCache(), null);
        }

        @Override
        public TileJob createTileLoaderJob(Tile tile) {
            return new TileJob() {
                @Override public void run() { submit(); }
                @Override public void submit() { submit(false); }
                @Override public void submit(boolean force) { CoordinatedLoader.this.submit(tile, force); }
            };
        }

        private void submit(Tile tile, boolean force) {
            Submission submission = new Submission(tile, this, new CancellationToken());
            synchronized (sourceEpoch) {
                if (destroyed || stopped || pending.containsKey(tile)) return;
                sourceEpoch.beginLoad();
                pending.put(tile, submission);
                if (tile instanceof ReviewTile reviewTile) reviewTile.originalDigest = null;
                tile.initLoading();
            }
            if (source == null || !source.coordinator().isCurrent(source.stamp())) {
                scheduleCompletion(submission, null);
                return;
            }
            try {
                TileCachePolicy cachePolicy = force ? TileCachePolicy.BYPASS_READ_ALLOW_WRITE : TileCachePolicy.USE_CACHE;
                TileRequest request = new TileRequest(source.address(tile), source.generation(), TilePurpose.MANAGED_DISPLAY,
                    cachePolicy, Instant.now().plusSeconds(30), submission.cancellation());
                source.coordinator().fetch(request, source.credentials())
                    .whenComplete((result, failure) -> scheduleCompletion(submission, result));
            } catch (IllegalArgumentException invalidAddress) {
                scheduleCompletion(submission, null);
            }
        }

        @Override
        public boolean hasOutstandingTasks() {
            synchronized (sourceEpoch) {
                return pending.values().stream().anyMatch(submission -> submission.loader() == this);
            }
        }

        @Override
        public void cancelOutstandingTasks() {
            // Native zoom changes only remove queued jobs. Active transport and shared consumers can finish.
            if (source == null) return;
            synchronized (sourceEpoch) {
                source.coordinator().cancelQueuedDisplayRequests(ownedSubmissions().stream()
                    .map(Submission::cancellation).toList());
            }
        }

        @Override
        public void clearCache(TileSource tileSource) {
            synchronized (sourceEpoch) {
                ownedSubmissions().forEach(submission -> submission.cancellation().cancel());
            }
        }

        @Override
        public void setDownloadExecutor(ThreadPoolExecutor executor) {
            // The host creates a precache-only executor. The coordinator owns the real worker pool.
            executor.shutdown();
        }

        @Override
        public void shutdown() {
            synchronized (sourceEpoch) {
                if (stopped) return;
                stopped = true;
                ownedSubmissions().forEach(submission -> submission.cancellation().cancel());
            }
        }

        @Override
        public String getStats() {
            return source == null ? "" : source.coordinator().stats().toString();
        }

        private void notifyFinished(Tile tile, boolean success) {
            listener.tileLoadingFinished(tile, success);
        }

        private List<Submission> ownedSubmissions() {
            return pending.values().stream().filter(submission -> submission.loader() == this).toList();
        }
    }

    private void scheduleCompletion(Submission submission, TileFetchResult result) {
        SwingUtilities.invokeLater(() -> complete(submission, result));
    }

    private void complete(Submission submission, TileFetchResult result) {
        Tile tile = submission.tile();
        synchronized (sourceEpoch) {
            if (pending.get(tile) != submission) return;
            boolean success = false;
            try {
                if (destroyed || submission.cancellation().isCancelled() || rejected(result)) {
                    tile.loadingCanceled();
                } else {
                    BufferedImage image = displayImage(result);
                    boolean published = source != null && source.coordinator().publishIfCurrent(source.stamp(),
                        () -> finishTile(tile, result, image));
                    if (published) {
                        success = image != null;
                    } else {
                        tile.loadingCanceled();
                    }
                }
                submission.loader().notifyFinished(tile, success);
            } finally {
                pending.remove(tile);
                sourceEpoch.finishLoad();
            }
        }
    }

    private static boolean rejected(TileFetchResult result) {
        return result != null && (result.status() == TileFetchStatus.CANCELLED
            || result.status() == TileFetchStatus.STALE_GENERATION);
    }

    private static BufferedImage displayImage(TileFetchResult result) {
        if (result == null) return null;
        if (result.confirmedSpatialAbsence()) {
            // This transient image only participates in JOSM painting. A single pixel covers the tile at any scale.
            return new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        }
        if (!result.usable()) return null;
        BufferedImage image = result.image();
        return new BufferedImage(image.getColorModel(), image.copyData(null), image.isAlphaPremultiplied(), null);
    }

    private static void finishTile(Tile tile, TileFetchResult result, BufferedImage image) {
        if (image == null) {
            if (result == null) {
                tile.setError(tr("Managed heatmap tile unavailable"));
            } else if (result.status() == TileFetchStatus.NO_TILE) {
                tile.setError(tr("Managed tile absence could not be confirmed."));
            } else {
                tile.setError(result.safeMessage());
            }
        } else {
            tile.setImage(image);
            if (tile instanceof ReviewTile reviewTile && result.usable()) {
                reviewTile.originalDigest = result.quality().sha256();
            }
        }
        tile.finishLoading();
    }
}
