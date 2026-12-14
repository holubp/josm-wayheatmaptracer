package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.DecisionRule.*;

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
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.ManagedModernPreviewSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.SupportedPortion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanEvidence.BandProfile;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanEvidence.JunctionCheck;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanEvidence.JunctionOutcome;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanEvidence.ValleyProfile;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ComparisonSupport;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.HighwaySegment;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.RidgeDecision;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.RidgeMeasurement;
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
    private static final int MAX_CONTINUATION_PIXELS = 4;
    private static final double MAX_CONTINUATION_METRES = 7;
    private static final double MAX_VERTEX_GAP_METRES = 2;
    private static final double MIN_COMPARISON_OVERLAP_METRES = 6;
    private static final double MIN_GROUP_OVERLAP_METRES = 8;
    private static final double GROUP_DIRECTION = Math.cos(Math.toRadians(18));
    private static final double BROAD_CORE_HALF_WIDTH_METRES = 1.5;
    private static final double BROAD_CORE_FLAT_FRACTION = .90;
    private static final double BROAD_CORE_DOMINANCE = 2;
    private static final double SEPARATE_VALLEY_FRACTION = .40;
    private static final int MAX_SEPARATION_PROBES = 128;
    private final int cachedTiles;
    private final int maximumPortions;

    public HighwayGapDetector() {
        this(CACHED_TILES);
    }

    HighwayGapDetector(int cachedTiles) {
        this(cachedTiles, MAX_PORTIONS);
    }

    HighwayGapDetector(int cachedTiles, int maximumPortions) {
        if (cachedTiles < 1) throw new IllegalArgumentException("Scalar tile cache must hold at least one tile");
        if (maximumPortions < 1) throw new IllegalArgumentException("Result capacity must hold at least one portion");
        this.cachedTiles = cachedTiles;
        this.maximumPortions = maximumPortions;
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
        return detect(input, reader, token, percent -> { });
    }

    ReviewScanResult detect(ReviewScanInput input, PreparedRasterReader reader, CancellationToken token,
            IntConsumer reportPercent) {
        return detect(input, reader, token, reportPercent, null);
    }

    ReviewScanResult detect(ReviewScanInput input, PreparedRasterReader reader, CancellationToken token,
            IntConsumer reportPercent, Consumer<ReviewScanEvidence.RidgeEdge> evidence) {
        ScanProgress progress = new ScanProgress(reportPercent);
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
        Raster raster = new Raster(frame, coverage.available, input.source(), reader, token,
                cachedTiles, input.options().traceSensitivity());
        List<ManagedTileAddress> addresses = input.tileManifest().keySet().stream()
                .sorted(Comparator.comparingInt(ManagedTileAddress::y).thenComparingInt(ManagedTileAddress::x)).toList();
        try {
            // Validate every prepared original, including tiles outside the sampling footprint.
            Area missing = new Area(coverage.downloaded);
            Area coarse = new Area();
            int validated = 0;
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
                progress.update(0, 10, ++validated, addresses.size());
            }
            coverage.excludeCoarse(coarse, halo);
            coverage.excludeMissing(missing, halo);
            if (coverage.assessed.isEmpty()) return coverage.result(List.of());

            RidgeGraph graph = RidgeGraph.extract(raster, addresses, coverage.assessed, token, progress);
            List<List<RidgePoint>> paths = graph.paths(raster, coverage.assessed, token, progress);
            ComparisonWork work = new ComparisonWork(token);
            List<Road> segments = new ArrayList<>();
            for (HighwaySegment highway : input.highways()) {
                check(token);
                Road road = new Road(highway, frame);
                if (!Double.isFinite(road.length)) return coverage.refused(UNKNOWN_OSM);
                if (road.length > 0) segments.add(road);
            }
            RoadIndex roads = new RoadIndex(segments, work, true);
            coverage.notes = new RidgeNotes(frame, paths.stream().mapToInt(path -> path.size() - 1).sum(), evidence);
            Rectangle2D view = input.priorityCentre().<Rectangle2D>map(point ->
                    new Rectangle2D.Double(point.lon(), point.lat(), 0, 0)).orElseGet(coverage.downloaded::getBounds2D);
            List<ReviewArea> results = compare(paths, roads, raster, coverage, input.options(), token, progress,
                    maximumPortions, work, view);
            progress.update(95, 95, 0, 1);
            results = numberAreas(groupAreas(results, frame, coverage.assessed, work));
            if (coverage.notes.capacityExcluded != null) {
                coverage.exclude(CAPACITY, coverage.notes.capacityExcluded);
            }
            check(token);
            progress.update(99, 99, 0, 1);
            return coverage.result(results);
        } catch (ChangedImagery exception) {
            check(token);
            return coverage.refused(CHANGED_IMAGERY);
        } catch (CapacityExceeded exception) {
            check(token);
            return coverage.refused(CAPACITY);
        }
    }

    /** Fixed stage weights; count actual work within each stage. The owner publishes completion. */
    private static final class ScanProgress {
        private final IntConsumer listener;
        private int last;

        ScanProgress(IntConsumer listener) {
            this.listener = Objects.requireNonNull(listener);
        }

        void update(int start, int end, long done, long total) {
            int percent = start + (int) ((end - start) * done / Math.max(1L, total));
            if (percent > last) {
                last = percent;
                listener.accept(percent);
            }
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
        private RidgeNotes notes;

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
            return notes == null ? new ReviewScanResult(areas, result) : new ReviewScanResult(areas, result, notes);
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
    private record ScalarTile(byte[] values, boolean calibrated) { }

    /** Scan-local cache of one byte of semantic scalar intensity per native source pixel. */
    private static final class Raster {
        private final Frame frame;
        private final Area available;
        private final ScanSource source;
        private final PreparedRasterReader reader;
        private final CancellationToken token;
        private final int capacity;
        private final double traceMinimumPeak;
        private final ReviewScanOptions.TraceSensitivity sensitivity;
        private final double corroboratedDip;
        private final Map<Pixel, TileIdentity> sources = new HashMap<>();
        private final LinkedHashMap<Pixel, ScalarTile> tiles = new LinkedHashMap<>(16, .75f, true);

        Raster(Frame frame, Area available, ScanSource source, PreparedRasterReader reader, CancellationToken token,
                int capacity, ReviewScanOptions.TraceSensitivity sensitivity) {
            this.frame = frame;
            this.available = available;
            this.source = source;
            this.reader = reader;
            this.token = token;
            this.capacity = capacity;
            this.traceMinimumPeak = sensitivity.minimumPeak;
            this.sensitivity = sensitivity;
            this.corroboratedDip = sensitivity.corroboratedDip;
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

        ScalarTile tile(Pixel key) {
            ScalarTile tile = tiles.get(key);
            if (tile != null) return tile;
            TileIdentity identity = sources.get(key);
            if (identity == null) return null;
            if (tiles.size() == capacity) tiles.remove(tiles.keySet().iterator().next());
            tile = scalar(read(identity));
            tiles.put(key, tile);
            return tile;
        }

        private ScalarTile scalar(BufferedImage image) {
            byte[] tile = new byte[TILE * TILE];
            int[] row = new int[TILE];
            byte[] levels = ReviewPalette.levels(source, image, sensitivity);
            for (int y = 0; y < TILE; y++) {
                check(token);
                if (levels != null) {
                    image.getRaster().getSamples(0, y, TILE, 1, 0, row);
                    for (int x = 0; x < TILE; x++) tile[y * TILE + x] = levels[row[x]];
                    continue;
                }
                image.getRGB(0, y, TILE, 1, row, 0, TILE);
                for (int x = 0; x < TILE; x++) {
                    int argb = row[x];
                    if ((argb >>> 24) == 0 || (argb & 0xffffff) == 0) continue;
                    double intensity = ManagedModernPreviewSource.scalarIntensity(argb, source.palette(),
                            IntensitySamplingMode.COLOR_MAPPING);
                    tile[y * TILE + x] = (byte) Math.round(255 * intensity);
                }
            }
            return new ScalarTile(tile, levels != null);
        }

        double at(long x, long y) {
            ScalarTile tile = tile(new Pixel(Math.floorDiv(x, TILE), Math.floorDiv(y, TILE)));
            return tile == null ? Double.NaN
                    : (tile.values[Math.floorMod(y, TILE) * TILE + Math.floorMod(x, TILE)] & 255) / 255.0;
        }

        // Avoid spending ridge capacity on isolated flecks. The graph still
        // has to confirm continuation in the measured direction on both sides.
        boolean hasOppositeSupport(long x, long y) {
            if (supportedPair(x, y, 1, 0) || supportedPair(x, y, 0, 1)
                    || supportedPair(x, y, 1, 1) || supportedPair(x, y, 1, -1)) return true;
            // Where a thin line changes rows, one neighbour can be diagonal
            // and the other axial. Require at least 135 degrees between them.
            for (int sign = -1; sign <= 1; sign += 2) {
                if (at(x + sign, y) >= traceMinimumPeak && (at(x - sign, y - 1) >= traceMinimumPeak
                        || at(x - sign, y + 1) >= traceMinimumPeak)) return true;
                if (at(x, y + sign) >= traceMinimumPeak && (at(x - 1, y - sign) >= traceMinimumPeak
                        || at(x + 1, y - sign) >= traceMinimumPeak)) return true;
            }
            return false;
        }

        private boolean supportedPair(long x, long y, int dx, int dy) {
            return at(x - dx, y - dy) >= traceMinimumPeak && at(x + dx, y + dy) >= traceMinimumPeak;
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

        boolean directlySupports(RidgePoint a, RidgePoint b) {
            if (!a.adjacent(b)) return false;
            double mid = sample((a.x + b.x) / 2, (a.y + b.y) / 2);
            if (mid >= traceMinimumPeak) return true;
            // At a common pixel corner the two diagonal samples contribute
            // only half their strength. The faint pass verifies the longer
            // chain before these links can become measured evidence.
            return (a.nativeFloor || b.nativeFloor) && mid >= traceMinimumPeak * .5
                    && at(a.pixel.x, a.pixel.y) >= traceMinimumPeak
                    && at(b.pixel.x, b.pixel.y) >= traceMinimumPeak;
        }

        ShoulderSupport shoulders(double x, double y, double nx, double ny, double pitch, double peak) {
            double outer = PROFILE_METRES / pitch;
            if (outer < MIN_PROFILE_PIXELS || !frame.containsSegment(available,
                    x - nx * outer, y - ny * outer, x + nx * outer, y + ny * outer)) return ShoulderSupport.NONE;
            boolean weakSide = false;
            for (int side = -1; side <= 1; side += 2) {
                double shoulder = Double.POSITIVE_INFINITY;
                // Probe progressively further so a nearby distinct line cannot hide the intervening dip.
                for (int i = 0; i <= 5; i++) {
                    double distance = side * (MIN_PROFILE_PIXELS + (outer - MIN_PROFILE_PIXELS) * i / 5);
                    double value = sample(x + nx * distance, y + ny * distance);
                    if (!Double.isFinite(value)) return ShoulderSupport.NONE;
                    shoulder = Math.min(shoulder, value);
                }
                double dip = peak - shoulder;
                if (dip < Math.max(MIN_DIP, peak * .24)) {
                    if (weakSide || dip < Math.max(corroboratedDip, peak * .24)) {
                        return ShoulderSupport.NONE;
                    }
                    weakSide = true;
                }
            }
            return weakSide ? ShoulderSupport.ONE_WEAK : ShoulderSupport.FULL;
        }
    }

    private enum ShoulderSupport { NONE, ONE_WEAK, FULL }

    private static final class RidgePoint {
        final Pixel pixel;
        final double x, y, tx, ty, strength;
        final RidgePoint[] edges = new RidgePoint[2];
        final boolean needsContinuity;
        final boolean nativeFloor;
        boolean visited;

        RidgePoint(Pixel pixel, double x, double y, double tx, double ty, double strength) {
            this(pixel, x, y, tx, ty, strength, false, false);
        }

        RidgePoint(Pixel pixel, double x, double y, double tx, double ty, double strength,
                boolean needsContinuity, boolean nativeFloor) {
            this.pixel = pixel;
            this.x = x;
            this.y = y;
            this.tx = tx;
            this.ty = ty;
            this.strength = strength;
            this.needsContinuity = needsContinuity;
            this.nativeFloor = nativeFloor;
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
        private final List<RidgePoint> provisional = new ArrayList<>();

        static RidgeGraph extract(Raster raster, List<ManagedTileAddress> addresses, Area assessed,
                CancellationToken token, ScanProgress progress) {
            RidgeGraph graph = new RidgeGraph();
            long totalRows = (long) addresses.size() * TILE;
            for (int tileIndex = 0; tileIndex < addresses.size(); tileIndex++) {
                ManagedTileAddress address = addresses.get(tileIndex);
                check(token);
                if (!assessed.intersects(raster.frame.tileBounds(address))) continue;
                // Keep the owning tile while sampling its neighbours through the cache.
                ScalarTile tile = raster.tile(new Pixel(address.x(), address.y()));
                if (tile == null) continue;
                long left = address.x() * (long) TILE, top = address.y() * (long) TILE;
                for (int y = 0; y < TILE; y++) {
                    check(token);
                    progress.update(10, 65, (long) tileIndex * TILE + y, totalRows);
                    double pitch = raster.frame.pitch(top + y + .5);
                    for (int x = 0; x < TILE; x++) {
                        int strength = tile.values[y * TILE + x] & 255;
                        double centre = strength / 255.0;
                        if (centre < raster.traceMinimumPeak || !assessed.contains(raster.frame.lon(left + x + .5),
                                raster.frame.lat(top + y + .5))) continue;
                        boolean weak = tile.calibrated && strength == ReviewPalette.FAINT_FLOOR;
                        if (weak && !raster.hasOppositeSupport(left + x, top + y)) continue;
                        RidgePoint point = measure(raster, left + x, top + y, pitch, centre, weak);
                        if (point != null && assessed.contains(raster.frame.lon(point.x), raster.frame.lat(point.y))) {
                            if (graph.ordered.size() + graph.provisional.size() == MAX_CENTRES) throw new CapacityExceeded();
                            if (point.needsContinuity) {
                                graph.provisional.add(point);
                            } else {
                                graph.centres.put(point.pixel, point);
                                graph.ordered.add(point);
                            }
                        }
                    }
                }
            }
            return graph;
        }

        // The most negative Hessian direction is transverse to a ridge. A local quadratic locates its centre.
        private static RidgePoint measure(Raster raster, long x, long y, double pitch, double centre,
                boolean needsContinuity) {
            if (!raster.frame.containsSegment(raster.available, x - .5, y - .5, x + 1.5, y + 1.5)) return null;
            double l = raster.at(x - 1, y), r = raster.at(x + 1, y);
            double u = raster.at(x, y - 1), d = raster.at(x, y + 1);
            double xx = l + r - 2 * centre, yy = u + d - 2 * centre;
            double xy = (raster.at(x + 1, y + 1) + raster.at(x - 1, y - 1)
                    - raster.at(x + 1, y - 1) - raster.at(x - 1, y + 1)) / 4;
            double separation = Math.hypot(xx - yy, 2 * xy);
            double curvature = (xx + yy - separation) * .5;
            double along = (xx + yy + separation) * .5;
            if (!Double.isFinite(curvature) || curvature > -.024) return null;
            // A one-cell diagonal has no axial neighbours. Its sampled Hessian
            // looks like a spot even with a peak on both sides along the line.
            // Admit only an unambiguous diagonal, still subject to the two
            // shoulders and the two-step continuity check in each direction.
            if (along < curvature * .48) {
                if (!needsContinuity || l != 0 || r != 0 || u != 0 || d != 0
                        || raster.supportedPair(x, y, 1, 1) == raster.supportedPair(x, y, 1, -1)) return null;
            }
            double nx = xy, ny = curvature - xx;
            if (Math.abs(nx) + Math.abs(ny) < Math.abs(curvature - yy) + Math.abs(xy)) {
                nx = curvature - yy;
                ny = xy;
            }
            double norm = Math.hypot(nx, ny);
            if (!(norm > 0)) return null;
            nx /= norm;
            ny /= norm;
            double offset = -((r - l) * nx + (d - u) * ny) / (2 * curvature);
            double shiftX = nx * offset, shiftY = ny * offset;
            // Half-open source cells give an exact inter-pixel centre a single deterministic owner.
            if (shiftX < -.5 || shiftX >= .5 || shiftY < -.5 || shiftY >= .5) return null;
            double px = x + .5 + shiftX, py = y + .5 + shiftY;
            double peak = Math.max(centre, raster.sample(px, py));
            ShoulderSupport support = raster.shoulders(px, py, nx, ny, pitch, peak);
            if (support == ShoulderSupport.NONE) return null;
            return new RidgePoint(new Pixel(x, y), px, py, -ny, nx, peak,
                    needsContinuity || support == ShoulderSupport.ONE_WEAK, needsContinuity);
        }

        List<List<RidgePoint>> paths(Raster raster, Area assessed, CancellationToken token, ScanProgress progress) {
            progress.update(65, 65, 0, 1);
            connect(raster, assessed, LinkPass.DIRECT, token);
            progress.update(72, 72, 0, 1);
            connect(raster, assessed, LinkPass.GAP, token);
            if (!provisional.isEmpty()) connectFaint(raster, assessed, token);
            // Resolve adjacent subpixel pairs before looking past them for a continuation.
            reconnectSupportedEnds(raster, assessed, token, 1);
            reconnectSupportedEnds(raster, assessed, token, MAX_CONTINUATION_PIXELS);
            progress.update(79, 79, 0, 1);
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

        private enum LinkPass { DIRECT, GAP, FAINT }

        private void connectFaint(Raster raster, Area assessed, CancellationToken token) {
            // Fill unused ends only after the original graph has made its choices.
            for (RidgePoint point : provisional) {
                check(token);
                centres.put(point.pixel, point);
            }
            ordered.addAll(provisional);
            connect(raster, assessed, LinkPass.FAINT, token);
            List<RidgePoint> unsupported = new ArrayList<>();
            for (RidgePoint point : provisional) {
                check(token);
                RidgePoint before = secondWitness(point, 0, raster);
                RidgePoint after = secondWitness(point, 1, raster);
                // A short closed loop cannot reuse one observation on both sides.
                if (before == null || after == null || before == after
                        || before == point.edges[1] || after == point.edges[0]
                        || (point.nativeFloor && needsLongerRun(point, raster) && !sustained(point, raster))) {
                    unsupported.add(point);
                }
            }
            // Decide against the same graph for all points, then disconnect failures together.
            for (RidgePoint point : unsupported) {
                check(token);
                for (int side = 0; side < 2; side++) {
                    RidgePoint other = point.edges[side];
                    if (other != null) {
                        other.edges[other.side(point)] = null;
                        point.edges[side] = null;
                    }
                }
            }
        }

        private static boolean needsLongerRun(RidgePoint p, Raster raster) {
            for (RidgePoint q : p.edges) {
                if (raster.sample((p.x + q.x) / 2, (p.y + q.y) / 2) < raster.traceMinimumPeak) return true;
            }
            return false;
        }

        // Two samples on either side are enough for ordinary peaks. A row
        // change at the very bottom of the display ramp needs a longer run:
        // three times the usual four edges. Never count the same cycle twice.
        private static boolean sustained(RidgePoint start, Raster raster) {
            int steps = 0;
            for (int direction = 0; direction < 2; direction++) {
                RidgePoint p = start;
                int side = direction;
                while (p.edges[side] != null) {
                    RidgePoint q = p.edges[side];
                    if (!raster.directlySupports(p, q)) break;
                    if (++steps >= 12) return true;
                    if (q == start) return false;
                    side = 1 - q.side(p);
                    p = q;
                }
            }
            return false;
        }

        private static RidgePoint secondWitness(RidgePoint point, int side, Raster raster) {
            // Two successive native samples on each side must follow the ridge as it bends.
            for (int i = 0; i < 2; i++) {
                RidgePoint next = point.edges[side];
                if (next == null || !raster.directlySupports(point, next)) return null;
                side = 1 - next.side(point);
                point = next;
            }
            return point;
        }

        private void connect(Raster raster, Area assessed, LinkPass pass, CancellationToken token) {
            boolean allowGap = pass == LinkPass.GAP;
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
                        if (pass == LinkPass.FAINT && !point.needsContinuity && !candidate.needsContinuity) continue;
                        int side = point.side(candidate);
                        int otherSide = candidate.side(point);
                        if (point.edges[side] != null || candidate.edges[otherSide] != null) continue;
                        if (allowGap && (point.edges[1 - side] == null || candidate.edges[1 - otherSide] == null)) continue;
                        double score = linkScore(point, candidate, raster, assessed, allowGap);
                        if (score < scores[side] && (pass != LinkPass.FAINT || raster.directlySupports(point, candidate))) {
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

        // A curved peak can yield two nearly coincident centres, or none in a cell
        // where the quadratic estimate falls outside its owner. Keep all existing links.
        private void reconnectSupportedEnds(Raster raster, Area assessed, CancellationToken token, int radius) {
            Map<RidgePoint, RidgePoint> proposals = new HashMap<>();
            for (RidgePoint point : ordered) {
                check(token);
                if (!isEnd(point)) continue;
                RidgePoint only = null;
                search:
                for (int dy = -radius; dy <= radius; dy++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        if (radius > 1 && Math.abs(dx) <= 1 && Math.abs(dy) <= 1) continue;
                        RidgePoint other = centres.get(new Pixel(point.pixel.x + dx, point.pixel.y + dy));
                        if (other == null || other == point || !isEnd(other)
                                || point.edges[point.side(other)] != null || other.edges[other.side(point)] != null
                                || !continuous(point, other, raster, assessed)) continue;
                        if (only != null) {
                            only = null; // No guessing at a fork.
                            break search;
                        }
                        only = other;
                    }
                }
                if (only != null) proposals.put(point, only);
            }
            for (RidgePoint point : ordered) {
                check(token);
                RidgePoint other = proposals.get(point);
                if (other == null || proposals.get(other) != point || !isEnd(point)
                        || crossesRidge(point, other, proposals)) continue;
                point.edges[point.side(other)] = other;
                other.edges[other.side(point)] = point;
            }
        }

        private static boolean isEnd(RidgePoint p) {
            return (p.edges[0] == null) != (p.edges[1] == null);
        }

        private static boolean continuous(RidgePoint a, RidgePoint b, Raster raster, Area assessed) {
            double dx = b.x - a.x, dy = b.y - a.y;
            double length = Math.hypot(dx, dy);
            if (length < 1e-6 || length > MAX_CONTINUATION_PIXELS
                    || Math.abs(a.tx * dx + a.ty * dy) < length * ROAD_DIRECTION
                    || Math.abs(b.tx * dx + b.ty * dy) < length * ROAD_DIRECTION
                    || Math.abs(a.tx * b.tx + a.ty * b.ty) < ROAD_DIRECTION
                    || !raster.frame.containsSegment(assessed, a.x, a.y, b.x, b.y)) return false;
            if (a.adjacent(b)) return length < .4 && raster.directlySupports(a, b);
            double pitch = raster.frame.pitch((a.y + b.y) / 2);
            // Do not build a long trace by chaining isolated one-edge fragments.
            if (length * pitch > MAX_CONTINUATION_METRES
                    || secondWitness(a, 1 - a.side(b), raster) == null
                    || secondWitness(b, 1 - b.side(a), raster) == null) return false;
            // This is a break in extracted centres, not permission to bridge blank
            // imagery. Verify the ridge at half-pixel spacing. Nonadjacent links
            // still contribute zero to the supported length.
            int steps = (int) Math.ceil(2 * length);
            for (int i = 1; i < steps; i++) {
                double x = a.x + dx * i / steps, y = a.y + dy * i / steps;
                double peak = raster.sample(x, y);
                if (!(peak >= raster.traceMinimumPeak)
                        || raster.shoulders(x, y, -dy / length, dx / length, pitch, peak) != ShoulderSupport.FULL) {
                    return false;
                }
            }
            return true;
        }

        private boolean crossesRidge(RidgePoint a, RidgePoint b, Map<RidgePoint, RidgePoint> proposals) {
            // An intersecting segment has an end at most half its length from the crossing.
            int margin = MAX_CONTINUATION_PIXELS / 2 + 1;
            for (long y = Math.min(a.pixel.y, b.pixel.y) - margin; y <= Math.max(a.pixel.y, b.pixel.y) + margin; y++) {
                for (long x = Math.min(a.pixel.x, b.pixel.x) - margin; x <= Math.max(a.pixel.x, b.pixel.x) + margin; x++) {
                    RidgePoint p = centres.get(new Pixel(x, y));
                    if (p == null || p == a || p == b) continue;
                    for (RidgePoint q : p.edges) {
                        if (q != null && q != a && q != b && Line2D.linesIntersect(a.x, a.y, b.x, b.y, p.x, p.y, q.x, q.y)) {
                            return true;
                        }
                    }
                    RidgePoint q = proposals.get(p);
                    if (q != null && proposals.get(q) == p
                            && Line2D.linesIntersect(a.x, a.y, b.x, b.y, p.x, p.y, q.x, q.y)) return true;
                }
            }
            return false;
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

    private record Road(double ax, double ay, double bx, double by, double dx, double dy, double length,
                        HighwaySegment source) {
        Road(HighwaySegment segment, Frame frame) {
            this(frame.x(segment.lon1()), frame.y(segment.lat1()), frame.x(segment.lon2()), frame.y(segment.lat2()), segment);
        }

        Road(double ax, double ay, double bx, double by) {
            this(ax, ay, bx, by, null);
        }

        Road(double ax, double ay, double bx, double by, HighwaySegment source) {
            this(ax, ay, bx, by, bx - ax, by - ay, Math.hypot(bx - ax, by - ay), source);
        }

        RoadHit hit(double x, double y, double tx, double ty, double direction) {
            if (Math.abs((tx * dx + ty * dy) / length) < direction) return null;
            double position = position(x, y);
            // A projected station only witnesses road geometry within the segment's extent.
            if (position < 0 || position > 1) return null;
            double px = ax + position * dx, py = ay + position * dy;
            return new RoadHit(this, px, py, dx / length, dy / length, Math.hypot(x - px, y - py));
        }

        double position(double x, double y) {
            return ((x - ax) * dx + (y - ay) * dy) / (length * length);
        }

        double lateralDistance(double x, double y) {
            return ((x - ax) * dy - (y - ay) * dx) / length;
        }

        private boolean endsAt(double x, double y) {
            return (x == ax && y == ay) || (x == bx && y == by);
        }

        private OptionalLong endpointId(RoadVertex vertex) {
            if (source == null || source.endpoints().isEmpty()) return OptionalLong.empty();
            var endpoints = source.endpoints().get();
            return OptionalLong.of(vertex.x == ax && vertex.y == ay ? endpoints.from() : endpoints.to());
        }

        private boolean nearestIsVertex(RoadVertex vertex, RidgeEdge edge) {
            return nearestIsVertex(vertex, edge.x, edge.y);
        }

        private boolean nearestIsVertex(RoadVertex vertex, double x, double y) {
            double along = (x - vertex.x) * dx + (y - vertex.y) * dy;
            return vertex.x == ax && vertex.y == ay ? along <= 0 : along >= 0;
        }

        private double directionFrom(RoadVertex vertex, double tx, double ty) {
            double alignment = (tx * dx + ty * dy) / length;
            return vertex.x == ax && vertex.y == ay ? alignment : -alignment;
        }
    }

    private record RoadVertex(double x, double y) { }

    private record RoadHit(Road road, double x, double y, double tx, double ty, double distance) { }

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
        private final Map<RoadVertex, List<Road>> joins;

        RoadIndex(List<Road> segments, ComparisonWork work) {
            this(segments, work, false);
        }

        RoadIndex(List<Road> segments, ComparisonWork work, boolean matchVertices) {
            this.work = work;
            roads = segments.toArray(Road[]::new);
            root = build(0, roads.length);
            if (matchVertices) {
                joins = new HashMap<>();
                for (Road road : roads) {
                    check(work.token);
                    joins.computeIfAbsent(new RoadVertex(road.ax, road.ay), ignored -> new ArrayList<>()).add(road);
                    joins.computeIfAbsent(new RoadVertex(road.bx, road.by), ignored -> new ArrayList<>()).add(road);
                }
                joins.values().removeIf(incident -> incident.size() == 1);
            } else {
                joins = Map.of();
            }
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
            return match(x, y, tx, ty, radius, direction, 0);
        }

        RoadHit match(double x, double y, double tx, double ty, double radius, double direction, double vertexRadius) {
            return match(root, x, y, tx, ty, radius, direction, vertexRadius, null);
        }

        private RoadHit match(RoadNode node, double x, double y, double tx, double ty, double limit,
                double direction, double vertexLimit, RoadHit best) {
            if (node == null) return best;
            work.visit();
            double radius = best == null ? limit : best.distance;
            if (x + radius < node.left || x - radius > node.right
                    || y + radius < node.top || y - radius > node.bottom) return best;
            if (node.first != null) {
                best = match(node.first, x, y, tx, ty, limit, direction, vertexLimit, best);
                return match(node.second, x, y, tx, ty, limit, direction, vertexLimit, best);
            }
            for (int i = node.start; i < node.end; i++) {
                Road road = roads[i];
                RoadHit hit = road.hit(x, y, tx, ty, direction);
                if (hit == null && vertexLimit > 0) {
                    double radiusForVertex = best == null ? vertexLimit : Math.min(vertexLimit, best.distance);
                    hit = vertexHit(road, x, y, tx, ty, direction, radiusForVertex);
                }
                if (hit != null && hit.distance <= limit && preferred(hit, best, tx, ty)) best = hit;
            }
            return best;
        }

        List<RoadHit> finiteMatches(RidgeEdge edge, ReviewScanOptions options) {
            List<RoadHit> matches = new ArrayList<>();
            finiteMatches(root, edge, options.highwayToleranceMetres() / edge.pitch, matches);
            return matches;
        }

        private void finiteMatches(RoadNode node, RidgeEdge edge, double radius, List<RoadHit> matches) {
            if (node == null) return;
            work.visit();
            if (edge.x + radius < node.left || edge.x - radius > node.right
                    || edge.y + radius < node.top || edge.y - radius > node.bottom) return;
            if (node.first != null) {
                finiteMatches(node.first, edge, radius, matches);
                finiteMatches(node.second, edge, radius, matches);
                return;
            }
            for (int i = node.start; i < node.end; i++) {
                work.visit();
                RoadHit hit = finiteMatch(edge, roads[i], radius);
                if (hit != null) matches.add(hit);
            }
        }

        // Include oblique and endpoint-only alternatives: a directional match alone
        // cannot establish that the broad band contains no branch.
        boolean hasNearbyAlternative(RidgeEdge edge, Road witness, double radius) {
            return hasNearbyAlternative(root, edge, witness, radius + edge.pixels / 2);
        }

        private boolean hasNearbyAlternative(RoadNode node, RidgeEdge edge, Road witness, double radius) {
            if (node == null) return false;
            work.visit();
            if (edge.x + radius < node.left || edge.x - radius > node.right
                    || edge.y + radius < node.top || edge.y - radius > node.bottom) return false;
            if (node.first != null) return hasNearbyAlternative(node.first, edge, witness, radius)
                    || hasNearbyAlternative(node.second, edge, witness, radius);
            for (int i = node.start; i < node.end; i++) {
                work.visit();
                Road other = roads[i];
                if (other == witness) continue;
                double position = other.position(edge.x, edge.y);
                RoadVertex join = sharedVertex(witness, other);
                if (join != null && joins.getOrDefault(join, List.of()).size() == 2
                        && other.nearestIsVertex(join, edge)
                        && witness.directionFrom(join, other.dx / other.length, other.dy / other.length)
                            * other.directionFrom(join, other.dx / other.length, other.dy / other.length)
                            <= -ROAD_DIRECTION) continue;
                double t = Math.max(0, Math.min(1, position));
                if (Math.hypot(edge.x - other.ax - t * other.dx,
                        edge.y - other.ay - t * other.dy) <= radius) return true;
            }
            return false;
        }

        private RoadHit vertexHit(Road road, double x, double y, double tx, double ty, double direction, double limit) {
            double alignment = (tx * road.dx + ty * road.dy) / road.length;
            if (Math.abs(alignment) < direction) return null;
            boolean before = (x - road.ax) * road.dx + (y - road.ay) * road.dy < 0;
            RoadVertex vertex = before ? new RoadVertex(road.ax, road.ay) : new RoadVertex(road.bx, road.by);
            double distance = Math.hypot(vertex.x - x, vertex.y - y);
            if (distance > limit) return null;
            var incident = joins.get(vertex);
            if (incident == null) return null;
            double directionFrom = road.directionFrom(vertex, tx, ty);
            for (Road other : incident) {
                work.visit();
                if (other != road && !distinctEndpointIds(road, other, vertex)
                        && other.directionFrom(vertex, tx, ty) * Math.signum(directionFrom) <= -direction
                        && other.nearestIsVertex(vertex, x, y)) {
                    return new RoadHit(road, vertex.x, vertex.y, road.dx / road.length, road.dy / road.length, distance);
                }
            }
            return null;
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

    private enum Evidence { EXPLAINED, MISSING, DEVIATION, SHADOWED, UNKNOWN }

    private record OnRoadPeak(double x, double y, double strength) { }

    private record OnRoad(OnRoadPeak peak, Evidence evidence, boolean broad, BandProfile band, ValleyProfile valley) {
        private static final OnRoad BLANK = new OnRoad(null, Evidence.DEVIATION, false, null, null);
        private static final OnRoad UNAVAILABLE = new OnRoad(null, Evidence.UNKNOWN, false, null, null);
    }

    private record ValleyCheck(Evidence evidence, ValleyProfile profile) { }

    private record RidgeEdge(RidgePoint a, RidgePoint b, double x, double y, double dx, double dy,
            double pixels, double pitch, boolean direct, RoadHit road, double inspectionFraction,
            int originalEdge, RoadHit candidate, RoadProof proof) {
        double length() { return pixels * pitch; }
        double supportedLength() { return direct ? length() : 0; }
        boolean withinTolerance(ReviewScanOptions options) {
            return road != null && road.distance * pitch <= options.highwayToleranceMetres();
        }
        RidgeEdge withRoad(RoadHit hit) {
            return new RidgeEdge(a, b, x, y, dx, dy, pixels, pitch, direct, hit, inspectionFraction, originalEdge, candidate, proof);
        }

        RidgeEdge withCandidate() {
            return new RidgeEdge(a, b, x, y, dx, dy, pixels, pitch, direct, road, inspectionFraction,
                    originalEdge, road, proof);
        }

        RidgeEdge withProof(RoadProof value) {
            return new RidgeEdge(a, b, x, y, dx, dy, pixels, pitch, direct, road, inspectionFraction,
                    originalEdge, candidate, value);
        }

        RidgeEdge slice(RidgePoint from, RidgePoint to, double start, double end, Road boundaryRoad,
                Evidence original, Evidence decision) {
            double midX = (from.x + to.x) / 2, midY = (from.y + to.y) / 2;
            // Retain the observation used to classify competing traces. For a newly
            // clipped part, project onto the road already authorized by the boundary check.
            RoadHit hit = decision != Evidence.EXPLAINED && decision == original ? road
                    : boundaryRoad.hit(midX, midY, boundaryRoad.dx / boundaryRoad.length,
                            boundaryRoad.dy / boundaryRoad.length, ROAD_DIRECTION);
            double sample = inspectionFraction >= start && inspectionFraction < end
                    ? (inspectionFraction - start) / (end - start) : Double.NaN;
            return new RidgeEdge(from, to, midX, midY, dx, dy, pixels * (end - start), pitch, direct, hit, sample,
                    originalEdge, Double.isFinite(sample) ? candidate : null,
                    decision == original ? proof
                            : new RoadProof(FINITE_ROAD_BOUNDARY,
                                    decision == Evidence.EXPLAINED ? wayId(hit) : OptionalLong.empty(), OptionalDouble.empty()));
        }
    }

    private record RoadProof(ReviewArea.DecisionRule rule, OptionalLong explainingWay, OptionalDouble observedOverlapMetres,
            BandProfile band, ValleyProfile valley, JunctionCheck junction) {
        RoadProof(ReviewArea.DecisionRule rule, OptionalLong explainingWay, OptionalDouble overlap) {
            this(rule, explainingWay, overlap, null, null, null);
        }

        RoadProof(ReviewArea.DecisionRule rule, OptionalLong explainingWay, double overlap) {
            this(rule, explainingWay, Double.isFinite(overlap) && overlap >= 0
                    ? OptionalDouble.of(overlap) : OptionalDouble.empty());
        }

        RoadProof(ReviewArea.DecisionRule rule) {
            this(rule, OptionalLong.empty(), OptionalDouble.empty());
        }

        RoadProof withJunction(JunctionCheck check) {
            return new RoadProof(rule, explainingWay, observedOverlapMetres, band, valley, check);
        }
    }

    private static OptionalLong wayId(RoadHit hit) {
        return hit == null || hit.road.source == null ? OptionalLong.empty() : OptionalLong.of(hit.road.source.wayId());
    }

    private static void setProof(List<RidgeEdge> edges, int start, int end, RoadProof proof, CancellationToken token) {
        for (int i = start; i < end; i++) {
            if ((i & 255) == 0) check(token);
            edges.set(i, edges.get(i).withProof(proof));
        }
    }

    private record MeasuredPath(List<RidgeEdge> edges, Evidence[] labels) {
        // A closed walk has no natural start. Never split one run across the list
        // boundary before testing its supported length or recording its decision.
        MeasuredPath startAtTransition(CancellationToken token) {
            int n = labels.length;
            if (n < 2 || edges.get(0).a != edges.get(n - 1).b || labels[0] != labels[n - 1]) return this;
            int start = 1;
            while (start < n && labels[start] == labels[0]) {
                if ((++start & 255) == 0) check(token);
            }
            if (start == n) return this;
            List<RidgeEdge> rotated = new ArrayList<>(n);
            Evidence[] decisions = new Evidence[n];
            for (int i = 0; i < n; i++) {
                if ((i & 255) == 0) check(token);
                int j = (start + i) % n;
                rotated.add(edges.get(j));
                decisions[i] = labels[j];
            }
            return new MeasuredPath(rotated, decisions);
        }
    }

    /** One midpoint per directly supported edge at most, bounded by the ridge graph's centre limit.
     * The completed scan keeps these small arrays in memory for explicit point inspection.
     */
    private static final class RidgeNotes implements ReviewScanResult.RidgeLookup {
        private final Frame frame;
        private final double[] xs, ys;
        private final RidgeMeasurement[] measurements;
        private final Consumer<ReviewScanEvidence.RidgeEdge> evidence;
        private int size;
        private Area capacityExcluded;

        RidgeNotes(Frame frame, int capacity, Consumer<ReviewScanEvidence.RidgeEdge> evidence) {
            this.frame = frame;
            xs = new double[capacity];
            ys = new double[capacity];
            measurements = new RidgeMeasurement[capacity];
            this.evidence = evidence;
        }

        void record(List<RidgeEdge> edges, int start, int end, RidgeDecision decision, double length) {
            var measurement = decision == null ? null : new RidgeMeasurement(decision, length);
            for (int i = start; i < end; i++) {
                RidgeEdge edge = edges.get(i);
                if (evidence != null) capture(edge, decision, length);
                if (!edge.direct || measurement == null || !Double.isFinite(edge.inspectionFraction)) continue;
                // A clipped edge can report two disjoint pieces but still owns only one lookup sample.
                xs[size] = edge.a.x + (edge.b.x - edge.a.x) * edge.inspectionFraction;
                ys[size] = edge.a.y + (edge.b.y - edge.a.y) * edge.inspectionFraction;
                measurements[size++] = measurement;
            }
        }

        private void capture(RidgeEdge edge, RidgeDecision decision, double length) {
            RoadHit hit = edge.road;
            ReviewScanEvidence.RoadMatch road = roadMatch(hit, edge.pitch);
            RoadProof proof = decision == null ? null : edge.proof;
            var detail = new ReviewScanEvidence.RidgeDetail(edge.originalEdge,
                    proof == null ? UNAVAILABLE : proof.rule,
                    proof == null ? OptionalDouble.empty() : proof.observedOverlapMetres,
                    proof == null ? OptionalLong.empty() : proof.explainingWay,
                    roadMatch(edge.candidate, edge.pitch), proof == null ? null : proof.band,
                    proof == null ? null : proof.valley, proof == null ? null : proof.junction);
            evidence.accept(new ReviewScanEvidence.RidgeEdge(
                    frame.point(edge.a.x, edge.a.y), frame.point(edge.b.x, edge.b.y),
                    edge.direct, edge.supportedLength(), decision == null ? "UNKNOWN" : decision.name(), length, road, detail));
        }

        private ReviewScanEvidence.RoadMatch roadMatch(RoadHit hit, double pitch) {
            return hit == null || hit.road.source == null ? null
                    : new ReviewScanEvidence.RoadMatch(hit.road.source.wayId(), hit.road.source.index(),
                            frame.point(hit.x, hit.y), hit.distance * pitch);
        }

        @Override public java.util.Optional<RidgeMeasurement> nearest(double lon, double lat) {
            double x = frame.x(lon), y = frame.y(lat);
            double radius = 5 / frame.pitch(y);
            double best = radius * radius;
            RidgeMeasurement found = null;
            for (int i = 0; i < size; i++) {
                double dx = xs[i] - x, dy = ys[i] - y, distance = dx * dx + dy * dy;
                if (distance < best) {
                    if (capacityExcluded != null) {
                        GeographicPoint midpoint = frame.point(xs[i], ys[i]);
                        if (capacityExcluded.contains(midpoint.lon(), midpoint.lat())) continue;
                    }
                    best = distance;
                    found = measurements[i];
                }
            }
            return java.util.Optional.ofNullable(found);
        }
    }

    private static List<RidgeEdge> measureRoadOverlap(List<RidgePoint> path, RoadIndex roads, Raster raster,
            ReviewScanOptions options, CancellationToken token, int firstEdge) {
        var edges = new ArrayList<RidgeEdge>(path.size() - 1);
        var stations = new double[path.size()];
        for (int i = 1; i < path.size(); i++) {
            check(token);
            RidgePoint a = path.get(i - 1), b = path.get(i);
            double x = (a.x + b.x) / 2, y = (a.y + b.y) / 2;
            double dx = b.x - a.x, dy = b.y - a.y;
            double pixels = Math.hypot(dx, dy), pitch = raster.frame.pitch(y);
            boolean direct = raster.directlySupports(a, b);
            stations[i] = stations[i - 1] + pixels * pitch;
            edges.add(new RidgeEdge(a, b, x, y, dx / pixels, dy / pixels, pixels, pitch, direct, null, .5, firstEdge + i - 1, null, null));
        }

        double halfSpan = MIN_COMPARISON_OVERLAP_METRES / 2;
        double neighbourhood = roadNeighbourhood(options);
        int left = 0, right = 0;
        for (int i = 0; i < edges.size(); i++) {
            check(token);
            RidgeEdge edge = edges.get(i);
            double station = (stations[i] + stations[i + 1]) / 2;
            right = Math.max(right, i + 1);
            while (right < edges.size() && edges.get(right).direct && stations[right + 1] <= station + halfSpan) {
                right++;
            }
            while (left < i && stations[left] < station - halfSpan) left++;

            double tolerance = options.highwayToleranceMetres() / edge.pitch;
            RoadHit road = roads.match(edge.x, edge.y, edge.dx, edge.dy, neighbourhood / edge.pitch, ROAD_DIRECTION,
                    edge.direct ? tolerance : 0);
            // Compare short lateral variations with the direction of their sustained stretch.
            // Keep the original measured sample, and require near-parallel advancing road hits.
            if (edge.direct && right - left > 1 && (road == null || road.distance > tolerance)) {
                double dx = path.get(right).x - path.get(left).x;
                double dy = path.get(right).y - path.get(left).y;
                double chord = Math.hypot(dx, dy);
                // A pronounced bend or reversal cannot establish a second matching direction.
                if (chord * edge.pitch >= ROAD_DIRECTION * (stations[right] - stations[left])) {
                    // A pixel stair can interrupt comparison with a nearby displaced road.
                    // Recover a finite hit only on a directly supported, advancing chord.
                    // Keep the vertex allowance and any replacement of an existing hit
                    // within the original matching tolerance.
                    boolean followsChord = edge.dx * dx + edge.dy * dy >= CONNECTION_DIRECTION * chord;
                    double radius = road == null && followsChord ? neighbourhood / edge.pitch : tolerance;
                    RoadHit sustained = roads.match(edge.x, edge.y, dx / chord, dy / chord, radius, ROAD_DIRECTION, tolerance);
                    if (sustained != null) road = sustained;
                }
            }
            edges.set(i, edge.withRoad(road).withCandidate());
            if (!edge.direct) left = i + 1;
        }
        matchShortStrand(edges, stations[edges.size()], options);
        matchSharedRoadVertices(edges, options, token);
        return edges;
    }

    // At native zoom a step of one pixel can rotate an individual edge past
    // the direction threshold. Use the whole short strand only when it moves
    // forward along one finite road, including both ends. Never span a gap,
    // a road join or a deviation larger than the native sampling allowance.
    private static void matchShortStrand(List<RidgeEdge> edges, double length, ReviewScanOptions options) {
        if (length > 2 * MIN_COMPARISON_OVERLAP_METRES || edges.size() < 2) return;
        Road witness = null;
        boolean incomplete = false;
        for (RidgeEdge edge : edges) {
            if (!edge.direct) return;
            if (edge.road == null) {
                incomplete = true;
            } else {
                if (witness != null && edge.road.road != witness) return;
                witness = edge.road.road;
            }
        }
        if (!incomplete || witness == null) return;
        RidgePoint first = edges.get(0).a, last = edges.get(edges.size() - 1).b;
        double advance = witness.position(last.x, last.y) - witness.position(first.x, first.y);
        double pitch = edges.get(0).pitch;
        if (Math.abs(advance) * witness.length * pitch < ROAD_DIRECTION * length) return;
        double margin = Math.min(1.5, Math.min(2, options.highwayToleranceMetres()) / pitch);
        for (RidgeEdge edge : edges) {
            double from = witness.position(edge.a.x, edge.a.y), to = witness.position(edge.b.x, edge.b.y);
            if ((to - from) * advance <= 0 || from < 0 || from > 1 || to < 0 || to > 1
                    || Math.abs(witness.lateralDistance(edge.a.x, edge.a.y)) > margin
                    || Math.abs(witness.lateralDistance(edge.b.x, edge.b.y)) > margin) return;
        }
        double chord = Math.hypot(last.x - first.x, last.y - first.y);
        for (int i = 0; i < edges.size(); i++) {
            RidgeEdge edge = edges.get(i);
            if (edge.road == null) {
                edges.set(i, edge.withRoad(witness.hit(edge.x, edge.y, (last.x - first.x) / chord,
                        (last.y - first.y) / chord, ROAD_DIRECTION)));
            }
        }
    }

    private static void matchSharedRoadVertices(List<RidgeEdge> edges, ReviewScanOptions options, CancellationToken token) {
        for (int i = 1; i < edges.size() - 1;) {
            check(token);
            var before = edges.get(i - 1);
            if (!before.direct || !before.withinTolerance(options) || edges.get(i).withinTolerance(options)) {
                i++;
                continue;
            }
            int end = i;
            double span = 0;
            while (end < edges.size() && edges.get(end).direct && !edges.get(end).withinTolerance(options)
                    && span <= MAX_VERTEX_GAP_METRES) {
                span += edges.get(end++).length();
            }
            if (end > i && end < edges.size() && span <= MAX_VERTEX_GAP_METRES) {
                matchSharedRoadVertex(edges, i, end, before, edges.get(end), options);
            }
            i = Math.max(end, i + 1);
        }
    }

    private static void matchSharedRoadVertex(List<RidgeEdge> edges, int start, int end, RidgeEdge before,
            RidgeEdge after, ReviewScanOptions options) {
        if (!after.direct || !after.withinTolerance(options)) return;
        Road first = before.road.road, second = after.road.road;
        RoadVertex vertex = sharedVertex(first, second);
        if (vertex == null || !passesThroughVertex(before, after, vertex)) return;
        for (int i = start; i < end; i++) {
            RidgeEdge edge = edges.get(i);
            double distance = Math.hypot(vertex.x - edge.x, vertex.y - edge.y);
            if (distance * edge.pitch > options.highwayToleranceMetres()
                    || !first.nearestIsVertex(vertex, edge) || !second.nearestIsVertex(vertex, edge)) return;
        }
        // The common vertex is an observed point on both segments. Repeated matches to it
        // add no advance, and isolated road ends cannot explain adjacent ridge stations.
        for (int i = start; i < end; i++) {
            RidgeEdge edge = edges.get(i);
            var hit = new RoadHit(first, vertex.x, vertex.y, before.road.tx, before.road.ty,
                    Math.hypot(vertex.x - edge.x, vertex.y - edge.y));
            edges.set(i, edge.withRoad(hit));
        }
    }

    private static RoadVertex sharedVertex(Road first, Road second) {
        boolean atStart = second.endsAt(first.ax, first.ay), atEnd = second.endsAt(first.bx, first.by);
        if (atStart == atEnd) return null;
        RoadVertex vertex = atStart ? new RoadVertex(first.ax, first.ay) : new RoadVertex(first.bx, first.by);
        return distinctEndpointIds(first, second, vertex) ? null : vertex;
    }

    private static boolean distinctEndpointIds(Road first, Road second, RoadVertex vertex) {
        OptionalLong a = first.endpointId(vertex), b = second.endpointId(vertex);
        return a.isPresent() && b.isPresent() && a.getAsLong() != b.getAsLong();
    }

    private static boolean passesThroughVertex(RidgeEdge before, RidgeEdge after, RoadVertex vertex) {
        return (vertex.x - before.road.x) * before.dx + (vertex.y - before.road.y) * before.dy >= -1e-7
                && (after.road.x - vertex.x) * after.dx + (after.road.y - vertex.y) * after.dy >= -1e-7;
    }

    private static List<ReviewArea> compare(List<List<RidgePoint>> paths, RoadIndex roads, Raster raster,
            ScanCoverage coverage, ReviewScanOptions options, CancellationToken token, ScanProgress progress,
            int maximumPortions, ComparisonWork work, Rectangle2D view) {
        List<MeasuredPath> measuredPaths = new ArrayList<>();
        List<MeasuredRun> shortRuns = new ArrayList<>();
        int nextEdge = 1;
        for (int pathIndex = 0; pathIndex < paths.size(); pathIndex++) {
            check(token);
            progress.update(80, 95, pathIndex, paths.size());
            List<RidgePoint> path = paths.get(pathIndex);
            List<RidgeEdge> edges = measureRoadOverlap(path, roads, raster, options, token, nextEdge);
            nextEdge += edges.size();
            double length = edges.stream().mapToDouble(RidgeEdge::supportedLength).sum();
            if (length < options.minimumOutsideLengthMetres()) {
                shortRuns.add(new MeasuredRun(edges, 0, edges.size(), RidgeDecision.SHORT, length));
                continue;
            }
            keepRoadOverlapTogether(edges, options, token);
            Evidence[] labels = classify(edges, raster, options, roads, token);
            recoverContinuousRoads(edges, labels, roads, options);
            recoverJoinedShortEnd(edges, labels, roads, options, token);
            recoverDirectTerminalSpan(edges, labels, roads, options);
            recoverSharedBand(edges, labels, roads, raster, coverage.assessed, options);
            MeasuredPath measured = refineRoadEnds(edges, labels, options, roads, token);
            markUnknownComparison(measured, raster.frame, coverage, token);
            measuredPaths.add(measured);
        }
        List<PendingArea> pending = new ArrayList<>();
        List<MeasuredRun> runs = new ArrayList<>();
        int totalPortions = 0;
        for (MeasuredPath measured : measuredPaths) {
            keepAssessedEvidence(measured, raster.frame, coverage.assessed, token);
            totalPortions += describeAreas(pending, runs, measured.startAtTransition(token), options, token);
        }
        boolean[] retain = null;
        if (totalPortions > maximumPortions) {
            List<ReviewOutputBudget.AreaCost> costs = new ArrayList<>(pending.size());
            for (PendingArea area : pending) {
                check(token);
                Rectangle2D bounds = null;
                for (PendingPortion portion : area.portions) {
                    Rectangle2D next = portion.bounds(raster.frame, work);
                    if (bounds == null) bounds = next;
                    else Rectangle2D.union(bounds, next, bounds);
                }
                costs.add(new ReviewOutputBudget.AreaCost(bounds, area.portions.size()));
            }
            var budget = ReviewOutputBudget.allocate(coverage.assessed, view, costs, maximumPortions, work::visit);
            retain = budget.retained();
            coverage.notes.capacityExcluded = budget.excluded();
        }
        recordRuns(shortRuns, coverage.notes, token);
        recordRuns(runs, coverage.notes, token);
        List<ReviewArea> areas = new ArrayList<>();
        for (int i = 0; i < pending.size(); i++) {
            check(token);
            if (retain != null && !retain[i]) continue;
            List<SupportedPortion> portions = new ArrayList<>();
            for (PendingPortion portion : pending.get(i).portions) {
                GeographicShape geometry = shape(portion.edges, portion.start, portion.end,
                        raster.frame, BasicStroke.CAP_ROUND);
                geometry.footprint.intersect(coverage.assessed);
                portions.add(new SupportedPortion(portion.reason, portion.length, geometry.points,
                        new Footprint(geometry.footprint), java.util.Optional.of(portion.comparison(options, token, areas.size() + 1, portions.size() + 1))));
            }
            areas.add(area(portions));
        }
        return areas;
    }

    // The overlap test runs before reporting. A short mapped arc straddling
    // the start of a loop must qualify as one road, not two partial matches.
    private static void keepRoadOverlapTogether(List<RidgeEdge> edges, ReviewScanOptions options,
            CancellationToken token) {
        RidgeEdge first = edges.get(0), last = edges.get(edges.size() - 1);
        if (first.a != last.b || first.road == null || last.road == null) return;
        boolean explained = first.withinTolerance(options);
        if (last.withinTolerance(options) != explained || !coherentRoad(last, first, options, explained)) return;
        for (int i = 1; i < edges.size(); i++) {
            if ((i & 255) == 0) check(token);
            if (!coherentRoad(edges.get(i - 1), edges.get(i), options, explained)) {
                Collections.rotate(edges, -i);
                return;
            }
        }
    }

    private static Evidence[] classify(List<RidgeEdge> edges, Raster raster,
            ReviewScanOptions options, RoadIndex roads, CancellationToken token) {
        Evidence[] labels = new Evidence[edges.size()];
        for (int i = 0; i < edges.size();) {
            check(token);
            RidgeEdge first = edges.get(i);
            if (first.road == null) {
                labels[i] = Evidence.MISSING;
                edges.set(i++, first.withProof(new RoadProof(NO_COMPATIBLE_ROAD)));
                continue;
            }
            boolean explained = first.withinTolerance(options);
            int end = i + 1;
            double overlap = 0;
            while (end < edges.size() && coherentRoad(edges.get(end - 1), edges.get(end), options, explained)) {
                if (!explained) overlap += supportedRoadAdvance(edges.get(end - 1), edges.get(end));
                if ((++end & 255) == 0) check(token);
            }
            if (explained) {
                classifyInTolerance(edges, labels, i, end, options, roads, token);
            } else if (overlap < MIN_COMPARISON_OVERLAP_METRES) {
                boolean shadowed = i == 0 && end == edges.size() && shortRoadShadow(edges, raster, options, token);
                Arrays.fill(labels, i, end, shadowed ? Evidence.SHADOWED : Evidence.MISSING);
                if (!shadowed) setProof(edges, i, end,
                        new RoadProof(INSUFFICIENT_ROAD_OVERLAP, OptionalLong.empty(), overlap), token);
            } else {
                classifyAlongRoad(edges, labels, i, end, raster, options, token);
            }
            i = end;
        }
        return labels;
    }

    // A short fringe may not span six metres between edge midpoints. Require the
    // full comparison distance on the mapped core itself, never extend the fringe.
    private static boolean shortRoadShadow(List<RidgeEdge> edges, Raster raster,
            ReviewScanOptions options, CancellationToken token) {
        if (edges.size() < 2) return false;
        RidgeEdge first = edges.get(0), last = edges.get(edges.size() - 1);
        Road road = first.road.road;
        double start = road.position(first.a.x, first.a.y);
        double end = road.position(last.b.x, last.b.y);
        double centre = (start + end) / 2;
        double span = Math.max(Math.abs(end - start) * road.length, MIN_COMPARISON_OVERLAP_METRES / first.pitch);
        double half = span / (2 * road.length);
        if (centre - half < 0 || centre + half > 1 || span * 2 > MAX_SEPARATION_PROBES) return false;

        double direction = Math.signum(end - start);
        double minimumCore = MIN_PEAK;
        var observations = new ArrayList<OnRoad>(edges.size());
        for (RidgeEdge edge : edges) {
            check(token);
            if (!edge.direct || edge.road.road != road
                    || direction * (edge.dx * road.dx + edge.dy * road.dy) < ROAD_DIRECTION * road.length) return false;
            OnRoad observation = onRoad(edge, raster, options);
            if (observation.evidence != Evidence.SHADOWED) return false;
            observations.add(observation);
            minimumCore = Math.max(minimumCore, BROAD_CORE_DOMINANCE * Math.max(edge.a.strength, edge.b.strength));
        }

        // Sample at most half a native pixel apart, including the ends of the road window.
        double x = road.ax + (centre - half) * road.dx, y = road.ay + (centre - half) * road.dy;
        double dx = 2 * half * road.dx, dy = 2 * half * road.dy;
        if (!raster.frame.containsSegment(raster.available, x, y, x + dx, y + dy)) return false;
        int steps = (int) Math.ceil(span * 2);
        for (int i = 0; i <= steps; i++) {
            double value = raster.sample(x + dx * i / steps, y + dy * i / steps);
            if (!Double.isFinite(value) || value < minimumCore) return false;
        }
        OptionalLong explainingWay = wayId(first.road);
        for (int i = 0; i < edges.size(); i++) {
            if ((i & 255) == 0) check(token);
            OnRoad observation = observations.get(i);
            edges.set(i, edges.get(i).withProof(new RoadProof(SHORT_ROAD_SHADOW, explainingWay, OptionalDouble.empty(),
                    observation.band, observation.valley, null)));
        }
        return true;
    }

    private static void classifyInTolerance(List<RidgeEdge> edges, Evidence[] labels, int start, int end,
            ReviewScanOptions options, RoadIndex roads, CancellationToken token) {
        // A vertex match can connect real positions around a join. An endpoint projection
        // at a trace end needs a finite continuation beyond that vertex.
        RoadHit leading = start == 0 ? terminalContinuation(edges.get(start), false, options, roads) : null;
        RoadHit trailing = end == edges.size()
                ? terminalContinuation(edges.get(end - 1), true, options, roads) : null;
        int first = start, afterLast = end;
        while (first < afterLast && leading == null && !finiteRoadMidpoint(edges.get(first))) {
            if ((++first & 255) == 0) check(token);
        }
        while (first < afterLast && trailing == null && !finiteRoadMidpoint(edges.get(afterLast - 1))) {
            if ((--afterLast & 255) == 0) check(token);
        }
        Arrays.fill(labels, start, end, Evidence.MISSING);
        if (first == afterLast) return;

        RidgeEdge a = edges.get(first), b = edges.get(afterLast - 1);
        double overlap = joinedTerminalRoadAdvance(a, false, leading, options)
                + joinedTerminalRoadAdvance(b, true, trailing, options);
        // supportedRoadAdvance excludes skipped cells. Use the same distance
        // for the denominator or a short ridge on a road can look unmapped.
        double length = a.supportedLength();
        for (int i = first + 1; i < afterLast; i++) {
            if ((i & 255) == 0) check(token);
            overlap += supportedRoadAdvance(edges.get(i - 1), edges.get(i));
            length += edges.get(i).supportedLength();
        }
        // A short trace entirely explained by a finite road needs no surrounding context.
        // Require covered endpoints and the minimum advance of a direction-compatible
        // projection onto the road and back onto the ridge tangent.
        boolean fullyCovered = first == 0 && afterLast == edges.size()
                && overlap >= length * ROAD_DIRECTION * ROAD_DIRECTION
                && (leading != null || finiteRoadAt(a, a.a, options))
                && (trailing != null || finiteRoadAt(b, b.b, options));
        if (overlap >= MIN_COMPARISON_OVERLAP_METRES || fullyCovered) {
            Arrays.fill(labels, first, afterLast, Evidence.EXPLAINED);
            OptionalLong explainingWay = wayId(a.road);
            if ((leading != null && !explainingWay.equals(wayId(leading)))
                    || (trailing != null && !explainingWay.equals(wayId(trailing)))) explainingWay = OptionalLong.empty();
            for (int i = first + 1; explainingWay.isPresent() && i < afterLast; i++) {
                if ((i & 255) == 0) check(token);
                if (!explainingWay.equals(wayId(edges.get(i).road))) explainingWay = OptionalLong.empty();
            }
            setProof(edges, first, afterLast, new RoadProof(overlap >= MIN_COMPARISON_OVERLAP_METRES
                    ? FINITE_ROAD_OVERLAP : FINITE_FULL_COVERAGE, explainingWay, overlap), token);
        } else {
            setProof(edges, first, afterLast, new RoadProof(INSUFFICIENT_ROAD_OVERLAP,
                    OptionalLong.empty(), overlap), token);
        }
    }

    private record RoadExtent(int end, double advance, double length, double missing) { }

    private record ContinuousRoad(RoadHit seed, int start, int end, double missing, double advance) {
        boolean preferredTo(ContinuousRoad best) {
            if (best == null || missing != best.missing) return best == null || missing > best.missing;
            if (advance != best.advance) return advance > best.advance;
            if (seed.distance != best.seed.distance) return seed.distance < best.seed.distance;
            HighwaySegment a = seed.road.source, b = best.seed.road.source;
            return a.wayId() == b.wayId() ? a.index() < b.index() : a.wayId() < b.wayId();
        }
    }

    private static void recoverContinuousRoads(List<RidgeEdge> edges, Evidence[] labels, RoadIndex roads,
            ReviewScanOptions options) {
        for (int i = 0; i < edges.size();) {
            if ((i & 255) == 0) check(roads.work.token);
            RidgeEdge edge = edges.get(i);
            if (labels[i] != Evidence.MISSING || !canRecoverRoad(edge, labels[i], options)) {
                i++;
                continue;
            }
            int end = i + 1;
            while (end < edges.size() && labels[end] == Evidence.MISSING
                    && canRecoverRoad(edges.get(end), labels[end], options) && edges.get(end).road.road == edge.road.road) {
                if ((++end & 255) == 0) check(roads.work.token);
            }
            // Look up finite alternatives once per unresolved same-road stretch. Its usual
            // nearest witness may mask a road that independently covers it in both directions.
            int centre = i + (end - i) / 2;
            ContinuousRoad best = null;
            for (RoadHit seed : roads.finiteMatches(edges.get(centre), options)) {
                ContinuousRoad candidate = continuousRoad(edges, labels, centre, seed, options, roads.work);
                if (candidate != null && candidate.preferredTo(best)) best = candidate;
            }
            if (best != null) {
                var proof = new RoadProof(CONTINUOUS_ROAD, wayId(best.seed), best.advance);
                for (int j = best.start; j < best.end; j++) {
                    roads.work.visit();
                    if (labels[j] != Evidence.MISSING) continue;
                    RidgeEdge confirmed = edges.get(j);
                    RoadHit hit = finiteMatch(confirmed, best.seed.road, options.highwayToleranceMetres() / confirmed.pitch);
                    edges.set(j, confirmed.withRoad(hit).withProof(proof));
                    labels[j] = Evidence.EXPLAINED;
                }
            }
            i = end;
        }
    }

    // A linked terminal edge is not observed support and must not prevent a
    // separately complete, short direct span from using the finite-road rule.
    private static void recoverDirectTerminalSpan(List<RidgeEdge> edges, Evidence[] labels,
            RoadIndex roads, ReviewScanOptions options) {
        int size = edges.size();
        if (size < 2 || edges.get(0).a == edges.get(size - 1).b) return;
        int start = 0, end = size;
        while (start < end && !edges.get(start).direct) start++;
        while (end > start && !edges.get(end - 1).direct) end--;
        if (start == end || (start == 0 && end == size)) return;
        RidgeEdge first = edges.get(start), last = edges.get(end - 1);
        if (first.road == null) return;
        Road road = first.road.road;
        double direction = Math.signum(road.position(last.b.x, last.b.y) - road.position(first.a.x, first.a.y));
        if (!Double.isFinite(direction) || direction == 0) return;
        double length = 0, overlap = 0;
        for (int i = start; i < end; i++) {
            length += edges.get(i).supportedLength();
        }
        if (!Double.isFinite(length) || length > 2 * MIN_COMPARISON_OVERLAP_METRES) return;
        for (int i = start; i < end; i++) {
            roads.work.visit();
            RidgeEdge edge = edges.get(i);
            if (!edge.direct || !Double.isFinite(edge.a.x) || !Double.isFinite(edge.a.y)
                    || !Double.isFinite(edge.b.x) || !Double.isFinite(edge.b.y)
                    || !Double.isFinite(edge.pitch) || edge.pitch <= 0
                    || (labels[i] != Evidence.MISSING && labels[i] != Evidence.EXPLAINED)
                    || edge.road == null || edge.road.road != road || !edge.withinTolerance(options)
                    || !Double.isFinite(edge.road.x) || !Double.isFinite(edge.road.y)
                    || !Double.isFinite(edge.road.distance) || !Double.isFinite(edge.road.tx)
                    || !Double.isFinite(edge.road.ty) || !finiteRoadMidpoint(edge)
                    || !finiteRoadAt(edge, edge.a, options) || !finiteRoadAt(edge, edge.b, options)
                    || !(direction * (road.position(edge.b.x, edge.b.y) - road.position(edge.a.x, edge.a.y)) > 0)
                    || (i > start && (!coherentRoad(edges.get(i - 1), edge, options, true)
                            || supportedRoadAdvance(edges.get(i - 1), edge) <= 0))) return;
            if (i > start) overlap += supportedRoadAdvance(edges.get(i - 1), edge);
        }
        overlap += terminalRoadAdvance(first, first.a, options) + terminalRoadAdvance(last, last.b, options);
        if (!Double.isFinite(overlap) || overlap < length * ROAD_DIRECTION * ROAD_DIRECTION) return;
        for (int i = start; i < end; i++) {
            RidgeEdge edge = edges.get(i);
            if (roads.hasNearbyAlternative(edge, road, options.highwayToleranceMetres() / edge.pitch)) return;
        }
        Arrays.fill(labels, start, end, Evidence.EXPLAINED);
        var proof = new RoadProof(DIRECT_TERMINAL_SPAN, wayId(first.road), overlap);
        for (int i = start; i < end; i++) edges.set(i, edges.get(i).withProof(proof));
    }

    // Recover a bounded missing run only when road witnesses and every native
    // sample prove the same finite, flat band.
    private static void recoverSharedBand(List<RidgeEdge> edges, Evidence[] labels, RoadIndex roads,
            Raster raster, Area assessed, ReviewScanOptions options) {
        if (edges.isEmpty() || edges.get(0).a == edges.get(edges.size() - 1).b) return;
        Evidence[] original = labels.clone();
        for (int start = 0; start < edges.size();) {
            check(roads.work.token);
            if (original[start] != Evidence.MISSING) { start++; continue; }
            int end = start;
            double runLength = 0;
            boolean hasGap = false;
            while (end < edges.size() && original[end] == Evidence.MISSING) {
                check(roads.work.token);
                RidgeEdge edge = edges.get(end++);
                runLength += edge.length();
                hasGap |= !edge.direct;
            }
            if (!Double.isFinite(runLength) || runLength > 2 * MIN_COMPARISON_OVERLAP_METRES) {
                start = end; continue;
            }
            if (hasGap) {
                recoverSharedBandIslands(edges, labels, start, end, roads, raster, assessed, options);
                start = end; continue;
            }
            RidgeEdge left = start > 0 ? edges.get(start - 1) : null;
            RidgeEdge right = end < edges.size() ? edges.get(end) : null;
            RidgeEdge anchor = left != null && original[start - 1] == Evidence.EXPLAINED ? left
                    : right != null && original[end] == Evidence.EXPLAINED ? right : null;
            if (anchor == null && start == 0 && end == edges.size()) {
                anchor = standaloneBandWitness(edges, options, roads.work);
            }
            if (anchor == null || (left != null && original[start - 1] != Evidence.EXPLAINED)
                    || (right != null && original[end] != Evidence.EXPLAINED)
                    || !anchor.direct || anchor.road == null || !finiteRoadMidpoint(anchor)
                    || !anchor.withinTolerance(options)
                    || (left != null && original[start - 1] == Evidence.EXPLAINED && (!left.direct || left.road == null
                        || left.road.road != anchor.road.road || !left.withinTolerance(options) || !finiteRoadMidpoint(left)))
                    || (right != null && original[end] == Evidence.EXPLAINED && (!right.direct || right.road == null
                        || right.road.road != anchor.road.road || !right.withinTolerance(options) || !finiteRoadMidpoint(right)))) {
                start = end; continue;
            }
            double direction = Math.signum(anchor.dx * anchor.road.road.dx + anchor.dy * anchor.road.road.dy);
            if ((left == null || direction * (left.dx * anchor.road.road.dx + left.dy * anchor.road.road.dy) > 0)
                    && (right == null || direction * (right.dx * anchor.road.road.dx + right.dy * anchor.road.road.dy) > 0)) {
                applySharedBandProof(edges, labels, start, end, anchor, roads, raster, assessed, options);
            }
            start = end;
        }
    }

    private static void recoverSharedBandIslands(List<RidgeEdge> edges, Evidence[] labels, int start, int end,
            RoadIndex roads, Raster raster, Area assessed, ReviewScanOptions options) {
        for (int first = start; first < end;) {
            roads.work.visit();
            if (!edges.get(first).direct) { first++; continue; }
            int limit = first;
            double length = 0;
            while (limit < end && edges.get(limit).direct) {
                roads.work.visit();
                length += edges.get(limit++).length();
            }
            boolean leftGap = first > 0 && !edges.get(first - 1).direct;
            boolean rightGap = limit < edges.size() && !edges.get(limit).direct;
            boolean bounded = (first == 0 || leftGap) && (limit == edges.size() || rightGap)
                    && (leftGap || rightGap);
            RidgeEdge witness = bounded && Double.isFinite(length) && length >= options.minimumOutsideLengthMetres()
                    ? standaloneBandWitness(edges.subList(first, limit), options, roads.work) : null;
            if (witness != null) {
                Road road = witness.road.road;
                boolean close = true;
                for (int i = first; close && i < limit; i++) {
                    roads.work.visit();
                    RidgeEdge edge = edges.get(i);
                    double margin = Math.min(1.5, Math.min(2, options.highwayToleranceMetres()) / edge.pitch);
                    close = Math.max(Math.abs(road.lateralDistance(edge.a.x, edge.a.y)),
                            Math.abs(road.lateralDistance(edge.b.x, edge.b.y))) <= margin;
                }
                if (close) applySharedBandProof(edges, labels, first, limit, witness, roads, raster, assessed, options);
            }
            first = limit;
        }
    }

    private static void applySharedBandProof(List<RidgeEdge> edges, Evidence[] labels, int start, int end,
            RidgeEdge anchor, RoadIndex roads, Raster raster, Area assessed, ReviewScanOptions options) {
        Road road = anchor.road.road;
        double direction = Math.signum(anchor.dx * road.dx + anchor.dy * road.dy);
        boolean valid = Double.isFinite(direction) && direction != 0;
        double length = 0;
        var profiles = new ArrayList<BandProfile>();
        RidgePoint first = edges.get(start).a, last = edges.get(end - 1).b;
        for (int i = start; valid && i < end; i++) {
            roads.work.visit();
            RidgeEdge e = edges.get(i);
            double a = road.position(e.a.x, e.a.y), b = road.position(e.b.x, e.b.y);
            length += e.length();
            if (!e.direct || (e.road != null && e.road.road != road)
                    || a <= 0 || a >= 1 || b <= 0 || b >= 1 || direction * (b - a) <= 0
                    || Math.max(Math.abs(road.lateralDistance(e.a.x, e.a.y)),
                            Math.abs(road.lateralDistance(e.b.x, e.b.y))) * e.pitch > options.highwayToleranceMetres()) {
                valid = false; break;
            }
            RidgeEdge along = new RidgeEdge(e.a, e.b, e.x, e.y, direction * road.dx / road.length,
                    direction * road.dy / road.length, e.pixels, e.pitch, e.direct, e.road, e.inspectionFraction, e.originalEdge, e.candidate, e.proof);
            List<RoadHit> matches = roads.finiteMatches(along, options);
            if (matches.size() != 1 || matches.get(0).road != road
                    || roads.hasNearbyAlternative(e, road, options.highwayToleranceMetres() / e.pitch)) {
                valid = false;
                break;
            }
            BandProfile profile = sharedBandEdge(e, road, raster, assessed, roads.work);
            valid = profile != null;
            profiles.add(profile);
        }
        double advance = direction * (road.position(last.x, last.y) - road.position(first.x, first.y))
                * road.length * anchor.pitch;
        if (valid && length <= 2 * MIN_COMPARISON_OVERLAP_METRES
                && (advance >= ROAD_DIRECTION * length || (start == 0 && end == edges.size()
                    && followsExtendedRoadCore(edges, anchor, direction, raster, assessed, roads.work)))) {
            // The projected chord is a band gate, not a measured on-road overlap.
            for (int i = start; i < end; i++) {
                RidgeEdge e = edges.get(i);
                var proof = new RoadProof(SHARED_BAND, wayId(anchor.road), OptionalDouble.empty(),
                        profiles.get(i - start), null, e.proof == null ? null : e.proof.junction);
                double t = road.position(e.x, e.y);
                double x = road.ax + t * road.dx, y = road.ay + t * road.dy;
                edges.set(i, e.withRoad(new RoadHit(road, x, y, road.dx / road.length,
                        road.dy / road.length, Math.hypot(e.x - x, e.y - y))).withProof(proof));
                labels[i] = Evidence.EXPLAINED;
            }
        }
    }

    // A pixel stair can inflate the measured length of an otherwise road-aligned trace.
    // Require measured mapped-core continuity past both ends before using its chord.
    private static boolean followsExtendedRoadCore(List<RidgeEdge> edges, RidgeEdge anchor, double direction,
            Raster raster, Area assessed, ComparisonWork work) {
        Road road = anchor.road.road;
        RidgePoint first = edges.get(0).a, last = edges.get(edges.size() - 1).b;
        double chord = Math.hypot(last.x - first.x, last.y - first.y);
        double start = road.position(first.x, first.y), end = road.position(last.x, last.y);
        if (direction * (end - start) * road.length < GROUP_DIRECTION * chord) return false;

        double minimum = 1;
        for (RidgeEdge edge : edges) {
            work.visit();
            double margin = Math.min(1.5, 2 / edge.pitch);
            if (Math.max(Math.abs(road.lateralDistance(edge.a.x, edge.a.y)),
                    Math.abs(road.lateralDistance(edge.b.x, edge.b.y))) > margin) return false;
            minimum = Math.min(minimum, Math.min(edge.a.strength, edge.b.strength));
        }
        double extension = MIN_COMPARISON_OVERLAP_METRES / anchor.pitch;
        double left = Math.min(start, end), right = Math.max(start, end);
        double low = left - extension / road.length, high = right + extension / road.length;
        int stations = (int) Math.ceil(extension * 2);
        if (low <= 0 || high >= 1 || stations < 1 || stations > MAX_SEPARATION_PROBES) return false;
        double halfProfile = PROFILE_METRES / anchor.pitch;
        double minimumCore = minimum * BROAD_CORE_FLAT_FRACTION;
        return measuredRoadCore(road, low, left, stations, halfProfile, minimumCore, raster, assessed, work)
                && measuredRoadCore(road, right, high, stations, halfProfile, minimumCore, raster, assessed, work);
    }

    private static boolean measuredRoadCore(Road road, double from, double to, int stations, double halfProfile,
            double minimumCore, Raster raster, Area assessed, ComparisonWork work) {
        double crossX = -road.dy / road.length * halfProfile, crossY = road.dx / road.length * halfProfile;
        double firstX = road.ax + from * road.dx, lastX = road.ax + to * road.dx;
        double firstY = road.ay + from * road.dy, lastY = road.ay + to * road.dy;
        // Bound the entire strip so a coverage gap between stations cannot act as continuity.
        double minX = Math.min(firstX, lastX) - Math.abs(crossX);
        double maxX = Math.max(firstX, lastX) + Math.abs(crossX);
        double minY = Math.min(firstY, lastY) - Math.abs(crossY);
        double maxY = Math.max(firstY, lastY) + Math.abs(crossY);
        if (!raster.frame.containsSegment(raster.available, minX, minY, maxX, maxY)
                || !raster.frame.containsSegment(assessed, minX, minY, maxX, maxY)) return false;
        for (int i = 0; i <= stations; i++) {
            double t = from + (to - from) * i / stations;
            double x = road.ax + t * road.dx, y = road.ay + t * road.dy;
            work.visit();
            double core = raster.sample(x, y);
            if (!Double.isFinite(core) || core < minimumCore) return false;
            work.visit();
            double flankA = raster.sample(x - crossX, y - crossY);
            work.visit();
            double flankB = raster.sample(x + crossX, y + crossY);
            if (!sharedBandCore(core, core, flankA, flankB)) return false;
        }
        return true;
    }

    // A wholly missing open path has no explained neighbour. Its own native
    // road hits can supply the anchor only when at least two agree in order.
    private static RidgeEdge standaloneBandWitness(List<RidgeEdge> edges, ReviewScanOptions options,
            ComparisonWork work) {
        RidgeEdge first = null;
        double previous = Double.NaN, direction = 0;
        int witnesses = 0;
        for (RidgeEdge edge : edges) {
            work.visit();
            if (!edge.direct || !Double.isFinite(edge.a.x) || !Double.isFinite(edge.a.y)
                    || !Double.isFinite(edge.b.x) || !Double.isFinite(edge.b.y)
                    || !Double.isFinite(edge.x) || !Double.isFinite(edge.y)
                    || !Double.isFinite(edge.dx) || !Double.isFinite(edge.dy)
                    || !Double.isFinite(edge.pixels) || edge.pixels <= 0
                    || !Double.isFinite(edge.pitch) || edge.pitch <= 0) return null;
            if (edge.road == null) continue;
            RoadHit hit = edge.road;
            if (hit.road == null || !edge.withinTolerance(options)
                    || !Double.isFinite(hit.x) || !Double.isFinite(hit.y) || !Double.isFinite(hit.distance)
                    || !Double.isFinite(hit.tx) || !Double.isFinite(hit.ty) || !finiteRoadMidpoint(edge)) return null;
            if (first == null) {
                first = edge;
                direction = Math.signum(edge.dx * hit.road.dx + edge.dy * hit.road.dy);
                if (!Double.isFinite(direction) || direction == 0) return null;
            } else if (hit.road != first.road.road) return null;
            double station = hit.road.position(hit.x, hit.y);
            if (!Double.isFinite(station) || station < 0 || station > 1
                    || (witnesses > 0 && direction * (station - previous) <= 0)) return null;
            previous = station;
            witnesses++;
        }
        return witnesses >= 2 ? first : null;
    }

    private static BandProfile sharedBandEdge(RidgeEdge edge, Road road, Raster raster, Area assessed, ComparisonWork work) {
        int stations = (int) Math.ceil(edge.pixels * 2);
        if (stations < 1 || stations > MAX_SEPARATION_PROBES) return null;
        double nx = -road.dy / road.length, ny = road.dx / road.length;
        double minimumCore = Double.POSITIVE_INFINITY, maximumCore = Double.NEGATIVE_INFINITY;
        double maximumFlank = Double.NEGATIVE_INFINITY;
        for (int i = 0; i <= stations; i++) {
            work.visit();
            double f = (double) i / stations;
            double x = edge.a.x + f * (edge.b.x - edge.a.x), y = edge.a.y + f * (edge.b.y - edge.a.y);
            double t = road.position(x, y), rx = road.ax + t * road.dx, ry = road.ay + t * road.dy;
            double offset = (x - rx) * nx + (y - ry) * ny;
            double outside = PROFILE_METRES / edge.pitch;
            double low = Math.min(0, offset), high = Math.max(0, offset);
            double sx = rx + (low - outside) * nx, sy = ry + (low - outside) * ny;
            double ex = rx + (high + outside) * nx, ey = ry + (high + outside) * ny;
            if (!raster.frame.containsSegment(raster.available, sx, sy, ex, ey)
                    || !raster.frame.containsSegment(assessed, sx, sy, ex, ey)) return null;
            int cross = Math.max(1, (int) Math.ceil((high - low) * 2));
            if (cross > MAX_SEPARATION_PROBES) return null;
            double min = Double.POSITIVE_INFINITY, max = 0;
            for (int j = 0; j <= cross; j++) {
                work.visit();
                double d = low + (high - low) * j / cross;
                double v = raster.sample(rx + d * nx, ry + d * ny);
                if (!Double.isFinite(v)) return null;
                min = Math.min(min, v); max = Math.max(max, v);
            }
            work.visit(); double a = raster.sample(sx, sy);
            work.visit(); double b = raster.sample(ex, ey);
            if (!sharedBandCore(min, max, a, b)) return null;
            minimumCore = Math.min(minimumCore, min);
            maximumCore = Math.max(maximumCore, max);
            maximumFlank = Math.max(maximumFlank, Math.max(a, b));
        }
        return new BandProfile(minimumCore, maximumCore, maximumFlank);
    }

    // Package-visible so native profile evidence can be checked independently of
    // graph extraction; callers still must supply every sampled core point and flank.
    static boolean sharedBandCore(double min, double max, double firstFlank, double secondFlank) {
        return Double.isFinite(min) && Double.isFinite(max) && Double.isFinite(firstFlank)
                && Double.isFinite(secondFlank) && min >= MIN_PEAK && min >= max * BROAD_CORE_FLAT_FRACTION
                && min - Math.max(firstFlank, secondFlank) >= Math.max(MIN_DIP, max * .24);
    }

    // A native pixel step can miss the local direction test even on a mapped
    // road. Recover it only if the entire short trace follows a unique through pair.
    private static void recoverJoinedShortEnd(List<RidgeEdge> edges, Evidence[] labels, RoadIndex roads,
            ReviewScanOptions options, CancellationToken token) {
        int count = edges.size();
        if (count < 3 || edges.get(0).a == edges.get(count - 1).b) return;
        int missing = edges.get(0).road == null ? 0 : count - 1;
        if (edges.get(missing).road != null) return;
        RidgeEdge first = edges.get(missing == 0 ? 1 : 0);
        RidgeEdge last = edges.get(missing == 0 ? count - 1 : count - 2);
        if (first.road == null || last.road == null) return;
        Road incoming = first.road.road, outgoing = last.road.road;
        double length = 0;
        RidgeEdge previous = null;
        for (int i = 0; i < count; i++) {
            roads.work.visit();
            RidgeEdge edge = edges.get(i);
            length += edge.length();
            if (!edge.direct || labels[i] != Evidence.MISSING || length > 2 * MIN_COMPARISON_OVERLAP_METRES) return;
            if (i == missing) continue;
            if (!edge.withinTolerance(options) || !finiteRoadMidpoint(edge)
                    || (edge.road.road != incoming && edge.road.road != outgoing)) return;
            if (previous != null && ((previous.road.road == outgoing && edge.road.road == incoming)
                    || !coherentRoad(previous, edge, options, true) || supportedRoadAdvance(previous, edge) <= 0)) return;
            previous = edge;
        }

        JoinedEnd match = joinedEndHit(edges, missing, incoming, outgoing, roads, options);
        if (match == null) return;
        RidgeEdge original = edges.get(missing);
        RoadProof prior = original.proof == null ? new RoadProof(UNAVAILABLE) : original.proof;
        original = original.withProof(prior.withJunction(match.check));
        edges.set(missing, original);
        if (match.hit == null) return;
        RidgeEdge recovered = original.withRoad(match.hit);
        RidgeEdge before = missing == 0 ? recovered : edges.get(count - 2);
        RidgeEdge after = missing == 0 ? edges.get(1) : recovered;
        if (!coherentRoad(before, after, options, true) || supportedRoadAdvance(before, after) <= 0) return;

        var candidate = new ArrayList<>(edges);
        candidate.set(missing, recovered);
        Evidence[] matched = new Evidence[count];
        classifyInTolerance(candidate, matched, 0, count, options, roads, token);
        if (Arrays.stream(matched).allMatch(label -> label == Evidence.EXPLAINED)) {
            edges.set(missing, recovered);
            Arrays.fill(labels, Evidence.EXPLAINED);
            RoadProof proof = candidate.get(missing).proof;
            setProof(edges, 0, count, new RoadProof(JOINED_SHORT_END, proof.explainingWay,
                    proof.observedOverlapMetres).withJunction(match.check), token);
        }
    }

    private record JoinedEnd(RoadHit hit, JunctionCheck check) { }

    private static JoinedEnd joinedEndHit(List<RidgeEdge> edges, int missing, Road incoming, Road outgoing,
            RoadIndex roads, ReviewScanOptions options) {
        RoadVertex join = sharedVertex(incoming, outgoing);
        if (join == null) return null;
        List<Road> incident = roads.joins.get(join);
        if (incident == null) return null;
        int coordinateArms = incident.size();
        RoadHit selected = advancingJoinedEndHit(edges, missing, incoming, outgoing, join, options, roads.work);
        if (selected == null) return new JoinedEnd(null, new JunctionCheck(JunctionOutcome.PAIR_REJECTED,
                coordinateArms, null, null, null, null, null));
        // Keep the existing two-arm behaviour for snapshots without node identities.
        if (coordinateArms == 2) return new JoinedEnd(selected, new JunctionCheck(JunctionOutcome.TWO_COORDINATE_ARMS,
                coordinateArms, null, null, null, null, null));

        OptionalLong node = incoming.endpointId(join);
        var unknown = new JunctionCheck(JunctionOutcome.UNKNOWN_ENDPOINT_IDENTITY, coordinateArms,
                null, null, null, null, null);
        if (node.isEmpty() || outgoing.endpointId(join).isEmpty()) return new JoinedEnd(null, unknown);
        List<Road> approaches = new ArrayList<>(), departures = new ArrayList<>();
        int count = edges.size(), connectedArms = 0;
        RidgeEdge before = edges.get(missing == 0 ? 1 : 0);
        RidgeEdge after = edges.get(missing == count - 1 ? count - 2 : count - 1);
        for (Road arm : incident) {
            roads.work.visit();
            OptionalLong armNode = arm.endpointId(join);
            if (armNode.isEmpty()) return new JoinedEnd(null, unknown);
            if (armNode.getAsLong() != node.getAsLong()) continue;
            connectedArms++;
            if (arm.directionFrom(join, -before.dx, -before.dy) >= ROAD_DIRECTION) approaches.add(arm);
            if (arm.directionFrom(join, after.dx, after.dy) >= ROAD_DIRECTION) departures.add(arm);
        }
        int alignedApproaches = approaches.size(), alignedDepartures = departures.size();
        if (connectedArms == 2) return new JoinedEnd(selected, new JunctionCheck(JunctionOutcome.TWO_CONNECTED_ARMS,
                coordinateArms, connectedArms, alignedApproaches, alignedDepartures, null, null));
        if (!approaches.contains(incoming) || !departures.contains(outgoing)) {
            return new JoinedEnd(null, new JunctionCheck(JunctionOutcome.PAIR_OUTSIDE_DIRECTION_GATE, coordinateArms,
                    connectedArms, alignedApproaches, alignedDepartures, null, null));
        }
        int tested = 0;
        for (Road approach : approaches) {
            for (Road departure : departures) {
                roads.work.visit();
                if (approach == departure || (approach == incoming && departure == outgoing)) continue;
                tested++;
                if (advancingJoinedEndHit(edges, missing, approach, departure, join, options, roads.work) != null)
                    return new JoinedEnd(null, new JunctionCheck(JunctionOutcome.AMBIGUOUS, coordinateArms,
                            connectedArms, alignedApproaches, alignedDepartures, tested, 1));
            }
        }
        return new JoinedEnd(selected, new JunctionCheck(JunctionOutcome.UNIQUE, coordinateArms,
                connectedArms, alignedApproaches, alignedDepartures, tested, 0));
    }

    private static RoadHit advancingJoinedEndHit(List<RidgeEdge> edges, int missing, Road incoming, Road outgoing,
            RoadVertex join, ReviewScanOptions options, ComparisonWork work) {
        double ix = -incoming.directionFrom(join, 1, 0), iy = -incoming.directionFrom(join, 0, 1);
        if (outgoing.directionFrom(join, ix, iy) < ROAD_DIRECTION) return null;
        int count = edges.size();
        RidgePoint start = edges.get(0).a, finish = edges.get(count - 1).b;
        double firstStation = Double.NaN, station = Double.NEGATIVE_INFINITY, length = 0;
        for (int i = 0; i <= count; i++) {
            work.visit();
            RidgeEdge edge = edges.get(Math.max(0, i - 1));
            if (i > 0) length += edge.length();
            RidgePoint point = i == 0 ? start : edge.b;
            double margin = Math.min(1.5, Math.min(2, options.highwayToleranceMetres()) / edge.pitch);
            double a = joinedStation(point, incoming, join, true, margin);
            double b = joinedStation(point, outgoing, join, false, margin);
            if ((missing == 0 && i <= 1 && !Double.isFinite(a))
                    || (missing != 0 && i >= count - 1 && !Double.isFinite(b))) return null;
            boolean both = Double.isFinite(a) && Double.isFinite(b);
            double lateralA = Math.abs(incoming.lateralDistance(point.x, point.y));
            double lateralB = Math.abs(outgoing.lateralDistance(point.x, point.y));
            if (both && Math.abs(lateralA - lateralB) < 1e-7 && Math.abs(a - b) >= 1e-7) return null;
            double next = Double.isFinite(a) && (!both || lateralA <= lateralB) ? a : b;
            if (!(next > station)) return null;
            if (station < 0 && next >= 0 && i > 0) {
                double advance = (join.x - edge.a.x) * edge.dx + (join.y - edge.a.y) * edge.dy;
                advance = Math.max(0, Math.min(edge.pixels, advance));
                if (Math.hypot(join.x - edge.a.x - advance * edge.dx,
                        join.y - edge.a.y - advance * edge.dy) > margin) return null;
            }
            if (i == 0) firstStation = next;
            station = next;
        }
        RidgeEdge end = edges.get(missing);
        if (firstStation >= 0 || station <= 0
                || (station - firstStation) * end.pitch < ROAD_DIRECTION * length) return null;
        double dx = finish.x - start.x, dy = finish.y - start.y;
        double chord = Math.hypot(dx, dy);
        if (!(chord > 0) || end.dx * dx + end.dy * dy < CONNECTION_DIRECTION * chord) return null;
        Road road = missing == 0 ? incoming : outgoing;
        RoadHit hit = road.hit(end.x, end.y, dx / chord, dy / chord, ROAD_DIRECTION);
        return hit != null && hit.distance * end.pitch <= options.highwayToleranceMetres() ? hit : null;
    }

    private static double joinedStation(RidgePoint point, Road road, RoadVertex join, boolean incoming, double margin) {
        double position = road.position(point.x, point.y);
        if (position < 0 || position > 1 || Math.abs(road.lateralDistance(point.x, point.y)) > margin) {
            return Double.NaN;
        }
        boolean joinAtStart = road.ax == join.x && road.ay == join.y;
        return (incoming ? -1 : 1) * (joinAtStart ? position : 1 - position) * road.length;
    }

    private static ContinuousRoad continuousRoad(List<RidgeEdge> edges, Evidence[] labels, int centre, RoadHit seed,
            ReviewScanOptions options, ComparisonWork work) {
        RoadExtent left = extendRoad(edges, labels, centre, -1, seed, options, work);
        RoadExtent right = extendRoad(edges, labels, centre, 1, seed, options, work);
        double advance = left.advance + right.advance;
        double length = left.length + right.length + edges.get(centre).length();
        if (advance < MIN_COMPARISON_OVERLAP_METRES) {
            if (left.end != 0 || right.end != edges.size() - 1 || advance < length * ROAD_DIRECTION * ROAD_DIRECTION) return null;
            RidgeEdge first = edges.get(left.end).withRoad(seed), last = edges.get(right.end).withRoad(seed);
            if (!finiteRoadAt(first, first.a, options) || !finiteRoadAt(last, last.b, options)) return null;
        }
        double missing = left.missing + right.missing + edges.get(centre).length();
        return new ContinuousRoad(seed, left.end, right.end + 1, missing, advance);
    }

    private static RoadExtent extendRoad(List<RidgeEdge> edges, Evidence[] labels, int centre, int direction,
            RoadHit seed, ReviewScanOptions options, ComparisonWork work) {
        int end = centre;
        double advance = 0, length = 0, missing = 0;
        RidgeEdge previous = edges.get(centre).withRoad(seed);
        for (int i = centre + direction; i >= 0 && i < edges.size(); i += direction) {
            work.visit();
            RidgeEdge edge = edges.get(i);
            if (!canRecoverRoad(edge, labels[i], options)) break;
            RoadHit hit = finiteMatch(edge, seed.road, options.highwayToleranceMetres() / edge.pitch);
            if (hit == null) break;
            RidgeEdge next = edge.withRoad(hit);
            double step = direction < 0 ? supportedRoadAdvance(next, previous) : supportedRoadAdvance(previous, next);
            if (step <= 0) break;
            advance += step;
            length += edge.length();
            if (labels[i] == Evidence.MISSING) missing += edge.length();
            end = i;
            previous = next;
        }
        advance += terminalRoadAdvance(previous, direction < 0 ? previous.a : previous.b, options);
        return new RoadExtent(end, advance, length, missing);
    }

    private static boolean canRecoverRoad(RidgeEdge edge, Evidence label, ReviewScanOptions options) {
        return (label == Evidence.MISSING || label == Evidence.EXPLAINED)
                && edge.withinTolerance(options) && finiteRoadMidpoint(edge);
    }

    private static RoadHit finiteMatch(RidgeEdge edge, Road road, double radius) {
        RoadHit hit = road.hit(edge.x, edge.y, edge.dx, edge.dy, ROAD_DIRECTION);
        return hit != null && hit.distance <= radius ? hit : null;
    }

    private static boolean finiteRoadMidpoint(RidgeEdge edge) {
        double position = edge.road.road.position(edge.x, edge.y);
        return edge.direct && position >= 0 && position <= 1;
    }

    private static boolean finiteRoadAt(RidgeEdge edge, RidgePoint point, ReviewScanOptions options) {
        RoadHit match = edge.road.road.hit(point.x, point.y, edge.road.tx, edge.road.ty, ROAD_DIRECTION);
        return match != null && match.distance * edge.pitch <= options.highwayToleranceMetres();
    }

    private static RoadHit terminalContinuation(RidgeEdge edge, boolean atEnd, ReviewScanOptions options,
            RoadIndex roads) {
        Road road = edge.road.road;
        // The observed terminal edge must cross the finite road boundary inside tolerance.
        // Only the exact shared vertex can lead to the neighbouring segment.
        if (!Double.isFinite(roadBoundaryFraction(edge, road, atEnd, false, options))) return null;
        RidgePoint endpoint = atEnd ? edge.b : edge.a;
        boolean atRoadStart = road.position(endpoint.x, endpoint.y) < 0;
        RoadVertex vertex = atRoadStart ? new RoadVertex(road.ax, road.ay) : new RoadVertex(road.bx, road.by);
        List<Road> incident = roads.joins.get(vertex);
        if (incident == null) return null;
        double tx = atRoadStart ? -edge.road.tx : edge.road.tx;
        double ty = atRoadStart ? -edge.road.ty : edge.road.ty;
        double direction = atEnd ? 1 : -1;
        double tolerance = options.highwayToleranceMetres() / edge.pitch;
        RoadHit best = null;
        for (Road continuation : incident) {
            roads.work.visit();
            if (continuation == road || distinctEndpointIds(road, continuation, vertex)
                    || continuation.directionFrom(vertex, tx, ty) < ROAD_DIRECTION
                    || continuation.directionFrom(vertex, direction * edge.dx, direction * edge.dy) < ROAD_DIRECTION) {
                continue;
            }
            RoadHit hit = continuation.hit(endpoint.x, endpoint.y, edge.dx, edge.dy, ROAD_DIRECTION);
            if (hit != null && hit.distance <= tolerance && RoadIndex.preferred(hit, best, edge.dx, edge.dy)) best = hit;
        }
        return best;
    }

    private static double joinedTerminalRoadAdvance(RidgeEdge edge, boolean atEnd, RoadHit continuation,
            ReviewScanOptions options) {
        if (continuation == null) return terminalRoadAdvance(edge, atEnd ? edge.b : edge.a, options);
        double advance = (continuation.x - edge.road.x) * edge.dx + (continuation.y - edge.road.y) * edge.dy;
        return Math.max(0, Math.min(edge.supportedLength() / 2, (atEnd ? advance : -advance) * edge.pitch));
    }

    private static double terminalRoadAdvance(RidgeEdge edge, RidgePoint endpoint, ReviewScanOptions options) {
        Road road = edge.road.road;
        double end = road.position(endpoint.x, endpoint.y);
        double middle = road.position(edge.x, edge.y);
        double tolerance = options.highwayToleranceMetres() / edge.pitch;
        double lateral = road.lateralDistance(endpoint.x, endpoint.y);
        if (Math.abs(lateral) > tolerance) {
            double midLateral = road.lateralDistance(edge.x, edge.y);
            end = middle + (end - middle) * (Math.copySign(tolerance, lateral) - midLateral) / (lateral - midLateral);
        }
        end = Math.max(0, Math.min(1, end));
        double advance = Math.abs((end - middle) * (road.dx * edge.dx + road.dy * edge.dy)) * edge.pitch;
        return Math.min(edge.supportedLength() / 2, advance);
    }

    private static MeasuredPath refineRoadEnds(List<RidgeEdge> edges, Evidence[] labels, ReviewScanOptions options,
            RoadIndex roads, CancellationToken token) {
        List<RidgeEdge> refined = null;
        List<Evidence> decisions = null;
        RidgeEdge before = null;
        for (int i = 0; i <= labels.length; i++) {
            if ((i & 255) == 0) check(token);
            RidgeEdge after = i == labels.length ? null : edges.get(i);
            Evidence left = i == 0 ? Evidence.MISSING : labels[i - 1];
            Evidence right = after == null ? Evidence.MISSING : labels[i];
            boolean leaving = left == Evidence.EXPLAINED;
            if (leaving != (right == Evidence.EXPLAINED)) {
                RidgeEdge explained = leaving ? before : after;
                RidgeEdge other = leaving ? after : before;
                Evidence outside = leaving ? right : left;
                Road road = explained.road.road;
                // A lateral cut can only extend an already classified outside decision
                // for this road. At a bare trace end, clip only a finite longitudinal limit.
                boolean lateral = other != null && other.direct && outside != Evidence.UNKNOWN
                        && other.road != null && other.road.road == road;
                if ((outside == Evidence.MISSING || lateral)
                        && (other != null || terminalContinuation(explained, leaving, options, roads) == null)) {
                    double leftCut = roadBoundaryFraction(before, road, leaving, lateral, options);
                    double rightCut = roadBoundaryFraction(after, road, leaving, lateral, options);
                    if (Double.isFinite(leftCut) || Double.isFinite(rightCut)) {
                        if (refined == null) {
                            int prefix = Math.max(0, i - 1);
                            refined = new ArrayList<>(edges.subList(0, prefix));
                            decisions = new ArrayList<>(Arrays.asList(labels).subList(0, prefix));
                        }
                        boolean clipBefore = Double.isFinite(leftCut);
                        if (!clipBefore && before != null) {
                            refined.add(before);
                            decisions.add(left);
                        }
                        RidgeEdge edge = clipBefore ? before : after;
                        Evidence original = clipBefore ? left : right;
                        double cut = clipBefore ? leftCut : rightCut;
                        RidgePoint split = new RidgePoint(edge.a.pixel, edge.a.x + (edge.b.x - edge.a.x) * cut,
                                edge.a.y + (edge.b.y - edge.a.y) * cut, edge.dx, edge.dy,
                                Math.min(edge.a.strength, edge.b.strength));
                        refined.add(edge.slice(edge.a, split, 0, cut, road, original, left));
                        decisions.add(left);
                        RidgeEdge tail = edge.slice(split, edge.b, cut, 1, road, original, right);
                        if (clipBefore) {
                            refined.add(tail);
                            decisions.add(right);
                            before = after;
                        } else {
                            before = tail;
                        }
                        continue;
                    }
                }
            }
            if (refined != null && before != null) {
                refined.add(before);
                decisions.add(left);
            }
            before = after;
        }
        return refined == null ? new MeasuredPath(edges, labels)
                : new MeasuredPath(refined, decisions.toArray(Evidence[]::new));
    }

    private static double roadBoundaryFraction(RidgeEdge edge, Road road, boolean leaving, boolean lateral,
            ReviewScanOptions options) {
        if (edge == null || !edge.direct) return Double.NaN;
        if ((edge.road == null || edge.road.road != road)
                && Math.abs(edge.dx * road.dx + edge.dy * road.dy) < ROAD_DIRECTION * road.length) return Double.NaN;
        RidgePoint inside = leaving ? edge.a : edge.b, outside = leaving ? edge.b : edge.a;
        double start = road.position(inside.x, inside.y), end = road.position(outside.x, outside.y);
        double startDistance = road.lateralDistance(inside.x, inside.y);
        double endDistance = road.lateralDistance(outside.x, outside.y);
        double tolerance = options.highwayToleranceMetres() / edge.pitch;
        if (start < 0 || start > 1 || Math.abs(startDistance) > tolerance) return Double.NaN;
        double cut = 1;
        if (end < 0 || end > 1) cut = ((end < 0 ? 0 : 1) - start) / (end - start);
        if (lateral && Math.abs(endDistance) > tolerance) {
            cut = Math.min(cut, (Math.copySign(tolerance, endDistance) - startDistance) / (endDistance - startDistance));
        }
        if (cut <= 1e-7 || cut >= 1 - 1e-7) return Double.NaN;
        if (Math.abs(startDistance + (endDistance - startDistance) * cut) > tolerance + 1e-7) return Double.NaN;
        return leaving ? cut : 1 - cut;
    }

    private static void classifyAlongRoad(List<RidgeEdge> edges, Evidence[] labels, int start, int end,
            Raster raster, ReviewScanOptions options, CancellationToken token) {
        int supportStart = start;
        double overlap = 0;
        OnRoad previous = OnRoad.BLANK;
        for (int i = start; i < end; i++) {
            check(token);
            RidgeEdge edge = edges.get(i);
            OnRoad onRoad = onRoad(edge, raster, options);
            // A broad core and a narrow peak must each establish their own sustained overlap.
            double advance = previous.peak == null || onRoad.peak == null || previous.broad != onRoad.broad ? 0
                    : onRoadAdvance(previous.peak, onRoad.peak, edges.get(i - 1), edge, raster,
                            onRoad.broad ? MIN_PEAK : raster.traceMinimumPeak);
            if (advance <= 0 || !Double.isFinite(advance)) {
                finishOnRoadRun(edges, labels, supportStart, i, overlap, previous, token);
                supportStart = i;
                overlap = 0;
            }
            if (onRoad.evidence == Evidence.UNKNOWN || Double.isNaN(advance)) {
                labels[i] = Evidence.UNKNOWN;
                supportStart = i + 1;
                previous = OnRoad.BLANK;
            } else if (onRoad.peak == null) {
                labels[i] = Evidence.DEVIATION;
                edges.set(i, edge.withProof(new RoadProof(NO_ON_ROAD_RIDGE)));
                supportStart = i + 1;
                previous = OnRoad.BLANK;
            } else {
                labels[i] = onRoad.evidence;
                var profile = new RoadProof(UNAVAILABLE, OptionalLong.empty(), OptionalDouble.empty(),
                        onRoad.band, onRoad.valley, null);
                edges.set(i, edge.withProof(profile));
                overlap += advance;
                previous = onRoad;
            }
        }
        finishOnRoadRun(edges, labels, supportStart, end, overlap, previous, token);
    }

    private static void finishOnRoadRun(List<RidgeEdge> edges, Evidence[] labels, int start, int end, double overlap,
            OnRoad previous, CancellationToken token) {
        if (start >= end) return;
        boolean enoughOverlap = overlap >= MIN_COMPARISON_OVERLAP_METRES;
        if (!enoughOverlap) Arrays.fill(labels, start, end, Evidence.DEVIATION);
        var rule = !enoughOverlap ? INSUFFICIENT_ON_ROAD_OVERLAP
                : previous.broad ? BROAD_ROAD_CORE : SEPARATE_ON_ROAD_RIDGE;
        for (int i = start; i < end; i++) {
            if ((i & 255) == 0) check(token);
            RidgeEdge edge = edges.get(i);
            edges.set(i, edge.withProof(new RoadProof(rule,
                    labels[i] == Evidence.SHADOWED ? wayId(edge.road) : OptionalLong.empty(),
                    OptionalDouble.of(overlap), edge.proof.band, edge.proof.valley, null)));
        }
    }

    private static double onRoadAdvance(OnRoadPeak previous, OnRoadPeak next, RidgeEdge before, RidgeEdge after,
            Raster raster, double minimumPeak) {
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
            if (value < minimumPeak) return 0;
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
        if (next.road == null || next.withinTolerance(options) != explained) {
            return false;
        }
        double dx = next.road.x - previous.road.x, dy = next.road.y - previous.road.y;
        double pitch = (previous.pitch + next.pitch) / 2;
        if ((dx * next.dx + dy * next.dy) * pitch < -.35) return false;
        RoadVertex vertex = null;
        if (explained && previous.road.road != next.road.road) {
            vertex = sharedVertex(previous.road.road, next.road.road);
            if (vertex == null || !passesThroughVertex(previous, next, vertex)) return false;
        }
        if (Math.hypot(dx, dy) * pitch <= Math.max(2, (previous.length() + next.length()) * 1.4)) return true;

        // Allow a projection jump across the inside of a bend only at the local join.
        return vertex != null && previous.direct && next.direct && supportedRoadAdvance(previous, next) > 0
                && nearVertex(previous, vertex, options) && nearVertex(next, vertex, options);
    }

    private static boolean nearVertex(RidgeEdge edge, RoadVertex vertex, ReviewScanOptions options) {
        return Math.hypot(vertex.x - edge.road.x, vertex.y - edge.road.y) * edge.pitch <= MIN_COMPARISON_OVERLAP_METRES / 2
                && Math.hypot(vertex.x - edge.x, vertex.y - edge.y) * edge.pitch <= options.highwayToleranceMetres();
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
        if (!raster.frame.containsSegment(raster.available, westX, westY, eastX, eastY)) {
            return OnRoad.UNAVAILABLE;
        }
        double westShoulder = raster.sample(westX, westY);
        double eastShoulder = raster.sample(eastX, eastY);
        if (!Double.isFinite(westShoulder) || !Double.isFinite(eastShoulder)) {
            return OnRoad.UNAVAILABLE;
        }
        for (int i = 0; i < profile.length; i++) {
            double offset = (i - steps) * interval;
            profile[i] = raster.sample(road.x + nx * offset, road.y + ny * offset);
            if (!Double.isFinite(profile[i])) return OnRoad.UNAVAILABLE;
        }
        OnRoad broad = broadOnRoad(edge, raster, nx, ny, radius, profile[steps], Math.max(westShoulder, eastShoulder));
        if (broad != OnRoad.BLANK) return broad;
        OnRoadPeak best = null;
        ValleyProfile bestValley = null;
        for (int i = 1; i + 1 < profile.length; i++) {
            double peak = profile[i];
            if (peak < raster.traceMinimumPeak || peak < profile[i - 1] || peak <= profile[i + 1]) continue;
            double offset = (i - steps) * interval;
            double x = road.x + nx * offset, y = road.y + ny * offset;
            double separation = Math.hypot(x - edge.x, y - edge.y);
            // classifyAlongRoad independently requires sustained on-road advance. The
            // separating valley below still needs the full contrast on the facing side.
            if (separation < 1.5) continue;
            ShoulderSupport shoulders = raster.shoulders(x, y, nx, ny, edge.pitch, peak);
            if (shoulders == ShoulderSupport.NONE) continue;
            if (!raster.frame.containsSegment(raster.available, x, y, edge.x, edge.y)) return OnRoad.UNAVAILABLE;
            double dip = Double.POSITIVE_INFINITY;
            for (int step = 1; step < 8; step++) {
                double fraction = step / 8.0;
                double value = raster.sample(x + (edge.x - x) * fraction, y + (edge.y - y) * fraction);
                if (!Double.isFinite(value)) return OnRoad.UNAVAILABLE;
                dip = Math.min(dip, value);
            }
            double weakerPeak = Math.min(peak, Math.min(edge.a.strength, edge.b.strength));
            double requiredDip = Math.max(MIN_DIP, weakerPeak * .24);
            if (weakerPeak - dip < requiredDip) continue;
            ValleyProfile profileEvidence = new ValleyProfile(dip, weakerPeak - requiredDip, null);
            if (shoulders == ShoulderSupport.ONE_WEAK) {
                ValleyCheck valley = sidebandSeparation(edge, raster, x, y, weakerPeak, false);
                if (valley.evidence == Evidence.UNKNOWN) return OnRoad.UNAVAILABLE;
                if (valley.evidence != Evidence.MISSING) continue;
                profileEvidence = valley.profile;
            }
            if (best == null || peak > best.strength
                    || (peak == best.strength && (x < best.x || (x == best.x && y < best.y)))) {
                best = new OnRoadPeak(x, y, peak);
                bestValley = profileEvidence;
            }
        }
        return best == null ? OnRoad.BLANK : new OnRoad(best, Evidence.MISSING, false, null, bestValley);
    }

    /**
     * A saturated mapped band may have a wide core and no unique peak. Its position is
     * supported at the road foot when a native-resolved, nearly flat core straddles
     * it and both shoulders decline. The longitudinal overlap check still applies.
     */
    private static OnRoad broadOnRoad(RidgeEdge edge, Raster raster, double nx, double ny, double radius,
            double centre, double shoulder) {
        double coreRadius = Math.max(1, BROAD_CORE_HALF_WIDTH_METRES / edge.pitch);
        double prominence = Math.max(MIN_DIP, centre * .24);
        if (coreRadius > radius || centre < MIN_PEAK || centre - shoulder < prominence) {
            return OnRoad.BLANK;
        }
        RoadHit road = edge.road;
        double first = raster.sample(road.x - nx * coreRadius, road.y - ny * coreRadius);
        double second = raster.sample(road.x + nx * coreRadius, road.y + ny * coreRadius);
        if (!Double.isFinite(first) || !Double.isFinite(second)) return OnRoad.UNAVAILABLE;
        double core = Math.min(centre, Math.min(first, second));
        double top = Math.max(centre, Math.max(first, second));
        if (core < Math.max(MIN_PEAK, top * BROAD_CORE_FLAT_FRACTION) || core - shoulder < prominence) {
            return OnRoad.BLANK;
        }
        double weakPeak = Math.min(core, Math.min(edge.a.strength, edge.b.strength));
        ValleyCheck valley = sidebandSeparation(edge, raster, road.x, road.y, weakPeak,
                core >= BROAD_CORE_DOMINANCE * Math.max(edge.a.strength, edge.b.strength));
        return switch (valley.evidence) {
            case MISSING, SHADOWED -> new OnRoad(new OnRoadPeak(road.x, road.y, centre), valley.evidence, true,
                    new BandProfile(core, top, shoulder), valley.profile);
            case UNKNOWN -> OnRoad.UNAVAILABLE;
            default -> OnRoad.BLANK;
        };
    }

    /** A faint but independent line has a deep valley at least one source pixel wide. */
    private static ValleyCheck sidebandSeparation(RidgeEdge edge, Raster raster, double peakX, double peakY,
            double weakerPeak, boolean dominantCore) {
        double dx = peakX - edge.x, dy = peakY - edge.y;
        double separation = Math.hypot(dx, dy);
        int intervals = Math.max(4, Math.min(MAX_SEPARATION_PROBES, (int) Math.ceil(separation * 4)));
        // A capped scan that skips more than half a native pixel cannot rule out a resolvable valley.
        if (separation / intervals > .5) return new ValleyCheck(Evidence.DEVIATION, null);
        if (!raster.frame.containsSegment(raster.available, edge.x, edge.y, peakX, peakY)) {
            return new ValleyCheck(Evidence.UNKNOWN, null);
        }
        double lowThreshold = weakerPeak * SEPARATE_VALLEY_FRACTION;
        double firstLow = Double.NaN;
        double minimum = Double.POSITIVE_INFINITY, longestLowSpan = 0;
        boolean separated = false;
        for (int step = 1; step < intervals; step++) {
            double fraction = (double) step / intervals;
            double distance = fraction * separation;
            double intensity = raster.sample(edge.x + dx * fraction, edge.y + dy * fraction);
            if (!Double.isFinite(intensity)) return new ValleyCheck(Evidence.UNKNOWN, null);
            minimum = Math.min(minimum, intensity);
            if (intensity > lowThreshold) {
                firstLow = Double.NaN;
            } else if (Double.isNaN(firstLow)) {
                firstLow = distance;
            } else {
                double span = distance - firstLow;
                longestLowSpan = Math.max(longestLowSpan, span);
                if (span >= 1) separated = true;
            }
        }
        Evidence result = separated ? Evidence.MISSING : dominantCore ? Evidence.SHADOWED : Evidence.DEVIATION;
        return new ValleyCheck(result, new ValleyProfile(minimum, lowThreshold, longestLowSpan));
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

    private record PendingArea(List<PendingPortion> portions) { }
    private record MeasuredRun(List<RidgeEdge> edges, int start, int end, RidgeDecision decision, double length) { }

    private static void recordRuns(List<MeasuredRun> runs, RidgeNotes notes, CancellationToken token) {
        for (MeasuredRun run : runs) {
            check(token);
            notes.record(run.edges, run.start, run.end, run.decision, run.length);
        }
    }

    private record PendingPortion(List<RidgeEdge> edges, int start, int end, Reason reason, double length) {
        // Summarise only retained runs. Never repeat the road search or retain the raster for inspection.
        ReviewArea.RoadComparison comparison(ReviewScanOptions options, CancellationToken token, int row, int part) {
            int direct = 0, compared = 0, within = 0;
            RidgeEdge closest = null;
            double minOffset = Double.POSITIVE_INFINITY, maxOffset = Double.NEGATIVE_INFINITY;
            RoadProof proof = edges.get(start).proof;
            for (int i = start; i < end; i++) {
                if ((i & 255) == 0) check(token);
                RidgeEdge edge = edges.get(i);
                if (proof != null && (edge.proof == null || proof.rule != edge.proof.rule
                        || !proof.explainingWay.equals(edge.proof.explainingWay)
                        || !proof.observedOverlapMetres.equals(edge.proof.observedOverlapMetres))) proof = null;
                if (!edge.direct) continue;
                direct++;
                if (edge.candidate == null) continue;
                compared++;
                double offset = edge.candidate.distance * edge.pitch;
                if (offset <= options.highwayToleranceMetres()) within++;
                if (offset < minOffset) closest = edge;
                minOffset = Math.min(minOffset, offset);
                maxOffset = Math.max(maxOffset, offset);
            }
            ReviewArea.RoadSample sample = null;
            if (closest != null && closest.candidate.road.source != null) {
                RoadHit hit = closest.candidate;
                HighwaySegment road = hit.road.source;
                double cosine = Math.abs(closest.dx * hit.tx + closest.dy * hit.ty);
                sample = new ReviewArea.RoadSample(road.wayId(), road.index(), hit.distance * closest.pitch,
                        Math.toDegrees(Math.acos(Math.min(1, cosine))));
            }
            var decision = new ReviewArea.DecisionSummary(row, part, (proof == null ? UNAVAILABLE : proof.rule).name(),
                    proof == null ? OptionalLong.empty() : proof.explainingWay,
                    proof == null ? OptionalDouble.empty() : proof.observedOverlapMetres, OptionalDouble.empty(),
                    closest == null ? OptionalDouble.empty() : OptionalDouble.of(minOffset),
                    closest == null ? OptionalDouble.empty() : OptionalDouble.of(maxOffset));
            return new ReviewArea.RoadComparison(length, direct, compared, within,
                    java.util.Optional.ofNullable(sample), java.util.Optional.of(decision));
        }

        Rectangle2D bounds(Frame frame, ComparisonWork work) {
            RidgePoint first = edges.get(start).a;
            GeographicPoint point = frame.point(first.x, first.y);
            var path = new Path2D.Double();
            path.moveTo(point.lon(), point.lat());
            for (int i = start; i < end; i++) {
                work.visit();
                RidgePoint next = edges.get(i).b;
                point = frame.point(next.x, next.y);
                path.lineTo(point.lon(), point.lat());
            }
            AffineTransform metric = metricTransform(path.getBounds2D());
            Rectangle2D strokeBounds = stroke(edges.get(start), BasicStroke.CAP_ROUND)
                    .createStrokedShape(metric.createTransformedShape(path)).getBounds2D();
            double west = Math.nextDown(strokeBounds.getMinX() / metric.getScaleX());
            double east = Math.nextUp(strokeBounds.getMaxX() / metric.getScaleX());
            double south = Math.nextDown(strokeBounds.getMinY() / metric.getScaleY());
            double north = Math.nextUp(strokeBounds.getMaxY() / metric.getScaleY());
            return new Rectangle2D.Double(west, south, Math.nextUp(east - west), Math.nextUp(north - south));
        }
    }

    private static int describeAreas(List<PendingArea> areas, List<MeasuredRun> runs, MeasuredPath path,
            ReviewScanOptions options, CancellationToken token) {
        List<RidgeEdge> edges = path.edges;
        Evidence[] labels = path.labels;
        List<PendingPortion> portions = new ArrayList<>();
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
            if (label != Evidence.UNKNOWN) {
                RidgeDecision decision = switch (label) {
                    case EXPLAINED -> RidgeDecision.MATCHED;
                    case SHADOWED -> RidgeDecision.SHADOWED;
                    case MISSING -> length < options.minimumOutsideLengthMetres() ? RidgeDecision.SHORT
                            : RidgeDecision.MISSING;
                    case DEVIATION -> length < options.minimumOutsideLengthMetres() ? RidgeDecision.SHORT
                            : RidgeDecision.DEVIATION;
                    case UNKNOWN -> throw new AssertionError();
                };
                runs.add(new MeasuredRun(edges, i, end, decision, length));
            } else {
                runs.add(new MeasuredRun(edges, i, end, null, length));
            }
            if ((label == Evidence.MISSING || label == Evidence.DEVIATION)
                    && length >= options.minimumOutsideLengthMetres()) {
                if (priorEnd != i && !portions.isEmpty()) {
                    areas.add(new PendingArea(portions));
                    portions = new ArrayList<>();
                }
                Reason reason = label == Evidence.MISSING ? Reason.MISSING_WAY : Reason.SUSPICIOUS_DEVIATION;
                portions.add(new PendingPortion(edges, i, end, reason, length));
                priorEnd = end;
                count++;
            }
            i = end;
        }
        if (!portions.isEmpty()) areas.add(new PendingArea(portions));
        return count;
    }

    private static ReviewArea area(List<SupportedPortion> portions) {
        Area footprint = new Area();
        for (SupportedPortion portion : portions) footprint.add(portion.footprint().area());
        return new ReviewArea(new Footprint(footprint), portions);
    }

    private static List<ReviewArea> numberAreas(List<ReviewArea> areas) {
        List<ReviewArea> numbered = new ArrayList<>();
        for (int row = 0; row < areas.size(); row++) {
            ReviewArea area = areas.get(row);
            List<SupportedPortion> portions = new ArrayList<>();
            for (int part = 0; part < area.portions().size(); part++) {
                SupportedPortion source = area.portions().get(part);
                int originalRow = row + 1, originalPart = part + 1;
                var comparison = source.comparison().map(c -> {
                    var prior = c.decision().orElseThrow();
                    var decision = new ReviewArea.DecisionSummary(originalRow, originalPart, prior.rule(),
                            prior.explainingWay(), prior.observedOverlapMetres(), prior.outsideMetres(),
                            prior.minOffsetMetres(), prior.maxOffsetMetres());
                    return new ReviewArea.RoadComparison(c.supportedMetres(), c.direct(), c.compared(), c.withinTolerance(),
                            c.closest(), java.util.Optional.of(decision));
                });
                portions.add(new SupportedPortion(source.reason(), source.supportedLengthMetres(), source.points(),
                        source.footprint(), comparison));
            }
            numbered.add(new ReviewArea(area.footprint(), portions));
        }
        return numbered;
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
        Area footprint = new Area(stroke(edges.get(start), cap).createStrokedShape(metric.createTransformedShape(path)));
        footprint.transform(AffineTransform.getScaleInstance(1 / metric.getScaleX(), 1 / metric.getScaleY()));
        return new GeographicShape(points, footprint);
    }

    private static BasicStroke stroke(RidgeEdge start, int cap) {
        return new BasicStroke((float) Math.max(3, 2 * start.pitch), cap, BasicStroke.JOIN_ROUND);
    }
}
