package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.Optional;
import javax.swing.*;
import javax.swing.text.JTextComponent;
import org.openstreetmap.josm.gui.dialogs.ToggleDialog;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewStatus;

/** Modeless review panel. The controller remains the sole owner of review state. */
public final class HighwayReviewDialog extends ToggleDialog {
    // JOSM also uses this argument as the dock preference identity.
    static final String DIALOG_ICON = "wayheatmaptracer-missinghighway";

    /** Host bridge: methods execute on the controller's owner thread. */
    public interface Operations {
        default void prepare() { }
        default void cancelPreparation() { }
        default void scan() { }
        default void verifyOsmCoverage() { }
        default void cancelScan() { }
        default void hidden() { }
        default void options(ReviewScanOptions options) { }
        default void filter(Optional<ReviewStatus> status) { }
        default void select(AreaKey key) { }
        default void navigate(int direction) { }
        default void mark(ReviewStatus status) { }
        default Optional<ResetConfirmation> previewReset(ResetScope scope) { return Optional.empty(); }
        default void confirmReset(ResetConfirmation confirmation) { }
        default void focus(Row row) { }
        default void refreshHighlight(Row row) { }
        default void coverage(Footprint footprint) { }
        default void clearHighlight() { }
    }

    private final Panel panel;
    private final Operations operations;
    private final Component map;
    private boolean disposed;

    public HighwayReviewDialog(Operations operations, ReviewScanOptions options, Component map) {
        this(operations, options, map, false);
    }

    public HighwayReviewDialog(Operations operations, ReviewScanOptions options, Component map, boolean sample) {
        super(sample ? "Missing highway review — generated sample" : "Missing highway review",
                sample ? "wayheatmaptracer-review-sample" : DIALOG_ICON, "Review possible missing paths", null, 360);
        this.operations = operations;
        this.map = map;
        panel = new Panel(operations, options);
        createLayout(panel, false, java.util.List.of());
    }

    /** Publish the latest immutable owner view on the EDT. */
    public void update(View view) { panel.update(view); }

    public void liveControls(boolean live, boolean hasLayer, boolean verifying, String notice) {
        panel.liveControls(live, hasLayer, verifying, notice);
    }

    /** Host registers these through JOSM's normal conflict-aware shortcut mechanism. */
    public enum ReviewShortcut { NEXT, PREVIOUS, IGNORE, DONE }

    /** Called only by host-registered JOSM shortcut actions. */
    public boolean runShortcut(ReviewShortcut shortcut, Component focus) {
        return dispatchShortcut(shortcut, focus, this, map, !disposed && isDialogShowing(), panel::runShortcut);
    }

    static boolean dispatchShortcut(ReviewShortcut shortcut, Component focus, java.awt.Container reviewPanel,
                                    Component map, boolean active, java.util.function.Consumer<ReviewShortcut> action) {
        if (!active || focus == null || focus instanceof JTextComponent) return false;
        boolean panelFocused = focus == reviewPanel || SwingUtilities.isDescendingFrom(focus, reviewPanel);
        boolean mapFocused = map != null && (focus == map || map instanceof java.awt.Container
                && SwingUtilities.isDescendingFrom(focus, (java.awt.Container) map));
        if (!panelFocused && !mapFocused) return false;
        action.accept(shortcut);
        return true;
    }

    @Override public void hideDialog() {
        super.hideDialog();
        if (operations != null) operations.hidden();
    }

    @Override public void destroy() {
        if (!disposed) {
            disposed = true;
            operations.hidden();
            operations.clearHighlight();
            operations.coverage(null);
            super.destroy();
        }
    }

    /** Swing content is separately constructible for headless owner-port tests. */
    static final class Panel extends JPanel {
        final JList<String> rows = new JList<>(new DefaultListModel<>()) {
            private AreaKey selectedAtPress;
            @Override protected void processMouseEvent(java.awt.event.MouseEvent event) {
                int index = locationToIndex(event.getPoint());
                boolean inside = index >= 0 && getCellBounds(index, index) != null
                        && getCellBounds(index, index).contains(event.getPoint());
                if (event.getID() == java.awt.event.MouseEvent.MOUSE_PRESSED) {
                    selectedAtPress = SwingUtilities.isLeftMouseButton(event) && inside && index == getSelectedIndex()
                            && index < displayed.size() ? displayed.get(index).key() : null;
                }
                super.processMouseEvent(event);
                if (event.getID() == java.awt.event.MouseEvent.MOUSE_CLICKED) {
                    AreaKey prior = selectedAtPress;
                    selectedAtPress = null;
                    if (prior != null && SwingUtilities.isLeftMouseButton(event) && inside && index < displayed.size()
                            && prior.equals(displayed.get(index).key()) && currentView != null
                            && currentView.selectedArea().map(row -> row.key().equals(prior)).orElse(false)) {
                        operations.focus(currentView.selectedArea().orElseThrow());
                    }
                }
            }
        };
        private final Operations operations;
        private final JLabel preparation = new JLabel();
        private final JLabel scanState = new JLabel();
        private final JLabel coverage = new JLabel();
        private final JLabel scope = new JLabel();
        private final JLabel permission = new JLabel();
        private final JLabel liveNotice = new JLabel();
        private final JButton verify = new JButton("Verify OSM coverage for this view");
        private final JButton prepare = new JButton("Prepare imagery");
        private final JButton cancelPreparation = new JButton("Cancel preparation");
        private final JButton scan = new JButton("Scan for missing paths");
        private final JButton cancelScan = new JButton("Cancel scan");
        private final JButton ignored = new JButton("Ignore");
        private final JButton done = new JButton("Done");
        private final JButton reopen = new JButton("To review");
        private final JButton clearArea = new JButton("Clear statuses in downloaded area");
        private final JButton clearAll = new JButton("Clear all statuses");
        private final JSpinner minimum;
        private final JSpinner tolerance;
        private java.util.List<Row> displayed = java.util.List.of();
        private boolean updating;
        private AreaKey highlighted;
        private boolean pendingFocus;
        private View currentView;
        private Footprint displayedCoverage;
        private boolean live;
        private boolean hasLayer;
        private boolean verifying;
        final JComboBox<String> coverageMode = new JComboBox<>();

        Panel(Operations operations, ReviewScanOptions options) {
            super(new BorderLayout());
            this.operations = operations;
            minimum = distanceSpinner(options.minimumOutsideLengthMetres());
            tolerance = distanceSpinner(options.highwayToleranceMetres());
            JPanel controls = new JPanel();
            controls.setLayout(new BoxLayout(controls, BoxLayout.Y_AXIS));
            controls.add(line(new JLabel("Minimum outside length (m)"), minimum));
            controls.add(line(new JLabel("Highway tolerance (m)"), tolerance));
            controls.add(buttonRow(cancelPreparation, cancelScan));
            JComboBox<String> filter = new JComboBox<>(new String[]{"To review", "All", "Ignored", "Done"});
            controls.add(line(new JLabel("Show"), filter));
            coverageMode.addItem("No coverage overlay");
            coverageMode.addItem("Preparation uncovered");
            coverageMode.addItem("Scan uncovered");
            for (Coverage reason : Coverage.values()) coverageMode.addItem("Scan: " + coverageLabel(reason));
            controls.add(line(new JLabel("Coverage overlay"), coverageMode));
            controls.add(coverage);
            controls.add(buttonRow(clearArea));
            controls.add(buttonRow(clearAll));
            controls.add(new JLabel("Magenta: missing; cyan: deviation; amber: review area; blue: selected coverage"));
            controls.add(new JLabel("Use the configured JOSM review shortcuts"));
            coverageMode.addActionListener(e -> updateCoverage());
            var secondary = new JScrollPane(controls);
            secondary.setPreferredSize(new Dimension(0, 60));

            JPanel header = new JPanel();
            header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
            header.add(buttonRow(prepare, scan));
            header.add(buttonRow(verify));
            verify.setVisible(false);
            verify.getParent().setVisible(false);
            header.add(liveNotice);
            liveNotice.setVisible(false);
            header.add(preparation);
            header.add(scanState);
            header.add(scope);
            header.add(permission);
            header.add(secondary);
            add(header, BorderLayout.NORTH);

            add(new JScrollPane(rows), BorderLayout.CENTER);
            JPanel actions = new JPanel(new GridLayout(0, 1, 0, 2));
            JButton previous = new JButton("Previous"), next = new JButton("Next");
            actions.add(buttonRow(previous, next));
            actions.add(buttonRow(ignored, done, reopen));
            add(actions, BorderLayout.SOUTH);
            prepare.addActionListener(e -> operations.prepare()); cancelPreparation.addActionListener(e -> operations.cancelPreparation());
            scan.addActionListener(e -> operations.scan());
            verify.addActionListener(e -> operations.verifyOsmCoverage());
            cancelScan.addActionListener(e -> operations.cancelScan());
            minimum.addChangeListener(e -> updateOptions()); tolerance.addChangeListener(e -> updateOptions());
            filter.addActionListener(e -> operations.filter(switch (filter.getSelectedIndex()) {
                case 0 -> Optional.of(ReviewStatus.TO_REVIEW); case 2 -> Optional.of(ReviewStatus.IGNORED);
                case 3 -> Optional.of(ReviewStatus.DONE); default -> Optional.empty(); }));
            rows.addListSelectionListener(e -> {
                if (!updating && !e.getValueIsAdjusting() && rows.getSelectedIndex() >= 0) {
                    Row row = displayed.get(rows.getSelectedIndex()); pendingFocus = true; operations.select(row.key());
                }
            });
            previous.addActionListener(e -> runShortcut(ReviewShortcut.PREVIOUS)); next.addActionListener(e -> runShortcut(ReviewShortcut.NEXT));
            ignored.addActionListener(e -> operations.mark(ReviewStatus.IGNORED)); done.addActionListener(e -> operations.mark(ReviewStatus.DONE));
            reopen.addActionListener(e -> operations.mark(ReviewStatus.TO_REVIEW));
            clearArea.addActionListener(e -> reset(ResetScope.DOWNLOADED_AREA)); clearAll.addActionListener(e -> reset(ResetScope.ALL));
        }
        void runShortcut(ReviewShortcut shortcut) {
            switch (shortcut) {
                case NEXT -> { pendingFocus = true; operations.navigate(1); }
                case PREVIOUS -> { pendingFocus = true; operations.navigate(-1); }
                case IGNORE -> operations.mark(ReviewStatus.IGNORED);
                case DONE -> operations.mark(ReviewStatus.DONE);
            }
        }
        private void updateCoverage() {
            if (currentView == null) return;
            int index = coverageMode.getSelectedIndex();
            int scanIndex = live ? 1 : 2;
            Footprint mask = null;
            if (!live && index == 1) mask = currentView.preparationUncovered();
            else if (index == scanIndex) mask = currentView.scanUncovered();
            else if (index > scanIndex) mask = currentView.coverage().get(Coverage.values()[index - scanIndex - 1]);
            if (mask != displayedCoverage) {
                displayedCoverage = mask;
                operations.coverage(mask);
            }
        }
        private static JSpinner distanceSpinner(double value) {
            SpinnerNumberModel model = new SpinnerNumberModel(value, Double.MIN_VALUE, Double.MAX_VALUE, 1.) {
                @Override public void setValue(Object next) {
                    if (!(next instanceof Number number) || !Double.isFinite(number.doubleValue()) || number.doubleValue() <= 0)
                        throw new IllegalArgumentException("Distance must be positive and finite");
                    super.setValue(number.doubleValue());
                }
            };
            JSpinner spinner = new JSpinner(model);
            ((JSpinner.DefaultEditor) spinner.getEditor()).getTextField().setColumns(8);
            return spinner;
        }
        private static JPanel buttonRow(JButton... buttons) {
            JPanel row = new JPanel(new GridLayout(1, 0, 2, 0));
            for (JButton button : buttons) row.add(button);
            return row;
        }
        private static JPanel line(Component... components) {
            JPanel result = new JPanel(new FlowLayout(FlowLayout.LEADING));
            for (Component component : components) result.add(component);
            return result;
        }
        private void updateOptions() {
            operations.options(new ReviewScanOptions(((Number) minimum.getValue()).doubleValue(), ((Number) tolerance.getValue()).doubleValue()));
        }
        private void reset(ResetScope scope) {
            operations.previewReset(scope).ifPresent(value -> {
                String area = live ? (scope == ResetScope.ALL ? "all areas marked this session" : "the last clicked scan view")
                        : (scope == ResetScope.ALL ? "all saved areas, sources and activities" : "the active downloaded area, across all sources and activities");
                if (JOptionPane.showConfirmDialog(this, "Clear statuses in " + area + "?\nAffected areas: " + value.affectedCount(),
                        "Confirm status reset", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) operations.confirmReset(value);
            });
        }
        private static String escape(String value) {
            return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }

        private static String coverageText(View view, String preparationCoverage, boolean live) {
            StringBuilder text = new StringBuilder("<html>");
            if (!live) text.append("Uncovered imagery: ").append(preparationCoverage).append("<br>");
            if (view.scanState() == ScanState.NO_LOCAL_IMAGERY)
                return text.append("No local imagery — Unassessed</html>").toString();
            if (view.scanFootprint().area().isEmpty()) return text.append("Unassessed</html>").toString();
            Footprint assessed = view.coverage().get(Coverage.ASSESSED);
            text.append(assessed == null || assessed.area().isEmpty() ? "No area assessed" : coverageLabel(Coverage.ASSESSED));
            for (Coverage reason : Coverage.values()) {
                if (reason == Coverage.ASSESSED) continue;
                Footprint footprint = view.coverage().get(reason);
                if (footprint == null || footprint.area().isEmpty()) continue;
                text.append("<br>").append(coverageLabel(reason));
                if (live && reason == Coverage.UNKNOWN_OSM) text.append(" — Verify OSM coverage for this view.");
                if (live && reason == Coverage.UNKNOWN_IMAGERY) text.append(" — Let JOSM load the heatmap, then scan again.");
            }
            return text.append("</html>").toString();
        }

        private static String coverageLabel(Coverage coverage) {
            return switch (coverage) {
                case ASSESSED -> "Area assessed";
                case CHANGED_IMAGERY -> "Imagery changed";
                case UNKNOWN_IMAGERY -> "Imagery unavailable";
                case UNKNOWN_OSM -> "OSM coverage unknown";
                case UNKNOWN_COMPARISON_SUPPORT -> "Comparison context unavailable";
                case BOUNDARY_MARGIN -> "Boundary margin";
                case CAPACITY -> "Scan capacity exceeded";
            };
        }

        void liveControls(boolean mode, boolean layer, boolean verifyingCoverage, String notice) {
            if (live != mode) {
                coverageMode.setSelectedIndex(0);
                live = mode;
                if (live) coverageMode.removeItemAt(1);
                else coverageMode.insertItemAt("Preparation uncovered", 1);
            }
            hasLayer = layer;
            verifying = verifyingCoverage;
            prepare.setVisible(!live);
            preparation.setVisible(!live);
            cancelPreparation.setVisible(!live);
            verify.getParent().setVisible(live);
            verify.setVisible(live);
            verify.setEnabled(live && hasLayer && !verifying);
            scan.setText(live ? "Scan this view" : "Scan for missing paths");
            cancelScan.setText(live && verifying ? "Cancel verification" : "Cancel scan");
            clearArea.setText(live ? "Clear session marks in last scan view" : "Clear statuses in downloaded area");
            clearAll.setText(live ? "Clear all session marks" : "Clear all statuses");
            liveNotice.setText(notice.isEmpty() ? "" : "<html>" + escape(notice) + "</html>");
            liveNotice.setVisible(live && !notice.isEmpty());
            if (currentView != null) updateStatus(currentView);
        }

        private void updateStatus(View view) {
            preparation.setText("Preparation: " + view.preparationState() + " (" + view.preparationReason() + ")");
            if (live) {
                scanState.setText(liveScanText(view));
                scope.setText(!hasLayer ? "Open or select an editable OSM data layer." : "");
                permission.setText("Session-only marks");
            } else {
                scanState.setText("Scan: " + (view.scanState() == ScanState.NO_LOCAL_IMAGERY ? "No local imagery — Unassessed" : view.scanState()) + " (" + view.failure() + ")" + (view.stale() ? " — results stale" : ""));
                scope.setText(view.downloaded().area().isEmpty() ? "No known downloaded OSM area in the active layer" : "");
                permission.setText(view.capabilities().map(c -> {
                    StringBuilder text = new StringBuilder("<html>");
                    if (!c.localAnalysis().allowed()) text.append("Analysis: ").append(escape(c.localAnalysis().reason())).append("<br>");
                    if (!c.retention().allowed()) text.append("Retention: ").append(escape(c.retention().reason())).append("<br>");
                    if (!c.backgroundAcquisition().allowed()) text.append("Acquisition: ").append(escape(c.backgroundAcquisition().reason())).append("<br>");
                    return text.append("</html>").toString();
                }).orElse("Source unavailable"));
            }
            String prepCoverage = view.preparationState() == org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.State.CHECKING_LOCAL
                    ? "checking" : (view.preparationUncovered().area().isEmpty() ? "none" : "present");
            coverage.setText(coverageText(view, prepCoverage, live));
            Actions actions = view.actions();
            prepare.setEnabled(actions.canPrepare());
            cancelPreparation.setEnabled(view.preparationState().active());
            scan.setEnabled(live ? hasLayer : actions.canScan());
            cancelScan.setEnabled(actions.canCancelScan() || live && verifying);
            ignored.setEnabled(actions.canMarkSelected());
            done.setEnabled(actions.canMarkSelected());
            reopen.setEnabled(actions.canMarkSelected());
            clearArea.setEnabled(actions.canClearDownloaded());
            clearAll.setEnabled(actions.canClearAll());
        }

        private static String liveScanText(View view) {
            if (view.stale() && view.scanState() != ScanState.SCANNING) return "Results stale. Click Scan this view again.";
            if (view.failure() != Failure.NONE) return switch (view.failure()) {
                case CONTEXT_CHANGED -> "Review context changed. Click Scan this view again.";
                case CHANGED_IMAGERY -> "Imagery changed. Let JOSM finish loading, then scan again.";
                case UNSUPPORTED_COORDINATES -> "Switch to Web Mercator and scan again.";
                case CAPACITY -> "This view exceeds scan capacity. Zoom in and scan again.";
                case STALE_RESET -> "Session marks changed. Open the reset confirmation again.";
                default -> "Scan failed. Click Scan this view to retry.";
            };
            return switch (view.scanState()) {
                case IDLE -> "";
                case SCANNING -> "Scanning the clicked view…";
                case COMPLETE -> "Scan complete";
                case PARTIAL -> partialScanText(view);
                case NO_LOCAL_IMAGERY -> "No displayed originals available. Let JOSM load the heatmap, then scan again.";
                case CANCELLED -> "Scan cancelled. Click Scan this view to retry.";
                case FAILED -> "Scan failed. Click Scan this view to retry.";
            };
        }

        private static String partialScanText(View view) {
            if (view.scanFootprint().area().isEmpty())
                return "No recorded OSM coverage here. Download OSM data for this view.";
            if (hasCoverage(view, Coverage.ASSESSED)) return "Scan complete with partial coverage";
            if (hasCoverage(view, Coverage.BOUNDARY_MARGIN))
                return "No area assessed. Widen the view or download and verify more OSM coverage.";
            if (hasCoverage(view, Coverage.UNKNOWN_OSM)) return "No area assessed. Verify OSM coverage for this view.";
            return "No area assessed. Check the coverage details and scan again.";
        }

        private static boolean hasCoverage(View view, Coverage reason) {
            Footprint footprint = view.coverage().get(reason);
            return footprint != null && !footprint.area().isEmpty();
        }

        void update(View view) {
            updating = true;
            try {
                currentView = view;
                updateCoverage();
                displayed = view.rows();
                DefaultListModel<String> model = (DefaultListModel<String>) rows.getModel(); model.clear();
                int selected = -1;
                for (int i = 0; i < displayed.size(); i++) {
                    Row row = displayed.get(i);
                    String reasons = row.reasons().isEmpty() ? (live ? "Marked area" : "Saved footprint") :
                        (row.reasons().contains(Reason.MISSING_WAY) ? "Missing way" : "") +
                        (row.reasons().contains(Reason.SUSPICIOUS_DEVIATION) ? " Suspicious deviations" : "");
                    model.addElement(row.status() + ": " + reasons);
                    if (view.selectedArea().map(r -> r.key().equals(row.key())).orElse(false)) selected = i;
                }
                rows.setSelectedIndex(selected);
                AreaKey nextHighlight = view.selectedArea().map(Row::key).orElse(null);
                if (view.selectedArea().isPresent()) {
                    if (pendingFocus) operations.focus(view.selectedArea().get());
                    else operations.refreshHighlight(view.selectedArea().get());
                } else if (highlighted != null) operations.clearHighlight();
                highlighted = nextHighlight;
                pendingFocus = false;
                updateStatus(view);
            } finally { updating = false; }
        }
    }
    /** Exact geographic footprint and classified lines, rendered without editing OSM. */
    public static final class MapHighlight implements org.openstreetmap.josm.gui.layer.MapViewPaintable, AutoCloseable {
        private final org.openstreetmap.josm.gui.MapView map;
        private Row row;
        private Footprint coverage;
        public MapHighlight(org.openstreetmap.josm.gui.MapView map) { this.map = java.util.Objects.requireNonNull(map); }
        public void focus(Row selected) {
            refresh(java.util.Objects.requireNonNull(selected));
            java.awt.geom.Rectangle2D b = selected.footprint().area().getBounds2D();
            if (!b.isEmpty()) map.zoomTo(new org.openstreetmap.josm.data.Bounds(b.getMinY(), b.getMinX(), b.getMaxY(), b.getMaxX()));
        }

        public void refresh(Row selected) {
            boolean changed = row != selected && (row == null || selected == null
                    || !sameGeometry(row.footprint(), selected.footprint()) || !row.portions().equals(selected.portions()));
            update(selected, coverage, changed);
        }

        public void coverage(Footprint value) {
            if (value != null && value != coverage && value.area().isEmpty()) value = null;
            update(row, value, !sameGeometry(coverage, value));
        }

        private void update(Row selected, Footprint mask, boolean changed) {
            boolean attached = row != null || coverage != null;
            row = selected;
            coverage = mask;
            if (!changed) return;
            if (!attached) map.addTemporaryLayer(this);
            else if (row == null && coverage == null) map.removeTemporaryLayer(this);
            else map.repaint();
        }

        private static boolean sameGeometry(Footprint first, Footprint second) {
            return first == second || first != null && second != null && first.area().equals(second.area());
        }

        public void clear() { refresh(null); }
        @Override public void close() { update(null, null, row != null || coverage != null); }
        @Override public void paint(java.awt.Graphics2D graphics, org.openstreetmap.josm.gui.MapView view,
                                    org.openstreetmap.josm.data.Bounds bounds) {
            if (row == null && coverage == null) return;
            java.awt.Graphics2D g = (java.awt.Graphics2D) graphics.create();
            try {
                if (coverage != null) {
                    g.setColor(new java.awt.Color(50, 120, 255, 80));
                    g.fill(screenPath(coverage, view));
                    g.setColor(new java.awt.Color(50, 120, 255)); g.draw(screenPath(coverage, view));
                }
                if (row == null) return;
                java.awt.geom.Path2D path = screenPath(row.footprint(), view);
                g.setColor(new java.awt.Color(255, 190, 0, 50)); g.fill(path);
                g.setColor(new java.awt.Color(255, 190, 0)); g.setStroke(new java.awt.BasicStroke(2)); g.draw(path);
                for (var portion : row.portions()) {
                    g.setColor(portion.reason() == Reason.MISSING_WAY ? java.awt.Color.MAGENTA : java.awt.Color.CYAN);
                    g.setStroke(new java.awt.BasicStroke(4));
                    java.awt.geom.Path2D line = new java.awt.geom.Path2D.Double(); boolean first = true;
                    for (var point : portion.points()) {
                        var q = view.getPoint2D(new org.openstreetmap.josm.data.coor.LatLon(point.lat(), point.lon()));
                        if (first) { line.moveTo(q.getX(), q.getY()); first = false; } else line.lineTo(q.getX(), q.getY());
                    }
                    g.draw(line);
                }
            } finally { g.dispose(); }
        }
        private static java.awt.geom.Path2D screenPath(Footprint footprint, org.openstreetmap.josm.gui.MapView view) {
                java.awt.geom.Path2D path = new java.awt.geom.Path2D.Double(java.awt.geom.Path2D.WIND_EVEN_ODD);
                double[] p = new double[6];
                for (var it = footprint.area().getPathIterator(null, 1e-8); !it.isDone(); it.next()) {
                    int type = it.currentSegment(p);
                    if (type == java.awt.geom.PathIterator.SEG_CLOSE) { path.closePath(); continue; }
                    java.awt.geom.Point2D q = view.getPoint2D(new org.openstreetmap.josm.data.coor.LatLon(p[1], p[0]));
                    if (type == java.awt.geom.PathIterator.SEG_MOVETO) path.moveTo(q.getX(), q.getY());
                    else if (type == java.awt.geom.PathIterator.SEG_LINETO) path.lineTo(q.getX(), q.getY());
                }
                return path;
        }
    }
}
