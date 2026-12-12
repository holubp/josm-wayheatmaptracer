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
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewOsmCoverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewRasterRegistration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot.OsmProvenance;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.spi.preferences.Config;

/** Binds native review to the shared managed runtime. Tests can inject entirely local services. */
record ReviewHostServices(TileFetchCoordinator coordinator, ReviewSourceCapabilities.Resolver capabilities,
        PreparedRasterReader reader, Function<ScanSource, Optional<CredentialSnapshot>> credentials,
        Function<OsmDataLayer, OsmProvenance> provenance, Path statusFile, ReviewOsmCoverage coverage,
        boolean liveViewReview) {

    ReviewHostServices(TileFetchCoordinator coordinator, ReviewSourceCapabilities.Resolver capabilities,
            PreparedRasterReader reader, Function<ScanSource, Optional<CredentialSnapshot>> credentials,
            Function<OsmDataLayer, OsmProvenance> provenance, Path statusFile) {
        this(coordinator, capabilities, reader, credentials, provenance, statusFile, new ReviewOsmCoverage(), false);
    }

    ReviewHostServices(TileFetchCoordinator coordinator, ReviewSourceCapabilities.Resolver capabilities,
            PreparedRasterReader reader, Function<ScanSource, Optional<CredentialSnapshot>> credentials,
            Function<OsmDataLayer, OsmProvenance> provenance, Path statusFile, ReviewOsmCoverage coverage) {
        this(coordinator, capabilities, reader, credentials, provenance, statusFile, coverage, false);
    }

    ReviewHostServices {
        Objects.requireNonNull(coordinator);
        Objects.requireNonNull(capabilities);
        Objects.requireNonNull(reader);
        Objects.requireNonNull(credentials);
        Objects.requireNonNull(provenance);
        Objects.requireNonNull(statusFile);
        Objects.requireNonNull(coverage);
    }

    static ReviewHostServices production(TileFetchCoordinator coordinator) {
        Path statusFile = Config.getDirs().getUserDataDirectory(false).toPath()
                .resolve("wayheatmaptracer").resolve("highway-review-status.bin");
        return new ReviewHostServices(coordinator, ReviewSourceCapabilities::resolve,
                new ManagedReviewRasterReader(coordinator), ReviewHostServices::credentialsFor,
                layer -> OsmProvenance.UNKNOWN, statusFile, new ReviewOsmCoverage(), true);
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
            throw new LiveViewUnavailable(tr("Switch the map projection to Web Mercator before scanning."));
        var display = imagery.captureReviewDisplay(view)
                .orElseThrow(() -> new LiveViewUnavailable(
                    tr("Wait for the managed heatmap to render this view, or zoom in and try again.")));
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

    static boolean ownsCompletedReview(MapView view, LiveView captured) {
        var layers = view.getLayerManager();
        var managed = layers.getLayersOfType(ManagedHeatmapLayer.class);
        return layers.getEditLayer() == captured.editLayer() && managed.contains(captured.imageryLayer())
                && managed.stream().noneMatch(other -> other != captured.imageryLayer()
                        && other.isVisible() && other.getOpacity() > 0)
                && captured.imageryLayer().ownsReviewSource(captured.display(), view.getProjection());
    }

    ReviewScanSnapshot.Scope liveScope(LiveView captured, CancellationToken token) {
        var display = captured.display();
        return ReviewScanSnapshot.captureLiveScope(captured.editLayer(), display.source(),
                display.viewport(), display.registration(), token);
    }

    ReviewScanInput captureLiveScan(LiveView captured, ReviewScanOptions options,
            PreparedRasterReader scanReader, CancellationToken token, ReviewScanInput.ComparisonSupport support) {
        var display = captured.display();
        var tiles = display.tiles().values().stream()
                .map(tile -> new ReviewScanSnapshot.DisplayTile(tile.identity(), tile.footprint())).toList();
        return ReviewScanSnapshot.captureLive(captured.editLayer(), display.source(), display.viewport(),
                display.registration(), tiles, options, liveCoverage(captured, token), scanReader, token, support);
    }

    ReviewOsmCoverage.Coverage liveCoverage(LiveView captured, CancellationToken token) {
        return coverage.coverage(captured.editLayer(), token);
    }

    ReviewOsmCoverage.ApiIdentity verificationApiIdentity() {
        return coverage.apiIdentity();
    }

    Optional<ReviewOsmCoverage.Plan> planVerification(LiveView captured, CancellationToken token, boolean forScan) {
        var viewport = captured.display().viewport();
        return forScan ? coverage.planForScan(captured.editLayer(), viewport, token)
                : Optional.of(coverage.plan(captured.editLayer(), viewport, token));
    }

    ReviewOsmCoverage.Result verify(ReviewOsmCoverage.Plan plan, CancellationToken token, ReviewOsmCoverage.ReadObserver observer) {
        return coverage.verify(plan, token, observer);
    }

    Optional<ReviewOsmCoverage.ValidatedReceipt> validateVerification(LiveView captured, ReviewOsmCoverage.Result result,
            CancellationToken token) {
        return coverage.validate(captured.editLayer(), result, token);
    }

    boolean publishVerification(LiveView captured, ReviewOsmCoverage.ValidatedReceipt validated,
            java.util.function.BooleanSupplier currentOwner, CancellationToken token) {
        return coverage.publish(captured.editLayer(), validated, currentOwner, token);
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
