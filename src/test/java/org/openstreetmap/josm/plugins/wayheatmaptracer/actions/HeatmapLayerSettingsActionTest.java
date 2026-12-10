package org.openstreetmap.josm.plugins.wayheatmaptracer.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.awt.Point;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileRuntime;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.SelectedSourceProbeResult;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileCachePolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;

class HeatmapLayerSettingsActionTest {
    private static final String ACKNOWLEDGEMENT = "wayheatmaptracer.strava.osmEditingPurposeAcknowledged";

    @Test
    void settingsWithoutCredentialsRefreshWithoutPromptingOrProbing() {
        Config.setPreferencesInstance(new MemoryPreferences());
        RecordingSettingsHost host = new RecordingSettingsHost(false);
        HeatmapLayerSettingsAction.runSavedSettings(true, PluginPreferences.load(), host);
        assertEquals(List.of("runtime", "refresh"), host.calls);
        assertFalse(Config.getPref().getBoolean(ACKNOWLEDGEMENT, false));
    }

    @Test
    void firstManagedSettingsAcceptanceRecordsPurposeThenResumesExactlyOnce() {
        Config.setPreferencesInstance(new MemoryPreferences());
        saveSyntheticAccessValues();
        RecordingSettingsHost host = new RecordingSettingsHost(false);
        HeatmapLayerSettingsAction.runSavedSettings(true, PluginPreferences.load(), host);
        assertEquals(List.of("purpose", "acknowledged", "runtime", "refresh", "probe"), host.calls);
        assertTrue(Config.getPref().getBoolean(ACKNOWLEDGEMENT, false));
        assertEquals("I’m using the Strava Global Heatmap to review or edit OpenStreetMap. "
            + "I’ll check each suggestion before changing the map.", host.prompt);
    }

    @Test
    void decliningManagedPurposeLeavesActivationPendingAndAllowsRetry() {
        Config.setPreferencesInstance(new MemoryPreferences());
        saveSyntheticAccessValues();
        RecordingSettingsHost cancelled = new RecordingSettingsHost(false);
        cancelled.continues = false;
        HeatmapLayerSettingsAction.runSavedSettings(true, PluginPreferences.load(), cancelled);
        assertEquals(List.of("purpose"), cancelled.calls);
        assertFalse(Config.getPref().getBoolean(ACKNOWLEDGEMENT, false));
        RecordingSettingsHost retry = new RecordingSettingsHost(false);
        HeatmapLayerSettingsAction.runSavedSettings(true, PluginPreferences.load(), retry);
        assertEquals(List.of("purpose", "acknowledged", "runtime", "refresh", "probe"), retry.calls);
    }

    @Test
    void startupWithOldCredentialsWaitsForDeliberateUseAndRestartKeepsAcknowledgement() {
        Config.setPreferencesInstance(new MemoryPreferences());
        saveSyntheticAccessValues();
        try {
            var runtime = ManagedTileRuntime.initialize(PluginPreferences.load());
            assertFalse(Config.getPref().getBoolean(ACKNOWLEDGEMENT, false));
            var before = runtime.stats();
            RecordingSettingsHost dismissed = new RecordingSettingsHost(false);
            HeatmapLayerSettingsAction.runSavedSettings(false, PluginPreferences.load(), dismissed);
            assertEquals(List.of(), dismissed.calls);
            assertEquals(before, runtime.stats());
            RecordingSettingsHost first = new RecordingSettingsHost(false);
            HeatmapLayerSettingsAction.runSavedSettings(true, PluginPreferences.load(), first);
            assertEquals(List.of("purpose", "acknowledged", "runtime", "refresh", "probe"), first.calls);
            ManagedTileRuntime.close();
            ManagedTileRuntime.initialize(PluginPreferences.load());
            RecordingSettingsHost returning = new RecordingSettingsHost(false);
            HeatmapLayerSettingsAction.runSavedSettings(true, PluginPreferences.load(), returning);
            assertEquals(List.of("acknowledged", "runtime", "refresh", "probe"), returning.calls);
        } finally {
            ManagedTileRuntime.close();
        }
    }

    private static void saveSyntheticAccessValues() {
        Config.getPref().put("wayheatmaptracer.keyPairId", "synthetic-key");
        Config.getPref().put("wayheatmaptracer.policy", "synthetic-policy");
        Config.getPref().put("wayheatmaptracer.signature", "synthetic-signature");
        Config.getPref().put("wayheatmaptracer.session", "synthetic-session");
    }

    @Test
    void cancelDoesNothingAndRefreshFailureRemainsVisibleWithoutStartingProbe() {
        Config.setPreferencesInstance(new MemoryPreferences());
        RecordingSettingsHost cancelled = new RecordingSettingsHost(false);
        HeatmapLayerSettingsAction.runSavedSettings(false, PluginPreferences.load(), cancelled);
        assertEquals(List.of(), cancelled.calls);
        RecordingSettingsHost failed = new RecordingSettingsHost(true);
        HeatmapLayerSettingsAction.runSavedSettings(true, PluginPreferences.load(), failed);
        assertEquals(List.of("runtime", "refresh", "failure"), failed.calls);
    }

    private static final class RecordingSettingsHost implements HeatmapLayerSettingsAction.SettingsHost {
        final List<String> calls = new ArrayList<>();
        final boolean fail;
        boolean continues = true;
        String prompt;
        RecordingSettingsHost(boolean fail) { this.fail = fail; }
        public boolean confirmOsmEditingPurpose(String message) {
            calls.add("purpose");
            prompt = message;
            return continues;
        }
        public void updateRuntime(ManagedHeatmapConfig config) {
            if (Config.getPref().getBoolean(ACKNOWLEDGEMENT, false)) { calls.add("acknowledged"); }
            calls.add("runtime");
        }
        public void refresh(ManagedHeatmapConfig config) {
            calls.add("refresh");
            if (fail) { throw new IllegalStateException("synthetic-refresh-failure"); }
        }
        public void probe(ManagedHeatmapConfig config) { calls.add("probe"); }
        public void failure() { calls.add("failure"); }
    }

    @Test
    void createsDeterministicCenterAndInsetCornerStencil() {
        assertEquals(List.of(
            new Point(500, 400),
            new Point(250, 200),
            new Point(749, 200),
            new Point(250, 599),
            new Point(749, 599)
        ), HeatmapLayerSettingsAction.probeStencilPixels(1000, 800));
        assertEquals(5, HeatmapLayerSettingsAction.probeStencilPixels(1000, 800).size());
        assertEquals(TileCachePolicy.BYPASS_READ_ALLOW_WRITE, HeatmapLayerSettingsAction.settingsProbePolicy());
    }

    @Test
    void dispatchesProbePresentationOnSwingEventDispatchThread() throws Exception {
        CountDownLatch presented = new CountDownLatch(1);
        AtomicBoolean onEdt = new AtomicBoolean();
        SelectedSourceProbeResult result = new SelectedSourceProbeResult(
            TileFetchStatus.NO_TILE, false, "spatial result", null);

        HeatmapLayerSettingsAction.dispatchProbeResult(result, null, (value, error) -> {
            onEdt.set(SwingUtilities.isEventDispatchThread());
            presented.countDown();
        });

        assertTrue(presented.await(2, TimeUnit.SECONDS));
        assertTrue(onEdt.get());
    }

    @Test
    void suppressesSuccessfulProbeAndKeepsFailuresModal() {
        SelectedSourceProbeResult success = new SelectedSourceProbeResult(
            TileFetchStatus.SUCCESS_NETWORK, true, "fresh network success", null);
        SelectedSourceProbeResult failure = new SelectedSourceProbeResult(
            TileFetchStatus.AUTH_FAILURE, false, "authentication failed", null);

        HeatmapLayerSettingsAction.ProbePresentation successPresentation =
            HeatmapLayerSettingsAction.probePresentation(success, null);
        HeatmapLayerSettingsAction.ProbePresentation failurePresentation =
            HeatmapLayerSettingsAction.probePresentation(failure, null);
        HeatmapLayerSettingsAction.ProbePresentation exceptionPresentation =
            HeatmapLayerSettingsAction.probePresentation(null, new IllegalStateException("failed"));

        assertEquals(HeatmapLayerSettingsAction.ProbePresentationKind.NONE, successPresentation.kind());
        assertEquals("fresh network success", successPresentation.message());
        assertEquals(HeatmapLayerSettingsAction.ProbePresentationKind.MODAL_WARNING,
            failurePresentation.kind());
        assertEquals("authentication failed", failurePresentation.message());
        assertEquals(HeatmapLayerSettingsAction.ProbePresentationKind.MODAL_WARNING,
            exceptionPresentation.kind());
    }
}
