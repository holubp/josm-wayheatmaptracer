package org.openstreetmap.josm.plugins.wayheatmaptracer.config;

import java.util.Objects;

import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentSourceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupChoice;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupPreset;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoverySettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TracingSettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions.TraceSensitivity;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.IPreferences;

/**
 * Loads and stores plugin preferences, keeping sensitive heatmap access values out of debug exports.
 */
public final class PluginPreferences {
    /** Default physical search half-width for new or missing preferences. */
    public static final double DEFAULT_SEARCH_HALF_WIDTH_METERS = 25.0;

    private static final String PREFIX = "wayheatmaptracer.";
    private static final String KEY_PAIR_ID = PREFIX + "keyPairId";
    private static final String POLICY = PREFIX + "policy";
    private static final String SIGNATURE = PREFIX + "signature";
    private static final String SESSION = PREFIX + "session";
    private static final String STRAVA_OSM_EDITING_ACKNOWLEDGED =
        PREFIX + "strava.osmEditingPurposeAcknowledged";
    private static final String ACTIVITY = PREFIX + "activity";
    private static final String COLOR = PREFIX + "color";
    private static final String MANUAL_LAYER = PREFIX + "manualLayerName";
    private static final String REGEX = PREFIX + "layerRegex";
    private static final String ALIGNMENT_MODE = PREFIX + "alignmentMode";
    private static final String TRACKER_MODE = PREFIX + "trackerMode";
    private static final String VERBOSE = PREFIX + "verbose";
    private static final String DEBUG = PREFIX + "debug";
    private static final String MULTI_COLOR_DETECTION = PREFIX + "multiColorDetection";
    private static final String AGGREGATE_ALL_COLOR_SCHEMES = PREFIX + "aggregateAllColorSchemes";
    private static final String SHOW_AGGREGATE_INTENSITY_LAYER = PREFIX + "showAggregateIntensityLayer";
    private static final String CANDIDATE_RATING_ENABLED = PREFIX + "candidateRatingEnabled";
    private static final String PARALLEL_WAY_AWARENESS = PREFIX + "parallelWayAwareness";
    private static final String ALLOW_UNDOWNLOADED_ALIGNMENT = PREFIX + "allowUndownloadedAlignment";
    private static final String ADJUST_JUNCTION_NODES = PREFIX + "adjustJunctionNodes";
    private static final String SIMPLIFY_ENABLED = PREFIX + "simplifyEnabled";
    private static final String CROSS_SECTION_HALF_WIDTH = PREFIX + "crossSectionHalfWidthPx";
    private static final String CROSS_SECTION_STEP = PREFIX + "crossSectionStepPx";
    private static final String SIMPLIFY_TOLERANCE = PREFIX + "simplifyTolerancePx";
    private static final String INFERENCE_MODE = PREFIX + "inferenceMode";
    private static final String INFERENCE_ZOOM = PREFIX + "inferenceZoom";
    private static final String VALIDATION_ZOOM = PREFIX + "validationZoom";
    private static final String SEARCH_HALF_WIDTH_METERS = PREFIX + "searchHalfWidthMeters";
    private static final String SAMPLE_STEP_METERS = PREFIX + "sampleStepMeters";
    private static final String INTENSITY_SAMPLING_MODE = PREFIX + "intensitySamplingMode";
    private static final String CACHE_BUSTER = PREFIX + "cacheBuster";
    private static final String REVIEW_MINIMUM_LENGTH = PREFIX + "review.minimumOutsideLengthMetres";
    private static final String REVIEW_HIGHWAY_TOLERANCE = PREFIX + "review.highwayToleranceMetres";
    private static final String REVIEW_TRACE_SENSITIVITY = PREFIX + "review.traceSensitivity";
    private static final ReviewScanOptions DEFAULT_REVIEW_OPTIONS = new ReviewScanOptions(10.0, 7.0, TraceSensitivity.FAINT_CONTINUOUS);
    private static final String TRACING_SCHEMA_VERSION = PREFIX + "tracing.schemaVersion";
    private static final String TRACING_ENGINE = PREFIX + "tracing.engine";
    private static final String TRACING_DIAGNOSTIC_COMPARISONS = PREFIX + "tracing.diagnosticComparisons";
    private static final String TRACING_SOURCE_MODE = PREFIX + "tracing.sourceMode";
    private static final String RECOVERY_SCHEMA_VERSION = PREFIX + "recovery.schemaVersion";
    private static final String RECOVERY_WIDER_DISCOVERY = PREFIX + "recovery.widerDiscovery";
    private static final String RECOVERY_MAXIMUM_RADIUS_METERS = PREFIX + "recovery.maximumRadiusMeters";
    private static final String RECOVERY_JUNCTION_POLICY = PREFIX + "recovery.junctionPolicy";
    private static final String RECOVERY_RECONSTRUCT_INCIDENT_WAYS = PREFIX + "recovery.reconstructIncidentWays";
    private static final String CLEANUP_SCHEMA_VERSION = PREFIX + "cleanup.schemaVersion";
    private static final String CLEANUP_MODE = PREFIX + "cleanup.mode";
    private static final String CLEANUP_CHOICE = PREFIX + "cleanup.choice";
    private static final String CLEANUP_PRESET = PREFIX + "cleanup.preset";
    private static final String CLEANUP_RIPPLE_SCALE_METERS = PREFIX + "cleanup.rippleScaleMeters";
    private static final String CLEANUP_RIPPLE_STRENGTH = PREFIX + "cleanup.rippleStrength";
    private static final String CLEANUP_LAPLACIAN_STRENGTH = PREFIX + "cleanup.laplacianStrength";
    private static final String CLEANUP_LAPLACIAN_PASS_COUNT = PREFIX + "cleanup.laplacianPassCount";
    private static final String CLEANUP_SIMPLIFICATION_DEVIATION_METERS =
        PREFIX + "cleanup.simplificationDeviationMeters";
    private static final String CLEANUP_MINIMUM_FIT_RETENTION = PREFIX + "cleanup.minimumFitRetention";
    private static final String CLEANUP_ALTERNATIVE_REQUESTED = PREFIX + "cleanup.cleanedAlternativeRequested";
    private static final int CURRENT_CLEANUP_SCHEMA_VERSION = 2;

    private PluginPreferences() {
    }

    /** Returns the locally recorded acknowledgement of the OSM-editing purpose for managed Strava imagery. */
    public static boolean hasAcknowledgedStravaOsmEditingPurpose() {
        IPreferences preferences = Config.getPref();
        return preferences != null && preferences.getBoolean(STRAVA_OSM_EDITING_ACKNOWLEDGED, false);
    }

    /** Records the mapper's explicit acknowledgement locally in JOSM preferences. */
    public static void acknowledgeStravaOsmEditingPurpose() {
        IPreferences preferences = Config.getPref();
        if (preferences != null) {
            preferences.putBoolean(STRAVA_OSM_EDITING_ACKNOWLEDGED, true);
        }
    }

    /** Loads trace sensitivity and the two independent review distances in ground metres. */
    public static ReviewScanOptions loadReviewOptions() {
        IPreferences preferences = Config.getPref();
        if (preferences == null) return DEFAULT_REVIEW_OPTIONS;
        double minimum = DEFAULT_REVIEW_OPTIONS.minimumOutsideLengthMetres();
        double tolerance = DEFAULT_REVIEW_OPTIONS.highwayToleranceMetres();
        return new ReviewScanOptions(
                positiveOrDefault(preferences.getDouble(REVIEW_MINIMUM_LENGTH, minimum), minimum),
                positiveOrDefault(preferences.getDouble(REVIEW_HIGHWAY_TOLERANCE, tolerance), tolerance),
                reviewSensitivity(preferences.get(REVIEW_TRACE_SENSITIVITY, DEFAULT_REVIEW_OPTIONS.traceSensitivity().name())));
    }

    private static TraceSensitivity reviewSensitivity(String name) {
        try {
            return TraceSensitivity.valueOf(name);
        } catch (IllegalArgumentException unknown) {
            return DEFAULT_REVIEW_OPTIONS.traceSensitivity();
        }
    }

    /** Saves review settings without changing tracing or managed imagery settings. */
    public static void saveReviewOptions(ReviewScanOptions options) {
        Objects.requireNonNull(options);
        IPreferences preferences = Config.getPref();
        if (preferences == null) return;
        preferences.putDouble(REVIEW_MINIMUM_LENGTH, options.minimumOutsideLengthMetres());
        preferences.putDouble(REVIEW_HIGHWAY_TOLERANCE, options.highwayToleranceMetres());
        preferences.put(REVIEW_TRACE_SENSITIVITY, options.traceSensitivity().name());
    }

    /** Identifies preference changes affecting review scope or calculation. */
    public static boolean isReviewContextPreference(String key) {
        return ACTIVITY.equals(key) || COLOR.equals(key) || INFERENCE_ZOOM.equals(key)
                || CACHE_BUSTER.equals(key) || REVIEW_MINIMUM_LENGTH.equals(key)
                || REVIEW_HIGHWAY_TOLERANCE.equals(key) || REVIEW_TRACE_SENSITIVITY.equals(key);
    }

    private static double positiveOrDefault(double value, double fallback) {
        return Double.isFinite(value) && value > 0 ? value : fallback;
    }

    /**
     * Reads current plugin settings from JOSM preferences.
     *
     * @return complete settings object, falling back to defaults when preferences are unavailable
     */
    public static ManagedHeatmapConfig load() {
        IPreferences pref = Config.getPref();
        migrateLiveEnginePreferences(pref);
        if (pref == null) {
            return defaultConfig();
        }
        return new ManagedHeatmapConfig(
            pref.get(KEY_PAIR_ID, ""),
            pref.get(POLICY, ""),
            pref.get(SIGNATURE, ""),
            pref.get(SESSION, ""),
            pref.get(ACTIVITY, "all"),
            pref.get(COLOR, "hot"),
            pref.get(MANUAL_LAYER, ""),
            pref.get(REGEX, ".*(Heatmap|Strava).*"),
            AlignmentMode.fromPreference(pref.get(ALIGNMENT_MODE, AlignmentMode.MOVE_EXISTING_NODES.name())),
            TrackerMode.fromPreference(pref.get(TRACKER_MODE, TrackerMode.defaultMode().name())),
            pref.getBoolean(VERBOSE, false),
            pref.getBoolean(DEBUG, false),
            pref.getBoolean(MULTI_COLOR_DETECTION, true),
            pref.getBoolean(AGGREGATE_ALL_COLOR_SCHEMES, pref.getBoolean(MULTI_COLOR_DETECTION, true)),
            pref.getBoolean(SHOW_AGGREGATE_INTENSITY_LAYER, false),
            pref.getBoolean(CANDIDATE_RATING_ENABLED, false),
            pref.getBoolean(PARALLEL_WAY_AWARENESS, false),
            pref.getBoolean(ALLOW_UNDOWNLOADED_ALIGNMENT, false),
            pref.getBoolean(ADJUST_JUNCTION_NODES, false),
            hasCleanupSchema(pref) ? false : pref.getBoolean(SIMPLIFY_ENABLED, false),
            pref.getInt(CROSS_SECTION_HALF_WIDTH, 18),
            pref.getInt(CROSS_SECTION_STEP, 4),
            pref.getDouble(SIMPLIFY_TOLERANCE, 3.0),
            InferenceMode.fromPreference(pref.get(INFERENCE_MODE, InferenceMode.STABLE_FIXED_SCALE.name())),
            clampZoom(pref.getInt(INFERENCE_ZOOM, 15), 10, 16),
            clampZoom(pref.getInt(VALIDATION_ZOOM, 13), 10, 16),
            Math.max(2.0, pref.getDouble(SEARCH_HALF_WIDTH_METERS, DEFAULT_SEARCH_HALF_WIDTH_METERS)),
            Math.max(0.5, pref.getDouble(SAMPLE_STEP_METERS, 1.56)),
            IntensitySamplingMode.fromPreference(pref.get(INTENSITY_SAMPLING_MODE, IntensitySamplingMode.COLOR_MAPPING.name())),
            Math.max(0L, pref.getLong(CACHE_BUSTER, 0L))
        );
    }

    /**
     * Loads versioned modern tracing settings without granting new route or network-edit authority
     * to old preferences.
     *
     * <p>A missing modern schema uses Legacy and
     * maps the legacy junction checkbox only to {@link JunctionPolicy#LEGACY_BOUNDED_MOVE}.
     * It never infers {@link JunctionPolicy#REATTACH}.</p>
     *
     * @return immutable modern tracing settings
     */
    public static TracingSettings loadTracingSettings() {
        ManagedHeatmapConfig legacy = load();
        IPreferences pref = Config.getPref();
        if (pref == null || pref.getInt(TRACING_SCHEMA_VERSION, 0) < 1) {
            JunctionPolicy policy = legacy.adjustJunctionNodes()
                ? JunctionPolicy.LEGACY_BOUNDED_MOVE : JunctionPolicy.FIXED;
            return new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION, legacy.trackerMode(),
                new RecoverySettings(RecoverySettings.CURRENT_SCHEMA_VERSION, false,
                    legacy.searchHalfWidthMeters(), legacy.searchHalfWidthMeters(), policy, false), false,
                AlignmentSourceMode.AUTOMATIC);
        }
        int tracingSchemaVersion = Math.max(1, pref.getInt(TRACING_SCHEMA_VERSION,
            TracingSettings.CURRENT_SCHEMA_VERSION));
        TrackerMode engine = TrackerMode.fromPreference(pref.get(TRACING_ENGINE, legacy.trackerMode().name()));
        double ordinary = legacy.searchHalfWidthMeters();
        boolean wider = pref.getBoolean(RECOVERY_WIDER_DISCOVERY, false);
        double maximum = wider ? Math.max(ordinary, pref.getDouble(RECOVERY_MAXIMUM_RADIUS_METERS,
            RecoverySettings.DEFAULT_MAXIMUM_DISCOVERY_RADIUS_METERS)) : ordinary;
        JunctionPolicy policy = junctionPolicy(pref.get(RECOVERY_JUNCTION_POLICY, JunctionPolicy.FIXED.name()));
        boolean reconstruct = policy == JunctionPolicy.REATTACH
            && pref.getBoolean(RECOVERY_RECONSTRUCT_INCIDENT_WAYS, false);
        try {
            return new TracingSettings(tracingSchemaVersion, engine,
                new RecoverySettings(Math.max(1, pref.getInt(RECOVERY_SCHEMA_VERSION,
                    RecoverySettings.CURRENT_SCHEMA_VERSION)), wider, ordinary, maximum, policy, reconstruct),
                false,
                tracingSchemaVersion < TracingSettings.CURRENT_SCHEMA_VERSION
                    ? AlignmentSourceMode.AUTOMATIC
                    : AlignmentSourceMode.fromPreference(pref.get(TRACING_SOURCE_MODE,
                        AlignmentSourceMode.AUTOMATIC.name())));
        } catch (IllegalArgumentException exception) {
            return TracingSettings.defaults(ordinary);
        }
    }

    private static void migrateLiveEnginePreferences(IPreferences pref) {
        if (pref == null) {
            return;
        }
        for (String key : new String[] {TRACKER_MODE, TRACING_ENGINE}) {
            if (!pref.get(key, "").isEmpty()
                    && !java.util.Set.of(TrackerMode.LEGACY_V02.name(),TrackerMode.CORRIDOR_AWARE.name(),TrackerMode.PROBABILISTIC.name()).contains(pref.get(key, ""))) {
                pref.put(key, TrackerMode.LEGACY_V02.name());
            }
        }
    }

    /** Saves modern tracing/recovery settings without rewriting legacy junction-adjustment intent. */
    public static void saveTracingSettings(TracingSettings settings) {
        Objects.requireNonNull(settings, "settings");
        IPreferences pref = Config.getPref();
        pref.putInt(TRACING_SCHEMA_VERSION, TracingSettings.CURRENT_SCHEMA_VERSION);
        pref.put(TRACING_ENGINE, settings.engine().name());
        pref.put(TRACING_SOURCE_MODE, settings.sourceMode().name());
        RecoverySettings recovery = settings.recovery();
        pref.putInt(RECOVERY_SCHEMA_VERSION, RecoverySettings.CURRENT_SCHEMA_VERSION);
        pref.putBoolean(RECOVERY_WIDER_DISCOVERY, recovery.widerDiscovery());
        pref.putDouble(RECOVERY_MAXIMUM_RADIUS_METERS, recovery.maximumDiscoveryRadiusMeters());
        pref.put(RECOVERY_JUNCTION_POLICY, recovery.junctionPolicy().name());
        pref.putBoolean(RECOVERY_RECONSTRUCT_INCIDENT_WAYS, recovery.reconstructIncidentWays());
    }

    /**
     * Persists plugin settings to JOSM preferences.
     *
     * @param config settings to store
     * @throws NullPointerException if {@code config} is {@code null}
     */
    public static void save(ManagedHeatmapConfig config) {
        Objects.requireNonNull(config, "config");
        IPreferences preferences = Config.getPref();
        long oldGeneration = Math.max(0L, preferences.getLong(CACHE_BUSTER, 0L));
        boolean credentialChanged = !preferences.get(KEY_PAIR_ID, "").equals(nullToEmpty(config.keyPairId()))
            || !preferences.get(POLICY, "").equals(nullToEmpty(config.policy()))
            || !preferences.get(SIGNATURE, "").equals(nullToEmpty(config.signature()))
            || !preferences.get(SESSION, "").equals(nullToEmpty(config.sessionToken()));
        long requestedGeneration = Math.max(0L, config.cacheBuster());
        long effectiveGeneration = credentialChanged
            ? nextGeneration(Math.max(oldGeneration, requestedGeneration))
            : Math.max(oldGeneration, requestedGeneration);
        Config.getPref().put(KEY_PAIR_ID, nullToEmpty(config.keyPairId()));
        putSensitive(POLICY, config.policy());
        putSensitive(SIGNATURE, config.signature());
        putSensitive(SESSION, config.sessionToken());
        Config.getPref().put(ACTIVITY, nullToEmpty(config.activity()));
        Config.getPref().put(COLOR, nullToEmpty(config.color()));
        Config.getPref().put(MANUAL_LAYER, nullToEmpty(config.manualLayerName()));
        Config.getPref().put(REGEX, nullToEmpty(config.layerRegex()));
        Config.getPref().put(ALIGNMENT_MODE, config.alignmentMode().name());
        Config.getPref().put(TRACKER_MODE, config.trackerMode().name());
        Config.getPref().putBoolean(VERBOSE, config.verbose());
        Config.getPref().putBoolean(DEBUG, config.debug());
        Config.getPref().putBoolean(MULTI_COLOR_DETECTION, config.multiColorDetection());
        Config.getPref().putBoolean(AGGREGATE_ALL_COLOR_SCHEMES, config.aggregateAllColorSchemes());
        Config.getPref().putBoolean(SHOW_AGGREGATE_INTENSITY_LAYER, config.showAggregateIntensityLayer());
        Config.getPref().putBoolean(CANDIDATE_RATING_ENABLED, config.candidateRatingEnabled());
        Config.getPref().putBoolean(PARALLEL_WAY_AWARENESS, config.parallelWayAwareness());
        Config.getPref().putBoolean(ALLOW_UNDOWNLOADED_ALIGNMENT, config.allowUndownloadedAlignment());
        Config.getPref().putBoolean(ADJUST_JUNCTION_NODES, config.adjustJunctionNodes());
        if (!hasCleanupSchema(Config.getPref())) {
            Config.getPref().putBoolean(SIMPLIFY_ENABLED, config.simplifyEnabled());
            Config.getPref().putDouble(SIMPLIFY_TOLERANCE, config.simplifyTolerancePx());
        }
        Config.getPref().putInt(CROSS_SECTION_HALF_WIDTH, config.crossSectionHalfWidthPx());
        Config.getPref().putInt(CROSS_SECTION_STEP, config.crossSectionStepPx());
        Config.getPref().put(INFERENCE_MODE, (config.inferenceMode() == null
            ? InferenceMode.STABLE_FIXED_SCALE
            : config.inferenceMode()).name());
        Config.getPref().putInt(INFERENCE_ZOOM, clampZoom(config.inferenceZoom(), 10, 16));
        Config.getPref().putInt(VALIDATION_ZOOM, clampZoom(config.validationZoom(), 10, 16));
        Config.getPref().putDouble(SEARCH_HALF_WIDTH_METERS, Math.max(2.0, config.searchHalfWidthMeters()));
        Config.getPref().putDouble(SAMPLE_STEP_METERS, Math.max(0.5, config.sampleStepMeters()));
        Config.getPref().put(INTENSITY_SAMPLING_MODE, (config.intensitySamplingMode() == null
            ? IntensitySamplingMode.COLOR_MAPPING
            : config.intensitySamplingMode()).name());
        Config.getPref().putLong(CACHE_BUSTER, effectiveGeneration);
    }

    /**
     * Loads cleanup settings independently from heatmap source settings.
     *
     * <p>The first read of legacy simplification preferences migrates an enabled value to
     * {@link GeometryCleanupMode#REDUCE_POINTS_ONLY}. The old numeric value is copied explicitly
     * into the new ground-metre field and a schema marker prevents a second migration.</p>
     *
     * @return validated immutable cleanup settings
     * @throws IllegalArgumentException when stored numeric settings are invalid
     */
    public static GeometryCleanupConfig loadGeometryCleanup() {
        IPreferences pref = Config.getPref();
        if (pref == null) {
            return GeometryCleanupConfig.disabled();
        }
        int schemaVersion = cleanupSchemaVersion(pref);
        if (schemaVersion <= 0) {
            if (!pref.getKeySet().contains(SIMPLIFY_ENABLED)
                && !pref.getKeySet().contains(SIMPLIFY_TOLERANCE)) {
                return GeometryCleanupConfig.disabled();
            }
            GeometryCleanupMode migratedMode = pref.getBoolean(SIMPLIFY_ENABLED, false)
                ? GeometryCleanupMode.REDUCE_POINTS_ONLY : GeometryCleanupMode.NONE;
            GeometryCleanupConfig migrated = GeometryCleanupPreset.BALANCED.apply(migratedMode)
                .withSimplificationDeviationMeters(pref.getDouble(SIMPLIFY_TOLERANCE, 3.0));
            saveGeometryCleanup(migrated);
            return migrated;
        }
        GeometryCleanupConfig stored = loadStoredCleanup(pref);
        if (schemaVersion == 1) {
            saveGeometryCleanup(stored);
        }
        return stored;
    }

    private static GeometryCleanupConfig loadStoredCleanup(IPreferences pref) {
        GeometryCleanupMode mode = GeometryCleanupMode.fromPreference(
            pref.get(CLEANUP_MODE, GeometryCleanupMode.NONE.name()));
        GeometryCleanupPreset preset = GeometryCleanupPreset.fromPreference(
            pref.get(CLEANUP_PRESET, GeometryCleanupPreset.BALANCED.name()));
        GeometryCleanupConfig defaults = preset.apply(mode);
        boolean requested = mode != GeometryCleanupMode.NONE
            && pref.getBoolean(CLEANUP_ALTERNATIVE_REQUESTED, true);
        try {
            GeometryCleanupConfig stored = new GeometryCleanupConfig(
                mode,
                preset,
                pref.getDouble(CLEANUP_RIPPLE_SCALE_METERS, defaults.rippleScaleMeters()),
                pref.getDouble(CLEANUP_RIPPLE_STRENGTH, defaults.rippleStrength()),
                pref.getDouble(CLEANUP_LAPLACIAN_STRENGTH, defaults.laplacianStrength()),
                pref.getInt(CLEANUP_LAPLACIAN_PASS_COUNT, defaults.laplacianPassCount()),
                pref.getDouble(CLEANUP_SIMPLIFICATION_DEVIATION_METERS,
                    defaults.simplificationDeviationMeters()),
                pref.getDouble(CLEANUP_MINIMUM_FIT_RETENTION, defaults.minimumFitRetention()),
                requested
            );
            if (cleanupSchemaVersion(pref) >= 2) {
                GeometryCleanupChoice choice = GeometryCleanupChoice.fromPreference(
                    pref.get(CLEANUP_CHOICE, GeometryCleanupChoice.OFF.name()));
                if (choice == GeometryCleanupChoice.OFF || choice == GeometryCleanupChoice.REDUCE_POINTS_ONLY) {
                    return stored.withChoice(choice);
                }
                if (choice != GeometryCleanupChoice.CUSTOM && stored.choice() != choice) {
                    return stored.withChoice(choice);
                }
            }
            return stored;
        } catch (IllegalArgumentException exception) {
            return GeometryCleanupConfig.disabled();
        }
    }

    /**
     * Saves cleanup settings and keeps the legacy simplification keys synchronized for downgrade compatibility.
     *
     * @param config validated cleanup settings
     * @throws NullPointerException if {@code config} is {@code null}
     */
    public static void saveGeometryCleanup(GeometryCleanupConfig config) {
        Objects.requireNonNull(config, "config");
        IPreferences pref = Config.getPref();
        pref.putInt(CLEANUP_SCHEMA_VERSION, CURRENT_CLEANUP_SCHEMA_VERSION);
        pref.put(CLEANUP_CHOICE, config.choice().name());
        pref.put(CLEANUP_MODE, config.mode().name());
        pref.put(CLEANUP_PRESET, config.preset().name());
        pref.putDouble(CLEANUP_RIPPLE_SCALE_METERS, config.rippleScaleMeters());
        pref.putDouble(CLEANUP_RIPPLE_STRENGTH, config.rippleStrength());
        pref.putDouble(CLEANUP_LAPLACIAN_STRENGTH, config.laplacianStrength());
        pref.putInt(CLEANUP_LAPLACIAN_PASS_COUNT, config.laplacianPassCount());
        pref.putDouble(CLEANUP_SIMPLIFICATION_DEVIATION_METERS,
            config.simplificationDeviationMeters());
        pref.putDouble(CLEANUP_MINIMUM_FIT_RETENTION, config.minimumFitRetention());
        pref.putBoolean(CLEANUP_ALTERNATIVE_REQUESTED, config.cleanedAlternativeRequested());
        pref.putBoolean(SIMPLIFY_ENABLED, !config.isDisabled());
        pref.putDouble(SIMPLIFY_TOLERANCE, config.simplificationDeviationMeters());
    }

    /**
     * Advances the managed tile cache generation so later requests bypass stale cached tiles.
     */
    public static void bumpManagedTileCacheBuster() {
        Config.getPref().putLong(CACHE_BUSTER,
            nextManagedTileGeneration(Math.max(0L, Config.getPref().getLong(CACHE_BUSTER, 0L))));
    }

    /**
     * Returns a monotonic cache generation greater than the supplied value where representable.
     *
     * @param current current generation
     * @return monotonic next generation, saturated at {@link Long#MAX_VALUE}
     */
    public static long nextManagedTileGeneration(long current) {
        return nextGeneration(Math.max(0L, current));
    }

    /**
     * Checks whether verbose slide logging is enabled.
     *
     * @return current verbose flag
     */
    public static boolean isVerboseEnabled() {
        return load().verbose();
    }

    /**
     * Checks whether debug overlay rendering is enabled.
     *
     * @return current debug overlay flag
     */
    public static boolean isDebugEnabled() {
        return load().debug();
    }


    private static JunctionPolicy junctionPolicy(String value) {
        if (value != null) {
            for (JunctionPolicy policy : JunctionPolicy.values()) {
                if (policy.name().equalsIgnoreCase(value.trim())) {
                    return policy;
                }
            }
        }
        return JunctionPolicy.FIXED;
    }

    private static void putSensitive(String key, String value) {
        Config.getPref().put(key, value == null ? "" : value);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static int clampZoom(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long nextGeneration(long current) {
        if (current == Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        return Math.max(System.currentTimeMillis(), current + 1L);
    }

    private static boolean hasCleanupSchema(IPreferences preferences) {
        return cleanupSchemaVersion(preferences) >= 1;
    }

    private static int cleanupSchemaVersion(IPreferences preferences) {
        return preferences == null ? 0 : Math.max(0, preferences.getInt(CLEANUP_SCHEMA_VERSION, 0));
    }

    private static ManagedHeatmapConfig defaultConfig() {
        return new ManagedHeatmapConfig(
            "", "", "", "",
            "all",
            "hot",
            "",
            ".*(Heatmap|Strava).*",
            AlignmentMode.MOVE_EXISTING_NODES,
            TrackerMode.defaultMode(),
            false,
            false,
            true,
            true,
            false,
            false,
            false,
            false,
            false,
            false,
            18,
            4,
            3.0,
            InferenceMode.STABLE_FIXED_SCALE,
            15,
            13,
            DEFAULT_SEARCH_HALF_WIDTH_METERS,
            1.56,
            IntensitySamplingMode.COLOR_MAPPING,
            0L
        );
    }
}
