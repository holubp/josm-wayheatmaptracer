package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import jakarta.json.Json;
import jakarta.json.stream.JsonGenerator;
import java.awt.geom.PathIterator;
import java.awt.image.BufferedImage;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalLong;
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
    private static final long MIB = 1024L * 1024;
    private static final long MAX_TILE_BYTES = 8 * MIB;
    private static final String RIDGES = "ridges.csv";
    private static final String CATALOG = "artifact-status.json";
    private static final String RIDGE_DETAILS = "ridge-details.json";
    private static final int MAX_RIDGE_DETAILS = 4096;
    private static final Map<String, Long> FILE_LIMITS = Map.of(
            "tiles.json", 12 * MIB, "map-result.json", 12 * MIB, "detector-result.json", 12 * MIB,
            "input.json", 3 * MIB, "comparison-highways.json", 6 * MIB, RIDGES, 6 * MIB,
            "scan.json", 128 * 1024L, CATALOG, 128 * 1024L, RIDGE_DETAILS, 1024 * 1024L);
    private final Path directory;
    private final Path scratch;
    private final Path complete;
    private final Path originals;
    private final CancellationToken token;
    private final Map<String, Long> limits;
    private final Instant started = Instant.now();
    private final long startNanos = System.nanoTime();
    private final Map<TileIdentity, TileCopy> copies = new HashMap<>();
    private final Map<String, String> statuses = new LinkedHashMap<>();
    private final ArrayList<String> baseOnlyArtifacts = new ArrayList<>();
    private final ArrayList<Progress> progress = new ArrayList<>();
    private final ArrayList<DetailRow> ridgeDetails = new ArrayList<>();
    private boolean detailsTruncated;
    private long ridgeRowNumber;
    private final OutputStream ridges;
    private long remainingTileBytes = MAX_TILE_BYTES;
    private long remainingRidgeBytes;
    private Throwable problem;
    private ReviewScanInput detachedInput;
    private ReviewScanResult nativeResult;
    private boolean ridgeTruncated;
    private boolean ridgeWriteFailed;
    private boolean published;

    /** The directory is a fresh path with an existing private parent. finished runs on the owner
     * after the worker stops writing and the attempt has a terminal outcome. */
    public interface Recording {
        Path directory();
        default void scanIdentity(String identity) { }
        void finished(Outcome outcome);

        /** The owner has accepted, refused or cancelled the scan. May precede quiescence. */
        default void resolved(Outcome outcome) { }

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
    record BandProfile(double minimumCoreIntensity, double maximumCoreIntensity, double maximumFlankIntensity) { }
    record ValleyProfile(double minimumIntensity, double lowThreshold, Double sampledLowSpanSourcePixels) { }
    enum JunctionOutcome {
        PAIR_REJECTED, TWO_COORDINATE_ARMS, UNKNOWN_ENDPOINT_IDENTITY, TWO_CONNECTED_ARMS,
        PAIR_OUTSIDE_DIRECTION_GATE, AMBIGUOUS, UNIQUE
    }
    record JunctionCheck(JunctionOutcome outcome, int coordinateArms, Integer connectedArms,
                         Integer alignedApproaches, Integer alignedDepartures, Integer alternativesTested,
                         Integer matchingAlternativesAtLeast) { }
    record RidgeDetail(int originalEdge, ReviewArea.DecisionRule rule, OptionalDouble observedOverlapMetres,
                       OptionalLong explainingWay, RoadMatch candidate, BandProfile band, ValleyProfile valley,
                       JunctionCheck junction) {
        RidgeDetail(int originalEdge, ReviewArea.DecisionRule rule, OptionalDouble observedOverlapMetres,
                OptionalLong explainingWay, RoadMatch candidate) {
            this(originalEdge, rule, observedOverlapMetres, explainingWay, candidate, null, null, null);
        }
    }
    private record DetailRow(long csvRow, RidgeDetail detail) { }
    record RidgeEdge(GeographicPoint from, GeographicPoint to, boolean direct, double edgeSupportedMetres,
                     String decision, double supportedMetres, RoadMatch road, RidgeDetail detail) {
        RidgeEdge(GeographicPoint from, GeographicPoint to, boolean direct, double edgeSupportedMetres,
                String decision, double supportedMetres, RoadMatch road) {
            this(from, to, direct, edgeSupportedMetres, decision, supportedMetres, road, null);
        }
    }
    private record TileCopy(String status, String path) { }
    private record Progress(int percent, long elapsedMillis) { }

    ReviewScanEvidence(Path directory, CancellationToken token) throws IOException {
        this(directory, token, Map.of());
    }

    ReviewScanEvidence(Path directory, CancellationToken token, Map<String, Long> limitOverrides) throws IOException {
        this.directory = directory;
        this.token = token;
        limits = new HashMap<>(FILE_LIMITS);
        limits.putAll(limitOverrides);
        scratch = Files.createTempDirectory(directory.toAbsolutePath().getParent(), ".working-scan-");
        try {
            complete = Files.createDirectory(scratch.resolve("complete"));
            originals = Files.createDirectory(scratch.resolve("originals"));
        } catch (IOException | RuntimeException error) {
            clearScratch();
            throw error;
        }
        remainingRidgeBytes = limits.get(RIDGES);
        OutputStream ridgeOutput = null;
        try {
            ridgeOutput = new BufferedOutputStream(Files.newOutputStream(scratch.resolve(RIDGES)));
        } catch (IOException | RuntimeException error) {
            ridgeWriteFailed = true;
            noteFailure(error);
        }
        ridges = ridgeOutput;
        ridgeRow("from_lon,from_lat,to_lon,to_lat,direct,edge_supported_metres,decision,"
                + "run_supported_metres,road_way_id,road_segment_index,road_lon,road_lat,road_distance_metres");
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
        if (token.isCancelled() || copies.containsKey(identity)) return;
        if (png.length > remainingTileBytes) {
            copies.put(identity, new TileCopy("tile-budget-exceeded", null));
            return;
        }
        // Keep unattested candidates outside the directory that can ever be published.
        remainingTileBytes -= png.length;
        var address = identity.address();
        String name = address.zoom() + "-" + address.x() + "-" + address.y() + "-" + identity.sha256() + ".png";
        try {
            Files.write(originals.resolve(name), png, java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE);
            copies.put(identity, new TileCopy("exact-identified-original", name));
        } catch (IOException | RuntimeException error) {
            copies.put(identity, new TileCopy("original-write-error", null));
            noteFailure(error);
        }
    }

    void input(ReviewScanInput input) {
        detachedInput = input;
        write("tiles.json", json -> {
            json.writeStartArray();
            for (var address : input.eligibleAddresses().stream().sorted(Comparator
                    .comparingInt(ManagedTileAddress::y).thenComparingInt(ManagedTileAddress::x)).toList()) {
                json.writeStartObject().write("z", address.zoom()).write("x", address.x()).write("y", address.y());
                TileIdentity identity = input.tileManifest().get(address);
                if (identity == null) {
                    json.write("status", "not-identified");
                } else {
                    json.write("identifiedSha256", identity.sha256());
                    TileCopy copy = bindOriginal(identity);
                    json.write("status", copy.status());
                    if (copy.path() != null) json.write("path", copy.path());
                }
                json.writeEnd();
            }
            json.writeEnd();
        });
        copies.clear();
        // A missing manifest must not leave otherwise unexplained images in the evidence directory.
        if (!"complete".equals(statuses.get("tiles.json"))) clearTree(complete.resolve("tiles"));
    }

    private TileCopy bindOriginal(TileIdentity identity) {
        TileCopy copy = copies.get(identity);
        if (copy == null) return new TileCopy("identified-original-bytes-unavailable", null);
        if (copy.path() == null) return copy;
        try {
            Path tiles = Files.createDirectories(complete.resolve("tiles"));
            Files.move(originals.resolve(copy.path()), tiles.resolve(copy.path()));
            return new TileCopy(copy.status(), "tiles/" + copy.path());
        } catch (IOException | RuntimeException error) {
            noteFailure(error);
            return new TileCopy("original-write-error", null);
        }
    }

    private void writeInputDetails(ReviewScanInput input) {
        write("input.json", json -> {
            json.writeStartObject();
            var source = input.source();
            json.writeStartObject("source").write("provider", source.scope().provider())
                    .write("series", source.scope().series()).write("activity", source.scope().activity())
                    .write("palette", source.palette()).write("generation", source.generation().value())
                    .write("zoom", source.zoom()).writeEnd();
            json.write("minimumOutsideLengthMetres", input.options().minimumOutsideLengthMetres())
                    .write("highwayToleranceMetres", input.options().highwayToleranceMetres())
                    .write("traceSensitivity", input.options().traceSensitivity().name())
                    .write("traceSensitivityPolicy", input.options().traceSensitivity().policyId())
                    .write("layerRevision", input.layerRevision());
            if (input.priorityCentre().isPresent()) {
                var centre = input.priorityCentre().orElseThrow();
                json.writeStartArray("nativePriorityCentre").write(centre.lon()).write(centre.lat()).writeEnd();
            }
            if (input.comparisonSupport().isPresent())
                json.write("requiredHaloMetres", input.comparisonSupport().get().requiredHaloMetres());
            footprints(json, Map.of("downloaded", input.downloaded(), "assessable", input.assessable(),
                    "unknownImagery", input.unknownImagery(), "unknownOsm", input.unknownOsm(),
                    "boundaryMargin", input.boundaryMargin(), "unknownSupport", input.unknownSupport()));
            json.writeEnd();
        });
        writeWithOptionalDetails("comparison-highways.json", (json, includeDetails) -> {
            json.writeStartArray();
            for (var segment : input.highways()) {
                json.writeStartObject().write("wayId", segment.wayId()).write("segmentIndex", segment.index());
                point(json, "from", new GeographicPoint(segment.lon1(), segment.lat1()));
                point(json, "to", new GeographicPoint(segment.lon2(), segment.lat2()));
                if (includeDetails) segment.endpoints().ifPresent(endpoints -> json.write("fromNodeId", endpoints.from())
                        .write("toNodeId", endpoints.to()));
                json.writeEnd();
            }
            json.writeEnd();
        });
    }

    void nativeResult(ReviewScanResult result) { nativeResult = result; }

    void mapResult(ReviewScanResult result, FeatureScope scope) {
        result("map-result.json", result, scope);
    }

    private void result(String name, ReviewScanResult result, FeatureScope mapScope) {
        writeWithOptionalDetails(name, (json, includeDetails) -> {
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
                    if (includeDetails) portion.comparison().flatMap(ReviewArea.RoadComparison::decision)
                            .ifPresent(decision -> writeDecision(json, decision));
                    footprint(json, "footprint", portion.footprint());
                    json.writeEnd();
                }
                json.writeEnd().writeEnd();
            }
            json.writeEnd().writeEnd();
        });
    }

    private static void writeDecision(JsonGenerator json, ReviewArea.DecisionSummary decision) {
        json.writeStartObject("originalReference").write("row", decision.originalRow())
                .write("part", decision.originalPart()).writeEnd();
        json.writeStartObject("roadDecision").write("rule", decision.rule());
        decision.explainingWay().ifPresent(value -> json.write("explainingWay", value));
        decision.observedOverlapMetres().ifPresent(value -> json.write("observedOverlapMetres", value));
        decision.outsideMetres().ifPresent(value -> json.write("outsideMetres", value));
        decision.minOffsetMetres().ifPresent(value -> json.write("minOffsetMetres", value));
        decision.maxOffsetMetres().ifPresent(value -> json.write("maxOffsetMetres", value));
        json.writeEnd();
    }

    void progress(int percent) {
        if (progress.size() < 100) progress.add(new Progress(percent, elapsedMillis()));
    }

    void ridge(RidgeEdge edge) {
        if (ridgeTruncated || ridgeWriteFailed || token.isCancelled()) return;
        var road = edge.road();
        ridgeRow(csv(edge.from()) + "," + csv(edge.to()) + "," + edge.direct() + ","
                + edge.edgeSupportedMetres() + "," + edge.decision() + "," + edge.supportedMetres() + ","
                + (road == null ? ",,,," : road.wayId() + "," + road.segmentIndex() + ","
                + csv(road.point()) + "," + road.distanceMetres()));
        if (ridgeTruncated || ridgeWriteFailed) return;
        ridgeRowNumber++;
        if (edge.detail() != null) {
            if (ridgeDetails.size() < MAX_RIDGE_DETAILS) ridgeDetails.add(new DetailRow(ridgeRowNumber, edge.detail()));
            else detailsTruncated = true;
        }
    }

    private void ridgeRow(String row) {
        if (ridgeWriteFailed) return;
        byte[] line = (row + "\n").getBytes(StandardCharsets.UTF_8);
        if (line.length > remainingRidgeBytes) {
            ridgeTruncated = true;
            return;
        }
        try {
            ridges.write(line);
            remainingRidgeBytes -= line.length;
        } catch (IOException | RuntimeException error) {
            ridgeWriteFailed = true;
            noteFailure(error);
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

    private void writeWithOptionalDetails(String name, BiConsumer<JsonGenerator, Boolean> content) {
        write(name, json -> content.accept(json, true));
        if (!"omitted-byte-limit".equals(statuses.get(name))) return;
        // The entire legacy artifact must fit the original cap. Keep its catalog status readable by older tools.
        write(name, json -> content.accept(json, false));
        if ("complete".equals(statuses.get(name))) baseOnlyArtifacts.add(name);
    }

    private void write(String name, java.util.function.Consumer<JsonGenerator> content) {
        write(name, limits.get(name), content);
    }

    private void write(String name, long byteLimit, java.util.function.Consumer<JsonGenerator> content) {
        Path staged = scratch.resolve(name);
        try {
            try (var stream = new CappedOutput(Files.newOutputStream(staged), byteLimit);
                    var json = Json.createGenerator(stream)) {
                content.accept(json);
            }
            Files.move(staged, complete.resolve(name));
            statuses.put(name, "complete");
        } catch (IOException | RuntimeException error) {
            if (exceededLimit(error)) {
                statuses.put(name, "omitted-byte-limit");
            } else {
                statuses.put(name, error instanceof IOException ? "omitted-io-error" : "omitted-serialization-error");
                noteFailure(error);
            }
            clearTree(staged);
        }
    }

    private static void writeProfiles(JsonGenerator json, RidgeDetail detail) {
        if (detail.band() != null) {
            BandProfile band = detail.band();
            json.writeStartObject("bandProfile").write("minimumCoreIntensity", band.minimumCoreIntensity())
                    .write("maximumCoreIntensity", band.maximumCoreIntensity())
                    .write("maximumFlankIntensity", band.maximumFlankIntensity()).writeEnd();
        }
        if (detail.valley() != null) {
            ValleyProfile valley = detail.valley();
            json.writeStartObject("valleyProfile").write("minimumIntensity", valley.minimumIntensity())
                    .write("lowThreshold", valley.lowThreshold());
            if (valley.sampledLowSpanSourcePixels() != null)
                json.write("sampledLowSpanSourcePixels", valley.sampledLowSpanSourcePixels());
            json.writeEnd();
        }
    }

    private static void writeJunction(JsonGenerator json, JunctionCheck check) {
        json.writeStartObject("junctionCheck").write("outcome", check.outcome().name())
                .write("coordinateArms", check.coordinateArms());
        if (check.connectedArms() != null) json.write("connectedArms", check.connectedArms());
        if (check.alignedApproaches() != null) json.write("alignedApproaches", check.alignedApproaches());
        if (check.alignedDepartures() != null) json.write("alignedDepartures", check.alignedDepartures());
        if (check.alternativesTested() != null) json.write("alternativesTested", check.alternativesTested());
        if (check.matchingAlternativesAtLeast() != null)
            json.write("matchingAlternativesAtLeast", check.matchingAlternativesAtLeast());
        json.writeEnd();
    }

    private static boolean exceededLimit(Throwable error) {
        return error instanceof ByteLimit || error.getCause() instanceof ByteLimit;
    }

    private static final class ByteLimit extends IOException {
        private ByteLimit() { super("Review scan artifact exceeds its byte budget"); }
    }

    private static final class CappedOutput extends OutputStream {
        private final OutputStream stream;
        private long remaining;

        private CappedOutput(OutputStream stream, long limit) {
            this.stream = stream;
            remaining = limit;
        }

        @Override public void write(int value) throws IOException {
            reserve(1);
            stream.write(value);
        }

        @Override public void write(byte[] bytes, int start, int length) throws IOException {
            reserve(length);
            stream.write(bytes, start, length);
        }

        private void reserve(int size) throws ByteLimit {
            if (size > remaining) throw new ByteLimit();
            remaining -= size;
        }

        @Override public void close() throws IOException { stream.close(); }
    }

    private void noteFailure(Throwable error) {
        if (problem == null) problem = error;
    }

    Throwable problem() { return problem; }

    /** The completed catalog and only the artifacts it describes are available for attachment. */
    boolean written() { return published; }

    private void finishRidges() {
        if (ridges != null) {
            try {
                ridges.close();
            } catch (IOException | RuntimeException error) {
                ridgeWriteFailed = true;
                noteFailure(error);
            }
        }
        if (ridgeWriteFailed) {
            statuses.put(RIDGES, "omitted-io-error");
        } else if (ridgeTruncated && remainingRidgeBytes == limits.get(RIDGES)) {
            statuses.put(RIDGES, "omitted-byte-limit");
        } else {
            try {
                Files.move(scratch.resolve(RIDGES), complete.resolve(RIDGES));
                statuses.put(RIDGES, ridgeTruncated ? "truncated-byte-limit" : "complete");
            } catch (IOException | RuntimeException error) {
                statuses.put(RIDGES, "omitted-io-error");
                noteFailure(error);
            }
        }
    }

    private void clearTree(Path tree) {
        try {
            if (!Files.exists(tree)) return;
            try (var paths = Files.walk(tree)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        } catch (IOException | RuntimeException error) {
            noteFailure(error);
        }
    }

    private void clearScratch() { clearTree(scratch); }

    @Override public void close() {
        try {
            if (nativeResult != null) result("detector-result.json", nativeResult, null);
            finishRidges();
            if (!ridgeDetails.isEmpty() || detailsTruncated) {
                write(RIDGE_DETAILS, Math.min(remainingRidgeBytes, limits.get(RIDGE_DETAILS)), json -> {
                    json.writeStartObject().write("schema", 1)
                            .write("scope", "recorded-classification-checks")
                            .write("truncated", detailsTruncated || ridgeTruncated || ridgeWriteFailed).writeStartArray("edges");
                    for (DetailRow row : ridgeDetails) {
                        RidgeDetail detail = row.detail();
                        json.writeStartObject().write("csvDataRow", row.csvRow()).write("originalEdge", detail.originalEdge())
                                .write("rule", detail.rule().name());
                        detail.observedOverlapMetres().ifPresent(value -> json.write("observedOverlapMetres", value));
                        detail.explainingWay().ifPresent(value -> json.write("explainingWay", value));
                        if (detail.candidate() != null) {
                            RoadMatch candidate = detail.candidate();
                            json.writeStartObject("comparisonCandidate").write("way", candidate.wayId())
                                    .write("segment", candidate.segmentIndex()).write("offsetMetres", candidate.distanceMetres())
                                    .writeEnd();
                        }
                        writeProfiles(json, detail);
                        if (detail.junction() != null) writeJunction(json, detail.junction());
                        json.writeEnd();
                    }
                    json.writeEnd().writeEnd();
                });
                if (detailsTruncated && "complete".equals(statuses.get(RIDGE_DETAILS)))
                    statuses.put(RIDGE_DETAILS, "truncated-row-limit");
                else if ((ridgeTruncated || ridgeWriteFailed) && "complete".equals(statuses.get(RIDGE_DETAILS)))
                    statuses.put(RIDGE_DETAILS, "truncated-ridge-evidence");
            }
            if (detachedInput != null) writeInputDetails(detachedInput);
            write(CATALOG, json -> {
                json.writeStartObject().write("schema", 1)
                        .write("ridgeEvidenceScope", "observations-including-unpublished")
                        .write("nativeFindingAuthority", "detector-result.json")
                        .write("mapFindingAuthority", "map-result.json")
                        .writeStartObject("artifacts");
                FILE_LIMITS.keySet().stream().filter(name -> !CATALOG.equals(name)).sorted()
                        .forEach(name -> json.write(name, statuses.getOrDefault(name, "not-produced")));
                json.writeEnd();
                if (!baseOnlyArtifacts.isEmpty()) {
                    json.writeStartObject("additiveDetails");
                    baseOnlyArtifacts.stream().sorted().forEach(name -> json.write(name, "omitted-byte-limit"));
                    json.writeEnd();
                }
                json.writeEnd();
            });
            if ("complete".equals(statuses.get(CATALOG))) {
                // Refuse to attach files if an omitted manifest left images that cannot be described.
                if (!"complete".equals(statuses.get("tiles.json")) && Files.exists(complete.resolve("tiles"))) return;
                Files.move(complete, directory);
                published = true;
            }
        } catch (IOException | RuntimeException error) {
            noteFailure(error);
        } finally {
            ridgeDetails.clear();
            clearScratch();
        }
    }
}
