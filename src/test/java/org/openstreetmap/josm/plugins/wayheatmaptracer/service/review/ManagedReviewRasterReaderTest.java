package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.*;

class ManagedReviewRasterReaderTest {
    @TempDir Path root;
    private final ManagedTileGeneration generation = new ManagedTileGeneration(9);
    private final ManagedTileAddress address = new ManagedTileAddress("all", "hot", 15, 1, 1);
    private final ReviewScanInput.ScanSource source = new ReviewScanInput.ScanSource(
        new ReviewScanInput.FeatureScope("test", "series", "ALL"), generation, "HOT", 15);

    @Test void readsOnlyTheIdentifiedLocalOriginalAndNeverUsesTransport() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(root, classifier);
        var calls = new AtomicInteger();
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            calls.incrementAndGet(); throw new AssertionError("unexpected transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(generation);
            var reader = new ManagedReviewRasterReader(coordinator);
            var token = new CancellationToken();
            assertTrue(reader.identify(source, address, token).isEmpty());
            var request = new TileRequest(address, generation, TilePurpose.MANAGED_DISPLAY,
                TileCachePolicy.USE_CACHE, Instant.now().plusSeconds(20), token);
            cache.write(request, png(9));
            var identity = reader.identify(source, address, token).orElseThrow();
            var image = reader.read(identity, token).orElseThrow();
            assertEquals(0xffff7800, image.getRGB(9, 9));
            image.setRGB(9, 9, 0);
            assertEquals(0xffff7800, reader.read(identity, token).orElseThrow().getRGB(9, 9));
            cache.write(request, png(11));
            assertTrue(reader.read(identity, token).isEmpty());
            var wrongSource = new ReviewScanInput.ScanSource(source.scope(), new ManagedTileGeneration(10), "hot", 15);
            assertTrue(reader.identify(wrongSource, address, token).isEmpty());
            assertTrue(reader.identify(source, new ManagedTileAddress("run", "hot", 15, 1, 1), token).isEmpty());
            token.cancel();
            assertTrue(reader.identify(source, address, token).isEmpty());
            assertTrue(reader.read(identity, token).isEmpty());
            assertEquals(0, calls.get());
        }
    }

    @Test void displayPreparedOriginalIsTheSameNativeRasterWithoutFurtherTransport() throws Exception {
        var classifier = new TileDecoderClassifier();
        var bytes = png(9);
        var calls = new AtomicInteger();
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            calls.incrementAndGet();
            return new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png", bytes,
                null, Duration.ZERO, "");
        }, new ManagedTileCache(root, classifier), classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(generation);
            var request = new TileRequest(address, generation, TilePurpose.MANAGED_DISPLAY,
                TileCachePolicy.USE_CACHE, Instant.now().plusSeconds(20), new CancellationToken());
            var display = coordinator.fetch(request, CredentialSnapshot.fromConfig(null))
                .toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertArrayEquals(bytes, display.encodedBytes());
            var reader = new ManagedReviewRasterReader(coordinator);
            var identity = reader.identify(source, address, new CancellationToken()).orElseThrow();
            var nativeRaster = reader.read(identity, new CancellationToken()).orElseThrow();
            assertEquals(display.image().getRGB(9, 9), nativeRaster.getRGB(9, 9));
            assertEquals(512, nativeRaster.getWidth());
            assertEquals(1, calls.get());
        }
    }

    @Test void directLeaseReadBindsDisplayIdentityThroughPublication() throws Exception {
        var classifier = new TileDecoderClassifier();
        var cache = new ManagedTileCache(root, classifier);
        var calls = new AtomicInteger();
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            calls.incrementAndGet(); throw new AssertionError("unexpected transport");
        }, cache, classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(generation);
            var reader = new ManagedReviewRasterReader(coordinator);
            var token = new CancellationToken();
            var initial = png(9);
            var request = new TileRequest(address, generation, TilePurpose.MANAGED_DISPLAY,
                TileCachePolicy.USE_CACHE, Instant.now().plusSeconds(20), token);
            cache.write(request, initial);
            var digest = classifier.decodeAndClassify(address, "image/png", initial).quality().sha256();
            var displayIdentity = new ReviewScanInput.TileIdentity(source, address, digest);
            try (var lease = reader.openScan(source)) {
                assertTrue(lease.read(displayIdentity, token).isPresent());
                cache.write(request, png(11));
                assertTrue(lease.read(displayIdentity, token).isEmpty());
                assertFalse(lease.publishIfCurrent(() -> fail("Replaced bytes must prevent publication")));
            }
            try (var lease = reader.openScan(source)) {
                assertTrue(lease.read(displayIdentity, token).isEmpty());
            }
            assertEquals(0, calls.get());
        }
    }

    private static byte[] png(int x) throws Exception {
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 512; y++) image.setRGB(x, y, 0xffff7800);
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }
}
