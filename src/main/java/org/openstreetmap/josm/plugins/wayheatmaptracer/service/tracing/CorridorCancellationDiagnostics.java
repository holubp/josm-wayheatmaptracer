package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing;

import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesisSet;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.ScalarReplayFingerprint;

/** Bounded cancellation-only transport; contains no routes, assignments, arrays or source fields. */
public final class CorridorCancellationDiagnostics {
    private final TraceHypothesisSet.Status engineOutcome;
    private final long evaluatedStates,evaluatedTransitions;
    private final int retainedRawHypotheses;
    private final TraceWorkUsage usage;
    private final CorridorExecutionReceipt receipt;
    private final boolean finalization;

    private CorridorCancellationDiagnostics(TraceHypothesisSet engine, TraceWorkUsage usage,
            CorridorExecutionReceipt receipt, boolean finalization) {
        this.receipt = receipt;
        this.usage = usage;
        this.finalization = finalization;
        if ((!finalization && engine.status() != TraceHypothesisSet.Status.CANCELLED)
                || !receipt.resultHash().equals(ScalarReplayFingerprint.sha256(engine))
                || engine.evaluatedStates() != receipt.totals().unaryEvaluations()
                || engine.evaluatedTransitions() != receipt.totals().attemptedTransitions()
                || usage.pairVisits() != receipt.totals().pairVisits()
                || usage.transitions() != engine.evaluatedTransitions()) {
            throw new IllegalArgumentException("Cancellation engine receipt binding differs");
        }
        engineOutcome = engine.status();
        evaluatedStates = engine.evaluatedStates();
        evaluatedTransitions = engine.evaluatedTransitions();
        retainedRawHypotheses = engine.hypotheses().size();
    }

    static CorridorCancellationDiagnostics from(CorridorFinalizationCancelledException cancelled) {
        return new CorridorCancellationDiagnostics(cancelled.engineResult(), cancelled.usage(), cancelled.receipt(), true);
    }

    static CorridorCancellationDiagnostics fromInference(TraceEngineRun engine) {
        return new CorridorCancellationDiagnostics(engine.result(), engine.usage(), engine.corridorReceipt().orElseThrow(), false);
    }

    public boolean finalization() { return finalization; }
    public String phase() { return finalization ? "FINALIZATION" : receipt.phase().name(); }
    public String cause() { return finalization ? "CANCELLED_DURING_NATIVE_FINALIZATION" : "CANCELLED_DURING_NATIVE_INFERENCE"; }
    public String overallOutcome() { return finalization ? "CANCELLED_AT_FINALIZATION" : "CANCELLED_AT_INFERENCE"; }
    public String finalGeometryAvailability(){return "UNAVAILABLE";}
    public String assignmentsAvailability(){return "UNAVAILABLE";}
    public String planAvailability(){return "UNAVAILABLE";}
    public TraceHypothesisSet.Status engineOutcome(){return engineOutcome;}
    public long evaluatedStates(){return evaluatedStates;} public long evaluatedTransitions(){return evaluatedTransitions;}
    public int retainedRawHypotheses(){return retainedRawHypotheses;} public TraceWorkUsage usage(){return usage;}
    public CorridorExecutionReceipt receipt(){return receipt;}
    public boolean matchesSource(String snapshotId,String settingsHash,String networkHash){
        return receipt.networkSnapshotId().equals(snapshotId)&&receipt.settingsHash().equals(settingsHash)&&receipt.networkHash().equals(networkHash);
    }
}
