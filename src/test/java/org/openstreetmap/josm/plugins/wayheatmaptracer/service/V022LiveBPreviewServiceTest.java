package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.time.Duration;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.ProjectionBounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId.ExistingWayNodeOccurrence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.NetworkSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.PrimitiveKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoveryPermissions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SelectionContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SharedNodeDisconnectionIntent;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceBudgets;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.SupportedInputRasterTransform;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.RasterEvidenceCapture;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernSingleWayEditPlanAdapter;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.IntervalTraceBatch;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.TraceWorkUsage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.SelectedWayIntervalPartitioner;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.ManualJunctionEligibility;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.ProbabilisticProfileFactory;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.EvidenceModelParameters;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileCache;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileDecoderClassifier;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileReliabilityPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TransportResponse;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.AlignWayAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.*;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

class V022LiveBPreviewServiceTest {
    @TempDir Path managedTileCache;

    private static LiveBPreviewService.Captured identityCopy(LiveBPreviewService.Captured c,String hash,
            AlignmentMode mode,TrackerMode engine) {
        return new LiveBPreviewService.Captured(c.raster(),c.managedRaster(),c.specification(),c.network(),
            c.sourceGeographic(),c.sourceMetric(),c.outputGrid(),c.palette(),c.searchRadiusMeters(),c.sampleStepMeters(),
            c.settingsHash(),hash,c.cleanup(),mode,engine,c.projectionCode(),c.junctionDecision(),c.intervalPartition(),
            c.intensityMode(),c.sourceRasters(),c.sourceOwner(),c.alternativeMappings(),c.disconnectionSource());
    }

    private static org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceRequest frozenRequest(
            LiveBPreviewService.Captured captured,org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceSnapshot evidence) throws Exception {
        var method=LiveBPreviewService.class.getDeclaredMethod("fullRequest",LiveBPreviewService.Captured.class,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceSnapshot.class);
        method.setAccessible(true);
        try { return (org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceRequest)method.invoke(null,captured,evidence); }
        catch(java.lang.reflect.InvocationTargetException failure) {
            if(failure.getCause() instanceof RuntimeException cause)throw cause;
            throw failure;
        }
    }

    private static void assertOldCaptureIdentities(LiveBPreviewService service,LiveBPreviewService.Captured captured,
            String moveHash,String oppositeMoveHash,String oldR5,String oppositeR5) throws Exception {
        var evidence=service.captureEvidence(captured,CancellationProbe.NONE);
        String[] ids={"corridor-a-r3-owned-bounded-bridge-v1","corridor-a-r4-owned-gap-domain-v1","corridor-a-r5-owned-observed-shoulder-v1","corridor-a-r7-owned-measured-core-cost-v1"};
        var policies=List.of(org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput.ExecutionPolicy.R3_OWNED_BOUNDED_BRIDGE_V1,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput.ExecutionPolicy.R4_OWNED_GAP_DOMAIN_V1,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput.ExecutionPolicy.R5_OWNED_OBSERVED_SHOULDER_V1,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput.ExecutionPolicy.R7_OWNED_MEASURED_CORE_COST_V1);
        assertEquals(oldR5,independentHash(ids[2],moveHash));
        assertEquals(oppositeR5,independentHash(ids[2],oppositeMoveHash));
        for(int i=0;i<ids.length;i++) {
            String hash=independentHash(ids[i],moveHash),wrongSource=independentHash(ids[i],oppositeMoveHash);
            var request=frozenRequest(identityCopy(captured,hash,AlignmentMode.PRECISE_SHAPE,TrackerMode.CORRIDOR_AWARE),evidence);
            assertEquals(policies.get(i),request.corridorInput().orElseThrow().executionPolicy());
            assertEquals(ids[i],request.samplerId());assertEquals(hash,request.parameterHash());
            assertThrows(IllegalArgumentException.class,()->frozenRequest(identityCopy(captured,wrongSource,AlignmentMode.PRECISE_SHAPE,TrackerMode.CORRIDOR_AWARE),evidence));
            assertThrows(IllegalArgumentException.class,()->frozenRequest(identityCopy(captured,hash,AlignmentMode.MOVE_EXISTING_NODES,TrackerMode.CORRIDOR_AWARE),evidence));
            assertThrows(IllegalArgumentException.class,()->frozenRequest(identityCopy(captured,hash,AlignmentMode.PRECISE_SHAPE,TrackerMode.PROBABILISTIC),evidence));
        }
        var historical=frozenRequest(identityCopy(captured,moveHash,AlignmentMode.MOVE_EXISTING_NODES,TrackerMode.CORRIDOR_AWARE),evidence);
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput.ExecutionPolicy.HISTORICAL_V1,
            historical.corridorInput().orElseThrow().executionPolicy());
    }

    @Test
    void managedCompleteSourceSetRunsNativeAndAggregateSeparately() throws Exception {
        Fixture fixture = fiveNodeFixture();
        // A complete actual ridge inside one native tile, with an ordinary displaced interior.
        // The previous repeating tile-center picture produced two factual NO_ROUTE runs at0/0.
        for(int i=0;i<fixture.selection().segmentNodes().size();i++) {
            var node=fixture.selection().segmentNodes().get(i);var p=node.getEastNorth();
            node.setCoor(ProjectionRegistry.getProjection().eastNorth2latlon(new org.openstreetmap.josm.data.coor.EastNorth(p.east()+100,p.north()+100+(i>0&&i<4?1.5:0))));node.setModified(false);
        }
        ManagedHeatmapConfig base = managedConfig().heatmap().withTrackerMode(TrackerMode.PROBABILISTIC);
        ManagedHeatmapConfig requested = new ManagedHeatmapConfig(base.keyPairId(), base.policy(),
                base.signature(), base.sessionToken(), base.activity(), base.color(),
                base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(),
                base.verbose(), base.debug(), false, true, base.showAggregateIntensityLayer(),
                base.candidateRatingEnabled(), base.parallelWayAwareness(),
                base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(),
                base.crossSectionHalfWidthPx(), base.crossSectionStepPx(), base.simplifyTolerancePx(),
                base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
                base.searchHalfWidthMeters(), base.sampleStepMeters(),
                IntensitySamplingMode.COLOR_MAPPING, base.cacheBuster());
        String sourceIdentity = "managed-five-source-runs";
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), new AlignmentConfig(requested, GeometryCleanupConfig.disabled()),
                sourceIdentity));
        TileDecoderClassifier decoder = new TileDecoderClassifier();
        try (TileFetchCoordinator coordinator = new TileFetchCoordinator((request, credentials) ->
                new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png", originalManagedRidge(request.address()),
                        null, Duration.ZERO, ""),
                new ManagedTileCache(managedTileCache, decoder), decoder,
                TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(new ManagedTileGeneration(requested.cacheBuster()));
            var sources = new ManagedModernPreviewSource(coordinator).acquireSources(
                    seed[0].sourceGeographic(), requested, sourceIdentity,
                    CredentialSnapshot.fromConfig(null), CancellationProbe.NONE);
            assertTrue(sources.provenCompleteAggregate(coordinator),
                    sources.aggregateAvailability() + " / " + sources.aggregateFailure()
                            + " / " + sources.zoomReceipts());

            var captured = service.attachManagedSources(seed[0], sources, coordinator);
            var computed = service.compute(captured, CancellationProbe.NONE);
            assertSame(sources, captured.sourceRasters());
            assertEquals("selected-visible", computed.options().sourceTier());
            assertEquals("hot", computed.evidence().fields().get("selected-visible-source")
                    .lineage().sourcePalette());
            assertEquals(2, computed.productionRuns().size(),
                    "native and complete all-color aggregate have independent runs");
            assertEquals("all-colors-combined", computed.productionRuns().get(1).options().sourceTier());
            assertEquals(2, computed.productionRuns().stream()
                    .map(run -> run.request().evidenceContentHash()).distinct().count());
            assertTrue(computed.productionRuns().stream().allMatch(run ->
                    run.pipeline().inference().engine() == TrackerMode.PROBABILISTIC));
            var nativeChoices=service.adaptChoices(computed,p->ProjectionRegistry.getProjection().latlon2eastNorth(new LatLon(p.latitudeDegrees(),p.longitudeDegrees())));
            var root=new org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ModernReviewRoot[1];
            var selectedChoice=nativeChoices.stream().filter(choice->choice.owner()!=computed).findFirst().orElseThrow();
            SwingUtilities.invokeAndWait(()->{
                root[0]=org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ModernReviewRoot.fromFullChoices(fixture.dataSet(),fixture.selection(),new AlignmentConfig(requested,GeometryCleanupConfig.disabled()),nativeChoices,coordinator,()->{});
                root[0].select(selectedChoice.candidate());
            });
            try(var memory=org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger.production().rootOwner()) {
                var work=new org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext(8_000_000,org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,memory);
                try(var prepared=new ModernRefinementBootstrap().complete(root[0],work)) {
                    assertSame(selectedChoice.owner().request(),prepared.root().authority().request());
                    assertEquals(1,prepared.root().stage().candidates().size());
                    assertEquals(nativeChoices.size(),root[0].choices().size());
                    assertThrows(IllegalArgumentException.class,()->prepared.memory().retainIfAbsent(computed));
                    var stage=prepared.root().stage();
                    var candidate=stage.candidates().get(0);
                    var parent=new org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentReferenceBinder().bind(prepared.root().authority(),stage.id(),candidate);
                    assertEquals("all-colors-combined",parent.selectedSource().mapping());
                    var aggregate=candidate.payload().nativeReview().orElseThrow().retainedSources().get(parent.selectedSource());
                    assertEquals(RasterEvidenceCapture.ORIGINAL_ARGB_SET_PROTOCOL,aggregate.inputHashProtocol());
                    assertTrue(aggregate.hasFactualInputHash());assertSame(sources,captured.sourceRasters());
                }
            } finally {SwingUtilities.invokeAndWait(root[0]::close);}
        }
    }

    @Test
    void failedOptionalPaletteKeepsNativeRunAndTypedAggregateAttempt() throws Exception {
        Fixture fixture = fiveNodeFixture();
        ManagedHeatmapConfig base = managedConfig().heatmap().withTrackerMode(TrackerMode.PROBABILISTIC);
        ManagedHeatmapConfig requested = new ManagedHeatmapConfig(base.keyPairId(), base.policy(),
                base.signature(), base.sessionToken(), base.activity(), base.color(),
                base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(),
                base.verbose(), base.debug(), false, true, base.showAggregateIntensityLayer(),
                base.candidateRatingEnabled(), base.parallelWayAwareness(),
                base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(),
                base.crossSectionHalfWidthPx(), base.crossSectionStepPx(), base.simplifyTolerancePx(),
                base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
                base.searchHalfWidthMeters(), base.sampleStepMeters(),
                IntensitySamplingMode.COLOR_MAPPING, base.cacheBuster());
        String identity = "managed-optional-palette";
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), new AlignmentConfig(requested, GeometryCleanupConfig.disabled()),
                identity));
        byte[] tile = colorRoutePng();
        TileDecoderClassifier decoder = new TileDecoderClassifier();
        try (TileFetchCoordinator coordinator = new TileFetchCoordinator((request, credentials) ->
                request.address().color().equals("gray")
                        ? new TransportResponse(TileFetchStatus.AUTH_FAILURE, 401, "", null,
                                null, Duration.ZERO, "")
                        : new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png",
                                tile, null, Duration.ZERO, ""),
                new ManagedTileCache(managedTileCache.resolve("missing-gray"), decoder), decoder,
                TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(new ManagedTileGeneration(requested.cacheBuster()));
            var sources = new ManagedModernPreviewSource(coordinator).acquireSources(
                    seed[0].sourceGeographic(), requested, identity,
                    CredentialSnapshot.fromConfig(null), CancellationProbe.NONE);
            assertEquals(ManagedModernPreviewSource.AggregateAvailability.PALETTE_UNAVAILABLE,
                    sources.aggregateAvailability());
            assertEquals(TileFetchStatus.AUTH_FAILURE, sources.aggregateFailure().status());
            assertFalse(sources.provenCompleteAggregate(coordinator));
            var computed = service.compute(service.attachManagedSources(seed[0], sources, coordinator),
                    CancellationProbe.NONE);
            assertEquals(1, computed.productionRuns().size());
            assertEquals("selected-visible", computed.productionRuns().get(0).options().sourceTier());
            assertEquals(LiveBPreviewService.DetectorAttemptStatus.SOURCE_UNAVAILABLE,
                    computed.detectorAttempts().get(1).status());
            assertEquals("all-colors-combined", computed.detectorAttempts().get(1).mapping());
        }
    }

    @Test
    void managedAlternativeAttemptsUseOnlyTheSelectedRasterAndRemainVisibleWhenBudgeted() throws Exception {
        Fixture fixture = fiveNodeFixture();
        ManagedHeatmapConfig base = managedConfig().heatmap().withTrackerMode(TrackerMode.PROBABILISTIC);
        ManagedHeatmapConfig requested = new ManagedHeatmapConfig(base.keyPairId(), base.policy(),
                base.signature(), base.sessionToken(), base.activity(), base.color(),
                base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(),
                base.verbose(), base.debug(), true, false, base.showAggregateIntensityLayer(),
                base.candidateRatingEnabled(), base.parallelWayAwareness(),
                base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(),
                base.crossSectionHalfWidthPx(), base.crossSectionStepPx(), base.simplifyTolerancePx(),
                base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
                base.searchHalfWidthMeters(), base.sampleStepMeters(),
                IntensitySamplingMode.COLOR_MAPPING, base.cacheBuster());
        String sourceIdentity = "managed-alternative-runs";
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), new AlignmentConfig(requested, GeometryCleanupConfig.disabled()),
                sourceIdentity));
        byte[] tile = colorRoutePng();
        TileDecoderClassifier decoder = new TileDecoderClassifier();
        try (TileFetchCoordinator coordinator = new TileFetchCoordinator((request, credentials) ->
                new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png", tile,
                        null, Duration.ZERO, ""),
                new ManagedTileCache(managedTileCache.resolve("alternatives"), decoder), decoder,
                TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(new ManagedTileGeneration(requested.cacheBuster()));
            var sources = new ManagedModernPreviewSource(coordinator).acquireSources(
                    seed[0].sourceGeographic(), requested, sourceIdentity,
                    CredentialSnapshot.fromConfig(null), CancellationProbe.NONE);
            assertEquals(Set.of("hot"), sources.palettes().keySet());

            var computed = service.compute(service.attachManagedSources(seed[0], sources, coordinator),
                    CancellationProbe.NONE);
            assertEquals(20, computed.detectorAttempts().size());
            assertEquals("selected-visible", computed.detectorAttempts().get(0).sourceTier());
            assertEquals(Set.of("hot", "blue", "blue-corridor", "bluered", "purple",
                            "purple-corridor", "gray", "gray-magenta", "gray-corridor", "dual",
                            "hot-corridor", "hot-strict", "bluered-cool", "bluered-corridor",
                            "dual-corridor", "gray-strict", "purple-strict", "bluered-combined",
                            "gray-combined", "multi-combined"),
                    computed.detectorAttempts().stream().map(attempt -> attempt.mapping()).collect(
                            java.util.stream.Collectors.toSet()));
            assertTrue(computed.detectorAttempts().stream().allMatch(attempt ->
                    attempt.status() == LiveBPreviewService.DetectorAttemptStatus.PRODUCED
                            || attempt.status() == LiveBPreviewService.DetectorAttemptStatus.RESOURCE_LIMIT));
        }
    }

    @Test
    void currentManagedMoveDebitsBothCountersAcrossSourceChoices() throws Exception {
        var fixture = fiveNodeFixture();
        for (int i = 0; i < fixture.selection().segmentNodes().size(); i++) {
            var node = fixture.selection().segmentNodes().get(i);
            var p = node.getEastNorth();
            node.setCoor(ProjectionRegistry.getProjection().eastNorth2latlon(
                new org.openstreetmap.josm.data.coor.EastNorth(p.east() + 100, p.north() + 100)));
            node.setModified(false);
        }
        var base = managedConfig().heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES);
        var heatmap = new ManagedHeatmapConfig(base.keyPairId(), base.policy(), base.signature(), base.sessionToken(),
            base.activity(), base.color(), base.manualLayerName(), base.layerRegex(), base.alignmentMode(),
            base.trackerMode(), base.verbose(), base.debug(), true, false, base.showAggregateIntensityLayer(),
            base.candidateRatingEnabled(), base.parallelWayAwareness(), base.allowUndownloadedAlignment(),
            base.adjustJunctionNodes(), base.simplifyEnabled(), base.crossSectionHalfWidthPx(), base.crossSectionStepPx(),
            base.simplifyTolerancePx(), base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
            base.searchHalfWidthMeters(), base.sampleStepMeters(), base.intensitySamplingMode(), base.cacheBuster());
        var service = LiveBPreviewService.current();
        var seeds = new LiveBPreviewService.ManagedCaptureSeed[1];
        String sourceIdentity = "managed-current-a-move";
        SwingUtilities.invokeAndWait(() -> seeds[0] = service.captureManagedSeed(fixture.dataSet(), fixture.selection(),
            new AlignmentConfig(heatmap, GeometryCleanupConfig.disabled()), sourceIdentity));
        var decoder = new TileDecoderClassifier();
        try (var coordinator = new TileFetchCoordinator((request, credentials) ->
                new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png",
                    originalManagedRidge(request.address()), null, Duration.ZERO, ""),
                new ManagedTileCache(managedTileCache, decoder), decoder, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(new ManagedTileGeneration(heatmap.cacheBuster()));
            var source = new ManagedModernPreviewSource(coordinator).acquireSources(seeds[0].sourceGeographic(),
                heatmap, sourceIdentity, CredentialSnapshot.fromConfig(null), CancellationProbe.NONE);
            var computed = service.compute(service.attachManagedSources(seeds[0], source, coordinator), CancellationProbe.NONE);
            var runs = computed.productionRuns();
            assertTrue(runs.size() > 1, "Real selected source and alternative mappings must run");
            assertFalse(runs.get(0).pipeline().inference().hypotheses().isEmpty());
            long pairs = TraceBudgets.defaults().maximumPairVisits();
            long transitions = TraceBudgets.defaults().maximumTransitions();
            for (var run : runs) {
                assertEquals(pairs, run.request().budgets().maximumPairVisits());
                assertEquals(transitions, run.request().budgets().maximumTransitions());
                var totals = run.corridorReceipt().orElseThrow().totals();
                pairs -= totals.pairVisits();
                transitions -= totals.attemptedTransitions();
            }
            var first = runs.get(0).corridorReceipt().orElseThrow().totals();
            assertTrue(first.pairVisits() > 0 && first.pairVisits() < first.attemptedTransitions());
        }
    }

    @Test
    void optionalScalarCopyRefusalKeepsRealNativeProductionAndAllRequestedDiagnostics()
            throws Exception {
        Fixture fixture = fiveNodeFixture();
        ManagedHeatmapConfig base = managedConfig().heatmap().withTrackerMode(TrackerMode.PROBABILISTIC);
        ManagedHeatmapConfig requested = new ManagedHeatmapConfig(base.keyPairId(), base.policy(),
                base.signature(), base.sessionToken(), base.activity(), base.color(),
                base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(),
                base.verbose(), base.debug(), true, false, base.showAggregateIntensityLayer(),
                base.candidateRatingEnabled(), base.parallelWayAwareness(),
                base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(),
                base.crossSectionHalfWidthPx(), base.crossSectionStepPx(), base.simplifyTolerancePx(),
                base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
                base.searchHalfWidthMeters(), base.sampleStepMeters(),
                IntensitySamplingMode.COLOR_MAPPING, base.cacheBuster());
        LiveBPreviewService service = new LiveBPreviewService(
                new RasterEvidenceCapture(40L * 1024L * 1024L));
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), new AlignmentConfig(requested, GeometryCleanupConfig.disabled()),
                "managed-scalar-budget"));
        TileDecoderClassifier decoder = new TileDecoderClassifier();
        try (TileFetchCoordinator coordinator = new TileFetchCoordinator((request, credentials) ->
                new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png",
                        budgetedRoutePng(request.address().y()), null, Duration.ZERO, ""),
                new ManagedTileCache(managedTileCache.resolve("scalar-budget"), decoder), decoder,
                TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(new ManagedTileGeneration(0L));
            var sources = new ManagedModernPreviewSource(coordinator).acquireSources(
                    seed[0].sourceGeographic(), requested, seed[0].sourceIdentity(),
                    CredentialSnapshot.fromConfig(null), CancellationProbe.NONE);
            var computed = service.compute(service.attachManagedSources(seed[0], sources, coordinator),
                    CancellationProbe.NONE);
            assertEquals(20, computed.detectorAttempts().size());
            assertEquals(1, computed.productionRuns().size());
            assertEquals("selected-visible", computed.productionRuns().get(0).options().sourceTier());
            assertFalse(computed.pipeline().routes().isEmpty(),
                    computed.pipeline().inference().explanation());
            assertEquals(LiveBPreviewService.DetectorAttemptStatus.RESOURCE_LIMIT,
                    computed.detectorAttempts().get(1).status());
            assertTrue(computed.detectorAttempts().stream().skip(1).allMatch(attempt ->
                    attempt.status() == LiveBPreviewService.DetectorAttemptStatus.RESOURCE_LIMIT));
        }
    }

    private static byte[] budgetedRoutePng(int tileY) {
        try {
            BufferedImage image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
            for (int row = 0; row < 512; row++) {
                double distance = tileY * 512.0 + row - 8_388_607.5;
                double strength = Math.exp(-0.5 * distance * distance / 1.44);
                for (int column = 0; column < 512; column++) {
                    int background = 3 + (column * 7 + row * 3) % 29;
                    int channel = (int) Math.round(background + strength * (255 - background));
                    image.setRGB(column, row, 0xff000000 | channel << 16 | channel << 8 | channel);
                }
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", bytes);
            return bytes.toByteArray();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static byte[] originalManagedRidge(org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress address) {
        try {
            var image=new BufferedImage(512,512,BufferedImage.TYPE_INT_ARGB);
            int center=switch(address.color()){case "blue"->0xff4ca9ff;case "bluered"->0xffff24b2;case "purple"->0xffbd9cff;case "gray"->0xffe84bea;default->0xfffdfdfd;};
            double pitch=2*Math.PI*6_378_137.0/(512.0*(1L<<address.zoom()));
            double target=512.0*(1L<<address.zoom())/2-100/pitch-.5;
            for(int y=0;y<512;y++)for(int x=0;x<512;x++) {
                double strength=Math.exp(-.5*Math.pow((address.y()*512.0+y-target)/1.2,2));
                int background=3+(x*7+y*3)%29;
                int r=(int)Math.round(background+strength*(((center>>>16)&255)-background));
                int g=(int)Math.round(background+strength*(((center>>>8)&255)-background));
                int b=(int)Math.round(background+strength*((center&255)-background));
                image.setRGB(x,y,0xff000000|r<<16|g<<8|b);
            }
            var bytes=new ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",bytes);return bytes.toByteArray();
        }catch(java.io.IOException failure){throw new IllegalStateException(failure);}
    }
    private static byte[] colorRoutePng() throws Exception {
        BufferedImage image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 512; y++) {
            int distance = Math.abs(y - 256);
            int pixel = distance <= 2 ? 0xffffffff : distance <= 5 ? 0xffff6600 : 0x00000000;
            for (int x = 0; x < 512; x++) image.setRGB(x, y, pixel);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    @Test
    void managedColorChoicesReachFrozenCaptureBeforeTileAcquisition() throws Exception {
        Fixture fixture = fiveNodeFixture();
        ManagedHeatmapConfig base = managedConfig().heatmap();
        ManagedHeatmapConfig requested = new ManagedHeatmapConfig(base.keyPairId(), base.policy(),
                base.signature(), base.sessionToken(), base.activity(), base.color(),
                base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(),
                base.verbose(), base.debug(), true, true, base.showAggregateIntensityLayer(),
                base.candidateRatingEnabled(), base.parallelWayAwareness(),
                base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(),
                base.crossSectionHalfWidthPx(), base.crossSectionStepPx(), base.simplifyTolerancePx(),
                base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
                base.searchHalfWidthMeters(), base.sampleStepMeters(),
                IntensitySamplingMode.COLOR_MAPPING, base.cacheBuster());
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];

        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), new AlignmentConfig(requested, GeometryCleanupConfig.disabled()),
                "managed-color-choices"));

        assertNotNull(seed[0]);
        assertTrue(seed[0].sourcePlan().aggregateDetectorRequested());
        assertEquals(Set.of("hot", "blue", "bluered", "purple", "gray"),
                Set.copyOf(seed[0].sourcePlan().orderedColors()));
        assertTrue(seed[0].alternativeMappings().contains("bluered-combined"));
    }

    @Test
    void distantCompleteReceiverKeepsInteriorJunctionFixedDuringCapture() throws Exception {
        Fixture fixture = fiveNodeFixture();
        Node junction = fixture.selection().segmentNodes().get(2);
        Node distant = loadedNode(301, latitude(80), longitude(0));
        fixture.dataSet().addPrimitive(distant);
        Way receiver = new Way();
        receiver.setNodes(List.of(junction, distant));
        receiver.setOsmId(302, 1);
        receiver.put("highway", "path");
        receiver.setModified(false);
        fixture.dataSet().addPrimitive(receiver);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] visible = new LiveBPreviewService.Captured[1];
        LiveBPreviewService.ManagedCaptureSeed[] managed = new LiveBPreviewService.ManagedCaptureSeed[1];

        SwingUtilities.invokeAndWait(() -> {
            visible[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(), config(), true);
            managed[0] = service.captureManagedSeed(fixture.dataSet(), fixture.selection(),
                    managedConfig(), "distant-receiver");
        });

        PrimitiveKey key = PrimitiveKey.existing(PrimitiveKey.Type.NODE, junction.getUniqueId());
        for(Object capture:List.of(visible[0],managed[0])) {
            var receipt=(java.util.Optional<?>)capture.getClass().getMethod("originalReceipt").invoke(capture);
            var bound=(NetworkSnapshotCapture.CapturedSnapshot)receipt.orElseThrow();
            var network=capture instanceof LiveBPreviewService.Captured value?value.network():((LiveBPreviewService.ManagedCaptureSeed)capture).network();
            assertSame(network,bound.snapshot(),"Native refinement must retain the original factual capture receipt");
        }
        assertTrue(visible[0].network().closure().protectedExistingNodeKeys().contains(key));
        assertTrue(managed[0].network().closure().protectedExistingNodeKeys().contains(key));
        assertFalse(visible[0].network().closure().movableExistingNodeKeys().contains(key));
        assertFalse(managed[0].network().closure().movableExistingNodeKeys().contains(key));
    }

    @Test
    void emptyPermissionsKeepHistoricalLiveAndManagedSettingsIdentity() throws Exception {
        Fixture fixture = fiveNodeFixture();
        Node shared = fixture.selection().segmentNodes().get(0);
        Node other = loadedNode(900, shared.lat() - 0.0001, shared.lon());
        fixture.dataSet().addPrimitive(other);
        Way receiver = new Way();
        receiver.setNodes(List.of(shared, other));
        receiver.setOsmId(901, 1); receiver.setModified(false);
        fixture.dataSet().addPrimitive(receiver);
        AlignmentConfig visibleConfig = config();
        AlignmentConfig managedConfig = managedConfig();
        RecoveryPermissions empty = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.FIXED, false);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] visible = new LiveBPreviewService.Captured[1];
        LiveBPreviewService.Captured[] visibleWithIntent = new LiveBPreviewService.Captured[1];
        LiveBPreviewService.ManagedCaptureSeed[] managed = new LiveBPreviewService.ManagedCaptureSeed[1];
        LiveBPreviewService.ManagedCaptureSeed[] managedWithIntent =
                new LiveBPreviewService.ManagedCaptureSeed[1];

        SwingUtilities.invokeAndWait(() -> {
            visible[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(),
                    visibleConfig, true, empty);
            SharedNodeDisconnectionIntent visibleIntent = intentFor(
                    visible[0].disconnectionSource(), visible[0].specification());
            RecoveryPermissions visiblePermissions = new RecoveryPermissions(false, 7.01, 7.01,
                    JunctionPolicy.FIXED, false, visibleIntent);
            visibleWithIntent[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(),
                    visibleConfig, true, visiblePermissions);
            managed[0] = service.captureManagedSeed(fixture.dataSet(), fixture.selection(),
                    managedConfig, "empty-permission-identity", empty);
            SharedNodeDisconnectionIntent managedIntent = intentFor(
                    managed[0].disconnectionSource(), managed[0].specification());
            RecoveryPermissions managedPermissions = new RecoveryPermissions(false, 7.01, 7.01,
                    JunctionPolicy.FIXED, false, managedIntent);
            managedWithIntent[0] = service.captureManagedSeed(fixture.dataSet(), fixture.selection(),
                    managedConfig, "explicit-permission-identity", managedPermissions);
        });

        String historicalPermissions = "RecoveryPermissions[widerDiscovery=false, ordinaryRadiusMeters=7.01, "
                + "maximumDiscoveryRadiusMeters=7.01, junctionPolicy=FIXED, reconstructIncidentWays=false]";
        assertEquals(historicalSettingsHash(visibleConfig, historicalPermissions), visible[0].settingsHash());
        assertEquals(historicalSettingsHash(managedConfig, historicalPermissions), managed[0].settingsHash());
        assertEquals(historicalSettingsHash(visibleConfig,
                visibleWithIntent[0].specification().permissions().canonicalIdentity()),
                visibleWithIntent[0].settingsHash());
        assertEquals(historicalSettingsHash(managedConfig,
                managedWithIntent[0].specification().permissions().canonicalIdentity()),
                managedWithIntent[0].settingsHash());
        assertNotEquals(visible[0].settingsHash(), visibleWithIntent[0].settingsHash());
        assertNotEquals(managed[0].settingsHash(), managedWithIntent[0].settingsHash());
    }

    private static SharedNodeDisconnectionIntent intentFor(
            NetworkSnapshot network, NetworkSnapshotCapture.Specification specification) {
        DetachedWay selected = (DetachedWay) network.primitives().get(specification.selectedWayKey());
        int index = specification.selectedRange().firstIndex();
        return new SharedNodeDisconnectionIntent(specification.selectedWayKey(),
                specification.selectedRange(), java.util.Map.of(index, selected.nodeKeys().get(index)),
                network.canonicalHash());
    }

    private static String historicalSettingsHash(AlignmentConfig config, String permissionIdentity) {
        return independentHash(config.heatmap().toRedactedJson(),config.cleanup().toRedactedJson(),permissionIdentity);
    }

    private static String independentHash(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
                digest.update((byte) ':');
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    @Test
    void managedDirectValueUsesPixelChannelsWithTruthfulSourceLineage() throws Exception {
        Fixture fixture = fiveNodeFixture();
        ManagedHeatmapConfig base = managedConfig().heatmap();
        ManagedHeatmapConfig direct = new ManagedHeatmapConfig(base.keyPairId(), base.policy(),
                base.signature(), base.sessionToken(), base.activity(), base.color(),
                base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(),
                base.verbose(), base.debug(), true,
                true, base.showAggregateIntensityLayer(),
                base.candidateRatingEnabled(), base.parallelWayAwareness(),
                base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(),
                base.crossSectionHalfWidthPx(), base.crossSectionStepPx(), base.simplifyTolerancePx(),
                base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
                base.searchHalfWidthMeters(), base.sampleStepMeters(),
                IntensitySamplingMode.DIRECT_VALUE, base.cacheBuster());
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), new AlignmentConfig(direct, GeometryCleanupConfig.disabled()),
                "direct-value"));
        assertFalse(seed[0].sourcePlan().aggregateDetectorRequested());
        assertTrue(seed[0].alternativeMappings().isEmpty());
        BufferedImage image = new BufferedImage(1024, 1024, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new java.awt.Color(64, 96, 128));
            graphics.fillRect(0, 0, 1024, 1024);
        } finally {
            graphics.dispose();
        }
        boolean[] valid = new boolean[1024 * 1024];
        java.util.Arrays.fill(valid, true);
        LiveBPreviewService.Captured captured = service.attachManagedRaster(seed[0],
                new ManagedModernPreviewSource.Raster(image, valid,
                        SupportedInputRasterTransform.webMercator(15, 4_194_048, 4_194_048, 2.0),
                        "hot", 15, "direct-value",
                        new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(0L)));

        var field = service.captureEvidence(captured, CancellationProbe.NONE).fields()
                .get("selected-visible-source");
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceFieldLineage
                .DerivationKind.DIRECT_INTENSITY, field.lineage().derivationKind());
        assertEquals(128.0 / 255.0, field.sample(field.width() / 2, field.height() / 2)
                .orElseThrow(), 1.0e-6);
    }

    @Test
    void eachDirectModeIgnoresColorFlagsThroughRealManagedAcquisitionAndInference() throws Exception {
        Fixture fixture = fiveNodeFixture();
        ManagedHeatmapConfig base = managedConfig().heatmap().withTrackerMode(TrackerMode.PROBABILISTIC);
        byte[] tile = colorRoutePng();
        TileDecoderClassifier decoder = new TileDecoderClassifier();
        try (TileFetchCoordinator coordinator = new TileFetchCoordinator((request, credentials) ->
                new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png", tile,
                        null, Duration.ZERO, ""),
                new ManagedTileCache(managedTileCache.resolve("all-direct"), decoder), decoder,
                TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(new ManagedTileGeneration(base.cacheBuster()));
            for (IntensitySamplingMode mode : List.of(IntensitySamplingMode.DIRECT_LUMINANCE,
                    IntensitySamplingMode.DIRECT_VALUE, IntensitySamplingMode.DIRECT_ALPHA)) {
                ManagedHeatmapConfig requested = new ManagedHeatmapConfig(base.keyPairId(), base.policy(),
                        base.signature(), base.sessionToken(), base.activity(), base.color(),
                        base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(),
                        base.verbose(), base.debug(), true, true, base.showAggregateIntensityLayer(),
                        base.candidateRatingEnabled(), base.parallelWayAwareness(),
                        base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(),
                        base.crossSectionHalfWidthPx(), base.crossSectionStepPx(), base.simplifyTolerancePx(),
                        base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
                        base.searchHalfWidthMeters(), base.sampleStepMeters(), mode, base.cacheBuster());
                String identity = "managed-direct-" + mode.name();
                LiveBPreviewService service = new LiveBPreviewService();
                LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
                SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                        fixture.selection(), new AlignmentConfig(requested, GeometryCleanupConfig.disabled()),
                        identity));
                var sources = new ManagedModernPreviewSource(coordinator).acquireSources(
                        seed[0].sourceGeographic(), requested, identity,
                        CredentialSnapshot.fromConfig(null), CancellationProbe.NONE);
                assertEquals(Set.of(base.color()), sources.palettes().keySet(), mode.name());
                assertEquals(ManagedModernPreviewSource.AggregateAvailability.NOT_REQUESTED,
                        sources.aggregateAvailability(), mode.name());
                var computed = service.compute(service.attachManagedSources(seed[0], sources, coordinator),
                        CancellationProbe.NONE);
                assertEquals(1, computed.detectorAttempts().size(), mode.name());
                assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceFieldLineage
                                .DerivationKind.DIRECT_INTENSITY,
                        computed.evidence().fields().get("selected-visible-source")
                                .lineage().derivationKind(), mode.name());
            }
        }
    }

    @Test
    void reattachEndpointWithoutProvedArmKeepsDisjointInteriorIntervals() throws Exception {
        DataSet dataSet = new DataSet();
        java.util.ArrayList<Node> nodes = new java.util.ArrayList<>();
        for (int i = 0; i <= 30; i++) {
            Node node = loadedNode(2000 + i, latitude(0), longitude((i - 15) * 10.0));
            nodes.add(node);
            dataSet.addPrimitive(node);
        }
        nodes.get(8).put("note", "manual interior junction");
        Way selected = new Way();
        selected.setNodes(nodes);
        selected.setOsmId(2100, 1);
        selected.setModified(false);
        dataSet.addPrimitive(selected);
        for (int index : List.of(8, 30)) {
            Node north = loadedNode(2200 + index, latitude(40), longitude((index - 15) * 10.0));
            Node south = loadedNode(2300 + index, latitude(-40), longitude((index - 15) * 10.0));
            dataSet.addPrimitive(north);
            dataSet.addPrimitive(south);
            Way receiver = new Way();
            receiver.setNodes(List.of(south, nodes.get(index), north));
            receiver.setOsmId(2400 + index, 1);
            receiver.put("highway", "path");
            receiver.setModified(false);
            dataSet.addPrimitive(receiver);
        }
        SelectionContext selection = new SelectionContext(selected, 0, 30, nodes,
                Set.of(nodes.get(0), nodes.get(30)));
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.REATTACH, true);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(dataSet, selection,
                wideFlatRaster(), config(TrackerMode.PROBABILISTIC), true, permissions));

        var initial = captured[0].intervalPartition();
        assertNotNull(initial, "initial authority partition must survive read-only freeze");
        assertTrue(SelectedWayIntervalPartitioner.verifyFrozenParity(initial,
                captured[0].network()));
        assertEquals(2, initial.fixedIslands().size(), initial.junctionDispositions().toString());
        assertEquals(List.of(new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(5, 11),
                        new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(26, 30)),
                initial.fixedIslands().stream().map(SelectedWayIntervalPartitioner.FixedIsland::range)
                        .toList());
        assertEquals(2, initial.slideIntervals().size(), initial.junctionDispositions().toString());
        assertTrue(initial.junctionDispositions().stream().anyMatch(disposition ->
                disposition.selectedOccurrenceIndex() == 30
                        && disposition.reason() == ManualJunctionEligibility.Reason.INCOMPLETE_ARM
                        && !disposition.automaticEligible()),
                "unproved endpoint arm stays manual without freezing the disjoint intervals");
        assertTrue(initial.junctionDispositions().stream().anyMatch(disposition ->
                disposition.selectedOccurrenceIndex() == 8 && !disposition.automaticEligible()));
        LiveBPreviewService.Computed computed = service.compute(captured[0], CancellationProbe.NONE);
        assertTrue(computed.partitioned(), "ordinary REATTACH preview must use the fixed-island batch");
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> new ModernSingleWayEditPlanAdapter().assess(computed, 0))
                .getMessage().contains("fixed-interval plan composer"));
        assertEquals(initial.fixedIslands(), computed.intervalBatch().partition().fixedIslands());
        assertEquals(2, computed.intervalBatch().runs().size());
        AlignWayAction.IntervalPreviewState preview = new AlignWayAction.IntervalPreviewState(
                computed.intervalBatch());
        assertSame(computed.intervalBatch(), preview.batch());
        assertTrue(AlignWayAction.intervalPreviewSummary(preview)
                .contains("Adjust this junction manually first."));
    }

    @Test
    void ordinaryComputeUsesOneFrozenBatchForTwoManualJunctionIslands() throws Exception {
        DataSet dataSet = new DataSet();
        java.util.ArrayList<Node> nodes = new java.util.ArrayList<>();
        for (int i = 0; i <= 30; i++) {
            Node node = loadedNode(1000 + i, latitude(0), longitude((i - 15) * 10.0));
            nodes.add(node);
            dataSet.addPrimitive(node);
        }
        for (int index : List.of(4, 12, 18, 26)) {
            nodes.get(index).put("note", "proved manual junction boundary");
        }
        Way selected = new Way();
        selected.setNodes(nodes);
        selected.setOsmId(1100, 1);
        selected.setModified(false);
        dataSet.addPrimitive(selected);
        for (int index : List.of(8, 22)) {
            Node north = loadedNode(1200 + index, latitude(40), longitude((index - 15) * 10.0));
            Node south = loadedNode(1300 + index, latitude(-40), longitude((index - 15) * 10.0));
            dataSet.addPrimitive(north);
            dataSet.addPrimitive(south);
            Way crossing = new Way();
            crossing.setNodes(List.of(south, nodes.get(index), north));
            crossing.setOsmId(1400 + index, 1);
            crossing.setModified(false);
            dataSet.addPrimitive(crossing);
        }
        SelectionContext selection = new SelectionContext(selected, 0, 30, nodes,
                Set.of(nodes.get(0), nodes.get(30)));
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(dataSet, selection,
                wideFlatRaster(), config(TrackerMode.PROBABILISTIC)));

        LiveBPreviewService.Computed computed = service.compute(captured[0], CancellationProbe.NONE);

        assertTrue(computed.partitioned());
        assertNull(computed.pipeline(), "interval inference must not synthesize a whole-way result");
        assertEquals(2, computed.intervalBatch().partition().fixedIslands().size(),
                computed.intervalBatch().partition().toString());
        assertEquals(3, computed.intervalBatch().runs().size());
        assertSame(captured[0].network(), computed.intervalBatch().network());
        assertEquals(captured[0].network().canonicalHash(),
                computed.intervalBatch().network().canonicalHash());
        assertThrows(IllegalArgumentException.class, () -> new LiveBPreviewService.Computed(
                computed.captured(), computed.evidence(), computed.request(), null,
                computed.options(), java.util.Map.of(), null));
        assertThrows(IllegalArgumentException.class, () -> new LiveBPreviewService.Computed(
                computed.captured(), computed.evidence(), computed.request(),
                computed.intervalBatch().runs().get(0).result(), computed.options(),
                java.util.Map.of(), computed.intervalBatch()));

        ManagedHeatmapConfig base = managedConfig().heatmap().withTrackerMode(TrackerMode.PROBABILISTIC);
        ManagedHeatmapConfig aggregateRequested = new ManagedHeatmapConfig(base.keyPairId(),
                base.policy(), base.signature(), base.sessionToken(), base.activity(), base.color(),
                base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(),
                base.verbose(), base.debug(), false, true, base.showAggregateIntensityLayer(),
                base.candidateRatingEnabled(), base.parallelWayAwareness(),
                base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(),
                base.crossSectionHalfWidthPx(), base.crossSectionStepPx(), base.simplifyTolerancePx(),
                base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
                base.searchHalfWidthMeters(), base.sampleStepMeters(),
                IntensitySamplingMode.COLOR_MAPPING, base.cacheBuster());
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(dataSet, selection,
                new AlignmentConfig(aggregateRequested, GeometryCleanupConfig.disabled()),
                "managed-two-fixed-islands"));
        byte[] tile = colorRoutePng();
        TileDecoderClassifier decoder = new TileDecoderClassifier();
        try (TileFetchCoordinator coordinator = new TileFetchCoordinator((request, credentials) ->
                new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png", tile,
                        null, Duration.ZERO, ""),
                new ManagedTileCache(managedTileCache.resolve("two-fixed-islands"), decoder),
                decoder, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(new ManagedTileGeneration(0L));
            var sources = new ManagedModernPreviewSource(coordinator).acquireSources(
                    seed[0].sourceGeographic(), aggregateRequested, seed[0].sourceIdentity(),
                    CredentialSnapshot.fromConfig(null), CancellationProbe.NONE);
            assertTrue(sources.provenCompleteAggregate(coordinator));
            var managed = service.compute(service.attachManagedSources(seed[0], sources, coordinator),
                    CancellationProbe.NONE);
            assertEquals(2, managed.productionRuns().size());
            assertEquals(List.of("selected-visible", "all-colors-combined"),
                    managed.productionRuns().stream().map(run -> run.options().sourceTier()).toList());
            for (var run : managed.productionRuns()) {
                assertTrue(run.partitioned());
                assertEquals(2, run.intervalBatch().partition().fixedIslands().size());
                assertEquals(3, run.intervalBatch().runs().size());
                assertSame(managed.captured().network(), run.intervalBatch().network());
                assertTrue(run.intervalBatch().runs().stream().allMatch(interval ->
                        interval.request().evidenceContentHash().equals(run.evidence().canonicalHash())));
            }
            assertNotEquals(managed.productionRuns().get(0).evidence().canonicalHash(),
                    managed.productionRuns().get(1).evidence().canonicalHash());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void endpointOnlyManualIslandsKeepSafeInteriorInProductionBatch(boolean bothEndpoints) throws Exception {
        endpointIslandsProductionRoundTrip(bothEndpoints, false, AlignmentMode.PRECISE_SHAPE);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AlignmentMode.class,
            names = {"PRECISE_SHAPE", "MOVE_EXISTING_NODES"})
    void completeWatchedReceiverRelationsKeepExactEndpointIslandsThroughApplyAndExport(AlignmentMode mode)
            throws Exception {
        endpointIslandsProductionRoundTrip(true, true, mode);
    }

    private void endpointIslandsProductionRoundTrip(boolean bothEndpoints, boolean receiverRelations, AlignmentMode mode)
            throws Exception {
        DataSet dataSet = new DataSet();
        java.util.ArrayList<Node> nodes = new java.util.ArrayList<>();
        for (int index = 0; index <= 30; index++) {
            Node node = loadedNode(3000 + index, latitude(mode == AlignmentMode.MOVE_EXISTING_NODES ? 1.0 : 0.0),
                    longitude((index - 15) * 10.0));
            nodes.add(node);
            dataSet.addPrimitive(node);
        }
        Way selected = new Way();
        selected.setNodes(nodes);
        selected.setOsmId(3100, 1);
        selected.put("highway", "path");
        selected.setModified(false);
        dataSet.addPrimitive(selected);
        for (int index : bothEndpoints ? List.of(0, 30) : List.of(0)) {
            if (!receiverRelations) nodes.get(index).put("note", "fixed manual endpoint");
            double arm = receiverRelations ? 120.0 : 40.0;
            Node north = loadedNode(3200 + index, latitude(arm), longitude((index - 15) * 10.0));
            Node south = loadedNode(3300 + index, latitude(-arm), longitude((index - 15) * 10.0));
            dataSet.addPrimitive(north);
            dataSet.addPrimitive(south);
            Way receiver = new Way();
            receiver.setNodes(List.of(south, nodes.get(index), north));
            receiver.setOsmId(3400 + index, 1);
            receiver.put("highway", "path");
            receiver.setModified(false);
            dataSet.addPrimitive(receiver);
            if (receiverRelations) {
                Relation relation = new Relation();
                relation.setOsmId(3500 + index, 1);
                relation.put("type", "route");
                relation.put("route", "hiking");
                relation.addMember(new RelationMember("", receiver));
                relation.setModified(false);
                dataSet.addPrimitive(relation);
            }
        }
        SelectionContext selection = new SelectionContext(selected, 0, 30, nodes,
                Set.of(nodes.get(0), nodes.get(30)));
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.REATTACH, true);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        AlignmentConfig configured = new AlignmentConfig(config(TrackerMode.PROBABILISTIC).heatmap()
                .withAlignmentMode(mode), GeometryCleanupConfig.disabled());
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(dataSet, selection,
                wideFlatRaster(), configured, true, permissions));
        assertTrue(captured[0].specification().fixedReceiverGeometry());
        if (!receiverRelations) {
            for (TrackerMode other : List.of(TrackerMode.CORRIDOR_AWARE, TrackerMode.LEGACY_THEN_B)) {
                var control = new LiveBPreviewService.Captured[1];
                SwingUtilities.invokeAndWait(() -> control[0] = service.capture(dataSet, selection,
                        wideFlatRaster(), config(other), true, permissions));
                if (other == TrackerMode.LEGACY_THEN_B) {
                    assertTrue(control[0].specification().fixedReceiverGeometry());
                    assertNotNull(control[0].intervalPartition(),
                            "Hybrid must freeze a manual endpoint before interval inference");
                    assertEquals(captured[0].intervalPartition().fixedIslands().stream()
                                    .map(island -> island.range()).toList(),
                            control[0].intervalPartition().fixedIslands().stream()
                                    .map(island -> island.range()).toList());
                } else {
                    assertFalse(control[0].specification().fixedReceiverGeometry());
                    assertNull(control[0].intervalPartition(), "A endpoint routing is unchanged");
                }
            }
        }

        var partition = captured[0].intervalPartition();
        assertNotNull(partition, "manual endpoint footprint must be frozen before inference");
        assertEquals(bothEndpoints ? 2 : 1, partition.fixedIslands().size());
        assertEquals(1, partition.slideIntervals().size());
        assertTrue(partition.fixedIslands().get(0).range().lastIndex() >= 3,
                "a crossing 15.6 metres from the junction is inside the exact fixed approach");
        LiveBPreviewService.Computed computed = service.compute(captured[0], CancellationProbe.NONE);
        assertTrue(computed.partitioned());
        var assessment = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing
                .FixedIntervalEditPlanComposer().compose(computed.intervalBatch(), java.util.Map.of());
        assertTrue(assessment.applyAvailable(), assessment.intervals().toString());
        var plan = assessment.plan().orElseThrow();
        for (var island : partition.fixedIslands()) {
            for (var key : island.occurrenceKeys()) {
                assertEquals(plan.before().primitives().get(key), plan.after().primitives().get(key));
            }
        }
        for (Way context : dataSet.getWays()) {
            if (context == selected) continue;
            PrimitiveKey key = PrimitiveKey.existing(PrimitiveKey.Type.WAY, context.getUniqueId());
            assertEquals(plan.before().primitives().get(key), plan.after().primitives().get(key));
        }
        List<Node> beforeNodes = List.copyOf(selected.getNodes());
        List<LatLon> beforeCoordinates = beforeNodes.stream().map(Node::getCoor).toList();
        var command = new org.openstreetmap.josm.plugins.wayheatmaptracer.util.ApplyAlignmentEditPlanCommand[1];
        SwingUtilities.invokeAndWait(() -> {
            service.requireCurrent(dataSet, captured[0]);
            var receipt = org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture
                    .captureBound(dataSet, captured[0].specification());
            var validator = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                    .LiveNetworkSnapshotValidator(receipt, plan, () -> plan.before().sourceGeneration());
            command[0] = new org.openstreetmap.josm.plugins.wayheatmaptracer.util.ApplyAlignmentEditPlanCommand(
                    dataSet, plan, validator, "Apply safe interior with exact endpoint islands");
            assertTrue(command[0].executeCommand());
        });
        List<Node> appliedNodes = List.copyOf(selected.getNodes());
        List<LatLon> appliedCoordinates = appliedNodes.stream().map(Node::getCoor).toList();
        for (var island : partition.fixedIslands()) for (var key : island.occurrenceKeys()) {
            Node original = beforeNodes.stream().filter(node -> node.getUniqueId() == key.id()).findFirst().orElseThrow();
            assertTrue(appliedNodes.contains(original));
            assertEquals(beforeCoordinates.get(beforeNodes.indexOf(original)), original.getCoor());
        }
        SwingUtilities.invokeAndWait(() -> {
            command[0].undoCommand();
            assertEquals(beforeNodes, selected.getNodes());
            assertEquals(beforeCoordinates, selected.getNodes().stream().map(Node::getCoor).toList());
            assertTrue(command[0].executeCommand());
            assertEquals(appliedNodes, selected.getNodes());
            assertEquals(appliedCoordinates, selected.getNodes().stream().map(Node::getCoor).toList());
        });
        var bundle = org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
                .Format15ProductionBundleFactory.createLiveIntervals("test-rc8", computed.intervalBatch(),
                        assessment, java.util.Map.of(), org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics
                                .replay.format15.Format15ProductionBundleFactory.VisibleLayerSourceReceipt.unavailable(),
                        org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
                                .Format15ProductionBundleFactory.IntervalArtifactStatus.APPLIED,
                        plan.canonicalHash(), plan.canonicalHash());
        Path archive = java.nio.file.Files.createTempFile("rc8-endpoint-islands-", ".zip");
        try {
            org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15BundleWriter
                    .write(bundle, archive);
            var decoded = org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15
                    .Format15ArchiveReader.read(archive);
            String index = new String(decoded.artifact("interval-production.json").orElseThrow().bytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(index.contains(plan.canonicalHash()));
            assertTrue(index.contains("APPLIED"));
            assertFalse(decoded.capability().supports(org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics
                    .replay.ReplayLevel.FULL_EDIT_PLAN), "interval artifacts must retain truthful replay capability");
        } finally {
            java.nio.file.Files.deleteIfExists(archive);
        }
    }

    private static LiveBPreviewService.VisibleRaster wideFlatRaster() {
        int width = 1200;
        int height = 1200;
        int[] argb = new int[width * height];
        for (int y = 0; y < height; y++) {
            double distance = (y - 600.0) / 3.0;
            int gray = (int) Math.round(255.0 * (0.02 + 0.8
                    * Math.exp(-0.5 * distance * distance / 1.44)));
            java.util.Arrays.fill(argb, y * width, (y + 1) * width,
                    0xff000000 | gray << 16 | gray << 8 | gray);
        }
        return new LiveBPreviewService.VisibleRaster(width, height, argb,
                -200.0, -200.0, 200.0, 200.0, 2.0, 2.0,
                OptionalDouble.of(2.0), "visible-wide-test", "EPSG:3857");
    }
    @Test
    void batchRejectsAggregateWorkOverrunAsTypedResourceLimit() throws Exception {
        Fixture fixture = intervalFixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config(TrackerMode.PROBABILISTIC)));
        var batch = service.computePartitioned(captured[0], intervalPartition(captured[0]),
                CancellationProbe.NONE);
        var first = batch.runs().get(0);
        var overcharged = new IntervalTraceBatch.IntervalRun(first.interval(), first.request(),
                first.result(), new TraceWorkUsage(batch.fullRequest().budgets().maximumPairVisits(),
                        batch.fullRequest().budgets().maximumTransitions(),
                        first.usage().rawAlternatives(), first.usage().distinctAlternatives()));

        var failure = assertThrows(IntervalTraceBatch.ResourceLimitException.class,
                () -> new IntervalTraceBatch(batch.fullRequest(), batch.evidence(), batch.network(),
                        batch.partition(), List.of(overcharged, batch.runs().get(1)), batch.options()));
        assertTrue(failure.getMessage().contains("RESOURCE_LIMIT"));
    }

    @Test
    void secondIntervalReceivesOnlyRemainingAttemptWorkBudget() throws Exception {
        Fixture fixture = intervalFixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config(TrackerMode.PROBABILISTIC)));
        var batch = service.computePartitioned(captured[0], intervalPartition(captured[0]),
                CancellationProbe.NONE);
        var first = batch.runs().get(0).request().budgets();
        var second = batch.runs().get(1).request().budgets();

        assertTrue(second.maximumPairVisits() < first.maximumPairVisits(),
                "second interval must not reacquire the first interval's pair-visit allowance");
        assertTrue(second.maximumTransitions() < first.maximumTransitions(),
                "second interval must not reacquire the first interval's transition allowance");
        assertEquals(first.maximumPairVisits() - batch.runs().get(0).usage().pairVisits(),
                second.maximumPairVisits());
        assertEquals(first.maximumTransitions() - batch.runs().get(0).usage().transitions(),
                second.maximumTransitions());
        assertTrue(batch.totalUsage().pairVisits() <= batch.fullRequest().budgets().maximumPairVisits());
        assertTrue(batch.totalUsage().transitions() <= batch.fullRequest().budgets().maximumTransitions());
        assertEquals(first.maximumRawAlternatives(), second.maximumRawAlternatives());
        assertEquals(first.maximumDistinctAlternatives(), second.maximumDistinctAlternatives());
    }

    @Test
    void partitionedComputationHonorsCancellationBeforeSourceAcquisition() throws Exception {
        Fixture fixture = intervalFixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config(TrackerMode.PROBABILISTIC)));
        var partition = intervalPartition(captured[0]);
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> service.computePartitioned(captured[0], partition, () -> true));
    }

    @Test
    void fullWayCorridorRequestKeepsExactCapturedGeographicEndpoints() throws Exception {
        Fixture fixture = intervalFixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config(TrackerMode.CORRIDOR_AWARE)));
        var computed = service.compute(captured[0], CancellationProbe.NONE);
        var locations = computed.request().corridorInput().orElseThrow().profileLocations();
        assertEquals(captured[0].sourceGeographic().get(0), locations.get(0).geographicPoint());
        assertEquals(captured[0].sourceGeographic().get(captured[0].sourceGeographic().size() - 1),
                locations.get(locations.size() - 1).geographicPoint());
    }

    @Test void ordinaryLiveAPreciseSmoothingCaptureRetainsActualEditAndCreationAuthority() throws Exception {
        Fixture fixture=intervalFixture();var service=new LiveBPreviewService();
        var base=config(TrackerMode.CORRIDOR_AWARE);
        var configured=new AlignmentConfig(base.heatmap(),GeometryCleanupConfig.disabled()
                .withMode(org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupMode.CONSTRAINED_SMOOTH_AND_REDUCE));
        LiveBPreviewService.Captured[] captured=new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(()->captured[0]=service.capture(fixture.dataSet(),fixture.selection(),raster(),configured));
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.ClosureDescriptor.Scope.EDIT_COMPONENT,
                captured[0].network().closure().scope());
        assertTrue(captured[0].network().closure().mayCreateNodes());
        assertEquals(AlignmentMode.PRECISE_SHAPE,captured[0].geometryMode());
        assertEquals(configured.cleanup(),captured[0].cleanup());
    }

    @Test
    void productionEnginesTraceBothOriginalOccurrenceIntervalsAndRetainEveryAlternative() throws Exception {
        Fixture fixture = intervalFixture();
        for (TrackerMode engine : List.of(TrackerMode.CORRIDOR_AWARE,
                TrackerMode.PROBABILISTIC,
                TrackerMode.DIRECTIONAL_IMAGE)) {
            LiveBPreviewService service = new LiveBPreviewService();
            LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
            SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                    fixture.selection(), raster(), config(engine),
                    engine == TrackerMode.DIRECTIONAL_IMAGE));
            var partition = intervalPartition(captured[0]);
            var batch = service.computePartitioned(captured[0], partition, CancellationProbe.NONE);
            if (engine == TrackerMode.CORRIDOR_AWARE) {
                var fixed = new java.util.TreeSet<Integer>();
                for (var island : partition.fixedIslands()) {
                    for (int occurrence = island.range().firstIndex(); occurrence <= island.range().lastIndex(); occurrence++) {
                        fixed.add(occurrence);
                    }
                }
                assertFalse(fixed.isEmpty());
                assertEquals(fixed, batch.fullRequest().corridorInput().orElseThrow().additionalFixedOccurrences());
            }
            assertEquals(2, batch.runs().size(), engine.toString());
            assertSame(captured[0].network(), batch.network());
            assertEquals(captured[0].network().canonicalHash(), batch.network().canonicalHash());
            assertEquals(List.of(new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(1, 3),
                    new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(3, 5)),
                    batch.runs().stream().map(run -> run.request().selectedRange()).toList());
            for (var run : batch.runs()) {
                assertEquals(engine, run.result().inference().engine());
                assertEquals(batch.evidence().canonicalHash(), run.request().evidenceContentHash());
                assertEquals(batch.network().canonicalHash(), run.request().networkContentHash());
                assertEquals(run.result().inference().alternativesTruncated(),
                        run.alternativesTruncated());
                assertEquals(run.result().routes(), run.routes());
                assertFalse(run.routes().isEmpty(), engine + " interval " + run.interval());
                assertEquals(run.result().inference().hypotheses().size(), run.routes().size());
                for (var route : run.routes()) {
                    var boundary = run.interval().startBoundary().kind()
                            == SelectedWayIntervalPartitioner.BoundaryKind.FIXED_ISLAND
                            ? run.interval().startBoundary() : run.interval().endBoundary();
                    var id = new ExistingWayNodeOccurrence(run.request().selectedWayKey(),
                            boundary.nodeKey(), boundary.occurrenceIndex());
                    var node = (org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedNode)
                            batch.network().primitives().get(boundary.nodeKey());
                    assertEquals(batch.evidence().coordinateFrame().toMetric(node.coordinate()),
                            route.existingAssignments().get(id), "fixed island edge must remain exact");
                }
            }
        }
    }

    private static Fixture intervalFixture() {
        DataSet dataSet = new DataSet();
        double[] east = {-19, -14, -8, 0, 8, 14, 19};
        double[] north = {0, 0.2, 0.7, 1.0, 0.5, 0.1, 0};
        java.util.ArrayList<Node> nodes = new java.util.ArrayList<>();
        for (int i = 0; i < east.length; i++) {
            Node node = loadedNode(100 + i, latitude(north[i]), longitude(east[i]));
            nodes.add(node);
            dataSet.addPrimitive(node);
        }
        Way way = new Way();
        way.setNodes(nodes);
        way.setOsmId(110, 1);
        way.setModified(false);
        dataSet.addPrimitive(way);
        return new Fixture(dataSet, new SelectionContext(way, 1, 5,
                nodes.subList(1, 6), Set.of(nodes.get(1), nodes.get(5))));
    }

    private static SelectedWayIntervalPartitioner.Partition intervalPartition(
            LiveBPreviewService.Captured captured) {
        var selected = (org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay)
                captured.network().primitives().get(captured.specification().selectedWayKey());
        var keys = selected.nodeKeys();
        var reason = ManualJunctionEligibility.Reason.AFFECTED_NODE_TAGGED;
        var endpoint1 = new SelectedWayIntervalPartitioner.BoundaryConstraint(
                SelectedWayIntervalPartitioner.BoundaryKind.SELECTED_ENDPOINT, 1, keys.get(1),
                false, false, reason);
        var fixed = new SelectedWayIntervalPartitioner.BoundaryConstraint(
                SelectedWayIntervalPartitioner.BoundaryKind.FIXED_ISLAND, 3, keys.get(3),
                false, false, reason);
        var endpoint5 = new SelectedWayIntervalPartitioner.BoundaryConstraint(
                SelectedWayIntervalPartitioner.BoundaryKind.SELECTED_ENDPOINT, 5, keys.get(5),
                false, false, reason);
        var island = new SelectedWayIntervalPartitioner.FixedIsland(
                new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(3, 3),
                List.of(keys.get(3)), Set.of(keys.get(3)), List.of(reason), fixed, fixed,
                Set.of(), Set.of());
        var left = new SelectedWayIntervalPartitioner.SlideInterval(
                new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(1, 2),
                keys.subList(1, 3), endpoint1, fixed);
        var right = new SelectedWayIntervalPartitioner.SlideInterval(
                new org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange(4, 5),
                keys.subList(4, 6), fixed, endpoint5);
        return new SelectedWayIntervalPartitioner.Partition(captured.specification().selectedWayKey(),
                captured.specification().selectedRange(), List.of(island), List.of(left, right),
                List.of(), Set.of(), captured.network().primitives(),
                captured.network().incomingReferrerWatches(),
                captured.network().datasetIdentity(), captured.network().sourceGeneration());
    }
    @BeforeAll
    static void configureJosm() {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @Test
    void liveParameterIdentityBindsEachModernNumericalPolicyAndPreservesLegacy() {
        for (TrackerMode engine : List.of(TrackerMode.PROBABILISTIC, TrackerMode.LEGACY_THEN_B,
                TrackerMode.CORRIDOR_AWARE, TrackerMode.DIRECTIONAL_IMAGE)) {
            String identity = LiveBPreviewService.parameterIdentity(engine);
            assertTrue(identity.contains("shared-modern-cost-fdlibm53-v1"), engine.name());
            assertTrue(identity.contains("ordered-compensated-java17-v1"), engine.name());
            assertEquals(engine == TrackerMode.PROBABILISTIC || engine == TrackerMode.LEGACY_THEN_B,
                    identity.contains("java17-fdlibm53-v1"), engine.name());
            assertEquals(engine == TrackerMode.PROBABILISTIC || engine == TrackerMode.LEGACY_THEN_B,
                    identity.contains("terminal-path-count-scored-work-v2"), engine.name());
            assertEquals(engine == TrackerMode.PROBABILISTIC || engine == TrackerMode.LEGACY_THEN_B,
                    identity.contains("adjacent-orientation-trapezoid-v1"), engine.name());
        }
        assertEquals("legacy-v02", LiveBPreviewService.parameterIdentity(TrackerMode.LEGACY_V02));
    }

    @Test
    void discoveryFailureClosesNewNormalMetadataAndPreservesCancellationOrPrimaryFailure() throws Exception {
        Fixture fixture = fixture();
        var service = new LiveBPreviewService();
        var config = config(TrackerMode.LEGACY_THEN_B);
        var captured = new LiveBPreviewService.Captured[1];
        var invocation = new LiveBPreviewService.LegacyBInvocation[1];
        int side = 192;
        int[] pixels = new int[side * side];
        for (int y = 0; y < side; y++) {
            double distance = (y - side / 2.0) / 6.0;
            int gray = (int) Math.round(255 * (.02 + .80 * Math.exp(-.5 * distance * distance / (1.2 * 1.2))));
            java.util.Arrays.fill(pixels, y * side, (y + 1) * side, 0xff000000 | gray << 16 | gray << 8 | gray);
        }
        var tinyRaster = new LiveBPreviewService.VisibleRaster(side, side, pixels, -16, -16, 16, 16,
                1, 1, OptionalDouble.of(1), "normal-owner-test", "EPSG:3857");
        SwingUtilities.invokeAndWait(() -> {
            captured[0] = service.capture(fixture.dataSet(), fixture.selection(), tinyRaster, config);
            invocation[0] = LiveBPreviewService.LegacyBInvocation.capture(fixture.selection(), config);
        });
        for (RuntimeException primary : List.of(new java.util.concurrent.CancellationException("synthetic-discovery-cancel"),
                new IllegalStateException("synthetic-discovery-failure"))) {
            var ledger = org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger.production();
            var owner = ledger.rootOwner();
            var chargedAtFailure = new java.util.concurrent.atomic.AtomicLong();
            var scratchObserved = new java.util.concurrent.atomic.AtomicBoolean();
            var paidCallbacks = new java.util.concurrent.atomic.AtomicInteger();
            long expectedRetained = 1024 + 64L * fixture.selection().segmentNodes().size() + 16;
            CancellationProbe failInDiscovery = () -> {
                long paid = ledger.currentBytes();
                if (paid == 0) return false; // Do not inspect stacks or instrument every captured pixel.
                if (paidCallbacks.incrementAndGet() > 16) throw new AssertionError("Expected metadata ownership transition was missed");
                if (paid > expectedRetained) scratchObserved.set(true);
                if (scratchObserved.get() && paid == expectedRetained) {
                    chargedAtFailure.set(paid); // First callback after temporary scratch closes, before discovery allocates.
                    throw primary;
                }
                return false;
            };
            try {
                var method = LiveBPreviewService.class.getDeclaredMethod("computeOwned", LiveBPreviewService.Captured.class,
                        CancellationProbe.class, LiveBPreviewService.LegacyBInvocation.class,
                        org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger.Owner.class,
                        org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBPipeline.Deadline.class);
                method.setAccessible(true);
                var wrapper = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> method.invoke(service,
                        captured[0], failInDiscovery, invocation[0], owner,
                        org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBPipeline.Deadline.production()));
                assertSame(primary, wrapper.getCause());
                assertTrue(chargedAtFailure.get() > 0, "Fail only after source metadata has been adopted and scratch closed");
                assertEquals(0, ledger.currentBytes(), "Discovery failure must close metadata before outer owner cleanup");
                assertFalse(owner.isClosed());
            } finally { owner.close(); }
        }
    }

    @Test
    void actualHybridSourceMetadataRemainsOwnedAfterDiscoveryAndRefinementScratchClose() throws Exception {
        Fixture fixture = fixture();
        var service = new LiveBPreviewService();
        var config = config(TrackerMode.LEGACY_THEN_B);
        var captured = new LiveBPreviewService.Captured[1];
        var invocation = new LiveBPreviewService.LegacyBInvocation[1];
        SwingUtilities.invokeAndWait(() -> {
            captured[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(), config);
            invocation[0] = LiveBPreviewService.LegacyBInvocation.capture(fixture.selection(), config);
        });
        var ledger = org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger.production();
        var owner = ledger.rootOwner();
        try {
            var method = LiveBPreviewService.class.getDeclaredMethod("computeOwned", LiveBPreviewService.Captured.class,
                    CancellationProbe.class, LiveBPreviewService.LegacyBInvocation.class,
                    org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger.Owner.class,
                    org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBPipeline.Deadline.class);
            method.setAccessible(true);
            var computed = (LiveBPreviewService.Computed) method.invoke(service, captured[0], CancellationProbe.NONE,
                    invocation[0], owner,
                    org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBPipeline.Deadline.production());
            var source = computed.legacyB().visibleSource();
            var retained = assertDoesNotThrow(() -> owner.retain(source),
                    "The actual provenance Input must still own incremental metadata after temporary scratch closes");
            assertTrue(retained.bytes() >= 1024 + 64L * source.anchors().size());
            assertTrue(retained.bytes() < org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid
                    .LegacyBProductionRunner.normalPolicyWorkingBytes(source.anchors().size()),
                    "Do not retain the entire planner scratch reservation");
            retained.close();
            owner.close();
            assertEquals(0, ledger.currentBytes(), "Explicit computation owner close must release metadata before test cleanup");
        } finally {
            owner.close();
        }
    }

    @Test
    void actualLiveHybridFreezesEffectiveProtectedNormalPolicyWithoutChangingSource() throws Exception {
        Fixture full = fiveNodeFixture();
        var selected = full.selection().segmentNodes().subList(1, 4);
        var fixture = new Fixture(full.dataSet(), new SelectionContext(full.selection().way(), 1, 3,
                selected, Set.copyOf(selected)));
        var service = new LiveBPreviewService();
        var config = config(TrackerMode.LEGACY_THEN_B);
        var captured = new LiveBPreviewService.Captured[1];
        var invocation = new LiveBPreviewService.LegacyBInvocation[1];
        SwingUtilities.invokeAndWait(() -> {
            captured[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(), config);
            invocation[0] = LiveBPreviewService.LegacyBInvocation.capture(fixture.selection(), config);
        });
        var original = fixture.selection().segmentNodes().stream().map(Node::getCoor).toList();
        var computed = service.compute(captured[0], CancellationProbe.NONE, invocation[0]);
        assertNotNull(computed.legacyB());
        var source = computed.legacyB().visibleSource();
        assertNotNull(source);
        assertEquals(LegacyProfileNormalPolicy.PROTECTED_SECANT3_V1, source.normalPolicy());
        assertEquals(1, computed.legacyB().input().request().selectedRange().firstIndex());
        assertEquals(List.of(0, 1, 2), source.fixedSourceIndices(),
                "Frozen source indices must stay relative to the actual nonzero selection");
        var decoded = org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.LegacySourceCodec.decodeVisible(
                org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.LegacySourceCodec.encode(source));
        assertEquals(source.normalPolicy(), decoded.normalPolicy());
        assertEquals(source.fixedSourceIndices(), decoded.fixedSourceIndices());
        assertEquals("", source.normalPolicyFallbackReason());
        assertEquals(original, fixture.selection().segmentNodes().stream().map(Node::getCoor).toList());
        SwingUtilities.invokeAndWait(() -> service.requireCurrent(fixture.dataSet(), captured[0]));
    }

    @Test
    void liveParameterIdentitySeparatesDirectBFromSequentialHybridAndRefusesHistoricalHybrid() throws Exception {
        String direct = LiveBPreviewService.parameterIdentity(TrackerMode.PROBABILISTIC);
        String hybrid = LiveBPreviewService.parameterIdentity(TrackerMode.LEGACY_THEN_B);
        assertThrows(IllegalArgumentException.class, () -> LiveBPreviewService.parameterIdentity(TrackerMode.HYBRID));
        Fixture fixture = fixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[2];
        SwingUtilities.invokeAndWait(() -> {
            captured[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(),
                    config(TrackerMode.PROBABILISTIC));
            captured[1] = service.capture(fixture.dataSet(), fixture.selection(), raster(),
                    config(TrackerMode.LEGACY_THEN_B));
        });

        assertTrue(direct.contains(EvidenceModelParameters.reliabilityPolicyVersion()));
        assertTrue(direct.contains("DIRECT_LONGITUDINAL_V2"));
        assertTrue(hybrid.contains("legacy-then-b-v2/legacy-protected-secant3-v1/"));
        assertNotEquals(direct, hybrid);
        assertNotEquals(captured[0].parameterHash(), captured[1].parameterHash());
    }

    @Test
    void realProductionBReturnsFinalReadOnlyGeometryAndPreservesDataSet() throws Exception {
        Fixture fixture = fixture();
        List<String> before = state(fixture.dataSet());
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config()));

        var evidence = service.captureEvidence(captured[0], CancellationProbe.NONE);
        var profiles = new ProbabilisticProfileFactory().create(captured[0].sourceMetric(),
                captured[0].sampleStepMeters(), captured[0].searchRadiusMeters(), true,
                evidence, evidence.fields().get("selected-visible-source"));
        assertTrue(profiles.stream().anyMatch(profile -> !profile.modes().isEmpty()),
                "synthetic visible raster must contain localized B evidence");
        LiveBPreviewService.Computed result = service.compute(captured[0], CancellationProbe.NONE);

        assertEquals(TraceBudgets.defaults(), result.request().budgets());
        assertEquals(32, result.request().budgets().maximumRawAlternatives());
        assertEquals(8, result.request().budgets().maximumDistinctAlternatives());
        assertEquals("selected-visible", result.options().sourceTier());
        assertEquals(captured[0].cleanup(), result.options().cleanup());
        assertTrue(result.counters().containsKey("pipeline.inferenceMs"));
        assertTrue(result.counters().containsKey("inference.pairVisits"));
        assertFalse(result.pipeline().routes().isEmpty(),
                "supported visible evidence must produce a final B route");
        var route = result.pipeline().routes().get(0);
        assertEquals(1.0, route.hypothesis().diagnostics().get("commonFinalProcessing"));
        assertEquals(2, route.existingAssignments().size());
        assertTrue(route.pointIds().get(0) instanceof ExistingWayNodeOccurrence);
        assertTrue(route.pointIds().get(route.pointIds().size() - 1)
                instanceof ExistingWayNodeOccurrence);
        assertEquals(before, state(fixture.dataSet()));
        SwingUtilities.invokeAndWait(() -> service.requireCurrent(fixture.dataSet(), captured[0]));
    }

    @Test
    void realProductionAUsesFactualDetachedLocationsAndPreservesDataSet() throws Exception {
        Fixture fixture = fixture();
        List<String> before = state(fixture.dataSet());
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config(TrackerMode.CORRIDOR_AWARE)));

        LiveBPreviewService.Computed result = service.compute(captured[0], CancellationProbe.NONE);

        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput.ExecutionPolicy.R7_OWNED_MEASURED_CORE_COST_V1,
                result.request().corridorInput().orElseThrow().executionPolicy());
        assertEquals("corridor-a-r7-owned-measured-core-cost-v1", result.request().samplerId());
        assertTrue(result.request().corridorInput().orElseThrow().additionalFixedOccurrences().isEmpty());

        assertEquals(TrackerMode.CORRIDOR_AWARE, result.pipeline().inference().engine());
        var locations = result.request().corridorInput().orElseThrow().profileLocations();
        assertEquals(result.request().profileChainage().cumulativeGroundMeters(), locations.stream()
                .map(location -> location.cumulativeGroundDistanceMeters()).toList());
        assertEquals(captured[0].sourceMetric().get(0), locations.get(0).metricPoint());
        assertEquals(captured[0].sourceMetric().get(captured[0].sourceMetric().size() - 1),
                locations.get(locations.size() - 1).metricPoint());
        double sourceLength = captured[0].sourceMetric().get(0).distanceTo(
                captured[0].sourceMetric().get(captured[0].sourceMetric().size() - 1));
        for (int index = 1; index < locations.size() - 1; index++) {
            double fraction = result.request().profileChainage().cumulativeGroundMeters().get(index)
                    / sourceLength;
            MetricPoint start = captured[0].sourceMetric().get(0);
            MetricPoint end = captured[0].sourceMetric().get(captured[0].sourceMetric().size() - 1);
            MetricPoint expected = new MetricPoint(start.xMeters() + fraction * (end.xMeters() - start.xMeters()),
                    start.yMeters() + fraction * (end.yMeters() - start.yMeters()));
            assertEquals(expected.xMeters(), locations.get(index).metricPoint().xMeters(), 1.0e-12);
            assertEquals(expected.yMeters(), locations.get(index).metricPoint().yMeters(), 1.0e-12);
            var expectedGeographic = result.evidence().coordinateFrame().toGeographic(expected);
            assertEquals(expectedGeographic.latitudeDegrees(),
                    locations.get(index).geographicPoint().latitudeDegrees(), 1.0e-12);
            assertEquals(expectedGeographic.longitudeDegrees(),
                    locations.get(index).geographicPoint().longitudeDegrees(), 1.0e-12);
            var expectedRaster = result.evidence().transform().metricToPixelCenter(expected);
            assertEquals(expectedRaster.x(), locations.get(index).rasterPoint().x(), 1.0e-12);
            assertEquals(expectedRaster.y(), locations.get(index).rasterPoint().y(), 1.0e-12);
        }
        assertEquals(result.evidence().resolution().outputRasterPitchMeters(),
                result.request().corridorInput().orElseThrow().lateralStepMeters());
        assertFalse(result.pipeline().routes().isEmpty(),
                "supported visible evidence must produce a final A route");
        var route = result.pipeline().routes().get(0);
        assertEquals(1.0, route.hypothesis().diagnostics().get("commonFinalProcessing"));
        assertEquals(2, route.existingAssignments().size());
        assertTrue(route.pointIds().get(0) instanceof ExistingWayNodeOccurrence);
        assertTrue(route.pointIds().get(route.pointIds().size() - 1)
                instanceof ExistingWayNodeOccurrence);
        assertEquals(before, state(fixture.dataSet()));
        SwingUtilities.invokeAndWait(() -> service.requireCurrent(fixture.dataSet(), captured[0]));
        var assessment = new ModernSingleWayEditPlanAdapter().assess(result, 0);
        assertTrue(assessment.applyAvailable(), assessment.toString());
        var plan = assessment.plan().orElseThrow();
        SwingUtilities.invokeAndWait(() -> {
            var receipt = org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture
                    .captureBound(fixture.dataSet(), captured[0].specification());
            var validator = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.LiveNetworkSnapshotValidator(
                    receipt, plan, () -> plan.before().sourceGeneration());
            var command = new org.openstreetmap.josm.plugins.wayheatmaptracer.util.ApplyAlignmentEditPlanCommand(
                    fixture.dataSet(), plan, validator, "Apply captured A preview");
            assertTrue(command.executeCommand());
            command.undoCommand();
            assertEquals(before, state(fixture.dataSet()));
            fixture.selection().segmentNodes().get(0).setCoor(new LatLon(latitude(1), longitude(-8)));
            assertThrows(IllegalStateException.class, () -> service.requireCurrent(fixture.dataSet(), captured[0]));
            assertThrows(IllegalStateException.class, command::executeCommand);
        });
    }

    @Test
    void corridorPreciseCaptureIdentityDiffersFromHistoricalMoveForBothSources() throws Exception {
        Fixture fixture = fixture();
        LiveBPreviewService service = new LiveBPreviewService();
        var visible = config(TrackerMode.CORRIDOR_AWARE);
        var managed = managedConfig();
        var visibleMove = new AlignmentConfig(visible.heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES), visible.cleanup());
        var managedMove = new AlignmentConfig(managed.heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES), managed.cleanup());
        LiveBPreviewService.Captured[] v = new LiveBPreviewService.Captured[2];
        LiveBPreviewService.ManagedCaptureSeed[] m = new LiveBPreviewService.ManagedCaptureSeed[2];
        SwingUtilities.invokeAndWait(() -> {
            v[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(), visible);
            v[1] = service.capture(fixture.dataSet(), fixture.selection(), raster(), visibleMove);
            m[0] = service.captureManagedSeed(fixture.dataSet(), fixture.selection(), managed, "synthetic");
            m[1] = service.captureManagedSeed(fixture.dataSet(), fixture.selection(), managedMove, "synthetic");
        });
        assertNotEquals(v[0].parameterHash(), v[1].parameterHash());
        assertNotEquals(m[0].parameterHash(), m[1].parameterHash());
        assertEquals("ee1cad009b68bcd5c1071244c474415cd85a5de082508f3f6c3f21de797a66fc",v[1].parameterHash());
        assertEquals("dd53a96a60a638c51b3c256d87d6e615a2d9699d93be7a89790c6681835cf936",m[1].parameterHash());
        assertEquals(independentHash("corridor-a-r7-owned-measured-core-cost-v1", v[1].parameterHash()), v[0].parameterHash());
        assertEquals(independentHash("corridor-a-r7-owned-measured-core-cost-v1", m[1].parameterHash()), m[0].parameterHash());
        assertOldCaptureIdentities(service,v[0],v[1].parameterHash(),m[1].parameterHash(),
            "ad19cdf50d385cb176ab983e226372a08046dbfbaadb639be9cbbca41a07e53b",
            "7fbc3d7384235337884c4d26f1ea90826a18fbb0a1323d1cff70d7faef928d4e");
    }

    @Test
    void aLongOrdinaryVisibleMovePassesTheOldPairAdmissionFailure() throws Exception {
        var fixture = fixture();
        int width = 9360, height = 144;
        var pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            double distance = ((y - 65.5) / 6) / .8;
            int gray = (int)Math.round(255 * (.02 + .8 * Math.exp(-.5 * distance * distance)));
            java.util.Arrays.fill(pixels, y * width, (y + 1) * width, 0xff000000 | gray << 16 | gray << 8 | gray);
        }
        var raster = new LiveBPreviewService.VisibleRaster(width, height, pixels, -780, -12, 780, 12,
            1, 1, OptionalDouble.of(1), "long-public-visible-move", "EPSG:3857");
        var base = withVisibleCrossSection(config(TrackerMode.CORRIDOR_AWARE), 3, 1);
        var move = new AlignmentConfig(base.heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES),
            base.cleanup());
        var historical = new LiveBPreviewService();
        var current = LiveBPreviewService.current();
        var captured = new LiveBPreviewService.Captured[2];
        SwingUtilities.invokeAndWait(() -> {
            var endpoints = fixture.selection().segmentNodes();
            endpoints.get(0).setCoor(new LatLon(0, longitude(-700)));
            endpoints.get(1).setCoor(new LatLon(0, longitude(700)));
            endpoints.forEach(node -> node.setModified(false));
            captured[0] = historical.capture(fixture.dataSet(), fixture.selection(), raster, move);
            captured[1] = current.capture(fixture.dataSet(), fixture.selection(), raster, move);
        });
        assertEquals(captured[0].network(), captured[1].network());
        assertEquals(captured[0].sourceMetric(), captured[1].sourceMetric());
        var before = state(fixture.dataSet());
        var old = historical.compute(captured[0], CancellationProbe.NONE);
        var attempted = current.compute(captured[1], CancellationProbe.NONE);
        assertEquals(old.request().profileChainage(), attempted.request().profileChainage());
        assertTrue(attempted.request().profileChainage().cumulativeGroundMeters().size() > 866);
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesisSet.Status.RESOURCE_LIMIT,
            old.pipeline().inference().status());
        assertFalse(attempted.pipeline().inference().hypotheses().isEmpty(), attempted.pipeline().inference().explanation());
        assertFalse(attempted.pipeline().routes().isEmpty());
        var receipt = attempted.corridorReceipt().orElseThrow();
        assertTrue(receipt.totals().pairVisits() < receipt.totals().attemptedTransitions());
        assertTrue(receipt.totals().pairVisits() <= TraceBudgets.defaults().maximumPairVisits());
        assertTrue(receipt.totals().attemptedTransitions() <= TraceBudgets.defaults().maximumTransitions());
        assertEquals(before, state(fixture.dataSet()));
    }

    @Test
    void currentAUsesVersionedWorkPoliciesAndFrozenServiceRetainsItsIdentities() throws Exception {
        var fixture = fixture();
        var historical = new LiveBPreviewService();
        var current = LiveBPreviewService.current();
        var visible = config(TrackerMode.CORRIDOR_AWARE);
        var managed = managedConfig();
        for (var mode : AlignmentMode.values()) {
            boolean move = mode == AlignmentMode.MOVE_EXISTING_NODES;
            String liveId = move ? "corridor-a-r8-direct-move-split-work-v1"
                : "corridor-a-r8-owned-measured-core-retained-rows-v1";
            String oldVisibleBase = "ee1cad009b68bcd5c1071244c474415cd85a5de082508f3f6c3f21de797a66fc";
            String oldManagedBase = "dd53a96a60a638c51b3c256d87d6e615a2d9699d93be7a89790c6681835cf936";
            var visibleMode = new AlignmentConfig(visible.heatmap().withAlignmentMode(mode), visible.cleanup());
            var managedMode = new AlignmentConfig(managed.heatmap().withAlignmentMode(mode), managed.cleanup());
            LiveBPreviewService.Captured[] captures = new LiveBPreviewService.Captured[2];
            LiveBPreviewService.ManagedCaptureSeed[] seeds = new LiveBPreviewService.ManagedCaptureSeed[2];
            SwingUtilities.invokeAndWait(() -> {
                captures[0] = historical.capture(fixture.dataSet(), fixture.selection(), raster(), visibleMode);
                captures[1] = current.capture(fixture.dataSet(), fixture.selection(), raster(), visibleMode);
                seeds[0] = historical.captureManagedSeed(fixture.dataSet(), fixture.selection(), managedMode, "synthetic");
                seeds[1] = current.captureManagedSeed(fixture.dataSet(), fixture.selection(), managedMode, "synthetic");
            });
            assertEquals(move ? oldVisibleBase : independentHash("corridor-a-r7-owned-measured-core-cost-v1", oldVisibleBase),
                captures[0].parameterHash());
            assertEquals(move ? oldManagedBase : independentHash("corridor-a-r7-owned-measured-core-cost-v1", oldManagedBase),
                seeds[0].parameterHash());
            assertEquals(independentHash(liveId, oldVisibleBase), captures[1].parameterHash());
            assertEquals(independentHash(liveId, oldManagedBase), seeds[1].parameterHash());

            var before = historical.compute(captures[0], CancellationProbe.NONE);
            var after = current.compute(captures[1], CancellationProbe.NONE);
            assertEquals(liveId, after.request().samplerId());
            assertEquals(before.pipeline().inference(), after.pipeline().inference());
            assertFalse(after.pipeline().routes().isEmpty());
            assertEquals(before.pipeline().routes().size(), after.pipeline().routes().size());
            for (int i = 0; i < after.pipeline().routes().size(); i++) {
                var oldRoute = before.pipeline().routes().get(i);
                var newRoute = after.pipeline().routes().get(i);
                assertEquals(oldRoute.hypothesis(), newRoute.hypothesis());
                assertEquals(oldRoute.existingAssignments(), newRoute.existingAssignments());
                assertEquals(oldRoute.quality(), newRoute.quality());
            }
            var work = after.corridorReceipt().orElseThrow().sampling().orElseThrow();
            assertEquals(work.originalAnchorCount(), work.temporaryAnchorCount());
            assertEquals(work.sampledProfileCount(), work.retainedProfileCount());
            var otherMode = move ? AlignmentMode.PRECISE_SHAPE : AlignmentMode.MOVE_EXISTING_NODES;
            assertThrows(IllegalArgumentException.class, () -> frozenRequest(
                identityCopy(captures[1], captures[1].parameterHash(), otherMode, TrackerMode.CORRIDOR_AWARE), after.evidence()));
            assertThrows(IllegalArgumentException.class, () -> frozenRequest(
                identityCopy(captures[1], seeds[1].parameterHash(), mode, TrackerMode.CORRIDOR_AWARE), after.evidence()));
        }
    }

    @Test
    void normalBCapturePinsDispatchIntentAndRetainsCompoundCaptureHashes() throws Exception {
        Fixture fixture = fixture();
        LiveBPreviewService historical = new LiveBPreviewService();
        LiveBPreviewService current = LiveBPreviewService.current();
        for (TrackerMode engine : List.of(TrackerMode.PROBABILISTIC, TrackerMode.LEGACY_THEN_B)) {
            for (AlignmentMode mode : List.of(AlignmentMode.PRECISE_SHAPE, AlignmentMode.MOVE_EXISTING_NODES)) {
                var base = config(engine);
                var visibleConfig = new AlignmentConfig(base.heatmap().withAlignmentMode(mode), base.cleanup());
                var managedBase = managedConfig();
                var managedConfig = new AlignmentConfig(managedBase.heatmap().withTrackerMode(engine)
                        .withAlignmentMode(mode), managedBase.cleanup());
                var visible = new LiveBPreviewService.Captured[2];
                var managed = new LiveBPreviewService.ManagedCaptureSeed[2];
                SwingUtilities.invokeAndWait(() -> {
                    visible[0] = historical.capture(fixture.dataSet(), fixture.selection(), raster(), visibleConfig);
                    managed[0] = historical.captureManagedSeed(fixture.dataSet(), fixture.selection(),
                            managedConfig, "synthetic-released-b-source");
                    visible[1] = current.capture(fixture.dataSet(), fixture.selection(), raster(), visibleConfig);
                    managed[1] = current.captureManagedSeed(fixture.dataSet(), fixture.selection(),
                            managedConfig, "synthetic-released-b-source");
                });
                String name = engine.name().toLowerCase(java.util.Locale.ROOT);
                String identity = LiveBPreviewService.parameterIdentity(engine);
                String visibleHistorical = independentHash("live-" + name + "-v2", identity);
                String managedHistorical = independentHash("managed-live-" + name + "-v2", identity);
                assertEquals(visibleHistorical, visible[0].parameterHash());
                assertEquals(managedHistorical, managed[0].parameterHash());
                assertFalse(LiveBPreviewService.usesCurrentB(visible[0]));
                assertEquals(engine == TrackerMode.PROBABILISTIC, LiveBPreviewService.usesCurrentB(visible[1]));
                if (engine == TrackerMode.PROBABILISTIC) {
                    assertEquals(independentHash("engine-b-source-cohort-dispatch-v1", visibleHistorical),
                        visible[1].parameterHash());
                    assertEquals(independentHash("engine-b-source-cohort-dispatch-v1", managedHistorical),
                        managed[1].parameterHash());
                } else {
                    assertEquals(visibleHistorical, visible[1].parameterHash());
                    assertEquals(managedHistorical, managed[1].parameterHash());
                }
            }
        }
    }

    @Test
    void managedCorridorPreciseExecutesCapturedPolicy() throws Exception {
        Fixture fixture = fixture();
        LiveBPreviewService service = new LiveBPreviewService();
        AlignmentConfig config = managedConfig();
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), config, "managed-a-policy"));
        byte[] tile = colorRoutePng();
        TileDecoderClassifier decoder = new TileDecoderClassifier();
        try (TileFetchCoordinator coordinator = new TileFetchCoordinator((request, credentials) ->
                new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png", tile,
                        null, Duration.ZERO, ""), new ManagedTileCache(managedTileCache, decoder),
                decoder, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(new ManagedTileGeneration(config.heatmap().cacheBuster()));
            var sources = new ManagedModernPreviewSource(coordinator).acquireSources(
                    seed[0].sourceGeographic(), config.heatmap(), seed[0].sourceIdentity(),
                    CredentialSnapshot.fromConfig(null), CancellationProbe.NONE);
            var captured=service.attachManagedSources(seed[0], sources, coordinator);
            assertOldCaptureIdentities(service,captured,
                "dd53a96a60a638c51b3c256d87d6e615a2d9699d93be7a89790c6681835cf936",
                "ee1cad009b68bcd5c1071244c474415cd85a5de082508f3f6c3f21de797a66fc",
                "7fbc3d7384235337884c4d26f1ea90826a18fbb0a1323d1cff70d7faef928d4e",
                "ad19cdf50d385cb176ab983e226372a08046dbfbaadb639be9cbbca41a07e53b");
            var computed = service.compute(captured, CancellationProbe.NONE);
            assertEquals(seed[0].parameterHash(), computed.request().parameterHash());
            assertEquals("corridor-a-r7-owned-measured-core-cost-v1", computed.request().samplerId());
            assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput.ExecutionPolicy.R7_OWNED_MEASURED_CORE_COST_V1,
                    computed.request().corridorInput().orElseThrow().executionPolicy());
            assertTrue(computed.request().corridorInput().orElseThrow().additionalFixedOccurrences().isEmpty());
        }
    }

    @Test
    void liveCapturedAnalyticParabolaAdmitsShortenedNativeCandidate() throws Exception {
        DataSet dataSet = new DataSet();
        var nodes = new java.util.ArrayList<Node>();
        for (int j = -10; j <= 10; j++) {
            double u = 1.5 * j;
            Node node = loadedNode(5000 + j + 10, latitude(-9.7 + u * u / 17.0), longitude(u));
            nodes.add(node);
            dataSet.addPrimitive(node);
        }
        Way way = new Way();
        way.setNodes(nodes);
        way.setOsmId(5100, 1);
        way.setModified(false);
        dataSet.addPrimitive(way);
        var selection = new SelectionContext(way, 0, 20, nodes, Set.of(nodes.get(0), nodes.get(20)));
        var base = config(TrackerMode.CORRIDOR_AWARE).heatmap();
        var settings = new ManagedHeatmapConfig(base.keyPairId(), base.policy(), base.signature(), base.sessionToken(),
                base.activity(), base.color(), base.manualLayerName(), base.layerRegex(), base.alignmentMode(), base.trackerMode(),
                base.verbose(), base.debug(), base.multiColorDetection(), base.aggregateAllColorSchemes(),
                base.showAggregateIntensityLayer(), base.candidateRatingEnabled(), base.parallelWayAwareness(),
                base.allowUndownloadedAlignment(), base.adjustJunctionNodes(), base.simplifyEnabled(), 16, 1,
                base.simplifyTolerancePx(), base.inferenceMode(), base.inferenceZoom(), base.validationZoom(),
                base.searchHalfWidthMeters(), base.sampleStepMeters(), IntensitySamplingMode.COLOR_MAPPING, base.cacheBuster());
        var config = new AlignmentConfig(settings, GeometryCleanupConfig.disabled().withMode(
                org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupMode.CONSTRAINED_SMOOTH_AND_REDUCE));
        var service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(dataSet, selection, rasterAt(300), config));
        var computed = service.compute(captured[0], CancellationProbe.NONE);
        var receipt = computed.corridorReceipt().orElseThrow();
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupMode.CONSTRAINED_SMOOTH_AND_REDUCE,
                computed.options().cleanup().mode());
        assertTrue(receipt.tracks().values().stream().anyMatch(t -> t.admissionStatus().equals("ADMITTED")),
                () -> "actual capture admission: " + receipt.tracks());
        assertFalse(receipt.candidates().isEmpty());
        assertEquals(receipt.totals().unaryEvaluations(), computed.pipeline().inference().evaluatedStates());
        assertTrue(receipt.totals().bridgeUnaryEvaluations() > 0);
        int routeIndex = -1;
        for (int i = 0; i < computed.pipeline().routes().size(); i++) {
            var route = computed.pipeline().routes().get(i);
            var provenance = receipt.candidates().get(route.rawHypothesis().id());
            if (provenance == null) continue;
            assertEquals(provenance.mapping().workingCount(), route.rawHypothesis().points().size());
            assertTrue(provenance.mapping().workingCount() < provenance.mapping().originalCount());
            assertEquals(route.rawHypothesis().points().size(), route.rawHypothesis().support().size());
            assertTrue(provenance.cleanupUnavailable());
            assertEquals(route.pointIds().size(), route.assignments().size());
            assertEquals(route.pointIds().size(), route.sourceOwnership().size());
            assertThrows(UnsupportedOperationException.class,
                    () -> route.assignments().put(route.pointIds().get(0), route.hypothesis().points().get(0)));
            for (int j = 0; j < route.pointIds().size(); j++)
                assertEquals(route.hypothesis().points().get(j), route.assignments().get(route.pointIds().get(j)));
            var rawPoints = route.rawHypothesis().points();
            assertTrue(route.hypothesis().points().containsAll(rawPoints.subList(1, rawPoints.size() - 1)));
            assertEquals(captured[0].sourceMetric().get(0), route.hypothesis().points().get(0));
            assertEquals(captured[0].sourceMetric().get(20),
                    route.hypothesis().points().get(route.hypothesis().points().size() - 1));
            if (new ModernSingleWayEditPlanAdapter().assess(computed, i).applyAvailable()) {
                assertFalse(route.quality().findings().stream().anyMatch(finding ->
                        finding.severity() == FinalGeometryEvaluator.Severity.HARD_BLOCK));
                routeIndex = i;
                break;
            }
        }
        assertTrue(routeIndex >= 0, "an admitted shortened route must have native Apply authority");
        var plan = new ModernSingleWayEditPlanAdapter().assess(computed, routeIndex).plan().orElseThrow();
        var before = state(dataSet);
        SwingUtilities.invokeAndWait(() -> {
            service.requireCurrent(dataSet, captured[0]);
            var bound = org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture
                    .captureBound(dataSet, captured[0].specification());
            var validator = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.LiveNetworkSnapshotValidator(
                    bound, plan, () -> plan.before().sourceGeneration());
            var command = new org.openstreetmap.josm.plugins.wayheatmaptracer.util.ApplyAlignmentEditPlanCommand(
                    dataSet, plan, validator, "Apply admitted A preview");
            assertTrue(command.executeCommand());
            var after = state(dataSet);
            assertNotEquals(before, after, "the admitted preview must actually change the dataset");
            command.undoCommand();
            assertEquals(before, state(dataSet));
            assertTrue(command.executeCommand(), "Redo must replay the same immutable A plan");
            assertEquals(after, state(dataSet),
                    "Redo must restore exact geometry, primitive identities, membership and flags");
            command.undoCommand();
            assertEquals(before, state(dataSet), "a second Undo must restore the original dataset");
        });
        var frozen = new FrozenReplayInput(computed.request(), computed.evidence(), captured[0].network(), computed.options());
        var bundle = Format15ProductionBundleFactory.createLive("live-a-admitted", frozen, computed.pipeline(),
                "preview", "synthetic", routeIndex, plan, false, false);
        bundle = Format15ProductionBundleFactory.withCurrentNumericalPolicy(bundle, frozen,
                computed.request().engine(), List.of(computed.pipeline().inference()));
        bundle = CorridorExecutionArtifacts.attach(bundle, frozen, computed.pipeline().inference(), receipt);
        Path path = java.nio.file.Files.createTempFile("live-a-admitted-", ".zip");
        try {
            Format15BundleWriter.write(bundle, path);
            var archive = Format15ArchiveReader.read(path);
            assertTrue(archive.artifact("corridor-execution.csv").isPresent());
            var decoded = FrozenReplayCodec.decode(archive.artifact("frozen-input.bin").orElseThrow().bytes());
            assertEquals(computed.request(), decoded.request());
            var scalar = Format15ReplayRunner.replay(archive,
                    org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.ReplayLevel.SCALAR_INFERENCE,
                    frozen.canonicalHash(), computed.request().parameterHash());
            var replay = Format15ReplayRunner.replay(archive,
                    org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.ReplayLevel.FINAL_GEOMETRY,
                    frozen.canonicalHash(), computed.request().parameterHash());
            assertEquals(ScalarReplayFingerprint.sha256(computed.pipeline().inference()),
                    ScalarReplayFingerprint.sha256(scalar.inference()));
            org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.LiveAReplayAssertions
                    .assertFinalMatches(computed.pipeline(), replay);
        } finally {
            java.nio.file.Files.deleteIfExists(path);
        }
    }

    @Test
    void ordinaryCorridorCaptureRoutesFrozenOriginalIslandOccurrences() throws Exception {
        DataSet dataSet = new DataSet();
        var nodes = new java.util.ArrayList<Node>();
        for (int i = 0; i <= 30; i++) {
            Node node = loadedNode(3000 + i, latitude(0), longitude((i - 15) * 10.0));
            nodes.add(node);
            dataSet.addPrimitive(node);
        }
        for (int i : List.of(4, 12, 18, 26)) nodes.get(i).put("note", "fixed island boundary");
        Way selected = new Way();
        selected.setNodes(nodes);
        selected.setOsmId(3100, 1);
        selected.setModified(false);
        dataSet.addPrimitive(selected);
        for (int i : List.of(8, 22)) {
            Node north = loadedNode(3200 + i, latitude(40), longitude((i - 15) * 10.0));
            Node south = loadedNode(3300 + i, latitude(-40), longitude((i - 15) * 10.0));
            dataSet.addPrimitive(north);
            dataSet.addPrimitive(south);
            Way crossing = new Way();
            crossing.setNodes(List.of(south, nodes.get(i), north));
            crossing.setOsmId(3400 + i, 1);
            crossing.setModified(false);
            dataSet.addPrimitive(crossing);
        }
        SelectionContext selection = new SelectionContext(selected, 1, 29, nodes.subList(1, 30),
                Set.of(nodes.get(1), nodes.get(29)));
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(dataSet, selection,
                wideFlatRaster(), config(TrackerMode.CORRIDOR_AWARE)));
        var computed = service.compute(captured[0], CancellationProbe.NONE);
        assertTrue(computed.partitioned());
        var batch = computed.intervalBatch();
        var fixed = new java.util.TreeSet<Integer>();
        for (var island : batch.partition().fixedIslands())
            for (int i = island.range().firstIndex(); i <= island.range().lastIndex(); i++) fixed.add(i);
        assertFalse(fixed.isEmpty());
        assertEquals(fixed, batch.fullRequest().corridorInput().orElseThrow().additionalFixedOccurrences());
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput.ExecutionPolicy.R7_OWNED_MEASURED_CORE_COST_V1,
            batch.fullRequest().corridorInput().orElseThrow().executionPolicy());
        for (var run : batch.runs()) {
            var input = run.request().corridorInput().orElseThrow();
            assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.model.CorridorTraceInput.ExecutionPolicy.R7_OWNED_MEASURED_CORE_COST_V1, input.executionPolicy());
            var expected = new java.util.TreeSet<Integer>();
            for (int i : fixed) if (i >= run.request().selectedRange().firstIndex()
                    && i <= run.request().selectedRange().lastIndex()) expected.add(i);
            assertEquals(expected, input.additionalFixedOccurrences());
        }
        var assessment = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.FixedIntervalEditPlanComposer()
                .compose(batch, java.util.Map.of());
        var frozen = new FrozenReplayInput(batch.fullRequest(), batch.evidence(), batch.network(), batch.options());
        var bundle = Format15ProductionBundleFactory.createLiveIntervals("live-a-interval", batch, assessment,
                java.util.Map.of(), Format15ProductionBundleFactory.VisibleLayerSourceReceipt.unavailable(),
                Format15ProductionBundleFactory.IntervalArtifactStatus.PRODUCED, null, null);
        bundle = Format15ProductionBundleFactory.withCurrentNumericalPolicy(bundle, frozen,
                batch.fullRequest().engine(), batch.runs().stream().map(run -> run.result().inference()).toList());
        bundle = CorridorExecutionArtifacts.attachIntervals(bundle, batch);
        Path archivePath = java.nio.file.Files.createTempFile("live-a-interval-", ".zip");
        try {
            Format15BundleWriter.write(bundle, archivePath);
            var archive = Format15ArchiveReader.read(archivePath);
            assertTrue(archive.artifact("corridor-execution.csv").isPresent());
            var replay = Format15ReplayRunner.replayIntervals(archive, archive.sourceIdentityHash(), archive.parameterHash());
            assertEquals(batch.runs().stream().map(run -> run.request()).toList(),
                    replay.batch().runs().stream().map(run -> run.request()).toList());
            assertEquals(batch.fullRequest(), replay.batch().fullRequest());
            assertEquals(assessment.applyAvailable(), replay.assessment().applyAvailable());
        } finally {
            java.nio.file.Files.deleteIfExists(archivePath);
        }
    }

    @Test
    void historicalHybridIsRefusedBeforeCapturingVisibleSource() throws Exception {
        Fixture fixture = fixture();
        List<String> before = state(fixture.dataSet());
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> assertThrows(IllegalArgumentException.class,
                () -> captured[0] = service.capture(fixture.dataSet(),
                        fixture.selection(), raster(), config(TrackerMode.HYBRID))));
        assertNull(captured[0]);
        assertEquals(before, state(fixture.dataSet()));
    }

    @Test
    void realProductionDirectionalImageReturnsReadOnlyRouteFromVisibleFrame() throws Exception {
        Fixture fixture = fixture();
        List<String> before = state(fixture.dataSet());
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config(TrackerMode.DIRECTIONAL_IMAGE), true));

        LiveBPreviewService.Computed result = service.compute(captured[0], CancellationProbe.NONE);

        assertEquals(TrackerMode.DIRECTIONAL_IMAGE, result.request().engine());
        assertEquals(TraceBudgets.defaults(), result.request().budgets());
        assertEquals(TrackerMode.DIRECTIONAL_IMAGE, result.pipeline().inference().engine());
        assertFalse(result.pipeline().routes().isEmpty(),
                "supported visible evidence must produce a final Image route");
        assertEquals(before, state(fixture.dataSet()));
    }

    @Test
    void publicationRejectsChangedSourceProjectionAndNewRelevantReferrer() throws Exception {
        Fixture fixture = fixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config()));

        SwingUtilities.invokeAndWait(() -> {
            assertThrows(IllegalStateException.class, () -> service.requireCurrent(
                    fixture.dataSet(), captured[0], "different-layer", "EPSG:3857"));
            assertThrows(IllegalStateException.class, () -> service.requireCurrent(
                    fixture.dataSet(), captured[0], "visible-test", "EPSG:4326"));
            Node outside = loadedNode(3, 0.0, longitude(12));
            Way referrer = new Way();
            referrer.setNodes(List.of(fixture.selection().segmentNodes().get(1), outside));
            referrer.setOsmId(11, 1);
            fixture.dataSet().addPrimitive(outside);
            fixture.dataSet().addPrimitive(referrer);
            assertThrows(RuntimeException.class,
                    () -> service.requireCurrent(fixture.dataSet(), captured[0]));
        });
    }

    @Test
    void visibleSourceFreshnessRejectsChangedEvidencePixels() throws Exception {
        Fixture fixture = fixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config()));

        LiveBPreviewService.VisibleRaster changed = rasterWithChangedEvidence();
        SwingUtilities.invokeAndWait(() -> {
            assertDoesNotThrow(() -> service.requireCurrent(fixture.dataSet(), captured[0], raster()));
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> service.requireCurrent(fixture.dataSet(), captured[0], changed));
            assertTrue(failure.getMessage().contains("evidence"));
        });
    }

    @Test
    void managedCandidateSwitchRejectsProjectionChangedAfterCapture() throws Exception {
        Fixture fixture = fixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), managedConfig(), "managed-test"));
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        LiveBPreviewService.Captured captured = service.attachManagedRaster(seed[0],
                new ManagedModernPreviewSource.Raster(image,
                        new boolean[] {true, true, true, true},
                        SupportedInputRasterTransform.webMercator(15, 0.0, 0.0, 2.0),
                        "hot", 15, "managed-test",
                        new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(0L)));

        assertEquals("EPSG:3857", captured.projectionCode());
        try {
            SwingUtilities.invokeAndWait(() -> {
                ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:4326"));
                IllegalStateException failure = assertThrows(IllegalStateException.class,
                        () -> service.requireCurrent(fixture.dataSet(), captured));
                assertTrue(failure.getMessage().contains("projection"));
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> ProjectionRegistry.setProjection(
                    Projections.getProjectionByCode("EPSG:3857")));
        }
    }

    @Test
    void visibleCaptureMakesOrdinaryInteriorIdentitiesMovable() throws Exception {
        Fixture fixture = fiveNodeFixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];

        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config()));

        assertOrdinaryInteriorAuthority(captured[0].network().closure(), fixture.selection());
    }

    @Test
    void managedCaptureUsesTheSameOrdinaryInteriorAuthority() throws Exception {
        Fixture fixture = fiveNodeFixture();
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.ManagedCaptureSeed[] captured = new LiveBPreviewService.ManagedCaptureSeed[1];

        SwingUtilities.invokeAndWait(() -> captured[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), managedConfig(), "managed-authority-test"));

        assertOrdinaryInteriorAuthority(captured[0].network().closure(), fixture.selection());
    }

    @Test
    void partialLegacyBoundariesStayFixedInManagedAndVisibleCapture() throws Exception {
        Fixture full = fiveNodeFixture();
        List<Node> selectedNodes = full.selection().way().getNodes().subList(1, 4);
        SelectionContext selection = new SelectionContext(full.selection().way(), 1, 3,
                selectedNodes, Set.of(selectedNodes.get(0), selectedNodes.get(2)));
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] visible = new LiveBPreviewService.Captured[1];
        LiveBPreviewService.ManagedCaptureSeed[] managed =
                new LiveBPreviewService.ManagedCaptureSeed[1];

        SwingUtilities.invokeAndWait(() -> {
            visible[0] = service.capture(full.dataSet(), selection, raster(), config(), true,
                    permissions);
            managed[0] = service.captureManagedSeed(full.dataSet(), selection, managedConfig(),
                    "managed-partial-legacy-boundaries", permissions);
        });

        Set<PrimitiveKey> boundaries = Set.of(
                PrimitiveKey.existing(PrimitiveKey.Type.NODE, selectedNodes.get(0).getUniqueId()),
                PrimitiveKey.existing(PrimitiveKey.Type.NODE, selectedNodes.get(2).getUniqueId()));
        PrimitiveKey interior = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                selectedNodes.get(1).getUniqueId());
        for (var closure : List.of(visible[0].network().closure(),
                managed[0].network().closure())) {
            assertTrue(closure.protectedExistingNodeKeys().containsAll(boundaries));
            assertTrue(java.util.Collections.disjoint(closure.movableExistingNodeKeys(), boundaries));
            assertTrue(closure.movableExistingNodeKeys().contains(interior));
        }
    }

    @Test
    void fullWayEndpointOptInStillWorksForPartialLegacySelection() throws Exception {
        Fixture full = fiveNodeFixture();
        List<Node> selectedNodes = full.selection().way().getNodes().subList(0, 3);
        SelectionContext selection = new SelectionContext(full.selection().way(), 0, 2,
                selectedNodes, Set.of(selectedNodes.get(0), selectedNodes.get(2)));
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                full.dataSet(), selection, raster(), config(), true, permissions));

        PrimitiveKey actualEndpoint = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                selectedNodes.get(0).getUniqueId());
        PrimitiveKey partialBoundary = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                selectedNodes.get(2).getUniqueId());
        assertTrue(captured[0].network().closure().movableExistingNodeKeys().contains(actualEndpoint));
        assertTrue(captured[0].network().closure().protectedExistingNodeKeys().contains(partialBoundary));
        assertFalse(captured[0].network().closure().movableExistingNodeKeys().contains(partialBoundary));
    }

    @Test
    void partialLegacyTaggedSharedAndRelationBoundariesStayFixedInBothCaptures() throws Exception {
        Fixture full = fiveNodeFixture();
        List<Node> wayNodes = full.selection().way().getNodes();
        List<Node> selectedNodes = wayNodes.subList(1, 4);
        Node taggedBoundary = selectedNodes.get(0);
        Node relatedBoundary = selectedNodes.get(2);
        taggedBoundary.put("barrier", "gate");
        Node branch = loadedNode(310, latitude(0.00001), longitude(5.0));
        full.dataSet().addPrimitive(branch);
        Way shared = new Way();
        shared.setNodes(List.of(relatedBoundary, branch));
        shared.setOsmId(311, 1);
        shared.put("highway", "path");
        shared.setModified(false);
        full.dataSet().addPrimitive(shared);
        Relation relation = new Relation();
        relation.setOsmId(312, 1);
        relation.setModified(false);
        relation.setMembers(List.of(new RelationMember("via", relatedBoundary)));
        full.dataSet().addPrimitive(relation);
        SelectionContext selection = new SelectionContext(full.selection().way(), 1, 3,
                selectedNodes, Set.of(taggedBoundary, relatedBoundary));
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] visible = new LiveBPreviewService.Captured[1];
        LiveBPreviewService.ManagedCaptureSeed[] managed =
                new LiveBPreviewService.ManagedCaptureSeed[1];

        SwingUtilities.invokeAndWait(() -> {
            visible[0] = service.capture(full.dataSet(), selection, raster(), config(), true,
                    permissions);
            managed[0] = service.captureManagedSeed(full.dataSet(), selection, managedConfig(),
                    "managed-partial-protected-boundaries", permissions);
        });

        Set<PrimitiveKey> boundaries = Set.of(
                PrimitiveKey.existing(PrimitiveKey.Type.NODE, taggedBoundary.getUniqueId()),
                PrimitiveKey.existing(PrimitiveKey.Type.NODE, relatedBoundary.getUniqueId()));
        PrimitiveKey sharedKey = PrimitiveKey.existing(PrimitiveKey.Type.WAY, shared.getUniqueId());
        PrimitiveKey relationKey = PrimitiveKey.existing(PrimitiveKey.Type.RELATION,
                relation.getUniqueId());
        PrimitiveKey relatedBoundaryKey = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                relatedBoundary.getUniqueId());
        for (var network : List.of(visible[0].network(), managed[0].network())) {
            assertTrue(network.closure().protectedExistingNodeKeys().containsAll(boundaries));
            assertTrue(java.util.Collections.disjoint(network.closure().movableExistingNodeKeys(),
                    boundaries));
            assertTrue(network.primitives().containsKey(sharedKey),
                    "fixed shared boundary must retain its collision context");
            assertTrue(network.incomingReferrerWatches().get(relatedBoundaryKey).contains(relationKey),
                    "fixed relation boundary must retain its relation referrer watch");
        }
    }

    @Test
    void sharedPartialBoundaryRetainsOrdinaryInteriorMovementAuthority() throws Exception {
        Fixture full = fiveNodeFixture();
        List<Node> selectedNodes = full.selection().way().getNodes().subList(1, 4);
        Node boundary = selectedNodes.get(0);
        Node branch = loadedNode(325, boundary.lat() + 0.00001, boundary.lon());
        full.dataSet().addPrimitive(branch);
        Way receiver = new Way();
        receiver.setNodes(List.of(boundary, branch));
        receiver.setOsmId(326, 1);
        receiver.put("highway", "path");
        receiver.setModified(false);
        full.dataSet().addPrimitive(receiver);
        SelectionContext selection = new SelectionContext(full.selection().way(), 1, 3,
                selectedNodes, Set.of(selectedNodes.get(0), selectedNodes.get(2)));
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] visible = new LiveBPreviewService.Captured[1];
        LiveBPreviewService.ManagedCaptureSeed[] managed =
                new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> {
            visible[0] = service.capture(full.dataSet(), selection, raster(), config(), true,
                    permissions);
            managed[0] = service.captureManagedSeed(full.dataSet(), selection, managedConfig(),
                    "managed-partial-shared-boundary", permissions);
        });

        PrimitiveKey boundaryKey = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                boundary.getUniqueId());
        PrimitiveKey ordinaryInterior = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                selectedNodes.get(1).getUniqueId());
        PrimitiveKey receiverKey = PrimitiveKey.existing(PrimitiveKey.Type.WAY,
                receiver.getUniqueId());
        for (var network : List.of(visible[0].network(), managed[0].network())) {
            assertTrue(network.closure().protectedExistingNodeKeys().contains(boundaryKey));
            assertFalse(network.closure().movableExistingNodeKeys().contains(boundaryKey));
            assertTrue(network.closure().movableExistingNodeKeys().contains(ordinaryInterior));
            assertTrue(network.primitives().containsKey(receiverKey),
                    "fixed shared boundary retains read-only receiver geometry");
            assertFalse(network.closure().editableExistingKeys().contains(receiverKey));
        }
    }

    @Test
    void sharedJunctionInsideSelectedRangeRetainsManualFreezePolicy() throws Exception {
        DataSet dataSet = new DataSet();
        List<Node> wayNodes = new java.util.ArrayList<>();
        for (int i = 0; i <= 30; i++) {
            Node node = loadedNode(328 + i, latitude(0), longitude((i - 15) * 10.0));
            wayNodes.add(node);
            dataSet.addPrimitive(node);
        }
        Way selectedWay = new Way();
        selectedWay.setNodes(wayNodes);
        selectedWay.setOsmId(360, 1);
        selectedWay.setModified(false);
        dataSet.addPrimitive(selectedWay);
        Node sharedInterior = wayNodes.get(15);
        Node north = loadedNode(361, latitude(40), longitude(0.0));
        Node south = loadedNode(362, latitude(-40), longitude(0.0));
        dataSet.addPrimitive(north);
        dataSet.addPrimitive(south);
        Way receiver = new Way();
        receiver.setNodes(List.of(north, sharedInterior, south));
        receiver.setOsmId(363, 1);
        receiver.put("highway", "path");
        receiver.setModified(false);
        dataSet.addPrimitive(receiver);
        List<Node> selectedNodes = wayNodes.subList(1, 30);
        SelectionContext selection = new SelectionContext(selectedWay, 1, 29,
                selectedNodes, Set.of(selectedNodes.get(0), selectedNodes.get(28)));
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                dataSet, selection, wideFlatRaster(), config(), true, permissions));

        assertNotNull(captured[0].intervalPartition(),
                "an internal shared junction retains its fixed-island proof");
        assertTrue(captured[0].intervalPartition().junctionDispositions().stream().anyMatch(
                disposition -> disposition.selectedOccurrenceIndex() == 15
                        && disposition.reason() == ManualJunctionEligibility.Reason.SELECTED_INTERIOR));
        assertEquals(1, captured[0].intervalPartition().fixedIslands().size());
        assertEquals(2, captured[0].intervalPartition().slideIntervals().size(),
                "ordinary interiors on both sides of the manual junction remain usable");
        PrimitiveKey sharedKey = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                sharedInterior.getUniqueId());
        assertTrue(captured[0].network().closure().protectedExistingNodeKeys().contains(sharedKey));
        assertFalse(captured[0].network().closure().movableExistingNodeKeys().contains(sharedKey));
        for (Node disjointInterior : List.of(wayNodes.get(5), wayNodes.get(25))) {
            PrimitiveKey key = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                    disjointInterior.getUniqueId());
            assertTrue(captured[0].network().closure().movableExistingNodeKeys().contains(key));
        }
    }

    @Test
    void incompleteRelationOnFixedPartialBoundaryRemainsWatchedWithoutFreezingInteriors()
            throws Exception {
        Fixture full = fiveNodeFixture();
        List<Node> selectedNodes = full.selection().way().getNodes().subList(1, 4);
        Node boundary = selectedNodes.get(0);
        Node incompleteMember = new Node(99);
        full.dataSet().addPrimitive(incompleteMember);
        Relation relation = new Relation();
        relation.setOsmId(327, 1);
        relation.setModified(false);
        relation.setMembers(List.of(new RelationMember("boundary", boundary),
                new RelationMember("incomplete", incompleteMember)));
        full.dataSet().addPrimitive(relation);
        SelectionContext selection = new SelectionContext(full.selection().way(), 1, 3,
                selectedNodes, Set.of(selectedNodes.get(0), selectedNodes.get(2)));
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] visible = new LiveBPreviewService.Captured[1];
        LiveBPreviewService.ManagedCaptureSeed[] managed =
                new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> {
            visible[0] = service.capture(full.dataSet(), selection, raster(), config(), true,
                    permissions);
            managed[0] = service.captureManagedSeed(full.dataSet(), selection, managedConfig(),
                    "managed-partial-incomplete-relation", permissions);
        });

        PrimitiveKey boundaryKey = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                boundary.getUniqueId());
        PrimitiveKey ordinaryInterior = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                selectedNodes.get(1).getUniqueId());
        PrimitiveKey relationKey = PrimitiveKey.existing(PrimitiveKey.Type.RELATION,
                relation.getUniqueId());
        for (var network : List.of(visible[0].network(), managed[0].network())) {
            assertTrue(network.closure().protectedExistingNodeKeys().contains(boundaryKey));
            assertTrue(network.closure().movableExistingNodeKeys().contains(ordinaryInterior));
            assertTrue(network.incomingReferrerWatches().get(boundaryKey)
                    .contains(relationKey));
            assertFalse(network.primitives().containsKey(relationKey),
                    "fixed-boundary relation is watched but does not authorize geometry movement");
        }
    }

    @Test
    void unrelatedIncompleteGeometryOutsideSelectionDoesNotBlockPartialCapture() throws Exception {
        Fixture full = fiveNodeFixture();
        List<Node> selectedNodes = full.selection().way().getNodes().subList(1, 4);
        SelectionContext selection = new SelectionContext(full.selection().way(), 1, 3,
                selectedNodes, Set.of(selectedNodes.get(0), selectedNodes.get(2)));
        Node farA = loadedNode(320, latitude(1.0), longitude(1.0));
        Node farB = loadedNode(321, latitude(1.1), longitude(1.1));
        full.dataSet().addPrimitive(farA);
        full.dataSet().addPrimitive(farB);
        Way unrelatedIncomplete = new Way();
        unrelatedIncomplete.setNodes(List.of(farA));
        unrelatedIncomplete.setOsmId(322, 1);
        full.dataSet().addPrimitive(unrelatedIncomplete);
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService service = new LiveBPreviewService();

        assertDoesNotThrow(() -> SwingUtilities.invokeAndWait(() -> {
            service.capture(full.dataSet(), selection, raster(), config(), true, permissions);
            service.captureManagedSeed(full.dataSet(), selection, managedConfig(),
                    "managed-partial-unrelated-incomplete", permissions);
        }));
    }

    @Test
    void incompleteSharedPartialBoundaryStillRefusesBothCaptureSources() throws Exception {
        Fixture full = fiveNodeFixture();
        List<Node> selectedNodes = full.selection().way().getNodes().subList(1, 4);
        SelectionContext selection = new SelectionContext(full.selection().way(), 1, 3,
                selectedNodes, Set.of(selectedNodes.get(0), selectedNodes.get(2)));
        Way incompleteArm = new Way();
        incompleteArm.setNodes(List.of(selectedNodes.get(0)));
        incompleteArm.setOsmId(323, 1);
        incompleteArm.setModified(false);
        full.dataSet().addPrimitive(incompleteArm);
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService service = new LiveBPreviewService();

        SwingUtilities.invokeAndWait(() -> {
            assertEquals(ManualJunctionEligibility.Reason.INCOMPLETE_ARM,
                    assertThrows(LiveBPreviewService.ManualJunctionCaptureException.class,
                            () -> service.capture(full.dataSet(), selection, raster(), config(), true,
                                    permissions)).reason());
            assertEquals(ManualJunctionEligibility.Reason.INCOMPLETE_ARM,
                    assertThrows(LiveBPreviewService.ManualJunctionCaptureException.class,
                            () -> service.captureManagedSeed(full.dataSet(), selection, managedConfig(),
                                    "managed-partial-incomplete-arm", permissions)).reason());
        });
    }

    @Test
    void productionBMovesOrdinaryInteriorsTowardAnOffsetRidgeWithoutReturnSpikes() throws Exception {
        Fixture fixture = fiveNodeFixture();
        for (int index = 1; index < fixture.selection().segmentNodes().size() - 1; index++) {
            Node node = fixture.selection().segmentNodes().get(index);
            node.setCoor(new LatLon(latitude(3.0), node.lon()));
        }
        List<String> before = state(fixture.dataSet());
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                fixture.dataSet(), fixture.selection(), rasterAt(300.0), config()));
        LiveBPreviewService.Computed computed = new LiveBPreviewService().compute(captured[0], CancellationProbe.NONE);
        var route = computed.pipeline().routes().get(0);
        assertEquals(5, route.existingAssignments().size());
        for (int index = 1; index < 4; index++) {
            Node node = fixture.selection().segmentNodes().get(index);
            var id = route.existingAssignments().keySet().stream().filter(value ->
                    value.nodeKey().equals(PrimitiveKey.existing(PrimitiveKey.Type.NODE, node.getUniqueId())))
                    .findFirst().orElseThrow();
            MetricPoint moved = route.existingAssignments().get(id);
            assertTrue(Math.abs(moved.yMeters() - captured[0].sourceMetric().get(0).yMeters())
                    < Math.abs(captured[0].sourceMetric().get(index).yMeters()
                            - captured[0].sourceMetric().get(0).yMeters()),
                    "ordinary interior must improve toward ridge");
            assertTrue(moved.distanceTo(captured[0].sourceMetric().get(index)) > 1.0e-6,
                    "ordinary interior must not return to source coordinate");
        }
        assertTrue(route.quality().findings().stream().noneMatch(finding ->
                finding.code() == org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.
                        FinalGeometryEvaluator.FindingCode.ADJACENT_BACKTRACK));
        assertEquals(before, state(fixture.dataSet()));
    }

    @Test
    void taggedAndRelationReferencedEndpointsRemainProtectedUnderJunctionPermission() throws Exception {
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        Fixture tagged = fiveNodeFixture();
        tagged.selection().segmentNodes().get(0).put("barrier", "gate");
        LiveBPreviewService.Captured[] taggedCapture = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> taggedCapture[0] = new LiveBPreviewService().capture(
                tagged.dataSet(), tagged.selection(), raster(), config(), true, permissions));
        PrimitiveKey taggedKey = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                tagged.selection().segmentNodes().get(0).getUniqueId());
        assertTrue(taggedCapture[0].network().closure().protectedExistingNodeKeys().contains(taggedKey));
        assertFalse(taggedCapture[0].network().closure().movableExistingNodeKeys().contains(taggedKey));

        Fixture related = fiveNodeFixture();
        Relation relation = new Relation();
        relation.setOsmId(190, 1);
        relation.setModified(false);
        related.dataSet().addPrimitive(relation);
        relation.setMembers(List.of(new RelationMember("via", related.selection().segmentNodes().get(0))));
        LiveBPreviewService.Captured[] relatedCapture = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> relatedCapture[0] = new LiveBPreviewService().capture(
                related.dataSet(), related.selection(), raster(), config(), true, permissions));
        PrimitiveKey relatedKey = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                related.selection().segmentNodes().get(0).getUniqueId());
        assertTrue(relatedCapture[0].network().closure().protectedExistingNodeKeys().contains(relatedKey));
        assertFalse(relatedCapture[0].network().closure().movableExistingNodeKeys().contains(relatedKey));
    }

    @Test
    void protectedActualEndpointUsesFixedClosureChecksBeforeMovementExpansion() throws Exception {
        Fixture fixture = fiveNodeFixture();
        Node endpoint = fixture.selection().segmentNodes().get(0);
        endpoint.put("barrier", "gate");
        Way incomplete = new Way();
        incomplete.setNodes(List.of(endpoint));
        incomplete.setOsmId(324, 1);
        incomplete.setModified(false);
        fixture.dataSet().addPrimitive(incomplete);
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.0, 7.0,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService service = new LiveBPreviewService();

        SwingUtilities.invokeAndWait(() -> {
            LiveBPreviewService.ManualJunctionCaptureException visible = assertThrows(
                    LiveBPreviewService.ManualJunctionCaptureException.class,
                    () -> service.capture(fixture.dataSet(), fixture.selection(), raster(),
                            config(), true, permissions));
            LiveBPreviewService.ManualJunctionCaptureException managed = assertThrows(
                    LiveBPreviewService.ManualJunctionCaptureException.class,
                    () -> service.captureManagedSeed(fixture.dataSet(), fixture.selection(),
                            managedConfig(), "managed-protected-actual-endpoint", permissions));
            assertTrue(visible.getMessage().contains("incomplete fixed incident way"));
            assertTrue(managed.getMessage().contains("incomplete fixed incident way"));
        });
    }

    @Test
    void relationMemberReceiverIsFrozenAtVisibleCaptureBoundary() throws Exception {
        Fixture fixture = relationMemberReceiverFixture();
        Node junction = fixture.selection().segmentNodes().get(1);
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.REATTACH, true);
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                fixture.dataSet(), fixture.selection(), raster(), config(), true, permissions));

        PrimitiveKey junctionKey = PrimitiveKey.existing(PrimitiveKey.Type.NODE, junction.getUniqueId());
        PrimitiveKey receiverKey = PrimitiveKey.existing(PrimitiveKey.Type.WAY, 53);
        assertTrue(captured[0].network().closure().protectedExistingNodeKeys().contains(junctionKey));
        assertFalse(captured[0].network().closure().editableExistingKeys().contains(receiverKey));
    }

    @Test
    void relationMemberReceiverIsFrozenAtManagedCaptureBoundary() throws Exception {
        Fixture fixture = relationMemberReceiverFixture();
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.REATTACH, true);
        LiveBPreviewService.ManagedCaptureSeed[] captured = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().captureManagedSeed(
                fixture.dataSet(), fixture.selection(), managedConfig(), "managed-relation", permissions));

        PrimitiveKey junctionKey = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                fixture.selection().segmentNodes().get(1).getUniqueId());
        PrimitiveKey receiverKey = PrimitiveKey.existing(PrimitiveKey.Type.WAY, 53);
        assertTrue(captured[0].network().closure().protectedExistingNodeKeys().contains(junctionKey));
        assertFalse(captured[0].network().closure().editableExistingKeys().contains(receiverKey));
    }

    @Test
    void persistedLegacyJunctionPermissionCannotMoveARelationReceiver() throws Exception {
        Fixture fixture = relationMemberReceiverFixture();
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.LEGACY_BOUNDED_MOVE, false);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = service.capture(fixture.dataSet(),
                fixture.selection(), raster(), config(), true, permissions));
        PrimitiveKey junction = PrimitiveKey.existing(PrimitiveKey.Type.NODE,
                fixture.selection().segmentNodes().get(1).getUniqueId());
        assertTrue(captured[0].network().closure().protectedExistingNodeKeys().contains(junction));
        assertFalse(captured[0].network().closure().movableExistingNodeKeys().contains(junction));
        LiveBPreviewService.Computed computed = service.compute(captured[0], CancellationProbe.NONE);
        var assessment = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing
                .ModernSingleWayEditPlanAdapter().assess(computed, 0);
        assertFalse(assessment.applyAvailable());
        assertTrue(assessment.detail().contains(
                "Adjust this junction manually, then run alignment again."));
    }

    @Test
    void repeatedReceiverIsCapturedAsTypedManualOnlyInVisibleAndManagedSources()
            throws Exception {
        Fixture fixture = fixture();
        Node junction = fixture.selection().segmentNodes().get(1);
        Node west = loadedNode(61, latitude(8), longitude(-8));
        Node east = loadedNode(62, latitude(8), longitude(8));
        Node north = loadedNode(63, latitude(16), longitude(8));
        for (Node node : List.of(west, east, north)) fixture.dataSet().addPrimitive(node);
        Way receiver = new Way();
        receiver.setNodes(List.of(west, junction, east, junction, north));
        receiver.setOsmId(64, 1);
        receiver.put("highway", "path");
        receiver.setModified(false);
        fixture.dataSet().addPrimitive(receiver);
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.REATTACH, true);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] visible = new LiveBPreviewService.Captured[1];
        LiveBPreviewService.ManagedCaptureSeed[] managed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> {
            visible[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(),
                    config(), true, permissions);
            managed[0] = service.captureManagedSeed(fixture.dataSet(), fixture.selection(),
                    managedConfig(), "managed-repeated-receiver", permissions);
        });
        var expected = org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .ManualJunctionEligibility.Reason.REPEATED_OCCURRENCE;
        assertEquals(expected, org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .ManualJunctionEligibility.evaluate(visible[0].network(),
                        visible[0].specification()).reason());
        assertEquals(expected, org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .ManualJunctionEligibility.evaluate(managed[0].network(),
                        managed[0].specification()).reason());
        PrimitiveKey key = PrimitiveKey.existing(PrimitiveKey.Type.NODE, junction.getUniqueId());
        assertTrue(visible[0].network().closure().protectedExistingNodeKeys().contains(key));
        assertTrue(managed[0].network().closure().protectedExistingNodeKeys().contains(key));
    }

    @Test
    void receiverArmOutsideCertifiedFrameIsTypedManualOnly() throws Exception {
        Fixture fixture = fixture();
        Node junction = fixture.selection().segmentNodes().get(1);
        Node south = loadedNode(71, latitude(-31), longitude(8));
        Node north = loadedNode(72, latitude(31), longitude(8));
        fixture.dataSet().addPrimitive(south);
        fixture.dataSet().addPrimitive(north);
        Way receiver = new Way();
        receiver.setNodes(List.of(south, junction, north));
        receiver.setOsmId(73, 1);
        receiver.put("highway", "path");
        receiver.setModified(false);
        fixture.dataSet().addPrimitive(receiver);
        int[] pixels = new int[360 * 360];
        java.util.Arrays.fill(pixels, 0xff808080);
        LiveBPreviewService.VisibleRaster narrow = new LiveBPreviewService.VisibleRaster(
                360, 360, pixels, -30.0, -30.0, 30.0, 30.0, 1.0, 1.0,
                OptionalDouble.of(1.0), "visible-narrow-junction", "EPSG:3857");
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.REATTACH, true);
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                fixture.dataSet(), fixture.selection(), narrow, config(), true, permissions));
        var decision = org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .ManualJunctionEligibility.evaluate(captured[0].network(), captured[0].specification());
        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .ManualJunctionEligibility.Reason.INCOMPLETE_ARM, decision.reason());
        assertTrue(decision.manualInstruction().contains(
                "Adjust this junction manually, then run alignment again."));
        assertTrue(captured[0].network().closure().protectedExistingNodeKeys().contains(
                PrimitiveKey.existing(PrimitiveKey.Type.NODE, junction.getUniqueId())));
    }

    @Test
    void incompleteIncidentReceiverRefusesCaptureWithManualFirstReason() throws Exception {
        Fixture fixture = fixture();
        Node junction = fixture.selection().segmentNodes().get(1);
        Way receiver = new Way();
        receiver.setNodes(List.of(junction));
        receiver.setOsmId(82, 1);
        receiver.put("highway", "path");
        receiver.setModified(false);
        fixture.dataSet().addPrimitive(receiver);
        List<String> before = state(fixture.dataSet());
        var undoBefore = List.copyOf(org.openstreetmap.josm.data.UndoRedoHandler
                .getInstance().getUndoCommands());
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.REATTACH, true);

        LiveBPreviewService.ManualJunctionCaptureException[] refusal =
                new LiveBPreviewService.ManualJunctionCaptureException[1];
        SwingUtilities.invokeAndWait(() -> refusal[0] = assertThrows(
                LiveBPreviewService.ManualJunctionCaptureException.class,
                () -> new LiveBPreviewService().capture(
                        fixture.dataSet(), fixture.selection(), raster(), config(), true,
                        permissions)));

        assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                .ManualJunctionEligibility.Reason.INCOMPLETE_ARM, refusal[0].reason());
        assertTrue(refusal[0].getMessage().contains("incomplete incident way"));
        assertTrue(refusal[0].getMessage().contains(
                "Adjust this junction manually, then run alignment again."));
        assertEquals(before, state(fixture.dataSet()));
        assertEquals(undoBefore, List.copyOf(org.openstreetmap.josm.data.UndoRedoHandler
                .getInstance().getUndoCommands()));
    }

    @Test
    void incompleteRelationMemberOnReceiverRefusesVisibleAndManagedCaptureWithTypedReason()
            throws Exception {
        Fixture fixture = relationMemberReceiverFixture();
        Node incomplete = new Node(99);
        fixture.dataSet().addPrimitive(incomplete);
        Relation route = fixture.dataSet().getRelations().iterator().next();
        Way receiver = fixture.dataSet().getWays().stream()
                .filter(way -> way.getUniqueId() == 53).findFirst().orElseThrow();
        route.setMembers(List.of(new RelationMember("", receiver),
                new RelationMember("missing", incomplete)));
        List<String> before = state(fixture.dataSet());
        var undoBefore = List.copyOf(org.openstreetmap.josm.data.UndoRedoHandler
                .getInstance().getUndoCommands());
        RecoveryPermissions permissions = new RecoveryPermissions(false, 7.01, 7.01,
                JunctionPolicy.REATTACH, true);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.ManualJunctionCaptureException[] visible =
                new LiveBPreviewService.ManualJunctionCaptureException[1];
        LiveBPreviewService.ManualJunctionCaptureException[] managed =
                new LiveBPreviewService.ManualJunctionCaptureException[1];
        SwingUtilities.invokeAndWait(() -> {
            visible[0] = assertThrows(LiveBPreviewService.ManualJunctionCaptureException.class,
                    () -> service.capture(fixture.dataSet(), fixture.selection(), raster(),
                            config(), true, permissions));
            managed[0] = assertThrows(LiveBPreviewService.ManualJunctionCaptureException.class,
                    () -> service.captureManagedSeed(fixture.dataSet(), fixture.selection(),
                            managedConfig(), "managed-incomplete-relation", permissions));
        });

        for (var refusal : List.of(visible[0], managed[0])) {
            assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot
                    .ManualJunctionEligibility.Reason.INCOMPLETE_CLOSURE, refusal.reason());
            assertTrue(refusal.getMessage().contains(
                    "Adjust this junction manually, then run alignment again."));
        }
        assertEquals(before, state(fixture.dataSet()));
        assertEquals(undoBefore, List.copyOf(org.openstreetmap.josm.data.UndoRedoHandler
                .getInstance().getUndoCommands()));
    }

    @Test
    void managedCaptureCarriesFrozenRecoveryIntoTraceRequest() throws Exception {
        Fixture fixture = fiveNodeFixture();
        RecoveryPermissions permissions = new RecoveryPermissions(true, 7.01, 14.0,
                JunctionPolicy.REATTACH, true);
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.ManagedCaptureSeed[] seed = new LiveBPreviewService.ManagedCaptureSeed[1];
        SwingUtilities.invokeAndWait(() -> seed[0] = service.captureManagedSeed(fixture.dataSet(),
                fixture.selection(), managedConfig(), "managed-recovery-test", permissions));
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        LiveBPreviewService.Captured captured = service.attachManagedRaster(seed[0],
                new ManagedModernPreviewSource.Raster(image,
                        new boolean[] {true, true, true, true},
                        SupportedInputRasterTransform.webMercator(15, 0.0, 0.0, 2.0),
                        "hot", 15, "managed-recovery-test",
                        new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(0L)));

        LiveBPreviewService.Computed computed = service.compute(captured, CancellationProbe.NONE);

        assertEquals(permissions, seed[0].specification().permissions());
        assertEquals(permissions, computed.request().permissions());
    }

    @Test
    void legacyAdjustCheckboxCannotOverrideFrozenModernJunctionPolicy() throws Exception {
        Fixture fixture = fixture();
        RecoveryPermissions permissions = RecoveryPermissions.disabled(7.0);
        AlignmentConfig configured = withLegacyJunctionCheckbox(
                config(TrackerMode.CORRIDOR_AWARE));
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];

        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                fixture.dataSet(), fixture.selection(), raster(), configured, true, permissions));

        assertEquals(JunctionPolicy.FIXED,
                captured[0].specification().permissions().junctionPolicy());
    }

    @Test
    void ordinaryVisibleCaptureHonorsRecoveryRadiusAcrossViewScaleRounding() throws Exception {
        Fixture fixture = fixture();
        RecoveryPermissions permissions = RecoveryPermissions.disabled(7.01);
        AlignmentConfig configured = withVisibleHalfWidth(config(TrackerMode.CORRIDOR_AWARE), 18);
        AtomicInteger requestedHalfWidthPixels = new AtomicInteger();
        LiveBPreviewService.VisibleRaster[] roundedScaleRaster = new LiveBPreviewService.VisibleRaster[1];
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];

        SwingUtilities.invokeAndWait(() -> {
            roundedScaleRaster[0] = new AlignmentService().captureLiveBVisibleRaster(
                    fixture.selection(), configured, "ordinary-rounded-visible", permissions,
                    (source, halfWidthPixels) -> {
                        requestedHalfWidthPixels.set(halfWidthPixels);
                        double extent = 50.0 * 0.389;
                        return new AlignmentService.VisibleCaptureFrame(
                                rasterAtGroundScale(0.389).image(),
                                new ProjectionBounds(-extent, -extent, extent, extent),
                                0.389, OptionalDouble.of(1.0));
                    });
            captured[0] = new LiveBPreviewService().capture(
                    fixture.dataSet(), fixture.selection(), roundedScaleRaster[0],
                    configured, true, permissions);
        });
        LiveBPreviewService.Computed computed = new LiveBPreviewService().compute(
                captured[0], CancellationProbe.NONE);

        assertEquals(19, requestedHalfWidthPixels.get());
        assertEquals(0.389, roundedScaleRaster[0].groundMetersPerViewPixel(), 1.0e-9);
        assertEquals(7.01, captured[0].searchRadiusMeters(), 0.0);
        assertEquals(permissions, captured[0].specification().permissions());
        assertEquals(permissions, computed.request().permissions());
    }

    @Test
    void ordinaryVisibleCaptureRejectsPhysicallyUndersizedFootprint() throws Exception {
        Fixture fixture = fixture();
        RecoveryPermissions permissions = RecoveryPermissions.disabled(7.01);
        AlignmentConfig configured = withVisibleHalfWidth(config(TrackerMode.CORRIDOR_AWARE), 18);
        LiveBPreviewService.VisibleRaster undersized = new LiveBPreviewService.VisibleRaster(
                120, 60, new int[120 * 60], -10.0, -5.0, 10.0, 5.0,
                1.0, 0.389, OptionalDouble.empty(), "undersized-visible", "EPSG:3857");
        IllegalArgumentException[] failure = new IllegalArgumentException[1];

        SwingUtilities.invokeAndWait(() -> failure[0] = assertThrows(
                IllegalArgumentException.class, () -> new LiveBPreviewService().capture(
                        fixture.dataSet(), fixture.selection(), undersized,
                        configured, true, permissions)));

        assertTrue(failure[0].getMessage().contains(
                "recovery radius exceeds the captured decision corridor"));
    }

    @Test
    void moveExistingReachesTheCommonPipelineForSparseFinalAssessment() throws Exception {
        Fixture fixture = fixture();
        ManagedHeatmapConfig moveExisting = config().heatmap()
                .withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES);
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> captured[0] = new LiveBPreviewService().capture(
                fixture.dataSet(), fixture.selection(), raster(),
                new AlignmentConfig(moveExisting, GeometryCleanupConfig.disabled())));

        LiveBPreviewService.Computed computed = new LiveBPreviewService().compute(
                captured[0], CancellationProbe.NONE);

        assertEquals(AlignmentMode.MOVE_EXISTING_NODES, computed.request().geometryMode());
        assertFalse(computed.pipeline().routes().isEmpty());
        assertTrue(computed.pipeline().routes().get(0).quality().has(
                FinalGeometryEvaluator.FindingCode.PRECISE_SHAPE_REQUIRED));
        ModernSingleWayEditPlanAdapter.Assessment assessment =
                new ModernSingleWayEditPlanAdapter().assess(computed, 0);
        assertEquals(ModernSingleWayEditPlanAdapter.ApplyAvailability.PRECISE_SHAPE_REQUIRED,
                assessment.availability());
        assertTrue(assessment.plan().isEmpty());
        assertFalse(assessment.applyAvailable());
    }

    @Test
    void explicitVisibleSourceSessionAcceptsStoredCredentialsWithoutPassingThemToWorkerInput()
            throws Exception {
        Fixture fixture = fixture();
        ManagedHeatmapConfig storedCredentials = new ManagedHeatmapConfig("key-secret", "policy-secret",
                "signature-secret", "session-secret", "all", "hot", ".", ".*",
                AlignmentMode.PRECISE_SHAPE, TrackerMode.CORRIDOR_AWARE, false, false,
                false, false, false, false, false, false, false, false,
                7, 4, 3.0, InferenceMode.RAW_HIGH_RESOLUTION, 15, 15,
                7.01, 1.56, IntensitySamplingMode.COLOR_MAPPING, 0L);
        AlignmentConfig config = new AlignmentConfig(storedCredentials, GeometryCleanupConfig.disabled());
        LiveBPreviewService service = new LiveBPreviewService();
        LiveBPreviewService.Captured[] captured = new LiveBPreviewService.Captured[1];
        LiveBPreviewService.Captured[] capturedB = new LiveBPreviewService.Captured[1];
        AlignmentConfig probabilistic = new AlignmentConfig(storedCredentials.withTrackerMode(
                TrackerMode.PROBABILISTIC), GeometryCleanupConfig.disabled());

        SwingUtilities.invokeAndWait(() -> {
            assertThrows(IllegalArgumentException.class, () -> service.capture(fixture.dataSet(),
                    fixture.selection(), raster(), config));
            captured[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(), config, true);
            capturedB[0] = service.capture(fixture.dataSet(), fixture.selection(), raster(), probabilistic, true);
        });

        assertFalse(captured[0].toString().contains("secret"));
        assertFalse(capturedB[0].toString().contains("secret"));
        assertEquals(TrackerMode.CORRIDOR_AWARE, captured[0].engine());
        assertEquals(TrackerMode.PROBABILISTIC, capturedB[0].engine());
    }

    @Test
    void visibleRasterRejectsBoundsThatDoNotMatchOversampledDimensions() {
        int[] pixels = new int[200 * 200];
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> new LiveBPreviewService.VisibleRaster(200, 200, pixels,
                        -50.0, -50.0, 50.0, 50.0, 1.0, 1.0,
                        OptionalDouble.of(1.0), "visible-test", "EPSG:3857"));
        assertTrue(failure.getMessage().contains("dimensions"));
    }

    private static Fixture fixture() {
        DataSet dataSet = new DataSet();
        Node a = loadedNode(1, 0.0, longitude(-8));
        Node b = loadedNode(2, 0.0, longitude(8));
        Way way = new Way();
        way.setNodes(List.of(a, b));
        way.setOsmId(10, 1);
        way.setModified(false);
        dataSet.addPrimitive(a);
        dataSet.addPrimitive(b);
        dataSet.addPrimitive(way);
        return new Fixture(dataSet, new SelectionContext(way, 0, 1, List.of(a, b), Set.of(a, b)));
    }

    private static Fixture relationMemberReceiverFixture() {
        Fixture fixture = fixture();
        Node junction = fixture.selection().segmentNodes().get(1);
        Node west = loadedNode(51, latitude(8), longitude(-8));
        Node east = loadedNode(52, latitude(8), longitude(8));
        fixture.dataSet().addPrimitive(west);
        fixture.dataSet().addPrimitive(east);
        Way receiver = new Way();
        receiver.setNodes(List.of(west, junction, east));
        receiver.setOsmId(53, 1);
        receiver.put("highway", "path");
        receiver.setModified(false);
        fixture.dataSet().addPrimitive(receiver);
        Relation route = new Relation();
        route.setMembers(List.of(new RelationMember("", receiver)));
        route.setOsmId(54, 1);
        route.setModified(false);
        fixture.dataSet().addPrimitive(route);
        return fixture;
    }

    static LiveBPreviewService.VisibleRaster raster() {
        return rasterAt(288.0);
    }

    private static LiveBPreviewService.VisibleRaster rasterAt(double centerY) {
        int width = 600;
        int height = 600;
        int[] argb = new int[width * height];
        for (int y = 0; y < height; y++) {
            double distance = (y - centerY) / RenderedHeatmapSampler.RASTER_SCALE;
            double intensity = 0.02 + 0.80 * Math.exp(-0.5 * distance * distance / (1.2 * 1.2));
            int gray = (int) Math.round(255.0 * intensity);
            int pixel = 0xff000000 | gray << 16 | gray << 8 | gray;
            java.util.Arrays.fill(argb, y * width, (y + 1) * width, pixel);
        }
        return new LiveBPreviewService.VisibleRaster(width, height, argb,
                -50.0, -50.0, 50.0, 50.0, 1.0, 1.0,
                OptionalDouble.of(1.0), "visible-test", "EPSG:3857");
    }

    private static LiveBPreviewService.VisibleRaster rasterWithChangedEvidence() {
        LiveBPreviewService.VisibleRaster original = raster();
        int[] changed = original.argb();
        int center = 288 * original.width() + original.width() / 2;
        changed[center] = 0xff000000;
        return new LiveBPreviewService.VisibleRaster(original.width(), original.height(), changed,
                original.minimumEast(), original.minimumNorth(), original.maximumEast(),
                original.maximumNorth(), original.projectionUnitsPerViewPixel(),
                original.groundMetersPerViewPixel(), original.nativePitchMeters(),
                original.sourceIdentity(), original.projectionCode());
    }

    private static LiveBPreviewService.VisibleRaster rasterAtGroundScale(double groundMetersPerViewPixel) {
        LiveBPreviewService.VisibleRaster original = raster();
        return new LiveBPreviewService.VisibleRaster(original.width(), original.height(), original.argb(),
                original.minimumEast(), original.minimumNorth(), original.maximumEast(),
                original.maximumNorth(), original.projectionUnitsPerViewPixel(),
                groundMetersPerViewPixel, original.nativePitchMeters(),
                original.sourceIdentity(), original.projectionCode());
    }

    private static AlignmentConfig config() {
        return config(TrackerMode.PROBABILISTIC);
    }

    static AlignmentConfig config(TrackerMode trackerMode) {
        ManagedHeatmapConfig heatmap = new ManagedHeatmapConfig("", "", "", "", "all", "hot", "", ".*",
                AlignmentMode.PRECISE_SHAPE, trackerMode, false, false,
                false, false, false, false, false, false, false, false,
                7, 4, 3.0, InferenceMode.RAW_HIGH_RESOLUTION, 15, 15,
                7.01, 1.56, IntensitySamplingMode.COLOR_MAPPING, 0L);
        return new AlignmentConfig(heatmap, GeometryCleanupConfig.disabled());
    }

    private static AlignmentConfig managedConfig() {
        ManagedHeatmapConfig heatmap = new ManagedHeatmapConfig("key", "policy", "signature", "session",
                "all", "hot", "", ".*", AlignmentMode.PRECISE_SHAPE,
                TrackerMode.CORRIDOR_AWARE, false, false, false, false, false, false,
                false, false, false, false, 7, 4, 3.0,
                InferenceMode.RAW_HIGH_RESOLUTION, 15, 15, 7.01, 1.56,
                IntensitySamplingMode.COLOR_MAPPING, 0L);
        return new AlignmentConfig(heatmap, GeometryCleanupConfig.disabled());
    }

    private static AlignmentConfig withLegacyJunctionCheckbox(AlignmentConfig config) {
        ManagedHeatmapConfig value = config.heatmap();
        return new AlignmentConfig(new ManagedHeatmapConfig(value.keyPairId(), value.policy(),
                value.signature(), value.sessionToken(), value.activity(), value.color(),
                value.manualLayerName(), value.layerRegex(), value.alignmentMode(), value.trackerMode(),
                value.verbose(), value.debug(), value.multiColorDetection(),
                value.aggregateAllColorSchemes(), value.showAggregateIntensityLayer(),
                value.candidateRatingEnabled(), value.parallelWayAwareness(),
                value.allowUndownloadedAlignment(), true, value.simplifyEnabled(),
                value.crossSectionHalfWidthPx(), value.crossSectionStepPx(),
                value.simplifyTolerancePx(), value.inferenceMode(), value.inferenceZoom(),
                value.validationZoom(), value.searchHalfWidthMeters(), value.sampleStepMeters(),
                value.intensitySamplingMode(), value.cacheBuster()), config.cleanup());
    }

    private static AlignmentConfig withVisibleHalfWidth(AlignmentConfig config, int halfWidthPixels) {
        return withVisibleCrossSection(config, halfWidthPixels, config.heatmap().crossSectionStepPx());
    }

    private static AlignmentConfig withVisibleCrossSection(AlignmentConfig config, int halfWidthPixels, int stepPixels) {
        ManagedHeatmapConfig value = config.heatmap();
        return new AlignmentConfig(new ManagedHeatmapConfig(value.keyPairId(), value.policy(),
                value.signature(), value.sessionToken(), value.activity(), value.color(),
                value.manualLayerName(), value.layerRegex(), value.alignmentMode(), value.trackerMode(),
                value.verbose(), value.debug(), value.multiColorDetection(),
                value.aggregateAllColorSchemes(), value.showAggregateIntensityLayer(),
                value.candidateRatingEnabled(), value.parallelWayAwareness(),
                value.allowUndownloadedAlignment(), value.adjustJunctionNodes(), value.simplifyEnabled(),
                halfWidthPixels, stepPixels, value.simplifyTolerancePx(),
                value.inferenceMode(), value.inferenceZoom(), value.validationZoom(),
                value.searchHalfWidthMeters(), value.sampleStepMeters(),
                value.intensitySamplingMode(), value.cacheBuster()), config.cleanup());
    }

    private static double latitude(double meters) {
        return Math.toDegrees(meters / 6_378_137.0);
    }

    private static double longitude(double meters) {
        return Math.toDegrees(meters / 6_378_137.0);
    }

    private static Node loadedNode(long id, double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        node.setOsmId(id, 1);
        node.setModified(false);
        return node;
    }

    private static List<String> state(DataSet dataSet) {
        return dataSet.allPrimitives().stream().map(primitive -> primitiveState(dataSet, primitive))
                .sorted().toList();
    }

    private static String primitiveState(DataSet dataSet, OsmPrimitive primitive) {
        String payload = primitive instanceof Node node
                ? "coord=" + node.lat() + "," + node.lon()
                : primitive instanceof Way way
                    ? "nodes=" + way.getNodes().stream()
                            .map(node -> Long.toString(node.getUniqueId())).toList()
                    : "members=" + primitive.getReferrers().stream()
                            .map(referrer -> Long.toString(referrer.getUniqueId())).sorted().toList();
        return primitive.getType() + ":" + primitive.getUniqueId()
                + ":member=" + (primitive.getDataSet() == dataSet)
                + ":modified=" + primitive.isModified()
                + ":deleted=" + primitive.isDeleted()
                + ":visible=" + primitive.isVisible()
                + ":incomplete=" + primitive.isIncomplete()
                + ":disabled=" + primitive.isDisabled()
                + ":tags=" + primitive.getKeys() + ":" + payload;
    }

    static Fixture fiveNodeFixture() {
        DataSet dataSet = new DataSet();
        List<Node> nodes = List.of(
                loadedNode(101, 0.0, longitude(-8)),
                loadedNode(102, 0.0, longitude(-4)),
                loadedNode(103, 0.0, longitude(0)),
                loadedNode(104, 0.0, longitude(4)),
                loadedNode(105, 0.0, longitude(8)));
        Way way = new Way();
        way.setNodes(nodes);
        way.setOsmId(110, 1);
        way.setModified(false);
        nodes.forEach(dataSet::addPrimitive);
        dataSet.addPrimitive(way);
        return new Fixture(dataSet, new SelectionContext(way, 0, 4, nodes,
                Set.of(nodes.get(0), nodes.get(nodes.size() - 1))));
    }

    private static void assertOrdinaryInteriorAuthority(
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.ClosureDescriptor closure,
            SelectionContext selection) {
        List<PrimitiveKey> keys = selection.segmentNodes().stream()
                .map(node -> PrimitiveKey.existing(PrimitiveKey.Type.NODE, node.getUniqueId())).toList();
        Set<PrimitiveKey> interiors = Set.copyOf(keys.subList(1, keys.size() - 1));
        Set<PrimitiveKey> boundaries = Set.of(keys.get(0), keys.get(keys.size() - 1));
        assertTrue(closure.editableExistingKeys().contains(PrimitiveKey.existing(
                PrimitiveKey.Type.WAY, selection.way().getUniqueId())));
        assertEquals(interiors, closure.movableExistingNodeKeys());
        assertEquals(Set.of(), closure.removableExistingNodeKeys());
        assertEquals(boundaries, closure.protectedExistingNodeKeys());
        Set<PrimitiveKey> all = new java.util.LinkedHashSet<>();
        all.addAll(closure.movableExistingNodeKeys());
        all.addAll(closure.protectedExistingNodeKeys());
        all.addAll(closure.removableExistingNodeKeys());
        assertEquals(Set.copyOf(keys), all);
    }
    record Fixture(DataSet dataSet, SelectionContext selection) { }
}
