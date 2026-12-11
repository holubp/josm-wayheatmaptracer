package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.Objects;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.projection.Projection;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.DisplayPortion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Row;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;

/** Native map viewport. Coordinates are geographic only for detached presentation callers. */
public record ReviewFindingViewport(Rectangle2D bounds, Projection projection) {
    public ReviewFindingViewport {
        bounds = (Rectangle2D) bounds.clone();
    }

    @Override public Rectangle2D bounds() {
        return (Rectangle2D) bounds.clone();
    }

    public static ReviewFindingViewport projected(Rectangle2D bounds, Projection projection) {
        return checked(bounds, Objects.requireNonNull(projection));
    }

    public static ReviewFindingViewport geographic(Rectangle2D bounds) {
        return checked(bounds, null);
    }

    private static ReviewFindingViewport checked(Rectangle2D bounds, Projection projection) {
        if (bounds == null || bounds.isEmpty() || !Double.isFinite(bounds.getMinX())
                || !Double.isFinite(bounds.getMaxX()) || !Double.isFinite(bounds.getMinY())
                || !Double.isFinite(bounds.getMaxY())) return null;
        return new ReviewFindingViewport(bounds, projection);
    }

    RowGeometry prepare(Row row) {
        return new RowGeometry(row, projection);
    }

    boolean includes(RowGeometry geometry, Reason reason) {
        Rectangle2D extent = geometry.extent;
        if (extent != null) {
            if (extent.isEmpty() || bounds.getMaxX() < extent.getMinX() || extent.getMaxX() < bounds.getMinX()
                    || bounds.getMaxY() < extent.getMinY() || extent.getMaxY() < bounds.getMinY()) return false;
            if (bounds.contains(extent)) return true;
        }
        if (geometry.row.portions().isEmpty()) return reason == null && geometry.savedIntersects(bounds);
        return geometry.portionIntersects(bounds, reason);
    }

    /** Retained across viewport changes, while row and projection identities remain current. */
    static final class RowGeometry {
        private final Row row;
        private final Projection projection;
        private final Rectangle2D extent;
        private List<ProjectedPortion> portions;
        private Path2D savedShape;

        RowGeometry(Row row, Projection projection) {
            this.row = row;
            this.projection = projection;
            Rectangle2D geographic = row.footprint().bounds();
            if (projection == null) {
                extent = geographic;
            } else if (ReviewRasterRegistration.supports(projection.toCode())) {
                // In Web Mercator both projected axes are monotonic within the same world.
                // The assessed lines are clipped to this footprint.
                EastNorth min = project(geographic.getMinX(), geographic.getMinY());
                EastNorth max = project(geographic.getMaxX(), geographic.getMaxY());
                extent = new Rectangle2D.Double(min.east(), min.north(), max.east() - min.east(),
                        max.north() - min.north());
            } else {
                extent = null;
            }
        }

        private boolean portionIntersects(Rectangle2D bounds, Reason reason) {
            if (portions == null) portions = row.portions().stream().map(this::projectPortion).toList();
            for (ProjectedPortion part : portions) {
                if (reason != null && part.reason() != reason) continue;
                double[] xy = part.coordinates();
                for (int i = 2; i < xy.length; i += 2) {
                    if (Double.isFinite(xy[i - 2]) && Double.isFinite(xy[i - 1])
                            && Double.isFinite(xy[i]) && Double.isFinite(xy[i + 1])
                            && bounds.intersectsLine(xy[i - 2], xy[i - 1], xy[i], xy[i + 1])) return true;
                }
            }
            return false;
        }

        private ProjectedPortion projectPortion(DisplayPortion portion) {
            double[] coordinates = new double[2 * portion.points().size()];
            int index = 0;
            for (var point : portion.points()) {
                EastNorth position = project(point.lon(), point.lat());
                coordinates[index++] = position.east();
                coordinates[index++] = position.north();
            }
            return new ProjectedPortion(portion.reason(), coordinates);
        }

        private boolean savedIntersects(Rectangle2D bounds) {
            if (projection == null) return row.footprint().intersects(bounds);
            if (savedShape == null) {
                var path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
                var iterator = row.footprint().area().getPathIterator(null, 1e-8);
                double[] coordinates = new double[2];
                while (!iterator.isDone()) {
                    int type = iterator.currentSegment(coordinates);
                    if (type == PathIterator.SEG_CLOSE) {
                        path.closePath();
                    } else {
                        EastNorth point = project(coordinates[0], coordinates[1]);
                        if (type == PathIterator.SEG_MOVETO) path.moveTo(point.east(), point.north());
                        else path.lineTo(point.east(), point.north());
                    }
                    iterator.next();
                }
                savedShape = path;
            }
            return savedShape.intersects(bounds);
        }

        private EastNorth project(double lon, double lat) {
            return projection == null ? new EastNorth(lon, lat) : projection.latlon2eastNorth(new LatLon(lat, lon));
        }

        private record ProjectedPortion(Reason reason, double[] coordinates) { }
    }
}
