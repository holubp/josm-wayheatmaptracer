package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileCachePolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchResult;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TilePurpose;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileQuality;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileRequest;

/** Local-first background preparation for one explicitly requested, detached review footprint. */
public final class ReviewTilePreparation implements AutoCloseable {
    public enum AcquisitionPermission { ALLOWED, DENIED, UNKNOWN }

    public enum State {
        IDLE, CHECKING_LOCAL, PREPARING, WAITING_RETRY, READY, INCOMPLETE, CANCELLED;

        public boolean active() {
            return this == CHECKING_LOCAL || this == PREPARING || this == WAITING_RETRY;
        }
    }

    public enum Reason {
        NONE, NO_FOOTPRINT, CAPACITY, ACQUISITION_DENIED, AUTHENTICATION, ACCESS_REFUSED,
        STORAGE_UNAVAILABLE, IMAGERY_UNAVAILABLE, PROVIDER_PAUSE, TRANSIENT_FAILURE, FAILURE_LIMIT,
        STALE_SOURCE, CANCELLED
    }

    /** Current viewport centre, expressed in fractional source tiles at the input's zoom. */
    public record ViewportPriority(double tileX, double tileY) {
        public ViewportPriority {
            if (!Double.isFinite(tileX) || !Double.isFinite(tileY))
                throw new IllegalArgumentException("Viewport tile coordinates must be finite");
        }

        private double distance(ManagedTileAddress address) {
            double period = 1L << address.zoom();
            double x = Math.IEEEremainder(tileX - address.x() - .5, period);
            return Math.hypot(x, tileY - address.y() - .5);
        }
    }

    /** Finite per-run working set and bounded pacing policy. */
    public record Limits(int maximumAddresses, Duration minimumDelay, Duration delayPerTile,
            Duration maximumDelay, Duration panSettle, Duration transientBackoff, Duration requestTimeout,
            int failureAllowance, int oldestEvery) {
        public Limits {
            Objects.requireNonNull(minimumDelay);
            Objects.requireNonNull(delayPerTile);
            Objects.requireNonNull(maximumDelay);
            Objects.requireNonNull(panSettle);
            Objects.requireNonNull(transientBackoff);
            Objects.requireNonNull(requestTimeout);
            if (maximumAddresses < 1 || maximumAddresses > 50_000
                || minimumDelay.isNegative() || minimumDelay.isZero() || delayPerTile.isNegative()
                || delayPerTile.compareTo(maximumDelay) > 0
                || maximumDelay.compareTo(minimumDelay) < 0 || panSettle.isNegative()
                || transientBackoff.isNegative() || transientBackoff.isZero()
                || requestTimeout.isNegative() || requestTimeout.isZero() || failureAllowance < 1
                || oldestEvery < 1 || maximumDelay.compareTo(Duration.ofMinutes(1)) > 0
                || panSettle.compareTo(Duration.ofMinutes(1)) > 0
                || transientBackoff.compareTo(Duration.ofMinutes(1)) > 0
                || requestTimeout.compareTo(Duration.ofMinutes(1)) > 0)
                throw new IllegalArgumentException("Preparation limits must be positive and bounded");
        }

        public static Limits defaults() {
            return new Limits(50_000, Duration.ofMillis(400), Duration.ofMillis(150), Duration.ofSeconds(4),
                Duration.ofMillis(250), Duration.ofSeconds(2), Duration.ofSeconds(45), 3, 8);
        }

        private long delayNanos(double distance) {
            double ordinaryDelay = minimumDelay.toNanos() + distance * delayPerTile.toNanos();
            return (long)Math.min(maximumDelay.toNanos(), ordinaryDelay);
        }
    }

    /** A controller-owned opaque layer key and detached finite footprint/source selection. */
    public record PreparationInput(Object layerKey, Footprint downloaded, ScanSource source,
            Set<ManagedTileAddress> eligibleAddresses, AcquisitionPermission permission,
            ViewportPriority viewport, Limits limits) {
        public PreparationInput {
            Objects.requireNonNull(layerKey);
            Objects.requireNonNull(downloaded);
            Objects.requireNonNull(source);
            Objects.requireNonNull(permission);
            Objects.requireNonNull(viewport);
            Objects.requireNonNull(limits);
            eligibleAddresses = Set.copyOf(eligibleAddresses);
            Area footprint = downloaded.area();
            for (ManagedTileAddress address : eligibleAddresses) {
                if (!address.activity().equals(source.scope().activity()) || !address.color().equals(source.palette())
                    || address.zoom() != source.zoom() || !footprint.intersects(ReviewScanSnapshot.tileBounds(address)))
                    throw new IllegalArgumentException("Preparation address lies outside the selected source or footprint");
            }
        }
    }

    /** Immutable run view. Readable entries identify original content, and unknowns have a geographic mask. */
    public record PreparationSnapshot(long runId, Optional<PreparationInput> input, State state, Reason reason,
            Map<ManagedTileAddress, TileIdentity> readable, Set<ManagedTileAddress> uncoveredAddresses,
            Optional<Instant> retryNotBefore) {
        public PreparationSnapshot {
            Objects.requireNonNull(input);
            Objects.requireNonNull(state);
            Objects.requireNonNull(reason);
            Objects.requireNonNull(retryNotBefore);
            readable = Map.copyOf(readable);
            uncoveredAddresses = Set.copyOf(uncoveredAddresses);
        }

        public Footprint uncovered() {
            Area area = input.map(value -> value.downloaded().area()).orElseGet(Area::new);
            area.subtract(covered().area());
            return new Footprint(area);
        }

        public Footprint covered() {
            return new Footprint(input.map(value -> readableArea(value, readable.keySet())).orElseGet(Area::new));
        }
    }

    interface TileAccess {
        CompletionStage<TileFetchResult> fetch(ScanSource source, ManagedTileAddress address, Instant deadline,
            CancellationToken cancellation);

        default Optional<Instant> retryNotBefore() { return Optional.empty(); }
        default BooleanSupplier ownership(ScanSource source) { return () -> true; }
    }

    interface Scheduler extends AutoCloseable {
        long nanoTime();
        Instant wallTime();
        ScheduledWork schedule(Duration delay, Runnable action);
        @Override default void close() { }
    }

    interface ScheduledWork {
        void cancel();
    }

    private static final Duration MAX_WAKE_DELAY = Duration.ofMinutes(1);
    private static final Duration PAUSED_LOCAL_INTERVAL = Duration.ofSeconds(1);
    private static final int PAUSED_LOCAL_BATCH_SIZE = 32;
    private static final Comparator<ManagedTileAddress> ADDRESS_ORDER = Comparator
        .comparingInt(ManagedTileAddress::x).thenComparingInt(ManagedTileAddress::y);

    private final PreparedRasterReader reader;
    private final TileAccess tiles;
    private final Scheduler scheduler;
    private final CopyOnWriteArrayList<Subscription> listeners = new CopyOnWriteArrayList<>();
    private Run run;
    private long sequence;
    private long revision;
    private long snapshotRevision = -1;
    private long notificationRevision = -1;
    private PreparationSnapshot latestSnapshot;
    private boolean closed;
    private boolean hasDispatched;
    private long lastDispatch;
    private ScheduledWork wake;
    private long wakeVersion;

    /** Shares positive cache, provider pause, and foreground admissions with the managed tile coordinator. */
    public ReviewTilePreparation(TileFetchCoordinator coordinator, PreparedRasterReader reader,
            Function<ScanSource, Optional<CredentialSnapshot>> credentials) {
        this(reader, managedAccess(coordinator, credentials), new PreparationScheduler());
    }

    ReviewTilePreparation(PreparedRasterReader reader, TileAccess tiles, Scheduler scheduler) {
        this.reader = Objects.requireNonNull(reader);
        this.tiles = Objects.requireNonNull(tiles);
        this.scheduler = Objects.requireNonNull(scheduler);
    }

    private static TileAccess managedAccess(TileFetchCoordinator coordinator,
            Function<ScanSource, Optional<CredentialSnapshot>> credentials) {
        Objects.requireNonNull(coordinator);
        Objects.requireNonNull(credentials);
        return new TileAccess() {
            @Override public CompletionStage<TileFetchResult> fetch(ScanSource source, ManagedTileAddress address,
                    Instant deadline, CancellationToken cancellation) {
                var access = credentials.apply(source);
                if (access.isPresent()) {
                    var request = new TileRequest(address, source.generation(), TilePurpose.REVIEW_PREPARATION,
                        TileCachePolicy.USE_CACHE, deadline, cancellation);
                    return coordinator.fetch(request, access.get());
                }
                return CompletableFuture.completedFuture(new TileFetchResult(address, source.generation(),
                    TilePurpose.REVIEW_PREPARATION, TileFetchStatus.AUTH_FAILURE, null, null, -1, "",
                    Duration.ZERO, 0, null, TileQuality.unavailable("http-auth"), "http-auth", ""));
            }

            @Override public Optional<Instant> retryNotBefore() {
                return coordinator.providerRetryNotBefore();
            }

            @Override public BooleanSupplier ownership(ScanSource source) {
                try {
                    var stamp = coordinator.captureGenerationStamp(source.generation());
                    return () -> coordinator.isCurrent(stamp);
                } catch (IllegalStateException inactive) {
                    return () -> false;
                }
            }
        };
    }

    /** Starts a bounded preparation. No mapper scan is invoked by this service. */
    public synchronized void start(PreparationInput input) {
        Objects.requireNonNull(input);
        if (closed) throw new IllegalStateException("Preparation is closed");
        if (run != null) run.cancellation.cancel();
        run = new Run(++sequence, input, scheduler.nanoTime(), tiles.ownership(input.source()));
        if (input.downloaded().area().isEmpty()) transition(run, State.INCOMPLETE, Reason.NO_FOOTPRINT, null);
        else if (input.eligibleAddresses().size() > input.limits().maximumAddresses())
            transition(run, State.INCOMPLETE, Reason.CAPACITY, null);
        revision++;
        schedule(Duration.ZERO);
    }

    /** Updates only local dispatch priority. The current acquisition and provider pause stay in place. */
    public synchronized void viewportChanged(ViewportPriority viewport) {
        Objects.requireNonNull(viewport);
        if (closed || run == null || !run.state.active()) return;
        run.viewport = viewport;
        run.viewportVersion++;
        run.viewportSettles = scheduler.nanoTime() + run.input.limits().panSettle().toNanos();
        schedule(Duration.ZERO);
    }

    /** Cancels the current operation and any pending background admission. */
    public synchronized void cancel() {
        if (closed || run == null || !run.state.active()) return;
        transition(run, State.CANCELLED, Reason.CANCELLED, null);
        run.cancellation.cancel();
        schedule(Duration.ZERO);
    }

    public synchronized PreparationSnapshot snapshot() {
        if (snapshotRevision == revision) return latestSnapshot;
        latestSnapshot = run == null
            ? new PreparationSnapshot(0, Optional.empty(), State.IDLE, Reason.NONE, Map.of(), Set.of(), Optional.empty())
            : new PreparationSnapshot(run.id, Optional.of(run.input), run.state, run.reason, run.readable,
                uncoveredAddresses(run), Optional.ofNullable(run.retryDeadline));
        snapshotRevision = revision;
        return latestSnapshot;
    }

    /** Receives changes on the preparation scheduler. Consumers can check run identity when posting to the UI. */
    public synchronized AutoCloseable subscribe(Consumer<PreparationSnapshot> listener) {
        Objects.requireNonNull(listener);
        if (closed) throw new IllegalStateException("Preparation is closed");
        Subscription subscription = new Subscription(listener);
        listeners.add(subscription);
        return subscription;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        listeners.clear();
        if (wake != null) wake.cancel();
        if (run != null && run.state.active()) {
            transition(run, State.CANCELLED, Reason.CANCELLED, null);
            run.cancellation.cancel();
        }
        scheduler.close();
    }

    private static Set<ManagedTileAddress> uncoveredAddresses(Run current) {
        Set<ManagedTileAddress> remaining = new LinkedHashSet<>(current.input.eligibleAddresses());
        remaining.removeAll(current.readable.keySet());
        return remaining;
    }

    /** Invoked with the state lock held. One queued callback serves all viewport and result events. */
    private void schedule(Duration delay) {
        if (wake != null) wake.cancel();
        long version = ++wakeVersion;
        wake = scheduler.schedule(delay, () -> pump(version));
    }

    private void pump(long version) {
        Run current;
        synchronized (this) {
            if (closed || version != wakeVersion) return;
            wake = null;
            current = run;
        }
        try {
            if (current != null) step(current);
        } catch (RuntimeException problem) {
            synchronized (this) {
                if (active(current)) {
                    current.readable.clear();
                    transition(current, State.INCOMPLETE, Reason.STORAGE_UNAVAILABLE, null);
                }
            }
        } finally {
            notifyListeners();
        }
    }

    private void step(Run current) {
        boolean checkingLocal;
        synchronized (this) {
            if (!checkOwnership(current)) return;
            checkingLocal = current.state == State.CHECKING_LOCAL;
        }
        if (checkingLocal) checkLocalEntries(current);
        Completion completion;
        synchronized (this) {
            if (!active(current)) return;
            completion = current.completion;
            current.completion = null;
        }
        if (completion != null) processResult(current, completion);
        if (finishIfComplete(current) || probeDuringProviderPause(current)) return;
        Dispatch dispatch;
        synchronized (this) {
            if (!checkOwnership(current) || current.inFlight != null) return;
            dispatch = nextDispatch(current);
        }
        if (dispatch != null) dispatch(current, dispatch);
    }

    private synchronized boolean checkOwnership(Run current) {
        if (!active(current)) return false;
        if (current.owned.getAsBoolean()) return true;
        current.readable.clear();
        transition(current, State.INCOMPLETE, Reason.STALE_SOURCE, null);
        current.cancellation.cancel();
        return false;
    }

    private boolean finishIfComplete(Run current) {
        synchronized (this) {
            if (!checkOwnership(current) || current.inFlight != null) return true;
            if (current.terminal == null && !current.pending.isEmpty()) return false;
        }
        finish(current);
        return true;
    }

    private boolean probeDuringProviderPause(Run current) {
        Set<ManagedTileAddress> batch;
        synchronized (this) {
            if (!checkOwnership(current) || current.inFlight != null) return true;
            Instant now = scheduler.wallTime();
            Instant pause = providerPause(current, now);
            if (pause == null) return false;
            transition(current, State.WAITING_RETRY, Reason.PROVIDER_PAUSE, pause);
            long remaining = current.nextPausedProbe - scheduler.nanoTime();
            if (remaining > 0) {
                schedule(minimum(Duration.ofNanos(remaining), Duration.between(now, pause)));
                return true;
            }
            batch = nextProbeBatch(current);
            current.nextPausedProbe = scheduler.nanoTime() + PAUSED_LOCAL_INTERVAL.toNanos();
        }
        Map<ManagedTileAddress, TileIdentity> ready = localIdentities(current, batch);
        synchronized (this) {
            if (!checkOwnership(current)) return true;
            ready.values().forEach(identity -> markReadable(current, identity));
            Instant now = scheduler.wallTime();
            Instant pause = providerPause(current, now);
            if (!current.pending.isEmpty() && pause != null) {
                schedule(minimum(PAUSED_LOCAL_INTERVAL, Duration.between(now, pause)));
                return true;
            }
        }
        return finishIfComplete(current);
    }

    private static Set<ManagedTileAddress> nextProbeBatch(Run current) {
        if (current.pausedQueue == null) current.pausedQueue = new ArrayDeque<>(current.pending);
        Set<ManagedTileAddress> batch = new LinkedHashSet<>();
        int checked = Math.min(current.pausedQueue.size(), PAUSED_LOCAL_BATCH_SIZE);
        for (int index = 0; index < checked; index++) {
            ManagedTileAddress address = current.pausedQueue.removeFirst();
            if (current.pending.contains(address)) {
                batch.add(address);
                current.pausedQueue.addLast(address);
            }
        }
        return batch;
    }

    private void checkLocalEntries(Run current) {
        Map<ManagedTileAddress, TileIdentity> readable = localIdentities(current, current.pending);
        synchronized (this) {
            if (!checkOwnership(current)) return;
            current.readable.putAll(readable);
            current.pending.removeAll(readable.keySet());
            revision++;
            if (current.input.eligibleAddresses().isEmpty())
                current.terminal = new Terminal(State.INCOMPLETE, Reason.IMAGERY_UNAVAILABLE, null);
            else if (!current.pending.isEmpty() && current.input.permission() != AcquisitionPermission.ALLOWED)
                current.terminal = new Terminal(State.INCOMPLETE, Reason.ACQUISITION_DENIED, null);
            transition(current, State.PREPARING, Reason.NONE, null);
        }
    }

    private Map<ManagedTileAddress, TileIdentity> localIdentities(Run current, Set<ManagedTileAddress> addresses) {
        Map<ManagedTileAddress, TileIdentity> readable = new LinkedHashMap<>();
        for (ManagedTileAddress address : addresses) {
            if (current.cancellation.isCancelled()) break;
            identify(current, address).ifPresent(identity -> readable.put(address, identity));
        }
        return readable;
    }

    private void finish(Run current) {
        // A file observed near the start may have been evicted or replaced during the run.
        Map<ManagedTileAddress, TileIdentity> confirmed = localIdentities(current, current.readable.keySet());
        synchronized (this) {
            if (!checkOwnership(current)) return;
            boolean disappeared = confirmed.size() < current.readable.size();
            current.readable.clear();
            current.readable.putAll(confirmed);
            revision++;
            if (current.terminal != null) {
                Terminal terminal = current.terminal;
                transition(current, terminal.state(), terminal.reason(), terminal.retryNotBefore());
            } else if (disappeared) transition(current, State.INCOMPLETE, Reason.STORAGE_UNAVAILABLE, null);
            else finishCoverage(current);
        }
    }

    private void finishCoverage(Run current) {
        boolean allReadable = current.readable.size() == current.input.eligibleAddresses().size();
        Area unknown = current.input.downloaded().area();
        if (allReadable) unknown.subtract(readableArea(current.input, current.readable.keySet()));
        if (allReadable && unknown.isEmpty()) transition(current, State.READY, Reason.NONE, null);
        else transition(current, State.INCOMPLETE, Reason.IMAGERY_UNAVAILABLE, null);
    }

    private static Area readableArea(PreparationInput input, Set<ManagedTileAddress> readable) {
        Path2D.Double path = new Path2D.Double();
        for (ManagedTileAddress address : readable) path.append(ReviewScanSnapshot.tileBounds(address), false);
        Area area = new Area(path);
        area.intersect(input.downloaded().area());
        return area;
    }

    private Optional<TileIdentity> identify(Run current, ManagedTileAddress address) {
        return reader.identify(current.input.source(), address, current.cancellation).filter(
            identity -> identity.source().equals(current.input.source()) && identity.address().equals(address));
    }

    private Instant providerPause(Run current, Instant now) {
        Instant pause = later(current.serverPause, tiles.retryNotBefore().orElse(null));
        return pause != null && pause.isAfter(now) ? pause : null;
    }

    private Dispatch nextDispatch(Run current) {
        Instant now = scheduler.wallTime();
        if (providerPause(current, now) != null) {
            schedule(Duration.ZERO);
            return null;
        }
        long time = scheduler.nanoTime();
        if (current.transientUntil - time > 0) {
            Duration delay = Duration.ofNanos(current.transientUntil - time);
            transition(current, State.WAITING_RETRY, Reason.TRANSIENT_FAILURE, now.plus(delay));
            schedule(delay);
            return null;
        }
        transition(current, State.PREPARING, Reason.NONE, null);
        if (current.viewportSettles - time > 0) {
            schedule(Duration.ofNanos(current.viewportSettles - time));
            return null;
        }
        var viewport = current.viewport;
        if (current.near == null || current.prioritizedVersion != current.viewportVersion) {
            current.near = new TreeSet<>(Comparator.comparingDouble(viewport::distance).thenComparing(ADDRESS_ORDER));
            current.near.addAll(current.pending);
            current.prioritizedVersion = current.viewportVersion;
        }
        boolean oldestFirst = (current.dispatchCount + 1) % current.input.limits().oldestEvery() == 0;
        ManagedTileAddress candidate = oldestFirst ? current.pending.iterator().next() : current.near.first();
        long spacing = current.input.limits().delayNanos(viewport.distance(candidate));
        long sinceDispatch = time - (hasDispatched ? lastDispatch : current.startedAt);
        if (sinceDispatch >= spacing) return new Dispatch(candidate, current.viewportVersion);
        schedule(Duration.ofNanos(spacing - sinceDispatch));
        return null;
    }

    private void dispatch(Run current, Dispatch dispatch) {
        ManagedTileAddress next = dispatch.address();
        Optional<TileIdentity> local = identify(current, next);
        synchronized (this) {
            if (!checkOwnership(current)) return;
            if (local.isPresent()) {
                markReadable(current, local.get());
                schedule(Duration.ZERO);
                return;
            }
            if (current.viewportVersion != dispatch.viewportVersion()) {
                schedule(Duration.ZERO);
                return;
            }
            hasDispatched = true;
            lastDispatch = scheduler.nanoTime();
            current.dispatchCount++;
            current.inFlight = next;
        }
        Instant deadline = scheduler.wallTime().plus(current.input.limits().requestTimeout());
        try {
            tiles.fetch(current.input.source(), next, deadline, current.cancellation)
                .whenComplete((result, problem) -> received(current, next, result));
        } catch (RuntimeException refused) {
            received(current, next, null);
        }
    }

    private synchronized void received(Run current, ManagedTileAddress address, TileFetchResult result) {
        if (!active(current) || !address.equals(current.inFlight)) return;
        current.completion = new Completion(address, result);
        schedule(Duration.ZERO);
    }

    private void processResult(Run current, Completion completion) {
        TileFetchResult result = completion.result();
        ManagedTileAddress address = completion.address();
        boolean matches = result != null && address.equals(result.address())
            && current.input.source().generation().equals(result.generation());
        TileFetchStatus status = matches ? result.status() : TileFetchStatus.NETWORK_ERROR;
        Optional<TileIdentity> local = status.usable() ? identify(current, address) : Optional.empty();
        synchronized (this) {
            if (!checkOwnership(current)) return;
            current.inFlight = null;
            if (local.isPresent()) {
                markReadable(current, local.get());
                current.failures = 0;
                return;
            }
            switch (status) {
                case SUCCESS_NETWORK, SUCCESS_DISK_CACHE, SUCCESS_MEMORY_CACHE ->
                    current.terminal = new Terminal(State.INCOMPLETE, Reason.STORAGE_UNAVAILABLE, null);
                case AUTH_FAILURE -> current.terminal = new Terminal(State.INCOMPLETE, Reason.AUTHENTICATION, null);
                case HTTP_CLIENT_ERROR, UNSAFE_REDIRECT ->
                    current.terminal = new Terminal(State.INCOMPLETE, Reason.ACCESS_REFUSED, null);
                case STALE_GENERATION -> {
                    current.readable.clear();
                    transition(current, State.INCOMPLETE, Reason.STALE_SOURCE, null);
                }
                case CANCELLED -> current.terminal = new Terminal(State.CANCELLED, Reason.CANCELLED, null);
                case NO_TILE -> removePending(current, address);
                case CONTENT_TYPE_ERROR, BODY_TOO_LARGE, DECODE_ERROR, BAD_DIMENSIONS, PLACEHOLDER_SUSPECTED -> {
                    removePending(current, address);
                    recordFailure(current, result);
                }
                default -> recordFailure(current, matches ? result : null);
            }
        }
    }

    private void recordFailure(Run current, TileFetchResult result) {
        Instant now = scheduler.wallTime();
        Instant retry = result == null ? null : result.retryNotBefore();
        boolean provider = result != null && (result.status() == TileFetchStatus.RATE_LIMITED
            || result.httpStatus() == 503 && retry != null);
        if (provider) current.serverPause = later(current.serverPause, retry);
        if ((!provider || result.attemptCount() > 0) && ++current.failures >= current.input.limits().failureAllowance()) {
            current.terminal = new Terminal(State.INCOMPLETE, Reason.FAILURE_LIMIT,
                provider ? current.serverPause : null);
        } else if (!provider || retry == null || !retry.isAfter(now)) {
            Duration backoff = current.input.limits().transientBackoff();
            if (retry != null && retry.isAfter(now))
                backoff = minimum(MAX_WAKE_DELAY, maximum(backoff, Duration.between(now, retry)));
            current.transientUntil = scheduler.nanoTime() + backoff.toNanos();
        }
    }

    private void markReadable(Run current, TileIdentity identity) {
        current.readable.put(identity.address(), identity);
        removePending(current, identity.address());
        revision++;
    }

    private static void removePending(Run current, ManagedTileAddress address) {
        current.pending.remove(address);
        if (current.near != null) current.near.remove(address);
    }

    private boolean active(Run current) {
        return !closed && current != null && current == run && current.state.active();
    }

    private void transition(Run current, State state, Reason reason, Instant retry) {
        if (current.state == state && current.reason == reason && Objects.equals(current.retryDeadline, retry)) return;
        current.state = state;
        current.reason = reason;
        current.retryDeadline = retry;
        revision++;
    }

    private void notifyListeners() {
        PreparationSnapshot notification;
        synchronized (this) {
            if (closed || listeners.isEmpty() || notificationRevision == revision) return;
            notification = snapshot();
            notificationRevision = revision;
        }
        for (Subscription listener : listeners) listener.deliver(notification);
    }

    private final class Subscription implements AutoCloseable {
        private final Consumer<PreparationSnapshot> listener;
        private volatile boolean subscribed = true;

        Subscription(Consumer<PreparationSnapshot> listener) {
            this.listener = listener;
        }

        void deliver(PreparationSnapshot notification) {
            synchronized (ReviewTilePreparation.this) {
                if (!subscribed || closed || notificationRevision != revision) return;
            }
            try {
                listener.accept(notification);
            } catch (RuntimeException ignored) {
                // A view subscriber cannot interrupt preparation or other subscriptions.
            }
        }

        @Override public void close() {
            subscribed = false;
            listeners.remove(this);
        }
    }

    private static Instant later(Instant first, Instant second) {
        return first == null || second != null && second.isAfter(first) ? second : first;
    }

    private static Duration minimum(Duration first, Duration second) {
        return first.compareTo(second) <= 0 ? first : second;
    }

    private static Duration maximum(Duration first, Duration second) {
        return first.compareTo(second) >= 0 ? first : second;
    }

    private record Terminal(State state, Reason reason, Instant retryNotBefore) { }

    private record Dispatch(ManagedTileAddress address, long viewportVersion) { }

    private record Completion(ManagedTileAddress address, TileFetchResult result) { }

    private static final class Run {
        final long id;
        final PreparationInput input;
        final CancellationToken cancellation = new CancellationToken();
        final long startedAt;
        final BooleanSupplier owned;
        final Set<ManagedTileAddress> pending = new LinkedHashSet<>();
        final Map<ManagedTileAddress, TileIdentity> readable = new LinkedHashMap<>();
        State state = State.CHECKING_LOCAL;
        Reason reason = Reason.NONE;
        ViewportPriority viewport;
        long viewportSettles;
        long viewportVersion;
        long prioritizedVersion;
        NavigableSet<ManagedTileAddress> near;
        long transientUntil;
        long nextPausedProbe;
        ArrayDeque<ManagedTileAddress> pausedQueue;
        Terminal terminal;
        int failures;
        int dispatchCount;
        Instant serverPause;
        Instant retryDeadline;
        ManagedTileAddress inFlight;
        Completion completion;

        Run(long id, PreparationInput input, long startedAt, BooleanSupplier owned) {
            this.id = id;
            this.input = input;
            this.startedAt = startedAt;
            this.owned = owned;
            viewport = input.viewport();
            viewportSettles = startedAt;
            transientUntil = startedAt;
            nextPausedProbe = startedAt;
            if (input.eligibleAddresses().size() <= input.limits().maximumAddresses())
                input.eligibleAddresses().stream().sorted(ADDRESS_ORDER).forEach(pending::add);
        }
    }

    private static final class PreparationScheduler implements Scheduler {
        private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, action -> {
            Thread thread = new Thread(action, "WayHeatmapTracer review preparation");
            thread.setDaemon(true);
            return thread;
        });

        PreparationScheduler() { worker.setRemoveOnCancelPolicy(true); }

        @Override public long nanoTime() { return System.nanoTime(); }
        @Override public Instant wallTime() { return Instant.now(); }

        @Override public ScheduledWork schedule(Duration delay, Runnable action) {
            var future = worker.schedule(action, delay.toNanos(), TimeUnit.NANOSECONDS);
            return () -> future.cancel(false);
        }

        @Override public void close() { worker.shutdownNow(); }
    }
}
