package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;
import java.util.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;

/** Explicit SOURCE_ENSEMBLE_LOCALIZATION_V2 cohort factor arithmetic. */
final class EnsembleLocalizationFactors {
    static final String MODEL="SOURCE_ENSEMBLE_LOCALIZATION_V2";
    record Interval(double minimum,double maximum) { }
    record Matrix(double a,double b,double c,double d) { }
    record Arc(double start,double end,double peak) { }
    record Observation(double minimum,double maximum,double sigma,ImageOrientationSupport orientation,double reliability) { }
    record Row(MetricPoint anchor,MetricPoint normal,double chainage,double pitch,List<Observation> observations) {Row{observations=List.copyOf(observations);}}
    record Bias(Interval minimizer,double beta,double value,double mad,double residualMinimum,double residualMaximum) { }
    static double wrap(double angle) {
        return Math.atan2(Math.sin(angle), Math.cos(angle));
    }
    private record Endpoint(Matrix matrix,List<Arc> arcs,double certainty,double reliability,ImageOrientationSupport raw) {Endpoint{arcs=List.copyOf(arcs);}}
    private final SourceContinuitySnapshot.Budget budget;
    private final List<Row> rows;
    private final List<Bias> biases;
    private final int[] retainedContributors;
    private final double[] q,spans,middle,medians;
    private final Endpoint[][][] endpoints;
    // Statistics are actual operations within the SAME preparation budget, not allowances.
    private final long[] statisticWork=new long[2];
    private long copiedTuples,transportedModes,pairContributorVisits,pairArcChecks,unaryContributors,nativeTurns;
    EnsembleLocalizationFactors(List<Row> input,SourceContinuitySnapshot.Budget budget){
        this.budget=budget;open();int n=input.size();if(n<2)throw new IllegalArgumentException("Incomplete source span");int original=input.get(0).observations().size();if(original<2||original>8)throw new IllegalArgumentException("Single/capacity: no ensemble dispatch");
        budget.owner.reserve(1024L+n*(512L+original*2048L));List<Row> copy=new ArrayList<>();
        for(int r=0;r<n;r++){budget.step();var row=input.get(r);if(row.observations().size()!=original||!(row.pitch()>0)||!Double.isFinite(row.pitch())||!Double.isFinite(row.chainage())||Math.abs(Math.hypot(row.normal().xMeters(),row.normal().yMeters())-1)>1e-10||r>0&&!(row.chainage()>input.get(r-1).chainage()))throw new IllegalArgumentException("Changed frame/span/cardinality");List<Observation> values=new ArrayList<>();for(var value:row.observations()){budget.step();copiedTuples++;if(!Double.isFinite(value.minimum())||!Double.isFinite(value.maximum())||value.minimum()>value.maximum()||!(value.sigma()>0)||!Double.isFinite(value.sigma())||value.orientation()==null||!(value.reliability()>=0&&value.reliability()<=1))throw new IllegalArgumentException("Unavailable source tuple");if(value.orientation().status()==ImageOrientationSupport.Status.RESOURCE_LIMIT||value.orientation().status()==ImageOrientationSupport.Status.LEGACY_POINT_DIRECTIONS)throw new IllegalArgumentException("Unmeasured/limited orientation provenance");values.add(value);}copy.add(new Row(row.anchor(),row.normal(),row.chainage(),row.pitch(),values));}
        List<Integer> retained=new ArrayList<>();for(int k=0;k<original;k++){boolean duplicate=false;for(int prior:retained){boolean same=true;for(var row:copy){budget.step();copiedTuples++;if(!sameObservation(row.observations().get(k),row.observations().get(prior))){same=false;break;}}if(same){duplicate=true;break;}}if(!duplicate)retained.add(k);}
        if(retained.size()<2)throw new IllegalArgumentException("Deduplicated single history: historical dispatch required");retainedContributors=new int[retained.size()];for(int k=0;k<retained.size();k++){budget.step();retainedContributors[k]=retained.get(k);}List<Row> canonical=new ArrayList<>();for(var row:copy){budget.step();List<Observation> values=new ArrayList<>();for(int k:retainedContributors){budget.step();copiedTuples++;values.add(row.observations().get(k));}canonical.add(new Row(row.anchor(),row.normal(),row.chainage(),row.pitch(),values));}rows=List.copyOf(canonical);
        int k=retained.size();q=new double[n];spans=new double[n-1];middle=new double[n];medians=new double[n];for(int r=0;r<n-1;r++){budget.step();spans[r]=rows.get(r+1).chainage()-rows.get(r).chainage();}for(int r=0;r<n;r++){budget.step();q[r]=r==0?spans[0]/2:r==n-1?spans[n-2]/2:(spans[r-1]+spans[r])/2;if(r>1)middle[r]=(spans[r-2]+spans[r-1])/2;double[] centres=new double[k],weights=new double[k];for(int j=0;j<k;j++){budget.step();var o=rows.get(r).observations().get(j);centres[j]=(o.minimum()+o.maximum())/2;weights[j]=1;}var interval=weightedMedian(centres,weights,budget,statisticWork);medians[r]=(interval.minimum()+interval.maximum())/2;}
        Interval[] intervals=new Interval[k];double[] beta=new double[k],mad=new double[k],minimum=new double[k],maximum=new double[k];
        for(int j=0;j<k;j++){double[] residual=new double[n];minimum[j]=Double.POSITIVE_INFINITY;maximum[j]=Double.NEGATIVE_INFINITY;for(int r=0;r<n;r++){budget.step();var o=rows.get(r).observations().get(j);residual[r]=(o.minimum()+o.maximum())/2-medians[r];minimum[j]=Math.min(minimum[j],residual[r]);maximum[j]=Math.max(maximum[j],residual[r]);}intervals[j]=weightedMedian(residual,q,budget,statisticWork);beta[j]=(intervals[j].minimum()+intervals[j].maximum())/2;double[] deviation=new double[n];for(int r=0;r<n;r++){budget.step();deviation[r]=Math.abs(residual[r]-beta[j]);}var d=weightedMedian(deviation,q,budget,statisticWork);mad[j]=(d.minimum()+d.maximum())/2;}
        double gauge=0,correction=0;for(double b:beta){budget.step();double y=b-correction,t=gauge+y;correction=(t-gauge)-y;gauge=t;}gauge/=k;List<Bias> b=new ArrayList<>();for(int j=0;j<k;j++){budget.step();b.add(new Bias(intervals[j],beta[j],beta[j]-gauge,mad[j],minimum[j],maximum[j]));}biases=List.copyOf(b);
        endpoints=new Endpoint[n-1][2][k];for(int edge=0;edge<n-1;edge++){var left=rows.get(edge);var right=rows.get(edge+1);double ax=right.anchor().xMeters()-left.anchor().xMeters(),ay=right.anchor().yMeters()-left.anchor().yMeters(),dx=right.normal().xMeters()-left.normal().xMeters(),dy=right.normal().yMeters()-left.normal().yMeters();for(int t=0;t<=1;t++){var row=rows.get(edge+t);double low=Double.POSITIVE_INFINITY,high=Double.NEGATIVE_INFINITY;for(var o:row.observations()){budget.step();low=Math.min(low,o.minimum());high=Math.max(high,o.maximum());}for(int j=0;j<k;j++){budget.step();var o=row.observations().get(j);List<Arc> arcs=new ArrayList<>();Matrix matrix=null;if(o.orientation().status()==ImageOrientationSupport.Status.MEASURED_TWO_SIDED){budget.step();matrix=jacobian(ax,ay,left.normal().xMeters(),left.normal().yMeters(),dx,dy,t,(o.minimum()+o.maximum())/2,biases.get(j).value(),new Interval(low,high));for(var mode:o.orientation().modes()){budget.step();transportedModes++;arcs.add(transport(matrix,new Arc(mode.startRadians(),mode.endRadians(),mode.peakBearingRadians())));}}endpoints[edge][t][j]=new Endpoint(matrix,arcs,o.orientation().certainty(),o.reliability(),o.orientation());}}}
    }
    private boolean sameObservation(Observation a,Observation b){budget.step();if(a.minimum()!=b.minimum()||a.maximum()!=b.maximum()||a.sigma()!=b.sigma()||a.reliability()!=b.reliability()||a.orientation().status()!=b.orientation().status()||a.orientation().certainty()!=b.orientation().certainty()||a.orientation().modes().size()!=b.orientation().modes().size())return false;for(int j=0;j<a.orientation().modes().size();j++){budget.step();if(!a.orientation().modes().get(j).equals(b.orientation().modes().get(j)))return false;}return true;}
    List<Bias> biases(){open();return biases;}
    double unary(int row,double offset){open();if(!Double.isFinite(offset))throw new IllegalArgumentException("Nonfinite native offset");double sum=0;for(int k=0;k<biases.size();k++){budget.step();unaryContributors++;var o=rows.get(row).observations().get(k);double b=biases.get(k).value(),distance=Math.max(0,Math.max(o.minimum()-b-offset,offset-(o.maximum()-b)));sum+=EvidenceModelParameters.huber(distance/Math.max(rows.get(row).pitch()/2,o.sigma()));}return q[row]*sum/biases.size();}
    double pair(int edge,double heading){open();if(!Double.isFinite(heading))throw new IllegalArgumentException("Nonfinite heading");double sum=0;for(int t=0;t<=1;t++)for(var endpoint:endpoints[edge][t]){budget.step();pairContributorVisits++;double best=Double.POSITIVE_INFINITY;for(var arc:endpoint.arcs()){budget.step();pairArcChecks++;best=Math.min(best,distance(heading,arc));}if(!endpoint.arcs().isEmpty()){double sine=StrictMath.sin(best);sum+=endpoint.certainty()*endpoint.reliability()*sine*sine;}}return .5*spans[edge]*sum/(2*biases.size());}
    double turn(int row,double signedTurn){open();return latentTurn(row,signedTurn);}
    double nativeTurn(int row,double signedTurn){budget.cancellation.checkpoint();requireAlive();nativeTurns++;return latentTurn(row,signedTurn);}
    private double latentTurn(int row,double turn){if(row<2||row>=rows.size()||!Double.isFinite(turn))throw new IllegalArgumentException("Invalid native triple");return 2*EvidenceModelParameters.huber(turn/(Math.PI/6))/middle[row];}
    private void requireAlive(){if(budget.owner.isClosed())throw new IllegalStateException("Closed localization factors");}
    private void open(){budget.step();requireAlive();}
    String work(){return "sourceTupleCopiesOrComparisons="+copiedTuples+"\nweightedTupleCopies="+statisticWork[0]+"\nstatisticNumericComparisons="+statisticWork[1]+"\nactualTransportedModes="+transportedModes+"\nactualUnaryContributors="+unaryContributors+"\nactualPairContributorVisits="+pairContributorVisits+"\nactualPairArcChecks="+pairArcChecks+"\nlatentTurnNativeLookups="+nativeTurns+"\nNoIndependentPreparationOrNativePool=true\n";}
    String provenance(){open();budget.owner.reserve(1024L+rows.size()*biases.size()*4096L);StringBuilder out=new StringBuilder(MODEL+"\nconditionalFixedNuisance=true\nidentifiability=common-bias/parallel-interpretation-UNAVAILABLE\nsourceSigmaUnchanged=true\nangularEvidence=DERIVED_MODEL_NOT_MEASURED\nW=latent-zero-target-bending-prior\n");for(int k=0;k<biases.size();k++){budget.step();out.append("BIAS\t").append(retainedContributors[k]).append('\t').append(biases.get(k)).append('\n');}for(int r=0;r<rows.size();r++)for(int k=0;k<biases.size();k++){budget.step();var o=rows.get(r).observations().get(k);out.append("ROW\t").append(r).append('\t').append(k).append("\tq=").append(q[r]).append("\tm=").append(medians[r]).append("\trawCore=").append(o.minimum()).append(',').append(o.maximum()).append("\tderivedCore=").append(o.minimum()-biases.get(k).value()).append(',').append(o.maximum()-biases.get(k).value()).append("\tsigma=").append(o.sigma()).append("\ta=").append(Math.max(rows.get(r).pitch()/2,o.sigma())).append('\n');}for(int e=0;e<endpoints.length;e++)for(int t=0;t<=1;t++)for(int k=0;k<biases.size();k++){budget.step();out.append("DERIVED_MODEL_ANGULAR\t").append(e).append('\t').append(t).append('\t').append(k).append('\t').append(endpoints[e][t][k]).append('\n');}return out.toString();}
    private record Weighted(double value,double weight,int original) { }
    static Interval weightedMedian(double[] values,double[] weights,SourceContinuitySnapshot.Budget budget){return weightedMedian(values,weights,budget,null);}
    private static Interval weightedMedian(double[] values,double[] weights,SourceContinuitySnapshot.Budget budget,long[] statistics){
        budget.step();if(budget.owner.isClosed())throw new IllegalStateException("Closed statistics owner");if(values.length==0||values.length!=weights.length)throw new IllegalArgumentException("Incomplete weighted observations");
        Weighted[] sorted=budget.own(128L+values.length*48L,()->new Weighted[values.length]);double total=0,correction=0;
        for(int i=0;i<values.length;i++){budget.step();if(statistics!=null)statistics[0]++;if(!Double.isFinite(values[i])||!Double.isFinite(weights[i])||!(weights[i]>0))throw new IllegalArgumentException("Invalid source observation");sorted[i]=new Weighted(values[i],weights[i],i);double y=weights[i]-correction,t=total+y;correction=(t-total)-y;total=t;}if(!Double.isFinite(total))throw new IllegalArgumentException("Unresolved total physical weight");
        Arrays.sort(sorted,(a,b)->{budget.step();if(statistics!=null)statistics[1]++;int compare=Double.compare(a.value(),b.value());if(compare!=0)return compare;budget.step();if(statistics!=null)statistics[1]++;return Integer.compare(a.original(),b.original());});
        double half=total/2,prefix=0;correction=0;Double minimum=null;
        for(var value:sorted){budget.step();double y=value.weight()-correction,t=prefix+y;correction=(t-prefix)-y;prefix=t;if(minimum==null&&prefix>=half)minimum=value.value();if(prefix>half)return new Interval(minimum,value.value());}
        throw new IllegalArgumentException("Unresolved weighted median");
    }
    private static double determinant(double a,double b,double c,double d){double det=a*d-b*c,scale=Math.max(Math.abs(a*d),Math.abs(b*c));if(!Double.isFinite(det)||!Double.isFinite(scale)||Math.abs(det)<=16*Math.ulp(scale))throw new IllegalArgumentException("Numerically unresolved chart inverse");return det;}
    static Matrix jacobian(double ax,double ay,double nx,double ny,double dx,double dy,double t,double centre,double bias,Interval domain){
        if(!(t>=0&&t<=1)||!(centre>=domain.minimum()&&centre<=domain.maximum())||!(centre-bias>=domain.minimum()&&centre-bias<=domain.maximum()))throw new IllegalArgumentException("Outside proved participating chart");
        double bx=nx+t*dx,by=ny+t*dy,rx=ax+centre*dx,ry=ay+centre*dy,lx=ax+(centre-bias)*dx,ly=ay+(centre-bias)*dy;
        double raw=determinant(rx,bx,ry,by),latent=determinant(lx,bx,ly,by);if((raw>0)!=(latent>0))throw new IllegalArgumentException("Changed chart determinant sign");
        return new Matrix((lx*by-bx*ry)/raw,(-lx*bx+bx*rx)/raw,(ly*by-by*ry)/raw,(-ly*bx+by*rx)/raw);
    }
    static Arc transport(Matrix m,Arc source){
        if(!(determinant(m.a(),m.b(),m.c(),m.d())>0))throw new IllegalArgumentException("Reversed angular transport");
        for(double v:new double[]{source.start(),source.end(),source.peak()})if(!Double.isFinite(v)||v<0||v>=Math.PI)throw new IllegalArgumentException("Invalid raw angular mode");
        double length=modPi(source.end()-source.start()),peak=modPi(source.peak()-source.start());if(peak>length)throw new IllegalArgumentException("Peak outside source arc");
        double x=m.a()*StrictMath.cos(source.start())+m.b()*StrictMath.sin(source.start()),y=m.c()*StrictMath.cos(source.start())+m.d()*StrictMath.sin(source.start()),g=StrictMath.atan2(y,x);
        double end=lift(m,source.start(),length,x,y,g),p=lift(m,source.start(),peak,x,y,g);if(!(g<=p&&p<=end)||length>0&&!(end>g))throw new IllegalArgumentException("Unresolved positive-width arc");return new Arc(g,end,p);
    }
    private static double lift(Matrix m,double start,double delta,double x,double y,double g){if(delta==0)return g;double a=start+delta,u=m.a()*StrictMath.cos(a)+m.b()*StrictMath.sin(a),v=m.c()*StrictMath.cos(a)+m.d()*StrictMath.sin(a),angle=StrictMath.atan2(x*v-y*u,x*u+y*v);if(!(angle>0&&angle<Math.PI))throw new IllegalArgumentException("Unresolved oriented arc");return g+angle;}
    private static double modPi(double angle){double v=angle%Math.PI;return v<0?v+Math.PI:v;}
    static double mismatch(double heading,List<Arc> arcs,double certainty,double reliability){
        if(!Double.isFinite(heading)||!(certainty>=0&&certainty<=1)||!(reliability>=0&&reliability<=1))throw new IllegalArgumentException("Invalid orientation weight");if(arcs.isEmpty())return 0;double minimum=Double.POSITIVE_INFINITY;
        for(var arc:arcs)minimum=Math.min(minimum,distance(heading,arc));double sine=StrictMath.sin(minimum);return certainty*reliability*sine*sine;
    }
    private static double distance(double heading,Arc arc){double h=arc.start()+modPi(heading-arc.start());return h<=arc.end()?0:Math.min(h-arc.end(),arc.start()+Math.PI-h);}
}
