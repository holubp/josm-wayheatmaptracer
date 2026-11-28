package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.SourceCoarsenedObservationHistory.BoundHistory;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.SourceCoarsenedObservationHistory.Context;

/** The conditional objective and hard admission over the complete, original state indexing. */
final class SourceCoarsenedLocalizationCostView {
    private record Edge(int row, int from, int to) implements PackedFinalAdmission.Edge {
        @Override public boolean authorized() { return true; }
    }

    static final class NoViableGraph extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        NoViableGraph() { super("Selected cohort has no hard-authorized complete original path"); }
    }

    static final class PreparationWork {
        long originalStates;
        long entered;
        long hardAdmitted;
    }

    static BExperimentalCostView prepare(Context context, BoundHistory history, CoarsenedLocalizationFactors factors,
            List<InferenceProfile> evaluated, String role, SourceContinuitySnapshot.Budget budget,
            PreparationWork work) {
        factors.requireBound(context, history, budget);
        var source = context.scope.source();
        var boundRows = context.bound.rows();
        var owner = budget.owner;
        int n = boundRows.size();
        int[] widths = budget.own(AttemptMemoryLedger.arrayBytes(n, Integer.BYTES), () -> new int[n]);
        List<List<Integer>> hull = budget.own(ProbabilisticInference.listBytes(n), () -> new ArrayList<>(n));
        boolean constant = factors.dispatch() == CoarsenedLocalizationFactors.Dispatch.CONSTANT_E2;
        for (int row = 0; row < n; row++) {
            budget.step();
            int width = boundRows.get(row).states().size();
            widths[row] = width;
            var profile = source.profiles().get(row);
            var groups = factors.groups(row);
            var exact = profile.exactAnchorOffsetMeters();
            if (groups.isEmpty() && exact.isEmpty()) throw new NoViableGraph();
            double low = Double.POSITIVE_INFINITY;
            double high = Double.NEGATIVE_INFINITY;
            for (var group : groups) {
                budget.step();
                low = Math.min(low, constant ? group.raw().minimum() : group.minimum());
                high = Math.max(high, constant ? group.raw().maximum() : group.maximum());
            }
            List<Integer> indices = budget.own(ProbabilisticInference.listBytes(width),
                () -> new ArrayList<Integer>(width));
            for (var state : boundRows.get(row).states()) {
                budget.step();
                var cell = state.originalCell();
                double offset = cell.offsetMeters();
                boolean allowed = exact.isPresent()
                    ? widths[row] == 1 && cell.exactAnchor() && offset == exact.getAsDouble()
                    : offset >= low && offset <= high && offset >= profile.minimumOffsetMeters()
                        && offset <= profile.maximumOffsetMeters();
                if (allowed) {
                    int index = state.originalIndex();
                    indices.add(index);
                }
            }
            if (indices.isEmpty()) throw new NoViableGraph();
            hull.add(indices);
        }

        long candidateCount = 0;
        for (int row = 0; row + 1 < n; row++) {
            budget.step();
            candidateCount = Math.addExact(candidateCount, (long) hull.get(row).size() * hull.get(row + 1).size());
        }
        int capacity = Math.toIntExact(candidateCount);
        List<CoarsenedFamilyTransitionRelation.PairAdmission> admitted = budget.own(
            ProbabilisticInference.listBytes(capacity), () -> new ArrayList<>(capacity));
        for (int row = 0; row + 1 < n; row++) {
            var a = source.profiles().get(row).anchor();
            var z = source.profiles().get(row + 1).anchor();
            for (int from : hull.get(row)) {
                for (int to : hull.get(row + 1)) {
                    budget.step();
                    var p = boundRows.get(row).states().get(from).point();
                    var q = boundRows.get(row + 1).states().get(to).point();
                    double progress = (q.xMeters() - p.xMeters()) * (z.xMeters() - a.xMeters())
                        + (q.yMeters() - p.yMeters()) * (z.yMeters() - a.yMeters());
                    if (progress > 0) {
                        admitted.add(CoarsenedFamilyTransitionRelation.inspect(context, history, row, from, to, budget, work));
                    }
                }
            }
        }
        var relation = CoarsenedFamilyTransitionRelation.bind(context, history, hull, admitted, budget);
        var domains = relation.domains(context, budget);
        var pairs = relation.pairs(context, budget);
        if (pairs.isEmpty() || domains.stream().anyMatch(List::isEmpty)) throw new NoViableGraph();

        double[][] unary = budget.own(AttemptMemoryLedger.referenceArrayBytes(n), () -> new double[n][]);
        double[][] pair = budget.own(AttemptMemoryLedger.referenceArrayBytes(n - 1), () -> new double[n - 1][]);
        for (int row = 0; row < n; row++) {
            budget.step();
            int width = widths[row];
            unary[row] = budget.own(AttemptMemoryLedger.arrayBytes(width, Double.BYTES), () -> new double[width]);
            // A state outside the viable original graph contributes no probability.
            budget.charge(width);
            Arrays.fill(unary[row], Double.POSITIVE_INFINITY);
            if (row + 1 < n) {
                int count = Math.multiplyExact(width, widths[row + 1]);
                pair[row] = budget.own(AttemptMemoryLedger.arrayBytes(count, Double.BYTES), () -> new double[count]);
            }
            for (int state : domains.get(row)) {
                budget.step();
                unary[row][state] = factors.unary(row, boundRows.get(row).states().get(state).originalCell().offsetMeters());
            }
        }
        List<Edge> finalEdges = budget.own(ProbabilisticInference.listBytes(pairs.size()),
            () -> new ArrayList<>(pairs.size()));
        for (var original : pairs) {
            budget.step();
            int row = original.row();
            int from = original.from();
            int to = original.to();
            var a = boundRows.get(row).states().get(from).point();
            var z = boundRows.get(row + 1).states().get(to).point();
            double heading = Math.atan2(z.yMeters() - a.yMeters(), z.xMeters() - a.xMeters());
            pair[row][from * widths[row + 1] + to] = factors.pair(row, heading);
            finalEdges.add(budget.own(AttemptMemoryLedger.objectBytes(12), () -> new Edge(row, from, to)));
        }
        var packed = PackedFinalAdmission.build(widths, finalEdges, budget, new PackedFinalAdmission.Progress());
        String model = CoarsenedLocalizationFactors.MODEL + "/" + role + "/" + packed.digest();
        var parameters = context.produced.footprints().parameters();
        var binding = packed.bind(context.bound, evaluated, parameters, model);
        return budget.own(AttemptMemoryLedger.objectBytes(96),
            () -> new BExperimentalCostView(model, context.bound, evaluated, parameters, budget, binding) {
                @Override protected double integratedUnary(int row, int state) {
                    return unary[row][state];
                }

                @Override protected double integratedPair(int row, int from, int to, double heading) {
                    return pair[row][from * widths[row + 1] + to];
                }

                @Override protected double integratedTurn(int row, double first, double second) {
                    return factors.nativeTurn(row, EnsembleLocalizationFactors.wrap(second - first));
                }
            });
    }

    private SourceCoarsenedLocalizationCostView() { }
}
