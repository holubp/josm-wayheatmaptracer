package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;
import java.util.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

/** Public analytic fixed-port scene with shared and split observations and a separate rival. */
public final class CoarsenedObservationPublicFixture {
    record Segment(MetricPoint a,MetricPoint b,String oracleRole) { }
    record Spec(List<MetricPoint> source,List<Segment> group,List<Segment> rival,int width,int height,RasterMetricTransform transform){Spec{source=List.copyOf(source);group=List.copyOf(group);rival=List.copyOf(rival);}}
    private record Vertex(double s,MetricPoint point) { }
    static Spec freeze(SourceContinuitySnapshot.Budget budget){
        budget.owner.reserve(1_048_576);double length=24*StrictMath.PI;TreeSet<Double> registry=new TreeSet<>();List<MetricPoint> source=new ArrayList<>();var original=EnsembleSourceRecipes.geometry("Resolved3").source();for(int i=0;i<=96;i++){budget.step();registry.add(24*(i*StrictMath.PI/96));source.add(rotate(original.get(i)));}for(double s:new double[]{0,12,24,40,48,52,54,60,72,length})registry.add(s);
        List<Segment> group=new ArrayList<>();add(group,registry,0,12,s->0,"SHARED",false,budget);for(int k=-1;k<=1;k++){int rank=k;add(group,registry,12,24,s->4*rank*(s-12)/12,rank==1?"UPPER":"OTHER",rank==1,budget);add(group,registry,24,40,s->4*rank,rank==1?"UPPER":"OTHER",rank==1,budget);}
        add(group,registry,40,48,s->-4+(s-40)/4,"OTHER",false,budget);add(group,registry,40,48,s->-(s-40)/4,"OTHER",false,budget);add(group,registry,48,60,s->-2,"OTHER",false,budget);add(group,registry,60,72,s->-2*(72-s)/12,"OTHER",false,budget);add(group,registry,40,60,s->4,"UPPER",true,budget);add(group,registry,60,72,s->4*(72-s)/12,"UPPER",true,budget);add(group,registry,72,length,s->0,"SHARED",false,budget);
        List<Segment> rival=new ArrayList<>();add(rival,registry,0,length,s->12,"RIVAL",false,budget);double a=Math.toRadians(37),c=Math.cos(a),s=Math.sin(a);var transform=new RasterMetricTransform("FROZEN_VARIABLE_TURN_PORTS",RasterMetricTransform.OriginKind.VISIBLE_FIRST_PIXEL_CENTER,rotate(new MetricPoint(-38,-38)),.25*c,.25*s,-.25*s,.25*c,1);return new Spec(source,group,rival,425,505,transform);
    }
    private static void add(List<Segment> result,SortedSet<Double> registry,double first,double last,java.util.function.DoubleUnaryOperator offset,String role,boolean upper,SourceContinuitySnapshot.Budget budget){
        List<Vertex> vertices=new ArrayList<>();for(double s:registry)if(s>=first&&s<=last){budget.step();vertices.add(new Vertex(s,point(s,offset.applyAsDouble(s))));}for(int i=0;i+1<vertices.size();i++){budget.step();var a=vertices.get(i);var z=vertices.get(i+1);if(!upper||z.s<=46||a.s>=62){result.add(new Segment(a.point,z.point,role));continue;}if(a.s<46)result.add(new Segment(a.point,cut(a,z,46),role));if(z.s>62)result.add(new Segment(cut(a,z,62),z.point,role));}
    }
    private static MetricPoint cut(Vertex a,Vertex z,double s){double t=(s-a.s)/(z.s-a.s);return new MetricPoint(a.point.xMeters()+t*(z.point.xMeters()-a.point.xMeters()),a.point.yMeters()+t*(z.point.yMeters()-a.point.yMeters()));}
    private static MetricPoint point(double s,double d){return rotate(new MetricPoint((24-d)*StrictMath.sin(s/24),24-(24-d)*StrictMath.cos(s/24)));}
    private static MetricPoint rotate(MetricPoint p){double a=Math.toRadians(37),c=Math.cos(a),s=Math.sin(a);return new MetricPoint(c*p.xMeters()-s*p.yMeters(),s*p.xMeters()+c*p.yMeters());}
    static double distance(MetricPoint p,Segment segment){double dx=segment.b.xMeters()-segment.a.xMeters(),dy=segment.b.yMeters()-segment.a.yMeters(),t=Math.max(0,Math.min(1,((p.xMeters()-segment.a.xMeters())*dx+(p.yMeters()-segment.a.yMeters())*dy)/(dx*dx+dy*dy)));return StrictMath.hypot(p.xMeters()-segment.a.xMeters()-t*dx,p.yMeters()-segment.a.yMeters()-t*dy);}
    public record Scene(EvidenceSnapshot evidence, List<MetricPoint> source) { }

    public static Scene render(AttemptMemoryLedger.Owner owner) {
        var cancel = CancellationProbe.NONE;
        var spec = freeze(new SourceContinuitySnapshot.Budget(cancel, owner));
        owner.reserve(512L + 36L * spec.width() * spec.height());
        double[] values = new double[spec.width() * spec.height()];
        boolean[] valid = new boolean[values.length];
        Arrays.fill(valid, true);
        for (int y = 0; y < spec.height(); y++) {
            for (int x = 0; x < spec.width(); x++) {
                var point = spec.transform().pixelCenterToMetric(x, y);
                double group = Double.POSITIVE_INFINITY;
                double rival = Double.POSITIVE_INFINITY;
                for (var segment : spec.group()) group = Math.min(group, distance(point, segment));
                for (var segment : spec.rival()) rival = Math.min(rival, distance(point, segment));
                values[y * spec.width() + x] = Math.min(1,
                    .01 + .9 * StrictMath.exp(-group * group / (2 * .5 * .5))
                        + .9 * StrictMath.exp(-rival * rival / (2 * .5 * .5)));
            }
        }
        var lineage = new EvidenceFieldLineage(EvidenceFieldLineage.AcquisitionKind.SYNTHETIC,
            EvidenceFieldLineage.DerivationKind.DIRECT_INTENSITY, "VariableTurnPorts",
            EvidenceCorrelationGroup.SYNTHETIC_TRUTH, false);
        var field = new ScalarEvidenceField(spec.width(), spec.height(), values, valid, lineage);
        // Normal Refine requires coverage of square corridor caps as well as lateral samples.
        var decision = rotatedRectangle(-37, -37, 67, 87);
        var capture = rotatedRectangle(-38, -38, 68, 88);
        var frame = LocalMetricFrame.certifiedEquirectangular(new GeographicPoint(0, 0),
            new GeographicPoint(-1, -1), new GeographicPoint(1, 1));
        return new Scene(new EvidenceSnapshot("VariableTurnPorts", frame, spec.transform(),
            EvidenceResolution.nativeSource(1, .25), decision, capture, Map.of("scalar", field),
            "VariableTurnPorts"), spec.source());
    }

    private static MetricRegion rotatedRectangle(double minX, double minY, double maxX, double maxY) {
        var unrotated = MetricRegion.rectangle(minX, minY, maxX, maxY);
        return new MetricRegion(unrotated.polygons().stream()
            .map(polygon -> polygon.stream().map(CoarsenedObservationPublicFixture::rotate).toList()).toList());
    }
}
