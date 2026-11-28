package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceBudgets;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.BoundedCoarsenedProposalPolicy.Derivation;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.BoundedCoarsenedProposalPolicy.Input;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.SourceCoarsenedObservationHistory.*;

/** Selects a current source-owned cohort, then prepares exactly its original hard graph. */
final class SourceBalancedB {
    enum Role {
        BALANCED("FIRST_RETAINED_COMPLETE_ONE_TO_ONE_COHORT_V1"),
        FIXED_PORT_SPARSE("FIRST_RETAINED_COMPLETE_JOINT_PARENT_V1");

        final String identity;
        Role(String identity) { this.identity = identity; }
    }

    record Prepared(Role role, BExperimentalCostView costs, List<InferenceProfile> evaluated,
            long originalStates, long preparationPairs, TraceBudgets nativeBudgets) { }

    static boolean supports(TraceBudgets request) {
        var limits = TraceBudgets.defaults();
        return request.maximumStatesPerProfile() <= limits.maximumStatesPerProfile()
            && request.maximumPairVisits() <= limits.maximumPairVisits()
            && request.maximumTransitions() <= limits.maximumTransitions()
            && request.maximumRawAlternatives() <= limits.maximumRawAlternatives()
            && request.maximumDistinctAlternatives() <= limits.maximumDistinctAlternatives();
    }

    /** Empty means the original source remains suitable for the historical entry. */
    static Optional<Prepared> prepare(SourceBandFootprints.Produced produced, Role role,
            EvidenceModelParameters parameters, TraceBudgets request, SourceContinuitySnapshot.Budget preparation,
            SourceCoarsenedLocalizationCostView.PreparationWork work) {
        var profiles = produced.source().profiles();
        var source = produced.source().snapshot();
        if (parameters != produced.footprints().parameters()) throw new IllegalArgumentException("Foreign source parameters");
        if (source.originalStatePolicy() != ProbabilisticStateBuilder.OriginalStatePolicy.EXPERIMENTAL_AXIS_ZERO_REQUIRED_V1
                || !parameters.equals(EvidenceModelParameters.defaults()) || !supports(request)
                || !participating(produced, role, preparation)) return Optional.empty();
        int count = profiles.size();
        var originals = preparation.own(ProbabilisticInference.listBytes(count),
            () -> new ArrayList<ProbabilisticStateBuilder.OriginalDomain>(count));
        var lattices = preparation.own(ProbabilisticInference.listBytes(count),
            () -> new ArrayList<ProbabilisticStateLattice>(count));
        var evaluated = preparation.own(ProbabilisticInference.listBytes(count),
            () -> new ArrayList<InferenceProfile>(count));
        var builder = new ProbabilisticStateBuilder();
        var observer = new ProbabilisticObservationModel();
        long cells = 0;
        long slots = 0;
        int previous = 0;
        for (int row = 0; row < count; row++) {
            preparation.step();
            var original = builder.buildOriginalDomain(source, row, request.maximumStatesPerProfile(),
                preparation.cancellation, preparation.owner);
            var lattice = original.lattice();
            int width = lattice.cells().size();
            cells = Math.addExact(cells, width);
            work.originalStates = cells;
            slots = Math.addExact(slots, (long) previous * width);
            previous = width;
            if (slots > request.maximumPairVisits() / 2) return Optional.empty();
            originals.add(original);
            lattices.add(lattice);
            preparation.charge(width);
            evaluated.add(observer.evaluate(profiles.get(row), lattice, parameters, true, preparation.owner));
        }

        var bound = source.bind(originals, lattices, evaluated, preparation);
        var context = bind(produced, originals, evaluated, bound, preparation);
        QueryManifest manifest;
        try {
            manifest = freezeQueries(context, preparation, role == Role.BALANCED);
        } catch (UnprovedChart unsupported) {
            return Optional.empty();
        }
        var facts = measureProducerFacts(context, manifest, preparation);
        var input = facts.input(preparation);
        var analysis = SourceBoundedCoarsenedProposals.analyze(facts,
            BoundedCoarsenedProposalPolicy.CHARACTERIZATION, preparation);
        var description = analysis.description();
        if (role == Role.BALANCED && (!description.closureComplete() || !description.unresolved().isEmpty())) {
            return Optional.empty();
        }
        var positive = role == Role.BALANCED ? positiveEdges(input, preparation) : Map.<EventEdge, FactStatus>of();
        for (var token : analysis.handles()) {
            preparation.step();
            var proposed = analysis.checked(token, preparation).derivation();
            boolean eligible = role == Role.BALANCED
                ? oneToOne(proposed, input, positive, preparation)
                : fixedPortSparse(proposed, input, preparation);
            if (!eligible) continue;

            var boundHistory = bindBounded(context, manifest, analysis, token, preparation).history(context, preparation);
            var factors = CoarsenedLocalizationFactors.fromSource(context, boundHistory, preparation);
            var expected = role == Role.BALANCED ? CoarsenedLocalizationFactors.Dispatch.CONSTANT_E2
                : CoarsenedLocalizationFactors.Dispatch.COARSENED;
            if (factors.dispatch() != expected) throw new IllegalStateException("Selected cohort changed its sealed model");
            var costs = SourceCoarsenedLocalizationCostView.prepare(context, boundHistory, factors,
                evaluated, role.identity, preparation, work);
            var nativeBudgets = new TraceBudgets(request.maximumStatesPerProfile(),
                request.maximumPairVisits() - slots, request.maximumTransitions(), request.maximumRawAlternatives(),
                request.maximumDistinctAlternatives());
            long originalStates = cells;
            long preparationPairs = slots;
            return Optional.of(preparation.own(AttemptMemoryLedger.objectBytes(48),
                () -> new Prepared(role, costs, evaluated, originalStates, preparationPairs, nativeBudgets)));
        }
        return Optional.empty();
    }

    private static boolean participating(SourceBandFootprints.Produced produced, Role role,
            SourceContinuitySnapshot.Budget preparation) {
        var rows = produced.source().profiles();
        if (rows.size() < 2) return false;
        int k = rows.get(0).modes().size();
        if (role == Role.BALANCED && (k < 2 || k > 8)) return false;
        boolean mergedEvidencePossible = false;
        for (int row = 0; row < rows.size(); row++) {
            preparation.step();
            var profile = rows.get(row);
            boolean fixed = role == Role.FIXED_PORT_SPARSE && (row == 0 || row == rows.size() - 1);
            if (profile.exactAnchorOffsetMeters().isPresent() != fixed || !profile.censoredModes().isEmpty()
                    || profile.modes().isEmpty() || (role == Role.BALANCED && profile.modes().size() != k)) {
                return false;
            }
            if (profile.modes().size() != k) mergedEvidencePossible = true;
            for (int rank = 0; rank < profile.modes().size(); rank++) {
                preparation.step();
                var ref = new SourceContinuitySnapshot.SourceBandRef(row, rank);
                if (profile.modes().get(rank).groupedParent()
                        || produced.footprints().status(ref) != SourceBandFootprints.Status.MEASURED) return false;
            }
        }
        return role == Role.BALANCED || mergedEvidencePossible;
    }

    private static Map<EventEdge, FactStatus> positiveEdges(Input input, SourceContinuitySnapshot.Budget preparation) {
        var edges = preparation.own(64L + 192L * input.links().size(), HashMap<EventEdge, FactStatus>::new);
        for (var link : input.links()) {
            preparation.step();
            if (link.status() == FactStatus.SUPPORTED && link.to().row() == link.from().row() + 1) {
                edges.put(new EventEdge(link.from(), link.to(), false), link.status());
            }
        }
        return edges;
    }

    private static boolean completeParent(Derivation d) {
        var h = d.history();
        return h.complete() && h.componentCount() >= 2 && h.componentCount() <= 8
            && d.elementaryRank() == -1 && d.parentEnsembleEligible() && h == d.parentHistory()
            && h.reference() == d.parentReference();
    }

    private static boolean oneToOne(Derivation d, Input input, Map<EventEdge, FactStatus> positive,
            SourceContinuitySnapshot.Budget preparation) {
        var history = d.history();
        var reference = history.reference();
        int k = history.componentCount();
        int n = input.rows().size();
        if (!completeParent(d) || !input.fixedPorts().isEmpty() || !d.gapChoices().isEmpty()
                || history.assignments().size() != n || reference.firstRow() != 0 || reference.lastRow() != n - 1
                || reference.witnesses().size() != k || d.boundaryChoices().size() != n - 1) return false;
        for (int row = 0; row < n; row++) {
            preparation.step();
            if (row > 0 && !d.boundaryChoices().get(row - 1).equals("ordinary:" + (row - 1))) return false;
            var bands = input.rows().get(row);
            var assignments = history.assignments().get(row);
            if (bands.size() != k || assignments.size() != k) return false;
            for (int rank = 0; rank < k; rank++) {
                preparation.step();
                var band = bands.get(rank);
                var assignment = assignments.get(rank);
                if (!band.observedComplete() || !assignment.ref().equals(band.ref())
                        || !assignment.components().equals(Set.of(rank))) return false;
                if (row == 0 && !reference.witnesses().get(rank).equals(band.ref())) return false;
                if (row > 0) {
                    var edge = new EventEdge(input.rows().get(row - 1).get(rank).ref(), band.ref(), false);
                    if (positive.get(edge) != FactStatus.SUPPORTED) return false;
                }
            }
        }
        return true;
    }

    private static boolean fixedPortSparse(Derivation d, Input input, SourceContinuitySnapshot.Budget preparation) {
        if (!completeParent(d) || !input.fixedPorts().equals(Set.of(0, input.rows().size() - 1))) return false;
        boolean shared = false;
        for (var row : d.history().assignments()) {
            preparation.step();
            for (var assignment : row) {
                preparation.step();
                if (assignment.components().size() > 1) shared = true;
            }
        }
        return shared;
    }

    private SourceBalancedB() { }
}
