package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import java.util.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;

/** Immutable value contracts shared by preview-only refinement adapters and history. */
public final class RefinementModels {
    private RefinementModels() { }
    public record SessionId(UUID value) { public SessionId { Objects.requireNonNull(value); } }
    public record StageId(UUID value) { public StageId { Objects.requireNonNull(value); } }
    public record CandidateId(String value) {
        public CandidateId { if (value == null || value.isBlank()) throw new IllegalArgumentException("Candidate id required"); }
    }
    public enum StageKind { ROOT_LEGACY, ROOT_NATIVE, REFINE_A, REFINE_B, SMOOTH;
        public boolean root(){return this==ROOT_LEGACY||this==ROOT_NATIVE;}
    }
    public enum Outcome { COMPLETE, PARTIAL, NO_USABLE_RESULT, CANCELLED, STALE, RESOURCE_LIMIT, FAILED }
    public enum RefusalReason { NON_LEGACY_ROOT, STAGE_LIMIT, CANDIDATE_LIMIT, PAYLOAD_LIMIT, INVALID_ENGINE, INVALID_MODE, RESERVATION_REQUIRED }
    /** Interior vertices belong to the outgoing edge at fraction zero; only the final vertex uses one. */
    public record ParentArc(int originalOccurrence, int parentEdge, double fraction) {
        public ParentArc {
            if (originalOccurrence < 0 || parentEdge < 0 || !Double.isFinite(fraction) || fraction < 0 || fraction > 1)
                throw new IllegalArgumentException("Invalid original-occurrence/parent-edge correspondence");
        }
    }
    public record SmoothingInput(StageId owner, CandidateId choice, StageId unsmoothedParent,
            CandidateId unsmoothedChoice, String preset) {
        public SmoothingInput {
            Objects.requireNonNull(owner); Objects.requireNonNull(choice);
            Objects.requireNonNull(unsmoothedParent); Objects.requireNonNull(unsmoothedChoice);
            if (!Set.of("Medium", "Strong").contains(preset)) throw new IllegalArgumentException("Explicit smoothing preset required");
        }
    }
    public record Candidate(CandidateId id, RefinementPayload payload, List<ParentArc> correspondence,
            String immutableIdentity,String nativeCandidateId,String sourcePalette) {
        public Candidate(CandidateId id,RefinementPayload payload,List<ParentArc> correspondence,String immutableIdentity) {
            this(id,payload,correspondence,immutableIdentity,id.value(),"");
        }
        public Candidate {
            Objects.requireNonNull(id); Objects.requireNonNull(payload);Objects.requireNonNull(sourcePalette);
            if(nativeCandidateId==null||nativeCandidateId.isBlank())throw new IllegalArgumentException("Native candidate identity required");
            if (immutableIdentity == null || immutableIdentity.isBlank()) throw new IllegalArgumentException("Immutable identity required");
            correspondence = List.copyOf(correspondence);
            ParentArc previous = null;
            for (int index = 0; index < correspondence.size(); index++) {
                ParentArc arc = correspondence.get(index);
                if (previous != null && (arc.originalOccurrence() <= previous.originalOccurrence()
                        || arc.parentEdge() < previous.parentEdge()
                        || arc.parentEdge() == previous.parentEdge() && arc.fraction() <= previous.fraction()))
                    throw new IllegalArgumentException("Correspondence must traverse occurrences and parent monotonically");
                if (arc.fraction() == 1 && index != correspondence.size() - 1)
                    throw new IllegalArgumentException("Interior parent vertices require outgoing-edge ownership");
                previous = arc;
            }
        }
        public Candidate(CandidateId id, AlignmentResult result, List<ParentArc> correspondence, String identity) {
            this(id, RefinementPayload.capture(result, RefinementLimits.defaults().maxPayloadBytes()), correspondence, identity);
        }
        public AlignmentResult result() { return payload.result(); }
    }
    public record Stage(StageId id, Optional<StageId> parent, Optional<CandidateId> parentChoice,
            StageKind kind, TrackerMode engine, List<Candidate> candidates, CandidateId selected,
            Optional<SmoothingInput> smoothingInput, Optional<RefinementOperationBinding.StageAuthority> targetAuthority,
            Optional<Invocation> invocation) {
        public Stage(StageId id, Optional<StageId> parent, Optional<CandidateId> parentChoice, StageKind kind,
                TrackerMode engine, List<Candidate> candidates, CandidateId selected, Optional<SmoothingInput> smoothingInput) {
            this(id, parent, parentChoice, kind, engine, candidates, selected, smoothingInput, Optional.empty(), Optional.empty());
        }
        public Stage {
            Objects.requireNonNull(id); Objects.requireNonNull(parent); Objects.requireNonNull(parentChoice);
            Objects.requireNonNull(kind); Objects.requireNonNull(engine); Objects.requireNonNull(selected);
            Objects.requireNonNull(smoothingInput); Objects.requireNonNull(targetAuthority); Objects.requireNonNull(invocation);
            if (kind.root() && (targetAuthority.isPresent() || invocation.isPresent())) throw new IllegalArgumentException("Root cannot carry a refinement invocation");
            candidates = List.copyOf(candidates);
            Set<CandidateId> ids = new HashSet<>();
            for (Candidate candidate : candidates)
                if (!ids.add(candidate.id())) throw new IllegalArgumentException("Duplicate candidate id");
            if (!ids.contains(selected)) throw new IllegalArgumentException("Selected candidate missing");
            if (parent.isPresent() != parentChoice.isPresent()) throw new IllegalArgumentException("Incomplete parent binding");
            if (kind.root() != parent.isEmpty()) throw new IllegalArgumentException("Invalid root lineage");
            if(kind==StageKind.ROOT_LEGACY&&engine!=TrackerMode.LEGACY_V02
                    ||kind==StageKind.ROOT_NATIVE&&!Set.of(TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC).contains(engine))
                throw new IllegalArgumentException("Root kind must match captured engine");
            if ((kind == StageKind.SMOOTH) != smoothingInput.isPresent()) throw new IllegalArgumentException("Invalid smoothing lineage");
            if (kind == StageKind.REFINE_A && engine != TrackerMode.CORRIDOR_AWARE
                    || kind == StageKind.REFINE_B && engine != TrackerMode.PROBABILISTIC)
                throw new IllegalArgumentException("Stage kind must match native engine");
            if (smoothingInput.isPresent() && (!parent.orElseThrow().equals(smoothingInput.get().unsmoothedParent())
                    || !parentChoice.orElseThrow().equals(smoothingInput.get().unsmoothedChoice())))
                throw new IllegalArgumentException("Smoothing history must retain the exact unsmoothed input");
        }
        public Stage withSelected(CandidateId choice) {
            return choice.equals(selected) ? this : new Stage(id, parent, parentChoice, kind, engine, candidates, choice, smoothingInput, targetAuthority, invocation);
        }
        public static Stage root(List<Candidate> candidates, CandidateId selected) {
            return root(TrackerMode.LEGACY_V02,candidates,selected);
        }
        public static Stage root(TrackerMode engine,List<Candidate> candidates,CandidateId selected) {
            return new Stage(new StageId(UUID.randomUUID()), Optional.empty(), Optional.empty(),
                engine==TrackerMode.LEGACY_V02?StageKind.ROOT_LEGACY:StageKind.ROOT_NATIVE, engine, candidates, selected, Optional.empty());
        }
        public static Stage child(OperationTicket ticket, List<Candidate> candidates, CandidateId selected) {
            return child(ticket, candidates, selected, Optional.empty(), Optional.empty());
        }
        static Stage child(OperationTicket ticket, List<Candidate> candidates, CandidateId selected,
                Optional<RefinementOperationBinding> binding, Optional<Invocation> invocation) {
            return new Stage(new StageId(UUID.randomUUID()),
                Optional.of(ticket.smoothingInput().map(SmoothingInput::unsmoothedParent).orElse(ticket.parent())),
                Optional.of(ticket.smoothingInput().map(SmoothingInput::unsmoothedChoice).orElse(ticket.choice())),
                ticket.kind(), ticket.engine(), candidates, selected, ticket.smoothingInput(),
                binding.flatMap(RefinementOperationBinding::publicationAuthority),
                invocation);
        }
    }
    /** Exportable description of the captured authority. Carries no live receipt or permission. */
    public record AuthorityIdentity(AlignmentMode mode, String networkHash, String settingsHash, String partitionIdentity) {
        public AuthorityIdentity {
            Objects.requireNonNull(mode); Objects.requireNonNull(networkHash);
            Objects.requireNonNull(settingsHash); Objects.requireNonNull(partitionIdentity);
        }

        public static AuthorityIdentity of(RefinementRootAuthority authority) {
            var request = authority.request();
            return new AuthorityIdentity(request.geometryMode(), request.networkContentHash(), request.settingsHash(),
                authority.frozenGeometryIdentity());
        }
    }
    /** Candidate-owned observation of the stage and preview used to invoke Gaussian smoothing. */
    public record InvocationOwner(StageId stage, CandidateId choice, String previewIdentity) {
        public InvocationOwner {
            Objects.requireNonNull(stage); Objects.requireNonNull(choice);
            if (previewIdentity == null || previewIdentity.isBlank()) throw new IllegalArgumentException("Preview identity required");
        }
    }

    public record Invocation(OperationTicket ticket, AuthorityIdentity source, Optional<AuthorityIdentity> target,
            String parentPreviewIdentity, String parentReferenceIdentity) {
        public Invocation {
            Objects.requireNonNull(ticket); Objects.requireNonNull(source); Objects.requireNonNull(target);
            if (parentPreviewIdentity == null || parentPreviewIdentity.isBlank()
                    || parentReferenceIdentity == null || parentReferenceIdentity.isBlank())
                throw new IllegalArgumentException("Parent preview and reference identities required");
        }
    }
    public record OperationTicket(SessionId session, long sequence, StageId parent, CandidateId choice,
            TrackerMode engine, AlignmentMode mode, StageKind kind, Optional<SmoothingInput> smoothingInput,
            boolean preciseTransition) {
        public OperationTicket(SessionId session, long sequence, StageId parent, CandidateId choice,
                TrackerMode engine, AlignmentMode mode, StageKind kind, Optional<SmoothingInput> smoothingInput) {
            this(session, sequence, parent, choice, engine, mode, kind, smoothingInput, false);
        }
        public OperationTicket(SessionId session, long sequence, StageId parent, CandidateId choice,
                TrackerMode engine, AlignmentMode mode) {
            this(session, sequence, parent, choice, engine, mode,
                engine == TrackerMode.CORRIDOR_AWARE ? StageKind.REFINE_A : StageKind.REFINE_B, Optional.empty());
        }
        public OperationTicket {
            Objects.requireNonNull(session); Objects.requireNonNull(parent); Objects.requireNonNull(choice);
            Objects.requireNonNull(engine); Objects.requireNonNull(mode);
            Objects.requireNonNull(kind); Objects.requireNonNull(smoothingInput);
            if (preciseTransition && (mode != AlignmentMode.PRECISE_SHAPE || kind == StageKind.SMOOTH))
                throw new IllegalArgumentException("Only A/B can explicitly switch to Precise");
            if (sequence <= 0) throw new IllegalArgumentException("Positive operation sequence required");
            if (kind.root() || (kind == StageKind.SMOOTH) != smoothingInput.isPresent()
                    || kind == StageKind.REFINE_A && engine != TrackerMode.CORRIDOR_AWARE
                    || kind == StageKind.REFINE_B && engine != TrackerMode.PROBABILISTIC)
                throw new IllegalArgumentException("Operation kind and native engine/input binding disagree");
            if (smoothingInput.isPresent() && (!parent.equals(smoothingInput.get().owner())
                    || !choice.equals(smoothingInput.get().choice())))
                throw new IllegalArgumentException("Smoothing operation must pin the exact current owner choice");
        }
    }
    public record Failure(OperationTicket ticket, Outcome outcome, RefusalReason reason) { }
    /** Immutable pre-allocation receipt; worker code may use its byte ceiling without touching EDT history. */
    public record Reservation(OperationTicket ticket, int candidateCount, long additionalBytes) {
        public Reservation {
            Objects.requireNonNull(ticket);
            if (candidateCount < 1 || additionalBytes < 1) throw new IllegalArgumentException("Positive reservation required");
        }
    }
}
