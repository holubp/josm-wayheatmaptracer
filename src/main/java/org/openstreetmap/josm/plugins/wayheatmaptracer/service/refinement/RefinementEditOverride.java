package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedNode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId.ExistingWayNodeOccurrence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.PrimitiveKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.OperationTicket;

/** Attempt-bound permission for an ordinary interior node's displacement from its captured coordinate. */
public final class RefinementEditOverride {
    public static final String REVIEW_FINDING = "refinement-edit-radius-override";
    public static final double MAXIMUM_RADIUS_MULTIPLIER = 2.0;
    public static final double DISTANCE_TOLERANCE_METERS = 1e-7;

    private final OperationTicket ticket;
    private final ParentTraceReference parent;

    private RefinementEditOverride(OperationTicket ticket, ParentTraceReference parent) {
        this.ticket = ticket;
        this.parent = parent;
    }

    /** Called only when the user explicitly confirms the edit limit for this retry. */
    public static RefinementEditOverride authorize(OperationTicket ticket, ParentTraceReference parent) {
        requireOperation(ticket, parent);
        return new RefinementEditOverride(ticket, parent);
    }

    /** Binds an operation to the full selected parent, with or without an edit-limit grant. */
    public static void requireOperation(OperationTicket ticket, ParentTraceReference parent) {
        if (ticket == null) throw new IllegalArgumentException("An owned refinement operation is required");
        Objects.requireNonNull(parent);
        var smoothing = ticket.smoothingInput();
        var stage = smoothing.isPresent() ? smoothing.orElseThrow().unsmoothedParent() : ticket.parent();
        var choice = smoothing.isPresent() ? smoothing.orElseThrow().unsmoothedChoice() : ticket.choice();
        if (!stage.equals(parent.parentStage()) || !choice.equals(parent.parentChoice())
                || ticket.mode() != parent.editAuthority().request().geometryMode()
                || parent.operationBinding().filter(binding -> binding.ticket() != ticket).isPresent()
                || !parent.originalRange().equals(parent.root().request().selectedRange())) {
            throw new IllegalArgumentException("Refinement edit override does not match the selected parent");
        }
    }

    public void requireMatches(OperationTicket actualTicket, ParentTraceReference actualParent) {
        if (!ticket.equals(actualTicket) || parent != actualParent) {
            throw new IllegalArgumentException("Refinement edit override belongs to another attempt or parent");
        }
    }

    public static boolean exceedsOrdinaryRadius(double displacementMeters, double ordinaryRadiusMeters) {
        return displacementMeters > ordinaryRadiusMeters + DISTANCE_TOLERANCE_METERS;
    }

    public boolean permitsBeyondOrdinaryRadius(ExistingWayNodeOccurrence existing, double displacementMeters) {
        return qualifies(parent,existing,displacementMeters);
    }

    static boolean qualifies(ParentTraceReference parent,ExistingWayNodeOccurrence existing,double displacementMeters) {
        var root = parent.editAuthority();
        double ordinaryRadius = root.request().permissions().ordinaryRadiusMeters();
        if (!Double.isFinite(displacementMeters) || !exceedsOrdinaryRadius(displacementMeters, ordinaryRadius)
                || displacementMeters / MAXIMUM_RADIUS_MULTIPLIER > ordinaryRadius + DISTANCE_TOLERANCE_METERS / MAXIMUM_RADIUS_MULTIPLIER) {
            return false;
        }
        var network = root.network();
        var closure = network.closure();
        var way = (DetachedWay) network.primitives().get(root.request().selectedWayKey());
        var key = existing.nodeKey();
        int occurrence = existing.originalOccurrenceIndex();
        if (!existing.wayKey().equals(way.key()) || !strictlyInterior(parent.originalRange(), occurrence)
                || !way.nodeKeys().get(occurrence).equals(key) || key.identityKind() != PrimitiveKey.IdentityKind.OSM_UNIQUE
                || !(network.primitives().get(key) instanceof DetachedNode node) || node.deleted()
                || !node.tags().isEmpty() || !closure.editableExistingKeys().contains(key)
                || !closure.movableExistingNodeKeys().contains(key) || closure.protectedExistingNodeKeys().contains(key)
                || parent.frozenAnchors().containsKey(occurrence)
                || !network.incomingReferrerWatches().getOrDefault(key, Set.of()).equals(Set.of(way.key()))) {
            return false;
        }
        for (int index = 0; index < way.nodeKeys().size(); index++) {
            PostprocessingValidationWork.visit();
            if (index != occurrence && key.equals(way.nodeKeys().get(index))) return false;
        }
        return root.frozenGeometryProof().isPresent()
                && root.frozenGeometryProof().orElseThrow().ranges().stream()
                    .peek(range -> PostprocessingValidationWork.visit()).noneMatch(range -> contains(range, occurrence))
                && closure.editableWayOccurrences().getOrDefault(way.key(), List.of()).stream()
                    .peek(range -> PostprocessingValidationWork.visit()).anyMatch(range -> strictlyInterior(range, occurrence));
    }

    private static boolean strictlyInterior(OccurrenceRange range, int occurrence) {
        return range.firstIndex() < occurrence && occurrence < range.lastIndex();
    }

    private static boolean contains(OccurrenceRange range, int occurrence) {
        return range.firstIndex() <= occurrence && occurrence <= range.lastIndex();
    }
}
