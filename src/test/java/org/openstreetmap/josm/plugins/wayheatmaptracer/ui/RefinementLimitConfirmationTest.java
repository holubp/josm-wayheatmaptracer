package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementLimitConfirmation.Contents;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementLimitConfirmation.Decision;

class RefinementLimitConfirmationTest {
    @Test
    void bothPermissionsStartCheckedAndConfirmSendsCurrentChoicesOnce() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (Decision expected : List.of(new Decision(true, true), new Decision(false, true),
                    new Decision(true, false), new Decision(false, false))) {
                List<Decision> decisions = new ArrayList<>();
                List<String> cancellations = new ArrayList<>();
                Contents panel = new Contents("Two resource thresholds and one edit threshold.",
                        decisions::add, () -> cancellations.add("cancelled"));
                JCheckBox resource = (JCheckBox) find(panel, "resourceOverride");
                JCheckBox edit = (JCheckBox) find(panel, "editOverride");
                JButton confirm = (JButton) find(panel, "confirm");
                assertEquals("Confirm proceeding beyond computational/memory limits", resource.getText());
                assertEquals("Confirm proceeding beyond edit limits", edit.getText());
                assertTrue(resource.isSelected());
                assertTrue(edit.isSelected());
                assertEquals("Confirm", confirm.getText());
                assertEquals("Two resource thresholds and one edit threshold.",
                        ((JTextArea) find(panel, "limitsDescription")).getText());
                resource.setSelected(expected.resourceOverride());
                edit.setSelected(expected.editOverride());
                assertTrue(decisions.isEmpty());
                confirm.doClick(0);
                confirm.doClick(0);
                ((JButton) find(panel, "cancel")).doClick(0);
                assertEquals(List.of(expected), decisions);
                assertTrue(cancellations.isEmpty());
            }
        });
    }

    @Test
    void cancelInvokesOnlyCancellationOnceEvenWithBothPermissionsChecked() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            List<Decision> decisions = new ArrayList<>();
            List<String> cancellations = new ArrayList<>();
            Contents panel = new Contents("Limits", decisions::add, () -> cancellations.add("cancelled"));
            JButton cancel = (JButton) find(panel, "cancel");
            assertEquals("Cancel", cancel.getText());
            cancel.doClick(0);
            cancel.doClick(0);
            ((JButton) find(panel, "confirm")).doClick(0);
            assertTrue(decisions.isEmpty());
            assertEquals(List.of("cancelled"), cancellations);
        });
    }

    @Test
    void modelessWindowCloseCancelsAndOwnerDisposalIsSilent() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            List<Decision> decisions = new ArrayList<>();
            List<String> cancellations = new ArrayList<>();
            RefinementLimitConfirmation window = new RefinementLimitConfirmation(null, "Limits", decisions::add,
                    () -> cancellations.add("cancelled"));
            try {
                window.setVisible(true);
                assertFalse(window.isModal());
                assertNull(window.getRootPane().getDefaultButton());
                window.dispatchEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
                assertFalse(window.isDisplayable());
                assertTrue(decisions.isEmpty());
                assertEquals(List.of("cancelled"), cancellations);
            } finally {
                window.dispose();
            }

            RefinementLimitConfirmation stale = new RefinementLimitConfirmation(null, "Limits", decisions::add,
                    () -> cancellations.add("cancelled"));
            JButton staleConfirm = (JButton) find(stale, "confirm");
            stale.dispose();
            staleConfirm.doClick(0);
            assertEquals(List.of("cancelled"), cancellations);
            assertTrue(decisions.isEmpty());
        });
    }

    private static Component find(Container panel, String name) {
        Component match = findOrNull(panel, name);
        assertNotNull(match, name);
        return match;
    }

    private static Component findOrNull(Container panel, String name) {
        for (Component child : panel.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container nested) {
                Component match = findOrNull(nested, name);
                if (match != null) return match;
            }
        }
        return null;
    }
}
