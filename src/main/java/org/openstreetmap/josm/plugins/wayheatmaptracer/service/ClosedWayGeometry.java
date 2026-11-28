package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedNode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedPrimitive;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.PrimitiveKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork;

/** Geometry invariants for a ring whose closing occurrence pair is established by its owner. */
public final class ClosedWayGeometry {
    private ClosedWayGeometry() { }

    /** Returns the exact signed orientation, or zero for an unusable ring. */
    public static int winding(List<EastNorth> points) {
        if (points.size() < 4 || points.stream().anyMatch(point -> point == null
            || !Double.isFinite(point.east()) || !Double.isFinite(point.north()))) {
            return 0;
        }
        EastNorth seam = points.get(0);
        if (!samePoint(seam, points.get(points.size() - 1))) {
            return 0;
        }
        BigDecimal east = new BigDecimal(seam.east());
        BigDecimal north = new BigDecimal(seam.north());
        BigDecimal area = BigDecimal.ZERO;
        BigDecimal previousEast = BigDecimal.ZERO;
        BigDecimal previousNorth = BigDecimal.ZERO;
        for (int i = 1; i < points.size(); i++) {
            EastNorth point = points.get(i);
            if (samePoint(points.get(i - 1), point)) {
                return 0;
            }
            BigDecimal x = new BigDecimal(point.east()).subtract(east);
            BigDecimal y = new BigDecimal(point.north()).subtract(north);
            area = area.add(previousEast.multiply(y).subtract(previousNorth.multiply(x)));
            previousEast = x;
            previousNorth = y;
        }
        return area.signum();
    }

    /** Requires a valid ring with the source's exact closing node and directed winding. */
    public static boolean preservesRing(List<EastNorth> source, List<EastNorth> preview) {
        int originalWinding = winding(source);
        return originalWinding != 0 && winding(preview) == originalWinding
            && samePoint(source.get(0), preview.get(0));
    }

    /**
     * Uses the global source projection for complete-ring invariants. The local
     * evidence frame owns only the selected arc and its bounded context.
     */
    public static boolean preservesDetachedRing(Map<PrimitiveKey, DetachedPrimitive> before,
        DetachedWay source, Map<PrimitiveKey, DetachedPrimitive> after, DetachedWay proposed) {
        return preservesRing(projectedRing(before, source), projectedRing(after, proposed));
    }

    private static List<EastNorth> projectedRing(Map<PrimitiveKey, DetachedPrimitive> state, DetachedWay way) {
        var projection = Projections.getProjectionByCode("EPSG:3857");
        return way.nodeKeys().stream().map(key -> {
            PostprocessingValidationWork.visit();
            if (!(state.get(key) instanceof DetachedNode node) || node.deleted()) {
                throw new IllegalArgumentException("The closed way references an unavailable vertex");
            }
            var coordinate = node.coordinate();
            return projection.latlon2eastNorth(new LatLon(coordinate.latitudeDegrees(), coordinate.longitudeDegrees()));
        }).toList();
    }

    private static boolean samePoint(EastNorth first, EastNorth second) {
        return first.east() == second.east() && first.north() == second.north();
    }
}
