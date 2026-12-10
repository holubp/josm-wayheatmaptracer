package org.openstreetmap.josm.plugins.wayheatmaptracer.imagery;

import java.util.Optional;

import javax.swing.SwingUtilities;

import org.openstreetmap.josm.data.imagery.ImageryInfo;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.ImageryLayer;
import org.openstreetmap.josm.gui.layer.LayerManager.LayerAddEvent;
import org.openstreetmap.josm.gui.layer.TMSLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileRuntime;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileUrlBuilder;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;

/**
 * Creates and locates the plugin-managed Strava heatmap TMS layer.
 */
public final class ManagedImageryService {
    /** Stable JOSM imagery id of the plugin-managed Strava layer. */
    public static final String MANAGED_LAYER_ID = "wayheatmaptracer.managed.heatmap";
    /** User-facing base name of the plugin-managed Strava layer. */
    public static final String MANAGED_LAYER_NAME = "WayHeatmapTracer Heatmap";
    private static final ManagedTileUrlBuilder URL_BUILDER = new ManagedTileUrlBuilder();

    private ManagedImageryService() {
    }

    /**
     * Recreates the managed heatmap layer from current settings.
     *
     * @return newly added imagery layer
     * @throws IllegalStateException when managed Strava access is incomplete or its purpose has not been acknowledged
     */
    public static ImageryLayer applyOrUpdateManagedLayer() {
        ManagedHeatmapConfig config = PluginPreferences.load();
        if (!config.hasManagedAccessValues()) {
            throw new IllegalStateException("Managed heatmap access values are incomplete.");
        }

        if (!PluginPreferences.hasAcknowledgedStravaOsmEditingPurpose()) {
            throw new IllegalStateException("The OSM-editing purpose for managed Strava imagery has not been acknowledged.");
        }

        ManagedHeatmapLayer layer = createManagedLayer(config, ManagedTileRuntime.initialize(config));
        findManagedLayer().ifPresent(existing -> MainApplication.getLayerManager().removeLayer(existing));
        MainApplication.getLayerManager().addLayer(layer);
        return layer;
    }

    static ManagedHeatmapLayer createManagedLayer(ManagedHeatmapConfig config, TileFetchCoordinator coordinator) {
        String activity = sanitizeOption(config.activity(), "all");
        String color = sanitizeOption(config.color(), "hot");
        var generation = new ManagedTileGeneration(Math.max(0L, config.cacheBuster()));
        var sourceAddress = new ManagedTileAddress(activity, color, 0, 0, 0);
        ImageryInfo info = new ImageryInfo(
            MANAGED_LAYER_NAME + " (" + activity + "/" + color + ")",
            URL_BUILDER.buildJosmTemplate(activity, color, generation),
            "tms",
            null,
            null,
            MANAGED_LAYER_ID
        );
        info.setDefaultMaxZoom(15);
        return new ManagedHeatmapLayer(info, new ManagedHeatmapLayer.DisplaySource(
            sourceAddress, generation, CredentialSnapshot.fromConfig(config), coordinator));
    }

    /**
     * Locates the current managed heatmap layer by its imagery id.
     *
     * @return managed layer if it is currently loaded
     */
    public static Optional<ImageryLayer> findManagedLayer() {
        return MainApplication.getLayerManager().getLayers().stream()
            .filter(ImageryLayer.class::isInstance)
            .map(ImageryLayer.class::cast)
            .filter(ManagedImageryService::hasManagedLayerId)
            .findFirst();
    }

    /** Discards a legacy plugin layer restored through JOSM's ordinary TMS session importer before first use. */
    public static void discardUnacknowledgedHistoricalLayer(LayerAddEvent event) {
        var added = event.getAddedLayer();
        if (added.getClass() != TMSLayer.class || PluginPreferences.hasAcknowledgedStravaOsmEditingPurpose()) {
            return;
        }
        TMSLayer layer = (TMSLayer) added;
        if (!hasManagedLayerId(layer)) {
            return;
        }

        // Hide before the layer-add event completes. JOSM hooks up the layer after dispatching it.
        layer.setVisible(false);
        var manager = event.getSource();
        SwingUtilities.invokeLater(() -> {
            if (manager.containsLayer(layer)) {
                manager.removeLayer(layer);
            }
        });
    }

    private static boolean hasManagedLayerId(ImageryLayer layer) {
        ImageryInfo info = layer.getInfo();
        return info != null && MANAGED_LAYER_ID.equals(info.getId());
    }

    private static String sanitizeOption(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
