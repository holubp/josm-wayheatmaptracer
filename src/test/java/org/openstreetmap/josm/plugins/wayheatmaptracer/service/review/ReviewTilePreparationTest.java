package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.AcquisitionPermission;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.Limits;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.PreparationInput;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.State;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.ViewportPriority;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchResult;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TilePurpose;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileQuality;

class ReviewTilePreparationTest {
    private static final ScanSource SOURCE = new ScanSource(new FeatureScope("fake", "test", "all"),
        new ManagedTileGeneration(17), "hot", 5);
    private static final ManagedTileAddress WEST = at(0);
    private static final ManagedTileAddress MID = at(8);
    private static final ManagedTileAddress EAST = at(15);
    private static final ManagedTileAddress FAR = at(24);
    private static final Limits LIMITS = new Limits(6, Duration.ofMillis(10), Duration.ofMillis(10),
        Duration.ofMillis(50), Duration.ofMillis(2), Duration.ofMillis(20), Duration.ofSeconds(3), 2, 3);
    private static final Instant START = Instant.parse("2026-12-06T10:00:00Z");

    @Test
    void panReprioritizesMissingTilesWithoutResettingPace() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        tiles.readable.add(MID);
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            prep.start(input(AcquisitionPermission.ALLOWED, Set.of(WEST, MID, EAST, FAR)));
            scheduler.advance(10);
            assertEquals(List.of(WEST), tiles.requested);
            tiles.publish(WEST);
            scheduler.advance(0);
            prep.viewportChanged(new ViewportPriority(15.5, 16.5));
            scheduler.advance(9);
            assertEquals(List.of(WEST), tiles.requested);
            scheduler.advance(1);
            assertEquals(List.of(WEST, EAST), tiles.requested);
            tiles.publish(EAST);
            scheduler.advance(49);
            assertEquals(List.of(WEST, EAST), tiles.requested);
            scheduler.advance(1);
            assertEquals(List.of(WEST, EAST, FAR), tiles.requested);
            tiles.publish(FAR);
            scheduler.advance(0);
            assertEquals(State.READY, prep.snapshot().state());
            assertEquals(Set.of(WEST, MID, EAST, FAR), prep.snapshot().readable().keySet());
            assertTrue(prep.snapshot().uncovered().area().isEmpty());
        }
    }

    @Test
    void distanceDelayIsCappedAndOldestAddressEventuallyMakesProgress() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            PreparationInput initial = input(AcquisitionPermission.ALLOWED, Set.of(WEST, EAST, at(16), at(17)));
            prep.start(new PreparationInput(initial.layerKey(), initial.downloaded(), SOURCE,
                initial.eligibleAddresses(), initial.permission(), new ViewportPriority(15.5, 16.5), LIMITS));
            scheduler.advance(10);
            assertEquals(List.of(EAST), tiles.requested);
            tiles.publish(EAST);
            scheduler.advance(20);
            assertEquals(List.of(EAST, at(16)), tiles.requested);
            tiles.publish(at(16));
            scheduler.advance(49);
            assertEquals(List.of(EAST, at(16)), tiles.requested);
            scheduler.advance(1);
            assertEquals(List.of(EAST, at(16), WEST), tiles.requested);
        }
    }

    @Test
    void diskRefusalAndRepeatedFailuresPauseWithoutLooping() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        tiles.readable.add(MID);
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            prep.start(input(AcquisitionPermission.ALLOWED, Set.of(WEST, MID)));
            scheduler.advance(10);
            tiles.respond(WEST, TileFetchStatus.SUCCESS_NETWORK, null);
            scheduler.advance(500);
            assertEquals(Reason.STORAGE_UNAVAILABLE, prep.snapshot().reason());
            assertEquals(Set.of(MID), prep.snapshot().readable().keySet());
            assertEquals(Set.of(WEST), prep.snapshot().uncoveredAddresses());
            assertFalse(prep.snapshot().uncovered().area().isEmpty());
            assertEquals(List.of(WEST), tiles.requested);

            prep.start(input(AcquisitionPermission.ALLOWED, Set.of(WEST, MID)));
            scheduler.advance(10);
            tiles.respond(WEST, TileFetchStatus.HTTP_SERVER_ERROR, null);
            scheduler.advance(19);
            assertEquals(State.WAITING_RETRY, prep.snapshot().state());
            assertEquals(List.of(WEST, WEST), tiles.requested);
            scheduler.advance(1);
            tiles.respond(WEST, TileFetchStatus.HTTP_SERVER_ERROR, null);
            scheduler.advance(500);
            assertEquals(Reason.FAILURE_LIMIT, prep.snapshot().reason());
            assertEquals(List.of(WEST, WEST, WEST), tiles.requested);
        }
    }

    @Test
    void deniedCapabilityKeepsReadableCoverageAndCannotRequestNetwork() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        tiles.readable.add(MID);
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            prep.start(input(AcquisitionPermission.DENIED, Set.of(WEST, MID)));
            scheduler.advance(500);
            assertEquals(Reason.ACQUISITION_DENIED, prep.snapshot().reason());
            assertEquals(Set.of(MID), prep.snapshot().readable().keySet());
            assertEquals(Set.of(WEST), prep.snapshot().uncoveredAddresses());
            assertTrue(tiles.requested.isEmpty());
        }
    }

    @Test
    void panningDuringProviderPauseWaitsForTheFullServerDelay() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            prep.start(input(AcquisitionPermission.ALLOWED, Set.of(WEST, EAST)));
            scheduler.advance(10);
            tiles.pause = START.plusSeconds(7_200);
            tiles.respond(WEST, TileFetchStatus.RATE_LIMITED, tiles.pause);
            scheduler.advance(0);
            prep.viewportChanged(new ViewportPriority(15.5, 16.5));
            scheduler.advance(7_199_989);
            assertEquals(Reason.PROVIDER_PAUSE, prep.snapshot().reason());
            assertEquals(Optional.of(tiles.pause), prep.snapshot().retryNotBefore());
            assertEquals(List.of(WEST), tiles.requested);
            scheduler.advance(1);
            assertEquals(List.of(WEST, EAST), tiles.requested);
        }
    }

    @Test
    void dispatchRechecksLocalIdentityAndCancellationSuppressesLateDelivery() throws Exception {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            List<State> states = new ArrayList<>();
            try (var subscription = prep.subscribe(snapshot -> states.add(snapshot.state()))) {
                prep.start(input(AcquisitionPermission.ALLOWED, Set.of(WEST, MID)));
                scheduler.advance(0);
                tiles.readable.add(WEST);
                scheduler.advance(10);
                assertTrue(tiles.requested.isEmpty());
                scheduler.advance(100);
                assertEquals(List.of(MID), tiles.requested);
                CompletableFuture<TileFetchResult> request = tiles.pending;
                prep.cancel();
                assertTrue(tiles.token.isCancelled());
                prep.start(input(AcquisitionPermission.DENIED, Set.of(EAST)));
                tiles.readable.add(MID);
                request.complete(tiles.result(MID, TileFetchStatus.SUCCESS_NETWORK, null));
                scheduler.advance(100);
                assertEquals(Reason.ACQUISITION_DENIED, prep.snapshot().reason());
                assertEquals(Set.of(EAST), prep.snapshot().uncoveredAddresses());
                assertTrue(prep.snapshot().readable().isEmpty());
                assertFalse(states.contains(State.READY));
            }
        }
    }

    @Test
    void aPreviouslyReadableTileThatDisappearsCannotMakeTheRunReady() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        tiles.readable.add(MID);
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            prep.start(input(AcquisitionPermission.ALLOWED, Set.of(WEST, MID)));
            scheduler.advance(10);
            tiles.readable.remove(MID);
            tiles.publish(WEST);
            scheduler.advance(100);
            assertEquals(Reason.STORAGE_UNAVAILABLE, prep.snapshot().reason());
            assertEquals(Set.of(WEST), prep.snapshot().readable().keySet());
            assertEquals(Set.of(MID), prep.snapshot().uncoveredAddresses());
            assertEquals(List.of(WEST), tiles.requested);
        }
    }

    @Test
    void localOnlyEnumerationRevalidatesTheFirstOriginalBeforeReady() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles() {
            @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                    CancellationToken cancellation) {
                if (address.equals(MID)) readable.remove(WEST);
                return super.identify(source, address, cancellation);
            }
        };
        tiles.readable.addAll(Set.of(WEST, MID));
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            prep.start(input(AcquisitionPermission.DENIED, Set.of(WEST, MID)));
            scheduler.advance(0);
            assertEquals(Reason.STORAGE_UNAVAILABLE, prep.snapshot().reason());
            assertEquals(Set.of(MID), prep.snapshot().readable().keySet());
            assertEquals(Set.of(WEST), prep.snapshot().uncoveredAddresses());
            assertTrue(tiles.requested.isEmpty());
        }
    }

    @Test
    void coverageDoesNotFillHolesOrAssumeUnlistedTilesWereRead() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        tiles.readable.add(WEST);
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            var downloaded = new Area(new Rectangle2D.Double(-179, -8, 28, 4));
            downloaded.subtract(new Area(new Rectangle2D.Double(-176, -7, 2, 2)));
            prep.start(new PreparationInput("layer", new Footprint(downloaded), SOURCE, Set.of(WEST, at(1)),
                AcquisitionPermission.DENIED, new ViewportPriority(.5, 16.5), LIMITS));
            scheduler.advance(0);
            Area covered = prep.snapshot().covered().area();
            Area uncovered = prep.snapshot().uncovered().area();
            assertTrue(covered.contains(-178, -6));
            assertFalse(covered.contains(-175, -6));
            assertFalse(uncovered.contains(-175, -6));
            assertTrue(uncovered.contains(-155, -6));
            assertFalse(covered.contains(-155, -6));
        }
    }

    @Test
    void localCoverageCanFinishDuringALongProviderPause() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            prep.start(input(AcquisitionPermission.ALLOWED, Set.of(WEST, MID)));
            scheduler.advance(10);
            tiles.pause = START.plusSeconds(7200);
            tiles.respond(WEST, TileFetchStatus.RATE_LIMITED, tiles.pause);
            scheduler.advance(0);
            assertEquals(Reason.PROVIDER_PAUSE, prep.snapshot().reason());
            tiles.readable.addAll(Set.of(WEST, MID));
            scheduler.advance(2000);
            assertEquals(State.READY, prep.snapshot().state());
            assertEquals(Set.of(WEST, MID), prep.snapshot().readable().keySet());
            assertEquals(List.of(WEST), tiles.requested);
        }
    }

    @Test
    void terminalAuthRefusalDropsAnEarlierOriginalThatHasDisappeared() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        tiles.readable.add(MID);
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            prep.start(input(AcquisitionPermission.ALLOWED, Set.of(WEST, MID)));
            scheduler.advance(10);
            tiles.readable.remove(MID);
            tiles.respond(WEST, TileFetchStatus.AUTH_FAILURE, null);
            scheduler.advance(0);
            assertEquals(Reason.AUTHENTICATION, prep.snapshot().reason());
            assertTrue(prep.snapshot().readable().isEmpty());
            assertEquals(Set.of(WEST, MID), prep.snapshot().uncoveredAddresses());
        }
    }

    @Test
    void terminalCapabilityDenialDropsAnEarlierOriginalThatHasDisappeared() {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles() {
            @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                    CancellationToken cancellation) {
                if (address.equals(MID)) readable.remove(WEST);
                return super.identify(source, address, cancellation);
            }
        };
        tiles.readable.add(WEST);
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            prep.start(input(AcquisitionPermission.DENIED, Set.of(WEST, MID)));
            scheduler.advance(0);
            assertEquals(Reason.ACQUISITION_DENIED, prep.snapshot().reason());
            assertTrue(prep.snapshot().readable().isEmpty());
            assertEquals(Set.of(WEST, MID), prep.snapshot().uncoveredAddresses());
        }
    }

    @Test
    void closingALaterSubscriptionDuringDeliverySuppressesItsCallback() throws Exception {
        var scheduler = new FakeScheduler();
        var tiles = new FakeTiles();
        try (var prep = new ReviewTilePreparation(tiles, tiles, scheduler)) {
            int[] observed = {0};
            var later = new java.util.concurrent.atomic.AtomicReference<AutoCloseable>();
            try (var earlier = prep.subscribe(snapshot -> {
                try {
                    later.get().close();
                } catch (Exception unexpected) {
                    throw new AssertionError(unexpected);
                }
            }); var subscription = prep.subscribe(snapshot -> observed[0]++)) {
                later.set(subscription);
                prep.start(input(AcquisitionPermission.DENIED, Set.of(WEST)));
                scheduler.advance(0);
                assertEquals(0, observed[0]);
            }
        }
    }

    private static PreparationInput input(AcquisitionPermission permission, Set<ManagedTileAddress> addresses) {
        var area = new Area();
        addresses.forEach(address -> area.add(new Area(new Rectangle2D.Double(-179 + address.x() * 11.25, -10, 10, 10))));
        var footprint = new Footprint(area);
        return new PreparationInput("layer", footprint, SOURCE, addresses, permission,
            new ViewportPriority(.5, 16.5), LIMITS);
    }

    private static ManagedTileAddress at(int x) {
        return new ManagedTileAddress("all", "hot", 5, x, 16);
    }

    private static class FakeTiles implements PreparedRasterReader, ReviewTilePreparation.TileAccess {
        final Set<ManagedTileAddress> readable = new HashSet<>();
        final List<ManagedTileAddress> requested = new ArrayList<>();
        CompletableFuture<TileFetchResult> pending;
        CancellationToken token;
        Instant pause;

        @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                CancellationToken cancellation) {
            return readable.contains(address) && !cancellation.isCancelled()
                ? Optional.of(new TileIdentity(source, address, "c".repeat(64))) : Optional.empty();
        }

        @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken cancellation) {
            return Optional.empty(); // Preparation asks the reader to validate and identify the original.
        }

        @Override public Optional<Instant> retryNotBefore() { return Optional.ofNullable(pause); }

        @Override public CompletionStage<TileFetchResult> fetch(ScanSource source, ManagedTileAddress address,
                Instant deadline, CancellationToken cancellation) {
            assertTrue(pending == null || pending.isDone());
            requested.add(address);
            token = cancellation;
            pending = new CompletableFuture<>();
            return pending;
        }

        void publish(ManagedTileAddress address) {
            readable.add(address);
            respond(address, TileFetchStatus.SUCCESS_NETWORK, null);
        }

        void respond(ManagedTileAddress address, TileFetchStatus status, Instant deadline) {
            pending.complete(result(address, status, deadline));
        }

        TileFetchResult result(ManagedTileAddress address, TileFetchStatus status, Instant deadline) {
            var image = status.usable() ? new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB) : null;
            return new TileFetchResult(address, SOURCE.generation(), TilePurpose.REVIEW_PREPARATION, status, image,
                null, -1, "", Duration.ZERO, 1, deadline, TileQuality.unavailable("test"), "test", "");
        }
    }

    private static final class FakeScheduler implements ReviewTilePreparation.Scheduler {
        final PriorityQueue<Event> events = new PriorityQueue<>(Comparator.comparingLong((Event event) -> event.at)
            .thenComparingLong(event -> event.order));
        long now;
        long sequence;
        @Override public long nanoTime() { return now; }
        @Override public Instant wallTime() { return START.plusNanos(now); }
        @Override public ReviewTilePreparation.ScheduledWork schedule(Duration delay, Runnable action) {
            Event event = new Event(Math.addExact(now, delay.toNanos()), sequence++, action);
            events.add(event);
            return () -> events.remove(event);
        }

        void advance(long millis) {
            long next = now + Duration.ofMillis(millis).toNanos();
            int steps = 0;
            while (!events.isEmpty() && events.peek().at <= next) {
                if (++steps > 10_000) throw new AssertionError("Preparation did not become idle");
                var event = events.remove();
                now = event.at;
                event.action.run();
            }
            now = next;
        }

        record Event(long at, long order, Runnable action) { }
    }
}
