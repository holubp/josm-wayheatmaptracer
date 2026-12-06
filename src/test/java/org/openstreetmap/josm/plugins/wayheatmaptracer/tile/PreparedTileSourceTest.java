package org.openstreetmap.josm.plugins.wayheatmaptracer.tile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PreparedTileSourceTest {
    private static final ManagedTileGeneration GENERATION = new ManagedTileGeneration(9);
    private static final CredentialSnapshot CREDENTIALS = CredentialSnapshot.forTesting("synthetic-cookie");
    private final TileDecoderClassifier classifier = new TileDecoderClassifier();

    @TempDir Path root;

    @Test
    void ordinaryDisplayAndPreparationShareOneOriginalPng() throws Exception {
        byte[] original = linePng(9, false);
        byte[] replacement = linePng(11, false);
        AtomicReference<byte[]> next = new AtomicReference<>(original);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger transports = new AtomicInteger();
        try (TileFetchCoordinator coordinator = coordinator(root, (request, credentials) -> {
            transports.incrementAndGet();
            entered.countDown();
            await(release);
            return success(next.get());
        })) {
            ManagedTileAddress address = address(1);
            var display = coordinator.fetch(request(address, TilePurpose.MANAGED_DISPLAY,
                TileCachePolicy.USE_CACHE), CREDENTIALS).toCompletableFuture();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            try {
                var preparation = coordinator.fetch(request(address, TilePurpose.REVIEW_PREPARATION,
                    TileCachePolicy.USE_CACHE), CREDENTIALS).toCompletableFuture();
                assertTrue(readPrepared(coordinator, address, new CancellationToken()).isEmpty());
                assertEquals(1, coordinator.stats().singleFlightJoins());
                release.countDown();
                assertArrayEquals(original, display.get(5, TimeUnit.SECONDS).encodedBytes());
                assertArrayEquals(original, preparation.get(5, TimeUnit.SECONDS).encodedBytes());
                assertEquals(1, transports.get());

                PreparedTile pinned = readPrepared(coordinator, address, new CancellationToken()).orElseThrow();
                assertEquals(address, pinned.address());
                assertEquals(GENERATION, pinned.generation());
                assertArrayEquals(original, pinned.pngBytes());
                byte[] callerCopy = pinned.pngBytes();
                callerCopy[0] = 0;
                assertArrayEquals(original, pinned.pngBytes());

                next.set(replacement);
                var forced = coordinator.fetch(request(address, TilePurpose.ACCESS_PROBE,
                    TileCachePolicy.BYPASS_READ_ALLOW_WRITE), CREDENTIALS).toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
                PreparedTile current = readPrepared(coordinator, address, new CancellationToken()).orElseThrow();
                assertEquals(forced.quality().sha256(), current.contentSha256());
                assertArrayEquals(replacement, current.pngBytes());
                assertArrayEquals(original, pinned.pngBytes());
                assertEquals(2, transports.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void localReadNeverStartsOrJoinsTransportAndKeepsCachedDataDuringPause() throws Exception {
        byte[] original = linePng(9, false);
        ManagedTileCache cache = new ManagedTileCache(root, classifier);
        Path corrupt = cache.path(GENERATION, address(4));
        Files.createDirectories(corrupt.getParent());
        Files.write(corrupt, new byte[] {1, 2, 3});
        cache.write(request(address(1), TilePurpose.ALIGNMENT_REQUIRED, TileCachePolicy.USE_CACHE), original);
        cache.write(request(address(2), TilePurpose.ALIGNMENT_REQUIRED, TileCachePolicy.USE_CACHE), original);
        byte[] authenticBlank = linePng(-1, false);
        cache.write(request(address(5), TilePurpose.ALIGNMENT_REQUIRED, TileCachePolicy.USE_CACHE), authenticBlank);
        AtomicInteger transports = new AtomicInteger();
        try (TileFetchCoordinator coordinator = coordinator(root, (request, credentials) -> {
            transports.incrementAndGet();
            return new TransportResponse(TileFetchStatus.RATE_LIMITED, 429, "", null,
                Instant.now().plusSeconds(60), Duration.ZERO, "http-rate-limit");
        })) {
            assertEquals(TileFetchStatus.RATE_LIMITED, coordinator.fetch(request(address(0),
                TilePurpose.ALIGNMENT_REQUIRED, TileCachePolicy.USE_CACHE), CREDENTIALS).toCompletableFuture()
                .get(5, TimeUnit.SECONDS).status());
            assertEquals(TileFetchStatus.SUCCESS_DISK_CACHE, coordinator.fetch(request(address(1),
                TilePurpose.ALIGNMENT_REQUIRED, TileCachePolicy.USE_CACHE), CREDENTIALS).toCompletableFuture()
                .get(5, TimeUnit.SECONDS).status());
            assertEquals(TileFetchStatus.SUCCESS_DISK_CACHE, coordinator.fetch(request(address(2),
                TilePurpose.MANAGED_DISPLAY, TileCachePolicy.USE_CACHE), CREDENTIALS).toCompletableFuture()
                .get(5, TimeUnit.SECONDS).status());
            assertArrayEquals(original, readPrepared(coordinator, address(2), new CancellationToken()).orElseThrow().pngBytes());
            assertTrue(readPrepared(coordinator, address(3), new CancellationToken()).isEmpty());
            assertTrue(readPrepared(coordinator, address(4), new CancellationToken()).isEmpty());
            assertArrayEquals(authenticBlank,
                readPrepared(coordinator, address(5), new CancellationToken()).orElseThrow().pngBytes());
            assertTrue(Files.exists(corrupt));
            CancellationToken cancelled = new CancellationToken();
            cancelled.cancel();
            assertTrue(readPrepared(coordinator, address(2), cancelled).isEmpty());
            coordinator.updateActiveGeneration(new ManagedTileGeneration(10));
            assertTrue(readPrepared(coordinator, address(2), new CancellationToken()).isEmpty());
            assertEquals(0, coordinator.stats().singleFlightJoins());
            assertEquals(1, transports.get());
        }
    }

    @Test
    void replacementBetweenLocalReadAndDigestBindingInvalidatesTheScan() throws Exception {
        var cache = new ManagedTileCache(root, classifier);
        var address = address(1);
        var request = request(address, TilePurpose.MANAGED_DISPLAY, TileCachePolicy.USE_CACHE);
        byte[] original = linePng(9, false);
        cache.write(request, original);
        try (var lease = cache.leaseContents(GENERATION)) {
            var observation = lease.observe(address);
            var loaded = cache.readPrepared(GENERATION, address);
            cache.write(request, linePng(11, false));
            cache.write(request, original); // A restoration cannot erase the intervening different version.
            assertArrayEquals(original, observation.bind(loaded).orElseThrow().pngBytes());
            assertFalse(lease.publishIfCurrent(() -> fail("Published after the observed version changed")));
        }
    }

    @Test
    void bindingIgnoresIdenticalRefreshAndReleasesMissingAndClosedObservations() throws Exception {
        var cache = new ManagedTileCache(root, classifier);
        var boundAddress = address(1);
        var missingAddress = address(2);
        var boundRequest = request(boundAddress, TilePurpose.MANAGED_DISPLAY, TileCachePolicy.USE_CACHE);
        var missingRequest = request(missingAddress, TilePurpose.MANAGED_DISPLAY, TileCachePolicy.USE_CACHE);
        byte[] original = linePng(9, false);
        cache.write(boundRequest, original);
        var publications = new AtomicInteger();
        var lease = cache.leaseContents(GENERATION);
        try (lease) {
            var found = lease.observe(boundAddress);
            var loaded = cache.readPrepared(GENERATION, boundAddress);
            cache.write(boundRequest, original);
            assertTrue(found.bind(loaded).isPresent());
            var missing = lease.observe(missingAddress);
            assertTrue(missing.bind(cache.readPrepared(GENERATION, missingAddress)).isEmpty());
            cache.write(missingRequest, original);
            assertTrue(lease.publishIfCurrent(publications::incrementAndGet));
        }
        assertFalse(lease.publishIfCurrent(publications::incrementAndGet));
        assertEquals(1, publications.get());
    }

    @Test
    void networkSuccessWithoutDiskCommitDoesNotPrepareImagery() throws Exception {
        byte[] original = linePng(9, false);
        Path blockedTarget = new ManagedTileCache(root, classifier).path(GENERATION, address(1));
        Files.createDirectories(blockedTarget);
        Files.write(blockedTarget.resolve("child"), new byte[] {1});
        try (TileFetchCoordinator coordinator = coordinator(root, (request, credentials) -> success(original))) {
            TileRequest request = request(address(1), TilePurpose.REVIEW_PREPARATION, TileCachePolicy.USE_CACHE);
            assertEquals(TileFetchStatus.SUCCESS_NETWORK,
                coordinator.fetch(request, CREDENTIALS).toCompletableFuture().get(5, TimeUnit.SECONDS).status());
            assertEquals(TileFetchStatus.SUCCESS_MEMORY_CACHE,
                coordinator.fetch(request, CREDENTIALS).toCompletableFuture().get(5, TimeUnit.SECONDS).status());
            assertTrue(readPrepared(coordinator, address(1), new CancellationToken()).isEmpty());
        }
    }

    @Test
    void queuedDisplayPromotesSharedPreparationAheadOfBackgroundWork() throws Exception {
        byte[] original = linePng(9, false);
        var defaults = TileReliabilityPolicy.defaults();
        var singleWorker = new TileReliabilityPolicy(1, defaults.maximumQueueSize(), defaults.connectTimeoutMillis(),
            defaults.readTimeoutMillis(), defaults.maximumBodyBytes(), defaults.memoryCacheBytes(),
            defaults.negativeCacheEntries(), defaults.noTileTtl(), defaults.contentFailureTtl(),
            defaults.transientFailureTtl(), defaults.rateLimitFallback());
        var started = new LinkedBlockingQueue<Integer>();
        var release = new CountDownLatch(1);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            int x = request.address().x();
            started.add(x);
            if (x == 0) await(release);
            return success(original);
        }, new ManagedTileCache(root, classifier), classifier, singleWorker, Clock.systemUTC())) {
            coordinator.updateActiveGeneration(GENERATION);
            var busy = coordinator.fetch(request(address(0), TilePurpose.ALIGNMENT_REQUIRED, TileCachePolicy.USE_CACHE),
                CREDENTIALS).toCompletableFuture();
            try {
                assertEquals(0, started.poll(5, TimeUnit.SECONDS));
                var firstBackground = coordinator.fetch(
                    request(address(1), TilePurpose.REVIEW_PREPARATION, TileCachePolicy.USE_CACHE), CREDENTIALS)
                    .toCompletableFuture();
                var nextBackground = coordinator.fetch(
                    request(address(2), TilePurpose.REVIEW_PREPARATION, TileCachePolicy.USE_CACHE), CREDENTIALS)
                    .toCompletableFuture();
                var display = coordinator.fetch(request(address(2), TilePurpose.MANAGED_DISPLAY, TileCachePolicy.USE_CACHE),
                    CREDENTIALS).toCompletableFuture();
                release.countDown();
                assertEquals(2, started.poll(5, TimeUnit.SECONDS));
                assertEquals(1, started.poll(5, TimeUnit.SECONDS));
                assertTrue(busy.get(5, TimeUnit.SECONDS).usable());
                assertTrue(firstBackground.get(5, TimeUnit.SECONDS).usable());
                assertTrue(nextBackground.get(5, TimeUnit.SECONDS).usable());
                assertTrue(display.get(5, TimeUnit.SECONDS).usable());
                assertEquals(1, coordinator.stats().singleFlightJoins());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void displayFloodLeavesAdmissionForAlignmentAndSelectedHealth() throws Exception {
        byte[] original = linePng(9, false);
        var defaults = TileReliabilityPolicy.defaults();
        var singleWorker = new TileReliabilityPolicy(1, 3, defaults.connectTimeoutMillis(),
            defaults.readTimeoutMillis(), defaults.maximumBodyBytes(), defaults.memoryCacheBytes(),
            defaults.negativeCacheEntries(), defaults.noTileTtl(), defaults.contentFailureTtl(),
            defaults.transientFailureTtl(), defaults.rateLimitFallback());
        var started = new LinkedBlockingQueue<Integer>();
        var release = new CountDownLatch(1);
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            int x = request.address().x();
            started.add(x);
            if (x == 0) await(release);
            return success(original);
        }, new ManagedTileCache(root, classifier), classifier, singleWorker)) {
            coordinator.updateActiveGeneration(GENERATION);
            var submitted = new ArrayList<CompletableFuture<TileFetchResult>>();
            submitted.add(coordinator.fetch(request(address(0), TilePurpose.MANAGED_DISPLAY, TileCachePolicy.USE_CACHE),
                CREDENTIALS).toCompletableFuture());
            try {
                assertEquals(0, started.poll(5, TimeUnit.SECONDS));
                for (int x = 1; x <= 8; x++) {
                    submitted.add(coordinator.fetch(request(address(x), TilePurpose.MANAGED_DISPLAY, TileCachePolicy.USE_CACHE),
                        CREDENTIALS).toCompletableFuture());
                }
                var alignment = coordinator.fetch(
                    request(address(9), TilePurpose.ALIGNMENT_REQUIRED, TileCachePolicy.USE_CACHE), CREDENTIALS)
                    .toCompletableFuture();
                submitted.add(alignment);
                var health = coordinator.fetch(
                    request(address(10), TilePurpose.ACCESS_PROBE, TileCachePolicy.BYPASS_READ_ALLOW_WRITE), CREDENTIALS)
                    .toCompletableFuture();
                submitted.add(health);
                release.countDown();
                assertEquals(10, started.poll(5, TimeUnit.SECONDS));
                assertEquals(9, started.poll(5, TimeUnit.SECONDS));
                assertTrue(alignment.get(5, TimeUnit.SECONDS).usable());
                assertTrue(health.get(5, TimeUnit.SECONDS).usable());
            } finally {
                release.countDown();
                // Finish cache staging before @TempDir cleanup. Coordinator shutdown cancels without joining workers.
                CompletableFuture.allOf(submitted.toArray(CompletableFuture<?>[]::new)).get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void invalidOldDiskReadCannotDeleteAForcedReplacement() throws Exception {
        var validationFinished = new CountDownLatch(1);
        var releaseRemoval = new CountDownLatch(1);
        Runnable beforeRemoval = () -> {
            validationFinished.countDown();
            await(releaseRemoval);
        };
        var cache = new ManagedTileCache(root, classifier, TileReliabilityPolicy.defaults().maximumBodyBytes(),
            beforeRemoval);
        ManagedTileAddress address = address(1);
        Path target = cache.path(GENERATION, address);
        Files.createDirectories(target.getParent());
        Files.write(target, new byte[] {1, 2, 3});
        byte[] original = linePng(9, false);
        var oldRead = java.util.concurrent.CompletableFuture.supplyAsync(() ->
            cache.read(request(address, TilePurpose.MANAGED_DISPLAY, TileCachePolicy.USE_CACHE)));
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> success(original), cache,
            classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(GENERATION);
            assertTrue(validationFinished.await(5, TimeUnit.SECONDS));
            var fresh = coordinator.fetch(request(address, TilePurpose.ACCESS_PROBE, TileCachePolicy.BYPASS_READ_ALLOW_WRITE),
                CREDENTIALS).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(fresh.usable());
            releaseRemoval.countDown();
            assertTrue(oldRead.get(5, TimeUnit.SECONDS).isEmpty());
            assertArrayEquals(original, readPrepared(coordinator, address, new CancellationToken()).orElseThrow().pngBytes());
        } finally {
            releaseRemoval.countDown();
        }
    }

    @Test
    void narrowRidgeBlankAndDisplayPlaceholderRemainDistinct() throws Exception {
        DecodedTile narrow = classifier.decodeAndClassify(address(1), "image/png", linePng(9, true));
        assertTrue(narrow.usable());
        assertEquals("valid", narrow.quality().label());
        assertTrue(narrow.quality().heatCoverage() > 0);
        DecodedTile blank = classifier.decodeAndClassify(address(1), "image/png", linePng(-1, false));
        assertTrue(blank.usable());
        assertEquals("empty-valid", blank.quality().label());
        DecodedTile placeholder = classifier.decodeAndClassify(address(1), "image/png", linePng(-1, true));
        assertFalse(placeholder.usable());
        assertEquals(TileFetchStatus.PLACEHOLDER_SUSPECTED, placeholder.status());
        var image = ImageIO.read(new java.io.ByteArrayInputStream(linePng(-1, true)));
        image.setRGB(9, 9, 0xffff7800);
        assertEquals(TileFetchStatus.PLACEHOLDER_SUSPECTED,
            classifier.decodeAndClassify(address(1), "image/png", png(image)).status());

        image.setRGB(10, 9, 0xffff7800);
        image.setRGB(9, 10, 0xffff7800);
        image.setRGB(10, 10, 0xffff7800);
        image.setRGB(21, 21, 0xffff7800);
        assertEquals(TileFetchStatus.PLACEHOLDER_SUSPECTED,
            classifier.decodeAndClassify(address(1), "image/png", png(image)).status());

        for (int y = 25; y < 29; y++) image.setRGB(13 + y % 2, y, 0xffff7800);
        assertEquals(TileFetchStatus.SUCCESS_NETWORK,
            classifier.decodeAndClassify(address(1), "image/png", png(image)).status());
    }

    private TileFetchCoordinator coordinator(Path directory, ManagedTileTransport transport) {
        var coordinator = new TileFetchCoordinator(transport, new ManagedTileCache(directory, classifier),
            classifier, TileReliabilityPolicy.defaults());
        coordinator.updateActiveGeneration(GENERATION);
        return coordinator;
    }

    private static ManagedTileAddress address(int x) {
        return new ManagedTileAddress("all", "hot", 15, x, 1);
    }

    private static TileRequest request(ManagedTileAddress address, TilePurpose purpose, TileCachePolicy policy) {
        return new TileRequest(address, GENERATION, purpose, policy, Instant.now().plusSeconds(20), new CancellationToken());
    }

    private static Optional<PreparedTile> readPrepared(TileFetchCoordinator coordinator, ManagedTileAddress address,
        CancellationToken token) {
        return coordinator.readPrepared(GENERATION, address, token);
    }

    private static TransportResponse success(byte[] png) {
        return new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png", png, null, Duration.ZERO, "");
    }

    private static byte[] linePng(int x, boolean opaqueBackground) throws Exception {
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 512; y++) {
            if (opaqueBackground) {
                for (int backgroundX = 0; backgroundX < 512; backgroundX++) image.setRGB(backgroundX, y, 0xff000000);
            }
            if (x >= 0) image.setRGB(x, y, 0xffff7800);
        }
        return png(image);
    }

    private static byte[] png(BufferedImage image) throws Exception {
        var encoded = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", encoded));
        return encoded.toByteArray();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("Timed out waiting to settle transport");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
