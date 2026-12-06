package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation;

class HighwayReviewDialogTest {
    @Test void selectionCentersAndHighlightsExactAreaWithBothReasons() {
        var footprint = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var row = new Row(new AreaKey("one"), new FeatureScope("test", "test", "ride"), ReviewStatus.TO_REVIEW,
                footprint, Set.of(Reason.MISSING_WAY, Reason.SUSPICIOUS_DEVIATION), List.of());
        var operations = new Recording();
        var panel = new HighwayReviewDialog.Panel(operations, new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        panel.update(view(List.of(row), Optional.empty()));
        panel.rows.setSelectedIndex(0);
        assertEquals(row.key(), operations.selected);
        panel.update(view(List.of(row), Optional.of(row)));
        assertSame(row, operations.focused);
        assertTrue(panel.rows.getModel().getElementAt(0).contains("Missing"));
        assertTrue(panel.rows.getModel().getElementAt(0).contains("Deviation"));
    }

    @Test void refreshRetainsOwnerSelectionWithoutTriggeringNewSelection() {
        var footprint = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var row = new Row(new AreaKey("one"), new FeatureScope("test", "test", "ride"), ReviewStatus.DONE,
                footprint, Set.of(), List.of());
        var operations = new Recording();
        var panel = new HighwayReviewDialog.Panel(operations, new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        panel.update(view(List.of(row), Optional.of(row)));
        assertEquals(0, panel.rows.getSelectedIndex());
        assertNull(operations.selected);
    }

    private static View view(List<Row> rows, Optional<Row> selected) {
        var empty = new Footprint(new Area());
        return new View(Optional.empty(), ScanState.IDLE, Failure.NONE, ReviewTilePreparation.State.IDLE,
                ReviewTilePreparation.Reason.NONE, empty, empty, empty, empty, empty, Map.of(), false,
                rows, List.of(), selected, new Actions(false, false, false, false, false, false, false));
    }

    private static final class Recording implements HighwayReviewDialog.Operations {
        AreaKey selected; Row focused;
        public void select(AreaKey value) { selected = value; }
        public void focus(Row value) { focused = value; }
    }
}
