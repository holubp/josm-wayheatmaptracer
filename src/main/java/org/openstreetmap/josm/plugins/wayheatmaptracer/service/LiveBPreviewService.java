package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.swing.SwingUtilities;

import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CenterlineCandidate;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceCorrelationGroup;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceFieldLineage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceResolution;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.LocalMetricFrame;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricRasterGrid;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricRegion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.NetworkSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.PrimitiveKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ProfileChainage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoveryPermissions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SelectionContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceBudgets;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesisSet;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceRequest;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.RasterEvidenceCapture;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.SupportedInputRasterTransform;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.Candidate;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.OperationTicket;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.Stage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementSession;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementReviewRoot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementRootAuthority;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBPipeline;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBProductionRunner;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBParentAdmission;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBModernResultAdapter;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.JunctionAuthorityBounds;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.ManualJunctionEligibility;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.SelectedSegmentNodeAuthority;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.SelectedSegmentNodeAuthority.NodeAuthorityReason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.SelectedWayIntervalPartitioner;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.Accounted;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CorridorEngineAdapter;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernCandidateAdapter;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernTracePipeline;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.IntervalTraceBatch;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.IntervalTraceRequestFactory;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.TraceWorkUsage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.MetricCorridorRegion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.EvidenceModelParameters;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.ProbabilisticProfileFactory;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.ProbabilisticTraceEngine;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.PluginLog;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.VisibleSourceEpoch;

/** Detached live producer for the supported modern alignment engines. */
public final class LiveBPreviewService {
    private final RasterEvidenceCapture evidenceCapture;
    private final boolean currentCaptures;

    /** Preserves detached callers' and frozen benchmark capture policies. */
    public LiveBPreviewService() {
        this(new RasterEvidenceCapture());
    }

    LiveBPreviewService(RasterEvidenceCapture evidenceCapture) {
        this(evidenceCapture, false);
    }

    private LiveBPreviewService(RasterEvidenceCapture evidenceCapture, boolean currentCaptures) {
        this.evidenceCapture = Objects.requireNonNull(evidenceCapture, "evidenceCapture");
        this.currentCaptures = currentCaptures;
    }

    /** Creates the ordinary interactive capture policy for current modern engines. */
    public static LiveBPreviewService current() {
        return new LiveBPreviewService(new RasterEvidenceCapture(), true);
    }
    private static final double WEB_MERCATOR_RADIUS = 6_378_137.0;
    private static final double MAXIMUM_JUNCTION_RELOCATION_METERS = 20.0;
    private static final String FIELD = "selected-visible-source";

    /** Immutable visible-render pixels and exact slide-time sampling metadata. */
    public record VisibleRaster(int width, int height, int[] argb,
            double minimumEast, double minimumNorth, double maximumEast, double maximumNorth,
            double projectionUnitsPerViewPixel, double groundMetersPerViewPixel,
            OptionalDouble nativePitchMeters, String sourceIdentity, String projectionCode,
            VisibleSourceEpoch.Receipt sourceReceipt) {
        public VisibleRaster(int width, int height, int[] argb,
                double minimumEast, double minimumNorth, double maximumEast, double maximumNorth,
                double projectionUnitsPerViewPixel, double groundMetersPerViewPixel,
                OptionalDouble nativePitchMeters, String sourceIdentity, String projectionCode) {
            this(width, height, argb, minimumEast, minimumNorth, maximumEast, maximumNorth,
                projectionUnitsPerViewPixel, groundMetersPerViewPixel, nativePitchMeters,
                sourceIdentity, projectionCode, null);
        }
        public VisibleRaster {
            nativePitchMeters = nativePitchMeters == null ? OptionalDouble.empty() : nativePitchMeters;
            long pixels = (long) width * height;
            if (width < 2 || height < 2 || pixels > Integer.MAX_VALUE || argb == null
                    || argb.length != pixels || !finite(minimumEast, minimumNorth, maximumEast,
                            maximumNorth, projectionUnitsPerViewPixel, groundMetersPerViewPixel)
                    || minimumEast >= maximumEast || minimumNorth >= maximumNorth
                    || projectionUnitsPerViewPixel <= 0.0 || groundMetersPerViewPixel <= 0.0
                    || nativePitchMeters.isPresent() && (!Double.isFinite(nativePitchMeters.getAsDouble())
                            || nativePitchMeters.getAsDouble() <= 0.0)
                    || sourceIdentity == null || sourceIdentity.isBlank()
                    || projectionCode == null || projectionCode.isBlank()) {
                throw new IllegalArgumentException("Visible preview raster metadata is incomplete");
            }
            if (!matchesRenderedDimension(width, maximumEast - minimumEast,
                    projectionUnitsPerViewPixel)
                    || !matchesRenderedDimension(height, maximumNorth - minimumNorth,
                            projectionUnitsPerViewPixel)) {
                throw new IllegalArgumentException(
                        "Visible preview raster dimensions do not match its bounds and view scale");
            }
            argb = argb.clone();
        }
        @Override public int[] argb() { return argb.clone(); }
        BufferedImage image() {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, width, height, argb, 0, width);
            return image;
        }
    }

    /** Complete detached worker input captured on the EDT. */
    public record Captured(VisibleRaster raster, ManagedModernPreviewSource.Raster managedRaster,
            NetworkSnapshotCapture.Specification specification,
            NetworkSnapshot network, List<GeographicPoint> sourceGeographic,
            List<MetricPoint> sourceMetric, MetricRasterGrid outputGrid,
            String palette, double searchRadiusMeters, double sampleStepMeters,
            String settingsHash, String parameterHash, GeometryCleanupConfig cleanup,
            AlignmentMode geometryMode, TrackerMode engine, String projectionCode,
            ManualJunctionEligibility.Decision junctionDecision,
            SelectedWayIntervalPartitioner.Partition intervalPartition,
            IntensitySamplingMode intensityMode,
            ManagedModernPreviewSource.SourceRasters sourceRasters,
            TileFetchCoordinator sourceOwner, List<String> alternativeMappings,
            NetworkSnapshot disconnectionSource,
            java.util.Optional<NetworkSnapshotCapture.CapturedSnapshot> originalReceipt,
            java.util.Optional<AlignmentService.VisibleInputReceipt> visibleInputReceipt) {
        /** Compatibility inputs do not acquire producer authority from pixels or an epoch alone. */
        public Captured(VisibleRaster raster,ManagedModernPreviewSource.Raster managedRaster,
                NetworkSnapshotCapture.Specification specification,NetworkSnapshot network,
                List<GeographicPoint> sourceGeographic,List<MetricPoint> sourceMetric,MetricRasterGrid outputGrid,
                String palette,double searchRadiusMeters,double sampleStepMeters,String settingsHash,String parameterHash,
                GeometryCleanupConfig cleanup,AlignmentMode geometryMode,TrackerMode engine,String projectionCode,
                ManualJunctionEligibility.Decision junctionDecision,SelectedWayIntervalPartitioner.Partition intervalPartition,
                IntensitySamplingMode intensityMode,ManagedModernPreviewSource.SourceRasters sourceRasters,
                TileFetchCoordinator sourceOwner,List<String> alternativeMappings,NetworkSnapshot disconnectionSource,
                java.util.Optional<NetworkSnapshotCapture.CapturedSnapshot> originalReceipt) {
            this(raster,managedRaster,specification,network,sourceGeographic,sourceMetric,outputGrid,palette,searchRadiusMeters,
                sampleStepMeters,settingsHash,parameterHash,cleanup,geometryMode,engine,projectionCode,junctionDecision,
                intervalPartition,intensityMode,sourceRasters,sourceOwner,alternativeMappings,disconnectionSource,originalReceipt,java.util.Optional.empty());
        }
        /** Historical fixtures carry no original authority receipt. */
        public Captured(VisibleRaster raster,ManagedModernPreviewSource.Raster managedRaster,
                NetworkSnapshotCapture.Specification specification,NetworkSnapshot network,
                List<GeographicPoint> sourceGeographic,List<MetricPoint> sourceMetric,MetricRasterGrid outputGrid,
                String palette,double searchRadiusMeters,double sampleStepMeters,String settingsHash,String parameterHash,
                GeometryCleanupConfig cleanup,AlignmentMode geometryMode,TrackerMode engine,String projectionCode,
                ManualJunctionEligibility.Decision junctionDecision,SelectedWayIntervalPartitioner.Partition intervalPartition,
                IntensitySamplingMode intensityMode,ManagedModernPreviewSource.SourceRasters sourceRasters,
                TileFetchCoordinator sourceOwner,List<String> alternativeMappings,NetworkSnapshot disconnectionSource) {
            this(raster,managedRaster,specification,network,sourceGeographic,sourceMetric,outputGrid,palette,searchRadiusMeters,
                sampleStepMeters,settingsHash,parameterHash,cleanup,geometryMode,engine,projectionCode,junctionDecision,
                intervalPartition,intensityMode,sourceRasters,sourceOwner,alternativeMappings,disconnectionSource,java.util.Optional.empty());
        }
        public Captured withOriginalReceipt(NetworkSnapshotCapture.CapturedSnapshot receipt) {
            if(receipt==null||receipt.snapshot()!=network||!receipt.specification().equals(specification))
                throw new IllegalArgumentException("Original native receipt differs from captured facts");
            return new Captured(raster,managedRaster,specification,network,sourceGeographic,sourceMetric,outputGrid,palette,
                searchRadiusMeters,sampleStepMeters,settingsHash,parameterHash,cleanup,geometryMode,engine,projectionCode,
                junctionDecision,intervalPartition,intensityMode,sourceRasters,sourceOwner,alternativeMappings,disconnectionSource,java.util.Optional.of(receipt),visibleInputReceipt);
        }
        public Captured withVisibleInputReceipt(AlignmentService.VisibleInputReceipt receipt) {
            Objects.requireNonNull(receipt).requireRaster(raster);
            return new Captured(raster,managedRaster,specification,network,sourceGeographic,sourceMetric,outputGrid,palette,
                searchRadiusMeters,sampleStepMeters,settingsHash,parameterHash,cleanup,geometryMode,engine,projectionCode,
                junctionDecision,intervalPartition,intensityMode,sourceRasters,sourceOwner,alternativeMappings,disconnectionSource,originalReceipt,java.util.Optional.of(receipt));
        }
        private Captured withOriginalReceipt(java.util.Optional<NetworkSnapshotCapture.CapturedSnapshot> receipt) {
            return receipt.map(this::withOriginalReceipt).orElse(this);
        }
        public Captured(VisibleRaster raster, ManagedModernPreviewSource.Raster managedRaster,
                NetworkSnapshotCapture.Specification specification, NetworkSnapshot network,
                List<GeographicPoint> sourceGeographic, List<MetricPoint> sourceMetric,
                MetricRasterGrid outputGrid, String palette, double searchRadiusMeters,
                double sampleStepMeters, String settingsHash, String parameterHash,
                GeometryCleanupConfig cleanup, AlignmentMode geometryMode, TrackerMode engine,
                String projectionCode, ManualJunctionEligibility.Decision junctionDecision,
                SelectedWayIntervalPartitioner.Partition intervalPartition,
                IntensitySamplingMode intensityMode, ManagedModernPreviewSource.SourceRasters sourceRasters,
                TileFetchCoordinator sourceOwner, List<String> alternativeMappings) {
            this(raster, managedRaster, specification, network, sourceGeographic, sourceMetric,
                    outputGrid, palette, searchRadiusMeters, sampleStepMeters, settingsHash,
                    parameterHash, cleanup, geometryMode, engine, projectionCode, junctionDecision,
                    intervalPartition, intensityMode, sourceRasters, sourceOwner, alternativeMappings,
                    specification == null ? null : specification.disconnectionSource());
        }

        /** The factual pre-island source is retained for the later explicit chooser. */
        public Captured withInitialSource(NetworkSnapshot initial) {
            return new Captured(raster, managedRaster, specification, network, sourceGeographic,
                    sourceMetric, outputGrid, palette, searchRadiusMeters, sampleStepMeters,
                    settingsHash, parameterHash, cleanup, geometryMode, engine, projectionCode,
                    junctionDecision, intervalPartition, intensityMode, sourceRasters, sourceOwner,
                    alternativeMappings, initial,originalReceipt,visibleInputReceipt);
        }
        public Captured(VisibleRaster raster, ManagedModernPreviewSource.Raster managedRaster,
                NetworkSnapshotCapture.Specification specification, NetworkSnapshot network,
                List<GeographicPoint> sourceGeographic, List<MetricPoint> sourceMetric,
                MetricRasterGrid outputGrid, String palette, double searchRadiusMeters,
                double sampleStepMeters, String settingsHash, String parameterHash,
                GeometryCleanupConfig cleanup, AlignmentMode geometryMode, TrackerMode engine,
                String projectionCode, ManualJunctionEligibility.Decision junctionDecision,
                SelectedWayIntervalPartitioner.Partition intervalPartition,
                IntensitySamplingMode intensityMode) {
            this(raster, managedRaster, specification, network, sourceGeographic, sourceMetric,
                    outputGrid, palette, searchRadiusMeters, sampleStepMeters, settingsHash,
                    parameterHash, cleanup, geometryMode, engine, projectionCode, junctionDecision,
                    intervalPartition, intensityMode, null, null, List.of());
        }
        public Captured(VisibleRaster raster, ManagedModernPreviewSource.Raster managedRaster,
                NetworkSnapshotCapture.Specification specification, NetworkSnapshot network,
                List<GeographicPoint> sourceGeographic, List<MetricPoint> sourceMetric,
                MetricRasterGrid outputGrid, String palette, double searchRadiusMeters,
                double sampleStepMeters, String settingsHash, String parameterHash,
                GeometryCleanupConfig cleanup, AlignmentMode geometryMode, TrackerMode engine,
                String projectionCode, ManualJunctionEligibility.Decision junctionDecision,
                SelectedWayIntervalPartitioner.Partition intervalPartition) {
            this(raster, managedRaster, specification, network, sourceGeographic, sourceMetric,
                    outputGrid, palette, searchRadiusMeters, sampleStepMeters, settingsHash,
                    parameterHash, cleanup, geometryMode, engine, projectionCode,
                    junctionDecision, intervalPartition, IntensitySamplingMode.COLOR_MAPPING);
        }
        public Captured(VisibleRaster raster, ManagedModernPreviewSource.Raster managedRaster,
                NetworkSnapshotCapture.Specification specification, NetworkSnapshot network,
                List<GeographicPoint> sourceGeographic, List<MetricPoint> sourceMetric,
                MetricRasterGrid outputGrid, String palette, double searchRadiusMeters,
                double sampleStepMeters, String settingsHash, String parameterHash,
                GeometryCleanupConfig cleanup, AlignmentMode geometryMode, TrackerMode engine,
                String projectionCode, ManualJunctionEligibility.Decision junctionDecision) {
            this(raster, managedRaster, specification, network, sourceGeographic, sourceMetric,
                    outputGrid, palette, searchRadiusMeters, sampleStepMeters, settingsHash,
                    parameterHash, cleanup, geometryMode, engine, projectionCode,
                    junctionDecision, null);
        }
        public Captured(VisibleRaster raster, ManagedModernPreviewSource.Raster managedRaster,
                NetworkSnapshotCapture.Specification specification, NetworkSnapshot network,
                List<GeographicPoint> sourceGeographic, List<MetricPoint> sourceMetric,
                MetricRasterGrid outputGrid, String palette, double searchRadiusMeters,
                double sampleStepMeters, String settingsHash, String parameterHash,
                GeometryCleanupConfig cleanup, AlignmentMode geometryMode, TrackerMode engine,
                String projectionCode) {
            this(raster, managedRaster, specification, network, sourceGeographic, sourceMetric,
                    outputGrid, palette, searchRadiusMeters, sampleStepMeters, settingsHash,
                    parameterHash, cleanup, geometryMode, engine, projectionCode, null);
        }
        public Captured {
            Objects.requireNonNull(originalReceipt);
            Objects.requireNonNull(visibleInputReceipt);visibleInputReceipt.ifPresent(proof->proof.requireRaster(raster));
            if(originalReceipt.isPresent()&&(originalReceipt.get().snapshot()!=network||!originalReceipt.get().specification().equals(specification)))
                throw new IllegalArgumentException("Foreign native capture receipt");
            requireBoundDisconnectionSource(specification, network, disconnectionSource);
            if ((raster == null) == (managedRaster == null)) {
                throw new IllegalArgumentException("Live preview capture requires exactly one source raster");
            }
            sourceGeographic = List.copyOf(sourceGeographic);
            sourceMetric = List.copyOf(sourceMetric);
            alternativeMappings = List.copyOf(alternativeMappings);
            if (cleanup == null || geometryMode == null || engine == null || intensityMode == null
                    || projectionCode == null || projectionCode.isBlank()
                    || intervalPartition != null && (network == null || specification == null
                            || junctionDecision != null
                            || !intervalPartition.selectedWayKey().equals(
                                    specification.selectedWayKey())
                            || !intervalPartition.selectedRange().equals(
                                    specification.selectedRange())
                            || !usesFixedIntervalBatch(intervalPartition, engine)
                            || !SelectedWayIntervalPartitioner.verifyFrozenParity(
                                    intervalPartition, network))) {
                throw new IllegalArgumentException("Live preview engine or interval proof is invalid");
            }
            if ((sourceRasters == null) != (sourceOwner == null)
                    || sourceRasters != null && (managedRaster != sourceRasters.selectedRaster()
                            || !palette.equals(sourceRasters.plan().selectedColor()))
                    || raster != null && !alternativeMappings.isEmpty()) {
                throw new IllegalArgumentException("Live preview source choices do not match capture");
            }
        }
    }

    /** EDT-owned managed source and network snapshot, excluding credentials and acquired pixels. */
    public record ManagedCaptureSeed(NetworkSnapshotCapture.Specification specification,
            NetworkSnapshot network, List<GeographicPoint> sourceGeographic,
            List<MetricPoint> sourceMetric, LocalMetricFrame frame, String palette,
            double searchRadiusMeters, double sampleStepMeters, String settingsHash,
            String parameterHash, GeometryCleanupConfig cleanup, AlignmentMode geometryMode,
            TrackerMode engine, String sourceIdentity, String projectionCode,
            ManualJunctionEligibility.Decision junctionDecision,
            SelectedWayIntervalPartitioner.Partition intervalPartition,
            IntensitySamplingMode intensityMode,
            AlignmentTileSourcePlan sourcePlan, List<String> alternativeMappings,
            NetworkSnapshot disconnectionSource,
            java.util.Optional<NetworkSnapshotCapture.CapturedSnapshot> originalReceipt) {
        /** Historical seeds cannot mint an original receipt after inference. */
        public ManagedCaptureSeed(NetworkSnapshotCapture.Specification specification,NetworkSnapshot network,
                List<GeographicPoint> sourceGeographic,List<MetricPoint> sourceMetric,LocalMetricFrame frame,String palette,
                double searchRadiusMeters,double sampleStepMeters,String settingsHash,String parameterHash,
                GeometryCleanupConfig cleanup,AlignmentMode geometryMode,TrackerMode engine,String sourceIdentity,
                String projectionCode,ManualJunctionEligibility.Decision junctionDecision,
                SelectedWayIntervalPartitioner.Partition intervalPartition,IntensitySamplingMode intensityMode,
                AlignmentTileSourcePlan sourcePlan,List<String> alternativeMappings,NetworkSnapshot disconnectionSource) {
            this(specification,network,sourceGeographic,sourceMetric,frame,palette,searchRadiusMeters,sampleStepMeters,
                settingsHash,parameterHash,cleanup,geometryMode,engine,sourceIdentity,projectionCode,junctionDecision,
                intervalPartition,intensityMode,sourcePlan,alternativeMappings,disconnectionSource,java.util.Optional.empty());
        }
        public ManagedCaptureSeed withOriginalReceipt(NetworkSnapshotCapture.CapturedSnapshot receipt) {
            if(receipt==null||receipt.snapshot()!=network||!receipt.specification().equals(specification))
                throw new IllegalArgumentException("Original managed receipt differs from captured facts");
            return new ManagedCaptureSeed(specification,network,sourceGeographic,sourceMetric,frame,palette,searchRadiusMeters,
                sampleStepMeters,settingsHash,parameterHash,cleanup,geometryMode,engine,sourceIdentity,projectionCode,
                junctionDecision,intervalPartition,intensityMode,sourcePlan,alternativeMappings,disconnectionSource,java.util.Optional.of(receipt));
        }
        public ManagedCaptureSeed(NetworkSnapshotCapture.Specification specification,
                NetworkSnapshot network, List<GeographicPoint> sourceGeographic,
                List<MetricPoint> sourceMetric, LocalMetricFrame frame, String palette,
                double searchRadiusMeters, double sampleStepMeters, String settingsHash,
                String parameterHash, GeometryCleanupConfig cleanup, AlignmentMode geometryMode,
                TrackerMode engine, String sourceIdentity, String projectionCode,
                ManualJunctionEligibility.Decision junctionDecision,
                SelectedWayIntervalPartitioner.Partition intervalPartition,
                IntensitySamplingMode intensityMode, AlignmentTileSourcePlan sourcePlan,
                List<String> alternativeMappings) {
            this(specification, network, sourceGeographic, sourceMetric, frame, palette,
                    searchRadiusMeters, sampleStepMeters, settingsHash, parameterHash, cleanup,
                    geometryMode, engine, sourceIdentity, projectionCode, junctionDecision,
                    intervalPartition, intensityMode, sourcePlan, alternativeMappings,
                    specification == null ? null : specification.disconnectionSource());
        }

        public ManagedCaptureSeed withInitialSource(NetworkSnapshot initial) {
            return new ManagedCaptureSeed(specification, network, sourceGeographic, sourceMetric,
                    frame, palette, searchRadiusMeters, sampleStepMeters, settingsHash, parameterHash,
                    cleanup, geometryMode, engine, sourceIdentity, projectionCode, junctionDecision,
                    intervalPartition, intensityMode, sourcePlan, alternativeMappings, initial,originalReceipt);
        }
        public ManagedCaptureSeed(NetworkSnapshotCapture.Specification specification,
                NetworkSnapshot network, List<GeographicPoint> sourceGeographic,
                List<MetricPoint> sourceMetric, LocalMetricFrame frame, String palette,
                double searchRadiusMeters, double sampleStepMeters, String settingsHash,
                String parameterHash, GeometryCleanupConfig cleanup, AlignmentMode geometryMode,
                TrackerMode engine, String sourceIdentity, String projectionCode,
                ManualJunctionEligibility.Decision junctionDecision,
                SelectedWayIntervalPartitioner.Partition intervalPartition,
                IntensitySamplingMode intensityMode) {
            this(specification, network, sourceGeographic, sourceMetric, frame, palette,
                    searchRadiusMeters, sampleStepMeters, settingsHash, parameterHash, cleanup,
                    geometryMode, engine, sourceIdentity, projectionCode, junctionDecision,
                    intervalPartition, intensityMode, null, List.of());
        }
        public ManagedCaptureSeed(NetworkSnapshotCapture.Specification specification,
                NetworkSnapshot network, List<GeographicPoint> sourceGeographic,
                List<MetricPoint> sourceMetric, LocalMetricFrame frame, String palette,
                double searchRadiusMeters, double sampleStepMeters, String settingsHash,
                String parameterHash, GeometryCleanupConfig cleanup, AlignmentMode geometryMode,
                TrackerMode engine, String sourceIdentity, String projectionCode,
                ManualJunctionEligibility.Decision junctionDecision,
                SelectedWayIntervalPartitioner.Partition intervalPartition) {
            this(specification, network, sourceGeographic, sourceMetric, frame, palette,
                    searchRadiusMeters, sampleStepMeters, settingsHash, parameterHash, cleanup,
                    geometryMode, engine, sourceIdentity, projectionCode, junctionDecision,
                    intervalPartition, IntensitySamplingMode.COLOR_MAPPING);
        }
        public ManagedCaptureSeed(NetworkSnapshotCapture.Specification specification,
                NetworkSnapshot network, List<GeographicPoint> sourceGeographic,
                List<MetricPoint> sourceMetric, LocalMetricFrame frame, String palette,
                double searchRadiusMeters, double sampleStepMeters, String settingsHash,
                String parameterHash, GeometryCleanupConfig cleanup, AlignmentMode geometryMode,
                TrackerMode engine, String sourceIdentity, String projectionCode,
                ManualJunctionEligibility.Decision junctionDecision) {
            this(specification, network, sourceGeographic, sourceMetric, frame, palette,
                    searchRadiusMeters, sampleStepMeters, settingsHash, parameterHash, cleanup,
                    geometryMode, engine, sourceIdentity, projectionCode, junctionDecision, null);
        }
        public ManagedCaptureSeed {
            Objects.requireNonNull(originalReceipt);
            if(originalReceipt.isPresent()&&(originalReceipt.get().snapshot()!=network||!originalReceipt.get().specification().equals(specification)))
                throw new IllegalArgumentException("Foreign managed capture receipt");
            requireBoundDisconnectionSource(specification, network, disconnectionSource);
            sourceGeographic = List.copyOf(sourceGeographic);
            sourceMetric = List.copyOf(sourceMetric);
            alternativeMappings = List.copyOf(alternativeMappings);
            if (specification == null || network == null || frame == null || sourceGeographic.size() < 2
                    || sourceMetric.size() != sourceGeographic.size() || palette == null || palette.isBlank()
                    || !Double.isFinite(searchRadiusMeters) || searchRadiusMeters <= 0.0
                    || !Double.isFinite(sampleStepMeters) || sampleStepMeters <= 0.0
                    || settingsHash == null || parameterHash == null || cleanup == null
                    || geometryMode == null || engine == null || intensityMode == null
                    || sourceIdentity == null || sourceIdentity.isBlank()
                    || projectionCode == null || projectionCode.isBlank()
                    || sourcePlan != null && (!palette.equals(sourcePlan.selectedColor())
                            || intensityMode != IntensitySamplingMode.COLOR_MAPPING
                                    && (!alternativeMappings.isEmpty()
                                            || sourcePlan.aggregateDetectorRequested()))
                    || intervalPartition != null && (junctionDecision != null
                            || !intervalPartition.selectedWayKey().equals(
                                    specification.selectedWayKey())
                            || !intervalPartition.selectedRange().equals(
                                    specification.selectedRange())
                            || !usesFixedIntervalBatch(intervalPartition, engine)
                            || !SelectedWayIntervalPartitioner.verifyFrozenParity(
                                    intervalPartition, network))) {
                throw new IllegalArgumentException("Managed preview seed is incomplete");
            }
        }
    }

    /** Typed outcome for every explicitly requested detector mapping. */
    public enum DetectorAttemptStatus { PRODUCED, SOURCE_UNAVAILABLE, RESOURCE_LIMIT }

    /** One detector's immutable production owner, or a factual refusal before inference. */
    public record DetectorAttempt(String mapping, String sourceTier, DetectorAttemptStatus status,
            Computed owner) {
        public DetectorAttempt {
            if (mapping == null || mapping.isBlank() || sourceTier == null || sourceTier.isBlank()
                    || status == null || (status == DetectorAttemptStatus.PRODUCED) != (owner != null)) {
                throw new IllegalArgumentException("Detector attempt has incomplete ownership");
            }
        }
    }

    /** Detached result from the actual common modern final pipeline. */
    /** Pure source policy copied on the EDT before acquisition or tracing starts. */
    public record LegacyBInvocation(LegacyBSourceCapture.Settings sampling,
            LegacyBSourceCapture.Geometry geometry) {
        public LegacyBInvocation { Objects.requireNonNull(sampling); Objects.requireNonNull(geometry); }
        public static LegacyBInvocation capture(SelectionContext selection, AlignmentConfig config) {
            if (config.heatmap().trackerMode() != TrackerMode.LEGACY_THEN_B
                    || config.heatmap().alignmentMode() != AlignmentMode.PRECISE_SHAPE) {
                throw new IllegalArgumentException("Sequential Hybrid requires Precise Shape");
            }
            return new LegacyBInvocation(LegacyBSourceCapture.Settings.capture(config.heatmap()),
                    LegacyBSourceCapture.geometry(selection, config.heatmap().simplifyEnabled(),
                            config.heatmap().simplifyTolerancePx()));
        }
    }

    /** Actual source inputs and native section execution retained for diagnostics and strict replay. */
    public record LegacyBComputation(LegacyBProductionRunner.Input input,
            LegacyBProductionRunner.Result result, LegacyVisibleProfileSampler.Input visibleSource,
            LegacyManagedProfileSampler.Input managedSource, boolean bInferenceAllowed) {
        public LegacyBComputation {
            Objects.requireNonNull(input); Objects.requireNonNull(result);
            if (bInferenceAllowed != result.bInferenceAllowed())
                throw new IllegalArgumentException("Hybrid allocation differs from actual execution");
            if ((visibleSource == null) == (managedSource == null)) {
                throw new IllegalArgumentException("Hybrid computation needs exactly one actual Legacy source");
            }
        }
        public LegacyBComputation(LegacyBProductionRunner.Input input, LegacyBProductionRunner.Result result,
                LegacyVisibleProfileSampler.Input visibleSource, LegacyManagedProfileSampler.Input managedSource) {
            this(input,result,visibleSource,managedSource,result.bInferenceAllowed());
        }
    }

    /** Opaque witness of the completed production canonical traversal and its exact native owner. */
    public static final class ProducedEvidenceProof {
        private final Captured captured;private final Object receipt;private final EvidenceSnapshot evidence;private final TraceRequest request;
        private final ModernTracePipeline.Result pipeline;private final IntervalTraceBatch batch;private final ModernTracePipeline.Options options;
        private final String hash;
        private ProducedEvidenceProof(Captured captured,EvidenceSnapshot evidence,TraceRequest request,ModernTracePipeline.Result pipeline,
                IntervalTraceBatch batch,ModernTracePipeline.Options options,String hash) {
            this.captured=captured;receipt=captured.originalReceipt().orElse(null);this.evidence=evidence;this.request=request;
            this.pipeline=pipeline;this.batch=batch;this.options=options;this.hash=hash;
            if(!request.evidenceContentHash().equals(hash)||!request.evidenceSnapshotId().equals(evidence.snapshotId()))
                throw new IllegalArgumentException("Produced evidence traversal differs from its request");
        }
        public String requireMatches(Computed current,org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext work) {
            work.visit(org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext.Kind.BIND,8);
            if(current==null||current.captured()!=captured||current.captured().originalReceipt().orElse(null)!=receipt
                    ||current.evidence()!=evidence||current.request()!=request||current.pipeline()!=pipeline||current.intervalBatch()!=batch||current.options()!=options
                    ||!request.evidenceContentHash().equals(hash))throw new IllegalArgumentException("Produced evidence proof belongs to a different native owner");
            return hash;
        }
    }
    private record ProducedRequest(Captured captured,EvidenceSnapshot evidence,TraceRequest request,String hash) {
        ProducedEvidenceProof completed(ModernTracePipeline.Result pipeline,IntervalTraceBatch batch,ModernTracePipeline.Options options){
            return new ProducedEvidenceProof(captured,evidence,request,pipeline,batch,options,hash);
        }
    }
    public record Computed(Captured captured, EvidenceSnapshot evidence, TraceRequest request,
            ModernTracePipeline.Result pipeline, ModernTracePipeline.Options options,
            Map<String, Number> counters, IntervalTraceBatch intervalBatch,
            String settingsResolutionJson, List<DetectorAttempt> sourceAttempts,
            LegacyBComputation legacyB,
            java.util.Optional<org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CorridorExecutionReceipt> corridorReceipt,
            java.util.Optional<ProducedEvidenceProof> producedEvidenceProof) {
        public Computed(Captured captured,EvidenceSnapshot evidence,TraceRequest request,ModernTracePipeline.Result pipeline,
                ModernTracePipeline.Options options,Map<String,Number> counters,IntervalTraceBatch intervalBatch,String settingsResolutionJson,
                List<DetectorAttempt> sourceAttempts,LegacyBComputation legacyB,java.util.Optional<org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CorridorExecutionReceipt> corridorReceipt){
            this(captured,evidence,request,pipeline,options,counters,intervalBatch,settingsResolutionJson,sourceAttempts,legacyB,corridorReceipt,java.util.Optional.empty());
        }
        public Computed(Captured captured,EvidenceSnapshot evidence,TraceRequest request,ModernTracePipeline.Result pipeline,
            ModernTracePipeline.Options options,Map<String,Number> counters,IntervalTraceBatch intervalBatch,
            String settingsResolutionJson,List<DetectorAttempt> sourceAttempts,LegacyBComputation legacyB){
            this(captured,evidence,request,pipeline,options,counters,intervalBatch,settingsResolutionJson,sourceAttempts,legacyB,java.util.Optional.empty());
        }
        public Computed {
            if (captured == null || evidence == null || request == null || options == null
                    || (pipeline == null) == (intervalBatch == null) || corridorReceipt == null
                    || pipeline == null && corridorReceipt.isPresent()||producedEvidenceProof==null) {
                throw new IllegalArgumentException("Exactly one live preview result variant is required");
            }
            if (pipeline != null && pipeline.inference().engine() != request.engine()) {
                throw new IllegalArgumentException("Full-way inference does not match its requested engine");
            }
            if (legacyB != null && (request.engine() != TrackerMode.LEGACY_THEN_B
                    || legacyB.input().request() != request || legacyB.input().evidence() != evidence
                    || legacyB.input().network() != captured.network())) {
                throw new IllegalArgumentException("Hybrid computation must retain its factual capture");
            }
            if (intervalBatch != null && (intervalBatch.network() != captured.network()
                    || intervalBatch.evidence() != evidence
                    || intervalBatch.fullRequest() != request)) {
                throw new IllegalArgumentException("Interval result must retain its frozen capture");
            }
            counters = Map.copyOf(counters);
            corridorReceipt.ifPresent(receipt->receipt.requireBinding(request,evidence,captured.network(),pipeline.inference()));
            sourceAttempts = List.copyOf(sourceAttempts);
            if (sourceAttempts.stream().anyMatch(attempt -> attempt.owner() != null
                    && (attempt.owner().captured() != captured
                            || !attempt.owner().sourceAttempts().isEmpty()
                            || !attempt.owner().options().sourceTier().equals(attempt.sourceTier())))) {
                throw new IllegalArgumentException("Detector run has a different captured owner");
            }
        }
        public Computed(Captured captured, EvidenceSnapshot evidence, TraceRequest request,
                ModernTracePipeline.Result pipeline, ModernTracePipeline.Options options,
                Map<String, Number> counters, IntervalTraceBatch intervalBatch,
                String settingsResolutionJson, List<DetectorAttempt> sourceAttempts) {
            this(captured, evidence, request, pipeline, options, counters, intervalBatch,
                    settingsResolutionJson, sourceAttempts, null);
        }
        public Computed(Captured captured, EvidenceSnapshot evidence, TraceRequest request,
                ModernTracePipeline.Result pipeline, ModernTracePipeline.Options options,
                Map<String, Number> counters, IntervalTraceBatch intervalBatch,
                String settingsResolutionJson) {
            this(captured, evidence, request, pipeline, options, counters, intervalBatch,
                    settingsResolutionJson, List.of());
        }
        /** Stable native-first then complete aggregate then alternative detector attempts. */
        public List<DetectorAttempt> detectorAttempts() {
            List<DetectorAttempt> attempts = new ArrayList<>(1 + sourceAttempts.size());
            attempts.add(new DetectorAttempt(captured.palette(), options.sourceTier(),
                    DetectorAttemptStatus.PRODUCED, this));
            attempts.addAll(sourceAttempts);
            return List.copyOf(attempts);
        }
        /** Only successfully produced, separately owned inference runs. */
        public List<Computed> productionRuns() {
            return detectorAttempts().stream().filter(attempt -> attempt.owner() != null)
                    .map(DetectorAttempt::owner).toList();
        }
        public Computed withSourceAttempts(List<DetectorAttempt> attempts) {
            return new Computed(captured, evidence, request, pipeline, options, counters,
                    intervalBatch, settingsResolutionJson, attempts, legacyB,corridorReceipt,producedEvidenceProof);
        }
        public Computed withCorridorReceipt(java.util.Optional<org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CorridorExecutionReceipt> receipt){
            return new Computed(captured,evidence,request,pipeline,options,counters,intervalBatch,settingsResolutionJson,sourceAttempts,legacyB,receipt,producedEvidenceProof);
        }
        private Computed withProducedEvidenceProof(ProducedEvidenceProof proof){
            return new Computed(captured,evidence,request,pipeline,options,counters,intervalBatch,settingsResolutionJson,sourceAttempts,legacyB,corridorReceipt,java.util.Optional.of(proof));
        }
        public Computed(Captured captured, EvidenceSnapshot evidence, TraceRequest request,
                ModernTracePipeline.Result pipeline, ModernTracePipeline.Options options,
                Map<String, Number> counters, IntervalTraceBatch intervalBatch) {
            this(captured, evidence, request, pipeline, options, counters, intervalBatch, null);
        }
        /** Attaches redacted requested/effective settings to the immutable result. */
        public Computed withSettingsResolution(String redactedJson) {
            if (redactedJson == null || redactedJson.isBlank()) {
                throw new IllegalArgumentException("Settings resolution must be nonempty");
            }
            List<DetectorAttempt> updated = sourceAttempts.stream().map(attempt ->
                    attempt.owner() == null ? attempt : new DetectorAttempt(attempt.mapping(),
                            attempt.sourceTier(), attempt.status(),
                            attempt.owner().withSettingsResolution(redactedJson))).toList();
            return new Computed(captured, evidence, request, pipeline, options, counters,
                    intervalBatch, redactedJson, updated, legacyB,corridorReceipt,producedEvidenceProof);
        }
        /** Whether this result contains production interval runs instead of a full-way run. */
        public boolean partitioned() {
            return intervalBatch != null;
        }
        /** Constructs a detached interval result without fabricating a full-way inference. */
        public static Computed partitioned(Captured captured, IntervalTraceBatch batch,
                Map<String, Number> counters) {
            return new Computed(captured, batch.evidence(), batch.fullRequest(), null,
                    batch.options(), counters, batch);
        }
        /** Compatibility constructor for existing full-way callers. */
        public Computed(Captured captured, EvidenceSnapshot evidence, TraceRequest request,
                ModernTracePipeline.Result pipeline, ModernTracePipeline.Options options,
                Map<String, Number> counters) {
            this(captured, evidence, request, pipeline, options, counters, null);
        }
        /** Compatibility constructor for tests that replace only a computed route. */
        public Computed(Captured captured, EvidenceSnapshot evidence, TraceRequest request,
                ModernTracePipeline.Result pipeline) {
            this(captured, evidence, request, pipeline, optionsFor(captured), Map.of());
        }

        /** Compatibility constructor for callers that supply the exact pipeline options. */
        public Computed(Captured captured, EvidenceSnapshot evidence, TraceRequest request,
                ModernTracePipeline.Result pipeline, ModernTracePipeline.Options options) {
            this(captured, evidence, request, pipeline, options, Map.of());
        }
    }

    private static ModernTracePipeline.Options optionsFor(Captured captured) {
        return new ModernTracePipeline.Options(FIELD, captured.cleanup(), "selected-visible", 0);
    }

    /** Captures the bounded network and exact visible-render frame on the EDT without mutation. */
    public Captured capture(DataSet dataSet, SelectionContext selection,
            VisibleRaster raster, AlignmentConfig config) {
        return captureInternal(dataSet, selection, raster, config, false, null);
    }

    /** Captures a visible source explicitly selected for this modern alignment session. */
    public Captured capture(DataSet dataSet, SelectionContext selection,
            VisibleRaster raster, AlignmentConfig config, boolean explicitVisibleSource) {
        return captureInternal(dataSet, selection, raster, config, explicitVisibleSource, null);
    }

    /** Captures a visible source with explicit detached junction/edit permissions. */
    public Captured capture(DataSet dataSet, SelectionContext selection,
            VisibleRaster raster, AlignmentConfig config, boolean explicitVisibleSource,
            RecoveryPermissions permissions) {
        if (permissions == null) {
            throw new IllegalArgumentException("Live preview recovery permissions are required");
        }
        return captureInternal(dataSet, selection, raster, config, explicitVisibleSource,
                permissions);
    }

    /** Binds a real producer receipt to its exact raster before capturing original OSM authority. */
    public Captured capture(DataSet dataSet,SelectionContext selection,VisibleRaster raster,AlignmentConfig config,
            boolean explicitVisibleSource,RecoveryPermissions permissions,AlignmentService.VisibleInputReceipt proof) {
        Objects.requireNonNull(proof).requireRaster(raster);
        return captureInternal(dataSet,selection,raster,config,explicitVisibleSource,permissions).withVisibleInputReceipt(proof);
    }
    private Captured captureInternal(DataSet dataSet, SelectionContext selection,
            VisibleRaster raster, AlignmentConfig config, boolean explicitVisibleSource,
            RecoveryPermissions requestedPermissions) {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Live preview capture must execute on the EDT");
        }
        if (raster == null) {
            throw new IllegalArgumentException("Live preview raster is required");
        }
        requireSupported(selection, raster.projectionCode(), config, explicitVisibleSource);
        List<GeographicPoint> source = selection.segmentNodes().stream()
                .map(LiveBPreviewService::geographic).toList();
        GeographicPoint southWest = inverseMercator(raster.minimumEast(), raster.minimumNorth());
        GeographicPoint northEast = inverseMercator(raster.maximumEast(), raster.maximumNorth());
        GeographicPoint origin = source.get(source.size() / 2);
        LocalMetricFrame frame = LocalMetricFrame.certifiedEquirectangular(origin, southWest, northEast);
        List<MetricPoint> metric = source.stream().map(frame::toMetric).toList();
        double pitch = raster.groundMetersPerViewPixel() / RenderedHeatmapSampler.RASTER_SCALE;
        MetricRasterGrid grid = grid(frame, southWest, northEast, pitch);
        double configuredRadius = config.heatmap().crossSectionHalfWidthPx()
                * raster.groundMetersPerViewPixel();
        RecoveryPermissions permissions = requestedPermissions == null
                ? RecoveryPermissions.disabled(configuredRadius) : requestedPermissions;
        requireDisconnectionPolicy(permissions);
        double radius = Math.max(configuredRadius, permissions.ordinaryRadiusMeters());
        double step = config.heatmap().crossSectionStepPx() * raster.groundMetersPerViewPixel();
        MetricRegion decision = MetricCorridorRegion.aroundPolyline(metric, radius);
        if (!grid.footprint().containsRegion(decision)) {
            if (permissions.ordinaryRadiusMeters() > configuredRadius + 1.0e-9) {
                throw new IllegalArgumentException(
                        "Live preview recovery radius exceeds the captured decision corridor");
            }
            throw new IllegalArgumentException(
                    "Visible capture does not contain the complete B decision corridor");
        }
        PluginLog.verbose("Live B metric corridor accepted before worker: geometry=%s.",
                RasterEvidenceCapture.handoffFingerprint(grid, metric, radius));
        PrimitiveKey way = PrimitiveKey.existing(PrimitiveKey.Type.WAY,
                selection.way().getUniqueId());
        OccurrenceRange range = new OccurrenceRange(selection.startIndex(), selection.endIndex());
        CaptureAuthority authority = captureAuthority(dataSet, selection, way, range, frame,
                decision, permissions, config);
        TrackerMode engine = config.heatmap().trackerMode();
        String settingsHash = hash(config.heatmap().toRedactedJson(), config.cleanup().toRedactedJson(),
                permissions.canonicalIdentity());
        String parameterHash = captureParameterHash(engine, config.heatmap().alignmentMode(), false);
        String snapshotId = "live-modern-network-" + hash(Long.toString(selection.way().getUniqueId()),
                source.toString(), settingsHash).substring(0, 16);
        NetworkSnapshotCapture.Specification specification = new NetworkSnapshotCapture.Specification(
                snapshotId, "josm-dataset-" + Integer.toUnsignedString(System.identityHashCode(dataSet)),
                0L, way, range, frame, authority.collisionEnvelope(), authority.editRegion(),
                authority.editableWayOccurrences(), authority.editableExistingKeys(),
                authority.movableNodes(), authority.removableNodes(), authority.protectedNodes(),
                true, permissions);
        if (usesFixedReceiverPolicy(engine, permissions)) specification = specification.withFixedReceiverGeometry();
        var originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
        NetworkSnapshot network = originalReceipt.snapshot();
        NetworkSnapshot initialSource = network;
        specification = specification.withDisconnectionSource(initialSource);
        if(!originalReceipt.specification().equals(specification)) {
            originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
            network=originalReceipt.snapshot();
        }
        SelectedWayIntervalPartitioner.Partition intervalPartition =
                SelectedWayIntervalPartitioner.partition(network, specification);
        if (usesFixedIntervalBatch(intervalPartition, engine)) {
            if (engine == TrackerMode.LEGACY_THEN_B && !specification.fixedReceiverGeometry()) {
                specification = specification.withFixedReceiverGeometry();
                originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
                network = originalReceipt.snapshot();
                intervalPartition = SelectedWayIntervalPartitioner.partition(network, specification);
            }
            authority = freezeFixedIslands(authority, network, intervalPartition, way);
            specification = new NetworkSnapshotCapture.Specification(snapshotId,
                    specification.datasetIdentity(), specification.sourceGeneration(), way, range,
                    frame, authority.collisionEnvelope(), authority.editRegion(),
                    authority.editableWayOccurrences(), authority.editableExistingKeys(),
                    authority.movableNodes(), authority.removableNodes(), authority.protectedNodes(),
                    true, permissions).withDisconnectionSource(initialSource).withReadOnlyPortsFrom(network,
                            intervalPartition.provedPorts());
            if (engine == TrackerMode.PROBABILISTIC || engine == TrackerMode.LEGACY_THEN_B) {
                specification = specification.withFixedReceiverGeometry();
            }
            originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
            network = originalReceipt.snapshot();
            if (!SelectedWayIntervalPartitioner.verifyFrozenParity(intervalPartition, network)) {
                throw new ManualJunctionCaptureException(
                        ManualJunctionEligibility.Reason.INCOMPLETE_CLOSURE,
                        "fixed-island source changed during read-only recapture");
            }
            return new Captured(raster, null, specification, network, source, metric, grid,
                    config.heatmap().color(), radius, step, settingsHash, parameterHash,
                    config.cleanup(), config.heatmap().alignmentMode(), engine,
                    raster.projectionCode(), null, intervalPartition).withInitialSource(initialSource).withOriginalReceipt(originalReceipt);
        }
        ManualJunctionEligibility.Decision junction = evaluateCapturedJunction(network,
                specification);
        if (junction != null && junction.manualOnly()) {
            NetworkSnapshot originalNetwork = network;
            authority = freezeManualJunction(authority, way, junction);
            specification = new NetworkSnapshotCapture.Specification(snapshotId,
                    specification.datasetIdentity(), specification.sourceGeneration(), way, range,
                    frame, authority.collisionEnvelope(), authority.editRegion(),
                    authority.editableWayOccurrences(), authority.editableExistingKeys(),
                    authority.movableNodes(), authority.removableNodes(), authority.protectedNodes(),
                    true, permissions).withDisconnectionSource(initialSource);
            if (usesFixedReceiverPolicy(engine, permissions)) specification = specification.withFixedReceiverGeometry();
            originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
            network = originalReceipt.snapshot();
            requireSameJunctionSource(originalNetwork, network, specification.selectedWayKey(),
                    junction);
        }
        return new Captured(raster, null, specification, network, source, metric, grid,
                config.heatmap().color(), radius, step, settingsHash, parameterHash, config.cleanup(),
                config.heatmap().alignmentMode(), engine, raster.projectionCode(), junction)
                .withInitialSource(initialSource).withOriginalReceipt(originalReceipt);
    }

    private static void requireDisconnectionPolicy(RecoveryPermissions permissions) {
        if (!permissions.sharedNodeDisconnectionIntent().isEmpty()
                && (permissions.junctionPolicy() != org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy.FIXED
                        || permissions.reconstructIncidentWays())) {
            throw new IllegalArgumentException("Disconnection requires selected-way-only fixed-junction policy");
        }
    }

    private static void requireBoundDisconnectionSource(NetworkSnapshotCapture.Specification specification,
            NetworkSnapshot network, NetworkSnapshot source) {
        if (specification == null || specification.permissions().sharedNodeDisconnectionIntent().isEmpty()) return;
        if (source == null || !source.equals(specification.disconnectionSource())) {
            throw new IllegalArgumentException("Captured disconnection source differs from bound authority");
        }
        org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.SharedNodeDisconnectionPlanner
                .requireSourceParity(source, network, specification.permissions().sharedNodeDisconnectionIntent());
    }

    private static CaptureAuthority captureAuthority(DataSet dataSet, SelectionContext selection,
            PrimitiveKey selectedWay, OccurrenceRange selectedRange, LocalMetricFrame frame,
            MetricRegion decision, RecoveryPermissions permissions, AlignmentConfig config) {
        Map<PrimitiveKey, List<OccurrenceRange>> occurrences = new LinkedHashMap<>();
        occurrences.put(selectedWay, List.of(selectedRange));
        SelectedSegmentNodeAuthority.Result base = SelectedSegmentNodeAuthority.classify(selection);
        Set<PrimitiveKey> editable = new LinkedHashSet<>(base.editableExistingKeys());
        Set<PrimitiveKey> movable = new LinkedHashSet<>(base.movableNodeKeys());
        Set<PrimitiveKey> removable = new LinkedHashSet<>(base.removableNodeKeys());
        Set<PrimitiveKey> protectedNodes = new LinkedHashSet<>(base.protectedNodeKeys());
        Map<PrimitiveKey, NodeAuthorityReason> reasons = new LinkedHashMap<>(base.reasons());
        if (config.heatmap().trackerMode() == TrackerMode.CORRIDOR_AWARE
                && config.heatmap().alignmentMode() == AlignmentMode.PRECISE_SHAPE
                && config.cleanup().mode() == GeometryCleanupMode.REDUCE_POINTS_ONLY
                && selection.segmentNodes().size() == 3) {
            Node middle = selection.segmentNodes().get(1);
            PrimitiveKey middleKey = key(middle);
            if (reasons.get(middleKey) == NodeAuthorityReason.ORDINARY_INTERIOR
                    && sourceCollinear(selection.segmentNodes(), frame)) {
                movable.remove(middleKey);
                removable.add(middleKey);
            }
        }
        List<List<MetricPoint>> editPolygons = new ArrayList<>(decision.polygons());
        List<List<MetricPoint>> collisionPolygons = new ArrayList<>(decision.polygons());
        if (permissions.junctionPolicy() != JunctionPolicy.FIXED) {
            List<Node> candidates;
            if (permissions.junctionPolicy() == JunctionPolicy.REATTACH) {
                candidates = selection.segmentNodes();
            } else if (permissions.junctionPolicy() == JunctionPolicy.LEGACY_BOUNDED_MOVE
                    && config.heatmap().trackerMode() == TrackerMode.LEGACY_V02) {
                // Original Legacy opt-in owns interior shared nodes too. This branch is used only
                // by the separate explicit-refinement capture, never a modern A/B capture.
                candidates = selection.segmentNodes().stream().filter(node -> !selection.fixedNodes().contains(node)).toList();
            } else if (permissions.junctionPolicy() == JunctionPolicy.LEGACY_BOUNDED_MOVE) {
                List<Node> legacyCandidates = new ArrayList<>(2);
                Node first = selection.segmentNodes().get(0);
                if (selectedRange.firstIndex() == 0
                        && legacyEndpointMovementEligible(dataSet, first)) {
                    legacyCandidates.add(first);
                }
                if (selectedRange.lastIndex() == selection.way().getNodesCount() - 1) {
                    Node last = selection.segmentNodes().get(selection.segmentNodes().size() - 1);
                    if ((legacyCandidates.isEmpty() || legacyCandidates.get(0) != last)
                            && legacyEndpointMovementEligible(dataSet, last)) {
                        legacyCandidates.add(last);
                    }
                }
                candidates = legacyCandidates;
            } else {
                candidates = List.of(selection.segmentNodes().get(0),
                        selection.segmentNodes().get(selection.segmentNodes().size() - 1));
            }
            for (Node boundary : candidates) {
                PostprocessingValidationWork.visit();
                if (selection.hasClosingPair() && boundary == selection.segmentNodes().get(0)) {
                    continue;
                }
                boolean incompleteIncident = dataSet.getWays().stream()
                        .peek(ignored -> PostprocessingValidationWork.visit())
                        .anyMatch(incident -> !incident.isDeleted()
                                && incident.getUniqueId() != selectedWay.id()
                                && incident.getNodes().contains(boundary)
                                && (incident.isIncomplete() || incident.hasIncompleteNodes()
                                    || incident.getNodesCount() < 2));
                if (incompleteIncident) {
                    throw new ManualJunctionCaptureException(
                            ManualJunctionEligibility.Reason.INCOMPLETE_ARM,
                            "incomplete incident way");
                }
                List<Way> incidentWays = dataSet.getWays().stream()
                        .peek(ignored -> PostprocessingValidationWork.visit())
                        .filter(incident -> !incident.isDeleted() && !incident.isIncomplete()
                                && incident.getNodes().contains(boundary))
                        .toList();
                if (incidentWays.size() > 1 && dataSet.getRelations().stream()
                        .filter(relation -> !relation.isDeleted() && relation.hasIncompleteMembers())
                        .anyMatch(relation -> relation.getMembers().stream()
                                .anyMatch(member -> member.getMember() == boundary
                                        || incidentWays.contains(member.getMember())))) {
                    throw new ManualJunctionCaptureException(
                            ManualJunctionEligibility.Reason.INCOMPLETE_CLOSURE,
                            "incomplete relation member at junction");
                }
                // Preserve incomplete-topology refusals before withholding movement authority.
                // Shared nodes must not reshape a read-only non-highway context way.
                if (incidentWays.stream().anyMatch(incident -> incident != selection.way()
                        && !incident.hasKey("highway"))) {
                    continue;
                }
                if (boundary.hasKeys() || boundary.getReferrers().stream()
                        .anyMatch(referrer -> !(referrer instanceof Way))
                        || dataSet.getRelations().stream().anyMatch(relation -> relation.getMembers().stream()
                                .anyMatch(member -> member.getMember() == boundary))) {
                    continue;
                }
                boolean reattachableJunction = incidentWays.size() > 1;
                if (permissions.junctionPolicy() == JunctionPolicy.REATTACH
                        && !reattachableJunction) {
                    continue;
                }
                Map<Way, OccurrenceRange> localRanges = new LinkedHashMap<>();
                boolean completeLocalArms = true;
                for (Way incident : incidentWays) {
                    if (PrimitiveKey.existing(PrimitiveKey.Type.WAY,
                            incident.getUniqueId()).equals(selectedWay)) {
                        continue;
                    }
                    try {
                        localRanges.put(incident, JunctionAuthorityBounds.localOccurrenceRange(
                                incident, boundary, frame));
                    } catch (IllegalArgumentException unavailableArm) {
                        completeLocalArms = false;
                        break;
                    }
                }
                if (!completeLocalArms) {
                    continue;
                }
                PrimitiveKey boundaryKey = key(boundary);
                movable.add(boundaryKey);
                editable.add(boundaryKey);
                protectedNodes.remove(boundaryKey);
                reasons.put(boundaryKey, NodeAuthorityReason.AUTHORIZED_JUNCTION_BOUNDARY);
                for (Way incident : incidentWays) {
                    PrimitiveKey incidentKey = PrimitiveKey.existing(PrimitiveKey.Type.WAY,
                            incident.getUniqueId());
                    editable.add(incidentKey);
                    if (!incidentKey.equals(selectedWay)) {
                        List<OccurrenceRange> localGeometry = List.of(localRanges.get(incident));
                        List<OccurrenceRange> authorized = permissions.junctionPolicy()
                                == JunctionPolicy.REATTACH ? localGeometry
                                : occurrenceRanges(incident, boundary);
                        occurrences.merge(incidentKey, authorized,
                                JunctionAuthorityBounds::mergeOccurrenceRanges);
                        for (OccurrenceRange local : localGeometry) {
                            if (permissions.reconstructIncidentWays()) {
                                for (int index = local.firstIndex(); index <= local.lastIndex(); index++) {
                                    Node localNode = incident.getNode(index);
                                    PrimitiveKey localKey = key(localNode);
                                    boolean receiverShapeNode = index > local.firstIndex()
                                            && index < local.lastIndex()
                                            && localNode != boundary
                                            && !localNode.hasKeys()
                                            && localNode.getReferrers().stream()
                                                .allMatch(referrer -> referrer == incident);
                                    if (receiverShapeNode) {
                                        movable.add(localKey);
                                        editable.add(localKey);
                                        protectedNodes.remove(localKey);
                                        reasons.put(localKey, NodeAuthorityReason.AUTHORIZED_RECEIVER_SHAPE);
                                    }
                                }
                            }
                            List<MetricPoint> incidentMetric = incident.getNodes().subList(
                                    local.firstIndex(), local.lastIndex() + 1).stream()
                                    .map(LiveBPreviewService::geographic).map(frame::toMetric).toList();
                            MetricRegion localRegion = incidentMetric.size() == 1
                                    ? aroundPoint(incidentMetric.get(0),
                                            MAXIMUM_JUNCTION_RELOCATION_METERS)
                                    : MetricCorridorRegion.aroundPolyline(incidentMetric,
                                            MAXIMUM_JUNCTION_RELOCATION_METERS);
                            editPolygons.addAll(localRegion.polygons());
                            collisionPolygons.addAll(localRegion.polygons());
                        }
                    }
                }
            }
        }
        // Read-only closure for fixed islands under either modern junction policy.
        // These arm polygons never add edit authority.
        if (permissions.junctionPolicy() == JunctionPolicy.FIXED
                || permissions.junctionPolicy() == JunctionPolicy.REATTACH
                || permissions.junctionPolicy() == JunctionPolicy.LEGACY_BOUNDED_MOVE) {
            for (int selectedIndex = 0; selectedIndex < selection.segmentNodes().size();
                    selectedIndex++) {
                Node selectedNode = selection.segmentNodes().get(selectedIndex);
                boolean legacyFixed = permissions.junctionPolicy()
                        == JunctionPolicy.LEGACY_BOUNDED_MOVE
                        && !movable.contains(key(selectedNode));
                boolean modernInterior = permissions.junctionPolicy()
                        != JunctionPolicy.LEGACY_BOUNDED_MOVE
                        && selectedIndex > 0
                        && selectedIndex < selection.segmentNodes().size() - 1;
                boolean closingNode = selection.hasClosingPair() && selectedIndex == 0;
                if (selection.hasClosingPair() && selectedIndex == selection.segmentNodes().size() - 1) {
                    continue;
                }
                if (!legacyFixed && !modernInterior && !closingNode) {
                    continue;
                }
                for (var referrer : selectedNode.getReferrers()) {
                    if (permissions.junctionPolicy() == JunctionPolicy.LEGACY_BOUNDED_MOVE
                            && legacyFixed && referrer instanceof Way incomplete
                            && !incomplete.isDeleted()
                            && incomplete.getUniqueId() != selectedWay.id()
                            && (incomplete.isIncomplete() || incomplete.hasIncompleteNodes()
                                    || incomplete.getNodesCount() < 2)) {
                        throw new ManualJunctionCaptureException(
                                ManualJunctionEligibility.Reason.INCOMPLETE_ARM,
                                "incomplete fixed incident way");
                    }
                    if (!(referrer instanceof Way incident) || incident.isDeleted()
                            || incident.getUniqueId() == selectedWay.id()
                            || incident.isIncomplete() || incident.hasIncompleteNodes()
                            || incident.getNodesCount() < 2) {
                        continue;
                    }
                    OccurrenceRange local;
                    try {
                        local = JunctionAuthorityBounds.localOccurrenceRange(
                                incident, selectedNode, frame);
                    } catch (IllegalArgumentException unavailableArm) {
                        continue;
                    }
                    List<MetricPoint> localMetric = incident.getNodes().subList(
                            local.firstIndex(), local.lastIndex() + 1).stream()
                            .map(LiveBPreviewService::geographic).map(frame::toMetric).toList();
                    MetricRegion localRegion = localMetric.size() == 1
                            ? aroundPoint(localMetric.get(0), MAXIMUM_JUNCTION_RELOCATION_METERS)
                            : MetricCorridorRegion.aroundPolyline(localMetric,
                                    MAXIMUM_JUNCTION_RELOCATION_METERS);
                    if (localRegion.polygons().stream().flatMap(List::stream).allMatch(point -> {
                        try {
                            frame.toGeographic(point);
                            return true;
                        } catch (IllegalArgumentException outsideFrame) {
                            return false;
                        }
                    })) {
                        collisionPolygons.addAll(localRegion.polygons());
                    }
                }
            }
        }
        if (config.heatmap().trackerMode() == TrackerMode.LEGACY_V02
                && config.heatmap().alignmentMode() == AlignmentMode.PRECISE_SHAPE) {
            for (int index=1;index<selection.segmentNodes().size()-1;index++) {
                Node node=selection.segmentNodes().get(index);var key=key(node);
                if (!selection.fixedNodes().contains(node) && !node.hasKeys()
                        && node.getReferrers().stream().allMatch(ref -> ref == selection.way())
                        && movable.remove(key)) removable.add(key);
            }
        }
        return new CaptureAuthority(Map.copyOf(occurrences), Set.copyOf(editable),
                Set.copyOf(movable), Set.copyOf(removable), Set.copyOf(protectedNodes), Map.copyOf(reasons),
                new MetricRegion(collisionPolygons), new MetricRegion(editPolygons));
    }

    private static boolean legacyEndpointMovementEligible(DataSet dataSet, Node boundary) {
        return !boundary.hasKeys()
                && boundary.getReferrers().stream().allMatch(referrer -> referrer instanceof Way)
                && dataSet.getRelations().stream().noneMatch(relation -> relation.getMembers().stream()
                        .anyMatch(member -> member.getMember() == boundary));
    }

    private static ManualJunctionEligibility.Decision evaluateCapturedJunction(
            NetworkSnapshot network, NetworkSnapshotCapture.Specification specification) {
        JunctionPolicy policy = specification.permissions().junctionPolicy();
        if (policy == JunctionPolicy.FIXED) {
            return null;
        }
        if (policy != JunctionPolicy.LEGACY_BOUNDED_MOVE) {
            return ManualJunctionEligibility.evaluate(network, specification);
        }
        if (!(network.primitives().get(specification.selectedWayKey()) instanceof DetachedWay selected)) {
            return new ManualJunctionEligibility.Decision(
                    ManualJunctionEligibility.Reason.INCOMPLETE_CLOSURE, null, null, Set.of());
        }
        OccurrenceRange range = specification.selectedRange();
        int wayLastIndex = selected.nodeKeys().size() - 1;
        if (range.firstIndex() == 0 && range.lastIndex() == wayLastIndex) {
            // Preserve the established full-way legacy junction policy exactly.
            return ManualJunctionEligibility.evaluate(network, specification);
        }
        for (int selectedIndex = range.firstIndex(); selectedIndex <= range.lastIndex(); selectedIndex++) {
            boolean fixedPartialBoundary = selectedIndex == range.firstIndex()
                    && range.firstIndex() > 0
                    || selectedIndex == range.lastIndex() && range.lastIndex() < wayLastIndex;
            if (fixedPartialBoundary) {
                continue;
            }
            ManualJunctionEligibility.Decision decision = ManualJunctionEligibility.evaluateOccurrence(
                    network, specification, selectedIndex);
            if (decision.manualOnly()) {
                return decision;
            }
        }
        return null;
    }

    /** A junction-specific capture refusal before a complete detached closure exists. */
    public static final class ManualJunctionCaptureException extends IllegalArgumentException {
        private final ManualJunctionEligibility.Reason reason;

        public ManualJunctionCaptureException(ManualJunctionEligibility.Reason reason,
                String detail) {
            super(reason.name() + ": " + detail
                    + ". Adjust this junction manually, then run alignment again.");
            this.reason = reason;
        }

        public ManualJunctionEligibility.Reason reason() {
            return reason;
        }
    }

    private static boolean sourceCollinear(List<Node> selected, LocalMetricFrame frame) {
        MetricPoint first = frame.toMetric(geographic(selected.get(0)));
        MetricPoint middle = frame.toMetric(geographic(selected.get(1)));
        MetricPoint last = frame.toMetric(geographic(selected.get(2)));
        double dx = last.xMeters() - first.xMeters();
        double dy = last.yMeters() - first.yMeters();
        double lengthSquared = dx * dx + dy * dy;
        if (lengthSquared < 1.0) {
            return false;
        }
        double t = ((middle.xMeters() - first.xMeters()) * dx
                + (middle.yMeters() - first.yMeters()) * dy) / lengthSquared;
        double lateral = Math.abs((middle.xMeters() - first.xMeters()) * dy
                - (middle.yMeters() - first.yMeters()) * dx) / Math.sqrt(lengthSquared);
        return t > 0.05 && t < 0.95 && lateral <= 0.02;
    }

    private static MetricRegion aroundPoint(MetricPoint point, double radius) {
        return MetricRegion.rectangle(point.xMeters() - radius, point.yMeters() - radius,
                point.xMeters() + radius, point.yMeters() + radius);
    }

    private static List<OccurrenceRange> occurrenceRanges(Way way, Node node) {
        List<OccurrenceRange> result = new ArrayList<>();
        for (int index = 0; index < way.getNodesCount(); index++) {
            if (way.getNode(index) == node) {
                result.add(new OccurrenceRange(index, index));
            }
        }
        return List.copyOf(result);
    }

    private static PrimitiveKey key(Node node) {
        return PrimitiveKey.existing(PrimitiveKey.Type.NODE, node.getUniqueId());
    }

    private record CaptureAuthority(Map<PrimitiveKey, List<OccurrenceRange>> editableWayOccurrences,
            Set<PrimitiveKey> editableExistingKeys, Set<PrimitiveKey> movableNodes,
            Set<PrimitiveKey> removableNodes, Set<PrimitiveKey> protectedNodes,
            Map<PrimitiveKey, NodeAuthorityReason> reasons, MetricRegion collisionEnvelope,
            MetricRegion editRegion) {
        CaptureAuthority {
            editableWayOccurrences = Map.copyOf(editableWayOccurrences);
            editableExistingKeys = Set.copyOf(editableExistingKeys);
            movableNodes = Set.copyOf(movableNodes);
            removableNodes = Set.copyOf(removableNodes);
            protectedNodes = Set.copyOf(protectedNodes);
            reasons = Map.copyOf(reasons);
            Set<PrimitiveKey> authority = new LinkedHashSet<>(movableNodes);
            authority.addAll(removableNodes);
            authority.addAll(protectedNodes);
            if (!java.util.Collections.disjoint(movableNodes, protectedNodes)
                    || !java.util.Collections.disjoint(movableNodes, removableNodes)
                    || !java.util.Collections.disjoint(removableNodes, protectedNodes)
                    || !reasons.keySet().equals(authority)) {
                throw new IllegalArgumentException("Live capture node authority reasons are inconsistent");
            }
        }
    }

    /** Reduces only proved fixed-island edit authority before interval inference. */
    private static CaptureAuthority freezeFixedIslands(CaptureAuthority original,
            NetworkSnapshot initialNetwork, SelectedWayIntervalPartitioner.Partition partition,
            PrimitiveKey selectedWay) {
        Set<PrimitiveKey> frozenNodes = new LinkedHashSet<>();
        Set<PrimitiveKey> frozenReceivers = new LinkedHashSet<>();
        for (SelectedWayIntervalPartitioner.FixedIsland island : partition.fixedIslands()) {
            frozenNodes.addAll(island.occurrenceKeys());
            for (PrimitiveKey junction : island.junctionKeys()) {
                for (PrimitiveKey referrer : initialNetwork.incomingReferrerWatches()
                        .getOrDefault(junction, Set.of())) {
                    if (referrer.type() != PrimitiveKey.Type.WAY || referrer.equals(selectedWay)) {
                        continue;
                    }
                    frozenReceivers.add(referrer);
                    if (initialNetwork.primitives().get(referrer) instanceof DetachedWay receiver) {
                        frozenNodes.addAll(receiver.nodeKeys());
                    }
                }
            }
        }
        Map<PrimitiveKey, List<OccurrenceRange>> occurrences = new LinkedHashMap<>(
                original.editableWayOccurrences());
        frozenReceivers.forEach(occurrences::remove);
        Set<PrimitiveKey> editable = new LinkedHashSet<>(original.editableExistingKeys());
        editable.removeAll(frozenReceivers);
        Set<PrimitiveKey> movable = new LinkedHashSet<>(original.movableNodes());
        Set<PrimitiveKey> removable = new LinkedHashSet<>(original.removableNodes());
        Set<PrimitiveKey> protectedNodes = new LinkedHashSet<>(original.protectedNodes());
        Map<PrimitiveKey, NodeAuthorityReason> reasons = new LinkedHashMap<>(original.reasons());
        for (PrimitiveKey node : frozenNodes) {
            if (reasons.containsKey(node)) {
                movable.remove(node);
                removable.remove(node);
                editable.remove(node);
                protectedNodes.add(node);
                reasons.put(node, NodeAuthorityReason.EXPLICIT_FIXED);
            }
        }
        return new CaptureAuthority(occurrences, editable, movable, removable,
                protectedNodes, reasons, original.collisionEnvelope(), original.editRegion());
    }

    private static CaptureAuthority freezeManualJunction(CaptureAuthority original,
            PrimitiveKey selectedWay, ManualJunctionEligibility.Decision decision) {
        Set<PrimitiveKey> frozen = new LinkedHashSet<>(decision.affectedNodes());
        if (decision.reason() != ManualJunctionEligibility.Reason.PARTICIPATING_RELATION
                && decision.reason() != ManualJunctionEligibility.Reason.AFFECTED_NODE_TAGGED
                && decision.reason() != ManualJunctionEligibility.Reason.AFFECTED_NODE_RELATION
                && decision.reason() != ManualJunctionEligibility.Reason.LEGACY_POLICY) {
            frozen.addAll(original.reasons().keySet());
        }
        Set<PrimitiveKey> movable = new LinkedHashSet<>(original.movableNodes());
        Set<PrimitiveKey> removable = new LinkedHashSet<>(original.removableNodes());
        Set<PrimitiveKey> protectedNodes = new LinkedHashSet<>(original.protectedNodes());
        Set<PrimitiveKey> editable = new LinkedHashSet<>(original.editableExistingKeys());
        Map<PrimitiveKey, NodeAuthorityReason> reasons = new LinkedHashMap<>(original.reasons());
        for (PrimitiveKey node : original.reasons().keySet()) {
            if (frozen.contains(node)
                    || reasons.get(node) == NodeAuthorityReason.AUTHORIZED_RECEIVER_SHAPE) {
                movable.remove(node);
                removable.remove(node);
                editable.remove(node);
                protectedNodes.add(node);
                reasons.put(node, NodeAuthorityReason.EXPLICIT_FIXED);
            }
        }
        editable.removeIf(key -> key.type() == PrimitiveKey.Type.WAY && !key.equals(selectedWay));
        return new CaptureAuthority(Map.of(selectedWay,
                    original.editableWayOccurrences().get(selectedWay)), Set.copyOf(editable),
                Set.copyOf(movable), Set.copyOf(removable), Set.copyOf(protectedNodes),
                Map.copyOf(reasons), original.collisionEnvelope(), original.editRegion());
    }

    private static void requireSameJunctionSource(NetworkSnapshot original,
            NetworkSnapshot frozen, PrimitiveKey selectedWay,
            ManualJunctionEligibility.Decision decision) {
        // Edit authority can omit a relation payload after freezing, but every participating
        // way/node and its complete referrer inventory must remain identical.
        Set<PrimitiveKey> required = new LinkedHashSet<>(decision.affectedNodes());
        required.add(selectedWay);
        if (decision.junction() != null) required.add(decision.junction());
        if (decision.receiver() != null) required.add(decision.receiver());
        for (PrimitiveKey wayKey : List.of(selectedWay,
                decision.receiver() == null ? selectedWay : decision.receiver())) {
            if (original.primitives().get(wayKey) instanceof org.openstreetmap.josm.plugins
                    .wayheatmaptracer.model.DetachedWay way) {
                required.addAll(way.nodeKeys());
            }
        }
        original.closure().externalPorts().stream()
                .filter(port -> port.wayKey().equals(selectedWay)
                        || port.wayKey().equals(decision.receiver()))
                .forEach(port -> {
                    required.add(port.boundaryNodeKey());
                    required.add(port.outsideNeighborKey());
                });
        for (PrimitiveKey key : required) {
            if (!original.primitives().containsKey(key)
                    || !frozen.primitives().containsKey(key)
                    || !original.incomingReferrerWatches().containsKey(key)
                    || !frozen.incomingReferrerWatches().containsKey(key)
                    || !java.util.Objects.equals(original.primitives().get(key),
                    frozen.primitives().get(key))
                    || !java.util.Objects.equals(original.incomingReferrerWatches().get(key),
                            frozen.incomingReferrerWatches().get(key))) {
                throw new IllegalStateException("Junction source changed during capture");
            }
        }
    }

    public enum PreciseRefinementRefusal {
        INCOMPATIBLE_SETTINGS, STALE_ORIGINAL_SOURCE, PROTECTED_PARENT_GEOMETRY, NO_EDITABLE_INTERVAL
    }

    public static final class PreciseRefinementUnavailable extends IllegalStateException {
        private final PreciseRefinementRefusal reason;

        public PreciseRefinementUnavailable(PreciseRefinementRefusal reason, String message) {
            super(message);
            this.reason = reason;
        }

        public PreciseRefinementRefusal reason() {
            return reason;
        }
    }

    private record PreparedPreciseParent(RefinementRootAuthority root, Stage stage, Candidate candidate) { }

    private record LazyPreciseParent(RefinementReviewRoot review, CenterlineCandidate candidate, long revision) {
        void requireCurrent(List<EastNorth> preview) {
            review.requireAuthorityCurrent();
            if (review.selectionRevision() != revision || review.selectedCandidate() != candidate
                    || !review.selectedFinalGeometry().equals(preview)) {
                throw new PreciseRefinementUnavailable(PreciseRefinementRefusal.STALE_ORIGINAL_SOURCE,
                    "The selected Move preview changed during preparation. Select it again to retry.");
            }
        }
    }

    /** Authorizes sealing exactly one target from a live Move-to-Precise capture. */
    public static final class PreciseRefinementReceiptPermit {
        private final DataSet dataSet;
        private final NetworkSnapshotCapture.CapturedSnapshot original;
        private final NetworkSnapshotCapture.CapturedSnapshot target;

        private PreciseRefinementReceiptPermit(DataSet dataSet, NetworkSnapshotCapture.CapturedSnapshot original,
                NetworkSnapshotCapture.CapturedSnapshot target) {
            this.dataSet = dataSet;
            this.original = original;
            this.target = target;
        }

        public boolean authorizes(DataSet dataSet, NetworkSnapshotCapture.CapturedSnapshot original,
                NetworkSnapshotCapture.CapturedSnapshot target) {
            return this.dataSet == dataSet && this.original == original && this.target == target;
        }
    }

    /** Captured graph ownership independent of the invocation and its preview. */
    public static final class PreciseRefinementClosure {
        private final NetworkSnapshotCapture.CapturedSnapshot original;
        private final NetworkSnapshotCapture.CapturedSnapshot receipt;
        private final long retainedBytes;

        private PreciseRefinementClosure(NetworkSnapshotCapture.CapturedSnapshot original,
                NetworkSnapshotCapture.CapturedSnapshot receipt, long retainedBytes) {
            this.original = original;
            this.receipt = receipt;
            this.retainedBytes = retainedBytes;
        }

        public long retainedBytes() { return retainedBytes; }

        public void requireCurrent(DataSet dataSet, Runnable sourceCurrent, GeometryWorkContext work) {
            work.visit(GeometryWorkContext.Kind.BIND, 1);
            sourceCurrent.run();
            var lock = dataSet.getReadLock();
            lock.lock();
            try (var base = work.reserve("precise-refinement-recapture-workspace", PRECISE_CAPTURE_WORKSPACE_BYTES);
                    var facts = work.reserve("precise-refinement-recapture-facts", preciseCaptureBytes(dataSet, work));
                    var validation = PostprocessingValidationWork.openGrowingScratch(work)) {
                requireClosuresCurrent(dataSet);
            } finally {
                lock.unlock();
            }
            work.visit(GeometryWorkContext.Kind.BIND, 1);
            sourceCurrent.run();
        }

        public void requireCurrent(DataSet dataSet, Runnable sourceCurrent) {
            sourceCurrent.run();
            var lock = dataSet.getReadLock();
            lock.lock();
            try {
                requireClosuresCurrent(dataSet);
            } finally {
                lock.unlock();
            }
            sourceCurrent.run();
        }

        private void requireClosuresCurrent(DataSet dataSet) {
            original.requireCurrent(dataSet);
            receipt.requireCurrent(dataSet);
        }
    }

    /** Target facts for an explicit Move to Precise A/B request. */
    public static final class PreciseRefinementCapture {
        private final DataSet dataSet;
        private final NetworkSnapshotCapture.CapturedSnapshot original;
        private final NetworkSnapshotCapture.CapturedSnapshot target;
        private final SelectedWayIntervalPartitioner.Partition partition;
        private final AlignmentConfig originalConfig;
        private final String sourceIdentity;
        private final TrackerMode engine;
        private final String parentChoice;
        private final List<EastNorth> parentPreview;
        private final String settingsHash;
        private final PreciseRefinementClosure closure;
        private final GeometryWorkContext invocationWork;
        private final LazyPreciseParent lazyParent;
        private PreparedPreciseParent parent;
        private OperationTicket ticket;
        private NetworkSnapshotCapture.CapturedSnapshot pairedReceipt;

        private PreciseRefinementCapture(DataSet dataSet, NetworkSnapshotCapture.CapturedSnapshot original,
                NetworkSnapshotCapture.CapturedSnapshot target, SelectedWayIntervalPartitioner.Partition partition,
                AlignmentConfig originalConfig, String sourceIdentity, TrackerMode engine, String parentChoice,
                List<EastNorth> parentPreview, String settingsHash, long retainedBytes, GeometryWorkContext invocationWork,
                LazyPreciseParent lazyParent, PreparedPreciseParent parent, OperationTicket ticket) {
            this.dataSet = dataSet;
            this.original = original;
            this.target = target;
            this.partition = partition;
            this.originalConfig = originalConfig;
            this.sourceIdentity = sourceIdentity;
            this.engine = engine;
            this.parentChoice = parentChoice;
            this.parentPreview = List.copyOf(parentPreview);
            this.settingsHash = settingsHash;
            this.closure = new PreciseRefinementClosure(original, target, retainedBytes);
            this.invocationWork = invocationWork;
            this.lazyParent = lazyParent;
            this.parent = parent;
            this.ticket = ticket;
        }

        public NetworkSnapshotCapture.CapturedSnapshot originalReceipt() { return original; }
        public SelectedWayIntervalPartitioner.Partition partition() { return partition; }
        public AlignmentConfig originalConfig() { return originalConfig; }
        public String sourceIdentity() { return sourceIdentity; }
        public TrackerMode engine() { return engine; }
        public String parentChoice() { return parentChoice; }
        public List<EastNorth> parentPreview() { return parentPreview; }
        public String settingsHash() { return settingsHash; }
        public long retainedBytes() { return closure.retainedBytes(); }
        public PreciseRefinementClosure closure() { return closure; }

        void requireLazyCurrent(RefinementReviewRoot review, NetworkSnapshotCapture.CapturedSnapshot originalReceipt,
                GeometryWorkContext work) {
            if (lazyParent == null || lazyParent.review() != review || original != originalReceipt
                    || !invocationWork.sharesAccountingWith(work)) {
                throw new IllegalArgumentException("Precise capture belongs to another review or invocation");
            }
            requireCurrent(review.dataSet(), () -> lazyParent.requireCurrent(parentPreview), work);
        }

        /** Only the bootstrap that translated the pinned review may register a lazy root. */
        synchronized void translateLazyParent(LegacyRefinementBootstrap.Root prepared) {
            var stage = prepared.stage();
            var choice = selectedParent(stage);
            if (parent != null || lazyParent == null || prepared.receipt() != original
                    || !choice.id().value().equals(parentChoice) || !choice.nativeCandidateId().equals(lazyParent.candidate().id())
                    || !previewPoints(choice).equals(parentPreview)) {
                throw new IllegalArgumentException("Prepared root is not the captured Move choice");
            }
            parent = new PreparedPreciseParent(prepared.authority(), stage, choice);
        }

        /** Seals the captured facts only for the currently selected, live-issued operation on EDT. */
        public synchronized NetworkSnapshotCapture.CapturedSnapshot bindInvocation(RefinementSession session,
                RefinementRootAuthority root, Stage stage, OperationTicket actual, Candidate candidate,
                GeometryWorkContext work) {
            requirePreciseInvocation(session, root, stage, actual);
            if (parent == null || parent.root() != root || parent.stage() != stage || parent.candidate() != candidate
                    || actual.engine() != engine || !invocationWork.sharesAccountingWith(work)
                    || ticket != null && ticket != actual) {
                throw new IllegalArgumentException("Precise target belongs to a different Move invocation");
            }
            if (lazyParent != null) lazyParent.requireCurrent(parentPreview);
            var receipt = pairedReceipt;
            if (receipt == null) {
                var permit = new PreciseRefinementReceiptPermit(dataSet, original, target);
                receipt = NetworkSnapshotCapture.sealPreciseRefinement(dataSet, original, target, permit);
            }
            requirePreciseInvocation(session, root, stage, actual);
            pairedReceipt = receipt;
            ticket = actual;
            return receipt;
        }

        public void requireCurrent(DataSet dataSet, Runnable sourceCurrent, GeometryWorkContext work) {
            closure.requireCurrent(dataSet, sourceCurrent, work);
        }

        public void requireCurrent(DataSet dataSet, Runnable sourceCurrent) {
            closure.requireCurrent(dataSet, sourceCurrent);
        }
    }

    private static final long PRECISE_CAPTURE_WORKSPACE_BYTES = 16L * 1024 * 1024;

    Accounted<PreciseRefinementCapture> capturePreciseRefinement(RefinementReviewRoot review,
            NetworkSnapshotCapture.CapturedSnapshot original, TrackerMode engine, CenterlineCandidate candidate,
            long revision, List<EastNorth> preview, GeometryWorkContext work) {
        var lazyParent = new LazyPreciseParent(review, candidate, revision);
        return capturePreciseRefinement(review.dataSet(), review.selection(), review.originalConfig(), original,
            review.sourceIdentity(), engine, review.choiceId(candidate), preview, () -> lazyParent.requireCurrent(preview),
            work, lazyParent, null, null);
    }

    /** Captures the target for a ticket already owned by the prepared history. */
    public Accounted<PreciseRefinementCapture> capturePreciseRefinement(DataSet dataSet, SelectionContext selection,
            RefinementSession session, RefinementRootAuthority root, NetworkSnapshotCapture.CapturedSnapshot original,
            Stage stage, OperationTicket ticket, Runnable requireCurrent, GeometryWorkContext work) {
        requirePreciseInvocation(session, root, stage, ticket);
        var parent = selectedParent(stage);
        if (root.network() != original.snapshot()) {
            throw new IllegalArgumentException("Precise capture requires its exact prepared Move invocation");
        }
        return capturePreciseRefinement(dataSet, selection, root.effectiveConfig(), original, root.sourceIdentity(),
            ticket.engine(), parent.id().value(), previewPoints(parent), () -> {
                requireCurrent.run();
                requirePreciseInvocation(session, root, stage, ticket);
            }, work, null, new PreparedPreciseParent(root, stage, parent), ticket);
    }

    private static void requirePreciseInvocation(RefinementSession session, RefinementRootAuthority root,
            Stage stage, OperationTicket ticket) {
        if (!session.ownsInvocation(stage, ticket) || !ticket.preciseTransition() || session.authority() != root) {
            throw new IllegalArgumentException("Precise capture requires its exact active Move invocation");
        }
    }

    private static Candidate selectedParent(Stage stage) {
        return stage.candidates().stream().filter(candidate -> candidate.id().equals(stage.selected())).findFirst().orElseThrow();
    }

    private static List<EastNorth> previewPoints(Candidate candidate) {
        var previews = candidate.payload().nativeGeometry().stream()
            .filter(preview -> preview.id().equals(candidate.nativeCandidateId())).toList();
        if (previews.size() != 1) throw new IllegalArgumentException("Exact selected parent preview unavailable");
        return previews.get(0).finalPreviewPoints();
    }

    private Accounted<PreciseRefinementCapture> capturePreciseRefinement(DataSet dataSet, SelectionContext selection,
            AlignmentConfig originalConfig, NetworkSnapshotCapture.CapturedSnapshot original, String sourceIdentity,
            TrackerMode engine, String parentChoice, List<EastNorth> parentPreview, Runnable requireReviewCurrent,
            GeometryWorkContext work, LazyPreciseParent lazyParent, PreparedPreciseParent parent, OperationTicket ticket) {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Precise refinement capture requires the event thread");
        }
        var heatmap = originalConfig.heatmap();
        if (heatmap.alignmentMode() != AlignmentMode.MOVE_EXISTING_NODES
                || engine != TrackerMode.CORRIDOR_AWARE && engine != TrackerMode.PROBABILISTIC
                || heatmap.parallelWayAwareness()
                || !"EPSG:3857".equals(ProjectionRegistry.getProjection().toCode())) {
            throw new PreciseRefinementUnavailable(PreciseRefinementRefusal.INCOMPATIBLE_SETTINGS,
                "This selection or frozen source policy cannot run Precise refinement. Start a fresh Precise Shape alignment.");
        }
        var source = original.specification();
        if (sourceIdentity.isBlank() || parentChoice.isBlank() || parentPreview.size() != source.selectedRange().size()) {
            throw new PreciseRefinementUnavailable(PreciseRefinementRefusal.STALE_ORIGINAL_SOURCE,
                "Select the original Move preview again before starting Precise refinement.");
        }
        work.visit(GeometryWorkContext.Kind.BIND, 1);
        requireReviewCurrent.run();
        var memory = work.owner().child("precise-refinement-network");
        try (var workspace = work.reserveOn(memory, "precise-refinement-capture-workspace", PRECISE_CAPTURE_WORKSPACE_BYTES);
                var validation = PostprocessingValidationWork.openGrowingScratch(work)) {
            PreciseRefinementCapture capture;
            var lock = dataSet.getReadLock();
            lock.lock();
            try {
                work.visit(GeometryWorkContext.Kind.BIND, 1);
                if (selection.way().getDataSet() != dataSet
                        || !source.selectedWayKey().equals(PrimitiveKey.existing(PrimitiveKey.Type.WAY, selection.way().getUniqueId()))
                        || !source.selectedRange().equals(new OccurrenceRange(selection.startIndex(), selection.endIndex()))
                        || selection.endIndex() >= selection.way().getNodesCount()
                        || !selection.segmentNodes().equals(selection.way().getNodes().subList(selection.startIndex(), selection.endIndex() + 1))) {
                    throw new PreciseRefinementUnavailable(PreciseRefinementRefusal.STALE_ORIGINAL_SOURCE,
                        "The original selected way or occurrence range changed. Run alignment again.");
                }
                long retainedBytes = preciseCaptureBytes(dataSet, work);
                try (var scratch = work.reserveOn(memory, "precise-refinement-original-recapture-facts", retainedBytes)) {
                    SelectionIntegrity.requireNoRepeatedNodeOccurrences(selection.way(), selection.startIndex(), selection.endIndex());
                    original.requireCurrent(dataSet);
                }
                var retained = work.reserveOn(memory, "precise-refinement-capture-facts", retainedBytes);
                var frame = source.metricFrame();
                var permissions = source.permissions();
                var points = selection.segmentNodes().stream().map(LiveBPreviewService::geographic).map(frame::toMetric).toList();
                var decision = MetricCorridorRegion.aroundPolyline(points, permissions.ordinaryRadiusMeters());
                // The refined worker uses the existing explicit-cleanup-Off path. Freeze the
                // original settings verbatim for source planning and identify the target mode separately.
                var policy = new AlignmentConfig(heatmap.withTrackerMode(engine).withAlignmentMode(AlignmentMode.PRECISE_SHAPE),
                    GeometryCleanupConfig.disabled(), originalConfig.searchHalfWidthMetersOverride());
                var authority = captureAuthority(dataSet, selection, source.selectedWayKey(), source.selectedRange(),
                    frame, decision, permissions, policy);
                authority = retainOriginalProtection(authority, original.snapshot());
                var id = "precise-refinement-" + java.util.UUID.randomUUID();
                var specification = preciseSpecification(id, source, authority, engine);
                var target = NetworkSnapshotCapture.captureBound(dataSet, specification);
                var partition = SelectedWayIntervalPartitioner.partition(target.snapshot(), specification);
                if (!partition.fixedIslands().isEmpty()) {
                    authority = freezeFixedIslands(authority, target.snapshot(), partition, source.selectedWayKey());
                    specification = preciseSpecification(id, source, authority, engine)
                        .withReadOnlyPortsFrom(target.snapshot(), partition.provedPorts());
                    try (var scratch = work.reserveOn(memory, "precise-refinement-fixed-recapture-facts", retainedBytes)) {
                        target = NetworkSnapshotCapture.captureBound(dataSet, specification);
                    }
                    if (!SelectedWayIntervalPartitioner.verifyFrozenParity(partition, target.snapshot())) {
                        throw new PreciseRefinementUnavailable(PreciseRefinementRefusal.STALE_ORIGINAL_SOURCE,
                            "The protected Precise interval evidence changed. Run alignment again.");
                    }
                }
                if (partition.slideIntervals().isEmpty()) {
                    throw new PreciseRefinementUnavailable(PreciseRefinementRefusal.NO_EDITABLE_INTERVAL,
                        "Protected junctions leave no editable Precise interval in this selection.");
                }
                String settings = hash(heatmap.withAlignmentMode(AlignmentMode.PRECISE_SHAPE).toRedactedJson(),
                    originalConfig.cleanup().toRedactedJson(), permissions.canonicalIdentity());
                capture = new PreciseRefinementCapture(dataSet, original, target, partition, originalConfig,
                    sourceIdentity, engine, parentChoice, parentPreview, settings, retainedBytes, work,
                    lazyParent, parent, ticket);
                retained.adopt(capture.closure());
            } finally {
                lock.unlock();
            }
            work.visit(GeometryWorkContext.Kind.BIND, 1);
            requireReviewCurrent.run();
            return new Accounted<>(capture, memory);
        } catch (RuntimeException | Error failure) {
            memory.close();
            throw failure;
        }
    }

    private static long preciseCaptureBytes(DataSet dataSet, GeometryWorkContext work) {
        var ways = dataSet.getWays();
        var relations = dataSet.getRelations();
        long count = (long) dataSet.getNodes().size() + ways.size() + relations.size();
        long references = 0;
        for (var way : ways) {
            work.visit(GeometryWorkContext.Kind.BIND, 1);
            references = Math.addExact(references, way.getNodesCount());
        }
        for (var relation : relations) {
            work.visit(GeometryWorkContext.Kind.BIND, 1);
            references = Math.addExact(references, relation.getMembersCount());
        }
        return Math.addExact(1048576L, Math.addExact(Math.multiplyExact(count, 1024L), Math.multiplyExact(references, 128L)));
    }

    private static NetworkSnapshotCapture.Specification preciseSpecification(String id,
            NetworkSnapshotCapture.Specification original, CaptureAuthority authority, TrackerMode engine) {
        var specification = new NetworkSnapshotCapture.Specification(id, original.datasetIdentity(),
            original.sourceGeneration(), original.selectedWayKey(), original.selectedRange(), original.metricFrame(),
            authority.collisionEnvelope(), authority.editRegion(), authority.editableWayOccurrences(),
            authority.editableExistingKeys(), authority.movableNodes(), authority.removableNodes(), authority.protectedNodes(),
            true, original.permissions()).withDisconnectionSource(original.disconnectionSource());
        return original.fixedReceiverGeometry() || usesFixedReceiverPolicy(engine, original.permissions())
            ? specification.withFixedReceiverGeometry() : specification;
    }

    private static CaptureAuthority retainOriginalProtection(CaptureAuthority authority, NetworkSnapshot original) {
        var closure = original.closure();
        var movable = new LinkedHashSet<>(authority.movableNodes());
        movable.retainAll(closure.movableExistingNodeKeys());
        var reasons = new LinkedHashMap<>(authority.reasons());
        var protectedNodes = new LinkedHashSet<>(authority.protectedNodes());
        for (var key : authority.movableNodes()) {
            if (!movable.contains(key)) {
                protectedNodes.add(key);
                reasons.put(key, NodeAuthorityReason.EXPLICIT_FIXED);
            }
        }
        var editable = new LinkedHashSet<>(authority.editableExistingKeys());
        editable.retainAll(closure.editableExistingKeys());
        editable.removeAll(protectedNodes);
        var occurrences = new LinkedHashMap<>(authority.editableWayOccurrences());
        occurrences.entrySet().removeIf(entry -> !editable.contains(entry.getKey()));
        if (occurrences.entrySet().stream().anyMatch(entry -> !closure.editableWayOccurrences()
                .getOrDefault(entry.getKey(), List.of()).containsAll(entry.getValue()))) {
            throw new PreciseRefinementUnavailable(PreciseRefinementRefusal.INCOMPATIBLE_SETTINGS,
                "The frozen junction permissions cannot be reused for this Precise refinement.");
        }
        return new CaptureAuthority(occurrences, editable, movable, authority.removableNodes(), protectedNodes, reasons,
            authority.collisionEnvelope(), authority.editRegion());
    }

    /** Original Legacy edit authority plus a separate captured refinement partition; no engine execution. */
    public record LegacyRootSeed(NetworkSnapshotCapture.Specification specification, NetworkSnapshot network,
            NetworkSnapshotCapture.CapturedSnapshot receipt, SelectedWayIntervalPartitioner.Partition partition, LocalMetricFrame frame,
            List<GeographicPoint> sourceGeographic, List<MetricPoint> sourceMetric,
            double decisionRadiusMeters, double sampleStepMeters, String sourceIdentity,
            String projectionCode, String settingsHash) {
        public LegacyRootSeed { sourceGeographic=List.copyOf(sourceGeographic); sourceMetric=List.copyOf(sourceMetric); }
    }

    /** Explicit-refinement-only capture. Never freezes original Legacy rights through a modern partition. */
    public Accounted<LegacyRootSeed> captureLegacyRootSeed(DataSet dataSet, SelectionContext selection,
            AlignmentConfig config, double decisionRadiusMeters, double sampleStepMeters,
            String sourceIdentity, AttemptMemoryLedger.Owner owner) {
        return captureLegacyRootSeed(dataSet,selection,config,decisionRadiusMeters,sampleStepMeters,sourceIdentity,owner,null);
    }
    /** New smoothing admission only; the original detached authority capture remains the same algorithm. */
    public Accounted<LegacyRootSeed> captureLegacyRootSeed(DataSet dataSet,SelectionContext selection,
            AlignmentConfig config,double decisionRadiusMeters,double sampleStepMeters,String sourceIdentity,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext work) {
        java.util.Objects.requireNonNull(work);
        return captureLegacyRootSeed(dataSet,selection,config,decisionRadiusMeters,sampleStepMeters,sourceIdentity,work.owner(),work);
    }
    public Accounted<LegacyRootSeed> captureLegacyRootSeed(DataSet dataSet,SelectionContext selection,
            AlignmentConfig config,double decisionRadiusMeters,double sampleStepMeters,String sourceIdentity,AttemptMemoryLedger.Owner owner,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext work) {
        if (!SwingUtilities.isEventDispatchThread()) throw new IllegalStateException("Legacy root facts require the event thread");
        if (config.heatmap().trackerMode()!=TrackerMode.LEGACY_V02 || !"EPSG:3857".equals(ProjectionRegistry.getProjection().toCode())
                || !Double.isFinite(decisionRadiusMeters) || decisionRadiusMeters<=0 || !Double.isFinite(sampleStepMeters) || sampleStepMeters<=0)
            throw new IllegalArgumentException("Legacy refinement source frame is unsupported");
        var memory=owner.child("original-legacy-network-capture");
        try {
            // Admit inventory/metadata before any detached capture allocation. No imagery or engine work here.
            var scratch=work==null?memory.reserve(16L*1024*1024):work.reserveOn(memory,"original-legacy-capture-workspace",16L*1024*1024);
            long count=(long)dataSet.getNodes().size()+dataSet.getWays().size()+dataSet.getRelations().size();
            long references=0;for(var way:dataSet.getWays())references=Math.addExact(references,way.getNodesCount());
            for(var relation:dataSet.getRelations())references=Math.addExact(references,relation.getMembersCount());
            long retainedBytes=Math.addExact(1048576L,Math.addExact(Math.multiplyExact(count,1024L),Math.multiplyExact(references,128L)));
            var retained=work==null?memory.reserve(retainedBytes):work.reserveOn(memory,"original-legacy-capture-facts",retainedBytes);
            var source=selection.segmentNodes().stream().map(LiveBPreviewService::geographic).toList();
            var frame=ManagedModernPreviewSource.managedFrame(source,config.heatmap().inferenceZoom(),decisionRadiusMeters);
            var metric=source.stream().map(frame::toMetric).toList();
            var permissions=config.heatmap().adjustJunctionNodes()
                ? new RecoveryPermissions(false,decisionRadiusMeters,decisionRadiusMeters,JunctionPolicy.LEGACY_BOUNDED_MOVE,false)
                : RecoveryPermissions.disabled(decisionRadiusMeters);
            var way=PrimitiveKey.existing(PrimitiveKey.Type.WAY,selection.way().getUniqueId());
            var range=new OccurrenceRange(selection.startIndex(),selection.endIndex());
            var decision=MetricCorridorRegion.aroundPolyline(metric,decisionRadiusMeters);
            var authority=captureAuthority(dataSet,selection,way,range,frame,decision,permissions,config);
            String settings=hash(config.heatmap().toRedactedJson(),config.cleanup().toRedactedJson(),permissions.canonicalIdentity());
            var specification=new NetworkSnapshotCapture.Specification("legacy-original-"+java.util.UUID.randomUUID(),
                "josm-dataset-"+Integer.toUnsignedString(System.identityHashCode(dataSet)),Math.max(0L,config.heatmap().cacheBuster()),
                way,range,frame,authority.collisionEnvelope(),decision,authority.editableWayOccurrences(),
                authority.editableExistingKeys(),authority.movableNodes(),authority.removableNodes(),authority.protectedNodes(),
                config.heatmap().alignmentMode()==AlignmentMode.PRECISE_SHAPE,permissions).withFixedReceiverGeometry();
            var receipt=NetworkSnapshotCapture.captureOriginalLegacyBound(dataSet,specification,selection,config);
            specification=receipt.specification();
            var network=receipt.snapshot();
            var partition=SelectedWayIntervalPartitioner.partition(network,specification);
            var result=new LegacyRootSeed(specification,network,receipt,partition,frame,source,metric,decisionRadiusMeters,sampleStepMeters,
                sourceIdentity,ProjectionRegistry.getProjection().toCode(),settings);
            retained.adopt(result);scratch.close();return new Accounted<>(result,memory);
        } catch(RuntimeException|Error failure) { memory.close();throw failure; }
    }

    /** Captures the detached managed source/network seed on the EDT before background acquisition. */
    public ManagedCaptureSeed captureManagedSeed(DataSet dataSet, SelectionContext selection,
            AlignmentConfig config, String sourceIdentity) {
        return captureManagedSeed(dataSet, selection, config, sourceIdentity,
                RecoveryPermissions.disabled(config.heatmap().searchHalfWidthMeters()));
    }

    /** Captures a managed seed with the frozen recovery and junction permissions. */
    public ManagedCaptureSeed captureManagedSeed(DataSet dataSet, SelectionContext selection,
            AlignmentConfig config, String sourceIdentity, RecoveryPermissions permissions) {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Managed preview seed capture must execute on the EDT");
        }
        if (permissions == null) {
            throw new IllegalArgumentException("Managed preview recovery permissions are required");
        }
        requireManagedSupported(selection, config);
        String parameterHash = captureParameterHash(config.heatmap().trackerMode(), config.heatmap().alignmentMode(), true);
        List<GeographicPoint> source = selection.segmentNodes().stream()
                .map(LiveBPreviewService::geographic).toList();
        LocalMetricFrame frame = ManagedModernPreviewSource.managedFrame(source,
                config.heatmap().inferenceZoom(), config.heatmap().searchHalfWidthMeters()
                        * (config.heatmap().trackerMode() == TrackerMode.LEGACY_THEN_B
                                ? 1.0 + Math.sqrt(2.0) : 1.0));
        List<MetricPoint> metric = source.stream().map(frame::toMetric).toList();
        double radius = config.heatmap().searchHalfWidthMeters();
        requireDisconnectionPolicy(permissions);
        if (permissions.ordinaryRadiusMeters() > radius + 1.0e-9) {
            throw new IllegalArgumentException(
                    "Managed preview recovery radius exceeds the captured decision corridor");
        }
        PrimitiveKey way = PrimitiveKey.existing(PrimitiveKey.Type.WAY, selection.way().getUniqueId());
        OccurrenceRange range = new OccurrenceRange(selection.startIndex(), selection.endIndex());
        MetricRegion decision = MetricCorridorRegion.aroundPolyline(metric, radius);
        CaptureAuthority authority = captureAuthority(dataSet, selection, way, range, frame,
                decision, permissions, config);
        String settingsHash = hash(config.heatmap().toRedactedJson(), config.cleanup().toRedactedJson(),
                permissions.canonicalIdentity());
        String snapshotId = "live-managed-network-" + hash(Long.toString(selection.way().getUniqueId()),
                source.toString(), settingsHash).substring(0, 16);
        NetworkSnapshotCapture.Specification specification = new NetworkSnapshotCapture.Specification(snapshotId,
                "josm-dataset-" + Integer.toUnsignedString(System.identityHashCode(dataSet)),
                Math.max(0L, config.heatmap().cacheBuster()), way, range,
                frame, authority.collisionEnvelope(), authority.editRegion(),
                authority.editableWayOccurrences(), authority.editableExistingKeys(), authority.movableNodes(),
                authority.removableNodes(), authority.protectedNodes(), true, permissions);
        if (usesFixedReceiverPolicy(config.heatmap().trackerMode(), permissions))
            specification = specification.withFixedReceiverGeometry();
        var originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
        NetworkSnapshot network = originalReceipt.snapshot();
        NetworkSnapshot initialSource = network;
        specification = specification.withDisconnectionSource(initialSource);
        if(!originalReceipt.specification().equals(specification)) {
            originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
            network=originalReceipt.snapshot();
        }
        SelectedWayIntervalPartitioner.Partition intervalPartition =
                SelectedWayIntervalPartitioner.partition(network, specification);
        if (usesFixedIntervalBatch(intervalPartition, config.heatmap().trackerMode())) {
            if (config.heatmap().trackerMode() == TrackerMode.LEGACY_THEN_B
                    && !specification.fixedReceiverGeometry()) {
                specification = specification.withFixedReceiverGeometry();
                originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
                network = originalReceipt.snapshot();
                intervalPartition = SelectedWayIntervalPartitioner.partition(network, specification);
            }
            authority = freezeFixedIslands(authority, network, intervalPartition, way);
            specification = new NetworkSnapshotCapture.Specification(snapshotId,
                    specification.datasetIdentity(), specification.sourceGeneration(), way, range,
                    frame, authority.collisionEnvelope(), authority.editRegion(),
                    authority.editableWayOccurrences(), authority.editableExistingKeys(),
                    authority.movableNodes(), authority.removableNodes(), authority.protectedNodes(),
                    true, permissions).withDisconnectionSource(initialSource).withReadOnlyPortsFrom(network,
                            intervalPartition.provedPorts());
            if (config.heatmap().trackerMode() == TrackerMode.PROBABILISTIC
                    || config.heatmap().trackerMode() == TrackerMode.LEGACY_THEN_B)
                specification = specification.withFixedReceiverGeometry();
            originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
            network = originalReceipt.snapshot();
            if (!SelectedWayIntervalPartitioner.verifyFrozenParity(intervalPartition, network)) {
                throw new ManualJunctionCaptureException(
                        ManualJunctionEligibility.Reason.INCOMPLETE_CLOSURE,
                        "fixed-island source changed during read-only recapture");
            }
            return new ManagedCaptureSeed(specification, network, source, metric, frame,
                    config.heatmap().color(), radius, config.heatmap().sampleStepMeters(),
                    settingsHash, parameterHash,
                    config.cleanup(), config.heatmap().alignmentMode(),
                    config.heatmap().trackerMode(), sourceIdentity,
                    ProjectionRegistry.getProjection().toCode(), null, intervalPartition,
                    config.heatmap().intensitySamplingMode(),
                    AlignmentTileSourcePlan.from(config.heatmap()),
                    requestedAlternativeMappings(config.heatmap())).withInitialSource(initialSource).withOriginalReceipt(originalReceipt);
        }
        ManualJunctionEligibility.Decision junction = evaluateCapturedJunction(network,
                specification);
        if (junction != null && junction.manualOnly()) {
            NetworkSnapshot originalNetwork = network;
            authority = freezeManualJunction(authority, way, junction);
            specification = new NetworkSnapshotCapture.Specification(snapshotId,
                    specification.datasetIdentity(), specification.sourceGeneration(), way, range,
                    frame, authority.collisionEnvelope(), authority.editRegion(),
                    authority.editableWayOccurrences(), authority.editableExistingKeys(),
                    authority.movableNodes(), authority.removableNodes(), authority.protectedNodes(),
                    true, permissions).withDisconnectionSource(initialSource);
            if (usesFixedReceiverPolicy(config.heatmap().trackerMode(), permissions))
                specification = specification.withFixedReceiverGeometry();
            originalReceipt=NetworkSnapshotCapture.captureNativeBound(dataSet, specification, config.heatmap().alignmentMode());
            network = originalReceipt.snapshot();
            requireSameJunctionSource(originalNetwork, network, specification.selectedWayKey(),
                    junction);
        }
        return new ManagedCaptureSeed(specification, network,
                source, metric, frame, config.heatmap().color(), radius,
                config.heatmap().sampleStepMeters(), settingsHash,
                parameterHash,
                config.cleanup(), config.heatmap().alignmentMode(),
                config.heatmap().trackerMode(), sourceIdentity,
                ProjectionRegistry.getProjection().toCode(), junction, null,
                config.heatmap().intensitySamplingMode(),
                AlignmentTileSourcePlan.from(config.heatmap()),
                requestedAlternativeMappings(config.heatmap())).withInitialSource(initialSource).withOriginalReceipt(originalReceipt);
    }

    private static List<String> requestedAlternativeMappings(
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig heatmap) {
        if (heatmap.intensitySamplingMode() != IntensitySamplingMode.COLOR_MAPPING
                || !heatmap.multiColorDetection()) {
            return List.of();
        }
        return AlignmentService.alternativeDetectorMappings().stream()
                .filter(mapping -> !mapping.equals(heatmap.color())).toList();
    }

    /** Attaches immutable native pixels to an EDT-captured seed without retaining credentials. */
    public Captured attachManagedRaster(ManagedCaptureSeed seed, ManagedModernPreviewSource.Raster raster) {
        if (seed == null || raster == null || !seed.palette().equals(raster.palette())
                || !seed.sourceIdentity().equals(raster.sourceIdentity())
                || seed.specification().sourceGeneration() != raster.generation().value()) {
            throw new IllegalArgumentException("Managed raster does not match its captured seed");
        }
        MetricRasterGrid grid = managedEvidenceGrid(seed, raster.zoom());
        return new Captured(null, raster, seed.specification(), seed.network(), seed.sourceGeographic(),
                seed.sourceMetric(), grid, seed.palette(), seed.searchRadiusMeters(),
                seed.sampleStepMeters(), seed.settingsHash(), seed.parameterHash(), seed.cleanup(),
                seed.geometryMode(), seed.engine(),
                seed.projectionCode(), seed.junctionDecision(), seed.intervalPartition(),
                seed.intensityMode()).withInitialSource(seed.disconnectionSource()).withOriginalReceipt(seed.originalReceipt());
    }

    /** Attaches the exact coordinator-owned source set and frozen selected-raster detector plan. */
    public Captured attachManagedSources(ManagedCaptureSeed seed,
            ManagedModernPreviewSource.SourceRasters sources, TileFetchCoordinator owner) {
        if (seed == null || sources == null || owner == null || seed.sourcePlan() == null
                || !seed.sourcePlan().equals(sources.plan())
                || !seed.palette().equals(sources.selectedRaster().palette())
                || !seed.sourceIdentity().equals(sources.selectedRaster().sourceIdentity())
                || seed.specification().sourceGeneration()
                        != sources.selectedRaster().generation().value()
                || !owner.isActiveGeneration(sources.selectedRaster().generation())) {
            throw new IllegalArgumentException("Managed source set does not match its captured seed");
        }
        ManagedModernPreviewSource.Raster selected = sources.selectedRaster();
        MetricRasterGrid grid = managedEvidenceGrid(seed, selected.zoom());
        return new Captured(null, selected, seed.specification(), seed.network(),
                seed.sourceGeographic(), seed.sourceMetric(), grid, seed.palette(),
                seed.searchRadiusMeters(), seed.sampleStepMeters(), seed.settingsHash(),
                seed.parameterHash(), seed.cleanup(), seed.geometryMode(), seed.engine(),
                seed.projectionCode(), seed.junctionDecision(), seed.intervalPartition(),
                seed.intensityMode(), sources, owner, seed.alternativeMappings())
                .withInitialSource(seed.disconnectionSource()).withOriginalReceipt(seed.originalReceipt());
    }

    /** Adds image support for a shifted Legacy reference without extending original edit authority. */
    private static MetricRasterGrid managedEvidenceGrid(ManagedCaptureSeed seed, int zoom) {
        MetricRasterGrid original = ManagedModernPreviewSource.managedOutputGrid(seed.frame(),
                seed.sourceMetric(), zoom, seed.searchRadiusMeters());
        if (seed.engine() != TrackerMode.LEGACY_THEN_B) return original;
        // B's rectangular segment corridors may extend sqrt(2)*radius along either
        // axis around the Legacy path. Expand by whole cells to preserve source phase.
        int halo = (int) Math.ceil(Math.sqrt(2.0) * seed.searchRadiusMeters() / original.pitchMeters());
        return new MetricRasterGrid(original.coordinateFrame(), original.pixelCenterToMetric(-halo, -halo),
                original.xAxisEastUnit(), original.xAxisNorthUnit(), original.yAxisEastUnit(),
                original.yAxisNorthUnit(), original.pitchMeters(),
                Math.addExact(original.width(), Math.multiplyExact(2, halo)),
                Math.addExact(original.height(), Math.multiplyExact(2, halo)));
    }

    /** Runs RasterEvidenceCapture, production B, and common final processing off the EDT. */
    public Computed compute(Captured captured, CancellationProbe cancellation) {
        return compute(captured, cancellation, null);
    }

    /** Ordinary sequential Hybrid retains its EDT-captured native Legacy source policy. */
    public Computed compute(Captured captured, CancellationProbe cancellation, LegacyBInvocation legacy) {
        if (captured != null && ((captured.engine() == TrackerMode.LEGACY_THEN_B) != (legacy != null))) {
            throw new IllegalArgumentException("Sequential Hybrid requires its captured Legacy source policy");
        }
        var ledger = legacy == null ? null : AttemptMemoryLedger.production();
        try (var owner = ledger == null ? null : ledger.rootOwner()) {
            return computeOwned(captured, cancellation, legacy, owner, LegacyBPipeline.Deadline.production());
        }
    }

    private Computed computeOwned(Captured captured, CancellationProbe cancellation,
            LegacyBInvocation legacy, AttemptMemoryLedger.Owner owner, LegacyBPipeline.Deadline deadline) {
        if (SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Live preview inference must execute off the EDT");
        }
        if (captured == null || cancellation == null) {
            throw new IllegalArgumentException("Live preview computation is incomplete");
        }
        SelectedWayIntervalPartitioner.Partition partition = captured.intervalPartition() == null
                ? SelectedWayIntervalPartitioner.partition(captured.network(), captured.specification())
                : captured.intervalPartition();
        if (captured.intervalPartition() != null
                && !SelectedWayIntervalPartitioner.verifyFrozenParity(partition, captured.network())) {
            throw new IllegalStateException("Frozen interval source changed before inference");
        }
        TraceBudgets limit = TraceBudgets.defaults();
        if (captured.engine() == TrackerMode.LEGACY_THEN_B)
            return computeLegacyBAttempt(captured,partition,cancellation,legacy,owner,deadline,limit);
        ChoiceRun nativeRun = computeChoice(captured, partition, null, "selected-visible", 0,
                limit, cancellation, legacy, owner, deadline);
        if (captured.sourceRasters() == null || captured.intensityMode()
                != IntensitySamplingMode.COLOR_MAPPING) {
            return nativeRun.computed();
        }
        long remainingPairs = limit.maximumPairVisits() - nativeRun.usage().pairVisits();
        long remainingTransitions = limit.maximumTransitions() - nativeRun.usage().transitions();
        boolean budgetBlocked = false;
        List<DetectorAttempt> attempts = new ArrayList<>();
        ManagedModernPreviewSource.SourceRasters sources = captured.sourceRasters();
        if (sources.plan().aggregateDetectorRequested()) {
            String mapping = "all-colors-combined";
            if (sources.aggregateAvailability()
                    != ManagedModernPreviewSource.AggregateAvailability.COMPLETE) {
                attempts.add(new DetectorAttempt(mapping, mapping,
                        DetectorAttemptStatus.SOURCE_UNAVAILABLE, null));
            } else {
                if (!sources.provenCompleteAggregate(captured.sourceOwner())) {
                    throw new IllegalStateException("Managed aggregate source proof became stale");
                }
                if (remainingPairs <= 0 || remainingTransitions <= 0) {
                    attempts.add(new DetectorAttempt(mapping, mapping,
                            DetectorAttemptStatus.RESOURCE_LIMIT, null));
                } else {
                    try {
                        ChoiceRun aggregate = computeChoice(captured, partition, mapping, mapping, 1,
                                remainingBudget(limit, remainingPairs, remainingTransitions), cancellation,
                                legacy, owner, deadline);
                        attempts.add(new DetectorAttempt(mapping, mapping,
                                DetectorAttemptStatus.PRODUCED, aggregate.computed()));
                        remainingPairs -= aggregate.usage().pairVisits();
                        remainingTransitions -= aggregate.usage().transitions();
                    } catch (IntervalTraceBatch.ResourceLimitException
                            | RasterEvidenceCapture.ResourceLimitException exception) {
                        // A partially completed interval has unreported work. No later choice
                        // may spend from a budget whose remaining amount is now unknown.
                        attempts.add(new DetectorAttempt(mapping, mapping,
                                DetectorAttemptStatus.RESOURCE_LIMIT, null));
                        budgetBlocked = true;
                    }
                }
            }
        }
        int preference = 2;
        for (String mapping : captured.alternativeMappings()) {
            cancellation.checkpoint();
            String tier = "selected-mapping-" + mapping;
            if (budgetBlocked || remainingPairs <= 0 || remainingTransitions <= 0) {
                attempts.add(new DetectorAttempt(mapping, tier,
                        DetectorAttemptStatus.RESOURCE_LIMIT, null));
                continue;
            }
            try {
                ChoiceRun choice = computeChoice(captured, partition, mapping, tier, preference++,
                        remainingBudget(limit, remainingPairs, remainingTransitions), cancellation,
                        legacy, owner, deadline);
                attempts.add(new DetectorAttempt(mapping, tier,
                        DetectorAttemptStatus.PRODUCED, choice.computed()));
                remainingPairs -= choice.usage().pairVisits();
                remainingTransitions -= choice.usage().transitions();
            } catch (IntervalTraceBatch.ResourceLimitException
                    | RasterEvidenceCapture.ResourceLimitException exception) {
                attempts.add(new DetectorAttempt(mapping, tier,
                        DetectorAttemptStatus.RESOURCE_LIMIT, null));
                budgetBlocked = true;
            }
        }
        return nativeRun.computed().withSourceAttempts(attempts);
    }

    private record ChoiceRun(Computed computed, TraceWorkUsage usage) { }

    private record LegacyBChoiceSpec(String mapping, String sourceTier, int preference, boolean available) { }

    /** Actual discovery precedes one global parent allocation; B never runs for omitted parents. */
    private Computed computeLegacyBAttempt(Captured captured, SelectedWayIntervalPartitioner.Partition partition,
            CancellationProbe cancellation, LegacyBInvocation legacy, AttemptMemoryLedger.Owner owner,
            LegacyBPipeline.Deadline deadline, TraceBudgets limits) {
        if (captured.raster() == null && captured.sourceRasters() == null)
            throw new IllegalArgumentException("Sequential Hybrid requires its acquired managed source rasters");
        try (var managedCapture = captured.raster() != null ? null : new LegacyBSourceCapture.ManagedCapture(
                legacy.sampling(), captured.sourceRasters(), legacy.geometry().originalProjected(),
                captured.projectionCode(), cancellation, owner)) {
        var choices = new ArrayList<LegacyBChoiceSpec>();
        choices.add(new LegacyBChoiceSpec(null,"selected-visible",0,true));
        if (captured.sourceRasters() != null && captured.intensityMode() == IntensitySamplingMode.COLOR_MAPPING) {
            var sources = captured.sourceRasters();
            if (sources.plan().aggregateDetectorRequested()) choices.add(new LegacyBChoiceSpec("all-colors-combined",
                    "all-colors-combined",1,sources.aggregateAvailability() == ManagedModernPreviewSource.AggregateAvailability.COMPLETE));
            int preference = 2;
            for (var mapping : captured.alternativeMappings())
                choices.add(new LegacyBChoiceSpec(mapping,"selected-mapping-" + mapping,preference++,true));
        }
        var discoveries = new LinkedHashMap<LegacyBChoiceSpec,LegacyBDiscoveredChoice>();
        var failures = new LinkedHashMap<LegacyBChoiceSpec,DetectorAttempt>();
        boolean discoveryStopped = false;
        LegacyBPipeline.Reason inferenceStopReason = null;
        for (var choice : choices) {
            cancellation.checkpoint();
            if (!choice.available()) {
                failures.put(choice,new DetectorAttempt(choice.mapping(),choice.sourceTier(),DetectorAttemptStatus.SOURCE_UNAVAILABLE,null));
                continue;
            }
            if (discoveryStopped || deadline.expired()) {
                if (choice.mapping() == null) throw new IllegalStateException("Legacy discovery deadline expired before selected source");
                failures.put(choice,new DetectorAttempt(choice.mapping(),choice.sourceTier(),DetectorAttemptStatus.RESOURCE_LIMIT,null));
                if (inferenceStopReason == null) inferenceStopReason = LegacyBPipeline.Reason.DEADLINE;
                discoveryStopped = true; continue;
            }
            ModernDiagnosticCounters.begin();
            try {
                requireLegacyBSourceCurrent(captured);
                if ("all-colors-combined".equals(choice.mapping())
                        && !captured.sourceRasters().provenCompleteAggregate(captured.sourceOwner()))
                    throw new IllegalStateException("Managed aggregate source proof became stale");
                EvidenceSnapshot evidence = choice.mapping() == null ? captureEvidence(captured,cancellation)
                        : "all-colors-combined".equals(choice.mapping()) ? captureManagedAggregateEvidence(captured,cancellation)
                        : captureManagedMappingEvidence(captured,choice.mapping(),cancellation);
                var options = new ModernTracePipeline.Options(FIELD,captured.cleanup(),choice.sourceTier(),choice.preference());
                discoveries.put(choice,discoverLegacyBChoice(captured,partition,choice.mapping(),cancellation,legacy,
                        owner,deadline,evidence,options,managedCapture));
            } catch (AttemptMemoryLedger.ResourceLimitException | RasterEvidenceCapture.ResourceLimitException
                    | IntervalTraceBatch.ResourceLimitException resource) {
                if (choice.mapping() == null) throw resource;
                failures.put(choice,new DetectorAttempt(choice.mapping(),choice.sourceTier(),DetectorAttemptStatus.RESOURCE_LIMIT,null));
                inferenceStopReason = LegacyBPipeline.Reason.RESOURCE_LIMIT;
                discoveryStopped = true;
            } catch (java.util.concurrent.CancellationException cancelled) {
                if (cancellation.cancelled() || !deadline.expired() || choice.mapping() == null) throw cancelled;
                failures.put(choice,new DetectorAttempt(choice.mapping(),choice.sourceTier(),DetectorAttemptStatus.RESOURCE_LIMIT,null));
                inferenceStopReason = LegacyBPipeline.Reason.DEADLINE;
                discoveryStopped = true;
            } finally { ModernDiagnosticCounters.end(); }
        }
        var prepared = new ArrayList<>(discoveries.entrySet());
        var admissions = LegacyBParentAdmission.select(prepared.stream().map(entry -> new LegacyBParentAdmission.Source(
                entry.getKey().sourceTier(),entry.getValue().discovery().value().seeds().stream().map(seed -> seed.id()).toList())).toList());
        var completed = new LinkedHashMap<LegacyBChoiceSpec,Computed>();
        TraceWorkUsage used = TraceWorkUsage.none();
        for (int index = 0; index < prepared.size(); index++) {
            cancellation.checkpoint(); requireLegacyBSourceCurrent(captured);
            var entry = prepared.get(index); var choice = entry.getKey();
            var allocation = remainingLegacyBAllocation(limits,used);
            boolean allowed = inferenceStopReason == null && !deadline.expired() && allocation.isPresent();
            var reason = inferenceStopReason != null ? inferenceStopReason : deadline.expired()
                    ? LegacyBPipeline.Reason.DEADLINE : LegacyBPipeline.Reason.WORK_BUDGET;
            ModernDiagnosticCounters.begin();
            try {
                var run = finishLegacyBChoice(captured,entry.getValue(),admissions.get(index).admittedParentIds(),
                        allocation.orElse(limits),allowed,reason,cancellation,owner,deadline);
                used = used.plus(run.usage()); remainingLegacyBAllocation(limits,used);
                completed.put(choice,run.computed());
                if (inferenceStopReason == null && run.computed().legacyB().result().contactProofLimited())
                    inferenceStopReason = LegacyBPipeline.Reason.RESOURCE_LIMIT;
                // A refused native block may leave every counter positive. Stop on its actual
                // terminal receipt, not on remaining arithmetic or cap-only parent omissions.
                if (inferenceStopReason == null) {
                    for (var section : run.computed().legacyB().result().batch().sections()) {
                        if (section.execution().isPresent() && (section.execution().orElseThrow().authorityWorkLimited()
                                || section.execution().orElseThrow().run().result().status()
                                    == TraceHypothesisSet.Status.RESOURCE_LIMIT)
                                || section.reason() == LegacyBPipeline.Reason.RESOURCE_LIMIT) {
                            inferenceStopReason = LegacyBPipeline.Reason.RESOURCE_LIMIT; break;
                        }
                        if (section.reason() == LegacyBPipeline.Reason.DEADLINE
                                || section.reason() == LegacyBPipeline.Reason.WORK_BUDGET) {
                            inferenceStopReason = section.reason(); break;
                        }
                    }
                }
            } catch (AttemptMemoryLedger.ResourceLimitException | RasterEvidenceCapture.ResourceLimitException
                    | IntervalTraceBatch.ResourceLimitException resource) {
                if (choice.mapping() == null) throw resource;
                failures.put(choice,new DetectorAttempt(choice.mapping(),choice.sourceTier(),DetectorAttemptStatus.RESOURCE_LIMIT,null));
                if (inferenceStopReason == null) inferenceStopReason = LegacyBPipeline.Reason.RESOURCE_LIMIT;
            } finally { ModernDiagnosticCounters.end(); }
        }
        var root = completed.get(choices.get(0));
        if (root == null) throw new IllegalStateException("Selected Legacy source did not produce a completed assessment");
        var attempts = new ArrayList<DetectorAttempt>();
        for (int index = 1; index < choices.size(); index++) {
            var choice = choices.get(index); var produced = completed.get(choice);
            attempts.add(produced == null ? Objects.requireNonNull(failures.get(choice))
                    : new DetectorAttempt(choice.mapping(),choice.sourceTier(),DetectorAttemptStatus.PRODUCED,produced));
        }
        return root.withSourceAttempts(attempts);
        }
    }

    private static void requireLegacyBSourceCurrent(Captured captured) {
        if (captured.sourceOwner() != null && !captured.sourceOwner().isActiveGeneration(captured.managedRaster().generation()))
            throw new IllegalStateException("Managed source generation changed during inference");
    }

    private static java.util.Optional<TraceBudgets> remainingLegacyBAllocation(TraceBudgets limit, TraceWorkUsage used) {
        long pairs = limit.maximumPairVisits() - used.pairVisits();
        long transitions = limit.maximumTransitions() - used.transitions();
        int raw = limit.maximumRawAlternatives() - used.rawAlternatives();
        int distinct = limit.maximumDistinctAlternatives() - used.distinctAlternatives();
        if (pairs < 0 || transitions < 0 || raw < 0 || distinct < 0)
            throw new IllegalStateException("Shared B work exceeded the root attempt allocation");
        return pairs == 0 || transitions == 0 || raw == 0 || distinct == 0 ? java.util.Optional.empty()
                : java.util.Optional.of(new TraceBudgets(limit.maximumStatesPerProfile(),pairs,transitions,raw,Math.min(raw,distinct)));
    }

    private static TraceBudgets remainingBudget(TraceBudgets initial, long pairs, long transitions) {
        return new TraceBudgets(initial.maximumStatesPerProfile(), pairs, transitions,
                initial.maximumRawAlternatives(), initial.maximumDistinctAlternatives());
    }

    private ChoiceRun computeChoice(Captured captured,
            SelectedWayIntervalPartitioner.Partition partition, String mapping, String sourceTier,
            int preference, TraceBudgets budget, CancellationProbe cancellation,
            LegacyBInvocation legacy, AttemptMemoryLedger.Owner owner, LegacyBPipeline.Deadline deadline) {
        if (captured.sourceOwner() != null && !captured.sourceOwner()
                .isActiveGeneration(captured.managedRaster().generation())) {
            throw new IllegalStateException("Managed source generation changed during inference");
        }
        ModernDiagnosticCounters.begin();
        try {
            EvidenceSnapshot evidence = mapping == null ? captureEvidence(captured, cancellation)
                    : "all-colors-combined".equals(mapping)
                            ? captureManagedAggregateEvidence(captured, cancellation)
                            : captureManagedMappingEvidence(captured, mapping, cancellation);
            ModernTracePipeline.Options options = new ModernTracePipeline.Options(FIELD,
                    captured.cleanup(), sourceTier, preference);
            if (captured.engine() == TrackerMode.LEGACY_THEN_B) {
                return computeLegacyBChoice(captured, partition, mapping, budget, cancellation,
                        legacy, owner, deadline, evidence, options);
            }
            if (usesFixedIntervalBatch(partition, captured.engine())) {
                var proof=new ProducedEvidenceProof[1];
                IntervalTraceBatch batch = computePartitioned(captured, partition, cancellation,
                        evidence, options, budget,value->proof[0]=value);
                return new ChoiceRun(Computed.partitioned(captured, batch,
                        ModernDiagnosticCounters.snapshot()).withProducedEvidenceProof(proof[0]), batch.totalUsage());
            }
            var produced=producedRequest(captured,evidence,null,budget);TraceRequest request=produced.request();
            ModernTracePipeline.PipelineRun run = new ModernTracePipeline(new CorridorEngineAdapter(FIELD), usesCurrentB(captured))
                    .runWithUsage(request, evidence, captured.network(), options, cancellation,
                            request.corridorInput().filter(CorridorTraceInput::boundedBridgePolicy)
                                    .map(CorridorTraceInput::additionalFixedOccurrences).orElse(Set.of()));
            return new ChoiceRun(new Computed(captured, evidence, request, run.result(), options,
                    ModernDiagnosticCounters.snapshot()).withCorridorReceipt(run.corridorReceipt())
                        .withProducedEvidenceProof(produced.completed(run.result(),null,options)), run.usage());
        } finally {
            ModernDiagnosticCounters.end();
        }
    }

    private ChoiceRun computeLegacyBChoice(Captured captured,
            SelectedWayIntervalPartitioner.Partition partition, String mapping, TraceBudgets budget,
            CancellationProbe cancellation, LegacyBInvocation legacy, AttemptMemoryLedger.Owner owner,
            LegacyBPipeline.Deadline deadline, EvidenceSnapshot evidence, ModernTracePipeline.Options options) {
        var discovery = discoverLegacyBChoice(captured,partition,mapping,cancellation,legacy,owner,deadline,evidence,options,null);
        return finishLegacyBChoice(captured,discovery,discovery.discovery().value().seeds().stream().limit(2)
                .map(seed -> seed.id()).toList(),budget,true,LegacyBPipeline.Reason.WORK_BUDGET,cancellation,owner,deadline);
    }

    private record LegacyBDiscoveredChoice(EvidenceSnapshot evidence, ModernTracePipeline.Options options,
            LegacyBProductionRunner.Input input, LegacyVisibleProfileSampler.Input visible,
            LegacyManagedProfileSampler.Input managed,
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.Accounted<LegacyBProductionRunner.Discovery> discovery,
            Map<String,Number> counters) { }

    private LegacyBDiscoveredChoice discoverLegacyBChoice(Captured captured,
            SelectedWayIntervalPartitioner.Partition partition, String mapping,
            CancellationProbe cancellation, LegacyBInvocation legacy, AttemptMemoryLedger.Owner owner,
            LegacyBPipeline.Deadline deadline, EvidenceSnapshot evidence, ModernTracePipeline.Options options,
            LegacyBSourceCapture.ManagedCapture managedCapture) {
        Objects.requireNonNull(legacy);
        TraceRequest request = fullRequest(captured, evidence);
        var way = (DetachedWay) captured.network().primitives().get(request.selectedWayKey());
        var geometry = legacy.geometry();
        var frozen = partition.fixedIslands().stream().map(SelectedWayIntervalPartitioner.FixedIsland::range).toList();
        var facts = new ArrayList<org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid
                .LegacyTopologyPlanner.Occurrence>();
        for (var fact : geometry.occurrences()) {
            int original = request.selectedRange().firstIndex() + fact.sourceIndex();
            var key = way.nodeKeys().get(original);
            boolean fixed = fact.fixed() || captured.network().closure().protectedExistingNodeKeys().contains(key)
                    || frozen.stream().anyMatch(range -> original >= range.firstIndex() && original <= range.lastIndex());
            facts.add(new org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid
                    .LegacyTopologyPlanner.Occurrence(fact.sourceIndex(), fixed, fact.topologyAnchor()));
        }
        var input = new LegacyBProductionRunner.Input(request, captured.network(), evidence, FIELD,
                geometry.originalProjected(), captured.sourceMetric(), captured.projectionCode(), facts,
                frozen, geometry.simplify(), geometry.projectedTolerance());
        String detector = mapping == null ? captured.intensityMode().usesColorMapping() ? captured.palette()
                : captured.intensityMode().detectorName() : mapping;
        LegacyVisibleProfileSampler.Input visible = null;
        LegacyManagedProfileSampler.Input managed = null;
        org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.Accounted<LegacyBProductionRunner.Discovery> discovered;
        var runner = new LegacyBProductionRunner();
        Accounted<?> normalMetadata = null;
        try {
            if (captured.raster() != null) {
                cancellation.checkpoint();
                var original = LegacyBSourceCapture.withLiveTrackerPolicy(LegacyBSourceCapture.visible(
                        legacy.sampling(), captured.raster(), geometry.originalProjected(), detector));
                long scratchBytes = Math.addExact(LegacyBProductionRunner.normalPolicyWorkingBytes(geometry.originalProjected().size()),
                        Math.multiplyExact(128L, original.detectors().size()));
                var normal = retainLegacyNormalMetadata(owner,
                        legacyNormalRetainedBytes(geometry.originalProjected().size(), original.detectors().size(), 0),
                        scratchBytes, cancellation, () -> original.withNormalPolicy(LegacyProfileNormalPolicy.PROTECTED_SECANT3_V1,
                            LegacyBProductionRunner.samplingFixedIndices(input, cancellation)));
                normalMetadata = normal;
                visible = normal.value();
                PluginLog.verbose("Hybrid Legacy sampling normals: policy=%s fallback=%s boundaries=%d.",
                        visible.normalPolicy().id(), visible.normalPolicyFallbackReason().isEmpty() ? "none"
                            : visible.normalPolicyFallbackReason(), visible.fixedSourceIndices().size());
                PluginLog.verbose("Hybrid Legacy tracker: policy=%s nativePitchRasterPx=%s fallback=%s.",
                        visible.trackerPolicy().id(), visible.nativeSourcePitchRasterPx().isPresent()
                                ? Double.toString(visible.nativeSourcePitchRasterPx().getAsDouble()) : "unavailable",
                        visible.trackerPolicyFallbackReason().isEmpty() ? "none" : visible.trackerPolicyFallbackReason());
                discovered = runner.discoverVisible(input, visible, cancellation, owner, deadline);
            } else {
                if (captured.sourceRasters() == null) {
                    throw new IllegalArgumentException("Sequential Hybrid requires its acquired managed source rasters");
                }
                cancellation.checkpoint();
                var original = LegacyBSourceCapture.withLiveTrackerPolicy(managedCapture != null
                        ? managedCapture.input(detector)
                        : LegacyBSourceCapture.managed(legacy.sampling(), captured.sourceRasters(),
                            geometry.originalProjected(), captured.projectionCode(), detector));
                long scratchBytes = Math.addExact(LegacyBProductionRunner.normalPolicyWorkingBytes(geometry.originalProjected().size()),
                        Math.multiplyExact(128L, Math.addExact((long) original.mosaics().size(), original.detectors().size())));
                var normal = retainLegacyNormalMetadata(owner,
                        legacyNormalRetainedBytes(geometry.originalProjected().size(), original.detectors().size(), original.mosaics().size()),
                        scratchBytes, cancellation, () -> original.withNormalPolicy(LegacyProfileNormalPolicy.PROTECTED_SECANT3_V1,
                            LegacyBProductionRunner.samplingFixedIndices(input, cancellation)));
                normalMetadata = normal;
                managed = normal.value();
                PluginLog.verbose("Hybrid Legacy sampling normals: policy=%s fallback=%s boundaries=%d.",
                        managed.normalPolicy().id(), managed.normalPolicyFallbackReason().isEmpty() ? "none"
                            : managed.normalPolicyFallbackReason(), managed.fixedSourceIndices().size());
                PluginLog.verbose("Hybrid Legacy tracker: policy=%s nativePitchRasterPx=%s fallback=%s.",
                        managed.trackerPolicy().id(), managed.nativeSourcePitchRasterPx().isPresent()
                                ? Double.toString(managed.nativeSourcePitchRasterPx().getAsDouble()) : "unavailable",
                        managed.trackerPolicyFallbackReason().isEmpty() ? "none" : managed.trackerPolicyFallbackReason());
                discovered = runner.discoverManaged(input, managed, cancellation, owner, deadline);
            }
            return new LegacyBDiscoveredChoice(evidence,options,input,visible,managed,discovered,ModernDiagnosticCounters.snapshot());
        } catch (RuntimeException | Error failure) {
            if (normalMetadata != null) {
                try { normalMetadata.owner().close(); }
                catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
    }

    /** Incremental wrapper/index/list/map payload only: borrowed pixels, mosaics and source values are excluded. */
    private static long legacyNormalRetainedBytes(int originals, int detectors, int mosaics) {
        if (originals < 2 || detectors < 1 || mosaics < 0) throw new IllegalArgumentException("Incomplete Legacy metadata dimensions");
        // 64/original covers boxed fixed indices plus immutable index/source-reference arrays;
        // 128/mosaic covers copied LinkedHashMap nodes/table, 16/detector a possible reference-list copy.
        return Math.addExact(1024L, Math.addExact(Math.multiplyExact(64L, originals),
                Math.addExact(Math.multiplyExact(16L, detectors), Math.multiplyExact(128L, mosaics))));
    }

    /** Keeps only newly constructed metadata alive through later choices/refinement under the attempt owner. */
    private static <T> Accounted<T> retainLegacyNormalMetadata(AttemptMemoryLedger.Owner parent,
            long retainedBytes, long scratchBytes, CancellationProbe cancellation, Supplier<T> construct) {
        var metadataOwner = parent.child("legacy-normal-metadata");
        try (var retained = metadataOwner.reserve(retainedBytes); var scratch = metadataOwner.reserve(scratchBytes)) {
            T value = construct.get();
            cancellation.checkpoint();
            retained.adopt(value);
            return new Accounted<>(value, metadataOwner);
        } catch (RuntimeException | Error failure) {
            try { metadataOwner.close(); }
            catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private ChoiceRun finishLegacyBChoice(Captured captured, LegacyBDiscoveredChoice discovered,
            List<String> admitted, TraceBudgets budget, boolean allowed, LegacyBPipeline.Reason unavailableReason,
            CancellationProbe cancellation, AttemptMemoryLedger.Owner owner, LegacyBPipeline.Deadline deadline) {
        var executed = new LegacyBProductionRunner().refine(discovered.discovery(),admitted,budget,allowed,
                unavailableReason,cancellation,owner,deadline);
        var result = executed.value();
        var pipeline = LegacyBModernResultAdapter.adapt(result, discovered.input(), discovered.options(), cancellation);
        var provenance = new LegacyBComputation(discovered.input(), result, discovered.visible(), discovered.managed());
        var counters = new LinkedHashMap<String,Number>(discovered.counters());
        counters.putAll(ModernDiagnosticCounters.snapshot());
        return new ChoiceRun(new Computed(captured, discovered.evidence(), discovered.input().request(), pipeline, discovered.options(),
                counters, null, null, List.of(), provenance), result.batch().usage());
    }

    private static TraceRequest withBudgets(TraceRequest request, TraceBudgets budget) {
        return new TraceRequest(request.selectedWayKey(), request.selectedRange(), request.engine(),
                request.geometryMode(), request.permissions(), budget, request.evidenceSnapshotId(),
                request.evidenceContentHash(), request.networkSnapshotId(), request.networkContentHash(),
                request.settingsHash(), request.parameterHash(), request.samplerId(),
                request.configuredSampleStepMeters(), request.profileChainage(),
                request.evidenceResolution(), request.corridorInput(), request.disconnectionSource());
    }

    private static boolean usesFixedIntervalBatch(SelectedWayIntervalPartitioner.Partition partition,
            TrackerMode engine) {
        return !partition.fixedIslands().isEmpty()
                && ((engine == TrackerMode.PROBABILISTIC || engine == TrackerMode.LEGACY_THEN_B)
                        && !partition.slideIntervals().isEmpty()
                || partition.junctionDispositions().stream().anyMatch(junction ->
                        !junction.automaticEligible()
                        && junction.selectedOccurrenceIndex() > partition.selectedRange().firstIndex()
                        && junction.selectedOccurrenceIndex() < partition.selectedRange().lastIndex()));
    }

    /** Receiver geometry is read-only when Hybrid junction movement was explicitly disabled. */
    private static boolean usesFixedReceiverPolicy(TrackerMode engine, RecoveryPermissions permissions) {
        return engine == TrackerMode.PROBABILISTIC || engine == TrackerMode.LEGACY_THEN_B
                && permissions.junctionPolicy() == org.openstreetmap.josm.plugins.wayheatmaptracer.model
                        .JunctionPolicy.FIXED;
    }

    /** Captures evidence once and runs every owned interval through the production modern pipeline. */
    public IntervalTraceBatch computePartitioned(Captured captured,
            SelectedWayIntervalPartitioner.Partition partition, CancellationProbe cancellation) {
        ModernDiagnosticCounters.begin();
        try {
            return computePartitioned(captured, partition, cancellation,
                    captureEvidence(captured, cancellation), optionsFor(captured),
                    TraceBudgets.defaults());
        } finally {
            ModernDiagnosticCounters.end();
        }
    }

    private IntervalTraceBatch computePartitioned(Captured captured,
            SelectedWayIntervalPartitioner.Partition partition, CancellationProbe cancellation,
            EvidenceSnapshot evidence, ModernTracePipeline.Options options, TraceBudgets budget) {
        return computePartitioned(captured,partition,cancellation,evidence,options,budget,null);
    }
    private IntervalTraceBatch computePartitioned(Captured captured,
            SelectedWayIntervalPartitioner.Partition partition,CancellationProbe cancellation,EvidenceSnapshot evidence,
            ModernTracePipeline.Options options,TraceBudgets budget,java.util.function.Consumer<ProducedEvidenceProof> completed) {
        if (SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Live preview inference must execute off the EDT");
        }
        if (captured == null || partition == null || cancellation == null
                || !partition.selectedWayKey().equals(captured.specification().selectedWayKey())
                || !partition.selectedRange().equals(captured.specification().selectedRange())
                || !SelectedWayIntervalPartitioner.verifyFrozenParity(partition, captured.network())) {
            throw new IllegalArgumentException("Interval partition does not match the frozen capture");
        }
        cancellation.checkpoint();
            var produced=producedRequest(captured,evidence,partition,budget);TraceRequest fullRequest=produced.request();
            ModernTracePipeline pipeline = new ModernTracePipeline(new CorridorEngineAdapter(FIELD), usesCurrentB(captured));
            IntervalTraceRequestFactory factory = new IntervalTraceRequestFactory();
            List<IntervalTraceBatch.IntervalRun> runs = new ArrayList<>();
            long remainingPairs = fullRequest.budgets().maximumPairVisits();
            long remainingTransitions = fullRequest.budgets().maximumTransitions();
            int retainedRoutes = 0;
            for (SelectedWayIntervalPartitioner.SlideInterval interval : partition.slideIntervals()) {
                cancellation.checkpoint();
                if (remainingPairs <= 0 || remainingTransitions <= 0) {
                    throw new IntervalTraceBatch.ResourceLimitException(
                            "no work budget remains for the next interval");
                }
                TraceBudgets remaining = new TraceBudgets(
                        fullRequest.budgets().maximumStatesPerProfile(), remainingPairs,
                        remainingTransitions, fullRequest.budgets().maximumRawAlternatives(),
                        fullRequest.budgets().maximumDistinctAlternatives());
                TraceRequest request = factory.create(fullRequest, captured, evidence,
                        captured.network(), interval, remaining);
                Set<Integer> fixedOccurrences = new LinkedHashSet<>();
                if (interval.startBoundary().kind()
                        == SelectedWayIntervalPartitioner.BoundaryKind.FIXED_ISLAND) {
                    fixedOccurrences.add(interval.startBoundary().occurrenceIndex());
                }
                if (interval.endBoundary().kind()
                        == SelectedWayIntervalPartitioner.BoundaryKind.FIXED_ISLAND) {
                    fixedOccurrences.add(interval.endBoundary().occurrenceIndex());
                }
                if (request.corridorInput().filter(c -> c.boundedBridgePolicy()).isPresent())
                    fixedOccurrences = request.corridorInput().orElseThrow().additionalFixedOccurrences();
                ModernTracePipeline.PipelineRun production = pipeline.runWithUsage(request, evidence,
                        captured.network(), options, cancellation, fixedOccurrences);
                cancellation.checkpoint();
                TraceWorkUsage usage = production.usage();
                if (usage.pairVisits() > remainingPairs
                        || usage.transitions() > remainingTransitions
                        || (long) retainedRoutes + production.result().routes().stream()
                                .filter(r->r.lineage().variant()==ModernTracePipeline.RouteVariant.BASE).count()
                                > IntervalTraceBatch.MAX_RETAINED_ROUTES) {
                    throw new IntervalTraceBatch.ResourceLimitException(
                            "interval inference exceeded remaining work or retained-route budget");
                }
                remainingPairs -= usage.pairVisits();
                remainingTransitions -= usage.transitions();
                retainedRoutes += production.result().routes().stream()
                        .filter(r->r.lineage().variant()==ModernTracePipeline.RouteVariant.BASE).count();
                runs.add(new IntervalTraceBatch.IntervalRun(interval, request,
                        production.result(), usage,production.corridorReceipt()));
            }
            cancellation.checkpoint();
            var bounded=ModernTracePipeline.retainNativeRoutesWithinBudget(runs.stream()
                    .map(IntervalTraceBatch.IntervalRun::result).toList(),IntervalTraceBatch.MAX_RETAINED_ROUTES);
            List<IntervalTraceBatch.IntervalRun> retained=new ArrayList<>(runs.size());
            for(int i=0;i<runs.size();i++) {
                var run=runs.get(i);retained.add(new IntervalTraceBatch.IntervalRun(run.interval(),run.request(),
                        bounded.get(i),run.usage(),run.corridorReceipt()));
            }
            var batch=new IntervalTraceBatch(fullRequest, evidence, captured.network(), partition,
                    retained, options, captured.specification());
            if(completed!=null)completed.accept(produced.completed(null,batch,options));return batch;
    }

    private static TraceRequest fullRequest(Captured captured, EvidenceSnapshot evidence) {
        return fullRequest(captured, evidence, null);
    }

    private static TraceRequest fullRequest(Captured captured, EvidenceSnapshot evidence,
            SelectedWayIntervalPartitioner.Partition partition) {
        return fullRequest(captured,evidence,partition,evidence.canonicalHash());
    }
    private static ProducedRequest producedRequest(Captured captured,EvidenceSnapshot evidence,SelectedWayIntervalPartitioner.Partition partition,TraceBudgets budget) {
        String measuredHash=evidence.canonicalHash();
        return new ProducedRequest(captured,evidence,withBudgets(fullRequest(captured,evidence,partition,measuredHash),budget),measuredHash);
    }
    private static TraceRequest fullRequest(Captured captured,EvidenceSnapshot evidence,SelectedWayIntervalPartitioner.Partition partition,String measuredHash) {
        ProfileChainage chainage = new ProbabilisticProfileFactory().profileChainage(
                captured.sourceMetric(), captured.sampleStepMeters());
        Optional<CorridorTraceInput> corridorInput =
                captured.engine() == TrackerMode.CORRIDOR_AWARE
                ? Optional.of(IntervalTraceRequestFactory.corridorForAnchors(chainage, captured.sourceMetric(),
                        captured.sourceGeographic(), evidence))
                : Optional.empty();
        boolean managed = captured.managedRaster() != null;
        CorridorCapturePolicy aPolicy = corridorCapturePolicy(captured, managed);
        if (aPolicy != null) {
            Set<Integer> fixed = new java.util.TreeSet<>();
            if (partition != null && aPolicy != CorridorCapturePolicy.R8_MOVE) {
                for (var island : partition.fixedIslands()) {
                    for (int occurrence = island.range().firstIndex(); occurrence <= island.range().lastIndex(); occurrence++) {
                        fixed.add(occurrence);
                    }
                }
            }
            corridorInput = Optional.of(corridorInput.orElseThrow().withPolicy(aPolicy.policy, fixed));
        }
        return new TraceRequest(captured.specification().selectedWayKey(),
                captured.specification().selectedRange(), captured.engine(),
                captured.geometryMode(), captured.specification().permissions(),
                TraceBudgets.defaults(), evidence.snapshotId(), measuredHash,
                captured.network().snapshotId(), captured.network().canonicalHash(),
                captured.settingsHash(), captured.parameterHash(), aPolicy != null ? aPolicy.id : "visible-"
                        + captured.engine().name().toLowerCase(java.util.Locale.ROOT) + "-v1",
                captured.sampleStepMeters(), chainage, evidence.resolution(), corridorInput,
                captured.specification().permissions().sharedNodeDisconnectionIntent().isEmpty()
                        ? null : captured.disconnectionSource());
    }

    EvidenceSnapshot captureEvidence(Captured captured, CancellationProbe cancellation) {
        if (captured.managedRaster() != null) {
            return captureManagedEvidence(captured, cancellation);
        }
        cancellation.checkpoint();
        boolean[] valid = new boolean[Math.multiplyExact(captured.raster().width(),
                captured.raster().height())];
        Arrays.fill(valid, true);
        EvidenceResolution resolution = captured.raster().nativePitchMeters().isPresent()
                ? EvidenceResolution.nativeSource(captured.raster().nativePitchMeters().getAsDouble(),
                        captured.raster().groundMetersPerViewPixel()
                                / RenderedHeatmapSampler.RASTER_SCALE)
                : EvidenceResolution.renderedOnly(captured.raster().groundMetersPerViewPixel()
                        / RenderedHeatmapSampler.RASTER_SCALE);
        EvidenceFieldLineage lineage = new EvidenceFieldLineage(
                EvidenceFieldLineage.AcquisitionKind.VISIBLE_RENDER,
                EvidenceFieldLineage.DerivationKind.NATIVE_PALETTE_MAPPING,
                captured.palette(), EvidenceCorrelationGroup.STRAVA_RENDERINGS, false);
        RasterEvidenceCapture.FieldSpec field = RasterEvidenceCapture.FieldSpec.direct(FIELD,
                argb -> intensity(argb, captured.palette()), lineage);
        SupportedInputRasterTransform transform = SupportedInputRasterTransform.visibleWebMercator(
                captured.raster().minimumEast(), captured.raster().maximumNorth(),
                captured.raster().projectionUnitsPerViewPixel(), RenderedHeatmapSampler.RASTER_SCALE);
        return evidenceCapture.captureWithMetricSource(
                captured.network().snapshotId() + "-evidence", captured.raster().image(), valid,
                captured.sourceGeographic(), captured.sourceMetric(), transform, captured.outputGrid(), resolution,
                captured.searchRadiusMeters(), captured.raster().sourceIdentity(),
                EvidenceFieldLineage.AcquisitionKind.VISIBLE_RENDER, List.of(field), cancellation);
    }

    private EvidenceSnapshot captureManagedEvidence(Captured captured, CancellationProbe cancellation) {
        ManagedModernPreviewSource.Raster raster = captured.managedRaster();
        double pitch = TileHeatmapSampler.metersPerPixel(raster.zoom(),
                captured.sourceGeographic().get(captured.sourceGeographic().size() / 2).latitudeDegrees());
        EvidenceResolution resolution = EvidenceResolution.nativeSource(pitch,
                captured.outputGrid().pitchMeters());
        IntensitySamplingMode mode = captured.intensityMode();
        EvidenceFieldLineage lineage = new EvidenceFieldLineage(
                EvidenceFieldLineage.AcquisitionKind.MANAGED_TILE,
                mode == IntensitySamplingMode.COLOR_MAPPING
                        ? EvidenceFieldLineage.DerivationKind.NATIVE_PALETTE_MAPPING
                        : EvidenceFieldLineage.DerivationKind.DIRECT_INTENSITY,
                mode == IntensitySamplingMode.COLOR_MAPPING ? captured.palette()
                        : captured.palette() + "/" + mode.detectorName(),
                EvidenceCorrelationGroup.STRAVA_RENDERINGS, false);
        RasterEvidenceCapture.FieldSpec field = RasterEvidenceCapture.FieldSpec.direct(FIELD,
                argb -> intensity(argb, captured.palette(), mode), lineage);
        return evidenceCapture.captureWithMetricSource(captured.network().snapshotId() + "-evidence",
                raster.image(), raster.validity(), captured.sourceGeographic(), captured.sourceMetric(), raster.transform(),
                captured.outputGrid(), resolution, captured.searchRadiusMeters(), raster.sourceIdentity(),
                EvidenceFieldLineage.AcquisitionKind.MANAGED_TILE, List.of(field), cancellation);
    }

    /** Derives one alternative detector from the captured selected raster before tracing. */
    private EvidenceSnapshot captureManagedMappingEvidence(Captured captured, String mapping,
            CancellationProbe cancellation) {
        if (captured.sourceRasters() == null || !captured.alternativeMappings().contains(mapping)
                || captured.intensityMode() != IntensitySamplingMode.COLOR_MAPPING) {
            throw new IllegalArgumentException("Selected-raster detector mapping was not captured");
        }
        return captureManagedScalarEvidence(captured, mapping,
                captured.managedRaster().scalarValues(mapping, IntensitySamplingMode.COLOR_MAPPING,
                        cancellation), false, cancellation);
    }

    /** Derives the complete five-palette scalar aggregate only from live coordinator proof. */
    private EvidenceSnapshot captureManagedAggregateEvidence(Captured captured,
            CancellationProbe cancellation) {
        if (captured.sourceRasters() == null || captured.sourceOwner() == null
                || !captured.sourceRasters().provenCompleteAggregate(captured.sourceOwner())
                || captured.intensityMode() != IntensitySamplingMode.COLOR_MAPPING) {
            throw new IllegalStateException("Complete managed all-color evidence is unavailable");
        }
        return captureManagedScalarEvidence(captured, "all-colors-combined",
                captured.sourceRasters().completeAggregateScalars(cancellation), true, cancellation);
    }

    private EvidenceSnapshot captureManagedScalarEvidence(Captured captured, String mapping,
            double[] scalar, boolean aggregate, CancellationProbe cancellation) {
        ManagedModernPreviewSource.Raster raster = captured.managedRaster();
        double pitch = TileHeatmapSampler.metersPerPixel(raster.zoom(),
                captured.sourceGeographic().get(captured.sourceGeographic().size() / 2)
                        .latitudeDegrees());
        EvidenceResolution resolution = EvidenceResolution.nativeSource(pitch,
                captured.outputGrid().pitchMeters());
        EvidenceFieldLineage lineage = new EvidenceFieldLineage(
                EvidenceFieldLineage.AcquisitionKind.MANAGED_TILE,
                aggregate ? EvidenceFieldLineage.DerivationKind.ALL_COLOR_AGGREGATE
                        : EvidenceFieldLineage.DerivationKind.NATIVE_PALETTE_MAPPING,
                mapping, EvidenceCorrelationGroup.STRAVA_RENDERINGS, aggregate);
        String identity = raster.sourceIdentity() + "/" + mapping;
        return evidenceCapture.captureWithMetricScalarSource(
                captured.network().snapshotId() + "-" + mapping + "-evidence",
                raster.image(), raster.validity(), scalar,
                captured.sourceGeographic(), captured.sourceMetric(), raster.transform(),
                captured.outputGrid(), resolution, captured.searchRadiusMeters(), identity,
                EvidenceFieldLineage.AcquisitionKind.MANAGED_TILE, FIELD, lineage, cancellation);
    }

    /** Repeats the exact bounded live query and rejects any relevant source or referrer change. */
    public void requireCurrent(DataSet dataSet, Captured captured) {
        if (captured.managedRaster() != null) {
            if (!SwingUtilities.isEventDispatchThread()) {
                throw new IllegalStateException("Live preview revalidation must execute on the EDT");
            }
            if (!captured.projectionCode().equals(ProjectionRegistry.getProjection().toCode())) {
                throw new IllegalStateException("Live preview source, layer, or projection is stale");
            }
            NetworkSnapshot current = NetworkSnapshotCapture.capture(dataSet, captured.specification());
            if (!current.canonicalHash().equals(captured.network().canonicalHash())
                    || !org.openstreetmap.josm.plugins.wayheatmaptracer.model.NonTransportSemanticWitness
                            .sameKnownFacts(captured.network().semanticWitness(), current.semanticWitness())
                    || captured.intervalPartition() != null
                            && !SelectedWayIntervalPartitioner.verifyFrozenParity(
                                    captured.intervalPartition(), current)) {
                throw new IllegalStateException("Live preview network snapshot is stale");
            }
            return;
        }
        requireCurrent(dataSet, captured, captured.raster().sourceIdentity(),
                captured.raster().projectionCode());
    }

    /** Repeats the same visible frame and rejects changed scalar evidence before use. */
    public void requireCurrent(DataSet dataSet, Captured captured, VisibleRaster currentRaster) {
        if (captured == null || captured.managedRaster() != null || currentRaster == null) {
            throw new IllegalStateException("Live preview visible source is stale");
        }
        VisibleRaster capturedRaster = captured.raster();
        if (!sameVisibleFrame(capturedRaster, currentRaster)) {
            throw new IllegalStateException("Live preview visible source frame evidence is stale");
        }
        requireCurrent(dataSet, captured, currentRaster.sourceIdentity(), currentRaster.projectionCode());
        Captured refreshed = new Captured(currentRaster, null, captured.specification(), captured.network(),
                captured.sourceGeographic(), captured.sourceMetric(), captured.outputGrid(), captured.palette(),
                captured.searchRadiusMeters(), captured.sampleStepMeters(), captured.settingsHash(),
                captured.parameterHash(), captured.cleanup(), captured.geometryMode(), captured.engine(),
                captured.projectionCode(), captured.junctionDecision(), captured.intervalPartition());
        if (!captureEvidence(captured, CancellationProbe.NONE).canonicalHash().equals(
                captureEvidence(refreshed, CancellationProbe.NONE).canonicalHash())) {
            throw new IllegalStateException("Live preview visible evidence is stale");
        }
    }

    private static boolean sameVisibleFrame(VisibleRaster captured, VisibleRaster current) {
        return captured.width() == current.width() && captured.height() == current.height()
                && Double.compare(captured.minimumEast(), current.minimumEast()) == 0
                && Double.compare(captured.minimumNorth(), current.minimumNorth()) == 0
                && Double.compare(captured.maximumEast(), current.maximumEast()) == 0
                && Double.compare(captured.maximumNorth(), current.maximumNorth()) == 0
                && Double.compare(captured.projectionUnitsPerViewPixel(),
                        current.projectionUnitsPerViewPixel()) == 0
                && Double.compare(captured.groundMetersPerViewPixel(),
                        current.groundMetersPerViewPixel()) == 0
                && captured.nativePitchMeters().equals(current.nativePitchMeters())
                && captured.sourceIdentity().equals(current.sourceIdentity())
                && captured.projectionCode().equals(current.projectionCode())
                && java.util.Arrays.equals(captured.argb(), current.argb());
    }

    /** Revalidates network, layer identity, and projection before publication or candidate switch. */
    public void requireCurrent(DataSet dataSet, Captured captured,
            String sourceIdentity, String projectionCode) {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Live preview revalidation must execute on the EDT");
        }
        if (dataSet == null || captured == null
                || !captured.raster().sourceIdentity().equals(sourceIdentity)
                || !captured.raster().projectionCode().equals(projectionCode)) {
            throw new IllegalStateException("Live preview source, layer, or projection is stale");
        }
        captured.visibleInputReceipt().ifPresent(AlignmentService.VisibleInputReceipt::requireCurrent);
        NetworkSnapshot current = NetworkSnapshotCapture.capture(dataSet, captured.specification());
        if (!current.canonicalHash().equals(captured.network().canonicalHash())
                || !org.openstreetmap.josm.plugins.wayheatmaptracer.model.NonTransportSemanticWitness
                        .sameKnownFacts(captured.network().semanticWitness(), current.semanticWitness())
                || captured.intervalPartition() != null
                        && !SelectedWayIntervalPartitioner.verifyFrozenParity(
                                captured.intervalPartition(), current)) {
            throw new IllegalStateException("Live preview network snapshot is stale");
        }
    }

    /** Converts final common-pipeline routes into the existing overlay candidate contract. */
    public List<CenterlineCandidate> adapt(Computed computed,
            Function<GeographicPoint, EastNorth> projector) {
        return new ModernCandidateAdapter().adaptRoutes(computed.pipeline().routes(),
                computed.request().engine(), computed.evidence(), FIELD,
                computed.captured().sourceMetric(), projector);
    }

    /** A displayed route retains its exact production evidence owner and local route index. */
    public record PreviewChoice(Computed owner, int localRouteIndex,
            CenterlineCandidate candidate, String sourceLabel) {
        public PreviewChoice {
            if (owner == null || owner.partitioned() || candidate == null
                    || localRouteIndex < 0 || localRouteIndex >= owner.pipeline().routes().size()
                    || !candidate.id().equals(owner.pipeline().routes().get(localRouteIndex).hypothesis().id())
                    || sourceLabel == null || sourceLabel.isBlank()) {
                throw new IllegalArgumentException("Preview route owner is incomplete");
            }
        }
        public String reviewIdentity() {
            return owner.options().sourceTier() + ":" + owner.request().evidenceContentHash()
                    + ":" + localRouteIndex + ":" + candidate.id();
        }
    }

    /** Flattens only produced whole-way runs while keeping every choice's owning computation. */
    public List<PreviewChoice> adaptChoices(Computed computed,
            Function<GeographicPoint, EastNorth> projector) {
        if (computed == null || projector == null || computed.partitioned()) {
            throw new IllegalArgumentException("Whole-way source choices are required");
        }
        List<PreviewChoice> choices = new ArrayList<>();
        for (Computed run : computed.productionRuns()) {
            String tier = run.options().sourceTier();
            String label = "all-colors-combined".equals(tier) ? "All-color aggregate"
                    : tier.startsWith("selected-mapping-")
                            ? "Selected raster: " + tier.substring("selected-mapping-".length())
                            : "Selected palette";
            List<CenterlineCandidate> candidates = adapt(run, projector);
            for (int index = 0; index < candidates.size(); index++) {
                var route=run.pipeline().routes().get(index);
                boolean paired=run.pipeline().routes().stream().anyMatch(r->
                        r.lineage().nativeParentId().equals(route.lineage().nativeParentId())
                            && r.lineage().variant()!=ModernTracePipeline.RouteVariant.BASE);
                String variant=route.lineage().variant()!=ModernTracePipeline.RouteVariant.BASE?" — After smoothing"
                        : paired?" — Before smoothing":"";
                choices.add(new PreviewChoice(run, index, candidates.get(index), label+variant));
            }
        }
        return List.copyOf(choices);
    }

    /** Rejects unsupported live settings before any raster or network acquisition. */
    public static void requireSupported(SelectionContext selection, String projectionCode,
            AlignmentConfig config) {
        requireSupported(selection, projectionCode, config, false);
    }

    /**
     * Rejects unsupported live settings before acquisition, allowing managed credentials only when a
     * caller explicitly selected the rendered visible source for this one alignment session.
     */
    public static void requireSupported(SelectionContext selection, String projectionCode,
            AlignmentConfig config, boolean explicitVisibleSource) {
        if (selection == null || selection.segmentNodes() == null || selection.segmentNodes().size() < 2
                || projectionCode == null || config == null) {
            throw new IllegalArgumentException("Live preview inputs are incomplete");
        }
        var heatmap = config.heatmap();
        if (heatmap.trackerMode() == TrackerMode.HYBRID) {
            throw new IllegalArgumentException("Historical A+B Hybrid is no longer supported");
        }
        if (!heatmap.trackerMode().capabilities().requiresEvidenceSnapshot()) {
            throw new IllegalArgumentException("Modern alignment supports only Corridor-aware A, "
                    + "Probabilistic B, Legacy then B, or visible Directional Image");
        }
        if (heatmap.trackerMode() == TrackerMode.DIRECTIONAL_IMAGE && !explicitVisibleSource) {
            throw new IllegalArgumentException("Directional Image preview is visible-source only");
        }
        if (heatmap.trackerMode() != TrackerMode.LEGACY_THEN_B
                && heatmap.alignmentMode() == AlignmentMode.PRECISE_SHAPE && heatmap.simplifyEnabled()) {
            throw new IllegalArgumentException("Modern Precise Shape alignment requires simplification Off");
        }
        if ((heatmap.hasManagedAccessValues() && !explicitVisibleSource)
                || heatmap.multiColorDetection() || heatmap.aggregateAllColorSchemes()
                || heatmap.parallelWayAwareness()
                || config.searchHalfWidthMetersOverride().isPresent()) {
            throw new IllegalArgumentException("This modern alignment route cannot prove exact source lineage for expanded or alternate-source options");
        }
        if (heatmap.intensitySamplingMode() != IntensitySamplingMode.COLOR_MAPPING) {
            throw new IllegalArgumentException("This modern alignment route supports Color mapping only");
        }
        if (!"EPSG:3857".equals(projectionCode)) {
            throw new IllegalArgumentException("Modern alignment requires EPSG:3857");
        }
        Set<Long> identities = new LinkedHashSet<>();
        var nodes = selection.way().getNodes();
        boolean canonicalRing = selection.way().isClosed();
        if (canonicalRing) {
            SelectionIntegrity.requireNoRepeatedNodeOccurrences(selection.way(), 0, nodes.size() - 1);
        }
        for (int index = 0; index < nodes.size() - (canonicalRing ? 1 : 0); index++) {
            Node node = nodes.get(index);
            if (!identities.add(node.getUniqueId())) {
                throw new IllegalArgumentException("Modern alignment rejects repeated node identities");
            }
        }
        SelectionIntegrity.requireNoRepeatedNodeOccurrences(selection.way(), selection.startIndex(), selection.endIndex());
    }

    private static void requireManagedSupported(SelectionContext selection, AlignmentConfig config) {
        if (selection == null || config == null || !config.heatmap().hasManagedAccessValues()) {
            throw new IllegalArgumentException("Managed preview requires configured managed source access");
        }
        var heatmap = config.heatmap();
        if (!heatmap.trackerMode().capabilities().supportsManagedSource()
                || heatmap.trackerMode() != TrackerMode.LEGACY_THEN_B
                        && heatmap.alignmentMode() == AlignmentMode.PRECISE_SHAPE && heatmap.simplifyEnabled()
                || heatmap.parallelWayAwareness()
                || config.searchHalfWidthMetersOverride().isPresent()) {
            throw new IllegalArgumentException("Modern managed tracing cannot use this engine, "
                    + "simplification, nearby-way awareness, or a temporary search-width override");
        }
    }

    private static MetricRasterGrid grid(LocalMetricFrame frame, GeographicPoint southWest,
            GeographicPoint northEast, double pitch) {
        MetricPoint sw = frame.toMetric(southWest);
        MetricPoint ne = frame.toMetric(northEast);
        double widthMeters = ne.xMeters() - sw.xMeters();
        double heightMeters = ne.yMeters() - sw.yMeters();
        int width = (int) Math.floor(widthMeters / pitch);
        int height = (int) Math.floor(heightMeters / pitch);
        if (width < 2 || height < 2) {
            throw new IllegalArgumentException("Visible capture is too small for metric resampling");
        }
        return new MetricRasterGrid(frame,
                new MetricPoint(sw.xMeters() + 0.5 * pitch, ne.yMeters() - 0.5 * pitch),
                1.0, 0.0, 0.0, -1.0, pitch, width, height);
    }

    private static GeographicPoint geographic(Node node) {
        if (node == null || !node.isLatLonKnown()) {
            throw new IllegalArgumentException("Selected node has no geographic coordinate");
        }
        return new GeographicPoint(node.lat(), node.lon());
    }

    private static GeographicPoint inverseMercator(double east, double north) {
        double longitude = Math.toDegrees(east / WEB_MERCATOR_RADIUS);
        double latitude = Math.toDegrees(2.0 * Math.atan(Math.exp(north / WEB_MERCATOR_RADIUS))
                - Math.PI / 2.0);
        return new GeographicPoint(latitude, longitude);
    }

    private static double intensity(int argb, String palette) {
        int alpha = argb >>> 24;
        if (alpha == 0) {
            return 0.0;
        }
        return RenderedHeatmapSampler.normalizedColorIntensity((argb >>> 16) & 0xff,
                (argb >>> 8) & 0xff, argb & 0xff, palette);
    }

    private static double intensity(int argb, String palette, IntensitySamplingMode mode) {
        if (mode == IntensitySamplingMode.COLOR_MAPPING) {
            return intensity(argb, palette);
        }
        int alpha = (argb >>> 24) & 0xff;
        if (alpha == 0) {
            return 0.0;
        }
        return RenderedHeatmapSampler.directIntensity((argb >>> 16) & 0xff,
                (argb >>> 8) & 0xff, argb & 0xff, alpha, mode);
    }

    /** Current normal B selection intent. The actual cohort or historical route is recorded after execution. */
    private static final String SOURCE_COHORT_B_CAPTURE_ID = "engine-b-source-cohort-dispatch-v1";
    private enum CorridorCapturePolicy {
        R3("corridor-a-r3-owned-bounded-bridge-v1", AlignmentMode.PRECISE_SHAPE,
            CorridorTraceInput.ExecutionPolicy.R3_OWNED_BOUNDED_BRIDGE_V1),
        R4("corridor-a-r4-owned-gap-domain-v1", AlignmentMode.PRECISE_SHAPE,
            CorridorTraceInput.ExecutionPolicy.R4_OWNED_GAP_DOMAIN_V1),
        R5("corridor-a-r5-owned-observed-shoulder-v1", AlignmentMode.PRECISE_SHAPE,
            CorridorTraceInput.ExecutionPolicy.R5_OWNED_OBSERVED_SHOULDER_V1),
        R7("corridor-a-r7-owned-measured-core-cost-v1", AlignmentMode.PRECISE_SHAPE,
            CorridorTraceInput.ExecutionPolicy.R7_OWNED_MEASURED_CORE_COST_V1),
        R8_MOVE("corridor-a-r8-direct-move-split-work-v1", AlignmentMode.MOVE_EXISTING_NODES,
            CorridorTraceInput.ExecutionPolicy.R8_DIRECT_MOVE_SPLIT_WORK_V1),
        R8_PRECISE("corridor-a-r8-owned-measured-core-retained-rows-v1", AlignmentMode.PRECISE_SHAPE,
            CorridorTraceInput.ExecutionPolicy.R8_OWNED_MEASURED_CORE_RETAINED_ROWS_V1);

        private final String id;
        private final AlignmentMode mode;
        private final CorridorTraceInput.ExecutionPolicy policy;

        CorridorCapturePolicy(String id, AlignmentMode mode, CorridorTraceInput.ExecutionPolicy policy) {
            this.id = id;
            this.mode = mode;
            this.policy = policy;
        }
    }

    private static CorridorCapturePolicy corridorCapturePolicy(Captured captured, boolean managed) {
        String sourceHash = historicalCaptureParameterHash(TrackerMode.CORRIDOR_AWARE, managed);
        String otherSourceHash = historicalCaptureParameterHash(TrackerMode.CORRIDOR_AWARE, !managed);
        for (var policy : CorridorCapturePolicy.values()) {
            boolean matches = captured.parameterHash().equals(hash(policy.id, sourceHash));
            if (matches || captured.parameterHash().equals(hash(policy.id, otherSourceHash))) {
                if (!matches || captured.engine() != TrackerMode.CORRIDOR_AWARE || captured.geometryMode() != policy.mode) {
                    throw new IllegalArgumentException("Corridor A capture identity contradicts its source or mode");
                }
                return policy;
            }
        }
        return null;
    }

    private String captureParameterHash(TrackerMode engine, AlignmentMode mode, boolean managed) {
        String baseline = historicalCaptureParameterHash(engine, managed);
        if (engine == TrackerMode.CORRIDOR_AWARE) {
            if (currentCaptures) {
                var policy = mode == AlignmentMode.MOVE_EXISTING_NODES
                    ? CorridorCapturePolicy.R8_MOVE : CorridorCapturePolicy.R8_PRECISE;
                return hash(policy.id, baseline);
            }
            if (mode == AlignmentMode.PRECISE_SHAPE) return hash(CorridorCapturePolicy.R7.id, baseline);
        }
        return currentCaptures && engine == TrackerMode.PROBABILISTIC
            ? hash(SOURCE_COHORT_B_CAPTURE_ID, baseline) : baseline;
    }

    static boolean usesCurrentB(Captured captured) {
        if (captured.engine() != TrackerMode.PROBABILISTIC) return false;
        var baseline = historicalCaptureParameterHash(captured.engine(), captured.managedRaster() != null);
        return captured.parameterHash().equals(hash(SOURCE_COHORT_B_CAPTURE_ID, baseline));
    }

    private static String historicalCaptureParameterHash(TrackerMode engine, boolean managed) {
        return hash((managed ? "managed-live-" : "live-") + engine.name().toLowerCase(java.util.Locale.ROOT) + "-v2",
            parameterIdentity(engine));
    }

    static String parameterIdentity(TrackerMode engine) {
        if (engine == null) {
            throw new IllegalArgumentException("Live parameter identity requires an engine");
        }
        return switch (engine) {
            case PROBABILISTIC -> EvidenceModelParameters.defaults().version() + "/"
                    + ProbabilisticTraceEngine.ReliabilityPolicy.DIRECT_LONGITUDINAL_V2 + "/"
                    + org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernNumericalPolicy.SHARED_COST;
            case HYBRID -> throw new IllegalArgumentException("Historical A+B Hybrid is no longer supported");
            case CORRIDOR_AWARE -> "corridor-aware-v1/"
                    + org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernNumericalPolicy.SHARED_COST;
            case DIRECTIONAL_IMAGE -> "directional-image-v1/"
                    + org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernNumericalPolicy.SHARED_COST;
            case LEGACY_V02 -> "legacy-v02";
            case LEGACY_THEN_B -> "legacy-then-b-v2/" + LegacyProfileNormalPolicy.PROTECTED_SECANT3_V1.id()
                    + "/" + parameterIdentity(TrackerMode.PROBABILISTIC);
        };
    }

    private static String hash(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
                digest.update((byte) ':');
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static boolean matchesRenderedDimension(int pixels, double projectedSpan,
            double projectionUnitsPerViewPixel) {
        double expected = projectedSpan / projectionUnitsPerViewPixel
                * RenderedHeatmapSampler.RASTER_SCALE;
        return Double.isFinite(expected) && Math.abs(pixels - expected) <= 0.5;
    }

    private static boolean finite(double... values) {
        for (double value : values) {
            if (!Double.isFinite(value)) return false;
        }
        return true;
    }
}
