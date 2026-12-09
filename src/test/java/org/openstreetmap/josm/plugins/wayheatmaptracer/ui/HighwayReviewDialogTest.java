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
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation;

class HighwayReviewDialogTest {
    @Test void livePanelOffersExplicitVerificationAndSessionOnlyStatusActions() {
        var calls = new java.util.ArrayList<String>();
        var operations = new HighwayReviewDialog.Operations() {
            @Override public void scan() { calls.add("scan"); }
            @Override public void verifyOsmCoverage() { calls.add("verify"); }
            @Override public void cancelScan() { calls.add("cancel"); }
        };
        var panel = new HighwayReviewDialog.Panel(operations,
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.update(view(List.of(), Optional.empty()));
        panel.liveControls(true, true, false, "");
        assertFalse(findButton(panel, "Prepare imagery").isVisible());
        assertTrue(hasLabel(panel, "Session-only marks"));
        findButton(panel, "Verify OSM coverage for this view").doClick(0);
        findButton(panel, "Scan this view").doClick(0);
        panel.liveControls(true, true, true, "Verifying OSM coverage…");
        assertFalse(findButton(panel, "Verify OSM coverage for this view").isEnabled());
        findButton(panel, "Cancel verification").doClick(0);
        assertEquals(List.of("verify", "scan", "cancel"), calls);
    }

    private static javax.swing.JButton findButton(java.awt.Container parent, String text) {
        for (var component : parent.getComponents()) {
            if (component instanceof javax.swing.JButton button && button.getText().equals(text)) return button;
            if (component instanceof java.awt.Container nested) {
                var found = findButton(nested, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test void liveBlankScanClearsThePreparationOverlayAndOffersOnlyScanCoverage() {
        var area = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var operations = new Recording();
        var panel = new HighwayReviewDialog.Panel(operations,
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.update(new View(Optional.empty(), ScanState.COMPLETE, Failure.NONE, ReviewTilePreparation.State.IDLE,
                ReviewTilePreparation.Reason.NONE, area, area, area, area, new Footprint(new Area()),
                Map.of(Coverage.ASSESSED, area), false, List.of(), List.of(), Optional.empty(),
                new Actions(false, true, false, false, false, false)));
        panel.coverageMode.setSelectedItem("Preparation uncovered");
        assertSame(area, operations.mask);

        panel.liveControls(true, true, false, "");
        assertNull(operations.mask);
        assertEquals("No coverage overlay", panel.coverageMode.getSelectedItem());
        for (int i = 0; i < panel.coverageMode.getItemCount(); i++)
            assertFalse(panel.coverageMode.getItemAt(i).contains("Preparation"));
        panel.coverageMode.setSelectedItem("Scan uncovered");
        assertTrue(operations.mask.area().isEmpty());
        panel.coverageMode.setSelectedItem("Scan: Area assessed");
        assertSame(area, operations.mask);
        panel.liveControls(false, true, false, "");
        assertNull(operations.mask);
        assertEquals("Preparation uncovered", panel.coverageMode.getItemAt(1));
    }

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
        assertTrue(panel.rows.getModel().getElementAt(0).contains("Suspicious deviations"));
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
                false, List.of(), List.of(), Optional.empty(), new Actions(false, false, false, false, false, false));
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

    @Test void acceptsAllPositiveFinitePersistedDistances() {
        var panel = assertDoesNotThrow(() -> new HighwayReviewDialog.Panel(new Recording(),
            new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(.05, 100001)));
        var spinners = new java.util.ArrayList<javax.swing.JSpinner>();
        collectSpinners(panel, spinners);
        assertEquals(.05, ((Number) spinners.get(0).getValue()).doubleValue());
        assertEquals(100001., ((Number) spinners.get(1).getValue()).doubleValue());
        assertThrows(IllegalArgumentException.class, () -> spinners.get(0).setValue(0.));
        assertThrows(IllegalArgumentException.class, () -> spinners.get(0).setValue(Double.POSITIVE_INFINITY));
        assertDoesNotThrow(() -> spinners.get(0).setValue(Double.MIN_VALUE));
        assertDoesNotThrow(() -> spinners.get(1).setValue(Double.MAX_VALUE));
    }

    private static void collectSpinners(java.awt.Container parent, java.util.List<javax.swing.JSpinner> found) {
        for (var c : parent.getComponents()) {
            if (c instanceof javax.swing.JSpinner spinner) found.add(spinner);
            else if (c instanceof java.awt.Container child) collectSpinners(child, found);
        }
    }

    @Test void emptyDownloadedAreaAndCheckingPreparationAreExplicit() {
        var empty = new Footprint(new Area());
        var value = new View(Optional.empty(), ScanState.IDLE, Failure.NONE, ReviewTilePreparation.State.CHECKING_LOCAL,
            ReviewTilePreparation.Reason.NONE, empty, empty, empty, empty, empty, Map.of(), false,
            List.of(), List.of(), Optional.empty(), new Actions(false, false, false, false, false, false));
        var panel = new HighwayReviewDialog.Panel(new Recording(), new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        panel.update(value);
        assertTrue(hasLabel(panel, "No known downloaded OSM area in the active layer"));
        assertTrue(hasLabel(panel, "checking"));
        assertFalse(hasLabel(panel, "Uncovered imagery: none"));
    }

    @Test void distinguishesAnAssessedBlankFromUnknownOsmAndShowsOnlyActualExclusions() {
        var area = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var empty = new Footprint(new Area());
        var panel = new HighwayReviewDialog.Panel(new Recording(),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.update(scanCoverageView(area, Map.of(Coverage.ASSESSED, area,
                Coverage.UNKNOWN_OSM, empty, Coverage.BOUNDARY_MARGIN, empty)));
        assertTrue(hasLabel(panel, "Area assessed"));
        assertFalse(hasLabel(panel, "OSM coverage unknown"));
        assertFalse(hasLabel(panel, "Boundary margin"));

        panel.update(scanCoverageView(area, Map.of(Coverage.ASSESSED, empty,
                Coverage.UNKNOWN_OSM, area, Coverage.BOUNDARY_MARGIN, empty)));
        assertTrue(hasLabel(panel, "No area assessed"));
        assertTrue(hasLabel(panel, "OSM coverage unknown"));
        assertFalse(hasLabel(panel, "Boundary margin"));

        var assessed = new Footprint(new Area(new Rectangle2D.Double(14, 49, .005, .01)));
        var margin = new Footprint(new Area(new Rectangle2D.Double(14.005, 49, .005, .01)));
        panel.update(scanCoverageView(area, Map.of(Coverage.ASSESSED, assessed,
                Coverage.UNKNOWN_OSM, empty, Coverage.BOUNDARY_MARGIN, margin)));
        assertTrue(hasLabel(panel, "Area assessed"));
        assertTrue(hasLabel(panel, "Boundary margin"));
        assertFalse(hasLabel(panel, "OSM coverage unknown"));
    }

    @Test void noLocalImageryIsShownOnlyAfterAnEmptyScan() {
        var panel = new HighwayReviewDialog.Panel(new Recording(), new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        panel.update(view(List.of(), Optional.empty()));
        assertFalse(hasLabel(panel, "No local imagery"));
        var empty = new Footprint(new Area());
        var area = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        panel.update(new View(Optional.empty(), ScanState.NO_LOCAL_IMAGERY, Failure.NONE, ReviewTilePreparation.State.IDLE,
                ReviewTilePreparation.Reason.NONE, area, empty, area, empty, area, Map.of(), false,
                List.of(), List.of(), Optional.empty(), new Actions(false, true, false, false, false, false)));
        assertTrue(hasLabel(panel, "Scan: No local imagery"));
        assertTrue(hasLabel(panel, "Unassessed"));
    }

    private static View scanCoverageView(Footprint area, Map<Coverage, Footprint> masks) {
        var empty = new Footprint(new Area());
        return new View(Optional.empty(), ScanState.COMPLETE, Failure.NONE, ReviewTilePreparation.State.READY,
                ReviewTilePreparation.Reason.NONE, area, area, empty, area, empty, masks, false,
                List.of(), List.of(), Optional.empty(), new Actions(false, false, false, false, false, false));
    }

    private static boolean hasLabel(java.awt.Container parent, String text) {
        for (var c : parent.getComponents()) {
            if (c instanceof javax.swing.JLabel label && label.getText() != null && label.getText().contains(text)) return true;
            if (c instanceof java.awt.Container child && hasLabel(child, text)) return true;
        }
        return false;
    }

    @Test void clickingSelectedRowRefocusesAfterViewRefreshButEmptySpaceDoesNot() {
        var footprint = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var row = new Row(new AreaKey("one"), new FeatureScope("test", "test", "ride"), ReviewStatus.TO_REVIEW,
                footprint, Set.of(Reason.MISSING_WAY), List.of());
        var operations = new Recording();
        var panel = new HighwayReviewDialog.Panel(operations, new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        panel.rows.setFixedCellWidth(200); panel.rows.setFixedCellHeight(20); panel.rows.setSize(200, 100);
        panel.update(view(List.of(row), Optional.of(row)));
        for (var listener : panel.rows.getMouseListeners()) panel.rows.removeMouseListener(listener);
        click(panel.rows, 10, 10);
        assertSame(row, operations.focused);
        operations.focused = null;
        click(panel.rows, 10, 70);
        assertNull(operations.focused);
    }
    @Test void clickingDifferentRowFocusesOnceThroughOwnerSelection() {
        var footprint = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var scope = new FeatureScope("test", "test", "ride");
        var first = new Row(new AreaKey("one"), scope, ReviewStatus.TO_REVIEW, footprint, Set.of(), List.of());
        var second = new Row(new AreaKey("two"), scope, ReviewStatus.TO_REVIEW, footprint, Set.of(), List.of());
        var operations = new Recording();
        var panel = new HighwayReviewDialog.Panel(operations, new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        panel.rows.setFixedCellWidth(200); panel.rows.setFixedCellHeight(20); panel.rows.setSize(200, 100);
        panel.update(view(List.of(first, second), Optional.of(first)));
        for (var listener : panel.rows.getMouseListeners()) panel.rows.removeMouseListener(listener);
        long now = System.currentTimeMillis();
        panel.rows.dispatchEvent(new java.awt.event.MouseEvent(panel.rows, java.awt.event.MouseEvent.MOUSE_PRESSED, now, 0, 10, 30, 1, false, java.awt.event.MouseEvent.BUTTON1));
        panel.rows.setSelectedIndex(1);
        panel.update(view(List.of(first, second), Optional.of(second)));
        panel.rows.dispatchEvent(new java.awt.event.MouseEvent(panel.rows, java.awt.event.MouseEvent.MOUSE_CLICKED, now + 1, 0, 10, 30, 1, false, java.awt.event.MouseEvent.BUTTON1));
        assertSame(second, operations.focused);
        assertEquals(1, operations.focusCount);
    }
    private static void click(javax.swing.JList<?> list, int x, int y) {
        long now = System.currentTimeMillis();
        list.dispatchEvent(new java.awt.event.MouseEvent(list, java.awt.event.MouseEvent.MOUSE_PRESSED, now, 0, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
        list.dispatchEvent(new java.awt.event.MouseEvent(list, java.awt.event.MouseEvent.MOUSE_RELEASED, now + 1, 0, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
        list.dispatchEvent(new java.awt.event.MouseEvent(list, java.awt.event.MouseEvent.MOUSE_CLICKED, now + 2, 0, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
    }

    @Test void narrowNativeDockKeepsFindingsAndReviewActionsVisible() throws Exception {
        var previousPreferences = org.openstreetmap.josm.spi.preferences.Config.getPref();
        org.openstreetmap.josm.spi.preferences.Config.setPreferencesInstance(
                new org.openstreetmap.josm.spi.preferences.MemoryPreferences());
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                var dialog = new HighwayReviewDialog.Panel(new Recording(),
                        new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(20, 6));
                var footprint = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
                var area = new FeatureScope("test", "test", "ride");
                var missing = new Row(new AreaKey("missing"), area, ReviewStatus.TO_REVIEW,
                        footprint, Set.of(Reason.MISSING_WAY), List.of());
                var deviation = new Row(new AreaKey("deviation"), area, ReviewStatus.TO_REVIEW,
                        footprint, Set.of(Reason.SUSPICIOUS_DEVIATION), List.of());
                var empty = new Footprint(new Area());
                var allowed = org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities.Permission.allow();
                var capability = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities(
                        allowed, allowed, allowed);
                dialog.update(new View(Optional.of(capability), ScanState.COMPLETE, Failure.NONE,
                        ReviewTilePreparation.State.READY, ReviewTilePreparation.Reason.NONE,
                        footprint, footprint, empty, footprint, empty,
                        Map.of(Coverage.ASSESSED, footprint, Coverage.BOUNDARY_MARGIN, footprint), false,
                        List.of(missing, deviation), List.of(), Optional.of(deviation),
                        new Actions(true, true, false, true, true, true)));
                for (var size : List.of(new java.awt.Dimension(260, 320), new java.awt.Dimension(321, 229))) {
                    dialog.setSize(size);
                    layoutTree(dialog);
                    var rows = child(dialog, javax.swing.JList.class, list -> list.getModel().getSize() == 2);
                    for (int index = 0; index < 2; index++) {
                        var cell = rows.getCellBounds(index, index);
                        var target = new java.awt.Point(cell.x + Math.min(24, cell.width / 2), cell.y + cell.height / 2);
                        assertTrue(rows.getVisibleRect().contains(target),
                                "Finding must be clickable in the dock at " + size + ": " + index);
                    }
                    for (String action : List.of("Prepare imagery", "Scan for missing paths", "Previous", "Next", "Ignore", "Done",
                            "To review")) {
                        var button = child(dialog, javax.swing.JButton.class, value -> action.equals(value.getText()));
                        assertTrue(button.getVisibleRect().contains(button.getWidth() / 2, button.getHeight() / 2),
                                "Review action must be visible in the dock: " + action);
                    }
                    for (String action : List.of("Clear statuses in downloaded area", "Clear all statuses")) {
                        var button = child(dialog, javax.swing.JButton.class, value -> action.equals(value.getText()));
                        var target = new java.awt.Point(button.getWidth() / 2, button.getHeight() / 2);
                        button.scrollRectToVisible(new java.awt.Rectangle(target.x, target.y, 1, 1));
                        assertTrue(button.getVisibleRect().contains(target),
                                "Review reset must be reachable in the dock: " + action);
                    }
                }
            });
        } finally {
            if (previousPreferences != null) {
                org.openstreetmap.josm.spi.preferences.Config.setPreferencesInstance(previousPreferences);
            }
        }
    }

    private static void layoutTree(java.awt.Container parent) {
        parent.doLayout();
        for (var component : parent.getComponents()) {
            if (component instanceof java.awt.Container child) layoutTree(child);
        }
    }

    private static <T extends java.awt.Component> T child(java.awt.Container parent, Class<T> type,
            java.util.function.Predicate<T> matches) {
        for (var component : parent.getComponents()) {
            if (type.isInstance(component) && matches.test(type.cast(component))) return type.cast(component);
            if (component instanceof java.awt.Container container) {
                T nested = child(container, type, matches);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    @Test void nativeDialogTitleIconResolvesFromPluginResources() {
        var preferences = org.openstreetmap.josm.spi.preferences.Config.getPref();
        org.openstreetmap.josm.spi.preferences.Config.setPreferencesInstance(new org.openstreetmap.josm.spi.preferences.MemoryPreferences());
        try {
            assertEquals("wayheatmaptracer-missinghighway", HighwayReviewDialog.DIALOG_ICON);
            assertNotNull(HighwayReviewDialog.class.getResource("/images/dialogs/" + HighwayReviewDialog.DIALOG_ICON + ".svg"));
            assertNotNull(org.openstreetmap.josm.tools.ImageProvider.get("dialogs", HighwayReviewDialog.DIALOG_ICON,
                    org.openstreetmap.josm.tools.ImageProvider.ImageSizes.SMALLICON));
        } finally {
            if (preferences != null) org.openstreetmap.josm.spi.preferences.Config.setPreferencesInstance(preferences);
        }
    }

    private static View view(List<Row> rows, Optional<Row> selected) {
        var empty = new Footprint(new Area());
        return new View(Optional.empty(), ScanState.IDLE, Failure.NONE, ReviewTilePreparation.State.IDLE,
                ReviewTilePreparation.Reason.NONE, empty, empty, empty, empty, empty, Map.of(), false,
                rows, List.of(), selected, new Actions(false, false, false, false, false, false));
    }

    private static final class Recording implements HighwayReviewDialog.Operations {
        AreaKey selected; Row focused; Row refreshed; Footprint mask; int focusCount;
        public void coverage(Footprint value) { mask = value; }
        public void refreshHighlight(Row value) { refreshed = value; }
        public void select(AreaKey value) { selected = value; }
        public void focus(Row value) { focused = value; focusCount++; }
    }
}
