package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiPredicate;

import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId.ExistingWayNodeOccurrence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernTracePipeline.NativePoint;

/** Searches existing-node placements on one factual Corridor A curve in reference order. */
final class MoveNodeCurveFitter {
    private static final int LONGITUDINAL_RADIUS_METERS = 16;
    private static final double[] LATERAL_OFFSETS_METERS = {0, -.5, .5, -1, 1, -1.5, 1.5};
    private static final double MINIMUM_REFERENCE_SEPARATION_METERS = .001;
    private static final double SAME_REFERENCE_TOLERANCE_METERS = 1e-9;

    record Occurrence(ExistingWayNodeOccurrence id, double referenceChainage, MetricPoint initial, boolean fixed) { }
    enum Status { FITTED, NO_FIT, INITIAL_TARGET_UNAUTHORIZED, UNNECESSARY }
    record Fit(Map<ExistingWayNodeOccurrence, MetricPoint> assignments, List<Double> searchedChainages,
            int changedOccurrences, double maximumOrderedErrorMeters) { }
    record Statistics(long visits, long pairVisits, long sampleVisits, long workspaceBytes, long elapsedNanos) { }

    /** Owns the result rows until the caller settles them into the assessed route's reservation. */
    record Result(Status status, Optional<Fit> fit, Statistics statistics,
            AttemptMemoryLedger.Reservation retained) implements AutoCloseable {
        @Override public void close() {
            if (retained != null) retained.close();
        }
    }

    private record State(double chainage, MetricPoint point, int firstSample, int afterLastSample, double movementSquared) { }
    private record Row(List<State> states, int[] predecessors) { }

    /** Geometry limits and cancellation propagate as the operation's existing typed exceptions. */
    Result fit(List<NativePoint> samples, List<Occurrence> occurrences, double pitch,
            BiPredicate<Occurrence, MetricPoint> authority, GeometryWorkContext work,
            AttemptMemoryLedger.Owner memory, CancellationProbe cancellation) {
        return new Search(samples, occurrences, pitch, authority, work, memory, cancellation).fit();
    }

    private static final class Search {
        private final List<NativePoint> samples;
        private final List<Occurrence> occurrences;
        private final double pitch;
        private final BiPredicate<Occurrence, MetricPoint> authority;
        private final GeometryWorkContext work;
        private final AttemptMemoryLedger.Owner memory;
        private final CancellationProbe cancellation;
        private final long started = System.nanoTime();
        private final long initialVisits;
        private long bytes;
        private long pairVisits;
        private long sampleVisits;
        private long searchVisits;

        Search(List<NativePoint> samples, List<Occurrence> occurrences, double pitch,
                BiPredicate<Occurrence, MetricPoint> authority, GeometryWorkContext work,
                AttemptMemoryLedger.Owner memory, CancellationProbe cancellation) {
            this.samples = samples;
            this.occurrences = occurrences;
            this.pitch = pitch;
            this.authority = authority;
            this.work = work;
            this.memory = memory;
            this.cancellation = cancellation;
            this.initialVisits = work.visits();
        }

        Result fit() {
            if (!Double.isFinite(pitch) || pitch <= 0 || samples.size() < 2 || occurrences.size() < 2
                    || !occurrences.get(0).fixed() || !occurrences.get(occurrences.size() - 1).fixed())
                throw new IllegalArgumentException("Move fitting requires a physical pitch and fixed interval cuts");
            for (int i = 0; i < samples.size(); i++) {
                visit();
                if (i > 0 && !(chainage(i) > chainage(i - 1)))
                    throw new IllegalArgumentException("Native reference rows are unordered");
            }
            if (!sameReference(occurrences.get(0).referenceChainage(), chainage(0))
                    || !sameReference(occurrences.get(occurrences.size() - 1).referenceChainage(), chainage(samples.size() - 1)))
                throw new IllegalArgumentException("Move fitting interval differs from the native reference cuts");
            for (int i = 0; i < occurrences.size(); i++) {
                visit();
                var occurrence = occurrences.get(i);
                if (i > 0 && (!(occurrence.referenceChainage() > occurrences.get(i - 1).referenceChainage())
                        || occurrence.id().originalOccurrenceIndex() != occurrences.get(i - 1).id().originalOccurrenceIndex() + 1
                        || !occurrence.id().wayKey().equals(occurrences.get(i - 1).id().wayKey())))
                    throw new IllegalArgumentException("Move fitting requires consecutive occurrences in reference order");
                if (!authority.test(occurrence, occurrence.initial())) return result(Status.INITIAL_TARGET_UNAUTHORIZED);
            }
            int count = occurrences.size();
            try (var controls = work.reserveOn(memory, "move-fit-occurrence-workspace", 384L + 96L * count)) {
                bytes += controls.bytes();
                var eligible = new boolean[count];
                var initial = new State[count];
                for (int i = 0; i < count; i++) {
                    visit();
                    var occurrence = occurrences.get(i);
                    initial[i] = state(occurrence.referenceChainage(), occurrence.initial(), occurrence.initial());
                }
                if (!markOffendingEdges(initial, eligible)) return result(Status.UNNECESSARY);
                return search(initial, eligible);
            }
        }

        private boolean markOffendingEdges(State[] initial, boolean[] eligible) {
            boolean offending = false;
            double limit = pitch * pitch;
            for (int i = 1; i < initial.length; i++) {
                visit();
                if (edgeErrorSquared(initial[i - 1], initial[i], limit) <= limit) continue;
                offending = true;
                for (int node = i - 1; node <= i; node++) {
                    if (occurrences.get(node).fixed()) continue;
                    eligible[node] = true;
                    int neighbour = node == i - 1 ? node - 1 : node + 1;
                    if (neighbour >= 0 && neighbour < initial.length && !occurrences.get(neighbour).fixed())
                        eligible[neighbour] = true;
                }
            }
            return offending;
        }

        private Result search(State[] initial, boolean[] eligible) {
            // Row capacity depends on the actual native samples within the physical window.
            // Admit the measured inventory before allocating any variable-size state rows.
            int largestRow = 1;
            long rowBytes = 0;
            int[] capacities = new int[initial.length];
            int leftCut = 0;
            int rightCut = 0;
            var rows = new Row[initial.length];
            for (int i = 0; i < initial.length; i++) {
                visit();
                if (occurrences.get(i).fixed()) leftCut = i;
                if (rightCut <= i) {
                    rightCut = i + 1;
                    while (rightCut < initial.length && !occurrences.get(rightCut).fixed()) {
                        visit();
                        rightCut++;
                    }
                }
                int capacity = 1;
                if (eligible[i]) {
                    double lo = Math.max(initial[leftCut].chainage(), initial[i].chainage() - LONGITUDINAL_RADIUS_METERS);
                    double hi = Math.min(initial[rightCut].chainage(), initial[i].chainage() + LONGITUDINAL_RADIUS_METERS);
                    long nativeRows = firstRow(hi, true) - firstRow(lo, false);
                    capacity = Math.toIntExact(1 + (nativeRows + 2 * LONGITUDINAL_RADIUS_METERS + 1) * LATERAL_OFFSETS_METERS.length);
                }
                capacities[i] = capacity;
                largestRow = Math.max(largestRow, capacity);
                rowBytes = Math.addExact(rowBytes, 112L + 128L * capacity);
            }
            try (var stateMemory = work.reserveOn(memory, "move-fit-search-rows", rowBytes + 16L * largestRow + 128L)) {
                bytes += stateMemory.bytes();
                leftCut = 0;
                rightCut = 0;
                for (int i = 0; i < initial.length; i++) {
                    visit();
                    if (occurrences.get(i).fixed()) leftCut = i;
                    if (rightCut <= i) {
                        rightCut = i + 1;
                        while (rightCut < initial.length && !occurrences.get(rightCut).fixed()) {
                            visit();
                            rightCut++;
                        }
                    }
                    var states = new ArrayList<State>(capacities[i]);
                    states.add(initial[i]);
                    if (eligible[i]) addAlternatives(occurrences.get(i), states,
                            initial[leftCut].chainage(), initial[rightCut].chainage());
                    rows[i] = new Row(states, new int[states.size()]);
                }
                double[] previous = new double[largestRow];
                double[] next = new double[largestRow];
                if (!solve(rows, previous, next, pitch)) return result(Status.NO_FIT);
                return reconstruct(rows);
            }
        }

        private void addAlternatives(Occurrence occurrence, List<State> states, double leftCut, double rightCut) {
            double reference = occurrence.referenceChainage();
            double firstGrid = reference - LONGITUDINAL_RADIUS_METERS;
            double lo = Math.max(leftCut, firstGrid);
            double hi = Math.min(rightCut, reference + LONGITUDINAL_RADIUS_METERS);
            int nativeRow = firstRow(lo, false);
            int afterRow = firstRow(hi, true);
            int grid = 0;
            while (nativeRow < afterRow || grid <= 2 * LONGITUDINAL_RADIUS_METERS) {
                visit();
                double nativeChainage = nativeRow < afterRow ? chainage(nativeRow) : Double.POSITIVE_INFINITY;
                double gridChainage = grid <= 2 * LONGITUDINAL_RADIUS_METERS ? firstGrid + grid : Double.POSITIVE_INFINITY;
                boolean coincident = sameReference(nativeChainage, gridChainage);
                double s;
                if (nativeChainage <= gridChainage || coincident) {
                    s = nativeChainage;
                    nativeRow++;
                    if (coincident) grid++;
                } else {
                    s = gridChainage;
                    grid++;
                }
                if (s < lo || s > hi || s - leftCut <= MINIMUM_REFERENCE_SEPARATION_METERS
                        || rightCut - s <= MINIMUM_REFERENCE_SEPARATION_METERS) continue;
                var center = interpolate(s);
                var a = interpolate(Math.max(leftCut, s - .1));
                var b = interpolate(Math.min(rightCut, s + .1));
                double dx = b.xMeters() - a.xMeters();
                double dy = b.yMeters() - a.yMeters();
                double norm = Math.hypot(dx, dy);
                for (double offset : LATERAL_OFFSETS_METERS) {
                    visit();
                    if (offset != 0 && norm <= 1e-9) continue;
                    var point = offset == 0 ? center
                            : new MetricPoint(center.xMeters() - offset * dy / norm, center.yMeters() + offset * dx / norm);
                    if (sameReference(s, reference) && point.equals(occurrence.initial())) continue;
                    if (authority.test(occurrence, point)) states.add(state(s, point, occurrence.initial()));
                }
            }
        }

        private boolean solve(Row[] rows, double[] previous, double[] next, double threshold) {
            previous[0] = 0;
            double thresholdSquared = threshold * threshold;
            for (int i = 1; i < rows.length; i++) {
                var left = rows[i - 1];
                var right = rows[i];
                boolean reachable = false;
                for (int r = 0; r < right.states().size(); r++) {
                    var b = right.states().get(r);
                    double best = Double.POSITIVE_INFINITY;
                    int predecessor = -1;
                    for (int l = 0; l < left.states().size(); l++) {
                        visit();
                        pairVisits++;
                        var a = left.states().get(l);
                        if (previous[l] >= best || b.chainage() <= a.chainage()
                                || a.point().equals(b.point())) continue;
                        if (edgeErrorSquared(a, b, thresholdSquared) <= thresholdSquared) {
                            best = previous[l];
                            predecessor = l;
                        }
                    }
                    right.predecessors()[r] = predecessor;
                    next[r] = best + b.movementSquared();
                    reachable |= predecessor >= 0;
                }
                if (!reachable) return false;
                double[] swap = previous;
                previous = next;
                next = swap;
            }
            return true;
        }

        private Result reconstruct(Row[] rows) {
            var retained = work.reserveOn(memory, "move-fit-result", 512L + 176L * rows.length);
            try {
                var assignments = new LinkedHashMap<ExistingWayNodeOccurrence, MetricPoint>();
                var reference = new Double[rows.length];
                var fitted = new State[rows.length];
                int state = 0; // Both boundary rows contain exactly one immutable state.
                for (int i = rows.length - 1; i >= 0; i--) {
                    visit();
                    fitted[i] = rows[i].states().get(state);
                    state = rows[i].predecessors()[state];
                }
                int changed = 0;
                double worstSquared = 0;
                for (int i = 0; i < rows.length; i++) {
                    visit();
                    assignments.put(occurrences.get(i).id(), fitted[i].point());
                    reference[i] = fitted[i].chainage();
                    if (!occurrences.get(i).initial().equals(fitted[i].point())) changed++;
                    if (i > 0) worstSquared = Math.max(worstSquared,
                            edgeErrorSquared(fitted[i - 1], fitted[i], Double.POSITIVE_INFINITY));
                }
                if (changed == 0) {
                    retained.close();
                    return result(Status.NO_FIT);
                }
                var fit = new Fit(Map.copyOf(assignments), List.of(reference), changed, Math.sqrt(worstSquared));
                return new Result(Status.FITTED, Optional.of(fit), statistics(bytes + retained.bytes()), retained);
            } catch (RuntimeException | Error failure) {
                retained.close();
                throw failure;
            }
        }

        private double edgeErrorSquared(State a, State b, double stopAbove) {
            double dx = b.point().xMeters() - a.point().xMeters();
            double dy = b.point().yMeters() - a.point().yMeters();
            double lengthSquared = dx * dx + dy * dy;
            double worst = 0;
            // Samples from a nearby return leg never enter this chord's native interval.
            for (int i = a.firstSample(); i < b.afterLastSample(); i++) {
                visit();
                sampleVisits++;
                var point = samples.get(i).point();
                double x = point.xMeters() - a.point().xMeters();
                double y = point.yMeters() - a.point().yMeters();
                double f = lengthSquared > 0 ? Math.max(0, Math.min(1, (x * dx + y * dy) / lengthSquared)) : 0;
                double ex = x - f * dx;
                double ey = y - f * dy;
                worst = Math.max(worst, ex * ex + ey * ey);
                if (worst > stopAbove) break;
            }
            return worst;
        }

        private State state(double s, MetricPoint point, MetricPoint initial) {
            double dx = point.xMeters() - initial.xMeters();
            double dy = point.yMeters() - initial.yMeters();
            return new State(s, point, firstRow(s, false), firstRow(s, true), dx * dx + dy * dy);
        }

        private MetricPoint interpolate(double s) {
            int right = firstRow(s, false);
            if (right == samples.size()) return samples.get(right - 1).point();
            if (right == 0 || chainage(right) == s) return samples.get(right).point();
            var a = samples.get(right - 1);
            var b = samples.get(right);
            double f = (s - a.referenceChainage()) / (b.referenceChainage() - a.referenceChainage());
            return new MetricPoint(a.point().xMeters() + f * (b.point().xMeters() - a.point().xMeters()),
                    a.point().yMeters() + f * (b.point().yMeters() - a.point().yMeters()));
        }

        private int firstRow(double s, boolean strictlyAfter) {
            int low = 0;
            int high = samples.size();
            while (low < high) {
                visit();
                int mid = (low + high) >>> 1;
                double value = chainage(mid);
                if (value < s || strictlyAfter && value == s) low = mid + 1;
                else high = mid;
            }
            return low;
        }

        private double chainage(int i) {
            return samples.get(i).referenceChainage();
        }

        private void visit() {
            if ((searchVisits++ & 127L) == 0) cancellation.checkpoint();
            work.visit(GeometryWorkContext.Kind.MOVE_FIT, 1);
        }

        private Result result(Status status) {
            return new Result(status, Optional.empty(), statistics(bytes), null);
        }

        private Statistics statistics(long workspaceBytes) {
            return new Statistics(work.visits() - initialVisits, pairVisits, sampleVisits, workspaceBytes,
                    System.nanoTime() - started);
        }
    }

    private static boolean sameReference(double a, double b) {
        return Math.abs(a - b) <= SAME_REFERENCE_TOLERANCE_METERS;
    }
}
