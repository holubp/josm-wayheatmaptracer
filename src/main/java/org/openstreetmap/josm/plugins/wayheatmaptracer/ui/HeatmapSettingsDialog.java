package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JDialog;
import javax.swing.AbstractAction;
import javax.swing.KeyStroke;

import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.ImageryLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentSourceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoverySettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TracingSettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.StravaCookieParser;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.StravaCookieValues;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.tools.GBC;

/**
 * Modal settings editor for managed Strava access, sampling parameters, and preview/debug options.
 */
public final class HeatmapSettingsDialog {
    private static final String[] ACTIVITIES = {"all", "ride", "run", "water", "winter"};
    private static final String[] COLORS = {"hot", "blue", "bluered", "purple", "gray"};
    private static final FocusAdapter REVEAL_FOCUSED_CONTROL = new FocusAdapter() {
        @Override
        public void focusGained(FocusEvent event) {
            JComponent control = (JComponent) event.getComponent();
            control.scrollRectToVisible(new Rectangle(0, 0, control.getWidth(), control.getHeight()));
        }
    };

    private final JTextField keyPairId = new JTextField(36);
    private final JTextField policy = new JTextField(36);
    private final JTextField signature = new JTextField(36);
    private final JTextField session = new JTextField(36);
    private final JComboBox<String> activity = new JComboBox<>(ACTIVITIES);
    private final JComboBox<String> color = new JComboBox<>(COLORS);
    private final JComboBox<String> manualLayer = new JComboBox<>();
    private final JComboBox<AlignmentMode> alignmentMode = new JComboBox<>(AlignmentMode.values());
    private final JComboBox<TrackerMode> trackerMode = new JComboBox<>(new TrackerMode[]{TrackerMode.LEGACY_V02,TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC});
    private final JComboBox<AlignmentSourceMode> sourceMode = new JComboBox<>(AlignmentSourceMode.values());
    private final JComboBox<InferenceMode> inferenceMode = new JComboBox<>(InferenceMode.values());
    private final JComboBox<IntensitySamplingMode> intensitySamplingMode = new JComboBox<>(IntensitySamplingMode.values());
    private final JTextField regex = new JTextField(36);
    private final JCheckBox verbose = new JCheckBox(tr("Verbose logging"));
    private final JCheckBox debug = new JCheckBox(tr("Debug overlay"));
    private final JCheckBox multiColorDetection = new JCheckBox(tr("Run alternative detector mappings on current source"));
    private final JCheckBox aggregateAllColorSchemes = new JCheckBox(tr("Aggregate all managed color schemes into one intensity map"));
    private final JCheckBox showAggregateIntensityLayer = new JCheckBox(tr("Show aggregate intensity layer"));
    private final JCheckBox candidateRatingEnabled = new JCheckBox(tr("Enable preview candidate rating mode"));
    private final JCheckBox parallelWayAwareness = new JCheckBox(tr("Use nearby parallel ways as alignment context"));
    private final JCheckBox allowUndownloadedAlignment = new JCheckBox(tr("Allow aligning without downloaded OSM area"));
    private final JCheckBox adjustJunctionNodes = new JCheckBox(tr("Adjust junction and endpoint nodes"));
    private final JCheckBox widerDiscovery = new JCheckBox(tr("Allow one wider discovery attempt"));
    private final JTextField maximumDiscoveryRadiusMeters = new JTextField(8);
    private final JComboBox<JunctionPolicy> junctionPolicy = new JComboBox<>(JunctionPolicy.values());
    private final JCheckBox reconstructIncidentWays = new JCheckBox(tr("Reconstruct incident-way geometry"));
    private final JTextField halfWidth = new JTextField(8);
    private final JTextField step = new JTextField(8);
    private final JTextField inferenceZoom = new JTextField(8);
    private final JTextField validationZoom = new JTextField(8);
    private final JTextField searchHalfWidthMeters = new JTextField(8);
    private final JTextField sampleStepMeters = new JTextField(8);
    private final Window parent;
    private final boolean simplifyEnabled;
    private final double simplifyTolerancePx;
    private long cacheBuster;

    /**
     * Creates a settings dialog initialized from stored plugin preferences.
     *
     * @param parent parent window for modal prompts
     */
    public HeatmapSettingsDialog(Window parent) {
        this.parent = parent;
        ManagedHeatmapConfig config = PluginPreferences.load();
        keyPairId.setText(config.keyPairId());
        policy.setText(config.policy());
        signature.setText(config.signature());
        session.setText(config.sessionToken());
        activity.setSelectedItem(config.activity());
        color.setSelectedItem(config.color());
        regex.setText(config.layerRegex());
        alignmentMode.setSelectedItem(config.alignmentMode());
        inferenceMode.setSelectedItem(config.inferenceMode());
        intensitySamplingMode.setSelectedItem(config.intensitySamplingMode());
        verbose.setSelected(config.verbose());
        debug.setSelected(config.debug());
        multiColorDetection.setSelected(config.multiColorDetection());
        aggregateAllColorSchemes.setSelected(config.aggregateAllColorSchemes());
        showAggregateIntensityLayer.setSelected(config.showAggregateIntensityLayer());
        candidateRatingEnabled.setSelected(config.candidateRatingEnabled());
        parallelWayAwareness.setSelected(config.parallelWayAwareness());
        allowUndownloadedAlignment.setSelected(config.allowUndownloadedAlignment());
        adjustJunctionNodes.setSelected(config.adjustJunctionNodes());
        simplifyEnabled = config.simplifyEnabled();
        simplifyTolerancePx = config.simplifyTolerancePx();
        halfWidth.setText(Integer.toString(config.crossSectionHalfWidthPx()));
        step.setText(Integer.toString(config.crossSectionStepPx()));
        inferenceZoom.setText(Integer.toString(config.inferenceZoom()));
        validationZoom.setText(Integer.toString(config.validationZoom()));
        searchHalfWidthMeters.setText(Double.toString(config.searchHalfWidthMeters()));
        sampleStepMeters.setText(Double.toString(config.sampleStepMeters()));
        cacheBuster = config.cacheBuster();

        TracingSettings tracing = PluginPreferences.loadTracingSettings();
        trackerMode.setSelectedItem(tracing.engine());
        sourceMode.setSelectedItem(tracing.sourceMode());
        widerDiscovery.setSelected(tracing.recovery().widerDiscovery());
        maximumDiscoveryRadiusMeters.setText(Double.toString(
            tracing.recovery().maximumDiscoveryRadiusMeters()));
        junctionPolicy.setSelectedItem(tracing.recovery().junctionPolicy());
        reconstructIncidentWays.setSelected(tracing.recovery().reconstructIncidentWays());
        junctionPolicy.addActionListener(event -> updateRecoveryControlState());
        adjustJunctionNodes.addActionListener(event -> {
            if (adjustJunctionNodes.isSelected()
                && junctionPolicy.getSelectedItem() == JunctionPolicy.REATTACH) {
                junctionPolicy.setSelectedItem(JunctionPolicy.FIXED);
            }
            updateRecoveryControlState();
        });
        updateRecoveryControlState();


        manualLayer.addItem("");
        for (org.openstreetmap.josm.gui.layer.Layer layer : MainApplication.getLayerManager().getLayers()) {
            if (layer instanceof ImageryLayer imageryLayer) {
                manualLayer.addItem(imageryLayer.getName());
            }
        }
        manualLayer.setSelectedItem(config.manualLayerName());
    }

    /**
     * Displays the dialog and saves settings when the user confirms.
     *
     * @return {@code true} when settings were saved
     */
    public boolean showDialog() {
        int answer = JOptionPane.showConfirmDialog(
            parent,
            scrollableForm(),
            tr("WayHeatmapTracer Settings"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE
        );
        if (answer != JOptionPane.OK_OPTION) {
            return false;
        }

        saveSettings();
        return true;
    }

    private JScrollPane scrollableForm() {
        JPanel form = new JPanel(new GridBagLayout());
        JPanel panel = section(form, tr("Managed Strava layer and tiles"));
        JButton pasteCookies = new JButton(tr("Paste cookie header..."));
        pasteCookies.addActionListener(event -> showCookiePasteDialog());
        option(panel, pasteCookies);
        row(panel, tr("CloudFront-Key-Pair-Id"), keyPairId);
        row(panel, tr("CloudFront-Policy"), policy);
        row(panel, tr("CloudFront-Signature"), signature);
        row(panel, tr("_strava_idcf"), session);
        row(panel, tr("Strava activity"), activity);
        row(panel, tr("Strava color"), color);
        JButton clearManagedTileCache = new JButton(tr("Bypass managed tile cache..."));
        clearManagedTileCache.addActionListener(event -> bypassManagedTileCache());
        option(panel, clearManagedTileCache);
        option(panel, showAggregateIntensityLayer);
        note(panel, tr("The aggregate layer requires managed Strava access and is for display only."));

        panel = section(form, tr("Starting alignment"));
        row(panel, tr("Starting algorithm"), trackerMode);
        row(panel, tr("Alignment mode"), alignmentMode);
        note(panel, tr("Both alignment modes are available to Legacy, Corridor-aware A and experimental B. "
            + "Move Existing Nodes keeps the selected node sequence; Precise Shape can change it."));
        row(panel, tr("Alignment source (A and B)"), sourceMode);
        note(panel, tr("Legacy selects managed tiles when access is configured and uses a visible layer otherwise. "
            + "A and B can select a source explicitly. Automatic prefers managed tiles when access is configured."));
        note(panel, tr("Refinement keeps the original capture and sampling. Refine and Smoothen use the displayed result’s edit mode. "
            + "In Move Existing Nodes, use the A or B menu to Run in Precise Shape for one refinement. "
            + "These settings configure the next starting alignment."));

        panel = section(form, tr("Visible-layer selection and sampling"));
        row(panel, tr("Exact heatmap layer title"), manualLayer);
        row(panel, tr("Fallback layer regex"), regex);
        note(panel, tr("The visible managed layer takes priority, followed by an exact title and then the regex."));
        row(panel, tr("Cross-section half-width (px)"), halfWidth);
        row(panel, tr("Cross-section step (px)"), step);
        note(panel, tr("Legacy uses the pixel half-width and step. A and B use the larger of the pixel half-width "
            + "converted to ground metres and the Search half-width below. Their step still comes from pixels."));

        panel = section(form, tr("Managed sampling and modern visible width"));
        row(panel, tr("Search half-width (m)"), searchHalfWidthMeters);
        note(panel, tr("Sets the managed search width for all three algorithms and the minimum visible search "
            + "half-width for A and B."));
        row(panel, tr("Sample step (m, managed only)"), sampleStepMeters);
        row(panel, tr("Inference zoom (managed only)"), inferenceZoom);
        row(panel, tr("Validation zoom (managed only)"), validationZoom);
        row(panel, tr("Inference mode (Legacy managed tiles only)"), inferenceMode);

        panel = section(form, tr("Intensity and detectors"));
        row(panel, tr("Intensity source"), intensitySamplingMode);
        option(panel, multiColorDetection);
        option(panel, aggregateAllColorSchemes);
        note(panel, tr("Legacy uses the selected intensity source on either source. A and B on managed tiles "
            + "also support direct intensity. Alternative mappings require Color mapping. The aggregate detector "
            + "also requires managed tiles and all five palettes."));
        note(panel, tr("For visible A or B, select Color mapping and turn off both detector checkboxes."));

        panel = section(form, tr("Editing, junctions and recovery"));
        option(panel, allowUndownloadedAlignment);
        option(panel, adjustJunctionNodes);
        note(panel, tr("Adjust junction and endpoint nodes applies to Legacy and moves existing nodes. "
            + "A and B use the separate junction policy below."));
        row(panel, tr("Junction policy (A and B)"), junctionPolicy);
        option(panel, reconstructIncidentWays);
        note(panel, tr("Incident-way reconstruction requires the Reattach junction policy and an eligible junction."));

        JLabel cleanupSummary = new JLabel(GeometryCleanupSettingsDialog.summary(
            PluginPreferences.loadGeometryCleanup()));
        JButton geometryCleanup = new JButton(tr("Geometry cleanup..."));
        geometryCleanup.addActionListener(event -> {
            if (new GeometryCleanupSettingsDialog(parent).showDialog()) {
                cleanupSummary.setText(GeometryCleanupSettingsDialog.summary(
                    PluginPreferences.loadGeometryCleanup()));
            }
        });
        panel.add(geometryCleanup, GBC.std());
        geometryCleanup.addFocusListener(REVEAL_FOCUSED_CONTROL);
        panel.add(cleanupSummary, GBC.eol().fill(GBC.HORIZONTAL));
        note(panel, tr("Geometry cleanup applies to A with Precise Shape."));

        panel = section(form, tr("Saved compatibility options"));
        option(panel, widerDiscovery);
        row(panel, tr("Maximum discovery radius (m)"), maximumDiscoveryRadiusMeters);
        note(panel, tr("No wider discovery runs in ordinary Legacy, A or B alignment. "
            + "This setting is separate from a preview's explicit wider-search retry."));
        option(panel, parallelWayAwareness);
        note(panel, tr("Leave nearby-way context off for ordinary alignment. Legacy ignores it and A and B "
            + "reject it on both sources."));

        panel = section(form, tr("Diagnostics"));
        option(panel, verbose);
        option(panel, debug);
        option(panel, candidateRatingEnabled);
        note(panel, tr("Verbose logging is shared. Debug overlay and candidate rating are available in the Legacy preview."));

        JScrollPane scroll = new JScrollPane(form);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        Dimension preferred = scroll.getPreferredSize();
        Dimension screen;
        if (parent == null) {
            screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds().getSize();
        } else {
            GraphicsConfiguration device = parent.getGraphicsConfiguration();
            Rectangle bounds = device.getBounds();
            Insets insets = parent.getToolkit().getScreenInsets(device);
            screen = new Dimension(bounds.width - insets.left - insets.right,
                bounds.height - insets.top - insets.bottom);
        }
        int width = preferred.width + scroll.getVerticalScrollBar().getPreferredSize().width;
        scroll.setPreferredSize(new Dimension(Math.min(width, Math.max(1, screen.width - 70)),
            Math.min(preferred.height, Math.max(1, Math.min(630, screen.height - 130)))));
        return scroll;
    }

    private static JPanel section(JPanel form, String title) {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createTitledBorder(title));
        form.add(panel, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 0, 0, 5));
        return panel;
    }

    private static void row(JPanel panel, String text, JComponent control) {
        JLabel label = new JLabel(text);
        label.setLabelFor(control);
        panel.add(label, GBC.std().insets(0, 0, 8, 2));
        panel.add(control, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 0, 0, 2));
        control.addFocusListener(REVEAL_FOCUSED_CONTROL);
    }

    private static void option(JPanel panel, JComponent control) {
        panel.add(control, GBC.eol().anchor(GBC.WEST));
        control.addFocusListener(REVEAL_FOCUSED_CONTROL);
    }

    private static void note(JPanel panel, String text) {
        panel.add(new JLabel("<html><div style='width: 410px'>" + text + "</div></html>"),
            GBC.eol().anchor(GBC.WEST).insets(0, 2, 0, 6));
    }

    private void saveSettings() {
        PluginPreferences.save(new ManagedHeatmapConfig(
            keyPairId.getText().trim(),
            policy.getText().trim(),
            signature.getText().trim(),
            session.getText().trim(),
            activity.getSelectedItem() == null ? "all" : activity.getSelectedItem().toString(),
            color.getSelectedItem() == null ? "hot" : color.getSelectedItem().toString(),
            manualLayer.getSelectedItem() == null ? "" : manualLayer.getSelectedItem().toString(),
            regex.getText().trim(),
            (AlignmentMode) alignmentMode.getSelectedItem(),
            (TrackerMode)trackerMode.getSelectedItem(),
            verbose.isSelected(),
            debug.isSelected(),
            multiColorDetection.isSelected(),
            aggregateAllColorSchemes.isSelected(),
            showAggregateIntensityLayer.isSelected(),
            candidateRatingEnabled.isSelected(),
            parallelWayAwareness.isSelected(),
            allowUndownloadedAlignment.isSelected(),
            adjustJunctionNodes.isSelected(),
            simplifyEnabled,
            parseInt(halfWidth.getText(), 18),
            parseInt(step.getText(), 4),
            simplifyTolerancePx,
            (InferenceMode) inferenceMode.getSelectedItem(),
            parseInt(inferenceZoom.getText(), 15),
            parseInt(validationZoom.getText(), 13),
            parseDouble(searchHalfWidthMeters.getText(), PluginPreferences.DEFAULT_SEARCH_HALF_WIDTH_METERS),
            parseDouble(sampleStepMeters.getText(), 1.56),
            (IntensitySamplingMode) intensitySamplingMode.getSelectedItem(),
            cacheBuster
        ));

        double ordinaryRadius = parseDouble(searchHalfWidthMeters.getText(),
            PluginPreferences.DEFAULT_SEARCH_HALF_WIDTH_METERS);
        boolean enableWiderDiscovery = widerDiscovery.isSelected();
        JunctionPolicy selectedJunctionPolicy = (JunctionPolicy) junctionPolicy.getSelectedItem();
        if (selectedJunctionPolicy == null) {
            selectedJunctionPolicy = JunctionPolicy.FIXED;
        }
        PluginPreferences.saveTracingSettings(new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
            (TrackerMode)trackerMode.getSelectedItem(), new RecoverySettings(
                RecoverySettings.CURRENT_SCHEMA_VERSION, enableWiderDiscovery, ordinaryRadius,
                enableWiderDiscovery ? Math.max(ordinaryRadius, parseDouble(
                    maximumDiscoveryRadiusMeters.getText(),
                    RecoverySettings.DEFAULT_MAXIMUM_DISCOVERY_RADIUS_METERS)) : ordinaryRadius,
                selectedJunctionPolicy, selectedJunctionPolicy == JunctionPolicy.REATTACH
                    && reconstructIncidentWays.isSelected()), false,
            (AlignmentSourceMode) sourceMode.getSelectedItem()));
    }


    private void updateRecoveryControlState() {
        boolean reattach = junctionPolicy.getSelectedItem() == JunctionPolicy.REATTACH;
        reconstructIncidentWays.setEnabled(reattach);
        if (!reattach) {
            reconstructIncidentWays.setSelected(false);
        }
        adjustJunctionNodes.setEnabled(!reattach);
        if (reattach) {
            adjustJunctionNodes.setSelected(false);
        }
    }

    private void bypassManagedTileCache() {
        int answer = JOptionPane.showConfirmDialog(
            parent,
            tr("The managed Strava layer URL will be refreshed so JOSM does not reuse cached heatmap tiles. Use this after expired cookies caused low-resolution or placeholder tiles to be cached."),
            tr("WayHeatmapTracer"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.WARNING_MESSAGE
        );
        if (answer == JOptionPane.OK_OPTION) {
            cacheBuster = PluginPreferences.nextManagedTileGeneration(cacheBuster);
            JOptionPane.showMessageDialog(parent, tr("Tile cache bypass will be applied when you press OK."), tr("WayHeatmapTracer"), JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private void showCookiePasteDialog() {
        JTextArea pasted = new JTextArea(6, 54);
        pasted.setLineWrap(true);
        pasted.setWrapStyleWord(true);
        JOptionPane pane = cookiePastePane(pasted);
        JDialog dialog = pane.createDialog(parent, tr("Paste Strava Cookie Header"));
        dialog.setVisible(true);
        dialog.dispose();
        if (!Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue())) {
            return;
        }

        try {
            StravaCookieValues values = StravaCookieParser.parse(pasted.getText());
            keyPairId.setText(values.keyPairId());
            policy.setText(values.policy());
            signature.setText(values.signature());
            session.setText(values.sessionToken());
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(parent, ex.getMessage(), tr("WayHeatmapTracer"), JOptionPane.ERROR_MESSAGE);
        }
    }

    static JOptionPane cookiePastePane(JTextArea pasted) {
        JOptionPane pane = new JOptionPane(new JScrollPane(pasted), JOptionPane.PLAIN_MESSAGE,
                JOptionPane.OK_CANCEL_OPTION) {
            @Override public void selectInitialValue() {
                pasted.requestFocusInWindow();
            }
        };
        pasted.getInputMap().put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), "accept-cookie");
        pasted.getActionMap().put("accept-cookie", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) {
                pane.setValue(JOptionPane.OK_OPTION);
            }
        });
        return pane;
    }

    private int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private double parseDouble(String value, double fallback) {
        try {
            return Double.parseDouble(value.trim());
        } catch (RuntimeException ex) {
            return fallback;
        }
    }
}
