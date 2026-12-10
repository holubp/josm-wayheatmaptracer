package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.*;

class ReviewRecordingImageryTest {
    @TempDir Path root;
    private final ManagedTileGeneration generation = new ManagedTileGeneration(9);
    private final ManagedTileAddress center = new ManagedTileAddress("all", "hot", 15, 16384, 16384);
    private final TileDecoderClassifier classifier = new TileDecoderClassifier();

    @Test void savesActualActivityAndOnlyValidatedCachedOriginalsNearEdits() throws Exception {
        var calls = new AtomicInteger();
        byte[] png = png();
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            calls.incrementAndGet();
            return new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200,
                "image/png; synthetic-private-value", png, null, Duration.ofMillis(4), "synthetic-private-value");
        }, cache(), classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(generation);
            try (var recording = new ReviewRecordingImagery(coordinator)) {
                recording.remember(source(), new ReviewRasterRegistration("EPSG:3857", 0, 0));
                assertEquals(TileFetchStatus.SUCCESS_NETWORK, fetch(coordinator, center).status());
                assertEquals(TileFetchStatus.SUCCESS_MEMORY_CACHE, fetch(coordinator, center).status());
                assertTrue(new ManagedReviewRasterReader(coordinator)
                    .identify(source(), center, new CancellationToken()).isPresent());
                recording.close();
                fetch(coordinator, new ManagedTileAddress("all", "hot", 15, 16390, 16390));
                coordinator.updateActiveGeneration(new ManagedTileGeneration(10));
                var dir = root.resolve("bundle");
                recording.write(dir, List.of(new Bounds(-.003, .001, -.001, .003)), new CancellationToken());
                var json = read(dir);
                assertEquals("unavailable", json.getString("externalJosmTileActivity"));
                assertEquals(1, json.getJsonObject("counters").getInt("transportExecutions"));
                var events = json.getJsonArray("events");
                assertEquals(List.of("REQUEST", "TRANSPORT_STARTED", "TRANSPORT_COMPLETED", "RESULT", "REQUEST", "RESULT",
                        "LOCAL_CACHE_AVAILABLE"),
                    events.getValuesAs(JsonObject.class).stream().map(event -> event.getString("kind")).toList());
                assertEquals("SUCCESS_MEMORY_CACHE", events.getJsonObject(5).getString("status"));
                var nativeImagery = json.getJsonObject("nativeImagery");
                assertEquals(1, nativeImagery.getInt("copied"));
                assertEquals(8, nativeImagery.getInt("missing"));
                var entry = nativeImagery.getJsonArray("tiles").getValuesAs(JsonObject.class).stream()
                    .filter(tile -> tile.getString("outcome").equals("copied")).findFirst().orElseThrow();
                assertArrayEquals(png, Files.readAllBytes(dir.resolve(entry.getString("file"))));
                assertFalse(Files.readString(dir.resolve("tile-activity.json")).contains("synthetic-private-value"));
                assertEquals(2, calls.get(), "The export must not fetch missing tiles");
            }
        }
    }

    @Test void savingWhileOpenKeepsObservingUntilExplicitClose() throws Exception {
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("an export must never enter transport");
        }, cache(), classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(generation);
            try (var recording = new ReviewRecordingImagery(coordinator)) {
                var reader = new ManagedReviewRasterReader(coordinator);
                var before = root.resolve("before");
                recording.write(before, List.of(), new CancellationToken());
                assertTrue(read(before).getJsonArray("events").isEmpty());
                assertTrue(reader.identify(source(), center, new CancellationToken()).isEmpty());
                var after = root.resolve("after");
                recording.write(after, List.of(), new CancellationToken());
                assertEquals("LOCAL_CACHE_UNAVAILABLE",
                    read(after).getJsonArray("events").getJsonObject(0).getString("kind"));
            }
        }
    }

    @Test void failedWriteCanBeRetriedAndOversizedExtentsHaveBoundedWork() throws Exception {
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("an export must never enter transport");
        }, cache(), classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(generation);
            try (var recording = new ReviewRecordingImagery(coordinator)) {
                recording.remember(source(), new ReviewRasterRegistration("EPSG:3857", 0, 0));
                var extent = List.of(new Bounds(-20, -20, 20, 20));
                var badDir = Files.writeString(root.resolve("file"), "not a directory");
                assertThrows(IOException.class, () -> recording.write(badDir, extent, new CancellationToken()));
                var dir = root.resolve("retry");
                var cancelled = new CancellationToken();
                cancelled.cancel();
                assertThrows(CancellationException.class, () -> recording.write(dir, extent, cancelled));
                assertFalse(Files.exists(dir));
                recording.write(dir, extent, new CancellationToken());
                var imagery = read(dir).getJsonObject("nativeImagery");
                assertEquals(1, imagery.getInt("extentSourcePairsOverTileLimit"));
                assertEquals(0, imagery.getInt("missing"));
            }
        }
    }

    @Test void longRecordingsBoundTheEventLogAndReportDroppedActivity() throws Exception {
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            throw new AssertionError("a cancelled request must never enter transport");
        }, cache(), classifier, TileReliabilityPolicy.defaults())) {
            try (var recording = new ReviewRecordingImagery(coordinator)) {
                var token = new CancellationToken();
                token.cancel();
                var request = new TileRequest(center, generation, TilePurpose.MANAGED_DISPLAY,
                    TileCachePolicy.USE_CACHE, Instant.now().plusSeconds(10), token);
                var credentials = CredentialSnapshot.fromConfig(null);
                for (int i = 0; i < 2_100; i++) coordinator.fetch(request, credentials);
                recording.close();
                var dir = root.resolve("log");
                recording.write(dir, List.of(), new CancellationToken());
                var json = read(dir);
                assertTrue(json.getInt("droppedEvents") > 0);
                assertEquals(4_200, json.getJsonArray("events").size() + json.getInt("droppedEvents"));
            }
        }
    }

    private ManagedTileCache cache() {
        return new ManagedTileCache(root.resolve("cache"), classifier);
    }

    private ReviewScanInput.ScanSource source() {
        return new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope(
            "synthetic-private-value", "synthetic-private-value", "all"), generation, "hot", 15);
    }

    private TileFetchResult fetch(TileFetchCoordinator coordinator, ManagedTileAddress address) throws Exception {
        var request = new TileRequest(address, generation, TilePurpose.MANAGED_DISPLAY,
            TileCachePolicy.USE_CACHE, Instant.now().plusSeconds(10), new CancellationToken());
        return coordinator.fetch(request, CredentialSnapshot.fromConfig(null))
            .toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static JsonObject read(Path directory) throws IOException {
        try (var reader = Json.createReader(Files.newBufferedReader(directory.resolve("tile-activity.json")))) {
            return reader.readObject();
        }
    }

    private static byte[] png() throws IOException {
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        for (int i = 8; i < 250; i++) image.setRGB(i, i, 0xffff7800);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}
