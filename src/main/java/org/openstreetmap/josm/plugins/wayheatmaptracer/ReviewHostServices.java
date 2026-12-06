package org.openstreetmap.josm.plugins.wayheatmaptracer;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ManagedReviewRasterReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.PreparedRasterReader;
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
