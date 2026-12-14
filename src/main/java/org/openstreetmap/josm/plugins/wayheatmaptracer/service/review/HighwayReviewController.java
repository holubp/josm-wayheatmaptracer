package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Area;
import java.awt.geom.PathIterator;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.SupportedPortion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.PreparationInput;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.PreparationSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.State;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.ViewportPriority;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;

/**
 * Owns manual requests, published review evidence and status actions. Invoke public actions on one
 * owner thread. Callbacks are posted to that same thread by the supplied owner executor, which must
 * enqueue work even when invoked by the owner. The separate worker executor handles capture, analysis,
 * and store opening. The host owns both executors and the preparation service.
 */
public final class HighwayReviewController implements AutoCloseable {
    /**
     * Layer identity, exact footprint and required addresses from the host. The monotonic OSM
     * revision belongs to the host and advances on relevant edits and Undo. It is independent of
     * the detached snapshot's content digest. The host supplies updates on the owner thread.
     * The production constructor uses the active OsmDataLayer instance as the layer identity.
     */
    public record Context(Object layerKey, Optional<ScanSource> source, Footprint downloaded, long osmRevision,
                          ReviewScanOptions options, Set<ManagedTileAddress> requiredAddresses,
                          ReviewScanSnapshot.OsmProvenance provenance) {
        public Context {
            Objects.requireNonNull(layerKey);
            Objects.requireNonNull(source);
            Objects.requireNonNull(downloaded);
            Objects.requireNonNull(options);
            Objects.requireNonNull(provenance);
            requiredAddresses = Set.copyOf(requiredAddresses);
        }
    }

    public enum ScanState { IDLE, SCANNING, COMPLETE, PARTIAL, NO_LOCAL_IMAGERY, CANCELLED, FAILED }
    public enum Failure {
        NONE, CONTEXT_CHANGED, CHANGED_IMAGERY, UNSUPPORTED_COORDINATES, CAPACITY, SNAPSHOT_FAILED,
        DETECTION_FAILED, WORKER_UNAVAILABLE, STATUS_STORE, STALE_RESET
    }
    public enum ResetScope { DOWNLOADED_AREA, ALL }

    /** Opaque geographic row identity, stable across filters and refreshes with the same footprint. */
    public record AreaKey(String value) { }

    /** Assessed centreline geometry clipped to the row, retaining its original classification. */
    public record DisplayPortion(Reason reason, List<GeographicPoint> points, Optional<ReviewArea.RoadComparison> comparison) {
        public DisplayPortion(Reason reason, List<GeographicPoint> points) {
            this(reason, points, Optional.empty());
        }
        public DisplayPortion { points = List.copyOf(points); Objects.requireNonNull(comparison); }
    }

    /** Exact geographic footprint and each reason's geometry, including saved areas with no current trace. */
    public record Row(AreaKey key, FeatureScope scope, ReviewStatus status, Footprint footprint,
                      Set<Reason> reasons, List<DisplayPortion> portions) {
        public Row {
            reasons = Set.copyOf(reasons);
            portions = List.copyOf(portions);
        }
    }

    public record Actions(boolean canPrepare, boolean canScan, boolean canCancelScan,
                          boolean canMarkSelected, boolean canClearDownloaded, boolean canClearAll) { }

    /** Current view. An empty scan footprint indicates that no result has been published. */
    public record View(Optional<ReviewSourceCapabilities> capabilities, ScanState scanState, Failure failure,
                       State preparationState, ReviewTilePreparation.Reason preparationReason,
                       Footprint downloaded, Footprint preparationCovered, Footprint preparationUncovered,
                       Footprint scanFootprint, Footprint scanUncovered, Map<Coverage, Footprint> coverage,
                       boolean stale, List<Row> rows, List<Row> savedAreas, Optional<Row> selectedArea,
                       Actions actions, List<Row> selectedRows, boolean inViewOnly, int totalFindings,
                       boolean canShowAllLocations) {
        public View(Optional<ReviewSourceCapabilities> capabilities, ScanState scanState, Failure failure,
                    State preparationState, ReviewTilePreparation.Reason preparationReason,
                    Footprint downloaded, Footprint preparationCovered, Footprint preparationUncovered,
                    Footprint scanFootprint, Footprint scanUncovered, Map<Coverage, Footprint> coverage,
                    boolean stale, List<Row> rows, List<Row> savedAreas, Optional<Row> selectedArea, Actions actions) {
            this(capabilities, scanState, failure, preparationState, preparationReason, downloaded,
                    preparationCovered, preparationUncovered, scanFootprint, scanUncovered, coverage,
                    stale, rows, savedAreas, selectedArea, actions, selectedArea.stream().toList());
        }
        public View(Optional<ReviewSourceCapabilities> capabilities, ScanState scanState, Failure failure,
                    State preparationState, ReviewTilePreparation.Reason preparationReason,
                    Footprint downloaded, Footprint preparationCovered, Footprint preparationUncovered,
                    Footprint scanFootprint, Footprint scanUncovered, Map<Coverage, Footprint> coverage,
                    boolean stale, List<Row> rows, List<Row> savedAreas, Optional<Row> selectedArea,
                    Actions actions, List<Row> selectedRows) {
            this(capabilities, scanState, failure, preparationState, preparationReason, downloaded,
                    preparationCovered, preparationUncovered, scanFootprint, scanUncovered, coverage,
                    stale, rows, savedAreas, selectedArea, actions, selectedRows, false, rows.size(), false);
        }
        public View {
            coverage = Map.copyOf(coverage);
            rows = List.copyOf(rows);
            savedAreas = List.copyOf(savedAreas);
            selectedRows = List.copyOf(selectedRows);
        }
    }

    /** A one-use confirmation against a held store revision and geographic scope. */
    public static final class ResetConfirmation {
        private final ResetScope scope;
        private final long layerFootprintVersion;
        private final ReviewAreaStore.ResetPreview preview;

        private ResetConfirmation(ResetScope scope, long layerFootprintVersion, ReviewAreaStore.ResetPreview preview) {
            this.scope = scope;
            this.layerFootprintVersion = layerFootprintVersion;
            this.preview = preview;
        }

        public ResetScope scope() { return scope; }
        public int affectedCount() { return preview.affectedCount(); }
        public Optional<Footprint> footprint() { return preview.footprint(); }
    }

    public interface Preparation {
        PreparationSnapshot snapshot();
        AutoCloseable subscribe(Consumer<PreparationSnapshot> listener);
        void start(PreparationInput input);
        void viewportChanged(ViewportPriority viewport);
        void cancel();
    }

    /** Opens a store off the owner thread. With allowCreation false, only an existing store may be opened. */
    @FunctionalInterface
    public interface StoreAccess {
        Optional<ReviewAreaStore> open(boolean allowCreation) throws IOException;
    }

    @FunctionalInterface
    public interface Snapshotter {
        ReviewScanInput capture(Context context, PreparedRasterReader reader, CancellationToken token);
    }

    @FunctionalInterface
    public interface Detector {
        ReviewScanResult detect(ReviewScanInput input, PreparedRasterReader reader, CancellationToken token,
                                IntConsumer progress);

        default ReviewScanResult detect(ReviewScanInput input, PreparedRasterReader reader, CancellationToken token,
                IntConsumer progress, ReviewScanEvidence evidence) {
            return detect(input, reader, token, progress);
        }
    }

    private static Detector liveDetector() {
        var implementation = new HighwayGapDetector();
        return new Detector() {
            @Override public ReviewScanResult detect(ReviewScanInput input, PreparedRasterReader reader,
                    CancellationToken token, IntConsumer progress) {
                return implementation.detect(input, reader, token, progress);
            }

            @Override public ReviewScanResult detect(ReviewScanInput input, PreparedRasterReader reader,
                    CancellationToken token, IntConsumer progress, ReviewScanEvidence evidence) {
                return implementation.detect(input, reader, token, progress, evidence::ridge);
            }
        };
    }

    private static final Footprint EMPTY = new Footprint(new Area());
    private static final double INTERSECTION_EPSILON = 1e-11;

    private final Preparation preparation;
    private final ReviewSourceCapabilities.Resolver capabilityResolver;
    private final PreparedRasterReader reader;
    private final Snapshotter snapshotter;
    private final Detector detector;
    private final StoreAccess stores;
    private final Executor worker;
    private final Executor presentationWorker;
    private final Executor owner;
    private final Consumer<View> listener;
    private IntConsumer progressListener = percent -> { };
    private Executor progressOwner;
    private final AutoCloseable preparationSubscription;

    private Context context;
    private boolean live;
    private ReviewAreaStore.View sessionDecisions = ReviewAreaStore.emptyDecisions();
    private ReviewSourceCapabilities capabilities;
    private ReviewAreaStore store;
    private CancellationToken storeOpening;
    private Boolean storeCheckedWithCreation;
    private volatile boolean closed;
    private boolean stale;
    private long layerFootprintVersion;
    private long minimumPreparationRun;
    private PreparationSnapshot preparationView;
    private boolean preparationError;
    private Attempt current;
    private Published published;
    private Published pendingPublication;
    private ScanState scanState = ScanState.IDLE;
    private Failure failure = Failure.NONE;
    private Failure scopeFailure = Failure.NONE;
    private Optional<ReviewStatus> filter = Optional.of(ReviewStatus.TO_REVIEW);
    private Optional<Reason> reasonFilter = Optional.empty();
    private boolean inViewOnly;
    private ReviewFindingViewport findingViewport;
    private FilteredRows filteredRows;
    private final Map<Row, ReviewFindingViewport.RowGeometry> viewportGeometry = new IdentityHashMap<>();
    private AreaKey selection;
    private List<AreaKey> selectionKeys = List.of();
    private ResetConfirmation heldReset;
    private Rows rows = new Rows(List.of(), List.of());
    private RowsInput renderedRows;
    private RowsInput computingRows;
    private RowsInput failedRows;
    private PreparedMasks preparedMasks;
    private PreparationSnapshot computingMasks;
    private PreparationSnapshot failedMasks;
    private volatile View view;

    public HighwayReviewController(ReviewTilePreparation preparation, ReviewSourceCapabilities.Resolver resolver,
            PreparedRasterReader reader, StoreAccess stores, Executor worker, Executor owner, Consumer<View> listener) {
        this(bridge(preparation), resolver, reader,
                (context, sourceReader, token) -> ReviewScanSnapshot.capture((OsmDataLayer) context.layerKey(),
                        context.source().orElseThrow(), context.options(), sourceReader, token, context.provenance(),
                        HighwayGapDetector.comparisonSupport(context.options())),
                liveDetector(), stores, worker, owner, listener);
    }

    public HighwayReviewController(Preparation preparation, ReviewSourceCapabilities.Resolver resolver,
            PreparedRasterReader reader, Snapshotter snapshotter, Detector detector, StoreAccess stores,
            Executor worker, Executor owner, Consumer<View> listener) {
        this(preparation, resolver, reader, snapshotter, detector, stores, worker, worker, owner, listener);
    }

    HighwayReviewController(Preparation preparation, ReviewSourceCapabilities.Resolver resolver,
            PreparedRasterReader reader, Snapshotter snapshotter, Detector detector, StoreAccess stores,
            Executor worker, Executor presentationWorker, Executor owner, Consumer<View> listener) {
        this.preparation = Objects.requireNonNull(preparation);
        this.capabilityResolver = Objects.requireNonNull(resolver);
        this.reader = Objects.requireNonNull(reader);
        this.snapshotter = Objects.requireNonNull(snapshotter);
        this.detector = Objects.requireNonNull(detector);
        this.stores = Objects.requireNonNull(stores);
        this.worker = Objects.requireNonNull(worker);
        this.presentationWorker = Objects.requireNonNull(presentationWorker);
        this.owner = Objects.requireNonNull(owner);
        this.progressOwner = this.owner;
        this.listener = Objects.requireNonNull(listener);
        view = composeView();
        preparationSubscription = preparation.subscribe(ignored -> post(this::onPreparationChanged));
    }

    private static Preparation bridge(ReviewTilePreparation preparation) {
        Objects.requireNonNull(preparation);
        return new Preparation() {
            @Override public PreparationSnapshot snapshot() { return preparation.snapshot(); }
            @Override public AutoCloseable subscribe(Consumer<PreparationSnapshot> callback) {
                return preparation.subscribe(callback);
            }
            @Override public void start(PreparationInput input) { preparation.start(input); }
            @Override public void viewportChanged(ViewportPriority viewport) { preparation.viewportChanged(viewport); }
            @Override public void cancel() { preparation.cancel(); }
        };
    }

    public View view() { return view; }

    /** Frozen owner of the displayed findings, independent of any replacement attempt. */
    public Optional<Context> retainedLiveReview() {
        return live && !closed && !stale && published != null ? Optional.of(published.context()) : Optional.empty();
    }

    private boolean hasReviewableScan() {
        return !closed && current == null && !stale && published != null
                && (live || scanState == ScanState.COMPLETE || scanState == ScanState.PARTIAL);
    }

    public Optional<String> findingReport(AreaKey key) {
        return findingReport(key, false);
    }

    /** The host can keep a completed scan interactive while its current source differs. */
    public Optional<String> findingReport(AreaKey key, boolean retainedSourceChanged) {
        if (closed || current != null || published == null || view.selectedRows().size() != 1) return Optional.empty();
        Row selected = view.selectedRows().get(0);
        if (!selected.key().equals(key) || selected.portions().isEmpty()) return Optional.empty();
        return Optional.of(ReviewFindingReport.format(selected, published.context(), published.state(),
                stale || retainedSourceChanged, published.attempt().identity()));
    }

    public String explainAt(double lon, double lat) {
        if (!hasReviewableScan())
            return "Scan this view first to inspect the result.";
        return published.result().explain(lon, lat, published.context().options());
    }

    /** Progress does not republish selection, coverage or map overlays. */
    public void setProgressListener(Executor displayQueue, IntConsumer listener) {
        progressOwner = Objects.requireNonNull(displayQueue);
        progressListener = Objects.requireNonNull(listener);
    }

    /** A null context represents no active editable layer. */
    public void setContext(Context next) {
        setContext(next, false, false);
    }

    /** Updates native layer ownership without authorizing analysis from a preferred source. */
    public void setLiveContext(Context next) {
        setContext(next, true, false);
    }

    private void setContext(Context next, boolean liveMode, boolean startingScan) {
        if (closed) return;
        if (live != liveMode || liveMode && (context != null && (next == null
                || !sameLayerSource(context, next)))) {
            published = null;
            setSelection(List.of(), null);
            stale = false;
            heldReset = null;
            if (current == null) stopScan(ScanState.IDLE, Failure.NONE);
            else stopScan(ScanState.CANCELLED, Failure.CONTEXT_CHANGED);
        }
        live = liveMode;
        ReviewSourceCapabilities nextCapabilities = next == null ? null : next.source()
                .map(source -> live ? ReviewSourceCapabilities.displayedManagedImagery() : capabilityResolver.resolve(source))
                .orElse(null);
        boolean sameCapabilities = Objects.equals(capabilities, nextCapabilities);
        boolean samePreparedArea = samePreparationContext(context, next) && sameCapabilities;
        boolean sameContext = samePreparedArea && (context == null || context.osmRevision() == next.osmRevision()
                && context.options().equals(next.options()) && context.provenance() == next.provenance());
        if (!sameLayerFootprint(context, next)) {
            layerFootprintVersion++;
            heldReset = null;
        }
        if (context != null && (next == null || !sameLayerSource(context, next))) setSelection(List.of(), null);
        context = next;
        capabilities = nextCapabilities;
        if (!sameContext) {
            if (current != null) stopScan(ScanState.CANCELLED, Failure.CONTEXT_CHANGED);
            // A replacement may cover a different viewport or newer edits. Keep the last
            // publication available until replacement succeeds. Source changes and
            // revoked coverage have already dropped the old publication.
            if (published != null && (!startingScan || !published.context().options().equals(next.options()))) {
                stale = true;
            }
        }
        if (!samePreparedArea) {
            scopeFailure = Failure.NONE;
            preparationView = null;
            preparationError = false;
            minimumPreparationRun = preparation.snapshot().runId() + 1;
            preparation.cancel();
        }
        if (live) {
            if (storeOpening != null) {
                storeOpening.cancel();
                storeOpening = null;
                storeCheckedWithCreation = null;
            }
        } else ensureStore();
        emit();
    }

    /** Reports a failure to bind the current scope's addresses while retaining its known download footprint. */
    public void scopeUnavailable(Failure reason) {
        if (reason != Failure.NONE && reason != Failure.CAPACITY && reason != Failure.UNSUPPORTED_COORDINATES
                && reason != Failure.SNAPSHOT_FAILED) throw new IllegalArgumentException("Invalid scope failure");
        if (closed || context == null || reason != Failure.NONE && !context.requiredAddresses().isEmpty()) return;
        if (scopeFailure == reason) return;
        scopeFailure = reason;
        emit();
    }

    public void prepare(ViewportPriority viewport) {
        if (closed || !view.actions().canPrepare()) return;
        Objects.requireNonNull(viewport);
        try {
            preparation.start(preparationInput(context, viewport));
            preparationError = false;
            refreshPreparation();
        } catch (IllegalArgumentException | IllegalStateException exception) {
            preparationError = true;
        }
        emit();
    }

    public void viewportChanged(ViewportPriority viewport) {
        if (!closed && preparationView != null && preparationView.state().active()) preparation.viewportChanged(viewport);
    }

    /** Cancels acquisition independently of any scan in progress. */
    public void cancelPreparation() {
        if (closed || preparationView == null || !preparationView.state().active()) return;
        preparation.cancel();
        onPreparationChanged();
    }

    public void requestScan() {
        if (closed || !scanPermitted()) return;
        stopScan(ScanState.IDLE, Failure.NONE);
        current = new Attempt(context, new CancellationToken(), reader.openScan(context.source().orElseThrow()), null,
                java.util.UUID.randomUUID().toString());
        startScan(current);
    }

    /** Starts analysis of the originals bound to this click under two owner-thread guards.
     * The publication guard checks the revision while the lease and a nonblocking dataset read lock are held.
     * It must not acquire source locks.
     */
    public void requestLiveScan(Context clicked, ReviewRasterRegistration registration, Snapshotter capture,
            BooleanSupplier stillCurrent, BooleanSupplier publicationCurrent, DataSet dataset) {
        requestLiveScan(clicked, registration, capture, stillCurrent, publicationCurrent, dataset, null);
    }

    /** Starts a live scan and, when supplied, writes evidence to the recording's private scan directory. */
    public void requestLiveScan(Context clicked, ReviewRasterRegistration registration, Snapshotter capture,
            BooleanSupplier stillCurrent, BooleanSupplier publicationCurrent, DataSet dataset,
            ReviewScanEvidence.Recording recording) {
        var recordingAttempt = recording == null ? null : new RecordingAttempt(recording);
        if (closed) {
            if (recordingAttempt != null) recordingAttempt.resolve(ScanState.CANCELLED, Failure.NONE, false);
            return;
        }
        var liveInput = new LiveInput(registration, capture, stillCurrent, publicationCurrent, dataset, recordingAttempt);
        try {
            setContext(clicked, true, true);
            stopScan(ScanState.IDLE, Failure.NONE);
            if (recordingAttempt != null) recordingAttempt.phase("opening-local-raster-lease");
            current = new Attempt(clicked, new CancellationToken(), reader.openScan(clicked.source().orElseThrow()), liveInput,
                    java.util.UUID.randomUUID().toString());
            if (recordingAttempt != null) recordingAttempt.scanIdentity(current.identity());
            startScan(current);
        } catch (RuntimeException unavailable) {
            if (recordingAttempt != null) recordingAttempt.problem("accepting-scan", unavailable);
            stopScan(ScanState.FAILED, Failure.SNAPSHOT_FAILED);
            if (recordingAttempt != null) recordingAttempt.resolve(ScanState.FAILED, Failure.SNAPSHOT_FAILED, false);
            emit();
        }
    }

    public void cancelScan() {
        if (closed || current == null) return;
        stopScan(ScanState.CANCELLED, Failure.NONE);
        emit();
    }

    private void onPreparationChanged() {
        if (closed) return;
        refreshPreparation();
        emit();
    }

    private void refreshPreparation() {
        PreparationSnapshot latest = preparation.snapshot();
        if (latest.runId() < minimumPreparationRun || latest.input().filter(this::matchesPreparation).isEmpty()) return;
        preparationView = latest;
    }

    private boolean matchesPreparation(PreparationInput input) {
        return context != null && sameLayer(context.layerKey(), input.layerKey())
                && context.source().filter(input.source()::equals).isPresent()
                && sameFootprint(context.downloaded(), input.downloaded())
                && context.requiredAddresses().equals(input.eligibleAddresses());
    }

    private PreparationInput preparationInput(Context value, ViewportPriority viewport) {
        return new PreparationInput(value.layerKey(), value.downloaded(), value.source().orElseThrow(),
                value.requiredAddresses(), ReviewTilePreparation.AcquisitionPermission.ALLOWED, viewport,
                ReviewTilePreparation.Limits.defaults());
    }

    private void startScan(Attempt attempt) {
        scanState = ScanState.SCANNING;
        emit();
        progressListener.accept(0);
        if (attempt.recording() != null) attempt.recording().phase("scan-queued");
        try {
            worker.execute(() -> {
                boolean queued = false;
                try {
                    if (attempt.token().isCancelled()) return;
                    Outcome outcome = runWithEvidence(attempt);
                    queued = post(() -> finishScan(attempt, outcome));
                } finally {
                    if (!queued) attempt.lease().close();
                }
            });
        } catch (RejectedExecutionException exception) {
            if (attempt.recording() != null) attempt.recording().problem("queueing-scan", exception);
            finishScan(attempt, Outcome.failed(Failure.WORKER_UNAVAILABLE));
        }
    }

    /** Clears scan authority after replacement OSM verification intersects the assessed scan scope. */
    public void invalidateLiveCoverage(Footprint replaced) {
        if (closed || !live || published == null || !intersects(replaced.area(), published.footprint())) return;
        published = null;
        setSelection(List.of(), null);
        heldReset = null;
        stale = true;
        emit();
    }

    private Outcome runWithEvidence(Attempt attempt) {
        var recording = attempt.recording();
        if (recording == null) return runScan(attempt, null);
        if (!recording.begin()) return Outcome.cancelled();
        recording.phase("worker-started");
        ReviewScanEvidence evidence = null;
        try {
            evidence = new ReviewScanEvidence(recording.target.directory(), attempt.token());
        } catch (IOException | RuntimeException unavailable) {
            recording.problem("opening-evidence", unavailable);
        }
        try {
            Outcome outcome = runScan(attempt, evidence);
            if (evidence != null) evidence.summary(attempt.live().registration(), attempt.context().downloaded(),
                    outcome.state(), outcome.failure());
            return outcome;
        } finally {
            if (evidence != null) {
                evidence.close();
                if (evidence.problem() != null) recording.problem("writing-evidence", evidence.problem());
            }
            recording.phase("worker-stopped");
            recording.workerStopped(evidence != null && evidence.written());
        }
    }

    private Outcome runScan(Attempt attempt, ReviewScanEvidence evidence) {
        Context frozen = attempt.context();
        ScanSource source = frozen.source().orElseThrow();
        PreparedRasterReader inputReader = attempt.lease();
        var recording = attempt.recording();
        ReviewScanInput input;
        if (recording != null) recording.phase("capturing-input");
        try {
            var capture = attempt.live() == null ? snapshotter : attempt.live().snapshotter();
            input = capture.capture(frozen, evidence == null ? inputReader : evidence.observe(inputReader), attempt.token());
            if (recording != null) recording.phase(input.tileManifest().isEmpty() ? "no-identified-tiles" : "tiles-identified");
            if (evidence != null) evidence.input(input);
            if (!input.source().equals(source) || !input.options().equals(frozen.options())
                    || attempt.live() == null && (!input.eligibleAddresses().equals(frozen.requiredAddresses())
                    || !sameFootprint(input.downloaded(), frozen.downloaded()))) return Outcome.failed(Failure.CONTEXT_CHANGED);
            for (var entry : input.tileManifest().entrySet()) {
                if (!input.eligibleAddresses().contains(entry.getKey()) || !source.equals(entry.getValue().source())
                        || !entry.getKey().equals(entry.getValue().address())) return Outcome.failed(Failure.CHANGED_IMAGERY);
            }
        } catch (CancellationException exception) {
            return Outcome.cancelled();
        } catch (ReviewScanSnapshot.CapacityException exception) {
            if (recording != null) recording.problem("capturing-input", exception);
            return Outcome.failed(Failure.CAPACITY);
        } catch (ReviewScanSnapshot.CoordinateSupportException exception) {
            if (recording != null) recording.problem("capturing-input", exception);
            return Outcome.failed(Failure.UNSUPPORTED_COORDINATES);
        } catch (RuntimeException exception) {
            if (recording != null) recording.problem("capturing-input", exception);
            return Outcome.failed(Failure.SNAPSHOT_FAILED);
        }
        if (attempt.live() == null && input.tileManifest().isEmpty()) {
            return new Outcome(ScanState.NO_LOCAL_IMAGERY, Failure.NONE, null, null);
        }
        if (recording != null) recording.phase("detector-started");
        try {
            IntConsumer report = percent -> {
                if (recording != null) recording.progress(percent);
                if (evidence != null) evidence.progress(percent);
                progressOwner.execute(() -> {
                    if (!closed && current == attempt && !attempt.token().isCancelled()) progressListener.accept(percent);
                });
            };
            var result = evidence == null ? detector.detect(input, inputReader, attempt.token(), report)
                    : detector.detect(input, inputReader, attempt.token(), report, evidence);
            if (recording != null) recording.phase("detector-completed");
            if (evidence != null) evidence.nativeResult(result);
            if (result.coverage().containsKey(Coverage.CHANGED_IMAGERY)) return Outcome.failed(Failure.CHANGED_IMAGERY);
            Footprint assessed = result.coverage().get(Coverage.ASSESSED);
            boolean hasAssessedGround = assessed != null && !assessed.area().isEmpty();
            boolean capacityLimited = result.coverage().containsKey(Coverage.CAPACITY);
            if (capacityLimited && !hasAssessedGround) return Outcome.failed(Failure.CAPACITY);
            if (attempt.live() != null) {
                var registration = attempt.live().registration();
                var footprint = new Footprint(registration.toMap(input.downloaded().area()));
                boolean partial = capacityLimited || !hasAssessedGround
                        || List.of(Coverage.UNKNOWN_IMAGERY, Coverage.UNKNOWN_OSM, Coverage.UNKNOWN_COMPARISON_SUPPORT)
                            .stream().map(result.coverage()::get).anyMatch(mask -> mask != null && !mask.area().isEmpty());
                ScanState state = footprint.area().isEmpty() ? ScanState.PARTIAL : input.tileManifest().isEmpty()
                        ? ScanState.NO_LOCAL_IMAGERY : partial ? ScanState.PARTIAL : ScanState.COMPLETE;
                var mapped = registration.toMap(result);
                if (evidence != null) evidence.mapResult(mapped, source.scope());
                return new Outcome(state, Failure.NONE, footprint, mapped);
            }
            boolean partial = capacityLimited || !input.tileManifest().keySet().equals(input.eligibleAddresses());
            return new Outcome(partial ? ScanState.PARTIAL : ScanState.COMPLETE,
                    Failure.NONE, input.downloaded(), result);
        } catch (CancellationException exception) {
            return Outcome.cancelled();
        } catch (RuntimeException exception) {
            if (recording != null) recording.problem("detecting-and-registering", exception);
            return Outcome.failed(Failure.DETECTION_FAILED);
        }
    }

    private void finishScan(Attempt attempt, Outcome outcome) {
        if (closed || current != attempt || attempt.token().isCancelled()) {
            attempt.lease().close();
            return;
        }
        if (attempt.recording() != null) attempt.recording().phase("owner-received-scan");
        if (!validateLiveAttempt(attempt)) {
            emit();
            return;
        }
        if (outcome.state() == ScanState.NO_LOCAL_IMAGERY && outcome.result() == null) {
            boolean installed = attempt.lease().publishIfCurrent(() -> {
                current = null;
                scanState = ScanState.NO_LOCAL_IMAGERY;
                failure = Failure.NONE;
                if (published != null) stale = true;
            });
            attempt.lease().close();
            if (!installed) {
                stopScan(ScanState.FAILED, Failure.CHANGED_IMAGERY);
                forgetChangedImagery();
            }
            emit();
            return;
        }
        if (outcome.result() == null) {
            attempt.lease().close();
            current = null;
            scanState = outcome.state();
            failure = outcome.failure();
            finishRecording(attempt, scanState, failure, false);
        }
        if (failure == Failure.CHANGED_IMAGERY) forgetChangedImagery();
        if (outcome.result() != null)
            pendingPublication = new Published(attempt, outcome.footprint(), outcome.result(), outcome.state());
        emit();
    }

    private boolean validateLiveAttempt(Attempt attempt) {
        if (attempt.live() == null) return true;
        try {
            if (attempt.live().stillCurrent().getAsBoolean()) return true;
        } catch (RuntimeException unavailable) {
            if (attempt.recording() != null) attempt.recording().problem("validating-scan", unavailable);
            stopScan(ScanState.FAILED, Failure.SNAPSHOT_FAILED);
            return false;
        }
        // Only the replacement lost its revision. Source and coverage changes invalidate
        // the prior publication separately through setLiveContext and invalidateLiveCoverage.
        stopScan(ScanState.CANCELLED, Failure.CONTEXT_CHANGED);
        return false;
    }

    private void forgetChangedImagery() {
        if (published != null) stale = true;
    }

    private void stopScan(ScanState next, Failure reason) {
        var stopped = current;
        if (stopped != null) {
            stopped.lease().close();
            stopped.token().cancel();
        }
        current = null;
        pendingPublication = null;
        scanState = next;
        failure = reason;
        if (stopped != null) finishRecording(stopped, next == ScanState.IDLE ? ScanState.CANCELLED : next,
                next == ScanState.IDLE ? Failure.CONTEXT_CHANGED : reason, false);
    }

    private void finishRecording(Attempt attempt, ScanState state, Failure reason, boolean committed) {
        var recording = attempt.recording();
        if (recording != null) recording.resolve(state, reason, committed);
    }

    public void setFilter(Optional<ReviewStatus> value) {
        if (closed) return;
        filter = Objects.requireNonNull(value);
        emit();
    }

    public void setReasonFilter(Optional<Reason> value) {
        if (closed) return;
        reasonFilter = Objects.requireNonNull(value);
        emit();
    }

    /** Changes presentation only. A null viewport is unavailable and cannot match any row. */
    public void setInViewOnly(boolean enabled, ReviewFindingViewport viewport) {
        if (closed) return;
        inViewOnly = enabled;
        findingViewport = enabled ? viewport : null;
        emit();
    }

    public void setFindingViewport(ReviewFindingViewport viewport) {
        if (closed || !inViewOnly || Objects.equals(findingViewport, viewport)) return;
        findingViewport = viewport;
        View updated = composeView();
        if (!updated.equals(view)) {
            view = updated;
            listener.accept(view);
        }
    }

    public void select(AreaKey key) {
        if (closed) return;
        if (key == null || (!live || !stale) && view.rows().stream().anyMatch(row -> row.key().equals(key))) {
            setSelection(key == null ? List.of() : List.of(key), key);
            emit();
        }
    }

    /** A list gesture addresses one set of currently visible rows. An empty set clears it. */
    public void selectAreas(List<AreaKey> keys, AreaKey lead) {
        if (closed) return;
        var requested = keys.stream().distinct().toList();
        if (requested.isEmpty() || (!stale || !live && requested.size() == 1) && view.rows().stream()
                .map(Row::key).collect(java.util.stream.Collectors.toSet()).containsAll(requested)) {
            setSelection(requested, lead);
        }
        emit();
    }

    private void setSelection(List<AreaKey> keys, AreaKey lead) {
        selectionKeys = keys;
        selection = keys.isEmpty() ? null : lead != null && keys.contains(lead) ? lead : keys.get(0);
    }

    public void navigate(int direction) {
        if (closed || direction == 0 || live && stale || view.rows().isEmpty()) return;
        List<Row> rows = view.rows();
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).key().equals(selection)) {
                select(rows.get(Math.floorMod(i + Integer.signum(direction), rows.size())).key());
                return;
            }
        }
        select((direction > 0 ? rows.get(0) : rows.get(rows.size() - 1)).key());
    }

    public void markSelected(ReviewStatus status) {
        Objects.requireNonNull(status);
        if (closed || !view.actions().canMarkSelected()) return;
        Row selected = view.selectedArea().orElseThrow();
        if (live) {
            sessionDecisions = ReviewAreaStore.replaceDecision(sessionDecisions, selected.scope(), selected.footprint(), status);
            finishStatusChange(null, false);
        } else store.mark(selected.scope(), selected.footprint(), status).whenComplete((ignored, error) ->
                post(() -> finishStatusChange(error, false)));
    }

    public Optional<ResetConfirmation> previewReset(ResetScope scope) {
        Objects.requireNonNull(scope);
        var decisions = statusView();
        if (closed || decisions == null || scope == ResetScope.DOWNLOADED_AREA && !hasFootprint()) return Optional.empty();
        var footprint = scope == ResetScope.ALL ? Optional.<Footprint>empty() : Optional.of(context.downloaded());
        var preview = live ? ReviewAreaStore.previewClear(null, decisions, footprint) : store.previewClear(footprint);
        if (preview.affectedCount() == 0) return Optional.empty();
        heldReset = new ResetConfirmation(scope, layerFootprintVersion, preview);
        return Optional.of(heldReset);
    }

    public void confirmReset(ResetConfirmation value) {
        var decisions = statusView();
        if (closed || decisions == null || value == null) return;
        boolean valid = heldReset == value && value.layerFootprintVersion == layerFootprintVersion
                && value.preview.revision() == decisions.revision();
        heldReset = null;
        if (!valid) {
            finishStatusChange(null, true);
            return;
        }
        if (live) {
            sessionDecisions = ReviewAreaStore.clearDecisions(decisions, value.footprint());
            finishStatusChange(null, false);
        } else store.confirmClear(value.preview).whenComplete((result, error) -> post(() -> finishStatusChange(error,
                result != null && result.disposition() == ReviewAreaStore.ClearDisposition.STALE)));
    }

    private void finishStatusChange(Throwable error, boolean staleReset) {
        if (closed) return;
        if (error != null) failure = Failure.STATUS_STORE;
        else if (staleReset) failure = Failure.STALE_RESET;
        else if (failure == Failure.STATUS_STORE || failure == Failure.STALE_RESET) failure = Failure.NONE;
        emit();
    }

    private void ensureStore() {
        if (store != null) return;
        boolean allowCreation = capabilities != null && capabilities.retention().allowed();
        if (Objects.equals(storeCheckedWithCreation, allowCreation)) return;
        if (storeOpening != null) storeOpening.cancel();
        storeCheckedWithCreation = allowCreation;
        CancellationToken opening = new CancellationToken();
        storeOpening = opening;
        try {
            worker.execute(() -> openStore(allowCreation, opening));
        } catch (RejectedExecutionException error) {
            finishStoreOpen(opening, Optional.empty(), true);
        }
    }

    private void openStore(boolean allowCreation, CancellationToken opening) {
        if (opening.isCancelled()) return;
        try {
            Optional<ReviewAreaStore> opened = stores.open(allowCreation);
            var cleanup = opening.onCancellation(() -> opened.ifPresent(ReviewAreaStore::close));
            if (!post(() -> {
                cleanup.close();
                finishStoreOpen(opening, opened, false);
            })) {
                cleanup.close();
                opened.ifPresent(ReviewAreaStore::close);
            }
        } catch (IOException | RuntimeException exception) {
            post(() -> finishStoreOpen(opening, Optional.empty(), true));
        }
    }

    private void finishStoreOpen(CancellationToken opening, Optional<ReviewAreaStore> opened, boolean error) {
        if (closed || opening != storeOpening || opening.isCancelled()) {
            opened.ifPresent(ReviewAreaStore::close);
            return;
        }
        storeOpening = null;
        store = opened.orElse(null);
        if (error) failure = Failure.STATUS_STORE;
        emit();
    }

    private boolean post(Runnable action) {
        if (closed) return false;
        try {
            owner.execute(action);
            return true;
        } catch (RejectedExecutionException exception) {
            return false;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        stopScan(ScanState.CANCELLED, Failure.NONE);
        if (storeOpening != null) storeOpening.cancel();
        try {
            preparationSubscription.close();
        } catch (Exception exception) {
            throw new IllegalStateException("Could not end preparation subscription", exception);
        } finally {
            preparation.cancel();
            if (store != null) store.close();
        }
    }

    private void emit() {
        refreshRows();
        refreshMasks();
        if (stale && selectionKeys.size() > 1) setSelection(List.of(), null);
        view = composeView();
        listener.accept(view);
    }

    private View composeView() {
        PreparationSnapshot prepared = preparationView;
        Optional<ScanSource> source = activeSource();
        List<Row> saved = renderedRows == null || !renderedRows.activeSource().equals(source) ? List.of() : rows.saved();
        List<Row> open = live && (renderedRows == null || renderedRows.evidence() != published
                || !renderedRows.activeSource().equals(source)) ? List.of() : rows.open();
        FilteredRows filtered = visibleRows(open, saved);
        List<Row> visible = filtered.visible();
        Set<AreaKey> selectedKeys = Set.copyOf(selectionKeys);
        List<Row> selectedRows = visible.stream().filter(row -> selectedKeys.contains(row.key())).toList();
        if (selectedRows.size() != selectedKeys.size()) {
            setSelection(selectedRows.stream().map(Row::key).toList(), selection);
        }
        Optional<Row> selected = selectedRows.stream().filter(row -> row.key().equals(selection)).findFirst();
        var decisions = statusView();
        boolean hasSavedMarks = decisions != null && !decisions.marks().isEmpty();
        boolean canKeepMark = live ? !stale && current == null : capabilities != null && capabilities.retention().allowed();
        boolean mark = decisions != null && canKeepMark && capabilities != null && capabilities.localAnalysis().allowed() && selected.isPresent() && selectedRows.size() == 1
                && source.map(ScanSource::scope).filter(selected.get().scope()::equals).isPresent()
                && Objects.equals(renderedRows, rowsFor(published))
                && (saved.contains(selected.get()) || published != null && sameLayerSource(published.context(), context));
        boolean masksReady = preparedMasks != null && preparedMasks.snapshot() == prepared;
        boolean canAnalyze = scanPermitted();
        Actions actions = new Actions(canAnalyze && capabilities.backgroundAcquisition().allowed(),
                live || canAnalyze,
                current != null, mark, hasSavedMarks && hasFootprint(), hasSavedMarks);
        Map<Coverage, Footprint> coverage = published == null ? Map.of() : published.result().coverage();
        Footprint downloaded = context == null ? EMPTY : context.downloaded();
        State visiblePreparation = State.IDLE;
        var visiblePreparationReason = ReviewTilePreparation.Reason.NONE;
        Footprint covered = EMPTY;
        Footprint uncovered = live ? EMPTY : downloaded;
        if (masksReady) {
            visiblePreparation = prepared.state();
            visiblePreparationReason = prepared.reason();
            covered = preparedMasks.covered();
            uncovered = preparedMasks.uncovered();
        } else if (prepared != null) {
            // A newly reported readiness state has no geographic display evidence until its own masks arrive.
            visiblePreparation = failedMasks == prepared ? State.INCOMPLETE : State.CHECKING_LOCAL;
            if (failedMasks == prepared) visiblePreparationReason = ReviewTilePreparation.Reason.TRANSIENT_FAILURE;
            uncovered = EMPTY;
        }
        if (preparationError && (prepared == null || !prepared.state().active())) {
            visiblePreparation = State.INCOMPLETE;
            visiblePreparationReason = ReviewTilePreparation.Reason.TRANSIENT_FAILURE;
        }
        Failure visibleFailure = scopeFailure == Failure.NONE ? failure : scopeFailure;
        return new View(Optional.ofNullable(capabilities), scanState, visibleFailure, visiblePreparation,
                visiblePreparationReason, downloaded, covered, uncovered,
                published == null ? EMPTY : published.footprint(),
                scanState == ScanState.NO_LOCAL_IMAGERY && !live ? downloaded : coverage.getOrDefault(Coverage.UNKNOWN_IMAGERY, EMPTY), coverage,
                stale, visible, saved, selected, actions, selectedRows, inViewOnly, open.size() + saved.size(),
                inViewOnly && visible.isEmpty() && filtered.matchingTypeAndStatus());
    }

    private Optional<ScanSource> activeSource() {
        return context == null ? Optional.empty() : context.source();
    }

    private RowsInput desiredRows() {
        return rowsFor(pendingPublication == null ? published : pendingPublication);
    }

    private ReviewAreaStore.View statusView() {
        return live ? sessionDecisions : store == null ? null : store.view();
    }

    private RowsInput rowsFor(Published evidence) {
        var source = activeSource();
        return new RowsInput(evidence, live && source.isEmpty() ? null : statusView(), source,
                evidence != null && context != null && sameLayerSource(evidence.context(), context));
    }

    private void refreshRows() {
        RowsInput input = desiredRows();
        if (input.equals(renderedRows) || input.equals(failedRows) || computingRows != null) return;
        if (input.evidence() == null && (input.status() == null || input.status().marks().isEmpty())) {
            installRows(input, new Rows(List.of(), List.of()), selection, null);
            return;
        }
        computingRows = input;
        var recording = pendingPublication != null && pendingPublication == input.evidence()
                ? input.evidence().attempt().recording() : null;
        if (recording != null) recording.phase("composing-result-rows");
        Optional<Row> previous = row(selection);
        AreaKey previousKey = selection;
        try {
            presentationWorker.execute(() -> {
                boolean queued = false;
                try {
                    Rows composed = composeRows(input);
                    AreaKey suggested = previous.map(prior -> survivingSelection(prior, composed)).orElse(null);
                    queued = post(() -> finishRows(input, composed, previousKey, suggested, Failure.NONE));
                } catch (RuntimeException exception) {
                    if (recording != null) recording.problem("composing-result-rows", exception);
                    queued = post(() -> finishRows(input, null, previousKey, null, Failure.DETECTION_FAILED));
                } finally {
                    if (!queued && input.evidence() != null) input.evidence().attempt().lease().close();
                }
            });
        } catch (RejectedExecutionException exception) {
            if (recording != null) recording.problem("queueing-result-rows", exception);
            completeRows(input, null, previousKey, null, Failure.WORKER_UNAVAILABLE);
        }
    }

    private void finishRows(RowsInput input, Rows composed, AreaKey previous, AreaKey suggested, Failure error) {
        if (closed) return;
        completeRows(input, composed, previous, suggested, error);
        emit();
    }

    private void completeRows(RowsInput input, Rows composed, AreaKey previous, AreaKey suggested, Failure error) {
        computingRows = null;
        if (!input.equals(desiredRows())) return;
        if (error != Failure.NONE) {
            if (pendingPublication != null) stopScan(ScanState.FAILED, error);
            else failure = error;
            failedRows = input;
            return;
        }
        installRows(input, composed, previous, suggested);
    }

    private void installRows(RowsInput input, Rows composed, AreaKey previous, AreaKey suggested) {
        var pending = pendingPublication;
        if (pending == null || pending != input.evidence()) {
            setRows(input, composed, previous, suggested);
            return;
        }
        var attempt = pending.attempt();
        if (attempt.recording() != null) attempt.recording().phase("checking-publication");
        if (!validateLiveAttempt(attempt)) return;
        var lease = attempt.lease();
        Runnable publish = () -> {
            setRows(input, composed, previous, suggested);
            published = pending;
            scanState = pending.state();
            current = null;
            pendingPublication = null;
            stale = false;
        };
        boolean installed = lease.publishIfCurrent(() -> {
            if (attempt.live() == null) publish.run();
            else publishWithDatasetReadLock(attempt.live(), publish);
        });
        if (!installed) {
            stopScan(ScanState.FAILED, Failure.CHANGED_IMAGERY);
            forgetChangedImagery();
        } else if (current == attempt) {
            // The imagery lease was valid, but the dataset lock or revision check failed.
            stopScan(ScanState.CANCELLED, Failure.CONTEXT_CHANGED);
        } else {
            lease.close();
            finishRecording(attempt, scanState, Failure.NONE, true);
        }
    }

    private static void publishWithDatasetReadLock(LiveInput live, Runnable publish) {
        var read = live.dataset().getReadLock();
        if (!read.tryLock()) return;
        try {
            if (publicationCurrent(live)) publish.run();
        } finally {
            read.unlock();
        }
    }

    private static boolean publicationCurrent(LiveInput live) {
        try {
            return live.publicationCurrent().getAsBoolean();
        } catch (RuntimeException unavailable) {
            if (live.recording() != null) live.recording().problem("checking-publication", unavailable);
            return false;
        }
    }

    private void setRows(RowsInput input, Rows composed, AreaKey previous, AreaKey suggested) {
        rows = composed;
        renderedRows = input;
        failedRows = null;
        if (selectionKeys.size() <= 1 && Objects.equals(selection, previous)) {
            setSelection(suggested == null ? List.of() : List.of(suggested), suggested);
        }
    }

    private static Rows composeRows(RowsInput input) {
        List<ReviewArea> findings = input.evidence() == null ? List.of() : input.evidence().result().areas();
        List<Row> open = new ArrayList<>();
        List<Row> marked = new ArrayList<>();
        var status = input.status();
        if (input.evidence() != null) {
            FeatureScope scope = input.evidence().context().source().orElseThrow().scope();
            for (ReviewArea area : findings) {
                if (status == null) {
                    open.add(wholeArea(scope, area));
                    continue;
                }
                for (var segment : status.segments(scope, area.footprint())) {
                    if (segment.status() != ReviewStatus.TO_REVIEW) continue;
                    if (sameFootprint(area.footprint(), segment.footprint())) open.add(wholeArea(scope, area));
                    else {
                        Row cut = clippedRow(scope, ReviewStatus.TO_REVIEW, segment.footprint(), area.portions());
                        if (!cut.portions().isEmpty()) open.add(cut);
                    }
                }
            }
        }
        if (status != null) for (var mark : status.marks()) {
            if (input.activeSource().isPresent() && !mark.scope().equals(input.activeSource().get().scope())) continue;
            List<SupportedPortion> overlap = new ArrayList<>();
            if (input.attachSavedEvidence()) for (ReviewArea area : findings) {
                if (intersects(area.footprint().area(), mark.footprint())) overlap.addAll(area.portions());
            }
            marked.add(clippedRow(mark.scope(), mark.status(), mark.footprint(), overlap));
        }
        return new Rows(List.copyOf(open), List.copyOf(marked));
    }

    private static Row wholeArea(FeatureScope scope, ReviewArea area) {
        List<DisplayPortion> display = area.portions().stream()
                .map(portion -> new DisplayPortion(portion.reason(), portion.points(), portion.comparison())).toList();
        return new Row(key(scope, area.footprint().area()), scope, ReviewStatus.TO_REVIEW,
                area.footprint(), area.reasons(), display);
    }

    private static AreaKey survivingSelection(Row former, Rows composed) {
        if (row(former.key(), composed).isPresent()) return former.key();
        Area footprint = former.footprint().area();
        List<Row> overlaps = java.util.stream.Stream.concat(composed.open().stream(), composed.saved().stream())
                .filter(row -> row.scope().equals(former.scope()) && intersects(footprint, row.footprint()))
                .limit(2).toList();
        return overlaps.size() == 1 ? overlaps.get(0).key() : null;
    }

    private void refreshMasks() {
        var input = preparationView;
        if (input == null || computingMasks != null || input == failedMasks
                || preparedMasks != null && preparedMasks.snapshot() == input) return;
        computingMasks = input;
        try {
            presentationWorker.execute(() -> {
                try {
                    Footprint covered = input.covered();
                    Area uncovered = input.input().map(PreparationInput::downloaded).orElse(EMPTY).area();
                    uncovered.subtract(covered.area());
                    PreparedMasks result = new PreparedMasks(input, covered, new Footprint(uncovered));
                    post(() -> finishMasks(input, result));
                } catch (RuntimeException exception) {
                    post(() -> finishMasks(input, null));
                }
            });
        } catch (RejectedExecutionException exception) {
            computingMasks = null;
            failedMasks = input;
        }
    }

    private void finishMasks(PreparationSnapshot input, PreparedMasks result) {
        if (closed) return;
        computingMasks = null;
        if (input == preparationView) {
            preparedMasks = result;
            if (result == null) {
                failedMasks = input;
            }
        }
        emit();
    }

    private static boolean intersects(Area area, Footprint footprint) {
        Area intersection = footprint.area();
        intersection.intersect(area);
        return !intersection.isEmpty();
    }

    private Optional<Row> row(AreaKey key) { return row(key, rows); }

    private static Optional<Row> row(AreaKey key, Rows data) {
        if (key == null) return Optional.empty();
        return java.util.stream.Stream.concat(data.open().stream(), data.saved().stream())
                .filter(row -> row.key().equals(key)).findFirst();
    }

    private FilteredRows visibleRows(List<Row> open, List<Row> saved) {
        FilteredRows previous = filteredRows;
        if (previous != null && previous.open() == open && previous.saved() == saved
                && previous.status().equals(filter) && previous.reason().equals(reasonFilter)
                && previous.inViewOnly() == inViewOnly && Objects.equals(previous.viewport(), findingViewport)) {
            return previous;
        }
        if (previous != null && (previous.open() != open || previous.saved() != saved
                || previous.viewport() == null || findingViewport == null
                || !Objects.equals(previous.viewport().projection(), findingViewport.projection()))) {
            viewportGeometry.clear();
        }
        List<Row> visible = new ArrayList<>();
        boolean matchingTypeAndStatus = false;
        Reason reason = reasonFilter.orElse(null);
        for (List<Row> group : List.of(open, saved)) {
            for (Row row : group) {
                if (filter.isPresent() && row.status() != filter.get()
                        || reason != null && !row.reasons().contains(reason)) continue;
                matchingTypeAndStatus = true;
                if (!inViewOnly || findingViewport != null
                        && findingViewport.includes(viewportGeometry.computeIfAbsent(row, findingViewport::prepare), reason)) {
                    visible.add(row);
                }
            }
        }
        filteredRows = new FilteredRows(open, saved, filter, reasonFilter, inViewOnly, findingViewport,
                List.copyOf(visible), matchingTypeAndStatus);
        return filteredRows;
    }

    private record FilteredRows(List<Row> open, List<Row> saved, Optional<ReviewStatus> status,
                                Optional<Reason> reason, boolean inViewOnly, ReviewFindingViewport viewport,
                                List<Row> visible, boolean matchingTypeAndStatus) { }

    private boolean scanPermitted() {
        return !live && hasFootprint() && !context.requiredAddresses().isEmpty() && capabilities != null
                && capabilities.localAnalysis().allowed() && capabilities.retention().allowed();
    }

    private boolean hasFootprint() { return context != null && !context.downloaded().area().isEmpty(); }

    private static boolean sameLayerFootprint(Context first, Context second) {
        if (first == null || second == null) return first == second;
        return sameLayer(first.layerKey(), second.layerKey()) && sameFootprint(first.downloaded(), second.downloaded());
    }

    private static boolean samePreparationContext(Context first, Context second) {
        if (first == null || second == null) return first == second;
        return sameLayerFootprint(first, second) && first.source().equals(second.source())
                && first.requiredAddresses().equals(second.requiredAddresses());
    }

    private static boolean sameLayerSource(Context first, Context second) {
        return sameLayer(first.layerKey(), second.layerKey()) && first.source().equals(second.source());
    }

    private static boolean sameLayer(Object first, Object second) { return first == second; }

    private static boolean sameFootprint(Footprint first, Footprint second) {
        return first == second || first.area().equals(second.area());
    }

    private static Row clippedRow(FeatureScope scope, ReviewStatus status, Footprint footprint, List<SupportedPortion> portions) {
        Area area = footprint.area();
        List<DisplayPortion> displayed = new ArrayList<>();
        EnumSet<Reason> reasons = EnumSet.noneOf(Reason.class);
        List<Line> boundary = portions.isEmpty() ? List.of() : lines(area);
        for (SupportedPortion portion : portions) {
            for (List<GeographicPoint> cut : clip(portion.points(), area, boundary)) {
                reasons.add(portion.reason());
                displayed.add(new DisplayPortion(portion.reason(), cut, portion.comparison()));
            }
        }
        return new Row(key(scope, area), scope, status, footprint, reasons, displayed);
    }

    static AreaKey key(FeatureScope scope, Area area) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String name : List.of(scope.provider(), scope.series(), scope.activity())) {
                digest.update(name.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            double[] values = new double[6];
            ByteBuffer segment = ByteBuffer.allocate(1 + 6 * Double.BYTES);
            for (PathIterator path = area.getPathIterator(null); !path.isDone(); path.next()) {
                int type = path.currentSegment(values);
                int coordinates = switch (type) {
                    case PathIterator.SEG_MOVETO, PathIterator.SEG_LINETO -> 2;
                    case PathIterator.SEG_QUADTO -> 4;
                    case PathIterator.SEG_CUBICTO -> 6;
                    default -> 0;
                };
                segment.clear();
                segment.put((byte) type);
                for (int i = 0; i < coordinates; i++) segment.putDouble(values[i] == 0 ? 0 : values[i]);
                digest.update(segment.array(), 0, segment.position());
            }
            return new AreaKey(HexFormat.of().formatHex(digest.digest()));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static List<Line> lines(Area area) {
        List<Line> result = new ArrayList<>();
        double[] values = new double[6];
        GeographicPoint first = null;
        GeographicPoint previous = null;
        for (PathIterator path = area.getPathIterator(null, 1e-9); !path.isDone(); path.next()) {
            int type = path.currentSegment(values);
            if (type == PathIterator.SEG_MOVETO) {
                first = new GeographicPoint(values[0], values[1]);
                previous = first;
            } else if (previous != null) {
                GeographicPoint next = type == PathIterator.SEG_CLOSE ? first : new GeographicPoint(values[0], values[1]);
                result.add(new Line(previous, next));
                previous = next;
            }
        }
        return result;
    }

    private static List<List<GeographicPoint>> clip(List<GeographicPoint> points, Area area, List<Line> boundary) {
        List<List<GeographicPoint>> result = new ArrayList<>();
        List<GeographicPoint> active = new ArrayList<>();
        for (int i = 1; i < points.size(); i++) {
            Line line = new Line(points.get(i - 1), points.get(i));
            if (line.from().equals(line.to())) continue;
            TreeSet<Double> breaks = new TreeSet<>(List.of(0.0, 1.0));
            for (Line edge : boundary) line.addIntersections(edge, breaks);
            double start = 0;
            for (double end : breaks.tailSet(0.0, false)) {
                if (end - start <= INTERSECTION_EPSILON) continue;
                GeographicPoint midpoint = line.point((start + end) / 2);
                if (area.contains(midpoint.lon(), midpoint.lat())) {
                    if (active.isEmpty()) active.add(line.point(start));
                    active.add(line.point(end));
                } else if (!active.isEmpty()) {
                    result.add(active);
                    active = new ArrayList<>();
                }
                start = end;
            }
        }
        if (!active.isEmpty()) result.add(active);
        return result;
    }

    private record Line(GeographicPoint from, GeographicPoint to) {
        GeographicPoint point(double fraction) {
            if (fraction == 0) return from;
            if (fraction == 1) return to;
            return new GeographicPoint(from.lon() + fraction * (to.lon() - from.lon()),
                    from.lat() + fraction * (to.lat() - from.lat()));
        }

        void addIntersections(Line edge, Set<Double> breaks) {
            double dx = to.lon() - from.lon(), dy = to.lat() - from.lat();
            double edgeX = edge.to.lon() - edge.from.lon(), edgeY = edge.to.lat() - edge.from.lat();
            double offsetX = edge.from.lon() - from.lon(), offsetY = edge.from.lat() - from.lat();
            double determinant = dx * edgeY - dy * edgeX;
            if (determinant == 0) return;
            double t = (offsetX * edgeY - offsetY * edgeX) / determinant;
            double u = (offsetX * dy - offsetY * dx) / determinant;
            if (t > INTERSECTION_EPSILON && t < 1 - INTERSECTION_EPSILON
                    && u >= -INTERSECTION_EPSILON && u <= 1 + INTERSECTION_EPSILON) breaks.add(t);
        }
    }

    private record LiveInput(ReviewRasterRegistration registration, Snapshotter snapshotter, BooleanSupplier stillCurrent,
                             BooleanSupplier publicationCurrent, DataSet dataset, RecordingAttempt recording) { }
    private record Attempt(Context context, CancellationToken token,
                           PreparedRasterReader.ScanLease lease, LiveInput live, String identity) {
        RecordingAttempt recording() { return live == null ? null : live.recording(); }
    }

    private final class RecordingAttempt {
        private final ReviewScanEvidence.Recording target;
        private boolean writing;
        private boolean written;
        private boolean delivered;
        private ReviewScanEvidence.Outcome resolution;

        private RecordingAttempt(ReviewScanEvidence.Recording target) { this.target = target; }

        void scanIdentity(String identity) {
            try { target.scanIdentity(identity); } catch (RuntimeException unavailable) { /* recording is optional */ }
        }

        void phase(String stage) {
            try {
                target.phase(stage);
            } catch (RuntimeException unavailable) {
                // A recording callback must not change scan authority.
            }
        }

        void progress(int percent) {
            try {
                target.progress(percent);
            } catch (RuntimeException unavailable) {
                // A recording callback must not change scan authority.
            }
        }

        void problem(String stage, Throwable error) {
            try {
                target.problem(stage, error);
            } catch (RuntimeException unavailable) {
                // A recording callback must not change scan authority.
            }
        }

        synchronized boolean begin() {
            if (resolution != null) return false;
            writing = true;
            return true;
        }

        void workerStopped(boolean evidenceWritten) {
            boolean resolved;
            synchronized (this) {
                written = evidenceWritten;
                writing = false;
                resolved = resolution != null;
            }
            if (resolved) {
                try {
                    // A scan can be cancelled by close while its worker is still writing.
                    owner.execute(this::deliver);
                } catch (RejectedExecutionException unavailable) {
                    // There is no surviving owner to consume the outcome.
                }
            }
        }

        void resolve(ScanState state, Failure failure, boolean committed) {
            ReviewScanEvidence.Outcome outcome;
            synchronized (this) {
                if (resolution != null) return;
                outcome = new ReviewScanEvidence.Outcome(state, failure, committed, written);
                resolution = outcome;
            }
            try {
                target.resolved(outcome);
            } catch (RuntimeException unavailable) {
                // A recording callback must not change scan authority.
            }
            deliver();
        }

        private void deliver() {
            ReviewScanEvidence.Outcome outcome;
            synchronized (this) {
                if (writing || delivered || resolution == null) return;
                delivered = true;
                outcome = new ReviewScanEvidence.Outcome(resolution.state(), resolution.failure(),
                        resolution.committed(), written);
            }
            try {
                target.finished(outcome);
            } catch (RuntimeException unavailable) {
                // A recording callback must not change scan authority.
            }
        }
    }
    private record Published(Attempt attempt, Footprint footprint, ReviewScanResult result, ScanState state) {
        Context context() { return attempt.context(); }
    }
    private record RowsInput(Published evidence, ReviewAreaStore.View status, Optional<ScanSource> activeSource,
                             boolean attachSavedEvidence) { }
    private record Rows(List<Row> open, List<Row> saved) { }
    private record PreparedMasks(PreparationSnapshot snapshot, Footprint covered, Footprint uncovered) { }
    private record Outcome(ScanState state, Failure failure, Footprint footprint, ReviewScanResult result) {
        static Outcome failed(Failure failure) { return new Outcome(ScanState.FAILED, failure, null, null); }
        static Outcome cancelled() { return new Outcome(ScanState.CANCELLED, Failure.NONE, null, null); }
    }
}
