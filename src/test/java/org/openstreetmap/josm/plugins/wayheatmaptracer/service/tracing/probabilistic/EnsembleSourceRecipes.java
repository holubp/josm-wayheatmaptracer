package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;
import java.util.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;

/** Frozen renderer/oracles only. No contributor IDs or analytic centres enter association/factors. */
final class EnsembleSourceRecipes {
    static final List<String> ORDER=List.of("Resolved3","Resolved5","Jittered3","Jittered5","WeakSine3","WeakTriangle5","ReversedJittered3","RotatedRefinedJittered5");
    record Geometry(String name,int members,int expectedRows,double step,List<MetricPoint> source,double angle) {Geometry{source=List.copyOf(source);}}
    record Rendered(Geometry geometry,EvidenceSnapshot evidence,long pixels,long distanceTerms) { }
    static Geometry geometry(String name) {
        if(!ORDER.contains(name))throw new IllegalArgumentException("Outside fixed inventory");boolean weak=name.startsWith("Weak");int n=name.contains("3")?3:5;double angle=name.startsWith("Rotated")?Math.toRadians(37):0,step=weak?2:name.startsWith("Rotated")?.5:1;List<MetricPoint> source=new ArrayList<>();
        if(weak){source.add(new MetricPoint(0,0));source.add(new MetricPoint(120,0));}else for(int i=0;i<=96;i++){double t=i*StrictMath.PI/96,x=24*StrictMath.sin(t),y=24*(1-StrictMath.cos(t));if(name.contains("Jittered3")){x+=2*(-StrictMath.sin(t));y+=2*StrictMath.cos(t);}source.add(new MetricPoint(x,y));}
        if(name.startsWith("Reversed"))Collections.reverse(source);if(angle!=0)source=source.stream().map(p->rotate(p,angle)).toList();
        return new Geometry(name,n,weak?61:name.contains("Jittered3")?71:name.startsWith("Rotated")?152:77,step,source,angle);
    }
    static Rendered render(Geometry g,CancellationProbe cancel,AttemptMemoryLedger.Owner owner) {
        boolean weak=g.name().startsWith("Weak"),jitter=g.name().contains("Jittered");int width=weak?561:361,height=weak?321:441;double ox=weak?-10:-30,oy=weak?-40:-30;owner.reserve(512L+36L*width*height);double[] values=new double[width*height];boolean[] valid=new boolean[values.length];Arrays.fill(valid,true);
        List<List<MetricPoint>> curves=new ArrayList<>();
        if(weak||jitter)for(int k=0;k<g.members();k++){List<MetricPoint> curve=new ArrayList<>();int count=weak?60:96;for(int i=0;i<=count;i++){cancel.checkpoint();double t=i*Math.PI/96,s=weak?2*i:24*t,d=4*(k-(g.members()-1)/2.0)+.25*Math.sin(2*Math.PI*s/12+2*Math.PI*k/g.members());if(weak){double f=g.name().equals("WeakSine3")?8*Math.sin(2*Math.PI*i/60):(-8+16*(i%20)/20.0)*((i/20)%2==0?1:-1);curve.add(new MetricPoint(s,f+d));}else curve.add(new MetricPoint((24-d)*Math.sin(t),24-(24-d)*Math.cos(t)));}curves.add(List.copyOf(curve));}
        for(int y=0;y<height;y++)for(int x=0;x<width;x++) {
            cancel.checkpoint();double east=ox+.25*x,north=oy+.25*y,value=weak?.02:.01;
            for(int k=0;k<g.members();k++) {
                double distance;if(weak||jitter){distance=Double.POSITIVE_INFINITY;var curve=curves.get(k);for(int j=0;j+1<curve.size();j++)distance=Math.min(distance,distanceSquared(east,north,curve.get(j),curve.get(j+1)));distance=Math.sqrt(distance);}else{double radius=24-4*(k-(g.members()-1)/2.0);distance=east>=0?StrictMath.abs(StrictMath.hypot(east,north-24)-radius):StrictMath.min(StrictMath.hypot(east,north-(24-radius)),StrictMath.hypot(east,north-(24+radius)));}
                value+=(weak?.16:.9)*StrictMath.exp(-distance*distance/(2*.5*.5));
            }
            value=Math.min(1,value);values[y*width+x]=weak?Math.round(255*value)/255.0:value;
        }
        var lineage=new EvidenceFieldLineage(EvidenceFieldLineage.AcquisitionKind.SYNTHETIC,EvidenceFieldLineage.DerivationKind.DIRECT_INTENSITY,g.name(),EvidenceCorrelationGroup.SYNTHETIC_TRUTH,false);var field=new ScalarEvidenceField(width,height,values,valid,lineage);
        var evidence=metadata(g,field);
        return new Rendered(g,evidence,(long)width*height,(long)width*height*g.members()*((weak||jitter)?(weak?60:96):1));
    }
    /** Same metadata construction as render, without reading/rendering any scalar samples. */
    static EvidenceSnapshot metadata(Geometry g,ScalarEvidenceField field) {
        boolean weak=g.name().startsWith("Weak");double ox=weak?-10:-30,oy=weak?-40:-30;
        var decision=weak?MetricRegion.rectangle(-5,-25,125,25):MetricRegion.rectangle(-29,-29,59,79);var captured=weak?MetricRegion.rectangle(-9,-39,129,39):MetricRegion.rectangle(-30,-30,60,80);double a=g.angle(),c=Math.cos(a),s=Math.sin(a);
        if(a!=0){decision=rotate(decision,a);captured=rotate(captured,a);}
        // Preserve the historical unrotated signed zeros; nonzero axes rotate +a.
        double xNorth=a==0?-0.0:.25*s,yEast=a==0?0.0:-.25*s;
        var evidence=new EvidenceSnapshot(g.name(),LocalMetricFrame.certifiedEquirectangular(new GeographicPoint(0,0),new GeographicPoint(-1,-1),new GeographicPoint(1,1)),new RasterMetricTransform(g.name(),RasterMetricTransform.OriginKind.VISIBLE_FIRST_PIXEL_CENTER,rotate(new MetricPoint(ox,oy),a),.25*c,xNorth,yEast,.25*c,1),EvidenceResolution.nativeSource(1,.25),decision,captured,Map.of("scalar",field),g.name());
        return evidence;
    }
    private static double distanceSquared(double x,double y,MetricPoint a,MetricPoint b){double dx=b.xMeters()-a.xMeters(),dy=b.yMeters()-a.yMeters(),t=Math.max(0,Math.min(1,((x-a.xMeters())*dx+(y-a.yMeters())*dy)/(dx*dx+dy*dy)));double u=x-a.xMeters()-t*dx,v=y-a.yMeters()-t*dy;return u*u+v*v;}
    static MetricPoint rotate(MetricPoint p,double a){return new MetricPoint(Math.cos(a)*p.xMeters()-Math.sin(a)*p.yMeters(),Math.sin(a)*p.xMeters()+Math.cos(a)*p.yMeters());}
    private static MetricRegion rotate(MetricRegion region,double a){return new MetricRegion(region.polygons().stream().map(poly->poly.stream().map(p->rotate(p,a)).toList()).toList());}
}
