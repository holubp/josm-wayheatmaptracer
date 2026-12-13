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
        findButton(panel, "Verify OSM coverage").doClick(0);
        findButton(panel, "Scan this view").doClick(0);
        panel.liveControls(true, true, true, "Verifying OSM coverage…");
        assertFalse(findButton(panel, "Verify OSM coverage").isEnabled());
        assertFalse(findButton(panel, "Scan this view").isEnabled());
        assertTrue(findButton(panel, "Scan this view").getToolTipText().contains("OSM API"));
        findButton(panel, "Cancel verification").doClick(0);
        assertEquals(List.of("verify", "scan", "cancel"), calls);
    }

    @Test void scanProgressIsDeterminateAndDoesNotChangeSelection() {
        var footprint = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var row = new Row(new AreaKey("one"), new FeatureScope("test", "test", "ride"), ReviewStatus.TO_REVIEW,
                footprint, Set.of(Reason.MISSING_WAY), List.of());
        var operations = new Recording();
        var panel = new HighwayReviewDialog.Panel(operations,
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.update(view(List.of(row), Optional.of(row)));
        panel.scanProgress(42);
        var progress = child(panel, javax.swing.JProgressBar.class, bar -> true);
        assertNotNull(progress);
        assertEquals(42, progress.getValue());
        assertTrue(progress.isStringPainted());
        assertEquals(0, panel.rows.getSelectedIndex());
        assertNull(operations.selected);
        assertEquals("To review · Missing way", panel.rows.getModel().getElementAt(0));
    }

    @Test void longLiveNoticeWrapsToDockWidth() {
        var panel = new HighwayReviewDialog.Panel(new Recording(),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.liveControls(true, true, false,
                "A long status message explains why the scan needs more coverage and how to continue.");
        panel.setSize(240, 450);
        layoutTree(panel);
        var notice = child(panel, javax.swing.JLabel.class, label -> label.getText() != null
                && label.getText().contains("A long status message"));
        int narrowHeight = notice.getPreferredSize().height;
        var paintedView = (javax.swing.text.View) notice.getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey);
        paintedView.setSize(195, 40);
        float paintedWidth = paintedView.getPreferredSpan(javax.swing.text.View.X_AXIS);
        notice.getPreferredSize();
        assertEquals(paintedWidth, paintedView.getPreferredSpan(javax.swing.text.View.X_AXIS),
                "Layout measurement must leave the painted HTML view alone");
        panel.setSize(600, 450);
        layoutTree(panel);
        assertTrue(narrowHeight > notice.getPreferredSize().height, "Message must wrap at narrower widths");
    }

    @Test void liveButtonsKeepTheirFullCaptionsAtCommonDockWidths() {
        var panel = new HighwayReviewDialog.Panel(new Recording(),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.liveControls(true, true, false, "");
        for (int width : List.of(200, 260, 440)) {
            panel.setSize(width, 420);
            layoutTree(panel);
            for (String action : List.of("Verify OSM coverage", "Scan this view", "Previous", "Next", "Ignore", "Done", "To review", "Copy debug info")) {
                var button = findButton(panel, action);
                assertTrue(button.getWidth() >= button.getPreferredSize().width,
                        () -> action + " clipped at dock width " + width);
            }
        }
    }

    @Test void traceSensitivityControlHasItsOwnLabelAndKeepsBothDistances() {
        var operations = new Recording();
        var options = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(15, 8);
        var panel = new HighwayReviewDialog.Panel(operations, options);
        findButton(panel, "Settings & details").doClick(0);
        var caption = child(panel, javax.swing.JLabel.class, l -> "Trace sensitivity".equals(l.getText()));
        assertNotNull(caption);
        var selector = assertInstanceOf(javax.swing.JComboBox.class, caption.getLabelFor());
        assertEquals("Standard", selector.getSelectedItem().toString());
        selector.setSelectedIndex(1);
        assertEquals("Faint continuous traces", selector.getSelectedItem().toString());
        assertEquals(15, operations.updatedOptions.minimumOutsideLengthMetres());
        assertEquals(8, operations.updatedOptions.highwayToleranceMetres());
        assertEquals("FAINT_CONTINUOUS", operations.updatedOptions.traceSensitivity().name());
    }

    @Test void distancesKeepTheirOwnCaptionAndUnitAndFiltersNameTheirControl() {
        var panel = new HighwayReviewDialog.Panel(new Recording(),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        findButton(panel, "Settings & details").doClick(0);
        for (int width : List.of(200, 260, 440)) {
            panel.setSize(width, 420);
            layoutTree(panel);
            for (var entry : Map.of("Minimum trace length", 25., "Highway tolerance", 7.).entrySet()) {
                var caption = child(panel, javax.swing.JLabel.class, l -> entry.getKey().equals(l.getText()));
                assertNotNull(caption, entry.getKey());
                var spinner = assertInstanceOf(javax.swing.JSpinner.class, caption.getLabelFor());
                assertEquals(entry.getValue(), spinner.getValue());
                assertEquals(spinner.getPreferredSize().height, spinner.getHeight(), "Keep the numeric editor compact");
                assertTrue(spinner.getY() + spinner.getHeight() <= spinner.getParent().getHeight(),
                        "The hint must leave the entire editor visible");
                var unit = child(spinner.getParent(), javax.swing.JLabel.class, l -> "m".equals(l.getText()));
                assertNotNull(unit);
                assertSame(unit.getParent(), spinner.getParent());
                assertSame(caption.getParent(), spinner.getParent().getParent());
                assertTrue(unit.getX() >= spinner.getX() + spinner.getWidth());
                assertTrue(unit.getX() + unit.getWidth() <= unit.getParent().getWidth());
                assertTrue(unit.getWidth() >= unit.getPreferredSize().width);
                assertTrue(caption.getWidth() >= caption.getPreferredSize().width);
            }
            for (String name : List.of("Show findings", "Coverage overlay")) {
                var caption = child(panel, javax.swing.JLabel.class, l -> name.equals(l.getText()));
                assertNotNull(caption);
                assertInstanceOf(javax.swing.JComboBox.class, caption.getLabelFor());
            }
            assertTrue(panel.coverageMode.getWidth() >= panel.coverageMode.getPreferredSize().width,
                    "Every coverage choice must fit at dock width " + width);
        }
    }

    @Test void shortDockStartsWithFindingsAndOpensDetailsOnDemand() {
        var panel = new HighwayReviewDialog.Panel(new Recording(),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.liveControls(true, true, false, "");
        for (int width : List.of(260, 320)) {
            panel.setSize(width, 230);
            layoutTree(panel);
            assertTrue(panel.rows.getHeight() >= 30, "Findings must have usable space in a short dock");
            assertTrue(findButton(panel, "Settings & details").isVisible());
            assertFalse(findButton(panel, "Back to findings").getParent().isVisible());

        }
        findButton(panel, "Settings & details").doClick(0);
        layoutTree(panel);
        assertTrue(findButton(panel, "Back to findings").getParent().isVisible());
        findButton(panel, "Back to findings").doClick(0);
        layoutTree(panel);
        assertTrue(panel.rows.getHeight() >= 30);
    }

    @Test void activeScanLeavesSpaceForFindingsInShortDockWithLargeButtons() {
        var empty = new Footprint(new Area());
        var panel = new HighwayReviewDialog.Panel(new Recording(),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.liveControls(true, true, false, "");
        panel.update(new View(Optional.empty(), ScanState.SCANNING, Failure.NONE, ReviewTilePreparation.State.IDLE,
                ReviewTilePreparation.Reason.NONE, empty, empty, empty, empty, empty, Map.of(), false,
                List.of(), List.of(), Optional.empty(), new Actions(false, true, true, false, false, false)));
        for (String action : List.of("Scan this view", "Cancel scan", "Verify OSM coverage", "Settings & details",
                "Next", "Previous", "Ignore", "Done", "To review")) {
            var button = findButton(panel, action);
            button.setFont(button.getFont().deriveFont(16f));
        }
        panel.scanProgress(52);
        panel.setSize(320, 230);
        layoutTree(panel);
        assertTrue(panel.rows.getParent().getHeight() >= 40, "Keep at least two rows visible during the scan " + findingsLayout(panel.rows));
        var bar = child(panel, javax.swing.JProgressBar.class, b -> b.isVisible());
        assertEquals("Scanning: 52%", bar.getString());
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
        panel.coverageMode.setSelectedItem("Imagery gaps");
        assertSame(area, operations.mask);

        panel.liveControls(true, true, false, "");
        assertNull(operations.mask);
        assertEquals("Off", panel.coverageMode.getSelectedItem());
        for (int i = 0; i < panel.coverageMode.getItemCount(); i++)
            assertFalse(panel.coverageMode.getItemAt(i).equals("Imagery gaps"));
        panel.coverageMode.setSelectedItem("Unassessed area");
        assertTrue(operations.mask.area().isEmpty());
        panel.coverageMode.setSelectedItem("Assessed area");
        assertSame(area, operations.mask);
        panel.liveControls(false, true, false, "");
        assertNull(operations.mask);
        assertEquals("Imagery gaps", panel.coverageMode.getItemAt(1));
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

    @Test void clearingTheLastSelectedRowClearsTheOwnerSelection() {
        var footprint = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var row = new Row(new AreaKey("one"), new FeatureScope("test", "test", "ride"), ReviewStatus.TO_REVIEW,
                footprint, Set.of(), List.of());
        var operations = new Recording();
        var panel = new HighwayReviewDialog.Panel(operations, new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        panel.update(view(List.of(row), Optional.empty()));
        panel.rows.setSelectedIndex(0);
        assertEquals(row.key(), operations.selected);
        panel.rows.clearSelection();
        assertNull(operations.selected);
    }

    @Test void rangeSelectionKeepsItsAnchorAcrossPassiveUpdatesAndFitsAllSelectedAreas() {
        var scope = new FeatureScope("test", "test", "ride");
        List<Row> findings = java.util.stream.IntStream.range(0, 5).mapToObj(index -> new Row(
                new AreaKey("area" + index), scope, ReviewStatus.TO_REVIEW,
                new Footprint(new Area(new Rectangle2D.Double(14 + index, 49, .01, .01))),
                Set.of(Reason.MISSING_WAY), List.of())).toList();
        var fits = new java.util.ArrayList<List<Row>>();
        var marks = new java.util.ArrayList<ReviewStatus>();
        var operations = new HighwayReviewDialog.Operations() {
            HighwayReviewDialog.Panel panel;
            @Override public void selectAreas(List<AreaKey> keys, AreaKey lead) {
                panel.update(view(findings, findings.stream().filter(row -> row.key().equals(lead)).findFirst(),
                        findings.stream().filter(row -> keys.contains(row.key())).toList()));
            }
            @Override public void focusRows(List<Row> rows) { fits.add(rows); }
            @Override public void mark(ReviewStatus status) { marks.add(status); }
        };
        var panel = new HighwayReviewDialog.Panel(operations, new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 10));
        operations.panel = panel;
        panel.update(view(findings, Optional.empty()));
        panel.rows.setSelectedIndex(1);
        invokeListAction(panel.rows, "selectNextRowExtendSelection");
        invokeListAction(panel.rows, "selectNextRowExtendSelection");
        assertArrayEquals(new int[]{1, 2, 3}, panel.rows.getSelectedIndices());
        assertEquals(findings.subList(1, 4), fits.get(fits.size() - 1));
        var bounds = HighwayReviewDialog.MapHighlight.combinedBounds(fits.get(fits.size() - 1));
        assertEquals(15, bounds.getMinX());
        assertEquals(17.01, bounds.getMaxX(), 1e-8);
        assertFalse(findButton(panel, "Done").isEnabled());
        panel.runShortcut(HighwayReviewDialog.ReviewShortcut.DONE);
        assertTrue(marks.isEmpty());

        int before = fits.size();
        panel.update(view(findings, Optional.of(findings.get(3)), findings.subList(1, 4)));
        assertEquals(before, fits.size());
        assertEquals(1, panel.rows.getAnchorSelectionIndex());
        assertEquals(3, panel.rows.getLeadSelectionIndex());
        invokeListAction(panel.rows, "selectPreviousRowExtendSelection");
        assertArrayEquals(new int[]{1, 2}, panel.rows.getSelectedIndices());

        panel.rows.setFixedCellWidth(200);
        panel.rows.setFixedCellHeight(20);
        panel.rows.setSize(200, 120);
        var control = java.awt.event.InputEvent.CTRL_DOWN_MASK;
        pressListRow(panel.rows, 0, control);
        assertArrayEquals(new int[]{0, 1, 2}, panel.rows.getSelectedIndices());
        pressListRow(panel.rows, 2, control);
        assertArrayEquals(new int[]{0, 1}, panel.rows.getSelectedIndices());
        pressListRow(panel.rows, 4, control | java.awt.event.InputEvent.SHIFT_DOWN_MASK);
        assertArrayEquals(new int[]{0, 1, 2, 3, 4}, panel.rows.getSelectedIndices());
        panel.rows.setSelectedIndex(4);
        invokeListAction(panel.rows, "selectAll");
        assertArrayEquals(new int[]{0, 1, 2, 3, 4}, panel.rows.getSelectedIndices());
    }

    private static void pressListRow(javax.swing.JList<?> rows, int index, int modifiers) {
        rows.dispatchEvent(new java.awt.event.MouseEvent(rows, java.awt.event.MouseEvent.MOUSE_PRESSED,
                System.currentTimeMillis(), modifiers, 10, 10 + index * 20, 1, false,
                java.awt.event.MouseEvent.BUTTON1));
    }

    private static void invokeListAction(javax.swing.JList<?> rows, String action) {
        rows.getActionMap().get(action).actionPerformed(new java.awt.event.ActionEvent(rows,
                java.awt.event.ActionEvent.ACTION_PERFORMED, action));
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

    @Test void partialCapacityNoticeExplainsHowToScanTheSkippedGround() {
        var empty = new Footprint(new Area());
        var area = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var assessed = new Footprint(new Area(new Rectangle2D.Double(14, 49, .005, .01)));
        var skipped = new Footprint(new Area(new Rectangle2D.Double(14.005, 49, .005, .01)));
        var panel = new HighwayReviewDialog.Panel(new Recording(),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.liveControls(true, true, false, "");
        panel.update(new View(Optional.empty(), ScanState.PARTIAL, Failure.NONE, ReviewTilePreparation.State.READY,
                ReviewTilePreparation.Reason.NONE, area, area, empty, area, empty,
                Map.of(Coverage.ASSESSED, assessed, Coverage.CAPACITY, skipped), false,
                List.of(), List.of(), Optional.empty(), new Actions(false, true, false, false, false, false)));

        assertTrue(hasLabel(panel, "Zoom in and rescan the skipped area"));
    }

    @Test void unknownOsmCoveragePromptsVerificationAndRescanOnFindingsPage() {
        var empty = new Footprint(new Area());
        var area = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var panel = new HighwayReviewDialog.Panel(new Recording(), new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.liveControls(true, true, false, "");
        panel.update(new View(Optional.empty(), ScanState.PARTIAL, Failure.NONE, ReviewTilePreparation.State.READY,
                ReviewTilePreparation.Reason.NONE, area, area, empty, area, empty,
                Map.of(Coverage.UNKNOWN_OSM, area, Coverage.BOUNDARY_MARGIN, area), false,
                List.of(), List.of(), Optional.empty(), new Actions(false, true, false, false, false, false)));
        assertTrue(hasLabel(panel, "Verify OSM coverage, then scan this view again"));
        panel.setSize(260, 320);
        layoutTree(panel);
        var notice = child(panel, javax.swing.JLabel.class,
                label -> label.getText() != null && label.getText().contains("Verify OSM coverage, then scan this view again"));
        assertTrue(notice.getHeight() >= notice.getPreferredSize().height);
        assertTrue(notice.getVisibleRect().height >= notice.getHeight());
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

    @Test void keepZoomAndDebugAreAvailableBesideTheExistingReviewControls() {
        var panel = new HighwayReviewDialog.Panel(new Recording(),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(10, 7));
        var keep = child(panel, javax.swing.JCheckBox.class, c -> "Keep zoom".equals(c.getText()));
        assertNotNull(keep);
        assertFalse(keep.isSelected());
        assertSame(child(panel, javax.swing.JCheckBox.class, c -> "In view only".equals(c.getText())).getParent(),
                keep.getParent());
        var debug = findButton(panel, "Copy debug info");
        assertSame(findButton(panel, "To review").getParent(), debug.getParent());
        assertFalse(debug.isEnabled());
    }

    @Test void shortLiveDockWithLargeFontsCanReachKeepZoomAndDebugInfo() {
        var panel = new HighwayReviewDialog.Panel(new Recording(),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panel.liveControls(true, true, false, "");
        panel.update(view(List.of(), Optional.empty()));
        var keep = child(panel, javax.swing.JCheckBox.class, c -> "Keep zoom".equals(c.getText()));
        var debug = findButton(panel, "Copy debug info");
        for (var control : List.of(keep, debug, findButton(panel, "Verify OSM coverage"), findButton(panel, "Scan this view")))
            control.setFont(control.getFont().deriveFont(16f));
        panel.setSize(195, 160);
        layoutTree(panel);
        layoutTree(panel);
        for (var control : List.of(keep, debug)) {
            var bounds = new java.awt.Rectangle(control.getSize());
            control.scrollRectToVisible(bounds);
            assertTrue(control.getWidth() >= control.getPreferredSize().width && control.getVisibleRect().contains(bounds),
                    () -> control.getText() + " must be reachable in the short dock " + control.getVisibleRect());
        }
        assertTrue(panel.rows.getParent().getHeight() >= 30, "Leave room to select a finding");
    }

    @Test void findingFiltersFitNarrowDockAndLocalSelectionRequiresExplicitFit() {
        var footprint = new Footprint(new Area(new Rectangle2D.Double(14, 49, .01, .01)));
        var scope = new FeatureScope("test", "test", "ride");
        var first = new Row(new AreaKey("one"), scope, ReviewStatus.TO_REVIEW, footprint, Set.of(), List.of());
        var second = new Row(new AreaKey("two"), scope, ReviewStatus.TO_REVIEW, footprint, Set.of(), List.of());
        var results = List.of(first, second);
        var fits = new java.util.ArrayList<List<Row>>();
        var centred = new java.util.ArrayList<Row>();
        var local = new java.util.concurrent.atomic.AtomicBoolean();
        var type = new java.util.concurrent.atomic.AtomicReference<Optional<Reason>>();
        var panelRef = new java.util.concurrent.atomic.AtomicReference<HighwayReviewDialog.Panel>();
        var port = new HighwayReviewDialog.Operations() {
            @Override public void reasonFilter(Optional<Reason> reason) { type.set(reason); }
            @Override public void inViewOnly(boolean enabled) {
                local.set(enabled);
                panelRef.get().update(filteredView(results, Optional.empty(), List.of(), enabled, 2, false));
            }
            @Override public void selectAreas(List<AreaKey> keys, AreaKey lead) {
                panelRef.get().update(filteredView(results, results.stream().filter(row -> row.key().equals(lead)).findFirst(),
                        results.stream().filter(row -> keys.contains(row.key())).toList(), local.get(), 2, false));
            }
            @Override public void navigate(int direction) { selectAreas(List.of(second.key()), second.key()); }
            @Override public void focusRows(List<Row> selected) { fits.add(selected); }
            @Override public void centreRows(List<Row> selected, Row lead) { centred.add(lead); }
        };
        var panel = new HighwayReviewDialog.Panel(port, new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7));
        panelRef.set(panel);
        panel.liveControls(true, true, false, "");
        panel.update(view(results, Optional.empty()));
        var types = child(panel, javax.swing.JComboBox.class, c -> "All types".equals(c.getSelectedItem()));
        var inView = child(panel, javax.swing.JCheckBox.class, c -> "In view only".equals(c.getText()));
        var fit = findButton(panel, "Fit selection");
        assertNotNull(types);
        assertNotNull(inView);
        assertFalse(inView.isSelected());
        assertFalse(fit.isEnabled());
        types.setSelectedItem("Suspicious deviations");
        assertEquals(Optional.of(Reason.SUSPICIOUS_DEVIATION), type.get());
        panel.setSize(195, 265);
        layoutTree(panel);
        assertTrue(types.getWidth() >= types.getPreferredSize().width,
                () -> types.getBounds() + " needs " + types.getPreferredSize() + " " + findingsLayout(panel.rows));
        assertTrue(inView.getWidth() >= inView.getPreferredSize().width);
        assertTrue(fit.getWidth() >= fit.getPreferredSize().width);
        var count = child(panel, javax.swing.JLabel.class, l -> "2 of 2 shown".equals(l.getText()));
        assertSame(fit.getParent(), count.getParent());
        assertTrue(panel.rows.getParent().getHeight() >= 40, () -> findingsLayout(panel.rows));

        var keep = child(panel, javax.swing.JCheckBox.class, c -> "Keep zoom".equals(c.getText()));
        assertTrue(keep.getVisibleRect().contains(keep.getWidth() / 2, keep.getHeight() / 2));
        keep.doClick(0);
        panel.rows.setSelectedIndex(0);
        panel.update(view(results, Optional.of(first)));
        findButton(panel, "Next").doClick(0);
        assertEquals(List.of(first, second), centred);
        assertTrue(fits.isEmpty());
        fit.doClick(0);
        assertEquals(List.of(List.of(second)), fits);
        fits.clear();
        keep.doClick(0);
        inView.doClick(0);
        panel.rows.setSelectedIndex(0);
        assertTrue(fits.isEmpty());
        findButton(panel, "Next").doClick(0);
        assertEquals(1, panel.rows.getSelectedIndex());
        assertTrue(fits.isEmpty());
        panel.rows.setSelectedIndices(new int[]{0, 1});
        fit.doClick(0);
        assertEquals(List.of(results), fits);
        var key = javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0);
        invokeListAction(panel.rows, panel.rows.getInputMap().get(key).toString());
        assertEquals(List.of(results, results), fits);
        assertArrayEquals(new int[]{0, 1}, panel.rows.getSelectedIndices());

        panel.rows.setFixedCellWidth(190); panel.rows.setFixedCellHeight(20); panel.rows.setSize(190, 80);
        panel.rows.setSelectedIndex(0);
        for (var listener : panel.rows.getMouseListeners()) panel.rows.removeMouseListener(listener);
        click(panel.rows, 10, 10);
        assertEquals(2, fits.size());
        panel.rows.dispatchEvent(new java.awt.event.MouseEvent(panel.rows, java.awt.event.MouseEvent.MOUSE_CLICKED,
                System.currentTimeMillis(), 0, 10, 10, 2, false, java.awt.event.MouseEvent.BUTTON1));
        assertEquals(List.of(first), fits.get(2));

        keep.doClick(0);
        panel.rows.setSelectedIndex(1);
        assertEquals(List.of(first, second, second), centred);
        panel.rows.dispatchEvent(new java.awt.event.MouseEvent(panel.rows, java.awt.event.MouseEvent.MOUSE_CLICKED,
                System.currentTimeMillis(), 0, 10, 30, 2, false, java.awt.event.MouseEvent.BUTTON1));
        assertEquals(3, fits.size());
        panel.update(filteredView(List.of(), Optional.empty(), List.of(), true, 2, true));
        assertFalse(fit.isEnabled());
        var showAll = findButton(panel, "Show all locations");
        assertTrue(showAll.isVisible());
        showAll.doClick(0);
        assertFalse(inView.isSelected());
        assertEquals("Suspicious deviations", types.getSelectedItem());
    }

    private static String findingsLayout(javax.swing.JList<?> rows) {
        var findingsPage = rows.getParent().getParent().getParent();
        return java.util.Arrays.stream(findingsPage.getComponents()).map(component -> component.getBounds()
                + " " + (component instanceof java.awt.Container container
                ? java.util.Arrays.stream(container.getComponents()).map(child -> child.getClass().getName()
                        + child.getBounds()).toList() : "")).toList().toString();
    }

    private static View filteredView(List<Row> rows, Optional<Row> lead, List<Row> selected,
                                     boolean local, int total, boolean showAll) {
        var empty = new Footprint(new Area());
        return new View(Optional.empty(), ScanState.IDLE, Failure.NONE, ReviewTilePreparation.State.IDLE,
                ReviewTilePreparation.Reason.NONE, empty, empty, empty, empty, empty, Map.of(), false,
                rows, List.of(), lead, new Actions(false, false, false, selected.size() == 1, false, false),
                selected, local, total, showAll);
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
                        footprint, Set.of(Reason.SUSPICIOUS_DEVIATION), List.of(new DisplayPortion(
                        Reason.SUSPICIOUS_DEVIATION, List.of(
                            new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.GeographicPoint(14, 49),
                            new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.GeographicPoint(14.01, 49.01)))));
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
                assertTrue(findButton(dialog, "Copy debug info").isEnabled());
                for (var size : List.of(new java.awt.Dimension(260, 320), new java.awt.Dimension(321, 229))) {
                    dialog.setSize(size);
                    layoutTree(dialog);
                    var rows = child(dialog, javax.swing.JList.class, list -> list.getModel().getSize() == 2);
                    for (int index = 0; index < 2; index++) {
                        var cell = rows.getCellBounds(index, index);
                        var target = new java.awt.Point(cell.x + Math.min(24, cell.width / 2), cell.y + cell.height / 2);
                        assertTrue(rows.getVisibleRect().contains(target),
                                "Finding must be clickable in the dock at " + size + ": " + index + " " + findingsLayout(rows));
                    }
                    for (String action : List.of("Prepare imagery", "Scan for missing paths", "Previous", "Next", "Ignore", "Done",
                            "To review", "Copy debug info")) {
                        var button = child(dialog, javax.swing.JButton.class, value -> action.equals(value.getText()));
                        assertTrue(button.getVisibleRect().contains(button.getWidth() / 2, button.getHeight() / 2),
                                "Review action must be visible in the dock: " + action);
                    }
                    for (String action : List.of("Clear area marks", "Clear all marks")) {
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
        return view(rows, selected, selected.stream().toList());
    }

    private static View view(List<Row> rows, Optional<Row> selected, List<Row> allSelected) {
        var empty = new Footprint(new Area());
        return new View(Optional.empty(), ScanState.IDLE, Failure.NONE, ReviewTilePreparation.State.IDLE,
                ReviewTilePreparation.Reason.NONE, empty, empty, empty, empty, empty, Map.of(), false,
                rows, List.of(), selected, new Actions(false, false, false, allSelected.size() == 1, false, false),
                allSelected);
    }

    private static final class Recording implements HighwayReviewDialog.Operations {
        org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions updatedOptions;

        @Override public void options(org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions options) {
            updatedOptions = options;
        }
        AreaKey selected; Row focused; Row refreshed; Footprint mask; int focusCount;
        public void coverage(Footprint value) { mask = value; }
        public void refreshHighlight(Row value) { refreshed = value; }
        public void select(AreaKey value) { selected = value; }
        public void focus(Row value) { focused = value; focusCount++; }
    }
}
