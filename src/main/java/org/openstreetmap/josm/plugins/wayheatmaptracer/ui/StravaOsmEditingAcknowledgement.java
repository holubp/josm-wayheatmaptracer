package org.openstreetmap.josm.plugins.wayheatmaptracer.ui;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.Component;
import java.util.function.Predicate;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;

/** Prompts on deliberate use of plugin-managed Strava imagery until the mapper acknowledges its purpose. */
public final class StravaOsmEditingAcknowledgement {
    private StravaOsmEditingAcknowledgement() {
    }

    /** Shows the first-use prompt when needed. Closing the dialog has the same effect as Cancel. */
    public static boolean confirm(Component parent) {
        return confirm(message -> showPrompt(parent, message));
    }

    /** Checks the stored purpose, or records it only after the supplied prompt returns Continue. */
    public static boolean confirm(Predicate<String> prompt) {
        if (PluginPreferences.hasAcknowledgedStravaOsmEditingPurpose()) {
            return true;
        }
        if (!prompt.test(tr("I’m using the Strava Global Heatmap to review or edit OpenStreetMap. "
                + "I’ll check each suggestion before changing the map."))) {
            return false;
        }
        PluginPreferences.acknowledgeStravaOsmEditingPurpose();
        return PluginPreferences.hasAcknowledgedStravaOsmEditingPurpose();
    }

    /** Displays the acknowledgement with Cancel initially selected. */
    public static boolean showPrompt(Component parent, String message) {
        Object[] options = {tr("Continue"), tr("Cancel")};
        return JOptionPane.showOptionDialog(parent, message, tr("WayHeatmapTracer"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[1]) == 0;
    }
}
