package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

/** Named B execution contract, independently versioned from its numerical backend. */
public final class ProbabilisticExecutionPolicy {
    /** Terminal exhaustion/diversity proof and cumulative forward/backward plus k-best work. */
    public static final String VERSION = "terminal-path-count-cumulative-work-v1";
    /** Exact dominated-tail selection charged by actual scores including cutoff peeks. */
    public static final String CURRENT_VERSION = "terminal-path-count-scored-work-v2";

    /** Executed source-bound objectives, separate from the numerical backend version. */
    public static final String BALANCED_COHORT_VERSION = Mode.CACHED_EXACT_V4.version() + "/source-balanced-e2-v1";
    public static final String SPARSE_COHORT_VERSION = Mode.CACHED_EXACT_V4.version() + "/source-fixed-port-coarsened-v1";

    public static boolean sourceCohort(String version) {
        return BALANCED_COHORT_VERSION.equals(version) || SPARSE_COHORT_VERSION.equals(version);
    }

    /** Explicit selection; old solver entry points retain eager execution. */
    public enum Mode {
        EAGER_V1(VERSION), EXACT_DOMINANCE_V2(CURRENT_VERSION),
        CACHED_EXACT_V3("cached-pair-exact-scored-work-v3"),
        CACHED_EXACT_V4("cached-pair-stream-merge-scored-work-v4");

        private final String version;
        Mode(String version) { this.version = version; }
        public String version() { return version; }
        boolean exactDominance() { return this != EAGER_V1; }
        boolean cached() { return this == CACHED_EXACT_V3 || this == CACHED_EXACT_V4; }
    }

    private ProbabilisticExecutionPolicy() { }
}
