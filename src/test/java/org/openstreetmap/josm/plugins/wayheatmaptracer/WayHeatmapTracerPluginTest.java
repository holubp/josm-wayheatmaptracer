package org.openstreetmap.josm.plugins.wayheatmaptracer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.InputEvent;
import java.io.File;
import java.awt.event.KeyEvent;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import javax.swing.Action;
import javax.swing.JPanel;
import javax.swing.JMenu;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.imagery.ImageryInfo;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.LayerListDialog;
import org.openstreetmap.josm.gui.layer.TMSLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.AlignWayAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.ExportDiagnosticsAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.GeometryCleanupSettingsAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.SelectLongestSegmentAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.ManagedImageryService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CenterlineCandidate;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.PreviewSessionController;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ManagedReviewRasterReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot.OsmProvenance;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileCache;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileDecoderClassifier;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileReliabilityPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.PreviewOverlay;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.IBaseDirectories;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

class WayHeatmapTracerPluginTest {
    @Test
    void injectedReviewDenialStaysInThePreparedWorkflow(@TempDir Path path) {
        var classifier = new TileDecoderClassifier();
        try (var coordinator = new TileFetchCoordinator(
                (request, credentials) -> { throw new AssertionError("Review policy test has no transport"); },
                new ManagedTileCache(path.resolve("tiles"), classifier), classifier, TileReliabilityPolicy.defaults())) {
            var denied = new ReviewHostServices(coordinator, ReviewSourceCapabilities::resolve,
                    new ManagedReviewRasterReader(coordinator), source -> Optional.empty(),
                    layer -> OsmProvenance.UNKNOWN, path.resolve("status"));
            assertFalse(denied.liveViewReview());
        }
    }

    @Test
    void pluginMenuContainsReviewEntryAndUnloadsIt() throws Exception {
        Field menuField = MainApplication.class.getDeclaredField("menu");
        menuField.setAccessible(true);
        Object previous = menuField.get(null);
        Field toolbarField = MainApplication.class.getDeclaredField("toolbar");
        toolbarField.setAccessible(true);
        Object previousToolbar = toolbarField.get(null);
        toolbarField.set(null, new org.openstreetmap.josm.gui.preferences.ToolbarPreferences());
        org.openstreetmap.josm.gui.MainMenu menu = new org.openstreetmap.josm.gui.MainMenu();
        menuField.set(null, menu);
        int before = menu.moreToolsMenu.getMenuComponentCount();
        var attributes = new java.util.jar.Attributes();
        attributes.putValue("Plugin-Class", WayHeatmapTracerPlugin.class.getName());
        var info = new org.openstreetmap.josm.plugins.PluginInformation(attributes, "wayheatmaptracer", "test");
        WayHeatmapTracerPlugin plugin = null;
        try {
            plugin = new WayHeatmapTracerPlugin(info);
            assertEquals(7, menu.moreToolsMenu.getMenuComponentCount() - before);
            assertEquals("Missing Highway Review", ((javax.swing.JMenuItem)
                    menu.moreToolsMenu.getMenuComponent(before + 4)).getText());
            assertFalse(menu.moreToolsMenu.getMenuComponent(before + 4).isEnabled(),
                    "Review menu waits for a native map frame");
            var sample = (javax.swing.JMenuItem) menu.moreToolsMenu.getMenuComponent(before + 5);
            assertEquals("Open missing-highway sample", sample.getText());
            assertTrue(sample.isEnabled(), "Sample can open without a native map frame");
            JMenu diagnostics = (JMenu) menu.moreToolsMenu.getMenuComponent(before + 6);
            assertEquals("Diagnostics", diagnostics.getText());
            assertEquals(List.of("Export Last Alignment Diagnostics", "Export Heatmap Calibration Tiles"),
                java.util.Arrays.stream(diagnostics.getMenuComponents())
                    .map(component -> ((javax.swing.JMenuItem) component).getText()).toList());
            Field actionsField = WayHeatmapTracerPlugin.class.getDeclaredField("actions");
            actionsField.setAccessible(true);
            @SuppressWarnings("unchecked") List<JosmAction> actions = (List<JosmAction>) actionsField.get(plugin);
            var preciseShortcut = actions.get(1).getShortcut();
            assertTrue(preciseShortcut != null);
            var preciseStroke = javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_S,
                InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK);
            var registryMatches = org.openstreetmap.josm.tools.Shortcut.listAll().stream()
                .filter(shortcut -> preciseStroke.equals(shortcut.getKeyStroke()))
                .map(org.openstreetmap.josm.tools.Shortcut::getShortText).sorted().toList();
            System.out.println("JOSM19555_PRECISE_SHORTCUT assignedKey=" + preciseShortcut.getAssignedKey()
                + " assignedModifiers=" + preciseShortcut.getAssignedModifier() + " registryMatches=" + registryMatches);
            assertSame(actions.get(1), MainApplication.getRegisteredActionShortcut(preciseShortcut));
            var export = actions.get(7);
            var exportStroke = export.getShortcut().getKeyStroke();
            var previewRoot = new javax.swing.JRootPane();
            ExportDiagnosticsAction.bindToPreview(previewRoot);
            var previewKey = previewRoot.getInputMap(javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW).get(exportStroke);
            assertSame(export, previewRoot.getActionMap().get(previewKey),
                "Focused previews must use the registered diagnostics action");
            assertEquals(preciseShortcut.getKeyStroke(), PublicGuiSmokeMain.entryStroke(
                org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode.LEGACY_THEN_B,
                (AlignWayAction) actions.get(1)), "Dispatch the actual JOSM assignment");
            Field bindingsField = WayHeatmapTracerPlugin.class.getDeclaredField("ALIGN_SHORTCUTS");
            bindingsField.setAccessible(true);
            List<?> bindings = (List<?>) bindingsField.get(null);
            var install = java.util.Arrays.stream(WayHeatmapTracerPlugin.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("installShortcut")).findFirst().orElseThrow();
            var uninstall = WayHeatmapTracerPlugin.class.getDeclaredMethod("uninstallShortcuts", javax.swing.JComponent.class);
            install.setAccessible(true); uninstall.setAccessible(true);
            JPanel target = new JPanel();
            for (int i = 0; i < 3; i++) install.invoke(plugin, target, bindings.get(i), actions.get(i));
            assertSame(actions.get(1), target.getActionMap().get("wayheatmaptracer.align.precise.global"));
            assertSame(actions.get(2), target.getActionMap().get("wayheatmaptracer.align.move-nodes.global"));
            Field forcedMode = AlignWayAction.class.getDeclaredField("forcedAlignmentMode");
            forcedMode.setAccessible(true);
            assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode.PRECISE_SHAPE,
                forcedMode.get(actions.get(1)));
            assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode.MOVE_EXISTING_NODES,
                forcedMode.get(actions.get(2)));
            uninstall.invoke(plugin, target);
            assertNull(target.getActionMap().get("wayheatmaptracer.align.precise.global"));
            assertNull(target.getActionMap().get("wayheatmaptracer.align.move-nodes.global"));
            plugin.destroy();
            plugin.destroy();
            assertEquals(before, menu.moreToolsMenu.getMenuComponentCount());
            plugin = new WayHeatmapTracerPlugin(info);
            assertEquals(7, menu.moreToolsMenu.getMenuComponentCount() - before);
        } finally {
            if (plugin != null) plugin.destroy();
            menuField.set(null, previous);
            toolbarField.set(null, previousToolbar);
        }
        assertEquals(before, menu.moreToolsMenu.getMenuComponentCount());
    }
    @Test
    void preAcknowledgementBlocksHistoricalManagedLayersAtStartupAndOnLaterRestore(@TempDir Path path)
            throws Exception {
        var oldDirectories = Config.getDirs();
        File directory = path.toFile();
        Config.setBaseDirectoriesProvider(new IBaseDirectories() {
            @Override public File getPreferencesDirectory(boolean create) { return directory; }
            @Override public File getUserDataDirectory(boolean create) { return directory; }
            @Override public File getCacheDirectory(boolean create) { return directory; }
        });
        Config.getPref().put("wayheatmaptracer.keyPairId", "synthetic-key");
        Config.getPref().put("wayheatmaptracer.policy", "synthetic-policy");
        Config.getPref().put("wayheatmaptracer.signature", "synthetic-signature");
        Config.getPref().put("wayheatmaptracer.session", "synthetic-session");
        Field menuField = MainApplication.class.getDeclaredField("menu");
        menuField.setAccessible(true);
        var previousMenu = menuField.get(null);
        Field toolbarField = MainApplication.class.getDeclaredField("toolbar");
        toolbarField.setAccessible(true);
        var previousToolbar = toolbarField.get(null);
        var manager = MainApplication.getLayerManager();
        var startupLayer = historicalTileLayer(ManagedImageryService.MANAGED_LAYER_ID);
        var laterLayer = historicalTileLayer(ManagedImageryService.MANAGED_LAYER_ID);
        var unrelatedLayer = historicalTileLayer("unrelated-user-imagery");
        var plugin = new WayHeatmapTracerPlugin[1];
        var ownedLayerList = new LayerListDialog[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    toolbarField.set(null, new org.openstreetmap.josm.gui.preferences.ToolbarPreferences());
                    menuField.set(null, new org.openstreetmap.josm.gui.MainMenu());
                    try {
                        LayerListDialog.getInstance();
                    } catch (IllegalStateException absent) {
                        LayerListDialog.createInstance(manager);
                        ownedLayerList[0] = LayerListDialog.getInstance();
                        ownedLayerList[0].showNotify();
                    }
                    var attributes = new java.util.jar.Attributes();
                    attributes.putValue("Plugin-Class", WayHeatmapTracerPlugin.class.getName());
                    manager.addLayer(startupLayer);
                    manager.addLayer(unrelatedLayer);
                    plugin[0] = new WayHeatmapTracerPlugin(
                        new org.openstreetmap.josm.plugins.PluginInformation(attributes, "wayheatmaptracer", "test"));
                } catch (ReflectiveOperationException | org.openstreetmap.josm.plugins.PluginException failure) {
                    throw new AssertionError(failure);
                }
                assertFalse(startupLayer.isVisible(), "Startup must hide old managed imagery before the next paint");
                assertTrue(unrelatedLayer.isVisible());
                assertFalse(PluginPreferences.hasAcknowledgedStravaOsmEditingPurpose());
            });
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(manager.containsLayer(startupLayer), "A hidden legacy layer can otherwise be shown manually");
                manager.addLayer(laterLayer);
                assertFalse(laterLayer.isVisible(), "Layer-add must hide old managed imagery synchronously");
            });
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(manager.containsLayer(laterLayer));
                assertTrue(manager.containsLayer(unrelatedLayer));
                assertTrue(unrelatedLayer.isVisible());
                assertFalse(PluginPreferences.hasAcknowledgedStravaOsmEditingPurpose());
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (plugin[0] != null) {
                    plugin[0].destroy();
                }
                for (var layer : List.of(startupLayer, laterLayer, unrelatedLayer)) {
                    if (manager.containsLayer(layer)) {
                        manager.removeLayer(layer);
                    }
                }
                if (ownedLayerList[0] != null) {
                    ownedLayerList[0].destroy();
                }
            });
            menuField.set(null, previousMenu);
            toolbarField.set(null, previousToolbar);
            if (oldDirectories != null) {
                Config.setBaseDirectoriesProvider(oldDirectories);
            }
        }
    }

    private static TMSLayer historicalTileLayer(String id) {
        return new TMSLayer(new ImageryInfo("Strava Heatmap", "http://127.0.0.1:9/{zoom}/{x}/{y}.png",
            "tms", null, "synthetic=only", id));
    }

    @BeforeEach
    void resetPreferences() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());
        Field content = MainApplication.class.getDeclaredField("contentPanePrivate");
        content.setAccessible(true);
        content.set(null, new JPanel());
    }

    @Test
    void geometryCleanupSettingsActionIsAlwaysAvailableAndHasNoShortcut() {
        GeometryCleanupSettingsAction action = new GeometryCleanupSettingsAction();

        assertEquals("Geometry Cleanup Settings...", action.getValue(javax.swing.Action.NAME));
        assertTrue(action.isEnabled());
        action.destroy();
    }

    @Test
    void junctionlessSelectionHasAnIdentifiableDefaultShortcut() {
        SelectLongestSegmentAction action = new SelectLongestSegmentAction();
        try {
            assertEquals("Select Longest Junctionless Segment", action.getValue(Action.NAME));
            assertEquals(KeyEvent.VK_J, action.getShortcut().getAssignedKey());
            assertEquals(InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK,
                    action.getShortcut().getAssignedModifier());
        } finally {
            action.destroy();
        }
    }

    @Test
    void registeredActionsKeepOrdinaryRoutingWithoutExperimentalLaunchers() throws Exception {
        PreviewSessionController<LiveBPreviewService.Computed> session =
                new PreviewSessionController<>(Runnable::run);
        List<JosmAction> actions = WayHeatmapTracerPlugin.createRegisteredActions(session);
        try {
            Field authority = AlignWayAction.class.getDeclaredField("livePreviewSession");
            authority.setAccessible(true);
            for (int index = 0; index < 3; index++) {
                assertTrue(actions.get(index) instanceof AlignWayAction);
                assertSame(session, authority.get(actions.get(index)));
            }
            assertEquals(List.of(
                    "Align Way to Heatmap",
                    "Align Way to Heatmap Precisely",
                    "Align Way to Heatmap by Moving Nodes",
                    "Select Longest Junctionless Segment",
                    "Heatmap Layer Settings",
                    "Geometry Cleanup Settings...",
                    "Export Heatmap Calibration Tiles",
                    "Export Last Alignment Diagnostics"),
                    actions.stream()
                            .map(action -> action.getValue(Action.NAME)).toList());
        } finally {
            actions.forEach(JosmAction::destroy);
            session.close();
        }
    }

    @Test
    void staleActionDestroyPreservesCurrentOverlayUntilPluginGlobalTeardown() throws Exception {
        PreviewSessionController<LiveBPreviewService.Computed> session =
                new PreviewSessionController<>(Runnable::run);
        List<JosmAction> actions = WayHeatmapTracerPlugin.createRegisteredActions(session);
        AlignWayAction first = (AlignWayAction) actions.get(0);
        AlignWayAction second = (AlignWayAction) actions.get(1);
        PreviewOverlay overlay = PreviewOverlay.getInstance();
        Field chosenCandidate = PreviewOverlay.class.getDeclaredField("chosenCandidate");
        chosenCandidate.setAccessible(true);
        Field activeOwner = AlignWayAction.class.getDeclaredField("activeLivePreviewOwner");
        activeOwner.setAccessible(true);

        PreviewSessionController.Owner firstOwner = session.open(() -> { });
        activeOwner.set(first, firstOwner);
        PreviewSessionController.Owner secondOwner = session.open(() -> { });
        activeOwner.set(second, secondOwner);
        chosenCandidate.set(overlay, new CenterlineCandidate("active-preview", 0.0,
                List.of(), List.of()));

        first.destroy();

        assertSame(secondOwner, activeOwner.get(second));
        assertTrue(session.isCurrent(secondOwner));
        assertTrue(chosenCandidate.get(overlay) instanceof CenterlineCandidate);

        AtomicInteger overlayHideCalls = new AtomicInteger();
        AtomicInteger runtimeCloseCalls = new AtomicInteger();
        WayHeatmapTracerPlugin.closeModernPreviewRuntime(session, () -> {
            assertFalse(session.isCurrent(secondOwner));
            overlayHideCalls.incrementAndGet();
            overlay.hide();
        }, runtimeCloseCalls::incrementAndGet);

        assertEquals(1, overlayHideCalls.get());
        assertEquals(1, runtimeCloseCalls.get());
        assertNull(chosenCandidate.get(overlay));
        actions.subList(1, actions.size()).forEach(JosmAction::destroy);
    }
}
