package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.swing.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import static org.openstreetmap.josm.tools.I18n.tr;

public final class RefinementControls extends JPanel {
    public record Choice(String id, String label) { @Override public String toString() { return label; } }
    public enum Strength { MEDIUM, STRONG }
    public record Availability(boolean enabled, String reason) { }
    public record PreciseRetry(TrackerMode engine, Runnable submit) {
        public PreciseRetry {
            Objects.requireNonNull(submit);
            if (engine != TrackerMode.CORRIDOR_AWARE && engine != TrackerMode.PROBABILISTIC) {
                throw new IllegalArgumentException("Precise retry requires A or B");
            }
        }
    }
    public record ViewState(String stage, List<Choice> choices, String selectedId, String quality,
            Strength strength, boolean busy, Availability selection, Availability undo, Availability redo,
            Availability refineA, Availability refineB, Availability smooth,
            AlignmentMode mode, Optional<PreciseRetry> preciseRetry) {
        public ViewState(String stage, List<Choice> choices, String selectedId, String quality,
                Strength strength, boolean busy, Availability selection, Availability undo, Availability redo,
                Availability refineA, Availability refineB, Availability smooth) {
            this(stage, choices, selectedId, quality, strength, busy, selection, undo, redo, refineA, refineB, smooth,
                    AlignmentMode.PRECISE_SHAPE, Optional.empty());
        }
        public ViewState {
            choices = List.copyOf(choices);
            Objects.requireNonNull(mode);
            Objects.requireNonNull(preciseRetry);
        }
    }
    public interface Listener {
        void selected(String id); void strengthSelected(Strength strength); void undo(); void redo();
        void refineA(); void refineB(); void smooth(Strength strength); void cancel();
        default void refineInPreciseShape(TrackerMode engine) { }
    }
    private final JComboBox<Choice> candidate = new JComboBox<>();
    private final JComboBox<Strength> strength = new JComboBox<>(Strength.values());
    private final JLabel stage = new JLabel(), mode = new JLabel();
    private final JTextArea quality = new JTextArea(3, 25);
    private final JButton undo = button("Undo", "undo"), redo = button("Redo", "redo"),
            a = button("Refine using A", "refineA"), b = button("Refine using B", "refineB"),
            smooth = button("Smoothen", "smooth"), cancel = button("Cancel", "cancel"),
            aMenu = button("▾", "refineA-menu"), bMenu = button("▾", "refineB-menu"),
            retry = button("", "refine-precise-retry");
    private PreciseRetry preciseRetry;
    private boolean presenting;

    public RefinementControls(Listener listener) {
        Objects.requireNonNull(listener);
        setLayout(new BorderLayout(4, 4));
        JPanel top = new JPanel(new BorderLayout(4, 4));
        stage.setName("stage");
        mode.setName("refinement-mode");
        JPanel heading = new JPanel(new BorderLayout());
        heading.add(stage, BorderLayout.NORTH);
        heading.add(mode, BorderLayout.SOUTH);
        top.add(heading, BorderLayout.NORTH);
        candidate.setPrototypeDisplayValue(new Choice("", "A reasonably long detector and candidate"));
        candidate.setName("candidate"); candidate.getAccessibleContext().setAccessibleName("Candidate and color tracer");
        top.add(candidate, BorderLayout.CENTER); add(top, BorderLayout.NORTH);
        quality.setName("quality"); quality.setEditable(false); quality.setLineWrap(true); quality.setWrapStyleWord(true);
        quality.getAccessibleContext().setAccessibleName("Quality and status");
        JScrollPane scroll = new JScrollPane(quality);
        scroll.setName("refinement-quality-scroll");
        scroll.setPreferredSize(new Dimension(260, 65));
        add(scroll, BorderLayout.CENTER);
        JPanel actions = new JPanel(); actions.setLayout(new BoxLayout(actions, BoxLayout.Y_AXIS));
        JPanel navigation = new JPanel(new FlowLayout(FlowLayout.LEADING)); navigation.add(undo); navigation.add(redo); navigation.add(cancel);
        JPanel refinement = new JPanel(new GridBagLayout());
        addRefinementPair(refinement, a, aMenu, 0);
        addRefinementPair(refinement, b, bMenu, 1);
        setupModeMenu(aMenu, tr("Refine using A options"), () -> listener.refineInPreciseShape(TrackerMode.CORRIDOR_AWARE));
        setupModeMenu(bMenu, tr("Refine using B options"), () -> listener.refineInPreciseShape(TrackerMode.PROBABILISTIC));
        JPanel contextual = new JPanel(new FlowLayout(FlowLayout.LEADING));
        contextual.add(retry);
        JPanel smoothing = new JPanel(new FlowLayout(FlowLayout.LEADING));
        strength.setName("strength"); strength.getAccessibleContext().setAccessibleName("Smoothing strength");
        smoothing.add(strength); smoothing.add(smooth);
        actions.add(navigation); actions.add(refinement); actions.add(contextual); actions.add(smoothing);
        add(actions, BorderLayout.SOUTH);
        retry.addActionListener(event -> {
            var choice = preciseRetry;
            if (choice == null) return;
            preciseRetry = null;
            retry.setEnabled(false);
            choice.submit().run();
        });
        candidate.addActionListener(e -> { if (!presenting && candidate.getSelectedItem() != null) listener.selected(((Choice) candidate.getSelectedItem()).id()); });
        strength.addActionListener(e -> { if (!presenting && strength.getSelectedItem() != null) listener.strengthSelected((Strength) strength.getSelectedItem()); });
        undo.addActionListener(e -> listener.undo()); redo.addActionListener(e -> listener.redo());
        a.addActionListener(e -> listener.refineA()); b.addActionListener(e -> listener.refineB());
        smooth.addActionListener(e -> listener.smooth((Strength) strength.getSelectedItem())); cancel.addActionListener(e -> listener.cancel());
    }
    private static void addRefinementPair(JPanel panel, JButton main, JButton arrow, int row) {
        var left = new GridBagConstraints();
        left.gridx = 0;
        left.gridy = row;
        left.anchor = GridBagConstraints.LINE_START;
        left.insets = new Insets(2, 5, 2, 0);
        left.fill = GridBagConstraints.HORIZONTAL;
        panel.add(main, left);
        var right = new GridBagConstraints();
        right.gridx = 1;
        right.gridy = row;
        right.weightx = 1;
        right.anchor = GridBagConstraints.LINE_START;
        right.insets = new Insets(2, 0, 2, 5);
        panel.add(arrow, right);
    }

    private static void setupModeMenu(JButton arrow, String name, Runnable action) {
        arrow.setMargin(new Insets(2, 7, 2, 7));
        arrow.getAccessibleContext().setAccessibleName(name);
        var menu = new JPopupMenu();
        var precise = new JMenuItem(tr("Run in Precise Shape"));
        precise.setName(arrow.getName() + "-precise");
        precise.addActionListener(event -> {
            if (arrow.isVisible() && arrow.isEnabled()) action.run();
        });
        menu.add(precise);
        arrow.setComponentPopupMenu(menu);
        arrow.addActionListener(event -> {
            if (arrow.isShowing()) {
                menu.show(arrow, 0, arrow.getHeight());
                MenuSelectionManager.defaultManager().setSelectedPath(new MenuElement[] {menu, precise});
            }
        });
    }

    private static JButton button(String text, String name) { JButton result = new JButton(text); result.setName(name); return result; }
    /** The original native dialog owns the root selector until optional history is prepared. */
    public void externalRootSelection(boolean external){candidate.setVisible(!external);}
    private static void availability(JComponent control, Availability availability, boolean busy) {
        control.setEnabled(!busy && availability.enabled());
        control.setToolTipText(busy ? "Operation in progress" : availability.enabled() ? null : availability.reason());
    }
    private static void presentModeMenu(JButton arrow, boolean move, Availability availability, boolean busy) {
        arrow.getComponentPopupMenu().setVisible(false);
        arrow.setVisible(move);
        availability(arrow, availability, busy || !move);
        if (arrow.isEnabled()) arrow.setToolTipText(arrow.getAccessibleContext().getAccessibleName());
    }

    public void present(ViewState state) {
        Objects.requireNonNull(state);
        presenting = true;
        try {
            stage.setText(state.stage());
            mode.setText(tr("Edit mode: {0}", state.mode().displayName()));
            quality.setText(state.quality());
            quality.setCaretPosition(0);
            candidate.removeAllItems(); Choice selected = null;
            for (Choice choice : state.choices()) { candidate.addItem(choice); if (Objects.equals(choice.id(), state.selectedId())) selected = choice; }
            candidate.setSelectedItem(selected); strength.setSelectedItem(state.strength());
            availability(candidate, state.selection(), state.busy()); availability(strength, state.smooth(), state.busy());
            availability(undo, state.undo(), state.busy()); availability(redo, state.redo(), state.busy());
            availability(a, state.refineA(), state.busy()); availability(b, state.refineB(), state.busy());
            boolean move = state.mode() == AlignmentMode.MOVE_EXISTING_NODES;
            presentModeMenu(aMenu, move, state.refineA(), state.busy());
            presentModeMenu(bMenu, move, state.refineB(), state.busy());
            preciseRetry = move && !state.busy() ? state.preciseRetry().orElse(null) : null;
            retry.setEnabled(preciseRetry != null);
            retry.setVisible(preciseRetry != null);
            retry.getParent().setVisible(preciseRetry != null);
            if (preciseRetry != null) {
                retry.setText(preciseRetry.engine() == TrackerMode.CORRIDOR_AWARE
                        ? tr("Retry A in Precise Shape") : tr("Retry B in Precise Shape"));
            }
            availability(smooth, state.smooth(), state.busy()); cancel.setEnabled(state.busy()); cancel.setVisible(state.busy());
        } finally { presenting = false; }
    }
}
