package org.openstreetmap.josm.plugins.wayheatmaptracer.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SelectionContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.PolylineMath;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.PolylineMath.ProjectionOnPolyline;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyPreciseGeometry;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyTopologyPlanner;

/** Pure planner shared by preview safety and precise command execution. */
public final class PreviewNodeAssignmentPlanner {
    private static final double LOCAL_SEARCH_FRACTION = 0.08;
    private static final double LOCAL_SEARCH_METERS = 35.0;
    private static final double RING_ANCHOR_MATCH_EPSILON = 1e-7;

    private PreviewNodeAssignmentPlanner() {
    }

    /**
     * Plans fixed and topology-relevant existing nodes for precise-shape mode.
     *
     * @param selection selected way segment
     * @param sourcePolyline selected source geometry in node order
     * @param previewPolyline final preview geometry
     * @return immutable assignments ordered along the source segment
     */
    public static List<NodeAssignment> preciseAssignments(
        SelectionContext selection,
        List<EastNorth> sourcePolyline,
        List<EastNorth> previewPolyline
    ) {
        requireCompatibleSource(selection, sourcePolyline);
        requirePolyline(previewPolyline, "Preview");
        return LegacyTopologyPlanner.preciseAssignments(LegacyPreciseGeometry.fromEastNorth(sourcePolyline),
            LegacyPreciseGeometry.fromEastNorth(previewPolyline), preciseOccurrences(selection),
            selection.hasClosingPair()).stream()
            .map(assignment -> new NodeAssignment(selection.segmentNodes().get(assignment.sourceIndex()),
                sourcePolyline.get(assignment.sourceIndex()), assignment.fixed()
                    ? sourcePolyline.get(assignment.sourceIndex())
                    : new EastNorth(assignment.target().east(), assignment.target().north()),
                assignment.sourceFraction(), assignment.previewFraction(), assignment.fixed()))
            .toList();
    }

    /**
     * Constrains precise preview geometry to the topology-anchor targets used by the command.
     *
     * @param selection selected way segment
     * @param sourcePolyline selected source geometry in node order
     * @param previewPolyline optimized preview geometry
     * @return geometry containing every exact proposed protected-node position
     */
    public static List<EastNorth> constrainPreciseTopology(
        SelectionContext selection,
        List<EastNorth> sourcePolyline,
        List<EastNorth> previewPolyline
    ) {
        requireCompatibleSource(selection, sourcePolyline);
        requirePolyline(previewPolyline, "Preview");
        return LegacyPreciseGeometry.asEastNorth(LegacyTopologyPlanner.constrain(
            LegacyPreciseGeometry.fromEastNorth(sourcePolyline),
            LegacyPreciseGeometry.fromEastNorth(previewPolyline), preciseOccurrences(selection),
            selection.hasClosingPair()));
    }

    /** Maps protected ring occurrences to the exact reviewed vertices used by precise Apply. */
    public static Map<Integer, NodeAssignment> preciseRingSlots(List<NodeAssignment> assignments, List<EastNorth> preview) {
        Map<Integer, NodeAssignment> slots = new LinkedHashMap<>();
        int previous = -1;
        for (NodeAssignment assignment : assignments) {
            int slot;
            if (assignment.sourceFraction() == 0.0) {
                slot = 0;
            } else if (assignment.sourceFraction() == 1.0) {
                slot = preview.size() - 1;
            } else {
                slot = previous + 1;
                while (slot < preview.size() - 1 && !matchesRingSlot(assignment, preview.get(slot))) {
                    slot++;
                }
            }
            if (slot <= previous || !matchesRingSlot(assignment, preview.get(slot))) {
                throw new IllegalStateException("A protected ring occurrence is missing from the reviewed preview");
            }
            slots.put(slot, assignment);
            previous = slot;
        }
        return java.util.Collections.unmodifiableMap(slots);
    }

    private static boolean matchesRingSlot(NodeAssignment assignment, EastNorth point) {
        return assignment.fixed() ? assignment.target().equals(point)
            : assignment.target().distance(point) <= RING_ANCHOR_MATCH_EPSILON;
    }

    private static List<LegacyTopologyPlanner.Occurrence> preciseOccurrences(SelectionContext selection) {
        int last = selection.segmentNodes().size() - 1;
        List<LegacyTopologyPlanner.Occurrence> occurrences = new ArrayList<>(last + 1);
        for (int index = 0; index <= last; index++) {
            Node node = selection.segmentNodes().get(index);
            occurrences.add(new LegacyTopologyPlanner.Occurrence(index, selection.fixedNodes().contains(node),
                isTopologyAnchor(selection, node, index, last)));
        }
        return List.copyOf(occurrences);
    }

    /**
     * Plans every selected node for move-existing-nodes mode.
     *
     * @param selection selected way segment
     * @param sourcePolyline selected source geometry in node order
     * @param previewPolyline final preview geometry
     * @return immutable assignments ordered along the source segment
     */
    public static List<NodeAssignment> moveExistingAssignments(
        SelectionContext selection,
        List<EastNorth> sourcePolyline,
        List<EastNorth> previewPolyline
    ) {
        requireCompatibleSource(selection, sourcePolyline);
        requirePolyline(previewPolyline, "Preview");
        List<Double> sourceFractions = PolylineMath.fractionsForSegment(sourcePolyline);
        List<Double> previewFractions = PolylineMath.fractionsForSegment(previewPolyline);
        List<NodeAssignment> assignments = new ArrayList<>(selection.segmentNodes().size());
        double previewLength = PolylineMath.length(previewPolyline);
        double window = Math.max(LOCAL_SEARCH_FRACTION, LOCAL_SEARCH_METERS / Math.max(1.0, previewLength));
        for (int index = 0; index < selection.segmentNodes().size(); index++) {
            Node node = selection.segmentNodes().get(index);
            double sourceFraction = sourceFractions.get(index);
            boolean fixed = selection.fixedNodes().contains(node);
            if (selection.hasClosingPair() && (index == 0 || index == selection.segmentNodes().size() - 1)) {
                EastNorth seam = sourcePolyline.get(index);
                EastNorth endpoint = previewPolyline.get(index == 0 ? 0 : previewPolyline.size() - 1);
                if (!fixed || !seam.equals(endpoint)) {
                    throw new IllegalStateException("The final preview is missing its fixed closing pair");
                }
                assignments.add(new NodeAssignment(node, seam, seam, sourceFraction, sourceFraction, true));
                continue;
            }
            ProjectionOnPolyline projection = previewPolyline.size() == selection.segmentNodes().size()
                ? new ProjectionOnPolyline(previewPolyline.get(index), previewFractions.get(index), 0.0)
                : PolylineMath.closestPointNearFraction(previewPolyline, previewFractions,
                    sourcePolyline.get(index), sourceFraction, window);
            assignments.add(new NodeAssignment(node, sourcePolyline.get(index),
                fixed ? sourcePolyline.get(index) : projection.point(), sourceFraction,
                projection.fraction(), fixed));
        }
        requireMonotonic(assignments);
        return List.copyOf(assignments);
    }

    /**
     * Converts assignments to the stable-id representation carried by candidates.
     *
     * @param assignments planned existing-node assignments
     * @return immutable node-id to target-coordinate map
     */
    public static Map<Long, EastNorth> targetMap(List<NodeAssignment> assignments) {
        return targetMap(null, assignments);
    }

    /** Coalesces the two proved fixed boundary occurrences into their one primitive target. */
    public static Map<Long, EastNorth> targetMap(SelectionContext selection, List<NodeAssignment> assignments) {
        Map<Long, EastNorth> result = new LinkedHashMap<>();
        for (int index = 0; index < assignments.size(); index++) {
            NodeAssignment assignment = assignments.get(index);
            EastNorth previous = result.putIfAbsent(assignment.node().getUniqueId(), assignment.target());
            if (previous != null) {
                NodeAssignment opening = assignments.get(0);
                if (selection == null || !selection.hasClosingPair() || index != assignments.size() - 1
                    || assignment.node() != selection.segmentNodes().get(0) || opening.node() != assignment.node()
                    || !opening.fixed() || !assignment.fixed() || !selection.fixedNodes().contains(assignment.node())
                    || opening.sourceFraction() != 0.0 || opening.previewFraction() != 0.0
                    || assignment.sourceFraction() != 1.0 || assignment.previewFraction() != 1.0
                    || !opening.source().equals(opening.target()) || !assignment.source().equals(assignment.target())
                    || !opening.source().equals(assignment.source())) {
                    throw new IllegalStateException("Selected node occurs more than once in the assignment plan");
                }
            }
        }
        return Map.copyOf(result);
    }

    private static boolean isTopologyAnchor(SelectionContext selection, Node node, int index, int last) {
        return index == 0 || index == last || node.hasKeys()
            || node.getReferrers().stream().anyMatch(referrer -> referrer != selection.way());
    }

    private static void requireCompatibleSource(SelectionContext selection, List<EastNorth> sourcePolyline) {
        if (selection == null || sourcePolyline == null
            || sourcePolyline.size() != selection.segmentNodes().size()) {
            throw new IllegalArgumentException("Source geometry must match the selected node sequence");
        }
        requirePolyline(sourcePolyline, "Source");
    }

    private static void requirePolyline(List<EastNorth> polyline, String label) {
        if (polyline == null || polyline.size() < 2) {
            throw new IllegalArgumentException(label + " geometry must contain at least two points");
        }
        for (EastNorth point : polyline) {
            if (point == null || !Double.isFinite(point.east()) || !Double.isFinite(point.north())) {
                throw new IllegalArgumentException(label + " geometry contains a non-finite point");
            }
        }
    }

    private static void requireMonotonic(List<NodeAssignment> assignments) {
        double previous = Double.NEGATIVE_INFINITY;
        for (NodeAssignment assignment : assignments) {
            if (assignment.previewFraction() + 1e-9 < previous) {
                throw new IllegalStateException("Existing-node targets are not monotonic in preview geometry");
            }
            previous = assignment.previewFraction();
        }
    }

    /**
     * One immutable source-to-preview assignment for an existing selected node.
     *
     * @param node existing selected node
     * @param source source coordinate captured for the slide
     * @param target exact proposed coordinate
     * @param sourceFraction longitudinal source fraction
     * @param previewFraction longitudinal preview fraction
     * @param fixed whether the node must remain at its source coordinate
     */
    public record NodeAssignment(
        Node node,
        EastNorth source,
        EastNorth target,
        double sourceFraction,
        double previewFraction,
        boolean fixed
    ) {
        /** Validates finite immutable assignment values. */
        public NodeAssignment {
            if (node == null || source == null || target == null
                || !Double.isFinite(source.east()) || !Double.isFinite(source.north())
                || !Double.isFinite(target.east()) || !Double.isFinite(target.north())
                || !Double.isFinite(sourceFraction) || !Double.isFinite(previewFraction)) {
                throw new IllegalArgumentException("Node assignment values must be finite and non-null");
            }
        }
    }
}
