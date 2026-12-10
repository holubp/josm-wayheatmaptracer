package org.openstreetmap.josm.plugins.wayheatmaptracer;

import static org.openstreetmap.josm.tools.I18n.tr;
import java.awt.Component;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.ActionEvent;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JRootPane;
import javax.swing.KeyStroke;
import javax.swing.Timer;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MainMenu;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.Plugin;
import org.openstreetmap.josm.plugins.PluginInformation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.AlignWayAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.ExportCalibrationTilesAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.ExportDiagnosticsAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.GeometryCleanupSettingsAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.HeatmapLayerSettingsAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.OpenHighwayReviewAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.SelectLongestSegmentAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.AggregateIntensityLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.ManagedImageryService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.PreviewSessionController;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileRuntime;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.PreviewOverlay;

/**
 * Plugin entry point that registers WayHeatmapTracer menu actions and global shortcuts in JOSM.
 */
public class WayHeatmapTracerPlugin extends Plugin {
    private final org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry.PluginOwner diagnosticOwner=
        org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry.beginPlugin();

    private static final List<ShortcutBinding> ALIGN_SHORTCUTS = List.of(
        new ShortcutBinding("wayheatmaptracer.align.global", KeyEvent.VK_Y,
            InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK),
        new ShortcutBinding("wayheatmaptracer.align.precise.global", KeyEvent.VK_S,
            InputEvent.ALT_DOWN_MASK | InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK),
        new ShortcutBinding("wayheatmaptracer.align.move-nodes.global", KeyEvent.VK_M,
            InputEvent.ALT_DOWN_MASK | InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK)
    );

    private final List<JosmAction> actions;
    private final AlignWayAction alignWayAction;
    private final AlignWayAction alignPreciseAction;
    private final AlignWayAction alignMoveNodesAction;
    private final PreviewSessionController<LiveBPreviewService.Computed> modernPreviewSession;
    private final JMenu diagnosticsMenu = new JMenu(tr("Diagnostics"));
    private final OpenHighwayReviewAction reviewAction;
    private final JMenuItem reviewMenuItem;
    private final JMenuItem sampleMenuItem;
    private ReviewSampleLayer sampleLayer;
    private final org.openstreetmap.josm.gui.layer.LayerManager.LayerChangeListener layerChanges =
            new org.openstreetmap.josm.gui.layer.LayerManager.LayerChangeListener() {
        @Override public void layerAdded(org.openstreetmap.josm.gui.layer.LayerManager.LayerAddEvent event) {
            ManagedImageryService.discardUnacknowledgedHistoricalLayer(event);
            if (sampleLayer != null && event.getAddedLayer() != sampleLayer) closeSample(true);
        }
        @Override public void layerRemoving(org.openstreetmap.josm.gui.layer.LayerManager.LayerRemoveEvent event) {
            if (event.getRemovedLayer() == sampleLayer) closeSample(false);
        }
        @Override public void layerOrderChanged(org.openstreetmap.josm.gui.layer.LayerManager.LayerOrderChangeEvent event) { }
    };
    private final TileFetchCoordinator tileCoordinator;
    private final ReviewHostServices reviewServices;
    private MapFrame reviewFrame;
    private HighwayReviewHost reviewHost;
    private Timer shortcutInstallRetryTimer;
    private volatile boolean destroyed;

    /**
     * Creates the plugin and installs menu actions.
     *
     * @param info JOSM plugin metadata
     */
    public WayHeatmapTracerPlugin(PluginInformation info) {
        this(info, null);
    }

    WayHeatmapTracerPlugin(PluginInformation info, ReviewHostServices reviewServices) {
        super(info);
        this.reviewServices = reviewServices;
        tileCoordinator = ManagedTileRuntime.initialize(PluginPreferences.load());
        this.modernPreviewSession = new PreviewSessionController<>(javax.swing.SwingUtilities::invokeLater);
        this.actions = createRegisteredActions(modernPreviewSession);
        this.alignWayAction = (AlignWayAction) actions.get(0);
        this.alignPreciseAction = (AlignWayAction) actions.get(1);
        this.alignMoveNodesAction = (AlignWayAction) actions.get(2);

        JMenu menu = MainApplication.getMenu().moreToolsMenu;
        for (int index : new int[] {0, 3, 4, 5}) MainMenu.add(menu, actions.get(index));
        reviewAction = new OpenHighwayReviewAction(() -> {
            if (sampleLayer != null) {
                closeSample(true);
            }
            if (reviewHost != null) reviewHost.open();
        });
        reviewAction.setEnabled(false);
        reviewMenuItem = MainMenu.add(menu, reviewAction);
        GuiHelper.runInEDTAndWait(() -> MainApplication.getLayerManager().addAndFireLayerChangeListener(layerChanges));
        sampleMenuItem = new JMenuItem(tr("Open missing-highway sample"));
        sampleMenuItem.addActionListener(event -> openSample());
        menu.add(sampleMenuItem);
        MainMenu.add(diagnosticsMenu, actions.get(7));
        MainMenu.add(diagnosticsMenu, actions.get(6));
        menu.add(diagnosticsMenu);
        scheduleShortcutInstall();
        MapFrame map = MainApplication.getMap();
        if (map != null) mapFrameInitialized(null, map);
    }

    private void closeSample(boolean removeLayer) {
        var old = sampleLayer;
        if (old == null) return;
        sampleLayer = null;
        detachReviewHost();
        if (removeLayer && MainApplication.getLayerManager().containsLayer(old))
            MainApplication.getLayerManager().removeLayer(old);
        if (removeLayer && !MainApplication.getLayerManager().getLayers().isEmpty()) attachReviewHost(MainApplication.getMap());
    }

    private void openSample() {
        if (sampleLayer != null) { if (reviewHost != null) reviewHost.open(); return; }
        if (!MainApplication.getLayerManager().getLayers().isEmpty()) {
            javax.swing.JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                    tr("Close all map layers before opening the generated sample. This keeps live imagery and edit data separate."));
            return;
        }
        try {
            var sample = new ReviewSample();
            var directory = java.nio.file.Files.createTempDirectory("wayheatmaptracer-review-sample-");
            directory.toFile().deleteOnExit();
            var path = directory.resolve("status.bin"); path.toFile().deleteOnExit();
            var allow = org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities.Permission.allow();
            var deny = org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities.Permission.deny("Sample imagery cannot be downloaded.");
            var capabilities = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities(allow, allow, deny);
            var refused = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities(deny, deny, deny);
            var services = new ReviewHostServices(tileCoordinator, source -> source.equals(sample.source()) ? capabilities : refused,
                    sample, source -> java.util.Optional.empty(), layer -> layer == sample.layer()
                    ? org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD
                    : org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot.OsmProvenance.UNKNOWN, path);
            sampleLayer = new ReviewSampleLayer(sample);
            MainApplication.getLayerManager().addLayer(sampleLayer);
            var frame = MainApplication.getMap();
            if (frame == null) throw new IllegalStateException("Sample map frame unavailable");
            detachReviewHost();
            reviewFrame = frame;
            reviewHost = new HighwayReviewHost(frame, services, sample, getPluginInformation().version);
            reviewAction.setEnabled(true);
            frame.mapView.zoomTo(new org.openstreetmap.josm.data.Bounds(ReviewSample.point((1<<15)+2,80,411), ReviewSample.point((1<<15)+4,432,101)));
            reviewHost.open();
        } catch (java.io.IOException | RuntimeException failure) {
            if (sampleLayer != null && MainApplication.getLayerManager().containsLayer(sampleLayer)) MainApplication.getLayerManager().removeLayer(sampleLayer);
            sampleLayer = null;
            javax.swing.JOptionPane.showMessageDialog(MainApplication.getMainFrame(), tr("Could not open the generated sample."));
        }
    }

    @Override public void mapFrameInitialized(MapFrame oldFrame, MapFrame newFrame) {
        // JOSM announces frame creation on the EDT. Keep direct/headed use on the same owner.
        GuiHelper.runInEDTAndWait(() -> attachReviewHost(newFrame));
    }

    private void attachReviewHost(MapFrame frame) {
        if (destroyed || frame == reviewFrame || (sampleLayer != null && frame != null)) return;
        detachReviewHost();
        if (frame != null) {
            ReviewHostServices services = reviewServices == null
                    ? ReviewHostServices.production(tileCoordinator) : reviewServices;
            reviewHost = new HighwayReviewHost(frame, services, null, getPluginInformation().version);
            reviewFrame = frame;
            reviewAction.setEnabled(true);
        }
    }

    private void detachReviewHost() {
        reviewAction.setEnabled(false);
        if (reviewHost != null) reviewHost.close();
        reviewHost = null;
        reviewFrame = null;
    }

    static List<JosmAction> createRegisteredActions(
            PreviewSessionController<LiveBPreviewService.Computed> modernPreviewSession) {
        return List.of(
            new AlignWayAction(modernPreviewSession),
            new AlignWayAction(AlignmentMode.PRECISE_SHAPE, modernPreviewSession),
            new AlignWayAction(AlignmentMode.MOVE_EXISTING_NODES, modernPreviewSession),
            new SelectLongestSegmentAction(),
            new HeatmapLayerSettingsAction(),
            new GeometryCleanupSettingsAction(),
            new ExportCalibrationTilesAction(),
            new ExportDiagnosticsAction()
        );
    }

    /**
     * Removes registered actions and shortcuts when JOSM unloads the plugin.
     */
    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        MainApplication.removeMapFrameListener(this);
        GuiHelper.runInEDTAndWait(this::detachReviewHost);
        org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry.clearPlugin(diagnosticOwner);
        AggregateIntensityLayer.removeExisting();
        closeModernPreviewRuntime(modernPreviewSession,
                () -> PreviewOverlay.getInstance().hide(), ManagedTileRuntime::close);
        JMenu menu = MainApplication.getMenu().moreToolsMenu;
        menu.remove(reviewMenuItem);
        menu.remove(sampleMenuItem);
        MainApplication.getLayerManager().removeLayerChangeListener(layerChanges);
        if (sampleLayer != null && MainApplication.getLayerManager().containsLayer(sampleLayer)) MainApplication.getLayerManager().removeLayer(sampleLayer);
        sampleLayer = null;
        reviewAction.destroy();
        menu.remove(diagnosticsMenu);
        diagnosticsMenu.removeAll();
        Map<Action, Component> byAction = Arrays.stream(menu.getMenuComponents())
            .filter(JMenuItem.class::isInstance)
            .map(JMenuItem.class::cast)
            .collect(Collectors.toMap(JMenuItem::getAction, item -> item, (left, right) -> left, LinkedHashMap::new));

        for (JosmAction action : actions) {
            Component component = byAction.get(action);
            if (component != null) {
                menu.remove(component);
            }
            action.destroy();
        }
        uninstallGlobalShortcut();
        if (shortcutInstallRetryTimer != null) {
            shortcutInstallRetryTimer.stop();
            shortcutInstallRetryTimer = null;
        }
    }

    static void closeModernPreviewRuntime(
            PreviewSessionController<LiveBPreviewService.Computed> session,
            Runnable hideOverlay,
            Runnable closeRuntime) {
        session.closeThen(() -> {
            hideOverlay.run();
            closeRuntime.run();
        });
    }

    private void scheduleShortcutInstall() {
        if (installGlobalShortcut()) {
            return;
        }
        shortcutInstallRetryTimer = new Timer(750, event -> {
            if (installGlobalShortcut()) {
                ((Timer) event.getSource()).stop();
                shortcutInstallRetryTimer = null;
            }
        });
        shortcutInstallRetryTimer.setRepeats(true);
        shortcutInstallRetryTimer.start();
    }

    private boolean installGlobalShortcut() {
        boolean installed = false;

        if (MainApplication.getMainFrame() != null) {
            JRootPane rootPane = MainApplication.getMainFrame().getRootPane();
            if (rootPane != null) {
                installShortcut(rootPane, ALIGN_SHORTCUTS.get(0), alignWayAction);
                installShortcut(rootPane, ALIGN_SHORTCUTS.get(1), alignPreciseAction);
                installShortcut(rootPane, ALIGN_SHORTCUTS.get(2), alignMoveNodesAction);
                installed = true;
            }
        }
        if (MainApplication.getMap() != null && MainApplication.getMap().mapView != null) {
            installShortcut(MainApplication.getMap().mapView, ALIGN_SHORTCUTS.get(0), alignWayAction);
            installShortcut(MainApplication.getMap().mapView, ALIGN_SHORTCUTS.get(1), alignPreciseAction);
            installShortcut(MainApplication.getMap().mapView, ALIGN_SHORTCUTS.get(2), alignMoveNodesAction);
            installed = true;
        }
        return installed;
    }

    private void uninstallGlobalShortcut() {
        if (MainApplication.getMainFrame() != null) {
            JRootPane rootPane = MainApplication.getMainFrame().getRootPane();
            if (rootPane != null) {
                uninstallShortcuts(rootPane);
            }
        }
        if (MainApplication.getMap() != null && MainApplication.getMap().mapView != null) {
            uninstallShortcuts(MainApplication.getMap().mapView);
        }
    }

    private void installShortcut(JComponent component, ShortcutBinding binding, Action action) {
        component.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(binding.keyStroke(), binding.actionKey());
        component.getActionMap().put(binding.actionKey(), action);
    }

    private void uninstallShortcuts(JComponent component) {
        for (ShortcutBinding binding : ALIGN_SHORTCUTS) {
            component.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).remove(binding.keyStroke());
            component.getActionMap().remove(binding.actionKey());
        }
    }

    private record ShortcutBinding(String actionKey, int keyCode, int modifiers) {
        KeyStroke keyStroke() {
            return KeyStroke.getKeyStroke(keyCode, modifiers);
        }
    }
}
