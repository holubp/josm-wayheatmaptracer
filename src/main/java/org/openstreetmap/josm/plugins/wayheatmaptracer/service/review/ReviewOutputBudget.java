package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Selects whole groups of potentially interacting findings before their geometry is materialised. */
final class ReviewOutputBudget {
    private static final int GRID_SIZE = 32;

    record AreaCost(Rectangle2D bounds, int portions) { }
    record Allocation(boolean[] retained, Area excluded) { }

    private ReviewOutputBudget() { }

    static Allocation allocate(Area assessed, Rectangle2D view, List<AreaCost> findings,
            int limit, Runnable visit) {
        var grid = new Grid(assessed.getBounds2D());
        int[] areaCells = new int[findings.size()];
        for (int i = 0; i < findings.size(); i++) {
            areaCells[i] = grid.connect(findings.get(i).bounds(), visit);
        }
        int[] costs = new int[grid.owners.length];
        for (int i = 0; i < findings.size(); i++) {
            visit.run();
            costs[grid.owner(areaCells[i])] += findings.get(i).portions();
        }

        List<Integer> priority = new ArrayList<>();
        for (int cell = 0; cell < costs.length; cell++) priority.add(cell);
        priority.sort(Comparator.comparingDouble((Integer cell) -> grid.distanceToCentre(cell, view))
                .thenComparingInt(Integer::intValue));
        boolean[] considered = new boolean[costs.length];
        boolean[] keep = new boolean[costs.length];
        int remaining = limit;
        for (int cell : priority) {
            visit.run();
            int owner = grid.owner(cell);
            if (considered[owner]) continue;
            considered[owner] = true;
            if (costs[owner] > remaining) continue;
            keep[owner] = true;
            remaining -= costs[owner];
        }
        boolean[] retained = new boolean[findings.size()];
        for (int i = 0; i < findings.size(); i++) {
            visit.run();
            retained[i] = keep[grid.owner(areaCells[i])];
        }
        var excluded = new Area();
        for (int cell = 0; cell < costs.length; cell++) {
            visit.run();
            if (!keep[grid.owner(cell)]) excluded.add(new Area(grid.bounds(cell)));
        }
        excluded.intersect(assessed);
        return new Allocation(retained, excluded);
    }

    private static final class Grid {
        private final double[] xs;
        private final double[] ys;
        private final int[] owners = new int[GRID_SIZE * GRID_SIZE];

        Grid(Rectangle2D bounds) {
            xs = boundaries(bounds.getMinX(), bounds.getMaxX());
            ys = boundaries(bounds.getMinY(), bounds.getMaxY());
            Arrays.setAll(owners, index -> index);
        }

        private static double[] boundaries(double min, double max) {
            var boundaries = new double[GRID_SIZE + 1];
            Arrays.setAll(boundaries, i -> min + (max - min) * i / GRID_SIZE);
            boundaries[GRID_SIZE] = max;
            return boundaries;
        }

        int connect(Rectangle2D bounds, Runnable visit) {
            int left = cellIndex(xs, Math.nextDown(bounds.getMinX()));
            int right = cellIndex(xs, Math.nextUp(bounds.getMaxX()));
            int bottom = cellIndex(ys, Math.nextDown(bounds.getMinY()));
            int top = cellIndex(ys, Math.nextUp(bounds.getMaxY()));
            int anchor = bottom * GRID_SIZE + left;
            for (int y = bottom; y <= top; y++) {
                for (int x = left; x <= right; x++) {
                    visit.run();
                    int root = owner(anchor);
                    owners[owner(y * GRID_SIZE + x)] = root;
                }
            }
            return anchor;
        }

        private static int cellIndex(double[] boundaries, double value) {
            int position = Arrays.binarySearch(boundaries, value);
            return Math.max(0, Math.min(GRID_SIZE - 1, position >= 0 ? position : -position - 2));
        }

        int owner(int cell) {
            while (owners[cell] != cell) {
                owners[cell] = owners[owners[cell]];
                cell = owners[cell];
            }
            return cell;
        }

        Rectangle2D bounds(int cell) {
            int x = cell % GRID_SIZE;
            int y = cell / GRID_SIZE;
            return new Rectangle2D.Double(xs[x], ys[y], xs[x + 1] - xs[x], ys[y + 1] - ys[y]);
        }

        double distanceToCentre(int cell, Rectangle2D view) {
            int x = cell % GRID_SIZE;
            int y = cell / GRID_SIZE;
            double dx = Math.toRadians((xs[x] + xs[x + 1]) / 2 - view.getCenterX());
            double dy = (mercatorY(ys[y]) + mercatorY(ys[y + 1])) / 2 - mercatorY(view.getCenterY());
            return dx * dx + dy * dy;
        }

        private static double mercatorY(double latitude) {
            return Math.log(Math.tan(Math.PI / 4 + Math.toRadians(latitude) / 2));
        }
    }
}
