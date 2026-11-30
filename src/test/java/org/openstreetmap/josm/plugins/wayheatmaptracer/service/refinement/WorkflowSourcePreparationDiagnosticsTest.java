package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.swing.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.*;
import org.openstreetmap.josm.data.projection.*;
import org.openstreetmap.josm.spi.preferences.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.*;

/** Actual unchanged A/B worker/export path, with only tighter auxiliary limits or extra real cancellation checkpoints. */
class WorkflowSourcePreparationDiagnosticsTest {
    @TempDir Path temp;
    @BeforeAll static void setup(){Config.setPreferencesInstance(new MemoryPreferences());ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));}
    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> failures(){return java.util.stream.Stream.of(RefinementAttemptDiagnostics.Cause.RESOURCE_LIMIT,RefinementAttemptDiagnostics.Cause.CANCELLED,RefinementAttemptDiagnostics.Cause.STALE).flatMap(c->java.util.stream.Stream.of(org.junit.jupiter.params.provider.Arguments.of(c,false),org.junit.jupiter.params.provider.Arguments.of(c,true)));}
    @Test void packageControlCannotLoosenProductionVisitsOrPhysicalBound() {
        assertThrows(IllegalArgumentException.class,()->new LegacyRefinementWorkflow.SourcePreparationControl(8_000_001,AttemptMemoryLedger.MAX_BYTES,v->{}));
        assertThrows(IllegalArgumentException.class,()->new LegacyRefinementWorkflow.SourcePreparationControl(8_000_000,AttemptMemoryLedger.MAX_BYTES+1,v->{}));
        assertThrows(IllegalArgumentException.class,()->new LegacyRefinementWorkflow.SourcePreparationControl(-1,AttemptMemoryLedger.MAX_BYTES,v->{}));
    }
    @Test void preparedMoveResourceRetryKeepsTheExplicitPreciseIntent() throws Exception {
        var decoder = new TileDecoderClassifier();
        var workers = new LinkedBlockingQueue<Runnable>();
        var publications = new LinkedBlockingQueue<Runnable>();
        var workflow = new LegacyRefinementWorkflow[1];
        var review = new LegacyReviewOwner[1];
        var offer = new java.util.concurrent.atomic.AtomicReference<LegacyRefinementWorkflow.LimitOffer>();
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> new TransportResponse(
                TileFetchStatus.SUCCESS_NETWORK,200,"image/png",ridge(request.address()),null,Duration.ZERO,""),
                new ManagedTileCache(temp.resolve("precise-retry"),decoder),decoder,TileReliabilityPolicy.defaults())) {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    review[0] = managedReview(coordinator,AlignmentMode.MOVE_EXISTING_NODES);
                    workflow[0] = new LegacyRefinementWorkflow(review[0],coordinator,review[0]::select,display -> {},status -> {},
                        workers::add,publications::add,LegacyRefinementWorkflow.SourcePreparationControl.production());
                    workflow[0].enableRuntimeDiagnostics(() -> null);
                    workflow[0].attachLimitConfirmation(value -> { offer.set(value); return () -> {}; });
                    workflow[0].refine(TrackerMode.PROBABILISTIC);
                });
                workers.remove().run();
                SwingUtilities.invokeAndWait(publications.remove());
                SwingUtilities.invokeAndWait(workflow[0]::cancel);
                workers.remove().run();
                SwingUtilities.invokeAndWait(publications.remove());

                var control = LegacyRefinementWorkflow.class.getDeclaredField("sourcePreparationControl");
                control.setAccessible(true);
                control.set(workflow[0],new LegacyRefinementWorkflow.SourcePreparationControl(0,AttemptMemoryLedger.MAX_BYTES,visits -> {}));
                SwingUtilities.invokeAndWait(() -> workflow[0].refine(TrackerMode.PROBABILISTIC,AlignmentMode.PRECISE_SHAPE));
                assertTrue(workers.isEmpty(),"Capture failed before worker admission");
                var refused = workflow[0].latestAttemptDiagnostics().orElseThrow();
                assertEquals(RefinementAttemptDiagnostics.Cause.RESOURCE_LIMIT,refused.cause());
                assertTrue(refused.binding().ticket().preciseTransition());
                var beforeRetry = readLatestMixedPublication("before-capture-refusal.zip");
                assertTrue(beforeRetry.diagnostic().binding().invocation().orElseThrow().target().isEmpty());
                assertFalse(beforeRetry.parentReferenceBound());
                var pending = offer.get();
                assertNotNull(pending);
                var allow = new org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementLimitConfirmation.Decision(true,false);
                SwingUtilities.invokeAndWait(() -> { pending.confirm().accept(allow); pending.confirm().accept(allow); });
                assertEquals(1,workers.size());
                SwingUtilities.invokeAndWait(workflow[0]::cancel);
                workers.remove().run();
                SwingUtilities.invokeAndWait(publications.remove());
                var retried = workflow[0].latestAttemptDiagnostics().orElseThrow();
                assertEquals(RefinementAttemptDiagnostics.Cause.CANCELLED,retried.cause());
                assertEquals(refused.binding().ticket().parent(),retried.binding().ticket().parent());
                assertEquals(refused.binding().ticket().choice(),retried.binding().ticket().choice());
                assertTrue(retried.binding().ticket().preciseTransition());
                assertEquals(AlignmentMode.PRECISE_SHAPE,retried.binding().ticket().mode());
                assertEquals(AlignmentMode.PRECISE_SHAPE,retried.binding().invocation().orElseThrow().target().orElseThrow().mode());
                var cancelled = readLatestMixedPublication("captured-but-cancelled.zip");
                assertEquals(retried,cancelled.diagnostic());
                assertFalse(cancelled.parentReferenceBound(),"No engine receipt independently binds the numerical reference");
                SwingUtilities.invokeAndWait(() -> {
                    assertEquals(AlignmentMode.MOVE_EXISTING_NODES,workflow[0].effectiveMode());
                    assertFalse(review[0].dataSet().isModified());
                });
            } finally {
                SwingUtilities.invokeAndWait(() -> {
                    if (workflow[0] != null) workflow[0].close();
                    if (review[0] != null) review[0].close();
                    DiagnosticsRegistry.setLastBundle(null);
                });
                while (!workers.isEmpty()) workers.remove().run();
                while (!publications.isEmpty()) SwingUtilities.invokeAndWait(publications.remove());
            }
        }
    }

    private RefinementLineageCodec.LatestPublication readLatestMixedPublication(String name) throws Exception {
        var path = temp.resolve(name);
        DiagnosticsRegistry.writeLatest(path.toFile());
        var archive = Format15ArchiveReader.read(path);
        var artifact = archive.artifact(RefinementLineageCodec.ARTIFACT).orElseThrow();
        var document = RefinementLineageCodec.read(artifact);
        var bundle = new Format15Bundle(archive.buildIdentity(),archive.sourceIdentityHash(),archive.parameterHash(),archive.artifacts());
        return RefinementLineageCodec.readBound(bundle,document.binding().current(),document.binding().currentChoice())
            .orElseThrow().latestPublication().orElseThrow();
    }

    @ParameterizedTest @MethodSource("failures")
    void selectedSourceHashFailureExportsOnlyItsCurrentOwnedWork(RefinementAttemptDiagnostics.Cause cause,boolean laterInHash) throws Exception {
        var decoder=new TileDecoderClassifier();var work=new LinkedBlockingQueue<Runnable>();var publications=new LinkedBlockingQueue<Runnable>();
        var workflow=new LegacyRefinementWorkflow[1];var review=new LegacyReviewOwner[1];var data=new DataSet[1];var fired=new AtomicBoolean();var firstCheckpoint=new java.util.concurrent.atomic.AtomicLong(-1);
        var offer=new java.util.concurrent.atomic.AtomicReference<LegacyRefinementWorkflow.LimitOffer>();
        var retryChecking=new AtomicBoolean();
        try(var coordinator=new TileFetchCoordinator((request,credentials)->new TransportResponse(TileFetchStatus.SUCCESS_NETWORK,200,"image/png",ridge(request.address()),null,Duration.ZERO,""),new ManagedTileCache(temp.resolve(cause.name()+laterInHash),decoder),decoder,TileReliabilityPolicy.defaults())) {
            long limit=cause==RefinementAttemptDiagnostics.Cause.RESOURCE_LIMIT?(laterInHash?400_000:0):8_000_000;
            long trigger=laterInHash?400_000:256;
            var control=new LegacyRefinementWorkflow.SourcePreparationControl(limit,AttemptMemoryLedger.MAX_BYTES,visits->{
                firstCheckpoint.compareAndSet(-1,visits);
                if((cause==RefinementAttemptDiagnostics.Cause.RESOURCE_LIMIT&&!retryChecking.get())
                        ||visits<trigger||!fired.compareAndSet(false,true))return;
                if(cause==RefinementAttemptDiagnostics.Cause.STALE)coordinator.updateActiveGeneration(new ManagedTileGeneration(8));
                else try{SwingUtilities.invokeAndWait(()->((JButton)find(workflow[0].controls(),"cancel")).doClick());}catch(Exception failure){throw new AssertionError(failure);}
            });
            try {
                SwingUtilities.invokeAndWait(()->{
                    review[0]=managedReview(coordinator);
                    data[0]=review[0].dataSet();
                    workflow[0]=new LegacyRefinementWorkflow(review[0],coordinator,review[0]::select,shown->{},status->{},work::add,publications::add,LegacyRefinementWorkflow.SourcePreparationControl.production());workflow[0].enableRuntimeDiagnostics(()->null);
                    workflow[0].attachLimitConfirmation(value->{offer.set(value);return ()->{};});
                    ((JButton)find(workflow[0].controls(),"refineB")).doClick();
                });
                // Warm the actual root under production limits, then cancel the queued
                // optional worker. This test intentionally targets a later HASH phase.
                work.remove().run();SwingUtilities.invokeAndWait(publications.remove());
                SwingUtilities.invokeAndWait(workflow[0]::cancel);work.remove().run();SwingUtilities.invokeAndWait(publications.remove());
                SwingUtilities.invokeAndWait(()->{
                    assertFalse(workflow[0].busy());assertTrue(workflow[0].atRoot());assertEquals(0,workflow[0].actualNativeCalls());
                    assertEquals(RefinementModels.StageKind.ROOT_LEGACY,workflow[0].currentStage().kind());assertFalse(data[0].isModified());review[0].requireOriginalAttemptCurrent();
                    assertEquals(RefinementAttemptDiagnostics.Cause.CANCELLED,workflow[0].latestAttemptDiagnostics().orElseThrow().cause());
                    assertTrue(work.isEmpty());assertTrue(publications.isEmpty());
                    try {
                        for(var name:java.util.List.of("initialVisibleWork","initialVisibleBudget")){var field=LegacyRefinementWorkflow.class.getDeclaredField(name);field.setAccessible(true);assertNull(field.get(workflow[0]),"Next click cannot inherit the settled warm operation's counter or absolute deadline");}
                        var policy=LegacyRefinementWorkflow.class.getDeclaredField("sourcePreparationControl");policy.setAccessible(true);policy.set(workflow[0],control);assertSame(control,policy.get(workflow[0]));
                        var token=LegacyRefinementWorkflow.class.getDeclaredField("cancellation");token.setAccessible(true);var previous=token.get(workflow[0]);
                        ((JButton)find(workflow[0].controls(),"refineB")).doClick();assertNotSame(previous,token.get(workflow[0]),"New explicit click has its own cancellation token");
                    }catch(ReflectiveOperationException failure){throw new AssertionError(failure);}
                });
                work.remove().run();
                assertTrue(workflow[0].ownedBytes()>0,"Returned worker still owns queued inputs/results");assertFalse(publications.isEmpty());
                SwingUtilities.invokeAndWait(publications.remove());
                var diagnostic=workflow[0].latestAttemptDiagnostics().orElseThrow();var auxiliary=diagnostic.sourcePreparation().orElseThrow();
                assertEquals(0,firstCheckpoint.get(),"New explicit click starts fresh work, unlike an inherited same-click phase");assertEquals(limit,auxiliary.maximumVisits().orElseThrow());
                assertEquals(cause,diagnostic.cause());
                assertTrue(auxiliary.visits()<=limit);assertEquals(auxiliary.visits(),auxiliary.counters().values().stream().mapToLong(Long::longValue).sum());
                var nativeWork=auxiliary.nativeWork().orElseThrow();assertEquals(0,nativeWork.nativeCalls().orElseThrow());assertEquals(0,workflow[0].actualNativeCalls());
                if(laterInHash) {
                    assertEquals(RefinementAttemptDiagnostics.Phase.SOURCE_PREPARATION,diagnostic.phase());
                    assertEquals("hot",auxiliary.failedSource().orElseThrow().palette());
                    assertEquals(0,nativeWork.actualWork().orElseThrow().transitions());
                    var receipt=diagnostic.pipeline().orElseThrow();assertEquals(nativeWork.actualWork(),receipt.actualWork());assertEquals(nativeWork.outcome(),receipt.outcome());
                    assertTrue(receipt.attempts().stream().anyMatch(a->a.reason().equals("source-preparation-"+cause.name().toLowerCase(java.util.Locale.ROOT).replace('_','-'))&&a.kind()==RefinementPipeline.AttemptKind.UNAVAILABLE&&a.nativeCalls().orElseThrow()==0));
                } else {
                    assertEquals(RefinementAttemptDiagnostics.Phase.ACQUISITION,diagnostic.phase());
                    assertTrue(auxiliary.failedSource().isEmpty());
                    assertTrue(nativeWork.actualWork().isEmpty());
                    assertTrue(diagnostic.pipeline().isEmpty());
                }
                if(cause!=RefinementAttemptDiagnostics.Cause.RESOURCE_LIMIT)assertTrue(fired.get());
                Path file=temp.resolve("failure-"+cause+laterInHash+".zip");DiagnosticsRegistry.writeLatest(file.toFile());
                var archive=Format15ArchiveReader.read(file);var exported=RefinementLineageCodec.read(archive.artifact("refinement-lineage.json").orElseThrow()).latestPublication().orElseThrow().diagnostic();
                assertEquals(diagnostic,exported,"Export retains the actual phase, cause and counters for the exact current attempt");
                SwingUtilities.invokeAndWait(()->{assertFalse(workflow[0].busy());assertFalse(data[0].isModified());});
                if(cause==RefinementAttemptDiagnostics.Cause.RESOURCE_LIMIT&&!laterInHash) {
                    var pending=offer.get();
                    assertNotNull(pending,"The actual auxiliary refusal offers a bounded retry");
                    retryChecking.set(true);
                    var resourceOnly=new org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementLimitConfirmation.Decision(true,false);
                    SwingUtilities.invokeAndWait(()->{pending.confirm().accept(resourceOnly);pending.confirm().accept(resourceOnly);});
                    assertEquals(1,work.size(),"The settled offer is single-use");
                    work.remove().run();SwingUtilities.invokeAndWait(publications.remove());
                    var retry=workflow[0].latestAttemptDiagnostics().orElseThrow();
                    assertEquals(diagnostic.binding().ticket().parent(),retry.binding().ticket().parent());
                    assertEquals(diagnostic.binding().ticket().choice(),retry.binding().ticket().choice());
                    assertNotEquals(diagnostic.binding().ticket().sequence(),retry.binding().ticket().sequence());
                    var retriedWork=retry.sourcePreparation().orElseThrow();
                    assertTrue(retriedWork.confirmedResourceRetry());
                    assertEquals(128_000_000L,retriedWork.maximumVisits().orElseThrow());
                    assertTrue(retriedWork.visits()>=trigger,"Approved work passed the original zero-visit limit");
                    assertEquals(RefinementAttemptDiagnostics.Cause.CANCELLED,retry.cause());
                    SwingUtilities.invokeAndWait(()->assertFalse(data[0].isModified()));
                    assertSame(pending,offer.get(),"The cancelled retry cannot produce another prompt");
                    Path retryFile=temp.resolve("confirmed-resource-retry.zip");
                    DiagnosticsRegistry.writeLatest(retryFile.toFile());
                    var retryBundle=Format15ArchiveReader.read(retryFile);
                    var retryReceipt=RefinementLineageCodec.read(retryBundle.artifact(RefinementLineageCodec.ARTIFACT)
                        .orElseThrow()).latestPublication().orElseThrow().diagnostic();
                    assertEquals(retry,retryReceipt);
                }
            } finally {
                SwingUtilities.invokeAndWait(()->{if(workflow[0]!=null)workflow[0].close();});while(!work.isEmpty())work.remove().run();while(!publications.isEmpty())SwingUtilities.invokeAndWait(publications.remove());
                SwingUtilities.invokeAndWait(()->{if(review[0]!=null)review[0].close();DiagnosticsRegistry.setLastBundle(null);});if(workflow[0]!=null)assertEquals(0,workflow[0].ownedBytes());
            }
        }
    }
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {8, 48})
    void managedSelectedOnlyPreparationRespectsPhysicalHeadroom(int availableMiB) throws Exception {
        var decoder = new TileDecoderClassifier();
        var work = new LinkedBlockingQueue<Runnable>();
        var publications = new LinkedBlockingQueue<Runnable>();
        var review = new LegacyReviewOwner[1];
        var workflow = new LegacyRefinementWorkflow[1];
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> new TransportResponse(
                TileFetchStatus.SUCCESS_NETWORK, 200, "image/png", ridge(request.address()), null,
                Duration.ZERO, ""), new ManagedTileCache(temp, decoder), decoder, TileReliabilityPolicy.defaults())) {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    review[0] = managedReview(coordinator);
                    workflow[0] = new LegacyRefinementWorkflow(review[0], coordinator, review[0]::select,
                            ignored -> {}, ignored -> {}, work::add, publications::add);
                    workflow[0].enableRuntimeDiagnostics(() -> null);
                    workflow[0].refine(TrackerMode.PROBABILISTIC);
                });
                work.remove().run();
                SwingUtilities.invokeAndWait(publications.remove());
                // Settle the warming click so the attempt being tested owns a fresh preparation counter.
                SwingUtilities.invokeAndWait(workflow[0]::cancel);
                work.remove().run();
                SwingUtilities.invokeAndWait(publications.remove());
                SwingUtilities.invokeAndWait(() -> workflow[0].refine(TrackerMode.PROBABILISTIC));
                var rootMemory = LegacyRefinementWorkflow.class.getDeclaredField("rootMemory");
                rootMemory.setAccessible(true);
                var owner = (AttemptMemoryLedger.Owner) rootMemory.get(workflow[0]);
                long availableBytes = availableMiB * 1024L * 1024L;
                try (var held = owner.reserve(AttemptMemoryLedger.MAX_BYTES - workflow[0].ownedBytes() - availableBytes)) {
                    work.remove().run();
                    SwingUtilities.invokeAndWait(publications.remove());
                }
                var diagnostic = workflow[0].latestAttemptDiagnostics().orElseThrow();
                assertEquals(RefinementAttemptDiagnostics.Cause.RESOURCE_LIMIT, diagnostic.cause(), workflow[0]::computationEvidence);
                SwingUtilities.invokeAndWait(() -> assertFalse(review[0].dataSet().isModified()));
                if (availableMiB == 48) {
                    assertTrue(workflow[0].actualNativeCalls() > 0,
                            "Preparing only the chosen detector leaves room to enter the actual engine");
                    return;
                }
                assertEquals(0, workflow[0].actualNativeCalls());
                Path file = temp.resolve("managed-memory-" + availableMiB + ".zip");
                DiagnosticsRegistry.writeLatest(file.toFile());
                var archive = Format15ArchiveReader.read(file);
                var artifact = archive.artifact(RefinementLineageCodec.ARTIFACT).orElseThrow();
                var json = jakarta.json.Json.createReader(new java.io.ByteArrayInputStream(artifact.bytes())).readObject();
                var source = json.getJsonObject("latestPublication").getJsonObject("sourcePreparation");
                var observedPhase = "ACQUISITION";
                assertEquals(observedPhase, diagnostic.phase().name(), workflow[0]::computationEvidence);
                var failure = source.getJsonObject("failure");
                assertNotNull(failure, () -> "Expected physical refusal at " + observedPhase + " in " + source);
                assertEquals(observedPhase, failure.getString("phase"));
                assertEquals("OWNERSHIP_RESOURCE_LIMIT", failure.getString("exceptionKind"));
                assertEquals(0, source.getJsonObject("nativeWork").getInt("calls"));
                var memory = failure.getJsonObject("memoryRefusal");
                long requested = memory.getJsonNumber("requestedBytes").longValueExact();
                long current = memory.getJsonNumber("currentBytes").longValueExact();
                long limit = memory.getJsonNumber("limitBytes").longValueExact();
                assertEquals(AttemptMemoryLedger.MAX_BYTES, limit);
                assertTrue(current > 0 && requested > limit - current);
                assertTrue(failure.getString("firstPluginFrame").startsWith("AttemptMemoryLedger."));
                if (availableMiB == 8) assertEquals(0, source.getJsonNumber("visits").longValueExact());
                else {
                    assertTrue(source.getJsonNumber("visits").longValueExact() >= 262_144);
                    assertTrue(requested > 20L * 1024 * 1024, "Retain the larger scalar request even if later receipt admission fails");
                }
                var decoded = RefinementLineageCodec.read(artifact).latestPublication().orElseThrow().diagnostic();
                assertEquals(diagnostic, decoded);
                var tampered = json.toString().replace(failure.getString("firstPluginFrame"),
                        "https://example.invalid/?cookie=synthetic");
                assertThrows(IllegalArgumentException.class, () -> RefinementLineageCodec.read(
                        Format15Artifact.text(RefinementLineageCodec.ARTIFACT, tampered)));
                var old = json.toString().replace(",\"failure\":" + failure, "");
                assertTrue(RefinementLineageCodec.read(Format15Artifact.text(RefinementLineageCodec.ARTIFACT, old))
                        .latestPublication().orElseThrow().diagnostic().sourcePreparation().orElseThrow().failure().isEmpty());
            } finally {
                SwingUtilities.invokeAndWait(() -> {
                    if (workflow[0] != null) workflow[0].close();
                    if (review[0] != null) review[0].close();
                    DiagnosticsRegistry.setLastBundle(null);
                });
            }
        }
    }

    private static LegacyReviewOwner managedReview(TileFetchCoordinator coordinator) {
        return managedReview(coordinator,AlignmentMode.PRECISE_SHAPE);
    }

    private static LegacyReviewOwner managedReview(TileFetchCoordinator coordinator,AlignmentMode mode) {
        var data = new DataSet();
        var nodes = new java.util.ArrayList<Node>();
        for (int i = 0; i < 5; i++) {
            var node = new Node(new LatLon(50.000018, 14 + (i - 2) * .00028));
            data.addPrimitive(node);
            nodes.add(node);
        }
        var way = new Way();
        way.put("highway", "path");
        way.setNodes(nodes);
        data.addPrimitive(way);
        data.allPrimitives().forEach(p -> p.setModified(false));
        var selection = new SelectionContext(way, 0, 4, nodes, Set.of(nodes.get(0), nodes.get(4)));
        var config = AlignmentConfig.withoutCleanup(new ManagedHeatmapConfig("key", "policy", "signature", "session",
                "all", "hot", "", ".*", mode, TrackerMode.LEGACY_V02,
                false, false, false, false, false, false, false, true, false, false, 7, 4, 3,
                InferenceMode.RAW_HIGH_RESOLUTION, 15, 15, 7.01, 1.56, IntensitySamplingMode.DIRECT_VALUE, 7));
        var review = LegacyReviewOwner.begin(data, selection, config);
        var receipt = new TileHeatmapSampler.AcquisitionReceipt[1];
        var original = new AlignmentService(new TileHeatmapSampler(coordinator)).alignLegacyReviewed(selection,
                null, null, config, new AlignmentService.LegacyCaptureObserver() {
                    public void managed(TileHeatmapSampler.AcquisitionReceipt actual) { receipt[0] = actual; }
                });
        review.captured(original, null, receipt[0]);
        review.select(original.candidates().get(0));
        return review;
    }

    private static Component find(Container root,String name){for(Component child:root.getComponents()){if(name.equals(child.getName()))return child;if(child instanceof Container nested){var found=find(nested,name);if(found!=null)return found;}}return null;}
    private static byte[] ridge(ManagedTileAddress address) {
        try{var image=new BufferedImage(512,512,BufferedImage.TYPE_INT_ARGB);for(int y=0;y<512;y++){double worldY=(address.y()*512.0+y+.5)/(512.0*(1<<address.zoom()));double lat=Math.toDegrees(Math.atan(Math.sinh(Math.PI*(1-2*worldY))));int red=(int)Math.round(245*Math.exp(-.5*Math.pow((lat-50)*111195/2,2)));for(int x=0;x<512;x++)image.setRGB(x,y,(red==0?0:0xff000000)|(red<<16)|Math.min(red,(x/8+y/8)%4)<<8);}var out=new ByteArrayOutputStream();ImageIO.write(image,"png",out);return out.toByteArray();}catch(Exception failure){throw new IllegalStateException(failure);}
    }
}
