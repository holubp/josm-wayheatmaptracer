package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;

/** Collects one explicit, operation-scoped refinement limit decision. */
public final class RefinementLimitConfirmation extends JDialog {
    public record Decision(boolean resourceOverride, boolean editOverride) { }

    private final Contents contents;

    public RefinementLimitConfirmation(Window owner, String limitsDescription,
            Consumer<Decision> onConfirm, Runnable onCancel) {
        super(owner, tr("Refinement limits"), ModalityType.MODELESS);
        Objects.requireNonNull(onConfirm);
        Objects.requireNonNull(onCancel);
        setName("refinementLimitConfirmation");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        contents = new Contents(limitsDescription, decision -> {
            dispose();
            onConfirm.accept(decision);
        }, () -> {
            dispose();
            onCancel.run();
        });
        setContentPane(contents);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent event) {
                contents.resource.requestFocusInWindow();
            }

            @Override
            public void windowClosing(WindowEvent event) {
                contents.cancel();
            }
        });
        getRootPane().registerKeyboardAction(event -> contents.cancel(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        pack();
        setLocationRelativeTo(owner);
    }

    /** Disposing a stale dialog invalidates any queued confirmation without recording a user decision. */
    @Override
    public void dispose() {
        if (contents != null) contents.resolved = true;
        super.dispose();
    }

    static final class Contents extends JPanel {
        private final JCheckBox resource = new JCheckBox(
                tr("Confirm proceeding beyond computational/memory limits"), true);
        private final JCheckBox edit = new JCheckBox(tr("Confirm proceeding beyond edit limits"), true);
        private final Consumer<Decision> onConfirm;
        private final Runnable onCancel;
        private boolean resolved;

        Contents(String limitsDescription, Consumer<Decision> onConfirm, Runnable onCancel) {
            this.onConfirm = onConfirm;
            this.onCancel = onCancel;
            setLayout(new BorderLayout(0, 8));
            setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

            JTextArea description = new JTextArea(Objects.requireNonNull(limitsDescription), 5, 42);
            description.setName("limitsDescription");
            description.setEditable(false);
            description.setLineWrap(true);
            description.setWrapStyleWord(true);
            description.setCaretPosition(0);
            description.getAccessibleContext().setAccessibleName(tr("Refinement limits and consequences"));
            add(new JScrollPane(description), BorderLayout.CENTER);

            JPanel choices = new JPanel();
            choices.setLayout(new BoxLayout(choices, BoxLayout.Y_AXIS));
            resource.setName("resourceOverride");
            edit.setName("editOverride");
            choices.add(resource);
            choices.add(edit);

            JButton confirm = new JButton(tr("Confirm"));
            confirm.setName("confirm");
            confirm.setDefaultCapable(false);
            confirm.addActionListener(event -> confirm());
            JButton cancel = new JButton(tr("Cancel"));
            cancel.setName("cancel");
            cancel.setDefaultCapable(false);
            cancel.addActionListener(event -> cancel());
            JPanel actions = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
            actions.add(confirm);
            actions.add(cancel);

            JPanel controls = new JPanel(new BorderLayout(0, 8));
            controls.add(choices, BorderLayout.NORTH);
            controls.add(actions, BorderLayout.SOUTH);
            add(controls, BorderLayout.SOUTH);
        }

        private void confirm() {
            if (resolved) return;
            resolved = true;
            onConfirm.accept(new Decision(resource.isSelected(), edit.isSelected()));
        }

        private void cancel() {
            if (resolved) return;
            resolved = true;
            onCancel.run();
        }
    }
}
