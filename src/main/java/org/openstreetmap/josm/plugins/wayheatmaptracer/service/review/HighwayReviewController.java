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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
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

    public enum ScanMode { FULL, COVERED_ONLY }
    public enum ScanState { IDLE, WAITING_FOR_IMAGERY, SCANNING, COMPLETE, PARTIAL, PREPARATION_INCOMPLETE, CANCELLED, FAILED }
    public enum Failure {
        NONE, CONTEXT_CHANGED, CHANGED_IMAGERY, UNSUPPORTED_COORDINATES, CAPACITY, SNAPSHOT_FAILED,
        DETECTION_FAILED, WORKER_UNAVAILABLE, PREPARATION_FAILED, STATUS_STORE, STALE_RESET
    }
    public enum ResetScope { DOWNLOADED_AREA, ALL }

    /** Opaque geographic row identity, stable across filters and refreshes with the same footprint. */
    public record AreaKey(String value) { }

    /** Assessed centreline geometry clipped to the row, retaining its original classification. */
    public record DisplayPortion(Reason reason, List<GeographicPoint> points) {
        public DisplayPortion { points = List.copyOf(points); }
    }

    /** Exact geographic footprint and each reason's geometry, including saved areas with no current trace. */
    public record Row(AreaKey key, FeatureScope scope, ReviewStatus status, Footprint footprint,
                      Set<Reason> reasons, List<DisplayPortion> portions) {
        public Row {
            reasons = Set.copyOf(reasons);
            portions = List.copyOf(portions);
        }
    }

    public record Actions(boolean canPrepare, boolean canScan, boolean canScanCoveredOnly, boolean canCancelScan,
                          boolean canMarkSelected, boolean canClearDownloaded, boolean canClearAll) { }

    /** Current view. An empty scan footprint indicates that no result has been published. */
    public record View(Optional<ReviewSourceCapabilities> capabilities, ScanState scanState, Failure failure,
                       State preparationState, ReviewTilePreparation.Reason preparationReason,
                       Footprint downloaded, Footprint preparationCovered, Footprint preparationUncovered,
                       Footprint scanFootprint, Footprint scanUncovered, Map<Coverage, Footprint> coverage,
                       boolean stale, List<Row> rows, List<Row> savedAreas, Optional<Row> selectedArea, Actions actions) {
        public View {
            coverage = Map.copyOf(coverage);
            rows = List.copyOf(rows);
            savedAreas = List.copyOf(savedAreas);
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
        ReviewScanResult detect(ReviewScanInput input, PreparedRasterReader reader, CancellationToken token);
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
    private final AutoCloseable preparationSubscription;

    private Context context;
    private ReviewSourceCapabilities capabilities;
    private ReviewAreaStore store;
    private CancellationToken storeOpening;
    private Boolean storeCheckedWithCreation;
    private volatile boolean closed;
    private boolean stale;
    private long layerFootprintVersion;
    private long minimumPreparationRun;
    private PreparationSnapshot preparationView;
    private PreparationSnapshot localPreparation;
    private Attempt current;
    private Published published;
    private PendingPublication pendingPublication;
    private ScanState scanState = ScanState.IDLE;
    private Failure failure = Failure.NONE;
    private Failure scopeFailure = Failure.NONE;
    private Optional<ReviewStatus> filter = Optional.of(ReviewStatus.TO_REVIEW);
    private AreaKey selection;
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
                new HighwayGapDetector()::detect, stores, worker, owner, listener);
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

    /** A null context represents no active editable layer. */
    public void setContext(Context next) {
        if (closed) return;
        ReviewSourceCapabilities nextCapabilities = next == null ? null
                : next.source().map(capabilityResolver::resolve).orElse(null);
        boolean sameCapabilities = Objects.equals(capabilities, nextCapabilities);
        boolean samePreparedArea = samePreparationContext(context, next) && sameCapabilities;
        boolean sameContext = samePreparedArea && (context == null || context.osmRevision() == next.osmRevision()
                && context.options().equals(next.options()) && context.provenance() == next.provenance());
        if (!sameLayerFootprint(context, next)) {
            layerFootprintVersion++;
            heldReset = null;
        }
        if (context != null && (next == null || !sameLayerSource(context, next))) selection = null;
        context = next;
        capabilities = nextCapabilities;
        if (!sameContext) {
            if (current != null) stopScan(ScanState.CANCELLED, Failure.CONTEXT_CHANGED);
            if (published != null) stale = true;
        }
        if (!samePreparedArea) {
            scopeFailure = Failure.NONE;
            preparationView = null;
            localPreparation = null;
            minimumPreparationRun = preparation.snapshot().runId() + 1;
            preparation.cancel();
        }
        ensureStore();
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
        if (current != null && current.preparationRun() != 0 && scanState == ScanState.WAITING_FOR_IMAGERY)
            stopScan(ScanState.CANCELLED, Failure.CONTEXT_CHANGED);
        localPreparation = null;
        try {
            preparation.start(preparationInput(context, viewport));
            refreshPreparation();
        } catch (IllegalArgumentException | IllegalStateException exception) {
            failure = Failure.PREPARATION_FAILED;
        }
        emit();
    }

    public void viewportChanged(ViewportPriority viewport) {
        if (!closed && preparationView != null && preparationView.state().active()) preparation.viewportChanged(viewport);
    }

    /** Cancels acquisition and lets a waiting scan observe its terminal preparation state. */
    public void cancelPreparation() {
        if (closed || preparationView == null || !preparationView.state().active()) return;
        if (current != null && scanState == ScanState.WAITING_FOR_IMAGERY
                && current.preparationRun() == preparationView.runId())
            stopScan(ScanState.CANCELLED, Failure.NONE);
        preparation.cancel();
        onPreparationChanged();
    }

    public void requestScan(ScanMode mode) {
        Objects.requireNonNull(mode);
        if (closed || !scanPermitted()) return;
        refreshPreparation();
        PreparationSnapshot ready = effectivePreparation();
        if (mode == ScanMode.COVERED_ONLY && !allowsPartial(ready)) return;
        if (mode == ScanMode.FULL && stoppedPreparation(ready)) {
            stopScan(ScanState.PREPARATION_INCOMPLETE, Failure.NONE);
            emit();
            return;
        }
        stopScan(ScanState.IDLE, Failure.NONE);
        long run = ready == null ? 0 : ready.runId();
        current = new Attempt(context, mode, run, new CancellationToken(),
                reader.openScan(context.source().orElseThrow()));
        if (mode == ScanMode.FULL && ready != null && ready.state().active()) {
            scanState = ScanState.WAITING_FOR_IMAGERY;
            emit();
            return;
        }
        boolean usesPreparedManifest = ready != null && (ready.runId() != 0 || mode == ScanMode.COVERED_ONLY);
        startScan(current, usesPreparedManifest ? ready.readable() : null);
    }

    public void cancelScan() {
        if (closed || current == null) return;
        stopScan(ScanState.CANCELLED, Failure.NONE);
        emit();
    }

    private void onPreparationChanged() {
        if (closed) return;
        refreshPreparation();
        if (current != null && scanState == ScanState.WAITING_FOR_IMAGERY && preparationView != null) {
            if (current.preparationRun() != preparationView.runId()) {
                stopScan(ScanState.CANCELLED, Failure.CONTEXT_CHANGED);
            } else if (preparationView.state() == State.READY) {
                startScan(current, preparationView.readable());
                return;
            } else if (terminalIncomplete(preparationView)) {
                stopScan(ScanState.PREPARATION_INCOMPLETE, Failure.NONE);
            }
        }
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

    private PreparationSnapshot effectivePreparation() {
        return localPreparation == null ? preparationView : localPreparation;
    }

    private static boolean terminalIncomplete(PreparationSnapshot snapshot) {
        return snapshot != null && (snapshot.state() == State.INCOMPLETE || snapshot.state() == State.CANCELLED);
    }

    private static boolean stoppedPreparation(PreparationSnapshot snapshot) {
        // A local observation can always be rechecked by another explicit scan without starting acquisition.
        return terminalIncomplete(snapshot) && snapshot.runId() != 0;
    }

    private static boolean allowsPartial(PreparationSnapshot snapshot) {
        return terminalIncomplete(snapshot) && !snapshot.readable().isEmpty() && !snapshot.uncoveredAddresses().isEmpty();
    }

    private void startScan(Attempt attempt, Map<ManagedTileAddress, TileIdentity> expected) {
        scanState = ScanState.SCANNING;
        emit();
        try {
            worker.execute(() -> {
                boolean queued = false;
                try {
                    if (attempt.token().isCancelled()) return;
                    Outcome outcome = runScan(attempt, expected);
                    queued = post(() -> finishScan(attempt, outcome));
                } finally {
                    if (!queued) attempt.lease().close();
                }
            });
        } catch (RejectedExecutionException exception) {
            finishScan(attempt, Outcome.failed(Failure.WORKER_UNAVAILABLE));
        }
    }

    private Outcome runScan(Attempt attempt, Map<ManagedTileAddress, TileIdentity> expected) {
        Context frozen = attempt.context();
        ScanSource source = frozen.source().orElseThrow();
        PreparedRasterReader inputReader = attempt.lease();
        if (expected != null) inputReader = restrictAddresses(inputReader, expected.keySet());
        ReviewScanInput input;
        try {
            input = snapshotter.capture(frozen, inputReader, attempt.token());
            if (!input.source().equals(source) || !input.options().equals(frozen.options())
                    || !input.eligibleAddresses().equals(frozen.requiredAddresses())
                    || !sameFootprint(input.downloaded(), frozen.downloaded())) return Outcome.failed(Failure.CONTEXT_CHANGED);
            for (var entry : input.tileManifest().entrySet()) {
                if (!frozen.requiredAddresses().contains(entry.getKey()) || !source.equals(entry.getValue().source())
                        || !entry.getKey().equals(entry.getValue().address())) return Outcome.failed(Failure.CHANGED_IMAGERY);
            }
        } catch (CancellationException exception) {
            return Outcome.cancelled();
        } catch (ReviewScanSnapshot.CapacityException exception) {
            return Outcome.failed(Failure.CAPACITY);
        } catch (ReviewScanSnapshot.CoordinateSupportException exception) {
            return Outcome.failed(Failure.UNSUPPORTED_COORDINATES);
        } catch (RuntimeException exception) {
            return Outcome.failed(Failure.SNAPSHOT_FAILED);
        }
        if (expected != null && !expected.equals(input.tileManifest())) return Outcome.failed(Failure.CHANGED_IMAGERY);
        if (attempt.mode() == ScanMode.FULL && !input.tileManifest().keySet().equals(input.eligibleAddresses())) {
            return new Outcome(ScanState.PREPARATION_INCOMPLETE, Failure.NONE, input, null);
        }
        try {
            var result = detector.detect(input, inputReader, attempt.token());
            if (result.coverage().containsKey(Coverage.CHANGED_IMAGERY)) return Outcome.failed(Failure.CHANGED_IMAGERY);
            if (result.coverage().containsKey(Coverage.CAPACITY)) return Outcome.failed(Failure.CAPACITY);
            return new Outcome(attempt.mode() == ScanMode.COVERED_ONLY ? ScanState.PARTIAL : ScanState.COMPLETE,
                    Failure.NONE, input, result);
        } catch (CancellationException exception) {
            return Outcome.cancelled();
        } catch (RuntimeException exception) {
            return Outcome.failed(Failure.DETECTION_FAILED);
        }
    }

    private static PreparedRasterReader restrictAddresses(PreparedRasterReader reader, Set<ManagedTileAddress> addresses) {
        return new PreparedRasterReader() {
            @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address,
                    CancellationToken token) {
                return addresses.contains(address) ? reader.identify(source, address, token) : Optional.empty();
            }
            @Override public Optional<java.awt.image.BufferedImage> read(TileIdentity identity, CancellationToken token) {
                return addresses.contains(identity.address()) ? reader.read(identity, token) : Optional.empty();
            }
        };
    }

    private void finishScan(Attempt attempt, Outcome outcome) {
        if (closed || current != attempt || attempt.token().isCancelled()) {
            attempt.lease().close();
            return;
        }
        if (outcome.state() == ScanState.PREPARATION_INCOMPLETE && !attempt.lease().publishIfCurrent(() -> { }))
            outcome = Outcome.failed(Failure.CHANGED_IMAGERY);
        if (outcome.result() == null) {
            attempt.lease().close();
            current = null;
            scanState = outcome.state();
            failure = outcome.failure();
        }
        if (failure == Failure.CHANGED_IMAGERY) forgetChangedImagery();
        if (outcome.input() != null && (preparationView == null || outcome.state() == ScanState.PREPARATION_INCOMPLETE)) {
            var input = outcome.input();
            var missing = new java.util.HashSet<>(input.eligibleAddresses());
            missing.removeAll(input.tileManifest().keySet());
            var reason = missing.isEmpty() ? ReviewTilePreparation.Reason.NONE
                    : ReviewTilePreparation.Reason.IMAGERY_UNAVAILABLE;
            localPreparation = new PreparationSnapshot(0, Optional.of(preparationInput(attempt.context(), new ViewportPriority(0, 0))),
                    missing.isEmpty() ? State.READY : State.INCOMPLETE, reason,
                    input.tileManifest(), missing, Optional.empty());
        }
        if (outcome.result() != null)
            pendingPublication = new PendingPublication(new Published(attempt, outcome.result()), outcome.state());
        emit();
    }

    private void forgetChangedImagery() {
        if (published != null) stale = true;
        if (preparationView != null) minimumPreparationRun = preparationView.runId() + 1;
        preparationView = null;
        localPreparation = null;
    }

    private void stopScan(ScanState next, Failure reason) {
        if (current != null) {
            current.lease().close();
            current.token().cancel();
        }
        current = null;
        pendingPublication = null;
        scanState = next;
        failure = reason;
    }

    public void setFilter(Optional<ReviewStatus> value) {
        if (closed) return;
        filter = Objects.requireNonNull(value);
        emit();
    }

    public void select(AreaKey key) {
        if (closed) return;
        if (key == null || java.util.stream.Stream.concat(view.rows().stream(), view.savedAreas().stream())
                .anyMatch(row -> row.key().equals(key))) {
            selection = key;
            emit();
        }
    }

    public void navigate(int direction) {
        if (closed || direction == 0 || view.rows().isEmpty()) return;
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
        store.mark(selected.scope(), selected.footprint(), status).whenComplete((ignored, error) ->
                post(() -> finishStatusChange(error, false)));
    }

    public Optional<ResetConfirmation> previewReset(ResetScope scope) {
        Objects.requireNonNull(scope);
        if (closed || store == null || scope == ResetScope.DOWNLOADED_AREA && !hasFootprint()) return Optional.empty();
        var footprint = scope == ResetScope.ALL ? Optional.<Footprint>empty() : Optional.of(context.downloaded());
        var preview = store.previewClear(footprint);
        if (preview.affectedCount() == 0) return Optional.empty();
        heldReset = new ResetConfirmation(scope, layerFootprintVersion, preview);
        return Optional.of(heldReset);
    }

    public void confirmReset(ResetConfirmation value) {
        if (closed || store == null || value == null) return;
        boolean valid = heldReset == value && value.layerFootprintVersion == layerFootprintVersion
                && value.preview.revision() == store.view().revision();
        heldReset = null;
        if (!valid) {
            finishStatusChange(null, true);
            return;
        }
        store.confirmClear(value.preview).whenComplete((result, error) -> post(() -> finishStatusChange(error,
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
        view = composeView();
        listener.accept(view);
    }

    private View composeView() {
        PreparationSnapshot prepared = effectivePreparation();
        Optional<ScanSource> source = activeSource();
        List<Row> saved = renderedRows == null || !renderedRows.activeSource().equals(source) ? List.of() : rows.saved();
        Optional<Row> selected = row(selection).filter(row -> rows.open().contains(row) || saved.contains(row));
        boolean hasSavedMarks = store != null && !store.view().marks().isEmpty();
        boolean mark = store != null && capabilities != null && capabilities.retention().allowed()
                && capabilities.localAnalysis().allowed() && selected.isPresent()
                && source.map(ScanSource::scope).filter(selected.get().scope()::equals).isPresent()
                && Objects.equals(renderedRows, rowsFor(published))
                && (saved.contains(selected.get()) || published != null && sameLayerSource(published.context(), context));
        boolean masksReady = preparedMasks != null && preparedMasks.snapshot() == prepared;
        boolean canAnalyze = scanPermitted();
        Actions actions = new Actions(canAnalyze && capabilities.backgroundAcquisition().allowed(),
                canAnalyze && !stoppedPreparation(prepared), canAnalyze && masksReady && allowsPartial(prepared),
                current != null, mark, hasSavedMarks && hasFootprint(), hasSavedMarks);
        List<Row> visible = new ArrayList<>();
        rows.open().stream().filter(this::matchesFilter).forEach(visible::add);
        saved.stream().filter(this::matchesFilter).forEach(visible::add);
        Map<Coverage, Footprint> coverage = published == null ? Map.of() : published.result().coverage();
        Footprint downloaded = context == null ? EMPTY : context.downloaded();
        State visiblePreparation = State.IDLE;
        var visiblePreparationReason = ReviewTilePreparation.Reason.NONE;
        Footprint covered = EMPTY;
        Footprint uncovered = downloaded;
        if (masksReady) {
            visiblePreparation = prepared.state();
            visiblePreparationReason = prepared.reason();
            covered = preparedMasks.covered();
            uncovered = preparedMasks.uncovered();
        } else if (prepared != null) {
            // A newly reported readiness state has no geographic display evidence until its own masks arrive.
            visiblePreparation = failedMasks == prepared ? State.INCOMPLETE : State.CHECKING_LOCAL;
            uncovered = EMPTY;
        }
        Failure visibleFailure = scopeFailure == Failure.NONE ? failure : scopeFailure;
        return new View(Optional.ofNullable(capabilities), scanState, visibleFailure, visiblePreparation,
                visiblePreparationReason, downloaded, covered, uncovered,
                published == null ? EMPTY : published.context().downloaded(),
                coverage.getOrDefault(Coverage.UNKNOWN_IMAGERY, EMPTY), coverage, stale, visible, saved, selected, actions);
    }

    private Optional<ScanSource> activeSource() {
        return context == null ? Optional.empty() : context.source();
    }

    private RowsInput desiredRows() {
        return rowsFor(pendingPublication == null ? published : pendingPublication.evidence());
    }

    private RowsInput rowsFor(Published evidence) {
        return new RowsInput(evidence, store == null ? null : store.view(), activeSource(),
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
                    queued = post(() -> finishRows(input, null, previousKey, null, Failure.DETECTION_FAILED));
                } finally {
                    if (!queued && input.evidence() != null) input.evidence().attempt().lease().close();
                }
            });
        } catch (RejectedExecutionException exception) {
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
        if (pending == null || pending.evidence() != input.evidence()) {
            setRows(input, composed, previous, suggested);
            return;
        }
        var lease = pending.evidence().attempt().lease();
        boolean installed = lease.publishIfCurrent(() -> {
            setRows(input, composed, previous, suggested);
            published = pending.evidence();
            scanState = pending.state();
            current = null;
            pendingPublication = null;
            stale = false;
        });
        if (installed) lease.close();
        else {
            stopScan(ScanState.FAILED, Failure.CHANGED_IMAGERY);
            forgetChangedImagery();
        }
    }

    private void setRows(RowsInput input, Rows composed, AreaKey previous, AreaKey suggested) {
        rows = composed;
        renderedRows = input;
        failedRows = null;
        if (Objects.equals(selection, previous)) selection = suggested;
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
                .map(portion -> new DisplayPortion(portion.reason(), portion.points())).toList();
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
        var input = effectivePreparation();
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
            failure = Failure.WORKER_UNAVAILABLE;
        }
    }

    private void finishMasks(PreparationSnapshot input, PreparedMasks result) {
        if (closed) return;
        computingMasks = null;
        if (input == effectivePreparation()) {
            preparedMasks = result;
            if (result == null) {
                failedMasks = input;
                failure = Failure.PREPARATION_FAILED;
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

    private boolean matchesFilter(Row row) { return filter.isEmpty() || filter.get() == row.status(); }

    private boolean scanPermitted() {
        return hasFootprint() && !context.requiredAddresses().isEmpty() && capabilities != null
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
                displayed.add(new DisplayPortion(portion.reason(), cut));
            }
        }
        return new Row(key(scope, area), scope, status, footprint, reasons, displayed);
    }

    private static AreaKey key(FeatureScope scope, Area area) {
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

    private record Attempt(Context context, ScanMode mode, long preparationRun, CancellationToken token,
                           PreparedRasterReader.ScanLease lease) { }
    private record Published(Attempt attempt, ReviewScanResult result) {
        Context context() { return attempt.context(); }
    }
    private record PendingPublication(Published evidence, ScanState state) { }
    private record RowsInput(Published evidence, ReviewAreaStore.View status, Optional<ScanSource> activeSource,
                             boolean attachSavedEvidence) { }
    private record Rows(List<Row> open, List<Row> saved) { }
    private record PreparedMasks(PreparationSnapshot snapshot, Footprint covered, Footprint uncovered) { }
    private record Outcome(ScanState state, Failure failure, ReviewScanInput input, ReviewScanResult result) {
        static Outcome failed(Failure failure) { return new Outcome(ScanState.FAILED, failure, null, null); }
        static Outcome cancelled() { return new Outcome(ScanState.CANCELLED, Failure.NONE, null, null); }
    }
}
