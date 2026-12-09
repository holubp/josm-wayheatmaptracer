package org.openstreetmap.josm.plugins.wayheatmaptracer;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.geom.Area;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

import org.openstreetmap.josm.data.conflict.ConflictCollection;
import org.openstreetmap.josm.data.conflict.IConflictListener;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DataSourceListener;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.NavigatableComponent;
import org.openstreetmap.josm.gui.layer.MainLayerManager;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayGapDetector;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.AreaKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Context;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Failure;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ResetConfirmation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ResetScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Row;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewOsmCoverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot.OsmProvenance;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot.Scope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.ViewportPriority;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.HighwayReviewDialog;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.HighwayReviewDialog.MapHighlight;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.HighwayReviewDialog.ReviewShortcut;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.IPreferences;
import org.openstreetmap.josm.spi.preferences.PreferenceChangedListener;
import org.openstreetmap.josm.tools.Shortcut;

/** Attaches one manual review owner and one native dialog to a JOSM map frame. */
final class HighwayReviewHost implements AutoCloseable, HighwayReviewDialog.Operations {
    private static final HostScope EMPTY = new HostScope(new Footprint(new Area()), Set.of());
    private static final int ALT_SHIFT = InputEvent.ALT_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK;

    private final MapFrame frame;
    private final ReviewSample sample;
    private final MainLayerManager layers;
    private final ReviewHostServices services;
    private final HighwayReviewController controller;
    private final HighwayReviewDialog dialog;
    private final MapHighlight highlight;
    private final ReviewTilePreparation preparation;
    private ReviewStoreLease store;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "wayheatmaptracer-highway-review");
        thread.setDaemon(true);
        return thread;
    });
    private final IPreferences preferences = Config.getPref();
    private final Map<Shortcut, Action> shortcuts = new LinkedHashMap<>();
    private final AtomicBoolean refreshQueued = new AtomicBoolean();
    private final AtomicLong layerEvent = new AtomicLong();
    private final MainLayerManager.ActiveLayerChangeListener layerChanges = event -> {
        if (event.getPreviousDataLayer() != event.getSource().getEditLayer()) {
            layerEvent.incrementAndGet();
            scheduleRefresh();
        }
    };
    private final PreferenceChangedListener preferenceChanges = event -> {
        if (PluginPreferences.isReviewContextPreference(event.getKey())) scheduleRefresh();
    };
    private final NavigatableComponent.ZoomChangeListener viewportChanges = () -> postOwner(this::updatePriority);

    private boolean closed;
    private boolean initialized;
    private long layerVersion;
    private long revision;
    private OsmDataLayer layer;
    private DataWatch watch;
    private DataStamp observed = DataStamp.INITIAL;
    private Optional<ScanSource> source = Optional.empty();
    private ReviewScanOptions options;
    private OsmProvenance provenance = OsmProvenance.UNKNOWN;
    private HostScope scope = EMPTY;
    private CancellationToken pendingScope;
    private boolean liveMode;
    private LiveBinding scanBinding;
    private Verification verification;
    private String liveNotice = "";

    HighwayReviewHost(MapFrame frame, ReviewHostServices services) {
        this(frame, services, null);
    }

    HighwayReviewHost(MapFrame frame, ReviewHostServices services, ReviewSample sample) {
        this.sample = sample;
        this.frame = frame;
        this.services = services;
        layers = frame.mapView.getLayerManager();
        options = sample == null ? PluginPreferences.loadReviewOptions() : new ReviewScanOptions(20, 6);
        highlight = new MapHighlight(frame.mapView);
        dialog = new HighwayReviewDialog(this, options, frame.mapView, sample != null);
        preparation = new ReviewTilePreparation(services.coordinator(), services.reader(), source -> {
            var capabilities = services.capabilities().resolve(source);
            return capabilities.localAnalysis().allowed() && capabilities.retention().allowed()
                    && capabilities.backgroundAcquisition().allowed() ? services.credentials().apply(source) : Optional.empty();
        });
        controller = new HighwayReviewController(preparation, services.capabilities(), services.reader(),
                allowCreation -> store.open(allowCreation), task -> {
                    if (liveMode) worker.execute(task);
                    else store.ready().thenRunAsync(task, worker);
                }, this::postOwner, dialog::update);
        frame.addToggleDialog(dialog);
        layers.addActiveLayerChangeListener(layerChanges);
        preferences.addPreferenceChangeListener(preferenceChanges);
        NavigatableComponent.addZoomChangeListener(viewportChanges);
        installShortcuts();
        refreshContext();
    }

    void open() {
        if (!closed) {
            refreshContext();
            frame.setDialogsPanelVisible(true);
            dialog.unfurlDialog();
        }
    }

    private void scheduleRefresh() {
        if (refreshQueued.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> {
                refreshQueued.set(false);
                if (!closed) refreshContext();
            });
        }
    }

    private void postOwner(Runnable task) {
        SwingUtilities.invokeLater(() -> {
            if (!closed) {
                refreshContext();
                task.run();
            }
        });
    }

    private void refreshContext() {
        long nextLayerVersion = layerEvent.get();
        OsmDataLayer nextLayer = sample == null ? layers.getEditLayer() : sample.layer();
        Optional<ScanSource> nextSource = sample == null ? services.activeSource() : Optional.of(sample.source());
        ReviewScanOptions nextOptions = sample == null ? PluginPreferences.loadReviewOptions() : options;
        boolean nextLive = sample == null && nextSource.filter(candidate -> {
            var capabilities = services.capabilities().resolve(candidate);
            return capabilities.localAnalysis().allowed() && capabilities.retention().allowed();
        }).isEmpty();
        boolean layerChanged = !initialized || nextLayerVersion != layerVersion || layer != nextLayer || liveMode != nextLive;
        if (!nextLive && store == null) store = new ReviewStoreLease(services.statusFile(), sample != null);
        if (layerChanged) {
            if (watch != null) watch.close();
            cancelScope();
            if (initialized && liveMode) controller.setLiveContext(null);
            if (!nextLive) {
                cancelVerification();
                scanBinding = null;
                liveNotice = "";
            }
            liveMode = nextLive;
            if (initialized && !liveMode) controller.setContext(null);
            initialized = true;
            layerVersion = nextLayerVersion;
            layer = nextLayer;
            watch = layer == null ? null : new DataWatch(layer.getDataSet(), this::scheduleRefresh);
            observed = DataStamp.INITIAL;
            scope = EMPTY;
        }
        if (liveMode) {
            refreshLiveContext(layerChanged, nextOptions);
            return;
        }
        if (layer == null) {
            cancelScope();
            if (layerChanged) controller.setContext(null);
            updateLiveControls();
            return;
        }
        updateLiveControls();

        DataStamp stamp = watch.stamp.get();
        boolean footprintChanged = layerChanged || observed.footprint() != stamp.footprint();
        boolean osmChanged = layerChanged || observed.osm() != stamp.osm();
        observed = stamp;

        OsmProvenance nextProvenance = services.provenance().apply(layer);
        boolean sourceChanged = !source.equals(nextSource);
        boolean contextChanged = osmChanged || !options.equals(nextOptions) || provenance != nextProvenance;
        source = nextSource;
        options = nextOptions;
        provenance = nextProvenance;
        if (osmChanged) revision++;
        if (footprintChanged || sourceChanged) {
            scope = footprintChanged ? EMPTY : new HostScope(scope.downloaded(), Set.of());
            publishContext();
            loadScope();
        } else if (contextChanged) {
            publishContext();
        }
    }

    private void refreshLiveContext(boolean layerChanged, ReviewScanOptions nextOptions) {
        source = Optional.empty();
        boolean optionsChanged = !options.equals(nextOptions);
        options = nextOptions;
        DataStamp stamp = watch == null ? DataStamp.INITIAL : watch.stamp.get();
        boolean invalidScan = scanBinding != null && (!stillCurrent(scanBinding) || optionsChanged);
        boolean invalidVerification = verification != null && !stillCurrent(verification.binding());
        if (layerChanged || !stamp.equals(observed) || invalidScan) {
            if (scanBinding != null) liveNotice = tr("The review context changed. Click Scan this view again.");
            revision++;
            observed = stamp;
            scanBinding = null;
            controller.setLiveContext(layer == null ? null : new Context(layer, Optional.empty(), EMPTY.downloaded(),
                    revision, options, Set.of(), OsmProvenance.UNKNOWN));
        }
        if (invalidVerification) {
            cancelVerification();
            liveNotice = tr("The verification context changed. Verify OSM coverage for this view again.");
        }
        updateLiveControls();
    }

    private void updateLiveControls() {
        dialog.liveControls(liveMode, layer != null, verification != null, liveNotice);
    }

    private boolean stillCurrent(LiveBinding binding) {
        try {
            return liveMode && watch != null && binding.watch() == watch
                    && binding.stamp().equals(watch.stamp.get()) && binding.layerEvent() == layerEvent.get()
                    && binding.api().equals(services.verificationApiIdentity()) && isLiveViewCurrent(binding.captured());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static Context liveScanContext(LiveBinding binding, long revision, ReviewScanOptions options) {
        var captured = binding.captured();
        return new Context(captured.editLayer(), Optional.of(captured.display().source()), captured.display().viewport(),
                revision, options, Set.of(), OsmProvenance.UNKNOWN);
    }

    private LiveBinding bindLiveAction() {
        try {
            var stamp = watch == null ? DataStamp.INITIAL : watch.stamp.get();
            long editLayerEvent = layerEvent.get();
            return new LiveBinding(captureLiveView(), watch, stamp, editLayerEvent, services.verificationApiIdentity());
        } catch (ReviewHostServices.LiveViewUnavailable unavailable) {
            liveNotice = unavailable.getMessage();
        } catch (RuntimeException unavailable) {
            liveNotice = tr("The view could not be captured. Wait for the map to render, then try again.");
        }
        updateLiveControls();
        return null;
    }

    private void publishContext() {
        controller.setContext(new Context(layer, source, scope.downloaded(), revision, options,
                scope.eligibleAddresses(), provenance));
    }

    private void loadScope() {
        cancelScope();
        CancellationToken token = new CancellationToken();
        pendingScope = token;
        OsmDataLayer capturedLayer = layer;
        Optional<ScanSource> capturedSource = source.filter(candidate ->
                services.capabilities().resolve(candidate).localAnalysis().allowed());
        worker.execute(() -> {
            try {
                HostScope captured = capturedSource.isPresent()
                        ? new HostScope(ReviewScanSnapshot.captureScope(capturedLayer, capturedSource.get(), token))
                        : resetScope(capturedLayer);
                acceptScope(token, captured, Failure.NONE);
            } catch (CancellationException ignored) {
                // A replacement context owns the panel.
            } catch (ReviewScanSnapshot.CapacityException capacity) {
                acceptScope(token, resetScope(capturedLayer), Failure.CAPACITY);
            } catch (ReviewScanSnapshot.CoordinateSupportException unsupported) {
                acceptScope(token, resetScope(capturedLayer), Failure.UNSUPPORTED_COORDINATES);
            } catch (RuntimeException unavailable) {
                acceptScope(token, EMPTY, Failure.SNAPSHOT_FAILED);
            }
        });
    }

    private static HostScope resetScope(OsmDataLayer layer) {
        Area area = layer.getDataSet().getDataSourceArea();
        return area == null ? EMPTY : new HostScope(new Footprint(area), Set.of());
    }

    private void acceptScope(CancellationToken token, HostScope captured, Failure reason) {
        postOwner(() -> {
            if (pendingScope != token || token.isCancelled()) return;
            pendingScope = null;
            scope = captured;
            publishContext();
            controller.scopeUnavailable(reason);
        });
    }

    private void cancelScope() {
        if (pendingScope != null) pendingScope.cancel();
        pendingScope = null;
    }

    private void updatePriority() {
        if (source.isPresent()) controller.viewportChanged(viewport());
    }

    private ViewportPriority viewport() {
        int side = 1 << source.orElseThrow().zoom();
        var position = frame.mapView.getLatLon(frame.mapView.getWidth() / 2.0, frame.mapView.getHeight() / 2.0);
        if (position == null || !position.isValid()) return new ViewportPriority(side / 2.0, side / 2.0);
        double lat = Math.toRadians(Math.max(-85.0511287798066, Math.min(85.0511287798066, position.lat())));
        double x = (position.lon() + 180) / 360 * side;
        double y = (1 - Math.log(Math.tan(lat) + 1 / Math.cos(lat)) / Math.PI) / 2 * side;
        return new ViewportPriority(x, y);
    }

    ReviewHostServices.LiveView captureLiveView() {
        return ReviewHostServices.captureLiveView(frame.mapView);
    }

    boolean isLiveViewCurrent(ReviewHostServices.LiveView captured) {
        return !closed && ReviewHostServices.isLiveViewCurrent(frame.mapView, captured);
    }

    @Override public void prepare() {
        refreshContext();
        if (!liveMode && source.isPresent()) controller.prepare(viewport());
    }
    @Override public void cancelPreparation() { controller.cancelPreparation(); }
    @Override public void scan() {
        refreshContext();
        if (!liveMode) {
            controller.requestScan();
            return;
        }
        cancelVerification();
        controller.cancelScan();
        var binding = bindLiveAction();
        if (binding == null) return;
        scanBinding = binding;
        liveNotice = "";
        updateLiveControls();
        var captured = binding.captured();
        controller.requestLiveScan(liveScanContext(binding, revision, options), captured.display().registration(),
                (context, reader, token) -> services.captureLiveScan(captured, context.options(), reader, token,
                        HighwayGapDetector.comparisonSupport(context.options())),
                () -> scanBinding == binding && stillCurrent(binding));
    }

    @Override public void verifyOsmCoverage() {
        refreshContext();
        if (!liveMode || verification != null) return;
        var binding = bindLiveAction();
        if (binding == null) return;
        controller.cancelScan();
        var next = new Verification(binding, new CancellationToken());
        verification = next;
        liveNotice = tr("Verifying OSM coverage for the clicked view…");
        updateLiveControls();
        try {
            worker.execute(() -> verifyCoverage(next));
        } catch (RejectedExecutionException unavailable) {
            finishVerification(next, null);
        }
    }

    private void verifyCoverage(Verification attempt) {
        try {
            var binding = attempt.binding();
            var plan = services.planVerification(binding.captured(), attempt.token());
            if (!binding.api().equals(plan.apiIdentity()) || !binding.api().equals(services.verificationApiIdentity())
                    || !binding.stamp().equals(binding.watch().stamp.get()) || binding.layerEvent() != layerEvent.get()) {
                postOwner(() -> verificationContextChanged(attempt));
                return;
            }
            var result = services.verify(plan, attempt.token());
            postOwner(() -> finishVerification(attempt, result));
        } catch (CancellationException ignored) {
            // The replacement action or closed panel owns the state.
        } catch (RuntimeException unavailable) {
            postOwner(() -> finishVerification(attempt, null));
        }
    }

    private void verificationContextChanged(Verification attempt) {
        if (verification != attempt) return;
        cancelVerification();
        liveNotice = tr("The verification context changed. Verify OSM coverage for this view again.");
        updateLiveControls();
    }

    private void finishVerification(Verification attempt, ReviewOsmCoverage.Result result) {
        if (verification != attempt || attempt.token().isCancelled()) return;
        verification = null;
        try {
            if (result == null) {
                liveNotice = tr("OSM verification failed. Check the connection and try verification again.");
            } else if (!stillCurrent(attempt.binding())
                    || !services.acceptVerification(attempt.binding().captured(), result, attempt.token())) {
                liveNotice = tr("The verification context changed. Verify OSM coverage for this view again.");
            } else {
                liveNotice = verificationMessage(result);
            }
        } catch (RuntimeException unavailable) {
            liveNotice = tr("OSM verification could not be saved for this session. Try verification again.");
        }
        updateLiveControls();
    }

    private static String verificationMessage(ReviewOsmCoverage.Result result) {
        if (result.issues().isEmpty() && !result.verified().area().isEmpty())
            return tr("OSM coverage verified for this view. Click Scan this view.");
        String prefix = result.verified().area().isEmpty() ? tr("OSM coverage unverified.") : tr("OSM coverage partly verified.");
        String steps = result.issues().stream().map(ReviewOsmCoverage.Issue::reason).distinct().map(reason -> switch (reason) {
            case NO_RECORDED_COVERAGE, NO_MATCHING_OSM_EVIDENCE, UNEXPLAINED_HIGHWAY ->
                tr("Download the visible area from the active OSM API and verify again.");
            case ZOOM_IN -> tr("Zoom in and verify again.");
            case WRONG_SERVER -> tr("Use the OSM API configured for this data and verify again.");
            case TRANSFER_FAILED, INCOMPLETE_RESPONSE -> tr("Check the OSM API connection and verify again.");
            case UNRESOLVED_CONFLICT -> tr("Resolve the OSM conflicts and verify again.");
            case VERIFICATION_REQUIRED -> tr("Verify OSM coverage for this view again.");
        }).distinct().collect(java.util.stream.Collectors.joining(" "));
        if (!result.verified().area().isEmpty()) steps += " " + tr("Click Scan this view to assess verified areas.");
        return prefix + " " + steps.strip();
    }

    private void cancelVerification() {
        if (verification != null) {
            verification.token().cancel();
            verification = null;
        }
    }

    @Override public void cancelScan() {
        if (verification != null) {
            cancelVerification();
            liveNotice = tr("OSM verification cancelled. Click Verify OSM coverage for this view to retry.");
            updateLiveControls();
        }
        controller.cancelScan();
    }

    @Override public void hidden() {
        if (liveMode) cancelScan();
    }
    @Override public void options(ReviewScanOptions updated) {
        if (sample == null) PluginPreferences.saveReviewOptions(updated);
        else { options = updated; publishContext(); }
        refreshContext();
    }
    @Override public void filter(Optional<ReviewStatus> status) { controller.setFilter(status); }
    @Override public void select(AreaKey key) { refreshContext(); controller.select(key); }
    @Override public void navigate(int direction) { refreshContext(); controller.navigate(direction); }
    @Override public void mark(ReviewStatus status) { refreshContext(); controller.markSelected(status); }
    @Override public Optional<ResetConfirmation> previewReset(ResetScope resetScope) {
        refreshContext();
        return controller.previewReset(resetScope);
    }
    @Override public void confirmReset(ResetConfirmation confirmation) {
        refreshContext();
        controller.confirmReset(confirmation);
    }
    @Override public void focus(Row row) { highlight.focus(row); }
    @Override public void refreshHighlight(Row row) { highlight.refresh(row); }
    @Override public void clearHighlight() { highlight.clear(); }
    @Override public void coverage(Footprint footprint) { highlight.coverage(footprint); }

    private void installShortcuts() {
        installShortcut(ReviewShortcut.NEXT, KeyEvent.VK_RIGHT, tr("Missing highway review: Next"));
        installShortcut(ReviewShortcut.PREVIOUS, KeyEvent.VK_LEFT, tr("Missing highway review: Previous"));
        installShortcut(ReviewShortcut.IGNORE, KeyEvent.VK_I, tr("Missing highway review: Ignore"));
        installShortcut(ReviewShortcut.DONE, KeyEvent.VK_E, tr("Missing highway review: Done"));
    }

    private void installShortcut(ReviewShortcut operation, int key, String label) {
        String id = "wayheatmaptracer:review-" + operation.name().toLowerCase(java.util.Locale.ROOT);
        boolean occupied = Shortcut.findShortcut(key, ALT_SHIFT).filter(existing ->
                !existing.getShortText().equals(id)).isPresent();
        Shortcut shortcut = Shortcut.registerShortcut(id, label, key, occupied ? Shortcut.NONE : Shortcut.ALT_SHIFT);
        if (shortcut.getKeyStroke() == null || MainApplication.getRegisteredActionShortcut(shortcut) != null) return;
        Action action = new AbstractAction(label) {
            @Override public boolean isEnabled() {
                Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                return !closed && dialog.isDialogShowing() && dialog.isShowing() && focus != null
                        && !(focus instanceof JTextComponent)
                        && (focus == frame.mapView || SwingUtilities.isDescendingFrom(focus, frame.mapView)
                        || SwingUtilities.isDescendingFrom(focus, dialog));
            }

            @Override public void actionPerformed(ActionEvent event) {
                dialog.runShortcut(operation, KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
            }
        };
        MainApplication.registerActionShortcut(action, shortcut);
        shortcuts.put(shortcut, action);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        cancelScope();
        cancelVerification();
        layers.removeActiveLayerChangeListener(layerChanges);
        preferences.removePreferenceChangeListener(preferenceChanges);
        NavigatableComponent.removeZoomChangeListener(viewportChanges);
        if (watch != null) watch.close();
        shortcuts.forEach((shortcut, action) -> {
            if (MainApplication.getRegisteredActionShortcut(shortcut) == action)
                MainApplication.unregisterActionShortcut(action, shortcut);
        });
        shortcuts.clear();
        controller.close();
        preparation.close();
        if (store != null) worker.execute(store::release);
        worker.shutdown();
        // JOSM destroys the old frame's dialogs before notifying MapFrameListener.
        if (frame.getToggleDialog(HighwayReviewDialog.class) == dialog) frame.removeToggleDialog(dialog);
        dialog.destroy();
        highlight.close();
    }

    private record LiveBinding(ReviewHostServices.LiveView captured, DataWatch watch, DataStamp stamp, long layerEvent,
                               ReviewOsmCoverage.ApiIdentity api) { }

    private record Verification(LiveBinding binding, CancellationToken token) { }

    private record HostScope(Footprint downloaded, Set<ManagedTileAddress> eligibleAddresses) {
        private HostScope(Scope scope) {
            this(scope.downloaded(), Set.copyOf(scope.eligibleAddresses()));
        }
    }

    private record DataStamp(long osm, long footprint) {
        private static final DataStamp INITIAL = new DataStamp(0, 0);
    }

    /** Listener callbacks carry counters only. The EDT never acquires the dataset lock. */
    private static final class DataWatch implements AutoCloseable {
        private final DataSet data;
        private final Runnable changed;
        private final AtomicReference<DataStamp> stamp = new AtomicReference<>(DataStamp.INITIAL);
        private final DataSetListenerAdapter edits = new DataSetListenerAdapter(event -> invalidate(false));
        private final DataSourceListener sources = event -> invalidate(true);
        private final IConflictListener conflicts = new IConflictListener() {
            @Override public void onConflictsAdded(ConflictCollection changes) { invalidate(false); }
            @Override public void onConflictsRemoved(ConflictCollection changes) { invalidate(false); }
        };

        DataWatch(DataSet data, Runnable changed) {
            this.data = Objects.requireNonNull(data);
            this.changed = changed;
            data.addDataSetListener(edits);
            data.addDataSourceListener(sources);
            data.getConflicts().addConflictListener(conflicts);
        }

        private void invalidate(boolean boundsChanged) {
            stamp.updateAndGet(previous -> new DataStamp(previous.osm() + 1,
                    previous.footprint() + (boundsChanged ? 1 : 0)));
            changed.run();
        }

        @Override public void close() {
            data.removeDataSetListener(edits);
            data.removeDataSourceListener(sources);
            data.getConflicts().removeConflictListener(conflicts);
        }
    }
}
