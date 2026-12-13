package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.swing.*;
import javax.swing.text.JTextComponent;
import org.openstreetmap.josm.gui.dialogs.DialogsPanel;
import org.openstreetmap.josm.gui.dialogs.ToggleDialog;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions.TraceSensitivity;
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
        default void startRecording() { }
        default void saveRecording() { }
        default void discardRecording() { }
        default void labelFinding() { }
        default void verifyOsmCoverage() { }
        default void cancelScan() { }
        default void hidden() { }
        default void options(ReviewScanOptions options) { }
        default void filter(Optional<ReviewStatus> status) { }
        default void reasonFilter(Optional<Reason> reason) { }
        default void inViewOnly(boolean enabled) { }
        default void select(AreaKey key) { }
        default void selectAreas(List<AreaKey> keys, AreaKey lead) { select(lead); }
        default void navigate(int direction) { }
        default void mark(ReviewStatus status) { }
        default Optional<ResetConfirmation> previewReset(ResetScope scope) { return Optional.empty(); }
        default void confirmReset(ResetConfirmation confirmation) { }
        default void focus(Row row) { }
        default void focusRows(List<Row> selected) { if (selected.size() == 1) focus(selected.get(0)); }
        default void centreRows(List<Row> selected, Row lead) { }
        default void debugFinding(AreaKey key) { }
        default void refreshHighlight(Row row) { }
        default void refreshHighlightRows(List<Row> selected) {
            if (selected.size() == 1) refreshHighlight(selected.get(0));
        }
        default void coverage(Footprint footprint) { }
        default void clearHighlight() { }
        default String explainMapCentre() { return ""; }
    }

    private final Panel panel;
    private final JButton dockInSidebar = new JButton("Dock in sidebar");
    private final Operations operations;
    private final Component map;
    private boolean disposed;
    private JDialog reportWindow;

    public HighwayReviewDialog(Operations operations, ReviewScanOptions options, Component map) {
        this(operations, options, map, false);
    }

    public HighwayReviewDialog(Operations operations, ReviewScanOptions options, Component map, boolean sample) {
        super(sample ? "Missing highway review — generated sample" : "Missing highway review",
                sample ? "wayheatmaptracer-review-sample" : DIALOG_ICON, "Review possible missing paths", null, 360);
        this.operations = operations;
        this.map = map;
        panel = new Panel(operations, options);
        var content = new JPanel(new BorderLayout());
        content.add(panel, BorderLayout.CENTER);
        content.add(dockInSidebar, BorderLayout.NORTH);
        dockInSidebar.setVisible(!isDocked);
        dockInSidebar.addActionListener(event -> {
            closeDetachedDialog();
            dock();
            if (isDialogInCollapsedView()) expand();
            setVisible(true);
            dialogsPanel.reconstruct(DialogsPanel.Action.INVISIBLE_TO_DEFAULT, this);
        });
        createLayout(content, false, List.of());
    }

    /** Publish the latest immutable owner view on the EDT. */
    public void update(View view) { panel.update(view); }

    public void showFindingReport(String report) {
        if (disposed) return;
        if (reportWindow != null) reportWindow.dispose();
        var window = new JDialog(SwingUtilities.getWindowAncestor(this), "Finding debug info",
                java.awt.Dialog.ModalityType.MODELESS);
        reportWindow = window;
        window.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var text = new JTextArea(report, 16, 64);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setCaretPosition(0);
        text.getAccessibleContext().setAccessibleName("Finding debug info");
        window.add(new JLabel("Contains map coordinates and may include OSM way IDs. Share privately."), BorderLayout.NORTH);
        window.add(new JScrollPane(text), BorderLayout.CENTER);
        var buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        var copy = new JButton("Copy");
        copy.addActionListener(e -> { text.selectAll(); text.copy(); });
        var close = new JButton("Close");
        close.addActionListener(e -> window.dispose());
        buttons.add(copy);
        buttons.add(close);
        window.add(buttons, BorderLayout.SOUTH);
        window.getRootPane().registerKeyboardAction(e -> window.dispose(),
                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        window.pack();
        window.setLocationRelativeTo(window.getOwner());
        window.setVisible(true);
    }

    /** Publish scan progress for the current scan. */
    public void scanProgress(int percent) { panel.scanProgress(percent); }

    public void recordingControls(boolean canStart, boolean canSave, boolean canLabel, String notice) {
        panel.recordingControls(canStart, canSave, canLabel, notice);
    }

    public void liveControls(boolean live, boolean hasLayer, boolean verifying, String notice, boolean scanPending,
                             String coverageDetail) {
        panel.liveControls(live, hasLayer, verifying, notice, scanPending, coverageDetail);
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

    @Override protected boolean dockWhenClosingDetachedDlg() {
        return false;
    }

    @Override protected void setIsDocked(boolean docked) {
        super.setIsDocked(docked);
        if (dockInSidebar != null) dockInSidebar.setVisible(!docked);
    }

    @Override public void hideDialog() {
        super.hideDialog();
        if (operations != null) operations.hidden();
    }

    @Override public void destroy() {
        if (!disposed) {
            disposed = true;
            if (reportWindow != null) reportWindow.dispose();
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
                    boolean leftCell = SwingUtilities.isLeftMouseButton(event) && inside && index < displayed.size();
                    if (SwingUtilities.isLeftMouseButton(event) && !leftCell) {
                        selectedAtPress = null;
                        return;
                    }
                    if (leftCell && event.isControlDown()) {
                        selectedAtPress = null;
                        requestFocusInWindow();
                        int anchor = getAnchorSelectionIndex();
                        if (event.isShiftDown()) addSelectionInterval(anchor >= 0 ? anchor : index, index);
                        else if (isSelectedIndex(index)) removeSelectionInterval(index, index);
                        else addSelectionInterval(index, index);
                        return;
                    }
                    selectedAtPress = leftCell && !event.isControlDown() && !event.isMetaDown() && !event.isShiftDown()
                            && getSelectedIndices().length == 1 && index == getSelectedIndex()
                            ? displayed.get(index).key() : null;
                }
                super.processMouseEvent(event);
                if (event.getID() == java.awt.event.MouseEvent.MOUSE_CLICKED) {
                    AreaKey prior = selectedAtPress;
                    selectedAtPress = null;
                    boolean plainCell = SwingUtilities.isLeftMouseButton(event) && inside && index < displayed.size()
                            && !event.isControlDown() && !event.isMetaDown() && !event.isShiftDown();
                    if (plainCell && currentView != null && currentView.inViewOnly() && !keepZoom.isSelected()) {
                        if (event.getClickCount() == 2 && isSelectedIndex(index)) fitSelection();
                    } else if (plainCell && prior != null && prior.equals(displayed.get(index).key())
                            && currentView != null && !currentView.stale()
                            && currentView.selectedRows().size() == 1 && currentView.selectedRows().get(0).key().equals(prior)) {
                        focusSelection(currentView);
                    }
                }
            }
        };
        private final Operations operations;
        private final JLabel preparation = new WrappingLabel();
        private final JLabel scanState = new WrappingLabel();
        private final JLabel compactStatus = new WrappingLabel();
        private final JComboBox<String> reasonFilter = new JComboBox<>(
                new String[]{"All types", "Missing ways", "Suspicious deviations"});
        private final JCheckBox inViewOnly = new JCheckBox("In view only");
        private final JCheckBox keepZoom = new JCheckBox("Keep zoom");
        private final JLabel findingsCount = new JLabel();
        private final JButton fitSelection = new JButton("Fit selection");
        private final JButton showAllLocations = new JButton("Show all locations");
        private final CardLayout cards = new CardLayout();
        private final JPanel cardPanel = new JPanel(cards);
        private final JLabel coverage = new WrappingLabel();
        private final JLabel scope = new WrappingLabel();
        private final JLabel permission = new WrappingLabel();
        private final JLabel liveNotice = new WrappingLabel();
        private final JProgressBar progress = new JProgressBar(0, 100) {
            @Override public Dimension getPreferredSize() {
                Dimension preferred = super.getPreferredSize();
                preferred.width = Math.min(preferred.width, getFontMetrics(getFont()).stringWidth("Scanning: 100%") + 16);
                return preferred;
            }
        };
        private final JLabel inspection = new WrappingLabel();
        private final JButton inspect = new JButton("Explain map centre");
        private final JLabel recordingNotice = new WrappingLabel();
        private final JPanel recordingPanel = new JPanel();
        private final JButton startRecording = new JButton("Start recording");
        private final JButton saveRecording = new JButton("Save review ZIP…");
        private final JButton discardRecording = new JButton("End recording");
        private final JButton labelFinding = new JButton("Label selected finding…");
        private final JButton verify = new JButton("Verify OSM coverage");
        private final JButton prepare = new JButton("Prepare imagery");
        private final JButton cancelPreparation = new JButton("Cancel preparation");
        private final JButton scan = new JButton("Scan for missing paths");
        private final JButton cancelScan = new JButton("Cancel scan");
        private final JButton ignored = new JButton("Ignore");
        private final JButton done = new JButton("Done");
        private final JButton reopen = new JButton("To review");
        private final JButton debug = new JButton("Debug info");
        private final JButton clearArea = new JButton("Clear area marks");
        private final JButton clearAll = new JButton("Clear all marks");
        private final JSpinner minimum;
        private final JSpinner tolerance;
        private final JComboBox<TraceSensitivity> sensitivity = new JComboBox<>(TraceSensitivity.values());
        private java.util.List<Row> displayed = java.util.List.of();
        private boolean updating;
        private boolean highlighted;
        private boolean pendingNavigation;
        private List<AreaKey> pendingFocus = List.of();
        private View currentView;
        private Footprint displayedCoverage;
        private boolean live;
        private boolean hasLayer;
        private boolean verifying;
        private String liveNoticeText = "";
        final JComboBox<String> coverageMode = new JComboBox<>();

        Panel(Operations operations, ReviewScanOptions options) {
            super(new BorderLayout());
            this.operations = operations;
            minimum = distanceSpinner(options.minimumOutsideLengthMetres());
            tolerance = distanceSpinner(options.highwayToleranceMetres());
            sensitivity.setSelectedItem(options.traceSensitivity());
            sensitivity.setToolTipText("Choose how faint a continuous trace the scan can recognise.");
            JPanel controls = new WidthTrackingPanel();
            controls.setLayout(new BoxLayout(controls, BoxLayout.Y_AXIS));
            minimum.setToolTipText("Minimum supported length along one linked trace outside the highway tolerance, in ground metres. Small bridged gaps add no length.");
            tolerance.setToolTipText("A trace following a highway within this sideways distance counts as mapped. Measured in ground metres.");
            controls.add(liveNotice);
            recordingPanel.setLayout(new BoxLayout(recordingPanel, BoxLayout.Y_AXIS));
            recordingPanel.setBorder(BorderFactory.createTitledBorder("Local debug recording"));
            recordingPanel.add(recordingNotice);
            recordingPanel.add(buttonRow(startRecording));
            recordingPanel.add(buttonRow(labelFinding));
            recordingPanel.add(buttonRow(saveRecording, discardRecording));
            recordingPanel.setVisible(false);
            controls.add(recordingPanel);
            startRecording.addActionListener(e -> operations.startRecording());
            saveRecording.addActionListener(e -> operations.saveRecording());
            discardRecording.addActionListener(e -> operations.discardRecording());
            labelFinding.addActionListener(e -> operations.labelFinding());
            controls.add(preparation);
            controls.add(scanState);
            controls.add(scope);
            JPanel thresholds = new JPanel();
            thresholds.setLayout(new BoxLayout(thresholds, BoxLayout.Y_AXIS));
            thresholds.setBorder(BorderFactory.createTitledBorder("Scan thresholds"));
            thresholds.add(distanceField("Minimum trace length", minimum, "Along the trace"));
            thresholds.add(distanceField("Highway tolerance", tolerance, "Sideways from road"));
            thresholds.add(labelledField("Trace sensitivity", sensitivity, sensitivity));
            var scanHint = new WrappingLabel();
            scanHint.setText("Scan this view again to use updated settings.");
            thresholds.add(scanHint);
            controls.add(thresholds);
            controls.add(buttonRow(cancelPreparation));
            JComboBox<String> filter = new JComboBox<>(new String[]{"To review", "All", "Ignored", "Done"});
            controls.add(labelledField("Show findings", filter, filter));
            coverageMode.addItem("Off");
            coverageMode.addItem("Imagery gaps");
            coverageMode.addItem("Unassessed area");
            for (Coverage reason : Coverage.values()) coverageMode.addItem(switch (reason) {
                case ASSESSED -> "Assessed area";
                case CHANGED_IMAGERY -> "Changed imagery";
                case UNKNOWN_IMAGERY -> "Missing imagery";
                case UNKNOWN_OSM -> "Unverified OSM";
                case UNKNOWN_COMPARISON_SUPPORT -> "Limited context";
                case BOUNDARY_MARGIN -> "Scan boundary";
                case CAPACITY -> "Capacity limit";
            });
            controls.add(labelledField("Coverage overlay", coverageMode, coverageMode));
            controls.add(coverage);
            controls.add(buttonRow(inspect));
            inspection.setVisible(false);
            controls.add(inspection);
            inspect.setToolTipText("Pan the map to centre a location, then inspect the last scan there.");
            inspect.addActionListener(e -> {
                inspection.setText(operations.explainMapCentre());
                inspection.setVisible(true);
                inspection.scrollRectToVisible(new java.awt.Rectangle(0, 0, 1, 1));
            });
            controls.add(permission);
            controls.add(buttonRow(clearArea));
            controls.add(buttonRow(clearAll));
            var legend = new WrappingLabel();
            legend.setText("Magenta marks a missing way, cyan a deviation, amber the review area and blue the chosen coverage overlay.");
            controls.add(legend);
            for (Component child : controls.getComponents())
                if (child instanceof JComponent component) component.setAlignmentX(LEFT_ALIGNMENT);
            coverageMode.addActionListener(e -> updateCoverage());
            var secondary = new JScrollPane(controls);
            secondary.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            secondary.setPreferredSize(new Dimension(0, 100));
            secondary.setMinimumSize(new Dimension(0, 28));

            JButton details = new JButton("Settings & details");
            JButton back = new JButton("Back to findings");
            JPanel detailPage = new JPanel(new BorderLayout());
            detailPage.add(back, BorderLayout.NORTH);
            detailPage.add(secondary, BorderLayout.CENTER);
            details.addActionListener(e -> cards.show(cardPanel, "details"));
            back.addActionListener(e -> cards.show(cardPanel, "findings"));

            JPanel header = reflowStack();
            header.add(compactRow(prepare, scan, cancelScan, verify, details, progress));
            header.add(compactStatus);
            verify.setToolTipText("Verify downloaded OSM coverage for the current map view.");
            verify.setVisible(false);

            liveNotice.setVisible(false);
            cancelScan.setVisible(false);
            progress.setStringPainted(true);
            progress.setVisible(false);
            for (Component child : header.getComponents())
                if (child instanceof JComponent component) component.setAlignmentX(LEFT_ALIGNMENT);

            reasonFilter.getAccessibleContext().setAccessibleName("Finding type");
            reasonFilter.setFont(reasonFilter.getFont().deriveFont(java.awt.Font.PLAIN));
            for (JCheckBox box : List.of(inViewOnly, keepZoom)) {
                box.setFont(box.getFont().deriveFont(java.awt.Font.PLAIN));
                box.setMargin(new java.awt.Insets(2, 0, 2, 0));
                box.setIconTextGap(1);
            }
            inViewOnly.setToolTipText("Show findings whose traces intersect the current map view.");
            keepZoom.setToolTipText("Centre the map on the selected finding without changing zoom. Use Fit selection to zoom.");
            fitSelection.setToolTipText("Zoom to all selected findings (Enter in the list).");
            fitSelection.setEnabled(false);
            fitSelection.setVisible(false);
            findingsCount.setVisible(false);
            showAllLocations.setVisible(false);
            showAllLocations.addActionListener(e -> operations.inViewOnly(false));
            reasonFilter.addActionListener(e -> operations.reasonFilter(switch (reasonFilter.getSelectedIndex()) {
                case 1 -> Optional.of(Reason.MISSING_WAY);
                case 2 -> Optional.of(Reason.SUSPICIOUS_DEVIATION);
                default -> Optional.empty();
            }));
            inViewOnly.addActionListener(e -> operations.inViewOnly(inViewOnly.isSelected()));
            fitSelection.addActionListener(e -> fitSelection());
            rows.getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), "fitFindings");
            rows.getActionMap().put("fitFindings", new AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent event) { fitSelection(); }
            });
            header.add(compactRow(reasonFilter, compactRow(inViewOnly, keepZoom)));
            header.add(compactRow(findingsCount, fitSelection, showAllLocations));
            var findings = new JScrollPane(rows);
            findings.setMinimumSize(new Dimension(0, 38));
            JPanel actions = reflowStack();
            // Only scroll the whole page when even two list rows and the wrapped controls
            // cannot fit. Ordinarily the list retains all spare height and scrolls on its own.
            var findingsPage = new WidthTrackingPanel() {
                @Override public Dimension getPreferredSize() {
                    int controlsHeight = header.getPreferredSize().height + actions.getPreferredSize().height;
                    return new Dimension(0, controlsHeight + Math.max(44, rows.getFontMetrics(rows.getFont()).getHeight() * 2 + 6));
                }
                @Override public boolean getScrollableTracksViewportHeight() {
                    return getParent() != null && getParent().getHeight() >= getPreferredSize().height;
                }
            };
            findingsPage.setLayout(new BorderLayout());
            findingsPage.add(header, BorderLayout.NORTH);
            findingsPage.add(findings, BorderLayout.CENTER);
            var findingsScroll = new JScrollPane(findingsPage, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                    ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            findingsScroll.setBorder(null);
            cardPanel.add(findingsScroll, "findings");
            cardPanel.add(detailPage, "details");
            add(cardPanel, BorderLayout.CENTER);
            JButton previous = new JButton("Previous"), next = new JButton("Next");
            debug.setEnabled(false);
            debug.setToolTipText("Select one finding to view and copy its scan measurements.");
            debug.addActionListener(e -> {
                if (currentView != null && debug.isEnabled()) operations.debugFinding(currentView.selectedRows().get(0).key());
            });
            actions.add(compactRow(previous, next, ignored, done, reopen, debug));
            findingsPage.add(actions, BorderLayout.SOUTH);
            prepare.addActionListener(e -> operations.prepare()); cancelPreparation.addActionListener(e -> operations.cancelPreparation());
            scan.addActionListener(e -> operations.scan());
            verify.addActionListener(e -> operations.verifyOsmCoverage());
            cancelScan.addActionListener(e -> operations.cancelScan());
            minimum.addChangeListener(e -> updateOptions()); tolerance.addChangeListener(e -> updateOptions());
            sensitivity.addActionListener(e -> updateOptions());
            filter.addActionListener(e -> operations.filter(switch (filter.getSelectedIndex()) {
                case 0 -> Optional.of(ReviewStatus.TO_REVIEW); case 2 -> Optional.of(ReviewStatus.IGNORED);
                case 3 -> Optional.of(ReviewStatus.DONE); default -> Optional.empty(); }));
            rows.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            rows.setToolTipText("Ctrl-click to toggle individual findings. Shift-click to select a range.");
            rows.addListSelectionListener(e -> {
                if (updating || e.getValueIsAdjusting()) return;
                List<AreaKey> selected = selectedKeys();
                AreaKey lead = keyAt(rows.getLeadSelectionIndex());
                if (!selected.isEmpty() && currentView != null
                        && selected.equals(currentView.selectedRows().stream().map(Row::key).toList())
                        && (lead == null || !selected.contains(lead)
                        || currentView.selectedArea().map(Row::key).filter(lead::equals).isPresent())) return;
                pendingFocus = selected;
                operations.selectAreas(selected, lead != null && selected.contains(lead) ? lead
                        : selected.isEmpty() ? null : selected.get(0));
            });
            previous.addActionListener(e -> runShortcut(ReviewShortcut.PREVIOUS)); next.addActionListener(e -> runShortcut(ReviewShortcut.NEXT));
            ignored.addActionListener(e -> mark(ReviewStatus.IGNORED)); done.addActionListener(e -> mark(ReviewStatus.DONE));
            reopen.addActionListener(e -> mark(ReviewStatus.TO_REVIEW));
            clearArea.addActionListener(e -> reset(ResetScope.DOWNLOADED_AREA)); clearAll.addActionListener(e -> reset(ResetScope.ALL));
        }
        void scanProgress(int percent) {
            progress.setIndeterminate(false);
            progress.setValue(Math.max(0, Math.min(100, percent)));
            progress.setString("Scanning: " + progress.getValue() + "%");
            progress.setVisible(true);
        }
        void runShortcut(ReviewShortcut shortcut) {
            switch (shortcut) {
                case NEXT -> navigate(1);
                case PREVIOUS -> navigate(-1);
                case IGNORE -> mark(ReviewStatus.IGNORED);
                case DONE -> mark(ReviewStatus.DONE);
            }
        }
        private void navigate(int direction) {
            if (currentView == null || rows.getModel().getSize() == 0 || live && currentView.stale()) return;
            pendingNavigation = true;
            operations.navigate(direction);
        }

        private void fitSelection() {
            if (currentView != null && !currentView.stale() && !currentView.selectedRows().isEmpty()) {
                operations.focusRows(currentView.selectedRows());
            }
        }

        private void focusSelection(View view) {
            if (keepZoom.isSelected()) {
                view.selectedArea().ifPresent(lead -> operations.centreRows(view.selectedRows(), lead));
            } else {
                operations.focusRows(view.selectedRows());
            }
        }

        private void mark(ReviewStatus status) {
            if (currentView != null && currentView.selectedRows().size() == 1
                    && currentView.actions().canMarkSelected()) operations.mark(status);
        }

        private AreaKey keyAt(int index) {
            return index >= 0 && index < displayed.size() ? displayed.get(index).key() : null;
        }

        private List<AreaKey> selectedKeys() {
            return java.util.Arrays.stream(rows.getSelectedIndices()).mapToObj(this::keyAt).toList();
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
        /** Detail text follows the available dock width and can grow vertically in the scroller. */
        private static final class WrappingLabel extends JLabel {
            private JLabel measurement;

            @Override public void setText(String value) {
                super.setText(value == null || value.startsWith("<html>") ? value : "<html>" + escape(value) + "</html>");
            }
            @Override public Dimension getPreferredSize() {
                if (getText() == null || getText().isEmpty() || "<html></html>".equals(getText())) {
                    return new Dimension(0, 0);
                }
                // Swing also sizes the displayed HTML view when it paints. Measuring that same
                // view at a different width can invalidate the panel on every layout/paint cycle.
                if (measurement == null) measurement = new JLabel();
                if (!getFont().equals(measurement.getFont())) measurement.setFont(getFont());
                if (!getText().equals(measurement.getText())) measurement.setText(getText());
                Object html = measurement.getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey);
                java.awt.Container viewport = SwingUtilities.getAncestorOfClass(JViewport.class, this);
                int width = viewport == null || viewport.getWidth() <= 0
                        ? (getParent() == null || getParent().getWidth() <= 0 ? 220 : Math.max(40, getParent().getWidth()))
                        : Math.max(40, viewport.getWidth() - 24);
                if (html instanceof javax.swing.text.View view) {
                    view.setSize(width, 0);
                    return new Dimension(width, (int) Math.ceil(view.getPreferredSpan(javax.swing.text.View.Y_AXIS)));
                }
                return measurement.getPreferredSize();
            }
            @Override public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        }
        private static class WidthTrackingPanel extends JPanel implements Scrollable {
            @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
            @Override public int getScrollableUnitIncrement(java.awt.Rectangle visible, int orientation, int direction) { return 16; }
            @Override public int getScrollableBlockIncrement(java.awt.Rectangle visible, int orientation, int direction) { return Math.max(16, visible.height - 16); }
            @Override public boolean getScrollableTracksViewportWidth() { return true; }
            @Override public boolean getScrollableTracksViewportHeight() { return false; }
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
            // JOSM's dock changes width independently of the dialog, including at large font sizes.
            JPanel row = new JPanel(null) {
                private int visibleButtons() {
                    int count = 0;
                    for (JButton button : buttons) if (button.isVisible()) count++;
                    return count;
                }

                private int columns(int width) {
                    int widest = 1;
                    for (JButton button : buttons) {
                        if (button.isVisible()) widest = Math.max(widest, button.getPreferredSize().width);
                    }
                    return Math.max(1, Math.min(visibleButtons(), (width + 2) / (widest + 2)));
                }

                private int buttonHeight() {
                    int height = 0;
                    for (JButton button : buttons) if (button.isVisible()) height = Math.max(height, button.getPreferredSize().height);
                    return height;
                }

                @Override public Dimension getPreferredSize() {
                    var dock = SwingUtilities.getAncestorOfClass(Panel.class, this);
                    int width = dock != null && dock.getWidth() > 0 ? dock.getWidth() : 260;
                    int cols = columns(width);
                    int lines = (visibleButtons() + cols - 1) / cols;
                    return new Dimension(width, lines * buttonHeight() + Math.max(0, lines - 1) * 2);
                }

                @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
                @Override public Dimension getMinimumSize() { return new Dimension(0, getPreferredSize().height); }
                @Override public void doLayout() {
                    int cols = columns(getWidth()), index = 0;
                    int cell = (getWidth() + 2) / cols, height = buttonHeight();
                    for (JButton button : buttons) {
                        if (!button.isVisible()) continue;
                        int column = index % cols;
                        int width = column == cols - 1 ? getWidth() - column * cell : cell - 2;
                        button.setBounds(column * cell, index / cols * (height + 2), Math.max(0, width), height);
                        index++;
                    }
                }
            };
            for (JButton button : buttons) {
                var margin = button.getMargin();
                if (margin != null) button.setMargin(new java.awt.Insets(margin.top, 5, margin.bottom, 5));
                row.add(button);
            }
            return row;
        }
        private static JPanel reflowStack() {
            JPanel panel = new JPanel();
            panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS) {
                @Override public Dimension preferredLayoutSize(java.awt.Container target) {
                    // Child row heights depend on the dock width, which can change without a child update.
                    invalidateLayout(target);
                    return super.preferredLayoutSize(target);
                }

                @Override public void layoutContainer(java.awt.Container target) {
                    invalidateLayout(target);
                    super.layoutContainer(target);
                }
            });
            return panel;
        }

        private static JPanel compactRow(JComponent... controls) {
            JPanel row = new JPanel(null) {
                @Override public Dimension getPreferredSize() {
                    var dock = SwingUtilities.getAncestorOfClass(Panel.class, this);
                    int width = dock != null && dock.getWidth() > 0 ? dock.getWidth() : 260;
                    var viewport = SwingUtilities.getAncestorOfClass(JViewport.class, this);
                    if (viewport != null && viewport.getWidth() > 0) width = Math.min(width, viewport.getWidth());
                    int natural = -4;
                    for (JComponent child : controls) if (child.isVisible()) natural += child.getPreferredSize().width + 4;
                    return new Dimension(Math.max(0, Math.min(natural, width)), arrange(width, false));
                }

                @Override public Dimension getMaximumSize() {
                    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
                }

                @Override public Dimension getMinimumSize() { return new Dimension(0, getPreferredSize().height); }
                @Override public void doLayout() { arrange(getWidth(), true); }

                private int arrange(int width, boolean place) {
                    int x = 0, y = 0, height = 0;
                    for (JComponent control : controls) {
                        if (!control.isVisible()) continue;
                        Dimension preferred = control.getPreferredSize();
                        int controlWidth = Math.min(width, preferred.width);
                        if (x != 0 && x + controlWidth > width) {
                            y += height + 2;
                            x = 0;
                            height = 0;
                        }
                        if (place) control.setBounds(x, y, controlWidth, preferred.height);
                        height = Math.max(height, preferred.height);
                        x += controlWidth + 4;
                    }
                    return y + height;
                }
            };
            row.setAlignmentX(LEFT_ALIGNMENT);
            for (JComponent control : controls) {
                if (control instanceof JButton button && button.getMargin() != null) {
                    var margin = button.getMargin();
                    button.setMargin(new java.awt.Insets(margin.top, 2, margin.bottom, 2));
                }
                row.add(control);
            }
            return row;
        }

        private static JPanel distanceField(String caption, JSpinner spinner, String meaning) {
            JPanel value = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
            value.add(spinner);
            value.add(Box.createHorizontalStrut(4));
            value.add(new JLabel("m"));
            JPanel result = labelledField(caption, spinner, value);
            var hint = new JLabel(meaning);
            result.add(hint, BorderLayout.SOUTH);
            spinner.getAccessibleContext().setAccessibleName(caption + " in metres");
            spinner.getAccessibleContext().setAccessibleDescription(spinner.getToolTipText());
            return result;
        }

        private static JPanel labelledField(String caption, JComponent control, JComponent editor) {
            var label = new JLabel(caption);
            label.setLabelFor(control);
            label.setToolTipText(control.getToolTipText());
            JPanel result = new JPanel(new BorderLayout(0, 1)) {
                @Override public Dimension getMaximumSize() {
                    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
                }
            };
            result.setBorder(BorderFactory.createEmptyBorder(2, 4, 4, 4));
            result.add(label, BorderLayout.NORTH);
            result.add(editor, BorderLayout.CENTER);
            return result;
        }
        private void updateOptions() {
            operations.options(new ReviewScanOptions(((Number) minimum.getValue()).doubleValue(),
                    ((Number) tolerance.getValue()).doubleValue(), (TraceSensitivity) sensitivity.getSelectedItem()));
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
                if (live && reason == Coverage.UNKNOWN_OSM) text.append(" — Verify OSM coverage, then scan this view again.");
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

        void recordingControls(boolean canStart, boolean canSave, boolean canLabel, String notice) {
            recordingNotice.setText(notice);
            startRecording.setVisible(canStart);
            saveRecording.setEnabled(canSave);
            discardRecording.setEnabled(canSave);
            labelFinding.setEnabled(canLabel);
        }

        void liveControls(boolean mode, boolean layer, boolean verifyingCoverage, String notice) {
            liveControls(mode, layer, verifyingCoverage, notice, false, "");
        }

        void liveControls(boolean mode, boolean layer, boolean verifyingCoverage, String notice, boolean scanPending,
                          String coverageDetail) {
            recordingPanel.setVisible(mode);
            if (live != mode) {
                coverageMode.setSelectedIndex(0);
                live = mode;
                if (live) coverageMode.removeItemAt(1);
                else coverageMode.insertItemAt("Imagery gaps", 1);
            }
            hasLayer = layer;
            verifying = verifyingCoverage;
            prepare.setVisible(!live);
            preparation.setVisible(!live);
            cancelPreparation.setVisible(!live);

            verify.setVisible(live);
            verify.setEnabled(live && hasLayer && !verifying);
            scan.setText(live ? "Scan this view" : "Scan for missing paths");
            scan.setToolTipText(live ? "Check downloaded areas against the OSM API if needed, then scan the displayed heatmap." : null);
            cancelScan.setText(live && verifying && !scanPending ? "Cancel verification" : "Cancel scan");
            clearArea.setText(live ? "Clear marks in view" : "Clear area marks");
            clearArea.setToolTipText(live ? "Clear session marks in the last scanned view." : "Clear marks in the downloaded area.");
            clearAll.setToolTipText(live ? "Clear every mark made in this session." : "Clear all saved marks.");
            liveNoticeText = notice;
            String detail = notice.isEmpty() ? coverageDetail : notice;
            liveNotice.setText(detail.isEmpty() ? "" : "<html>" + escape(detail) + "</html>");
            liveNotice.setVisible(live && !detail.isEmpty());
            if (currentView != null) updateStatus(currentView);
        }

        private void updateStatus(View view) {
            boolean inspectable = !view.stale() && (view.scanState() == ScanState.COMPLETE
                    || view.scanState() == ScanState.PARTIAL
                    || live && !view.coverage().isEmpty() && (view.scanState() == ScanState.CANCELLED
                            || view.scanState() == ScanState.FAILED));
            reasonFilter.setVisible(view.scanState() != ScanState.SCANNING || view.totalFindings() > 0);
            inspect.setEnabled(inspectable);
            debug.setEnabled(inspectable && view.selectedRows().size() == 1
                    && !view.selectedRows().get(0).portions().isEmpty());
            if (!inspectable) inspection.setVisible(false);
            if (view.scanState() != ScanState.SCANNING) progress.setVisible(false);
            else if (!progress.isVisible()) {
                progress.setIndeterminate(true);
                progress.setString("Scanning…");
                progress.setVisible(true);
            }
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
            String summary = live ? liveScanText(view) : "Scan: " + view.scanState();
            if (live && !hasLayer) summary = "Open an editable OSM data layer.";
            if (live && hasLayer && !liveNoticeText.isEmpty()) summary = liveNoticeText;
            compactStatus.setText(summary);
            compactStatus.setToolTipText(summary);
            compactStatus.setVisible(!summary.isEmpty() && view.scanState() != ScanState.SCANNING);
            String prepCoverage = view.preparationState() == org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewTilePreparation.State.CHECKING_LOCAL
                    ? "checking" : (view.preparationUncovered().area().isEmpty() ? "none" : "present");
            coverage.setText(coverageText(view, prepCoverage, live));
            Actions actions = view.actions();
            prepare.setEnabled(actions.canPrepare());
            cancelPreparation.setEnabled(view.preparationState().active());
            scan.setEnabled(live ? hasLayer && !verifying : actions.canScan());
            cancelScan.setEnabled(actions.canCancelScan() || live && verifying);
            cancelScan.setVisible(cancelScan.isEnabled());
            boolean canMark = view.selectedRows().size() == 1 && actions.canMarkSelected();
            ignored.setEnabled(canMark);
            done.setEnabled(canMark);
            reopen.setEnabled(canMark);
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
            if (hasCoverage(view, Coverage.CAPACITY))
                return "Scan reached its result limit. Zoom in and rescan the skipped area.";
            if (hasCoverage(view, Coverage.ASSESSED)) return "Scan complete with partial coverage";
            if (hasCoverage(view, Coverage.UNKNOWN_OSM))
                return "No area assessed. Verify OSM coverage, then scan this view again.";
            if (hasCoverage(view, Coverage.BOUNDARY_MARGIN))
                return "No area assessed. Widen the view or download and verify more OSM coverage.";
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
                updateRows(view);
                List<Row> selected = view.selectedRows();
                // In local browsing, moving the viewport during a range selection can drop selected rows.
                boolean autoFocus = !view.stale() && (!view.inViewOnly() || keepZoom.isSelected() && selected.size() == 1)
                        && (pendingNavigation
                        || !pendingFocus.isEmpty() && pendingFocus.equals(selected.stream().map(Row::key).toList()));
                pendingNavigation = false;
                pendingFocus = List.of();
                boolean previouslyHighlighted = highlighted;
                highlighted = !selected.isEmpty();
                updateStatus(view);
                inViewOnly.setSelected(view.inViewOnly());
                fitSelection.setEnabled(!view.stale() && !selected.isEmpty());
                int shown = view.rows().size(), total = view.totalFindings();
                boolean showCount = total > 0 || view.scanState() == ScanState.COMPLETE || view.scanState() == ScanState.PARTIAL;
                findingsCount.setVisible(showCount);
                fitSelection.setVisible(showCount && !view.canShowAllLocations());
                showAllLocations.setVisible(view.canShowAllLocations());
                findingsCount.setText(view.canShowAllLocations() ? "None in view"
                        : selected.isEmpty() ? shown + " of " + total + " shown" : selected.size() + " selected");
                findingsCount.setToolTipText(shown == 0 && total > 0 ? "No findings match the selected filters."
                        : shown + " of " + total + " findings shown");
                if (selected.isEmpty()) {
                    if (previouslyHighlighted) operations.clearHighlight();
                } else if (autoFocus) {
                    focusSelection(view);
                } else {
                    operations.refreshHighlightRows(selected);
                }
            } finally { updating = false; }
        }

        private void updateRows(View view) {
            List<AreaKey> before = selectedKeys();
            AreaKey anchor = keyAt(rows.getAnchorSelectionIndex());
            List<Row> next = view.rows();
            DefaultListModel<String> model = (DefaultListModel<String>) rows.getModel();
            if (!next.equals(displayed)) {
                displayed = next;
                model.clear();
                for (Row row : displayed) {
                    String reasons = row.reasons().isEmpty() ? (live ? "Marked area" : "Saved footprint") :
                        (row.reasons().contains(Reason.MISSING_WAY) ? "Missing way" : "") +
                        (row.reasons().contains(Reason.SUSPICIOUS_DEVIATION) ? " Suspicious deviations" : "");
                    String status = switch (row.status()) {
                        case TO_REVIEW -> "To review";
                        case IGNORED -> "Ignored";
                        case DONE -> "Done";
                    };
                    model.addElement(status + " · " + reasons.trim());
                }
            }
            Set<AreaKey> selected = view.selectedRows().stream().map(Row::key).collect(java.util.stream.Collectors.toSet());
            int[] indices = java.util.stream.IntStream.range(0, displayed.size())
                    .filter(i -> selected.contains(keyAt(i))).toArray();
            if (!java.util.Arrays.equals(rows.getSelectedIndices(), indices)) rows.setSelectedIndices(indices);

            // Swing's model uses row indices. Retain the gesture endpoints by identity across owner updates.
            var selectionModel = (DefaultListSelectionModel) rows.getSelectionModel();
            AreaKey ownerLead = view.selectedArea().map(Row::key).orElse(null);
            boolean retainedSelection = !view.stale() && !pendingNavigation
                    && (selected.isEmpty() ? before.isEmpty() : before.containsAll(selected));
            int nextAnchor = retainedSelection ? indexOf(anchor) : -1;
            int fallback = indexOf(ownerLead);
            if (pendingNavigation && fallback >= 0) rows.ensureIndexIsVisible(fallback);
            int anchored = nextAnchor >= 0 ? nextAnchor : fallback;
            int led = fallback;
            selectionModel.setAnchorSelectionIndex(anchored);
            if (led >= 0 || anchored < 0) selectionModel.moveLeadSelectionIndex(led);
        }

        private int indexOf(AreaKey key) {
            if (key == null) return -1;
            for (int i = 0; i < displayed.size(); i++) {
                if (key.equals(keyAt(i))) return i;
            }
            return -1;
        }

    }
    /** Exact geographic footprint and classified lines, rendered without editing OSM. */
    public static final class MapHighlight implements org.openstreetmap.josm.gui.layer.MapViewPaintable, AutoCloseable {
        private final org.openstreetmap.josm.gui.MapView map;
        private List<Row> selectedRows = List.of();
        private Footprint coverage;
        public MapHighlight(org.openstreetmap.josm.gui.MapView map) { this.map = java.util.Objects.requireNonNull(map); }
        public void focusRows(List<Row> selected, Optional<Row> centre) {
            refreshRows(selected);
            if (centre.isPresent()) {
                var target = centre.get().footprint().area().getBounds2D();
                if (!target.isEmpty()) map.zoomTo(new org.openstreetmap.josm.data.coor.LatLon(
                        target.getCenterY(), target.getCenterX()));
                return;
            }
            java.awt.geom.Rectangle2D bounds = combinedBounds(selected);
            if (!bounds.isEmpty()) map.zoomTo(new org.openstreetmap.josm.data.Bounds(
                    bounds.getMinY(), bounds.getMinX(), bounds.getMaxY(), bounds.getMaxX()));
        }

        static java.awt.geom.Rectangle2D combinedBounds(List<Row> selected) {
            java.awt.geom.Rectangle2D bounds = new java.awt.geom.Rectangle2D.Double();
            for (Row row : selected) {
                java.awt.geom.Rectangle2D next = row.footprint().area().getBounds2D();
                if (next.isEmpty()) continue;
                if (bounds.isEmpty()) bounds.setRect(next);
                else bounds.add(next);
            }
            return bounds;
        }

        public void refreshRows(List<Row> selected) {
            update(List.copyOf(selected), coverage, !sameRows(selectedRows, selected));
        }

        public void coverage(Footprint value) {
            if (value != null && value != coverage && value.area().isEmpty()) value = null;
            update(selectedRows, value, !sameGeometry(coverage, value));
        }

        private void update(List<Row> selected, Footprint mask, boolean changed) {
            boolean attached = !selectedRows.isEmpty() || coverage != null;
            selectedRows = selected;
            coverage = mask;
            if (!changed) return;
            if (!attached) map.addTemporaryLayer(this);
            else if (selectedRows.isEmpty() && coverage == null) map.removeTemporaryLayer(this);
            else map.repaint();
        }

        private static boolean sameRows(List<Row> first, List<Row> second) {
            if (first.size() != second.size()) return false;
            for (int i = 0; i < first.size(); i++) {
                Row a = first.get(i), b = second.get(i);
                if (a != b && (!sameGeometry(a.footprint(), b.footprint()) || !a.portions().equals(b.portions()))) return false;
            }
            return true;
        }

        private static boolean sameGeometry(Footprint first, Footprint second) {
            return first == second || first != null && second != null && first.area().equals(second.area());
        }

        public void clear() { refreshRows(List.of()); }
        @Override public void close() { update(List.of(), null, !selectedRows.isEmpty() || coverage != null); }
        @Override public void paint(java.awt.Graphics2D graphics, org.openstreetmap.josm.gui.MapView view,
                                    org.openstreetmap.josm.data.Bounds bounds) {
            if (selectedRows.isEmpty() && coverage == null) return;
            java.awt.Graphics2D g = (java.awt.Graphics2D) graphics.create();
            try {
                if (coverage != null) {
                    g.setColor(new java.awt.Color(50, 120, 255, 80));
                    g.fill(screenPath(coverage, view));
                    g.setColor(new java.awt.Color(50, 120, 255)); g.draw(screenPath(coverage, view));
                }
                for (Row row : selectedRows) paintRow(g, view, row);
            } finally { g.dispose(); }
        }

        private static void paintRow(java.awt.Graphics2D g, org.openstreetmap.josm.gui.MapView view, Row row) {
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
