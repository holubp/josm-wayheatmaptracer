package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

class ReviewSourceCapabilitiesTest {
    @Test void unknownSourceDoesNotGrantAnyCapabilityAndInjectionIsExplicit() {
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("strava", "heatmap", "all"),
            new ManagedTileGeneration(1), "hot", 15);
        var unknown = ReviewSourceCapabilities.resolve(source);
        assertFalse(unknown.localAnalysis().allowed());
        assertFalse(unknown.retention().allowed());
        assertFalse(unknown.backgroundAcquisition().allowed());
        assertFalse(unknown.localAnalysis().reason().isBlank());
        assertFalse(unknown.retention().reason().isBlank());
        assertFalse(unknown.backgroundAcquisition().reason().isBlank());
        ReviewSourceCapabilities.Resolver synthetic = s -> new ReviewSourceCapabilities(
            ReviewSourceCapabilities.Permission.allow(), ReviewSourceCapabilities.Permission.deny("test"),
            ReviewSourceCapabilities.Permission.deny("test"));
        assertTrue(synthetic.resolve(source).localAnalysis().allowed());
        assertFalse(synthetic.resolve(source).retention().allowed());
    }

    @Test void managedStravaPurposeAcknowledgementDoesNotAuthorizePreparation() {
        var old = Config.getPref();
        Config.setPreferencesInstance(new MemoryPreferences());
        try {
            var source = new ReviewScanInput.ScanSource(
                new ReviewScanInput.FeatureScope("strava", "global-heatmap", "all"),
                new ManagedTileGeneration(1), "hot", 15);
            PluginPreferences.acknowledgeStravaOsmEditingPurpose();
            assertTrue(PluginPreferences.hasAcknowledgedStravaOsmEditingPurpose());
            assertFalse(ReviewSourceCapabilities.resolve(source).backgroundAcquisition().allowed());
            var displayed = ReviewSourceCapabilities.displayedManagedImagery();
            assertTrue(displayed.localAnalysis().allowed());
            assertFalse(displayed.backgroundAcquisition().allowed());
            assertFalse(displayed.retention().allowed());
        } finally {
            if (old != null) {
                Config.setPreferencesInstance(old);
            }
        }
    }
}
