package org.openstreetmap.josm.plugins.wayheatmaptracer.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupChoice;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupPreset;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentSourceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ModernAlignmentInvocation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TracingSettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

class PluginPreferencesTest {
    private static final String PREFIX = "wayheatmaptracer.";

    @BeforeEach
    void resetPreferences() {
        Config.setPreferencesInstance(new MemoryPreferences());
    }

    @Test
    void missingOrInvalidReviewDistancesUseIndependentMetreDefaults() {
        assertEquals(new ReviewScanOptions(10.0, 7.0, ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS), PluginPreferences.loadReviewOptions());
        Config.getPref().putDouble(PREFIX + "review.minimumOutsideLengthMetres", Double.NaN);
        Config.getPref().putDouble(PREFIX + "review.highwayToleranceMetres", -1);

        assertEquals(new ReviewScanOptions(10.0, 7.0, ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS), PluginPreferences.loadReviewOptions());
    }

    @Test
    void reviewSensitivityRoundTripsAndInvalidValuesFallBackIndependently() {
        var faint = new ReviewScanOptions(15, 8, ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS);
        PluginPreferences.saveReviewOptions(faint);
        assertEquals(faint, PluginPreferences.loadReviewOptions());
        assertTrue(PluginPreferences.isReviewContextPreference(PREFIX + "review.traceSensitivity"));

        Config.getPref().put(PREFIX + "review.traceSensitivity", "UNKNOWN");
        assertEquals(new ReviewScanOptions(15, 8, ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS), PluginPreferences.loadReviewOptions());
        PluginPreferences.saveReviewOptions(new ReviewScanOptions(25, 7));
        assertEquals(new ReviewScanOptions(25, 7), PluginPreferences.loadReviewOptions());
    }

    @Test
    void reviewDistancesRoundTripWithoutChangingTracingPreferences() {
        var before = PluginPreferences.loadTracingSettings();
        var options = new ReviewScanOptions(42.5, 9.25);
        PluginPreferences.saveReviewOptions(options);

        assertEquals(options, PluginPreferences.loadReviewOptions());
        assertEquals(before, PluginPreferences.loadTracingSettings());
        PluginPreferences.save(PluginPreferences.load());
        assertEquals(options, PluginPreferences.loadReviewOptions());
    }

    @Test
    void absentCleanupPreferencesRemainDisabled() {
        GeometryCleanupConfig config = PluginPreferences.loadGeometryCleanup();

        assertTrue(config.isDisabled());
        assertFalse(Config.getPref().getKeySet().contains(PREFIX + "cleanup.schemaVersion"));
    }

    @Test
    void freshPreferencesUseLegacyTrackerButKeepCleanupDisabled() {
        assertEquals(TrackerMode.LEGACY_V02, PluginPreferences.load().trackerMode());
        assertTrue(PluginPreferences.loadGeometryCleanup().isDisabled());
    }

    @Test
    void missingSearchWidthUsesTwentyFiveMetersForAlignmentAndRecovery() {
        assertEquals(25.0, PluginPreferences.load().searchHalfWidthMeters(), 1e-9);
        assertEquals(25.0,
            PluginPreferences.loadTracingSettings().recovery().ordinaryRadiusMeters(), 1e-9);
    }

    @Test
    void explicitSearchWidthsSurviveLoadSaveAndRecovery() {
        for (double width : new double[] {7.01, 14.0, 25.0, 40.0}) {
            Config.getPref().putDouble(PREFIX + "searchHalfWidthMeters", width);

            assertEquals(width, PluginPreferences.load().searchHalfWidthMeters(), 1e-9);
            assertEquals(width,
                PluginPreferences.loadTracingSettings().recovery().ordinaryRadiusMeters(), 1e-9);

            PluginPreferences.save(PluginPreferences.load());
            assertEquals(width, PluginPreferences.load().searchHalfWidthMeters(), 1e-9);
            assertEquals(width,
                PluginPreferences.loadTracingSettings().recovery().ordinaryRadiusMeters(), 1e-9);
        }
    }

    @Test
    void explicitLegacyTrackerPreferenceRoundTripsWithoutPromotion() {
        Config.getPref().put(PREFIX + "trackerMode", TrackerMode.LEGACY_V02.name());

        assertEquals(TrackerMode.LEGACY_V02, PluginPreferences.load().trackerMode());

        PluginPreferences.save(PluginPreferences.load());
        assertEquals(TrackerMode.LEGACY_V02.name(),
            Config.getPref().get(PREFIX + "trackerMode", ""));
    }

    @Test
    void validStartingEngineSurvivesLoadAndSettingsAcceptance() {
        Config.getPref().putInt(PREFIX + "tracing.schemaVersion", TracingSettings.CURRENT_SCHEMA_VERSION);
        for (TrackerMode expected : TrackerMode.values()) {
            Config.getPref().put(PREFIX + "trackerMode", expected.name());
            Config.getPref().put(PREFIX + "tracing.engine", expected.name());
            Config.getPref().put(PREFIX + "color", "blue");
            Config.getPref().put(PREFIX + "alignmentMode", "PRECISE_SHAPE");
            Config.getPref().put(PREFIX + "intensitySamplingMode", "DIRECT_LUMINANCE");
            Config.getPref().putBoolean(PREFIX + "adjustJunctionNodes", true);
            Config.getPref().put(PREFIX + "tracing.sourceMode", "VISIBLE_LAYER");
            TracingSettings loaded = PluginPreferences.loadTracingSettings();
            var live=java.util.Set.of(TrackerMode.LEGACY_V02,TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC).contains(expected)?expected:TrackerMode.LEGACY_V02;
            assertEquals(live, loaded.engine(), "load " + expected);
            assertEquals(live, PluginPreferences.load().trackerMode());
            assertEquals("blue", PluginPreferences.load().color());
            assertEquals("PRECISE_SHAPE", PluginPreferences.load().alignmentMode().name());
            assertEquals("DIRECT_LUMINANCE", PluginPreferences.load().intensitySamplingMode().name());
            assertTrue(PluginPreferences.load().adjustJunctionNodes());
            assertEquals(AlignmentSourceMode.VISIBLE_LAYER, loaded.sourceMode());
            PluginPreferences.saveTracingSettings(loaded);
            assertEquals(live.name(), Config.getPref().get(PREFIX + "tracing.engine", ""));
        }
    }

    @Test
    void unknownTrackerPreferenceUsesPublicDefault() {
        Config.getPref().put(PREFIX + "trackerMode", "removed-future-mode");

        assertEquals(TrackerMode.LEGACY_V02, PluginPreferences.load().trackerMode());
    }

    @Test
    void oldHybridMigratesWithoutOverwritingValidModernEngine() {
        Config.getPref().put(PREFIX + "trackerMode", "HYBRID");
        Config.getPref().putInt(PREFIX + "tracing.schemaVersion", TracingSettings.CURRENT_SCHEMA_VERSION);
        Config.getPref().put(PREFIX + "tracing.engine", "PROBABILISTIC");

        assertEquals(TrackerMode.LEGACY_V02, PluginPreferences.load().trackerMode());
        assertEquals(TrackerMode.LEGACY_V02.name(), Config.getPref().get(PREFIX + "trackerMode", ""));
        assertEquals(TrackerMode.PROBABILISTIC, PluginPreferences.loadTracingSettings().engine());
    }

    @Test
    void oldModernHybridPreferenceIsPersistentlyMigratedToLegacy() {
        Config.getPref().putInt(PREFIX + "tracing.schemaVersion", TracingSettings.CURRENT_SCHEMA_VERSION);
        Config.getPref().put(PREFIX + "tracing.engine", "HYBRID");

        assertEquals(TrackerMode.LEGACY_V02, PluginPreferences.loadTracingSettings().engine());
        assertEquals("LEGACY_V02", Config.getPref().get(PREFIX + "tracing.engine", ""));
    }

    @Test
    void migrationDoesNotCreateAnObsoleteNotice() {
        Config.getPref().put(PREFIX + "trackerMode", "HYBRID");
        PluginPreferences.load();
        PluginPreferences.loadTracingSettings();
        assertFalse(Config.getPref().getBoolean(PREFIX + "migration.oldHybridNoticePending", false));
        PluginPreferences.load();
        assertFalse(Config.getPref().getBoolean(PREFIX + "migration.oldHybridNoticePending", false));
    }

    @Test
    void missingOrMalformedModernSourceModeMigratesToAutomatic() {
        Config.getPref().putInt(PREFIX + "tracing.schemaVersion", 1);
        Config.getPref().put(PREFIX + "tracing.sourceMode", "no-longer-valid");

        assertEquals(AlignmentSourceMode.AUTOMATIC,
            PluginPreferences.loadTracingSettings().sourceMode());

        PluginPreferences.saveTracingSettings(PluginPreferences.loadTracingSettings());
        assertEquals(AlignmentSourceMode.AUTOMATIC.name(),
            Config.getPref().get(PREFIX + "tracing.sourceMode", ""));
        assertEquals(TracingSettings.CURRENT_SCHEMA_VERSION,
            Config.getPref().getInt(PREFIX + "tracing.schemaVersion", 0));
    }

    @Test
    void currentSchemaMalformedSourceModeMigratesToCanonicalAutomatic() {
        Config.getPref().putInt(PREFIX + "tracing.schemaVersion",
            TracingSettings.CURRENT_SCHEMA_VERSION);
        Config.getPref().put(PREFIX + "tracing.sourceMode", "no-longer-valid");

        TracingSettings migrated = PluginPreferences.loadTracingSettings();

        assertEquals(AlignmentSourceMode.AUTOMATIC, migrated.sourceMode());
        PluginPreferences.saveTracingSettings(migrated);
        assertEquals(AlignmentSourceMode.AUTOMATIC.name(),
            Config.getPref().get(PREFIX + "tracing.sourceMode", ""));
    }

    @Test
    void schemaOneCannotActivateAStoredManagedSourcePolicy() {
        Config.getPref().putInt(PREFIX + "tracing.schemaVersion", 1);
        Config.getPref().put(PREFIX + "tracing.sourceMode", AlignmentSourceMode.MANAGED_TILES.name());

        TracingSettings migrated = PluginPreferences.loadTracingSettings();

        assertEquals(AlignmentSourceMode.AUTOMATIC, migrated.sourceMode());
        PluginPreferences.saveTracingSettings(migrated);
        assertEquals(AlignmentSourceMode.AUTOMATIC.name(),
            Config.getPref().get(PREFIX + "tracing.sourceMode", ""));
    }

    @Test
    void missingTracingSchemaPreservesLegacyEngineAndBoundedJunctionCompatibility() {
        Config.getPref().put(PREFIX + "trackerMode", TrackerMode.LEGACY_V02.name());
        Config.getPref().putBoolean(PREFIX + "adjustJunctionNodes", true);

        TracingSettings migrated = PluginPreferences.loadTracingSettings();

        assertEquals(TrackerMode.LEGACY_V02, migrated.engine());
        assertEquals(AlignmentSourceMode.AUTOMATIC, migrated.sourceMode());
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy.LEGACY_BOUNDED_MOVE,
            migrated.recovery().junctionPolicy());
        assertFalse(migrated.recovery().reconstructIncidentWays());
    }

    @Test
    void legacyAnalysisComparisonPreferenceIsInertAndIsNotWrittenForNewSettings() {
        Config.getPref().putInt(PREFIX + "tracing.schemaVersion", 2);
        Config.getPref().putBoolean(PREFIX + "tracing.diagnosticComparisons", true);

        TracingSettings migrated = PluginPreferences.loadTracingSettings();

        assertFalse(migrated.diagnosticComparisons());
        PluginPreferences.saveTracingSettings(migrated);
        assertTrue(Config.getPref().getBoolean(PREFIX + "tracing.diagnosticComparisons", false),
            "The old key remains readable for downgrade diagnostics but cannot affect production tracing");

        Config.setPreferencesInstance(new MemoryPreferences());
        PluginPreferences.saveTracingSettings(TracingSettings.defaults(7.01));
        assertFalse(Config.getPref().getKeySet().contains(PREFIX + "tracing.diagnosticComparisons"));
    }

    @Test
    void sourcePolicyKeepsCredentialsWhenVisibleLayerIsExplicit() {
        assertEquals(AlignmentSourceMode.VISIBLE_LAYER,
            AlignmentSourceMode.VISIBLE_LAYER.resolve(true, true));
        assertEquals(AlignmentSourceMode.MANAGED_TILES,
            AlignmentSourceMode.AUTOMATIC.resolve(true, true));
        assertEquals(AlignmentSourceMode.VISIBLE_LAYER,
            AlignmentSourceMode.AUTOMATIC.resolve(false, true));
        assertThrows(IllegalStateException.class,
            () -> AlignmentSourceMode.MANAGED_TILES.resolve(false, true));
        assertThrows(IllegalStateException.class,
            () -> AlignmentSourceMode.MANAGED_TILES.resolve(true, false));
    }

    @Test
    void automaticSourceUsesVisibleLayerForEnginesWithoutManagedCapture() {
        ManagedHeatmapConfig heatmap = withCredentials(PluginPreferences.load(), "key", "policy",
            "signature", "session", 2L);

        ModernAlignmentInvocation hybrid = ModernAlignmentInvocation.resolve(new TracingSettings(
            TracingSettings.CURRENT_SCHEMA_VERSION, TrackerMode.HYBRID,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoverySettings.defaults(7.01), false,
            AlignmentSourceMode.AUTOMATIC), new AlignmentConfig(
                heatmap.withTrackerMode(TrackerMode.HYBRID), GeometryCleanupConfig.disabled()));
        ModernAlignmentInvocation image = ModernAlignmentInvocation.resolve(new TracingSettings(
            TracingSettings.CURRENT_SCHEMA_VERSION, TrackerMode.DIRECTIONAL_IMAGE,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoverySettings.defaults(7.01), false,
            AlignmentSourceMode.AUTOMATIC), new AlignmentConfig(
                heatmap.withTrackerMode(TrackerMode.DIRECTIONAL_IMAGE), GeometryCleanupConfig.disabled()));

        assertEquals(AlignmentSourceMode.VISIBLE_LAYER, hybrid.resolvedSourceMode());
        assertEquals(AlignmentSourceMode.VISIBLE_LAYER, image.resolvedSourceMode());
    }

    @Test
    void invocationFreezesTheResolvedSourceRatherThanConsultingPreferencesAgain() {
        ManagedHeatmapConfig heatmap = withCredentials(PluginPreferences.load(), "key", "policy",
            "signature", "session", 2L);
        TracingSettings settings = new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
            TrackerMode.PROBABILISTIC, org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoverySettings
                .defaults(7.01), false, AlignmentSourceMode.AUTOMATIC);

        ModernAlignmentInvocation invocation = ModernAlignmentInvocation.resolve(settings,
            new AlignmentConfig(heatmap.withTrackerMode(TrackerMode.PROBABILISTIC),
                GeometryCleanupConfig.disabled()));

        assertEquals(AlignmentSourceMode.MANAGED_TILES, invocation.resolvedSourceMode());
        assertEquals(TrackerMode.PROBABILISTIC, invocation.engine());
        assertEquals(heatmap.cacheBuster(), invocation.config().heatmap().cacheBuster());
    }

    @Test
    void cleanupPreferencesRoundTripWithoutLoss() {
        GeometryCleanupConfig expected = GeometryCleanupPreset.STRONG
            .apply(GeometryCleanupMode.CONSTRAINED_SMOOTH_AND_REDUCE)
            .withRippleStrength(0.72)
            .withLaplacianStrength(0.31)
            .withLaplacianPassCount(5)
            .withSimplificationDeviationMeters(2.75)
            .withMinimumFitRetention(0.93);

        PluginPreferences.saveGeometryCleanup(expected);

        assertEquals(expected, PluginPreferences.loadGeometryCleanup());
        assertEquals(2, Config.getPref().getInt(PREFIX + "cleanup.schemaVersion", 0));
        assertEquals(GeometryCleanupChoice.CUSTOM.name(),
            Config.getPref().get(PREFIX + "cleanup.choice", ""));
    }

    @Test
    void oldEnabledSimplificationMigratesOnceToReducePointsOnly() {
        Config.getPref().putBoolean(PREFIX + "simplifyEnabled", true);
        Config.getPref().putDouble(PREFIX + "simplifyTolerancePx", 4.5);

        GeometryCleanupConfig migrated = PluginPreferences.loadGeometryCleanup();

        assertEquals(GeometryCleanupMode.REDUCE_POINTS_ONLY, migrated.mode());
        assertEquals(GeometryCleanupPreset.CUSTOM, migrated.preset());
        assertEquals(4.5, migrated.simplificationDeviationMeters());
        assertEquals(2, Config.getPref().getInt(PREFIX + "cleanup.schemaVersion", 0));

        Config.getPref().putDouble(PREFIX + "simplifyTolerancePx", 12.0);
        assertEquals(migrated, PluginPreferences.loadGeometryCleanup(),
            "The schema marker must prevent a second legacy-key migration");
    }

    @Test
    void savingCleanupKeepsLegacyDowngradeKeysSynchronized() {
        GeometryCleanupConfig config = GeometryCleanupPreset.CONSERVATIVE
            .apply(GeometryCleanupMode.REDUCE_POINTS_ONLY)
            .withSimplificationDeviationMeters(1.25);

        PluginPreferences.saveGeometryCleanup(config);

        assertTrue(Config.getPref().getBoolean(PREFIX + "simplifyEnabled", false));
        assertEquals(1.25, Config.getPref().getDouble(PREFIX + "simplifyTolerancePx", -1.0));

        PluginPreferences.saveGeometryCleanup(GeometryCleanupConfig.disabled());
        assertFalse(Config.getPref().getBoolean(PREFIX + "simplifyEnabled", true));
    }

    @Test
    void currentHeatmapConfigCannotPreCleanRawCandidatesAfterMigration() {
        PluginPreferences.saveGeometryCleanup(GeometryCleanupPreset.BALANCED
            .apply(GeometryCleanupMode.REDUCE_POINTS_ONLY));

        assertFalse(PluginPreferences.load().simplifyEnabled(),
            "The legacy runtime flag must be disabled once cleanup has its own schema");
        PluginPreferences.save(PluginPreferences.load());
        assertTrue(Config.getPref().getBoolean(PREFIX + "simplifyEnabled", false),
            "Saving heatmap settings must not overwrite the synchronized downgrade key");
    }

    @Test
    void malformedNumericCleanupPreferencesFallBackToOff() {
        Config.getPref().putInt(PREFIX + "cleanup.schemaVersion", 1);
        Config.getPref().put(PREFIX + "cleanup.mode", GeometryCleanupMode.REDUCE_POINTS_ONLY.name());
        Config.getPref().put(PREFIX + "cleanup.preset", GeometryCleanupPreset.CUSTOM.name());
        Config.getPref().putDouble(PREFIX + "cleanup.rippleScaleMeters", Double.NaN);

        assertEquals(GeometryCleanupConfig.disabled(), PluginPreferences.loadGeometryCleanup());
    }

    @Test
    void schemaOneDisabledModeMigratesToOffWithoutActivatingDormantPreset() {
        Config.getPref().putInt(PREFIX + "cleanup.schemaVersion", 1);
        Config.getPref().put(PREFIX + "cleanup.mode", GeometryCleanupMode.NONE.name());
        Config.getPref().put(PREFIX + "cleanup.preset", GeometryCleanupPreset.STRONG.name());

        GeometryCleanupConfig migrated = PluginPreferences.loadGeometryCleanup();

        assertEquals(GeometryCleanupChoice.OFF, migrated.choice());
        assertFalse(migrated.cleanedAlternativeRequested());
        assertEquals(2, Config.getPref().getInt(PREFIX + "cleanup.schemaVersion", 0));
    }

    @Test
    void credentialChangeAdvancesGenerationButUnrelatedSaveDoesNot() {
        ManagedHeatmapConfig initial = withCredentials(PluginPreferences.load(), "key-a", "policy-a",
            "signature-a", "session-a", 41L);
        PluginPreferences.save(initial);
        long firstGeneration = PluginPreferences.load().cacheBuster();
        assertTrue(firstGeneration > 41L);

        PluginPreferences.save(PluginPreferences.load());
        assertEquals(firstGeneration, PluginPreferences.load().cacheBuster());

        PluginPreferences.save(withCredentials(PluginPreferences.load(), "key-b", "policy-a",
            "signature-a", "session-a", firstGeneration));
        long keyGeneration = PluginPreferences.load().cacheBuster();
        assertTrue(keyGeneration > firstGeneration);

        PluginPreferences.save(withCredentials(PluginPreferences.load(), "key-b", "policy-b",
            "signature-a", "session-a", keyGeneration));
        long policyGeneration = PluginPreferences.load().cacheBuster();
        assertTrue(policyGeneration > keyGeneration);

        PluginPreferences.save(withCredentials(PluginPreferences.load(), "key-b", "policy-b",
            "signature-b", "session-a", policyGeneration));
        long signatureGeneration = PluginPreferences.load().cacheBuster();
        assertTrue(signatureGeneration > policyGeneration);

        PluginPreferences.save(withCredentials(PluginPreferences.load(), "key-b", "policy-b",
            "signature-b", "session-b", signatureGeneration));
        assertTrue(PluginPreferences.load().cacheBuster() > signatureGeneration);
    }

    @Test
    void redactedSummaryContainsNoCredentialDerivedCharacters() {
        String sentinel = "SENTINEL-credential-value-9f47";
        ManagedHeatmapConfig config = withCredentials(PluginPreferences.load(), sentinel, sentinel,
            sentinel, sentinel, 1L);

        assertEquals("managedAccessConfigured=true", config.redactedSummary());
        assertFalse(config.redactedSummary().contains("SENTINEL"));
        assertFalse(config.toRedactedJson().contains("SENTINEL"));
        assertFalse(config.toString().contains("SENTINEL"));
    }

    @Test
    void manualCacheBypassAlwaysAdvancesMonotonically() {
        Config.getPref().putLong(PREFIX + "cacheBuster", Long.MAX_VALUE - 2);

        PluginPreferences.bumpManagedTileCacheBuster();

        assertEquals(Long.MAX_VALUE - 1, Config.getPref().getLong(PREFIX + "cacheBuster", 0L));
    }

    private ManagedHeatmapConfig withCredentials(
        ManagedHeatmapConfig base,
        String key,
        String policy,
        String signature,
        String session,
        long generation
    ) {
        return new ManagedHeatmapConfig(key, policy, signature, session, base.activity(), base.color(),
            base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(), base.verbose(),
            base.debug(), base.multiColorDetection(), base.aggregateAllColorSchemes(),
            base.showAggregateIntensityLayer(), base.candidateRatingEnabled(), base.parallelWayAwareness(),
            base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(),
            base.crossSectionHalfWidthPx(), base.crossSectionStepPx(), base.simplifyTolerancePx(),
            base.inferenceMode(), base.inferenceZoom(), base.validationZoom(), base.searchHalfWidthMeters(),
            base.sampleStepMeters(), base.intensitySamplingMode(), generation);
    }
}
