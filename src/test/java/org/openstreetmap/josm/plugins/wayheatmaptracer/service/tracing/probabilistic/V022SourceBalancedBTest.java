package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceBudgets;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

class V022SourceBalancedBTest {
    @Test void unrotatedBalancedOriginalGraphSolvesOnceUnderOrdinaryPreparation() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var cancel = CancellationProbe.NONE;
            var geometry = EnsembleSourceRecipes.geometry("Resolved3");
            var raster = EnsembleSourceRecipes.render(geometry, cancel, owner);
            var evidence = raster.evidence();
            var parameters = EvidenceModelParameters.defaults();
            var budget = new SourceContinuitySnapshot.Budget(cancel, owner);
            var factory = new ProbabilisticProfileFactory();
            var produced = factory.createWithMeasuredFootprints(geometry.source(),
                factory.profileChainage(geometry.source(), geometry.step()), 25, false, evidence,
                evidence.fields().get("scalar"), parameters, budget,
                ProbabilisticStateBuilder.OriginalStatePolicy.EXPERIMENTAL_AXIS_ZERO_REQUIRED_V1);
            var prepared = SourceBalancedB.prepare(produced, SourceBalancedB.Role.BALANCED, parameters,
                TraceBudgets.defaults(), budget).orElseThrow();
            assertEquals(7315, prepared.originalStates());
            assertEquals(685900, prepared.preparationPairs());
            var inference = new ProbabilisticInference().solveSealedCosts(prepared.evaluated(), parameters,
                prepared.nativeBudgets(), evidence.decisionRegion(), cancel, owner, prepared.costs(),
                ProbabilisticInference.WorkProgress.NONE);
            assertEquals(ProbabilisticInferenceResult.Status.COMPLETE, inference.status(), inference.explanation());
            assertEquals(0.4867891810309097, inference.mapPath().orElseThrow().energy());
            assertEquals(-34.21467309045839, inference.logPartition());
            assertEquals(685900, inference.evaluatedPairVisits());
            assertEquals(3480361, inference.evaluatedTransitions());
            assertEquals(32, inference.rawPaths().size());
            assertTrue(budget.consumed() <= budget.limit());
        }
        assertEquals(0, ledger.currentBytes());
    }
}
