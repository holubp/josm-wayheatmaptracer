package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceBudgets;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

class V022SourceBalancedBTest {
    @Test void unrotatedBalancedOriginalGraphSolvesOnceUnderOrdinaryPreparation() throws Exception {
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
            var progress = new SourceCoarsenedLocalizationCostView.PreparationWork();
            var prepared = SourceBalancedB.prepare(produced, SourceBalancedB.Role.BALANCED, parameters,
                TraceBudgets.defaults(), budget, progress).orElseThrow();
            assertEquals(7315, prepared.originalStates());
            assertEquals(685900, prepared.preparationPairs());
            assertEquals(21964, progress.entered);
            assertEquals(21964, progress.hardAdmitted);
            var inference = new ProbabilisticInference().solveSealedCosts(prepared.evaluated(), parameters,
                prepared.nativeBudgets(), evidence.decisionRegion(), cancel, owner, prepared.costs(),
                ProbabilisticInference.WorkProgress.NONE);
            assertEquals(ProbabilisticInferenceResult.Status.COMPLETE, inference.status(), inference.explanation());
            assertEquals(0.4867891810309097, inference.mapPath().orElseThrow().energy());
            assertEquals(-34.21467309045839, inference.logPartition());
            assertEquals(685900, inference.evaluatedPairVisits());
            assertEquals(3480361, inference.evaluatedTransitions());
            assertEquals(32, inference.rawPaths().size());
            StringBuilder raw = new StringBuilder("path,row,originalIndex,xMeters,yMeters,energy,logMeasure,conditionalMass\n");
            for (int index = 0; index < inference.rawPaths().size(); index++) {
                var path = inference.rawPaths().get(index);
                int[] states = path.stateIndices();
                for (int row = 0; row < states.length; row++) {
                    var point = path.points().get(row);
                    raw.append(index).append(',').append(row).append(',').append(states[row]).append(',')
                        .append(point.xMeters()).append(',').append(point.yMeters()).append(',')
                        .append(path.energy()).append(',').append(path.logBaseMeasure()).append(',')
                        .append(path.conditionalPosteriorMass()).append('\n');
                }
            }
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.toString().getBytes(StandardCharsets.US_ASCII));
            assertEquals("04f076f34401591a6b7723b5e0886545df69253b3870b12cc426bce251010f21",
                HexFormat.of().formatHex(digest));
            assertTrue(budget.consumed() <= budget.limit());
        }
        assertEquals(0, ledger.currentBytes());
    }
}
