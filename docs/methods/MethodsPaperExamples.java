import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.data.coor.*;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.projection.*;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.RefinementControls;
import org.openstreetmap.josm.spi.preferences.*;

/** Offline figure exporter; classpath consists solely of the released plugin and JOSM. */
public class MethodsPaperExamples {
    static <T> T edt(Callable<T> call) throws Exception {
        var task = new FutureTask<>(call);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }

    static AlignmentConfig settings(TrackerMode engine) {
        return AlignmentConfig.withoutCleanup(new ManagedHeatmapConfig("fixture","fixture","fixture","fixture",
            "all","hot","",".*",AlignmentMode.PRECISE_SHAPE,engine,false,false,false,false,false,
            false,false,false,false,false,7,4,3,InferenceMode.RAW_HIGH_RESOLUTION,16,15,7.01,1.56,
            IntensitySamplingMode.COLOR_MAPPING,0));
    }

    static void line(Path dir, String name, List<EastNorth> points) throws Exception {
        if (points.size()<2) throw new IllegalStateException("Empty output: "+name);
        var origin=ProjectionRegistry.getProjection().latlon2eastNorth(new LatLon(.01,.01));
        var rows = new ArrayList<String>();
        for (var p : points) rows.add((p.east()-origin.east())+","+(p.north()-origin.north()));
        Files.write(dir.resolve(name+".csv"),rows);
    }

    static void modern(Path dir, TrackerMode engine, DataSet data, SelectionContext selection,
                       TileFetchCoordinator tiles) throws Exception {
        var config=settings(engine);
        var live = new LiveBPreviewService();
        var seed = edt(()->live.captureManagedSeed(data,selection,config,"methods-public-hot"));
        var sources = new ManagedModernPreviewSource(tiles).acquireSources(seed.sourceGeographic(),
            config.effectiveHeatmap(),seed.sourceIdentity(),CredentialSnapshot.fromConfig(config.heatmap()),CancellationProbe.NONE);
        var run=live.compute(live.attachManagedSources(seed,sources,tiles),CancellationProbe.NONE);
        var inference=run.pipeline().inference();
        if(run.captured().managedRaster().zoom()!=16) throw new IllegalStateException("Unexpected modern raster zoom");
        var choices=live.adaptChoices(run,p->ProjectionRegistry.getProjection().latlon2eastNorth(
            new LatLon(p.latitudeDegrees(),p.longitudeDegrees())));
        String name=engine==TrackerMode.PROBABILISTIC?"B":"A";
        var report=new ArrayList<String>();
        report.add("Inference "+inference.status());
        inference.workAccounting().ifPresent(work->work.bStages().forEach(stage->report.add(stage.executionPolicy())));
        report.add("Choices "+choices.size());
        if (!choices.isEmpty()) {
            var first=choices.get(0);
            line(dir,name,first.candidate().finalPreviewPoints());
            report.add(first.candidate().id()+" "+run.pipeline().routes().get(first.localRouteIndex()).quality().disposition());
        }
        Files.write(dir.resolve(name+".txt"),report);
    }

    static void legacy(Path dir, DataSet data, SelectionContext selection, TileFetchCoordinator tiles,
                       RefinementControls.Strength strength) throws Exception {
        var workers=new LinkedBlockingQueue<Runnable>();
        var publications=new LinkedBlockingQueue<Runnable>();
        var config=settings(TrackerMode.LEGACY_V02);
        var review=edt(()->LegacyReviewOwner.begin(data,selection,config));
        LegacyRefinementWorkflow workflow=null;
        try {
            var candidate=edt(()->{
                var receipt=new TileHeatmapSampler.AcquisitionReceipt[1];
                var result=new AlignmentService(new TileHeatmapSampler(tiles)).alignLegacyReviewed(selection,null,null,config,
                    new AlignmentService.LegacyCaptureObserver(){
                        public void managed(TileHeatmapSampler.AcquisitionReceipt r){receipt[0]=r;}
                    });
                var first=result.candidates().get(0);
                if(result.tileMosaics().require("hot").zoom()!=16) throw new IllegalStateException("Unexpected Legacy raster zoom");
                review.captured(result,null,receipt[0]);
                review.select(first);
                return first;
            });
            line(dir,"Legacy",candidate.finalPreviewPoints());
            Files.writeString(dir.resolve("Legacy.txt"),candidate.id()+"\n");
            if(strength==null) return;
            var statuses=new ArrayList<String>();
            workflow=edt(()->new LegacyRefinementWorkflow(review,tiles,review::select,ignored->{},statuses::add,
                workers::add,publications::add));
            final var flow=workflow;
            edt(()->{flow.smooth(strength);return null;});
            while(edt(flow::busy)) {
                Objects.requireNonNull(workers.poll(30,TimeUnit.SECONDS),"missing worker").run();
                var publish=Objects.requireNonNull(publications.poll(30,TimeUnit.SECONDS),"missing publication");
                edt(()->{publish.run();return null;});
            }
            edt(()->{
                var receipt=flow.currentNative().flatMap(RefinementPayload.NativeReview::smoothingReceipt);
                var points=flow.selectedGeometry();
                line(dir,strength.name(),points);
                String result=receipt.map(r->r.outcome()+" scale="+r.acceptedScale()+" "+r.reason())
                    .orElse("Retained parent: "+String.join(" ",statuses)+" "+flow.computationEvidence());
                if(receipt.isEmpty() && !points.equals(candidate.finalPreviewPoints()))
                    throw new IllegalStateException("Unattested geometry change");
                Files.writeString(dir.resolve(strength.name()+".txt"),result+"\n");
                return null;
            });
        } finally {
            final var flow=workflow;
            edt(()->{if(flow!=null)flow.close();review.close();return null;});
        }
    }

    public static void main(String[] args) throws Exception {
        var dir=Path.of(args[0]);
        Config.setPreferencesInstance(new MemoryPreferences());
        Config.setBaseDirectoriesProvider(new IBaseDirectories(){
            public java.io.File getPreferencesDirectory(boolean create){return dir.toFile();}
            public java.io.File getUserDataDirectory(boolean create){return dir.toFile();}
            public java.io.File getCacheDirectory(boolean create){return dir.toFile();}
        });
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        DataSet data;
        try(var stream=Files.newInputStream(dir.resolve("scene.osm"))){data=OsmReader.parseDataSet(stream,NullProgressMonitor.INSTANCE);}
        var way=data.getWays().iterator().next();
        var nodes=way.getNodes();
        var selection=new SelectionContext(way,0,nodes.size()-1,nodes,Set.of(nodes.get(0),nodes.get(nodes.size()-1)));
        line(dir,"input",nodes.stream().map(n->n.getEastNorth()).toList());
        var decoder=new TileDecoderClassifier();
        var cache=new ManagedTileCache(dir.resolve("cache"),decoder);
        try(var files=Files.newDirectoryStream(dir,"*_*.png")){
            for(var tile:files){
                var address=tile.getFileName().toString().replace(".png","").split("_");
                var target=cache.path(new ManagedTileGeneration(0),new ManagedTileAddress("all","hot",
                    Integer.parseInt(address[0]),Integer.parseInt(address[1]),Integer.parseInt(address[2])));
                Files.createDirectories(target.getParent());
                Files.copy(tile,target,StandardCopyOption.REPLACE_EXISTING);
            }
        }
        try(var tiles=new TileFetchCoordinator((r,c)->{throw new AssertionError("attempted network access");},
                cache,decoder,TileReliabilityPolicy.defaults())){
            if(dir.endsWith("switchback")){
                for(var s:RefinementControls.Strength.values()) legacy(dir,data,selection,tiles,s);
            } else {
                legacy(dir,data,selection,tiles,null);
                for(var engine:List.of(TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC))
                    modern(dir,engine,data,selection,tiles);
            }
        } finally {ManagedTileRuntime.close();}
    }
}
