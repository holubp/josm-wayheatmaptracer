package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;
import jakarta.json.Json;
import jakarta.json.JsonObjectBuilder;
import javax.imageio.ImageIO;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.LastSlideDebugBundle;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.RuntimeRefinementDiagnostics;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15Artifact;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CenterlineCandidate;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.RenderedHeatmapSampler;

/** Bounded visual context derived solely from the held original Legacy source. */
final class RefinementVisualDiagnostics {
    private static final int MAX_DIMENSION = 256;
    private static final int MAX_PNG_BYTES = 320 * 1024;
    private static final String PNG = "private/refinement-source-overview.png";
    static final String REPORT = "refinement-visual-context.json";

    private RefinementVisualDiagnostics() { }

    static void add(Map<String, Format15Artifact> artifacts, LegacyReviewOwner legacy, CenterlineCandidate parent,
            Format15Artifact parentGeometry, LastSlideDebugBundle retainedContext, String nestedStatus,
            Long nestedBytes, long nestedLimit) {
        var report = Json.createObjectBuilder().add("schema", 1).add("scope", "ORIGINAL_LEGACY_REVIEW_ONLY")
            .add("nestedArchiveStatus", nestedStatus).add("nestedArchiveLimitBytes", nestedLimit);
        if (nestedBytes == null) report.addNull("nestedArchiveEncodedBytes");
        else report.add("nestedArchiveEncodedBytes", nestedBytes);
        geometry(report, "originalGeometry", artifacts.get("original-osm-geographic.csv"), "original-selected-osm");
        geometry(report, "parentGeometry", parentGeometry, "selected-final-preview");
        if (parent != null) report.add("legacyQuality", RuntimeRefinementDiagnostics.legacyQuality(parent)); else report.addNull("legacyQuality");
        String status = "PARENT_SOURCE_UNAVAILABLE";
        if (parent != null && legacy != null) {
            try {
                status = attachRaster(artifacts, report, legacy, parent, retainedContext);
            } catch (IOException | RuntimeException failure) {
                status = "OVERVIEW_ENCODING_UNAVAILABLE";
            }
        }
        report.add("rasterStatus", status);
        if (!"AVAILABLE".equals(status)) report.addNull("raster");
        var member = Format15Artifact.text(REPORT, report.build() + "\n");
        artifacts.put(member.name(), member);
    }

    private static String attachRaster(Map<String, Format15Artifact> artifacts, JsonObjectBuilder report,
            LegacyReviewOwner legacy, CenterlineCandidate parent, LastSlideDebugBundle retainedContext) throws IOException {
        var result = legacy.originalResult();
        var sources = result.detectorAttempts().stream().filter(attempt -> attempt.candidateIds().contains(parent.id()))
            .map(attempt -> new Source(attempt.sourcePalette(), attempt.mappingName())).distinct().limit(2).toList();
        if (sources.size() != 1) return "SELECTED_SOURCE_UNAVAILABLE";
        var source = sources.get(0);
        if (!safeSource(source.palette()) || !safeSource(source.mapping())) return "SOURCE_IDENTITY_UNAVAILABLE";
        boolean aggregate = "all-colors-combined".equals(source.mapping());

        var registration = Json.createObjectBuilder().add("sourcePalette", source.palette()).add("mapping", source.mapping());
        BufferedImage raster;
        if (result.tileMosaics() != null) {
            var mosaics = result.tileMosaics();
            var visual = !aggregate || retainedContext==null ? null : retainedContext.retainedAggregate(mosaics).orElse(null);
            if (aggregate && (visual==null || visual.zoom()!=mosaics.inferenceZoom() || visual.colors().isEmpty()))
                return "COMPLETE_AGGREGATE_VISUALIZATION_NOT_RETAINED";
            // The producer inserts its actual registration source first in the complete palette inventory.
            var registrationPalette=aggregate?visual.colors().get(0):source.palette();
            var mosaic = mosaics.mosaics().get(registrationPalette + "@" + mosaics.inferenceZoom());
            if (mosaic == null || mosaic.image() == null) return "MANAGED_INFERENCE_MOSAIC_UNAVAILABLE";
            raster = aggregate?visual.image():mosaic.image();
            if (raster.getWidth()!=mosaic.image().getWidth() || raster.getHeight()!=mosaic.image().getHeight())
                return "MANAGED_OVERVIEW_FRAME_MISMATCH";
            if(aggregate) {
                var colors=Json.createArrayBuilder();visual.colors().forEach(colors::add);
                registration.add("completeAggregatePalettes",colors).add("registrationPalette",registrationPalette)
                    .add("visualization","retained-white-on-transparent-scalar-display");
            }
            registration.add("sourceKind",aggregate?"MANAGED_AGGREGATE_VISUALIZATION":"MANAGED_MOSAIC").add("projection", "EPSG:3857")
                .add("zoom", mosaic.zoom()).add("tileSizeNativePixels", mosaics.tileSize())
                .add("originWorldPxX", mosaic.originWorldPxX()).add("originWorldPxY", mosaic.originWorldPxY())
                .add("nativeGroundMetersPerPixel", mosaic.parameters().metersPerPixel())
                .add("legacyVirtualRasterScale", mosaic.virtualRasterScale())
                .add("storedSampleCenterOffsetNativePixels", 0.5)
                .add("coordinateConvention", "world-pixel-boundary-origin-plus-stored-index-plus-half");
        } else {
            if(aggregate)return "VISIBLE_AGGREGATE_VISUALIZATION_UNAVAILABLE";
            raster = result.capturedHeatmap();
            if (raster == null) return "VISIBLE_RASTER_UNAVAILABLE";
            var metadata = legacy.originalVisibleSource();
            var frame = metadata == null ? null : metadata.paintedFrame().orElse(null);
            if (frame == null || frame.width() != raster.getWidth() || frame.height() != raster.getHeight())
                return "VISIBLE_PAINTED_FRAME_UNAVAILABLE";
            registerVisibleFrame(registration,frame);
        }
        int width = raster.getWidth(), height = raster.getHeight();
        int stride = 1 + (Math.max(width, height) - 1) / MAX_DIMENSION;
        var sampled = new BufferedImage(1 + (width - 1) / stride, 1 + (height - 1) / stride, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < sampled.getHeight(); y++) {
            for (int x = 0; x < sampled.getWidth(); x++) sampled.setRGB(x, y, raster.getRGB(x * stride, y * stride));
        }
        var encoded = new ByteArrayOutputStream();
        if (!ImageIO.write(sampled, "PNG", encoded)) return "PNG_ENCODER_UNAVAILABLE";
        if (encoded.size() > MAX_PNG_BYTES) return "OVERVIEW_PNG_BUDGET";
        var image = Format15Artifact.binary(PNG, encoded.toByteArray());
        artifacts.put(image.name(), image);
        report.add("raster", registration.add("artifact", image.name()).add("sha256", image.sha256())
            .add("sourceWidth", width).add("sourceHeight", height)
            .add("overviewWidth", sampled.getWidth()).add("overviewHeight", sampled.getHeight())
            .add("overviewIndexToStoredIndexStride", stride).add("overviewIndexToStoredIndexOffset", 0)
            .add("sampling", "nearest-retained-argb")
            .add("interpolationCellSupport", "UNAVAILABLE_FROM_OVERVIEW"));
        return "AVAILABLE";
    }

    static void registerVisibleFrame(JsonObjectBuilder registration,LegacyVisibleSource.PaintedFrame frame) {
        var pitch=frame.projectionUnitsPerViewPixel()/RenderedHeatmapSampler.RASTER_SCALE;
        registration.add("sourceKind","VISIBLE_PAINTED_FRAME").add("projection",frame.projectionCode())
            .add("leftEast",frame.minimumEast()).add("topNorth",frame.maximumNorth())
            .add("projectionUnitsPerStoredPixel",pitch).add("coordinateConvention","attested-painted-frame-raster-index");
        boolean common=frame.commonResolution();
        finite(registration,"groundMetersPerStoredPixel",common
            ?frame.groundMetersPerViewPixel()/RenderedHeatmapSampler.RASTER_SCALE:Double.NaN);
        finite(registration,"nativeGroundMetersPerPixel",common?frame.nativePitchMeters().orElse(Double.NaN):Double.NaN);
        int zoom=frame.chunks().get(0).sourceZoom();
        if(common&&zoom>=0)registration.add("zoom",zoom);else registration.addNull("zoom");
    }

    private record Source(String palette, String mapping) { }

    private static boolean safeSource(String name) {
        return name != null && name.matches("[A-Za-z0-9_-]{1,80}");
    }

    private static void geometry(JsonObjectBuilder report, String key, Format15Artifact artifact, String role) {
        if (artifact == null) report.addNull(key);
        else report.add(key, Json.createObjectBuilder().add("role", role)
            .add("artifact", artifact.name()).add("sha256", artifact.sha256()));
    }

    static void finite(JsonObjectBuilder parent, String key, double value) {
        if (Double.isFinite(value)) parent.add(key, value); else parent.addNull(key);
    }
}
