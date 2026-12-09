package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.projection.Projections;

/** Registration of unshifted native tile pixels to JOSM map coordinates at capture time. */
public record ReviewRasterRegistration(String projectionCode, double east, double north) {
    /** These axis-aligned projections keep viewport and tile edges rectangular in geographic coordinates. */
    public static boolean supports(String code) {
        return "EPSG:3857".equals(code) || "EPSG:4326".equals(code);
    }

    public ReviewRasterRegistration {
        if (!supports(projectionCode) || !Double.isFinite(east) || !Double.isFinite(north))
            throw new IllegalArgumentException("Unsupported review raster registration");
    }

    /** Maps a geographic location in the original PNG to its displaced location on the map. */
    public LatLon toMap(ILatLon original) {
        return translate(original, east, north);
    }

    /** Maps a geographic location on the map back to the original PNG's native coordinates. */
    public LatLon toRaster(ILatLon map) {
        return translate(map, -east, -north);
    }

    private LatLon translate(ILatLon point, double dx, double dy) {
        if (dx == 0 && dy == 0) return new LatLon(point.lat(), point.lon());
        var projection = Projections.getProjectionByCode(projectionCode);
        EastNorth projected = projection.latlon2eastNorth(point);
        return projection.eastNorth2latlon(projected.add(dx, dy));
    }
}
