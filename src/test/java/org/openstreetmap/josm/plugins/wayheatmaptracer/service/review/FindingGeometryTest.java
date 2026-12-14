package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class FindingGeometryTest {
    @Test void axesUseAreaAndPerpendicularSpan() {
        Area footprint = new Area(new Rectangle2D.Double(-5, -2, 10, 4));
        footprint.subtract(new Area(new Rectangle2D.Double(-3, -1, 2, 2)));
        var transform = AffineTransform.getTranslateInstance(1_200_000, -7_000_000);
        transform.rotate(Math.PI / 5);
        footprint.transform(transform);
        var points = new ArrayList<Point2D.Double>();
        for (double x : new double[] {-4, 0, 4}) {
            var point = new Point2D.Double();
            transform.transform(new Point2D.Double(x, 0), point);
            points.add(point);
        }
        var axes = FindingGeometry.measure(footprint, points).orElseThrow();
        assertEquals(2.5, axes.length() / axes.width(), 1e-6);
        assertEquals(1, axes.chordFraction(), 1e-6);
        assertEquals(1, Math.abs(axes.ux() * Math.cos(Math.PI / 5) + axes.uy() * Math.sin(Math.PI / 5)), 1e-6);
        Collections.reverse(points);
        var reverse = FindingGeometry.measure(footprint, points).orElseThrow();
        assertEquals(1, Math.abs(axes.ux() * reverse.ux() + axes.uy() * reverse.uy()), 1e-6);
    }

    @Test void noStableAxisForEmptySquareOrDegenerateLine() {
        var path = List.of(new Point2D.Double(0, 2), new Point2D.Double(4, 2));
        Area footprint = new Area(new Rectangle2D.Double(0, 0, 10, 4));
        assertTrue(FindingGeometry.measure(new Area(), path).isEmpty());
        assertTrue(FindingGeometry.measure(footprint, List.of(path.get(0), path.get(0))).isEmpty());
        footprint.intersect(new Area(new Rectangle2D.Double(0, 0, 4, 4)));
        assertTrue(FindingGeometry.measure(footprint, path).isEmpty());
    }
}
