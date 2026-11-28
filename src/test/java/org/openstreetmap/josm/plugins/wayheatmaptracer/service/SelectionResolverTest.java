package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SelectionContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

class SelectionResolverTest {
    @BeforeAll
    static void setPreferences() {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @Test
    void fixesJunctionsByDefaultButCanAllowThemToMove() {
        DataSet dataSet = new DataSet();
        Node start = node(0.0);
        Node junction = node(0.001);
        Node end = node(0.002);
        Node branchEnd = node(0.003);
        for (Node node : List.of(start, junction, end, branchEnd)) {
            dataSet.addPrimitive(node);
        }
        Way way = way(start, junction, end);
        Way branch = way(junction, branchEnd);
        dataSet.addPrimitive(way);
        dataSet.addPrimitive(branch);
        dataSet.setSelected(List.of(way));

        SelectionContext protectedContext = SelectionResolver.resolve(dataSet, false);
        SelectionContext adjustableContext = SelectionResolver.resolve(dataSet, true);

        assertTrue(protectedContext.fixedNodes().contains(start));
        assertTrue(protectedContext.fixedNodes().contains(junction));
        assertTrue(protectedContext.fixedNodes().contains(end));
        assertFalse(adjustableContext.fixedNodes().contains(start));
        assertFalse(adjustableContext.fixedNodes().contains(junction));
        assertFalse(adjustableContext.fixedNodes().contains(end));
    }

    @Test
    void rejectsSelectedSegmentsWithRepeatedNodeInsideSegment() {
        DataSet dataSet = new DataSet();
        Node start = node(0.0);
        Node middle = node(0.001);
        Node end = node(0.002);
        for (Node node : List.of(start, middle, end)) {
            dataSet.addPrimitive(node);
        }
        Way way = way(start, middle, end, middle);
        dataSet.addPrimitive(way);
        dataSet.setSelected(List.of(way));

        assertThrows(IllegalStateException.class, () -> SelectionResolver.resolve(dataSet, false));
    }

    @Test
    void rejectsSelectedSegmentsWithNodeRepeatedOutsideSegment() {
        DataSet dataSet = new DataSet();
        Node before = node(0.0);
        Node start = node(0.001);
        Node middle = node(0.002);
        Node end = node(0.003);
        for (Node node : List.of(before, start, middle, end)) {
            dataSet.addPrimitive(node);
        }
        Way way = way(before, start, middle, end, middle);
        dataSet.addPrimitive(way);
        dataSet.setSelected(List.of(way, start, end));

        assertThrows(IllegalStateException.class, () -> SelectionResolver.resolve(dataSet, false));
    }

    @Test
    void stillRejectsOneNodeSelectionForSliding() {
        DataSet dataSet = new DataSet();
        Node start = node(0.0);
        Node middle = node(0.001);
        Node end = node(0.002);
        for (Node node : List.of(start, middle, end)) {
            dataSet.addPrimitive(node);
        }
        Way way = way(start, middle, end);
        dataSet.addPrimitive(way);
        dataSet.setSelected(List.of(way, middle));

        assertThrows(IllegalStateException.class, () -> SelectionResolver.resolve(dataSet, false));
    }

    @Test
    void previewIntegrityRejectsMovedSourceNode() {
        DataSet dataSet = new DataSet();
        Node start = node(0.0);
        Node middle = node(0.001);
        Node end = node(0.002);
        for (Node node : List.of(start, middle, end)) {
            dataSet.addPrimitive(node);
        }
        Way way = way(start, middle, end);
        dataSet.addPrimitive(way);
        dataSet.setSelected(List.of(way));
        SelectionContext selection = SelectionResolver.resolve(dataSet, false);
        List<EastNorth> source = selection.segmentNodes().stream()
            .map(node -> node.getEastNorth(ProjectionRegistry.getProjection()))
            .toList();

        middle.setCoor(new LatLon(0.0, 0.01));

        assertThrows(IllegalStateException.class,
            () -> SelectionIntegrity.requirePreviewSourceUnchanged(dataSet, selection, source));
    }

    @Test
    void closedWayWithTwoOrdinaryNodesSelectsTheNonWrappingArc() {
        DataSet data = new DataSet();
        Node seam = new Node(new LatLon(0.001, 0.0));
        Node first = node(0.0);
        Node second = node(0.001);
        Node third = node(0.002);
        List.of(seam, first, second, third).forEach(data::addPrimitive);
        Way ring = way(seam, first, second, third, seam);
        data.addPrimitive(ring);
        data.setSelected(List.of(ring, third, first));

        assertEquals(List.of(first, second, third), SelectionResolver.resolve(data).segmentNodes());
    }

    @Test
    void closedWayArcPreviewCannotIntroduceACrossingOfItsComplement() {
        DataSet data = new DataSet();
        Node seam = projectedNode(0, 0);
        Node first = projectedNode(4, 0);
        Node middle = projectedNode(4, 4);
        Node last = projectedNode(0, 4);
        List.of(seam, first, middle, last).forEach(data::addPrimitive);
        Way ring = way(seam, first, middle, last, seam);
        data.addPrimitive(ring);
        data.setSelected(List.of(ring, first, last));
        var selection = SelectionResolver.resolve(data);
        var source = selection.segmentNodes().stream().map(Node::getEastNorth).toList();

        assertTrue(LegacyFinalPreviewSafety.warnings(selection, source, source).isEmpty());
        var preview = List.of(source.get(0), new EastNorth(-1, 2), source.get(2));
        assertTrue(LegacyFinalPreviewSafety.warnings(selection, source, preview).stream()
            .anyMatch(warning -> warning.contains("self-intersection")));
    }

    @Test
    void ringReviewAllowsTheOwnedSeamTouchAndBlocksRemoteIncidentContacts() {
        DataSet data = new DataSet();
        Node seam = projectedNode(0, 0);
        Node first = projectedNode(4, 0);
        Node middle = projectedNode(4, 4);
        Node last = projectedNode(0, 4);
        Node armEnd = projectedNode(-6, 0);
        List.of(seam, first, middle, last, armEnd).forEach(data::addPrimitive);
        Way ring = way(seam, first, middle, last, seam);
        data.addPrimitive(ring);
        data.addPrimitive(way(seam, armEnd));
        data.setSelected(ring);
        var selection = SelectionResolver.resolve(data, true);
        var source = selection.segmentNodes().stream().map(Node::getEastNorth).toList();
        var crossing = List.of(source.get(0), source.get(1), source.get(2),
            new EastNorth(-1, 2), new EastNorth(-1, -1), source.get(0));
        double sideNorth = source.get(0).north();
        var touch = List.of(source.get(0), source.get(1), source.get(2),
            new EastNorth(-1, 3), new EastNorth(-1, sideNorth), new EastNorth(-.5, -1), source.get(0));
        var overlap = List.of(source.get(0), source.get(1), source.get(2), new EastNorth(-3, 2),
            new EastNorth(-3, sideNorth), new EastNorth(-1, sideNorth), new EastNorth(-1, -1), source.get(0));

        assertTrue(LegacyFinalPreviewSafety.warnings(selection, source, source, AlignmentMode.PRECISE_SHAPE).isEmpty());
        assertTrue(LegacyFinalPreviewSafety.warnings(selection, source, crossing, AlignmentMode.PRECISE_SHAPE)
            .stream().anyMatch(warning -> warning.contains("self-intersection with a connected way")));
        assertTrue(LegacyFinalPreviewSafety.warnings(selection, source, touch, AlignmentMode.PRECISE_SHAPE)
            .stream().anyMatch(warning -> warning.contains("touch with a connected way")));
        assertTrue(LegacyFinalPreviewSafety.warnings(selection, source, overlap, AlignmentMode.PRECISE_SHAPE)
            .stream().anyMatch(warning -> warning.contains("overlap with a connected way")));
        assertEquals(source, ring.getNodes().stream().map(Node::getEastNorth).toList());
    }

    @Test
    void selectingTheClosingNodeAsAnExplicitEndpointGivesArcSelectionGuidance() {
        DataSet data = new DataSet();
        Node seam = new Node(new LatLon(0.001, 0.0));
        Node first = node(0.0);
        Node second = node(0.001);
        List.of(seam, first, second).forEach(data::addPrimitive);
        Way ring = way(seam, first, second, seam);
        data.addPrimitive(ring);
        data.setSelected(List.of(ring, first, seam));

        var failure = assertThrows(IllegalStateException.class, () -> SelectionResolver.resolve(data));
        assertTrue(failure.getMessage().contains("select only the way"));
    }

    @Test
    void fullRingRevalidationRejectsAnAppendedOccurrenceOutsideTheCapturedSelection() {
        DataSet data = new DataSet();
        Node seam = new Node(new LatLon(0.001, 0.0));
        Node first = node(0.0);
        Node second = node(0.001);
        Node appended = node(0.003);
        List.of(seam, first, second, appended).forEach(data::addPrimitive);
        Way ring = way(seam, first, second, seam);
        data.addPrimitive(ring);
        data.setSelected(ring);
        SelectionContext selection = new SelectionContext(ring, 0, 3, List.copyOf(ring.getNodes()), java.util.Set.of(seam));
        List<EastNorth> captured = selection.segmentNodes().stream().map(Node::getEastNorth).toList();

        ring.addNode(appended);

        assertThrows(IllegalStateException.class,
            () -> SelectionIntegrity.requirePreviewSourceUnchanged(data, selection, captured));
    }

    @Test
    void degenerateOrRepeatedClosedWaysRemainUnavailable() {
        DataSet data = new DataSet();
        Node seam = node(0.0);
        Node first = node(0.001);
        Node colocated = node(0.001);
        Node second = new Node(new LatLon(0.001, 0.002));
        List.of(seam, first, colocated, second).forEach(data::addPrimitive);
        Way ring = way(seam, first, seam);
        data.addPrimitive(ring);
        data.setSelected(ring);

        assertThrows(IllegalStateException.class, () -> SelectionResolver.resolve(data));
        ring.setNodes(List.of(seam, first, colocated, seam));
        assertThrows(IllegalStateException.class, () -> SelectionResolver.resolve(data));
        ring.setNodes(List.of(seam, first, second, first, seam));
        assertThrows(IllegalStateException.class, () -> SelectionResolver.resolve(data));
    }

    @Test
    void occurrenceIndexMatchesRepeatedNodeSafetyByIdentity() {
        Node repeated = node(0.001);
        Node sameCoordinateDifferentIdentity = node(0.001);
        Way way = way(node(0.0), repeated, sameCoordinateDifferentIdentity, node(0.002), repeated);
        SelectionIntegrity.NodeOccurrenceIndex occurrences = SelectionIntegrity.occurrenceIndex(way);

        assertFalse(occurrences.rangeIsUnambiguous(0, 1));
        assertTrue(occurrences.rangeIsUnambiguous(2, 3));
        assertThrows(IllegalStateException.class,
            () -> SelectionIntegrity.requireNoRepeatedNodeOccurrences(way, 0, 1));
    }

    @Test
    void selectorOutputIsImmediatelyAcceptedByResolverForGlobalAndHintedModes() {
        DataSet dataSet = new DataSet();
        Node start = node(0.0);
        Node junction = node(0.002);
        Node hinted = node(0.003);
        Node secondOrdinary = node(0.0035);
        Node secondJunction = node(0.004);
        Node end = node(0.020);
        Node branchEnd1 = node(0.0025);
        Node branchEnd2 = node(0.0045);
        for (Node node : List.of(start, junction, hinted, secondOrdinary, secondJunction, end, branchEnd1, branchEnd2)) {
            dataSet.addPrimitive(node);
        }
        Way way = way(start, junction, hinted, secondOrdinary, secondJunction, end);
        dataSet.addPrimitive(way);
        dataSet.addPrimitive(way(junction, branchEnd1));
        dataSet.addPrimitive(way(secondJunction, branchEnd2));
        JunctionSegmentSelector selector = new JunctionSegmentSelector();

        assertResolverRange(dataSet, way, selector.longestJunctionBoundedSegment(way));
        assertResolverRange(dataSet, way,
            selector.longestJunctionBoundedSegmentContaining(way, hinted));
    }

    private static void assertResolverRange(
        DataSet dataSet,
        Way way,
        org.openstreetmap.josm.plugins.wayheatmaptracer.model.WaySegmentRange range
    ) {
        dataSet.setSelected(List.of(way, way.getNode(range.startIndex()), way.getNode(range.endIndex())));

        SelectionContext resolved = SelectionResolver.resolve(dataSet, false);

        assertEquals(range.startIndex(), resolved.startIndex());
        assertEquals(range.endIndex(), resolved.endIndex());
        assertTrue(resolved.fixedNodes().contains(way.getNode(range.startIndex())));
        assertTrue(resolved.fixedNodes().contains(way.getNode(range.endIndex())));
        for (int i = range.startIndex() + 1; i < range.endIndex(); i++) {
            assertTrue(way.getNode(i).referrers(Way.class).count() <= 1,
                "Returned range must not contain a shared-way node in its open interior");
        }
    }

    private static Way way(Node... nodes) {
        Way way = new Way();
        way.setNodes(List.of(nodes));
        return way;
    }

    private static Node node(double lon) {
        return new Node(new LatLon(0.0, lon));
    }

    private static Node projectedNode(double east, double north) {
        return new Node(ProjectionRegistry.getProjection().eastNorth2latlon(new EastNorth(east, north)));
    }
}
