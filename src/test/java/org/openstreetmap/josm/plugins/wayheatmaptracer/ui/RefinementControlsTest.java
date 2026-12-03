package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Robot;
import java.awt.event.KeyEvent;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.*;
import javax.swing.*;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.ExportDiagnosticsAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls.*;

class RefinementControlsTest {
    private static Component find(Container c, String name) {
        for (Component child : c.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container nested) { Component found = find(nested, name); if (found != null) return found; }
        }
        return null;
    }
    private static final Availability YES = new Availability(true, "");
    private static final Availability NO = new Availability(false, "No earlier stage");
    private static ViewState state(String id, Strength strength, boolean busy, String quality) {
        return new ViewState("Legacy", List.of(new Choice("a", "Blue"), new Choice("b", "Hot")), id,
                quality, strength, busy, YES, NO, YES, YES, YES, YES);
    }
    private static class Events implements Listener {
        final List<String> events = new ArrayList<>();
        public void selected(String id) { events.add("select:" + id); }
        public void strengthSelected(Strength s) { events.add("strength:" + s); }
        public void undo() { events.add("undo"); } public void redo() { events.add("redo"); }
        public void refineA() { events.add("a"); } public void refineB() { events.add("b"); }
        public void refineInPreciseShape(TrackerMode engine) { events.add("precise:" + engine.name()); }
        public void smooth(Strength s) { events.add("smooth:" + s); } public void cancel() { events.add("cancel"); }
    }
    @Test void restoresWithoutCallbacksAndUserActionsAreExplicit() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Events e = new Events(); RefinementControls p = new RefinementControls(e);
            assertEquals("Refine using A",((JButton)find(p,"refineA")).getText());
            assertEquals("Refine using B",((JButton)find(p,"refineB")).getText());
            assertEquals("Smoothen",((JButton)find(p,"smooth")).getText());
            p.present(state("a", Strength.MEDIUM, false, "First"));
            p.present(state("b", Strength.STRONG, false, "Second"));
            assertTrue(e.events.isEmpty());
            JComboBox<?> choices = (JComboBox<?>) find(p, "candidate");
            assertEquals("b", ((Choice) choices.getSelectedItem()).id());
            JComboBox<?> strength = (JComboBox<?>) find(p, "strength");
            assertEquals(Strength.STRONG, strength.getSelectedItem());
            assertEquals("Second", ((JTextArea) find(p, "quality")).getText());
            choices.setSelectedIndex(0); strength.setSelectedItem(Strength.MEDIUM);
            ((JButton) find(p, "smooth")).doClick(); ((JButton) find(p, "redo")).doClick();
            assertEquals(List.of("select:a", "strength:MEDIUM", "smooth:MEDIUM", "redo"), e.events);
        });
    }
    @Test void busyAndBoundaryStatesRemainAccessibleAndTextIsBounded() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Events e = new Events(); RefinementControls p = new RefinementControls(e);
            p.present(state("a", Strength.MEDIUM, false, "Long finding ".repeat(500)));
            JButton undo = (JButton) find(p, "undo");
            assertFalse(undo.isEnabled()); assertEquals("No earlier stage", undo.getToolTipText());
            assertTrue(p.getPreferredSize().height < 500);
            p.present(state("a", Strength.MEDIUM, true, "Working"));
            assertFalse(find(p, "candidate").isEnabled()); assertFalse(find(p, "strength").isEnabled());
            assertFalse(find(p, "redo").isEnabled()); assertFalse(find(p, "refineA").isEnabled());
            assertFalse(find(p, "refineB").isEnabled()); assertFalse(find(p, "smooth").isEnabled());
            JButton cancel = (JButton) find(p, "cancel"); assertTrue(cancel.isEnabled()); cancel.doClick();
            assertEquals(List.of("cancel"), e.events);
        });
    }
    @Test void refinementActionsShareCompactRowAndLongChoiceDoesNotWidenDialog() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RefinementControls p = new RefinementControls(new Events());
            p.present(new ViewState("Stage", List.of(new Choice("a", "Long detector ".repeat(100))), "a",
                "Long finding ".repeat(500), Strength.MEDIUM, false, YES, NO, YES, YES, YES, YES));
            assertSame(find(p, "refineA").getParent(), find(p, "refineB").getParent());
            assertTrue(p.getPreferredSize().width < 700, "long detector label must not widen dialog");
        });
    }
    @Test void narrowLargeFontModelessPreviewKeepsKeyboardActionsAndDiagnosticsReachable() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "A display is required for keyboard navigation");
        var previousPreferences = Config.getPref();
        Config.setPreferencesInstance(new MemoryPreferences());
        var content = MainApplication.class.getDeclaredField("contentPanePrivate");
        content.setAccessible(true);
        var previousContent = content.get(null);
        var views = new JDialog[1];
        var controls = new RefinementControls[1];
        var events = new Events();
        var exports = new AtomicInteger();
        var export = new ExportDiagnosticsAction[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { content.set(null, new JPanel()); }
                catch (IllegalAccessException failure) { throw new AssertionError(failure); }
                export[0] = new ExportDiagnosticsAction() {
                    @Override public void actionPerformed(java.awt.event.ActionEvent event) { exports.incrementAndGet(); }
                };
                var dialog = new JDialog((java.awt.Frame) null, "Refinement review", false);
                views[0] = dialog;
                var panel = new RefinementControls(events);
                controls[0] = panel;
                largeFonts(panel);
                panel.present(new ViewState("Legacy — stage 1", List.of(new Choice("blue", "Blue"),
                        new Choice("hot", "Long detector label ".repeat(8))), "blue",
                        "Quality and diagnostics\n".repeat(200), Strength.MEDIUM, false,
                        YES, YES, YES, YES, YES, YES, AlignmentMode.MOVE_EXISTING_NODES,
                        Optional.of(new PreciseRetry(TrackerMode.PROBABILISTIC, () -> events.events.add("retry:b")))));
                dialog.setContentPane(panel);
                ExportDiagnosticsAction.bindToPreview(dialog.getRootPane());
                assertSame(export[0], dialog.getRootPane().getActionMap().get("wayheatmaptracer:export-diagnostics"));
                dialog.setSize(330, 410);
                dialog.setLocation(110, 100);
                dialog.setVisible(true);
                assertFalse(dialog.isModal());
                for (String name : List.of("candidate", "refineA-menu", "refineB-menu", "undo", "redo", "refine-precise-retry")) {
                    var widget = find(panel, name);
                    var bounds = SwingUtilities.convertRectangle(widget.getParent(), widget.getBounds(), panel);
                    assertTrue(widget.isShowing(), name);
                    assertTrue(new java.awt.Rectangle(panel.getSize()).contains(bounds), name + " " + bounds);
                }
                assertNull(find(panel, "smooth-menu"));
            });
            var robot = new Robot();
            robot.waitForIdle();
            SwingUtilities.invokeAndWait(() -> {
                var scroll = (JScrollPane) find(controls[0], "refinement-quality-scroll");
                assertTrue(scroll.getVerticalScrollBar().isVisible(), "Long diagnostics need a vertical scroll bar");
            });
            focus(controls[0], "refineA-menu");
            key(robot, KeyEvent.VK_SPACE);
            key(robot, KeyEvent.VK_ENTER);
            focus(controls[0], "refineB-menu");
            key(robot, KeyEvent.VK_SPACE);
            key(robot, KeyEvent.VK_ENTER);
            mousePrecise(robot, controls[0], "refineA-menu");
            mousePrecise(robot, controls[0], "refineB-menu");
            focus(controls[0], "candidate");
            robot.keyPress(KeyEvent.VK_ALT);
            key(robot, KeyEvent.VK_DOWN);
            robot.keyRelease(KeyEvent.VK_ALT);
            key(robot, KeyEvent.VK_DOWN);
            key(robot, KeyEvent.VK_ESCAPE);
            robot.keyPress(KeyEvent.VK_CONTROL);
            robot.keyPress(KeyEvent.VK_ALT);
            robot.keyPress(KeyEvent.VK_SHIFT);
            key(robot, KeyEvent.VK_D);
            robot.keyRelease(KeyEvent.VK_SHIFT);
            robot.keyRelease(KeyEvent.VK_ALT);
            robot.keyRelease(KeyEvent.VK_CONTROL);
            focus(controls[0], "quality");
            key(robot, KeyEvent.VK_PAGE_DOWN);
            focus(controls[0], "undo");
            key(robot, KeyEvent.VK_SPACE);
            focus(controls[0], "redo");
            key(robot, KeyEvent.VK_SPACE);
            focus(controls[0], "refine-precise-retry");
            key(robot, KeyEvent.VK_SPACE);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(List.of("precise:CORRIDOR_AWARE", "precise:PROBABILISTIC",
                        "precise:CORRIDOR_AWARE", "precise:PROBABILISTIC", "select:hot",
                        "undo", "redo", "retry:b"), events.events);
                assertEquals(1, exports.get());
                var scroll = (JScrollPane) find(controls[0], "refinement-quality-scroll");
                assertTrue(scroll.getVerticalScrollBar().getValue() > 0);
                controls[0].present(state("a", Strength.MEDIUM, true, "Working"));
            });
            focus(controls[0], "cancel");
            key(robot, KeyEvent.VK_SPACE);
            SwingUtilities.invokeAndWait(() -> assertEquals("cancel", events.events.get(events.events.size() - 1)));
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (views[0] != null) views[0].dispose();
                if (export[0] != null) MainApplication.unregisterActionShortcut(export[0]);
                try { content.set(null, previousContent); }
                catch (IllegalAccessException failure) { throw new AssertionError(failure); }
            });
            if (previousPreferences != null) Config.setPreferencesInstance(previousPreferences);
        }
    }

    private static void largeFonts(Container container) {
        for (var child : container.getComponents()) {
            if (child.getFont() != null) child.setFont(child.getFont().deriveFont(18f));
            if (child instanceof Container children) largeFonts(children);
        }
    }

    private static void focus(Container parent, String name) throws Exception {
        var component = find(parent, name);
        SwingUtilities.invokeAndWait(component::requestFocusInWindow);
        for (int attempt = 0; attempt < 50; attempt++) {
            if (KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() == component) return;
            Thread.sleep(20);
        }
        fail("Keyboard focus did not reach " + name);
    }

    private static void key(Robot robot, int key) {
        robot.keyPress(key);
        robot.keyRelease(key);
        robot.waitForIdle();
    }

    private static void mousePrecise(Robot robot, Container controls, String name) throws Exception {
        var target = new java.awt.Component[1];
        SwingUtilities.invokeAndWait(() -> target[0] = find(controls, name));
        click(robot, target[0]);
        SwingUtilities.invokeAndWait(() -> {
            var menu = ((JButton) target[0]).getComponentPopupMenu();
            assertTrue(menu.isShowing(), name + " did not open its menu");
            target[0] = find(menu, name + "-precise");
        });
        click(robot, target[0]);
    }

    private static void click(Robot robot, Component component) throws Exception {
        var center = new java.awt.Point[1];
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(component.isShowing());
            center[0] = component.getLocationOnScreen();
            center[0].translate(component.getWidth() / 2, component.getHeight() / 2);
        });
        robot.mouseMove(center[0].x, center[0].y);
        robot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        robot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        robot.waitForIdle();
    }

    private static void layoutTree(Container c) {
        c.doLayout();
        for (Component child : c.getComponents()) if (child instanceof Container nested) layoutTree(nested);
    }
    @Test void narrowLayoutContainsEveryActionWithoutOverlap() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RefinementControls p = new RefinementControls(new Events());
            p.present(state("a", Strength.MEDIUM, true, "Working"));
            p.setSize(320, p.getPreferredSize().height); layoutTree(p);
            List<java.awt.Rectangle> bounds = new ArrayList<>();
            for (String name : List.of("undo", "redo", "cancel", "refineA", "refineB", "strength", "smooth")) {
                Component control = find(p, name);
                assertTrue(control.isVisible(), name);
                Component current = control;
                while (current != p) {
                    Container parent = current.getParent();
                    assertTrue(parent.getBounds().width >= current.getX() + current.getWidth(), name + " width in " + parent);
                    assertTrue(parent.getBounds().height >= current.getY() + current.getHeight(), name + " height in " + parent);
                    current = parent;
                }
                java.awt.Rectangle rect = SwingUtilities.convertRectangle(control.getParent(), control.getBounds(), p);
                for (java.awt.Rectangle previous : bounds) assertFalse(rect.intersects(previous), name + " overlaps another control");
                bounds.add(rect);
            }
        });
    }
}
