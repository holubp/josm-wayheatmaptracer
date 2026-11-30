package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.NetworkSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceRequest;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.Candidate;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.OperationTicket;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.Stage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.StageId;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;

/** Exact invocation parent and the factual before-graph available to its result mode. */
public final class RefinementOperationBinding {
    private final RefinementRootAuthority root;
    private final RefinementRootAuthority editAuthority;
    private final OperationTicket ticket;
    private final TraceRequest targetRequest;
    private final Candidate parent;
    private final Candidate referenceParent;
    private final Stage referenceStage;
    private final Stage parentStage;
    private final AlignmentMode sourceMode;
    private final NetworkSnapshotCapture.CapturedSnapshot receipt;
    private final StageAuthority publicationAuthority;

    /** Live target authority shared by this branch's stages, without retaining earlier choices or workers. */
    public static final class StageAuthority {
        private final RefinementRootAuthority edit;
        private final NetworkSnapshotCapture.CapturedSnapshot receipt;
        private final LiveBPreviewService.PreciseRefinementClosure closure;
        private final Map<Object, Long> charges;
        private final long retainedBytes;

        private StageAuthority(RefinementRootAuthority edit, NetworkSnapshotCapture.CapturedSnapshot receipt,
                LiveBPreviewService.PreciseRefinementClosure closure,
                IdentityHashMap<Object, Long> targetCharges, long targetBytes, long indexBytes) {
            this.edit = edit;
            this.receipt = receipt;
            this.closure = closure;
            targetCharges.put(closure, Math.max(0, closure.retainedBytes() - targetBytes));
            long sharedIndexBytes = indexBytes - Math.max(0, targetBytes - closure.retainedBytes());
            targetCharges.put(this, sharedIndexBytes);
            charges = Collections.unmodifiableMap(targetCharges);
            retainedBytes = Math.addExact(closure.retainedBytes(), indexBytes);
        }

        public RefinementRootAuthority edit() { return edit; }
        public NetworkSnapshotCapture.CapturedSnapshot receipt() { return receipt; }
        Map<Object, Long> charges() { return charges; }
        long closureBytes() { return closure.retainedBytes(); }
        long retainedBytes() { return retainedBytes; }
        void retainInto(AttemptMemoryLedger.Owner owner) {
            owner.retainIfAbsent(closure);
            owner.retainIfAbsent(this);
        }

        void requireCurrent(DataSet dataSet, Runnable sourceCurrent) {
            closure.requireCurrent(dataSet, sourceCurrent);
        }
    }

    private RefinementOperationBinding(RefinementRootAuthority root, RefinementRootAuthority editAuthority,
            OperationTicket ticket, Stage parentStage, Candidate parent, AlignmentMode sourceMode,
            NetworkSnapshotCapture.CapturedSnapshot receipt, StageAuthority publicationAuthority) {
        this(root, editAuthority, ticket, parentStage, parent, parentStage, parent, sourceMode, receipt, publicationAuthority);
    }

    private RefinementOperationBinding(RefinementRootAuthority root, RefinementRootAuthority editAuthority,
            OperationTicket ticket, Stage parentStage, Candidate parent, Stage referenceStage, Candidate referenceParent,
            AlignmentMode sourceMode, NetworkSnapshotCapture.CapturedSnapshot receipt, StageAuthority publicationAuthority) {
        this.root = Objects.requireNonNull(root);
        this.editAuthority = Objects.requireNonNull(editAuthority);
        this.ticket = Objects.requireNonNull(ticket);
        this.parent = Objects.requireNonNull(parent);
        this.parentStage = Objects.requireNonNull(parentStage);
        this.referenceStage = Objects.requireNonNull(referenceStage);
        this.referenceParent = Objects.requireNonNull(referenceParent);
        this.sourceMode = Objects.requireNonNull(sourceMode);
        this.receipt = Objects.requireNonNull(receipt);
        this.publicationAuthority = publicationAuthority;
        if (receipt.snapshot() != editAuthority.network() || ticket.mode() != editAuthority.request().geometryMode()) {
            throw new IllegalArgumentException("Refinement binding requires its exact target authority and receipt");
        }
        var template = editAuthority.request();
        targetRequest = new TraceRequest(template.selectedWayKey(), template.selectedRange(), ticket.engine(),
            template.geometryMode(), template.permissions(), template.budgets(), template.evidenceSnapshotId(),
            template.evidenceContentHash(), template.networkSnapshotId(), template.networkContentHash(), template.settingsHash(),
            template.parameterHash(), template.samplerId(), template.configuredSampleStepMeters(), template.profileChainage(),
            template.evidenceResolution(), Optional.empty(), template.disconnectionSource());
    }

    public static RefinementOperationBinding ordinary(RefinementRootAuthority root,
            NetworkSnapshotCapture.CapturedSnapshot receipt, Stage stage, OperationTicket ticket) {
        return new RefinementOperationBinding(root, root, ticket, stage, selected(stage, ticket),
            root.request().geometryMode(), receipt, null);
    }

    public static RefinementOperationBinding switchToPrecise(RefinementSession session, RefinementRootAuthority root, Stage stage,
            OperationTicket ticket, LiveBPreviewService.PreciseRefinementCapture capture, GeometryWorkContext work) {
        return switchToPrecise(session, root, stage, ticket, capture, work, work.owner());
    }

    static RefinementOperationBinding switchToPrecise(RefinementSession session, RefinementRootAuthority root, Stage stage,
            OperationTicket ticket, LiveBPreviewService.PreciseRefinementCapture capture, GeometryWorkContext work,
            AttemptMemoryLedger.Owner operation) {
        var parent = selected(stage, ticket);
        if (root.request().geometryMode() != AlignmentMode.MOVE_EXISTING_NODES
                || ticket.mode() != AlignmentMode.PRECISE_SHAPE || ticket.engine() != capture.engine()
                || ticket.smoothingInput().isPresent()) {
            throw new IllegalArgumentException("Precise request differs from the captured Move parent preview");
        }
        work.visit(GeometryWorkContext.Kind.BIND, 1);
        // A detached receipt cannot reconstitute a retired live capture's memory authority.
        try (var retained = work.owner().child("precise-refinement-binding");
                var workspace = work.reserve("precise-refinement-binding-workspace", capture.retainedBytes());
                var validation = PostprocessingValidationWork.open(work)) {
            retained.retain(capture.closure());
            var receipt = capture.bindInvocation(session, root, stage, ticket, parent, work);
            var target = RefinementRootAuthority.forPreciseRefinement(root, capture, receipt, work);
            var additional = new IdentityHashMap<Object, Long>(target.charges().size());
            long targetBytes = 0;
            for (var charge : target.charges().entrySet()) {
                work.visit(GeometryWorkContext.Kind.BIND, 1);
                long originalBytes = root.charges().getOrDefault(charge.getKey(), 0L);
                if (charge.getValue() > originalBytes) {
                    additional.put(charge.getKey(), charge.getValue());
                    targetBytes = Math.addExact(targetBytes, charge.getValue() - originalBytes);
                }
            }
            long indexBytes = Math.addExact(Math.addExact(4096L, Math.multiplyExact(128L, target.charges().size())),
                Math.max(0, targetBytes - capture.retainedBytes()));
            try (var index = work.reserveOn(operation, "precise-refinement-authority-index", indexBytes)) {
                var authority = new StageAuthority(target, receipt, capture.closure(), additional, targetBytes, indexBytes);
                operation.retainIfAbsent(capture.closure());
                index.adopt(authority);
                return new RefinementOperationBinding(root, target, ticket, stage, parent, AlignmentMode.MOVE_EXISTING_NODES,
                    receipt, authority);
            }
        }
    }

    /** A later operation uses the current stage mode and exactly the existing captured authority. */
    public RefinementOperationBinding continueFrom(Stage stage, OperationTicket next) {
        return publicationAuthority == null ? ordinary(root,receipt,stage,next) : continueFrom(root, publicationAuthority, stage, next);
    }

    static RefinementOperationBinding continueFrom(RefinementRootAuthority root, StageAuthority authority,
            Stage stage, OperationTicket ticket) {
        Objects.requireNonNull(authority);
        return new RefinementOperationBinding(root, authority.edit, ticket, stage, selected(stage, ticket),
            authority.edit.request().geometryMode(), authority.receipt, authority);
    }

    static RefinementOperationBinding smoothing(RefinementRootAuthority root, StageAuthority authority,
            Stage stage, Stage input, Candidate inputChoice, OperationTicket ticket) {
        var proof = ticket.smoothingInput().orElseThrow();
        if (!proof.unsmoothedParent().equals(input.id()) || !proof.unsmoothedChoice().equals(inputChoice.id())
                || input.candidates().stream().noneMatch(candidate -> candidate == inputChoice)) {
            throw new IllegalArgumentException("Smoothing reference differs from the exact unsmoothed input");
        }
        return new RefinementOperationBinding(root, authority.edit, ticket, stage, selected(stage, ticket),
            input, inputChoice, authority.edit.request().geometryMode(), authority.receipt, authority);
    }

    private static Candidate selected(Stage stage, OperationTicket ticket) {
        if (!stage.id().equals(ticket.parent()) || !stage.selected().equals(ticket.choice())) {
            throw new IllegalArgumentException("Operation does not own the exact selected parent");
        }
        return stage.candidates().stream().filter(candidate -> candidate.id().equals(ticket.choice())).findFirst().orElseThrow();
    }

    public RefinementRootAuthority root() { return root; }
    public RefinementRootAuthority editAuthority() { return editAuthority; }
    public OperationTicket ticket() { return ticket; }
    public Candidate parent() { return parent; }
    public String parentPreviewIdentity() { return parent.immutableIdentity(); }
    Candidate referenceParent() { return referenceParent; }
    StageId referenceStageId() { return referenceStage.id(); }
    String referenceIdentity() { return referenceParent.immutableIdentity(); }
    public String sourceIdentity() { return root.sourceIdentity(); }
    public AlignmentMode sourceMode() { return sourceMode; }
    public AlignmentMode targetMode() { return ticket.mode(); }
    /** Frozen authority template before selected-source evidence and parent chainage are bound. */
    public TraceRequest targetRequest() { return targetRequest; }
    public NetworkSnapshot targetNetwork() { return editAuthority.network(); }
    public NetworkSnapshotCapture.CapturedSnapshot receipt() { return receipt; }
    public Optional<StageAuthority> publicationAuthority() { return Optional.ofNullable(publicationAuthority); }

    public void requireParent(Stage stage, OperationTicket actual) {
        if ((sourceMode != targetMode() && (parentStage != stage || ticket != actual))
                || !ticket.equals(actual) || parent != selected(stage, actual)) {
            throw new IllegalArgumentException("Operation parent stage, selected choice or preview changed");
        }
    }

    public void requireCurrent(DataSet dataSet, Runnable sourceCurrent, GeometryWorkContext work) {
        if (publicationAuthority != null) {
            publicationAuthority.closure.requireCurrent(dataSet, sourceCurrent, work);
        } else {
            requireCurrent(dataSet, sourceCurrent);
        }
    }

    public void requireCurrent(DataSet dataSet, Runnable sourceCurrent) {
        if (publicationAuthority != null) {
            publicationAuthority.requireCurrent(dataSet, sourceCurrent);
        } else {
            sourceCurrent.run();
            receipt.requireCurrent(dataSet);
            sourceCurrent.run();
        }
    }
}
