package org.openstreetmap.josm.plugins.wayheatmaptracer.model;

import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementEditOverride;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.CollisionEnvelopeQuery;

import java.util.List;
import java.util.ArrayList;
import java.util.Set;

/** Collision coverage for an unchanged pair of selected Legacy Move node occurrences. */
public final class LegacyMoveChordAuthority {
    public static final String REVIEW_FINDING = "refinement-final:MOVE_CHORD_OUTSIDE_EDIT_CORRIDOR";

    private LegacyMoveChordAuthority() { }

    /** Detached geometry facts. They can be reproduced without a live Apply permission. */
    public record Facts(List<Integer> chordStarts, List<Integer> overRadiusOccurrences) {
        public Facts {
            chordStarts = List.copyOf(chordStarts);
            overRadiusOccurrences = List.copyOf(overRadiusOccurrences);
            if (chordStarts.isEmpty() || !ordered(chordStarts) || !ordered(overRadiusOccurrences))
                throw new IllegalArgumentException("Move chord facts require canonical occurrence order");
        }

        private static boolean ordered(List<Integer> occurrences) {
            int previous = -1;
            for (int occurrence : occurrences) {
                if (occurrence <= previous) return false;
                previous = occurrence;
            }
            return true;
        }
    }

    /** The before snapshot must carry the dedicated live query version and existing-node scope. */
    public static boolean hasCollisionCapture(NetworkSnapshot before, RecoveryPermissions permissions) {
        var closure = before.closure();
        return before.role() == SnapshotRole.CAPTURED_BEFORE
                && CollisionEnvelopeQuery.isOriginalLegacyMove(closure.queryVersion())
                && closure.scope() == ClosureDescriptor.Scope.EDIT_COMPONENT
                && closure.nearbyGeometryComplete()
                && !closure.mayCreateNodes() && closure.removableExistingNodeKeys().isEmpty()
                && !permissions.widerDiscovery() && !permissions.reconstructIncidentWays()
                && permissions.junctionPolicy() != JunctionPolicy.REATTACH
                && permissions.sharedNodeDisconnectionIntent().isEmpty();
    }

    /** Checks the full ordered existing-slot sequence for this exact selected interval. */
    public static boolean sameOccurrences(List<FinalRoutePointId> ids, DetachedWay way, OccurrenceRange range) {
        if (ids.size() != range.size()) return false;
        for (int index = 0; index < range.size(); index++) {
            PostprocessingValidationWork.visit();
            int occurrence = range.firstIndex() + index;
            if (!(ids.get(index) instanceof FinalRoutePointId.ExistingWayNodeOccurrence existing)
                    || !existing.wayKey().equals(way.key()) || existing.originalOccurrenceIndex() != occurrence
                    || !existing.nodeKey().equals(way.nodeKeys().get(occurrence))) return false;
        }
        return true;
    }

    /** Rederives every changed chord and over-radius occurrence from the exact proposed graph. */
    public static Facts derive(NetworkSnapshot before, NetworkSnapshot after, DetachedWay way, OccurrenceRange range,
            LocalMetricFrame frame, RecoveryPermissions permissions) {
        if (!hasCollisionCapture(before, permissions)
                || !(after.primitives().get(way.key()) instanceof DetachedWay proposed)
                || !proposed.nodeKeys().equals(way.nodeKeys())) return null;
        var starts = new ArrayList<Integer>();
        var overRadius = new ArrayList<Integer>();
        MetricPoint previousTarget = null;
        boolean previousMoved = false;
        for (int occurrence = range.firstIndex(); occurrence <= range.lastIndex(); occurrence++) {
            PostprocessingValidationWork.visit();
            var key = way.nodeKeys().get(occurrence);
            if (!(before.primitives().get(key) instanceof DetachedNode original)
                    || !(after.primitives().get(key) instanceof DetachedNode proposedNode))
                throw new IllegalArgumentException("Move chord occurrence lacks exact node coordinates");
            var start = frame.toMetric(original.coordinate());
            var end = frame.toMetric(proposedNode.coordinate());
            boolean moved = !original.coordinate().equals(proposedNode.coordinate());
            if (previousTarget != null && (moved || previousMoved)
                    && !before.closure().editRegion().containsSegment(previousTarget, end)) {
                if (!covers(before, way, range, permissions, frame, occurrence - 1, previousTarget, end))
                    throw new IllegalArgumentException("Move chord lacks complete original collision coverage");
                starts.add(occurrence - 1);
            }
            if (moved && RefinementEditOverride.exceedsOrdinaryRadius(start.distanceTo(end),
                    permissions.ordinaryRadiusMeters())) overRadius.add(occurrence);
            previousTarget = end;
            previousMoved = moved;
        }
        if (starts.isEmpty()) return null;
        for (int occurrence : overRadius) {
            var key = way.nodeKeys().get(occurrence);
            var node = (DetachedNode) before.primitives().get(key);
            var target = (DetachedNode) after.primitives().get(key);
            double distance = frame.toMetric(node.coordinate()).distanceTo(frame.toMetric(target.coordinate()));
            if (occurrence == range.firstIndex() || occurrence == range.lastIndex()
                    || way.nodeKeys().indexOf(key) != occurrence || way.nodeKeys().lastIndexOf(key) != occurrence
                    || !before.closure().movableExistingNodeKeys().contains(key)
                    || node.deleted() || !node.tags().isEmpty()
                    || before.closure().editableWayOccurrences().getOrDefault(way.key(), List.of()).stream()
                        .peek(ignored -> PostprocessingValidationWork.visit())
                        .noneMatch(editable -> editable.firstIndex() < occurrence && occurrence < editable.lastIndex())
                    || !before.incomingReferrerWatches().getOrDefault(key, Set.of()).equals(Set.of(way.key()))
                    || distance > RefinementEditOverride.MAXIMUM_RADIUS_MULTIPLIER * permissions.ordinaryRadiusMeters()
                        + RefinementEditOverride.DISTANCE_TOLERANCE_METERS) {
                throw new IllegalArgumentException("Move chord plan has an ineligible over-radius occurrence");
            }
        }
        return new Facts(starts, overRadius);
    }

    /**
     * Proves coverage of the entire chord in addition to original and destination point authority.
     * Callers establish the unchanged route sequence and independently validate topology,
     * the exact node-movement limit, and any required per-attempt confirmation.
     */
    public static boolean covers(NetworkSnapshot before, DetachedWay selected, OccurrenceRange range,
            RecoveryPermissions permissions, LocalMetricFrame frame,
            int leftOccurrence, MetricPoint left, MetricPoint right) {
        if (!hasCollisionCapture(before, permissions) || leftOccurrence < range.firstIndex()
                || leftOccurrence >= range.lastIndex()
                || before.closure().editableWayOccurrences().getOrDefault(selected.key(), List.of()).stream()
                    .peek(ignored -> PostprocessingValidationWork.visit())
                    .noneMatch(editable -> editable.firstIndex() <= leftOccurrence
                            && editable.lastIndex() > leftOccurrence)) {
            return false;
        }
        var leftKey = selected.nodeKeys().get(leftOccurrence);
        var rightKey = selected.nodeKeys().get(leftOccurrence + 1);
        if (leftKey.equals(rightKey) || !(before.primitives().get(leftKey) instanceof DetachedNode oldLeft)
                || !(before.primitives().get(rightKey) instanceof DetachedNode oldRight)
                || oldLeft.deleted() || oldRight.deleted()) {
            return false;
        }
        double limit = RefinementEditOverride.MAXIMUM_RADIUS_MULTIPLIER * permissions.ordinaryRadiusMeters()
                + RefinementEditOverride.DISTANCE_TOLERANCE_METERS;
        return endpoint(before.closure(), frame.toMetric(oldLeft.coordinate()), left, leftKey, limit)
                && endpoint(before.closure(), frame.toMetric(oldRight.coordinate()), right, rightKey, limit)
                && before.closure().collisionEnvelope().containsSegment(left, right);
    }

    private static boolean endpoint(ClosureDescriptor closure, MetricPoint source, MetricPoint destination,
            PrimitiveKey key, double limit) {
        return source.distanceTo(destination) <= limit
                && (source.equals(destination) || closure.movableExistingNodeKeys().contains(key))
                && closure.editRegion().containsSegment(source, destination);
    }
}
