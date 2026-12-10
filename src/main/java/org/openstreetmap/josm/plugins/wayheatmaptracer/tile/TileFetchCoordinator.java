package org.openstreetmap.josm.plugins.wayheatmaptracer.tile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded single-flight coordinator for every plugin-direct managed tile consumer. */
public final class TileFetchCoordinator implements AutoCloseable {
    private final ManagedTileTransport transport;
    private final ManagedTileCache diskCache;
    private final TileDecoderClassifier classifier;
    private final TileReliabilityPolicy policy;
    private final Clock clock;
    private final ThreadPoolExecutor workers;
    private final ScheduledThreadPoolExecutor scheduler;
    private final ConcurrentHashMap<FlightKey, Flight> flights = new ConcurrentHashMap<>();
    // Dedicated ownership/publication fence. Never held for transport, decode or temporary writes.
    // Final rename is deliberately serialized with last detach, generation change and close.
    private final Object publicationFence = new Object();
    private final Runnable beforePublication;
    private final Set<PreparedScan> preparedScans = new HashSet<>(); // Guarded by publicationFence.
    private final ConcurrentHashMap<CacheKey, NegativeState> negatives = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, TileFetchStatus> authBlocked = new ConcurrentHashMap<>();
    // One coordinator owns one fixed transport origin. Provider limits span its credentials, layers,
    // activities, palettes and settings generations. Access is serialized by the publication fence.
    private Instant providerRetryNotBefore;
    private final MemoryCache memoryCache;
    private final ArrayDeque<ResultSummary> recentResults = new ArrayDeque<>();
    private volatile ActivityRecording activityRecording;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicInteger admitted = new AtomicInteger();
    private final AtomicInteger scheduledCallbacks = new AtomicInteger();
    private final AtomicLong transportExecutions = new AtomicLong();
    private final AtomicLong memoryHits = new AtomicLong();
    private final AtomicLong diskHits = new AtomicLong();
    private final AtomicLong negativeHits = new AtomicLong();
    private final AtomicLong joins = new AtomicLong();
    private final AtomicLong retrySuppressed = new AtomicLong();
    private volatile long activeGeneration = -1L;
    private long generationRevision;

    /** Conservative encoded-body allowance for a tile including its one bounded retry. */
    public long maximumTransportBodyAllowancePerTile() {
        return Math.multiplyExact(2L,policy.maximumBodyBytes());
    }

    /**
     * Creates a production coordinator with the system clock.
     *
     * @param transport credentialed transport boundary
     * @param cache validated positive disk cache
     * @param classifier pure PNG classifier
     * @param policy centralized reliability limits
     */
    public TileFetchCoordinator(ManagedTileTransport transport, ManagedTileCache cache,
        TileDecoderClassifier classifier, TileReliabilityPolicy policy) {
        this(transport, cache, classifier, policy, Clock.systemUTC());
    }

    /**
     * Creates a deterministic coordinator with an injectable clock.
     *
     * @param transport credentialed transport boundary
     * @param cache validated positive disk cache
     * @param classifier pure PNG classifier
     * @param policy centralized reliability limits
     * @param clock eligibility and deadline clock
     */
    public TileFetchCoordinator(ManagedTileTransport transport, ManagedTileCache cache,
        TileDecoderClassifier classifier, TileReliabilityPolicy policy, Clock clock) {
        this(transport, cache, classifier, policy, clock, () -> { });
    }

    /** Package-private deterministic boundary after decode/staging, outside the publication fence. */
    TileFetchCoordinator(ManagedTileTransport transport, ManagedTileCache cache,
        TileDecoderClassifier classifier, TileReliabilityPolicy policy, Clock clock, Runnable beforePublication) {
        this.beforePublication = Objects.requireNonNull(beforePublication);
        this.transport = Objects.requireNonNull(transport, "transport");
        this.diskCache = Objects.requireNonNull(cache, "cache");
        this.classifier = Objects.requireNonNull(classifier, "classifier");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.memoryCache = new MemoryCache(policy.memoryCacheBytes());
        this.workers = new ThreadPoolExecutor(policy.workerConcurrency(), policy.workerConcurrency(),
            30L, TimeUnit.SECONDS, new PriorityBlockingQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "WayHeatmapTracer tile worker");
                thread.setDaemon(true);
                return thread;
            });
        this.scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "WayHeatmapTracer tile retry scheduler");
            thread.setDaemon(true);
            return thread;
        });
        this.scheduler.setRemoveOnCancelPolicy(true);
    }

    /**
     * Fetches one tile while preserving consumer-specific cancellation over shared work.
     *
     * @param request immutable consumer request
     * @param credentials short-lived credential snapshot
     * @return asynchronous structured result
     */
    public CompletionStage<TileFetchResult> fetch(TileRequest request, CredentialSnapshot credentials) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(credentials, "credentials");
        recordActivity(ActivityKind.REQUEST, request, null, -1, 0, 0);
        if (closed.get()) {
            return completedObserved(failure(request, TileFetchStatus.CANCELLED, "closed",
                "Tile acquisition is closed.", null));
        }
        if (request.cancellation().isCancelled()) {
            return completedObserved(failure(request, TileFetchStatus.CANCELLED, "cancelled",
                "Tile acquisition was cancelled.", null));
        }
        if (activeGeneration >= 0L && request.generation().value() != activeGeneration) {
            return completedObserved(failure(request, TileFetchStatus.STALE_GENERATION,
                "stale-generation", "Tile settings changed before acquisition completed.", null));
        }
        CacheKey cacheKey = new CacheKey(request.generation(), request.address());
        if (request.cachePolicy().reads()) {
            TileFetchResult memory = memoryCache.get(cacheKey);
            if (memory != null) {
                memoryHits.incrementAndGet();
                return completedObserved(memory.as(TileFetchStatus.SUCCESS_MEMORY_CACHE, request.purpose()));
            }
        }
        if (!request.cachePolicy().reads()) {
            TileFetchResult blocked = blockedResult(request, cacheKey);
            if (blocked != null) return completedObserved(blocked);
        }
        FlightKey flightKey = new FlightKey(cacheKey, request.cachePolicy());
        Flight proposed = new Flight(flightKey, request);
        Flight previous = flights.putIfAbsent(flightKey, proposed);
        return subscriber(previous == null ? proposed : previous, request, credentials, previous != null);
    }

    /**
     * Reads a validated original from the active generation's disk cache. Call from a worker thread.
     * Does not participate in positive memory caching, single flights, negative caching or network admission.
     * @param generation captured active generation
     * @param address required source tile
     * @param cancellation operation lifecycle
     * @return owned original bytes when readable and the operation still owns the source
     */
    public Optional<PreparedTile> readPrepared(ManagedTileGeneration generation, ManagedTileAddress address,
        CancellationToken cancellation) {
        Objects.requireNonNull(generation, "generation");
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(cancellation, "cancellation");
        GenerationStamp stamp;
        synchronized (publicationFence) {
            if (cancellation.isCancelled() || !isActiveGeneration(generation)) return Optional.empty();
            stamp = new GenerationStamp(this, activeGeneration, generationRevision);
        }
        Optional<PreparedTile> prepared = diskCache.readPrepared(generation, address);
        return observeLocalRead(generation, address,
            !cancellation.isCancelled() && isCurrent(stamp) ? prepared : Optional.empty());
    }

    /**
     * Reads one validated original for an explicitly recorded source, including historical generations.
     * Call from a worker. These detached bytes are evidence of cache contents at export time.
     */
    public Optional<PreparedTile> readRecordingTile(ManagedTileGeneration generation, ManagedTileAddress address,
        CancellationToken cancellation) {
        if (closed.get() || cancellation.isCancelled()) return Optional.empty();
        Optional<PreparedTile> prepared = diskCache.readPrepared(generation, address);
        return closed.get() || cancellation.isCancelled() ? Optional.empty() : prepared;
    }

    /**
     * Opens a local-only scan lease for one continuous generation lifetime. Closing the coordinator
     * or changing its generation releases the held address observations.
     *
     * @param generation captured managed source
     * @return an attempt-owned lease for the active source, or empty after a source change or close
     */
    public Optional<PreparedScan> openPreparedScan(ManagedTileGeneration generation) {
        synchronized (publicationFence) {
            if (!isActiveGeneration(generation)) return Optional.empty();
            var stamp = new GenerationStamp(this, activeGeneration, generationRevision);
            var scan = new PreparedScan(stamp, generation, diskCache.leaseContents(generation));
            preparedScans.add(scan);
            return Optional.of(scan);
        }
    }

    /** A local scan's version observations. Callers close it when the attempt ends. */
    public final class PreparedScan implements AutoCloseable {
        private final GenerationStamp stamp;
        private final ManagedTileGeneration generation;
        private final ManagedTileCache.ContentLease lease;

        private PreparedScan(GenerationStamp stamp, ManagedTileGeneration generation, ManagedTileCache.ContentLease lease) {
            this.stamp = stamp;
            this.generation = generation;
            this.lease = lease;
        }

        /** Reads and binds one valid original. A missing entry holds no watch. Call from a worker thread. */
        public Optional<PreparedTile> readAndBind(ManagedTileAddress address, CancellationToken cancellation) {
            if (cancellation.isCancelled() || !isCurrent(stamp)) return Optional.empty();
            var observation = lease.observe(address);
            if (observation == null) return Optional.empty();
            var loaded = diskCache.readPrepared(generation, address);
            return observeLocalRead(generation, address,
                !cancellation.isCancelled() && isCurrent(stamp) ? observation.bind(loaded) : Optional.empty());
        }

        /** Installs detached results under the source and cache guards. The action may only update local state. */
        public boolean publishIfCurrent(Runnable publish) {
            synchronized (publicationFence) {
                return isCurrent(stamp) && lease.publishIfCurrent(publish);
            }
        }

        @Override public void close() {
            synchronized (publicationFence) {
                if (preparedScans.remove(this)) lease.close();
            }
        }
    }

    /** Called with the generation fence held, before dropping the old continuous source lifetime. */
    private void releasePreparedScans() {
        for (var scan : preparedScans) scan.lease.close();
        preparedScans.clear();
    }

    private void start(Flight flight, CredentialSnapshot credentials) {
        TileFetchResult refused;
        synchronized (publicationFence) {
            refused = unavailable(flight);
            if (refused == null) {
                if (!tryAdmit(flight.priority)) {
                    refused = failure(flight.request, TileFetchStatus.OFFLINE, "queue-full",
                        "Tile acquisition queue is full.", clock.instant().plus(policy.transientFailureTtl()));
                } else {
                    flight.admitted = true;
                    flight.queuedTask = new PrioritizedTask(flight.priority, sequence.getAndIncrement(),
                        () -> runFlight(flight, credentials));
                    try {
                        workers.execute(flight.queuedTask);
                    } catch (RejectedExecutionException ex) {
                        refused = failure(flight.request, TileFetchStatus.CANCELLED, "closed",
                            "Tile acquisition is closed.", null);
                    }
                }
            }
        }
        if (refused != null) finish(flight, refused);
    }

    private void runFlight(Flight flight, CredentialSnapshot credentials) {
        boolean waitingForRetry = false;
        try {
            TileFetchResult result;
            try {
                result = execute(flight, credentials);
            } catch (RuntimeException ex) {
                synchronized (publicationFence) {
                    result = unavailable(flight);
                    if (result == null) {
                        result = failure(flight.request, TileFetchStatus.NETWORK_ERROR, "internal-fetch",
                            "Tile acquisition failed safely.", clock.instant().plus(policy.transientFailureTtl()));
                        rememberFailure(flight.key.key(), result);
                    }
                }
            }
            waitingForRetry = result == null;
            if (!waitingForRetry) finish(flight, result);
        } finally {
            // Retire even an abnormal worker exit; never strand admission or subscribers.
            if (!waitingForRetry && retire(flight)) flight.result.completeExceptionally(new IllegalStateException("Tile acquisition stopped."));
        }
    }

    /** Runs under the publication fence; removing a non-queued task leaves its active worker alone. */
    private void promote(Flight flight, int priority) {
        if (priority >= flight.priority) return;
        flight.priority = priority;
        PrioritizedTask task = flight.queuedTask;
        if (task != null && workers.getQueue().remove(task)) {
            flight.queuedTask = new PrioritizedTask(priority, task.sequence(), task.delegate());
            workers.getQueue().add(flight.queuedTask);
        }
    }

    private boolean retire(Flight flight) {
        synchronized (publicationFence) {
            if (flight.terminal) return false;
            flight.terminal = true;
            flight.accepting = false;
            flight.queuedTask = null;
            if (flight.scheduledRetry != null) flight.scheduledRetry.cancel(false);
            flight.scheduledRetry = null;
            flights.remove(flight.key, flight);
            if (flight.admitted) { flight.admitted = false; admitted.decrementAndGet(); }
            return true;
        }
    }

    private void finish(Flight flight, TileFetchResult result) {
        if (!retire(flight)) return;
        if (!closed.get()) observe(result);
        flight.result.complete(result); // User continuations must never execute under the fence.
    }

    /**
     * Marks one generation active and invalidates generation-specific authentication and negative state.
     *
     * @param generation newly active settings generation
     */
    public void updateActiveGeneration(ManagedTileGeneration generation) {
        long next = Objects.requireNonNull(generation, "generation").value();
        synchronized (publicationFence) {
            if (closed.get() || activeGeneration == next) return;
            activeGeneration = next;
            generationRevision = Math.incrementExact(generationRevision);
            releasePreparedScans();
            negatives.keySet().removeIf(key -> key.generation().value() != next);
            authBlocked.keySet().removeIf(value -> value != next);
        }
    }

    /**
     * Returns the current provider-wide remote dispatch pause. Local cache reads remain available.
     * @return current provider Retry-After deadline or an empty value
     */
    public Optional<Instant> providerRetryNotBefore() {
        synchronized (publicationFence) {
            return Optional.ofNullable(!closed.get() && providerRetryNotBefore != null
                && providerRetryNotBefore.isAfter(clock.instant()) ? providerRetryNotBefore : null);
        }
    }

    /**
     * Returns whether the supplied settings generation is the runtime-owned active generation.
     *
     * @param generation captured attempt generation
     * @return true only for the currently active runtime generation
     */
    public boolean isActiveGeneration(ManagedTileGeneration generation) {
        return !closed.get() && generation != null && generation.value() == activeGeneration;
    }

    /** Opaque observation of one continuous generation lifetime; no transport/cache ownership changes. */
    public static final class GenerationStamp {
        private final TileFetchCoordinator owner;
        private final long generation, revision;
        private GenerationStamp(TileFetchCoordinator owner, long generation, long revision) {
            this.owner = owner; this.generation = generation; this.revision = revision;
        }
    }
    public GenerationStamp captureGenerationStamp(ManagedTileGeneration generation) {
        synchronized (publicationFence) {
            if (!isActiveGeneration(generation)) throw new IllegalStateException("Managed source generation is unavailable");
            return new GenerationStamp(this, activeGeneration, generationRevision);
        }
    }
    public boolean isCurrent(GenerationStamp stamp) {
        synchronized (publicationFence) {
            return stamp != null && stamp.owner == this && !closed.get()
                && stamp.generation == activeGeneration && stamp.revision == generationRevision;
        }
    }

    /**
     * Publishes a small display-state update atomically with the source generation check.
     * The action must not call host listeners or perform I/O.
     * @param stamp captured continuous source generation
     * @param publish display-state update
     * @return whether the generation owned the publication
     */
    public boolean publishIfCurrent(GenerationStamp stamp, Runnable publish) {
        synchronized (publicationFence) {
            if (!isCurrent(stamp)) return false;
            publish.run();
            return true;
        }
    }

    /** Returns the factual currently active generation without starting tile work. */
    public long activeGenerationValue() {
        return activeGeneration;
    }

    /**
     * Schedules one non-blocking eligibility callback; closed coordinators ignore it.
     *
     * @param when earliest callback time
     * @param callback bounded callback action
     */
    public void schedule(Instant when, Runnable callback) {
        if (closed.get() || scheduledCallbacks.incrementAndGet() > policy.maximumQueueSize()) {
            scheduledCallbacks.decrementAndGet();
            return;
        }
        Duration remaining = Duration.between(clock.instant(), when);
        Duration maximumDelay = Duration.ofNanos(Long.MAX_VALUE);
        long delay = remaining.isNegative() ? 0L
            : remaining.compareTo(maximumDelay) > 0 ? Long.MAX_VALUE : remaining.toNanos();
        try {
            scheduler.schedule(() -> {
                try {
                    if (!closed.get()) {
                        callback.run();
                    }
                } finally {
                    scheduledCallbacks.decrementAndGet();
                }
            }, delay, TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException ex) {
            scheduledCallbacks.decrementAndGet();
        }
    }

    /**
     * Dispatches bounded non-transport work without allowing callers to run it inline.
     *
     * @param purpose scheduling priority
     * @param callback callback to execute on a tile worker
     * @return true when admitted, false when closed or full
     */
    public boolean dispatch(TilePurpose purpose, Runnable callback) {
        Objects.requireNonNull(purpose, "purpose");
        Objects.requireNonNull(callback, "callback");
        if (closed.get() || !tryAdmit(purpose.priority())) return false;
        try {
            workers.execute(new PrioritizedTask(purpose.priority(), sequence.getAndIncrement(), () -> {
                try {
                    callback.run();
                } finally {
                    admitted.decrementAndGet();
                }
            }));
            return true;
        } catch (RejectedExecutionException ex) {
            admitted.decrementAndGet();
            return false;
        }
    }

    private boolean tryAdmit(int priority) {
        int maximum = policy.maximumQueueSize() + policy.workerConcurrency();
        // Reserve admission for selected-source probes and required alignment. Leave a background slot even
        // with the smallest queue policy.
        int reserve = Math.min(Math.max(2, policy.workerConcurrency()), maximum - 1);
        int limit = priority <= TilePurpose.ALIGNMENT_REQUIRED.priority() ? maximum : maximum - reserve;
        int current;
        do {
            current = admitted.get();
            if (current >= limit) return false;
        } while (!admitted.compareAndSet(current, current + 1));
        return true;
    }

    /**
     * Cancels a JOSM viewport's queued display subscribers without interrupting active workers or other subscribers.
     * @param tokens display submissions owned by the old viewport
     */
    public void cancelQueuedDisplayRequests(Collection<CancellationToken> tokens) {
        if (tokens.isEmpty()) return;
        Set<CancellationToken> requested = new HashSet<>(tokens);
        List<CancellationToken> cancelled = new ArrayList<>();
        List<Flight> retired = new ArrayList<>();
        synchronized (publicationFence) {
            for (Flight flight : flights.values()) {
                PrioritizedTask queued = flight.queuedTask;
                if (queued == null || flight.terminal) continue;
                boolean removed = flight.subscribers.values().removeIf(request -> {
                    if (request.purpose() != TilePurpose.MANAGED_DISPLAY || !requested.contains(request.cancellation())) {
                        return false;
                    }
                    cancelled.add(request.cancellation());
                    return true;
                });
                if (removed && flight.subscribers.isEmpty()) {
                    flight.accepting = false;
                    if (workers.getQueue().remove(queued) && retire(flight)) retired.add(flight);
                }
            }
        }
        cancelled.forEach(CancellationToken::cancel);
        retired.forEach(flight -> flight.result.complete(failure(flight.request, TileFetchStatus.CANCELLED, "cancelled",
            "Tile acquisition was cancelled.", null)));
    }

    /**
     * Returns bounded credential-free operational counters.
     *
     * @return immutable counter snapshot
     */
    public TileCoordinatorStats stats() {
        return new TileCoordinatorStats(transportExecutions.get(), memoryHits.get(), diskHits.get(),
            negativeHits.get(), joins.get(), workers.getQueue().size(), workers.getActiveCount(),
            authBlocked.containsKey(activeGeneration), retrySuppressed.get());
    }

    /** Opens the session-local, bounded observation of this coordinator's actual tile activity. */
    public synchronized ActivityRecording openActivityRecording() {
        if (closed.get() || activityRecording != null)
            throw new IllegalStateException("Tile activity recording is unavailable.");
        activityRecording = new ActivityRecording(clock.instant(), stats());
        return activityRecording;
    }

    /** Events occur at entry, transport boundaries, or flight/immediate result publication. */
    public enum ActivityKind {
        REQUEST, TRANSPORT_STARTED, TRANSPORT_COMPLETED, RESULT, LOCAL_CACHE_AVAILABLE, LOCAL_CACHE_UNAVAILABLE
    }

    /** Credential-free event metadata. Request policy and result status apply to their respective events. */
    public record ActivityEvent(Instant time, ActivityKind kind, ManagedTileGeneration generation,
        ManagedTileAddress address, TilePurpose purpose, TileCachePolicy cachePolicy, TileFetchStatus status,
        int httpStatus, long elapsedMillis, long encodedBytes) { }

    /** Detached observation window and sampled coordinator counters at its two boundaries. */
    public record ActivitySnapshot(Instant startedAt, Instant endedAt, TileCoordinatorStats startStats,
        TileCoordinatorStats endStats, List<ActivityEvent> events, long droppedEvents) {
        public ActivitySnapshot {
            events = List.copyOf(events);
        }
    }

    /** A single session-local subscription. Closing retains the frozen snapshot for save retries. */
    public final class ActivityRecording implements AutoCloseable {
        private static final int MAX_EVENTS = 4_096;
        private final Instant startedAt;
        private final TileCoordinatorStats startStats;
        private final List<ActivityEvent> events = new ArrayList<>();
        private long droppedEvents;
        private ActivitySnapshot frozen;

        private ActivityRecording(Instant startedAt, TileCoordinatorStats startStats) {
            this.startedAt = startedAt;
            this.startStats = startStats;
        }

        /** Takes a detached observation through the current instant, or returns the frozen window. */
        public ActivitySnapshot snapshot() {
            synchronized (TileFetchCoordinator.this) {
                return frozen == null ? capture() : frozen;
            }
        }

        private ActivitySnapshot capture() {
            return new ActivitySnapshot(startedAt, clock.instant(), startStats, stats(), events, droppedEvents);
        }

        @Override public void close() {
            synchronized (TileFetchCoordinator.this) {
                if (frozen != null) return;
                frozen = capture();
                events.clear();
                if (activityRecording == this) activityRecording = null;
            }
        }
    }

    private void recordActivity(ActivityKind kind, TileRequest request, TileFetchStatus status,
        int httpStatus, long elapsedMillis, long encodedBytes) {
        ActivityRecording started = activityRecording;
        if (started == null) return;
        synchronized (this) {
            if (activityRecording != started) return;
            appendActivity(kind, request.generation(), request.address(), request.purpose(),
                request.cachePolicy(), status, httpStatus, elapsedMillis, encodedBytes);
        }
    }

    private synchronized Optional<PreparedTile> observeLocalRead(ManagedTileGeneration generation,
        ManagedTileAddress address, Optional<PreparedTile> loaded) {
        if (activityRecording != null) {
            var kind = loaded.isPresent() ? ActivityKind.LOCAL_CACHE_AVAILABLE : ActivityKind.LOCAL_CACHE_UNAVAILABLE;
            appendActivity(kind, generation, address, null, null, null, -1, 0, 0);
        }
        return loaded;
    }

    /** Requires the coordinator monitor, shared with the recorder's start and stop. */
    private void appendActivity(ActivityKind kind, ManagedTileGeneration generation, ManagedTileAddress address,
        TilePurpose purpose, TileCachePolicy cachePolicy, TileFetchStatus status,
        int httpStatus, long elapsedMillis, long encodedBytes) {
        if (activityRecording.events.size() < ActivityRecording.MAX_EVENTS) {
            activityRecording.events.add(new ActivityEvent(clock.instant(), kind, generation, address, purpose,
                cachePolicy, status, httpStatus, elapsedMillis, encodedBytes));
        } else {
            activityRecording.droppedEvents++;
        }
    }

    /**
     * Serializes bounded credential-free acquisition history for support bundles.
     *
     * @return safe JSON object
     */
    public synchronized String diagnosticsJson() {
        TileCoordinatorStats snapshot = stats();
        StringBuilder builder = new StringBuilder("{\"formatVersion\":1,\"activeGeneration\":")
            .append(activeGeneration).append(",\"stats\":{")
            .append("\"transportExecutions\":").append(snapshot.transportExecutions()).append(',')
            .append("\"memoryHits\":").append(snapshot.memoryHits()).append(',')
            .append("\"diskHits\":").append(snapshot.diskHits()).append(',')
            .append("\"negativeHits\":").append(snapshot.negativeHits()).append(',')
            .append("\"singleFlightJoins\":").append(snapshot.singleFlightJoins()).append(',')
            .append("\"queued\":").append(snapshot.queued()).append(',')
            .append("\"inFlight\":").append(snapshot.inFlight()).append(',')
            .append("\"authBlocked\":").append(snapshot.authBlocked()).append(',')
            .append("\"retrySuppressed\":").append(snapshot.retrySuppressed())
            .append("},\"recentResults\":[");
        int index = 0;
        for (ResultSummary result : recentResults) {
            if (index++ > 0) builder.append(',');
            builder.append('{')
                .append("\"generation\":").append(result.generation().value()).append(',')
                .append("\"purpose\":\"").append(result.purpose()).append("\",")
                .append("\"activity\":\"").append(result.address().activity()).append("\",")
                .append("\"color\":\"").append(result.address().color()).append("\",")
                .append("\"zoom\":").append(result.address().zoom()).append(',')
                .append("\"x\":").append(result.address().x()).append(',')
                .append("\"y\":").append(result.address().y()).append(',')
                .append("\"status\":\"").append(result.status()).append("\",")
                .append("\"httpStatus\":").append(result.httpStatus()).append(',')
                .append("\"contentType\":\"").append(result.sanitizedContentType()).append("\",")
                .append("\"responseBytes\":").append(result.responseBytes()).append(',')
                .append("\"attempts\":").append(result.attemptCount()).append(',')
                .append("\"elapsedMs\":").append(result.elapsed().toMillis()).append(',')
                .append("\"safeReasonCode\":\"").append(result.safeReasonCode()).append("\"}");
        }
        return builder.append("]}").toString();
    }

    @Override
    public void close() {
        java.util.List<Flight> abandoned;
        synchronized (publicationFence) {
            if (!closed.compareAndSet(false, true)) return;
            generationRevision = Math.incrementExact(generationRevision);
            releasePreparedScans();
            abandoned = java.util.List.copyOf(flights.values());
            abandoned.forEach(flight -> flight.accepting = false);
        }
        for (Flight flight : abandoned) {
            flight.request.cancellation().cancel();
            finish(flight, failure(flight.request, TileFetchStatus.CANCELLED, "closed",
                "Tile acquisition is closed.", null));
        }
        workers.shutdownNow();
        scheduler.shutdownNow();
        negatives.clear();
        memoryCache.clear();
        synchronized (this) {
            recentResults.clear();
            if (activityRecording != null) activityRecording.close();
        }
    }

    private CompletionStage<TileFetchResult> subscriber(Flight flight, TileRequest request,
        CredentialSnapshot credentials, boolean joined) {
        CompletableFuture<TileFetchResult> consumer = new CompletableFuture<>();
        boolean start;
        synchronized (publicationFence) {
            if (closed.get() || !flight.accepting || flight.terminal || request.cancellation().isCancelled()) {
                discardUnstarted(flight);
                return CompletableFuture.completedFuture(failure(request, TileFetchStatus.CANCELLED,
                    "cancelled", "Tile acquisition was cancelled.", null));
            }
            if (activeGeneration >= 0 && activeGeneration != request.generation().value()) {
                discardUnstarted(flight);
                return CompletableFuture.completedFuture(failure(request, TileFetchStatus.STALE_GENERATION,
                    "stale-generation", "Tile settings changed before acquisition completed.", null));
            }
            flight.subscribers.put(consumer, request);
            promote(flight, request.purpose().priority());
            start = !flight.started;
            flight.started = true;
            if (joined) joins.incrementAndGet();
        }
        consumer.whenComplete((value, error) -> detach(flight, consumer));
        CancellationToken.Registration registration = request.cancellation().onCancellation(() ->
            consumer.complete(failure(request, TileFetchStatus.CANCELLED, "cancelled",
                "Tile acquisition was cancelled.", null)));
        consumer.whenComplete((value, error) -> registration.close());
        flight.result.whenComplete((result, error) -> {
            if (request.cancellation().isCancelled())
                consumer.complete(failure(request, TileFetchStatus.CANCELLED, "cancelled", "Tile acquisition was cancelled.", null));
            else if (error != null)
                consumer.complete(failure(request, TileFetchStatus.CANCELLED, "closed", "Tile acquisition was closed.", null));
            else consumer.complete(result.as(result.status(), request.purpose()));
        });
        if (start) start(flight, credentials);
        return consumer;
    }

    private void discardUnstarted(Flight flight) {
        if (!flight.started && flight.subscribers.isEmpty()) {
            flight.accepting = false;
            flight.terminal = true;
            flights.remove(flight.key, flight);
        }
    }

    private void detach(Flight flight, CompletableFuture<TileFetchResult> consumer) {
        boolean cancel = false;
        synchronized (publicationFence) {
            if (flight.subscribers.remove(consumer) != null && flight.subscribers.isEmpty() && !flight.terminal) {
                flight.accepting = false;
                cancel = true;
                if (flight.scheduledRetry != null) retire(flight);
            }
        }
        if (cancel) flight.request.cancellation().cancel();
    }

    /** Requires the publication fence; token signaling may lag the irreversible ownership transition. */
    private TileFetchResult unavailable(Flight flight) {
        TileRequest request = flight.request;
        if (closed.get() || !flight.accepting || flight.subscribers.isEmpty() || request.cancellation().isCancelled())
            return failure(request, TileFetchStatus.CANCELLED, "cancelled", "Tile acquisition was cancelled.", null);
        if (activeGeneration >= 0 && request.generation().value() != activeGeneration)
            return failure(request, TileFetchStatus.STALE_GENERATION, "stale-generation", "Tile settings changed before acquisition completed.", null);
        return null;
    }

    private CompletionStage<TileFetchResult> completedObserved(TileFetchResult result) {
        observe(result);
        return CompletableFuture.completedFuture(result);
    }

    private synchronized void observe(TileFetchResult result) {
        recentResults.addLast(new ResultSummary(result.generation(), result.purpose(), result.address(),
            result.status(), result.httpStatus(), result.sanitizedContentType(), result.responseBytes(),
            result.attemptCount(), result.elapsed(), result.safeReasonCode()));
        while (recentResults.size() > 512) {
            recentResults.removeFirst();
        }
        if (activityRecording != null) {
            appendActivity(ActivityKind.RESULT, result.generation(), result.address(), result.purpose(),
                null, result.status(), result.httpStatus(), 0, result.responseBytes());
        }
    }

    private TileFetchResult execute(Flight flight, CredentialSnapshot credentials) {
        TileRequest request = flight.request;
        CacheKey cacheKey = flight.key.key();
        synchronized (publicationFence) {
            flight.queuedTask = null;
            TileFetchResult invalid = unavailable(flight);
            if (invalid != null) return invalid;
        }
        if (!request.deadline().isAfter(clock.instant())) {
            return failure(request, TileFetchStatus.OFFLINE, "deadline",
                "The tile acquisition deadline expired before transport started.", null);
        }
        if (activeGeneration >= 0L && request.generation().value() != activeGeneration) {
            return failure(request, TileFetchStatus.STALE_GENERATION, "stale-generation",
                "Tile settings changed before acquisition started.", null);
        }
        if (flight.firstResponse == null && request.cachePolicy().reads()) {
            Optional<TileFetchResult> disk = diskCache.read(request);
            if (disk.isPresent()) {
                synchronized (publicationFence) {
                    TileFetchResult invalid = unavailable(flight);
                    if (invalid != null) return invalid;
                    TileFetchResult latest = memoryCache.get(cacheKey);
                    if (latest != null) {
                        memoryHits.incrementAndGet();
                        return latest.as(TileFetchStatus.SUCCESS_MEMORY_CACHE, request.purpose());
                    }
                    diskHits.incrementAndGet();
                    memoryCache.put(cacheKey, disk.get());
                    return disk.get();
                }
            }
        }
        TransportResponse previous = flight.firstResponse;
        TileFetchResult refused = beginTransport(flight);
        if (refused != null) {
            if (previous == null || refused.status() == TileFetchStatus.CANCELLED
                    || refused.status() == TileFetchStatus.STALE_GENERATION) return refused;
            return new TileFetchResult(request.address(), request.generation(), request.purpose(), refused.status(),
                null, null, refused.httpStatus(), refused.sanitizedContentType(), previous.elapsed(), 1,
                refused.retryNotBefore(), refused.quality(), refused.safeReasonCode(), refused.safeMessage(),
                refused.confirmedSpatialAbsence());
        }
        TransportResponse response;
        try {
            response = transport.execute(request, credentials);
        } catch (RuntimeException ex) {
            recordActivity(ActivityKind.TRANSPORT_COMPLETED, request, TileFetchStatus.NETWORK_ERROR, -1, 0, 0);
            throw ex;
        }
        recordActivity(ActivityKind.TRANSPORT_COMPLETED, request, response.status(), response.httpStatus(),
            response.elapsed().toMillis(), 0);
        // An HTTP response already observed at this origin applies even if its consumer detached or
        // switched settings while the request was in flight.
        synchronized (publicationFence) {
            recordProviderDeadline(response);
            TileFetchResult invalid = unavailable(flight);
            if (invalid != null) return invalid;
            if (previous == null && scheduleRequiredRetry(flight, response, credentials)) return null;
        }
        int attempts = previous == null ? 1 : 2;
        Duration elapsed = previous == null ? response.elapsed() : previous.elapsed().plus(response.elapsed());
        TileFetchResult result;
        if (response.status() == TileFetchStatus.SUCCESS_NETWORK) {
            byte[] body = response.body();
            if (body.length > policy.maximumBodyBytes()) {
                result = failure(request, TileFetchStatus.BODY_TOO_LARGE, "body-too-large",
                    "The tile response exceeded the size limit.", null);
            } else {
                DecodedTile decoded = classifier.decodeAndClassify(request.address(), response.contentType(), body);
                result = new TileFetchResult(request.address(), request.generation(), request.purpose(),
                    decoded.status(), decoded.image(), body, response.httpStatus(), response.contentType(),
                    elapsed, attempts, null, decoded.quality(), decoded.safeReasonCode(), decoded.safeMessage());
                if (result.usable()) {
                    try (ManagedTileCache.PreparedWrite prepared = request.cachePolicy().writes()
                            ? diskCache.prepareWrite(request, body, decoded.quality().sha256()) : null) {
                        beforePublication.run();
                        synchronized (publicationFence) {
                            TileFetchResult invalid = unavailable(flight);
                            if (invalid != null) return invalid;
                            if (prepared != null) prepared.commit();
                            memoryCache.put(cacheKey, result);
                            negatives.remove(cacheKey);
                        }
                    }
                }
            }
        } else {
            Instant retry = response.retryNotBefore();
            if (response.status() == TileFetchStatus.RATE_LIMITED || response.httpStatus() == 503 && retry != null)
                retry = providerRetryNotBefore().orElse(retry);
            result = new TileFetchResult(request.address(), request.generation(), request.purpose(), response.status(),
                null, null, response.httpStatus(), response.contentType(), elapsed, attempts, retry,
                TileQuality.unavailable(response.reasonCode()), response.reasonCode(), safeMessage(response.status()),
                response.confirmedSpatialAbsence());
        }
        synchronized (publicationFence) {
            TileFetchResult invalid = unavailable(flight);
            if (invalid != null) return invalid;
            rememberFailure(cacheKey, result);
        }
        return result;
    }

    /** Linearizes each remote attempt with newly observed provider pauses and flight ownership. */
    private TileFetchResult beginTransport(Flight flight) {
        synchronized (publicationFence) {
            TileFetchResult invalid = unavailable(flight);
            if (invalid != null) return invalid;
            if (!flight.request.deadline().isAfter(clock.instant())) {
                return failure(flight.request, TileFetchStatus.OFFLINE, "deadline",
                    "The tile acquisition deadline expired before transport started.", null);
            }
            TileFetchResult blocked = blockedResult(flight.request, flight.key.key());
            if (blocked != null) return blocked;
            if (flight.firstResponse != null && !hasRequiredSubscriber(flight, clock.instant()))
                return firstRequiredAttempt(flight);
            recordActivity(ActivityKind.TRANSPORT_STARTED, flight.request, null, -1, 0, 0);
            transportExecutions.incrementAndGet();
            return null;
        }
    }

    /** Requires the publication fence and retains the existing admission for the single deferred retry. */
    private boolean scheduleRequiredRetry(Flight flight, TransportResponse response, CredentialSnapshot credentials) {
        TileFetchStatus status = response.status();
        if (response.retryNotBefore() != null || (status != TileFetchStatus.HTTP_SERVER_ERROR
            && status != TileFetchStatus.NETWORK_ERROR && status != TileFetchStatus.CONNECT_TIMEOUT
            && status != TileFetchStatus.READ_TIMEOUT)) return false;
        Duration delay = policy.transientFailureTtl();
        Instant eligibleAt = clock.instant().plus(delay);
        if (!flight.request.deadline().isAfter(eligibleAt)
            || blockedResult(flight.request, flight.key.key()) != null
            || !hasRequiredSubscriber(flight, eligibleAt)) return false;
        flight.firstResponse = response;
        try {
            flight.scheduledRetry = scheduler.schedule(() -> queueRequiredRetry(flight, credentials),
                delay.toNanos(), TimeUnit.NANOSECONDS);
            return true;
        } catch (RejectedExecutionException closedScheduler) {
            return false;
        }
    }

    private static boolean hasRequiredSubscriber(Flight flight, Instant eligibility) {
        return flight.subscribers.values().stream().anyMatch(request -> request.purpose() == TilePurpose.ALIGNMENT_REQUIRED
            && request.deadline().isAfter(eligibility) && !request.cancellation().isCancelled());
    }

    private TileFetchResult firstRequiredAttempt(Flight flight) {
        TileRequest request = flight.request;
        TransportResponse response = flight.firstResponse;
        var result = new TileFetchResult(request.address(), request.generation(), request.purpose(), response.status(),
            null, null, response.httpStatus(), response.contentType(), response.elapsed(), 1, response.retryNotBefore(),
            TileQuality.unavailable(response.reasonCode()), response.reasonCode(), safeMessage(response.status()));
        rememberFailure(flight.key.key(), result);
        return result;
    }

    private void queueRequiredRetry(Flight flight, CredentialSnapshot credentials) {
        TileFetchResult refused;
        synchronized (publicationFence) {
            if (flight.terminal) return;
            flight.scheduledRetry = null;
            refused = unavailable(flight);
            if (refused == null && !hasRequiredSubscriber(flight, clock.instant()))
                refused = firstRequiredAttempt(flight);
            if (refused == null) {
                var retry = new PrioritizedTask(flight.priority, sequence.getAndIncrement(),
                    () -> runFlight(flight, credentials));
                flight.queuedTask = retry;
                try {
                    workers.execute(retry);
                } catch (RejectedExecutionException closedWorker) {
                    refused = failure(flight.request, TileFetchStatus.CANCELLED, "closed",
                        "Tile acquisition is closed.", null);
                }
            }
        }
        if (refused != null) finish(flight, refused);
    }

    private void recordProviderDeadline(TransportResponse response) {
        Instant retry = response.retryNotBefore();
        if (retry == null && response.status() == TileFetchStatus.RATE_LIMITED) {
            retry = clock.instant().plus(policy.rateLimitFallback());
        }
        if (retry != null && (response.httpStatus() == 429 || response.httpStatus() == 503
                || response.status() == TileFetchStatus.RATE_LIMITED)
            && (providerRetryNotBefore == null || retry.isAfter(providerRetryNotBefore))) {
            providerRetryNotBefore = retry;
        }
    }

    private TileFetchResult blockedResult(TileRequest request, CacheKey cacheKey) {
        if (authBlocked.containsKey(request.generation().value())) {
            retrySuppressed.incrementAndGet();
            return failure(request, TileFetchStatus.AUTH_FAILURE, "auth-circuit",
                "Managed tile authentication is blocked until settings change.", null);
        }
        Instant rate = providerRetryNotBefore().orElse(null);
        if (rate != null) {
            retrySuppressed.incrementAndGet();
            return failure(request, TileFetchStatus.RATE_LIMITED, "rate-circuit",
                "Managed tile requests are rate limited.", rate);
        }
        NegativeState negative = negatives.get(cacheKey);
        if (negative != null && negative.retryNotBefore().isAfter(clock.instant())) {
            negativeHits.incrementAndGet();
            retrySuppressed.incrementAndGet();
            return new TileFetchResult(request.address(), request.generation(), request.purpose(), negative.status(),
                null, null, negative.confirmedSpatialAbsence() ? 404 : -1, "", Duration.ZERO, 0,
                negative.retryNotBefore(), TileQuality.unavailable(negative.reasonCode()), negative.reasonCode(),
                safeMessage(negative.status()), negative.confirmedSpatialAbsence());
        }
        if (negative != null) {
            negatives.remove(cacheKey, negative);
        }
        return null;
    }

    private void rememberFailure(CacheKey key, TileFetchResult result) {
        if (result.usable() || result.status() == TileFetchStatus.CANCELLED
            || result.status() == TileFetchStatus.STALE_GENERATION) {
            return;
        }
        if (result.status() == TileFetchStatus.AUTH_FAILURE) {
            authBlocked.put(key.generation().value(), result.status());
            return;
        }
        if (result.status() == TileFetchStatus.RATE_LIMITED
            || (result.httpStatus() == 503 && result.retryNotBefore() != null)) return;
        Instant retry = clock.instant().plus(ttl(result.status()));
        if (negatives.size() >= policy.negativeCacheEntries()) {
            negatives.keys().asIterator().forEachRemaining(candidate -> {
                if (negatives.size() >= policy.negativeCacheEntries()) {
                    negatives.remove(candidate);
                }
            });
        }
        negatives.put(key, new NegativeState(result.status(), retry, result.safeReasonCode(), result.confirmedSpatialAbsence()));
    }

    private Duration ttl(TileFetchStatus status) {
        return switch (status) {
            case NO_TILE -> policy.noTileTtl();
            case CONTENT_TYPE_ERROR, BODY_TOO_LARGE, DECODE_ERROR, BAD_DIMENSIONS, PLACEHOLDER_SUSPECTED ->
                policy.contentFailureTtl();
            default -> policy.transientFailureTtl();
        };
    }

    private TileFetchResult failure(TileRequest request, TileFetchStatus status, String reason, String message,
        Instant retry) {
        return new TileFetchResult(request.address(), request.generation(), request.purpose(), status, null, null,
            -1, "", Duration.ZERO, 0, retry, TileQuality.unavailable(reason), reason, message);
    }

    private String safeMessage(TileFetchStatus status) {
        return switch (status) {
            case AUTH_FAILURE -> "Managed tile authentication failed; update access values.";
            case RATE_LIMITED -> "Managed tile requests are rate limited.";
            case NO_TILE -> "No managed tile exists at this coordinate.";
            case CONTENT_TYPE_ERROR, DECODE_ERROR, BAD_DIMENSIONS, PLACEHOLDER_SUSPECTED, BODY_TOO_LARGE ->
                "The managed tile response was not usable imagery.";
            case HTTP_SERVER_ERROR, NETWORK_ERROR, CONNECT_TIMEOUT, READ_TIMEOUT, OFFLINE ->
                "The managed tile source was temporarily unavailable.";
            default -> "The managed tile request failed.";
        };
    }

    private record CacheKey(ManagedTileGeneration generation, ManagedTileAddress address) { }
    private static final class Flight {
        final FlightKey key;
        final TileRequest request;
        final CompletableFuture<TileFetchResult> result = new CompletableFuture<>();
        final Map<CompletableFuture<TileFetchResult>, TileRequest> subscribers = new java.util.IdentityHashMap<>();
        int priority;
        PrioritizedTask queuedTask;
        ScheduledFuture<?> scheduledRetry;
        TransportResponse firstResponse;
        boolean accepting = true, started, terminal, admitted;
        Flight(FlightKey key, TileRequest source) {
            this.key = key;
            priority = source.purpose().priority();
            request = new TileRequest(source.address(), source.generation(), source.purpose(), source.cachePolicy(),
                source.deadline(), new CancellationToken());
        }
    }

    private record FlightKey(CacheKey key, TileCachePolicy policy) { }
    private record NegativeState(TileFetchStatus status, Instant retryNotBefore, String reasonCode,
        boolean confirmedSpatialAbsence) { }
    private record ResultSummary(ManagedTileGeneration generation, TilePurpose purpose, ManagedTileAddress address,
        TileFetchStatus status, int httpStatus, String sanitizedContentType, long responseBytes, int attemptCount,
        Duration elapsed, String safeReasonCode) { }

    private record PrioritizedTask(int priority, long sequence, Runnable delegate)
        implements Runnable, Comparable<PrioritizedTask> {
        @Override public void run() { delegate.run(); }
        @Override public int compareTo(PrioritizedTask other) {
            int byPriority = Integer.compare(priority, other.priority);
            return byPriority != 0 ? byPriority : Long.compare(sequence, other.sequence);
        }
    }

    private static final class MemoryCache {
        private final long maximumBytes;
        private final LinkedHashMap<CacheKey, TileFetchResult> entries = new LinkedHashMap<>(16, 0.75f, true);
        private long bytes;

        MemoryCache(long maximumBytes) { this.maximumBytes = maximumBytes; }
        synchronized TileFetchResult get(CacheKey key) { return entries.get(key); }
        synchronized void put(CacheKey key, TileFetchResult value) {
            TileFetchResult previous = entries.put(key, value);
            if (previous != null) bytes -= estimate(previous);
            bytes += estimate(value);
            var iterator = entries.entrySet().iterator();
            while (bytes > maximumBytes && iterator.hasNext()) {
                Map.Entry<CacheKey, TileFetchResult> eldest = iterator.next();
                bytes -= estimate(eldest.getValue());
                iterator.remove();
            }
        }
        synchronized void clear() { entries.clear(); bytes = 0L; }
        private long estimate(TileFetchResult value) {
            long image = value.image() == null ? 0L
                : (long) value.image().getWidth() * value.image().getHeight() * Integer.BYTES;
            return image + value.responseBytes();
        }
    }
}
