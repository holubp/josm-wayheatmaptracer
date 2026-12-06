package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage.ASSESSED;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage.BOUNDARY_MARGIN;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage.CAPACITY;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage.CHANGED_IMAGERY;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage.UNKNOWN_COMPARISON_SUPPORT;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage.UNKNOWN_IMAGERY;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage.UNKNOWN_OSM;

import java.awt.BasicStroke;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.ManagedModernPreviewSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.SupportedPortion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ComparisonSupport;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.HighwaySegment;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileDecoderClassifier;

/** Image-first, read-only comparison of native heatmap ridges with detached highway stretches. */
public final class HighwayGapDetector {
    private static final int TILE = TileDecoderClassifier.TILE_SIZE;
    private static final int CACHED_TILES = 64;
    private static final int MAX_CENTRES = 120_000;
    private static final int MAX_ROADS = 200_000;
    private static final int MAX_PORTIONS = 1_000;
    private static final int MAX_ROAD_VISITS = 12_000_000;

    private static final double PROFILE_METRES = 5;
    private static final double MIN_PROFILE_PIXELS = 1.25;
    private static final double MIN_PEAK = .18;
    private static final double MIN_DIP = .15;
    private static final double ROAD_DIRECTION = Math.cos(Math.toRadians(32));
    private static final double CONNECTION_DIRECTION = Math.cos(Math.toRadians(52));
    private static final double MAX_GAP_METRES = 2;
    private static final double MIN_COMPARISON_OVERLAP_METRES = 6;
    private static final double MIN_GROUP_OVERLAP_METRES = 8;
    private static final double GROUP_DIRECTION = Math.cos(Math.toRadians(18));
    private final int cachedTiles;

    public HighwayGapDetector() {
        this(CACHED_TILES);
    }

    HighwayGapDetector(int cachedTiles) {
        if (cachedTiles < 1) throw new IllegalArgumentException("Scalar tile cache must hold at least one tile");
        this.cachedTiles = cachedTiles;
    }

    /** Physical image and OSM halo needed around each compared ridge sample. */
    public static ComparisonSupport comparisonSupport(ReviewScanOptions options) {
        return new ComparisonSupport(Math.min(Double.MAX_VALUE,
                roadNeighbourhood(options) + onRoadWindow(options) + PROFILE_METRES));
    }

    private static double roadNeighbourhood(ReviewScanOptions options) {
        double tolerance = options.highwayToleranceMetres();
        return tolerance + Math.max(6, tolerance);
    }

    private static double onRoadWindow(ReviewScanOptions options) {
        return Math.min(3, options.highwayToleranceMetres() / 2);
    }

    /**
     * Reads only the exact prepared identities and returns geographic evidence inside assessed coverage.
     * A failed read invalidates the frozen scan. Capacity refusal retains the excluded geographic area.
     *
     * @throws CancellationException if the caller cancels before completion
     */
    public ReviewScanResult detect(ReviewScanInput input, PreparedRasterReader reader, CancellationToken token) {
        Objects.requireNonNull(input);
        Objects.requireNonNull(reader);
        Objects.requireNonNull(token);
        check(token);
        double halo = comparisonSupport(input.options()).requiredHaloMetres();
        ScanCoverage coverage = new ScanCoverage(input);
        if (input.comparisonSupport().isEmpty() || input.comparisonSupport().get().requiredHaloMetres() < halo) {
            return coverage.refused(UNKNOWN_COMPARISON_SUPPORT);
        }
        if (coverage.assessed.isEmpty()) return coverage.result(List.of());
        if (input.highways().size() > MAX_ROADS || halo > 100_000) {
            return coverage.refused(CAPACITY);
        }

        Frame frame = new Frame(input.source().zoom());
        Raster raster = new Raster(frame, coverage.available, input.source().palette(), reader, token, cachedTiles);
        List<ManagedTileAddress> addresses = input.tileManifest().keySet().stream()
                .sorted(Comparator.comparingInt(ManagedTileAddress::y).thenComparingInt(ManagedTileAddress::x)).toList();
        try {
            // Validate every prepared original, including tiles outside the sampling footprint.
            Area missing = new Area(coverage.downloaded);
            Area coarse = new Area();
            for (ManagedTileAddress address : addresses) {
                check(token);
                TileIdentity identity = input.tileManifest().get(address);
                if (!input.eligibleAddresses().contains(address)
                        || !identity.source().equals(input.source()) || !identity.address().equals(address)) {
                    return coverage.refused(CHANGED_IMAGERY);
                }
                Rectangle2D bounds = frame.tileBounds(address);
                Area tileArea = new Area(bounds);
                boolean tooCoarse = frame.maximumPitch(address) > PROFILE_METRES / MIN_PROFILE_PIXELS;
                raster.validate(identity, !tooCoarse);
                if (tooCoarse) coarse.add(tileArea);
                missing.subtract(tileArea);
            }
            coverage.excludeCoarse(coarse, halo);
            coverage.excludeMissing(missing, halo);
            if (coverage.assessed.isEmpty()) return coverage.result(List.of());

            RidgeGraph graph = RidgeGraph.extract(raster, addresses, coverage.assessed, token);
            List<List<RidgePoint>> paths = graph.paths(raster, coverage.assessed, token);
            ComparisonWork work = new ComparisonWork(token);
            List<Road> segments = new ArrayList<>();
            for (HighwaySegment highway : input.highways()) {
                check(token);
                Road road = new Road(highway, frame);
                if (!Double.isFinite(road.length)) return coverage.refused(UNKNOWN_OSM);
                if (road.length > 0) segments.add(road);
            }
            RoadIndex roads = new RoadIndex(segments, work);
            List<ReviewArea> results = compare(paths, roads, raster, coverage, input.options(), token);
            results = groupAreas(results, frame, coverage.assessed, work);
            check(token);
            return coverage.result(results);
        } catch (ChangedImagery exception) {
            check(token);
            return coverage.refused(CHANGED_IMAGERY);
        } catch (CapacityExceeded exception) {
            check(token);
            return coverage.refused(CAPACITY);
        }
    }

    private static void check(CancellationToken token) {
        if (token.isCancelled()) throw new CancellationException();
    }

    private static final class CapacityExceeded extends RuntimeException { }
    private static final class ChangedImagery extends RuntimeException { }

    private static final class ScanCoverage {
        private final Area downloaded;
        private final Area available;
        private final Area assessed;
        private final EnumMap<Coverage, Area> exclusions = new EnumMap<>(Coverage.class);

        ScanCoverage(ReviewScanInput input) {
            downloaded = input.downloaded().area();
            available = new Area(downloaded);
            assessed = input.assessable().area();
            assessed.intersect(downloaded);
            exclude(UNKNOWN_IMAGERY, input.unknownImagery().area());
            exclude(UNKNOWN_OSM, input.unknownOsm().area());
            exclude(UNKNOWN_COMPARISON_SUPPORT, input.unknownSupport().area());
            exclude(BOUNDARY_MARGIN, input.boundaryMargin().area());
            available.subtract(exclusions.get(UNKNOWN_IMAGERY));
            available.subtract(exclusions.get(UNKNOWN_OSM));
        }

        void excludeCoarse(Area coarse, double halo) {
            coarse.intersect(downloaded);
            if (coarse.isEmpty()) return;
            available.subtract(coarse);
            Area excluded = buffered(coarse, metricTransform(downloaded.getBounds2D()), halo);
            excluded.intersect(downloaded);
            excluded.subtract(exclusions.get(UNKNOWN_OSM));
            exclusions.get(BOUNDARY_MARGIN).subtract(excluded);
            exclude(UNKNOWN_COMPARISON_SUPPORT, excluded);
        }

        void excludeMissing(Area missing, double halo) {
            missing.intersect(downloaded);
            Area unavailable = new Area(exclusions.get(UNKNOWN_IMAGERY));
            unavailable.add(missing);
            available.subtract(unavailable);
            if (unavailable.isEmpty()) return;
            AffineTransform metric = metricTransform(downloaded.getBounds2D());
            Area excluded = buffered(unavailable, metric, halo);
            excluded.intersect(downloaded);
            excluded.subtract(exclusions.get(UNKNOWN_OSM));
            excluded.subtract(exclusions.get(UNKNOWN_COMPARISON_SUPPORT));
            exclusions.get(BOUNDARY_MARGIN).subtract(excluded);
            exclude(UNKNOWN_IMAGERY, excluded);
        }

        void exclude(Coverage reason, Area region) {
            region.intersect(downloaded);
            assessed.subtract(region);
            exclusions.merge(reason, region, (prior, extra) -> { prior.add(extra); return prior; });
        }

        ReviewScanResult refused(Coverage reason) {
            exclude(reason, new Area(assessed));
            return result(List.of());
        }

        ReviewScanResult result(List<ReviewArea> areas) {
            EnumMap<Coverage, Footprint> result = new EnumMap<>(Coverage.class);
            result.put(ASSESSED, new Footprint(assessed));
            exclusions.forEach((reason, area) -> result.put(reason, new Footprint(area)));
            return new ReviewScanResult(areas, result);
        }
    }

    private static AffineTransform metricTransform(Rectangle2D bounds) {
        double mostPolar = Math.max(Math.abs(bounds.getMinY()), Math.abs(bounds.getMaxY()));
        return AffineTransform.getScaleInstance(110_000 * Math.cos(Math.toRadians(mostPolar)), 110_000);
    }

    private static Area buffered(Area source, AffineTransform metric, double radiusMetres) {
        Area local = source.createTransformedArea(metric);
        local.add(new Area(new BasicStroke((float) (2 * radiusMetres), BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND).createStrokedShape(local)));
        local.transform(AffineTransform.getScaleInstance(1 / metric.getScaleX(), 1 / metric.getScaleY()));
        return local;
    }

    private record Frame(int zoom) {
        double size() { return (1L << zoom) * (double) TILE; }
        double x(double lon) { return (lon + 180) / 360 * size(); }
        double y(double lat) {
            double sin = Math.sin(Math.toRadians(lat));
            return (.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI)) * size();
        }
        double lon(double x) { return x / size() * 360 - 180; }
        double lat(double y) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y / size())))); }
        double pitch(double y) { return ManagedModernPreviewSource.nativePitchMeters(zoom, lat(y)); }
        double maximumPitch(ManagedTileAddress address) {
            double top = address.y() * (double) TILE;
            return pitch(Math.max(top, Math.min(size() / 2, top + TILE)));
        }
        GeographicPoint point(double x, double y) { return new GeographicPoint(lon(x), lat(y)); }

        Rectangle2D tileBounds(ManagedTileAddress tile) {
            long x = (long) tile.x() * TILE, y = (long) tile.y() * TILE;
            return new Rectangle2D.Double(lon(x), lat(y + TILE),
                    lon(x + TILE) - lon(x), lat(y) - lat(y + TILE));
        }

        boolean containsSegment(Area area, double x0, double y0, double x1, double y1) {
            if (!area.contains(lon(x0), lat(y0)) || !area.contains(lon(x1), lat(y1))) return false;
            double west = lon(Math.min(x0, x1));
            double south = lat(Math.max(y0, y1));
            // A conservative rectangle test also catches a subpixel hole between the centres.
            return area.contains(west, south, Math.max(Math.ulp(west), lon(Math.max(x0, x1)) - west),
                    Math.max(Math.ulp(south), lat(Math.min(y0, y1)) - south));
        }
    }

    private record Pixel(long x, long y) { }

    /** Scan-local cache of one byte of semantic scalar intensity per native source pixel. */
    private static final class Raster {
        private final Frame frame;
        private final Area available;
        private final String palette;
        private final PreparedRasterReader reader;
        private final CancellationToken token;
        private final int capacity;
        private final Map<Pixel, TileIdentity> sources = new HashMap<>();
        private final LinkedHashMap<Pixel, byte[]> tiles = new LinkedHashMap<>(16, .75f, true);

        Raster(Frame frame, Area available, String palette, PreparedRasterReader reader, CancellationToken token,
                int capacity) {
            this.frame = frame;
            this.available = available;
            this.palette = palette;
            this.reader = reader;
            this.token = token;
            this.capacity = capacity;
        }

        void validate(TileIdentity identity, boolean sampleable) {
            BufferedImage image = read(identity);
            if (!sampleable) return;
            Pixel key = new Pixel(identity.address().x(), identity.address().y());
            sources.put(key, identity);
            // Prime the first bounded group in scan order without evicting it during validation.
            if (tiles.size() < capacity) tiles.put(key, scalar(image));
        }

        private BufferedImage read(TileIdentity identity) {
            check(token);
            BufferedImage image = reader.read(identity, token).orElse(null);
            check(token);
            if (image == null || image.getWidth() != TILE || image.getHeight() != TILE) throw new ChangedImagery();
            return image;
        }

        byte[] tile(Pixel key) {
            byte[] tile = tiles.get(key);
            if (tile != null) return tile;
            TileIdentity identity = sources.get(key);
            if (identity == null) return null;
            if (tiles.size() == capacity) tiles.remove(tiles.keySet().iterator().next());
            tile = scalar(read(identity));
            tiles.put(key, tile);
            return tile;
        }

        private byte[] scalar(BufferedImage image) {
            byte[] tile = new byte[TILE * TILE];
            int[] row = new int[TILE];
            for (int y = 0; y < TILE; y++) {
                check(token);
                image.getRGB(0, y, TILE, 1, row, 0, TILE);
                for (int x = 0; x < TILE; x++) {
                    int argb = row[x];
                    if ((argb >>> 24) == 0 || (argb & 0xffffff) == 0) continue;
                    double intensity = ManagedModernPreviewSource.scalarIntensity(argb, palette,
                            IntensitySamplingMode.COLOR_MAPPING);
                    tile[y * TILE + x] = (byte) Math.round(255 * intensity);
                }
            }
            return tile;
        }

        double at(long x, long y) {
            byte[] tile = tile(new Pixel(Math.floorDiv(x, TILE), Math.floorDiv(y, TILE)));
            return tile == null ? Double.NaN
                    : (tile[Math.floorMod(y, TILE) * TILE + Math.floorMod(x, TILE)] & 255) / 255.0;
        }

        // World coordinates are pixel boundaries; the scalar samples live at index + 0.5.
        double sample(double x, double y) {
            long ix = (long) Math.floor(x - .5), iy = (long) Math.floor(y - .5);
            double fx = x - .5 - ix, fy = y - .5 - iy;
            if (!frame.containsSegment(available, ix + .5, iy + .5, ix + 1.5, iy + 1.5)) return Double.NaN;
            double a = at(ix, iy), b = at(ix + 1, iy);
            double c = at(ix, iy + 1), d = at(ix + 1, iy + 1);
            return (a + (b - a) * fx) * (1 - fy) + (c + (d - c) * fx) * fy;
        }

        boolean bothShoulders(double x, double y, double nx, double ny, double pitch, double peak) {
            double outer = PROFILE_METRES / pitch;
            if (outer < MIN_PROFILE_PIXELS || !frame.containsSegment(available,
                    x - nx * outer, y - ny * outer, x + nx * outer, y + ny * outer)) return false;
            for (int side = -1; side <= 1; side += 2) {
                double shoulder = Double.POSITIVE_INFINITY;
                // Probe progressively further so a nearby distinct line cannot hide the intervening dip.
                for (int i = 0; i <= 5; i++) {
                    double distance = side * (MIN_PROFILE_PIXELS + (outer - MIN_PROFILE_PIXELS) * i / 5);
                    double value = sample(x + nx * distance, y + ny * distance);
                    if (!Double.isFinite(value)) return false;
                    shoulder = Math.min(shoulder, value);
                }
                if (peak - shoulder < Math.max(MIN_DIP, peak * .24)) return false;
            }
            return true;
        }
    }

    private static final class RidgePoint {
        final Pixel pixel;
        final double x, y, tx, ty, strength;
        final RidgePoint[] edges = new RidgePoint[2];
        boolean visited;

        RidgePoint(Pixel pixel, double x, double y, double tx, double ty, double strength) {
            this.pixel = pixel;
            this.x = x;
            this.y = y;
            this.tx = tx;
            this.ty = ty;
            this.strength = strength;
        }

        int side(RidgePoint other) {
            return (other.x - x) * tx + (other.y - y) * ty > 0 ? 1 : 0;
        }

        boolean adjacent(RidgePoint other) {
            return Math.abs(pixel.x - other.pixel.x) <= 1 && Math.abs(pixel.y - other.pixel.y) <= 1;
        }
    }

    private static final class RidgeGraph {
        private final Map<Pixel, RidgePoint> centres = new HashMap<>();
        private final List<RidgePoint> ordered = new ArrayList<>();

        static RidgeGraph extract(Raster raster, List<ManagedTileAddress> addresses, Area assessed,
                CancellationToken token) {
            RidgeGraph graph = new RidgeGraph();
            for (ManagedTileAddress address : addresses) {
                check(token);
                if (!assessed.intersects(raster.frame.tileBounds(address))) continue;
                // Keep the owning tile while sampling its neighbours through the cache.
                byte[] tile = raster.tile(new Pixel(address.x(), address.y()));
                if (tile == null) continue;
                long left = address.x() * (long) TILE, top = address.y() * (long) TILE;
                for (int y = 0; y < TILE; y++) {
                    check(token);
                    double pitch = raster.frame.pitch(top + y + .5);
                    for (int x = 0; x < TILE; x++) {
                        double centre = (tile[y * TILE + x] & 255) / 255.0;
                        if (centre < MIN_PEAK || !assessed.contains(raster.frame.lon(left + x + .5),
                                raster.frame.lat(top + y + .5))) continue;
                        RidgePoint point = measure(raster, left + x, top + y, pitch, centre);
                        if (point != null && assessed.contains(raster.frame.lon(point.x), raster.frame.lat(point.y))) {
                            if (graph.ordered.size() == MAX_CENTRES) throw new CapacityExceeded();
                            graph.centres.put(point.pixel, point);
                            graph.ordered.add(point);
                        }
                    }
                }
            }
            return graph;
        }

        // The most negative Hessian direction is transverse to a ridge. A local quadratic locates its centre.
        private static RidgePoint measure(Raster raster, long x, long y, double pitch, double centre) {
            if (!raster.frame.containsSegment(raster.available, x - .5, y - .5, x + 1.5, y + 1.5)) return null;
            double l = raster.at(x - 1, y), r = raster.at(x + 1, y);
            double u = raster.at(x, y - 1), d = raster.at(x, y + 1);
            double xx = l + r - 2 * centre, yy = u + d - 2 * centre;
            double xy = (raster.at(x + 1, y + 1) + raster.at(x - 1, y - 1)
                    - raster.at(x + 1, y - 1) - raster.at(x - 1, y + 1)) / 4;
            double separation = Math.hypot(xx - yy, 2 * xy);
            double curvature = (xx + yy - separation) * .5;
            double along = (xx + yy + separation) * .5;
            if (!Double.isFinite(curvature) || curvature > -.024 || along < curvature * .48) return null;
            double nx = xy, ny = curvature - xx;
            if (Math.abs(nx) + Math.abs(ny) < Math.abs(curvature - yy) + Math.abs(xy)) {
                nx = curvature - yy;
                ny = xy;
            }
            double norm = Math.hypot(nx, ny);
            nx /= norm;
            ny /= norm;
            double offset = -((r - l) * nx + (d - u) * ny) / (2 * curvature);
            double shiftX = nx * offset, shiftY = ny * offset;
            // Half-open source cells give an exact inter-pixel centre a single deterministic owner.
            if (shiftX < -.5 || shiftX >= .5 || shiftY < -.5 || shiftY >= .5) return null;
            double px = x + .5 + shiftX, py = y + .5 + shiftY;
            double peak = Math.max(centre, raster.sample(px, py));
            if (!raster.bothShoulders(px, py, nx, ny, pitch, peak)) return null;
            return new RidgePoint(new Pixel(x, y), px, py, -ny, nx, peak);
        }

        List<List<RidgePoint>> paths(Raster raster, Area assessed, CancellationToken token) {
            connect(raster, assessed, false, token);
            connect(raster, assessed, true, token);
            List<List<RidgePoint>> paths = new ArrayList<>();
            for (RidgePoint point : ordered) {
                check(token);
                if (point.edges[0] == null || point.edges[1] == null) walk(point, paths, token);
            }
            for (RidgePoint point : ordered) {
                check(token);
                walk(point, paths, token);
            }
            return paths;
        }

        private void connect(Raster raster, Area assessed, boolean allowGap, CancellationToken token) {
            Map<RidgePoint, RidgePoint[]> proposals = new HashMap<>();
            int radius = allowGap ? 2 : 1;
            for (RidgePoint point : ordered) {
                check(token);
                if (point.edges[0] != null && point.edges[1] != null) continue;
                RidgePoint[] best = new RidgePoint[2];
                double[] scores = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
                for (int dy = -radius; dy <= radius; dy++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        RidgePoint candidate = centres.get(new Pixel(point.pixel.x + dx, point.pixel.y + dy));
                        if (candidate == null || candidate == point || allowGap == point.adjacent(candidate)) continue;
                        int side = point.side(candidate);
                        int otherSide = candidate.side(point);
                        if (point.edges[side] != null || candidate.edges[otherSide] != null) continue;
                        if (allowGap && (point.edges[1 - side] == null || candidate.edges[1 - otherSide] == null)) continue;
                        double score = linkScore(point, candidate, raster, assessed, allowGap);
                        if (score < scores[side]) {
                            scores[side] = score;
                            best[side] = candidate;
                        }
                    }
                }
                proposals.put(point, best);
            }
            for (RidgePoint point : ordered) {
                check(token);
                RidgePoint[] best = proposals.get(point);
                if (best == null) continue;
                for (int side = 0; side < 2; side++) {
                    RidgePoint candidate = best[side];
                    if (candidate == null || !proposals.containsKey(candidate)) continue;
                    int otherSide = candidate.side(point);
                    if (proposals.get(candidate)[otherSide] == point) {
                        point.edges[side] = candidate;
                        candidate.edges[otherSide] = point;
                    }
                }
            }
        }

        private static double linkScore(RidgePoint a, RidgePoint b, Raster raster, Area assessed, boolean gap) {
            double dx = b.x - a.x, dy = b.y - a.y;
            double length = Math.hypot(dx, dy);
            if (length < .4 || length > (gap ? 2.6 : 1.9)) return Double.POSITIVE_INFINITY;
            double alignA = Math.abs((a.tx * dx + a.ty * dy) / length);
            double alignB = Math.abs((b.tx * dx + b.ty * dy) / length);
            if (Math.min(alignA, alignB) < (gap ? .91 : CONNECTION_DIRECTION)
                    || (gap && length * raster.frame.pitch((a.y + b.y) / 2) > MAX_GAP_METRES)
                    || !raster.frame.containsSegment(assessed, a.x, a.y, b.x, b.y)) {
                return Double.POSITIVE_INFINITY;
            }
            return length + (2 - alignA - alignB);
        }

        private static void walk(RidgePoint start, List<List<RidgePoint>> paths, CancellationToken token) {
            if (start.visited) return;
            RidgePoint previous = null;
            RidgePoint current = start;
            List<RidgePoint> path = new ArrayList<>();
            while (current != null && !current.visited) {
                check(token);
                current.visited = true;
                path.add(current);
                RidgePoint next = current.edges[0] == previous ? current.edges[1] : current.edges[0];
                previous = current;
                current = next;
            }
            if (current == start) path.add(current);
            if (path.size() >= 2) paths.add(path);
        }
    }

    private record Road(double ax, double ay, double bx, double by, double dx, double dy, double length) {
        Road(HighwaySegment segment, Frame frame) {
            this(frame.x(segment.lon1()), frame.y(segment.lat1()), frame.x(segment.lon2()), frame.y(segment.lat2()));
        }

        Road(double ax, double ay, double bx, double by) {
            this(ax, ay, bx, by, bx - ax, by - ay, Math.hypot(bx - ax, by - ay));
        }

        RoadHit hit(double x, double y, double tx, double ty, double direction) {
            if (Math.abs((tx * dx + ty * dy) / length) < direction) return null;
            double position = ((x - ax) * dx + (y - ay) * dy) / (length * length);
            // A projected station only witnesses road geometry within the segment's extent.
            if (position < 0 || position > 1) return null;
            double px = ax + position * dx, py = ay + position * dy;
            return new RoadHit(px, py, dx / length, dy / length, Math.hypot(x - px, y - py));
        }
    }

    private record RoadHit(double x, double y, double tx, double ty, double distance) { }

    private static final class ComparisonWork {
        private final CancellationToken token;
        private int visits;

        ComparisonWork(CancellationToken token) {
            this.token = token;
        }

        void visit() {
            if (++visits > MAX_ROAD_VISITS) throw new CapacityExceeded();
            if (visits % 256 == 0) check(token);
        }
    }

    /** Bounding tree indexes stretches by geometry alone, independent of way direction and identity. */
    private static final class RoadIndex {
        private static final int LEAF_SIZE = 12;
        private final Road[] roads;
        private final RoadNode root;
        private final ComparisonWork work;

        RoadIndex(List<Road> segments, ComparisonWork work) {
            this.work = work;
            roads = segments.toArray(Road[]::new);
            root = build(0, roads.length);
        }

        private RoadNode build(int start, int end) {
            check(work.token);
            if (start == end) return null;
            double left = Double.POSITIVE_INFINITY, right = Double.NEGATIVE_INFINITY;
            double top = Double.POSITIVE_INFINITY, bottom = Double.NEGATIVE_INFINITY;
            for (int i = start; i < end; i++) {
                if (i % 1024 == 0) check(work.token);
                Road road = roads[i];
                left = Math.min(left, Math.min(road.ax, road.bx));
                right = Math.max(right, Math.max(road.ax, road.bx));
                top = Math.min(top, Math.min(road.ay, road.by));
                bottom = Math.max(bottom, Math.max(road.ay, road.by));
            }
            if (end - start <= LEAF_SIZE) return new RoadNode(left, top, right, bottom, start, end, null, null);
            Comparator<Road> order = right - left >= bottom - top
                    ? Comparator.comparingDouble(road -> road.ax + road.bx)
                    : Comparator.comparingDouble(road -> road.ay + road.by);
            Arrays.sort(roads, start, end, order);
            int middle = start + (end - start) / 2;
            return new RoadNode(left, top, right, bottom, start, end, build(start, middle), build(middle, end));
        }

        RoadHit match(double x, double y, double tx, double ty, double radius, double direction) {
            return match(root, x, y, tx, ty, radius, direction, null);
        }

        private RoadHit match(RoadNode node, double x, double y, double tx, double ty, double limit,
                double direction, RoadHit best) {
            if (node == null) return best;
            work.visit();
            double radius = best == null ? limit : best.distance;
            if (x + radius < node.left || x - radius > node.right
                    || y + radius < node.top || y - radius > node.bottom) return best;
            if (node.first != null) {
                best = match(node.first, x, y, tx, ty, limit, direction, best);
                return match(node.second, x, y, tx, ty, limit, direction, best);
            }
            for (int i = node.start; i < node.end; i++) {
                RoadHit hit = roads[i].hit(x, y, tx, ty, direction);
                if (hit != null && hit.distance <= limit && preferred(hit, best, tx, ty)) best = hit;
            }
            return best;
        }

        private static boolean preferred(RoadHit hit, RoadHit best, double tx, double ty) {
            if (best == null || hit.distance < best.distance - 1e-7) return true;
            if (hit.distance > best.distance + 1e-7) return false;
            double alignment = Math.abs(hit.tx * tx + hit.ty * ty);
            double bestAlignment = Math.abs(best.tx * tx + best.ty * ty);
            if (Math.abs(alignment - bestAlignment) > 1e-7) return alignment > bestAlignment;
            return hit.x < best.x || (hit.x == best.x && hit.y < best.y);
        }
    }

    private record RoadNode(double left, double top, double right, double bottom, int start, int end,
            RoadNode first, RoadNode second) { }

    private enum Evidence { EXPLAINED, MISSING, DEVIATION, UNKNOWN }

    private record OnRoadPeak(double x, double y, double strength) { }

    private record OnRoad(OnRoadPeak peak, boolean available) {
        private static final OnRoad BLANK = new OnRoad(null, true);
        private static final OnRoad UNAVAILABLE = new OnRoad(null, false);
    }

    private record RidgeEdge(RidgePoint a, RidgePoint b, double x, double y, double dx, double dy,
            double pixels, double pitch, boolean direct, RoadHit road) {
        double length() { return pixels * pitch; }
        double supportedLength() { return direct ? length() : 0; }
    }

    private record MeasuredPath(List<RidgeEdge> edges, Evidence[] labels) { }

    private static List<ReviewArea> compare(List<List<RidgePoint>> paths, RoadIndex roads, Raster raster,
            ScanCoverage coverage, ReviewScanOptions options, CancellationToken token) {
        List<MeasuredPath> measuredPaths = new ArrayList<>();
        for (List<RidgePoint> path : paths) {
            check(token);
            List<RidgeEdge> edges = new ArrayList<>();
            double length = 0;
            for (int i = 1; i < path.size(); i++) {
                check(token);
                RidgePoint a = path.get(i - 1), b = path.get(i);
                double x = (a.x + b.x) / 2, y = (a.y + b.y) / 2;
                double dx = b.x - a.x, dy = b.y - a.y;
                double pixels = Math.hypot(dx, dy), pitch = raster.frame.pitch(y);
                boolean direct = a.adjacent(b) && raster.sample(x, y) >= MIN_PEAK;
                length += direct ? pixels * pitch : 0;
                edges.add(new RidgeEdge(a, b, x, y, dx / pixels, dy / pixels, pixels, pitch, direct,
                        roads.match(x, y, dx / pixels, dy / pixels, roadNeighbourhood(options) / pitch, ROAD_DIRECTION)));
            }
            if (length < options.minimumOutsideLengthMetres()) continue;
            Evidence[] labels = classify(edges, raster, options, token);
            MeasuredPath measured = new MeasuredPath(edges, labels);
            markUnknownComparison(measured, raster.frame, coverage, token);
            measuredPaths.add(measured);
        }
        List<ReviewArea> areas = new ArrayList<>();
        int totalPortions = 0;
        for (MeasuredPath measured : measuredPaths) {
            keepAssessedEvidence(measured, raster.frame, coverage.assessed, token);
            totalPortions += appendAreas(areas, measured, raster.frame, coverage.assessed, options,
                    MAX_PORTIONS - totalPortions, token);
        }
        return areas;
    }

    private static Evidence[] classify(List<RidgeEdge> edges, Raster raster,
            ReviewScanOptions options, CancellationToken token) {
        Evidence[] labels = new Evidence[edges.size()];
        for (int i = 0; i < edges.size();) {
            check(token);
            RidgeEdge first = edges.get(i);
            if (first.road == null) {
                labels[i++] = Evidence.MISSING;
                continue;
            }
            boolean explained = first.road.distance * first.pitch <= options.highwayToleranceMetres();
            int end = i + 1;
            double overlap = 0;
            while (end < edges.size() && coherentRoad(edges.get(end - 1), edges.get(end), options, explained)) {
                overlap += supportedRoadAdvance(edges.get(end - 1), edges.get(end));
                if ((++end & 255) == 0) check(token);
            }
            if (overlap < MIN_COMPARISON_OVERLAP_METRES) {
                Arrays.fill(labels, i, end, Evidence.MISSING);
            } else if (explained) {
                Arrays.fill(labels, i, end, Evidence.EXPLAINED);
            } else {
                classifyAlongRoad(edges, labels, i, end, raster, options, token);
            }
            i = end;
        }
        return labels;
    }

    private static void classifyAlongRoad(List<RidgeEdge> edges, Evidence[] labels, int start, int end,
            Raster raster, ReviewScanOptions options, CancellationToken token) {
        int independentStart = start;
        double overlap = 0;
        OnRoadPeak previousPeak = null;
        for (int i = start; i < end; i++) {
            check(token);
            RidgeEdge edge = edges.get(i);
            OnRoad onRoad = onRoad(edge, raster, options);
            double advance = previousPeak == null || onRoad.peak == null ? 0
                    : onRoadAdvance(previousPeak, onRoad.peak, edges.get(i - 1), edge, raster);
            if (advance <= 0 || !Double.isFinite(advance)) {
                rejectShortOnRoadRun(labels, independentStart, i, overlap);
                independentStart = i;
                overlap = 0;
            }
            if (!onRoad.available || Double.isNaN(advance)) {
                labels[i] = Evidence.UNKNOWN;
                independentStart = i + 1;
                previousPeak = null;
            } else if (onRoad.peak == null) {
                labels[i] = Evidence.DEVIATION;
                independentStart = i + 1;
                previousPeak = null;
            } else {
                labels[i] = Evidence.MISSING;
                overlap += advance;
                previousPeak = onRoad.peak;
            }
        }
        rejectShortOnRoadRun(labels, independentStart, end, overlap);
    }

    private static void rejectShortOnRoadRun(Evidence[] labels, int start, int end, double overlap) {
        if (overlap < MIN_COMPARISON_OVERLAP_METRES) Arrays.fill(labels, start, end, Evidence.DEVIATION);
    }

    private static double onRoadAdvance(OnRoadPeak previous, OnRoadPeak next, RidgeEdge before, RidgeEdge after,
            Raster raster) {
        double dx = next.x - previous.x, dy = next.y - previous.y;
        double length = Math.hypot(dx, dy);
        double along = (dx * (before.dx + after.dx) + dy * (before.dy + after.dy)) / 2;
        if (along <= 0 || Math.min(Math.abs(dx * before.road.tx + dy * before.road.ty),
                Math.abs(dx * after.road.tx + dy * after.road.ty)) < ROAD_DIRECTION * length) return 0;
        if (!raster.frame.containsSegment(raster.available, previous.x, previous.y, next.x, next.y)) return Double.NaN;
        for (int step = 1; step < 4; step++) {
            double fraction = step / 4.0;
            double value = raster.sample(previous.x + dx * fraction, previous.y + dy * fraction);
            if (!Double.isFinite(value)) return Double.NaN;
            if (value < MIN_PEAK) return 0;
        }
        double groundAdvance = along * (before.pitch + after.pitch) / 2;
        return Math.max(0, Math.min(groundAdvance, supportedRoadAdvance(before, after)));
    }

    private static double supportedRoadAdvance(RidgeEdge previous, RidgeEdge next) {
        double dx = next.road.x - previous.road.x, dy = next.road.y - previous.road.y;
        double tangentAdvance = (dx * (previous.dx + next.dx) + dy * (previous.dy + next.dy)) / 2;
        double groundAdvance = tangentAdvance * (previous.pitch + next.pitch) / 2;
        double directLength = (previous.supportedLength() + next.supportedLength()) / 2;
        return Math.max(-directLength, Math.min(directLength, groundAdvance));
    }

    private static boolean coherentRoad(RidgeEdge previous, RidgeEdge next, ReviewScanOptions options, boolean explained) {
        if (next.road == null || (next.road.distance * next.pitch <= options.highwayToleranceMetres()) != explained) {
            return false;
        }
        double dx = next.road.x - previous.road.x, dy = next.road.y - previous.road.y;
        double pitch = (previous.pitch + next.pitch) / 2;
        return Math.hypot(dx, dy) * pitch <= Math.max(2, (previous.length() + next.length()) * 1.4)
                && (dx * next.dx + dy * next.dy) * pitch >= -.35;
    }

    private static OnRoad onRoad(RidgeEdge edge, Raster raster, ReviewScanOptions options) {
        RoadHit road = edge.road;
        double nx = -road.ty, ny = road.tx;
        double radius = onRoadWindow(options) / edge.pitch;
        int steps = Math.max(3, Math.min(64, (int) Math.ceil(radius * 4)));
        double interval = radius / steps;
        double[] profile = new double[2 * steps + 1];
        // Even an apparently blank on-road profile must have readable support on both sides.
        double shoulderRadius = radius + PROFILE_METRES / edge.pitch;
        double westX = road.x - nx * shoulderRadius, westY = road.y - ny * shoulderRadius;
        double eastX = road.x + nx * shoulderRadius, eastY = road.y + ny * shoulderRadius;
        if (!raster.frame.containsSegment(raster.available, westX, westY, eastX, eastY)
                || !Double.isFinite(raster.sample(westX, westY)) || !Double.isFinite(raster.sample(eastX, eastY))) {
            return OnRoad.UNAVAILABLE;
        }
        for (int i = 0; i < profile.length; i++) {
            double offset = (i - steps) * interval;
            profile[i] = raster.sample(road.x + nx * offset, road.y + ny * offset);
            if (!Double.isFinite(profile[i])) return OnRoad.UNAVAILABLE;
        }
        OnRoadPeak best = null;
        for (int i = 1; i + 1 < profile.length; i++) {
            double peak = profile[i];
            if (peak < MIN_PEAK || peak < profile[i - 1] || peak <= profile[i + 1]) continue;
            double offset = (i - steps) * interval;
            double x = road.x + nx * offset, y = road.y + ny * offset;
            double separation = Math.hypot(x - edge.x, y - edge.y);
            if (separation < 1.5 || !raster.bothShoulders(x, y, nx, ny, edge.pitch, peak)) continue;
            if (!raster.frame.containsSegment(raster.available, x, y, edge.x, edge.y)) return OnRoad.UNAVAILABLE;
            double dip = Double.POSITIVE_INFINITY;
            for (int step = 1; step < 8; step++) {
                double fraction = step / 8.0;
                double value = raster.sample(x + (edge.x - x) * fraction, y + (edge.y - y) * fraction);
                if (!Double.isFinite(value)) return OnRoad.UNAVAILABLE;
                dip = Math.min(dip, value);
            }
            double weakerPeak = Math.min(peak, Math.min(edge.a.strength, edge.b.strength));
            if (weakerPeak - dip >= Math.max(MIN_DIP, weakerPeak * .24)
                    && (best == null || peak > best.strength
                    || (peak == best.strength && (x < best.x || (x == best.x && y < best.y))))) {
                best = new OnRoadPeak(x, y, peak);
            }
        }
        return best == null ? OnRoad.BLANK : new OnRoad(best, true);
    }

    private static void markUnknownComparison(MeasuredPath path, Frame frame, ScanCoverage coverage,
            CancellationToken token) {
        for (int i = 0; i < path.labels.length;) {
            check(token);
            if (path.labels[i] != Evidence.UNKNOWN) {
                i++;
                continue;
            }
            int end = i + 1;
            while (end < path.labels.length && path.labels[end] == Evidence.UNKNOWN) {
                if ((++end & 255) == 0) check(token);
            }
            GeographicShape geometry = shape(path.edges, i, end, frame, BasicStroke.CAP_BUTT);
            coverage.exclude(UNKNOWN_IMAGERY, geometry.footprint);
            i = end;
        }
    }

    private static void keepAssessedEvidence(MeasuredPath path, Frame frame, Area assessed, CancellationToken token) {
        for (int i = 0; i < path.labels.length; i++) {
            if ((i & 255) == 0) check(token);
            if (path.labels[i] == Evidence.MISSING || path.labels[i] == Evidence.DEVIATION) {
                RidgeEdge edge = path.edges.get(i);
                if (!frame.containsSegment(assessed, edge.a.x, edge.a.y, edge.b.x, edge.b.y)) {
                    path.labels[i] = Evidence.UNKNOWN;
                }
            }
        }
    }

    private static int appendAreas(List<ReviewArea> areas, MeasuredPath path, Frame frame, Area assessed,
            ReviewScanOptions options, int remainingPortions, CancellationToken token) {
        List<RidgeEdge> edges = path.edges;
        Evidence[] labels = path.labels;
        List<SupportedPortion> portions = new ArrayList<>();
        int count = 0;
        int priorEnd = -1;
        for (int i = 0; i < labels.length;) {
            check(token);
            Evidence label = labels[i];
            int end = i + 1;
            double length = edges.get(i).supportedLength();
            while (end < labels.length && labels[end] == label) {
                length += edges.get(end++).supportedLength();
                if ((end & 255) == 0) check(token);
            }
            if ((label == Evidence.MISSING || label == Evidence.DEVIATION)
                    && length >= options.minimumOutsideLengthMetres()) {
                if (count == remainingPortions) throw new CapacityExceeded();
                if (priorEnd != i && !portions.isEmpty()) {
                    areas.add(area(portions));
                    portions.clear();
                }
                GeographicShape geometry = shape(edges, i, end, frame, BasicStroke.CAP_ROUND);
                geometry.footprint.intersect(assessed);
                Reason reason = label == Evidence.MISSING ? Reason.MISSING_WAY : Reason.SUSPICIOUS_DEVIATION;
                portions.add(new SupportedPortion(reason, length, geometry.points, new Footprint(geometry.footprint)));
                priorEnd = end;
                count++;
            }
            i = end;
        }
        if (!portions.isEmpty()) areas.add(area(portions));
        return count;
    }

    private static ReviewArea area(List<SupportedPortion> portions) {
        Area footprint = new Area();
        for (SupportedPortion portion : portions) footprint.add(portion.footprint().area());
        return new ReviewArea(new Footprint(footprint), portions);
    }

    private static List<ReviewArea> groupAreas(List<ReviewArea> areas, Frame frame, Area assessed, ComparisonWork work) {
        if (areas.size() < 2) return areas;
        List<Rectangle2D> bounds = areas.stream().map(area -> area.footprint().area().getBounds2D()).toList();
        RoadIndex[] links = new RoadIndex[areas.size()];
        int[] owners = new int[areas.size()];
        Arrays.setAll(owners, index -> index);
        for (int i = 0; i < areas.size(); i++) {
            for (int j = i + 1; j < areas.size(); j++) {
                work.visit();
                if (!bounds.get(i).intersects(bounds.get(j)) || owner(owners, i) == owner(owners, j)) continue;
                if (links[i] == null) links[i] = new RoadIndex(portionLines(areas.get(i), frame, work.token), work);
                if (overlap(areas.get(j), links[i], frame, assessed, work)) {
                    owners[owner(owners, j)] = owner(owners, i);
                }
            }
        }
        Map<Integer, List<SupportedPortion>> grouped = new LinkedHashMap<>();
        for (int i = 0; i < areas.size(); i++) {
            grouped.computeIfAbsent(owner(owners, i), unused -> new ArrayList<>()).addAll(areas.get(i).portions());
        }
        return grouped.values().stream().map(HighwayGapDetector::area).toList();
    }

    private static int owner(int[] owners, int index) {
        while (owners[index] != index) {
            owners[index] = owners[owners[index]];
            index = owners[index];
        }
        return index;
    }

    private static List<Road> portionLines(ReviewArea area, Frame frame, CancellationToken token) {
        List<Road> lines = new ArrayList<>();
        for (SupportedPortion portion : area.portions()) {
            for (int i = 1; i < portion.points().size(); i++) {
                if ((i & 255) == 0) check(token);
                GeographicPoint a = portion.points().get(i - 1), b = portion.points().get(i);
                Road line = line(a, b, frame);
                if (line.length > 0) lines.add(line);
            }
        }
        return lines;
    }

    private static Road line(GeographicPoint a, GeographicPoint b, Frame frame) {
        return new Road(frame.x(a.lon()), frame.y(a.lat()), frame.x(b.lon()), frame.y(b.lat()));
    }

    private static boolean overlap(ReviewArea area, RoadIndex neighbours, Frame frame, Area assessed,
            ComparisonWork work) {
        for (SupportedPortion portion : area.portions()) {
            double length = 0, firstDisplacement = 0;
            for (int i = 1; i < portion.points().size(); i++) {
                work.visit();
                Road line = line(portion.points().get(i - 1), portion.points().get(i), frame);
                if (line.length <= 0) continue;
                double x = (line.ax + line.bx) / 2, y = (line.ay + line.by) / 2;
                double pitch = frame.pitch(y), tx = line.dx / line.length, ty = line.dy / line.length;
                RoadHit match = neighbours.match(x, y, tx, ty, Math.max(3 / pitch, 2), GROUP_DIRECTION);
                if (match == null || !frame.containsSegment(assessed, x, y, match.x, match.y)) {
                    length = 0;
                    continue;
                }
                double displacement = ((match.y - y) * tx - (match.x - x) * ty) * pitch;
                if (length == 0 || Math.abs(displacement - firstDisplacement) > .7 + pitch) {
                    length = 0;
                    firstDisplacement = displacement;
                }
                length += line.length * pitch;
                if (length >= MIN_GROUP_OVERLAP_METRES) return true;
            }
        }
        return false;
    }

    private record GeographicShape(List<GeographicPoint> points, Area footprint) { }

    private static GeographicShape shape(List<RidgeEdge> edges, int start, int end, Frame frame, int cap) {
        List<GeographicPoint> points = new ArrayList<>(end - start + 1);
        RidgePoint first = edges.get(start).a;
        points.add(frame.point(first.x, first.y));
        for (int index = start; index < end; index++) {
            RidgePoint point = edges.get(index).b;
            points.add(frame.point(point.x, point.y));
        }
        Path2D path = new Path2D.Double();
        path.moveTo(points.get(0).lon(), points.get(0).lat());
        for (int i = 1; i < points.size(); i++) path.lineTo(points.get(i).lon(), points.get(i).lat());
        AffineTransform metric = metricTransform(path.getBounds2D());
        float width = (float) Math.max(3, 2 * edges.get(start).pitch);
        Area footprint = new Area(new BasicStroke(width, cap, BasicStroke.JOIN_ROUND)
                .createStrokedShape(metric.createTransformedShape(path)));
        footprint.transform(AffineTransform.getScaleInstance(1 / metric.getScaleX(), 1 / metric.getScaleY()));
        return new GeographicShape(points, footprint);
    }
}
