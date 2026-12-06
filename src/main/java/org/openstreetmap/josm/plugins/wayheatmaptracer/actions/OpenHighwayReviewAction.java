package org.openstreetmap.josm.plugins.wayheatmaptracer.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;
import java.util.Objects;

import org.openstreetmap.josm.actions.JosmAction;

/** Opens the map frame's review panel without requesting imagery or starting a scan. */
public final class OpenHighwayReviewAction extends JosmAction {
    private final Runnable openPanel;

    public OpenHighwayReviewAction(Runnable openPanel) {
        super(tr("Missing Highway Review"), null, tr("Open the missing highway review panel"), null, false);
        this.openPanel = Objects.requireNonNull(openPanel);
    }

    @Override public void actionPerformed(ActionEvent event) {
        openPanel.run();
    }
}
