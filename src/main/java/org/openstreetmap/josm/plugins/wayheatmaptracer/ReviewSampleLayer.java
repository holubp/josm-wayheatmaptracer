package org.openstreetmap.josm.plugins.wayheatmaptracer;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import javax.swing.Icon;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.Layer;

/** View-only, generated sample display; it contains no editable OSM layer. */
final class ReviewSampleLayer extends Layer {
    private final BufferedImage image;
    private final ReviewSample sample;
    private boolean disposed;
    ReviewSampleLayer(ReviewSample sample) {
        super("Generated missing-highway sample (not OSM)");
        this.sample = sample;
        var raw = sample.image();
        image = new BufferedImage(ReviewSample.TILE, ReviewSample.TILE, BufferedImage.TYPE_INT_ARGB);
        for (int y = 252; y < 261; y++) {
            for (int x = 208; x < 305; x++) {
                int value = raw.getRGB(x, y) & 255;
                image.setRGB(x, y, (value << 24) | 0xff5000);
            }
        }
    }
    @Override public void paint(Graphics2D graphics, MapView view, Bounds bounds) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            for (int i = 0; i < 2; i++) {
                int x = ReviewSample.X + 2 * i;
                var a = view.getPoint2D(ReviewSample.point(x, 0, 0));
                var b = view.getPoint2D(ReviewSample.point(x, ReviewSample.TILE, ReviewSample.TILE));
                g.drawImage(image, (int) a.getX(), (int) a.getY(), (int) b.getX(), (int) b.getY(),
                        0, 0, ReviewSample.TILE, ReviewSample.TILE, null);
                double y = ReviewSample.roadY(i);
                var p = view.getPoint2D(ReviewSample.point(x, 197, y));
                var q = view.getPoint2D(ReviewSample.point(x, 315, y));
                g.setColor(Color.DARK_GRAY);
                g.setStroke(new BasicStroke(3));
                g.drawLine((int) p.getX(), (int) p.getY(), (int) q.getX(), (int) q.getY());
            }
        } finally { g.dispose(); }
    }
    @Override public void destroy() {
        if (disposed) return;
        disposed = true;
        sample.layer().destroy();
        super.destroy();
    }
    @Override public Object getInfoComponent() { return "Generated sample; no OSM data"; }
    @Override public javax.swing.Action[] getMenuEntries() { return new javax.swing.Action[0]; }
    @Override public boolean isSavable() { return false; }
    @Override public Icon getIcon() { return null; }
    @Override public String getToolTipText() { return "Generated sample; no OSM data"; }
    @Override public void mergeFrom(Layer other) { throw new UnsupportedOperationException(); }
    @Override public boolean isMergable(Layer other) { return false; }
    @Override public void visitBoundingBox(BoundingXYVisitor visitor) {
        visitor.visit(ReviewSample.point(ReviewSample.X, 80, 411));
        visitor.visit(ReviewSample.point(ReviewSample.X + 2, 432, 101));
    }
}
