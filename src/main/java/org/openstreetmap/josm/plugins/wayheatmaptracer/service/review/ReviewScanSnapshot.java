package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.BasicStroke;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.awt.geom.Line2D;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.Lock;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;

/** Captures local OSM state before consulting a local-only imagery reader. */
public final class ReviewScanSnapshot {
    /** Provenance of road completeness; UI visibility filtering is unrelated. */
    public enum OsmProvenance { COMPLETE_DOWNLOAD, UNKNOWN, KNOWN_FILTERED }
    /** The candidate enumeration was deliberately bounded. */
    public static final class CapacityException extends IllegalStateException {
        public CapacityException() { super("Review footprint exceeds tile enumeration capacity"); }
    }
    /** Footprint is outside the supported Web Mercator tile frame. */
    public static final class CoordinateSupportException extends IllegalArgumentException {
        public CoordinateSupportException() { super("Review footprint is outside supported tile coordinates"); }
    }
    private static final int MAX_ADDRESSES = 50_000;
    private static final Map<OsmDataLayer, java.util.UUID> LAYER_IDS = new java.util.WeakHashMap<>();
    private static final double MAX_LAT = 85.0511287798066;
    private ReviewScanSnapshot() { }

    public static ReviewScanInput capture(OsmDataLayer layer, ReviewScanInput.ScanSource source,
            ReviewScanOptions options, PreparedRasterReader reader, CancellationToken token) {
        return capture(layer, source, options, reader, token, OsmProvenance.UNKNOWN);
    }
    public static ReviewScanInput capture(OsmDataLayer layer, ReviewScanInput.ScanSource source,
            ReviewScanOptions options, PreparedRasterReader reader, CancellationToken token, OsmProvenance provenance) {
        return capture(layer, source, options, reader, token, provenance, null);
    }
    public static ReviewScanInput capture(OsmDataLayer layer, ReviewScanInput.ScanSource source,
            ReviewScanOptions options, PreparedRasterReader reader, CancellationToken token, OsmProvenance provenance,
            ReviewScanInput.ComparisonSupport support) {
        check(token);
        OsmCopy copy;
        Lock lock = layer.getDataSet().getReadLock();
        lock.lock();
        try { copy = copyOsm(layer, provenance, token); }
        finally { lock.unlock(); }
        check(token);
        List<Bounds> bounds = copy.bounds();
        List<ReviewScanInput.HighwaySegment> highways = copy.highways();
        boolean incomplete = copy.incomplete();
        Scope scope = scopeFromBounds(bounds, source, token);
        Area downloaded = scope.downloaded().area();
        Set<ManagedTileAddress> addresses = scope.eligibleAddresses();
        Map<ManagedTileAddress, ReviewScanInput.TileIdentity> manifest = new LinkedHashMap<>();
        Area missing = new Area();
        for (ManagedTileAddress address : addresses) {
            check(token);
            var identity = reader.identify(source, address, token);
            check(token);
            if (identity.isPresent() && identity.get().source().equals(source) && identity.get().address().equals(address)) manifest.put(address, identity.get());
            else missing.add(new Area(tileBounds(address)));
        }
        missing.intersect(downloaded);
        Area unknownOsm = new Area();
        if (provenance != OsmProvenance.COMPLETE_DOWNLOAD || incomplete) unknownOsm.add(downloaded);
        Area assessable = new Area(downloaded); assessable.subtract(missing); assessable.subtract(unknownOsm);
        Area locatedUnknown = new Area();
        if (support != null && provenance == OsmProvenance.COMPLETE_DOWNLOAD && !incomplete) {
            for (var segment : copy.locatedIncomplete()) {
                check(token);
                locatedUnknown.add(bufferSegment(segment, support.requiredHaloMetres()));
            }
            locatedUnknown.intersect(downloaded);
            unknownOsm.add(locatedUnknown);
        }
        Area beforeMargin = new Area(assessable);
        Area unknownSupport = new Area();
        Area margin = new Area();
        if (support == null) {
            unknownSupport.add(assessable); assessable.reset();
        } else {
            if (!assessable.isEmpty()) assessable = erodeByLatitudeBands(assessable, bounds, support.requiredHaloMetres());
            assessable.subtract(locatedUnknown);
            margin.add(beforeMargin); margin.subtract(assessable); margin.subtract(unknownOsm);
        }
        check(token);
        return new ReviewScanInput(source, options, new ReviewScanInput.Footprint(downloaded),
                new ReviewScanInput.Footprint(assessable), new ReviewScanInput.Footprint(missing),
                new ReviewScanInput.Footprint(unknownOsm), new ReviewScanInput.Footprint(margin),
                new ReviewScanInput.Footprint(unknownSupport), java.util.Optional.ofNullable(support), highways,
                addresses, manifest, revision(layer, bounds, highways, copy.incompleteWitness(), provenance));
    }
    /** Detached downloaded coverage and eligible source tiles; no imagery or road geometry is read. */
    public record Scope(ReviewScanInput.Footprint downloaded, Set<ManagedTileAddress> eligibleAddresses) {
        public Scope {
            java.util.Objects.requireNonNull(downloaded);
            eligibleAddresses = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(eligibleAddresses));
        }
    }

    /** Capture recorded download bounds under the dataset lock, then enumerate tiles off-thread. */
    public static Scope captureScope(OsmDataLayer layer, ReviewScanInput.ScanSource source, CancellationToken token) {
        check(token);
        DataSet data = layer.getDataSet();
        List<Bounds> bounds;
        Lock lock = data.getReadLock(); lock.lock();
        try {
            check(token);
            bounds = data.getDataSourceBounds().stream().map(Bounds::new).toList();
        } finally { lock.unlock(); }
        return scopeFromBounds(bounds, source, token);
    }

    /** OSM bounds clipped to the clicked map, with eligible addresses in the native tile frame. */
    public static Scope captureLiveScope(OsmDataLayer layer, ReviewScanInput.ScanSource source,
            ReviewScanInput.Footprint viewport, ReviewRasterRegistration registration, CancellationToken token) {
        var clips = clipBounds(recordedBounds(layer.getDataSet(), token), viewport);
        var nativeScope = scopeFromBounds(rasterBounds(clips, registration), source, token);
        return new Scope(new ReviewScanInput.Footprint(boundsArea(clips)), nativeScope.eligibleAddresses());
    }

    /** One exact displayed original and its visible footprint in geographic map coordinates. */
    public record DisplayTile(ReviewScanInput.TileIdentity identity, ReviewScanInput.Footprint footprint) { }

    /**
     * Intersects clicked view, recorded downloads, verified OSM and displayed originals before scoring.
     * The returned geometry is in the source-native frame. Register finding geometry back to the map
     * before exposing it to navigation or session decisions.
     */
    public static ReviewScanInput captureLive(OsmDataLayer layer, ReviewScanInput.ScanSource source,
            ReviewScanInput.Footprint viewport, ReviewRasterRegistration registration, List<DisplayTile> displayed,
            ReviewScanOptions options, ReviewOsmCoverage.Coverage coverage, PreparedRasterReader reader,
            CancellationToken token, ReviewScanInput.ComparisonSupport support) {
        check(token);
        DataSet data = layer.getDataSet();
        OsmCopy local;
        Area verified;
        String revision;
        Lock lock = data.getReadLock();
        lock.lock();
        try {
            local = copyOsm(layer, OsmProvenance.COMPLETE_DOWNLOAD, token);
            revision = ReviewOsmCoverage.revision(data, token);
            verified = coverage.verifiedFor(data, revision);
        } finally {
            lock.unlock();
        }
        var clips = clipBounds(local.bounds(), viewport);
        var nativeScope = scopeFromBounds(rasterBounds(clips, registration), source, token);
        Area downloaded = boundsArea(clips);
        Area imagery = new Area();
        Map<ManagedTileAddress, ReviewScanInput.TileIdentity> manifest = new LinkedHashMap<>();
        for (var tile : displayed) {
            check(token);
            var identity = tile.identity();
            if (!source.equals(identity.source()) || !nativeScope.eligibleAddresses().contains(identity.address())) continue;
            Area visible = tile.footprint().area();
            visible.intersect(downloaded);
            if (visible.isEmpty()) continue;
            if (reader.identify(source, identity.address(), token).filter(identity::equals).isEmpty()) continue;
            imagery.add(visible);
            manifest.put(identity.address(), identity);
        }
        check(token);
        Area missingImagery = new Area(downloaded);
        missingImagery.subtract(imagery);
        Area unknownOsm = new Area(downloaded);
        if (!local.incomplete()) unknownOsm.subtract(verified);
        Area comparable = new Area(imagery);
        comparable.subtract(unknownOsm);
        Area assessable = erodeByLatitudeBands(comparable, clips, support.requiredHaloMetres());
        for (var segment : local.locatedIncomplete()) {
            check(token);
            Area unsafe = bufferSegment(segment, support.requiredHaloMetres());
            unsafe.intersect(downloaded);
            unknownOsm.add(unsafe);
            assessable.subtract(unsafe);
        }
        Area margin = new Area(comparable);
        margin.subtract(assessable);
        margin.subtract(unknownOsm);
        var context = new ArrayList<ReviewScanInput.HighwaySegment>();
        if (!assessable.isEmpty()) {
            // The comparison halo is inside the verified image region. Include crossing segments
            // even if neither end was contained in the API map query.
            Rectangle2D relevant = downloaded.getBounds2D();
            for (var segment : local.highways()) {
                check(token);
                if (Math.max(segment.lon1(), segment.lon2()) < relevant.getMinX()
                        || Math.min(segment.lon1(), segment.lon2()) > relevant.getMaxX()
                        || Math.max(segment.lat1(), segment.lat2()) < relevant.getMinY()
                        || Math.min(segment.lat1(), segment.lat2()) > relevant.getMaxY()) continue;
                var first = registration.toRaster(new LatLon(segment.lat1(), segment.lon1()));
                var second = registration.toRaster(new LatLon(segment.lat2(), segment.lon2()));
                context.add(new ReviewScanInput.HighwaySegment(segment.wayId(), segment.index(),
                        first.lon(), first.lat(), second.lon(), second.lat(), segment.endpoints()));
            }
        }
        var centre = registration.rasterViewCentre(viewport.area().getBounds2D());
        return new ReviewScanInput(source, options, nativeScope.downloaded(),
                new ReviewScanInput.Footprint(registration.toRaster(assessable)),
                new ReviewScanInput.Footprint(registration.toRaster(missingImagery)),
                new ReviewScanInput.Footprint(registration.toRaster(unknownOsm)),
                new ReviewScanInput.Footprint(registration.toRaster(margin)), new ReviewScanInput.Footprint(new Area()),
                java.util.Optional.of(support), context, nativeScope.eligibleAddresses(), manifest, revision,
                java.util.Optional.of(centre));
    }

    static List<Bounds> recordedBounds(DataSet data, CancellationToken token) {
        Lock lock = data.getReadLock();
        lock.lock();
        try {
            check(token);
            return data.getDataSourceBounds().stream().map(Bounds::new).toList();
        } finally {
            lock.unlock();
        }
    }

    static List<Bounds> clipBounds(List<Bounds> bounds, ReviewScanInput.Footprint viewport) {
        Area clicked = viewport.area();
        if (clicked.isEmpty()) return List.of();
        if (!clicked.isRectangular()) throw new CoordinateSupportException();
        Rectangle2D view = clicked.getBounds2D();
        var result = new LinkedHashSet<Bounds>();
        for (var b : bounds) {
            if (b.crosses180thMeridian()) {
                clipBounds(new Bounds(b.getMinLat(), b.getMinLon(), b.getMaxLat(), 180), view, result);
                clipBounds(new Bounds(b.getMinLat(), -180, b.getMaxLat(), b.getMaxLon()), view, result);
            } else {
                clipBounds(b, view, result);
            }
        }
        return List.copyOf(result);
    }

    private static void clipBounds(Bounds bounds, Rectangle2D view, Set<Bounds> result) {
        double minLat = Math.max(bounds.getMinLat(), view.getMinY());
        double maxLat = Math.min(bounds.getMaxLat(), view.getMaxY());
        double minLon = Math.max(bounds.getMinLon(), view.getMinX());
        double maxLon = Math.min(bounds.getMaxLon(), view.getMaxX());
        if (minLat < maxLat && minLon < maxLon) result.add(new Bounds(minLat, minLon, maxLat, maxLon));
    }

    private static Area boundsArea(List<Bounds> bounds) {
        Area result = new Area();
        for (var b : bounds) result.add(new Area(b.asRect()));
        return result;
    }

    private static List<Bounds> rasterBounds(List<Bounds> bounds, ReviewRasterRegistration registration) {
        var result = new ArrayList<Bounds>(bounds.size());
        for (var b : bounds) {
            var min = registration.toRaster(b.getMin());
            var max = registration.toRaster(b.getMax());
            if (!validTileCoordinate(min) || !validTileCoordinate(max) || max.lon() <= min.lon() || max.lat() <= min.lat())
                throw new CoordinateSupportException();
            result.add(new Bounds(min, max));
        }
        return result;
    }

    private static boolean validTileCoordinate(LatLon point) {
        return point.isValid() && Math.abs(point.lat()) <= MAX_LAT;
    }

    private static Scope scopeFromBounds(List<Bounds> bounds, ReviewScanInput.ScanSource source, CancellationToken token) {
        check(token);
        Area downloaded = new Area();
        for (Bounds b : bounds) {
            if (b.crosses180thMeridian() || b.getMinLat() < -MAX_LAT || b.getMaxLat() > MAX_LAT) throw new CoordinateSupportException();
            downloaded.add(new Area(b.asRect()));
        }
        Set<ManagedTileAddress> addresses = new LinkedHashSet<>();
        long visits = 0;
        for (Bounds b : bounds) {
            int x0 = tileX(b.getMinLon(), source.zoom()), x1 = tileX(b.getMaxLon(), source.zoom());
            int y0 = tileY(b.getMaxLat(), source.zoom()), y1 = tileY(b.getMinLat(), source.zoom());
            long candidates = ((long)x1 - x0 + 1) * ((long)y1 - y0 + 1);
            visits += candidates;
            if (candidates < 0 || visits > 200_000) throw new CapacityException();
            for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) {
                check(token);
                ManagedTileAddress address = new ManagedTileAddress(source.scope().activity(), source.palette(), source.zoom(), x, y);
                if (downloaded.intersects(tileBounds(address))) {
                    addresses.add(address);
                    if (addresses.size() > MAX_ADDRESSES) throw new CapacityException();
                }
            }
        }
        check(token);
        return new Scope(new ReviewScanInput.Footprint(downloaded), addresses);
    }
    private record OsmCopy(List<Bounds> bounds, List<ReviewScanInput.HighwaySegment> highways, List<ReviewScanInput.HighwaySegment> locatedIncomplete, boolean incomplete, String incompleteWitness) { }
    private static OsmCopy copyOsm(OsmDataLayer layer, OsmProvenance provenance, CancellationToken token) {
        DataSet data = layer.getDataSet();
        List<Bounds> bounds;
        List<ReviewScanInput.HighwaySegment> highways = new ArrayList<>();
        List<ReviewScanInput.HighwaySegment> locatedIncomplete = new ArrayList<>();
        boolean incomplete = false;
        StringBuilder incompleteWitness = new StringBuilder();
        Lock lock = data.getReadLock(); lock.lock();
        try {
            bounds = data.getDataSourceBounds().stream().map(Bounds::new).toList();
            for (Way way : data.getWays()) {
                check(token);
                if (way.isDeleted()) continue;
                if (way.isIncomplete()) {
                    boolean relationStub = provenance == OsmProvenance.COMPLETE_DOWNLOAD && way.getNodesCount() == 0
                            && way.getKeys().isEmpty() && way.getReferrers().stream().anyMatch(ref ->
                                ref instanceof org.openstreetmap.josm.data.osm.Relation && !ref.isDeleted());
                    if (!relationStub) { incomplete = true; incompleteWitness.append("way:").append(way.getUniqueId()).append(';'); }
                    continue;
                }
                if (!way.hasKey("highway")) continue;
                List<Node> nodes = way.getNodes();
                for (int i = 0; i + 1 < nodes.size(); i++) {
                    check(token);
                    LatLon a = nodes.get(i).getCoor(), b = nodes.get(i + 1).getCoor();
                    if (a == null || b == null || nodes.get(i).isIncomplete() || nodes.get(i + 1).isIncomplete()) {
                        if (a != null && b != null && Double.isFinite(a.lat()) && Double.isFinite(a.lon())
                                && Double.isFinite(b.lat()) && Double.isFinite(b.lon())
                                && Math.abs(a.lat()) <= MAX_LAT && Math.abs(b.lat()) <= MAX_LAT
                                && Math.abs(a.lon()) <= 180 && Math.abs(b.lon()) <= 180
                                && Math.abs(a.lon() - b.lon()) <= 180) {
                            locatedIncomplete.add(new ReviewScanInput.HighwaySegment(way.getUniqueId(), i,
                                    a.lon(), a.lat(), b.lon(), b.lat(), java.util.Optional.of(
                                            new ReviewScanInput.EndpointIds(nodes.get(i).getUniqueId(),
                                                    nodes.get(i + 1).getUniqueId()))));
                        } else incomplete = true;
                        incompleteWitness.append("segment:").append(way.getUniqueId()).append(':').append(i)
                                .append(':').append(nodes.get(i).getUniqueId()).append(':').append(nodes.get(i + 1).getUniqueId())
                                .append(':').append(a).append(':').append(b).append(';');
                        continue;
                    }
                    highways.add(new ReviewScanInput.HighwaySegment(way.getUniqueId(), i,
                            a.lon(), a.lat(), b.lon(), b.lat(), java.util.Optional.of(
                                    new ReviewScanInput.EndpointIds(nodes.get(i).getUniqueId(),
                                            nodes.get(i + 1).getUniqueId()))));
                }
            }
        } finally { lock.unlock(); }
        return new OsmCopy(bounds, highways, locatedIncomplete, incomplete, incompleteWitness.toString());
    }
    /** Recomputes the OSM/provenance fingerprint without accessing imagery. */
    public static String revision(OsmDataLayer layer, OsmProvenance provenance) {
        Lock lock = layer.getDataSet().getReadLock();
        lock.lock();
        try {
            OsmCopy copy = copyOsm(layer, provenance, new CancellationToken());
            return revision(layer, copy.bounds(), copy.highways(), copy.incompleteWitness(), provenance);
        } finally { lock.unlock(); }
    }
    private static void check(CancellationToken token) { if (token.isCancelled()) throw new CancellationException(); }
    private static int tileX(double lon, int zoom) {
        long n = 1L << zoom;
        return (int)Math.max(0, Math.min(n - 1, Math.floor((lon + 180) / 360 * n)));
    }
    private static int tileY(double lat, int zoom) {
        long n = 1L << zoom; double r = Math.toRadians(lat);
        return (int)Math.max(0, Math.min(n - 1, Math.floor((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * n)));
    }
    static Rectangle2D tileBounds(ManagedTileAddress address) {
        double n = (double)(1L << address.zoom());
        double x0 = address.x() / n * 360 - 180, x1 = (address.x() + 1) / n * 360 - 180;
        double y0 = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * address.y() / n))));
        double y1 = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (address.y() + 1) / n))));
        return new Rectangle2D.Double(x0, y1, x1 - x0, y0 - y1);
    }
    private static Area bufferSegment(ReviewScanInput.HighwaySegment segment, double metres) {
        if (metres > 50_000_000) return new Area(new Rectangle2D.Double(-180, -MAX_LAT, 360, 2 * MAX_LAT));
        double maxLat = Math.min(MAX_LAT, Math.max(Math.abs(segment.lat1()), Math.abs(segment.lat2())) + metres / 110_000);
        double sx = 110_000 * Math.cos(Math.toRadians(maxLat)), sy = 110_000;
        var line = new Line2D.Double(segment.lon1() * sx, segment.lat1() * sy, segment.lon2() * sx, segment.lat2() * sy);
        Area buffered = new Area(new BasicStroke((float)(2 * metres), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(line));
        return buffered.createTransformedArea(AffineTransform.getScaleInstance(1 / sx, 1 / sy));
    }
    // Disjoint latitude bands cannot share a boundary; process each with its own conservative scale.
    private static Area erodeByLatitudeBands(Area area, List<Bounds> bounds, double metres) {
        var sorted = new ArrayList<>(bounds);
        sorted.sort(java.util.Comparator.comparingDouble(Bounds::getMinLat));
        Area result = new Area();
        int i = 0;
        while (i < sorted.size()) {
            double lo = sorted.get(i).getMinLat(), hi = sorted.get(i++).getMaxLat();
            while (i < sorted.size() && sorted.get(i).getMinLat() <= hi) hi = Math.max(hi, sorted.get(i++).getMaxLat());
            Area band = new Area(area);
            band.intersect(new Area(new Rectangle2D.Double(-180, lo, 360, hi - lo)));
            result.add(erode(band, metres));
        }
        return result;
    }
    private static Area erode(Area area, double metres) {
        if (metres > 50_000_000) return new Area();
        Rectangle2D b = area.getBounds2D(); double maxLat = Math.max(Math.abs(b.getMinY()), Math.abs(b.getMaxY()));
        double sx = 110_000 * Math.cos(Math.toRadians(maxLat)), sy = 110_000;
        AffineTransform toMetric = AffineTransform.getScaleInstance(sx, sy);
        Area metric = area.createTransformedArea(toMetric);
        Area edge = new Area(new BasicStroke((float)(2 * metres)).createStrokedShape(metric));
        metric.subtract(edge);
        return metric.createTransformedArea(AffineTransform.getScaleInstance(1 / sx, 1 / sy));
    }
    private static String revision(OsmDataLayer layer, List<Bounds> bounds, List<ReviewScanInput.HighwaySegment> ways, String incompleteWitness, OsmProvenance provenance) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            java.util.UUID layerId;
            synchronized (LAYER_IDS) { layerId = LAYER_IDS.computeIfAbsent(layer, unused -> java.util.UUID.randomUUID()); }
            digest.update((layerId + ":" + bounds + ":" + ways + ":" + incompleteWitness + ":" + provenance).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
