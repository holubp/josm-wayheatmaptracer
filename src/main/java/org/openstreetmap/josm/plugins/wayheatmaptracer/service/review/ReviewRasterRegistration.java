package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.projection.Projections;

/** Registration of unshifted native tile pixels to JOSM map coordinates at capture time. */
public record ReviewRasterRegistration(String projectionCode, double east, double north) {
    /** The review uses the native Web Mercator tile painter and its geographic registration. */
    public static boolean supports(String code) {
        return "EPSG:3857".equals(code);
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

    /** Returns the clicked screen centre in the unshifted raster coordinate frame. */
    public ReviewArea.GeographicPoint rasterViewCentre(Rectangle2D mapBounds) {
        var projection = Projections.getProjectionByCode(projectionCode);
        EastNorth southwest = projection.latlon2eastNorth(new LatLon(mapBounds.getMinY(), mapBounds.getMinX()));
        EastNorth northeast = projection.latlon2eastNorth(new LatLon(mapBounds.getMaxY(), mapBounds.getMaxX()));
        var nativeCentre = projection.eastNorth2latlon(new EastNorth(
                (southwest.east() + northeast.east()) / 2 - east, (southwest.north() + northeast.north()) / 2 - north));
        if (!nativeCentre.isValid()) throw new ReviewScanSnapshot.CoordinateSupportException();
        return new ReviewArea.GeographicPoint(nativeCentre.lon(), nativeCentre.lat());
    }

    /** Maps the vertices of a geographic polygon back to map coordinates. */
    public Area toMap(Area original) {
        return translate(original, east, north);
    }

    /** Maps rectilinear geographic support, including every hole, to native coordinates. */
    public Area toRaster(Area map) {
        return translate(map, -east, -north);
    }

    /** Returns heatmap-native findings and every covered or excluded region to geographic map coordinates. */
    public ReviewScanResult toMap(ReviewScanResult result) {
        var areas = result.areas().stream().map(area -> new ReviewArea(toMap(area.footprint()),
                area.portions().stream().map(this::toMap).toList())).toList();
        var coverage = new java.util.EnumMap<ReviewScanResult.Coverage, ReviewScanInput.Footprint>(
                ReviewScanResult.Coverage.class);
        result.coverage().forEach((kind, footprint) -> coverage.put(kind, toMap(footprint)));
        var nativeRidges = result.ridges();
        return new ReviewScanResult(areas, coverage, (lon, lat) -> {
            var nativePoint = toRaster(new LatLon(lat, lon));
            return nativeRidges.nearest(nativePoint.lon(), nativePoint.lat());
        });
    }

    private ReviewScanInput.Footprint toMap(ReviewScanInput.Footprint footprint) {
        return new ReviewScanInput.Footprint(toMap(footprint.area()));
    }

    private ReviewArea.SupportedPortion toMap(ReviewArea.SupportedPortion portion) {
        var points = portion.points().stream().map(point -> {
            var mapped = toMap(new LatLon(point.lat(), point.lon()));
            return new ReviewArea.GeographicPoint(mapped.lon(), mapped.lat());
        }).toList();
        return new ReviewArea.SupportedPortion(portion.reason(), portion.supportedLengthMetres(),
                points, toMap(portion.footprint()), portion.comparison());
    }

    private Area translate(Area geometry, double dx, double dy) {
        if (dx == 0 && dy == 0) return new Area(geometry);
        var iterator = geometry.getPathIterator(null, 1e-8);
        var path = new Path2D.Double(iterator.getWindingRule());
        double[] coordinates = new double[6];
        while (!iterator.isDone()) {
            int type = iterator.currentSegment(coordinates);
            if (type == PathIterator.SEG_CLOSE) {
                path.closePath();
            } else {
                var point = translate(new LatLon(coordinates[1], coordinates[0]), dx, dy);
                if (!point.isValid()) throw new ReviewScanSnapshot.CoordinateSupportException();
                if (type == PathIterator.SEG_MOVETO) path.moveTo(point.lon(), point.lat());
                else path.lineTo(point.lon(), point.lat());
            }
            iterator.next();
        }
        return new Area(path);
    }

    private LatLon translate(ILatLon point, double dx, double dy) {
        if (dx == 0 && dy == 0) return new LatLon(point.lat(), point.lon());
        var projection = Projections.getProjectionByCode(projectionCode);
        EastNorth projected = projection.latlon2eastNorth(point);
        return projection.eastNorth2latlon(projected.add(dx, dy));
    }
}
