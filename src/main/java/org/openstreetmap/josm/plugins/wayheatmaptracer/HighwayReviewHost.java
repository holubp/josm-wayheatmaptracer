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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DataSourceListener;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.NavigatableComponent;
import org.openstreetmap.josm.gui.layer.MainLayerManager;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.AreaKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Context;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Failure;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ResetConfirmation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ResetScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Row;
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
    private final ReviewStoreLease store;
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

    HighwayReviewHost(MapFrame frame, ReviewHostServices services) {
        this(frame, services, null);
    }

    HighwayReviewHost(MapFrame frame, ReviewHostServices services, ReviewSample sample) {
        this.sample = sample;
        this.frame = frame;
        this.services = services;
        layers = frame.mapView.getLayerManager();
        options = sample == null ? PluginPreferences.loadReviewOptions() : new ReviewScanOptions(20, 6);
        store = new ReviewStoreLease(services.statusFile(), sample != null);
        highlight = new MapHighlight(frame.mapView);
        dialog = new HighwayReviewDialog(this, options, frame.mapView, sample != null);
        preparation = new ReviewTilePreparation(services.coordinator(), services.reader(), source -> {
            var capabilities = services.capabilities().resolve(source);
            return capabilities.localAnalysis().allowed() && capabilities.retention().allowed()
                    && capabilities.backgroundAcquisition().allowed() ? services.credentials().apply(source) : Optional.empty();
        });
        controller = new HighwayReviewController(preparation, services.capabilities(), services.reader(),
                store, task -> store.ready().thenRunAsync(task, worker), this::postOwner, dialog::update);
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
        boolean layerChanged = !initialized || nextLayerVersion != layerVersion || layer != nextLayer;
        if (layerChanged) {
            if (watch != null) watch.close();
            if (initialized) controller.setContext(null);
            initialized = true;
            layerVersion = nextLayerVersion;
            layer = nextLayer;
            watch = layer == null ? null : new DataWatch(layer.getDataSet(), this::scheduleRefresh);
            observed = DataStamp.INITIAL;
            scope = EMPTY;
        }
        if (layer == null) {
            cancelScope();
            if (layerChanged) controller.setContext(null);
            return;
        }

        DataStamp stamp = watch.stamp.get();
        boolean footprintChanged = layerChanged || observed.footprint() != stamp.footprint();
        boolean osmChanged = layerChanged || observed.osm() != stamp.osm();
        observed = stamp;

        Optional<ScanSource> nextSource = sample == null ? services.activeSource() : Optional.of(sample.source());
        ReviewScanOptions nextOptions = sample == null ? PluginPreferences.loadReviewOptions() : options;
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
        if (source.isPresent()) controller.prepare(viewport());
    }
    @Override public void cancelPreparation() { controller.cancelPreparation(); }
    @Override public void scan() { refreshContext(); controller.requestScan(); }
    @Override public void cancelScan() { controller.cancelScan(); }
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
        worker.execute(store::release);
        worker.shutdown();
        // JOSM destroys the old frame's dialogs before notifying MapFrameListener.
        if (frame.getToggleDialog(HighwayReviewDialog.class) == dialog) frame.removeToggleDialog(dialog);
        dialog.destroy();
        highlight.close();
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

        DataWatch(DataSet data, Runnable changed) {
            this.data = Objects.requireNonNull(data);
            this.changed = changed;
            data.addDataSetListener(edits);
            data.addDataSourceListener(sources);
        }

        private void invalidate(boolean boundsChanged) {
            stamp.updateAndGet(previous -> new DataStamp(previous.osm() + 1,
                    previous.footprint() + (boundsChanged ? 1 : 0)));
            changed.run();
        }

        @Override public void close() {
            data.removeDataSetListener(edits);
            data.removeDataSourceListener(sources);
        }
    }
}
