package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import java.util.List;
import java.util.Objects;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricRegion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceBudgets;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

/** Physically integrated costs for one sealed original graph, confined to its attempt worker. */
abstract class BExperimentalCostView {
    private final String model;
    private final SourceContinuitySnapshot.BoundReceipt source;
    private final List<InferenceProfile> profiles;
    private final EvidenceModelParameters parameters;
    private final MetricRegion region;
    private final SourceContinuitySnapshot.Budget budget;
    private final PairCursor preparedPairs;
    private final Thread worker = Thread.currentThread();
    private boolean nativeStarted;
    private long nativeTurnLookups;
    private long nativeTurnLimit;

    protected BExperimentalCostView(String model, SourceContinuitySnapshot.BoundReceipt source,
            List<InferenceProfile> profiles, EvidenceModelParameters parameters,
            SourceContinuitySnapshot.Budget budget, PackedFinalAdmission.Binding relation) {
        this.model = Objects.requireNonNull(model);
        this.source = Objects.requireNonNull(source);
        this.parameters = Objects.requireNonNull(parameters);
        this.budget = Objects.requireNonNull(budget);
        if (!source.belongsTo(budget.owner)) throw new IllegalArgumentException("Foreign source cost owner");
        budget.owner.reserve(128L + 16L * profiles.size());
        this.profiles = List.copyOf(profiles);
        region = source.source().evidence().decisionRegion();
        validate(profiles, parameters, region, budget.cancellation);
        var packed = Objects.requireNonNull(relation).require(budget, source, this.profiles, parameters, region, model);
        preparedPairs = budget.own(96L, () -> new PairCursor(packed));
    }

    /** One traversal, with compiled pair-cost access scoped to the current emitted edge. */
    final class PairCursor {
        private final PackedFinalAdmission relation;
        private boolean used;
        private boolean active;
        private int row;
        private int from;
        private int to;

        private PairCursor(PackedFinalAdmission relation) {
            this.relation = relation;
        }

        void visit(AttemptMemoryLedger.Owner destination, PackedFinalAdmission.Visitor consumer) {
            open();
            if (!nativeStarted || used || destination.isClosed() || !destination.sharesLedgerWith(budget.owner)) {
                throw new IllegalStateException("Inactive or foreign sealed pair cursor");
            }
            used = true;
            relation.forEach((r, a, b) -> {
                requireAlive();
                if (destination.isClosed()) throw new IllegalStateException("Closed cache owner");
                row = r;
                from = a;
                to = b;
                active = true;
                try {
                    consumer.accept(r, a, b);
                } finally {
                    active = false;
                }
            });
        }

        double pair(double heading) {
            budget.cancellation.checkpoint();
            requireAlive();
            if (!active) throw new IllegalStateException("No active sealed pair");
            // The admitted-tuple traversal already charges this compiled record access.
            return finiteCost(integratedPair(row, from, to, heading));
        }
    }

    final PairCursor preparedPairs() {
        open();
        return preparedPairs;
    }

    final void validate(List<InferenceProfile> requested, EvidenceModelParameters requestedParameters,
            MetricRegion requestedRegion, CancellationProbe cancellation) {
        cancellation.checkpoint();
        open();
        if (requestedParameters != parameters || requestedRegion != region || requested.size() != profiles.size()
                || source.rows().size() != requested.size()) {
            throw new IllegalArgumentException("Foreign sealed parameter, region or domain binding");
        }
        for (int row = 0; row < profiles.size(); row++) {
            cancellation.checkpoint();
            budget.step();
            var profile = requested.get(row);
            var bound = source.rows().get(row);
            var factual = source.source().profiles().get(row);
            if (profile != profiles.get(row) || profile.cells().size() != bound.states().size()
                    || profile.chainageMeters() != factual.chainageMeters() || !profile.anchor().equals(factual.anchor())
                    || !profile.normalUnit().equals(factual.normalUnit())) {
                throw new IllegalArgumentException("Foreign evaluated original row");
            }
            for (int i = 0; i < profile.cells().size(); i++) {
                cancellation.checkpoint();
                budget.step();
                var state = bound.states().get(i);
                var cell = profile.cells().get(i);
                double x = profile.anchor().xMeters() + profile.normalUnit().xMeters() * cell.offsetMeters();
                double y = profile.anchor().yMeters() + profile.normalUnit().yMeters() * cell.offsetMeters();
                if (state.originalIndex() != i || state.originalCell() != cell
                        || Double.doubleToRawLongBits(profile.unaryCost(i)) != state.unaryCostBits()
                        || Double.doubleToRawLongBits(profile.structuralGuideCost(i)) != state.guideCostBits()
                        || Double.doubleToRawLongBits(x) != Double.doubleToRawLongBits(state.point().xMeters())
                        || Double.doubleToRawLongBits(y) != Double.doubleToRawLongBits(state.point().yMeters())) {
                    throw new IllegalArgumentException("Changed original native cell, cost or coordinate");
                }
            }
        }
    }

    final List<InferenceProfile> profiles() {
        open();
        return profiles;
    }

    final String model() { return model; }

    final void chargePreparation(long work) {
        requireAlive();
        budget.charge(work);
    }

    final void requireAttemptOwner(AttemptMemoryLedger.Owner owner) {
        requireAlive();
        if (owner != budget.owner) throw new IllegalArgumentException("Foreign native attempt owner");
    }

    final void requireAlive() {
        if (worker != Thread.currentThread() || budget.owner.isClosed()) {
            throw new IllegalStateException("Sealed source cost owner is unavailable to this worker");
        }
        source.rows();
    }

    /** Uses the existing scored-work limit and bounds the exceptional alternative replay. */
    final void beginNativeEvaluation(TraceBudgets limits) {
        open();
        if (nativeStarted) throw new IllegalStateException("Sealed source costs already consumed");
        nativeStarted = true;
        long replay = Math.multiplyExact((long) Math.min(32, limits.maximumRawAlternatives()) + 1, profiles.size());
        nativeTurnLimit = Math.addExact(limits.maximumTransitions(), Math.addExact(1, replay));
    }

    final double unary(int row, int state) {
        open();
        double value = integratedUnary(row, state);
        if (Double.isNaN(value) || value < 0) throw new IllegalArgumentException("Invalid integrated unary");
        return value;
    }

    final double turn(int row, double firstHeading, double secondHeading) {
        budget.cancellation.checkpoint();
        requireAlive();
        if (!nativeStarted || nativeTurnLookups >= nativeTurnLimit) {
            throw new IllegalStateException("Sealed turn evaluation unavailable");
        }
        nativeTurnLookups++;
        return finiteCost(integratedTurn(row, firstHeading, secondHeading));
    }

    private static double finiteCost(double value) {
        if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("Invalid integrated pair or turn");
        return value;
    }

    private void open() {
        requireAlive();
        budget.step();
    }

    protected abstract double integratedUnary(int row, int state);
    protected abstract double integratedPair(int row, int first, int second, double worldHeading);
    protected abstract double integratedTurn(int row, double firstHeading, double secondHeading);
}
