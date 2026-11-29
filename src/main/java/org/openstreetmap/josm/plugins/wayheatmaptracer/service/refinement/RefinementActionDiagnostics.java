package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import java.util.Objects;
import java.util.OptionalInt;
import java.util.UUID;
import jakarta.json.Json;
import jakarta.json.JsonObjectBuilder;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15Artifact;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.Candidate;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.OperationTicket;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.StageId;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls;

/** EDT-owned facts for one accepted click, including work that never obtained a lineage ticket. */
final class RefinementActionDiagnostics {
    static final String ARTIFACT = "latest-refinement-action.json";
    static final long RETAINED_BYTES = 4096;

    enum Phase { SOURCE_VALIDATION, BOOTSTRAP, PARENT_BINDING, PREPARATION }

    record Choice(StageId stage, String choice, String nativeId, String identityHash) {
        static Choice original(String choice,String nativeId) {
            return new Choice(null,boundedId(choice),boundedId(nativeId),null);
        }

        static Choice from(StageId stage, Candidate candidate, String identityHash) {
            return new Choice(stage, boundedId(candidate.id().value()), boundedId(candidate.nativeCandidateId()), identityHash);
        }

        private static String boundedId(String value) {
            return value.length() <= 160 && value.matches("[A-Za-z0-9_.-]+") ? value : null;
        }

        JsonObjectBuilder json() {
            var value = Json.createObjectBuilder();
            nullable(value, "stage", stage == null ? null : stage.value().toString());
            nullable(value, "choice", choice);
            nullable(value, "nativeId", nativeId);
            nullable(value, "identityHash", identityHash);
            return value;
        }
    }

    private final UUID id = UUID.randomUUID();
    private final long started = System.nanoTime();
    private final TrackerMode engine;
    private final RefinementControls.Strength strength;
    private final AlignmentMode mode;
    private final String sourceKind;
    private final String sourceHash;
    private final Choice displayed;
    private Choice parent;
    private Long sequence;
    private String phase = Phase.SOURCE_VALIDATION.name();
    private String cause = "RUNNING";
    private String publication;
    private Long finished;
    private OptionalInt calls = OptionalInt.of(0);
    private boolean engineEntered;
    private boolean sentToWorker;
    private ParentTraceReference.EnvelopeRefusal envelopeRefusal;
    private RefinementAttemptDiagnostics.FailureFacts failure;

    RefinementActionDiagnostics(TrackerMode engine, RefinementControls.Strength strength,
            AlignmentMode mode, String sourceKind, String sourceHash, Choice displayed) {
        this.engine = engine;
        this.strength = strength;
        this.mode = Objects.requireNonNull(mode);
        this.sourceKind = Objects.requireNonNull(sourceKind);
        this.sourceHash = sourceHash;
        this.displayed = displayed;
    }

    UUID id() { return id; }
    String sourceHash() { return sourceHash; }
    Choice parent() { return parent; }
    Choice displayed() { return displayed; }
    void phase(Phase next) { phase = next.name(); }
    void parent(Choice value) { parent = value; }

    void ticket(OperationTicket ticket) {
        sequence = ticket.sequence();
    }

    void sentToWorker() {
        sentToWorker = true;
    }

    void earlyFailure(RuntimeException error, boolean stale, boolean cancelled) {
        if (finished != null) return;
        failure = RefinementAttemptDiagnostics.FailureFacts.capture(error);
        if (error instanceof ParentTraceReference.OutsideEditEnvelope outside) envelopeRefusal = outside.refusal();
        cause = stale ? "STALE" : cancelled || failure.kind() == RefinementAttemptDiagnostics.FailureKind.CANCELLED
            ? "CANCELLED" : envelopeRefusal != null ? "PARENT_OUTSIDE_EDIT_ENVELOPE"
            : failure.resourceLimited() ? "RESOURCE_LIMIT" : failure.refusalReason().isPresent()
            ? "SESSION_REFUSAL" : failure.kind() == RefinementAttemptDiagnostics.FailureKind.EXECUTOR_REJECTED
            ? "EXECUTOR_REJECTED" : "FAILED";
        finished = System.nanoTime();
    }

    void settle(RefinementAttemptDiagnostics.Phase completedPhase, RefinementAttemptDiagnostics.Publication completedPublication,
            RefinementAttemptDiagnostics.Cause completedCause, boolean entered, OptionalInt nativeCalls) {
        if (finished != null) return;
        phase = completedPhase.name();
        publication = completedPublication.name();
        cause = completedCause.name();
        engineEntered = entered;
        calls = entered ? nativeCalls : OptionalInt.of(0);
        finished = System.nanoTime();
    }

    Format15Artifact artifact(boolean cancelling, boolean entered, Format15Artifact parentGeometry) {
        var terminalCause = cancelling && finished == null ? "CANCELLED" : cause;
        var value = Json.createObjectBuilder().add("schema", 1).add("attempt", id.toString())
            .add("operation", strength == null ? "REFINE" : "SMOOTH")
            .add("geometryMode", mode.name()).add("sourceKind", sourceKind)
            .add("phase", phase).add("cause", terminalCause)
            .add("elapsedWallNanoseconds", Math.max(0, (finished == null ? System.nanoTime() : finished) - started));
        nullable(value, "requestedEngine", engine == null ? null : engine.name());
        nullable(value, "strength", strength == null ? null : strength.name());
        nullable(value, "sourceHash", sourceHash);
        nullable(value, "publication", publication);
        if (sequence == null) value.addNull("operationSequence"); else value.add("operationSequence", sequence);
        if (displayed == null) value.addNull("displayed"); else value.add("displayed", displayed.json());
        if (parent == null) value.addNull("parent"); else value.add("parent", parent.json());
        if (parentGeometry == null) value.addNull("parentGeometry");
        else value.add("parentGeometry", Json.createObjectBuilder().add("artifact", parentGeometry.name()).add("sha256", parentGeometry.sha256()));
        if (finished == null && sentToWorker || calls.isEmpty()) value.addNull("nativeCalls");
        else value.add("nativeCalls", calls.getAsInt());
        if (finished == null && sentToWorker && !entered) value.addNull("nativeEngineEntered");
        else value.add("nativeEngineEntered", entered || engineEntered);
        if (envelopeRefusal == null) value.addNull("parentEnvelopeRefusal");
        else value.add("parentEnvelopeRefusal", Json.createObjectBuilder()
            .add("firstOffendingEdgeIndex", envelopeRefusal.firstOffendingEdgeIndex())
            .add("pointCount", envelopeRefusal.pointCount())
            .add("coordinateRole", "after-original-immovable-anchor-canonicalization")
            .add("firstXMeters", envelopeRefusal.first().xMeters()).add("firstYMeters", envelopeRefusal.first().yMeters())
            .add("lastXMeters", envelopeRefusal.last().xMeters()).add("lastYMeters", envelopeRefusal.last().yMeters()));
        String json = value.build().toString();
        if (failure != null) json = json.substring(0, json.length() - 1) + failure.jsonMembers() + "}";
        return Format15Artifact.text(ARTIFACT, json + "\n");
    }

    private static void nullable(JsonObjectBuilder value, String key, String content) {
        if (content == null) value.addNull(key); else value.add(key, content);
    }
}
