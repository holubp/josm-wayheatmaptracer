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

    @Test void sameKeyRefreshUpdatesEvidenceWithoutRecentering() {
        var footprint = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var old = new Row(new AreaKey("same"), new FeatureScope("test", "test", "ride"), ReviewStatus.TO_REVIEW,
                footprint, Set.of(Reason.MISSING_WAY), List.of());
        var changed = new Row(old.key(), old.scope(), old.status(), footprint, Set.of(Reason.SUSPICIOUS_DEVIATION), List.of());
        var operations = new Recording();
        var panel = new HighwayReviewDialog.Panel(operations, new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        panel.update(view(List.of(old), Optional.empty()));
        panel.rows.setSelectedIndex(0);
        panel.update(view(List.of(old), Optional.of(old)));
        panel.update(view(List.of(changed), Optional.of(changed)));
        assertSame(changed, operations.refreshed);
        assertSame(old, operations.focused);
    }

    @Test void coverageSelectorPassesExactMaskForEachSource() {
        var prep = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var scan = new Footprint(new Area(new Rectangle2D.Double(15, 49, .01, .01)));
        var reason = new Footprint(new Area(new Rectangle2D.Double(16, 49, .01, .01)));
        var empty = new Footprint(new Area());
        var value = new View(Optional.empty(), ScanState.IDLE, Failure.NONE, ReviewTilePreparation.State.IDLE,
                ReviewTilePreparation.Reason.NONE, empty, empty, prep, empty, scan,
                Map.of(org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage.UNKNOWN_OSM, reason),
                false, List.of(), List.of(), Optional.empty(), new Actions(false, false, false, false, false, false, false));
        var operations = new Recording();
        var panel = new HighwayReviewDialog.Panel(operations, new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        panel.update(value);
        panel.coverageMode.setSelectedIndex(1); assertSame(prep, operations.mask);
        panel.coverageMode.setSelectedIndex(2); assertSame(scan, operations.mask);
        panel.coverageMode.setSelectedIndex(3 + org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage.UNKNOWN_OSM.ordinal());
        assertSame(reason, operations.mask);
        panel.coverageMode.setSelectedIndex(0); assertNull(operations.mask);
    }

    @Test void panelDoesNotShadowRegisteredShortcuts() {
        var panel = new HighwayReviewDialog.Panel(new Recording(), new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        var stroke = javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_I,
                java.awt.event.KeyEvent.ALT_DOWN_MASK | java.awt.event.KeyEvent.SHIFT_DOWN_MASK);
        assertNull(panel.rows.getInputMap(javax.swing.JComponent.WHEN_FOCUSED).get(stroke));
        var editor = findText(panel);
        assertNotNull(editor);
        assertNull(editor.getInputMap(javax.swing.JComponent.WHEN_FOCUSED).get(stroke));
        assertNull(panel.getInputMap(javax.swing.JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(stroke));
    }
    @Test void shortcutRoutingAcceptsOnlyActiveReviewPanelOrMapFocus() {
        var panel = new javax.swing.JPanel(); var panelButton = new javax.swing.JButton(); panel.add(panelButton);
        var map = new javax.swing.JPanel(); var mapChild = new javax.swing.JButton(); map.add(mapChild);
        var text = new javax.swing.JTextField(); panel.add(text);
        var foreign = new javax.swing.JButton();
        java.util.List<HighwayReviewDialog.ReviewShortcut> invoked = new java.util.ArrayList<>();
        var next = HighwayReviewDialog.ReviewShortcut.NEXT;
        assertTrue(HighwayReviewDialog.dispatchShortcut(next, panelButton, panel, map, true, invoked::add));
        assertTrue(HighwayReviewDialog.dispatchShortcut(next, mapChild, panel, map, true, invoked::add));
        assertFalse(HighwayReviewDialog.dispatchShortcut(next, text, panel, map, true, invoked::add));
        assertFalse(HighwayReviewDialog.dispatchShortcut(next, foreign, panel, map, true, invoked::add));
        assertFalse(HighwayReviewDialog.dispatchShortcut(next, panelButton, panel, map, false, invoked::add));
        assertEquals(List.of(next, next), invoked);
    }
    private static javax.swing.text.JTextComponent findText(java.awt.Container parent) {
        for (var component : parent.getComponents()) {
            if (component instanceof javax.swing.text.JTextComponent text) return text;
            if (component instanceof java.awt.Container nested) {
                var found = findText(nested); if (found != null) return found;
            }
        }
        return null;
    }

    private static View view(List<Row> rows, Optional<Row> selected) {
        var empty = new Footprint(new Area());
        return new View(Optional.empty(), ScanState.IDLE, Failure.NONE, ReviewTilePreparation.State.IDLE,
                ReviewTilePreparation.Reason.NONE, empty, empty, empty, empty, empty, Map.of(), false,
                rows, List.of(), selected, new Actions(false, false, false, false, false, false, false));
    }

    private static final class Recording implements HighwayReviewDialog.Operations {
        AreaKey selected; Row focused; Row refreshed; Footprint mask;
        public void coverage(Footprint value) { mask = value; }
        public void refreshHighlight(Row value) { refreshed = value; }
        public void select(AreaKey value) { selected = value; }
        public void focus(Row value) { focused = value; }
    }
}
