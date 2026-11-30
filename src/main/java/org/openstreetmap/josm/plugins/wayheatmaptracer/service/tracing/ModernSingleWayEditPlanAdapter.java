package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing;

import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ClosedWayOccurrences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.ClosedWayGeometry;

import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentBackedComposer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentTraceReference;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementEditOverride;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.OperationTicket;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.StageId;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.CandidateId;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementSession.ChordPublication;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.SmoothingModels;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentEditPlan;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ClosureDescriptor;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedNode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedPrimitive;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedRelation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedRelationMember;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceFieldLineage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ExternalPort;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId.ExistingWayNodeOccurrence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId.GeneratedCandidatePoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.LegacyMoveChordAuthority;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.LocalMetricFrame;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.NetworkSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ObservationOwnership;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.PrimitiveKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoveryPermissions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SnapshotRole;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceRequest;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesis;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesisSet;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ValidationReport;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.ManualJunctionEligibility;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ImageCostField;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.topology.JunctionReattachmentPlanner;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.topology.JunctionReattachmentPlanner.JunctionCandidate;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.topology.JunctionReattachmentPlanner.ReceiverGroup;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.topology.JunctionReattachmentPlanner.ReceiverPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.topology.TopologyNetwork;

/**
 * Builds a deliberately bounded edit plan from one detached common-pipeline route.
 *
 * <p>The fixed policy remains a selected-way-only edit. Explicit legacy movement may relocate
 * captured movable boundary identities, while explicit reattachment delegates receiver ordering
 * to the pure topology planner. It has no live JOSM dependency and performs no mutation.</p>
 */
public final class ModernSingleWayEditPlanAdapter {
    /** Live-only permission minted after exact graph, displacement, and topology validation. */
    public static final class MoveChordPermit {
        private record Identity(PrimitiveKey way, OccurrenceRange range, LocalMetricFrame frame,
                RecoveryPermissions permissions, String settings, String evidence, String parameters,
                String route, ValidationReport validation, LegacyMoveChordAuthority.Facts facts) { }
        private record Publication(StageId stage, CandidateId choice) { }

        private final NetworkSnapshot before;
        private final NetworkSnapshot after;
        private final OperationTicket attempt;
        private final Identity identity;
        private final java.util.concurrent.atomic.AtomicReference<Publication> publication =
                new java.util.concurrent.atomic.AtomicReference<>();

        private MoveChordPermit(NetworkSnapshot before, NetworkSnapshot after, OperationTicket ticket,
                Identity identity) {
            this.before = before;
            this.after = after;
            this.attempt = ticket;
            this.identity = identity;
        }

        /** Requires the exact producer-owned graph and complete plan identity. */
        public void requirePlan(NetworkSnapshot original, NetworkSnapshot proposed, PrimitiveKey way,
                OccurrenceRange range, LocalMetricFrame frame, RecoveryPermissions permissions, String settings,
                String evidence, String parameters, String route, ValidationReport validation,
                LegacyMoveChordAuthority.Facts facts) {
            if (before != original || after != proposed || !identity.equals(
                    new Identity(way, range, frame, permissions, settings, evidence, parameters, route, validation, facts))) {
                throw new IllegalArgumentException("Move chord permission belongs to another exact plan");
            }
        }

        /** Binds this producer permission to its one published session-stage choice. */
        public void bindPublication(ChordPublication proof) {
            if (proof.permit() != this || !attempt.equals(proof.ticket())
                    || !publication.compareAndSet(null, new Publication(proof.stage(), proof.choice()))) {
                throw new IllegalArgumentException("Move chord permission belongs to another operation or stage");
            }
        }

        /** A live session may register this exact producer attempt once. */
        public boolean canPublish(OperationTicket ticket) {
            return attempt.equals(ticket) && publication.get() == null;
        }

        /** A live plan becomes command-eligible only after its session accepts publication. */
        public boolean hasPublication() { return publication.get() != null; }

        /** Returns whether the candidate occupies the original producer's published stage slot. */
        public boolean isPublishedFor(StageId stage, CandidateId choice) {
            return new Publication(stage, choice).equals(publication.get());
        }

        /** The bounded attempt descriptor is retained with this live permission. */
        public OperationTicket operationTicket() { return attempt; }
    }

    /** Typed product reason describing whether the exact final preview can reach Apply. */
    public enum ApplyAvailability {
        PLAN_AVAILABLE,
        NO_CHANGE,
        CLEANUP_UNAVAILABLE_FOR_ENGINE,
        PRECISE_SHAPE_REQUIRED,
        SOURCE_LINEAGE_UNAVAILABLE,
        CANDIDATE_ASSIGNMENTS_UNAVAILABLE,
        MANUAL_JUNCTION,
        FINAL_TOPOLOGY_CROSSING,
        FINAL_TOPOLOGY_VERTEX_TOUCH,
        FINAL_TOPOLOGY_COLLINEAR_OVERLAP,
        FINAL_TOPOLOGY_CONTINUATION,
        FINAL_GEOMETRY_BLOCKED,
        PLAN_UNAVAILABLE
    }

    /** Frozen network identity for a no-write result's separate live-source check. */
    public record NoChangeWatch(PrimitiveKey selectedWayKey, OccurrenceRange selectedRange,
            String snapshotId, String datasetIdentity, long sourceGeneration,
            String networkContentHash) {
        public NoChangeWatch {
            if (selectedWayKey == null || selectedWayKey.type() != PrimitiveKey.Type.WAY
                    || selectedRange == null || snapshotId == null || snapshotId.isBlank()
                    || datasetIdentity == null || datasetIdentity.isBlank()
                    || networkContentHash == null || networkContentHash.isBlank()) {
                throw new IllegalArgumentException("No-change network watch is incomplete");
            }
        }
    }

    /** Adapter-issued proof of an exact no-write assessment for one selected source owner and route. */
    /** Exact unchanged final occurrence graph; raw inference samples remain separate provenance. */
    public static final class FinalSelection {
        private final List<GeographicPoint> selectedGeometry;
        private final List<FinalRoutePointId> pointIds;
        private final Map<Long,GeographicPoint> assignments;
        private final Map<PrimitiveKey,List<GeographicPoint>> finalPreviewWays;
        private final ValidationReport validation;
        private FinalSelection(LiveBPreviewService.Computed owner,ValidationReport validation) {
            this(owner.request(),owner.captured().network(),validation);
        }
        private FinalSelection(TraceRequest request,NetworkSnapshot network,ValidationReport validation) {
            var way=(DetachedWay)network.primitives().get(request.selectedWayKey());
            var all=new ArrayList<GeographicPoint>();for(var key:way.nodeKeys()){PostprocessingValidationWork.visit();all.add(((DetachedNode)network.primitives().get(key)).coordinate());}
            var ids=new ArrayList<FinalRoutePointId>();var positions=new LinkedHashMap<Long,GeographicPoint>();
            for(int occurrence=request.selectedRange().firstIndex();occurrence<=request.selectedRange().lastIndex();occurrence++) {
                PostprocessingValidationWork.visit();var key=way.nodeKeys().get(occurrence);
                ids.add(new FinalRoutePointId.ExistingWayNodeOccurrence(way.key(),key,occurrence));
                if (positions.put(key.id(), all.get(occurrence)) != null
                    && !(occurrence == request.selectedRange().lastIndex()
                        && key.equals(way.nodeKeys().get(0))
                        && ClosedWayOccurrences.protectedPair(network, way, request.selectedRange()))) {
                    throw new IllegalArgumentException("No-change selection repeats a node occurrence");
                }
            }
            selectedGeometry=List.copyOf(all.subList(request.selectedRange().firstIndex(),request.selectedRange().lastIndex()+1));
            pointIds=List.copyOf(ids);assignments=Map.copyOf(positions);finalPreviewWays=Map.of(way.key(),List.copyOf(all));this.validation=validation;
        }
        public List<GeographicPoint> selectedGeometry(){return selectedGeometry;}
        public List<FinalRoutePointId> pointIds(){return pointIds;}
        public Map<Long,GeographicPoint> assignments(){return assignments;}
        public Map<PrimitiveKey,List<GeographicPoint>> finalPreviewWays(){return finalPreviewWays;}
        public ValidationReport validation(){return validation;}
    }
    public static final class NoChangeProof {
        private final LiveBPreviewService.Computed owner;
        private final int routeIndex;
        private final ModernTracePipeline.Route route;
        private final NoChangeWatch watch;
        private final FinalSelection finalSelection;

        private NoChangeProof(LiveBPreviewService.Computed owner, int routeIndex,
                ModernTracePipeline.Route route, NoChangeWatch watch,FinalSelection finalSelection) {
            this.owner = owner;
            this.routeIndex = routeIndex;
            this.route = route;
            this.watch = watch;
            this.finalSelection=finalSelection;
        }
        public FinalSelection finalSelection(){return finalSelection;}

        /** Prevents another computed source choice from borrowing this factual assessment. */
        public void requireOwner(LiveBPreviewService.Computed selected) {
            if (selected != owner) {
                throw new IllegalArgumentException("No-change proof belongs to another source choice");
            }
        }

        /** Rejects a different selected route, source owner, frozen input or current network. */
        public void requireMatches(TraceRequest request, EvidenceSnapshot evidence,
                NetworkSnapshot frozen, ModernTracePipeline.Options options,
                ModernTracePipeline.Result actual, int selectedRouteIndex,
                NetworkSnapshot current) {
            if (owner.request() != request || owner.evidence() != evidence
                    || owner.captured().network() != frozen || owner.options() != options
                    || owner.pipeline() != actual || routeIndex != selectedRouteIndex
                    || routeIndex < 0 || routeIndex >= actual.routes().size()
                    || actual.routes().get(routeIndex) != route
                    || !route.hypothesis().id().equals(
                            actual.routes().get(routeIndex).hypothesis().id())
                    || current == null
                    || !watch.selectedWayKey().equals(request.selectedWayKey())
                    || !watch.selectedRange().equals(request.selectedRange())
                    || !watch.snapshotId().equals(frozen.snapshotId())
                    || !watch.datasetIdentity().equals(frozen.datasetIdentity())
                    || watch.sourceGeneration() != frozen.sourceGeneration()
                    || !watch.networkContentHash().equals(frozen.canonicalHash())
                    || !watch.snapshotId().equals(current.snapshotId())
                    || !watch.datasetIdentity().equals(current.datasetIdentity())
                    || watch.sourceGeneration() != current.sourceGeneration()
                    || !watch.networkContentHash().equals(current.canonicalHash())) {
                throw new IllegalArgumentException("No-change proof differs from selected source or current network");
            }
        }
    }

    /** Exact immutable plan when inspectable, plus its typed Apply availability. */
    public record Assessment(Optional<AlignmentEditPlan> plan,
            ApplyAvailability availability, String detail,
            ManualJunctionEligibility.Reason manualReason,
            ManualJunctionEligibility.Reason junctionReason,
            Optional<NoChangeWatch> noChangeWatch,
            Optional<NoChangeProof> noChangeProof) {
        public Assessment(Optional<AlignmentEditPlan> plan,
                ApplyAvailability availability, String detail,
                ManualJunctionEligibility.Reason manualReason,
                ManualJunctionEligibility.Reason junctionReason,
                Optional<NoChangeWatch> noChangeWatch) {
            this(plan, availability, detail, manualReason, junctionReason,
                    noChangeWatch, Optional.empty());
        }
        public Assessment(Optional<AlignmentEditPlan> plan,
                ApplyAvailability availability, String detail) {
            this(plan, availability, detail, null, null, Optional.empty());
        }

        public Assessment(Optional<AlignmentEditPlan> plan,
                ApplyAvailability availability, String detail,
                ManualJunctionEligibility.Reason manualReason) {
            this(plan, availability, detail, manualReason, manualReason, Optional.empty());
        }

        public Assessment(Optional<AlignmentEditPlan> plan,
                ApplyAvailability availability, String detail,
                ManualJunctionEligibility.Reason manualReason,
                ManualJunctionEligibility.Reason junctionReason) {
            this(plan, availability, detail, manualReason, junctionReason, Optional.empty());
        }

        /** Validates a bounded user-visible assessment. */
        public Assessment {
            boolean inspectable = availability != null
                    && (availability == ApplyAvailability.PLAN_AVAILABLE
                    || availability == ApplyAvailability.FINAL_TOPOLOGY_CROSSING
                    || availability == ApplyAvailability.FINAL_TOPOLOGY_VERTEX_TOUCH
                    || availability == ApplyAvailability.FINAL_TOPOLOGY_COLLINEAR_OVERLAP
                    || availability == ApplyAvailability.FINAL_TOPOLOGY_CONTINUATION
                    || availability == ApplyAvailability.FINAL_GEOMETRY_BLOCKED);
            if (plan == null || availability == null || detail == null || detail.isBlank()
                    || noChangeWatch == null || noChangeProof == null
                    || (availability == ApplyAvailability.NO_CHANGE) != noChangeWatch.isPresent()
                    || noChangeProof.isPresent() && (availability != ApplyAvailability.NO_CHANGE
                            || noChangeProof.orElseThrow().watch != noChangeWatch.orElseThrow())
                    || inspectable != plan.isPresent()
                    || manualReason != null && availability != ApplyAvailability.MANUAL_JUNCTION
                    || manualReason != null && manualReason != junctionReason
                    || junctionReason != null && (junctionReason == ManualJunctionEligibility.Reason.NO_JUNCTION
                            || junctionReason == ManualJunctionEligibility.Reason.SIMPLE_T)) {
                throw new IllegalArgumentException("Modern Apply assessment is incomplete");
            }
        }

        /** Returns whether Apply may be offered, subject to exact review confirmation. */
        public boolean applyAvailable() {
            return availability == ApplyAvailability.PLAN_AVAILABLE
                    && plan.orElseThrow().validation().applicable();
        }

        /**
         * Projects exactly the complete immutable all-way preview carried by this assessment.
         *
         * @param projector coordinate projection used only for display
         * @param <T> display-coordinate type
         * @return immutable projected geometry with exactly the plan's affected-way keys
         */
        public <T> Map<PrimitiveKey, List<T>> projectFinalPreviewWays(
                Function<GeographicPoint, T> projector) {
            if (projector == null) {
                throw new IllegalArgumentException("Preview projector must not be null");
            }
            Map<PrimitiveKey, List<T>> projected = new LinkedHashMap<>();
            var geometry=plan.map(AlignmentEditPlan::finalPreviewWays).orElseGet(()->noChangeProof.orElseThrow(()->new IllegalStateException("No exact all-way preview is available")).finalSelection().finalPreviewWays());
            geometry.forEach((way, points) -> projected.put(way,
                    points.stream().map(projector).toList()));
            return Map.copyOf(projected);
        }
    }

    /**
     * Produces an exact plan or one typed visible reason why Apply is unavailable.
     * Blocked topology plans remain present so the user can inspect their exact geometry.
     */
    public Assessment assess(LiveBPreviewService.Computed computed, int routeIndex) {
        if (computed != null && computed.partitioned()) {
            throw new IllegalArgumentException(
                    "Partitioned preview requires the fixed-interval plan composer");
        }
        if (computed == null || computed.captured() == null || computed.pipeline() == null
                || routeIndex < 0 || routeIndex >= computed.pipeline().routes().size()) {
            return unavailable(ApplyAvailability.PLAN_UNAVAILABLE,
                    "The final candidate selection is incomplete");
        }
        ModernTracePipeline.Route route = computed.pipeline().routes().get(routeIndex);
        ManualJunctionEligibility.Decision junction = computed.request().permissions().junctionPolicy()
                != JunctionPolicy.FIXED ? junctionDecision(computed.captured()) : null;
        boolean manual = junction != null && junction.manualOnly();
        if (manual && !canSlideOutside(junction)) {
            return unavailable(ApplyAvailability.MANUAL_JUNCTION, junction.manualInstruction(),
                    junction.reason());
        }
        if (computed.request().engine() == TrackerMode.PROBABILISTIC
                && !computed.captured().cleanup().isDisabled()) {
            return unavailable(ApplyAvailability.CLEANUP_UNAVAILABLE_FOR_ENGINE,
                    "Probabilistic B cleanup is unavailable until its exact final pipeline is supported");
        }
        if (route.quality().has(FinalGeometryEvaluator.FindingCode.PRECISE_SHAPE_REQUIRED)) {
            return unavailable(ApplyAvailability.PRECISE_SHAPE_REQUIRED,
                    "The existing nodes cannot safely represent the actual final route; use Precise Shape");
        }
        if (!hasExactSourceLineage(computed)) {
            return unavailable(ApplyAvailability.SOURCE_LINEAGE_UNAVAILABLE,
                    "The exact frozen source lineage is unavailable");
        }
        if (!route.assignments().keySet().equals(new LinkedHashSet<>(route.pointIds()))
                || !route.sourceOwnership().keySet().equals(new LinkedHashSet<>(route.pointIds()))) {
            return unavailable(ApplyAvailability.CANDIDATE_ASSIGNMENTS_UNAVAILABLE,
                    "The exact candidate-owned final assignments are unavailable");
        }
        try {
            SingleWayDraft draft = draftSingleWay(computed, routeIndex);
            if (draft.exactPrimitiveValuesUnchanged()) {
                // No edit authority can be exercised when the complete primitive graph and
                // referrer watches are exactly unchanged. Still require the ordinary final
                // quality/topology result to be applicable; review findings remain visible.
                if (draft.validation().applicable() && draft.preview().isEmpty()) {
                    NetworkSnapshot frozen = draft.before();
                    NoChangeWatch watch = new NoChangeWatch(
                            computed.request().selectedWayKey(), computed.request().selectedRange(),
                            frozen.snapshotId(), frozen.datasetIdentity(),
                            frozen.sourceGeneration(), frozen.canonicalHash());
                    return new Assessment(Optional.empty(), ApplyAvailability.NO_CHANGE,
                            draft.validation().reviewRequired()
                                    ? "The final candidate proposes no edit; review findings remain: "
                                            + draft.validation().findingCodes()
                                    : "The final candidate already matches captured geometry; "
                                            + "no edit is needed", null, null, Optional.of(watch),
                            Optional.of(new NoChangeProof(computed, routeIndex, route, watch,new FinalSelection(computed,draft.validation()))));
                }
                return unavailable(ApplyAvailability.PLAN_UNAVAILABLE,
                        "The unchanged final candidate is not applicable: "
                                + draft.validation().findingCodes());
            }
            AlignmentEditPlan plan = draft.toPlan();
            ApplyAvailability topology = topologyAvailability(plan.validation().findingCodes());
            if (topology != ApplyAvailability.PLAN_AVAILABLE) {
                return new Assessment(Optional.of(plan), topology,
                        "The exact final preview is blocked by " + topology.name()
                                + (manual ? " " + junction.manualInstruction() : ""),
                        null, manual ? junction.reason() : null);
            }
            if (plan.validation().disposition() == ValidationReport.Disposition.HARD_BLOCKED) {
                return new Assessment(Optional.of(plan), ApplyAvailability.FINAL_GEOMETRY_BLOCKED,
                        "The exact final preview is blocked by final geometry validation"
                                + (manual ? ". " + junction.manualInstruction() : ""),
                        null, manual ? junction.reason() : null);
            }
            return new Assessment(Optional.of(plan), ApplyAvailability.PLAN_AVAILABLE,
                    manual ? "Exact outside-junction plan available; junction stays fixed"
                            : "Exact immutable plan available", null,
                    manual ? junction.reason() : null);
        } catch (IllegalArgumentException failure) {
            if (junction != null && junction.automaticallyEligible()
                    && failure instanceof UnsupportedExplicitComponentException) {
                ManualJunctionEligibility.Reason reason =
                        ManualJunctionEligibility.Reason.INCOMPLETE_CLOSURE;
                return unavailable(ApplyAvailability.MANUAL_JUNCTION,
                        failure.getMessage() + " " + new ManualJunctionEligibility.Decision(reason,
                                junction.junction(), junction.receiver(), junction.affectedNodes())
                                .manualInstruction(), reason);
            }
            boolean missingReceiverEvidence = junction != null && junction.automaticallyEligible()
                    && failure instanceof IncidentWayReconstructor.MissingEvidenceException;
            if (missingReceiverEvidence) {
                ManualJunctionEligibility.Reason reason = ManualJunctionEligibility.Reason
                        .MISSING_RECEIVER_EVIDENCE;
                return unavailable(ApplyAvailability.MANUAL_JUNCTION,
                        failure.getMessage() + " " + new ManualJunctionEligibility.Decision(reason,
                                junction.junction(), junction.receiver(), junction.affectedNodes())
                                .manualInstruction(), reason);
            }
            return unavailable(manual ? ApplyAvailability.MANUAL_JUNCTION
                            : ApplyAvailability.PLAN_UNAVAILABLE,
                    manual ? failure.getMessage() + " " + junction.manualInstruction()
                            : failure.getMessage(), manual ? junction.reason() : null);
        }
    }

    private static Assessment unavailable(ApplyAvailability availability, String detail) {
        return unavailable(availability, detail, null);
    }

    private static Assessment unavailable(ApplyAvailability availability, String detail,
            ManualJunctionEligibility.Reason manualReason) {
        return new Assessment(Optional.empty(), availability,
                detail == null || detail.isBlank() ? availability.name() : detail, manualReason);
    }

    private static ApplyAvailability topologyAvailability(List<String> findings) {
        if (findings.contains("final-topology:CROSSING")) {
            return ApplyAvailability.FINAL_TOPOLOGY_CROSSING;
        }
        if (findings.contains("final-topology:VERTEX_TOUCH")) {
            return ApplyAvailability.FINAL_TOPOLOGY_VERTEX_TOUCH;
        }
        if (findings.contains("final-topology:COLLINEAR_OVERLAP")) {
            return ApplyAvailability.FINAL_TOPOLOGY_COLLINEAR_OVERLAP;
        }
        if (findings.contains("final-topology:CONTINUATION")) {
            return ApplyAvailability.FINAL_TOPOLOGY_CONTINUATION;
        }
        return ApplyAvailability.PLAN_AVAILABLE;
    }

    private static boolean hasExactSourceLineage(LiveBPreviewService.Computed computed) {
        String capturedIdentity = computed.captured().managedRaster() == null
                ? computed.captured().raster().sourceIdentity()
                : computed.captured().managedRaster().sourceIdentity();
        String sourceTier = computed.options().sourceTier();
        boolean aggregate = "all-colors-combined".equals(sourceTier);
        boolean alternative = sourceTier.startsWith("selected-mapping-");
        String mapping = alternative ? sourceTier.substring("selected-mapping-".length()) : null;
        if (aggregate) {
            if (computed.captured().sourceRasters() == null
                    || computed.captured().sourceOwner() == null
                    || !computed.captured().sourceRasters()
                            .provenCompleteAggregate(computed.captured().sourceOwner())
                    || !computed.evidence().sourceIdentity().equals(
                            capturedIdentity + "/all-colors-combined")) return false;
        } else if (alternative) {
            if (computed.captured().sourceRasters() == null
                    || !computed.captured().alternativeMappings().contains(mapping)
                    || !computed.evidence().sourceIdentity().equals(capturedIdentity + "/" + mapping)) {
                return false;
            }
        } else if (!"selected-visible".equals(sourceTier)
                || !capturedIdentity.equals(computed.evidence().sourceIdentity())) {
            return false;
        }
        var expectedAcquisition = computed.captured().managedRaster() == null
                ? EvidenceFieldLineage.AcquisitionKind.VISIBLE_RENDER
                : EvidenceFieldLineage.AcquisitionKind.MANAGED_TILE;
        var mode = computed.captured().intensityMode();
        String directSource = computed.captured().palette() + "/" + mode.detectorName();
        return computed.evidence().fields().values().stream().allMatch(field ->
                field.lineage().acquisitionKind() == expectedAcquisition
                && (aggregate
                        ? field.lineage().derivationKind()
                                == EvidenceFieldLineage.DerivationKind.ALL_COLOR_AGGREGATE
                                && field.lineage().completeAggregate()
                                && field.lineage().sourcePalette().equals("all-colors-combined")
                        : alternative
                            ? mode == IntensitySamplingMode.COLOR_MAPPING
                                && field.lineage().derivationKind()
                                        == EvidenceFieldLineage.DerivationKind.NATIVE_PALETTE_MAPPING
                                && !field.lineage().completeAggregate()
                                && field.lineage().sourcePalette().equals(mapping)
                        : mode == IntensitySamplingMode.COLOR_MAPPING
                        ? field.lineage().derivationKind()
                                == EvidenceFieldLineage.DerivationKind.NATIVE_PALETTE_MAPPING
                                && field.lineage().sourcePalette().equals(computed.captured().palette())
                        : field.lineage().derivationKind()
                                == EvidenceFieldLineage.DerivationKind.DIRECT_INTENSITY
                                && field.lineage().sourcePalette().equals(directSource))
                && (!aggregate || computed.evidence().fields().size() == 1));
    }

    /**
     * Converts one exact final route into a validated immutable plan.
     *
     * @param computed one immutable captured/request/evidence/pipeline result
     * @param routeIndex checked index of the selected final route
     * @return complete validated single-way edit plan
     */
    public AlignmentEditPlan adapt(LiveBPreviewService.Computed computed, int routeIndex) {
        return draftSingleWay(computed, routeIndex).toPlan();
    }

    /**
     * Certifies the narrow fixed single-way benchmark exception against an actual native route.
     * The caller independently verifies the original OSM and derives the factual capture width.
     * Returns the historical topology disposition without synthesizing a historical edit plan.
     */
    public static ValidationReport requireFixedInheritedReviewPlan(AlignmentEditPlan plan,
            TraceRequest request, EvidenceSnapshot evidence, ModernTracePipeline.Options options,
            ModernTracePipeline.Route route, double capturedHalfWidthMeters) {
        return requireFixedNativePlan(plan, request, evidence, options, route, capturedHalfWidthMeters, true);
    }

    /** Independently reconstructs a native fixed-policy plan, including its exact validation. */
    public static ValidationReport requireFixedNativePlan(AlignmentEditPlan plan,
            TraceRequest request, EvidenceSnapshot evidence, ModernTracePipeline.Options options,
            ModernTracePipeline.Route route, double capturedHalfWidthMeters) {
        return requireFixedNativePlan(plan, request, evidence, options, route, capturedHalfWidthMeters, false);
    }

    private static ValidationReport requireFixedNativePlan(AlignmentEditPlan plan,
            TraceRequest request, EvidenceSnapshot evidence, ModernTracePipeline.Options options,
            ModernTracePipeline.Route route, double capturedHalfWidthMeters, boolean inheritedOnly) {
        if (plan == null || request == null || evidence == null || options == null || route == null
                || request.engine() != TrackerMode.PROBABILISTIC
                || request.geometryMode() != AlignmentMode.PRECISE_SHAPE
                || request.permissions().junctionPolicy() != JunctionPolicy.FIXED
                || request.permissions().reconstructIncidentWays() || request.permissions().widerDiscovery()
                || !options.cleanup().isDisabled() || !Double.isFinite(capturedHalfWidthMeters)
                || Double.doubleToRawLongBits(capturedHalfWidthMeters)
                    != Double.doubleToRawLongBits(request.permissions().ordinaryRadiusMeters())
                || !plan.selectedWayKey().equals(request.selectedWayKey())
                || !plan.selectedRange().equals(request.selectedRange())
                || !plan.permissions().equals(request.permissions())
                || !plan.metricFrame().equals(evidence.coordinateFrame())
                || !plan.settingsHash().equals(request.settingsHash())
                || !plan.parameterHash().equals(request.parameterHash())
                || !plan.evidenceHash().equals(evidence.canonicalHash())
                || !request.evidenceSnapshotId().equals(evidence.snapshotId())
                || !request.evidenceContentHash().equals(evidence.canonicalHash())
                || !request.networkSnapshotId().equals(plan.before().snapshotId())
                || !request.networkContentHash().equals(plan.before().canonicalHash())
                || !plan.routeIdentity().equals(route.hypothesis().id())
                || plan.before().semanticWitness() == null) {
            throw new IllegalArgumentException("Fixed inherited-contact benchmark authority is incomplete");
        }
        NetworkSnapshot before = plan.before();
        DetachedWay selected = requireSupportedBoundary(request, before, options.cleanup());
        List<PrimitiveKey> replacement = replacementNodes(route, request, evidence, before, selected);
        Map<PrimitiveKey, DetachedPrimitive> expected = new LinkedHashMap<>(before.primitives());
        for (PrimitiveKey removable : before.closure().removableExistingNodeKeys()) {
            if (!replacement.contains(removable)) expected.remove(removable);
        }
        for (FinalRoutePointId id : route.pointIds()) {
            MetricPoint metric = route.assignments().get(id);
            GeographicPoint geographic = evidence.coordinateFrame().toGeographic(metric);
            if (id instanceof GeneratedCandidatePoint generated) {
                PrimitiveKey key = plannedKey(generated);
                expected.put(key, new DetachedNode(key, geographic, Map.of(), false, true));
            } else if (id instanceof ExistingWayNodeOccurrence existing
                    && before.closure().movableExistingNodeKeys().contains(existing.nodeKey())) {
                DetachedNode old = (DetachedNode) before.primitives().get(existing.nodeKey());
                if (metric.equals(evidence.coordinateFrame().toMetric(old.coordinate()))) geographic = old.coordinate();
                expected.put(existing.nodeKey(), new DetachedNode(existing.nodeKey(), geographic,
                        old.tags(), old.deleted(), old.modified() || !old.coordinate().equals(geographic)));
            }
        }
        expected.put(selected.key(), new DetachedWay(selected.key(), replacement, selected.tags(), false,
                selected.modified() || !selected.nodeKeys().equals(replacement)));
        for (DetachedPrimitive primitive : before.primitives().values()) {
            if (primitive instanceof DetachedWay context && !context.key().equals(selected.key())) {
                if (!context.equals(expected.get(context.key())) || context.nodeKeys().stream()
                        .anyMatch(key -> !before.primitives().get(key).equals(expected.get(key)))) {
                    throw new IllegalArgumentException("Fixed benchmark plan changes contextual geometry or flags");
                }
            }
        }
        NetworkSnapshot after = new NetworkSnapshot(before.snapshotId() + ":proposed:" + route.hypothesis().id(),
                SnapshotRole.PROPOSED_AFTER, before.datasetIdentity(), before.sourceGeneration(),
                before.closure(), expected, proposedWatches(before, expected));
        ValidationReport actual = validation(route.quality(), request.permissions().junctionPolicy(),
                assessFinalTopology(before, expected, request.selectedWayKey(), request.selectedRange(),
                        evidence, capturedHalfWidthMeters));
        if (!after.equals(plan.after()) || !finalPreviewWays(before, expected).equals(plan.finalPreviewWays())
                || !actual.equals(plan.validation()) || inheritedOnly && (!actual.reviewRequired()
                || !actual.findingCodes().contains("inherited-nontransport-contact-review-required")
                || InheritedNonTransportContacts.prove(before, expected, request.selectedWayKey(),
                        request.selectedRange(), evidence, capturedHalfWidthMeters).isEmpty())) {
            throw new IllegalArgumentException(inheritedOnly
                    ? "Native route does not prove the complete inherited review plan"
                    : "Native route does not prove the complete fixed plan");
        }
        if (!inheritedOnly) return actual;
        return validation(route.quality(), request.permissions().junctionPolicy(), finalTopologyFindings(
                before, expected, request.selectedWayKey(), request.selectedRange(), evidence));
    }

    /** Validated proposal before the edit plan's deliberately nonempty write invariant. */
    private record SingleWayDraft(TraceRequest request, EvidenceSnapshot evidence,
            NetworkSnapshot before, NetworkSnapshot after,
            Map<PrimitiveKey, List<GeographicPoint>> preview,
            ValidationReport validation, String routeIdentity) {
        boolean exactPrimitiveValuesUnchanged() {
            return before.primitives().equals(after.primitives())
                    && before.incomingReferrerWatches().equals(after.incomingReferrerWatches());
        }

        AlignmentEditPlan toPlan() {
            return new AlignmentEditPlan(request.selectedWayKey(), request.selectedRange(),
                    before, after, evidence.coordinateFrame(), request.permissions(),
                    request.settingsHash(), evidence.canonicalHash(), request.parameterHash(),
                    routeIdentity, preview, validation, request.disconnectionSource(),
                    disconnections(request, before), disconnectionMode(request));
        }
    }

    private static SingleWayDraft draftSingleWay(LiveBPreviewService.Computed computed,
            int routeIndex) {
        if (computed == null || computed.captured() == null || computed.evidence() == null
                || computed.request() == null || computed.pipeline() == null
                || routeIndex < 0 || routeIndex >= computed.pipeline().routes().size()) {
            throw new IllegalArgumentException("Computed route selection is incomplete");
        }
        LiveBPreviewService.Captured captured = computed.captured();
        ModernTracePipeline.Route route = computed.pipeline().routes().get(routeIndex);
        TraceRequest request = computed.request();
        EvidenceSnapshot evidence = computed.evidence();
        NetworkSnapshot before = captured.network();
        requireInputs(route, request, evidence, captured);
        ManualJunctionEligibility.Decision junction = request.permissions().junctionPolicy()
                != JunctionPolicy.FIXED ? junctionDecision(captured) : null;
        boolean manual = junction != null && junction.manualOnly();
        if (manual && !canSlideOutside(junction)) {
            throw new IllegalArgumentException(junction.manualInstruction());
        }
        DetachedWay selected = requireSupportedBoundary(request, before, captured.cleanup());
        if (manual) {
            route = retainFrozenManualArm(route, computed, junction);
        }
        return draftPrepared(request, evidence, before, computed.options(), computed.pipeline(),
                captured.searchRadiusMeters(), route, selected, junction);
    }

    /**
     * Replays fixed selected-way planning through the ordinary production planner.
     * The frozen request retains the original authority; this boundary never fabricates live capture.
     */
    public AlignmentEditPlan adaptRefined(org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementEngineAdapter.Run computation,
            EvidenceSnapshot evidence,int routeIndex) {
        var parent=computation.reference();var request=computation.request();var actual=computation.finalized().orElseThrow(()->new IllegalArgumentException("No assessed refined output"));
        var execution=computation.execution().orElseThrow(()->new IllegalArgumentException("No actual native execution"));
        execution.requireBinding(parent,request,evidence,parent.editAuthority().network());
        if(!actual.inference().equals(execution.nativeRun().result()))throw new IllegalArgumentException("Finalized output differs from sealed native execution");
        parent.requireBinding(request,evidence,parent.editAuthority().network(),CancellationProbe.NONE);
        if(routeIndex<0||routeIndex>=actual.routes().size()||actual.inference().engine()!=request.engine())
            throw new IllegalArgumentException("Refined route selection differs from actual native result");
        var route=actual.routes().get(routeIndex);
        if(!actual.inference().hypotheses().contains(route.rawHypothesis()))throw new IllegalArgumentException("Refined route lost native provenance");
        for(var entry:route.existingAssignments().entrySet()) {
            var pinned=parent.frozenAnchors().get(entry.getKey().originalOccurrenceIndex());
            if(pinned!=null&&!pinned.equals(entry.getValue()))throw new IllegalArgumentException("Refined route moved a pinned parent anchor");
        }
        requireConsistentFinalQuality(route);
        var options=new ModernTracePipeline.Options(execution.fieldName(),GeometryCleanupConfig.disabled(),"native",0);
        var before=parent.editAuthority().network();
        var selected=requireSupportedBoundary(request,before,options.cleanup(),false,parent);
        return draftPrepared(request,evidence,before,options,actual,request.permissions().ordinaryRadiusMeters(),route,selected,null).toPlan();
    }

    public AlignmentEditPlan adaptFrozen(TraceRequest request, EvidenceSnapshot evidence,
            NetworkSnapshot before, ModernTracePipeline.Options options,
            ModernTracePipeline.Result actual, int routeIndex, double searchRadiusMeters) {
        if (request == null || evidence == null || before == null || options == null || actual == null
                || request.samplerId().endsWith(org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentTraceReference.SAMPLER_SUFFIX)
                || request.permissions().junctionPolicy() != JunctionPolicy.FIXED
                || request.permissions().reconstructIncidentWays()
                || routeIndex < 0 || routeIndex >= actual.routes().size()
                || actual.inference().engine() != request.engine()
                || !request.evidenceSnapshotId().equals(evidence.snapshotId())
                || !request.evidenceContentHash().equals(evidence.canonicalHash())
                || !request.networkSnapshotId().equals(before.snapshotId())
                || !request.networkContentHash().equals(before.canonicalHash())
                || !Double.isFinite(searchRadiusMeters) || searchRadiusMeters <= 0
                || searchRadiusMeters < request.permissions().ordinaryRadiusMeters()) {
            throw new IllegalArgumentException("Frozen disconnection plan source or selection differs");
        }
        ModernTracePipeline.Route route = actual.routes().get(routeIndex);
        requireConsistentFinalQuality(route);
        DetachedWay selected = requireSupportedBoundary(request, before, options.cleanup());
        return draftPrepared(request, evidence, before, options, actual, searchRadiusMeters,
                route, selected, null).toPlan();
    }

    private static SingleWayDraft draftPrepared(TraceRequest request, EvidenceSnapshot evidence,
            NetworkSnapshot before, ModernTracePipeline.Options options, ModernTracePipeline.Result pipeline,
            double searchRadiusMeters, ModernTracePipeline.Route route, DetachedWay selected,
            ManualJunctionEligibility.Decision junction) {
        var disconnectionAuthority = SharedNodeDisconnectionPlanner.forRequest(request, before);
        var disconnected = disconnectionAuthority.replacements();
        boolean manual = junction != null && junction.manualOnly();
        List<PrimitiveKey> replacement = replacementNodes(route, request, evidence, before, selected);

        Map<PrimitiveKey, DetachedPrimitive> afterValues = new LinkedHashMap<>(before.primitives());
        for (PrimitiveKey removable : before.closure().removableExistingNodeKeys()) {
            if (!replacement.contains(removable)) {
                afterValues.remove(removable);
            }
        }
        Set<PrimitiveKey> sharedJunctions = sharedMovableBoundaries(request, before, selected);
        Set<PrimitiveKey> deferredJunctions = request.permissions().junctionPolicy() == JunctionPolicy.REATTACH
                ? sharedJunctions : Set.of();
        for (int index = 0; index < route.pointIds().size(); index++) {
            FinalRoutePointId pointId = route.pointIds().get(index);
            MetricPoint metric = route.assignments().get(pointId);
            GeographicPoint geographic = evidence.coordinateFrame().toGeographic(metric);
            if (pointId instanceof GeneratedCandidatePoint generated) {
                PrimitiveKey planned = plannedKey(generated);
                afterValues.put(planned,
                    new DetachedNode(planned, geographic, Map.of(), false, true));
            } else if (pointId instanceof ExistingWayNodeOccurrence existing
                    && disconnected.containsKey(existing.originalOccurrenceIndex())) {
                putDisconnectedNode(afterValues, disconnected.get(existing.originalOccurrenceIndex()),
                        before, existing, metric, evidence);
            } else if (pointId instanceof ExistingWayNodeOccurrence existing
                    && before.closure().movableExistingNodeKeys().contains(existing.nodeKey())
                    && !deferredJunctions.contains(existing.nodeKey())) {
                DetachedNode old = (DetachedNode) before.primitives().get(existing.nodeKey());
                if (metric.equals(evidence.coordinateFrame().toMetric(old.coordinate()))) {
                    geographic = old.coordinate();
                }
                afterValues.put(existing.nodeKey(), new DetachedNode(existing.nodeKey(), geographic,
                        old.tags(), old.deleted(), old.modified() || !old.coordinate().equals(geographic)));
            }
        }
        boolean wayChanged = !selected.nodeKeys().equals(replacement);
        afterValues.put(selected.key(), new DetachedWay(selected.key(), replacement,
            selected.tags(), false, selected.modified() || wayChanged));
        if (!sharedJunctions.isEmpty()
                && request.permissions().junctionPolicy() == JunctionPolicy.REATTACH) {
            afterValues = applyReattachment(afterValues, before, route, request, evidence,
                    sharedJunctions);
        }
        if (manual) {
            requireSafeManualOutside(before, afterValues, selected, junction, evidence,
                    options.fieldName());
        }
        NetworkSnapshot after = new NetworkSnapshot(
            before.snapshotId() + ":proposed:" + route.hypothesis().id(),
            SnapshotRole.PROPOSED_AFTER, before.datasetIdentity(), before.sourceGeneration(),
            before.closure(), afterValues, proposedWatches(before, afterValues), null,
            disconnectionAuthority.proposedPortReplacements());
        Map<PrimitiveKey, List<GeographicPoint>> preview = finalPreviewWays(before, afterValues);
        FinalTopologyAssessment topology = assessFinalTopology(before, afterValues,
                request.selectedWayKey(), request.selectedRange(), evidence,
                searchRadiusMeters, disconnected, disconnectionAuthority.proposedPortReplacements());
        List<String> topologyFindings = new ArrayList<>(topology.findingCodes());
        if (!disconnected.isEmpty()
                && !SharedNodeDisconnectionPlanner.retainedProductionOwner(pipeline, route)) {
            topologyFindings.add("disconnection-route-support-unavailable");
        }
        if (!sharedJunctions.isEmpty()
                && request.permissions().junctionPolicy() == JunctionPolicy.REATTACH) {
            topologyFindings.addAll(unsupportedSelectedExtensions(before, afterValues, route,
                    request, evidence, options.fieldName(), sharedJunctions));
        }
        ValidationReport validation = validation(route.quality(),
                request.permissions().junctionPolicy(),
                new FinalTopologyAssessment(topologyFindings, topology.contacts()));
        validation = withDisconnectionReview(validation, request);
        return new SingleWayDraft(request, evidence, before, after, preview, validation,
                route.hypothesis().id());
    }

    /** Reuses the exact detached replacement/protection/topology checks for a complete cleanup trial. */
    static org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ImageSupportedRefitter.Validation validateCleanupTrial(
            TraceRequest request,EvidenceSnapshot evidence,NetworkSnapshot before,ModernTracePipeline.Options options,
            TraceHypothesisSet inference,ModernTracePipeline.Route rawParent,ModernTracePipeline.Route route,CancellationProbe cancellation) {
        cancellation.checkpoint();
        try {
            DetachedWay selected=requireSupportedBoundary(request,before,options.cleanup());
            var result=draftPrepared(request,evidence,before,options,new ModernTracePipeline.Result(inference,
                    route.lineage().variant()==ModernTracePipeline.RouteVariant.BASE ? List.of(route) : List.of(rawParent,route)),
                    request.permissions().ordinaryRadiusMeters(),route,selected,null);
            cancellation.checkpoint();
            return result.validation().disposition()==ValidationReport.Disposition.HARD_BLOCKED
                    ? org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ImageSupportedRefitter.Validation.rejected("final-topology-or-protection")
                    : org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ImageSupportedRefitter.Validation.accepted();
        } catch(IllegalArgumentException invalid) {
            return org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ImageSupportedRefitter.Validation.rejected("final-source-or-protection");
        }
    }

    /** Builds one plan from Task4's actual assessed complete parent-backed composition. */
    public AlignmentEditPlan adaptRefinement(
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentTraceReference parent,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentBackedComposer.Assessed assessed,
            EvidenceSnapshot evidence) {
        return adaptRefinement(parent,assessed,evidence,null,Optional.empty());
    }
    public AlignmentEditPlan adaptRefinement(ParentTraceReference parent,ParentBackedComposer.Assessed assessed,
            EvidenceSnapshot evidence,OperationTicket ticket,Optional<RefinementEditOverride> editOverride) {
        editOverride.ifPresent(grant -> grant.requireMatches(ticket,parent));
        return adaptRefinementInternal(parent,assessed,evidence,false,Optional.empty(),Optional.empty(),null,ticket,editOverride);
    }
    /** Same immutable plan contract for an already assessed whole-output postprocessing result. */
    public AlignmentEditPlan adaptPostprocessed(
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentTraceReference parent,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentBackedComposer.Assessed assessed,
            EvidenceSnapshot evidence,org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext work) {
        return adaptPostprocessed(parent,assessed,evidence,work,Optional.empty());
    }
    /** Carries exact inherited plan reasons separately from the newly measured quality. */
    public AlignmentEditPlan adaptPostprocessed(
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentTraceReference parent,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentBackedComposer.Assessed assessed,
            EvidenceSnapshot evidence,org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext work,
            Optional<ValidationReport> inheritedValidation) {
        return adaptPostprocessed(parent,assessed,evidence,work,inheritedValidation,null,Optional.empty());
    }
    public AlignmentEditPlan adaptPostprocessed(ParentTraceReference parent,ParentBackedComposer.Assessed assessed,
            EvidenceSnapshot evidence,org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext work,
            Optional<ValidationReport> inheritedValidation,OperationTicket ticket,Optional<RefinementEditOverride> editOverride) {
        java.util.Objects.requireNonNull(inheritedValidation);
        editOverride.ifPresent(grant -> grant.requireMatches(ticket,parent));
        try(var scope=PostprocessingValidationWork.open(work)) {
            return adaptRefinementInternal(parent,assessed,evidence,true,inheritedValidation,Optional.empty(),null,ticket,editOverride);
        }
    }
    /** Reuses only an opaque producer proof from the exact admitted smoothing source. */
    public AlignmentEditPlan adaptPostprocessed(
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.SmoothingModels.Parent parent,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentBackedComposer.Assessed assessed,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext work,Optional<ValidationReport> inheritedValidation) {
        return adaptPostprocessed(parent,assessed,work,inheritedValidation,Optional.empty());
    }
    public AlignmentEditPlan adaptPostprocessed(SmoothingModels.Parent parent,ParentBackedComposer.Assessed assessed,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext work,
            Optional<ValidationReport> inheritedValidation,Optional<RefinementEditOverride> editOverride) {
        java.util.Objects.requireNonNull(inheritedValidation);
        editOverride.ifPresent(grant -> grant.requireMatches(parent.ticket(),parent.reference()));
        try(var scope=PostprocessingValidationWork.open(work)) {
            var evidenceHash=parent.originalEvidenceHashProof().map(proof->proof.requireMatches(parent.reference().root(),parent.evidence(),parent.nativeFacts().source(),work));
            return adaptRefinementInternal(parent.reference(),assessed,parent.evidence(),true,inheritedValidation,evidenceHash,parent,parent.ticket(),editOverride);
        }
    }
    private AlignmentEditPlan adaptRefinementInternal(
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentTraceReference parent,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentBackedComposer.Assessed assessed,
            EvidenceSnapshot evidence,boolean postprocessing,Optional<ValidationReport> inheritedValidation,
            Optional<String> provedEvidenceHash,SmoothingModels.Parent smoothingParent,OperationTicket ticket,
            Optional<RefinementEditOverride> editOverride) {
        org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentBackedComposer.requireFrozenGeometryPreserved(parent,assessed.candidate());
        var root=parent.editAuthority();var request=root.request();var before=root.network();
        if (parent.operationBinding().isPresent()) RefinementEditOverride.requireOperation(ticket,parent);
        parent.root().requireAcquisitionEvidence(evidence);
        boolean strictWithoutSelectedSlots=postprocessing&&smoothingParent==null;
        if(assessed.quality().disposition()==FinalGeometryEvaluator.Disposition.HARD_BLOCKED
                ||assessed.topologyFindings().stream().anyMatch(finding->strictWithoutSelectedSlots||blocksTopology(finding))
                ||inheritedValidation.filter(v->v.disposition()==ValidationReport.Disposition.HARD_BLOCKED).isPresent())throw new IllegalArgumentException("Refinement final geometry is blocked");
        if(!assessed.copies().isEmpty())throw new IllegalArgumentException("Refinement copy destinations need a qualified plan adapter");
        var composed=assessed.candidate();var ids=composed.pointIds();var assignments=composed.assignments();
        var selected=(DetachedWay)before.primitives().get(request.selectedWayKey());
        var authority=SharedNodeDisconnectionPlanner.forRequest(request,before);
        var replacement=replacementNodes(ids,assignments,composed.id(),request,evidence,before,selected,true,authority);
        var afterValues=new LinkedHashMap<PrimitiveKey,DetachedPrimitive>(before.primitives());
        for(var removable:before.closure().removableExistingNodeKeys()) {
            PostprocessingValidationWork.visit();if(!refinementReplacementContains(replacement,removable))afterValues.remove(removable);
        }
        for(var id:ids) {
            PostprocessingValidationWork.visit();
            var metric=assignments.get(id);var geographic=evidence.coordinateFrame().toGeographic(metric);
            if(id instanceof GeneratedCandidatePoint generated)afterValues.put(plannedKey(generated),new DetachedNode(plannedKey(generated),geographic,Map.of(),false,true));
            else if(id instanceof ExistingWayNodeOccurrence existing&&before.closure().movableExistingNodeKeys().contains(existing.nodeKey())) {
                var old=(DetachedNode)before.primitives().get(existing.nodeKey());
                if(metric.equals(evidence.coordinateFrame().toMetric(old.coordinate())))geographic=old.coordinate();
                afterValues.put(existing.nodeKey(),new DetachedNode(existing.nodeKey(),geographic,old.tags(),old.deleted(),old.modified()||!old.coordinate().equals(geographic)));
            }
        }
        afterValues.put(selected.key(),new DetachedWay(selected.key(),replacement,selected.tags(),false,selected.modified()||!selected.nodeKeys().equals(replacement)));
        boolean editOverrideUsed = verifyRefinementDisplacement(before,afterValues,(DetachedWay) afterValues.get(selected.key()),
                selected,request.selectedRange(),ids,evidence,request.permissions().ordinaryRadiusMeters(),editOverride);
        var topology=assessFinalTopology(before,afterValues,selected.key(),request.selectedRange(),evidence,request.permissions().ordinaryRadiusMeters(),Map.of(),Map.of());
        if(smoothingParent!=null)topology=validateSmoothingContacts(smoothingParent,composed,afterValues,topology);
        if(topology.findingCodes().stream().anyMatch(finding->strictWithoutSelectedSlots||blocksTopology(finding)))
            throw new IllegalArgumentException("Refinement final topology is blocked");
        var findings=assessed.quality().findings().stream().peek(meteredValue -> PostprocessingValidationWork.visit()).map(f->"refinement-final:"+f.code().name()).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        findings.addAll(topology.findingCodes());
        inheritedValidation.ifPresent(v->{PostprocessingValidationWork.charge(v.findingCodes().size());findings.addAll(v.findingCodes());});
        var disposition=assessed.quality().disposition()==FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED
                ||!topology.findingCodes().isEmpty()
                ||inheritedValidation.filter(v->v.disposition()==ValidationReport.Disposition.REVIEW_REQUIRED).isPresent()
            ?ValidationReport.Disposition.REVIEW_REQUIRED:ValidationReport.Disposition.APPLICABLE;
        if(editOverrideUsed) {
            disposition=ValidationReport.Disposition.REVIEW_REQUIRED;
            if(!findings.contains(RefinementEditOverride.REVIEW_FINDING))findings.add(RefinementEditOverride.REVIEW_FINDING);
        }
        if(request.permissions().junctionPolicy()!=JunctionPolicy.FIXED){disposition=ValidationReport.Disposition.REVIEW_REQUIRED;findings.add("network-review-required");}
        var after=new NetworkSnapshot(before.snapshotId()+":refinement:"+composed.id(),SnapshotRole.PROPOSED_AFTER,before.datasetIdentity(),before.sourceGeneration(),
            before.closure(),afterValues,proposedWatches(before,afterValues),null);
        var frame = root.evidence().coordinateFrame();
        var evidenceHash = provedEvidenceHash.orElseGet(() -> postprocessingEvidenceHash(evidence));
        var validation = new ValidationReport(disposition, findings);
        var chordFacts = request.geometryMode() == AlignmentMode.MOVE_EXISTING_NODES
                ? LegacyMoveChordAuthority.derive(before, after, selected, request.selectedRange(), frame, request.permissions())
                : null;
        MoveChordPermit chordPermit = null;
        if (chordFacts != null) {
            RefinementEditOverride.requireOperation(ticket, parent);
            if (!chordFacts.overRadiusOccurrences().isEmpty() && editOverride.isEmpty())
                throw new IllegalArgumentException("Move chord requires this operation's edit-limit grant");
            chordPermit = new MoveChordPermit(before, after, ticket,
                    new MoveChordPermit.Identity(selected.key(), request.selectedRange(), frame, request.permissions(),
                            request.settingsHash(), evidenceHash, request.parameterHash(), composed.id(), validation, chordFacts));
        }
        return new AlignmentEditPlan(selected.key(),request.selectedRange(),before,after,frame,request.permissions(),request.settingsHash(),evidenceHash,
            request.parameterHash(),composed.id(),finalPreviewWays(before,afterValues),validation,null,Map.of(),null,chordFacts,chordPermit);
    }

    /** Checks materialized identities and coordinates independently of the composition assessment. */
    private static boolean verifyRefinementDisplacement(NetworkSnapshot before,Map<PrimitiveKey,DetachedPrimitive> after,
            DetachedWay proposed,DetachedWay selected,OccurrenceRange range,List<FinalRoutePointId> pointIds,EvidenceSnapshot evidence,
            double radius,Optional<RefinementEditOverride> editOverride) {
        var frame = evidence.coordinateFrame();
        List<MetricPoint> originalPolyline = null;
        for (int index = 0; index < pointIds.size(); index++) {
            PostprocessingValidationWork.visit();
            if (!(pointIds.get(index) instanceof ExistingWayNodeOccurrence occurrence)) continue;
            var key = proposed.nodeKeys().get(range.firstIndex() + index);
            if (!key.equals(occurrence.nodeKey()) || !(before.primitives().get(key) instanceof DetachedNode original)
                    || !(after.get(key) instanceof DetachedNode target)) {
                throw new IllegalArgumentException("Refinement materialization changed an existing occurrence's identity");
            }
            if (original.coordinate().equals(target.coordinate())) continue;
            var targetPoint = frame.toMetric(target.coordinate());
            double displacement = frame.toMetric(original.coordinate()).distanceTo(targetPoint);
            if (!RefinementEditOverride.exceedsOrdinaryRadius(displacement,radius)) continue;
            if (editOverride.filter(grant -> grant.permitsBeyondOrdinaryRadius(occurrence,displacement)).isEmpty()) {
                throw new IllegalArgumentException("Refinement materialization exceeds node displacement authority");
            }
            if (originalPolyline == null) {
                originalPolyline = new ArrayList<>(range.size());
                for (int sourceIndex = range.firstIndex(); sourceIndex <= range.lastIndex(); sourceIndex++) {
                    PostprocessingValidationWork.visit();
                    var node = (DetachedNode) before.primitives().get(selected.nodeKeys().get(sourceIndex));
                    originalPolyline.add(frame.toMetric(node.coordinate()));
                }
            }
            if (RefinementEditOverride.exceedsOrdinaryRadius(ParentBackedComposer.distanceToPolyline(targetPoint,originalPolyline),radius)) {
                throw new IllegalArgumentException("Refinement materialization exceeds the original polyline radius");
            }
        }
        return originalPolyline != null;
    }

    /** Builds one exact plan from ordered, candidate-owned interval geometry. */
    AlignmentEditPlan adaptComposite(IntervalTraceBatch batch, List<FinalRoutePointId> ids,
            Map<FinalRoutePointId, MetricPoint> assignments, String identity,
            List<String> routeFindings, Map<Integer, Integer> routeChoices) {
        return draftComposite(batch,ids,assignments,identity,routeFindings,routeChoices).toPlan();
    }

    /** Validates the complete unchanged interval graph without manufacturing an identity plan. */
    FinalSelection unchangedComposite(IntervalTraceBatch batch,List<FinalRoutePointId> ids,
            Map<FinalRoutePointId,MetricPoint> assignments,String identity,List<String> findings,Map<Integer,Integer> choices) {
        var draft=draftComposite(batch,ids,assignments,identity,findings,choices);
        if(!draft.exactPrimitiveValuesUnchanged()||!draft.preview().isEmpty()||!draft.validation().applicable()
                ||!draft.after().proposedPortReplacements().isEmpty()||!draft.request().permissions().sharedNodeDisconnectionIntent().isEmpty())
            throw new IllegalArgumentException("Interval graph is not a validated unchanged selection");
        return new FinalSelection(draft.request(),draft.before(),draft.validation());
    }

    private SingleWayDraft draftComposite(IntervalTraceBatch batch,List<FinalRoutePointId> ids,
            Map<FinalRoutePointId,MetricPoint> assignments,String identity,List<String> routeFindings,Map<Integer,Integer> routeChoices) {
        TraceRequest request = batch.fullRequest();
        EvidenceSnapshot evidence = batch.evidence();
        NetworkSnapshot before = batch.network();
        var disconnectionAuthority = SharedNodeDisconnectionPlanner.forRequest(request, before);
        var disconnected = disconnectionAuthority.replacements();
        if (ids == null || ids.size() < 2 || assignments == null
                || !assignments.keySet().equals(new LinkedHashSet<>(ids))
                || identity == null || identity.isBlank() || routeFindings == null
                || !request.evidenceContentHash().equals(evidence.canonicalHash())
                || !request.networkContentHash().equals(before.canonicalHash())) {
            throw new IllegalArgumentException("Composite candidate and frozen inputs do not match");
        }
        DetachedWay selected = requireCompositeBoundary(request, before,
                batch.options().cleanup(), ids, assignments, evidence,
                batch.partition(), disconnectionAuthority);
        List<PrimitiveKey> replacement = replacementNodes(ids, assignments, identity,
                request, evidence, before, selected, true, disconnectionAuthority);
        Map<PrimitiveKey, DetachedPrimitive> afterValues = new LinkedHashMap<>(before.primitives());
        for (PrimitiveKey removable : before.closure().removableExistingNodeKeys()) {
            if (!replacement.contains(removable)) afterValues.remove(removable);
        }
        Set<PrimitiveKey> sharedJunctions = sharedMovableBoundaries(request, before, selected);
        Set<PrimitiveKey> deferredJunctions = request.permissions().junctionPolicy()
                == JunctionPolicy.REATTACH ? sharedJunctions : Set.of();
        for (FinalRoutePointId id : ids) {
            GeographicPoint geographic = evidence.coordinateFrame().toGeographic(assignments.get(id));
            if (id instanceof GeneratedCandidatePoint generated) {
                PrimitiveKey key = plannedKey(generated);
                afterValues.put(key, new DetachedNode(key, geographic, Map.of(), false, true));
            } else if (id instanceof ExistingWayNodeOccurrence existing
                    && disconnected.containsKey(existing.originalOccurrenceIndex())) {
                putDisconnectedNode(afterValues, disconnected.get(existing.originalOccurrenceIndex()),
                        before, existing, assignments.get(id), evidence);
            } else if (id instanceof ExistingWayNodeOccurrence existing
                    && before.closure().movableExistingNodeKeys().contains(existing.nodeKey())
                    && !deferredJunctions.contains(existing.nodeKey())) {
                DetachedNode old = (DetachedNode) before.primitives().get(existing.nodeKey());
                if (assignments.get(id).equals(
                        evidence.coordinateFrame().toMetric(old.coordinate()))) {
                    geographic = old.coordinate();
                }
                afterValues.put(existing.nodeKey(), new DetachedNode(existing.nodeKey(), geographic,
                        old.tags(), old.deleted(), old.modified() || !old.coordinate().equals(geographic)));
            }
        }
        boolean wayChanged = !selected.nodeKeys().equals(replacement);
        afterValues.put(selected.key(), new DetachedWay(selected.key(), replacement,
                selected.tags(), false, selected.modified() || wayChanged));
        if (!sharedJunctions.isEmpty()
                && request.permissions().junctionPolicy() == JunctionPolicy.REATTACH) {
            afterValues = applyReattachment(afterValues, before, ids, assignments,
                    request, evidence, sharedJunctions);
        }
        DetachedWay proposedSelected = (DetachedWay) afterValues.get(selected.key());
        int selectedFirst = request.selectedRange().firstIndex();
        List<PrimitiveKey> finalSelectedKeys = proposedSelected.nodeKeys().subList(
                selectedFirst, selectedFirst + ids.size());
        var originalSubdivisions = OriginalSourceSubdivisionVerifier.verify(batch, ids, assignments,
                finalSelectedKeys, afterValues, routeChoices);
        List<String> geometryFindings = new ArrayList<>(compositeBacktrackFindings(
                before, afterValues, selected, finalSelectedKeys, evidence));
        geometryFindings.addAll(assessFinalTopology(before, afterValues, request.selectedWayKey(),
                request.selectedRange(), evidence, request.permissions().ordinaryRadiusMeters(),
                disconnected, disconnectionAuthority.proposedPortReplacements()).findingCodes());
        Predicate<String> hardFinding = finding -> finding.startsWith("final-topology:")
                || finding.equals("modern-final:ADJACENT_BACKTRACK")
                || finding.equals("modern-final:TERMINAL_OVERSHOOT");
        var retainedNativeBody = geometryFindings.stream().anyMatch(hardFinding)
                ? Set.<NativeInteriorSupportVerifier.Edge>of()
                : NativeInteriorSupportVerifier.verify(batch, ids, assignments,
                        finalSelectedKeys, afterValues, routeChoices);
        requireCompositeChangedSupport(before, afterValues, selected, evidence,
                batch.options().fieldName(), terminalUncertaintyEndpoints(batch, afterValues, routeChoices),
                originalSubdivisions, retainedNativeBody, disconnected);
        NetworkSnapshot after = new NetworkSnapshot(before.snapshotId() + ":proposed:" + identity,
                SnapshotRole.PROPOSED_AFTER, before.datasetIdentity(), before.sourceGeneration(),
                before.closure(), afterValues, proposedWatches(before, afterValues), null,
                disconnectionAuthority.proposedPortReplacements());
        List<String> findings = new ArrayList<>(routeFindings);
        findings.addAll(geometryFindings);
        ValidationReport.Disposition disposition = findings.stream().anyMatch(hardFinding)
                ? ValidationReport.Disposition.HARD_BLOCKED
                : findings.isEmpty() ? ValidationReport.Disposition.APPLICABLE
                        : ValidationReport.Disposition.REVIEW_REQUIRED;
        if (request.permissions().junctionPolicy() != JunctionPolicy.FIXED
                && disposition != ValidationReport.Disposition.HARD_BLOCKED) {
            disposition = ValidationReport.Disposition.REVIEW_REQUIRED;
            findings.add("network-review-required");
        }
        return new SingleWayDraft(request,evidence,before,after,finalPreviewWays(before,afterValues),
                withDisconnectionReview(new ValidationReport(disposition,findings),request),identity);
    }

    private static ValidationReport withDisconnectionReview(ValidationReport validation, TraceRequest request) {
        if (request.permissions().sharedNodeDisconnectionIntent().isEmpty()
                || validation.disposition() == ValidationReport.Disposition.HARD_BLOCKED) return validation;
        List<String> findings = new ArrayList<>(validation.findingCodes());
        findings.add("shared-node-disconnection-review-required");
        return new ValidationReport(ValidationReport.Disposition.REVIEW_REQUIRED, findings);
    }

    static List<String> compositeBacktrackFindings(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, DetachedWay source,
            List<PrimitiveKey> finalSelectedKeys, EvidenceSnapshot evidence) {
        DetachedWay proposed = (DetachedWay) after.get(source.key());
        boolean trueWayEnd = finalSelectedKeys.get(finalSelectedKeys.size() - 1)
                .equals(proposed.nodeKeys().get(proposed.nodeKeys().size() - 1));
        List<MetricPoint> points = finalSelectedKeys.stream().map(key -> metric(after, key, evidence)).toList();
        List<String> findings = new ArrayList<>();
        for (var finding : FinalGeometryEvaluator.backtrackFindings(points)) {
            if (finding.code() == FinalGeometryEvaluator.FindingCode.TERMINAL_OVERSHOOT && !trueWayEnd) continue;
            boolean changed = false;
            for (int index = finding.firstVertex() + 1; index <= finding.lastVertex(); index++) {
                changed |= !unchangedSelectedEdge(before, after, source,
                        finalSelectedKeys.get(index - 1), finalSelectedKeys.get(index));
            }
            if (changed) findings.add("modern-final:" + finding.code().name());
        }
        return List.copyOf(findings);
    }

    private static void requireCompositeChangedSupport(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, DetachedWay source,
            EvidenceSnapshot evidence, String fieldName, Set<PrimitiveKey> terminalEndpoints,
            Set<OriginalSourceSubdivisionVerifier.Edge> originalSubdivisions,
            Set<NativeInteriorSupportVerifier.Edge> retainedNativeBody,
            Map<Integer, PrimitiveKey> disconnections) {
        var field = evidence.fields().get(fieldName);
        if (field == null) throw new IllegalArgumentException("Composite image field is unavailable");
        double pitch = evidence.resolution().effectivePitchMeters();
        ImageCostField image = new ImageCostField(field, evidence.transform(),
                evidence.decisionRegion(), pitch);
        DetachedWay proposed = (DetachedWay) after.get(source.key());
        for (int i = 1; i < proposed.nodeKeys().size(); i++) {
            PrimitiveKey left = proposed.nodeKeys().get(i - 1);
            PrimitiveKey right = proposed.nodeKeys().get(i);
            boolean fromEndpoint = terminalEndpoints.contains(left);
            boolean toEndpoint = terminalEndpoints.contains(right);
            double uncertainty = fromEndpoint || toEndpoint
                    ? constantNativeTerminalUncertainty(evidence.resolution()) : 0.0;
            boolean reverse = uncertainty > 0.0 && toEndpoint && !fromEndpoint;
            if (!unchangedSelectedEdge(before, after, source, left, right, disconnections)
                    && !originalSubdivisions.contains(new OriginalSourceSubdivisionVerifier.Edge(left, right))
                    && !retainedNativeBody.contains(new NativeInteriorSupportVerifier.Edge(left, right))
                    && unsupportedBoundaryConnector(image, List.of(),
                            metric(after, reverse ? right : left, evidence),
                            metric(after, reverse ? left : right, evidence),
                            pitch, uncertainty)) {
                throw new CompositeLocalSupportException(left, right);
            }
        }
    }

    /** Grants localization uncertainty only to an unchanged ordinary selected endpoint. */
    static Set<PrimitiveKey> terminalUncertaintyEndpoints(IntervalTraceBatch batch,
            Map<PrimitiveKey, DetachedPrimitive> after, Map<Integer, Integer> choices) {
        Set<PrimitiveKey> eligible = new LinkedHashSet<>();
        DetachedWay selected = (DetachedWay) batch.network().primitives()
                .get(batch.fullRequest().selectedWayKey());
        for (int i = 0; i < batch.runs().size(); i++) {
            var run = batch.runs().get(i);
            if (run.routes().isEmpty()) continue;
            int routeIndex = choices.getOrDefault(i, 0);
            if (routeIndex < 0 || routeIndex >= run.routes().size()) {
                throw new IllegalArgumentException("Endpoint route choice exceeds captured alternatives");
            }
            var quality = run.routes().get(routeIndex).quality();
            if (quality.disposition() == FinalGeometryEvaluator.Disposition.HARD_BLOCKED
                    || quality.has(FinalGeometryEvaluator.FindingCode.UNSUPPORTED_TERMINAL_KINK)) continue;
            for (var boundary : List.of(run.interval().startBoundary(), run.interval().endBoundary())) {
                PrimitiveKey key = boundary.nodeKey();
                if (isOuterSelectedEndpoint(boundary, batch.fullRequest(), selected)
                        && batch.network().primitives().get(key) instanceof DetachedNode original
                        && after.get(key) instanceof DetachedNode proposed
                        && original.coordinate().equals(proposed.coordinate())) {
                    eligible.add(key);
                }
            }
        }
        return Set.copyOf(eligible);
    }

    /** An interval label cannot grant authority over an interior or mismatched occurrence. */
    static boolean isOuterSelectedEndpoint(
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                    .SelectedWayIntervalPartitioner.BoundaryConstraint boundary,
            TraceRequest request, DetachedWay selected) {
        int index = boundary.occurrenceIndex();
        return boundary.kind() == org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                        .SelectedWayIntervalPartitioner.BoundaryKind.SELECTED_ENDPOINT
                && (index == request.selectedRange().firstIndex()
                        || index == request.selectedRange().lastIndex())
                && index < selected.nodeKeys().size()
                && selected.nodeKeys().get(index).equals(boundary.nodeKey());
    }

    /** Spatially varying or unobserved native resolution supplies no endpoint margin. */
    static double constantNativeTerminalUncertainty(
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceResolution resolution) {
        double nativePitch = resolution.nativePitchMeters().orElse(0.0);
        return nativePitch > 0.0 && resolution.spatialPitchSamples().stream().allMatch(sample ->
                sample.nativePitchMeters().isPresent()
                        && sample.nativePitchMeters().getAsDouble() == nativePitch)
                ? nativePitch : 0.0;
    }

    static final class CompositeLocalSupportException extends IllegalArgumentException {
        private final PrimitiveKey left;
        private final PrimitiveKey right;
        CompositeLocalSupportException(PrimitiveKey left, PrimitiveKey right) {
            super("Changed composite span lacks direct support");
            this.left = left;
            this.right = right;
        }
        PrimitiveKey left() { return left; }
        PrimitiveKey right() { return right; }
    }

    private static void requireInputs(ModernTracePipeline.Route route, TraceRequest request,
            EvidenceSnapshot evidence, LiveBPreviewService.Captured captured) {
        NetworkSnapshot before = captured.network();
        if (route == null || before == null || captured.specification() == null
                || captured.settingsHash() == null || captured.settingsHash().isBlank()
                || captured.parameterHash() == null || captured.parameterHash().isBlank()
                || captured.engine() != request.engine()
                || !captured.settingsHash().equals(request.settingsHash())
                || !captured.parameterHash().equals(request.parameterHash())
                || !captured.specification().selectedWayKey().equals(request.selectedWayKey())
                || !captured.specification().selectedRange().equals(request.selectedRange())
                || !captured.specification().permissions().equals(request.permissions())
                || !request.evidenceSnapshotId().equals(evidence.snapshotId())
                || !request.evidenceContentHash().equals(evidence.canonicalHash())
                || !request.networkSnapshotId().equals(before.snapshotId())
                || !request.networkContentHash().equals(before.canonicalHash())
                || !route.hypothesis().id().equals(route.quality().id())) {
            throw new IllegalArgumentException(
                "Final route, snapshots, and effective identities do not match");
        }
        requireConsistentFinalQuality(route);
    }

    private static void requireConsistentFinalQuality(ModernTracePipeline.Route route) {
        if (route.quality().disposition() == FinalGeometryEvaluator.Disposition.APPLICABLE
                    && !route.quality().findings().isEmpty()) {
            throw new IllegalArgumentException("Inconsistent final route cannot form a plan");
        }
    }

    private static ManualJunctionEligibility.Decision junctionDecision(
            LiveBPreviewService.Captured captured) {
        return captured.junctionDecision() != null ? captured.junctionDecision()
                : ManualJunctionEligibility.evaluate(captured.network(), captured.specification());
    }

    private static boolean canSlideOutside(ManualJunctionEligibility.Decision junction) {
        return junction.reason() == ManualJunctionEligibility.Reason.PARTICIPATING_RELATION
                || junction.reason() == ManualJunctionEligibility.Reason.AFFECTED_NODE_TAGGED
                || junction.reason() == ManualJunctionEligibility.Reason.AFFECTED_NODE_RELATION
                || junction.reason() == ManualJunctionEligibility.Reason.LEGACY_POLICY;
    }

    private static ModernTracePipeline.Route retainFrozenManualArm(ModernTracePipeline.Route route,
            LiveBPreviewService.Computed computed,
            ManualJunctionEligibility.Decision junction) {
        List<FinalRoutePointId> ids = route.pointIds();
        int first = -1;
        int last = -1;
        for (int index = 0; index < ids.size(); index++) {
            if (ids.get(index) instanceof ExistingWayNodeOccurrence existing
                    && junction.affectedNodes().contains(existing.nodeKey())) {
                first = first < 0 ? index : first;
                last = index;
            }
        }
        if (first < 0 || last <= first) {
            throw new IllegalArgumentException("Final route omits the fixed manual junction arm");
        }
        List<FinalRoutePointId> kept = new ArrayList<>();
        List<MetricPoint> positions = new ArrayList<>();
        List<ObservationOwnership> support = new ArrayList<>();
        Map<FinalRoutePointId, MetricPoint> assignments = new LinkedHashMap<>();
        Map<FinalRoutePointId, ObservationOwnership> ownership = new LinkedHashMap<>();
        Map<Integer, MetricPoint> protectedAssignments = new LinkedHashMap<>();
        for (int index = 0; index < ids.size(); index++) {
            FinalRoutePointId id = ids.get(index);
            if (index > first && index < last
                    && !(id instanceof ExistingWayNodeOccurrence existing
                            && junction.affectedNodes().contains(existing.nodeKey()))) {
                continue;
            }
            MetricPoint point = route.assignments().get(id);
            ObservationOwnership source = route.sourceOwnership().get(id);
            int outputIndex = kept.size();
            kept.add(id);
            positions.add(point);
            support.add(source);
            assignments.put(id, point);
            ownership.put(id, source);
            if (id instanceof ExistingWayNodeOccurrence existing
                    && computed.captured().network().closure().protectedExistingNodeKeys()
                            .contains(existing.nodeKey())) {
                protectedAssignments.put(outputIndex, point);
            }
        }
        if (kept.size() == ids.size()) {
            return route;
        }
        EvidenceSnapshot evidence = computed.evidence();
        double pitch = evidence.resolution().effectivePitchMeters();
        var field = evidence.fields().get(computed.options().fieldName());
        if (field == null) {
            throw new IllegalArgumentException("Final manual-junction image field is unavailable");
        }
        ImageCostField image = new ImageCostField(field, evidence.transform(),
                evidence.decisionRegion(), pitch);
        TraceHypothesis original = route.hypothesis();
        TraceHypothesis finalHypothesis = new TraceHypothesis(original.id(),
                original.branchSignature(), positions, support, original.objective(),
                original.posteriorProbability(), original.diagnostics());
        FinalGeometryEvaluator.Result quality = new FinalGeometryEvaluator().evaluate(
                new FinalGeometryEvaluator.Request(original.id(), positions, kept, image, pitch,
                        protectedAssignments, List.of(), route.geometryChanged(),
                        computed.pipeline().inference().status()
                                == TraceHypothesisSet.Status.AMBIGUOUS,
                        computed.pipeline().inference().alternativesTruncated(),
                        computed.pipeline().inference().status()
                                == TraceHypothesisSet.Status.RESOURCE_LIMIT));
        ModernTracePipeline.RouteLineage lineage=route.lineage();
        if(lineage.variant()!=ModernTracePipeline.RouteVariant.BASE) {
            Map<FinalRoutePointId,Integer> slots=new LinkedHashMap<>();
            for(int i=0;i<kept.size();i++)slots.put(kept.get(i),i);
            Map<Integer,Integer> origins=new LinkedHashMap<>();
            for(var entry:lineage.nativeAliases().entrySet()) {
                Integer slot=slots.get(route.pointIds().get(entry.getValue()));
                if(slot!=null)origins.put(entry.getKey(),slot);
            }
            lineage=new ModernTracePipeline.RouteLineage(lineage.nativeParentId(),lineage.variant(),origins);
            var sourceBudget=new ImageCostField.SegmentSupportBudget(8_000_000);
            for(int i=1;i<positions.size();i++)if(image.certifySegmentSupport(positions.get(i-1),positions.get(i),
                    sourceBudget,CancellationProbe.NONE)!=ImageCostField.SegmentSupport.COMPLETE)
                throw new IllegalArgumentException("Reconstructed smoothed manual arm lacks exact source cells");
            if(quality.disposition()==FinalGeometryEvaluator.Disposition.HARD_BLOCKED)
                throw new IllegalArgumentException("Reconstructed smoothed manual arm is unsafe");
            quality=new FinalGeometryEvaluator.Result(quality.id(),FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED,quality.findings(),
                    quality.totalLengthMeters(),quality.directlySupportedLengthMeters(),quality.worstUnsupportedSpanMeters(),
                    quality.meanImageCenterCost(),quality.bendPreservingRoughness());
        }
        return new ModernTracePipeline.Route(route.rawHypothesis(), finalHypothesis, kept,
                assignments, ownership, quality, route.cleanupStatus(), route.geometryChanged(),lineage);
    }

    private static void requireSafeManualOutside(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, DetachedWay selected,
            ManualJunctionEligibility.Decision junction, EvidenceSnapshot evidence,
            String fieldName) {
        if (junction.affectedNodes().isEmpty()
                || !(after.get(selected.key()) instanceof DetachedWay proposed)) {
            throw new IllegalArgumentException("The manual junction footprint is incomplete");
        }
        for (PrimitiveKey node : junction.affectedNodes()) {
            if (!before.primitives().get(node).equals(after.get(node))) {
                throw new IllegalArgumentException("The manual junction footprint would move");
            }
        }
        for (Map.Entry<PrimitiveKey, DetachedPrimitive> entry : before.primitives().entrySet()) {
            if (entry.getValue() instanceof DetachedWay && !entry.getKey().equals(selected.key())
                    && !entry.getValue().equals(after.get(entry.getKey()))) {
                throw new IllegalArgumentException("An incident way would change at the manual junction");
            }
        }
        int first = -1;
        int last = -1;
        for (int index = 0; index < selected.nodeKeys().size(); index++) {
            if (junction.affectedNodes().contains(selected.nodeKeys().get(index))) {
                first = first < 0 ? index : first;
                last = index;
            }
        }
        if (first < 0 || last <= first) {
            throw new IllegalArgumentException("The selected manual junction arm has no fixed span");
        }
        int proposedFirst = proposed.nodeKeys().indexOf(selected.nodeKeys().get(first));
        int proposedLast = proposed.nodeKeys().indexOf(selected.nodeKeys().get(last));
        if (proposedFirst < 0 || proposedLast < proposedFirst
                || !proposed.nodeKeys().subList(proposedFirst, proposedLast + 1)
                        .equals(selected.nodeKeys().subList(first, last + 1))) {
            throw new IllegalArgumentException("The selected manual junction arm would change");
        }
        if (selected.equals(proposed) && selected.nodeKeys().stream()
                .allMatch(key -> before.primitives().get(key).equals(after.get(key)))) {
            throw new IllegalArgumentException("No safe slide remains outside the manual junction");
        }
        var field = evidence.fields().get(fieldName);
        if (field == null) {
            throw new IllegalArgumentException("Final connector source evidence is unavailable");
        }
        double pitch = evidence.resolution().effectivePitchMeters();
        ImageCostField image = new ImageCostField(field, evidence.transform(),
                evidence.decisionRegion(), pitch);
        if (first > 0 && (proposedFirst == 0 || unsupportedChangedConnector(before, after,
                selected, proposed.nodeKeys().get(proposedFirst - 1),
                proposed.nodeKeys().get(proposedFirst), evidence, image, pitch))) {
            throw new IllegalArgumentException("The final manual-junction connector lacks direct support");
        }
        if (last < selected.nodeKeys().size() - 1
                && (proposedLast == proposed.nodeKeys().size() - 1
                    || unsupportedChangedConnector(before, after, selected,
                            proposed.nodeKeys().get(proposedLast),
                            proposed.nodeKeys().get(proposedLast + 1), evidence, image, pitch))) {
            throw new IllegalArgumentException("The final manual-junction connector lacks direct support");
        }
    }

    private static boolean unsupportedChangedConnector(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, DetachedWay selected,
            PrimitiveKey first, PrimitiveKey second, EvidenceSnapshot evidence,
            ImageCostField image, double pitch) {
        return !unchangedSelectedEdge(before, after, selected, first, second)
                && unsupportedBoundaryConnector(image, List.of(),
                        metric(after, first, evidence), metric(after, second, evidence), pitch);
    }

    private static DetachedWay requireSupportedBoundary(
            TraceRequest request, NetworkSnapshot before, GeometryCleanupConfig cleanup) {
        return requireSupportedBoundary(request, before, cleanup, false);
    }

    private static DetachedWay requireCompositeBoundary(TraceRequest request,
            NetworkSnapshot before, GeometryCleanupConfig cleanup,
            List<FinalRoutePointId> ids, Map<FinalRoutePointId, MetricPoint> assignments,
            EvidenceSnapshot evidence,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                    .SelectedWayIntervalPartitioner.Partition partition,
            SharedNodeDisconnectionPlanner.Authority disconnections) {
        DetachedWay selected = (DetachedWay) before.primitives().get(request.selectedWayKey());
        if (selected == null || partition == null
                || !partition.selectedWayKey().equals(selected.key())
                || !partition.selectedRange().equals(request.selectedRange())) {
            throw new IllegalArgumentException("Composite original-node authority is unavailable");
        }
        Set<Integer> fixedOccurrences = new LinkedHashSet<>();
        for (var island : partition.fixedIslands()) {
            for (int index = island.range().firstIndex(); index <= island.range().lastIndex(); index++) {
                fixedOccurrences.add(index);
            }
        }
        int expected = request.selectedRange().firstIndex();
        for (FinalRoutePointId id : ids) {
            if (!(id instanceof ExistingWayNodeOccurrence occurrence)) continue;
            int index = occurrence.originalOccurrenceIndex();
            if (index < expected || index > request.selectedRange().lastIndex()
                    || java.util.stream.IntStream.range(expected, index).anyMatch(skipped ->
                            !before.closure().removableExistingNodeKeys()
                                    .contains(selected.nodeKeys().get(skipped)))
                    || !occurrence.wayKey().equals(selected.key())
                    || !occurrence.nodeKey().equals(selected.nodeKeys().get(index))
                    || !(before.primitives().get(occurrence.nodeKey()) instanceof DetachedNode node)
                    || (!before.closure().movableExistingNodeKeys().contains(occurrence.nodeKey())
                            && !disconnections.mayPosition(index)
                            || fixedOccurrences.contains(index))
                            && !evidence.coordinateFrame().toMetric(node.coordinate())
                                    .equals(assignments.get(id))) {
                throw new IllegalArgumentException(
                        "Composite original occurrence exceeds its captured movement authority");
            }
            expected = index + 1;
        }
        if (java.util.stream.IntStream.rangeClosed(expected,
                request.selectedRange().lastIndex()).anyMatch(skipped ->
                        !before.closure().removableExistingNodeKeys()
                                .contains(selected.nodeKeys().get(skipped)))) {
            throw new IllegalArgumentException("Composite plan omitted an original selected node");
        }
        return requireSupportedBoundary(request, before, cleanup, true);
    }

    private static DetachedWay requireSupportedBoundary(
            TraceRequest request, NetworkSnapshot before, GeometryCleanupConfig cleanup,
            boolean exactOriginalComposite) {
        return requireSupportedBoundary(request,before,cleanup,exactOriginalComposite,null);
    }

    private static DetachedWay requireSupportedBoundary(TraceRequest request,NetworkSnapshot before,
            GeometryCleanupConfig cleanup,boolean exactOriginalComposite,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentTraceReference parent) {
        ClosureDescriptor closure = before.closure();
        if (before.role() != SnapshotRole.CAPTURED_BEFORE
                || request.engine() == TrackerMode.LEGACY_V02
                || request.geometryMode() != AlignmentMode.PRECISE_SHAPE
                    && request.geometryMode() != AlignmentMode.MOVE_EXISTING_NODES
                || request.permissions().widerDiscovery()
                || request.permissions().junctionPolicy() == JunctionPolicy.LEGACY_BOUNDED_MOVE
                    && request.permissions().reconstructIncidentWays()
                || request.permissions().ordinaryRadiusMeters()
                    != request.permissions().maximumDiscoveryRadiusMeters()
                || closure.scope() != ClosureDescriptor.Scope.EDIT_COMPONENT
                || request.geometryMode() == AlignmentMode.PRECISE_SHAPE
                    && !closure.mayCreateNodes()) {
            throw new IllegalArgumentException(
                "Route exceeds the supported bounded edit-plan boundary");
        }
        DetachedPrimitive primitive = before.primitives().get(request.selectedWayKey());
        if (!(primitive instanceof DetachedWay selected)
                || request.selectedRange().lastIndex() >= selected.nodeKeys().size()
                || new HashSet<>(selected.nodeKeys()).size() != selected.nodeKeys().size()
                    && !(ClosedWayOccurrences.canonical(selected.nodeKeys())
                        && (!ClosedWayOccurrences.ownsClosingPair(selected.nodeKeys(), request.selectedRange())
                            || ClosedWayOccurrences.protectedPair(before, selected, request.selectedRange())))) {
            throw new IllegalArgumentException("Selected way occurrence identity is incomplete or repeated");
        }
        if(parent!=null) {
            if(before!=parent.editAuthority().network())throw new IllegalArgumentException("Refined edit authority is not the captured root");
            for(var key:closure.removableExistingNodeKeys()) {
                if(!(before.primitives().get(key) instanceof DetachedNode node)||node.deleted()||!node.tags().isEmpty()
                        ||!before.incomingReferrerWatches().getOrDefault(key,Set.of()).equals(Set.of(request.selectedWayKey())))
                    throw new IllegalArgumentException("Refined removable occurrence is protected or shared");
            }
        } else if (!closure.removableExistingNodeKeys().isEmpty()) {
            PrimitiveKey middle = selected.nodeKeys().get(request.selectedRange().firstIndex() + 1);
            DetachedPrimitive value = before.primitives().get(middle);
            if (request.engine() != TrackerMode.CORRIDOR_AWARE
                    || request.geometryMode() != AlignmentMode.PRECISE_SHAPE
                    || cleanup.mode() != GeometryCleanupMode.REDUCE_POINTS_ONLY
                    || request.selectedRange().size() != 3
                    || !closure.removableExistingNodeKeys().equals(Set.of(middle))
                    || !(value instanceof DetachedNode node) || !node.tags().isEmpty()
                    || !before.incomingReferrerWatches().getOrDefault(middle, Set.of())
                            .equals(Set.of(request.selectedWayKey()))) {
                throw new IllegalArgumentException(
                        "Only one captured ordinary interior shape occurrence may be removed");
            }
        }
        if (!closure.editableExistingKeys().contains(request.selectedWayKey())
                || !closure.editableWayOccurrences().getOrDefault(request.selectedWayKey(), List.of())
                        .equals(List.of(request.selectedRange()))) {
            throw new IllegalArgumentException("Selected occurrence authority is incomplete");
        }
        List<PrimitiveKey> selectedNodes = selected.nodeKeys().subList(
            request.selectedRange().firstIndex(), request.selectedRange().lastIndex() + 1);
        Set<PrimitiveKey> authorizedNodes = new LinkedHashSet<>(closure.protectedExistingNodeKeys());
        authorizedNodes.addAll(closure.movableExistingNodeKeys());
        authorizedNodes.addAll(closure.removableExistingNodeKeys());
        if (!authorizedNodes.containsAll(selectedNodes)
                || !exactOriginalComposite && request.geometryMode() == AlignmentMode.PRECISE_SHAPE
                    && request.permissions().junctionPolicy() == JunctionPolicy.FIXED
                    && !hasOrdinaryFixedPreciseAuthority(request, before, selectedNodes)) {
            throw new IllegalArgumentException(
                "Selected occurrence movement/protection authority is incomplete");
        }
        return selected;
    }

    /** Selected-way-only authority: protected boundaries and factual ordinary interior identities. */
    private static boolean hasOrdinaryFixedPreciseAuthority(TraceRequest request,
            NetworkSnapshot before, List<PrimitiveKey> selectedNodes) {
        ClosureDescriptor closure = before.closure();
        Set<PrimitiveKey> ordinary = new LinkedHashSet<>(closure.movableExistingNodeKeys());
        ordinary.addAll(closure.removableExistingNodeKeys());
        Set<PrimitiveKey> editable = new LinkedHashSet<>(ordinary);
        editable.add(request.selectedWayKey());
        if (!closure.editableExistingKeys().equals(editable)
                || !closure.protectedExistingNodeKeys().contains(selectedNodes.get(0))
                || !closure.protectedExistingNodeKeys().contains(selectedNodes.get(selectedNodes.size() - 1))
                || !new HashSet<>(selectedNodes.subList(1, selectedNodes.size() - 1)).containsAll(ordinary)) {
            return false;
        }
        for (PrimitiveKey key : ordinary) {
            if (!(before.primitives().get(key) instanceof DetachedNode node)
                    || node.deleted() || !node.tags().isEmpty()
                    || !before.incomingReferrerWatches().getOrDefault(key, Set.of())
                            .equals(Set.of(request.selectedWayKey()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean refinementReplacementContains(List<PrimitiveKey> replacement,PrimitiveKey key) {
        if(PostprocessingValidationWork.current()==null)return replacement.contains(key);
        for(var candidate:replacement){PostprocessingValidationWork.visit();if(candidate.equals(key))return true;}
        return false;
    }
    private static List<PrimitiveKey> replacementNodes(ModernTracePipeline.Route route,
            TraceRequest request, EvidenceSnapshot evidence, NetworkSnapshot before,
            DetachedWay selected) {
        return replacementNodes(route.pointIds(), route.assignments(), route.hypothesis().id(),
                request, evidence, before, selected, false, SharedNodeDisconnectionPlanner.forRequest(request, before));
    }

    private static List<PrimitiveKey> replacementNodes(List<FinalRoutePointId> ids,
            Map<FinalRoutePointId, MetricPoint> assignments, String identity,
            TraceRequest request, EvidenceSnapshot evidence, NetworkSnapshot before,
            DetachedWay selected, boolean composite, SharedNodeDisconnectionPlanner.Authority authority) {
        Map<Integer, PrimitiveKey> disconnections = authority.replacements();
        if (!(ids.get(0) instanceof ExistingWayNodeOccurrence first)
                || !(ids.get(ids.size() - 1) instanceof ExistingWayNodeOccurrence last)
                || first.originalOccurrenceIndex() != request.selectedRange().firstIndex()
                || last.originalOccurrenceIndex() != request.selectedRange().lastIndex()) {
            throw new IllegalArgumentException("Final route must retain both selected boundaries");
        }
        List<PrimitiveKey> result = new ArrayList<>();
        result.addAll(selected.nodeKeys().subList(0, request.selectedRange().firstIndex()));
        int expectedOccurrence = request.selectedRange().firstIndex();
        Set<PrimitiveKey> planned = new LinkedHashSet<>();
        for (FinalRoutePointId id : ids) {
            PostprocessingValidationWork.visit();
            if (id instanceof ExistingWayNodeOccurrence existing) {
                int occurrence = existing.originalOccurrenceIndex();
                if (!existing.wayKey().equals(request.selectedWayKey())
                        || occurrence < expectedOccurrence
                        || occurrence > request.selectedRange().lastIndex()
                        || !selected.nodeKeys().get(occurrence).equals(existing.nodeKey())) {
                    throw new IllegalArgumentException(
                            "Final route existing occurrences are missing, duplicated, or reordered");
                }
                for (int skipped = expectedOccurrence; skipped < occurrence; skipped++) {
                    PostprocessingValidationWork.visit();
                    if (!before.closure().removableExistingNodeKeys()
                            .contains(selected.nodeKeys().get(skipped))) {
                        throw new IllegalArgumentException(
                                "Final route omits a protected or movable existing occurrence");
                    }
                }
                DetachedPrimitive value = before.primitives().get(existing.nodeKey());
                MetricPoint captured = value instanceof DetachedNode node
                    ? evidence.coordinateFrame().toMetric(node.coordinate()) : null;
                boolean movable = before.closure().movableExistingNodeKeys().contains(existing.nodeKey())
                        || authority.mayPosition(occurrence);
                if (captured == null || assignments.get(id) == null
                        || !movable && !captured.equals(assignments.get(id))) {
                    throw new IllegalArgumentException(
                        "Existing occurrence assignment exceeds its movement authority");
                }
                result.add(disconnections.getOrDefault(occurrence, existing.nodeKey()));
                expectedOccurrence = occurrence + 1;
            } else if (id instanceof GeneratedCandidatePoint generated) {
                if (!composite && !generated.candidateId().equals(identity)
                        && !(request.samplerId().endsWith(org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentTraceReference.SAMPLER_SUFFIX)
                            && generated.candidateId().equals(identity+"/"+request.parameterHash()))
                        || !planned.add(plannedKey(generated))) {
                    throw new IllegalArgumentException(
                        "Generated route identities are inconsistent or duplicated");
                }
                result.add(plannedKey(generated));
            } else {
                throw new IllegalArgumentException("Unsupported final route point identity");
            }
        }
        if (expectedOccurrence != request.selectedRange().lastIndex() + 1) {
            throw new IllegalArgumentException("Final route omits a selected existing occurrence");
        }
        result.addAll(selected.nodeKeys().subList(request.selectedRange().lastIndex() + 1,
            selected.nodeKeys().size()));
        boolean sourceRing = ClosedWayOccurrences.canonical(selected.nodeKeys());
        if (sourceRing ? !ClosedWayOccurrences.canonical(result)
                || !selected.nodeKeys().get(0).equals(result.get(0))
                : new HashSet<>(result).size() != result.size()) {
            throw new IllegalArgumentException(
                "Final selected-way node occurrence identities are duplicated");
        }
        return List.copyOf(result);
    }

    private static Map<Integer, PrimitiveKey> disconnections(TraceRequest request, NetworkSnapshot before) {
        return SharedNodeDisconnectionPlanner.forRequest(request, before).replacements();
    }

    private static org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode disconnectionMode(
            TraceRequest request) {
        return request.permissions().sharedNodeDisconnectionIntent().isEmpty() ? null : request.geometryMode();
    }

    private static void putDisconnectedNode(Map<PrimitiveKey, DetachedPrimitive> after,
            PrimitiveKey replacement, NetworkSnapshot before, ExistingWayNodeOccurrence occurrence,
            MetricPoint assignment, EvidenceSnapshot evidence) {
        DetachedNode original = (DetachedNode) before.primitives().get(occurrence.nodeKey());
        GeographicPoint point = assignment.equals(evidence.coordinateFrame().toMetric(original.coordinate()))
                ? original.coordinate() : evidence.coordinateFrame().toGeographic(assignment);
        after.put(replacement, new DetachedNode(replacement, point, Map.of(), false, true));
    }

    private record SelectedReceiverIntersection(MetricPoint point,
            PrimitiveKey selectedPredecessor, double routeDistanceMeters,
            int selectedSegment, int receiverSegment, PrimitiveKey receiverVertex) {
    }

    private static List<PrimitiveKey> splitReceiverSpan(NetworkSnapshot before,
            TopologyConversion conversion, List<TopologyNetwork.Id> receivers,
            PrimitiveKey junction) {
        if (receivers.size() != 2) {
            return null;
        }
        List<PrimitiveKey> combined = new ArrayList<>();
        for (int half = 0; half < 2; half++) {
            PrimitiveKey wayKey = conversion.key(receivers.get(half));
            if (!(before.primitives().get(wayKey) instanceof DetachedWay way)) {
                return null;
            }
            List<OccurrenceRange> ranges = before.closure().editableWayOccurrences().get(wayKey);
            if (ranges == null || ranges.size() != 1) {
                return null;
            }
            OccurrenceRange range = ranges.get(0);
            List<PrimitiveKey> local = new ArrayList<>(way.nodeKeys().subList(
                    range.firstIndex(), range.lastIndex() + 1));
            if (half == 0 && local.get(0).equals(junction)
                    || half == 1 && local.get(local.size() - 1).equals(junction)) {
                java.util.Collections.reverse(local);
            }
            if (half == 0 && !local.get(local.size() - 1).equals(junction)
                    || half == 1 && !local.get(0).equals(junction)) {
                return null;
            }
            combined.addAll(half == 0 ? local : local.subList(1, local.size()));
        }
        combined.remove(junction);
        return List.copyOf(combined);
    }

    /** Intersections of the final selected trace with directly reconstructed receiver spans. */
    private static List<SelectedReceiverIntersection> selectedReceiverIntersections(
            NetworkSnapshot before, ModernTracePipeline.Route route,
            Map<PrimitiveKey, DetachedPrimitive> evidenced, EvidenceSnapshot evidence,
            List<PrimitiveKey> receiving, PrimitiveKey junction, MetricPoint proposed) {
        return selectedReceiverIntersections(before, route.pointIds(), route.assignments(),
                evidenced, evidence, receiving, junction, proposed);
    }

    private static List<SelectedReceiverIntersection> selectedReceiverIntersections(
            NetworkSnapshot before, List<FinalRoutePointId> pointIds,
            Map<FinalRoutePointId, MetricPoint> assignments,
            Map<PrimitiveKey, DetachedPrimitive> evidenced, EvidenceSnapshot evidence,
            DetachedWay receiver, PrimitiveKey junction, MetricPoint proposed) {
        List<FinalRoutePointId> selected = pointIds.stream()
                .filter(id -> !(id instanceof ExistingWayNodeOccurrence occurrence
                        && occurrence.nodeKey().equals(junction)))
                .toList();
        List<SelectedReceiverIntersection> result = new ArrayList<>();
        List<OccurrenceRange> ranges = before.closure().editableWayOccurrences()
                .getOrDefault(receiver.key(), List.of());
        for (OccurrenceRange range : ranges) {
            List<PrimitiveKey> receiving = receiver.nodeKeys().subList(
                    range.firstIndex(), range.lastIndex() + 1).stream()
                    .filter(key -> !key.equals(junction)).toList();
            addSelectedReceiverIntersections(result, before, pointIds, assignments, selected,
                    evidenced, evidence, receiving, junction, proposed);
        }
        return bestIntersections(result);
    }

    private static List<SelectedReceiverIntersection> selectedReceiverIntersections(
            NetworkSnapshot before, List<FinalRoutePointId> pointIds,
            Map<FinalRoutePointId, MetricPoint> assignments,
            Map<PrimitiveKey, DetachedPrimitive> evidenced, EvidenceSnapshot evidence,
            List<PrimitiveKey> receiving, PrimitiveKey junction, MetricPoint proposed) {
        List<FinalRoutePointId> selected = pointIds.stream()
                .filter(id -> !(id instanceof ExistingWayNodeOccurrence occurrence
                        && occurrence.nodeKey().equals(junction)))
                .toList();
        List<SelectedReceiverIntersection> result = new ArrayList<>();
        addSelectedReceiverIntersections(result, before, pointIds, assignments, selected,
                evidenced, evidence, receiving, junction, proposed);
        return bestIntersections(result);
    }

    private static void addSelectedReceiverIntersections(
            List<SelectedReceiverIntersection> result, NetworkSnapshot before,
            List<FinalRoutePointId> pointIds,
            Map<FinalRoutePointId, MetricPoint> assignments,
            List<FinalRoutePointId> selected,
            Map<PrimitiveKey, DetachedPrimitive> evidenced, EvidenceSnapshot evidence,
            List<PrimitiveKey> receiving, PrimitiveKey junction, MetricPoint proposed) {
        for (int selectedIndex = 0; selectedIndex < selected.size(); selectedIndex++) {
            MetricPoint selectedStart = assignments.get(selected.get(selectedIndex));
            MetricPoint selectedEnd;
            if (selectedIndex + 1 < selected.size()) {
                selectedEnd = assignments.get(selected.get(selectedIndex + 1));
            } else if (pointIds.get(pointIds.size() - 1)
                    instanceof ExistingWayNodeOccurrence last
                    && last.nodeKey().equals(junction)) {
                double dx = proposed.xMeters() - selectedStart.xMeters();
                double dy = proposed.yMeters() - selectedStart.yMeters();
                double length = Math.hypot(dx, dy);
                if (!(length > 1.0e-9)) {
                    continue;
                }
                selectedEnd = new MetricPoint(proposed.xMeters() + 20.0 * dx / length,
                        proposed.yMeters() + 20.0 * dy / length);
            } else {
                continue;
            }
            for (int receiverIndex = 0; receiverIndex + 1 < receiving.size(); receiverIndex++) {
                MetricPoint receiverStart = evidence.coordinateFrame().toMetric(
                        ((DetachedNode) evidenced.get(receiving.get(receiverIndex))).coordinate());
                MetricPoint receiverEnd = evidence.coordinateFrame().toMetric(
                        ((DetachedNode) evidenced.get(receiving.get(receiverIndex + 1))).coordinate());
                MetricPoint crossing = segmentCrossing(selectedStart, selectedEnd,
                        receiverStart, receiverEnd);
                if (crossing == null || crossing.distanceTo(proposed) > 20.0
                        || !before.closure().editRegion().contains(crossing)) {
                    continue;
                }
                FinalRoutePointId predecessor = selected.get(selectedIndex);
                PrimitiveKey predecessorKey = predecessor instanceof ExistingWayNodeOccurrence existing
                        ? existing.nodeKey() : plannedKey((GeneratedCandidatePoint) predecessor);
                PrimitiveKey receiverVertex = arithmeticallySamePoint(crossing, receiverStart)
                        ? receiving.get(receiverIndex)
                        : arithmeticallySamePoint(crossing, receiverEnd)
                                ? receiving.get(receiverIndex + 1) : null;
                result.add(new SelectedReceiverIntersection(crossing, predecessorKey,
                        crossing.distanceTo(proposed), selectedIndex, receiverIndex,
                        receiverVertex));
            }
        }
    }

    private static List<SelectedReceiverIntersection> bestIntersections(
            List<SelectedReceiverIntersection> result) {
        result.sort(java.util.Comparator.comparingDouble(
                    SelectedReceiverIntersection::routeDistanceMeters)
                .thenComparingInt(SelectedReceiverIntersection::selectedSegment)
                .thenComparingInt(SelectedReceiverIntersection::receiverSegment));
        List<SelectedReceiverIntersection> distinct = new ArrayList<>();
        for (SelectedReceiverIntersection candidate : result) {
            boolean repeatedVertex = distinct.stream().anyMatch(existing ->
                    (candidate.point().equals(existing.point())
                        || candidate.receiverVertex() != null
                            && candidate.receiverVertex().equals(existing.receiverVertex())
                            && arithmeticallySamePoint(candidate.point(), existing.point()))
                    && Math.abs(candidate.selectedSegment() - existing.selectedSegment()) <= 1
                    && Math.abs(candidate.receiverSegment() - existing.receiverSegment()) <= 1);
            if (!repeatedVertex) {
                distinct.add(candidate);
            }
        }
        return List.copyOf(distinct.subList(0, Math.min(8, distinct.size())));
    }

    private static boolean arithmeticallySamePoint(MetricPoint first, MetricPoint second) {
        double magnitude = Math.max(1.0, Math.max(
                Math.max(Math.abs(first.xMeters()), Math.abs(first.yMeters())),
                Math.max(Math.abs(second.xMeters()), Math.abs(second.yMeters()))));
        return first.distanceTo(second) <= 64.0 * Math.ulp(magnitude);
    }

    private static MetricPoint segmentCrossing(MetricPoint a, MetricPoint b,
            MetricPoint c, MetricPoint d) {
        double abX = b.xMeters() - a.xMeters();
        double abY = b.yMeters() - a.yMeters();
        double cdX = d.xMeters() - c.xMeters();
        double cdY = d.yMeters() - c.yMeters();
        double denominator = abX * cdY - abY * cdX;
        if (Math.abs(denominator) < 1.0e-9) {
            return null;
        }
        double acX = c.xMeters() - a.xMeters();
        double acY = c.yMeters() - a.yMeters();
        double alongSelected = (acX * cdY - acY * cdX) / denominator;
        double alongReceiver = (acX * abY - acY * abX) / denominator;
        if (alongSelected < 0.0 || alongSelected > 1.0
                || alongReceiver < 0.0 || alongReceiver > 1.0) {
            return null;
        }
        return new MetricPoint(a.xMeters() + alongSelected * abX,
                a.yMeters() + alongSelected * abY);
    }

    private static Set<PrimitiveKey> sharedMovableBoundaries(TraceRequest request,
            NetworkSnapshot before, DetachedWay selected) {
        Set<PrimitiveKey> result = new LinkedHashSet<>();
        for (int occurrence = request.selectedRange().firstIndex();
                occurrence <= request.selectedRange().lastIndex(); occurrence++) {
            PrimitiveKey node = selected.nodeKeys().get(occurrence);
            long referringWays = before.incomingReferrerWatches().getOrDefault(node, Set.of()).stream()
                    .filter(key -> key.type() == PrimitiveKey.Type.WAY).count();
            if (referringWays > 1 && before.closure().movableExistingNodeKeys().contains(node)) {
                result.add(node);
            }
        }
        return Set.copyOf(result);
    }

    private static final class UnsupportedExplicitComponentException
            extends IllegalArgumentException {
        private UnsupportedExplicitComponentException() {
            super("Explicit junction component extends outside the certified frame");
        }
    }

    /** Selects the real editable junction component; spatial collision context stays detached. */
    private static Map<PrimitiveKey, DetachedPrimitive> explicitComponentValues(
            NetworkSnapshot before, Map<PrimitiveKey, DetachedPrimitive> values,
            PrimitiveKey selectedWay, Set<PrimitiveKey> sharedJunctions) {
        Set<PrimitiveKey> included = new LinkedHashSet<>();
        ArrayDeque<PrimitiveKey> pending = new ArrayDeque<>();
        pending.add(selectedWay);
        before.closure().editableExistingKeys().stream().sorted().forEach(pending::add);
        for (PrimitiveKey junction : sharedJunctions) {
            before.incomingReferrerWatches().getOrDefault(junction, Set.of()).stream()
                    .filter(key -> key.type() == PrimitiveKey.Type.WAY).sorted()
                    .forEach(pending::add);
        }
        while (!pending.isEmpty()) {
            PrimitiveKey key = pending.removeFirst();
            if (!included.add(key)) continue;
            DetachedPrimitive primitive = values.get(key);
            if (primitive == null) {
                throw new IllegalArgumentException("Explicit topology component is incomplete");
            }
            if (primitive instanceof DetachedWay way) {
                pending.addAll(way.nodeKeys());
            } else if (primitive instanceof DetachedRelation relation) {
                relation.members().forEach(member -> pending.add(member.memberKey()));
            } else if (primitive instanceof DetachedNode
                    && (sharedJunctions.contains(key)
                        || before.closure().movableExistingNodeKeys().contains(key))) {
                before.incomingReferrerWatches().getOrDefault(key, Set.of()).stream()
                        .filter(referrer -> referrer.type() == PrimitiveKey.Type.WAY)
                        .forEach(pending::add);
            }
            before.incomingReferrerWatches().getOrDefault(key, Set.of()).stream()
                    .filter(referrer -> referrer.type() == PrimitiveKey.Type.RELATION)
                    .forEach(pending::add);
        }
        Map<PrimitiveKey, DetachedPrimitive> component = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (included.contains(key)) component.put(key, value);
        });
        return component;
    }

    private static Map<PrimitiveKey, DetachedPrimitive> applyReattachment(
            Map<PrimitiveKey, DetachedPrimitive> baseValues, NetworkSnapshot before,
            ModernTracePipeline.Route route, TraceRequest request, EvidenceSnapshot evidence,
            Set<PrimitiveKey> sharedJunctions) {
        return applyReattachment(baseValues, before, route.pointIds(), route.assignments(),
                request, evidence, sharedJunctions);
    }

    private static Map<PrimitiveKey, DetachedPrimitive> applyReattachment(
            Map<PrimitiveKey, DetachedPrimitive> baseValues, NetworkSnapshot before,
            List<FinalRoutePointId> pointIds,
            Map<FinalRoutePointId, MetricPoint> assignments,
            TraceRequest request, EvidenceSnapshot evidence,
            Set<PrimitiveKey> sharedJunctions) {
        Map<PrimitiveKey, DetachedPrimitive> sourceComponent = explicitComponentValues(
                before, before.primitives(), request.selectedWayKey(), sharedJunctions);
        // Reconstruction can project source nodes. Check its real component first so an
        // unsupported frame is reported as the manual junction path, including with=true.
        for (DetachedPrimitive primitive : sourceComponent.values()) {
            if (primitive instanceof DetachedNode node) {
                try {
                    evidence.coordinateFrame().toMetric(node.coordinate());
                } catch (IllegalArgumentException outside) {
                    throw new UnsupportedExplicitComponentException();
                }
            }
        }
        Map<PrimitiveKey, DetachedPrimitive> evidenced = request.permissions().reconstructIncidentWays()
                ? IncidentWayReconstructor.reconstruct(before, baseValues, evidence,
                        request.selectedWayKey(), sharedJunctions)
                : baseValues;
        // The topology planner edits real node identities. Read-only collision context is
        // independently checked against the final proposal by finalTopologyFindings.
        TopologyConversion conversion = new TopologyConversion(sourceComponent, evidence);
        long firstAvailablePlanNodeId = baseValues.keySet().stream()
                .filter(key -> key.type() == PrimitiveKey.Type.NODE
                        && key.identityKind() == PrimitiveKey.IdentityKind.PLAN_LOCAL)
                .mapToLong(PrimitiveKey::id).max().orElse(0L) + 1L;
        conversion.reservePlanNodeKeysBefore(firstAvailablePlanNodeId);
        TopologyNetwork topology = conversion.toTopology();
        TopologyNetwork.Id selectedWay = conversion.id(request.selectedWayKey());
        List<JunctionCandidate> candidates = new ArrayList<>();
        Map<PrimitiveKey, MetricPoint> jointPositions = new LinkedHashMap<>();
        Map<PrimitiveKey, PrimitiveKey> selectedInsertionAfter = new LinkedHashMap<>();
        for (PrimitiveKey junction : sharedJunctions.stream().sorted().toList()) {
            ExistingWayNodeOccurrence occurrence = pointIds.stream()
                    .filter(ExistingWayNodeOccurrence.class::isInstance)
                    .map(ExistingWayNodeOccurrence.class::cast)
                    .filter(value -> value.nodeKey().equals(junction)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Final route omits a movable junction occurrence"));
            MetricPoint proposed = assignments.get(occurrence);
            List<TopologyNetwork.Id> receivers = topology.ways().values().stream()
                    .filter(way -> !way.id().equals(selectedWay)
                            && way.nodeIds().contains(conversion.id(junction)))
                    .map(TopologyNetwork.Way::id).sorted().toList();
            ReceiverPolicy receiverPolicy = request.permissions().reconstructIncidentWays()
                    ? ReceiverPolicy.RECONSTRUCT_INCIDENT : ReceiverPolicy.FROZEN_LOCUS;
            List<ReceiverGroup> groups;
            if (receiverPolicy == ReceiverPolicy.RECONSTRUCT_INCIDENT) {
                if (receivers.size() == 1
                        && before.primitives().get(conversion.key(receivers.get(0)))
                            instanceof DetachedWay receiver
                        && receiver.nodeKeys().indexOf(junction) > 0
                        && receiver.nodeKeys().indexOf(junction) < receiver.nodeKeys().size() - 1) {
                    List<SelectedReceiverIntersection> intersections =
                            selectedReceiverIntersections(before, pointIds, assignments,
                                    evidenced, evidence,
                                    receiver, junction, proposed);
                    if (!intersections.isEmpty()) {
                        SelectedReceiverIntersection intersection = uniqueIntersection(intersections);
                        proposed = intersection.point();
                        jointPositions.put(junction, proposed);
                        selectedInsertionAfter.put(junction, intersection.selectedPredecessor());
                        groups = List.of(new ReceiverGroup(receivers));
                    } else {
                        groups = List.of();
                    }
                } else if (receivers.size() == 2
                        && splitReceiverSpan(before, conversion, receivers, junction) != null) {
                    List<PrimitiveKey> receiving = splitReceiverSpan(before, conversion,
                            receivers, junction);
                    List<SelectedReceiverIntersection> intersections =
                            selectedReceiverIntersections(before, pointIds, assignments, evidenced,
                                    evidence, receiving, junction, proposed);
                    if (intersections.isEmpty()) {
                        groups = List.of();
                    } else {
                        SelectedReceiverIntersection intersection = uniqueIntersection(intersections);
                        proposed = intersection.point();
                        jointPositions.put(junction, proposed);
                        selectedInsertionAfter.put(junction, intersection.selectedPredecessor());
                        groups = List.of(new ReceiverGroup(receivers));
                    }
                } else {
                    groups = List.of();
                }
            } else if (receivers.size() == 1) {
                groups = List.of(new ReceiverGroup(receivers));
            } else {
                throw new IllegalArgumentException(
                        "Frozen-locus reattachment requires one unambiguous receiver way");
            }
            candidates.add(new JunctionCandidate(conversion.id(junction),
                    new TopologyNetwork.Point(proposed.xMeters(), proposed.yMeters()), selectedWay,
                    groups, receiverPolicy,
                    Math.max(1.0e-6, evidence.resolution().effectivePitchMeters())));
        }
        Set<TopologyNetwork.Id> editableWays = before.closure().editableExistingKeys().stream()
                .filter(key -> key.type() == PrimitiveKey.Type.WAY)
                .map(conversion::id).collect(java.util.stream.Collectors.toUnmodifiableSet());
        double[] bounds = bounds(before.closure().editRegion());
        Map<TopologyNetwork.Id, TopologyNetwork.Point> evidencedPositions = new LinkedHashMap<>();
        for (Map.Entry<PrimitiveKey, DetachedPrimitive> entry : evidenced.entrySet()) {
            if (!(entry.getValue() instanceof DetachedNode node)
                    || sharedJunctions.contains(entry.getKey())
                    || !before.primitives().containsKey(entry.getKey())
                    || before.primitives().get(entry.getKey()).equals(node)) {
                continue;
            }
            MetricPoint point = evidence.coordinateFrame().toMetric(node.coordinate());
            evidencedPositions.put(conversion.id(entry.getKey()),
                    new TopologyNetwork.Point(point.xMeters(), point.yMeters()));
        }
        JunctionReattachmentPlanner.ReattachmentRequest topologyRequest =
                new JunctionReattachmentPlanner.ReattachmentRequest(topology, candidates,
                        editableWays, new JunctionReattachmentPlanner.Bounds(
                                bounds[0], bounds[1], bounds[2], bounds[3]),
                        new JunctionReattachmentPlanner.Permissions(true,
                                request.permissions().reconstructIncidentWays(), 20.0),
                        Map.of(), Set.of(), Math.max(1.0e-6,
                        evidence.resolution().effectivePitchMeters() * 0.25),
                        evidencedPositions, firstAvailablePlanNodeId);
        JunctionReattachmentPlanner planner = new JunctionReattachmentPlanner();
        JunctionReattachmentPlanner.PlanningResult planned = planner.plan(topologyRequest);
        if (!planned.accepted()) {
            throw new IllegalArgumentException("Junction reattachment was rejected: "
                    + planned.findings().stream().map(finding -> finding.code().name())
                            .distinct().toList());
        }
        Map<PrimitiveKey, DetachedPrimitive> combined = new LinkedHashMap<>(before.primitives());
        combined.putAll(conversion.toDetached(planned.plan().orElseThrow().after(),
                before.primitives()));
        for (Map.Entry<PrimitiveKey, DetachedPrimitive> entry : baseValues.entrySet()) {
            if (before.primitives().containsKey(entry.getKey())) {
                continue;
            }
            DetachedPrimitive displaced = combined.putIfAbsent(entry.getKey(), entry.getValue());
            if (displaced != null && !displaced.equals(entry.getValue())) {
                throw new IllegalArgumentException(
                        "Topology planning collided with a route-local primitive identity");
            }
        }
        DetachedWay selectedProposal = (DetachedWay) baseValues.get(request.selectedWayKey());
        List<PrimitiveKey> selectedOrder = new ArrayList<>(selectedProposal.nodeKeys());
        for (PrimitiveKey junction : sharedJunctions.stream().sorted().toList()) {
            PrimitiveKey predecessor = selectedInsertionAfter.get(junction);
            if (predecessor == null) {
                continue;
            }
            selectedOrder.remove(junction);
            int insertion = selectedOrder.indexOf(predecessor);
            if (insertion < 0) {
                throw new IllegalArgumentException("Evidenced selected predecessor is absent");
            }
            selectedOrder.add(insertion + 1, junction);
        }
        combined.put(request.selectedWayKey(), new DetachedWay(selectedProposal.key(), selectedOrder,
                selectedProposal.tags(), selectedProposal.deleted(),
                selectedProposal.modified() || !selectedProposal.nodeKeys().equals(selectedOrder)));
        for (PrimitiveKey junction : sharedJunctions) {
            ExistingWayNodeOccurrence occurrence = pointIds.stream()
                    .filter(ExistingWayNodeOccurrence.class::isInstance)
                    .map(ExistingWayNodeOccurrence.class::cast)
                    .filter(value -> value.nodeKey().equals(junction)).findFirst().orElseThrow();
            MetricPoint expected = jointPositions.getOrDefault(junction,
                    assignments.get(occurrence));
            DetachedNode finalNode = (DetachedNode) combined.get(junction);
            MetricPoint actual = evidence.coordinateFrame().toMetric(finalNode.coordinate());
            if (actual.distanceTo(expected) > 1.0e-9) {
                throw new IllegalArgumentException(
                        "Topology adjustment would make the edit plan differ from the reviewed route");
            }
        }
        TopologyNetwork combinedTopology = new TopologyConversion(explicitComponentValues(
                before, combined, request.selectedWayKey(), sharedJunctions), evidence).toTopology();
        List<JunctionReattachmentPlanner.Finding> wholeComponentFindings =
                planner.validateWholeComponent(topology, combinedTopology);
        if (!wholeComponentFindings.isEmpty()) {
            throw new IllegalArgumentException("Combined junction proposal was rejected: "
                    + wholeComponentFindings.stream().map(finding -> finding.code().name())
                            .distinct().toList());
        }
        return Map.copyOf(combined);
    }

    private static SelectedReceiverIntersection uniqueIntersection(
            List<SelectedReceiverIntersection> intersections) {
        if (intersections.size() != 1) {
            throw new IllegalArgumentException(
                    "AMBIGUOUS_JUNCTION_CROSSING: distinct receiver crossings need joint evidence");
        }
        return intersections.get(0);
    }

    private record MetricSegment(MetricPoint start, MetricPoint end) { }

    private static List<String> unsupportedSelectedExtensions(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, ModernTracePipeline.Route route,
            TraceRequest request, EvidenceSnapshot evidence, String fieldName,
            Set<PrimitiveKey> junctions) {
        double pitch = evidence.resolution().effectivePitchMeters();
        var field = evidence.fields().get(fieldName);
        if (field == null) {
            return List.of("final-support:UNSUPPORTED_REATTACHED_SELECTED_APPROACH");
        }
        // Recovery pixels outside the original selected decision corridor are considered
        // only along the final selected span, after a direct seed inside that corridor.
        ImageCostField recoveryImage = new ImageCostField(field, evidence.transform(),
                before.closure().editRegion(), pitch);
        ImageCostField selectedDecisionImage = new ImageCostField(field, evidence.transform(),
                evidence.decisionRegion(), pitch);
        DetachedWay selected = (DetachedWay) after.get(request.selectedWayKey());
        Set<PrimitiveKey> routeOwnedNodes = route.pointIds().stream().map(id ->
                id instanceof ExistingWayNodeOccurrence occurrence
                        ? occurrence.nodeKey() : plannedKey((GeneratedCandidatePoint) id))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<String> findings = new ArrayList<>();
        for (PrimitiveKey junction : junctions) {
            int routeIndex = -1;
            for (int index = 0; index < route.pointIds().size(); index++) {
                if (route.pointIds().get(index) instanceof ExistingWayNodeOccurrence occurrence
                        && occurrence.nodeKey().equals(junction)) {
                    routeIndex = index;
                    break;
                }
            }
            if (routeIndex < 0) {
                findings.add("final-support:UNSUPPORTED_REATTACHED_SELECTED_APPROACH");
                continue;
            }
            if (routeIndex != 0 && routeIndex != route.pointIds().size() - 1) {
                continue;
            }
            int selectedIndex = selected.nodeKeys().indexOf(junction);
            if (selectedIndex < 0) {
                findings.add("final-support:UNSUPPORTED_REATTACHED_SELECTED_APPROACH");
                continue;
            }
            MetricPoint target = metric(after, junction, evidence);
            MetricPoint original = route.assignments().get(route.pointIds().get(routeIndex));
            if (original == null) {
                findings.add("final-support:UNSUPPORTED_REATTACHED_SELECTED_APPROACH");
                continue;
            }
            if (original.distanceTo(target) <= pitch) {
                continue;
            }
            if (original.distanceTo(target) > 20.0 + pitch) {
                findings.add("final-support:UNSUPPORTED_REATTACHED_SELECTED_APPROACH");
                continue;
            }
            List<MetricSegment> receiverArms = capturedReceiverArms(before, evidence,
                    request.selectedWayKey(), junction);
            boolean inspected = false;
            for (int side : new int[] {-1, 1}) {
                int neighborIndex = selectedIndex + side;
                if (neighborIndex < 0 || neighborIndex >= selected.nodeKeys().size()
                        || !routeOwnedNodes.contains(selected.nodeKeys().get(neighborIndex))) {
                    continue;
                }
                inspected = true;
                MetricPoint neighbor = metric(after, selected.nodeKeys().get(neighborIndex), evidence);
                if (unsupportedSelectedInterval(selectedDecisionImage, recoveryImage,
                        receiverArms, original, neighbor, target, pitch)) {
                    findings.add("final-support:UNSUPPORTED_REATTACHED_SELECTED_APPROACH");
                    break;
                }
            }
            if (!inspected) {
                findings.add("final-support:UNSUPPORTED_REATTACHED_SELECTED_APPROACH");
            }
        }
        DetachedWay sourceSelected = (DetachedWay) before.primitives().get(request.selectedWayKey());
        List<MetricSegment> receiverArms = junctions.stream()
                .flatMap(junction -> capturedReceiverArms(before, evidence,
                        request.selectedWayKey(), junction).stream())
                .toList();
        for (int index = 0; index + 1 < selected.nodeKeys().size(); index++) {
            PrimitiveKey left = selected.nodeKeys().get(index);
            PrimitiveKey right = selected.nodeKeys().get(index + 1);
            if (routeOwnedNodes.contains(left) == routeOwnedNodes.contains(right)
                    || unchangedSelectedEdge(before, after, sourceSelected, left, right)) {
                continue;
            }
            if (unsupportedBoundaryConnector(recoveryImage, receiverArms,
                    metric(after, left, evidence), metric(after, right, evidence), pitch)) {
                findings.add("final-support:UNSUPPORTED_REATTACHED_SELECTED_APPROACH");
            }
        }
        return List.copyOf(findings);
    }

    private static boolean unchangedSelectedEdge(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, DetachedWay sourceSelected,
            PrimitiveKey left, PrimitiveKey right) {
        return unchangedSelectedEdge(before, after, sourceSelected, left, right, Map.of());
    }

    /** Exact source geometry remains unchanged when only its explicitly mapped identities differ. */
    private static boolean unchangedSelectedEdge(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, DetachedWay sourceSelected,
            PrimitiveKey left, PrimitiveKey right, Map<Integer, PrimitiveKey> replacements) {
        Map<PrimitiveKey, PrimitiveKey> originals = new LinkedHashMap<>();
        replacements.forEach((index, key) -> originals.put(key, sourceSelected.nodeKeys().get(index)));
        PrimitiveKey sourceLeft = originals.getOrDefault(left, left);
        PrimitiveKey sourceRight = originals.getOrDefault(right, right);
        int index = sourceSelected.nodeKeys().indexOf(sourceLeft);
        if (index < 0 || index + 1 >= sourceSelected.nodeKeys().size()
                || !sourceSelected.nodeKeys().get(index + 1).equals(sourceRight)
                || !(before.primitives().get(sourceLeft) instanceof DetachedNode oldLeft)
                || !(before.primitives().get(sourceRight) instanceof DetachedNode oldRight)) {
            return false;
        }
        return oldLeft.coordinate().equals(((DetachedNode) after.get(left)).coordinate())
                && oldRight.coordinate().equals(((DetachedNode) after.get(right)).coordinate());
    }

    private static boolean unsupportedBoundaryConnector(ImageCostField image,
            List<MetricSegment> receiverArms, MetricPoint start, MetricPoint end,
            double pitch) {
        return unsupportedBoundaryConnector(image, receiverArms, start, end, pitch, 0.0);
    }

    private static boolean unsupportedBoundaryConnector(ImageCostField image,
            List<MetricSegment> receiverArms, MetricPoint start, MetricPoint end,
            double pitch, double terminalUncertaintyMeters) {
        double length = start.distanceTo(end);
        if (!(length > 1.0e-9)) {
            return true;
        }
        int count = Math.max(1, (int) Math.ceil(length / Math.min(1.0, pitch * 0.5)));
        MetricPoint tangent = new MetricPoint(end.xMeters() - start.xMeters(),
                end.yMeters() - start.yMeters());
        EndpointConnectorSupport support = new EndpointConnectorSupport(length / count, pitch,
                terminalUncertaintyMeters);
        for (int sample = 0; sample < count; sample++) {
            double t = (sample + 0.5) / count;
            MetricPoint point = new MetricPoint(start.xMeters() + t * tangent.xMeters(),
                    start.yMeters() + t * tangent.yMeters());
            ObservationOwnership ownership = image.sampleRoute(point, tangent)
                    .map(value -> value.ownership()).orElse(null);
            boolean clear = receiverArms.stream()
                    .noneMatch(segment -> distanceToSegment(point, segment) <= pitch);
            if (!support.accept(ownership, clear)) {
                return true;
            }
        }
        return !support.directlyObserved();
    }

    private static List<MetricSegment> capturedReceiverArms(NetworkSnapshot before,
            EvidenceSnapshot evidence, PrimitiveKey selectedWayKey, PrimitiveKey junction) {
        List<MetricSegment> arms = new ArrayList<>();
        for (Map.Entry<PrimitiveKey, List<OccurrenceRange>> entry
                : before.closure().editableWayOccurrences().entrySet()) {
            if (entry.getKey().equals(selectedWayKey)
                    || !(before.primitives().get(entry.getKey()) instanceof DetachedWay receiver)
                    || !receiver.nodeKeys().contains(junction)) {
                continue;
            }
            for (OccurrenceRange range : entry.getValue()) {
                for (int index = range.firstIndex(); index < range.lastIndex(); index++) {
                    arms.add(new MetricSegment(
                            metric(before.primitives(), receiver.nodeKeys().get(index), evidence),
                            metric(before.primitives(), receiver.nodeKeys().get(index + 1), evidence)));
                }
            }
        }
        return List.copyOf(arms);
    }

    private static double distanceToSegment(MetricPoint point, MetricSegment segment) {
        double dx = segment.end().xMeters() - segment.start().xMeters();
        double dy = segment.end().yMeters() - segment.start().yMeters();
        double squaredLength = dx * dx + dy * dy;
        if (!(squaredLength > 1.0e-12)) {
            return point.distanceTo(segment.start());
        }
        double fraction = Math.max(0.0, Math.min(1.0,
                ((point.xMeters() - segment.start().xMeters()) * dx
                        + (point.yMeters() - segment.start().yMeters()) * dy) / squaredLength));
        return point.distanceTo(new MetricPoint(segment.start().xMeters() + fraction * dx,
                segment.start().yMeters() + fraction * dy));
    }

    private static boolean unsupportedSelectedInterval(ImageCostField selectedDecisionImage,
            ImageCostField recoveryImage, List<MetricSegment> receiverArms,
            MetricPoint original, MetricPoint neighbor, MetricPoint target, double pitch) {
        double dx = target.xMeters() - neighbor.xMeters();
        double dy = target.yMeters() - neighbor.yMeters();
        double squaredLength = dx * dx + dy * dy;
        if (!(squaredLength > 1.0e-12)) {
            return true;
        }
        double fraction = ((original.xMeters() - neighbor.xMeters()) * dx
                + (original.yMeters() - neighbor.yMeters()) * dy) / squaredLength;
        MetricPoint projected = new MetricPoint(neighbor.xMeters() + fraction * dx,
                neighbor.yMeters() + fraction * dy);
        if (fraction >= 1.0 && original.distanceTo(projected) <= pitch) {
            return false;
        }
        double allowance = Math.max(2.0, pitch);
        MetricPoint start = fraction >= 0.0 && fraction < 1.0
                && original.distanceTo(projected) <= pitch ? projected : neighbor;
        double extension = start.distanceTo(target);
        if (extension <= allowance) {
            return false;
        }
        MetricPoint tangent = new MetricPoint(dx, dy);
        if (!selectedDecisionImage.sampleRoute(original, tangent)
                .map(value -> value.ownership() == ObservationOwnership.DIRECT_TWO_SIDED)
                .orElse(false)) {
            return true;
        }
        int count = Math.max(1, (int) Math.ceil(extension / Math.min(1.0, pitch * 0.5)));
        double unsupported = 0.0;
        for (int sample = 0; sample < count; sample++) {
            double t = (sample + 0.5) / count;
            MetricPoint point = new MetricPoint(start.xMeters()
                    + t * (target.xMeters() - start.xMeters()),
                    start.yMeters() + t * (target.yMeters() - start.yMeters()));
            boolean direct = recoveryImage.sampleRoute(point, tangent)
                    .map(value -> value.ownership() == ObservationOwnership.DIRECT_TWO_SIDED)
                    .orElse(false);
            // A sustained nearby captured receiver arm makes the scalar mode's branch
            // ownership ambiguous; ignore the shared junction core itself.
            if (point.distanceTo(target) > allowance && receiverArms.stream()
                    .anyMatch(segment -> distanceToSegment(point, segment) <= pitch)) {
                direct = false;
            }
            unsupported = direct ? 0.0 : unsupported + extension / count;
            if (unsupported > allowance) {
                return true;
            }
        }
        return false;
    }

    private static double[] bounds(org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricRegion region) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (List<MetricPoint> polygon : region.polygons()) {
            for (MetricPoint point : polygon) {
                minX = Math.min(minX, point.xMeters());
                minY = Math.min(minY, point.yMeters());
                maxX = Math.max(maxX, point.xMeters());
                maxY = Math.max(maxY, point.yMeters());
            }
        }
        return new double[] {minX, minY, maxX, maxY};
    }

    private static Map<PrimitiveKey, List<GeographicPoint>> finalPreviewWays(
            NetworkSnapshot before, Map<PrimitiveKey, DetachedPrimitive> after) {
        Set<PrimitiveKey> movedNodes = new LinkedHashSet<>();
        after.forEach((key, value) -> { PostprocessingValidationWork.visit();
            if (value instanceof DetachedNode node
                    && before.primitives().get(key) instanceof DetachedNode old
                    && !old.coordinate().equals(node.coordinate())) {
                movedNodes.add(key);
            }
        });
        Map<PrimitiveKey, List<GeographicPoint>> result = new LinkedHashMap<>();
        after.entrySet().stream().peek(meteredValue -> PostprocessingValidationWork.visit()).sorted(PostprocessingValidationWork.comparator(Map.Entry.comparingByKey())).forEach(entry -> { PostprocessingValidationWork.visit();
            if (!(entry.getValue() instanceof DetachedWay way)) {
                return;
            }
            DetachedPrimitive oldValue = before.primitives().get(entry.getKey());
            boolean changedSequence = !(oldValue instanceof DetachedWay old)
                    || !old.nodeKeys().equals(way.nodeKeys());
            if (changedSequence || way.nodeKeys().stream().peek(meteredValue -> PostprocessingValidationWork.visit()).anyMatch(movedNodes::contains)) {
                result.put(entry.getKey(), way.nodeKeys().stream().peek(meteredValue -> PostprocessingValidationWork.visit())
                        .map(key -> ((DetachedNode) after.get(key)).coordinate()).toList());
            }
        });
        return Map.copyOf(result);
    }

    private static PrimitiveKey plannedKey(GeneratedCandidatePoint generated) {
        return PrimitiveKey.planned(PrimitiveKey.Type.NODE, generated.originalPointIndex());
    }

    private static Map<PrimitiveKey, Set<PrimitiveKey>> proposedWatches(
            NetworkSnapshot before, Map<PrimitiveKey, DetachedPrimitive> after) {
        Map<PrimitiveKey, Set<PrimitiveKey>> beforeInternal = before.internalIncomingReferrers();
        Map<PrimitiveKey, Set<PrimitiveKey>> afterInternal = internalWatches(after);
        Map<PrimitiveKey, Set<PrimitiveKey>> result = new LinkedHashMap<>();
        for (PrimitiveKey target : after.keySet()) {
            PostprocessingValidationWork.visit();
            PostprocessingValidationWork.charge(afterInternal.get(target).size());
            Set<PrimitiveKey> referrers = new LinkedHashSet<>(afterInternal.get(target));
            if (before.primitives().containsKey(target)) {
                PostprocessingValidationWork.charge(before.incomingReferrerWatches().get(target).size()+
                    (long)beforeInternal.get(target).size());
                Set<PrimitiveKey> external = new LinkedHashSet<>(
                    before.incomingReferrerWatches().get(target));
                external.removeAll(beforeInternal.get(target));
                PostprocessingValidationWork.charge(external.size());
                referrers.addAll(external);
            }
            PostprocessingValidationWork.charge(referrers.size());
            result.put(target, Set.copyOf(referrers));
        }
        PostprocessingValidationWork.charge(result.size());
        return Map.copyOf(result);
    }

    static Map<PrimitiveKey, Set<PrimitiveKey>> internalWatches(
            Map<PrimitiveKey, DetachedPrimitive> values) {
        Map<PrimitiveKey, Set<PrimitiveKey>> result = new LinkedHashMap<>();
        values.keySet().forEach(key -> {PostprocessingValidationWork.visit();result.put(key, new LinkedHashSet<>());});
        for (DetachedPrimitive primitive : values.values()) {
            PostprocessingValidationWork.visit();
            if (primitive instanceof DetachedWay way) {
                way.nodeKeys().forEach(node -> {PostprocessingValidationWork.visit();result.get(node).add(way.key());});
            } else if (primitive instanceof DetachedRelation relation) {
                relation.members().forEach(member -> {
                    PostprocessingValidationWork.visit();result.get(member.memberKey()).add(relation.key());});
            }
        }
        Map<PrimitiveKey, Set<PrimitiveKey>> immutable = new LinkedHashMap<>();
        result.forEach((key, referrers) -> {PostprocessingValidationWork.charge(referrers.size()+1L);immutable.put(key, Set.copyOf(referrers));});
        PostprocessingValidationWork.charge(immutable.size());
        return Map.copyOf(immutable);
    }

    private enum TopologyDefect { NONE, CROSSING, VERTEX_TOUCH, COLLINEAR_OVERLAP }

    /** Contact policy is explicit: old benchmark validation never borrows the current exception. */
    private enum ContextContactPolicy { HISTORICAL_INHERITED_ONLY, CURRENT_INDEPENDENT_REVIEW }

    /** Exact contact details accompany the stable validation codes for review and diagnostics. */
    public record FinalTopologyAssessment(List<String> findingCodes, List<ContextContactAssessment> contacts) {
        public FinalTopologyAssessment {
            findingCodes = List.copyOf(findingCodes);
            contacts = List.copyOf(contacts);
        }
    }

    private record Segment(PrimitiveKey wayKey, int index, PrimitiveKey firstKey,
            PrimitiveKey secondKey, MetricPoint first, MetricPoint second, boolean changed,
            boolean insideSelectedRange, boolean originalFirst, boolean originalSecond,
            CertifiedContextSegmentClipper.ExactChord originalChord) { }

    private static List<String> finalTopologyFindings(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, PrimitiveKey selectedWay,
            OccurrenceRange selectedRange, EvidenceSnapshot evidence) {
        return assessFinalTopology(before, after, selectedWay, selectedRange, evidence, Double.NaN,
                ContextContactPolicy.HISTORICAL_INHERITED_ONLY).findingCodes();
    }

    static List<String> finalTopologyFindings(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, PrimitiveKey selectedWay,
            OccurrenceRange selectedRange, EvidenceSnapshot evidence, double searchHalfWidthMeters) {
        return assessFinalTopology(before, after, selectedWay, selectedRange, evidence,
                searchHalfWidthMeters).findingCodes();
    }

    /** Assesses the actual final graph using the current independent read-only contact policy. */
    public static FinalTopologyAssessment assessFinalTopology(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, PrimitiveKey selectedWay,
            OccurrenceRange selectedRange, EvidenceSnapshot evidence, double searchHalfWidthMeters) {
        return assessFinalTopology(before, after, selectedWay, selectedRange, evidence,
                searchHalfWidthMeters, ContextContactPolicy.CURRENT_INDEPENDENT_REVIEW);
    }

    /** Assesses a detached final graph under the unchanged request's validated copy/port authority. */
    public static FinalTopologyAssessment assessFinalTopology(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, TraceRequest request,
            EvidenceSnapshot authorityEvidence, EvidenceSnapshot evidence, double searchHalfWidthMeters) {
        if (before == null || request == null || authorityEvidence == null || evidence == null
                || !request.networkSnapshotId().equals(before.snapshotId())
                || !request.networkContentHash().equals(before.canonicalHash())
                || !request.evidenceSnapshotId().equals(authorityEvidence.snapshotId())
                || !request.evidenceContentHash().equals(postprocessingEvidenceHash(authorityEvidence))
                || !request.evidenceResolution().equals(authorityEvidence.resolution())
                || !authorityEvidence.sourceIdentity().equals(evidence.sourceIdentity())) {
            throw new IllegalArgumentException("Graph topology request differs from its frozen source");
        }
        org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementRootAuthority.requireAcquisitionEvidence(authorityEvidence,evidence);
        var authority = SharedNodeDisconnectionPlanner.forRequest(request, before);
        return assessFinalTopology(before, after, request.selectedWayKey(), request.selectedRange(),
                evidence, searchHalfWidthMeters, authority.replacements(), authority.proposedPortReplacements());
    }

    /** Refinement may use an exact producer-registered original alternative, retaining root edit authority. */
    public static FinalTopologyAssessment assessFinalTopology(
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementRootAuthority root,
            Map<PrimitiveKey,DetachedPrimitive> after,EvidenceSnapshot evidence,double searchHalfWidthMeters) {
        root.requireAcquisitionEvidence(evidence);
        var request=root.request();var before=root.network();
        var authority=SharedNodeDisconnectionPlanner.forRequest(request,before);
        return assessFinalTopology(before,after,request.selectedWayKey(),request.selectedRange(),evidence,
            searchHalfWidthMeters,authority.replacements(),authority.proposedPortReplacements());
    }
    /** Node identity used by both detached smoothing drafts and their exact edit plans. */
    public static PrimitiveKey smoothingSlotKey(FinalRoutePointId id) {
        return id instanceof ExistingWayNodeOccurrence existing?existing.nodeKey():plannedKey((GeneratedCandidatePoint)id);
    }

    /** An independent contact can remain a review finding only on an unchanged selected slot edge. */
    public static FinalTopologyAssessment validateSmoothingContacts(SmoothingModels.Parent parent,
            ParentBackedComposer.Composed candidate,Map<PrimitiveKey,DetachedPrimitive> after,
            FinalTopologyAssessment measured) {
        if(measured.findingCodes().isEmpty()||measured.findingCodes().stream().anyMatch(ModernSingleWayEditPlanAdapter::blocksTopology))
            return measured;
        boolean witnessed=false;
        for(var contact:measured.contacts()) {
            PostprocessingValidationWork.visit();
            if(contact.disposition()!=ContextContactAssessment.Disposition.REVIEW_REQUIRED)continue;
            if(!hasExactSmoothingContactSlots(parent,candidate,after,contact)
                    ||!unchangedSmoothingSlotEdge(parent,candidate,contact.routeSegmentIndex()))return unprovedSmoothingContact(measured);
            witnessed=true;
        }
        return witnessed?measured:unprovedSmoothingContact(measured);
    }

    /** Finds fully attributed contact edges eligible for exact selected-slot retention. */
    public static Set<Integer> smoothingContactRollbackSlots(SmoothingModels.Parent parent,
            ParentBackedComposer.Composed candidate,Map<PrimitiveKey,DetachedPrimitive> after,
            FinalTopologyAssessment measured) {
        var slots=new LinkedHashSet<Integer>();
        for(var contact:measured.contacts()) {
            PostprocessingValidationWork.visit();
            if(contact.disposition()==ContextContactAssessment.Disposition.REVIEW_REQUIRED
                    &&hasExactSmoothingContactSlots(parent,candidate,after,contact)) {
                slots.add(contact.routeSegmentIndex());
                slots.add(contact.routeSegmentIndex()+1);
            }
        }
        return Set.copyOf(slots);
    }

    private static FinalTopologyAssessment unprovedSmoothingContact(FinalTopologyAssessment measured) {
        var findings=new ArrayList<>(measured.findingCodes());
        findings.add("final-topology:smoothing-contact-changed-or-unproved");
        return new FinalTopologyAssessment(findings,measured.contacts());
    }

    private static boolean unchangedSmoothingSlotEdge(SmoothingModels.Parent parent,
            ParentBackedComposer.Composed candidate,int slot) {
        var original=parent.reference().points();
        return original.get(slot).equals(candidate.points().get(slot))
                &&original.get(slot+1).equals(candidate.points().get(slot+1));
    }

    private static boolean hasExactSmoothingContactSlots(SmoothingModels.Parent parent,
            ParentBackedComposer.Composed candidate,Map<PrimitiveKey,DetachedPrimitive> after,
            ContextContactAssessment contact) {
        var root=parent.reference().root();
        var request=root.request();
        var before=root.network().primitives();
        int index=contact.routeSegmentIndex(),contextIndex=contact.contextSegmentIndex();
        int first=request.selectedRange().firstIndex();
        int slots=parent.pointIds().size();
        if(!request.selectedWayKey().equals(contact.selectedWayKey())||contact.selectedSegmentIndex()!=first+index
                ||index<0||index>=slots-1||candidate.points().size()!=slots||candidate.pointIds().size()!=slots
                ||!(after.get(contact.selectedWayKey()) instanceof DetachedWay selected)
                ||!(before.get(contact.contextWayKey()) instanceof DetachedWay context)
                ||!context.equals(after.get(contact.contextWayKey()))||contextIndex<0||contextIndex>=context.nodeKeys().size()-1
                ||first+index+1>=selected.nodeKeys().size())return false;
        for(int offset=0;offset<2;offset++) {
            PostprocessingValidationWork.visit();
            int slot=index+offset;
            var id=parent.pointIds().get(slot);
            var expected=candidate.points().get(slot);
            var key=smoothingSlotKey(id);
            var contextKey=context.nodeKeys().get(contextIndex+offset);
            if(!id.equals(candidate.pointIds().get(slot))||!key.equals(selected.nodeKeys().get(first+slot))
                    ||!(after.get(key) instanceof DetachedNode actual)||!(before.get(contextKey) instanceof DetachedNode contextNode)
                    ||!contextNode.equals(after.get(contextKey)))return false;
            var frame=parent.evidence().coordinateFrame();
            var geographic=frame.toGeographic(expected);
            if(id instanceof ExistingWayNodeOccurrence&&before.get(key) instanceof DetachedNode source
                    &&expected.equals(frame.toMetric(source.coordinate())))geographic=source.coordinate();
            if(!geographic.equals(actual.coordinate()))return false;
        }
        return true;
    }

    /** Assesses a complete validated plan, including its exact disconnected endpoint identities. */
    public static FinalTopologyAssessment assessFinalTopology(AlignmentEditPlan plan,
            EvidenceSnapshot evidence, double searchHalfWidthMeters) {
        if (plan == null || evidence == null || !plan.evidenceHash().equals(evidence.canonicalHash())
                || !plan.metricFrame().equals(evidence.coordinateFrame())) {
            throw new IllegalArgumentException("Plan topology evidence differs from its frozen source");
        }
        var intent = plan.permissions().sharedNodeDisconnectionIntent();
        if (!intent.isEmpty()) {
            SharedNodeDisconnectionPlanner.requireSourceParity(plan.disconnectionSource(), plan.before(), intent);
            if (!SharedNodeDisconnectionPlanner.replacements(plan.disconnectionSource(), intent)
                    .equals(plan.disconnectedOccurrenceReplacements())) {
                throw new IllegalArgumentException("Plan topology replacement mapping differs");
            }
        }
        return assessFinalTopology(plan.before(), plan.after().primitives(), plan.selectedWayKey(),
                plan.selectedRange(), evidence, searchHalfWidthMeters, plan.disconnectedOccurrenceReplacements(),
                plan.after().proposedPortReplacements());
    }

    private static FinalTopologyAssessment assessFinalTopology(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, PrimitiveKey selectedWay,
            OccurrenceRange selectedRange, EvidenceSnapshot evidence, double searchHalfWidthMeters,
            ContextContactPolicy policy) {
        return assessFinalTopology(before, after, selectedWay, selectedRange, evidence,
                searchHalfWidthMeters, policy, Map.of(), Map.of());
    }

    private static FinalTopologyAssessment assessFinalTopology(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, PrimitiveKey selectedWay,
            OccurrenceRange selectedRange, EvidenceSnapshot evidence, double searchHalfWidthMeters,
            Map<Integer, PrimitiveKey> replacements, Map<ExternalPort, PrimitiveKey> proposedPorts) {
        return assessFinalTopology(before, after, selectedWay, selectedRange, evidence,
                searchHalfWidthMeters, ContextContactPolicy.CURRENT_INDEPENDENT_REVIEW, replacements, proposedPorts);
    }

    private static FinalTopologyAssessment assessFinalTopology(NetworkSnapshot before,
            Map<PrimitiveKey, DetachedPrimitive> after, PrimitiveKey selectedWay,
            OccurrenceRange selectedRange, EvidenceSnapshot evidence, double searchHalfWidthMeters,
            ContextContactPolicy policy, Map<Integer, PrimitiveKey> replacements,
            Map<ExternalPort, PrimitiveKey> proposedPorts) {
        DetachedWay beforeSelected = (DetachedWay) before.primitives().get(selectedWay);
        DetachedWay proposedSelected = (DetachedWay) after.get(selectedWay);
        boolean selectedRing = ClosedWayOccurrences.canonical(beforeSelected.nodeKeys());
        if (selectedRing && (!ClosedWayOccurrences.canonical(proposedSelected.nodeKeys())
            || !beforeSelected.nodeKeys().get(0).equals(proposedSelected.nodeKeys().get(0))
            || !ClosedWayGeometry.preservesDetachedRing(before.primitives(), beforeSelected, after, proposedSelected))) {
            return new FinalTopologyAssessment(List.of("final-topology:INVALID_CLOSED_WAY"), List.of());
        }
        PrimitiveKey selectedFirst = replacements.getOrDefault(selectedRange.firstIndex(),
                beforeSelected.nodeKeys().get(selectedRange.firstIndex()));
        PrimitiveKey selectedLast = replacements.getOrDefault(selectedRange.lastIndex(),
                beforeSelected.nodeKeys().get(selectedRange.lastIndex()));
        List<Segment> segments = new ArrayList<>();
        boolean[] clippedOrExcludedContext = {false};
        after.values().stream().peek(meteredValue -> PostprocessingValidationWork.visit()).filter(DetachedWay.class::isInstance)
                .map(DetachedWay.class::cast).sorted(PostprocessingValidationWork.comparator(java.util.Comparator.comparing(DetachedWay::key)))
                .forEach(way -> { PostprocessingValidationWork.visit();
                    if(way.key().equals(selectedWay))PostprocessingValidationWork.charge(2L*way.nodeKeys().size());
                    int selectedFirstIndex = way.key().equals(selectedWay)
                            ? way.nodeKeys().indexOf(selectedFirst) : -1;
                    int selectedLastIndex = way.key().equals(selectedWay)
                            ? ClosedWayOccurrences.proposedLastIndex(beforeSelected, way, selectedRange, selectedLast) : -1;
                    for (int index = 1; index < way.nodeKeys().size(); index++) {
            PostprocessingValidationWork.visit();
                        PrimitiveKey firstKey = way.nodeKeys().get(index - 1);
                        PrimitiveKey secondKey = way.nodeKeys().get(index);
                        GeographicPoint geographicFirst = geographic(after, firstKey);
                        GeographicPoint geographicSecond = geographic(after, secondKey);
                        var originalChord = CertifiedContextSegmentClipper.originalChord(
                                geographicFirst, geographicSecond, evidence.coordinateFrame());
                        boolean changed = segmentChanged(before, way.key(), firstKey,
                                secondKey, index, after);
                        MetricPoint first;
                        MetricPoint second;
                        boolean originalFirst = true;
                        boolean originalSecond = true;
                        if (changed) {
                            // Edited geometry retains the full certified-domain requirement.
                            first = metric(after, firstKey, evidence);
                            second = metric(after, secondKey, evidence);
                        } else {
                            var clipped = CertifiedContextSegmentClipper.clip(
                                    geographicFirst, geographicSecond,
                                    evidence.coordinateFrame());
                            if (clipped.isEmpty()) {
                                clippedOrExcludedContext[0] = true;
                                first = null;
                                second = null;
                                originalFirst = false;
                                originalSecond = false;
                            } else {
                                var value = clipped.orElseThrow();
                                first = value.start();
                                second = value.end();
                                originalFirst = value.originalStart();
                                originalSecond = value.originalEnd();
                                if (!originalFirst || !originalSecond) {
                                    clippedOrExcludedContext[0] = true;
                                }
                            }
                        }
                        boolean insideSelectedRange = selectedFirstIndex >= 0
                                && selectedLastIndex > selectedFirstIndex
                                && index - 1 >= selectedFirstIndex
                                && index - 1 < selectedLastIndex;
                        segments.add(new Segment(way.key(), index - 1, firstKey, secondKey,
                                first, second, changed, insideSelectedRange,
                                originalFirst, originalSecond, originalChord));
                    }
                });
        if (clippedOrExcludedContext[0]) {
            for (Segment segment : segments) {
            PostprocessingValidationWork.visit();
                if (segment.changed()) {
                    CertifiedContextSegmentClipper.requireChangedInside(
                            segment.first(), segment.second(), evidence.coordinateFrame());
                }
            }
        }
        Set<String> findings = new LinkedHashSet<>();
        List<ContextContactAssessment> contacts = new ArrayList<>();
        var sharedWork=PostprocessingValidationWork.current();
        Set<PrimitiveKey> inherited = sharedWork==null?InheritedNonTransportContacts.prove(before, after,
                selectedWay, selectedRange, evidence, searchHalfWidthMeters):
                InheritedNonTransportContacts.prove(before,after,selectedWay,selectedRange,evidence,searchHalfWidthMeters,
                    ()->{ PostprocessingValidationWork.visit();PostprocessingValidationWork.visit();return false;},PostprocessingValidationWork::charge,sharedWork.owner());
        var contactFrame = CertifiedContextSegmentClipper.prepareOriginalContactFrame(evidence.coordinateFrame());
        var inheritedConnectorRuns = inheritedConnectorRuns(before.primitives(), after);
        try (var pairIndex = sharedWork == null ? null : sharedWork.reserve("changed-topology-pair-index",
                AttemptMemoryLedger.arrayBytes(segments.size() + 1L, Integer.BYTES))) {
            inspectFinalTopologyPairs(before,after,selectedWay,selectedRange,evidence,searchHalfWidthMeters,
                    replacements,proposedPorts,policy,segments,findings,contacts,inherited,contactFrame,inheritedConnectorRuns,
                    selectedRing ? proposedSelected.nodeKeys().size() - 2 : -1);
        }
        return new FinalTopologyAssessment(List.copyOf(findings), contacts);
    }

    private static int[] nextChangedSegmentIndexes(List<Segment> segments) {
        int end=segments.size();
        int[] next=new int[end+1];
        next[end]=end;
        for(int i=end-1;i>=0;i--) {
            PostprocessingValidationWork.visit();
            next[i]=segments.get(i).changed()?i:next[i+1];
        }
        return next;
    }

    private static void inspectFinalTopologyPairs(NetworkSnapshot before,Map<PrimitiveKey,DetachedPrimitive> after,
            PrimitiveKey selectedWay,OccurrenceRange selectedRange,EvidenceSnapshot evidence,double searchHalfWidthMeters,
            Map<Integer,PrimitiveKey> replacements,Map<ExternalPort,PrimitiveKey> proposedPorts,ContextContactPolicy policy,
            List<Segment> segments,Set<String> findings,List<ContextContactAssessment> contacts,Set<PrimitiveKey> inherited,
            CertifiedContextSegmentClipper.OriginalContactFrame contactFrame,Map<PrimitiveKey,int[]> inheritedConnectorRuns,
            int closingSegment) {
        int[] nextChanged=nextChangedSegmentIndexes(segments);
        for (int firstIndex = 0; firstIndex < segments.size(); firstIndex++) {
            PostprocessingValidationWork.visit();
            Segment first = segments.get(firstIndex);
            // Omit only pairs the old loop immediately skipped. Keep the relative order
            // of every remaining pair, including adjacency, shared contacts and findings.
            for (int secondIndex = first.changed()?firstIndex+1:nextChanged[firstIndex+1];
                    secondIndex < segments.size();
                    secondIndex = first.changed()?secondIndex+1:nextChanged[secondIndex+1]) {
                PostprocessingValidationWork.visit();
                Segment second = segments.get(secondIndex);
                boolean sameWay = first.wayKey().equals(second.wayKey());
                boolean seamAdjacency = sameWay && first.wayKey().equals(selectedWay)
                    && first.index() == 0 && second.index() == closingSegment;
                boolean adjacent = seamAdjacency || sameWay && Math.abs(first.index() - second.index()) == 1;
                if (adjacent) {
                    boolean selectedBoundary = first.wayKey().equals(selectedWay)
                            && first.insideSelectedRange() != second.insideSelectedRange();
                    boolean changedSelectedContinuation = first.wayKey().equals(selectedWay)
                            && first.insideSelectedRange() && second.insideSelectedRange()
                            && (first.changed() || second.changed());
                    boolean changedIncidentContinuation = !first.wayKey().equals(selectedWay)
                            && (first.changed() || second.changed());
                    if (changedSelectedContinuation && pairDecision(first, second,
                            evidence.coordinateFrame(), contactFrame).defect()
                                    == TopologyDefect.COLLINEAR_OVERLAP) {
                        findings.add("final-topology:COLLINEAR_OVERLAP");
                    }
                    if ((selectedBoundary || changedIncidentContinuation || seamAdjacency && changedSelectedContinuation)
                            && (seamAdjacency ? CertifiedContextSegmentClipper.originalContinuationReverses(
                                second.originalChord(), first.originalChord()) : continuationReverses(first, second))) {
                        findings.add("final-topology:CONTINUATION");
                    }
                    continue;
                }
                PairDecision decision = pairDecision(first, second, evidence.coordinateFrame(), contactFrame);
                TopologyDefect defect = decision.defect();
                if (defect == TopologyDefect.NONE) {
                    continue;
                }
                if (sameWay && defect == TopologyDefect.VERTEX_TOUCH) {
                    int[] runs = inheritedConnectorRuns.get(first.wayKey());
                    if (runs != null && runs[first.index() + 1] == runs[second.index()]) continue;
                }
                if (defect == TopologyDefect.VERTEX_TOUCH && decision.soleSharedContact()) {
                    continue;
                }
                PrimitiveKey context = first.wayKey().equals(selectedWay) ? second.wayKey()
                        : second.wayKey().equals(selectedWay) ? first.wayKey() : null;
                Segment selectedSegment = first.wayKey().equals(selectedWay) ? first : second;
                Segment contextSegment = first.wayKey().equals(selectedWay) ? second : first;
                var boundaryProof = SharedNodeDisconnectionPlanner.exactBoundaryIdentityChange(before, after,
                        selectedWay, selectedSegment.index(), proposedPorts);
                if (policy == ContextContactPolicy.CURRENT_INDEPENDENT_REVIEW && context != null
                        && (selectedSegment.insideSelectedRange() || boundaryProof != null)) {
                    PostprocessingValidationWork.growScratch(512);
                    ContextContactAssessment assessment = ContextContactAssessment.assess(before, after,
                            selectedWay, selectedRange, selectedSegment.index(), context,
                            contextSegment.index(), ContextContactAssessment.ContactType.valueOf(defect.name()),
                            decision.contact(), evidence, searchHalfWidthMeters, replacements, boundaryProof);
                    contacts.add(assessment);
                    if (assessment.disposition() == ContextContactAssessment.Disposition.REVIEW_REQUIRED) {
                        findings.add(ContextContactAssessment.REVIEW_CODE);
                        if (defect == TopologyDefect.CROSSING && inherited.contains(context)) {
                            findings.add("inherited-nontransport-contact-review-required");
                        }
                        continue;
                    }
                }
                if (policy == ContextContactPolicy.HISTORICAL_INHERITED_ONLY
                        && defect == TopologyDefect.CROSSING && context != null
                        && selectedSegment.insideSelectedRange() && inherited.contains(context)) {
                    findings.add("inherited-nontransport-contact-review-required");
                    continue;
                }
                findings.add("final-topology:" + defect.name());
            }
        }
    }

    private static MetricPoint metric(Map<PrimitiveKey, DetachedPrimitive> values,
            PrimitiveKey nodeKey, EvidenceSnapshot evidence) {
        return evidence.coordinateFrame().toMetric(geographic(values, nodeKey));
    }

    private static String postprocessingEvidenceHash(EvidenceSnapshot evidence) {
        var work=PostprocessingValidationWork.current();return work==null?evidence.canonicalHash():evidence.canonicalHash(work);
    }
    private static GeographicPoint geographic(Map<PrimitiveKey, DetachedPrimitive> values,
            PrimitiveKey nodeKey) {
        DetachedPrimitive primitive = values.get(nodeKey);
        if (!(primitive instanceof DetachedNode node)) {
            throw new IllegalArgumentException("Final topology references an absent node");
        }
        return node.coordinate();
    }

    private static boolean segmentChanged(NetworkSnapshot before, PrimitiveKey wayKey,
            PrimitiveKey firstKey, PrimitiveKey secondKey, int afterEdgeEnd,
            Map<PrimitiveKey, DetachedPrimitive> after) {
        DetachedPrimitive beforePrimitive = before.primitives().get(wayKey);
        if (!(beforePrimitive instanceof DetachedWay beforeWay)) {
            return true;
        }
        List<PrimitiveKey> originalOrder=beforeWay.nodeKeys();
        PostprocessingValidationWork.visit();
        boolean sameEdge=afterEdgeEnd<originalOrder.size()
                && originalOrder.get(afterEdgeEnd-1).equals(firstKey)
                && originalOrder.get(afterEdgeEnd).equals(secondKey);
        if(!sameEdge) {
            for (int index = 1; index < originalOrder.size(); index++) {
                PostprocessingValidationWork.visit();
                if (originalOrder.get(index - 1).equals(firstKey)
                        && originalOrder.get(index).equals(secondKey)) {
                    sameEdge = true;
                    break;
                }
            }
        }
        if (!sameEdge) {
            return true;
        }
        return !java.util.Objects.equals(before.primitives().get(firstKey), after.get(firstKey))
                || !java.util.Objects.equals(before.primitives().get(secondKey), after.get(secondKey));
    }

    /** Only unchanged, originally adjacent coincident identities form inherited connectors. */
    static Map<PrimitiveKey, int[]> inheritedConnectorRuns(Map<PrimitiveKey, DetachedPrimitive> before,
            Map<PrimitiveKey, DetachedPrimitive> after) {
        var result = new HashMap<PrimitiveKey, int[]>();
        for (var primitive : after.values()) {
            PostprocessingValidationWork.visit();
            if (!(primitive instanceof DetachedWay way)
                    || !(before.get(way.key()) instanceof DetachedWay original)) continue;
            var indexes = new HashMap<PrimitiveKey, Integer>();
            var repeated = new HashSet<PrimitiveKey>();
            for (int index = 0; index < original.nodeKeys().size(); index++) {
            PostprocessingValidationWork.visit();
                var key = original.nodeKeys().get(index);
                if (indexes.put(key, index) != null) repeated.add(key);
            }
            int[] runs = new int[way.nodeKeys().size()];
            for (int index = 1; index < runs.length; index++) {
            PostprocessingValidationWork.visit();
                var left = way.nodeKeys().get(index - 1);
                var right = way.nodeKeys().get(index);
                Integer leftIndex = indexes.get(left), rightIndex = indexes.get(right);
                boolean inherited = !left.equals(right) && !repeated.contains(left) && !repeated.contains(right)
                        && leftIndex != null && rightIndex != null && rightIndex == leftIndex + 1
                        && geographic(before, left).equals(geographic(before, right))
                        && geographic(before, left).equals(geographic(after, left))
                        && geographic(before, right).equals(geographic(after, right));
                runs[index] = runs[index - 1] + (inherited ? 0 : 1);
            }
            result.put(way.key(), runs);
        }
        return result;
    }

    private static boolean continuationReverses(Segment first, Segment second) {
        Segment earlier = first.index() < second.index() ? first : second;
        Segment later = earlier == first ? second : first;
        return CertifiedContextSegmentClipper.originalContinuationReverses(
                earlier.originalChord(), later.originalChord());
    }

    private record PairDecision(TopologyDefect defect, boolean soleSharedContact,
            CertifiedContextSegmentClipper.ContactEvidence contact) { }

    private static PairDecision pairDecision(Segment first, Segment second,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.LocalMetricFrame frame,
            CertifiedContextSegmentClipper.OriginalContactFrame contactFrame) {
        var original = CertifiedContextSegmentClipper.originalContactEvidencePrepared(
                first.originalChord(), first.firstKey(), first.secondKey(),
                second.originalChord(), second.firstKey(), second.secondKey(), frame, contactFrame);
        TopologyDefect robust = switch (original.displayDefect()) {
            case NONE -> TopologyDefect.NONE;
            case CROSSING -> TopologyDefect.CROSSING;
            case VERTEX_TOUCH, PROXIMITY_TOUCH -> TopologyDefect.VERTEX_TOUCH;
            case COLLINEAR_OVERLAP -> TopologyDefect.COLLINEAR_OVERLAP;
        };
        TopologyDefect metric = first.first() == null || second.first() == null
                ? TopologyDefect.NONE : classify(first.first(), first.second(),
                        second.first(), second.second());
        TopologyDefect decision = robust == TopologyDefect.CROSSING
                || metric == TopologyDefect.CROSSING ? TopologyDefect.CROSSING
                : robust == TopologyDefect.COLLINEAR_OVERLAP
                    || metric == TopologyDefect.COLLINEAR_OVERLAP
                        ? TopologyDefect.COLLINEAR_OVERLAP
                        : robust == TopologyDefect.VERTEX_TOUCH
                            || metric == TopologyDefect.VERTEX_TOUCH
                                ? TopologyDefect.VERTEX_TOUCH : TopologyDefect.NONE;
        return new PairDecision(decision, original.soleOwnedContact()
                && decision == TopologyDefect.VERTEX_TOUCH, original);
    }

    static boolean continuationReverses(MetricPoint before, MetricPoint boundary,
            MetricPoint after) {
        double ax = boundary.xMeters() - before.xMeters();
        double ay = boundary.yMeters() - before.yMeters();
        double bx = after.xMeters() - boundary.xMeters();
        double by = after.yMeters() - boundary.yMeters();
        double scale = Math.hypot(ax, ay) * Math.hypot(bx, by);
        return scale <= 1.0e-12 || ax * bx + ay * by < -0.25 * scale;
    }

    private static TopologyDefect classify(MetricPoint a, MetricPoint b,
            MetricPoint c, MetricPoint d) {
        double abC = orientation(a, b, c);
        double abD = orientation(a, b, d);
        double cdA = orientation(c, d, a);
        double cdB = orientation(c, d, b);
        double epsilon = 1.0e-8;
        boolean collinear = Math.abs(abC) <= epsilon && Math.abs(abD) <= epsilon
                && Math.abs(cdA) <= epsilon && Math.abs(cdB) <= epsilon;
        if (collinear) {
            double overlap = Math.min(Math.max(a.xMeters(), b.xMeters()),
                            Math.max(c.xMeters(), d.xMeters()))
                    - Math.max(Math.min(a.xMeters(), b.xMeters()),
                            Math.min(c.xMeters(), d.xMeters()));
            if (Math.abs(a.xMeters() - b.xMeters()) < Math.abs(a.yMeters() - b.yMeters())) {
                overlap = Math.min(Math.max(a.yMeters(), b.yMeters()),
                                Math.max(c.yMeters(), d.yMeters()))
                        - Math.max(Math.min(a.yMeters(), b.yMeters()),
                                Math.min(c.yMeters(), d.yMeters()));
            }
            return overlap > epsilon ? TopologyDefect.COLLINEAR_OVERLAP
                    : overlap >= -epsilon ? TopologyDefect.VERTEX_TOUCH : TopologyDefect.NONE;
        }
        if (abC * abD < -epsilon * epsilon && cdA * cdB < -epsilon * epsilon) {
            return TopologyDefect.CROSSING;
        }
        if (pointOnSegment(a, b, c, epsilon) || pointOnSegment(a, b, d, epsilon)
                || pointOnSegment(c, d, a, epsilon) || pointOnSegment(c, d, b, epsilon)) {
            return TopologyDefect.VERTEX_TOUCH;
        }
        return TopologyDefect.NONE;
    }

    private static boolean pointOnSegment(MetricPoint a, MetricPoint b,
            MetricPoint point, double epsilon) {
        return Math.abs(orientation(a, b, point)) <= epsilon
                && point.xMeters() >= Math.min(a.xMeters(), b.xMeters()) - epsilon
                && point.xMeters() <= Math.max(a.xMeters(), b.xMeters()) + epsilon
                && point.yMeters() >= Math.min(a.yMeters(), b.yMeters()) - epsilon
                && point.yMeters() <= Math.max(a.yMeters(), b.yMeters()) + epsilon;
    }

    private static double orientation(MetricPoint a, MetricPoint b, MetricPoint c) {
        return (b.xMeters() - a.xMeters()) * (c.yMeters() - a.yMeters())
                - (b.yMeters() - a.yMeters()) * (c.xMeters() - a.xMeters());
    }

    private static ValidationReport validation(FinalGeometryEvaluator.Result quality,
            JunctionPolicy junctionPolicy, FinalTopologyAssessment topology) {
        return validation(FinalGeometryEvaluator.withContextContacts(quality, topology.contacts()),
                junctionPolicy, topology.findingCodes());
    }

    private static ValidationReport validation(FinalGeometryEvaluator.Result quality,
            JunctionPolicy junctionPolicy, List<String> topologyFindings) {
        ValidationReport.Disposition disposition = switch (quality.disposition()) {
            case APPLICABLE -> ValidationReport.Disposition.APPLICABLE;
            case REVIEW_REQUIRED -> ValidationReport.Disposition.REVIEW_REQUIRED;
            case HARD_BLOCKED -> ValidationReport.Disposition.HARD_BLOCKED;
        };
        List<String> findings = new ArrayList<>(quality.findings().stream()
            .map(finding -> "modern-final:" + finding.code().name()).distinct().toList());
        findings.addAll(topologyFindings);
        if (topologyFindings.stream().anyMatch(ModernSingleWayEditPlanAdapter::blocksTopology)) {
            disposition = ValidationReport.Disposition.HARD_BLOCKED;
        } else if (!topologyFindings.isEmpty() && disposition != ValidationReport.Disposition.HARD_BLOCKED) {
            disposition = ValidationReport.Disposition.REVIEW_REQUIRED;
        }
        if (junctionPolicy != JunctionPolicy.FIXED) {
            if (disposition != ValidationReport.Disposition.HARD_BLOCKED) {
                disposition = ValidationReport.Disposition.REVIEW_REQUIRED;
            }
            findings.add("network-review-required");
        }
        return new ValidationReport(disposition, findings);
    }

    private static boolean blocksTopology(String finding) {
        return !finding.equals("inherited-nontransport-contact-review-required")
                && !finding.equals(ContextContactAssessment.REVIEW_CODE);
    }

    private static final class TopologyConversion {
        private final Map<PrimitiveKey, TopologyNetwork.Id> ids = new LinkedHashMap<>();
        private final Map<TopologyNetwork.Id, PrimitiveKey> keys = new LinkedHashMap<>();
        private final EvidenceSnapshot evidence;
        private final Map<PrimitiveKey, DetachedPrimitive> sourceValues;
        private long nextLocal;

        private TopologyConversion(Map<PrimitiveKey, DetachedPrimitive> values,
                EvidenceSnapshot evidence) {
            this.evidence = evidence;
            this.sourceValues = values;
            long local = 1L;
            for (PrimitiveKey key : values.keySet().stream().sorted().toList()) {
                TopologyNetwork.Id id = key.identityKind() == PrimitiveKey.IdentityKind.OSM_UNIQUE
                        ? TopologyNetwork.Id.existing(type(key.type()), key.id())
                        : TopologyNetwork.Id.planned(type(key.type()), local++);
                ids.put(key, id);
                keys.put(id, key);
            }
            nextLocal = values.keySet().stream()
                    .filter(key -> key.identityKind() == PrimitiveKey.IdentityKind.PLAN_LOCAL)
                    .mapToLong(PrimitiveKey::id).max().orElse(0L) + 1L;
        }

        private TopologyNetwork.Id id(PrimitiveKey key) {
            TopologyNetwork.Id id = ids.get(key);
            if (id == null) {
                throw new IllegalArgumentException("Topology identity is outside the captured plan: " + key);
            }
            return id;
        }

        private void reservePlanNodeKeysBefore(long firstAvailable) {
            nextLocal = Math.max(nextLocal, firstAvailable);
        }

        private TopologyNetwork toTopology() {
            List<TopologyNetwork.Node> nodes = new ArrayList<>();
            List<TopologyNetwork.Way> ways = new ArrayList<>();
            List<TopologyNetwork.Relation> relations = new ArrayList<>();
            ids.forEach((key, id) -> {
                DetachedPrimitive primitive = value(key);
                if (primitive instanceof DetachedNode node) {
                    MetricPoint point = evidence.coordinateFrame().toMetric(node.coordinate());
                    nodes.add(new TopologyNetwork.Node(id,
                            new TopologyNetwork.Point(point.xMeters(), point.yMeters()), node.tags()));
                } else if (primitive instanceof DetachedWay way) {
                    ways.add(new TopologyNetwork.Way(id,
                            way.nodeKeys().stream().map(this::id).toList(), way.tags()));
                } else if (primitive instanceof DetachedRelation relation) {
                    relations.add(new TopologyNetwork.Relation(id, relation.members().stream()
                            .map(member -> new TopologyNetwork.RelationMember(
                                    id(member.memberKey()), member.role())).toList(),
                            relation.tags(), TopologyNetwork.Completeness.COMPLETE));
                }
            });
            return new TopologyNetwork(nodes, ways, relations);
        }

        private DetachedPrimitive value(PrimitiveKey key) {
            return sourceValues.get(key);
        }

        private Map<PrimitiveKey, DetachedPrimitive> toDetached(TopologyNetwork topology,
                Map<PrimitiveKey, DetachedPrimitive> base) {
            Map<PrimitiveKey, DetachedPrimitive> result = new LinkedHashMap<>();
            topology.nodes().values().stream().sorted(java.util.Comparator.comparing(TopologyNetwork.Node::id))
                    .forEach(node -> {
                        PrimitiveKey key = key(node.id());
                        DetachedPrimitive oldValue = base.get(key);
                        if (oldValue instanceof DetachedNode old) {
                            MetricPoint oldMetric = evidence.coordinateFrame().toMetric(old.coordinate());
                            if (Double.compare(oldMetric.xMeters(), node.point().xMeters()) == 0
                                    && Double.compare(oldMetric.yMeters(), node.point().yMeters()) == 0
                                    && old.tags().equals(node.tags())) {
                                result.put(key, old);
                                return;
                            }
                        }
                        GeographicPoint coordinate = evidence.coordinateFrame().toGeographic(
                                new MetricPoint(node.point().xMeters(), node.point().yMeters()));
                        boolean oldModified = oldValue instanceof DetachedNode old && old.modified();
                        boolean changed = !(oldValue instanceof DetachedNode old)
                                || !old.coordinate().equals(coordinate) || !old.tags().equals(node.tags());
                        result.put(key, new DetachedNode(key, coordinate, node.tags(), false,
                                oldModified || changed));
                    });
            topology.ways().values().stream().sorted(java.util.Comparator.comparing(TopologyNetwork.Way::id))
                    .forEach(way -> {
                        PrimitiveKey key = key(way.id());
                        List<PrimitiveKey> nodeKeys = way.nodeIds().stream().map(this::key).toList();
                        DetachedPrimitive oldValue = base.get(key);
                        if (oldValue instanceof DetachedWay old
                                && old.nodeKeys().equals(nodeKeys) && old.tags().equals(way.tags())) {
                            result.put(key, old);
                            return;
                        }
                        boolean oldModified = oldValue instanceof DetachedWay old && old.modified();
                        boolean changed = !(oldValue instanceof DetachedWay old)
                                || !old.nodeKeys().equals(nodeKeys) || !old.tags().equals(way.tags());
                        result.put(key, new DetachedWay(key, nodeKeys, way.tags(), false,
                                oldModified || changed));
                    });
            topology.relations().values().stream()
                    .sorted(java.util.Comparator.comparing(TopologyNetwork.Relation::id))
                    .forEach(relation -> {
                        PrimitiveKey key = key(relation.id());
                        List<DetachedRelationMember> members = relation.members().stream()
                                .map(member -> new DetachedRelationMember(
                                        key(member.memberId()), member.role())).toList();
                        DetachedPrimitive oldValue = base.get(key);
                        if (oldValue instanceof DetachedRelation old
                                && old.members().equals(members) && old.tags().equals(relation.tags())) {
                            result.put(key, old);
                            return;
                        }
                        boolean oldModified = oldValue instanceof DetachedRelation old && old.modified();
                        boolean changed = !(oldValue instanceof DetachedRelation old)
                                || !old.members().equals(members) || !old.tags().equals(relation.tags());
                        result.put(key, new DetachedRelation(key, members, relation.tags(), false,
                                oldModified || changed));
                    });
            return result;
        }

        private PrimitiveKey key(TopologyNetwork.Id id) {
            PrimitiveKey known = keys.get(id);
            if (known != null) {
                return known;
            }
            PrimitiveKey created = PrimitiveKey.planned(type(id.type()), nextLocal++);
            keys.put(id, created);
            ids.put(created, id);
            return created;
        }

        private static TopologyNetwork.PrimitiveType type(PrimitiveKey.Type type) {
            return TopologyNetwork.PrimitiveType.valueOf(type.name());
        }

        private static PrimitiveKey.Type type(TopologyNetwork.PrimitiveType type) {
            return PrimitiveKey.Type.valueOf(type.name());
        }
    }
}
