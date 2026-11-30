package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CandidateEvidence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CenterlineCandidate;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorCoverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceBudgets;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.PluginLog;

/**
 * Orchestrates extraction, longitudinal association, grouping, and stable corridor optimization.
 */
public final class CorridorAwareTracker {
    private org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger.Owner memoryOwner;
    /** Invocation-local optional allocation owner; no change to historical unowned tracking. */
    public CorridorAwareTracker withMemoryOwner(org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger.Owner owner) {
        if(memoryOwner!=null)throw new IllegalStateException("Memory owner already attached");
        memoryOwner=java.util.Objects.requireNonNull(owner);tracker.withMemoryOwner(owner);return this;
    }
    private void reserveMemory(long bytes){if(memoryOwner!=null)memoryOwner.reserve(bytes);}
    private final CorridorExtractor extractor = new CorridorExtractor();
    private final CorridorTracker tracker = new CorridorTracker();
    private final CorridorGrouping grouping = new CorridorGrouping();
    private final CorridorTubeBuilder tubeBuilder;
    private final CorridorCenterlineOptimizer optimizer;
    private final PreparedCorrespondencePolicy preparedCorrespondence;
    private final CorridorWorkingSchedule.BoundContext correspondenceContext;
    private final double gapRadiusMeters;
    private final boolean gapAdmissionPolicy;
    private final boolean observedShoulderPolicy;
    private final CorridorCenterlineOptimizer.OriginalCostPolicy requestedOriginalCostPolicy;
    private static final int MAX_COST_POLICY_DIAGNOSTICS=512;
    // A reused track-id String, enum and map slot/table allowance; no geometry/profile retention.
    private static final long COST_POLICY_METADATA_BYTES_PER_ENTRY=128;
    private final Map<String,CorridorCenterlineOptimizer.OriginalCostPolicy> executedCostPolicies=new LinkedHashMap<>();
    /** Actual domain policies for this invocation; absent entries remain unavailable. */
    public Map<String,CorridorCenterlineOptimizer.OriginalCostPolicy> executedCostPolicies(){return Map.copyOf(executedCostPolicies);}
    /** Actual retained policy metadata, already included in combined solver memory admission. */
    public long executedCostPolicyMetadataBytes(){return executedCostPolicies.size()*COST_POLICY_METADATA_BYTES_PER_ENTRY;}
    private final Map<String,CorridorWorkingSchedule.Preparation> preparations=new LinkedHashMap<>();
    private final Map<String,CorridorCenterlineOptimizer.PreparedOptimization> preparedOptimizations=new LinkedHashMap<>();
    private final Map<String,TrackPreparationWork> preparationWork=new LinkedHashMap<>();
    private java.util.OptionalInt correspondenceDiscoveredTracks=java.util.OptionalInt.empty();
    private int splitMoveVisitedTracks;
    public enum GapDomainDisposition { SKIPPED_OWNED_CORRESPONDENCE_PRIORITY }
    public record TrackPreparationWork(CorridorCenterlineOptimizer.PreparedWork preparation,
        java.util.Optional<CorridorWorkingSchedule.Preparation> admission,CorridorCenterlineOptimizer.HardGeometryWork hardGeometry,
        long adjacentObjectiveEntries,java.util.Optional<GapDomainDisposition> gapDisposition){
        public TrackPreparationWork(CorridorCenterlineOptimizer.PreparedWork preparation,
            java.util.Optional<CorridorWorkingSchedule.Preparation> admission,CorridorCenterlineOptimizer.HardGeometryWork hardGeometry,
            long adjacentObjectiveEntries){this(preparation,admission,hardGeometry,adjacentObjectiveEntries,java.util.Optional.empty());}
    }
    public Map<String,TrackPreparationWork> correspondenceWork(){return Map.copyOf(preparationWork);}
    /** Visits immutable current-track records without materializing another complete diagnostic map. */
    public void visitCorrespondenceWork(java.util.function.BiConsumer<String,TrackPreparationWork> visitor){preparationWork.forEach(visitor);}
    /** Complete discovery count becomes available only after native grouping, before its budget gate. */
    public java.util.OptionalInt correspondenceDiscoveredTracks(){return correspondenceDiscoveredTracks;}
    private final CorridorCoverageCalculator coverageCalculator = new CorridorCoverageCalculator();

    /**
     * Creates a tracker with the standard extraction, association, grouping, and optimization stages.
     */
    public CorridorAwareTracker() {
        this(new CorridorCenterlineOptimizer());
    }

    /** Keeps the historical direct Move tracker and uses separate bounded work units. */
    public static CorridorAwareTracker withSplitMoveWork(CancellationProbe cancellation) {
        return new CorridorAwareTracker(CorridorCenterlineOptimizer.forSplitMove(cancellation));
    }

    /** Actual direct Move work, available even when an invoked solver was interrupted. */
    public java.util.Optional<CorridorCenterlineOptimizer.SplitMoveWork> splitMoveWork() {
        return optimizer.splitMoveAccounting() ? java.util.Optional.of(optimizer.splitMoveWork())
            : java.util.Optional.empty();
    }

    /** Number of direct Move tracks entered, including an interrupted optimization. */
    public java.util.OptionalInt splitMoveVisitedTracks() {
        return optimizer.splitMoveAccounting() ? java.util.OptionalInt.of(splitMoveVisitedTracks)
            : java.util.OptionalInt.empty();
    }

    /** Explicit experiment injection only; normal construction retains the unfiltered optimizer. */
    public CorridorAwareTracker(CorridorCenterlineOptimizer optimizer) {
        this(optimizer, new CorridorTubeBuilder());
    }

    /** Explicit experiment injection; historical/default tube construction remains unchanged. */
    public CorridorAwareTracker(CorridorCenterlineOptimizer optimizer, CorridorTubeBuilder tubeBuilder) {
        this(optimizer,tubeBuilder,null);
    }

    /** Explicit experimental correspondence injection; default discovery/domain/diagnostics are retained. */
    CorridorAwareTracker(CorridorCenterlineOptimizer optimizer,CorridorTubeBuilder tubeBuilder,
        PreparedCorrespondencePolicy preparedCorrespondence){
        this(optimizer,tubeBuilder,preparedCorrespondence,null);
    }
    private CorridorAwareTracker(CorridorCenterlineOptimizer optimizer,CorridorTubeBuilder tubeBuilder,
        PreparedCorrespondencePolicy preparedCorrespondence,CorridorWorkingSchedule.BoundContext context){
        this(optimizer,tubeBuilder,preparedCorrespondence,context,Double.NaN,false);
    }
    private CorridorAwareTracker(CorridorCenterlineOptimizer optimizer,CorridorTubeBuilder tubeBuilder,
        PreparedCorrespondencePolicy preparedCorrespondence,CorridorWorkingSchedule.BoundContext context,double gapRadiusMeters,boolean gapAdmissionPolicy){
        this(optimizer,tubeBuilder,preparedCorrespondence,context,gapRadiusMeters,gapAdmissionPolicy,false);
    }
    private CorridorAwareTracker(CorridorCenterlineOptimizer optimizer,CorridorTubeBuilder tubeBuilder,
        PreparedCorrespondencePolicy preparedCorrespondence,CorridorWorkingSchedule.BoundContext context,double gapRadiusMeters,
        boolean gapAdmissionPolicy,boolean observedShoulderPolicy){
        this(optimizer,tubeBuilder,preparedCorrespondence,context,gapRadiusMeters,gapAdmissionPolicy,
            observedShoulderPolicy,CorridorCenterlineOptimizer.OriginalCostPolicy.HISTORICAL);
    }
    private CorridorAwareTracker(CorridorCenterlineOptimizer optimizer,CorridorTubeBuilder tubeBuilder,
        PreparedCorrespondencePolicy preparedCorrespondence,CorridorWorkingSchedule.BoundContext context,double gapRadiusMeters,
        boolean gapAdmissionPolicy,boolean observedShoulderPolicy,CorridorCenterlineOptimizer.OriginalCostPolicy requestedOriginalCostPolicy){
        this.requestedOriginalCostPolicy=java.util.Objects.requireNonNull(requestedOriginalCostPolicy);
        this.optimizer = java.util.Objects.requireNonNull(optimizer);
        this.tubeBuilder = java.util.Objects.requireNonNull(tubeBuilder);
        this.preparedCorrespondence=preparedCorrespondence;
        correspondenceContext=context;
        this.gapRadiusMeters=gapRadiusMeters;
        this.gapAdmissionPolicy=gapAdmissionPolicy;
        this.observedShoulderPolicy=observedShoulderPolicy;
    }

    /** R7 uses the same R4 graph and gives eligible direct measured bands their factual mode target. */
    public static CorridorAwareTracker withTargetOwnedMeasuredCoreCostDomain(CorridorCenterlineOptimizer optimizer,
        CorridorWorkingSchedule.BoundContext context,PreparedCorrespondencePolicy admissionPolicy,double ordinaryRadiusMeters){
        if(!(ordinaryRadiusMeters>0)||!Double.isFinite(ordinaryRadiusMeters))throw new IllegalArgumentException("Finite ordinary radius required");
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(admissionPolicy),java.util.Objects.requireNonNull(context),ordinaryRadiusMeters,true,false,
            CorridorCenterlineOptimizer.OriginalCostPolicy.DIRECT_MEASURED_CORE_V2);
    }
    /** R7 retains the R6/R4 missing-authority graph; predicted positions gain no measured authority. */
    public static CorridorAwareTracker withTargetOwnedMeasuredCoreCostDomainWithoutAuthority(CorridorCenterlineOptimizer optimizer,
        PreparedCorrespondencePolicy admissionPolicy){
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(admissionPolicy),null,Double.NaN,true,false,
            CorridorCenterlineOptimizer.OriginalCostPolicy.DIRECT_MEASURED_CORE_V2);
    }

    /** R6 restores the R4 geometric graph and changes only non-admitted original unary arithmetic. */
    public static CorridorAwareTracker withTargetOwnedDirectPositionCostDomain(CorridorCenterlineOptimizer optimizer,
        CorridorWorkingSchedule.BoundContext context,PreparedCorrespondencePolicy admissionPolicy,double ordinaryRadiusMeters){
        if(!(ordinaryRadiusMeters>0)||!Double.isFinite(ordinaryRadiusMeters))throw new IllegalArgumentException("Finite ordinary radius required");
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(admissionPolicy),java.util.Objects.requireNonNull(context),ordinaryRadiusMeters,true,false,
            CorridorCenterlineOptimizer.OriginalCostPolicy.DIRECT_POSITION_V1);
    }
    /** R6 missing-authority path retains exactly the R4 original graph, without extra gap states. */
    public static CorridorAwareTracker withTargetOwnedDirectPositionCostDomainWithoutAuthority(CorridorCenterlineOptimizer optimizer,
        PreparedCorrespondencePolicy admissionPolicy){
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(admissionPolicy),null,Double.NaN,true,false,
            CorridorCenterlineOptimizer.OriginalCostPolicy.DIRECT_POSITION_V1);
    }

    private CorridorCenterlineOptimizer.OriginalDomain reserveCostPolicyMetadata(CorridorCenterlineOptimizer.OriginalDomain domain){
        if(requestedOriginalCostPolicy==CorridorCenterlineOptimizer.OriginalCostPolicy.HISTORICAL)return domain;
        long retained=executedCostPolicies.size();
        if(!executedCostPolicies.containsKey(domain.track().id()) && retained<MAX_COST_POLICY_DIAGNOSTICS)retained++;
        return CorridorCenterlineOptimizer.withRetainedCostPolicyBytes(domain,retained*COST_POLICY_METADATA_BYTES_PER_ENTRY);
    }
    private void recordCostPolicy(CorridorCenterlineOptimizer.OriginalDomain domain){
        if(requestedOriginalCostPolicy!=CorridorCenterlineOptimizer.OriginalCostPolicy.HISTORICAL
                && (executedCostPolicies.containsKey(domain.track().id()) || executedCostPolicies.size()<MAX_COST_POLICY_DIAGNOSTICS))
            executedCostPolicies.put(domain.track().id(),domain.costPolicy());
    }

    /** Explicit R5 policy: historical correspondence first, then measured shoulders and certified gaps. */
    public static CorridorAwareTracker withTargetOwnedObservedShoulderDomain(CorridorCenterlineOptimizer optimizer,
        CorridorWorkingSchedule.BoundContext context,PreparedCorrespondencePolicy policy,double ordinaryRadiusMeters){
        if(!(ordinaryRadiusMeters>0)||!Double.isFinite(ordinaryRadiusMeters))throw new IllegalArgumentException("Finite ordinary radius required");
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(policy),java.util.Objects.requireNonNull(context),ordinaryRadiusMeters,true,true);
    }
    /** R5 identity remains explicit when missing native authority forbids observed restriction. */
    public static CorridorAwareTracker withTargetOwnedObservedShoulderDomainWithoutAuthority(CorridorCenterlineOptimizer optimizer,
        PreparedCorrespondencePolicy policy){
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(policy),null,Double.NaN,true,true);
    }

    /** R4 only: frozen native authority and physical request radius for geometric gap choices. */
    public static CorridorAwareTracker withTargetOwnedGapDomain(CorridorCenterlineOptimizer optimizer,
        CorridorWorkingSchedule.BoundContext context,PreparedCorrespondencePolicy policy,double ordinaryRadiusMeters){
        if(!(ordinaryRadiusMeters>0)||!Double.isFinite(ordinaryRadiusMeters))throw new IllegalArgumentException("Finite ordinary radius required");
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(policy),java.util.Objects.requireNonNull(context),ordinaryRadiusMeters,true);
    }

    /** R4 admission remains explicit when unavailable source authority forbids all extra states. */
    public static CorridorAwareTracker withTargetOwnedGapDomainWithoutAuthority(CorridorCenterlineOptimizer optimizer,
        PreparedCorrespondencePolicy policy){
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(policy),null,Double.NaN,true);
    }

    /** Bound public experiment; admission and inference share the actual frozen context token. */
    public static CorridorAwareTracker withTargetOwnedBridgeCorrespondence(CorridorCenterlineOptimizer optimizer,
        CorridorWorkingSchedule.BoundContext context,PreparedCorrespondencePolicy policy){
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(policy),java.util.Objects.requireNonNull(context));
    }

    /** Named opt-in correspondence experiment on the ordinary owned-apex tube only. */
    public static CorridorAwareTracker withTargetOwnedBridgeCorrespondence(CorridorCenterlineOptimizer optimizer,
        PreparedCorrespondencePolicy policy){
        return new CorridorAwareTracker(optimizer,new CorridorTubeBuilder(CorridorTubeBuilder.MotionPolicy.TARGET_OWNED_APEX),
            java.util.Objects.requireNonNull(policy));
    }

    /** Admission only; receives complete original domains and cannot rebuild an inference result. */
    @FunctionalInterface public interface PreparedCorrespondencePolicy{
        CorridorWorkingSchedule.Preparation prepare(CorridorCenterlineOptimizer.OriginalDomain original);
    }
    public Map<String,CorridorWorkingSchedule.Preparation> correspondencePreparations(){return Map.copyOf(preparations);}
    public Map<String,CorridorCenterlineOptimizer.PreparedOptimization> preparedOptimizations(){return Map.copyOf(preparedOptimizations);}
    /** Invocation-local constant-time lookup without copying the population of prepared results. */
    public java.util.Optional<CorridorCenterlineOptimizer.PreparedOptimization> preparedOptimization(String trackId){
        return java.util.Optional.ofNullable(preparedOptimizations.get(trackId));
    }

    /**
     * Converts complete scalar profiles into corridor-aware centerline candidates.
     *
     * @param profiles sampled heatmap profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @return candidates sorted by corridor evidence and optimizer cost
     */
    public List<CenterlineCandidate> track(
        List<RenderedHeatmapSampler.CrossSectionProfile> profiles,
        double sourcePixelSizePx
    ) {
        return trackDetailed(profiles, sourcePixelSizePx, JunctionContext.empty()).candidates();
    }

    /**
     * Converts complete scalar profiles into constrained corridor-aware candidates.
     *
     * @param profiles sampled heatmap profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param junctionContext endpoint and junction boundary conditions
     * @return candidates sorted by corridor evidence and optimizer cost
     */
    public List<CenterlineCandidate> track(
        List<RenderedHeatmapSampler.CrossSectionProfile> profiles,
        double sourcePixelSizePx,
        JunctionContext junctionContext
    ) {
        return trackDetailed(profiles, sourcePixelSizePx, junctionContext).candidates();
    }

    /**
     * Runs corridor tracking and retains intermediate decisions for diagnostics.
     *
     * @param profiles sampled heatmap profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @return candidates and intermediate corridor evidence
     */
    public TrackingResult trackDetailed(
        List<RenderedHeatmapSampler.CrossSectionProfile> profiles,
        double sourcePixelSizePx
    ) {
        return trackDetailed(profiles, sourcePixelSizePx, JunctionContext.empty());
    }

    /**
     * Runs constrained corridor tracking and retains intermediate decisions for diagnostics.
     *
     * @param profiles sampled heatmap profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param junctionContext endpoint and junction boundary conditions
     * @return candidates and intermediate corridor evidence
     */
    public TrackingResult trackDetailed(
        List<RenderedHeatmapSampler.CrossSectionProfile> profiles,
        double sourcePixelSizePx,
        JunctionContext junctionContext
    ) {
        return trackDetailed(profiles, sourcePixelSizePx, junctionContext, "");
    }

    /**
     * Runs constrained corridor tracking and labels its shared cleanup frame with the detector mode.
     *
     * @param profiles sampled heatmap profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param junctionContext endpoint and junction boundary conditions
     * @param detectorMode detector or scalar mapping identifier
     * @return candidates and intermediate corridor evidence
     */
    public TrackingResult trackDetailed(
        List<RenderedHeatmapSampler.CrossSectionProfile> profiles,
        double sourcePixelSizePx,
        JunctionContext junctionContext,
        String detectorMode
    ) {
        return trackDetailed(profiles, sourcePixelSizePx, junctionContext, detectorMode,
            GeometryCleanupConfig.disabled());
    }

    /**
     * Runs constrained tracking with slide-time ripple regularization settings.
     *
     * @param profiles sampled heatmap profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param junctionContext endpoint and junction boundary conditions
     * @param detectorMode detector or scalar mapping identifier
     * @param cleanupConfig immutable slide-time cleanup settings
     * @return candidates and intermediate corridor evidence
     */
    public TrackingResult trackDetailed(
        List<RenderedHeatmapSampler.CrossSectionProfile> profiles,
        double sourcePixelSizePx,
        JunctionContext junctionContext,
        String detectorMode,
        GeometryCleanupConfig cleanupConfig
    ) {
        return trackDetailed(profiles, sourcePixelSizePx, junctionContext, detectorMode,
            cleanupConfig, Double.NaN);
    }

    /**
     * Runs constrained tracking with a factual slide-time lateral ground scale.
     *
     * @param profiles sampled heatmap profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param junctionContext endpoint and junction boundary conditions
     * @param detectorMode detector or scalar mapping identifier
     * @param cleanupConfig immutable slide-time cleanup settings
     * @param groundMetersPerRasterPixel factual ground metres per sampled-raster pixel
     * @return candidates and intermediate corridor evidence
     */
    public TrackingResult trackDetailed(
        List<RenderedHeatmapSampler.CrossSectionProfile> profiles,
        double sourcePixelSizePx,
        JunctionContext junctionContext,
        String detectorMode,
        GeometryCleanupConfig cleanupConfig,
        double groundMetersPerRasterPixel
    ) {
        executedCostPolicies.clear();
        validatePhysicalProfileSequence(profiles);
        long extractionStart = System.nanoTime();
        List<CorridorProfile> corridorProfiles = extractor.extract(profiles, sourcePixelSizePx);
        long extractionNanos = System.nanoTime() - extractionStart;
        return trackExtracted(corridorProfiles, sourcePixelSizePx, junctionContext, detectorMode, cleanupConfig,
            groundMetersPerRasterPixel,
            Map.of(), List.of(),
            extractionNanos, 0L, null);
    }

    /**
     * Tracks a fine corridor using compatible L1/L2 observations as uncertainty-gated evidence.
     *
     * @param profileSet aligned L0/L1/L2 scalar profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param junctionContext endpoint and junction boundary conditions
     * @return candidates and complete multiscale diagnostics
     */
    public TrackingResult trackDetailed(
        MultiScaleProfileSet profileSet,
        double sourcePixelSizePx,
        JunctionContext junctionContext
    ) {
        return trackDetailed(profileSet, sourcePixelSizePx, junctionContext, "");
    }

    /**
     * Tracks a multi-scale corridor and labels its shared cleanup frame with the detector mode.
     *
     * @param profileSet aligned L0/L1/L2 scalar profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param junctionContext endpoint and junction boundary conditions
     * @param detectorMode detector or scalar mapping identifier
     * @return candidates and complete multiscale diagnostics
     */
    public TrackingResult trackDetailed(
        MultiScaleProfileSet profileSet,
        double sourcePixelSizePx,
        JunctionContext junctionContext,
        String detectorMode
    ) {
        return trackDetailed(profileSet, sourcePixelSizePx, junctionContext, detectorMode,
            GeometryCleanupConfig.disabled());
    }

    /**
     * Tracks multi-scale profiles with slide-time ripple regularization settings.
     *
     * @param profileSet aligned L0/L1/L2 scalar profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param junctionContext endpoint and junction boundary conditions
     * @param detectorMode detector or scalar mapping identifier
     * @param cleanupConfig immutable slide-time cleanup settings
     * @return candidates and complete multiscale diagnostics
     */
    public TrackingResult trackDetailed(
        MultiScaleProfileSet profileSet,
        double sourcePixelSizePx,
        JunctionContext junctionContext,
        String detectorMode,
        GeometryCleanupConfig cleanupConfig
    ) {
        return trackDetailed(profileSet, sourcePixelSizePx, junctionContext, detectorMode,
            cleanupConfig, Double.NaN);
    }

    /**
     * Runs multi-scale constrained tracking with a factual slide-time lateral ground scale.
     *
     * @param profileSet aligned L0/L1/L2 scalar profiles
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param junctionContext endpoint and junction boundary conditions
     * @param detectorMode detector or scalar mapping identifier
     * @param cleanupConfig immutable slide-time cleanup settings
     * @param groundMetersPerRasterPixel factual ground metres per sampled-raster pixel
     * @return candidates and complete multiscale diagnostics
     */
    public TrackingResult trackDetailed(
        MultiScaleProfileSet profileSet,
        double sourcePixelSizePx,
        JunctionContext junctionContext,
        String detectorMode,
        GeometryCleanupConfig cleanupConfig,
        double groundMetersPerRasterPixel
    ) {
        executedCostPolicies.clear();
        if (profileSet.levels().isEmpty()) {
            return trackDetailed(List.of(), sourcePixelSizePx, junctionContext, detectorMode,
                cleanupConfig, groundMetersPerRasterPixel);
        }
        for (MultiScaleProfileSet.ScaleProfileLevel level : profileSet.levels()) {
            validatePhysicalProfileSequence(level.profiles());
        }
        validateAlignedPhysicalSequences(profileSet);
        long extractionStart = System.nanoTime();
        List<List<CorridorProfile>> extractedLevels = profileSet.levels().stream()
            .map(level -> extractor.extract(level.profiles(), sourcePixelSizePx))
            .toList();
        long extractionNanos = System.nanoTime() - extractionStart;
        List<CorridorProfile> fine = extractedLevels.get(0);
        long associationStart = System.nanoTime();
        ScaleAssociation association = associateScales(profileSet, extractedLevels, sourcePixelSizePx);
        long associationNanos = System.nanoTime() - associationStart;
        return trackExtracted(fine, sourcePixelSizePx, junctionContext, detectorMode, cleanupConfig,
            groundMetersPerRasterPixel,
            association.evidence(), association.profiles(), extractionNanos, associationNanos, null);
    }

    /** Runs multi-scale tracking only when declared modern solver budgets admit the complete exact DP. */
    public TrackingResult trackDetailed(
        MultiScaleProfileSet profileSet,
        double sourcePixelSizePx,
        JunctionContext junctionContext,
        String detectorMode,
        GeometryCleanupConfig cleanupConfig,
        double groundMetersPerRasterPixel,
        TraceBudgets budgets
    ) {
        executedCostPolicies.clear();
        if (budgets == null) {
            throw new IllegalArgumentException("Corridor trace budgets are required");
        }
        if (profileSet.levels().isEmpty()) {
            return trackDetailed(profileSet, sourcePixelSizePx, junctionContext, detectorMode,
                cleanupConfig, groundMetersPerRasterPixel);
        }
        for (MultiScaleProfileSet.ScaleProfileLevel level : profileSet.levels()) {
            validatePhysicalProfileSequence(level.profiles());
        }
        validateAlignedPhysicalSequences(profileSet);
        var extracted = extractForTracking(profileSet, sourcePixelSizePx);
        return trackExtracted(extracted.fine(), sourcePixelSizePx, junctionContext, detectorMode, cleanupConfig,
            groundMetersPerRasterPixel, extracted.association().evidence(), extracted.association().profiles(),
            extracted.extractionNanos(), extracted.associationNanos(), budgets);
    }

    private record ExtractedTracks(List<CorridorProfile> fine, ScaleAssociation association,
            long extractionNanos, long associationNanos) { }

    private ExtractedTracks extractForTracking(MultiScaleProfileSet profileSet, double sourcePixelSizePx) {
        var scratch = memoryOwner == null ? null : memoryOwner.child("a-corridor-extraction");
        try {
            if (scratch != null) {
                long rows = 0, samples = 0;
                for (var level : profileSet.levels()) for (var profile : level.profiles()) {
                    rows++;
                    samples = Math.addExact(samples, profile.intensitySamples().size());
                }
                // Keep the existing peak preflight while the extractor and scale association allocate.
                scratch.reserve(Math.addExact(65536L,
                    Math.addExact(Math.multiplyExact(samples, 2048L), Math.multiplyExact(rows, 8192L))));
            }
            long extractionStart = System.nanoTime();
            List<List<CorridorProfile>> levels = profileSet.levels().stream()
                .map(level -> extractor.extract(level.profiles(), sourcePixelSizePx)).toList();
            long extractionNanos = System.nanoTime() - extractionStart;
            long associationStart = System.nanoTime();
            var association = associateScales(profileSet, levels, sourcePixelSizePx);
            long associationNanos = System.nanoTime() - associationStart;
            var retained = new ExtractedTracks(levels.get(0), association, extractionNanos, associationNanos);
            if (scratch != null) {
                scratch.replaceWithRetainedGroup(memoryOwner, retained, retainedExtractionBytes(levels, association));
            }
            return retained;
        } finally {
            if (scratch != null && !scratch.isClosed()) scratch.close();
        }
    }

    private static long retainedExtractionBytes(List<List<CorridorProfile>> levels, ScaleAssociation association) {
        // Borrowed cross-section data remains charged to the sampler. Charge each band and
        // its nested list values, all row/list/observation wrappers, and the scale map.
        long bytes = 65536L;
        for (var level : levels) for (var row : level) {
            bytes = Math.addExact(bytes, 512L);
            for (var band : row.bands()) {
                bytes = Math.addExact(bytes, 512L + 4L * band.id().length()
                    + 64L * band.nestedCentersPx().size());
                for (String child : band.childIds()) bytes = Math.addExact(bytes, 64L + 4L * child.length());
            }
        }
        for (var entry : association.evidence().entrySet()) {
            bytes = Math.addExact(bytes, 512L + 4L * entry.getKey().length()
                + 64L * entry.getValue().participatingLevels().size());
        }
        return bytes;
    }

    private void validatePhysicalProfileSequence(
        List<RenderedHeatmapSampler.CrossSectionProfile> profiles
    ) {
        double previous = -1.0;
        for (int index = 0; index < profiles.size(); index++) {
            double current = profiles.get(index).cumulativeGroundDistanceMeters();
            if (!Double.isFinite(current) || current < 0.0 || current + 1e-9 < previous) {
                throw new IllegalArgumentException(
                    "Corridor profile physical distances must be finite, non-negative, and monotonic at index "
                        + index + '.');
            }
            previous = current;
        }
    }

    private void validateAlignedPhysicalSequences(MultiScaleProfileSet profileSet) {
        List<RenderedHeatmapSampler.CrossSectionProfile> reference = profileSet.levelZeroProfiles();
        for (MultiScaleProfileSet.ScaleProfileLevel level : profileSet.levels()) {
            if (level.profiles().size() != reference.size()) {
                throw new IllegalArgumentException("Corridor scale levels must have identical profile counts.");
            }
            for (int index = 0; index < reference.size(); index++) {
                double expected = reference.get(index).cumulativeGroundDistanceMeters();
                double actual = level.profiles().get(index).cumulativeGroundDistanceMeters();
                if (Math.abs(expected - actual) > 1e-6) {
                    throw new IllegalArgumentException(
                        "Corridor scale levels must share one physical profile-distance sequence.");
                }
            }
        }
    }

    private TrackingResult trackExtracted(
        List<CorridorProfile> corridorProfiles,
        double sourcePixelSizePx,
        JunctionContext junctionContext,
        String detectorMode,
        GeometryCleanupConfig cleanupConfig,
        double groundMetersPerRasterPixel,
        Map<String, BandScaleEvidence> scaleEvidence,
        List<MultiScaleCorridorProfile> multiScaleProfiles,
        long extractionNanos,
        long scaleAssociationNanos,
        TraceBudgets budgets
    ) {
        executedCostPolicies.clear();
        optimizer.startSplitMoveTracking();
        splitMoveVisitedTracks = 0;
        if(preparedCorrespondence!=null || optimizer.splitMoveAccounting()){
            preparations.clear();preparedOptimizations.clear();preparationWork.clear();correspondenceDiscoveredTracks=java.util.OptionalInt.empty();
        }
        long trackingStart = System.nanoTime();
        List<CorridorTrack> elementary = tracker.track(corridorProfiles, sourcePixelSizePx, scaleEvidence);
        if(memoryOwner!=null) {
            long count=elementary.size(),rows=corridorProfiles.size();
            // All pair receipts, at most one compatible group per seed, per-group row contributors,
            // tubes, candidate/diagnostic maps and transient pair-comparison lists coexist.
            long perRow=Math.addExact(8192L,Math.addExact(Math.multiplyExact(512L,Math.multiplyExact(count,count)),Math.multiplyExact(2048L,count)));
            reserveMemory(Math.addExact(65536L,Math.multiplyExact(rows,perRow)));
        }
        CorridorGrouping.GroupingResult grouped = grouping.group(elementary, corridorProfiles, sourcePixelSizePx);
        if(preparedCorrespondence!=null || optimizer.splitMoveAccounting())
            correspondenceDiscoveredTracks=java.util.OptionalInt.of(grouped.tracks().size());
        if (budgets != null) {
            if(gapAdmissionPolicy || optimizer.splitMoveAccounting())enforceGapSolverBudgets(grouped.tracks().size(), corridorProfiles.size(), budgets);
            else enforceSolverBudgets(grouped.tracks().size(), corridorProfiles.size(), budgets);
        }
        long trackingNanos = System.nanoTime() - trackingStart;
        long optimizationStart = System.nanoTime();
        long correspondencePairWork=0,correspondenceTransitions=0;
        List<CenterlineCandidate> candidates = new ArrayList<>();
        Map<String, CorridorCenterlineOptimizer.OptimizationResult> optimizations = new LinkedHashMap<>();
        Map<String, LongitudinalCorridorTube> tubes = new LinkedHashMap<>();
        Map<String, BandScaleEvidence> effectiveScaleEvidence = parentScaleEvidence(grouped.tracks(), scaleEvidence);
        Map<String, SparseCorridorBundle> bundlesById = grouped.bundles().stream()
            .collect(java.util.stream.Collectors.toMap(SparseCorridorBundle::id, value -> value));
        Map<String,CorridorTrack> tracksById=observedShoulderPolicy?grouped.tracks().stream()
            .collect(java.util.stream.Collectors.toMap(CorridorTrack::id,value->value, (a,b)->{throw new IllegalArgumentException("Duplicate grouped track id");},LinkedHashMap::new)):Map.of();
        org.openstreetmap.josm.plugins.wayheatmaptracer.model.CleanupSamplingFrame cleanupFrame =
            CleanupEvidenceFactory.samplingFrame(
                detectorMode, corridorProfiles, sourcePixelSizePx, groundMetersPerRasterPixel);
        if (!CleanupEvidenceFactory.withinRetentionBudget(
            cleanupFrame, grouped.tracks().size(), corridorProfiles.size())) {
            cleanupFrame = new org.openstreetmap.josm.plugins.wayheatmaptracer.model.CleanupSamplingFrame(
                detectorMode, List.of(), groundMetersPerRasterPixel);
        }
        for (CorridorTrack track : grouped.tracks()) {
            if (optimizer.splitMoveAccounting()) splitMoveVisitedTracks++;
            LongitudinalCorridorTube tube = tubeBuilder.build(
                track, corridorProfiles, sourcePixelSizePx, effectiveScaleEvidence);
            CorridorCenterlineOptimizer.OptimizationResult optimized;
            CorridorCenterlineOptimizer.PreparedOptimization prepared=null;
            GapDomainDisposition gapDisposition=null;
            if(preparedCorrespondence==null){
                optimized=optimizer.optimize(track,corridorProfiles,sourcePixelSizePx,junctionContext,
                    effectiveScaleEvidence,tube,cleanupConfig);
            }else{
                optimizer.startTrackPreparation();
                var domainOwner = memoryOwner == null ? null : memoryOwner.child("a-track-domain");
                try{
                if(!cleanupConfig.isDisabled())throw new IllegalArgumentException("Prepared correspondence requires cleanup Off");
                var limits=budgets==null?TraceBudgets.defaults():budgets;
                if(correspondencePairWork>=limits.maximumPairVisits()||correspondenceTransitions>=limits.maximumTransitions())
                    throw new CorridorResourceLimitException("Prepared correspondence cumulative work cap", CorridorResourceLimitException.Stage.CUMULATIVE_WORK, CorridorResourceLimitException.Reason.CUMULATIVE_WORK_CAP, java.util.Map.of(CorridorResourceLimitException.Metric.CONSUMED_PAIR_WORK,correspondencePairWork, CorridorResourceLimitException.Metric.LIMIT_PAIRS,limits.maximumPairVisits(), CorridorResourceLimitException.Metric.CONSUMED_TRANSITIONS,correspondenceTransitions, CorridorResourceLimitException.Metric.LIMIT_TRANSITIONS,limits.maximumTransitions()));
                var remaining=new TraceBudgets(limits.maximumStatesPerProfile(),limits.maximumPairVisits()-correspondencePairWork,
                    limits.maximumTransitions()-correspondenceTransitions,limits.maximumRawAlternatives(),limits.maximumDistinctAlternatives());
                var original=optimizer.prepareOriginalDomain(track,corridorProfiles,sourcePixelSizePx,
                    junctionContext,effectiveScaleEvidence,tube,remaining,correspondenceContext,domainOwner);
                var currentLimits=original.budgets();
                var admission=preparedCorrespondence.prepare(original);
                preparations.put(track.id(),admission);
                long spent=Math.addExact(admission.contactTests(),admission.pairTests());
                correspondencePairWork=Math.addExact(correspondencePairWork,spent);
                if("RESOURCE_LIMIT".equals(admission.status()))throw new CorridorResourceLimitException("Prepared admission work cap", CorridorResourceLimitException.Stage.PREPARED_ADMISSION, CorridorResourceLimitException.Reason.ADMISSION_RESOURCE_LIMIT, java.util.Map.of(CorridorResourceLimitException.Metric.CONSUMED_CONTACT_TESTS,admission.contactTests(), CorridorResourceLimitException.Metric.CONSUMED_PAIR_TESTS,admission.pairTests()));
                if("NO_TRIGGER".equals(admission.status())||admission.status().startsWith("REFUSED_")&&!admission.status().contains("BINDING")){
                    if(spent>=currentLimits.maximumPairVisits())throw new CorridorResourceLimitException("Prepared admission exhausted pair work", CorridorResourceLimitException.Stage.PREPARED_ADMISSION, CorridorResourceLimitException.Reason.PAIR_WORK_CAP, java.util.Map.of(CorridorResourceLimitException.Metric.CONSUMED_CONTACT_TESTS,admission.contactTests(), CorridorResourceLimitException.Metric.CONSUMED_PAIR_TESTS,admission.pairTests(), CorridorResourceLimitException.Metric.LIMIT_PAIRS,currentLimits.maximumPairVisits()));
                    var solveLimits=new TraceBudgets(currentLimits.maximumStatesPerProfile(),currentLimits.maximumPairVisits()-spent,
                        currentLimits.maximumTransitions(),currentLimits.maximumRawAlternatives(),currentLimits.maximumDistinctAlternatives());
                    original=CorridorCenterlineOptimizer.withBudgets(original,solveLimits);
                    if(observedShoulderPolicy){
                        original=optimizer.prepareObservedShoulderDomain(original,tracksById,
                            java.util.Optional.ofNullable(bundlesById.get(track.id())),domainOwner);
                        correspondencePairWork=Math.addExact(correspondencePairWork,original.observedPlan().orElseThrow().work().admissionUnits());
                    }
                    if(gapAdmissionPolicy && correspondenceContext!=null){
                        original=optimizer.prepareGapDomain(original,gapRadiusMeters,domainOwner);
                        correspondencePairWork=Math.addExact(correspondencePairWork,original.gapPlan().orElseThrow().work().admissionUnits());
                    }
                    if(requestedOriginalCostPolicy!=CorridorCenterlineOptimizer.OriginalCostPolicy.HISTORICAL)
                        original=CorridorCenterlineOptimizer.withNonAdmittedCostPolicy(original,admission,requestedOriginalCostPolicy);
                    original=reserveCostPolicyMetadata(original);
                    recordCostPolicy(original);
                    optimized=optimizer.optimizeOriginalDomain(original);
                }
                else if(admission.admitted()){
                    if(gapAdmissionPolicy)gapDisposition=GapDomainDisposition.SKIPPED_OWNED_CORRESPONDENCE_PRIORITY;
                    original=reserveCostPolicyMetadata(original);
                    try{prepared=optimizer.optimizePrepared(original,admission);}
                    finally{
                        if(!optimizer.preparedWork().outcome().equals("BINDING_REFUSED")
                                && !optimizer.preparedWork().outcome().equals("BINDING_OR_EXECUTION_FAILURE"))
                            recordCostPolicy(original);
                    }
                    preparedOptimizations.put(track.id(),prepared);optimized=prepared.geometry();
                }else{throw new IllegalArgumentException("Terminal correspondence admission failure: "+admission.status());}
                correspondencePairWork=Math.addExact(correspondencePairWork,optimized.adjacentGeometryEntries());
                correspondenceTransitions=Math.addExact(correspondenceTransitions,optimized.transitionEvaluations());
                }catch(java.util.concurrent.CancellationException cancelled){
                    if(cancelled instanceof CorridorWorkingSchedule.PreparationCancelledException partial)preparations.put(track.id(),partial.spent());
                    optimizer.preparationFailed("CANCELLED");throw cancelled;
                }catch(org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger.ResourceLimitException limited){
                    optimizer.preparationFailed("RESOURCE_LIMIT");throw limited;
                }catch(CorridorResourceLimitException|CorridorCenterlineOptimizer.HardGeometryResourceLimitException limited){
                    optimizer.preparationFailed("RESOURCE_LIMIT");throw limited;
                }catch(IllegalArgumentException corrupt){
                    if(!optimizer.preparedWork().outcome().equals("BINDING_REFUSED"))optimizer.preparationFailed("BINDING_OR_EXECUTION_FAILURE");
                    throw corrupt;
                }finally{
                    var admittedPreparation=preparations.get(track.id());
                    if(observedShoulderPolicy && admittedPreparation!=null && admittedPreparation.admitted())
                        optimizer.observedCorrespondencePriority();
                    var work = optimizer.preparedWork();
                    var receipt = new TrackPreparationWork(work, java.util.Optional.ofNullable(admittedPreparation),
                        optimizer.hardGeometryWork(), optimizer.preparedAdjacentObjectiveEntries(),
                        java.util.Optional.ofNullable(gapDisposition));
                    // A bridge certificate borrows the original rows and retains its edges.
                    // For the original solver, only the measured diagnostic rows escape.
                    if (domainOwner != null && (admittedPreparation == null || admittedPreparation.domain() == null)) {
                        long diagnosticBytes = trackDomainDiagnosticBytes(work);
                        if (diagnosticBytes == 0) domainOwner.close();
                        else domainOwner.replaceWithRetainedGroup(memoryOwner, receipt, diagnosticBytes);
                    }
                    preparationWork.put(track.id(), receipt);
                }
            }
            if (optimized.offsetsPx().isEmpty()) {
                if (optimized.disposition() == CorridorCenterlineOptimizer.SolverDisposition.NO_LEGAL_PATH) {
                    optimizations.put(track.id(), optimized);
                    tubes.put(track.id(), tube);
                }
                continue;
            }
            SparseCorridorBundle bundle = bundlesById.get(track.id());
            CorridorCoverage coverage = coverageCalculator.calculate(
                track, corridorProfiles, prepared==null?optimized.endpointApproaches():prepared.originalEndpointApproaches(), bundle);
            CandidateEvidence evidence = evidence(track, corridorProfiles, optimized, effectiveScaleEvidence, coverage,
                bundle,prepared==null?optimized.inCorridorFraction():prepared.observationInCorridorFraction());
            double normalizedCost = optimized.totalCost() / Math.max(1, corridorProfiles.size());
            double score = 2.0 * evidence.signalExistenceConfidence()
                + evidence.localizationConfidence()
                + evidence.supportRatio()
                + optimized.longitudinalStability()
                + evidence.inCorridorFraction()
                - normalizedCost * 0.25;
            var cleanupEvidence=prepared==null?CleanupEvidenceFactory.candidateEvidence(
                cleanupFrame,track,tube,coverage.complete(),corridorProfiles.size()):
                org.openstreetmap.josm.plugins.wayheatmaptracer.model.CandidateCleanupEvidence.skipped(
                    cleanupFrame,List.of(),org.openstreetmap.josm.plugins.wayheatmaptracer.model.CleanupEvidenceStatus.MISALIGNED_CANDIDATE_ROWS);
            candidates.add(new CenterlineCandidate(track.id(), score, optimized.screenPoints(), optimized.offsetsPx())
                .withEvidence(evidence)
                .withCleanupEvidence(cleanupEvidence));
            optimizations.put(track.id(), optimized);
            tubes.put(track.id(), tube);
        }
        List<CenterlineCandidate> sorted = candidates.stream()
            .sorted(Comparator.comparingDouble(CenterlineCandidate::score).reversed())
            .toList();
        long candidateCleanupBytes = sorted.stream()
            .mapToLong(candidate -> candidate.cleanupEvidence().estimatedCandidateBytes()).sum();
        Map<org.openstreetmap.josm.plugins.wayheatmaptracer.model.CleanupEvidenceStatus, Long> cleanupStatuses =
            sorted.stream().collect(java.util.stream.Collectors.groupingBy(
                candidate -> candidate.cleanupEvidence().status(), LinkedHashMap::new,
                java.util.stream.Collectors.counting()));
        PluginLog.verbose(
            "Cleanup evidence detector='%s': shared=%d bytes, candidateRows=%d bytes, cap=%d bytes, statuses=%s.",
            detectorMode, cleanupFrame.estimatedBytes(), candidateCleanupBytes,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.CleanupSamplingFrame.MAX_ESTIMATED_BYTES,
            cleanupStatuses);
        long optimizationNanos = System.nanoTime() - optimizationStart;
        return new TrackingResult(sorted, corridorProfiles, grouped.tracks(), grouped.decisions(), grouped.bundles(), optimizations,
            tubes, multiScaleProfiles, effectiveScaleEvidence, sourcePixelSizePx,
            new TrackingTiming(extractionNanos, scaleAssociationNanos, trackingNanos, optimizationNanos));
    }

    record DeclaredGapSolverWork(long pairs,long transitions) { }
    static DeclaredGapSolverWork gapSolverWork(int trackCount,int profileCount){
        if(trackCount<0||profileCount<0)throw new IllegalArgumentException("Nonnegative inventory required");
        long s=CorridorOptimizationParameters.defaults().maxOffsetStates(),square=Math.multiplyExact(s,s);
        long pairs=profileCount<=1?s:Math.multiplyExact(profileCount-1L,square);
        long transitions=profileCount<=1?s:Math.addExact(square,Math.multiplyExact(profileCount-2L,Math.multiplyExact(square,s)));
        return new DeclaredGapSolverWork(Math.multiplyExact(trackCount,pairs),Math.multiplyExact(trackCount,transitions));
    }
    /** Conservative adjacent-pair inventory and DP transition inventory have distinct units. */
    static void enforceGapSolverBudgets(int trackCount,int profileCount,TraceBudgets budgets){
        int states=CorridorOptimizationParameters.defaults().maxOffsetStates();
        try{
            var work=gapSolverWork(trackCount,profileCount);
            if(states>budgets.maximumStatesPerProfile()||trackCount>budgets.maximumRawAlternatives()
                ||work.pairs()>budgets.maximumPairVisits()||work.transitions()>budgets.maximumTransitions())
                throw new CorridorResourceLimitException("R4 declared solver work cap",trackCount,
                    CorridorResourceLimitException.Stage.TRACKER_ADMISSION,CorridorResourceLimitException.Reason.DECLARED_WORK_CAP,
                    Map.of(CorridorResourceLimitException.Metric.DECLARED_STATES,(long)states,
                        CorridorResourceLimitException.Metric.LIMIT_STATES,(long)budgets.maximumStatesPerProfile(),
                        CorridorResourceLimitException.Metric.OBSERVED_TRACKS,(long)trackCount,
                        CorridorResourceLimitException.Metric.LIMIT_RAW_ALTERNATIVES,(long)budgets.maximumRawAlternatives(),
                        CorridorResourceLimitException.Metric.DECLARED_PAIRS,work.pairs(),CorridorResourceLimitException.Metric.LIMIT_PAIRS,budgets.maximumPairVisits(),
                        CorridorResourceLimitException.Metric.DECLARED_TRANSITIONS,work.transitions(),CorridorResourceLimitException.Metric.LIMIT_TRANSITIONS,budgets.maximumTransitions()));
        }catch(ArithmeticException overflow){throw new CorridorResourceLimitException("R4 solver bound overflow",trackCount,
            CorridorResourceLimitException.Stage.TRACKER_ADMISSION,CorridorResourceLimitException.Reason.ARITHMETIC_OVERFLOW,Map.of());}
    }

    private static void enforceSolverBudgets(int trackCount, int profileCount, TraceBudgets budgets) {
        int maximumStates = CorridorOptimizationParameters.defaults().maxOffsetStates();
        try {
            long statesSquared = Math.multiplyExact((long) maximumStates, maximumStates);
            long statesCubed = Math.multiplyExact(statesSquared, maximumStates);
            long transitionsPerTrack = profileCount <= 1 ? maximumStates
                : Math.addExact(statesSquared,
                    Math.multiplyExact(Math.max(0L, profileCount - 2L), statesCubed));
            long maximumTransitions = Math.multiplyExact((long) trackCount, transitionsPerTrack);
            if (maximumStates > budgets.maximumStatesPerProfile()
                    || trackCount > budgets.maximumRawAlternatives()
                    || maximumTransitions > budgets.maximumTransitions()
                    || maximumTransitions > budgets.maximumPairVisits()) {
                throw new CorridorResourceLimitException(
                    "declared budgets cannot admit the complete corridor optimizer state space",
                    trackCount, CorridorResourceLimitException.Stage.TRACKER_ADMISSION,
                    CorridorResourceLimitException.Reason.DECLARED_WORK_CAP,
                    java.util.Map.of(CorridorResourceLimitException.Metric.DECLARED_STATES,(long)maximumStates,
                        CorridorResourceLimitException.Metric.LIMIT_STATES,(long)budgets.maximumStatesPerProfile(),
                        CorridorResourceLimitException.Metric.OBSERVED_TRACKS,(long)trackCount,
                        CorridorResourceLimitException.Metric.LIMIT_RAW_ALTERNATIVES,(long)budgets.maximumRawAlternatives(),
                        CorridorResourceLimitException.Metric.DECLARED_TRANSITIONS,maximumTransitions,
                        CorridorResourceLimitException.Metric.LIMIT_TRANSITIONS,budgets.maximumTransitions(),
                        CorridorResourceLimitException.Metric.LIMIT_PAIRS,budgets.maximumPairVisits()));
            }
        } catch (ArithmeticException exception) {
            throw new CorridorResourceLimitException(
                "corridor optimizer bound overflowed", trackCount, CorridorResourceLimitException.Stage.TRACKER_ADMISSION,
                CorridorResourceLimitException.Reason.ARITHMETIC_OVERFLOW, java.util.Map.of());
        }
    }

    private static long trackDomainDiagnosticBytes(CorridorCenterlineOptimizer.PreparedWork work) {
        long bytes = 0L;
        if (work.gapWork().isPresent()) {
            for (var row : work.gapWork().orElseThrow().rows())
                bytes = Math.addExact(bytes, 256L + 64L * row.addedOffsets().size());
        }
        if (work.observedWork().isPresent()) {
            for (var row : work.observedWork().orElseThrow().rows())
                bytes = Math.addExact(bytes, 256L + 64L * row.removedOffsets().size());
        }
        return bytes;
    }

    private Map<String, BandScaleEvidence> parentScaleEvidence(
        List<CorridorTrack> tracks,
        Map<String, BandScaleEvidence> childEvidence
    ) {
        Map<String, BandScaleEvidence> result = new LinkedHashMap<>(childEvidence);
        for (CorridorTrack track : tracks) {
            if (!track.parent()) {
                continue;
            }
            for (CorridorTrackPoint point : track.points().values()) {
                List<BandScaleEvidence> contributors = point.band().childIds().stream()
                    .map(id -> childEvidence.get(CorridorCenterlineOptimizer.scaleEvidenceKey(
                        point.profileIndex(), id)))
                    .filter(java.util.Objects::nonNull).toList();
                if (contributors.isEmpty()) {
                    continue;
                }
                double persistence = contributors.stream().mapToDouble(BandScaleEvidence::scalePersistence)
                    .average().orElse(0.0);
                List<Integer> levels = contributors.stream().flatMap(value -> value.participatingLevels().stream())
                    .distinct().sorted().toList();
                boolean conflict = contributors.stream().anyMatch(BandScaleEvidence::scaleConflict);
                boolean parentMerge = contributors.stream().anyMatch(BandScaleEvidence::parentMerge);
                result.put(CorridorCenterlineOptimizer.scaleEvidenceKey(
                    point.profileIndex(), point.band().id()),
                    new BandScaleEvidence(persistence, Double.NaN, Double.NaN, levels, conflict, parentMerge));
            }
        }
        return Map.copyOf(result);
    }

    private CandidateEvidence evidence(CorridorTrack track,List<CorridorProfile> profiles,
        CorridorCenterlineOptimizer.OptimizationResult optimized,Map<String,BandScaleEvidence> scaleEvidence,
        CorridorCoverage coverage,SparseCorridorBundle bundle){
        return evidence(track,profiles,optimized,scaleEvidence,coverage,bundle,optimized.inCorridorFraction());
    }

    private CandidateEvidence evidence(
        CorridorTrack track,
        List<CorridorProfile> profiles,
        CorridorCenterlineOptimizer.OptimizationResult optimized,
        Map<String, BandScaleEvidence> scaleEvidence,
        CorridorCoverage coverage,
        SparseCorridorBundle bundle,
        double observationInCorridorFraction
    ) {
        int supported = bundle == null ? track.points().size() : bundle.directUnionProfileCount();
        int empty = Math.max(0, profiles.size() - supported);
        int maxEmpty = maximumEmptyRun(track, bundle, profiles.size());
        List<CorridorTrackPoint> evidencePoints = track.points().values().stream()
            .filter(point -> bundle == null || point.support() == CorridorPointSupport.DIRECT_UNION).toList();
        double totalIntensity = evidencePoints.stream()
            .mapToDouble(point -> point.band().peakIntensity())
            .sum();
        double meanIntensity = supported == 0 ? 0.0 : totalIntensity / supported;
        double meanExistence = evidencePoints.stream()
            .mapToDouble(point -> point.band().signalExistenceConfidence())
            .average().orElse(0.0);
        double meanLocalization = evidencePoints.stream()
            .mapToDouble(point -> point.band().localizationConfidence())
            .average().orElse(0.0);
        double meanGradient = evidencePoints.stream()
            .mapToDouble(point -> point.band().gradientStrength())
            .average().orElse(0.0);
        double meanSnr = evidencePoints.stream()
            .mapToDouble(point -> Math.max(0.0, point.band().peakIntensity() - point.band().noiseFloor()))
            .average().orElse(0.0);
        double ambiguity = bundle != null && "ambiguous".equals(bundle.classification()) ? 1.0 : 0.0;
        double meanPersistence = evidencePoints.stream()
            .map(point -> scaleEvidence.get(CorridorCenterlineOptimizer.scaleEvidenceKey(
                point.profileIndex(), point.band().id())))
            .filter(java.util.Objects::nonNull)
            .mapToDouble(BandScaleEvidence::scalePersistence)
            .average().orElse(0.0);
        double conflictFraction = supported == 0 ? 0.0 : evidencePoints.stream()
            .map(point -> scaleEvidence.get(CorridorCenterlineOptimizer.scaleEvidenceKey(
                point.profileIndex(), point.band().id())))
            .filter(java.util.Objects::nonNull)
            .filter(BandScaleEvidence::scaleConflict)
            .count() / (double) supported;
        double normalizedCost = optimized.totalCost() / Math.max(1, profiles.size());
        return new CandidateEvidence(
            "",
            profiles.size(),
            supported,
            empty,
            maxEmpty,
            totalIntensity,
            meanIntensity,
            meanGradient,
            optimized.longitudinalStability(),
            meanSnr,
            ambiguity,
            meanExistence,
            meanLocalization,
            normalizedCost,
            observationInCorridorFraction,
            meanPersistence,
            conflictFraction,
            optimized.quality(),
            coverage,
            List.of()
        );
    }

    private ScaleAssociation associateScales(
        MultiScaleProfileSet profileSet,
        List<List<CorridorProfile>> extractedLevels,
        double sourcePixelSizePx
    ) {
        List<MultiScaleCorridorProfile> diagnostics = new ArrayList<>();
        Map<String, BandScaleEvidence> evidence = new LinkedHashMap<>();
        List<CorridorProfile> fineProfiles = extractedLevels.get(0);
        for (int profileIndex = 0; profileIndex < fineProfiles.size(); profileIndex++) {
            List<ScaleCorridorObservation> observations = new ArrayList<>();
            for (int levelIndex = 0; levelIndex < extractedLevels.size(); levelIndex++) {
                CorridorProfile profile = extractedLevels.get(levelIndex).get(profileIndex);
                MultiScaleProfileSet.ScaleProfileLevel level = profileSet.levels().get(levelIndex);
                observations.add(new ScaleCorridorObservation(level.level(), level.reduction(),
                    level.effectiveSigmaL0(), profile.source().anchorWithinRaster(), profile.bands()));
            }
            diagnostics.add(new MultiScaleCorridorProfile(profileIndex, observations));
            for (CorridorBand fineBand : fineProfiles.get(profileIndex).bands()) {
                evidence.put(CorridorCenterlineOptimizer.scaleEvidenceKey(profileIndex, fineBand.id()),
                    associateBand(fineBand, fineProfiles.get(profileIndex).bands(), observations,
                        sourcePixelSizePx));
            }
        }
        return new ScaleAssociation(Map.copyOf(evidence), List.copyOf(diagnostics));
    }

    private BandScaleEvidence associateBand(
        CorridorBand fineBand,
        List<CorridorBand> fineBands,
        List<ScaleCorridorObservation> observations,
        double sourcePixelSizePx
    ) {
        double persistence = 0.50;
        double weightedCenter = 0.0;
        double centerWeight = 0.0;
        double uncertainty = 0.0;
        boolean conflict = false;
        boolean parentMerge = false;
        List<Integer> participating = new ArrayList<>(List.of(0));
        for (int level = 1; level < observations.size(); level++) {
            ScaleCorridorObservation observation = observations.get(level);
            List<CorridorBand> matches = observation.bands().stream()
                .filter(coarse -> compatible(fineBand, coarse, sourcePixelSizePx))
                .sorted(Comparator.comparingDouble(coarse -> Math.abs(
                    coarse.centerOffsetPx() - fineBand.centerOffsetPx())))
                .toList();
            if (matches.isEmpty()) {
                conflict |= !observation.bands().isEmpty();
                continue;
            }
            CorridorBand match = matches.get(0);
            double levelWeight = level == 1 ? 0.35 : 0.15;
            persistence += levelWeight;
            participating.add(level);
            long fineChildren = fineBands.stream().filter(fine -> compatible(fine, match, sourcePixelSizePx)).count();
            boolean merged = match.parentHypothesis() || fineChildren > 1;
            parentMerge |= merged;
            if (!merged) {
                weightedCenter += levelWeight * match.centerOffsetPx();
                centerWeight += levelWeight;
                uncertainty = Math.max(uncertainty, match.uncertaintyPx());
            }
        }
        return new BandScaleEvidence(persistence,
            centerWeight <= 0.0 ? Double.NaN : weightedCenter / centerWeight,
            centerWeight <= 0.0 ? Double.NaN : Math.max(sourcePixelSizePx * 0.5, uncertainty),
            participating, conflict, parentMerge);
    }

    private boolean compatible(CorridorBand fine, CorridorBand coarse, double sourcePixelSizePx) {
        double overlap = Math.max(0.0, Math.min(fine.shoulderMaxPx(), coarse.shoulderMaxPx())
            - Math.max(fine.shoulderMinPx(), coarse.shoulderMinPx()));
        double narrower = Math.max(1e-9, Math.min(fine.shoulderWidthPx(), coarse.shoulderWidthPx()));
        double centerLimit = Math.max(0.5 * sourcePixelSizePx, fine.uncertaintyPx() + coarse.uncertaintyPx());
        return overlap / narrower >= 0.50
            || Math.abs(fine.centerOffsetPx() - coarse.centerOffsetPx()) <= centerLimit;
    }

    private int maximumEmptyRun(CorridorTrack track, SparseCorridorBundle bundle, int profileCount) {
        int maximum = 0;
        int current = 0;
        for (int i = 0; i < profileCount; i++) {
            CorridorTrackPoint point = track.points().get(i);
            if (point != null && (bundle == null || point.support() == CorridorPointSupport.DIRECT_UNION)) {
                current = 0;
            } else {
                maximum = Math.max(maximum, ++current);
            }
        }
        return maximum;
    }

    /**
     * Complete corridor-aware tracking output retained for debug serialization.
     *
     * @param candidates optimized centerline candidates
     * @param profiles extracted corridor profiles
     * @param tracks elementary and parent tracks
     * @param groupingDecisions pairwise lane/carriageway interpretation evidence
     * @param sparseBundles explicit sparse parent evidence
     * @param optimizations optimizer output keyed by track id
     * @param tubes robust longitudinal evidence keyed by track id
     * @param multiScaleProfiles extracted L0/L1/L2 observations
     * @param scaleEvidence fine-band scale associations keyed by profile and band id
     * @param sourcePixelSizePx source heatmap pixel size in sampled-raster pixels
     * @param timing observational phase timings that never affect candidate decisions
     */
    public record TrackingResult(
        List<CenterlineCandidate> candidates,
        List<CorridorProfile> profiles,
        List<CorridorTrack> tracks,
        List<CorridorGrouping.GroupingDecision> groupingDecisions,
        List<SparseCorridorBundle> sparseBundles,
        Map<String, CorridorCenterlineOptimizer.OptimizationResult> optimizations,
        Map<String, LongitudinalCorridorTube> tubes,
        List<MultiScaleCorridorProfile> multiScaleProfiles,
        Map<String, BandScaleEvidence> scaleEvidence,
        double sourcePixelSizePx,
        TrackingTiming timing
    ) {
        /** Makes diagnostic result collections immutable. */
        public TrackingResult {
            candidates = List.copyOf(candidates);
            profiles = List.copyOf(profiles);
            tracks = List.copyOf(tracks);
            groupingDecisions = List.copyOf(groupingDecisions);
            sparseBundles = List.copyOf(sparseBundles);
            optimizations = Map.copyOf(optimizations);
            tubes = Map.copyOf(tubes);
            multiScaleProfiles = List.copyOf(multiScaleProfiles);
            scaleEvidence = Map.copyOf(scaleEvidence);
            timing = java.util.Objects.requireNonNull(timing);
        }
    }

    /**
     * Observational corridor phase timings in nanoseconds.
     *
     * @param extractionNanos scalar-profile corridor extraction
     * @param scaleAssociationNanos cross-scale association
     * @param trackingAndGroupingNanos longitudinal tracking and grouping
     * @param optimizationNanos exact optimization, evidence, and candidate construction
     */
    public record TrackingTiming(
        long extractionNanos,
        long scaleAssociationNanos,
        long trackingAndGroupingNanos,
        long optimizationNanos
    ) {
        /** Rejects negative timer values. */
        public TrackingTiming {
            if (extractionNanos < 0L || scaleAssociationNanos < 0L
                || trackingAndGroupingNanos < 0L || optimizationNanos < 0L) {
                throw new IllegalArgumentException("Corridor timing values must be non-negative");
            }
        }
    }

    private record ScaleAssociation(
        Map<String, BandScaleEvidence> evidence,
        List<MultiScaleCorridorProfile> profiles
    ) {
    }
}
