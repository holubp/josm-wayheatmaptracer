package org.openstreetmap.josm.plugins.wayheatmaptracer.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import javax.swing.Action;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.ViewportData;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.data.imagery.ImageryInfo;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.ImageryLayer;
import org.openstreetmap.josm.gui.layer.MainLayerManager;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId.ExistingWayNodeOccurrence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.AlignmentService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.SelectionResolver;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.LegacyReviewOwner;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.LegacyVisibleSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernSingleWayEditPlanAdapter;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.PreviewReviewState;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

class ClosedWayAlignmentTest {
    @ParameterizedTest
    @EnumSource(value = TrackerMode.class, names = {"CORRIDOR_AWARE", "PROBABILISTIC", "LEGACY_THEN_B"})
    void modernVisibleInferenceAppliesAChangedRingFromBothTypedSeamOccurrences(TrackerMode tracker)
            throws Exception {
        verifyModernAlignment(tracker, false);
    }

    @Test
    void modernVisibleArcPreservesAFarComplementOutsideTheAcquisitionFrame() throws Exception {
        verifyModernAlignment(TrackerMode.CORRIDOR_AWARE, true);
    }

    private static void verifyModernAlignment(TrackerMode tracker, boolean partial) throws Exception {
        var data = new DataSet();
        var source = new ArrayList<>(ring(18.0));
        source.set(0, new EastNorth(20, 0));
        if (partial) {
            source.set(20, new EastNorth(-3000, -1200));
        }
        var originalNodes = new ArrayList<Node>();
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        for (EastNorth point : source) {
            var node = new Node(ProjectionRegistry.getProjection().eastNorth2latlon(point));
            data.addPrimitive(node);
            originalNodes.add(node);
        }
        Node seam = originalNodes.get(0);
        originalNodes.add(seam);
        var way = new Way();
        way.setNodes(originalNodes);
        way.put("highway", "residential");
        way.put("junction", "roundabout");
        data.addPrimitive(way);
        data.setSelected(partial ? List.of(way, originalNodes.get(2), originalNodes.get(12)) : List.of(way));
        var selection = SelectionResolver.resolve(data);
        var heatmap = new ManagedHeatmapConfig("", "", "", "", "all", "hot", "", ".*",
            AlignmentMode.PRECISE_SHAPE, tracker, false, false, false, false, false, false,
            false, true, false, false, 7, 4, 3.0, InferenceMode.RAW_HIGH_RESOLUTION,
            15, 15, 7.01, 1.56, IntensitySamplingMode.COLOR_MAPPING, 0L);
        var service = new LiveBPreviewService();
        var captured = new LiveBPreviewService.Captured[1];
        var config = AlignmentConfig.withoutCleanup(heatmap);
        var legacy = new LiveBPreviewService.LegacyBInvocation[1];
        SwingUtilities.invokeAndWait(() -> {
            captured[0] = service.capture(data, selection, circularRaster(), config);
            if (tracker == TrackerMode.LEGACY_THEN_B) {
                legacy[0] = LiveBPreviewService.LegacyBInvocation.capture(selection, config);
            }
        });
        var computed = service.compute(captured[0], CancellationProbe.NONE, legacy[0]);
        assertEquals(tracker, computed.request().engine());
        var adapter = new ModernSingleWayEditPlanAdapter();
        var assessments = new ArrayList<ModernSingleWayEditPlanAdapter.Assessment>();
        for (int i = 0; i < computed.pipeline().routes().size(); i++) {
            assessments.add(adapter.assess(computed, i));
        }
        var assessment = assessments.stream().filter(ModernSingleWayEditPlanAdapter.Assessment::applyAvailable)
            .findFirst().orElseThrow(() -> new AssertionError("No changed ring plan: "
                + computed.pipeline().inference().status() + " " + assessments));
        int routeIndex = assessments.indexOf(assessment);
        var route = computed.pipeline().routes().get(routeIndex);
        var first = (ExistingWayNodeOccurrence) route.pointIds().get(0);
        var last = (ExistingWayNodeOccurrence) route.pointIds().get(route.pointIds().size() - 1);
        assertEquals(selection.startIndex(), first.originalOccurrenceIndex());
        assertEquals(selection.endIndex(), last.originalOccurrenceIndex());
        if (!partial) {
            assertEquals(first.nodeKey(), last.nodeKey());
            assertEquals(route.assignments().get(first), route.assignments().get(last));
        }
        var plan = assessment.plan().orElseThrow();
        String candidateId = route.hypothesis().id();
        var shown = PreviewReviewState.fromEditPlan(candidateId, plan);
        var review = shown.canApply() ? shown : shown.confirm();
        var original = coordinates(way);
        SwingUtilities.invokeAndWait(() -> {
            var prepared = AlignWayAction.prepareModernApply(data, computed, routeIndex, candidateId, review,
                () -> service.requireCurrent(data, captured[0]), () -> plan.before().sourceGeneration(),
                (validator, current) -> validator);
            var command = prepared.command();
            assertTrue(command.executeCommand());
            var applied = coordinates(way);
            var appliedNodes = List.copyOf(way.getNodes());
            assertFalse(original.equals(applied));
            assertSame(seam, way.firstNode());
            assertSame(seam, way.lastNode());
            assertEquals(original.get(0), seam.getEastNorth());
            if (partial) {
                int firstBoundary = appliedNodes.indexOf(originalNodes.get(selection.startIndex()));
                int lastBoundary = appliedNodes.indexOf(originalNodes.get(selection.endIndex()));
                assertEquals(originalNodes.subList(0, selection.startIndex()), appliedNodes.subList(0, firstBoundary));
                assertEquals(originalNodes.subList(selection.endIndex() + 1, originalNodes.size()),
                    appliedNodes.subList(lastBoundary + 1, appliedNodes.size()));
                assertEquals(original.get(20), originalNodes.get(20).getEastNorth());
            }
            command.undoCommand();
            assertEquals(originalNodes, way.getNodes());
            assertEquals(original, coordinates(way));
            assertTrue(command.executeCommand());
            assertEquals(appliedNodes, way.getNodes());
            assertEquals(applied, coordinates(way));
        });
    }

    private static LiveBPreviewService.VisibleRaster circularRaster() {
        int width = 600;
        int[] argb = new int[width * width];
        for (int y = 0; y < width; y++) {
            for (int x = 0; x < width; x++) {
                double distance = Math.hypot(x + 0.5 - 300, y + 0.5 - 300) / 6.0 - 20.0;
                double intensity = 0.02 + 0.80 * Math.exp(-0.5 * distance * distance / (1.2 * 1.2));
                int gray = (int) Math.round(255.0 * intensity);
                argb[y * width + x] = 0xff000000 | gray << 16 | gray << 8 | gray;
            }
        }
        return new LiveBPreviewService.VisibleRaster(width, width, argb, -50, -50, 50, 50,
            1.0, 1.0, OptionalDouble.of(1.0), "synthetic-ring", "EPSG:3857");
    }

    @ParameterizedTest
    @EnumSource(AlignmentMode.class)
    void visibleLegacySlideAppliesAndReplaysAClosedWayWithAFixedSeam(AlignmentMode mode) throws Exception {
        var pane = MainApplication.class.getDeclaredField("contentPanePrivate");
        pane.setAccessible(true);
        var projection = ProjectionRegistry.class.getDeclaredField("proj");
        projection.setAccessible(true);
        var previousPane = pane.get(null);
        var previousProjection = ProjectionRegistry.getProjection();
        var previousPreferences = Config.getPref();
        SwingUtilities.invokeAndWait(() -> {
            MapView view = null;
            try {
                pane.set(null, new JPanel());
                Config.setPreferencesInstance(new MemoryPreferences());
                ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
                view = new MapView(new MainLayerManager(), new ViewportData(new EastNorth(0, 0), 1.0)) {
                    @Override protected boolean isVisibleOnScreen() { return true; }
                    @Override public Point getLocationOnScreen() { return new Point(0, 0); }
                };
                view.setSize(800, 600);
                view.prepareToDraw();
                view.zoomTo(new EastNorth(0, 0), 1.0, false);
                verifyLegacySlide(mode, view);
            } catch (IllegalAccessException failure) {
                throw new AssertionError(failure);
            } finally {
                if (view != null) {
                    view.destroy();
                }
                if (previousPreferences != null) {
                    Config.setPreferencesInstance(previousPreferences);
                }
                try {
                    pane.set(null, previousPane);
                    if (previousProjection == null) {
                        projection.set(null, null);
                    } else {
                        ProjectionRegistry.setProjection(previousProjection);
                    }
                } catch (IllegalAccessException failure) {
                    throw new AssertionError(failure);
                }
            }
        });
    }

    private static void verifyLegacySlide(AlignmentMode mode, MapView view) {
        var data = new DataSet();
        List<EastNorth> ridge = ring(20.0);
        List<EastNorth> source = ring(18.0);
        if (mode == AlignmentMode.PRECISE_SHAPE) {
            java.util.Collections.reverse(ridge);
            java.util.Collections.reverse(source);
        }
        source.set(0, ridge.get(0));
        var originalNodes = new ArrayList<Node>();
        for (EastNorth point : source) {
            var node = new Node(ProjectionRegistry.getProjection().eastNorth2latlon(point));
            data.addPrimitive(node);
            originalNodes.add(node);
        }
        var seam = originalNodes.get(0);
        originalNodes.add(seam);
        seam.put("highway", "crossing");
        var tagged = originalNodes.get(8);
        tagged.put("highway", "traffic_signals");
        var way = new Way();
        way.setNodes(originalNodes);
        way.put("junction", "roundabout");
        data.addPrimitive(way);
        var outside = new Node(ProjectionRegistry.getProjection().eastNorth2latlon(new EastNorth(35, 0)));
        data.addPrimitive(outside);
        var connected = new Way();
        connected.setNodes(List.of(seam, outside));
        data.addPrimitive(connected);
        var relation = new Relation();
        relation.addMember(new RelationMember("forward", way));
        relation.addMember(new RelationMember("via", tagged));
        data.addPrimitive(relation);
        data.allPrimitives().forEach(primitive -> primitive.setModified(false));
        data.setSelected(way);

        var config = new ManagedHeatmapConfig("", "", "", "", "all", "hot", "", ".*",
            mode, TrackerMode.LEGACY_V02, false, false, false, false, false, false,
            false, true, true, false, 18, 4, 3.0, InferenceMode.STABLE_FIXED_SCALE,
            15, 13, 7.01, 1.56, IntensitySamplingMode.COLOR_MAPPING, 0L);
        var selection = SelectionResolver.resolve(data, config.adjustJunctionNodes());
        assertTrue(selection.fixedNodes().contains(seam));
        var original = coordinates(way);
        var service = new AlignmentService();
        var layer = new RingLayer(ridge);
        view.getLayerManager().addLayer(layer);
        var slideConfig = AlignmentConfig.withoutCleanup(config);
        try (var owner = LegacyReviewOwner.begin(data, selection, slideConfig)) {
            var capture = new LegacyVisibleSource[1];
            var result = service.align(selection, layer, view, slideConfig, value -> capture[0] = value);
            owner.captured(result, capture[0]);
            assertFalse(result.applicableCandidates().isEmpty(),
                () -> result.candidates().stream().map(AlignmentService::assessCandidate).toList().toString());
            var candidate = result.applicableCandidates().get(0);
            owner.select(candidate);
            var preview = service.applyCandidate(result, candidate, config);
            assertEquals(original.get(0), preview.previewPolyline().get(0));
            assertEquals(original.get(0), preview.previewPolyline().get(preview.previewPolyline().size() - 1));
            assertEquals(original, coordinates(way), "preview leaves the original way untouched");
            var command = AlignWayAction.createLegacyReviewCommand(owner, service, data, selection, preview, candidate, config, null);
            assertTrue(command.executeCommand());
            var finalNodes = List.copyOf(way.getNodes());
            var applied = coordinates(way);
            assertFalse(original.equals(applied));
            assertEquals(preview.previewPolyline().size(), applied.size());
            for (int index = 0; index < applied.size(); index++) {
                assertEquals(0.0, preview.previewPolyline().get(index).distance(applied.get(index)), 1e-7);
            }
            assertSame(seam, way.firstNode());
            assertSame(seam, way.lastNode());
            assertTrue(finalNodes.contains(tagged));
            assertEquals("roundabout", way.get("junction"));
            assertEquals(List.of(seam, outside), connected.getNodes());
            assertSame(way, relation.getMember(0).getMember());
            assertSame(tagged, relation.getMember(1).getMember());
            command.undoCommand();
            assertEquals(originalNodes, way.getNodes());
            assertEquals(original, coordinates(way));
            assertTrue(data.allPrimitives().stream().noneMatch(primitive -> primitive.isModified()));
            assertTrue(command.executeCommand());
            assertEquals(finalNodes, way.getNodes());
            assertEquals(applied, coordinates(way));
        } finally {
            view.getLayerManager().removeLayer(layer);
        }
    }

    private static List<EastNorth> coordinates(Way way) {
        return way.getNodes().stream().map(Node::getEastNorth).toList();
    }

    private static List<EastNorth> ring(double radius) {
        List<EastNorth> points = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            double angle = i * Math.PI / 16.0;
            points.add(new EastNorth(radius * Math.cos(angle), radius * Math.sin(angle)));
        }
        return points;
    }

    private static final class RingLayer extends ImageryLayer {
        private final List<EastNorth> ridge;

        RingLayer(List<EastNorth> ridge) {
            super(new ImageryInfo("Synthetic circular heatmap"));
            this.ridge = ridge;
        }

        @Override protected Action getAdjustAction() { return null; }
        @Override protected List<OffsetMenuEntry> getOffsetMenuEntries() { return List.of(); }
        @Override public String getToolTipText() { return getName(); }
        @Override public void visitBoundingBox(BoundingXYVisitor visitor) { }
        @Override public Action[] getMenuEntries() { return new Action[0]; }

        @Override
        public void paint(Graphics2D graphics, MapView view, Bounds bounds) {
            graphics.setColor(Color.BLACK);
            graphics.fillRect(0, 0, view.getWidth(), view.getHeight());
            var line = new Path2D.Double();
            var start = ridge.get(0);
            double centerX = view.getWidth() / 2.0;
            double centerY = view.getHeight() / 2.0;
            double scale = view.getScale();
            line.moveTo(centerX + start.east() / scale, centerY - start.north() / scale);
            for (int index = 1; index < ridge.size(); index++) {
                var point = ridge.get(index);
                line.lineTo(centerX + point.east() / scale, centerY - point.north() / scale);
            }
            line.closePath();
            graphics.setColor(Color.WHITE);
            graphics.setStroke(new BasicStroke(3.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            graphics.draw(line);
        }
    }
}
