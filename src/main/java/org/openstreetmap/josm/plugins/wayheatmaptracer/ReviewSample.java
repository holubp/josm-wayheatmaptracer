package org.openstreetmap.josm.plugins.wayheatmaptracer;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Optional;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.PreparedRasterReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;

/** Immutable synthetic inputs. The detached dataset must never be registered as an edit layer. */
final class ReviewSample implements PreparedRasterReader {
    private static final int ZOOM = 16;
    static final int TILE = 512;
    private static final int Y = 19000;
    static final int X = (1 << 15) + 2;
    static final double RIDGE_Y = 256.5;
    private static final double GRID = (1 << ZOOM) * (double) TILE;
    private final ScanSource source = new ScanSource(
            new FeatureScope("wayheatmaptracer", "generated-review-sample-v1", "all"),
            new ManagedTileGeneration(0), "hot", ZOOM);
    private final List<ManagedTileAddress> addresses = List.of(address(X), address(X + 2));
    private OsmDataLayer layer;
    ReviewSample() { }
    private static OsmDataLayer createLayer() {
        var data = new DataSet();
        for (int i = 0; i < 2; i++) {
            int x = X + i * 2;
            data.addDataSource(new DataSource(new Bounds(point(x, 80, 411), point(x, 432, 101)), "generated sample"));
            var a = new Node(1001 + i * 10, 3);
            var b = new Node(1002 + i * 10, 3);
            double y = roadY(i);
            a.setCoor(point(x, 197, y));
            b.setCoor(point(x, 315, y));
            var way = new Way(100 + i, 7);
            way.setNodes(List.of(a, b));
            way.put("highway", "path");
            data.addPrimitive(a);
            data.addPrimitive(b);
            data.addPrimitive(way);
        }
        return new OsmDataLayer(data, "Generated review sample (not OSM data)", null);
    }
    ScanSource source() { return source; }
    List<ManagedTileAddress> addresses() { return addresses; }
    synchronized OsmDataLayer layer() {
        if (layer == null) layer = createLayer();
        return layer;
    }
    static double roadY(int scene) { return RIDGE_Y + (scene == 0 ? 100 : 15); }
    private static ManagedTileAddress address(int x) { return new ManagedTileAddress("all", "hot", ZOOM, x, Y); }
    static LatLon point(int x, double px, double py) {
        double wx = x * (double) TILE + px;
        double wy = Y * (double) TILE + py;
        return new LatLon(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * wy / GRID)))), wx / GRID * 360 - 180);
    }
    BufferedImage image() {
        var image = new BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_RGB);
        for (int y = 252; y < 261; y++) {
            for (int x = 208; x < 305; x++) {
                double d = Math.hypot(x - Math.max(213, Math.min(x, 299)), y + .5 - RIDGE_Y);
                int intensity = (int) Math.round(255 * Math.max(0, 1 - d / 2.1));
                image.setRGB(x, y, intensity * 0x010101);
            }
        }
        return image;
    }
    @Override public Optional<TileIdentity> identify(ScanSource requested, ManagedTileAddress address, CancellationToken token) {
        if (token.isCancelled() || !source.equals(requested) || !addresses.contains(address)) return Optional.empty();
        try {
            var bytes = new java.io.ByteArrayOutputStream();
            if (!javax.imageio.ImageIO.write(image(), "png", bytes)) throw new IllegalStateException("PNG writer unavailable");
            var hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray());
            return Optional.of(new TileIdentity(source, address, java.util.HexFormat.of().formatHex(hash)));
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Cannot identify generated sample", failure);
        }
    }
    @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken token) {
        return identify(identity.source(), identity.address(), token).filter(identity::equals).map(ignored -> image());
    }
}
