package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ValidationReport;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.OperationTicket;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernSingleWayEditPlanAdapter;

class RefinementEditOverrideTest {
    @Test
    void boundedDisplacementRequiresExplicitGrantAtAssessmentAndBothPlanBoundaries() {
        var parent = RefinementPipelineTest.straightScene(
                ParentBackedComposerTest.parent(AlignmentMode.MOVE_EXISTING_NODES));
        var ticket = RefinementPipelineTest.ticket(parent, TrackerMode.CORRIDOR_AWARE);
        var grant = Optional.of(RefinementEditOverride.authorize(ticket, parent));
        var composer = new ParentBackedComposer();
        var evidence = parent.root().evidence();
        var assembled = shiftedCenter(composer, parent, new MetricPoint(91, 54));
        var refused = composer.assess(parent, assembled, evidence, "native", CancellationProbe.NONE);
        assertEquals(FinalGeometryEvaluator.Disposition.HARD_BLOCKED, refused.quality().disposition());
        assertTrue(refused.overridableEditRefusal());
        assertTrue(refused.existingNodeOutsideRadius());
        var assessed = composer.assess(parent, assembled, evidence, "native", CancellationProbe.NONE, null, ticket, grant);
        assertFalse(assessed.quality().disposition() == FinalGeometryEvaluator.Disposition.HARD_BLOCKED,
                () -> assessed.quality().findings().toString());
        assertFalse(assessed.overridableEditRefusal());
        assertFalse(assessed.existingNodeOutsideRadius());
        var adapter = new ModernSingleWayEditPlanAdapter();
        assertThrows(IllegalArgumentException.class, () -> adapter.adaptRefinement(parent, assessed, evidence));
        var changed = assertDoesNotThrow(() -> adapter.adaptRefinement(parent, assessed, evidence, ticket, grant));
        assertEquals(ValidationReport.Disposition.REVIEW_REQUIRED, changed.validation().disposition());
        assertTrue(changed.validation().findingCodes().contains(RefinementEditOverride.REVIEW_FINDING));
        assertEquals(8, changed.permissions().ordinaryRadiusMeters());
        try (var owner = AttemptMemoryLedger.production().rootOwner()) {
            var work = new GeometryWorkContext(Long.MAX_VALUE, AttemptMemoryLedger.MAX_BYTES, Long.MAX_VALUE,
                    CancellationProbe.NONE, owner);
            assertThrows(IllegalArgumentException.class, () -> adapter.adaptPostprocessed(parent, assessed, evidence, work));
            var smooth = adapter.adaptPostprocessed(parent, assessed, evidence, work, Optional.empty(), ticket, grant);
            assertTrue(smooth.validation().findingCodes().contains(RefinementEditOverride.REVIEW_FINDING));
        }
        var other = new OperationTicket(ticket.session(), ticket.sequence() + 1, ticket.parent(), ticket.choice(),
                ticket.engine(), ticket.mode());
        assertThrows(IllegalArgumentException.class,
                () -> adapter.adaptRefinement(parent, assessed, evidence, other, grant));
    }

    @Test
    void grantDoesNotRelaxPolylineDistanceDoubleCapOrProtectedBoundary() {
        var parent = RefinementPipelineTest.straightScene(
                ParentBackedComposerTest.parent(AlignmentMode.MOVE_EXISTING_NODES));
        var ticket = RefinementPipelineTest.ticket(parent, TrackerMode.CORRIDOR_AWARE);
        var grant = RefinementEditOverride.authorize(ticket, parent);
        var evidence = parent.root().evidence();
        var composer = new ParentBackedComposer();
        var valid = composer.assess(parent, shiftedCenter(composer, parent, new MetricPoint(91, 54)),
                evidence, "native", CancellationProbe.NONE, null, ticket, Optional.of(grant));
        var adapter = new ModernSingleWayEditPlanAdapter();
        for (var target : List.of(new MetricPoint(97, 54), new MetricPoint(91, 60), new MetricPoint(91, 66))) {
            var candidate = shiftedCenter(composer, parent, target);
            var assessed = composer.assess(parent, candidate, evidence, "native", CancellationProbe.NONE,
                    null, ticket, Optional.of(grant));
            assertEquals(FinalGeometryEvaluator.Disposition.HARD_BLOCKED, assessed.quality().disposition(), target.toString());
            var ordinaryRefusal = composer.assess(parent, candidate, evidence, "native", CancellationProbe.NONE);
            assertFalse(ordinaryRefusal.overridableEditRefusal(), target.toString());
            assertTrue(ordinaryRefusal.existingNodeOutsideRadius(), target.toString());
            assertTrue(assessed.existingNodeOutsideRadius(), target.toString());
            assertTrue(assessed.quality().has(FinalGeometryEvaluator.FindingCode.PROTECTED_ASSIGNMENT_MISMATCH));
            var status = LegacyRefinementWorkflow.noChildMessage(RefinementAttemptDiagnostics.Cause.NO_USABLE_RESULT,
                    ordinaryRefusal.existingNodeOutsideRadius());
            assertTrue(status.contains("outside the original edit radius"), status);
            assertTrue(status.contains("Search half-width (m)"), status);
            var forged = new ParentBackedComposer.Assessed(candidate, valid.quality(), List.of());
            assertThrows(IllegalArgumentException.class,
                    () -> adapter.adaptRefinement(parent, forged, evidence, ticket, Optional.of(grant)),
                    target.toString());
        }
        var baseline = composer.compose("retained-parent", parent, List.of());
        var endpoint = (FinalRoutePointId.ExistingWayNodeOccurrence) baseline.pointIds().get(0);
        assertFalse(grant.permitsBeyondOrdinaryRadius(endpoint, 11));
    }

    private static ParentBackedComposer.Composed shiftedCenter(ParentBackedComposer composer,
            ParentTraceReference parent, MetricPoint target) {
        var ordinary = ParentBackedComposerTest.choice(parent, new OccurrenceRange(1, 3), 54);
        var points = new ArrayList<>(ordinary.points());
        points.set(1, target);
        return composer.compose("shifted", parent, List.of(new ParentBackedComposer.Choice(
                ordinary.reference(), points, ordinary.pointIds(), ordinary.correspondence(), "shifted", ordinary.palette())));
    }
}
