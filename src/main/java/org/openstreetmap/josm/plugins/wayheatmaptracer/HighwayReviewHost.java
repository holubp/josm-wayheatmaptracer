package org.openstreetmap.josm.plugins.wayheatmaptracer;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.beans.PropertyChangeListener;
import java.util.List;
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
import jakarta.json.Json;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewDebugSession;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanEvidence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewFindingViewport;
import javax.swing.Action;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.JTextComponent;

import org.openstreetmap.josm.data.conflict.ConflictCollection;
import org.openstreetmap.josm.data.conflict.IConflictListener;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DataSourceListener;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.NavigatableComponent;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.layer.LayerManager;
import org.openstreetmap.josm.gui.layer.MainLayerManager;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.layer.imagery.TileSourceDisplaySettings.DisplaySettingsChangeListener;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.ManagedHeatmapLayer;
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
    private final String pluginVersion;
    private final ReviewTilePreparation preparation;
    private ReviewFieldRecorder recorder;
    private volatile Thread reviewWorkerThread;
    private ReviewStoreLease store;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "wayheatmaptracer-highway-review");
        reviewWorkerThread = thread;
        thread.setDaemon(true);
        return thread;
    });
    private final IPreferences preferences = Config.getPref();
    private final Map<Shortcut, Action> shortcuts = new LinkedHashMap<>();
    private final AtomicBoolean refreshQueued = new AtomicBoolean();
    private final AtomicLong layerEvent = new AtomicLong();
    private final AtomicLong apiEvent = new AtomicLong();
    private final MainLayerManager.ActiveLayerChangeListener layerChanges = event -> {
        if (event.getPreviousDataLayer() != event.getSource().getEditLayer()) {
            layerEvent.incrementAndGet();
            scheduleRefresh();
        }
    };
    private final PropertyChangeListener imageryVisibilityChanges = event -> {
        if (Layer.VISIBLE_PROP.equals(event.getPropertyName()) || Layer.OPACITY_PROP.equals(event.getPropertyName()))
            scheduleRefresh();
    };
    private final DisplaySettingsChangeListener imageryRegistrationChanges = event -> {
        if ("displacement".equals(event.getChangedSetting())) scheduleRefresh();
    };
    private final LayerManager.LayerChangeListener imageryChanges = new LayerManager.LayerChangeListener() {
        @Override public void layerAdded(LayerManager.LayerAddEvent event) {
            if (event.getAddedLayer() instanceof ManagedHeatmapLayer imagery) {
                watchImagery(imagery);
                scheduleRefresh();
            }
        }

        @Override public void layerRemoving(LayerManager.LayerRemoveEvent event) {
            if (event.getRemovedLayer() instanceof ManagedHeatmapLayer imagery) {
                unwatchImagery(imagery);
                scheduleRefresh();
            }
        }

        @Override public void layerOrderChanged(LayerManager.LayerOrderChangeEvent event) { }
    };
    private final PreferenceChangedListener preferenceChanges = event -> {
        if ("osm-server.url".equals(event.getKey())) {
            apiEvent.incrementAndGet();
            scheduleRefresh();
        } else if (PluginPreferences.isReviewContextPreference(event.getKey())) scheduleRefresh();
    };
    private final Timer viewportRefresh = new Timer(50, event -> updateViewport());
    private final AtomicBoolean viewportUpdateQueued = new AtomicBoolean();
    private final NavigatableComponent.ZoomChangeListener viewportChanges = this::scheduleViewportUpdate;
    private final ComponentAdapter mapResizes = new ComponentAdapter() {
        @Override public void componentResized(ComponentEvent event) { scheduleViewportUpdate(); }
    };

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
    private final boolean liveMode;
    private LiveBinding scanBinding;
    private Verification verification;
    private String liveNotice = "";
    private String scanCoverageDetail = "";

    HighwayReviewHost(MapFrame frame, ReviewHostServices services, ReviewSample sample, String pluginVersion) {
        this.pluginVersion = pluginVersion;
        this.sample = sample;
        this.frame = frame;
        this.services = services;
        liveMode = sample == null && services.liveViewReview();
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
                }, this::postOwner, view -> {
                    dialog.update(view);
                    if (liveMode) updateLiveControls();
                });
        if (liveMode) recorder = new ReviewFieldRecorder(frame.mapView, dialog, services, this::captureLiveView,
                layers::getEditLayer, controller::view, () -> reviewWorkerThread, worker, pluginVersion);
        controller.setProgressListener(SwingUtilities::invokeLater, dialog::scanProgress);
        frame.addToggleDialog(dialog);
        layers.addActiveLayerChangeListener(layerChanges);
        if (liveMode) {
            layers.addLayerChangeListener(imageryChanges);
            layers.getLayersOfType(ManagedHeatmapLayer.class).forEach(this::watchImagery);
        }
        preferences.addPreferenceChangeListener(preferenceChanges);
        viewportRefresh.setRepeats(false);
        NavigatableComponent.addZoomChangeListener(viewportChanges);
        frame.mapView.addComponentListener(mapResizes);
        installShortcuts();
        refreshContext();
    }

    void open() {
        if (!closed) {
            refreshFindingContext();
            frame.setDialogsPanelVisible(true);
            dialog.unfurlDialog();
        }
    }

    private void watchImagery(ManagedHeatmapLayer imagery) {
        imagery.addPropertyChangeListener(imageryVisibilityChanges);
        imagery.getDisplaySettings().addSettingsChangeListener(imageryRegistrationChanges);
    }

    private void unwatchImagery(ManagedHeatmapLayer imagery) {
        imagery.removePropertyChangeListener(imageryVisibilityChanges);
        imagery.getDisplaySettings().removeSettingsChangeListener(imageryRegistrationChanges);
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
        ReviewScanOptions nextOptions = sample == null ? PluginPreferences.loadReviewOptions() : options;
        boolean layerChanged = !initialized || nextLayerVersion != layerVersion || layer != nextLayer;
        if (!liveMode && store == null) store = new ReviewStoreLease(services.statusFile(), sample != null);
        if (layerChanged) {
            if (watch != null) watch.close();
            cancelScope();
            if (initialized) {
                if (liveMode) controller.setLiveContext(null);
                else controller.setContext(null);
            }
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

        Optional<ScanSource> nextSource = sample == null ? services.activeSource() : Optional.of(sample.source());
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
        // Keep the original scan stamp for review. Verification and new scans still require
        // a current visible display and an unchanged data revision, including at publication.
        boolean keepReview = scanBinding != null && !optionsChanged && !layerChanged
                && controller.retainedLiveReview().isPresent() && ownsCompletedReview(scanBinding, stamp);
        boolean invalidScan = scanBinding != null && (optionsChanged || layerChanged
                || (!keepReview || controller.view().actions().canCancelScan()) && !stillCurrent(scanBinding));
        if (keepReview && invalidScan) controller.cancelScan();
        boolean invalidVerification = verification != null && (!stillCurrent(verification.binding())
                || optionsChanged && verification.forScan());
        if (layerChanged || !stamp.equals(observed) || invalidScan && !keepReview) {
            boolean osmChanged = !layerChanged && stamp.osm() != observed.osm();
            String change = layerChanged ? "edit-layer" : osmChanged ? "osm-data"
                    : optionsChanged ? "scan-settings" : "review-context";
            if (recorder != null && recorder.recording()) recorder.event("review-context-changed", Json.createObjectBuilder()
                    .add("osmRevision", stamp.osm()).add("downloadBoundsRevision", stamp.footprint())
                    .add("scanInvalidated", invalidScan).add("editLayerChanged", layerChanged).add("change", change));
            if (invalidScan && !keepReview) {
                if (osmChanged) liveNotice = tr("OSM data changed. Click Scan this view again.");
                else if (optionsChanged && !layerChanged)
                    liveNotice = tr("Scan settings changed. Click Scan this view again.");
                else liveNotice = tr("The review context changed. Click Scan this view again.");
            }
            revision++;
            observed = stamp;
            if (!keepReview) {
                scanBinding = null;
                controller.setLiveContext(layer == null ? null : new Context(layer, Optional.empty(), EMPTY.downloaded(),
                        revision, options, Set.of(), OsmProvenance.UNKNOWN));
            } else {
                liveNotice = "";
            }
        }
        if (invalidVerification) {
            cancelVerification();
            if (!invalidScan) liveNotice = tr("The review context changed. Click Scan this view again.");
        }
        updateLiveControls();
    }

    private boolean reviewLayerHidden() {
        if (scanBinding == null || controller.retainedLiveReview().isEmpty()) return false;
        var imagery = scanBinding.captured().imageryLayer();
        return !imagery.isVisible() || imagery.getOpacity() <= 0;
    }

    private boolean retainedReviewOsmChanged() {
        return scanBinding != null
                && controller.retainedLiveReview().filter(previous -> previous.osmRevision() != revision).isPresent();
    }

    private void updateLiveControls() {
        String notice = liveNotice;
        if (notice.isEmpty() && reviewLayerHidden()) {
            notice = tr("Show a managed Strava heatmap layer before scanning.");
        }
        if (verification == null && !controller.view().actions().canCancelScan() && retainedReviewOsmChanged()) {
            notice = tr("OSM data changed. Showing previous findings. Scan this view to update.")
                    + (notice.isEmpty() ? "" : " " + notice);
        }
        dialog.liveControls(liveMode, layer != null, verification != null, notice,
                verification != null && verification.forScan(), scanBinding == null ? "" : scanCoverageDetail);
        if (recorder != null) recorder.refresh();
    }

    @Override public void startRecording() { if (recorder != null) recorder.start(); }
    @Override public void saveRecording() { if (recorder != null) recorder.chooseSave(); }
    @Override public void labelFinding() {
        if (recorder != null && currentSelectionUnchanged()) recorder.label();
    }
    @Override public void discardRecording() { if (recorder != null) recorder.confirmEnd(); }

    private boolean ownsCompletedReview(LiveBinding binding, DataStamp stamp) {
        try {
            return !closed && binding.watch() == watch && binding.stamp().footprint() == stamp.footprint()
                    && binding.apiEvent() == apiEvent.get() && binding.api().equals(services.verificationApiIdentity())
                    && ReviewHostServices.ownsCompletedReview(frame.mapView, binding.captured());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean stillCurrent(LiveBinding binding) {
        try {
            return isLiveViewCurrent(binding.captured())
                    && binding.api().equals(services.verificationApiIdentity()) && revisionCurrent(binding);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Reads only revision counters and owner identity while the imagery lease holds its publication lock. */
    private boolean revisionCurrent(LiveBinding binding) {
        return !closed && watch != null && binding.watch() == watch
                && binding.stamp().equals(watch.stamp.get()) && binding.layerEvent() == layerEvent.get()
                && binding.apiEvent() == apiEvent.get();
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
            long osmApiEvent = apiEvent.get();
            return new LiveBinding(captureLiveView(), watch, stamp, editLayerEvent, osmApiEvent,
                    services.verificationApiIdentity());
        } catch (ReviewHostServices.LiveViewUnavailable unavailable) {
            recordException("display-unavailable", unavailable);
            // A hidden layer has a transient instruction, derived from visibility in updateLiveControls.
            liveNotice = reviewLayerHidden() ? "" : unavailable.getMessage();
        } catch (RuntimeException unavailable) {
            recordException("display-capture-failed", unavailable);
            liveNotice = tr("The view could not be captured. Wait for the map to render, then try again.");
        }
        updateLiveControls();
        return null;
    }

    private void recordException(String stage, Throwable error) {
        if (recorder != null && recorder.recording()) recorder.event(stage, Json.createObjectBuilder()
                .add("exception", ReviewDebugSession.safeException(error)));
    }

    private Footprint clickedViewport() {
        var map = frame.mapView;
        var a = map.getLatLon(0, 0);
        var b = map.getLatLon(map.getWidth(), map.getHeight());
        if (a == null || b == null || !a.isValid() || !b.isValid() || a.lon() > b.lon()) return null;
        return new Footprint(new Area(new java.awt.geom.Rectangle2D.Double(a.lon(), Math.min(a.lat(), b.lat()),
                b.lon() - a.lon(), Math.abs(a.lat() - b.lat()))));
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

    private void scheduleViewportUpdate() {
        if (viewportUpdateQueued.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> {
                viewportUpdateQueued.set(false);
                if (!closed && !viewportRefresh.isRunning()
                        && (controller.view().inViewOnly() || !liveMode)) viewportRefresh.start();
            });
        }
    }

    private void updateViewport() {
        if (closed) return;
        updateFindingViewport();
        if (!liveMode && source.isPresent()) controller.viewportChanged(viewport());
    }

    private void updateFindingViewport() {
        if (controller.view().inViewOnly()) controller.setFindingViewport(findingViewport());
    }

    private ReviewFindingViewport findingViewport() {
        var map = frame.mapView;
        if (map.getWidth() <= 0 || map.getHeight() <= 0) return null;
        var bounds = map.getProjectionBounds();
        return ReviewFindingViewport.projected(new Rectangle2D.Double(bounds.minEast, bounds.minNorth,
                bounds.maxEast - bounds.minEast, bounds.maxNorth - bounds.minNorth), map.getProjection());
    }

    private void refreshFindingContext() {
        refreshContext();
        updateFindingViewport();
    }

    private boolean currentSelectionUnchanged() {
        var before = controller.view().selectedRows();
        refreshFindingContext();
        return !before.isEmpty() && before.equals(controller.view().selectedRows());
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
        if (verification != null) return;
        controller.cancelScan();
        var binding = bindLiveAction();
        var evidence = recorder.scan(binding == null ? null : binding.captured(), options,
                binding == null && recorder.recording() ? clickedViewport() : null);
        if (binding == null) {
            if (evidence != null) {
                evidence.phase("display-unavailable");
                evidence.finished(new ReviewScanEvidence.Outcome(
                        HighwayReviewController.ScanState.FAILED, Failure.SNAPSHOT_FAILED, false, false));
            }
            return;
        }
        if (evidence != null) evidence.phase("checking-osm-coverage");
        startVerification(binding, true, evidence);
    }

    private void startVerifiedScan(Verification attempt, String notice) {
        var binding = attempt.binding();
        scanBinding = binding;
        liveNotice = "";
        scanCoverageDetail = notice;
        updateLiveControls();
        var captured = binding.captured();
        controller.requestLiveScan(liveScanContext(binding, revision, options), captured.display().registration(),
                (context, reader, token) -> services.captureLiveScan(captured, context.options(), reader, token,
                        HighwayGapDetector.comparisonSupport(context.options())),
                () -> scanBinding == binding && stillCurrent(binding),
                () -> scanBinding == binding && revisionCurrent(binding),
                captured.editLayer().getDataSet(), attempt.evidence());
    }

    @Override public void verifyOsmCoverage() {
        refreshContext();
        if (!liveMode || verification != null) return;
        var binding = bindLiveAction();
        if (binding == null) return;
        controller.cancelScan();
        startVerification(binding, false, null);
    }

    private void startVerification(LiveBinding binding, boolean forScan, ReviewScanEvidence.Recording evidence) {
        var next = new Verification(binding, new CancellationToken(), recorder.verificationObserver(), forScan, evidence);
        if (next.observer() != null) recorder.event("osm-verification-requested", Json.createObjectBuilder()
                .add("forScan", forScan)
                .add("viewportLonLatRings", ReviewDebugSession.rings(binding.captured().display().viewport())));
        verification = next;
        liveNotice = forScan ? tr("Checking OSM coverage before scanning…") : tr("Verifying OSM coverage for the clicked view…");
        updateLiveControls();
        try {
            worker.execute(() -> verifyCoverage(next));
        } catch (RejectedExecutionException unavailable) {
            verificationFailed(next);
        }
    }

    private void verifyCoverage(Verification attempt) {
        try {
            var binding = attempt.binding();
            var pending = services.planVerification(binding.captured(), attempt.token(), attempt.forScan());
            if (!binding.api().equals(services.verificationApiIdentity())
                    || !binding.stamp().equals(binding.watch().stamp.get()) || binding.layerEvent() != layerEvent.get()
                    || binding.apiEvent() != apiEvent.get()
                    || pending.isPresent() && !binding.api().equals(pending.get().apiIdentity())) {
                postOwner(() -> verificationContextChanged(attempt));
                return;
            }
            if (pending.isEmpty()) {
                postOwner(() -> {
                    if (verification != attempt || attempt.token().isCancelled()) return;
                    if (!stillCurrent(binding)) {
                        verificationContextChanged(attempt);
                        return;
                    }
                    verification = null;
                    if (attempt.observer() != null) recorder.event("osm-verification-reused", Json.createObjectBuilder());
                    startVerifiedScan(attempt, "");
                });
                return;
            }
            var result = services.verify(pending.get(), attempt.token(), attempt.observer());
            var validated = services.validateVerification(binding.captured(), result, attempt.token());
            if (validated.isEmpty()) {
                postOwner(() -> verificationContextChanged(attempt));
                return;
            }
            boolean hasCoverage = validated.get().hasVerifiedArea(binding.captured().display().viewport());
            String message = verificationMessage(result, attempt.forScan(), hasCoverage);
            boolean scan = attempt.forScan() && hasCoverage;
            postOwner(() -> {
                if (verification == attempt && attempt.observer() != null) {
                    var reasons = Json.createArrayBuilder();
                    result.issues().forEach(issue -> reasons.add(issue.reason().name()));
                    recorder.event("osm-verification-result", Json.createObjectBuilder()
                            .add("issues", reasons).add("verifiedLonLatRings", ReviewDebugSession.rings(result.verified())));
                }
                finishVerification(attempt, validated.get(), message, scan);
            });
        } catch (CancellationException ignored) {
            if (!attempt.token().isCancelled()) postOwner(() -> verificationFailed(attempt));
        } catch (RuntimeException unavailable) {
            postOwner(() -> {
                if (verification == attempt) recordException("osm-verification-exception", unavailable);
                verificationFailed(attempt);
            });
        }
    }

    private void verificationContextChanged(Verification attempt) {
        if (verification != attempt) return;
        cancelVerification();
        liveNotice = tr("The verification context changed. Verify OSM coverage for this view again.");
        updateLiveControls();
    }

    private void verificationFailed(Verification attempt) {
        if (verification != attempt || attempt.token().isCancelled()) return;
        verification = null;
        attempt.finishWithoutScan(false);
        liveNotice = tr("OSM verification failed. Check the connection and try verification again.");
        updateLiveControls();
    }

    private void finishVerification(Verification attempt, ReviewOsmCoverage.ValidatedReceipt receipt, String message, boolean scan) {
        if (verification != attempt || attempt.token().isCancelled()) return;
        var binding = attempt.binding();
        try {
            if (!stillCurrent(binding) || !services.publishVerification(binding.captured(), receipt,
                    () -> verification == attempt && revisionCurrent(binding), attempt.token())) {
                verificationContextChanged(attempt);
                return;
            }
            controller.invalidateLiveCoverage(binding.captured().display().viewport());
        } catch (RuntimeException unavailable) {
            recordException("osm-verification-publication", unavailable);
            verificationFailed(attempt);
            return;
        }
        verification = null;
        if (scan) {
            startVerifiedScan(attempt, message);
        } else {
            attempt.finishWithoutScan(false);
            liveNotice = message;
            updateLiveControls();
        }
    }

    private static String verificationMessage(ReviewOsmCoverage.Result result, boolean forScan, boolean hasCoverage) {
        if (result.issues().isEmpty() && hasCoverage)
            return forScan ? "" : tr("OSM coverage verified for this view. Click Scan this view.");
        String prefix = hasCoverage ? tr("OSM coverage partly verified.") : tr("OSM coverage unverified.");
        String steps = result.issues().stream().map(ReviewOsmCoverage.Issue::reason).distinct().map(reason -> switch (reason) {
            case NO_RECORDED_COVERAGE, UNEXPLAINED_HIGHWAY ->
                tr("Download the visible area from the active OSM API and verify again.");
            case NO_MATCHING_OSM_EVIDENCE ->
                tr("The download origin cannot be confirmed. Include an unchanged mapped highway node in the area you verify, or leave it unassessed.");
            case ZOOM_IN -> tr("Zoom in and verify again.");
            case WRONG_SERVER -> tr("Use the OSM API configured for this data and verify again.");
            case TRANSFER_FAILED, INCOMPLETE_RESPONSE -> tr("Check the OSM API connection and verify again.");
            case UNRESOLVED_CONFLICT -> tr("Resolve the OSM conflicts and verify again.");
            case VERIFICATION_REQUIRED -> tr("Verify OSM coverage for this view again.");
        }).distinct().collect(java.util.stream.Collectors.joining(" "));
        if (!forScan && hasCoverage) steps += " " + tr("Click Scan this view to assess verified areas.");
        return prefix + " " + steps.strip();
    }

    private void cancelVerification() {
        if (verification != null) {
            if (recorder != null) recorder.event("osm-verification-cancelled", Json.createObjectBuilder());
            verification.token().cancel();
            verification.finishWithoutScan(true);
            verification = null;
        }
    }

    @Override public void cancelScan() {
        if (verification != null) {
            cancelVerification();
            liveNotice = tr("OSM verification cancelled. Click Scan this view to retry.");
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
    @Override public void filter(Optional<ReviewStatus> status) {
        if (recorder != null) recorder.event("finding-filter", Json.createObjectBuilder().add("status", status.map(Enum::name).orElse("ALL")));
        refreshFindingContext();
        controller.setFilter(status);
    }
    @Override public void reasonFilter(Optional<Reason> reason) {
        refreshFindingContext();
        controller.setReasonFilter(reason);
    }
    @Override public void inViewOnly(boolean enabled) {
        refreshContext();
        controller.setInViewOnly(enabled, enabled ? findingViewport() : null);
    }
    @Override public void select(AreaKey key) {
        refreshFindingContext();
        controller.select(key);
    }
    @Override public void selectAreas(List<AreaKey> keys, AreaKey lead) {
        var before = controller.view();
        refreshFindingContext();
        if (keys.isEmpty() || controller.view() == before) controller.selectAreas(keys, lead);
    }
    @Override public void navigate(int direction) {
        var before = controller.view();
        refreshFindingContext();
        if (controller.view() == before) controller.navigate(direction);
    }
    @Override public void mark(ReviewStatus status) {
        if (currentSelectionUnchanged()) controller.markSelected(status);
    }
    @Override public Optional<ResetConfirmation> previewReset(ResetScope resetScope) {
        refreshContext();
        return controller.previewReset(resetScope);
    }
    @Override public void confirmReset(ResetConfirmation confirmation) {
        refreshContext();
        controller.confirmReset(confirmation);
    }
    @Override public void focusRows(List<Row> rows) {
        focusRows(rows, Optional.empty());
    }
    @Override public void centreRows(List<Row> rows, Row lead) {
        focusRows(rows, Optional.of(lead));
    }
    private void focusRows(List<Row> rows, Optional<Row> centre) {
        if (liveMode || controller.view().inViewOnly()) refreshFindingContext();
        var current = controller.view();
        if (current.stale() || rows.isEmpty() || !current.selectedRows().equals(rows)) return;
        if (centre.isPresent() && !current.selectedArea().equals(centre)) return;
        highlight.focusRows(rows, centre);
    }
    @Override public void debugFinding(AreaKey key) {
        if (closed || !currentSelectionUnchanged()) return;
        boolean retainedSourceChanged = liveMode && (retainedReviewOsmChanged() || reviewLayerHidden());
        controller.findingReport(key, retainedSourceChanged).ifPresent(report ->
                dialog.copyFindingReport("WayHeatmapTracer " + pluginVersion + "\n" + report));
    }
    @Override public void refreshHighlightRows(List<Row> rows) { highlight.refreshRows(rows); }
    @Override public void clearHighlight() { highlight.clear(); }
    @Override public void coverage(Footprint footprint) { highlight.coverage(footprint); }

    @Override public String explainMapCentre() {
        refreshContext();
        var map = frame.mapView;
        var point = map.getLatLon(map.getWidth() / 2.0, map.getHeight() / 2.0);
        return point == null || !point.isValid() ? "Map centre unavailable." : controller.explainAt(point.lon(), point.lat());
    }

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
        if (liveMode) {
            layers.removeLayerChangeListener(imageryChanges);
            layers.getLayersOfType(ManagedHeatmapLayer.class).forEach(this::unwatchImagery);
        }
        preferences.removePreferenceChangeListener(preferenceChanges);
        viewportRefresh.stop();
        NavigatableComponent.removeZoomChangeListener(viewportChanges);
        frame.mapView.removeComponentListener(mapResizes);
        if (watch != null) watch.close();
        shortcuts.forEach((shortcut, action) -> {
            if (MainApplication.getRegisteredActionShortcut(shortcut) == action)
                MainApplication.unregisterActionShortcut(action, shortcut);
        });
        shortcuts.clear();
        controller.close();
        if (recorder != null) recorder.close();
        preparation.close();
        if (store != null) worker.execute(store::release);
        worker.shutdown();
        // JOSM destroys the old frame's dialogs before notifying MapFrameListener.
        if (frame.getToggleDialog(HighwayReviewDialog.class) == dialog) frame.removeToggleDialog(dialog);
        dialog.destroy();
        highlight.close();
    }

    private record LiveBinding(ReviewHostServices.LiveView captured, DataWatch watch, DataStamp stamp, long layerEvent,
                               long apiEvent, ReviewOsmCoverage.ApiIdentity api) { }

    private record Verification(LiveBinding binding, CancellationToken token, ReviewOsmCoverage.ReadObserver observer,
                                boolean forScan, ReviewScanEvidence.Recording evidence) {
        void finishWithoutScan(boolean cancelled) {
            if (evidence != null) evidence.finished(new ReviewScanEvidence.Outcome(
                    cancelled ? HighwayReviewController.ScanState.CANCELLED : HighwayReviewController.ScanState.FAILED,
                    cancelled ? Failure.NONE : Failure.SNAPSHOT_FAILED, false, false));
        }
    }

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
