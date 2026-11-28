package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import java.util.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.LocalScalarProfileExtractor;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;

/** Optional factual shoulder capture for the public experiment; never a branch identity. */
final class SourceBandFootprints {
    static final String PROFILE_REPRESENTATION="LINEAR_VALID_SAMPLE_PROFILE_V1";
    record LinearProfileFootprint(boolean available,double minimum,double maximum,String reason) {
        boolean contains(double offset) {return available&&offset>=minimum&&offset<=maximum;}
    }
    static LinearProfileFootprint linearProfile(Footprint source) {
        return linearProfile(source,null);
    }
    /** Derived profile model only; never a new raster observation or extrapolated flank. */
    private static LinearProfileFootprint linearProfile(Footprint source,SourceContinuitySnapshot.Budget budget) {
        if(source.status()!=Status.MEASURED||!"EXACT_TWO_SIDED_FLANK".equals(source.reason())||!Double.isFinite(source.threshold())||source.leftBracket()<1)return unavailableLinear("NO_EXACT_TWO_SIDED_RECEIPT");
        ObservedSample belowLeft=null,insideLeft=null,insideRight=null,belowRight=null;
        int previousIndex=Integer.MIN_VALUE;double previousOffset=Double.NEGATIVE_INFINITY;
        for(var sample:source.samples()) {
            if(budget!=null)budget.step();
            if(!sample.valid()||!Double.isFinite(sample.offset())||!Double.isFinite(sample.intensity())||sample.intensity()<0||sample.intensity()>1
                    ||!(sample.offset()>previousOffset)||previousIndex!=Integer.MIN_VALUE&&sample.originalSampleIndex()!=previousIndex+1)return unavailableLinear("INVALID_ORDERED_VALID_SAMPLES");
            previousIndex=sample.originalSampleIndex();previousOffset=sample.offset();
            if(sample.originalSampleIndex()==source.leftBracket())belowLeft=sample;
            if(sample.originalSampleIndex()==source.leftBracket()+1)insideLeft=sample;
            if(sample.originalSampleIndex()==source.rightBracket()-1)insideRight=sample;
            if(sample.originalSampleIndex()==source.rightBracket())belowRight=sample;
            if(sample.originalSampleIndex()>source.leftBracket()&&sample.originalSampleIndex()<source.rightBracket()&&sample.intensity()<source.threshold())return unavailableLinear("DISCONNECTED_SUPERLEVEL_COMPONENT");
        }
        if(belowLeft==null||insideLeft==null||insideRight==null||belowRight==null||source.rightBracket()<=source.leftBracket()+1
                ||insideLeft.offset()!=source.minimumOffset()||insideRight.offset()!=source.maximumOffset()
                ||!(belowLeft.intensity()<source.threshold())||!(belowRight.intensity()<source.threshold())
                ||insideLeft.intensity()<source.threshold()||insideRight.intensity()<source.threshold())return unavailableLinear("MISSING_OR_NONBRACKETING_FLANK");
        double lower=belowLeft.offset()+(source.threshold()-belowLeft.intensity())*(insideLeft.offset()-belowLeft.offset())/(insideLeft.intensity()-belowLeft.intensity());
        double upper=insideRight.offset()+(source.threshold()-insideRight.intensity())*(belowRight.offset()-insideRight.offset())/(belowRight.intensity()-insideRight.intensity());
        if(!Double.isFinite(lower)||!Double.isFinite(upper)||lower<belowLeft.offset()||lower>insideLeft.offset()
                ||upper<insideRight.offset()||upper>belowRight.offset()||lower>upper)return unavailableLinear("INVALID_NONEXTRAPOLATED_CROSSING");
        return new LinearProfileFootprint(true,lower,upper,PROFILE_REPRESENTATION);
    }
    private static LinearProfileFootprint unavailableLinear(String reason) {return new LinearProfileFootprint(false,Double.NaN,Double.NaN,reason);}
    enum Status { NOT_CAPTURED, MEASURED, UNAVAILABLE }
    record Produced(SourceContinuitySnapshot.Produced source,SourceBandFootprints footprints) { }
    record ObservedSample(int originalSampleIndex,double offset,double intensity,boolean valid) { }
    record Footprint(SourceContinuitySnapshot.SourceBandRef ref,Status status,String reason,int featureOrdinal,
            int leftBracket,int rightBracket,double minimumOffset,double maximumOffset,double threshold,
            List<ObservedSample> samples) {Footprint {samples=List.copyOf(samples);}}
    record QueryContext(int leftRow,String leftId,int rightRow,String rightId,
            SourceContinuitySnapshot.QueryKind kind,MetricPoint left,MetricPoint right,
            EvidenceModelParameters.Localization localization,double referenceProminence,double referenceAmplitude,
            double result,SourceContinuitySnapshot.QueryWork work,EvidenceSnapshot evidence,ScalarEvidenceField field,
            boolean regionIndexesPreparedAtEntry) {
        @Override public String toString() {return "QueryContext["+leftRow+":"+leftId+"->"+rightRow+":"+rightId+",left="+left+",right="+right+",prepared="+regionIndexesPreparedAtEntry+",result="+result+",work="+work+"]";}
    }
    private final SourceContinuitySnapshot source;
    private final AttemptMemoryLedger.Owner owner;
    private final EvidenceModelParameters parameters;
    private final Map<SourceContinuitySnapshot.SourceBandRef,Footprint> footprints;
    private final Map<SourceContinuitySnapshot.SourceBandRef,LinearProfileFootprint> linearFootprints;
    private final List<QueryContext> contexts;
    private final SourceContinuitySnapshot.QueryWork factoryCharges;
    private SourceBandFootprints(SourceContinuitySnapshot source,AttemptMemoryLedger.Owner owner,
            EvidenceModelParameters parameters,Map<SourceContinuitySnapshot.SourceBandRef,Footprint> footprints,
            Map<SourceContinuitySnapshot.SourceBandRef,LinearProfileFootprint> linearFootprints,List<QueryContext> contexts,SourceContinuitySnapshot.QueryWork factoryCharges) {
        this.source=source;this.owner=owner;this.parameters=parameters;this.footprints=Map.copyOf(footprints);this.linearFootprints=Map.copyOf(linearFootprints);this.contexts=List.copyOf(contexts);this.factoryCharges=factoryCharges;
    }
    private void open() {if(owner.isClosed())throw new IllegalStateException("Closed footprint owner");source.profiles();}
    Status status(SourceContinuitySnapshot.SourceBandRef ref) {open();return footprints.containsKey(ref)?footprints.get(ref).status():Status.NOT_CAPTURED;}
    Footprint measured(SourceContinuitySnapshot.BoundReceipt bound,SourceContinuitySnapshot.SourceBandRef ref) {
        open();if(bound.source()!=source)throw new IllegalArgumentException("Different original source domain");
        Footprint result=footprints.get(ref);
        if(result==null||result.status()!=Status.MEASURED)throw new IllegalStateException("Measured footprint unavailable: "+ref);
        return result;
    }
    /** Already captured source fact, available before any cell/domain is built. No state or query authority added. */
    Footprint measuredSource(SourceContinuitySnapshot expected,SourceContinuitySnapshot.SourceBandRef ref){open();if(expected!=source)throw new IllegalArgumentException("Different source profile receipt");Footprint result=footprints.get(ref);if(result==null||result.status()!=Status.MEASURED)throw new IllegalStateException("Measured footprint unavailable: "+ref);return result;}
    EvidenceModelParameters parameters() {open();return parameters;}
    List<QueryContext> contexts() {open();return contexts;}
    SourceContinuitySnapshot source() {open();return source;}
    /** Exact owner binding for an optional source-node measurement scope; no new source work. */
    boolean belongsTo(AttemptMemoryLedger.Owner expected) {open();return owner==expected;}
    /** Existing charged source counters, not a claim that every factory operation is counted. */
    SourceContinuitySnapshot.QueryWork factoryCharges() {open();if(factoryCharges==null)throw new IllegalStateException("Producer source-cap counters unavailable");return factoryCharges;}
    LinearProfileFootprint linear(SourceContinuitySnapshot.SourceBandRef ref) {
        open();var result=linearFootprints.get(ref);if(result==null||!result.available())throw new IllegalStateException("Linear valid-sample profile unavailable: "+ref);return result;
    }
    boolean contains(SourceContinuitySnapshot.BoundReceipt bound,SourceContinuitySnapshot.SourceBandRef ref,int index) {
        measured(bound,ref);var model=linear(ref);var state=bound.rows().get(ref.row()).states().get(index);
        if(state.originalIndex()!=index)throw new IllegalArgumentException("Original index changed");
        return model.contains(state.originalCell().offsetMeters());
    }
    List<Integer> noncoreIndices(SourceContinuitySnapshot.BoundReceipt bound,SourceContinuitySnapshot.SourceBandRef ref,CancellationProbe cancellation) {
        measured(bound,ref);
        try(var transaction=owner.child("footprint-original-index-copy")) {
            var budget=new SourceContinuitySnapshot.Budget(cancellation,transaction);var result=budget.own(64L,()->new ArrayList<Integer>());
            var row=bound.rows().get(ref.row());var core=row.bands().get(ref.localOrdinal()).coreIndices();
            for(var state:row.states()){budget.step();if(!core.contains(state.originalIndex())&&contains(bound,ref,state.originalIndex())){transaction.reserve(32);result.add(state.originalIndex());}}
            var frozen=budget.own(32L+result.size()*8L,()->List.copyOf(result));transaction.transferTo(owner);return frozen;
        }
    }
    private record Event(LocalScalarProfileExtractor.FlankReceipt receipt,double threshold) { }
    private record Shape(double minimum,double maximum,double sigma,List<Double> peaks,List<Double> nested) {
        Shape {peaks=List.copyOf(peaks);nested=List.copyOf(nested);}
        boolean same(ProbabilisticProfile.Mode mode) {return !mode.groupedParent()&&minimum==mode.coreMinimumMeters()&&maximum==mode.coreMaximumMeters()&&sigma==mode.localizationSigmaMeters()&&peaks.equals(mode.peakOffsetsMeters())&&nested.equals(mode.nestedCenterOffsetsMeters());}
    }
    private record Seed(int row,String id,Shape shape,Footprint footprint) { }
    /** Owns copied diagnostics only; the ordinary collector gains no fields or allocations. */
    static final class Capture extends SourceContinuitySnapshot.Collector implements LocalScalarProfileExtractor.FlankObserver {
        final EvidenceModelParameters parameters;
        private final List<Event> events;
        private final List<Seed> seeds;
        private final List<QueryContext> contexts;
        private SourceContinuitySnapshot.QueryWork factoryCharges;
        Capture(SourceContinuitySnapshot.Budget budget, EvidenceModelParameters parameters,
                ProbabilisticStateBuilder.OriginalStatePolicy policy) {
            super(budget, policy);
            this.parameters = Objects.requireNonNull(parameters);
            budget.owner.reserve(1024);
            events = budget.own(64L, ArrayList::new);
            seeds = budget.own(64L, ArrayList::new);
            contexts = budget.own(64L, ArrayList::new);
        }
        public void observed(LocalScalarProfileExtractor.FlankReceipt receipt,double threshold) {events.add(budget.own(96L,()->new Event(receipt,threshold)));}
        void factoryCharges(long queries,long scalar,long sampling,long features) {
            if(factoryCharges!=null)throw new IllegalStateException("Producer source-cap counters already frozen");
            factoryCharges=budget.own(64L,()->new SourceContinuitySnapshot.QueryWork(queries,scalar,sampling,features));
        }
        void row(int row,LocalScalarProfileExtractor.Result features,List<ProbabilisticProfile.Mode> adapted,List<LocalScalarProfileExtractor.Sample> samples) {
            if(features.modes().size()!=adapted.size())throw new IllegalStateException("Producer adaptation cardinality changed");
            for(int ordinal=0;ordinal<features.modes().size();ordinal++) {
                budget.step();var mode=features.modes().get(ordinal);Event event=null;int matches=0;
                for(var candidate:events){budget.step();if(candidate.receipt().mode()==mode){event=candidate;matches++;}}
                int feature=ordinal;var ref=budget.own(32L,()->new SourceContinuitySnapshot.SourceBandRef(row,feature));
                Footprint footprint=copy(ref,ordinal,event,matches,samples);
                var shape=budget.own(128L+32L*(mode.peakOffsetsMeters().size()+mode.nestedCenterOffsetsMeters().size()),()->new Shape(mode.coreMinimumMeters(),mode.coreMaximumMeters(),mode.localizationSigmaMeters(),mode.peakOffsetsMeters(),mode.nestedCenterOffsetsMeters()));
                String actualId=adapted.get(ordinal).id();String id=budget.own(48L+2L*actualId.length(),()->new String(actualId));
                seeds.add(budget.own(64L,()->new Seed(row,id,shape,footprint)));
            }
            events.clear();
        }
        private Footprint copy(SourceContinuitySnapshot.SourceBandRef ref,int ordinal,Event event,int matches,List<LocalScalarProfileExtractor.Sample> samples) {
            if(matches!=1)return unavailable(ref,matches==0?"NO_EXACT_FLANK":"NONUNIQUE_FLANK");
            var receipt=event.receipt();int left=receipt.leftBracketSampleIndex(),right=receipt.rightBracketSampleIndex();
            if(!receipt.hasTwoSidedValidOutwardContinuation())return unavailable(ref,"NO_TWO_SIDED_VALID_FLANK");
            if(left<1||right>=samples.size()-1||right<=left+1||!Double.isFinite(event.threshold()))return unavailable(ref,"INVALID_RECEIPT");
            List<ObservedSample> copied=budget.own(64L,ArrayList::new);double previous=Double.NEGATIVE_INFINITY;
            for(int index=left-1;index<=right+1;index++) {
                budget.step();var sample=samples.get(index);
                if(!sample.valid()||!Double.isFinite(sample.intensity())||!(sample.offsetMeters()>previous))return unavailable(ref,"INVALID_SAMPLE_MAPPING");
                previous=sample.offsetMeters();int actualIndex=index;
                copied.add(budget.own(64L,()->new ObservedSample(actualIndex,sample.offsetMeters(),sample.intensity(),sample.valid())));
            }
            return budget.own(160L+copied.size()*8L,()->new Footprint(ref,Status.MEASURED,"EXACT_TWO_SIDED_FLANK",ordinal,left,right,samples.get(left+1).offsetMeters(),samples.get(right-1).offsetMeters(),event.threshold(),copied));
        }
        private Footprint unavailable(SourceContinuitySnapshot.SourceBandRef ref,String reason) {return budget.own(160L,()->new Footprint(ref,Status.UNAVAILABLE,reason,-1,-1,-1,Double.NaN,Double.NaN,Double.NaN,List.of()));}
        void context(ProbabilisticProfile left,ProbabilisticProfile.Mode a,ProbabilisticProfile right,ProbabilisticProfile.Mode b,
                boolean ordinary,ProbabilisticProfileFactory.RasterIntervalEvidence.IntervalTrace trace,double result,SourceContinuitySnapshot.QueryWork work,
                EvidenceSnapshot evidence,ScalarEvidenceField field,boolean prepared) {
            contexts.add(budget.own(512L+2L*(a.id().length()+b.id().length()),()->new QueryContext(left.profileIndex(),new String(a.id()),right.profileIndex(),new String(b.id()),ordinary?SourceContinuitySnapshot.QueryKind.MODE_CENTRE:SourceContinuitySnapshot.QueryKind.RMS_CANDIDATE_CENTRE,
                trace.left==null?null:new MetricPoint(trace.left.xMeters(),trace.left.yMeters()),trace.right==null?null:new MetricPoint(trace.right.xMeters(),trace.right.yMeters()),parameters.localization(),trace.referenceProminence,trace.referenceAmplitude,result,work,evidence,field,prepared)));
        }
        SourceBandFootprints freezeFootprints(SourceContinuitySnapshot source,AttemptMemoryLedger.Owner resultOwner) {
            Map<SourceContinuitySnapshot.SourceBandRef,Footprint> result=budget.own(64L,HashMap::new);
            Map<SourceContinuitySnapshot.SourceBandRef,LinearProfileFootprint> models=budget.own(64L,HashMap::new);
            for(int r=0;r<source.profiles().size();r++)for(int m=0;m<source.profiles().get(r).modes().size();m++) {
                budget.step();var mode=source.profiles().get(r).modes().get(m);Seed found=null;int matches=0;
                for(var seed:seeds){budget.step();if(seed.row()==r&&seed.id().equals(mode.id())){found=seed;matches++;}}
                int row=r,ordinal=m;var ref=budget.own(32L,()->new SourceContinuitySnapshot.SourceBandRef(row,ordinal));
                Footprint footprint;
                if(matches!=1||!found.shape().same(mode))footprint=unavailable(ref,"FINAL_MODE_UNMAPPABLE");
                else {var f=found.footprint();footprint=budget.own(192L,()->new Footprint(ref,f.status(),f.reason(),f.featureOrdinal(),f.leftBracket(),f.rightBracket(),f.minimumOffset(),f.maximumOffset(),f.threshold(),f.samples()));}
                result.put(ref,footprint);
                var factual=footprint;models.put(ref,budget.own(192L,()->linearProfile(factual,budget)));
            }
            return budget.own(264L+result.size()*320L+contexts.size()*16L,()->new SourceBandFootprints(source,resultOwner,parameters,result,models,contexts,factoryCharges));
        }
    }
}
