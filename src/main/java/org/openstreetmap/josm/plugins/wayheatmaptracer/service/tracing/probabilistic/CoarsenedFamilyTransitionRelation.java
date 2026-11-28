package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;
import java.util.*;
/** Immutable per-history ORIGINAL pair relation. A shared state never permits a history change. */
final class CoarsenedFamilyTransitionRelation {
    enum Kind { MODEL_DEBIASED_HISTORY, MODEL_TOPOLOGY_APPROACH }
    /** Pure graph declarations are deliberately not PairAdmission or source authority. */
    record DeclaredPair(int row,int from,int to){DeclaredPair{if(row<0||from<0||to<0)throw new IllegalArgumentException("Negative original index");}}
    record DeclaredViability(List<List<Integer>> domains,List<DeclaredPair> pairs){DeclaredViability{domains=domains.stream().map(List::copyOf).toList();pairs=List.copyOf(pairs);}}
    static final class PairAdmission {
        private final SourceCoarsenedObservationHistory.Context context;private final SourceCoarsenedObservationHistory.BoundHistory history;
        private final DeclaredPair pair;private final Kind kind;private final ProbabilisticProfileFactory.SourceOriginalPairValidity hard;
        private PairAdmission(SourceCoarsenedObservationHistory.Context context,SourceCoarsenedObservationHistory.BoundHistory history,DeclaredPair pair,Kind kind,ProbabilisticProfileFactory.SourceOriginalPairValidity hard){this.context=context;this.history=history;this.pair=pair;this.kind=kind;this.hard=hard;}
    }
    private final SourceCoarsenedObservationHistory.Context context;private final SourceCoarsenedObservationHistory.BoundHistory history;
    private final List<PairAdmission> observations;private final DeclaredViability viable;
    private CoarsenedFamilyTransitionRelation(SourceCoarsenedObservationHistory.Context context,SourceCoarsenedObservationHistory.BoundHistory history,List<PairAdmission> observations,DeclaredViability viable){this.context=context;this.history=history;this.observations=List.copyOf(observations);this.viable=viable;}
    /** The only minting path requires a complete bound history and its own actual hard-mask check. */
    static PairAdmission inspect(SourceCoarsenedObservationHistory.Context c,SourceCoarsenedObservationHistory.BoundHistory h,int row,int from,int to,SourceContinuitySnapshot.Budget budget, SourceCoarsenedLocalizationCostView.PreparationWork work){
        c.open(budget);var facts=h.facts(c);if(!facts.complete()||row<0||row+1>=facts.assignments().size()||!h.eventCovers(c,row))throw new IllegalStateException("INCOMPLETE history event");
        work.entered++;
        var hard=c.query.inspectOriginalPair(c.scope,row,from,to,budget);
        if (hard.status() == ProbabilisticProfileFactory.SourceOriginalPairValidity.Status.VALID) work.hardAdmitted++;
        var kind=c.produced.source().profiles().get(row).exactAnchorOffsetMeters().isPresent()||c.produced.source().profiles().get(row+1).exactAnchorOffsetMeters().isPresent()?Kind.MODEL_TOPOLOGY_APPROACH:Kind.MODEL_DEBIASED_HISTORY;
        return budget.own(160L,()->new PairAdmission(c,h,new DeclaredPair(row,from,to),kind,hard));
    }
    static CoarsenedFamilyTransitionRelation bind(SourceCoarsenedObservationHistory.Context c,SourceCoarsenedObservationHistory.BoundHistory h,List<List<Integer>> domains,List<PairAdmission> observations,SourceContinuitySnapshot.Budget budget){
        c.open(budget);if(!h.facts(c).complete())throw new IllegalStateException("INCOMPLETE history");var rows=c.bound.rows();if(domains.size()!=rows.size())throw new IllegalArgumentException("Original row count");
        for(int r=0;r<rows.size();r++){budget.step();if(domains.get(r).isEmpty())throw new IllegalStateException("INCOMPLETE_MISSING_DOMAIN");for(int i:domains.get(r)){budget.step();if(i<0||i>=rows.get(r).states().size()||rows.get(r).states().get(i).originalIndex()!=i)throw new IllegalArgumentException("Foreign original state");var anchor=c.produced.source().profiles().get(r).exactAnchorOffsetMeters();if(anchor.isPresent()&&(domains.get(r).size()!=1||rows.get(r).states().get(i).originalCell().offsetMeters()!=anchor.getAsDouble()))throw new IllegalArgumentException("Fixed singleton port");}}
        long scratchBytes = Math.addExact(512L, Math.multiplyExact(160L, observations.size()));
        try (var scratch = budget.owner.reserve(scratchBytes)) {
            List<DeclaredPair> admitted = new ArrayList<>(observations.size());
            Set<DeclaredPair> unique = new HashSet<>();
            for (var observation : observations) {
                budget.step();
                var pair = observation.pair;
                if (observation.context != c || observation.history != h || !unique.add(pair)
                        || !domains.get(pair.row).contains(pair.from) || !domains.get(pair.row + 1).contains(pair.to)
                        || !h.eventCovers(c, pair.row)) {
                    throw new IllegalArgumentException("Foreign or duplicate history pair");
                }
                if (observation.hard.valid(c.scope, pair.row, pair.from, pair.to, budget)) admitted.add(pair);
            }
            var viable = computeDeclared(domains, admitted, budget);
            return budget.own(192L + observations.size() * 32L,
                () -> new CoarsenedFamilyTransitionRelation(c, h, observations, viable));
        }
    }
    /** Reuse reviewed R1 forward/back mechanics with THIS shared preparation budget, without a fresh pool. */
    static DeclaredViability computeDeclared(List<List<Integer>> domains,List<DeclaredPair> pairs,SourceContinuitySnapshot.Budget budget){
        budget.step();int n=domains.size();if(n<1)throw new IllegalArgumentException("No original rows");long cells=0;for(var row:domains)cells=Math.addExact(cells,row.size());budget.owner.reserve(Math.addExact(256L+128L*n,Math.addExact(160L*cells,160L*pairs.size())));
        List<Set<Integer>> f=new ArrayList<>(),back=new ArrayList<>();for(var row:domains){budget.step();if(new HashSet<>(row).size()!=row.size())throw new IllegalArgumentException("Duplicate original state");f.add(new HashSet<>());back.add(new HashSet<>());}Set<DeclaredPair> unique=new HashSet<>();for(var p:pairs){budget.step();if(p.row+1>=n||!domains.get(p.row).contains(p.from)||!domains.get(p.row+1).contains(p.to)||!unique.add(p))throw new IllegalArgumentException("Foreign/duplicate original pair");}
        // Counts, bucket objects and exact-capacity reference arrays are temporary and
        // reserved before allocation. Their contents retain the input pair order.
        long indexBytes=Math.addExact(256L,Math.addExact(Math.multiplyExact(128L,n),Math.multiplyExact(16L,pairs.size())));
        try(var indexReservation=budget.owner.reserve(indexBytes)){
            int[] counts=new int[n];for(var p:pairs){budget.step();counts[p.row]++;}
            List<List<DeclaredPair>> byRow=new ArrayList<>(n);for(int r=0;r<n;r++){budget.step();byRow.add(new ArrayList<>(counts[r]));}
            for(var p:pairs){budget.step();byRow.get(p.row).add(p);}
            f.get(0).addAll(domains.get(0));back.get(n-1).addAll(domains.get(n-1));
            for(int r=0;r+1<n;r++){budget.step();for(var p:byRow.get(r)){budget.step();if(f.get(r).contains(p.from))f.get(r+1).add(p.to);}}
            for(int r=n-2;r>=0;r--){budget.step();for(var p:byRow.get(r)){budget.step();if(back.get(r+1).contains(p.to))back.get(r).add(p.from);}}
            List<List<Integer>> viable=new ArrayList<>();for(int r=0;r<n;r++){budget.step();List<Integer> row=new ArrayList<>();for(int i:domains.get(r)){budget.step();if(f.get(r).contains(i)&&back.get(r).contains(i))row.add(i);}viable.add(row);}List<DeclaredPair> relation=new ArrayList<>();for(var p:pairs){budget.step();if(viable.get(p.row).contains(p.from)&&viable.get(p.row+1).contains(p.to))relation.add(p);}return budget.own(128L+cells*32L+relation.size()*16L,()->new DeclaredViability(viable,relation));
        }
    }
    private void open(SourceCoarsenedObservationHistory.Context expected,SourceContinuitySnapshot.Budget budget){context.open(budget);if(expected!=context)throw new IllegalArgumentException("Foreign relation context");history.facts(context);}
    List<List<Integer>> domains(SourceCoarsenedObservationHistory.Context expected,SourceContinuitySnapshot.Budget budget){open(expected,budget);return viable.domains;}
    List<DeclaredPair> pairs(SourceCoarsenedObservationHistory.Context expected,SourceContinuitySnapshot.Budget budget){open(expected,budget);return viable.pairs;}
    boolean admits(SourceCoarsenedObservationHistory.Context expected,int row,int from,int to,SourceContinuitySnapshot.Budget budget){open(expected,budget);budget.step();return viable.pairs.contains(new DeclaredPair(row,from,to));}
}
