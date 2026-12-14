package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Area;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

final class FindingGeometry {
    private static final double FLATNESS_METRES = .008;
    private static final double MOMENT_EPSILON = 1e-10;

    record Axes(double ux, double uy, double length, double width, double chordFraction) { }

    private FindingGeometry() { }

    static Optional<Axes> measure(Area metricFootprint, List<Point2D.Double> metricCentreline) {
        if (metricFootprint.isEmpty() || metricCentreline.size() < 2) return Optional.empty();
        Point2D.Double first = metricCentreline.get(0);
        Point2D.Double last = metricCentreline.get(metricCentreline.size() - 1);
        double chord = first.distance(last);
        double length = 0;
        for (int i = 1; i < metricCentreline.size(); i++) {
            length += metricCentreline.get(i - 1).distance(metricCentreline.get(i));
        }
        if (!(chord > 0) || !Double.isFinite(length)) return Optional.empty();

        var moments = new Moments();
        var outline = new ArrayList<Point2D.Double>();
        var ringStart = new Point2D.Double();
        var previous = new Point2D.Double();
        double[] xy = new double[6];
        for (PathIterator it = metricFootprint.getPathIterator(null, FLATNESS_METRES); !it.isDone(); it.next()) {
            int operation = it.currentSegment(xy);
            if (operation == PathIterator.SEG_CLOSE) {
                moments.add(previous, ringStart);
                continue;
            }
            var point = new Point2D.Double(xy[0] - first.x, xy[1] - first.y);
            if (!Double.isFinite(point.x) || !Double.isFinite(point.y)) return Optional.empty();
            outline.add(point);
            if (operation == PathIterator.SEG_MOVETO) ringStart = point;
            else moments.add(previous, point);
            previous = point;
        }
        double x = moments.x / (3 * moments.area);
        double y = moments.y / (3 * moments.area);
        double varX = moments.xx / (6 * moments.area) - x * x;
        double varY = moments.yy / (6 * moments.area) - y * y;
        double covXY = moments.xy / (12 * moments.area) - x * y;
        double total = varX + varY, anisotropy = Math.hypot(varX - varY, 2 * covXY);
        if (!Double.isFinite(total) || !Double.isFinite(anisotropy)
                || !(anisotropy > MOMENT_EPSILON * total) || !(total > anisotropy)) {
            return Optional.empty();
        }
        double angle = .5 * Math.atan2(2 * covXY, varX - varY);
        double ux = Math.cos(angle), uy = Math.sin(angle);
        double alongMin = Double.POSITIVE_INFINITY, alongMax = Double.NEGATIVE_INFINITY;
        double acrossMin = Double.POSITIVE_INFINITY, acrossMax = Double.NEGATIVE_INFINITY;
        for (var point : outline) {
            double along = point.x * ux + point.y * uy, across = point.y * ux - point.x * uy;
            alongMin = Math.min(alongMin, along);
            alongMax = Math.max(alongMax, along);
            acrossMin = Math.min(acrossMin, across);
            acrossMax = Math.max(acrossMax, across);
        }
        double along = alongMax - alongMin, across = acrossMax - acrossMin;
        if (!(along > 0) || !(across > 0) || !Double.isFinite(along) || !Double.isFinite(across)) {
            return Optional.empty();
        }
        return Optional.of(along >= across ? new Axes(ux, uy, along, across, Math.min(1, chord / length))
                : new Axes(-uy, ux, across, along, Math.min(1, chord / length)));
    }

    /** Twice the signed area and unnormalised polygon moments. Hole windings subtract naturally. */
    private static final class Moments {
        double area, x, y, xx, yy, xy;

        void add(Point2D.Double from, Point2D.Double to) {
            double a = from.x, b = from.y, c = to.x, d = to.y;
            double cross = a * d - b * c;
            area += cross;
            x += cross * (a + c);
            y += cross * (b + d);
            xx += cross * (a * a + a * c + c * c);
            yy += cross * (b * b + b * d + d * d);
            xy += cross * (2 * a * b + a * d + c * b + 2 * c * d);
        }
    }
}
