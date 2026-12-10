package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import jakarta.json.Json;
import jakarta.json.stream.JsonGenerator;
import java.awt.geom.PathIterator;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Failure;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ScanState;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;

/** Worker-owned artifacts for one explicitly user-recorded live scan. */
public final class ReviewScanEvidence implements AutoCloseable {
    private static final long MAX_TILE_BYTES = 8L * 1024 * 1024;
    private static final long MAX_METADATA_BYTES = 16L * 1024 * 1024;
    private static final Map<String, ?> JSON_OPTIONS = Map.of();
    private final Path directory;
    private final CancellationToken token;
    private final Instant started = Instant.now();
    private final long startNanos = System.nanoTime();
    private final Map<TileIdentity, TileCopy> copies = new HashMap<>();
    private final ArrayList<Progress> progress = new ArrayList<>();
    private final BufferedWriter ridges;
    private long remainingTileBytes = MAX_TILE_BYTES;
    private long remainingMetadataBytes = MAX_METADATA_BYTES;
    private Throwable problem;

    /** The directory is a fresh path with an existing private parent. finished runs on the owner
     * after the worker stops writing and the attempt has a terminal outcome. */
    public interface Recording {
        Path directory();
        void finished(Outcome outcome);

        /** For a live diagnostic snapshot. May run on the owner or worker and must return promptly. */
        default void phase(String stage) { }

        /** Actual detector progress. Runs on the worker and must return promptly. */
        default void progress(int percent) { }

        /** May run on the owner or worker. Persist only exception types and safe stack-frame
         * metadata. Never persist exception messages, Throwable.toString(), or arbitrary logs. */
        default void problem(String stage, Throwable error) { }
    }

    /** Evidence can describe an attempted scan even when no review result was committed. */
    public record Outcome(ScanState state, Failure failure, boolean committed, boolean evidenceWritten) { }

    record RoadMatch(long wayId, int segmentIndex, GeographicPoint point, double distanceMetres) { }
    record RidgeEdge(GeographicPoint from, GeographicPoint to, boolean direct, double edgeSupportedMetres,
                     String decision, double supportedMetres, RoadMatch road) { }
    private record TileCopy(String status, String path) { }
    private record Progress(int percent, long elapsedMillis) { }

    ReviewScanEvidence(Path directory, CancellationToken token) throws IOException {
        this.directory = directory;
        this.token = token;
        Files.createDirectory(directory);
        Files.createDirectory(directory.resolve("tiles"));
        ridges = new BufferedWriter(new java.io.OutputStreamWriter(metadataStream("ridges.csv"),
                java.nio.charset.StandardCharsets.UTF_8));
        ridges.write("from_lon,from_lat,to_lon,to_lat,direct,edge_supported_metres,decision,"
                + "run_supported_metres,road_way_id,road_segment_index,road_lon,road_lat,road_distance_metres\n");
    }

    PreparedRasterReader observe(PreparedRasterReader reader) {
        return new PreparedRasterReader() {
            @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                    CancellationToken cancellation) {
                return reader.identifyOriginal(source, address, cancellation, ReviewScanEvidence.this::original);
            }

            @Override public Optional<TileIdentity> identifyOriginal(ScanSource source, ManagedTileAddress address,
                    CancellationToken cancellation, BiConsumer<TileIdentity, byte[]> observer) {
                return reader.identifyOriginal(source, address, cancellation, (identity, bytes) -> {
                    original(identity, bytes);
                    observer.accept(identity, bytes);
                });
            }

            @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken cancellation) {
                return reader.read(identity, cancellation);
            }
        };
    }

    private void original(TileIdentity identity, byte[] png) {
        if (problem != null || token.isCancelled() || copies.containsKey(identity)) return;
        if (png.length > remainingTileBytes) {
            copies.put(identity, new TileCopy("tile-budget-exceeded", null));
            return;
        }
        try {
            var address = identity.address();
            String path = "tiles/" + address.zoom() + "-" + address.x() + "-" + address.y() + "-" + identity.sha256() + ".png";
            Files.write(directory.resolve(path), png, java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE);
            remainingTileBytes -= png.length;
            copies.put(identity, new TileCopy("exact-identified-original", path));
        } catch (IOException exception) {
            noteFailure(exception);
        }
    }

    void input(ReviewScanInput input) {
        write("input.json", json -> {
            json.writeStartObject();
            var source = input.source();
            json.writeStartObject("source").write("provider", source.scope().provider())
                    .write("series", source.scope().series()).write("activity", source.scope().activity())
                    .write("palette", source.palette()).write("generation", source.generation().value())
                    .write("zoom", source.zoom()).writeEnd();
            json.write("minimumOutsideLengthMetres", input.options().minimumOutsideLengthMetres())
                    .write("highwayToleranceMetres", input.options().highwayToleranceMetres())
                    .write("layerRevision", input.layerRevision());
            if (input.comparisonSupport().isPresent())
                json.write("requiredHaloMetres", input.comparisonSupport().get().requiredHaloMetres());
            footprints(json, Map.of("downloaded", input.downloaded(), "assessable", input.assessable(),
                    "unknownImagery", input.unknownImagery(), "unknownOsm", input.unknownOsm(),
                    "boundaryMargin", input.boundaryMargin(), "unknownSupport", input.unknownSupport()));
            json.writeStartArray("comparisonHighwaySegments");
            for (var segment : input.highways()) {
                json.writeStartObject().write("wayId", segment.wayId()).write("segmentIndex", segment.index());
                point(json, "from", new GeographicPoint(segment.lon1(), segment.lat1()));
                point(json, "to", new GeographicPoint(segment.lon2(), segment.lat2()));
                json.writeEnd();
            }
            json.writeEnd().writeEnd();
        });
        discardUnbound(input);
        write("tiles.json", json -> {
            json.writeStartArray();
            for (var address : input.eligibleAddresses().stream().sorted(java.util.Comparator
                    .comparingInt(ManagedTileAddress::y).thenComparingInt(ManagedTileAddress::x)).toList()) {
                json.writeStartObject().write("z", address.zoom()).write("x", address.x()).write("y", address.y());
                TileIdentity identity = input.tileManifest().get(address);
                if (identity == null) {
                    json.write("status", "not-identified");
                } else {
                    json.write("identifiedSha256", identity.sha256());
                    TileCopy copy = copies.get(identity);
                    json.write("status", copy == null ? "identified-original-bytes-unavailable" : copy.status());
                    if (copy != null && copy.path() != null) json.write("path", copy.path());
                }
                json.writeEnd();
            }
            json.writeEnd();
        });
    }

    private void discardUnbound(ReviewScanInput input) {
        // Snapshot capture may identify an original whose digest differs from the displayed tile.
        // Such bytes must not leak into the scan spool as if they were bound to its manifest.
        var iterator = copies.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            TileIdentity identity = entry.getKey();
            if (identity.equals(input.tileManifest().get(identity.address()))) continue;
            try {
                deleteCopy(entry.getValue());
                iterator.remove();
            } catch (IOException exception) {
                noteFailure(exception);
            }
        }
    }

    private void deleteCopy(TileCopy copy) throws IOException {
        if (copy.path() != null) Files.deleteIfExists(directory.resolve(copy.path()));
    }

    void discardAllOriginals() {
        for (var copy : copies.values()) {
            try {
                deleteCopy(copy);
            } catch (IOException exception) {
                noteFailure(exception);
            }
        }
        copies.clear();
    }

    void result(String name, ReviewScanResult result, FeatureScope mapScope) {
        write(name, json -> {
            json.writeStartObject();
            Map<String, Footprint> coverage = new LinkedHashMap<>();
            for (var category : ReviewScanResult.Coverage.values()) {
                var footprint = result.coverage().get(category);
                if (footprint != null) coverage.put(category.name(), footprint);
            }
            footprints(json, coverage);
            json.writeStartArray("findings");
            for (var area : result.areas()) {
                json.writeStartObject();
                if (mapScope != null) json.write("unclippedAreaKey",
                        HighwayReviewController.key(mapScope, area.footprint().area()).value());
                footprint(json, "footprint", area.footprint());
                json.writeStartArray("portions");
                for (var portion : area.portions()) {
                    json.writeStartObject().write("reason", portion.reason().name())
                            .write("supportedLengthMetres", portion.supportedLengthMetres()).writeStartArray("points");
                    for (var point : portion.points()) json.writeStartArray().write(point.lon()).write(point.lat()).writeEnd();
                    json.writeEnd();
                    footprint(json, "footprint", portion.footprint());
                    json.writeEnd();
                }
                json.writeEnd().writeEnd();
            }
            json.writeEnd().writeEnd();
        });
    }

    void progress(int percent) {
        if (progress.size() < 100) progress.add(new Progress(percent, elapsedMillis()));
    }

    void ridge(RidgeEdge edge) {
        if (problem != null || token.isCancelled()) return;
        var road = edge.road();
        try {
            ridges.write(csv(edge.from()) + "," + csv(edge.to()) + "," + edge.direct() + ","
                    + edge.edgeSupportedMetres() + "," + edge.decision() + "," + edge.supportedMetres() + ","
                    + (road == null ? ",,,," : road.wayId() + "," + road.segmentIndex() + ","
                    + csv(road.point()) + "," + road.distanceMetres()));
            ridges.newLine();
        } catch (IOException exception) {
            noteFailure(exception);
        }
    }

    void summary(ReviewRasterRegistration registration, Footprint clickedView, ScanState state, Failure failure) {
        write("scan.json", json -> {
            json.writeStartObject().write("schema", 1)
                    .write("inputAndRidgesFrame", "source-native")
                    .write("detectorResultFrame", "source-native")
                    .write("mapResultFrame", "registered-map")
                    .write("coordinateOrder", "longitude, latitude in decimal degrees")
                    .write("footprintEncoding", "closed area paths with exterior and interior rings; apply nonzero winding")
                    .write("tileEncoding", "exact identified original PNG bytes; native XYZ")
                    .write("workerState", state.name()).write("workerFailure", failure.name())
                    .write("workerStartedUtc", started.toString()).write("workerElapsedMillis", elapsedMillis())
                    .writeStartObject("registration").write("projection", registration.projectionCode())
                    .write("eastProjectionUnits", registration.east()).write("northProjectionUnits", registration.north())
                    .writeEnd();
            footprint(json, "clickedMapView", clickedView);
            json.writeStartArray("detectorProgress");
            for (var sample : progress) {
                json.writeStartObject().write("percent", sample.percent()).write("elapsedMillis", sample.elapsedMillis())
                        .writeEnd();
            }
            json.writeEnd().writeEnd();
        });
    }

    private long elapsedMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static void footprints(JsonGenerator json, Map<String, Footprint> masks) {
        json.writeStartObject("coverage");
        masks.forEach((name, mask) -> footprint(json, name, mask));
        json.writeEnd();
    }

    private static void footprint(JsonGenerator json, String name, Footprint footprint) {
        json.writeStartArray(name);
        var iterator = footprint.area().getPathIterator(null, 1e-8);
        double[] xy = new double[6];
        double firstX = 0, firstY = 0;
        while (!iterator.isDone()) {
            int type = iterator.currentSegment(xy);
            if (type == PathIterator.SEG_MOVETO) {
                firstX = xy[0];
                firstY = xy[1];
                json.writeStartArray();
            }
            if (type == PathIterator.SEG_CLOSE) {
                json.writeStartArray().write(firstX).write(firstY).writeEnd().writeEnd();
            } else {
                json.writeStartArray().write(xy[0]).write(xy[1]).writeEnd();
            }
            iterator.next();
        }
        json.writeEnd();
    }

    private static void point(JsonGenerator json, String name, GeographicPoint point) {
        json.writeStartArray(name).write(point.lon()).write(point.lat()).writeEnd();
    }

    private static String csv(GeographicPoint point) {
        return point.lon() + "," + point.lat();
    }

    private void write(String name, java.util.function.Consumer<JsonGenerator> content) {
        if (problem != null) return;
        try (var stream = metadataStream(name); var json = Json.createGeneratorFactory(JSON_OPTIONS).createGenerator(stream)) {
            content.accept(json);
        } catch (IOException | RuntimeException exception) {
            noteFailure(exception);
        }
    }

    private OutputStream metadataStream(String name) throws IOException {
        var stream = Files.newOutputStream(directory.resolve(name), java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE);
        return new OutputStream() {
            @Override public void write(int value) throws IOException {
                reserve(1);
                stream.write(value);
            }

            @Override public void write(byte[] bytes, int start, int length) throws IOException {
                reserve(length);
                stream.write(bytes, start, length);
            }

            private void reserve(int size) throws IOException {
                if (size > remainingMetadataBytes) throw new IOException("Review scan evidence exceeds its metadata budget");
                remainingMetadataBytes -= size;
            }

            @Override public void close() throws IOException { stream.close(); }
        };
    }

    private void noteFailure(Throwable error) {
        if (problem == null) problem = error;
    }

    Throwable problem() { return problem; }

    boolean written() { return problem == null; }

    @Override public void close() {
        try {
            ridges.close();
        } catch (IOException exception) {
            noteFailure(exception);
        }
    }
}
