package org.openstreetmap.josm.plugins.wayheatmaptracer;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.ManagedHeatmapLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.ManagedHeatmapLayer.ReviewDisplay;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ManagedReviewRasterReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.PreparedRasterReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewRasterRegistration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot.OsmProvenance;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.spi.preferences.Config;

/** Binds native review to the shared managed runtime. Tests can inject entirely local services. */
record ReviewHostServices(TileFetchCoordinator coordinator, ReviewSourceCapabilities.Resolver capabilities,
        PreparedRasterReader reader, Function<ScanSource, Optional<CredentialSnapshot>> credentials,
        Function<OsmDataLayer, OsmProvenance> provenance, Path statusFile) {

    ReviewHostServices {
        Objects.requireNonNull(coordinator);
        Objects.requireNonNull(capabilities);
        Objects.requireNonNull(reader);
        Objects.requireNonNull(credentials);
        Objects.requireNonNull(provenance);
        Objects.requireNonNull(statusFile);
    }

    static ReviewHostServices production(TileFetchCoordinator coordinator) {
        Path statusFile = Config.getDirs().getUserDataDirectory(false).toPath()
                .resolve("wayheatmaptracer").resolve("highway-review-status.bin");
        return new ReviewHostServices(coordinator, ReviewSourceCapabilities::resolve,
                new ManagedReviewRasterReader(coordinator), ReviewHostServices::credentialsFor,
                layer -> OsmProvenance.UNKNOWN, statusFile);
    }

    /** Owner-thread binding. Pass only the detached display snapshot to imagery workers. */
    record LiveView(OsmDataLayer editLayer, ManagedHeatmapLayer imageryLayer, ReviewDisplay display) {
        @Override public String toString() { return "LiveView[redacted]"; }
    }

    /** Captures the active edit layer and exactly one visible plugin-owned managed heatmap. */
    static LiveView captureLiveView(MapView view) {
        var layers = view.getLayerManager();
        var editLayer = layers.getEditLayer();
        if (editLayer == null)
            throw new LiveViewUnavailable(tr("Open or select an editable OSM data layer before scanning."));
        var visible = layers.getLayersOfType(ManagedHeatmapLayer.class).stream()
                .filter(layer -> layer.isVisible() && layer.getOpacity() > 0).toList();
        if (visible.isEmpty())
            throw new LiveViewUnavailable(tr("Show a managed Strava heatmap layer before scanning."));
        if (visible.size() > 1)
            throw new LiveViewUnavailable(tr("Leave one managed Strava heatmap layer visible before scanning."));
        var imagery = visible.get(0);
        if (!ReviewRasterRegistration.supports(view.getProjection().toCode()))
            throw new LiveViewUnavailable(tr("Switch the map projection to Web Mercator or WGS 84 before scanning."));
        var display = imagery.captureReviewDisplay(view.getProjectionBounds(), view.getProjection())
                .orElseThrow(() -> new LiveViewUnavailable(
                    tr("Refresh the managed Strava heatmap or zoom in before scanning this view.")));
        return new LiveView(editLayer, imagery, display);
    }

    static boolean isLiveViewCurrent(MapView view, LiveView captured) {
        var layers = view.getLayerManager();
        return layers.getEditLayer() == captured.editLayer()
            && layers.getLayersOfType(ManagedHeatmapLayer.class).stream()
                .filter(layer -> layer.isVisible() && layer.getOpacity() > 0).toList()
                .equals(List.of(captured.imageryLayer()))
            && captured.imageryLayer().isReviewDisplayCurrent(captured.display(), view.getProjection());
    }

    static final class LiveViewUnavailable extends IllegalStateException {
        LiveViewUnavailable(String instruction) {
            super(instruction);
        }
    }

    Optional<ScanSource> activeSource() {
        return describe(PluginPreferences.load()).filter(source -> coordinator.isActiveGeneration(source.generation()));
    }

    static Optional<ScanSource> describe(ManagedHeatmapConfig config) {
        try {
            return Optional.of(new ScanSource(new FeatureScope("strava", "global-heatmap", config.activity()),
                    new ManagedTileGeneration(config.cacheBuster()), config.color(), config.inferenceZoom()));
        } catch (IllegalArgumentException invalidSourcePreference) {
            return Optional.empty();
        }
    }

    private static Optional<CredentialSnapshot> credentialsFor(ScanSource requested) {
        ManagedHeatmapConfig current = PluginPreferences.load();
        return current.hasManagedAccessValues() && describe(current).filter(requested::equals).isPresent()
                ? Optional.of(CredentialSnapshot.fromConfig(current)) : Optional.empty();
    }
}
