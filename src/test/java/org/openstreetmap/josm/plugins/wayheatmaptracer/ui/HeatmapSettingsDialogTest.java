package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.lang.reflect.Field;
import java.beans.PropertyChangeListener;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentSourceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

/** Exercises real focus and keyboard events using synthetic access values in an isolated Swing process. */
class HeatmapSettingsDialogTest {
    @Test
    void settingsRetainExactlyThreeStartingAlgorithms() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());
        HeatmapSettingsDialog dialog = new HeatmapSettingsDialog(null);
        java.util.List<Object> engines=new java.util.ArrayList<>();
        for (Field field : HeatmapSettingsDialog.class.getDeclaredFields()) {
            field.setAccessible(true);
            if (field.get(dialog) instanceof JComboBox<?> combo) {
                for (int index = 0; index < combo.getItemCount(); index++) {
                    if(combo.getItemAt(index) instanceof org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode)engines.add(combo.getItemAt(index));
                }
            }
        }
        assertEquals(java.util.List.of(org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode.LEGACY_V02,org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode.CORRIDOR_AWARE,org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode.PROBABILISTIC),engines);
    }
    @Test
    void enterAcceptsTheCookiePaneWhileTheTextAreaKeepsItsStandardPasteAction() throws Exception {
        var method = HeatmapSettingsDialog.class.getDeclaredMethod("cookiePastePane", JTextArea.class);
        method.setAccessible(true);
        JTextArea area = new JTextArea(); area.setText("synthetic cookie");
        JOptionPane pane = (JOptionPane) method.invoke(null, area);
        Object enter = area.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
        area.getActionMap().get(enter).actionPerformed(new java.awt.event.ActionEvent(area, 0, "enter"));
        assertEquals(JOptionPane.OK_OPTION, pane.getValue());
        assertEquals("synthetic cookie", area.getText(), "Enter accepts instead of modifying secret input");
        Object paste = area.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_V, KeyEvent.CTRL_DOWN_MASK));
        assertTrue(area.getActionMap().get(paste) instanceof javax.swing.text.DefaultEditorKit.PasteAction);
        assertEquals(JOptionPane.OK_CANCEL_OPTION, pane.getOptionType());
    }

    @Test
    void productionDialogExplainsSourceAndEngineApplicabilityAndSavesInactiveValues() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "A display is required for the production dialog");
        Config.setPreferencesInstance(new MemoryPreferences());
        var save = new FutureTask<>(() -> new HeatmapSettingsDialog(null).showDialog());
        SwingUtilities.invokeLater(save);
        JDialog dialog = awaitSettingsDialog();
        try {
            SwingUtilities.invokeAndWait(() -> {
                assertNotNull(find(dialog, JScrollPane.class,
                    scroll -> scroll.getVerticalScrollBar().isVisible()),
                    "The long form must scroll independently of the OK and Cancel buttons");
                for (String text : new String[]{"Legacy selects managed tiles when",
                    "A and B use the larger", "pixel half-width",
                    "Legacy managed tiles only", "A with Precise Shape",
                    "Refinement keeps the original capture and sampling",
                    "Run in Precise Shape", "No wider discovery runs",
                    "Both alignment modes"}) {
                    assertNotNull(find(dialog, JLabel.class, label -> label.getText().contains(text)), text);
                }
                var algorithm = assertInstanceOf(JComboBox.class, control(dialog, "Starting algorithm"));
                algorithm.setSelectedItem(TrackerMode.PROBABILISTIC);
                var source = assertInstanceOf(JComboBox.class, control(dialog, "Alignment source"));
                source.setSelectedItem(AlignmentSourceMode.VISIBLE_LAYER);
                assertInstanceOf(JTextField.class, control(dialog, "Cross-section half-width")).setText("21");
                assertInstanceOf(JTextField.class, control(dialog, "Search half-width")).setText("17.5");
                assertInstanceOf(JTextField.class, control(dialog, "Inference zoom")).setText("14");
                JOptionPane pane = find(dialog, JOptionPane.class, candidate -> true);
                assertNotNull(pane);
                pane.setValue(JOptionPane.OK_OPTION);
            });
            assertTrue(save.get(5, TimeUnit.SECONDS));
            assertEquals(TrackerMode.PROBABILISTIC, PluginPreferences.loadTracingSettings().engine());
            assertEquals(AlignmentSourceMode.VISIBLE_LAYER, PluginPreferences.loadTracingSettings().sourceMode());
            assertEquals(21, PluginPreferences.load().crossSectionHalfWidthPx());
            assertEquals(17.5, PluginPreferences.load().searchHalfWidthMeters());
            assertEquals(17.5, PluginPreferences.loadTracingSettings().recovery().ordinaryRadiusMeters());
            assertEquals(14, PluginPreferences.load().inferenceZoom());
        } finally {
            SwingUtilities.invokeAndWait(dialog::dispose);
        }
    }

    @Test
    void shortDialogKeepsActionButtonsVisibleAndTabRevealsTheFocusedControl() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "A display is required for keyboard focus");
        Config.setPreferencesInstance(new MemoryPreferences());
        SwingUtilities.invokeLater(() -> new HeatmapSettingsDialog(null).showDialog());
        JDialog dialog = awaitSettingsDialog();
        try {
            var controls = new FutureTask<>(() -> {
                dialog.setSize(dialog.getWidth(), 325);
                dialog.validate();
                JScrollPane scroll = find(dialog, JScrollPane.class, candidate -> true);
                assertNotNull(scroll);
                assertTrue(scroll.getViewport().getHeight() < 325);
                Container form = assertInstanceOf(Container.class, scroll.getViewport().getView());
                JButton pasteCookies = find(dialog, JButton.class, button -> "Paste cookie header...".equals(button.getText()));
                assertNotNull(pasteCookies);
                assertTrue(SwingUtilities.isDescendingFrom(pasteCookies, form.getComponent(0)),
                    "Cookie access belongs in the first settings section");
                assertTrue(visibleInsideViewport(pasteCookies, scroll),
                    "Pasting cookies should be available without scrolling");
                for (String action : new String[]{"OptionPane.okButtonText", "OptionPane.cancelButtonText"}) {
                    JButton button = find(dialog, JButton.class,
                        candidate -> candidate.getText().equals(UIManager.getString(action)));
                    assertNotNull(button, action);
                    Rectangle location = SwingUtilities.convertRectangle(button.getParent(),
                        button.getBounds(), dialog.getContentPane());
                    assertTrue(new Rectangle(dialog.getContentPane().getSize()).contains(location), action);
                    assertTrue(!SwingUtilities.isDescendingFrom(button, scroll), action);
                }
                JCheckBox debug = find(dialog, JCheckBox.class, box -> "Debug overlay".equals(box.getText()));
                JCheckBox rating = find(dialog, JCheckBox.class, box -> box.getText().contains("candidate rating"));
                assertNotNull(debug);
                assertNotNull(rating);
                var viewport = scroll.getViewport();
                Rectangle debugInForm = SwingUtilities.convertRectangle(debug.getParent(), debug.getBounds(),
                    viewport.getView());
                scroll.getVerticalScrollBar().setValue(debugInForm.y + debugInForm.height - viewport.getHeight());
                assertTrue(visibleInsideViewport(debug, scroll), "Starting keyboard control is visible");
                assertTrue(!visibleInsideViewport(rating, scroll), "Next keyboard control is below the fold");
                return new ShortViewport(scroll, debug, rating);
            });
            SwingUtilities.invokeAndWait(controls);
            ShortViewport viewport = controls.get();
            Robot robot = new Robot();
            CookieKeyboardProcess.click(robot, viewport.debug());
            SwingUtilities.invokeAndWait(() -> assertTrue(viewport.debug().isFocusOwner(),
                "Debug overlay has keyboard focus before Tab"));
            CookieKeyboardProcess.press(robot, KeyEvent.VK_TAB);
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(viewport.rating().isFocusOwner(), "Tab advances keyboard focus");
                assertTrue(visibleInsideViewport(viewport.rating(), viewport.scroll()),
                    "The newly focused control scrolls into view");
            });
        } finally {
            SwingUtilities.invokeAndWait(dialog::dispose);
        }
    }

    private record ShortViewport(JScrollPane scroll, JCheckBox debug, JCheckBox rating) { }

    private static boolean visibleInsideViewport(Component component, JScrollPane scroll) {
        var viewport = scroll.getViewport();
        Rectangle location = SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), viewport);
        return new Rectangle(viewport.getSize()).contains(location);
    }

    private static Component control(JDialog dialog, String text) {
        JLabel label = find(dialog, JLabel.class, candidate -> candidate.getText().startsWith(text));
        assertNotNull(label, text);
        return label.getLabelFor();
    }

    private static JDialog awaitSettingsDialog() throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            var search = new FutureTask<>(() -> {
                for (Window window : Window.getWindows()) {
                    if (window instanceof JDialog dialog && dialog.isShowing()
                            && "WayHeatmapTracer Settings".equals(dialog.getTitle())) {
                        return dialog;
                    }
                }
                return null;
            });
            SwingUtilities.invokeAndWait(search);
            JDialog dialog = search.get();
            if (dialog != null) {
                return dialog;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Production settings dialog did not open");
    }

    private static <T extends Component> T find(Component component, Class<T> type, Predicate<T> matches) {
        if (type.isInstance(component) && matches.test(type.cast(component))) {
            return type.cast(component);
        }
        if (component instanceof Container parent) {
            for (Component child : parent.getComponents()) {
                T found = find(child, type, matches);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    public static final class CookieKeyboardProcess {
        private static java.awt.datatransfer.Transferable previousClipboard;
        private static boolean clipboardChanged;

        public static void main(String[] args) {
            try {
                Config.setPreferencesInstance(new MemoryPreferences());
                JFrame owner = new JFrame("Synthetic settings owner");
                SwingUtilities.invokeAndWait(() -> {
                    owner.setSize(400, 200);
                    owner.setLocation(100, 100);
                    owner.setVisible(true);
                });
                var settings = new HeatmapSettingsDialog(owner);
                Robot robot = new Robot(); robot.setAutoDelay(0);
                String synthetic = "CloudFront-Key-Pair-Id=test-key; CloudFront-Policy=test-policy; "
                        + "CloudFront-Signature=test-signature; _strava_idcf=test-session";
                previousClipboard = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null);
                clipboardChanged = true;
                java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                        new java.awt.datatransfer.StringSelection(synthetic), null);
                KeyboardFocusManager focusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
                CountDownLatch pasteFieldFocused = new CountDownLatch(1);
                PropertyChangeListener focusListener = event -> {
                    if (event.getNewValue() instanceof JTextArea) pasteFieldFocused.countDown();
                };
                focusManager.addPropertyChangeListener("focusOwner", focusListener);
                SwingUtilities.invokeLater(settings::showDialog);
                clickAndPasteImmediately(robot, awaitPasteButton());
                robot.waitForIdle();
                JTextArea area = awaitArea();
                Window cookieDialog = SwingUtilities.getWindowAncestor(area);
                JOptionPane cookiePane = findOptionPane(area);
                if (cookieDialog.getFocusTraversalPolicy().getInitialComponent(cookieDialog) != area)
                    throw new AssertionError("cookie text area is not the dialog's initial focus component");
                if (focusManager.getFocusOwner() == area) pasteFieldFocused.countDown();
                if (!pasteFieldFocused.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("cookie text area did not receive opening focus");
                focusManager.removePropertyChangeListener("focusOwner", focusListener);
                SwingUtilities.invokeAndWait(cookiePane::selectInitialValue);
                robot.waitForIdle();
                if (focusManager.getFocusOwner() != area)
                    throw new AssertionError("JOptionPane initial-value selection stole paste-field focus");
                if (!synthetic.equals(area.getText())) throw new AssertionError("Ctrl+V did not paste into cookie text area");
                press(robot, KeyEvent.VK_ENTER);
                Thread.sleep(350);
                if (area.isShowing()) throw new AssertionError("Enter did not accept cookie dialog");
                Field field = HeatmapSettingsDialog.class.getDeclaredField("keyPairId"); field.setAccessible(true);
                if (!"test-key".equals(((JTextField) field.get(settings)).getText()))
                    throw new AssertionError("accepted cookie was not parsed");
                CountDownLatch cancelledFieldFocused = new CountDownLatch(1);
                PropertyChangeListener cancelledFocusListener = event -> {
                    if (event.getNewValue() instanceof JTextArea) cancelledFieldFocused.countDown();
                };
                focusManager.addPropertyChangeListener("focusOwner", cancelledFocusListener);
                click(robot, awaitPasteButton());
                JTextArea cancelled = awaitArea();
                if (focusManager.getFocusOwner() == cancelled) cancelledFieldFocused.countDown();
                if (!cancelledFieldFocused.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("second cookie text area did not receive opening focus");
                focusManager.removePropertyChangeListener("focusOwner", cancelledFocusListener);
                SwingUtilities.invokeAndWait(() -> cancelled.setText("invalid synthetic replacement"));
                press(robot, KeyEvent.VK_ESCAPE); Thread.sleep(250);
                if (cancelled.isShowing()) throw new AssertionError("Escape did not cancel cookie dialog");
                if (!"test-key".equals(((JTextField) field.get(settings)).getText()))
                    throw new AssertionError("cancel changed accepted access values");
                verifyWorkerFailureRemainsModeless();
                restoreClipboard();
                owner.dispose();
                System.exit(0);
            } catch (Throwable failure) {
                System.err.println(failure.getClass().getSimpleName() + ": " + failure.getMessage());
                restoreClipboard();
                System.exit(1);
            }
        }

        private static void restoreClipboard() {
            if (clipboardChanged) {
                java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(previousClipboard == null
                        ? new java.awt.datatransfer.StringSelection("") : previousClipboard, null);
            }
        }

        private static void verifyWorkerFailureRemainsModeless() throws Exception {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    javax.swing.JFrame owner = new javax.swing.JFrame("Synthetic ordinary UI");
                    javax.swing.JButton other = new javax.swing.JButton("Other UI");
                    java.util.concurrent.atomic.AtomicInteger clicks = new java.util.concurrent.atomic.AtomicInteger();
                    other.addActionListener(event -> clicks.incrementAndGet()); owner.add(other); owner.pack(); owner.setVisible(true);
                    var factory = org.openstreetmap.josm.plugins.wayheatmaptracer.actions.AlignWayAction.class
                            .getDeclaredMethod("createWorkerFailureDialog", Window.class, String.class);
                    factory.setAccessible(true);
                    JDialog failure = (JDialog) factory.invoke(null, owner, "Synthetic worker failed safely");
                    failure.setVisible(true);
                    if (failure.isModal() || !owner.isEnabled()) throw new AssertionError("worker failure blocks other UI");
                    other.doClick();
                    if (clicks.get() != 1) throw new AssertionError("ordinary UI no longer responds");
                    failure.dispose(); owner.dispose();
                } catch (ReflectiveOperationException failure) {
                    throw new RuntimeException(failure);
                }
            });
        }

        private static void press(Robot robot, int... keys) {
            for (int key : keys) robot.keyPress(key);
            for (int i = keys.length - 1; i >= 0; i--) robot.keyRelease(keys[i]);
            robot.waitForIdle();
        }

        private static JTextArea awaitArea() throws Exception {
            for (int attempt = 0; attempt < 40; attempt++) {
                final JTextArea[] area = {null};
                SwingUtilities.invokeAndWait(() -> {
                    for (Window window : Window.getWindows()) if (window instanceof JDialog && window.isShowing()) {
                        area[0] = findArea(window); if (area[0] != null) break;
                    }
                });
                if (area[0] != null) return area[0];
                Thread.sleep(100);
            }
            throw new AssertionError("cookie dialog did not open");
        }

        private static JButton awaitPasteButton() throws Exception {
            for (int attempt = 0; attempt < 40; attempt++) {
                final JButton[] button = {null};
                SwingUtilities.invokeAndWait(() -> {
                    for (Window window : Window.getWindows()) if (window.isShowing()) {
                        button[0] = findPasteButton(window); if (button[0] != null) break;
                    }
                });
                if (button[0] != null) return button[0];
                Thread.sleep(100);
            }
            throw new AssertionError("settings dialog Paste button did not open");
        }

        private static void click(Robot robot, Component control) {
            java.awt.Point point = control.getLocationOnScreen();
            robot.mouseMove(point.x + control.getWidth() / 2, point.y + control.getHeight() / 2);
            robot.mousePress(KeyEvent.BUTTON1_DOWN_MASK);
            robot.mouseRelease(KeyEvent.BUTTON1_DOWN_MASK);
            robot.waitForIdle();
        }

        private static void clickAndPasteImmediately(Robot robot, JButton button) {
            java.awt.Point point = button.getLocationOnScreen();
            robot.mouseMove(point.x + button.getWidth() / 2, point.y + button.getHeight() / 2);
            robot.mousePress(KeyEvent.BUTTON1_DOWN_MASK);
            robot.mouseRelease(KeyEvent.BUTTON1_DOWN_MASK);
            robot.keyPress(KeyEvent.VK_CONTROL);
            robot.keyPress(KeyEvent.VK_V);
            robot.keyRelease(KeyEvent.VK_V);
            robot.keyRelease(KeyEvent.VK_CONTROL);
        }

        private static JButton findPasteButton(Component component) {
            if (component instanceof JButton button && button.getText().contains("Paste cookie header")) return button;
            if (component instanceof Container parent) for (Component child : parent.getComponents()) {
                JButton found = findPasteButton(child); if (found != null) return found;
            }
            return null;
        }

        private static JOptionPane findOptionPane(Component component) {
            for (Component current = component; current != null; current = current.getParent()) {
                if (current instanceof JOptionPane pane) return pane;
            }
            throw new AssertionError("cookie JOptionPane was not found in component ancestry");
        }

        private static JTextArea findArea(Component component) {
            if (component instanceof JTextArea area) return area;
            if (component instanceof Container parent) for (Component child : parent.getComponents()) {
                JTextArea found = findArea(child); if (found != null) return found;
            }
            return null;
        }
    }
}
