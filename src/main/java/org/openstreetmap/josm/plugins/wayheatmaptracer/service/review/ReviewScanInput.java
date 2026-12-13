package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;

/** Immutable, detached inputs to one review scan. Coordinates are longitude, latitude. */
public record ReviewScanInput(ScanSource source, ReviewScanOptions options, Footprint downloaded,
        Footprint assessable, Footprint unknownImagery, Footprint unknownOsm, Footprint boundaryMargin,
        Footprint unknownSupport, java.util.Optional<ComparisonSupport> comparisonSupport,
        List<HighwaySegment> highways, Set<ManagedTileAddress> eligibleAddresses,
        Map<ManagedTileAddress, TileIdentity> tileManifest, String layerRevision,
        Optional<ReviewArea.GeographicPoint> priorityCentre) {
    public ReviewScanInput(ScanSource source, ReviewScanOptions options, Footprint downloaded,
            Footprint assessable, Footprint unknownImagery, Footprint unknownOsm, Footprint boundaryMargin,
            Footprint unknownSupport, Optional<ComparisonSupport> comparisonSupport,
            List<HighwaySegment> highways, Set<ManagedTileAddress> eligibleAddresses,
            Map<ManagedTileAddress, TileIdentity> tileManifest, String layerRevision) {
        this(source, options, downloaded, assessable, unknownImagery, unknownOsm, boundaryMargin, unknownSupport,
                comparisonSupport, highways, eligibleAddresses, tileManifest, layerRevision, Optional.empty());
    }

    public ReviewScanInput {
        Objects.requireNonNull(source); Objects.requireNonNull(options); Objects.requireNonNull(downloaded);
        Objects.requireNonNull(assessable); Objects.requireNonNull(unknownImagery); Objects.requireNonNull(unknownOsm);
        Objects.requireNonNull(boundaryMargin); Objects.requireNonNull(unknownSupport); Objects.requireNonNull(comparisonSupport); Objects.requireNonNull(layerRevision);
        Objects.requireNonNull(priorityCentre);
        if (priorityCentre.isPresent() && (!Double.isFinite(priorityCentre.get().lon())
                || !Double.isFinite(priorityCentre.get().lat()))) {
            throw new IllegalArgumentException("Invalid scan priority centre");
        }
        highways = List.copyOf(highways); eligibleAddresses = Set.copyOf(eligibleAddresses); tileManifest = Map.copyOf(tileManifest);
    }
    /** Stable geographic decision namespace, excluding secrets and imagery version. */
    public record FeatureScope(String provider, String series, String activity) {
        public FeatureScope { Objects.requireNonNull(provider); Objects.requireNonNull(series); Objects.requireNonNull(activity); }
    }
    /** Detector-declared required physical image/road comparison support. */
    public record ComparisonSupport(double requiredHaloMetres) {
        public ComparisonSupport {
            if (!Double.isFinite(requiredHaloMetres) || requiredHaloMetres <= 0)
                throw new IllegalArgumentException("Comparison halo must be positive and finite");
        }
    }
    /** Credential-free imagery source descriptor. */
    public record ScanSource(FeatureScope scope, ManagedTileGeneration generation, String palette, int zoom) {
        public ScanSource {
            Objects.requireNonNull(scope); Objects.requireNonNull(generation); Objects.requireNonNull(palette);
            ManagedTileAddress normalized = new ManagedTileAddress(scope.activity(), palette, zoom, 0, 0);
            scope = new FeatureScope(scope.provider(), scope.series(), normalized.activity());
            palette = normalized.color();
        }
    }
    /** Digest binds an address to its original encoded content. */
    public record TileIdentity(ScanSource source, ManagedTileAddress address, String sha256) {
        public TileIdentity {
            Objects.requireNonNull(source); Objects.requireNonNull(address); Objects.requireNonNull(sha256);
            if (!sha256.matches("[0-9a-f]{64}") || !address.activity().equals(source.scope().activity())
                    || !address.color().equals(source.palette()) || address.zoom() != source.zoom())
                throw new IllegalArgumentException("Invalid tile identity");
        }
    }
    /** Detached segment, including local edits and presentation-filtered ways. */
    public record HighwaySegment(long wayId, int index, double lon1, double lat1, double lon2, double lat2,
            Optional<EndpointIds> endpoints) {
        /** Backward-compatible constructor for callers without captured OSM topology. */
        public HighwaySegment(long wayId, int index, double lon1, double lat1, double lon2, double lat2) {
            this(wayId, index, lon1, lat1, lon2, lat2, Optional.empty());
        }
        public HighwaySegment {
            Objects.requireNonNull(endpoints);
        }
    }
    /** OSM node identities at a detached highway segment's from and to coordinates. */
    public record EndpointIds(long from, long to) { }
    /** Geographic footprint with defensive copies and disjoint components and holes intact. */
    public static final class Footprint {
        private final Area geometry;
        public Footprint(Area geometry) { this.geometry = new Area(Objects.requireNonNull(geometry)); }
        public Area area() { return new Area(geometry); }
        public boolean contains(double lon, double lat) { return geometry.contains(lon, lat); }
        boolean intersects(Rectangle2D bounds) { return geometry.intersects(bounds); }
        Rectangle2D bounds() { return geometry.getBounds2D(); }
    }
}
