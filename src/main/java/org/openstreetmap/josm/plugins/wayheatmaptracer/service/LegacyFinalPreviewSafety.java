package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SelectionContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.PreviewNodeAssignmentPlanner;

/**
 * Checks immutable Legacy final previews without imposing Corridor A assignment or context policies.
 * Unchanged inherited contacts require two uniquely matching directed original segment occurrences.
 * Changed, ambiguous, subdivided or simplified contact segments receive no inheritance certificate.
 */
public final class LegacyFinalPreviewSafety {
    private LegacyFinalPreviewSafety() { }

    /**
     * Measures final-preview contacts, including adjacent overlaps, once for cached assessment.
     *
     * @param source immutable pre-command selected source polyline
     * @param preview stored final geometry after reconstruction and permitted simplification
     * @return immutable blocking warnings; empty only when all contacts are absent or certified inherited
     */
    public static List<String> warnings(List<EastNorth> source, List<EastNorth> preview) {
        return warnings(source, preview, available(source) && closed(source));
    }

    /** Checks an edited arc against its unchanged complement, or validates the complete ring. */
    public static List<String> warnings(SelectionContext selection, List<EastNorth> source,
            List<EastNorth> preview) {
        return warnings(selection, source, preview, null);
    }

    /** Checks the actual Legacy node assignments against connected ways on a closed host. */
    public static List<String> warnings(SelectionContext selection, List<EastNorth> source,
            List<EastNorth> preview, AlignmentMode mode) {
        if (selection.hasClosingPair()) {
            return ringWarnings(selection, source, preview, source, preview, mode);
        }
        if (selection.way().isClosed() && available(source) && available(preview)) {
            List<EastNorth> current = selection.way().getNodes().stream().map(Node::getEastNorth).toList();
            List<EastNorth> before = current.subList(0, selection.startIndex());
            List<EastNorth> after = current.subList(selection.endIndex() + 1, current.size());
            return ringWarnings(selection, source, preview,
                assembleArc(before, source, after), assembleArc(before, preview, after), mode);
        }
        return warnings(source, preview, false);
    }

    private static List<String> ringWarnings(SelectionContext selection, List<EastNorth> source,
        List<EastNorth> preview, List<EastNorth> originalRing, List<EastNorth> proposedRing, AlignmentMode mode) {
        List<String> geometryWarnings = warnings(originalRing, proposedRing, true);
        if (!geometryWarnings.isEmpty() || mode == null) {
            return geometryWarnings;
        }
        Map<Node, EastNorth> ringTargets = new IdentityHashMap<>();
        Set<Way> incident = new LinkedHashSet<>();
        for (Node node : selection.way().getNodes()) {
            ringTargets.put(node, node.getEastNorth());
            node.referrers(Way.class).filter(way -> way != selection.way() && !way.isDeleted()).forEach(incident::add);
        }
        if (incident.isEmpty()) {
            return List.of();
        }
        var assignments = mode == AlignmentMode.PRECISE_SHAPE
            ? PreviewNodeAssignmentPlanner.preciseAssignments(selection, source, preview)
            : PreviewNodeAssignmentPlanner.moveExistingAssignments(selection, source, preview);
        if (mode == AlignmentMode.PRECISE_SHAPE && selection.hasClosingPair()) {
            PreviewNodeAssignmentPlanner.preciseRingSlots(assignments, preview).forEach((slot, assignment) ->
                ringTargets.put(assignment.node(), preview.get(slot)));
        } else {
            for (var assignment : assignments) {
                ringTargets.put(assignment.node(), assignment.target());
            }
        }
        List<Segment> original = segments(originalRing);
        List<Segment> proposed = segments(proposedRing);
        Set<String> findings = new LinkedHashSet<>();
        for (Way connected : incident) {
            if (connected.isIncomplete() || connected.hasIncompleteNodes() || connected.getNodesCount() < 2) {
                findings.add("Connected way geometry is unavailable for closed-way preview");
                continue;
            }
            for (int index = 1; index < connected.getNodesCount(); index++) {
                Node first = connected.getNode(index - 1);
                Node last = connected.getNode(index);
                EastNorth currentFirst = first.getEastNorth();
                EastNorth currentLast = last.getEastNorth();
                EastNorth proposedFirst = ringTargets.getOrDefault(first, currentFirst);
                EastNorth proposedLast = ringTargets.getOrDefault(last, currentLast);
                if (!finite(currentFirst) || !finite(currentLast) || !finite(proposedFirst) || !finite(proposedLast)) {
                    findings.add("Connected way geometry is unavailable for closed-way preview");
                    continue;
                }
                Segment arm = new Segment(new ExactPoint(proposedFirst), new ExactPoint(proposedLast));
                boolean unchangedArm = samePoint(currentFirst, proposedFirst) && samePoint(currentLast, proposedLast);
                for (Segment edge : proposed) {
                    Kind kind = intersection(edge, arm);
                    if (kind == Kind.NONE || kind == Kind.TOUCH
                        && (sharedEndpoint(ringTargets, first, edge, arm.start())
                            || sharedEndpoint(ringTargets, last, edge, arm.end()))
                        || unchangedArm && uniqueOriginalSegment(edge, original) >= 0) {
                        continue;
                    }
                    findings.add("New " + kind.description + " with a connected way in Legacy closed-way preview");
                }
            }
        }
        return List.copyOf(findings);
    }

    private static boolean sharedEndpoint(Map<Node, EastNorth> ringTargets, Node node, Segment edge, ExactPoint point) {
        return ringTargets.containsKey(node) && (edge.start().same(point) || edge.end().same(point));
    }

    private static List<EastNorth> assembleArc(List<EastNorth> before, List<EastNorth> arc, List<EastNorth> after) {
        List<EastNorth> result = new ArrayList<>(before.size() + arc.size() + after.size());
        result.addAll(before);
        result.addAll(arc);
        result.addAll(after);
        return result;
    }

    private static List<String> warnings(List<EastNorth> source, List<EastNorth> preview, boolean originalClosed) {
        if (!available(source) || !available(preview)) {
            return List.of("Legacy final-preview contact evidence unavailable");
        }
        if (originalClosed && !ClosedWayGeometry.preservesRing(source, preview)) {
            return List.of("The final preview must retain the exact closure, nonzero edges and winding of the selected ring");
        }
        List<Segment> original = segments(source);
        List<Segment> proposed = segments(preview);
        boolean hasInheritedContact = hasContact(original, originalClosed);
        boolean closureOwned = originalClosed;
        int[] ownership = new int[proposed.size()];
        for (int index = 0; index < proposed.size(); index++) {
            ownership[index] = uniqueOriginalSegment(proposed.get(index), original);
        }
        Set<String> warnings = new LinkedHashSet<>();
        for (int first = 0; first < proposed.size(); first++) {
            for (int second = first + 1; second < proposed.size(); second++) {
                Kind kind = intersection(proposed.get(first), proposed.get(second));
                if (!reportable(kind, first, second, proposed.size(), closureOwned)) { continue; }
                int ownerFirst = Math.min(ownership[first], ownership[second]);
                int ownerSecond = Math.max(ownership[first], ownership[second]);
                if (ownerFirst >= 0 && ownerSecond >= ownerFirst + 1
                    && reportable(kind, ownerFirst, ownerSecond, original.size(), originalClosed)
                    && intersection(original.get(ownerFirst), original.get(ownerSecond)) == kind) {
                    continue;
                }
                String status = hasInheritedContact ? "inheritance unproven: " : "new ";
                warnings.add(status + kind.description + " in Legacy final preview");
            }
        }
        return List.copyOf(warnings);
    }

    /**
     * Rechecks exactly the geometry displayed and supplied to the command, after source freshness validation.
     *
     * @param source immutable pre-command selected source polyline
     * @param stored candidate-owned final preview
     * @param applied displayed geometry that the command will consume
     * @throws IllegalStateException when final geometry differs, is unavailable, or contains an uncertified contact
     */
    public static void requireSafe(List<EastNorth> source, List<EastNorth> stored, List<EastNorth> applied) {
        requireSafe(null, source, stored, applied);
    }

    /** Revalidates the exact selected-way geometry, including the complementary arc if applicable. */
    public static void requireSafe(SelectionContext selection, List<EastNorth> source,
            List<EastNorth> stored, List<EastNorth> applied) {
        requireSafe(selection, source, stored, applied, null);
    }

    public static void requireSafe(SelectionContext selection, List<EastNorth> source,
            List<EastNorth> stored, List<EastNorth> applied, AlignmentMode mode) {
        if (!available(stored) || !available(applied) || !samePolyline(stored, applied)) {
            throw new IllegalStateException("The displayed Legacy preview differs from its stored final geometry. Run the slide again.");
        }
        List<String> warnings = selection == null ? warnings(source, stored) : warnings(selection, source, stored, mode);
        if (!warnings.isEmpty()) {
            throw new IllegalStateException(String.join("; ", warnings));
        }
    }

    private static boolean available(List<EastNorth> geometry) {
        return geometry != null && geometry.size() >= 2 && geometry.stream().allMatch(LegacyFinalPreviewSafety::finite);
    }

    private static boolean finite(EastNorth point) {
        return point != null && Double.isFinite(point.east()) && Double.isFinite(point.north());
    }

    private static boolean samePolyline(List<EastNorth> first, List<EastNorth> second) {
        if (first.size() != second.size()) { return false; }
        for (int index = 0; index < first.size(); index++) {
            if (!samePoint(first.get(index), second.get(index))) { return false; }
        }
        return true;
    }

    private static boolean samePoint(EastNorth first, EastNorth second) {
        return first.east() == second.east() && first.north() == second.north();
    }

    private static boolean closed(List<EastNorth> geometry) {
        return samePoint(geometry.get(0), geometry.get(geometry.size() - 1));
    }

    private static List<Segment> segments(List<EastNorth> geometry) {
        List<ExactPoint> points = geometry.stream().map(ExactPoint::new).toList();
        List<Segment> result = new ArrayList<>();
        for (int index = 0; index + 1 < points.size(); index++) {
            result.add(new Segment(points.get(index), points.get(index + 1)));
        }
        return result;
    }

    private static int uniqueOriginalSegment(Segment proposed, List<Segment> original) {
        int match = -1;
        for (int index = 0; index < original.size(); index++) {
            Segment before = original.get(index);
            if (proposed.start().same(before.start()) && proposed.end().same(before.end())) {
                if (match >= 0) { return -1; }
                match = index;
            }
        }
        return match;
    }

    private static boolean hasContact(List<Segment> geometry, boolean closureOwned) {
        for (int first = 0; first < geometry.size(); first++) {
            for (int second = first + 1; second < geometry.size(); second++) {
                Kind kind = intersection(geometry.get(first), geometry.get(second));
                if (reportable(kind, first, second, geometry.size(), closureOwned)) { return true; }
            }
        }
        return false;
    }

    private static boolean reportable(Kind kind, int first, int second, int size, boolean closureOwned) {
        // Consecutive edges may share one endpoint, but a positive-length retrace is a contact.
        // The same endpoint-only exception applies to an owned closing seam.
        return kind != Kind.NONE && !(kind == Kind.TOUCH
            && (second == first + 1 || closureOwned && first == 0 && second == size - 1));
    }

    private static Kind intersection(Segment first, Segment second) {
        ExactPoint a = first.start();
        ExactPoint b = first.end();
        ExactPoint c = second.start();
        ExactPoint d = second.end();
        if (Math.max(a.x(), b.x()) < Math.min(c.x(), d.x())
            || Math.max(c.x(), d.x()) < Math.min(a.x(), b.x())
            || Math.max(a.y(), b.y()) < Math.min(c.y(), d.y())
            || Math.max(c.y(), d.y()) < Math.min(a.y(), b.y())) {
            return Kind.NONE;
        }
        int abc = orientation(a, b, c);
        int abd = orientation(a, b, d);
        int cda = orientation(c, d, a);
        int cdb = orientation(c, d, b);
        if (abc * abd < 0 && cda * cdb < 0) { return Kind.PROPER; }
        if (abc == 0 && abd == 0 && cda == 0 && cdb == 0) {
            boolean useEast = a.x() != b.x() || c.x() != d.x();
            double lo = Math.max(Math.min(useEast ? a.x() : a.y(), useEast ? b.x() : b.y()),
                Math.min(useEast ? c.x() : c.y(), useEast ? d.x() : d.y()));
            double hi = Math.min(Math.max(useEast ? a.x() : a.y(), useEast ? b.x() : b.y()),
                Math.max(useEast ? c.x() : c.y(), useEast ? d.x() : d.y()));
            return hi > lo ? Kind.OVERLAP : Kind.TOUCH;
        }
        return abc == 0 && within(c, a, b) || abd == 0 && within(d, a, b)
            || cda == 0 && within(a, c, d) || cdb == 0 && within(b, c, d) ? Kind.TOUCH : Kind.NONE;
    }

    private static int orientation(ExactPoint a, ExactPoint b, ExactPoint c) {
        return b.east().subtract(a.east()).multiply(c.north().subtract(a.north()))
            .subtract(b.north().subtract(a.north()).multiply(c.east().subtract(a.east()))).signum();
    }

    private static boolean within(ExactPoint point, ExactPoint start, ExactPoint end) {
        return point.x() >= Math.min(start.x(), end.x()) && point.x() <= Math.max(start.x(), end.x())
            && point.y() >= Math.min(start.y(), end.y()) && point.y() <= Math.max(start.y(), end.y());
    }

    private record ExactPoint(double x, double y, BigDecimal east, BigDecimal north) {
        ExactPoint(EastNorth point) {
            this(point.east(), point.north(), new BigDecimal(point.east()), new BigDecimal(point.north()));
        }
        boolean same(ExactPoint other) { return x == other.x && y == other.y; }
    }
    private record Segment(ExactPoint start, ExactPoint end) { }
    private enum Kind {
        NONE("none"), PROPER("self-intersection"), TOUCH("nonadjacent touch"), OVERLAP("collinear overlap");
        private final String description;
        Kind(String description) { this.description = description; }
    }
}
