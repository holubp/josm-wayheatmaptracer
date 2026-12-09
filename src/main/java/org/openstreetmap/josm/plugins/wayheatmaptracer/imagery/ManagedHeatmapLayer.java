package org.openstreetmap.josm.plugins.wayheatmaptracer.imagery;

import static org.openstreetmap.josm.tools.I18n.tr;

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
import java.util.concurrent.ThreadPoolExecutor;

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
import org.openstreetmap.josm.gui.layer.TMSLayer;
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
    private static final double MAX_TILE_LAT = 85.0511287798066;

    private final Object reviewIdentity = new Object();
    private long reviewRevision;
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
            if ("displacement".equals(event.getChangedSetting())) reviewRevision++;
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
            reviewRevision++;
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

    /**
     * Captures only already-loaded originals at the host's native display zoom. This visits the
     * JOSM display cache without requesting tiles, decoding PNGs or rendering any layer.
     */
    public Optional<ReviewDisplay> captureReviewDisplay(ProjectionBounds viewport, Projection projection) {
        requireReviewEdt();
        synchronized (sourceEpoch) {
            if (!reviewSourceVisible() || tileCache == null || tileSource == null || !viewport.hasExtend()
                    || !ReviewRasterRegistration.supports(projection.toCode())) return Optional.empty();
            int zoom = getZoomLevel();
            if (zoom < tileSource.getMinZoom() || zoom > tileSource.getMaxZoom()) return Optional.empty();
            var registration = reviewRegistration(projection);
            var southwest = projection.eastNorth2latlon(viewport.getMin());
            var northeast = projection.eastNorth2latlon(viewport.getMax());
            var bounds = rectangle(southwest, northeast);
            if (bounds.isEmpty() || !southwest.isValid() || !northeast.isValid()) return Optional.empty();
            var northwest = registration.toRaster(new LatLon(northeast.lat(), southwest.lon()));
            var southeast = registration.toRaster(new LatLon(southwest.lat(), northeast.lon()));
            var first = tileSource.latLonToTileXY(clampTileLatitude(northwest.lat()), northwest.lon(), zoom);
            var last = tileSource.latLonToTileXY(clampTileLatitude(southeast.lat()), southeast.lon(), zoom);
            int minX = Math.max(tileSource.getTileXMin(zoom), first.getXIndex());
            int minY = Math.max(tileSource.getTileYMin(zoom), first.getYIndex());
            int maxX = Math.min(tileSource.getTileXMax(zoom), last.getXIndex());
            int maxY = Math.min(tileSource.getTileYMax(zoom), last.getYIndex());
            long candidates = Math.max(0L, (long) maxX - minX + 1) * Math.max(0L, (long) maxY - minY + 1);
            if (candidates > MAX_REVIEW_VIEW_TILES) return Optional.empty();

            var descriptor = new ScanSource(new FeatureScope("strava", "global-heatmap", source.layer().activity()),
                source.generation(), source.layer().color(), zoom);
            Map<ManagedTileAddress, VisibleReviewTile> tiles = new LinkedHashMap<>();
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    var visible = visibleReviewTile(descriptor, registration, bounds, x, y);
                    visible.ifPresent(tile -> tiles.put(tile.identity().address(), tile));
                }
            }
            return Optional.of(new ReviewDisplay(reviewIdentity, reviewRevision, descriptor,
                new Footprint(new Area(bounds)), registration, tiles));
        }
    }

    private Optional<VisibleReviewTile> visibleReviewTile(ScanSource descriptor, ReviewRasterRegistration registration,
            Rectangle2D viewport, int x, int y) {
        int zoom = descriptor.zoom();
        if (!(tileCache.getTile(tileSource, x, y, zoom) instanceof ReviewTile tile)
                || tile.getZoom() != zoom || tile.getXtile() != x || tile.getYtile() != y
                || !tile.isLoaded() || tile.isLoading() || tile.hasError() || tile.originalDigest == null)
            return Optional.empty();

        var southwest = tileSource.tileXYToLatLon(x, y + 1, zoom);
        var northeast = tileSource.tileXYToLatLon(x + 1, y, zoom);
        var geographic = rectangle(
            registration.toMap(new LatLon(southwest.getLat(), southwest.getLon())),
            registration.toMap(new LatLon(northeast.getLat(), northeast.getLon())));
        var clip = geographic.createIntersection(viewport);
        if (clip.isEmpty()) return Optional.empty();
        var identity = new TileIdentity(descriptor, source.address(tile), tile.originalDigest);
        return Optional.of(new VisibleReviewTile(identity, new Footprint(new Area(clip))));
    }

    private static Rectangle2D.Double rectangle(ILatLon southwest, ILatLon northeast) {
        return new Rectangle2D.Double(southwest.lon(), southwest.lat(),
            northeast.lon() - southwest.lon(), northeast.lat() - southwest.lat());
    }

    private static double clampTileLatitude(double latitude) {
        return Math.max(-MAX_TILE_LAT, Math.min(MAX_TILE_LAT, latitude));
    }

    /** The frozen view may outlive pans/zooms, but remains owned by the same visible registered source. */
    public boolean isReviewDisplayCurrent(ReviewDisplay display, Projection projection) {
        requireReviewEdt();
        synchronized (sourceEpoch) {
            return display.layerIdentity() == reviewIdentity && display.revision() == reviewRevision
                && reviewSourceVisible() && ReviewRasterRegistration.supports(projection.toCode())
                && display.registration().equals(reviewRegistration(projection));
        }
    }

    private boolean reviewSourceVisible() {
        return !destroyed && isVisible() && getOpacity() > 0 && source != null
            && source.coordinator().isCurrent(source.stamp());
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
