package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonBuilderFactory;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.openstreetmap.gui.jmapviewer.OsmMercator;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileCoordinatorStats;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;

/** Records direct coordinator activity and exports validated cached native PNGs for local edit examples. */
public final class ReviewRecordingImagery implements AutoCloseable {
    private static final int MAX_SOURCES = 8;
    private static final int MAX_EXTENTS = 128;
    private static final int MAX_TILE_VISITS = 512;
    private static final int MAX_PNG_FILES = 128;
    private static final long MAX_PNG_BYTES = 32L * 1024 * 1024;
    private static final int PADDING_TILES = 1;

    private final TileFetchCoordinator coordinator;
    private final TileFetchCoordinator.ActivityRecording activity;
    private final Set<Source> sources = new LinkedHashSet<>();
    private long droppedSourceObservations;
    private boolean closed;

    /** Opens the tile activity observation when review recording starts. */
    public ReviewRecordingImagery(TileFetchCoordinator coordinator) {
        this.coordinator = Objects.requireNonNull(coordinator);
        this.activity = coordinator.openActivityRecording();
    }

    /** Associates an observed managed source with the raster registration in effect on the map. */
    public synchronized void remember(ReviewScanInput.ScanSource source, ReviewRasterRegistration registration) {
        if (closed) return;
        var observed = new Source(source.generation(), source.scope().activity(), source.palette(), source.zoom(),
            Objects.requireNonNull(registration));
        if (sources.size() < MAX_SOURCES) sources.add(observed);
        else if (!sources.contains(observed)) droppedSourceObservations++;
    }

    /** Stops observation and keeps the recorded events available for a later or retried save. */
    @Override public synchronized void close() {
        if (closed) return;
        activity.close();
        closed = true;
    }

    /**
     * Writes evidence to the caller's staging directory. Run on a worker and publish the directory only
     * after the whole bundle succeeds. A retry can use a fresh staging directory and the same recording.
     */
    public void write(Path directory, List<Bounds> editedExtents, CancellationToken token) throws IOException {
        check(token);
        List<Source> observed;
        long skippedSourceObservations;
        TileFetchCoordinator.ActivitySnapshot snapshot;
        synchronized (this) {
            observed = List.copyOf(sources);
            skippedSourceObservations = droppedSourceObservations;
            snapshot = activity.snapshot();
        }
        Files.createDirectories(directory);
        JsonObject nativeImagery = collectImagery(directory, editedExtents, observed, skippedSourceObservations, token);
        JsonArrayBuilder events = ExportJson.FACTORY.createArrayBuilder();
        for (var event : snapshot.events()) {
            check(token);
            var value = tileIdentity(event.generation(), event.address()).add("at", event.time().toString())
                .add("kind", event.kind().name());
            if (event.purpose() != null) value.add("purpose", event.purpose().name());
            if (event.cachePolicy() != null) value.add("cachePolicy", event.cachePolicy().name());
            if (event.status() != null) value.add("status", event.status().name());
            if (event.httpStatus() >= 0) value.add("httpStatus", event.httpStatus());
            if (event.kind() == TileFetchCoordinator.ActivityKind.TRANSPORT_COMPLETED)
                value.add("elapsedMillis", event.elapsedMillis());
            if (event.kind() == TileFetchCoordinator.ActivityKind.RESULT)
                value.add("encodedBytes", event.encodedBytes());
            events.add(value);
        }
        check(token);
        var content = ExportJson.FACTORY.createObjectBuilder().add("schema", 1)
            .add("startedAt", snapshot.startedAt().toString()).add("endedAt", snapshot.endedAt().toString())
            .add("activityScope", "plugin-managed-tile-coordinator")
            .add("externalJosmTileActivity", "unavailable")
            .add("droppedEvents", snapshot.droppedEvents())
            .add("counters", counterChanges(snapshot.startStats(), snapshot.endStats()))
            .add("events", events).add("nativeImagery", nativeImagery).build();
        Files.writeString(directory.resolve("tile-activity.json"), content + "\n");
    }

    private JsonObject collectImagery(Path directory, List<Bounds> editExtents, List<Source> observed,
        long skippedSourceObservations, CancellationToken token) throws IOException {
        var addresses = new LinkedHashSet<TileKey>();
        var registrations = ExportJson.FACTORY.createArrayBuilder();
        long oversizePairs = 0;
        long unsupportedPairs = 0;
        int visits = 0;
        int extentCount = Math.min(editExtents.size(), MAX_EXTENTS);
        for (Source source : observed) {
            check(token);
            var registration = source.registration();
            registrations.add(ExportJson.FACTORY.createObjectBuilder().add("generation", source.generation().value())
                .add("activity", source.activity()).add("palette", source.palette()).add("zoom", source.zoom())
                .add("projection", registration.projectionCode())
                .add("offsetEast", registration.east()).add("offsetNorth", registration.north()));
            for (int i = 0; i < extentCount; i++) {
                check(token);
                var tiles = source.tileWindows(editExtents.get(i));
                if (tiles.isEmpty()) {
                    unsupportedPairs++;
                    continue;
                }
                long windowTileCount = tiles.stream().mapToLong(TileWindow::count).sum();
                if (windowTileCount > MAX_TILE_VISITS - visits) {
                    oversizePairs++;
                    continue;
                }
                visits += (int) windowTileCount;
                int period = 1 << source.zoom();
                for (TileWindow tilesInExtent : tiles) {
                    for (int x = tilesInExtent.west(); x <= tilesInExtent.east(); x++) {
                        for (int y = tilesInExtent.north(); y <= tilesInExtent.south(); y++) {
                            addresses.add(new TileKey(source.generation(), source.address(Math.floorMod(x, period), y)));
                        }
                    }
                }
            }
        }
        return copyCachedTiles(directory, addresses, registrations, skippedSourceObservations,
            editExtents.size() - extentCount, oversizePairs, unsupportedPairs, token);
    }

    private JsonObject copyCachedTiles(Path directory, Set<TileKey> addresses, JsonArrayBuilder registrations,
        long skippedSourceObservations, int skippedExtents, long oversizePairs, long unsupportedPairs,
        CancellationToken token) throws IOException {
        var manifest = ExportJson.FACTORY.createArrayBuilder();
        long bytesCopied = 0;
        int copied = 0;
        int missing = 0;
        int skippedTiles = 0;
        for (TileKey tile : addresses) {
            check(token);
            if (copied >= MAX_PNG_FILES || bytesCopied >= MAX_PNG_BYTES) {
                skippedTiles++;
                continue;
            }
            var address = tile.address();
            var value = tileIdentity(tile.generation(), address);
            var prepared = coordinator.readRecordingTile(tile.generation(), address, token);
            check(token);
            if (prepared.isEmpty()) {
                missing++;
                manifest.add(value.add("outcome", "unavailable-in-managed-disk-cache"));
                continue;
            }
            byte[] png = prepared.get().pngBytes();
            if (png.length > MAX_PNG_BYTES - bytesCopied) {
                skippedTiles++;
                manifest.add(value.add("outcome", "byte-limit"));
                continue;
            }
            String relative = "native-imagery/" + tile.generation().value() + "/" + address.activity() + "/"
                + address.color() + "/" + address.zoom() + "/" + address.x() + "/" + address.y() + ".png";
            Path file = directory.resolve(relative);
            Files.createDirectories(file.getParent());
            Files.write(file, png);
            manifest.add(value.add("outcome", "copied").add("file", relative)
                .add("sha256", prepared.get().contentSha256()).add("bytes", png.length));
            bytesCopied += png.length;
            copied++;
        }
        var sources = registrations.build();
        return ExportJson.FACTORY.createObjectBuilder().add("provenance", "managed-positive-disk-cache-at-save")
            .add("externalJosmCache", "unavailable").add("registrationSourceCount", sources.size())
            .add("registrations", sources).add("paddingTiles", PADDING_TILES)
            .add("droppedSourceObservations", skippedSourceObservations).add("extentsBeyondLimit", skippedExtents)
            .add("extentSourcePairsOverTileLimit", oversizePairs).add("unsupportedExtentSourcePairs", unsupportedPairs)
            .add("plannedUniqueTiles", addresses.size()).add("tilesBeyondFileOrByteLimit", skippedTiles)
            .add("copied", copied).add("missing", missing).add("bytesCopied", bytesCopied)
            .add("tiles", manifest).build();
    }

    private static JsonObjectBuilder tileIdentity(ManagedTileGeneration generation, ManagedTileAddress address) {
        return ExportJson.FACTORY.createObjectBuilder().add("generation", generation.value()).add("activity", address.activity())
            .add("palette", address.color()).add("zoom", address.zoom()).add("x", address.x()).add("y", address.y());
    }

    private static JsonObjectBuilder counterChanges(TileCoordinatorStats start, TileCoordinatorStats end) {
        return ExportJson.FACTORY.createObjectBuilder().add("transportExecutions", end.transportExecutions() - start.transportExecutions())
            .add("memoryHits", end.memoryHits() - start.memoryHits()).add("diskHits", end.diskHits() - start.diskHits())
            .add("negativeHits", end.negativeHits() - start.negativeHits())
            .add("singleFlightJoins", end.singleFlightJoins() - start.singleFlightJoins())
            .add("retrySuppressed", end.retrySuppressed() - start.retrySuppressed())
            .add("queuedAtStart", start.queued()).add("queuedAtEnd", end.queued())
            .add("inFlightAtStart", start.inFlight()).add("inFlightAtEnd", end.inFlight())
            .add("authBlockedAtStart", start.authBlocked()).add("authBlockedAtEnd", end.authBlocked());
    }

    private static void check(CancellationToken token) {
        if (token.isCancelled()) throw new CancellationException();
    }

    /** Loads the bundled JSON provider once, on the export worker. */
    private static final class ExportJson {
        private static final JsonBuilderFactory FACTORY = Json.createBuilderFactory(Map.of());
    }

    private record TileKey(ManagedTileGeneration generation, ManagedTileAddress address) { }

    private record TileWindow(int west, int east, int north, int south) {
        long count() {
            return (east - (long) west + 1) * (south - (long) north + 1);
        }
    }

    private record Source(ManagedTileGeneration generation, String activity, String palette, int zoom,
        ReviewRasterRegistration registration) {
        ManagedTileAddress address(int x, int y) {
            return new ManagedTileAddress(activity, palette, zoom, x, y);
        }

        List<TileWindow> tileWindows(Bounds extent) {
            var windows = new ArrayList<TileWindow>(2);
            if (extent.crosses180thMeridian()) {
                addWindow(windows, extent.getMinLat(), extent.getMinLon(), extent.getMaxLat(), 180);
                addWindow(windows, extent.getMinLat(), -180, extent.getMaxLat(), extent.getMaxLon());
                if (windows.size() != 2) return List.of();
            } else {
                addWindow(windows, extent.getMinLat(), extent.getMinLon(), extent.getMaxLat(), extent.getMaxLon());
            }
            return windows;
        }

        private void addWindow(List<TileWindow> windows, double minLat, double minLon, double maxLat, double maxLon) {
            var min = registration.toRaster(new LatLon(minLat, minLon));
            var max = registration.toRaster(new LatLon(maxLat, maxLon));
            if (!min.isValid() || !max.isValid() || Math.abs(min.lat()) > OsmMercator.MAX_LAT
                || Math.abs(max.lat()) > OsmMercator.MAX_LAT || max.lon() < min.lon() || max.lat() < min.lat()) return;
            var mercator = OsmMercator.MERCATOR_256;
            int lastTile = (1 << zoom) - 1;
            windows.add(new TileWindow(
                tileIndex(mercator.lonToX(min.lon(), zoom)) - PADDING_TILES,
                tileIndex(mercator.lonToX(max.lon(), zoom)) + PADDING_TILES,
                Math.max(0, tileIndex(mercator.latToY(max.lat(), zoom)) - PADDING_TILES),
                Math.min(lastTile, tileIndex(mercator.latToY(min.lat(), zoom)) + PADDING_TILES)));
        }

        private static int tileIndex(double pixel) {
            return (int) (pixel / OsmMercator.DEFAUL_TILE_SIZE);
        }
    }
}
