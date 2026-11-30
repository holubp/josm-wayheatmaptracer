package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.projection.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.VisibleSourceEpoch;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.*;
import org.openstreetmap.josm.spi.preferences.*;

class ModernRefinementBootstrapTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path diagnosticsDirectory;
    @Test void rejectedLazyBootstrapExportsCurrentFailureWithoutInventingNativeInputs() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var fixture=V022LiveBPreviewServiceTest.fiveNodeFixture();var service=new LiveBPreviewService();
        var config=V022LiveBPreviewServiceTest.config(TrackerMode.PROBABILISTIC);
        var raw=V022LiveBPreviewServiceTest.raster();var epoch=new VisibleSourceEpoch();
        var raster=new LiveBPreviewService.VisibleRaster(raw.width(),raw.height(),raw.argb(),raw.minimumEast(),raw.minimumNorth(),raw.maximumEast(),raw.maximumNorth(),raw.projectionUnitsPerViewPixel(),raw.groundMetersPerViewPixel(),raw.nativePitchMeters(),raw.sourceIdentity(),raw.projectionCode(),epoch.captureStable());
        var captured=new LiveBPreviewService.Captured[1];SwingUtilities.invokeAndWait(()->captured[0]=service.capture(fixture.dataSet(),fixture.selection(),raster,config,true));
        var computed=service.compute(captured[0],CancellationProbe.NONE);
        var choices=service.adaptChoices(computed,p->ProjectionRegistry.getProjection().latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(p.latitudeDegrees(),p.longitudeDegrees())));
        var publications=new java.util.concurrent.LinkedBlockingQueue<Runnable>();var review=new ModernReviewRoot[1];var workflow=new LegacyRefinementWorkflow[1];
        var refuseBeforeContext=new java.util.concurrent.atomic.AtomicBoolean();
        org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry.setLastBundle(null);
        SwingUtilities.invokeAndWait(()->{
            review[0]=ModernReviewRoot.fromFullChoices(fixture.dataSet(),fixture.selection(),config,choices,null,()->{
                if(refuseBeforeContext.get())throw new IllegalStateException("Synthetic refusal before bootstrap context creation");
            });
            workflow[0]=new LegacyRefinementWorkflow(review[0],null,review[0]::select,d->{},s->{},task->{throw new java.util.concurrent.RejectedExecutionException();},publications::add);
            workflow[0].enableNativeRuntimeDiagnostics(c->{throw new AssertionError("No prepared root exists");},c->{throw new AssertionError("No prepared root exists");},
                ()->org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15Artifact.text("original-native-work.json",
                    "{\"scope\":\"original-production-attempt\",\"requestHash\":\""+FrozenReplayCodec.canonicalRequestHash(computed.request())+"\",\"transitions\":"+computed.pipeline().inference().evaluatedTransitions()+"}"));
            workflow[0].refine(TrackerMode.CORRIDOR_AWARE);
        });
        try {
            SwingUtilities.invokeAndWait(publications.remove());
            SwingUtilities.invokeAndWait(()->{assertFalse(workflow[0].busy());assertThrows(IllegalStateException.class,workflow[0]::currentStage);assertEquals(0,workflow[0].actualNativeCalls());});
            var path=diagnosticsDirectory.resolve("rejected-bootstrap.zip");
            org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry.writeLatest(path.toFile());
            var archive=org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15ArchiveReader.read(path);
            var json=new String(archive.artifact("latest-operation.json").orElseThrow().bytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(json.contains("\"phase\":\"BOOTSTRAP\""));assertTrue(json.contains("\"cause\":\"EXECUTOR_REJECTED\""));assertTrue(json.contains("\"requestedEngine\":\"CORRIDOR_AWARE\""));
            assertTrue(json.contains("\"nativeCalls\":0"));assertTrue(json.contains("\"nativeFrozenInputs\":\"unavailable\""));
            assertTrue(json.contains("\"originalNativeWork\":\"available\""));
            assertTrue(json.contains("\"schema\":2"));assertTrue(json.contains("\"auxiliaryMaximumVisits\":64000000"));
            var originalWork=new String(archive.artifact("original-native-work.json").orElseThrow().bytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(originalWork.contains(FrozenReplayCodec.canonicalRequestHash(computed.request())));
            assertTrue(originalWork.contains("\"transitions\":"+computed.pipeline().inference().evaluatedTransitions()));
            assertTrue(archive.artifact("refinement-lineage.json").isEmpty());assertTrue(archive.artifact("original-osm-geographic.csv").isPresent());
            assertEquals("runtime-stepwise-preparation-v2",archive.buildIdentity());
            var first=jakarta.json.Json.createReader(new java.io.StringReader(json)).readObject();
            refuseBeforeContext.set(true);
            SwingUtilities.invokeAndWait(()->workflow[0].refine(TrackerMode.CORRIDOR_AWARE));
            assertTrue(publications.isEmpty());
            var secondPath=diagnosticsDirectory.resolve("refusal-before-context.zip");
            org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry.writeLatest(secondPath.toFile());
            var secondArchive=org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15ArchiveReader.read(secondPath);
            var second=jakarta.json.Json.createReader(new java.io.ByteArrayInputStream(secondArchive.artifact("latest-operation.json").orElseThrow().bytes())).readObject();
            assertNotEquals(first.getString("attempt"),second.getString("attempt"));
            assertEquals("STALE",second.getString("cause"));
            assertTrue(second.isNull("auxiliaryMaximumVisits"),"A new attempt that never created work cannot report the prior attempt's ceiling");
            assertTrue(second.isNull("auxiliaryWorkVisits"));
        } finally {SwingUtilities.invokeAndWait(()->{workflow[0].close();review[0].close();});org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry.setLastBundle(null);}
    }
    @Test void nativeIntervalRootRetainsExactSelectedOccurrences() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var projection=ProjectionRegistry.getProjection();
        var data=new org.openstreetmap.josm.data.osm.DataSet();
        var nodes=new ArrayList<org.openstreetmap.josm.data.osm.Node>();
        for(int i=0;i<=30;i++) {
            var node=new org.openstreetmap.josm.data.osm.Node(projection.eastNorth2latlon(new org.openstreetmap.josm.data.coor.EastNorth((i-15)*10,0)));
            data.addPrimitive(node);nodes.add(node);
        }
        var way=new org.openstreetmap.josm.data.osm.Way();way.setNodes(nodes);way.put("highway","path");data.addPrimitive(way);
        for(int i:List.of(4,12,18,26))nodes.get(i).put("note","fixed boundary");
        for(int i:List.of(8,22)) {
            var remote=new org.openstreetmap.josm.data.osm.Node(projection.eastNorth2latlon(new org.openstreetmap.josm.data.coor.EastNorth((i-15)*10,40)));
            data.addPrimitive(remote);var branch=new org.openstreetmap.josm.data.osm.Way();branch.setNodes(List.of(nodes.get(i),remote));data.addPrimitive(branch);
        }
        var selection=new SelectionContext(way,1,29,nodes.subList(1,30),Set.of(nodes.get(1),nodes.get(29)));
        var config=V022LiveBPreviewServiceTest.config(TrackerMode.PROBABILISTIC);
        // A straight measured primary preserves every original connector. A secondary branch joins
        // that primary exactly at the first eligible interval boundaries; the middle interval has no signal.
        int width=1200,height=120;var pixels=new int[width*height];var epoch=new VisibleSourceEpoch();
        for(int x=0;x<width;x++)for(int y=0;y<height;y++) {
            double east=-200+x/3.0,north=20-y/3.0;
            // Actual middle trace is x=-40..40. RAW_HIGH_RESOLUTION retains this
            // 1/3m grid. One output bilinear cell plus one input pixel reaches
            // ceil(3*(40+1/3+1/3))/3=40 2/3m in the original pixel frame.
            int gray=intervalGray(east,north);
            pixels[y*width+x]=0xff000000|gray<<16|gray<<8|gray;
        }
        var raster=new LiveBPreviewService.VisibleRaster(width,height,pixels,-200,-20,200,20,2,2,OptionalDouble.of(2),"visible-interval-root-test","EPSG:3857",epoch.captureStable());
        var service=new LiveBPreviewService();var capture=new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(()->capture[0]=service.capture(data,selection,raster,config,true));
        var computed=service.compute(capture[0],CancellationProbe.NONE);assertTrue(computed.partitioned());assertNull(computed.pipeline());
        assertProducedEvidenceProof(computed);
        assertEquals(1./3,computed.evidence().resolution().resampledPitchMeters().orElseThrow(),1e-12);
        var missing=computed.intervalBatch().runs().stream().filter(run->run.interval().traceRange().firstIndex()==11&&run.interval().traceRange().lastIndex()==19).findFirst().orElseThrow();
        assertEquals("NO_ROUTE",missing.result().inference().status().name());assertTrue(missing.routes().isEmpty());
        var assessment=new FixedIntervalEditPlanComposer().compose(computed.intervalBatch(),Map.of());assertTrue(assessment.plan().isPresent(),assessment.toString());
        var frozen=assessment.intervals().stream().filter(row->row.intervalIndex()==computed.intervalBatch().runs().indexOf(missing)).findFirst().orElseThrow();
        assertEquals(FixedIntervalEditPlanComposer.Disposition.FROZEN_LOCAL_FAILURE,frozen.disposition());assertEquals("NO_PRODUCTION_ROUTE",frozen.reason());
        assertTrue(assessment.intervals().stream().anyMatch(row->row.disposition()==FixedIntervalEditPlanComposer.Disposition.CHANGED));
        var stored=assessment.plan().orElseThrow();var originalWay=(DetachedWay)computed.intervalBatch().network().primitives().get(computed.request().selectedWayKey());
        var afterWay=(DetachedWay)stored.after().primitives().get(originalWay.key());
        var frozenKeys=originalWay.nodeKeys().subList(missing.interval().range().firstIndex(),missing.interval().range().lastIndex()+1);
        int retainedStart=afterWay.nodeKeys().indexOf(frozenKeys.get(0));
        assertTrue(retainedStart>=0);assertEquals(frozenKeys,afterWay.nodeKeys().subList(retainedStart,retainedStart+frozenKeys.size()));
        for(int occurrence=missing.interval().range().firstIndex();occurrence<=missing.interval().range().lastIndex();occurrence++) {
            var key=originalWay.nodeKeys().get(occurrence);assertTrue(afterWay.nodeKeys().contains(key));
            assertEquals(((DetachedNode)computed.intervalBatch().network().primitives().get(key)).coordinate(),((DetachedNode)stored.after().primitives().get(key)).coordinate());
            var id=new FinalRoutePointId.ExistingWayNodeOccurrence(originalWay.key(),key,occurrence);
            assertEquals(computed.evidence().coordinateFrame().toMetric(((DetachedNode)computed.intervalBatch().network().primitives().get(key)).coordinate()),assessment.assignments().get(id));
        }
        assertTrue(assessment.intervals().stream().anyMatch(i->i.disposition()==FixedIntervalEditPlanComposer.Disposition.FROZEN_LOCAL_FAILURE),
            ()->"Native intervals="+computed.intervalBatch().runs().stream().map(run->run.interval().traceRange()+":"+run.result().inference().status()+":routes="+run.routes().size()+":quality="+run.routes().stream().limit(8).map(route->originalRouteFacts(computed.intervalBatch(),run,route)+":"+route.quality().disposition()+":"+route.quality().findings().stream().map(f->f.code().name()).toList()).toList()).toList()+"; composition="+assessment.intervals());
        // An unselected catalog entry without the producer's original hash proof must never be
        // traversed or admitted by the selected interval's optional preparation.
        var unrelated=new LiveBPreviewService.Computed(computed.captured(),computed.evidence(),computed.request(),
            computed.pipeline(),computed.options(),computed.counters(),computed.intervalBatch(),computed.settingsResolutionJson());
        var root=new ModernReviewRoot[1];
        SwingUtilities.invokeAndWait(()->root[0]=ModernReviewRoot.fromIntervalSelection(data,selection,config,
            new ModernReviewRoot.IntervalSelection(computed,Map.of(),assessment),List.of(computed,unrelated),null,()->{}));
        try(var memory=AttemptMemoryLedger.production().rootOwner()) {
            var work=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,memory);
            try(var prepared=new ModernRefinementBootstrap().complete(root[0],work)) {
                var selected=prepared.root().stage().candidates().get(0);var payload=selected.payload();
                assertThrows(IllegalArgumentException.class,()->prepared.memory().retainIfAbsent(unrelated));
                assertSame(assessment.plan().orElseThrow(),payload.nativeReview().orElseThrow().plan());
                var points=root[0].selectedCandidate().finalPreviewPoints();
                assertEquals(nodes.get(1).getEastNorth(),points.get(0));assertEquals(nodes.get(29).getEastNorth(),points.get(points.size()-1));
                assertEquals(points.size(),payload.nativeReview().orElseThrow().finalPointIds().orElseThrow().size());
                assertEquals(assessment,payload.rootReviewState().orElseThrow().intervalAssessment().orElseThrow());
            }
            var alternatives=java.util.stream.IntStream.range(0,computed.intervalBatch().runs().size()).filter(i->computed.intervalBatch().runs().get(i).routes().size()>1).boxed().toList();
            assertFalse(alternatives.isEmpty(),"Public native interval fixture must contain a factual alternative");
            var alternativeChoices=Map.of(alternatives.get(0),1);
            var alternativeAssessment=new FixedIntervalEditPlanComposer().compose(computed.intervalBatch(),alternativeChoices);
            assertTrue(alternativeAssessment.plan().isPresent(),alternativeAssessment.toString());
            var workers=new java.util.concurrent.LinkedBlockingQueue<Runnable>();var publications=new java.util.concurrent.LinkedBlockingQueue<Runnable>();
            var workflow=new LegacyRefinementWorkflow[1];
            var recaptures=new java.util.concurrent.atomic.AtomicInteger();
            var failRender=new java.util.concurrent.atomic.AtomicBoolean();
            var cancelRender=new java.util.concurrent.atomic.AtomicBoolean();
            var renderer=new VisibleRefinementCapture.Renderer(){
                public void requireCurrent(VisibleRefinementCapture.Request request){epoch.requireCurrent(raster.sourceReceipt());}
                public VisibleRefinementCapture.Viewport snapshot(){return new VisibleRefinementCapture.Viewport(0,0,2,200,20);}
                public void restore(VisibleRefinementCapture.Viewport saved){}
                public VisibleRefinementCapture.RenderedChunk render(VisibleRefinementCapture.Request request,VisibleRefinementCapture.Chunk chunk){
                    assertTrue(SwingUtilities.isEventDispatchThread());
                    if(failRender.get())throw new IllegalStateException("public-synthetic-render-refusal");
                    if(cancelRender.get())workflow[0].cancel();
                    var grid=request.evidencePlan().grid();assertTrue(grid.coordinateFrame().isCertifiedExtensionOf(computed.evidence().coordinateFrame()));
                    for(var polygon:grid.footprint().polygons())for(var point:polygon)assertDoesNotThrow(()->grid.coordinateFrame().toGeographic(point));
                    var image=new java.awt.image.BufferedImage(chunk.viewWidth()*6,chunk.viewHeight()*6,java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++){
                        double east=chunk.bounds().minimumEast()+x*2./6,north=chunk.bounds().maximumNorth()-y*2./6;int gray=intervalGray(east,north);
                        image.setRGB(x,y,0xff000000|gray<<16|gray<<8|gray);
                    }
                    return new VisibleRefinementCapture.RenderedChunk(image,chunk.bounds(),-1,OptionalDouble.of(2),2);
                }
            };
            var capturePort=new VisibleRefinementCapture(renderer,SwingUtilities::invokeLater,java.util.concurrent.ForkJoinPool.commonPool(),320,320).port();
            SwingUtilities.invokeAndWait(()->{
                workflow[0]=new LegacyRefinementWorkflow(root[0],null,root[0]::select,d->{},s->{},workers::add,publications::add,(request,context)->{recaptures.incrementAndGet();return capturePort.capture(request,context);});
                workflow[0].enableNativeRuntimeDiagnostics(candidate->null,candidate->null);
                workflow[0].refine(TrackerMode.CORRIDOR_AWARE);
            });
            try {
                VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
                SwingUtilities.invokeAndWait(()->{
                    assertEquals(1,recaptures.get(),"A must attempt one bounded same-source capture when the original B image lacks its halo");
                    var diagnostic=workflow[0].latestAttemptDiagnostics().orElseThrow(()->new AssertionError("Latest diagnostics "+workflow[0].attemptDiagnosticsAvailability()+"; "+workflow[0].computationEvidence()));
                    var sourceWork=diagnostic.sourcePreparation().orElseThrow(()->new AssertionError("Source work unavailable: "+diagnostic.phase()+"/"+diagnostic.cause()+"; "+workflow[0].computationEvidence()));
                    assertEquals(RefinementAttemptDiagnostics.Coverage.RECAPTURED,sourceWork.sourceFacts().orElseThrow().coverage(),()->diagnostic.phase()+"/"+diagnostic.cause()+"; auxiliary="+sourceWork.visits()+"; "+workflow[0].computationEvidence());
                    assertTrue(workflow[0].currentStage().kind().name().startsWith("REFINE"),workflow[0].computationEvidence()+";actualSourceWork="+sourceWork);
                    assertSame(computed.evidence().coordinateFrame(),workflow[0].currentNative().orElseThrow().plan().metricFrame());
                    assertSame(capture[0].network(),workflow[0].currentNative().orElseThrow().plan().before());
                    ((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();
                    workflow[0].selectIntervalComposition(new ModernReviewRoot.IntervalSelection(computed,alternativeChoices,alternativeAssessment));
                });
                int calls=workflow[0].actualNativeCalls();
                VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
                SwingUtilities.invokeAndWait(()->{
                    assertTrue(workers.isEmpty(),"Browsing an original composition starts no preparation");
                    assertEquals(calls,workflow[0].actualNativeCalls());
                    String selectedId=workflow[0].selectedChoiceIdentity();
                    assertFalse(workflow[0].nativeSelected());
                    assertFalse(workflow[0].handlesRuntimeDiagnostics(),
                        "The ordinary interval catalog must export the currently displayed composition after navigation");
                    assertEquals(alternativeChoices,root[0].retainedIntervalSelection(selectedId).routeChoices());
                    var redo=(javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"redo");assertTrue(redo.isEnabled());redo.doClick();
                    String originalParent=workflow[0].currentStage().parentChoice().orElseThrow().value();
                    assertNotEquals(selectedId,originalParent,"The saved child retains its original exact composition parent");
                    ((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();
                    assertEquals(originalParent,workflow[0].selectedChoiceIdentity());
                    assertEquals(assessment,root[0].retainedIntervalSelection(originalParent).assessment());
                    workflow[0].selectIntervalComposition(new ModernReviewRoot.IntervalSelection(computed,alternativeChoices,alternativeAssessment));
                    assertEquals(selectedId,workflow[0].selectedChoiceIdentity());assertEquals(calls,workflow[0].actualNativeCalls());
                });
                for(boolean cancel:List.of(false,true)) {
                    SwingUtilities.invokeAndWait(()->{
                        failRender.set(!cancel);cancelRender.set(cancel);workflow[0].refine(TrackerMode.CORRIDOR_AWARE);
                    });
                    VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
                    SwingUtilities.invokeAndWait(()->{
                        var retainedRoot=workflow[0].currentStage();
                        assertEquals(alternativeChoices,retainedRoot.candidates().get(0).payload().rootReviewState().orElseThrow().routeChoices());
                        assertEquals(calls,workflow[0].actualNativeCalls());assertFalse(workflow[0].busy());
                        var diagnostic=workflow[0].latestAttemptDiagnostics().orElseThrow();
                        assertEquals(cancel?RefinementAttemptDiagnostics.Cause.CANCELLED:RefinementAttemptDiagnostics.Cause.FAILED,diagnostic.cause());
                        assertEquals(RefinementAttemptDiagnostics.Coverage.CAPTURE_REQUESTED,diagnostic.sourcePreparation().orElseThrow().sourceFacts().orElseThrow().coverage());
                        assertTrue(((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"redo")).isEnabled());
                        if(!workflow[0].canApplyNative())workflow[0].confirm();assertTrue(workflow[0].canApplyNative(),"Source capture refusal/cancellation must preserve ordinary Apply on the exact safe retained parent");
                    });
                }
                SwingUtilities.invokeAndWait(()->{
                    String selectedId=workflow[0].selectedChoiceIdentity();
                    var redo=(javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"redo");redo.doClick();
                    var saved=workflow[0].currentStage();
                    assertEquals(RefinementModels.StageKind.REFINE_A,saved.kind());
                    assertNotEquals(selectedId,saved.parentChoice().orElseThrow().value());
                    ((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();
                    assertEquals(saved.parentChoice().orElseThrow().value(),workflow[0].selectedChoiceIdentity());
                    assertEquals(calls,workflow[0].actualNativeCalls());assertTrue(workers.isEmpty());
                });
                assertEquals(3,recaptures.get());
            } finally {SwingUtilities.invokeAndWait(workflow[0]::close);}
        } finally {SwingUtilities.invokeAndWait(root[0]::close);}
    }
    private static int intervalGray(double east,double north) {
        double branch=east>-140&&east< -110?-4*Math.pow(Math.sin(Math.PI*(east+140)/30),2):0;
        double primary=Math.exp(-.5*north*north/1.44),secondary=Math.exp(-.5*Math.pow(north-branch,2)/1.44);
        return Math.abs(east)<=40+2./3?0:(int)Math.round(255*(.02+.8*Math.max(primary,secondary)));
    }
    @Test void compactNativeRecaptureKeepsSuccessfulHistoryParentIdentityAndStoredCommand() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var fixture=V022LiveBPreviewServiceTest.fiveNodeFixture();var config=V022LiveBPreviewServiceTest.config(TrackerMode.PROBABILISTIC);
        // Purpose-owned ordinary OSM error makes the first native plan a real edit. The measured
        // primary, fixed endpoints, acquisition policy and budgets remain the same public input.
        SwingUtilities.invokeAndWait(()->{for(int i=1;i<4;i++){var node=fixture.selection().segmentNodes().get(i);var point=node.getEastNorth();node.setCoor(ProjectionRegistry.getProjection().eastNorth2latlon(new org.openstreetmap.josm.data.coor.EastNorth(point.east(),point.north()+1)));}});
        var epoch=new VisibleSourceEpoch();int width=320,height=160;var pixels=new int[width*height];
        for(int y=0;y<height;y++)for(int x=0;x<width;x++){int gray=compactGray(-width/12.+x/6.,height/12.-y/6.);pixels[y*width+x]=0xff000000|gray<<16|gray<<8|gray;}
        var raster=new LiveBPreviewService.VisibleRaster(width,height,pixels,-width/12.,-height/12.,width/12.,height/12.,1,1,OptionalDouble.of(1),"compact-native-recapture","EPSG:3857",epoch.captureStable());
        var service=new LiveBPreviewService();var capture=new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(()->capture[0]=service.capture(fixture.dataSet(),fixture.selection(),raster,config,true));
        var computed=service.compute(capture[0],CancellationProbe.NONE);
        assertProducedEvidenceProof(computed);
        var choices=service.adaptChoices(computed,p->ProjectionRegistry.getProjection().latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(p.latitudeDegrees(),p.longitudeDegrees())));
        assertFalse(choices.isEmpty(),"The compact same-policy capture must produce an actual native root choice");
        var initial=choices.get(choices.size()-1);var initialAssessment=new ModernSingleWayEditPlanAdapter().assess(initial.owner(),initial.localRouteIndex());
        assertTrue(initialAssessment.plan().isPresent(),()->"Compact actual native root: "+initialAssessment.availability()+"; "+initialAssessment.detail()
            +"; quality="+initial.owner().pipeline().routes().get(initial.localRouteIndex()).quality().findings());
        // Alternate native root/source selection with a saved child is exercised by the actual
        // managed interval GUI smoke. This compact public scene has one factual native choice;
        // it qualifies recapture, exact parent ownership, cached history and detached commands.
        var workers=new java.util.concurrent.LinkedBlockingQueue<Runnable>();var publications=new java.util.concurrent.LinkedBlockingQueue<Runnable>();
        var review=new ModernReviewRoot[1];var workflow=new LegacyRefinementWorkflow[1];var paints=new java.util.concurrent.atomic.AtomicInteger();
        var renderer=new VisibleRefinementCapture.Renderer(){
            public void requireCurrent(VisibleRefinementCapture.Request request){epoch.requireCurrent(raster.sourceReceipt());}
            public VisibleRefinementCapture.Viewport snapshot(){return new VisibleRefinementCapture.Viewport(0,0,1,54,27);}
            public void restore(VisibleRefinementCapture.Viewport saved){}
            public VisibleRefinementCapture.RenderedChunk render(VisibleRefinementCapture.Request request,VisibleRefinementCapture.Chunk chunk){
                assertTrue(SwingUtilities.isEventDispatchThread());paints.incrementAndGet();
                assertTrue(request.evidencePlan().grid().coordinateFrame().isCertifiedExtensionOf(computed.evidence().coordinateFrame()));
                for(var polygon:request.evidencePlan().grid().footprint().polygons())for(var point:polygon)assertDoesNotThrow(()->request.evidencePlan().grid().coordinateFrame().toGeographic(point));
                var image=new java.awt.image.BufferedImage(chunk.viewWidth()*6,chunk.viewHeight()*6,java.awt.image.BufferedImage.TYPE_INT_ARGB);
                for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++){int gray=compactGray(chunk.bounds().minimumEast()+x/6.,chunk.bounds().maximumNorth()-y/6.);image.setRGB(x,y,0xff000000|gray<<16|gray<<8|gray);}
                return new VisibleRefinementCapture.RenderedChunk(image,chunk.bounds(),-1,OptionalDouble.of(1),1);
            }
        };
        var port=new VisibleRefinementCapture(renderer,SwingUtilities::invokeLater,java.util.concurrent.ForkJoinPool.commonPool(),320,320).port();
        var originalNodes=List.copyOf(fixture.selection().way().getNodes());var originalCoordinates=originalNodes.stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList();
        var originalFlags=fixture.dataSet().allPrimitives().stream().collect(java.util.stream.Collectors.toMap(p->p.getUniqueId(),p->List.of(p.isModified(),p.isDeleted())));
        SwingUtilities.invokeAndWait(()->{
            review[0]=ModernReviewRoot.fromFullChoices(fixture.dataSet(),fixture.selection(),config,choices,null,()->{});review[0].select(choices.get(choices.size()-1).candidate());
            workflow[0]=new LegacyRefinementWorkflow(review[0],null,review[0]::select,d->{},s->{},workers::add,publications::add,port);
            workflow[0].refine(TrackerMode.CORRIDOR_AWARE);
        });
        try {
            VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
            SwingUtilities.invokeAndWait(()->assertDoesNotThrow(workflow[0]::currentStage,workflow[0].computationEvidence()));
            var first=VisibleRefinementWorkflowTest.stage(workflow[0]);assertEquals(RefinementModels.StageKind.REFINE_A,first.kind(),workflow[0].computationEvidence());
            assertTrue(workflow[0].actualNativeCalls()>0);assertTrue(paints.get()>0);
            var originalParent=first.parentChoice().orElseThrow();int calls=workflow[0].actualNativeCalls(),captured=paints.get();
            SwingUtilities.invokeAndWait(()->{
                ((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();
                var selector=(javax.swing.JComboBox<?>)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"candidate");selector.setSelectedIndex(0);
                var selected=workflow[0].currentStage().selected();assertEquals(originalParent,selected);
                var redo=(javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"redo");assertTrue(redo.isEnabled());redo.doClick();
                assertSame(first,workflow[0].currentStage());assertEquals(originalParent,workflow[0].currentStage().parentChoice().orElseThrow());
                ((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();assertEquals(selected,workflow[0].currentStage().selected());
                assertEquals(calls,workflow[0].actualNativeCalls());assertEquals(captured,paints.get());redo.doClick();
                workflow[0].smooth(org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls.Strength.MEDIUM);
            });
            VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
            var smoothed=VisibleRefinementWorkflowTest.stage(workflow[0]);assertEquals(calls,workflow[0].actualNativeCalls());assertEquals(captured,paints.get());
            SwingUtilities.invokeAndWait(()->{
                assertEquals(RefinementModels.StageKind.SMOOTH,workflow[0].latestAttemptDiagnostics().orElseThrow().binding().ticket().kind());
                workflow[0].refine(TrackerMode.PROBABILISTIC);
            });
            VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
            SwingUtilities.invokeAndWait(()->{
                assertEquals(RefinementModels.StageKind.REFINE_B,workflow[0].currentStage().kind(),workflow[0].computationEvidence());
                assertEquals(smoothed.id(),workflow[0].currentStage().parent().orElseThrow());assertEquals(smoothed.selected(),workflow[0].currentStage().parentChoice().orElseThrow());
                assertSame(capture[0].network(),workflow[0].currentNative().orElseThrow().plan().before());assertSame(computed.evidence().coordinateFrame(),workflow[0].currentNative().orElseThrow().plan().metricFrame());
                VisibleRefinementWorkflowTest.assertApplicableAfterRequiredConfirmation(workflow[0]);
                var command=workflow[0].command();workflow[0].close();review[0].close();assertTrue(command.executeCommand());
                var applied=fixture.selection().way().getNodes().stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList();
                command.undoCommand();assertEquals(originalNodes,fixture.selection().way().getNodes());assertEquals(originalCoordinates,originalNodes.stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList());
                assertTrue(command.executeCommand());assertEquals(applied,fixture.selection().way().getNodes().stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList());command.undoCommand();
                assertEquals(originalNodes,fixture.selection().way().getNodes());assertEquals(originalCoordinates,originalNodes.stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList());
                assertEquals(originalFlags,fixture.dataSet().allPrimitives().stream().collect(java.util.stream.Collectors.toMap(p->p.getUniqueId(),p->List.of(p.isModified(),p.isDeleted()))));
            });
        }finally{SwingUtilities.invokeAndWait(()->{workflow[0].close();review[0].close();});}
    }
    private static int compactGray(double east,double north) {
        double branch=east> -8&&east<8?3*Math.pow(Math.sin(Math.PI*(east+8)/16),2):0;
        double primary=Math.exp(-.5*north*north/.25),secondary=Math.exp(-.5*Math.pow(north-branch,2)/.25);
        return (int)Math.round(255*(.02+.8*Math.max(primary,secondary)));
    }
    @Test void unchangedNativeRootsKeepExactFinalOccurrencesAndAllowOptionalEntryWithoutAnIdentityCommand() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        for(var mode:AlignmentMode.values()) {
            var fixture=V022LiveBPreviewServiceTest.fiveNodeFixture();var base=V022LiveBPreviewServiceTest.config(TrackerMode.PROBABILISTIC);
            var config=new AlignmentConfig(base.heatmap().withAlignmentMode(mode),base.cleanup());var epoch=new VisibleSourceEpoch();
            int width=320,height=160;var pixels=new int[width*height];
            for(int y=0;y<height;y++)for(int x=0;x<width;x++){int gray=compactGray(-width/12.+x/6.,height/12.-y/6.);pixels[y*width+x]=0xff000000|gray<<16|gray<<8|gray;}
            var raster=new LiveBPreviewService.VisibleRaster(width,height,pixels,-width/12.,-height/12.,width/12.,height/12.,1,1,OptionalDouble.of(1),"unchanged-native-root","EPSG:3857",epoch.captureStable());
            var service=new LiveBPreviewService();var capture=new LiveBPreviewService.Captured[1];
            SwingUtilities.invokeAndWait(()->capture[0]=service.capture(fixture.dataSet(),fixture.selection(),raster,config,true));
            var computed=service.compute(capture[0],CancellationProbe.NONE);
            var choices=service.adaptChoices(computed,g->ProjectionRegistry.getProjection().latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(g.latitudeDegrees(),g.longitudeDegrees())));
            var selected=choices.stream().filter(c->new ModernSingleWayEditPlanAdapter().assess(c.owner(),c.localRouteIndex()).availability()==ModernSingleWayEditPlanAdapter.ApplyAvailability.NO_CHANGE).findFirst().orElseThrow(()->new AssertionError("Actual native no-change proof required in "+mode));
            var assessment=new ModernSingleWayEditPlanAdapter().assess(selected.owner(),selected.localRouteIndex());
            var expected=assessment.noChangeProof().orElseThrow().finalSelection().selectedGeometry().stream().map(g->ProjectionRegistry.getProjection().latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(g.latitudeDegrees(),g.longitudeDegrees()))).toList();
            var original=fixture.selection().way().getNodes().stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList();
            var originalNodes=List.copyOf(fixture.selection().way().getNodes());var flags=fixture.dataSet().allPrimitives().stream().collect(java.util.stream.Collectors.toMap(p->p.getUniqueId(),p->List.of(p.isModified(),p.isDeleted())));
            var host=org.openstreetmap.josm.data.UndoRedoHandler.getInstance();var undo=List.copyOf(host.getUndoCommands());var redo=List.copyOf(host.getRedoCommands());
            var review=new ModernReviewRoot[1];var workflow=new LegacyRefinementWorkflow[1];var workers=new java.util.concurrent.LinkedBlockingQueue<Runnable>();var publications=new java.util.concurrent.LinkedBlockingQueue<Runnable>();
            var renderer=new VisibleRefinementCapture.Renderer(){
                public void requireCurrent(VisibleRefinementCapture.Request request){epoch.requireCurrent(raster.sourceReceipt());}
                public VisibleRefinementCapture.Viewport snapshot(){return new VisibleRefinementCapture.Viewport(0,0,1,54,27);}
                public void restore(VisibleRefinementCapture.Viewport saved){}
                public VisibleRefinementCapture.RenderedChunk render(VisibleRefinementCapture.Request request,VisibleRefinementCapture.Chunk chunk){
                    var image=new java.awt.image.BufferedImage(chunk.viewWidth()*6,chunk.viewHeight()*6,java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++){int gray=compactGray(chunk.bounds().minimumEast()+x/6.,chunk.bounds().maximumNorth()-y/6.);image.setRGB(x,y,0xff000000|gray<<16|gray<<8|gray);}
                    return new VisibleRefinementCapture.RenderedChunk(image,chunk.bounds(),-1,OptionalDouble.of(1),1);
                }
            };
            var port=new VisibleRefinementCapture(renderer,SwingUtilities::invokeLater,java.util.concurrent.ForkJoinPool.commonPool(),320,320).port();
            SwingUtilities.invokeAndWait(()->{
                review[0]=ModernReviewRoot.fromFullChoices(fixture.dataSet(),fixture.selection(),config,choices,null,()->{});review[0].select(selected.candidate());review[0].bindDisplayedSelection(selected,assessment);
                assertSame(selected.candidate(),review[0].selectedCandidate(),"The original selector keeps its actual candidate pointer");assertEquals(expected,review[0].selectedFinalGeometry());
                workflow[0]=new LegacyRefinementWorkflow(review[0],null,review[0]::select,d->{assertTrue(d.nativeReview().isPresent()!=d.noChange().isPresent());},s->{},workers::add,publications::add,port);
                workflow[0].enableNativeRuntimeDiagnostics(c->null,c->null);assertEquals(expected,workflow[0].selectedGeometry());workflow[0].smooth(org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls.Strength.MEDIUM);
            });
            try {
                VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
                SwingUtilities.invokeAndWait(()->{
                    assertEquals(RefinementModels.StageKind.SMOOTH,workflow[0].latestAttemptDiagnostics().orElseThrow().binding().ticket().kind());
                    try {
                        var path=diagnosticsDirectory.resolve("no-change-smoothing-"+mode.name()+".zip");org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry.writeLatest(path.toFile());
                        var archive=org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15ArchiveReader.read(path);
                        var actual=new String(archive.artifact("latest-smoothing-attempt.json").orElseThrow().bytes(),java.nio.charset.StandardCharsets.UTF_8);
                        assertTrue(actual.contains("\"method\":\"existing-gaussian-capture-reference-v1\""));assertTrue(actual.contains("\"nativeCalls\":0"));
                        var report=jakarta.json.Json.createReader(new java.io.ByteArrayInputStream(
                            archive.artifact("refinement-candidate-quality.json").orElseThrow().bytes())).readObject().getJsonArray("candidates").getJsonObject(0);
                        var stored=computed.pipeline().routes().get(selected.localRouteIndex()).quality();
                        var quality=report.getJsonObject("quality");
                        assertTrue(quality.getBoolean("originalNoChangeProof"));
                        assertEquals(stored.totalLengthMeters(),quality.getJsonNumber("totalLengthMeters").doubleValue());
                        assertEquals(stored.findings().size(),quality.getInt("findingCount"));
                        assertEquals(archive.artifact(report.getString("geometryArtifact")).orElseThrow().sha256(),report.getString("geometrySha256"));
                    }catch(Exception unavailable){throw new AssertionError("Factual no-change-root smoothing receipt required",unavailable);}
                    if(!workflow[0].atRoot()){assertEquals(RefinementModels.StageKind.SMOOTH,workflow[0].currentStage().kind());((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();}
                    assertTrue(workflow[0].currentNoChangeRoot().isPresent(),workflow[0].computationEvidence());assertTrue(workflow[0].currentNative().isEmpty());
                    assertEquals(expected,workflow[0].selectedGeometry());assertEquals(5,workflow[0].currentNoChangeRoot().orElseThrow().finalSelection().pointIds().size());assertEquals(0,workflow[0].actualNativeCalls());
                });
                for(var engine:List.of(TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC)) {
                    int calls=workflow[0].actualNativeCalls();SwingUtilities.invokeAndWait(()->workflow[0].refine(engine));VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
                    SwingUtilities.invokeAndWait(()->{
                        assertTrue(workflow[0].actualNativeCalls()>calls,workflow[0].computationEvidence());
                        if(!workflow[0].atRoot())((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();
                        assertTrue(workflow[0].currentNoChangeRoot().isPresent());assertEquals(expected,workflow[0].selectedGeometry());
                    });
                }
                SwingUtilities.invokeAndWait(()->{
                    assertTrue(workflow[0].canApplyNative());assertThrows(IllegalStateException.class,workflow[0]::command);
                    org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.begin();
                    try{workflow[0].acceptNoChangeRoot();assertFalse(org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.snapshot().containsKey("apply.commandExecutions"));}
                    finally{org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.end();}
                    assertEquals(originalNodes,fixture.selection().way().getNodes());assertEquals(original,originalNodes.stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList());
                    assertEquals(flags,fixture.dataSet().allPrimitives().stream().collect(java.util.stream.Collectors.toMap(p->p.getUniqueId(),p->List.of(p.isModified(),p.isDeleted()))));assertEquals(undo,List.copyOf(host.getUndoCommands()));assertEquals(redo,List.copyOf(host.getRedoCommands()));
                });
                SwingUtilities.invokeAndWait(()->{
                    workflow[0].close();workflow[0]=new LegacyRefinementWorkflow(review[0],null,review[0]::select,d->{},s->{},workers::add,publications::add,port);
                    workflow[0].smooth(org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls.Strength.MEDIUM);
                });
                VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
                SwingUtilities.invokeAndWait(()->{
                    if(!workflow[0].atRoot())((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();
                    var retained=workflow[0].currentStage();epoch.sourceChanged();assertFalse(workflow[0].canApplyNative());
                    assertThrows(IllegalStateException.class,workflow[0]::acceptNoChangeRoot);assertSame(retained,workflow[0].currentStage());
                    assertEquals(originalNodes,fixture.selection().way().getNodes());assertEquals(original,originalNodes.stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList());
                    assertEquals(flags,fixture.dataSet().allPrimitives().stream().collect(java.util.stream.Collectors.toMap(p->p.getUniqueId(),p->List.of(p.isModified(),p.isDeleted()))));
                    assertEquals(undo,List.copyOf(host.getUndoCommands()));assertEquals(redo,List.copyOf(host.getRedoCommands()));
                });
            }finally{SwingUtilities.invokeAndWait(()->{workflow[0].close();review[0].close();});}
        }
    }
    @Test void nativeOriginalViewRetainsCachedProjectionOnlyUnderExactOriginalGeographicAuthority() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var fixture=V022LiveBPreviewServiceTest.fiveNodeFixture();var config=V022LiveBPreviewServiceTest.config(TrackerMode.PROBABILISTIC);
        SwingUtilities.invokeAndWait(()->{for(int i=1;i<4;i++){var node=fixture.selection().segmentNodes().get(i);var point=node.getEastNorth();node.setEastNorth(new org.openstreetmap.josm.data.coor.EastNorth(point.east(),point.north()+1));}});
        var observed=fixture.selection().segmentNodes().stream().map(org.openstreetmap.josm.data.osm.Node::getEastNorth).toList();
        var image=V022LiveBPreviewServiceTest.raster();var epoch=new VisibleSourceEpoch();
        var raster=new LiveBPreviewService.VisibleRaster(image.width(),image.height(),image.argb(),image.minimumEast(),image.minimumNorth(),image.maximumEast(),image.maximumNorth(),image.projectionUnitsPerViewPixel(),image.groundMetersPerViewPixel(),image.nativePitchMeters(),image.sourceIdentity(),image.projectionCode(),epoch.captureStable());
        var service=new LiveBPreviewService();var captured=new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(()->captured[0]=service.capture(fixture.dataSet(),fixture.selection(),raster,config,true));
        var computed=service.compute(captured[0],CancellationProbe.NONE);var choices=service.adaptChoices(computed,g->ProjectionRegistry.getProjection().latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(g.latitudeDegrees(),g.longitudeDegrees())));
        var reconstructed=captured[0].sourceGeographic().stream().map(g->ProjectionRegistry.getProjection().latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(g.latitudeDegrees(),g.longitudeDegrees()))).toList();
        assertNotEquals(observed,reconstructed,"This regression requires the factual setEastNorth cache roundtrip difference");
        SwingUtilities.invokeAndWait(()->{
            try(var root=ModernReviewRoot.fromFullChoices(fixture.dataSet(),fixture.selection(),config,choices,null,()->{})){assertEquals(observed,root.originalResult().sourcePolyline());root.requireAuthorityCurrent();}
            var node=fixture.selection().segmentNodes().get(2);var old=node.getCoor();node.setCoor(new org.openstreetmap.josm.data.coor.LatLon(Math.nextUp(old.lat()),old.lon()));
            assertThrows(IllegalStateException.class,()->ModernReviewRoot.fromFullChoices(fixture.dataSet(),fixture.selection(),config,choices,null,()->{}),"Even a one-ulp geographic change cannot borrow the original projected view stamp");
        });
    }
    @Test void actualUnchangedIntervalRootKeepsItsOwnProofFixedIslandAndNoWriteAcceptance() throws Exception {exerciseActualUnchangedIntervalRoot(true);}
    @Test void actualAllFrozenIntervalCaptureCannotBorrowNoChangeAuthority() throws Exception {exerciseActualUnchangedIntervalRoot(false);}
    private void exerciseActualUnchangedIntervalRoot(boolean usable) throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var projection=ProjectionRegistry.getProjection();var data=new org.openstreetmap.josm.data.osm.DataSet();var nodes=new ArrayList<org.openstreetmap.josm.data.osm.Node>();
        int count=usable?21:11,middle=count/2,last=count-2;double spacing=usable?10:4;
        for(int i=0;i<count;i++){var node=new org.openstreetmap.josm.data.osm.Node(projection.eastNorth2latlon(new org.openstreetmap.josm.data.coor.EastNorth((i-middle)*spacing,0)));data.addPrimitive(node);nodes.add(node);}
        var way=new org.openstreetmap.josm.data.osm.Way();way.setNodes(nodes);way.put("highway","path");data.addPrimitive(way);nodes.get(middle).put("note","protected original island");
        // Partition capture is owned by actual shared topology, not a tagged node alone.
        var remote=new org.openstreetmap.josm.data.osm.Node(projection.eastNorth2latlon(new org.openstreetmap.josm.data.coor.EastNorth(0,usable?100:30)));data.addPrimitive(remote);
        var branch=new org.openstreetmap.josm.data.osm.Way();branch.setNodes(List.of(nodes.get(middle),remote));branch.put("highway","path");data.addPrimitive(branch);
        var selection=new SelectionContext(way,1,last,nodes.subList(1,last+1),Set.of(nodes.get(1),nodes.get(last)));var base=V022LiveBPreviewServiceTest.config(TrackerMode.PROBABILISTIC);
        var config=new AlignmentConfig(base.heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES),base.cleanup());var epoch=new VisibleSourceEpoch();int width=usable?720:600,height=usable?180:160;double pitch=usable?1./3:1./6,ground=pitch*6;var pixels=new int[width*height];
        assertTrue(width*pitch/2>90+config.heatmap().crossSectionHalfWidthPx()*ground||!usable,"The factual visible view-pixel decision radius must fit beside both original endpoints");
        assertTrue(height*pitch/2>config.heatmap().crossSectionHalfWidthPx()*ground,"The factual complete B decision window must fit vertically before capture");
        for(int y=0;y<height;y++){double north=(height/2.-y)*pitch;int gray=(int)Math.round(255*(.02+.8*Math.exp(-.5*north*north/1.44)));java.util.Arrays.fill(pixels,y*width,(y+1)*width,0xff000000|gray<<16|gray<<8|gray);}
        var raster=new LiveBPreviewService.VisibleRaster(width,height,pixels,-width*pitch/2,-height*pitch/2,width*pitch/2,height*pitch/2,ground,ground,OptionalDouble.of(1),"actual-unchanged-interval","EPSG:3857",epoch.captureStable());
        var service=new LiveBPreviewService();var captured=new LiveBPreviewService.Captured[1];SwingUtilities.invokeAndWait(()->captured[0]=service.capture(data,selection,raster,config,true));
        var computed=service.compute(captured[0],CancellationProbe.NONE);assertTrue(computed.partitioned());var assessment=new FixedIntervalEditPlanComposer().compose(computed.intervalBatch(),Map.of());
        if(!usable){assertTrue(computed.intervalBatch().runs().isEmpty());assertTrue(assessment.plan().isEmpty());assertTrue(assessment.noChangeProof().isEmpty());assertFalse(assessment.applyAvailable());return;}
        assertFalse(computed.intervalBatch().runs().isEmpty());
        assertTrue(assessment.plan().isEmpty(),assessment.toString());var proof=assessment.noChangeProof().orElseThrow(()->new AssertionError("Actual usable unchanged interval proof required: "+assessment.intervals()));
        proof.requireMatches(computed.intervalBatch(),Map.of(),captured[0].network());assertEquals(last,proof.finalSelection().pointIds().size());assertFalse(computed.intervalBatch().partition().fixedIslands().isEmpty());
        var initialCoordinates=nodes.stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList();var initialFlags=data.allPrimitives().stream().collect(java.util.stream.Collectors.toMap(p->p.getUniqueId(),p->List.of(p.isModified(),p.isDeleted())));
        var host=org.openstreetmap.josm.data.UndoRedoHandler.getInstance();var undo=List.copyOf(host.getUndoCommands());var redo=List.copyOf(host.getRedoCommands());
        var workers=new java.util.concurrent.LinkedBlockingQueue<Runnable>();var publications=new java.util.concurrent.LinkedBlockingQueue<Runnable>();var review=new ModernReviewRoot[1];var workflow=new LegacyRefinementWorkflow[1];
        var renderer=new VisibleRefinementCapture.Renderer(){
            public void requireCurrent(VisibleRefinementCapture.Request request){epoch.requireCurrent(raster.sourceReceipt());}
            public VisibleRefinementCapture.Viewport snapshot(){return new VisibleRefinementCapture.Viewport(0,0,ground,(int)(width/6.),(int)(height/6.));}
            public void restore(VisibleRefinementCapture.Viewport saved){}
            public VisibleRefinementCapture.RenderedChunk render(VisibleRefinementCapture.Request request,VisibleRefinementCapture.Chunk chunk){var image=new java.awt.image.BufferedImage(chunk.viewWidth()*6,chunk.viewHeight()*6,java.awt.image.BufferedImage.TYPE_INT_ARGB);for(int y=0;y<image.getHeight();y++){double north=chunk.bounds().maximumNorth()-y*pitch;int gray=(int)Math.round(255*(.02+.8*Math.exp(-.5*north*north/1.44)));for(int x=0;x<image.getWidth();x++)image.setRGB(x,y,0xff000000|gray<<16|gray<<8|gray);}return new VisibleRefinementCapture.RenderedChunk(image,chunk.bounds(),-1,OptionalDouble.of(1),ground);}
        };
        var port=new VisibleRefinementCapture(renderer,SwingUtilities::invokeLater,java.util.concurrent.ForkJoinPool.commonPool(),320,320).port();
        SwingUtilities.invokeAndWait(()->review[0]=ModernReviewRoot.fromIntervalSelection(data,selection,config,new ModernReviewRoot.IntervalSelection(computed,Map.of(),assessment),null,()->{}));
        // Qualify the actual proof-backed bootstrap separately so a preparation failure cannot
        // be mistaken for a missing Gaussian receipt or an invalid original interval proof.
        try(var memory=AttemptMemoryLedger.production().rootOwner()) {
            var work=new GeometryWorkContext(64_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,memory);
            try(var prepared=new ModernRefinementBootstrap().complete(review[0],work,port)) {
                assertTrue(prepared.root().stage().candidates().stream().allMatch(c->c.payload().rootNoChangeReview().isPresent()));
                var stage=prepared.root().stage();var candidate=stage.candidates().stream().filter(c->c.id().equals(stage.selected())).findFirst().orElseThrow();
                var source=candidate.payload().rootNoChangeReview().orElseThrow().source();
                assertTrue(work.visits()<=64_000_000L,"Whole original interval bootstrap retains its inherited cumulative64M ceiling");
                var ids=proof.finalSelection().pointIds();var points=ids.stream().map(assessment.assignments()::get).toList();
                var protectedPoints=new LinkedHashMap<Integer,MetricPoint>();
                for(int i=0;i<ids.size();i++)if(ids.get(i) instanceof FinalRoutePointId.ExistingWayNodeOccurrence existing
                        &&computed.captured().network().closure().protectedExistingNodeKeys().contains(existing.nodeKey()))protectedPoints.put(i,points.get(i));
                assertNull(org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork.current(),"Independent quality oracle is outside the live bootstrap context");
                var oracleImage=ImageCostField.fromEvidence(computed.evidence(),computed.options().fieldName());
                var oracle=new org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator().evaluate(
                    new org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator.Request(proof.compositionIdentity(),points,ids,oracleImage,
                        computed.evidence().resolution().effectivePitchMeters(),protectedPoints,List.of(),false,false,false,false));
                assertEquals(oracle,candidate.payload().rootNoChangeReview().orElseThrow().quality(),"Complete producer-backed interval quality must match uncached evaluation");
                var input=new RefinementModels.SmoothingInput(stage.id(),candidate.id(),stage.id(),candidate.id(),"Medium");
                var ticket=new RefinementModels.OperationTicket(new RefinementModels.SessionId(java.util.UUID.randomUUID()),1,stage.id(),candidate.id(),TrackerMode.PROBABILISTIC,AlignmentMode.MOVE_EXISTING_NODES,RefinementModels.StageKind.SMOOTH,Optional.of(input));
                var bound=new org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.SmoothingParentBinder().bind(prepared.root().authority(),ticket,candidate,source,work);
                assertTrue(bound.originalEvidenceHashProof().isPresent());
                assertEquals(bound.baselineReference().evidenceHash(),bound.originalEvidenceHashProof().orElseThrow().requireMatches(prepared.root().authority(),source.evidence(),source,work));
                assertSame(source.evidence(),bound.evidence());assertEquals(proof.finalSelection().pointIds().size(),bound.reference().points().size());
            }
        }
        SwingUtilities.invokeAndWait(()->{workflow[0]=new LegacyRefinementWorkflow(review[0],null,review[0]::select,d->{},s->{},workers::add,publications::add,port);workflow[0].enableNativeRuntimeDiagnostics(c->null,c->null);workflow[0].smooth(org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls.Strength.MEDIUM);});
        try {
            VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
            SwingUtilities.invokeAndWait(()->{
                assertTrue(workflow[0].latestAttemptDiagnostics().isPresent(),"Actual interval smoothing attempt unavailable: "+workflow[0].computationEvidence());
                assertTrue(workflow[0].currentNoChangeRoot().isPresent()||workflow[0].currentNative().isPresent(),"Actual interval bootstrap did not publish its proof-backed root: "+workflow[0].computationEvidence());
            });
            SwingUtilities.invokeAndWait(()->{if(!workflow[0].atRoot())((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();assertTrue(workflow[0].currentNoChangeRoot().orElseThrow() instanceof org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementPayload.RootIntervalNoChangeReview);assertTrue(workflow[0].currentNative().isEmpty());assertEquals(RefinementModels.StageKind.SMOOTH,workflow[0].latestAttemptDiagnostics().orElseThrow().binding().ticket().kind());try{var path=diagnosticsDirectory.resolve("unchanged-interval-smoothing.zip");org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.DiagnosticsRegistry.writeLatest(path.toFile());var archive=org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.Format15ArchiveReader.read(path);var actual=new String(archive.artifact("latest-smoothing-attempt.json").orElseThrow().bytes(),java.nio.charset.StandardCharsets.UTF_8);assertTrue(actual.contains("existing-gaussian-capture-reference-v1"));assertTrue(actual.contains("\"nativeCalls\":0"));}catch(Exception unavailable){throw new AssertionError("Actual interval Gaussian receipt required",unavailable);}});
            for(var engine:List.of(TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC)){
                int before=workflow[0].actualNativeCalls();SwingUtilities.invokeAndWait(()->workflow[0].refine(engine));VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
                SwingUtilities.invokeAndWait(()->{assertTrue(workflow[0].actualNativeCalls()>before,workflow[0].computationEvidence());if(!workflow[0].atRoot())((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();assertTrue(workflow[0].currentNoChangeRoot().isPresent());assertEquals(nodes.get(middle).getCoor(),initialCoordinates.get(middle));});
            }
            SwingUtilities.invokeAndWait(()->{assertTrue(workflow[0].canApplyNative());assertThrows(IllegalStateException.class,workflow[0]::command);workflow[0].acceptNoChangeRoot();assertEquals(nodes,way.getNodes());assertEquals(initialCoordinates,nodes.stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList());assertEquals(initialFlags,data.allPrimitives().stream().collect(java.util.stream.Collectors.toMap(p->p.getUniqueId(),p->List.of(p.isModified(),p.isDeleted()))));assertEquals(undo,List.copyOf(host.getUndoCommands()));assertEquals(redo,List.copyOf(host.getRedoCommands()));});
            SwingUtilities.invokeAndWait(()->{
                workflow[0].close();workflow[0]=new LegacyRefinementWorkflow(review[0],null,review[0]::select,d->{},s->{},workers::add,publications::add,port);
                workflow[0].smooth(org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls.Strength.MEDIUM);
            });
            VisibleRefinementWorkflowTest.drain(workers,publications,workflow[0]);
            SwingUtilities.invokeAndWait(()->{
                if(!workflow[0].atRoot())((javax.swing.JButton)VisibleRefinementWorkflowTest.find(workflow[0].controls(),"undo")).doClick();
                assertTrue(workflow[0].currentNoChangeRoot().isPresent(),workflow[0].computationEvidence());
                var retained=workflow[0].currentStage();int nativeCalls=workflow[0].actualNativeCalls();epoch.sourceChanged();
                assertFalse(workflow[0].canApplyNative());assertThrows(IllegalStateException.class,workflow[0]::acceptNoChangeRoot);
                assertSame(retained,workflow[0].currentStage());assertEquals(nativeCalls,workflow[0].actualNativeCalls());
                assertEquals(nodes,way.getNodes());assertEquals(initialCoordinates,nodes.stream().map(org.openstreetmap.josm.data.osm.Node::getCoor).toList());
                assertEquals(initialFlags,data.allPrimitives().stream().collect(java.util.stream.Collectors.toMap(p->p.getUniqueId(),p->List.of(p.isModified(),p.isDeleted()))));
                assertEquals(undo,List.copyOf(host.getUndoCommands()));assertEquals(redo,List.copyOf(host.getRedoCommands()));
            });
        }finally{SwingUtilities.invokeAndWait(()->{workflow[0].close();review[0].close();});}
    }
    private static String originalRouteFacts(IntervalTraceBatch batch,IntervalTraceBatch.IntervalRun run,ModernTracePipeline.Route route) {
        var way=(DetachedWay)batch.network().primitives().get(batch.fullRequest().selectedWayKey());
        boolean originalIds=route.pointIds().stream().allMatch(id->id instanceof FinalRoutePointId.ExistingWayNodeOccurrence);
        boolean exact=route.pointIds().size()==run.request().selectedRange().size();
        for(int j=0;j<route.pointIds().size();j++) {
            var id=route.pointIds().get(j);int occurrence=run.request().selectedRange().firstIndex()+j;
            if(!(id instanceof FinalRoutePointId.ExistingWayNodeOccurrence existing)||occurrence>run.request().selectedRange().lastIndex()||existing.originalOccurrenceIndex()!=occurrence||!existing.nodeKey().equals(way.nodeKeys().get(occurrence))) {exact=false;continue;}
            var node=(DetachedNode)batch.network().primitives().get(existing.nodeKey());
            if(!batch.evidence().coordinateFrame().toMetric(node.coordinate()).equals(route.assignments().get(id)))exact=false;
        }
        return "points="+route.pointIds().size()+",originalIds="+originalIds+",exactOriginal="+exact;
    }
    @Test void nativeMoveSpecificationCannotMintPrivilegedPreciseReceipt() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var fixture = V022LiveBPreviewServiceTest.fiveNodeFixture();
        var base = V022LiveBPreviewServiceTest.config(TrackerMode.CORRIDOR_AWARE);
        var config = new AlignmentConfig(base.heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES), base.cleanup());
        var raster = croppedOriginalRaster(new VisibleSourceEpoch());
        SwingUtilities.invokeAndWait(() -> {
            var original = new LiveBPreviewService().capture(fixture.dataSet(), fixture.selection(), raster, config, true)
                .originalReceipt().orElseThrow();
            assertTrue(original.specification().mayCreateNodes(), "Historical Move specifications carry broad shape authority");
            var copy = NetworkSnapshotCapture.captureBound(fixture.dataSet(), original.specification());
            assertEquals(original.snapshot(), copy.snapshot());
            assertNotSame(original.snapshot(), copy.snapshot());
            assertThrows(IllegalArgumentException.class, () ->
                NetworkSnapshotCapture.sealPreciseRefinement(fixture.dataSet(), original, copy, null));
        });
    }

    @Test void nativePartialMovePreparationBindsPreciseInsertionToTheOriginalSelectedRange() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var fixture = V022LiveBPreviewServiceTest.fiveNodeFixture();
        var way = fixture.selection().way();
        var nodes = way.getNodes();
        var selection = new SelectionContext(way, 1, 4, nodes.subList(1, 5), Set.of(nodes.get(1), nodes.get(4)));
        var base = V022LiveBPreviewServiceTest.config(TrackerMode.CORRIDOR_AWARE);
        var config = new AlignmentConfig(base.heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES), base.cleanup());
        var raster = croppedOriginalRaster(new VisibleSourceEpoch());
        var service = new LiveBPreviewService();
        var capture = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> capture[0] = service.capture(fixture.dataSet(), selection, raster, config, true));
        var computed = service.compute(capture[0], CancellationProbe.NONE);
        var choices = service.adaptChoices(computed, point -> ProjectionRegistry.getProjection().latlon2eastNorth(
            new org.openstreetmap.josm.data.coor.LatLon(point.latitudeDegrees(), point.longitudeDegrees())));
        assertFalse(choices.isEmpty());
        var review = new ModernReviewRoot[1];
        var target = new java.util.concurrent.atomic.AtomicReference<Accounted<LiveBPreviewService.PreciseRefinementCapture>>();
        var bootstrap = new ModernRefinementBootstrap();
        try (var memory = AttemptMemoryLedger.production().rootOwner()) {
            var work = new GeometryWorkContext(8_000_000, AttemptMemoryLedger.MAX_BYTES, Long.MAX_VALUE, CancellationProbe.NONE, memory);
            SwingUtilities.invokeAndWait(() -> {
                review[0] = ModernReviewRoot.fromFullChoices(fixture.dataSet(), selection, config, choices, null, () -> {});
                target.set(bootstrap.captureForPrecise(review[0], TrackerMode.PROBABILISTIC, work));
            });
            try (var owner = target.get().owner();
                    var prepared = bootstrap.complete(review[0], work, (request, context) -> {
                        throw new AssertionError("Precise authority capture must preserve original pixels");
                    }, target.get().value())) {
                var root = prepared.root();
                var stage = root.stage();
                SwingUtilities.invokeAndWait(() -> {
                    try (var session = liveSession(root)) {
                        var wrongEngine = session.begin(TrackerMode.CORRIDOR_AWARE, AlignmentMode.PRECISE_SHAPE);
                        assertThrows(IllegalArgumentException.class, () -> RefinementOperationBinding.switchToPrecise(
                            session, root.authority(), stage, wrongEngine, target.get().value(), work));
                        session.fail(wrongEngine, RefinementModels.Outcome.CANCELLED);

                        var ticket = session.begin(TrackerMode.PROBABILISTIC, AlignmentMode.PRECISE_SHAPE);
                        var ordinary = new RefinementModels.OperationTicket(ticket.session(), ticket.sequence(), ticket.parent(),
                            ticket.choice(), ticket.engine(), ticket.mode());
                        assertThrows(IllegalArgumentException.class, () -> RefinementOperationBinding.switchToPrecise(
                            session, root.authority(), stage, ordinary, target.get().value(), work));
                        var copy = new RefinementModels.OperationTicket(ticket.session(), ticket.sequence(), ticket.parent(),
                            ticket.choice(), ticket.engine(), ticket.mode(), ticket.kind(), ticket.smoothingInput(), true);
                        assertEquals(ticket, copy);
                        assertThrows(IllegalArgumentException.class, () -> RefinementOperationBinding.switchToPrecise(
                            session, root.authority(), stage, copy, target.get().value(), work));

                        var binding = RefinementOperationBinding.switchToPrecise(
                            session, root.authority(), stage, ticket, target.get().value(), work);
                        assertEquals(new OccurrenceRange(1, 4), binding.targetRequest().selectedRange());
                        var insertion = LegacyRootAuthorityCaptureTest.insertionPlan(binding.receipt());
                        var before = (DetachedWay) insertion.before().primitives().get(insertion.selectedWayKey());
                        var after = (DetachedWay) insertion.after().primitives().get(insertion.selectedWayKey());
                        assertEquals(before.nodeKeys().get(0), after.nodeKeys().get(0));
                        assertEquals(before.nodeKeys(), after.nodeKeys().stream()
                            .filter(key -> insertion.before().primitives().containsKey(key)).toList());
                        insertion.before().closure().protectedExistingNodeKeys().forEach(key ->
                            assertEquals(insertion.before().primitives().get(key), insertion.after().primitives().get(key)));
                        var validator = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.LiveNetworkSnapshotValidator(
                            binding.receipt(), insertion, binding.targetNetwork()::sourceGeneration);
                        fixture.dataSet().update(() -> validator.validateLocked(fixture.dataSet(), insertion, true));

                        session.fail(ticket, RefinementModels.Outcome.CANCELLED);
                        assertThrows(IllegalArgumentException.class, () -> RefinementOperationBinding.switchToPrecise(
                            session, root.authority(), stage, ticket, target.get().value(), work));
                        var retry = session.begin(TrackerMode.PROBABILISTIC, AlignmentMode.PRECISE_SHAPE);
                        assertThrows(IllegalArgumentException.class, () -> RefinementOperationBinding.switchToPrecise(
                            session, root.authority(), stage, retry, target.get().value(), work));
                    }
                });
                assertEquals(nodes, way.getNodes());
            }
        } finally {
            if (review[0] != null) SwingUtilities.invokeAndWait(review[0]::close);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void nativeCorridorMovePublishesPreciseRefinement(boolean partial) throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var fixture = V022LiveBPreviewServiceTest.fiveNodeFixture();
        var way = fixture.selection().way();
        var nodes = List.copyOf(way.getNodes());
        var coordinates = nodes.stream().map(node -> node.getCoor()).toList();
        var selection = partial ? new SelectionContext(way, 1, 4, nodes.subList(1, 5),
            Set.of(nodes.get(1), nodes.get(4))) : fixture.selection();
        var base = V022LiveBPreviewServiceTest.config(TrackerMode.CORRIDOR_AWARE);
        var config = new AlignmentConfig(base.heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES), base.cleanup());
        var raster = croppedOriginalRaster(new VisibleSourceEpoch());
        var service = new LiveBPreviewService();
        var capture = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> capture[0] = service.capture(fixture.dataSet(), selection, raster, config, true));
        var computed = service.compute(capture[0], CancellationProbe.NONE);
        var choices = service.adaptChoices(computed, point -> ProjectionRegistry.getProjection().latlon2eastNorth(
            new org.openstreetmap.josm.data.coor.LatLon(point.latitudeDegrees(), point.longitudeDegrees())));
        assertFalse(choices.isEmpty());
        var workers = new ArrayDeque<Runnable>();
        var publications = new ArrayDeque<Runnable>();
        var workflow = new LegacyRefinementWorkflow[1];
        var stage = new RefinementModels.Stage[1];
        var review = new ModernReviewRoot[1];
        SwingUtilities.invokeAndWait(() -> {
            review[0] = ModernReviewRoot.fromFullChoices(fixture.dataSet(), selection, config, choices, null, () -> {});
            workflow[0] = new LegacyRefinementWorkflow(review[0], null, review[0]::select, display -> {}, status -> {},
                workers::add, publications::add, (request, work) -> {
                    throw new AssertionError("The covered root must reuse its source pixels");
                });
            workflow[0].refine(TrackerMode.CORRIDOR_AWARE, AlignmentMode.PRECISE_SHAPE);
        });
        try {
            workers.remove().run();
            SwingUtilities.invokeAndWait(() -> {
                publications.remove().run();
                stage[0] = workflow[0].currentStage();
                assertEquals(RefinementModels.StageKind.ROOT_NATIVE, stage[0].kind());
                assertEquals(TrackerMode.CORRIDOR_AWARE, stage[0].engine());
                assertEquals(AlignmentMode.MOVE_EXISTING_NODES, workflow[0].effectiveMode());
                assertEquals(0, workflow[0].actualNativeCalls());
            });
            workers.remove().run();
            SwingUtilities.invokeAndWait(() -> {
                publications.remove().run();
                var precise = workflow[0].currentStage();
                assertEquals(RefinementModels.StageKind.REFINE_A, precise.kind(), workflow[0].computationEvidence());
                assertEquals(AlignmentMode.PRECISE_SHAPE, workflow[0].effectiveMode());
                assertEquals(1, workflow[0].actualNativeCalls());
                var invocation = precise.invocation().orElseThrow();
                assertTrue(invocation.ticket().preciseTransition());
                assertEquals(stage[0].id(), invocation.ticket().parent());
                assertEquals(stage[0].selected(), invocation.ticket().choice());
                var plan = workflow[0].currentNative().orElseThrow().plan();
                assertSame(precise.targetAuthority().orElseThrow().receipt().snapshot(), plan.before());
                assertEquals(new OccurrenceRange(selection.startIndex(), selection.endIndex()), plan.selectedRange());
                assertEquals(nodes, way.getNodes());
                assertEquals(coordinates, nodes.stream().map(node -> node.getCoor()).toList());

                var history = org.openstreetmap.josm.data.UndoRedoHandler.getInstance();
                try {
                    if (!workflow[0].canApplyNative()) workflow[0].confirm();
                    history.add(workflow[0].command());
                    var edited = List.copyOf(way.getNodes());
                    var editedCoordinates = edited.stream().map(node -> node.getCoor()).toList();
                    assertTrue(edited.size() > nodes.size(), "The published Precise plan inserts shape points");
                    assertEquals(plan.finalPreviewWays().get(plan.selectedWayKey()), editedCoordinates.stream()
                        .map(point -> new GeographicPoint(point.lat(), point.lon())).toList());
                    if (partial) {
                        assertSame(nodes.get(0), edited.get(0));
                        assertEquals(coordinates.get(0), editedCoordinates.get(0));
                        assertSame(nodes.get(1), edited.get(1));
                        assertEquals(coordinates.get(1), editedCoordinates.get(1));
                    }
                    history.undo();
                    assertEquals(nodes, way.getNodes());
                    assertEquals(coordinates, nodes.stream().map(node -> node.getCoor()).toList());
                    history.redo();
                    assertEquals(edited, way.getNodes());
                    assertEquals(editedCoordinates, edited.stream().map(node -> node.getCoor()).toList());
                    history.undo();
                } finally {
                    history.clean(fixture.dataSet());
                }
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                workflow[0].close();
                review[0].close();
            });
        }
    }

    private static RefinementSession liveSession(LegacyRefinementBootstrap.Root root) {
        var authority = root.authority();
        return new RefinementSession(root.stage(), authority.effectiveConfig(), authority.sourceIdentity(),
            authority, RefinementLimits.defaults());
    }

    private static LiveBPreviewService.VisibleRaster croppedOriginalRaster(VisibleSourceEpoch epoch) {
        var pixels = V022LiveBPreviewServiceTest.raster();
        // Same source scale and world pixels, cropped around the original sampling window.
        int size = 320, start = 140;
        var crop = new int[size * size];
        var full = pixels.argb();
        for (int y = 0; y < size; y++) System.arraycopy(full, (y + start) * pixels.width() + start, crop, y * size, size);
        double pitch = pixels.projectionUnitsPerViewPixel() / 6;
        return new LiveBPreviewService.VisibleRaster(size, size, crop, pixels.minimumEast() + start * pitch,
            pixels.maximumNorth() - (start + size) * pitch, pixels.minimumEast() + (start + size) * pitch,
            pixels.maximumNorth() - start * pitch, pixels.projectionUnitsPerViewPixel(), pixels.groundMetersPerViewPixel(),
            pixels.nativePitchMeters(), pixels.sourceIdentity(), pixels.projectionCode(), epoch.captureStable());
    }

    @Test void explicitPreciseWorkflowKeepsItsOriginalMoveUntilPublicationAndThroughBack() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var fixture = V022LiveBPreviewServiceTest.fiveNodeFixture();
        var service = new LiveBPreviewService();
        var base = V022LiveBPreviewServiceTest.config(TrackerMode.PROBABILISTIC);
        var config = new AlignmentConfig(base.heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES), base.cleanup());
        var raster = croppedOriginalRaster(new VisibleSourceEpoch());
        var capture = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> capture[0] = service.capture(fixture.dataSet(), fixture.selection(), raster, config, true));
        var computed = service.compute(capture[0], CancellationProbe.NONE);
        var choices = service.adaptChoices(computed, point -> ProjectionRegistry.getProjection().latlon2eastNorth(
            new org.openstreetmap.josm.data.coor.LatLon(point.latitudeDegrees(), point.longitudeDegrees())));
        var workers = new ArrayDeque<Runnable>();
        var publications = new java.util.concurrent.ConcurrentLinkedQueue<Runnable>();
        var workflow = new LegacyRefinementWorkflow[1];
        var reviewOwner = new ModernReviewRoot[1];
        var sourceNodes = List.copyOf(fixture.selection().way().getNodes());
        var sourceCoordinates = sourceNodes.stream().map(node -> node.getCoor()).toList();
        DiagnosticsRegistry.setLastBundle(null);
        SwingUtilities.invokeAndWait(() -> {
            var review = ModernReviewRoot.fromFullChoices(fixture.dataSet(), fixture.selection(), config, choices, null, () -> {});
            reviewOwner[0] = review;
            workflow[0] = new LegacyRefinementWorkflow(review, null, review::select, display -> {}, status -> {}, workers::add,
                publications::add, (request, work) -> { throw new AssertionError("Covered selected source must not be recaptured"); });
            workflow[0].enableNativeRuntimeDiagnostics(
                choice -> new Format15Bundle("synthetic", "a".repeat(64), "b".repeat(64),
                    Map.of("summary.txt", Format15Artifact.text("summary.txt","synthetic original root"))),
                choice -> new Format15Bundle("synthetic", "a".repeat(64), "b".repeat(64),
                    Map.of("summary.txt", Format15Artifact.text("summary.txt","synthetic original root"))));
            workflow[0].refine(TrackerMode.CORRIDOR_AWARE, AlignmentMode.PRECISE_SHAPE);
        });
        try {
            workers.remove().run();
            SwingUtilities.invokeAndWait(() -> publications.remove().run());
            var original = new java.util.concurrent.atomic.AtomicReference<RefinementModels.Stage>();
            SwingUtilities.invokeAndWait(() -> {
                original.set(workflow[0].currentStage());
                assertEquals(AlignmentMode.MOVE_EXISTING_NODES, workflow[0].effectiveMode());
                assertEquals(sourceNodes, fixture.selection().way().getNodes());
            });
            workers.remove().run();
            SwingUtilities.invokeAndWait(() -> publications.remove().run());
            var result = new java.util.concurrent.atomic.AtomicReference<RefinementModels.Stage>();
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(AlignmentMode.PRECISE_SHAPE, workflow[0].effectiveMode(), workflow[0].computationEvidence());
                var precise = workflow[0].currentStage();
                result.set(precise);
                assertEquals(sourceNodes, fixture.selection().way().getNodes());
                int calls = workflow[0].actualNativeCalls();
                clickRefinementControl(workflow[0].controls(), "undo");
                assertEquals(AlignmentMode.MOVE_EXISTING_NODES, workflow[0].effectiveMode());
                assertSame(original.get(), workflow[0].currentStage());
                assertEquals(calls, workflow[0].actualNativeCalls());
            });
            var archive = diagnosticsDirectory.resolve("back-to-move.zip");
            DiagnosticsRegistry.writeLatest(archive.toFile());
            var exported = Format15ArchiveReader.read(archive);
            var lineage = RefinementLineageCodec.readBound(new Format15Bundle(exported.buildIdentity(),
                exported.sourceIdentityHash(),exported.parameterHash(),exported.artifacts()),original.get().id(),original.get().selected()).orElseThrow(
                    () -> new AssertionError(workflow[0].computationEvidence() + " " + exported.artifacts().keySet()));
            assertEquals(AlignmentMode.MOVE_EXISTING_NODES,lineage.effectiveMode(original.get().id()));
            assertEquals(AlignmentMode.PRECISE_SHAPE,lineage.effectiveMode(result.get().id()));
            assertEquals(result.get().id(),lineage.latestPublication().orElseThrow().resultingSelection().stage());
            SwingUtilities.invokeAndWait(() -> workflow[0].refine(TrackerMode.PROBABILISTIC, AlignmentMode.PRECISE_SHAPE));
            workers.remove().run();
            SwingUtilities.invokeAndWait(() -> {
                workflow[0].cancel();
                publications.remove().run();
                assertSame(original.get(),workflow[0].currentStage());
                assertEquals(AlignmentMode.MOVE_EXISTING_NODES,workflow[0].effectiveMode());
            });
            var refusedFile = diagnosticsDirectory.resolve("cancelled-precise-while-move-displayed.zip");
            DiagnosticsRegistry.writeLatest(refusedFile.toFile());
            var refused = Format15ArchiveReader.read(refusedFile);
            var failedLineage = RefinementLineageCodec.read(refused.artifact(RefinementLineageCodec.ARTIFACT).orElseThrow());
            var last = failedLineage.latestPublication().orElseThrow().diagnostic();
            assertEquals(RefinementAttemptDiagnostics.Cause.CANCELLED,last.cause());
            assertEquals(TrackerMode.PROBABILISTIC,last.binding().ticket().engine());
            assertTrue(last.binding().ticket().preciseTransition());
            assertEquals(AlignmentMode.PRECISE_SHAPE,last.binding().ticket().mode());
            assertEquals(result.get().id(),failedLineage.stages().get(1).id());
            assertEquals(AlignmentMode.MOVE_EXISTING_NODES,failedLineage.effectiveMode(original.get().id()));
            assertTrue(refused.artifact("applied-geographic.csv").isEmpty());
            SwingUtilities.invokeAndWait(() -> {
                int calls = workflow[0].actualNativeCalls();
                clickRefinementControl(workflow[0].controls(), "redo");
                assertSame(result.get(),workflow[0].currentStage());
                assertEquals(calls,workflow[0].actualNativeCalls());
                workflow[0].refine(TrackerMode.PROBABILISTIC);
            });
            workers.remove().run();
            SwingUtilities.invokeAndWait(publications.remove());
            var b = new java.util.concurrent.atomic.AtomicReference<RefinementModels.Stage>();
            SwingUtilities.invokeAndWait(() -> {
                b.set(workflow[0].currentStage());
                assertEquals(RefinementModels.StageKind.REFINE_B,b.get().kind(),workflow[0].computationEvidence());
                assertEquals(AlignmentMode.PRECISE_SHAPE,workflow[0].effectiveMode());
                assertSame(result.get().targetAuthority().orElseThrow(),b.get().targetAuthority().orElseThrow());
                assertFalse(b.get().invocation().orElseThrow().ticket().preciseTransition());
                workflow[0].smooth(org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls.Strength.MEDIUM);
            });
            int callsBeforeSmoothing = workflow[0].actualNativeCalls();
            workers.remove().run();
            SwingUtilities.invokeAndWait(publications.remove());
            var medium = new java.util.concurrent.atomic.AtomicReference<RefinementModels.Stage>();
            SwingUtilities.invokeAndWait(() -> {
                medium.set(workflow[0].currentStage());
                assertEquals(RefinementModels.StageKind.SMOOTH,medium.get().kind(),workflow[0].computationEvidence());
                assertSame(b.get().targetAuthority().orElseThrow(),medium.get().targetAuthority().orElseThrow());
                workflow[0].smooth(org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls.Strength.STRONG);
            });
            workers.remove().run();
            SwingUtilities.invokeAndWait(publications.remove());
            var strongResult = new java.util.concurrent.atomic.AtomicReference<RefinementModels.Stage>();
            SwingUtilities.invokeAndWait(() -> {
                var strong = workflow[0].currentStage();
                strongResult.set(strong);
                assertEquals(RefinementModels.StageKind.SMOOTH,strong.kind(),workflow[0].computationEvidence());
                assertEquals(AlignmentMode.PRECISE_SHAPE,workflow[0].effectiveMode());
                assertEquals(medium.get().id(),strong.invocation().orElseThrow().ticket().parent());
                assertEquals(Optional.of(b.get().id()),strong.parent());
                assertEquals(callsBeforeSmoothing,workflow[0].actualNativeCalls());
                assertEquals(sourceNodes,fixture.selection().way().getNodes());
            });
            var smoothFile = diagnosticsDirectory.resolve("smoothing-replacement.zip");
            DiagnosticsRegistry.writeLatest(smoothFile.toFile());
            var smoothArchive = Format15ArchiveReader.read(smoothFile);
            var smoothLineage = RefinementLineageCodec.read(smoothArchive.artifact(RefinementLineageCodec.ARTIFACT).orElseThrow());
            var observed = smoothLineage.mixedHistory().orElseThrow().invocations().get(strongResult.get().id());
            assertEquals(medium.get().id(),observed.ticket().parent());
            assertTrue(smoothLineage.stages().stream().noneMatch(stage -> stage.id().equals(medium.get().id())));
            assertEquals(AlignmentMode.PRECISE_SHAPE,smoothLineage.effectiveMode(strongResult.get().id()));
            var untouched = smoothArchive.artifact(RefinementLineageCodec.ARTIFACT).orElseThrow();
            var smoothBundle = new Format15Bundle(smoothArchive.buildIdentity(),smoothArchive.sourceIdentityHash(),
                smoothArchive.parameterHash(),smoothArchive.artifacts());
            assertTrue(RefinementLineageCodec.readBound(smoothBundle,strongResult.get().id(),strongResult.get().selected()).isPresent());
            var json = new String(untouched.bytes(),java.nio.charset.StandardCharsets.UTF_8);
            var rootSettings = smoothLineage.mixedHistory().orElseThrow().original().settingsHash();
            var alterations = List.of(
                json.replace("\"parentPreviewIdentity\":\"" + observed.parentPreviewIdentity() + "\"",
                    "\"parentPreviewIdentity\":\"" + "f".repeat(64) + "\""),
                json.replace(rootSettings,"e".repeat(64)),
                json.replace(medium.get().id().value().toString(),"52f47c57-170f-4879-b8da-5b201eb200f9")
            );
            for (var altered : alterations) {
                assertNotEquals(json,altered);
                var artifacts = new LinkedHashMap<>(smoothArchive.artifacts());
                artifacts.put(RefinementLineageCodec.ARTIFACT,Format15Artifact.text(RefinementLineageCodec.ARTIFACT,altered));
                var counterfeit = new Format15Bundle(smoothArchive.buildIdentity(),smoothArchive.sourceIdentityHash(),
                    smoothArchive.parameterHash(),artifacts);
                assertThrows(IllegalArgumentException.class,() -> RefinementLineageCodec.readBound(
                    counterfeit,strongResult.get().id(),strongResult.get().selected()));
            }
            SwingUtilities.invokeAndWait(() -> {
                clickRefinementControl(workflow[0].controls(), "undo");
                assertSame(b.get(),workflow[0].currentStage());
                clickRefinementControl(workflow[0].controls(), "undo");
                assertSame(result.get(),workflow[0].currentStage());
                clickRefinementControl(workflow[0].controls(), "undo");
            });
            SwingUtilities.invokeAndWait(() -> {
                var precise = result.get();
                int calls = workflow[0].actualNativeCalls();
                clickRefinementControl(workflow[0].controls(), "redo");
                assertSame(precise, workflow[0].currentStage());
                assertEquals(calls, workflow[0].actualNativeCalls());
                var plan = workflow[0].currentNative().orElseThrow().plan();
                assertSame(precise.targetAuthority().orElseThrow().receipt().snapshot(),plan.before());
                assertTrue(plan.before().closure().removableExistingNodeKeys().isEmpty());
                assertRefusesUnapprovedPreciseShapeEdits(plan);
                var way = fixture.selection().way();
                var history = org.openstreetmap.josm.data.UndoRedoHandler.getInstance();
                try {
                    if (!workflow[0].canApplyNative()) workflow[0].confirm();
                    var command = workflow[0].command();
                    history.add(command);
                    var editedNodes = List.copyOf(way.getNodes());
                    var editedCoordinates = editedNodes.stream().map(node -> node.getCoor()).toList();
                    assertEquals(plan.finalPreviewWays().get(plan.selectedWayKey()),editedCoordinates.stream()
                        .map(point -> new GeographicPoint(point.lat(),point.lon())).toList());
                    assertTrue(editedNodes.size() > sourceNodes.size(), "Native Precise output must insert shape points");
                    assertEquals(sourceNodes,editedNodes.stream().filter(sourceNodes::contains).toList());
                    assertEquals(sourceCoordinates.get(0),editedCoordinates.get(0));
                    assertEquals(sourceCoordinates.get(sourceCoordinates.size() - 1),editedCoordinates.get(editedCoordinates.size() - 1));
                    assertSame(command,history.getLastCommand());
                    history.undo();
                    assertEquals(sourceNodes,way.getNodes());
                    assertEquals(sourceCoordinates,way.getNodes().stream().map(node -> node.getCoor()).toList());
                    assertFalse(fixture.dataSet().isModified());
                    history.redo();
                    assertEquals(editedNodes,way.getNodes());
                    assertEquals(editedCoordinates,way.getNodes().stream().map(node -> node.getCoor()).toList());
                    history.undo();
                    var incident = new org.openstreetmap.josm.data.osm.Way();
                    var other = new org.openstreetmap.josm.data.osm.Node(new org.openstreetmap.josm.data.coor.LatLon(.00002,.00002));
                    fixture.dataSet().addPrimitive(other);
                    incident.setNodes(List.of(sourceNodes.get(2),other));
                    fixture.dataSet().addPrimitive(incident);
                    assertThrows(IllegalStateException.class,history::redo);
                    assertEquals(sourceNodes,way.getNodes());
                    assertEquals(sourceCoordinates,way.getNodes().stream().map(node -> node.getCoor()).toList());
                } finally {history.clean(fixture.dataSet());}
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> { workflow[0].close(); reviewOwner[0].close(); });
            DiagnosticsRegistry.setLastBundle(null);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"source", "dispose"})
    void latePreciseResultCannotPublishAfterTheReviewLosesOwnership(String change) throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var fixture = V022LiveBPreviewServiceTest.fiveNodeFixture();
        var service = new LiveBPreviewService();
        var base = V022LiveBPreviewServiceTest.config(TrackerMode.PROBABILISTIC);
        var config = new AlignmentConfig(base.heatmap().withAlignmentMode(AlignmentMode.MOVE_EXISTING_NODES),base.cleanup());
        var epoch = new VisibleSourceEpoch();
        var capture = new LiveBPreviewService.Captured[1];
        SwingUtilities.invokeAndWait(() -> capture[0] = service.capture(
            fixture.dataSet(),fixture.selection(),croppedOriginalRaster(epoch),config,true));
        var computed = service.compute(capture[0],CancellationProbe.NONE);
        var choices = service.adaptChoices(computed,point -> ProjectionRegistry.getProjection().latlon2eastNorth(
            new org.openstreetmap.josm.data.coor.LatLon(point.latitudeDegrees(),point.longitudeDegrees())));
        var workers = new java.util.concurrent.ConcurrentLinkedQueue<Runnable>();
        var publications = new java.util.concurrent.ConcurrentLinkedQueue<Runnable>();
        var workflow = new LegacyRefinementWorkflow[1];
        var review = new ModernReviewRoot[1];
        var published = new ArrayList<AlignmentEditPlan>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                review[0] = ModernReviewRoot.fromFullChoices(fixture.dataSet(),fixture.selection(),config,choices,null,() -> {});
                workflow[0] = new LegacyRefinementWorkflow(review[0],null,review[0]::select,
                    display -> display.nativeReview().ifPresent(plan -> published.add(plan.plan())),status -> {},
                    workers::add,publications::add,(request,work) -> { throw new AssertionError("Original source should cover refinement"); });
                workflow[0].refine(TrackerMode.CORRIDOR_AWARE,AlignmentMode.PRECISE_SHAPE);
            });
            workers.remove().run();
            SwingUtilities.invokeAndWait(publications.remove());
            workers.remove().run();
            var entry = workflow[0].firstNativeEntry().toCompletableFuture().join();
            assertTrue(entry.workerReturned());
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(workflow[0].atRoot());
                var originalPlan = published.get(0);
                assertSame(capture[0].network(),originalPlan.before());
                assertEquals(List.of(originalPlan),published);
                if ("dispose".equals(change)) workflow[0].close();
                else epoch.sourceChanged();
                publications.remove().run();
                assertTrue(workflow[0].atRoot());
                assertEquals(List.of(originalPlan),published);
                assertFalse(fixture.dataSet().isModified());
                if ("dispose".equals(change)) assertEquals(0,workflow[0].ownedBytes());
                else assertEquals(RefinementAttemptDiagnostics.Cause.STALE,workflow[0].latestAttemptDiagnostics().orElseThrow().cause());
            });
            assertTrue(entry.settlement().toCompletableFuture().isDone());
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (workflow[0] != null) workflow[0].close();
                if (review[0] != null) review[0].close();
            });
            while (!workers.isEmpty()) workers.remove().run();
            while (!publications.isEmpty()) SwingUtilities.invokeAndWait(publications.remove());
        }
    }

    private static void assertRefusesUnapprovedPreciseShapeEdits(AlignmentEditPlan plan) {
        var beforeWay = (DetachedWay) plan.before().primitives().get(plan.selectedWayKey());
        var afterWay = (DetachedWay) plan.after().primitives().get(plan.selectedWayKey());
        var values = new LinkedHashMap<>(plan.after().primitives());
        var watches = new LinkedHashMap<>(plan.after().incomingReferrerWatches());
        var interior = beforeWay.nodeKeys().get(plan.selectedRange().firstIndex() + 1);
        var reduced = afterWay.nodeKeys().stream().filter(node -> !node.equals(interior)).toList();
        values.put(afterWay.key(),new DetachedWay(afterWay.key(),reduced,afterWay.tags(),false,true));
        values.remove(interior);
        watches.remove(interior);
        var removal = assertThrows(IllegalArgumentException.class, () -> replaceProposedGraph(plan,values,watches));
        assertTrue(removal.getMessage().contains("omits an unauthorized primitive"),removal::getMessage);

        values.clear();values.putAll(plan.after().primitives());
        var endpoint = (DetachedNode) values.get(beforeWay.nodeKeys().get(plan.selectedRange().firstIndex()));
        var moved = new GeographicPoint(endpoint.coordinate().latitudeDegrees() + .000001,endpoint.coordinate().longitudeDegrees());
        values.put(endpoint.key(),new DetachedNode(endpoint.key(),moved,endpoint.tags(),false,true));
        var protectedMove = assertThrows(IllegalArgumentException.class,
            () -> replaceProposedGraph(plan,values,plan.after().incomingReferrerWatches()));
        assertTrue(protectedMove.getMessage().contains("movement authority"),protectedMove::getMessage);
    }

    private static AlignmentEditPlan replaceProposedGraph(AlignmentEditPlan plan,
            Map<PrimitiveKey,DetachedPrimitive> values,Map<PrimitiveKey,Set<PrimitiveKey>> watches) {
        var previous = plan.after();
        var after = new NetworkSnapshot(previous.snapshotId(),previous.role(),previous.datasetIdentity(),
            previous.sourceGeneration(),previous.closure(),values,watches,previous.semanticWitness());
        var way = (DetachedWay) after.primitives().get(plan.selectedWayKey());
        var preview = way.nodeKeys().stream().map(key -> ((DetachedNode) after.primitives().get(key)).coordinate()).toList();
        return new AlignmentEditPlan(plan.selectedWayKey(),plan.selectedRange(),plan.before(),after,plan.metricFrame(),
            plan.permissions(),plan.settingsHash(),plan.evidenceHash(),plan.parameterHash(),plan.routeIdentity(),
            Map.of(plan.selectedWayKey(),preview),plan.validation());
    }

    private static void clickRefinementControl(java.awt.Container panel, String name) {
        for (var child : panel.getComponents()) {
            if (child instanceof javax.swing.JButton button && name.equals(button.getName())) {
                button.doClick();
                return;
            }
            if (child instanceof java.awt.Container nested) clickRefinementControl(nested, name);
        }
    }

    @Test void nativeRootSupportsHistoryWithoutLegacyInference() throws Exception {
        Config.setPreferencesInstance(new MemoryPreferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        var service=new LiveBPreviewService();
        for(var engine:List.of(TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC))for(var mode:AlignmentMode.values()) {
            var fixture=V022LiveBPreviewServiceTest.fiveNodeFixture();
            var base=V022LiveBPreviewServiceTest.config(engine);
            var config=new AlignmentConfig(base.heatmap().withAlignmentMode(mode),base.cleanup());
            var epoch = new VisibleSourceEpoch();
            var raster = croppedOriginalRaster(epoch);
            var capture=new LiveBPreviewService.Captured[1];
            SwingUtilities.invokeAndWait(()->capture[0]=service.capture(fixture.dataSet(),fixture.selection(),raster,config,true));
            var computed=service.compute(capture[0],CancellationProbe.NONE);
            assertProducedEvidenceProof(computed);
            var choices=service.adaptChoices(computed,g->ProjectionRegistry.getProjection().latlon2eastNorth(new org.openstreetmap.josm.data.coor.LatLon(g.latitudeDegrees(),g.longitudeDegrees())));
            assertFalse(choices.isEmpty());
            var review=new ModernReviewRoot[1];
            SwingUtilities.invokeAndWait(()->{
                review[0]=ModernReviewRoot.fromFullChoices(fixture.dataSet(),fixture.selection(),config,choices,null,()->{});
                review[0].select(choices.get(choices.size()-1).candidate());
            });
            try(var memory=AttemptMemoryLedger.production().rootOwner()) {
                var work=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,memory);
                try(var prepared=new ModernRefinementBootstrap().complete(review[0],work)) {
                    assertSame(capture[0].network(),prepared.root().authority().network());
                    assertSame(computed.request(),prepared.root().authority().request());
                    assertEquals(engine,prepared.root().stage().engine());
                    assertEquals("ROOT_NATIVE",prepared.root().stage().kind().name());
                    assertSame(capture[0].originalReceipt().orElseThrow(),prepared.root().receipt());
                    assertTrue(prepared.memory().retainIfAbsent(capture[0]).bytes()>=(long)raster.width()*raster.height()*4,"Original native raster owner must be admitted");
                    assertDoesNotThrow(()->prepared.memory().retainIfAbsent(computed),"Actual native owner must be admitted");
                    var selected=prepared.root().stage().candidates().stream().filter(c->c.id().equals(prepared.root().stage().selected())).findFirst().orElseThrow();
                    assertOriginalNativeAcquisitionAuthority(prepared,selected,review[0],work,computed);
                    assertEquals(choices.get(choices.size()-1).localRouteIndex(),selected.payload().rootReviewState().orElseThrow().fullRouteIndex().orElseThrow());
                    assertEquals(mode,prepared.root().authority().request().geometryMode());
                    assertSame(capture[0].network(),selected.payload().nativeReview().orElseThrow().plan().before());
                    if (mode == AlignmentMode.MOVE_EXISTING_NODES) {
                        var target = new java.util.concurrent.atomic.AtomicReference<Accounted<LiveBPreviewService.PreciseRefinementCapture>>();
                        var bootstrap = new ModernRefinementBootstrap();
                        SwingUtilities.invokeAndWait(() -> target.set(bootstrap.captureForPrecise(review[0], TrackerMode.PROBABILISTIC, work)));
                        try (var owner = target.get().owner();
                                var precisePrepared = bootstrap.complete(review[0], work, (request, context) -> {
                                    throw new AssertionError("Preparing live authority must preserve the original raster");
                                }, target.get().value())) {
                            var root = precisePrepared.root();
                            var preciseParent = root.stage().candidates().get(0);
                            var bound = new java.util.concurrent.atomic.AtomicReference<RefinementOperationBinding>();
                            SwingUtilities.invokeAndWait(() -> {
                                try (var session = liveSession(root)) {
                                    var ticket = session.begin(TrackerMode.PROBABILISTIC, AlignmentMode.PRECISE_SHAPE);
                                    bound.set(RefinementOperationBinding.switchToPrecise(session, root.authority(),
                                        root.stage(), ticket, target.get().value(), work));
                                }
                            });
                            var binding = bound.get();
                            assertSame(preciseParent, binding.parent());
                            assertEquals(AlignmentMode.MOVE_EXISTING_NODES, binding.sourceMode());
                            assertSame(binding.receipt().snapshot(), binding.targetNetwork());
                            assertThrows(IllegalArgumentException.class, () -> {
                                var originalPlan = LegacyRootAuthorityCaptureTest.insertionPlan(root.receipt());
                                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.LiveNetworkSnapshotValidator(
                                    root.receipt(), originalPlan, root.receipt().snapshot()::sourceGeneration);
                            });
                            var targetReceipt = binding.receipt();
                            var insertion = LegacyRootAuthorityCaptureTest.insertionPlan(targetReceipt);
                            var validator = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.LiveNetworkSnapshotValidator(
                                targetReceipt, insertion, targetReceipt.snapshot()::sourceGeneration);
                            SwingUtilities.invokeAndWait(() -> fixture.dataSet().update(() ->
                                validator.validateLocked(fixture.dataSet(), insertion, true)));
                            var parent = new ParentReferenceBinder().bind(binding);
                            var plan = RefinementSourcePlanner.plan(binding.ticket(), precisePrepared.settings(), parent);
                            try (var acquisition = memory.child("precise-native-root-evidence")) {
                                var evidence = RefinementAcquisition.captureVisible(plan, raster, plan.requests().get(0).mapping(),
                                    CancellationProbe.NONE, acquisition).value().evidence();
                                var request = parent.request(TrackerMode.PROBABILISTIC, evidence, root.authority().request().budgets(), 1);
                                assertEquals(AlignmentMode.PRECISE_SHAPE, request.geometryMode());
                                assertEquals(binding.targetNetwork().canonicalHash(), request.networkContentHash());
                                assertDoesNotThrow(() -> parent.requireBinding(request, evidence, binding.targetNetwork(), CancellationProbe.NONE));
                                assertThrows(IllegalArgumentException.class,
                                    () -> parent.requireBinding(request, evidence, root.authority().network(), CancellationProbe.NONE));
                                var foreign = new NetworkSnapshot(binding.targetNetwork().snapshotId(), SnapshotRole.CAPTURED_BEFORE,
                                    binding.targetNetwork().datasetIdentity(), binding.targetNetwork().sourceGeneration(), binding.targetNetwork().closure(),
                                    binding.targetNetwork().primitives(), binding.targetNetwork().incomingReferrerWatches(), binding.targetNetwork().semanticWitness());
                                assertEquals(binding.targetNetwork().canonicalHash(), foreign.canonicalHash());
                                assertThrows(IllegalArgumentException.class,
                                    () -> parent.requireBinding(request, evidence, foreign, CancellationProbe.NONE));
                            }
                        }
                    }
                    var workers=new java.util.concurrent.LinkedBlockingQueue<Runnable>();
                    var publications=new java.util.concurrent.LinkedBlockingQueue<Runnable>();
                    var workflow=new LegacyRefinementWorkflow[1];
                    var captures=new java.util.concurrent.atomic.AtomicInteger();
                    SwingUtilities.invokeAndWait(()->{
                        workflow[0]=new LegacyRefinementWorkflow(review[0],null,review[0]::select,display->{},status->{},workers::add,publications::add,(request,context)->{captures.incrementAndGet();throw new AssertionError("Covered original native raster must not paint");});
                        workflow[0].refine(engine==TrackerMode.CORRIDOR_AWARE?TrackerMode.PROBABILISTIC:TrackerMode.CORRIDOR_AWARE);
                    });
                    try {
                        for(int i=0;i<4&&workflow[0].busy();i++) {
                            var worker=workers.poll();assertNotNull(worker);worker.run();
                            SwingUtilities.invokeAndWait(()->{var publication=publications.poll();assertNotNull(publication);publication.run();});
                        }
                        SwingUtilities.invokeAndWait(()->{
                            assertFalse(workflow[0].busy());assertNotNull(workflow[0].currentStage());
                            assertTrue(workflow[0].actualNativeCalls()>0,"Native root refinement must reach actual requested inference");
                            assertEquals(0,captures.get());
                        });
                    } finally {SwingUtilities.invokeAndWait(workflow[0]::close);}
                    var retainedSource=selected.payload().nativeReview().orElseThrow().retainedSources().values().iterator().next();
                    var hashProof=registeredOriginalProof(prepared.root().authority(),selected,retainedSource,work).orElseThrow();
                    epoch.sourceChanged();assertThrows(IllegalStateException.class,prepared.source()::requireCurrent);
                    assertThrows(IllegalStateException.class,()->hashProof.requireMatches(prepared.root().authority(),retainedSource.evidence(),retainedSource,work));
                    assertThrows(IllegalStateException.class,()->prepared.root().authority().requireSelectedAcquisitionEvidence(selected,retainedSource));
                    assertThrows(IllegalStateException.class,()->registeredOriginalHash(prepared.root().authority(),selected,retainedSource,work));
                    prepared.close();assertThrows(IllegalArgumentException.class,()->prepared.root().authority().requireSelectedAcquisitionEvidence(selected,retainedSource));
                    assertThrows(IllegalArgumentException.class,()->registeredOriginalHash(prepared.root().authority(),selected,retainedSource,work));
                    assertThrows(IllegalArgumentException.class,()->hashProof.requireMatches(prepared.root().authority(),retainedSource.evidence(),retainedSource,work));
                }
            } finally {SwingUtilities.invokeAndWait(review[0]::close);}
        }
    }
    private static void assertProducedEvidenceProof(LiveBPreviewService.Computed run) {
        var proof=run.producedEvidenceProof().orElseThrow();var e=run.evidence();var r=run.request();var o=run.options();
        try(var memory=AttemptMemoryLedger.production().rootOwner()) {
            var work=new GeometryWorkContext(256,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,memory);
            assertEquals(r.evidenceContentHash(),proof.requireMatches(run,work));assertEquals(8,work.visits(),"Production proof reuse has constant charged metadata work");
            assertEquals(r.evidenceContentHash(),proof.requireMatches(run.withSettingsResolution("{}").withSourceAttempts(List.of()).withCorridorReceipt(run.corridorReceipt()),work));
            var cloned=new EvidenceSnapshot(e.snapshotId(),e.coordinateFrame(),e.transform(),e.resolution(),e.decisionRegion(),e.evidenceRegion(),e.fields(),e.resampling(),e.sourceIdentity());
            var request=new TraceRequest(r.selectedWayKey(),r.selectedRange(),r.engine(),r.geometryMode(),r.permissions(),r.budgets(),r.evidenceSnapshotId(),r.evidenceContentHash(),r.networkSnapshotId(),r.networkContentHash(),r.settingsHash(),r.parameterHash(),r.samplerId(),r.configuredSampleStepMeters(),r.profileChainage(),r.evidenceResolution(),r.corridorInput(),r.disconnectionSource());
            var options=new ModernTracePipeline.Options(o.fieldName(),o.cleanup(),o.sourceTier(),o.mappingPreference());
            for(var foreign:List.<java.util.function.Supplier<LiveBPreviewService.Computed>>of(
                ()->proofCopy(run,run.captured().withOriginalReceipt(run.captured().originalReceipt().orElseThrow()),e,r,run.pipeline(),run.intervalBatch(),o),
                ()->proofCopy(run,run.captured(),cloned,r,run.pipeline(),run.intervalBatch(),o),
                ()->proofCopy(run,run.captured(),e,request,run.pipeline(),run.intervalBatch(),o),
                ()->proofCopy(run,run.captured(),e,r,run.pipeline(),run.intervalBatch(),options)))
                assertThrows(IllegalArgumentException.class,()->proof.requireMatches(foreign.get(),work));
            if(run.pipeline()!=null)assertThrows(IllegalArgumentException.class,()->proof.requireMatches(proofCopy(run,run.captured(),e,r,new ModernTracePipeline.Result(run.pipeline().inference(),run.pipeline().routes()),null,o),work));
            else {
                var b=run.intervalBatch();var clone=new IntervalTraceBatch(b.fullRequest(),b.evidence(),b.network(),b.partition(),b.runs(),b.options(),run.captured().specification());
                assertThrows(IllegalArgumentException.class,()->proof.requireMatches(proofCopy(run,run.captured(),e,r,null,clone,o),work));
            }
            var cancelled=new GeometryWorkContext(256,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,()->{throw new java.util.concurrent.CancellationException();},memory);
            assertThrows(java.util.concurrent.CancellationException.class,()->proof.requireMatches(run,cancelled));assertEquals(0,cancelled.visits());
            var refused=new GeometryWorkContext(0,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,memory);
            assertThrows(GeometryWorkContext.LimitReached.class,()->proof.requireMatches(run,refused));assertEquals(0,refused.visits());
            assertTrue(new LiveBPreviewService.Computed(run.captured(),e,r,run.pipeline(),o,run.counters(),run.intervalBatch(),run.settingsResolutionJson(),List.of(),run.legacyB(),run.corridorReceipt()).producedEvidenceProof().isEmpty(),"Compatibility data cannot mint a traversal proof");
        }
    }
    private static LiveBPreviewService.Computed proofCopy(LiveBPreviewService.Computed run,LiveBPreviewService.Captured capture,EvidenceSnapshot evidence,TraceRequest request,ModernTracePipeline.Result pipeline,IntervalTraceBatch batch,ModernTracePipeline.Options options) {
        return new LiveBPreviewService.Computed(capture,evidence,request,pipeline,options,run.counters(),batch,run.settingsResolutionJson(),List.of(),run.legacyB(),run.corridorReceipt(),run.producedEvidenceProof());
    }
    private static void assertOriginalNativeAcquisitionAuthority(PreparedRefinementRoot prepared,RefinementModels.Candidate selected,
            ModernReviewRoot review,GeometryWorkContext work,LiveBPreviewService.Computed computed) throws Exception {
        var root=prepared.root().authority();var nativeReview=selected.payload().nativeReview().orElseThrow();
        var source=nativeReview.retainedSources().values().iterator().next();var evidence=source.evidence();
        assertDoesNotThrow(()->root.requireSelectedAcquisitionEvidence(selected,source));
        var lookupWork=new GeometryWorkContext(8_000_000,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,prepared.memory());
        var actualOwner=computed.productionRuns().stream().filter(run->run.evidence()==evidence).findFirst().orElseThrow();
        assertEquals(Optional.of(actualOwner.request().evidenceContentHash()),registeredOriginalHash(root,selected,source,lookupWork));
        assertTrue(lookupWork.counters().get(GeometryWorkContext.Kind.BIND)>0);assertEquals(0L,lookupWork.counters().get(GeometryWorkContext.Kind.HASH));
        var proof=registeredOriginalProof(root,selected,source,lookupWork).orElseThrow();
        assertEquals(actualOwner.request().evidenceContentHash(),proof.requireMatches(root,evidence,source,lookupWork));
        assertEquals(0L,lookupWork.counters().get(GeometryWorkContext.Kind.HASH),"Both consumers reuse only the producer's actual immutable hash");
        var sameValues=new EvidenceSnapshot(evidence.snapshotId(),evidence.coordinateFrame(),evidence.transform(),evidence.resolution(),evidence.decisionRegion(),evidence.evidenceRegion(),evidence.fields(),evidence.resampling(),evidence.sourceIdentity());
        assertThrows(IllegalArgumentException.class,()->proof.requireMatches(root,sameValues,source,lookupWork));
        var copyRoot=RefinementRootAuthority.class.getDeclaredMethod("withRetainedFacts",Map.class);copyRoot.setAccessible(true);
        var foreignRoot=(RefinementRootAuthority)copyRoot.invoke(root,Map.of());
        assertThrows(IllegalArgumentException.class,()->proof.requireMatches(foreignRoot,evidence,source,lookupWork));
        var exhausted=new GeometryWorkContext(0,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,prepared.memory());
        assertThrows(GeometryWorkContext.LimitReached.class,()->proof.requireMatches(root,evidence,source,exhausted));
        var cancelled=new GeometryWorkContext(256,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,()->{throw new java.util.concurrent.CancellationException();},prepared.memory());
        assertThrows(java.util.concurrent.CancellationException.class,()->proof.requireMatches(root,evidence,source,cancelled));
        var foreign=new EvidenceSnapshot(evidence.snapshotId(),evidence.coordinateFrame(),evidence.transform(),evidence.resolution(),
            evidence.decisionRegion(),evidence.evidenceRegion(),evidence.fields(),evidence.resampling(),evidence.sourceIdentity()+"/foreign-owner");
        assertThrows(IllegalArgumentException.class,()->root.requireAcquisitionEvidence(foreign),"Same dimensions/axes/geometry never authorize a foreign source");
        for(int forgedKind=0;forgedKind<3;forgedKind++) {
        var receipt=forgedKind==1?Optional.of(new VisibleSourceEpoch().captureStable()):source.visibleReceipt();
        var suppliedEvidence=forgedKind==2?new EvidenceSnapshot(evidence.snapshotId(),evidence.coordinateFrame(),evidence.transform(),evidence.resolution(),
            evidence.decisionRegion(),evidence.evidenceRegion(),evidence.fields(),evidence.resampling(),evidence.sourceIdentity()):evidence;
        if(forgedKind==2){work.reserveOn(prepared.memory(),"test-foreign-original-snapshot",source.backingBytes()).adopt(suppliedEvidence);assertEquals(evidence.canonicalHash(),suppliedEvidence.canonicalHash());}
        var fake=RetainedSmoothingSource.fromOriginalConversion(source.source(),source.intensityMode(),source.fieldName(),suppliedEvidence,
            source.referenceTransform(),source.referenceWidth(),source.referenceHeight(),source.backingBytes(),()->{},source.imageOwnershipIdentity(),
            source.inputByteHash(),source.generation(),receipt,source.legacyDisposition(),source.inputHashProtocol(),work,prepared.memory());
        var forgedReview=new RefinementPayload.NativeReview(nativeReview.plan(),nativeReview.quality(),nativeReview.operation(),nativeReview.sources(),
            nativeReview.retainedParentSections(),Map.of(source.source(),fake),nativeReview.sourceSpans(),nativeReview.finalPointIds(),nativeReview.smoothingReceipt());
        var payload=RefinementPayload.captureNative(review.originalResult(),selected.payload(),forgedReview,RefinementLimits.defaults().maxPayloadBytes())
            .withRootReviewState(selected.payload().rootReviewState().orElseThrow());
        var forged=new RefinementModels.Candidate(selected.id(),payload,selected.correspondence(),selected.immutableIdentity(),selected.nativeCandidateId(),selected.sourcePalette());
        assertThrows(IllegalArgumentException.class,()->root.requireSelectedAcquisitionEvidence(forged,fake),"A constructed descriptor and matching candidate alias cannot create original acquisition authority");
        assertThrows(IllegalArgumentException.class,()->registeredOriginalHash(root,forged,fake,lookupWork));
        assertThrows(IllegalArgumentException.class,()->proof.requireMatches(root,suppliedEvidence,fake,lookupWork));
        }
        var r=actualOwner.request();
        var foreignRequest=new TraceRequest(r.selectedWayKey(),r.selectedRange(),r.engine(),r.geometryMode(),r.permissions(),r.budgets(),
            r.evidenceSnapshotId(),r.evidenceContentHash(),r.networkSnapshotId()+"-foreign",r.networkContentHash(),r.settingsHash(),r.parameterHash(),
            r.samplerId(),r.configuredSampleStepMeters(),r.profileChainage(),r.evidenceResolution(),r.corridorInput(),r.disconnectionSource());
        var foreignOwner=new LiveBPreviewService.Computed(computed.captured(),evidence,foreignRequest,actualOwner.pipeline(),actualOwner.options(),
            actualOwner.counters(),actualOwner.intervalBatch(),actualOwner.settingsResolutionJson(),List.of());
        var register=RefinementRootAuthority.class.getDeclaredMethod("withNativeAcquisitions",LiveBPreviewService.Captured.class,Collection.class,Map.class,GeometryWorkContext.class,AttemptMemoryLedger.Owner.class,Map.class);
        register.setAccessible(true);
        var rejected=assertThrows(java.lang.reflect.InvocationTargetException.class,()->register.invoke(root,computed.captured(),computed.productionRuns(),Map.of(foreignOwner,source),work,prepared.memory(),new IdentityHashMap<>()));
        assertInstanceOf(IllegalArgumentException.class,rejected.getCause(),"A foreign request/owner cannot register an original acquisition");
        var otherReceipt=new org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture.CapturedSnapshot[1];
        SwingUtilities.invokeAndWait(()->otherReceipt[0]=org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot.NetworkSnapshotCapture.captureBound(review.dataSet(),computed.captured().specification()));
        assertThrows(IllegalArgumentException.class,()->computed.captured().withOriginalReceipt(otherReceipt[0]),"Another original receipt cannot replace the acquisition's captured snapshot identity");
        if(!evidence.sourceIdentity().equals(root.sourceIdentity())) {
            var clone=new EvidenceSnapshot(evidence.snapshotId(),evidence.coordinateFrame(),evidence.transform(),evidence.resolution(),evidence.decisionRegion(),
                evidence.evidenceRegion(),evidence.fields(),evidence.resampling(),evidence.sourceIdentity());
            assertEquals(evidence.canonicalHash(),clone.canonicalHash());
            assertThrows(IllegalArgumentException.class,()->root.requireAcquisitionEvidence(clone),"Even exact alternative hashes require the registered evidence object");
        }
    }
    @SuppressWarnings("unchecked")
    private static Optional<RefinementRootAuthority.OriginalEvidenceHashProof> registeredOriginalProof(RefinementRootAuthority root,RefinementModels.Candidate candidate,RetainedSmoothingSource source,GeometryWorkContext work) throws Exception {
        var method=RefinementRootAuthority.class.getDeclaredMethod("registeredOriginalEvidenceHashProof",RefinementModels.Candidate.class,RetainedSmoothingSource.class,GeometryWorkContext.class);method.setAccessible(true);
        try{return (Optional<RefinementRootAuthority.OriginalEvidenceHashProof>)method.invoke(root,candidate,source,work);}
        catch(java.lang.reflect.InvocationTargetException failure){if(failure.getCause() instanceof RuntimeException actual)throw actual;throw failure;}
    }
    @SuppressWarnings("unchecked")
    private static Optional<String> registeredOriginalHash(RefinementRootAuthority root,RefinementModels.Candidate candidate,RetainedSmoothingSource source,GeometryWorkContext work) throws Exception {
        var method=RefinementRootAuthority.class.getDeclaredMethod("registeredOriginalEvidenceHash",RefinementModels.Candidate.class,RetainedSmoothingSource.class,GeometryWorkContext.class);method.setAccessible(true);
        try{return (Optional<String>)method.invoke(root,candidate,source,work);}
        catch(java.lang.reflect.InvocationTargetException failure){if(failure.getCause() instanceof RuntimeException actual)throw actual;throw failure;}
    }
}
