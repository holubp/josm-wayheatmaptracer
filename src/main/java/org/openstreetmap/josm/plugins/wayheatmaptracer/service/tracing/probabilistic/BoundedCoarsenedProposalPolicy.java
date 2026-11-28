package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import java.util.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.SourceCoarsenedObservationHistory.*;

/** One-shot, declared-only source grammar exploration. Never grants producer/factor authority. */
final class BoundedCoarsenedProposalPolicy {
    static final String AUTHORITY="DECLARED_ONLY_NOT_SOURCE_BOUND";
    static final Limits CHARACTERIZATION=new Limits(65_536,8,8*1024*1024,1024*1024);
    record Input(List<List<Band>> rows,List<? extends DecisionEdge> links,Set<Integer> fixedPorts,
                 int firstRow,int lastRow,String statePolicyProvenance) {
        Input {
            Objects.requireNonNull(rows);Objects.requireNonNull(links);Objects.requireNonNull(fixedPorts);
            Objects.requireNonNull(statePolicyProvenance);
            if(firstRow<0||lastRow<firstRow||lastRow>=rows.size()||statePolicyProvenance.isBlank())throw new IllegalArgumentException("Declared scope/policy missing");
            rows=rows.stream().map(List::copyOf).toList();links=List.copyOf(links);fixedPorts=Set.copyOf(fixedPorts);
            for(int port:fixedPorts)if(port<0||port>=rows.size())throw new IllegalArgumentException("Foreign fixed port");
        }
    }
    record Limits(long maxTransitions,int maxRetained,long maxScratchBytes,long maxSummaryBytes) {
        Limits {if(maxTransitions<1||maxRetained<1||maxRetained>8||maxScratchBytes<1024||maxSummaryBytes<1024)throw new IllegalArgumentException("Invalid frozen limits");}
    }
    enum PolicyReason { TRANSITION_LIMIT, SCRATCH_LIMIT, RETENTION_LIMIT, SUMMARY_LIMIT, LOCAL_CLOSURE_UNEXPLORED, SOURCE_GAP_PRUNING, INGRESS_PREFIX_PRUNING }
    enum EvidenceReason { REQUIRED_EVENT_UNKNOWN, INCOMPLETE_CHART, INCOMPLETE_HISTORY, SCREEN_UNKNOWN, COMPONENT_CAPACITY, SOURCE_BYPASS_UNCERTAIN }
    enum Stage { LOCAL_CLOSURE, EDITS, SLOTS, OUTSIDE_PATH, EVIDENCE_INDEX, GAP_FEASIBILITY, ALTERNATIVE_FILTER, SLOT_AVAILABILITY, SLOT_PROPAGATION, ALTERNATIVE_PRODUCT, GAP_MATCH, INGRESS, HISTORY_GRAPH, EPISODES, PARTITIONS, CONSISTENCY, SCREEN, RETAIN, INGRESS_PREFIX }
    enum Role { ENSEMBLE, ELEMENTARY, RIVAL }
    enum CandidateVisit { INCOMPLETE, OWNED_CONFLICT, OWNED_UNKNOWN, OWNED_CLEAR, RETAINED }
    enum Coverage { SUPERSET }
    enum Cardinality { UNKNOWN }
    record GrammarRoot(Input input,Set<Role> modes,String phase,Coverage coverage,Cardinality cardinality) {}
    record RoleDescription(Role role,Input input,String status) {}
    record Derivation(History history,List<String> boundaryChoices,List<EventEdge> gapChoices,
                      ReferenceEpisode parentReference,int elementaryRank,History parentHistory,boolean parentEnsembleEligible) {
        Derivation {boundaryChoices=List.copyOf(boundaryChoices);gapChoices=List.copyOf(gapChoices);}
    }
    static final class Token {
        private final Object run;private final Input input;private final SourceContinuitySnapshot.Budget budget;
        private final Derivation derivation;
        private Token(Object run,Input input,SourceContinuitySnapshot.Budget budget,Derivation derivation){this.run=run;this.input=input;this.budget=budget;this.derivation=derivation;}
        String authority(){return AUTHORITY;}
    }
    static final class Result {
        private final Object run;private final Input input;private final SourceContinuitySnapshot.Budget budget;
        private final List<Token> retained;private final Set<PolicyReason> policy;private final Set<EvidenceReason> evidence;
        private final List<GrammarRoot> unresolved;private final List<RoleDescription> roles;
        private final long transitions,chargedWork,scratchPeakBytes,retainedBytes,geometricPrunedAlternatives,sourcePrunedAlternatives,screenCalls,inputScreenIndexBuilds,realizationScreenIndexBuilds,fullProducts,prunedPrefixes,admittedRealizations;private final boolean closureComplete,sourceComplete,sourceInterruptedCache,sourceInterruptedFilter;private final long[] phaseWork,candidateVisits,sourceReasons;private final long sourceOriginal,sourceDistinct,sourceRetained,sourcePairs,firstEnsembleDebit,firstEnsembleReserve;private final String stoppedPhase;
        private final long ingressPrefixBoundaries,ingressPrefixTested,ingressPrefixRejected;private final String ingressPrefixStop;private final int ingressPrefixBoundary;
        private Result(Gate gate,boolean closure){
            ingressPrefixBoundaries=gate.ingressPrefixBoundaries;ingressPrefixTested=gate.ingressPrefixTested;ingressPrefixRejected=gate.ingressPrefixRejected;ingressPrefixStop=gate.ingressPrefixStop;ingressPrefixBoundary=gate.ingressPrefixBoundary;
            sourceComplete=gate.sourceComplete;sourceInterruptedCache=gate.sourceInterruptedCache;sourceInterruptedFilter=gate.sourceInterruptedFilter;sourceOriginal=gate.sourceOriginal;sourceDistinct=gate.sourceDistinct;sourceRetained=gate.sourceRetained;sourcePairs=gate.sourcePairs;sourceReasons=gate.sourceReasons.clone();firstEnsembleDebit=gate.firstEnsembleDebit;firstEnsembleReserve=gate.firstEnsembleReserve;candidateVisits=gate.candidateVisits.clone();phaseWork=gate.phaseWork.clone();stoppedPhase=gate.stoppedStage==null?gate.phase:gate.stoppedStage.name();run=gate.run;input=gate.input;budget=gate.budget;retained=List.copyOf(gate.retained);
            policy=Set.copyOf(gate.policy);evidence=Set.copyOf(gate.evidence);closureComplete=closure;
            unresolved=policy.isEmpty()&&evidence.isEmpty()?List.of():List.of(new GrammarRoot(input,Set.of(Role.ENSEMBLE,Role.ELEMENTARY,Role.RIVAL),stoppedPhase,Coverage.SUPERSET,Cardinality.UNKNOWN));
            roles=List.of(new RoleDescription(Role.ENSEMBLE,input,"POSSIBLE_NOT_ADMITTED"),new RoleDescription(Role.ELEMENTARY,input,"POSSIBLE_NOT_ADMITTED"),new RoleDescription(Role.RIVAL,input,"POSSIBLE_NOT_ADMITTED"));
            transitions=gate.transitions;chargedWork=budget.consumed()-gate.initialUnits;scratchPeakBytes=gate.peak;retainedBytes=gate.summaryUsed;
            geometricPrunedAlternatives=gate.geometricPrunedAlternatives;sourcePrunedAlternatives=gate.sourcePrunedAlternatives;screenCalls=gate.screenCalls;inputScreenIndexBuilds=gate.inputScreenIndexBuilds;realizationScreenIndexBuilds=gate.realizationScreenIndexBuilds;fullProducts=gate.fullProducts;prunedPrefixes=gate.prunedPrefixes;admittedRealizations=gate.admittedRealizations;
        }
        List<Token> retained(){return retained;} boolean policyIncomplete(){return !policy.isEmpty();}
        boolean evidenceIncomplete(){return !evidence.isEmpty();}Set<PolicyReason> policyReasons(){return policy;}
        Set<EvidenceReason> evidenceReasons(){return evidence;}List<GrammarRoot> unresolved(){return unresolved;}
        List<RoleDescription> roles(){return roles;}long transitions(){return transitions;}long chargedWork(){return chargedWork;}
        long scratchPeakBytes(){return scratchPeakBytes;}long retainedBytes(){return retainedBytes;}boolean closureComplete(){return closureComplete;}
        long[] candidateVisits(){return candidateVisits.clone();}
        long candidateVisits(CandidateVisit outcome){return candidateVisits[outcome.ordinal()];}
        long[] phaseWork(){return phaseWork.clone();}String stoppedPhase(){return stoppedPhase;}
        long ingressPrefixBoundaries(){return ingressPrefixBoundaries;}long ingressPrefixTested(){return ingressPrefixTested;}long ingressPrefixRejected(){return ingressPrefixRejected;}String ingressPrefixStop(){return ingressPrefixStop;}int ingressPrefixBoundary(){return ingressPrefixBoundary;}
        boolean sourceComplete(){return sourceComplete;}boolean sourceInterruptedCache(){return sourceInterruptedCache;}boolean sourceInterruptedFilter(){return sourceInterruptedFilter;}long sourceOriginal(){return sourceOriginal;}long sourceDistinct(){return sourceDistinct;}long sourceRetained(){return sourceRetained;}long sourcePairs(){return sourcePairs;}
        long sourceReason(CoarsenedGapSearchFeasibility.Reason reason){return sourceReasons[reason.ordinal()];}
        OptionalLong firstEnsembleDebit(){return firstEnsembleDebit<0?OptionalLong.empty():OptionalLong.of(firstEnsembleDebit);}
        OptionalLong firstEnsembleReserve(){return firstEnsembleReserve<0?OptionalLong.empty():OptionalLong.of(firstEnsembleReserve);}
        Input input(){return input;}
        long geometricPrunedAlternatives(){return geometricPrunedAlternatives;}long sourcePrunedAlternatives(){return sourcePrunedAlternatives;}
        long fullProducts(){return fullProducts;}long prunedPrefixes(){return prunedPrefixes;}long admittedRealizations(){return admittedRealizations;}
        long screenCalls(){return screenCalls;}long inputScreenIndexBuilds(){return inputScreenIndexBuilds;}long realizationScreenIndexBuilds(){return realizationScreenIndexBuilds;}
        Derivation derivation(Token token,Input expected,SourceContinuitySnapshot.Budget current){
            current.cancellation.checkpoint();if(current.owner.isClosed())throw new IllegalStateException("Closed declared owner");
            if(expected!=input||current!=budget||token==null||token.run!=run||token.input!=input||token.budget!=budget||!retained.contains(token))throw new IllegalArgumentException("Foreign declared token/run/input/owner");
            current.step();return token.derivation;
        }
        History history(Token token,Input expected,SourceContinuitySnapshot.Budget current){return derivation(token,expected,current).history();}
    }
    private static final class PlannedStop extends RuntimeException {
        final PolicyReason reason;PlannedStop(PolicyReason reason){super(null,null,false,false);this.reason=reason;}
    }
    /** Explicit gate passed to every nonconstant grammar helper and collection operation. */
    static final class Gate {
        final Input input;final Limits limits;final SourceContinuitySnapshot.Budget budget;final Object run=new Object();
        final long initialUnits;final Arena owner;final List<Token> retained=new ArrayList<>(8);
        final EnumSet<PolicyReason> policy=EnumSet.noneOf(PolicyReason.class);
        final EnumSet<EvidenceReason> evidence=EnumSet.noneOf(EvidenceReason.class);
        final long[] candidateVisits=new long[CandidateVisit.values().length];
        final long[] phaseWork=new long[Stage.values().length];Stage stage=Stage.LOCAL_CLOSURE,stoppedStage;
        long transitions,used=1024,peak=1024,summaryUsed=1024,geometricPrunedAlternatives,sourcePrunedAlternatives;String phase="LOCAL_CLOSURE";boolean hasEnsemble;
        long screenCalls,inputScreenIndexBuilds,realizationScreenIndexBuilds,fullProducts,prunedPrefixes,admittedRealizations,sourcePairs,sourceOriginal,sourceDistinct,sourceRetained,firstEnsembleDebit=-1,firstEnsembleReserve=-1;
        long ingressPrefixBoundaries,ingressPrefixTested,ingressPrefixRejected;String ingressPrefixStop="COMPLETED";int ingressPrefixBoundary=-1;
        final long[] sourceReasons=new long[CoarsenedGapSearchFeasibility.Reason.values().length];boolean sourceComplete,sourceInterruptedCache,sourceInterruptedFilter;
        Gate(Input input,Limits limits,SourceContinuitySnapshot.Budget budget){this.input=input;this.limits=limits;this.budget=budget;initialUnits=budget.consumed();owner=new Arena(this);}
        void open(){budget.cancellation.checkpoint();if(budget.owner.isClosed())throw new IllegalStateException("Closed bounded owner");}
        void step(){open();if(transitions+1+retained.size()>=limits.maxTransitions()){stoppedStage=stage;throw new PlannedStop(PolicyReason.TRANSITION_LIMIT);}budget.step();transitions++;phaseWork[stage.ordinal()]++;}
        void allocate(long bytes){step();if(bytes<0||bytes>limits.maxScratchBytes()-used)throw new PlannedStop(PolicyReason.SCRATCH_LIMIT);used+=bytes;peak=Math.max(peak,used);}
        void release(long bytes){used-=bytes;if(used<0)throw new AssertionError("Scratch release underflow");}
        long decisionBytes(List<List<Band>> rows,int edges){long bands=0;for(var row:rows){step();bands+=row.size();}return 8192+4096*(bands+edges)+8192L*rows.size();}
        <T> List<T> list(){allocate(128);return new ChargedList<>(this);}
        <T> List<T> rowPrefix(int capacity){if(capacity<0)throw new IllegalArgumentException("Negative row-prefix capacity");allocate(64+8L*capacity);return new FixedRowPrefix<>(this,capacity);}
        <T> List<T> list(Collection<? extends T> values){var result=this.<T>list();for(var value:values){step();result.add(value);}return result;}
        <T> Set<T> set(){allocate(128);return new ChargedSet<>(this);}
        <T> Set<T> set(Collection<? extends T> values){var result=this.<T>set();for(var value:values){step();result.add(value);}return result;}
        <K,V> Map<K,V> map(){allocate(96);return new ChargedMap<>(this);}
        <T> ArrayDeque<T> queue(){allocate(256);return new ChargedQueue<>(this);}
        <T> List<T> freeze(Collection<? extends T> values){allocate(32+16L*values.size());for(var ignored:values)step();return List.copyOf(values);}
        <T> Set<T> immutableSet(Set<T> values){allocate(32+32L*values.size());for(var ignored:values)step();return Collections.unmodifiableSet(values);}
        Map<SourceContinuitySnapshot.SourceBandRef,List<DecisionEdge>> incoming,outgoing;
        Map<EventEdge,FactStatus> connections;
        void indexLinks(List<? extends DecisionEdge> links){
            incoming=map();outgoing=map();connections=map();
            for(var edge:links){step();incoming.computeIfAbsent(edge.to(),ignored->list()).add(edge);outgoing.computeIfAbsent(edge.from(),ignored->list()).add(edge);connections.put(new EventEdge(edge.from(),edge.to(),edge.to().row()!=edge.from().row()+1),edge.status());}
        }
        boolean connected(SourceContinuitySnapshot.SourceBandRef from,SourceContinuitySnapshot.SourceBandRef to,boolean onlySupported){
            step();var value=connections.get(new EventEdge(from,to,to.row()!=from.row()+1));return value==FactStatus.SUPPORTED||!onlySupported&&value==FactStatus.MODEL_MISSING;
        }
        Branch branch(){long mark=used;allocate(64);return new Branch(this,mark);}
        Primitive primitive(EventKind kind,List<SourceContinuitySnapshot.SourceBandRef> from,List<SourceContinuitySnapshot.SourceBandRef> to){allocate(96+16L*(from.size()+to.size()));for(var ignored:from)step();for(var ignored:to)step();return new Primitive(kind,from,to);}
        OrderedAlternative alternative(String id,int boundary,List<Primitive> primitives,List<EventEdge> edges){allocate(128+16L*(primitives.size()+edges.size()));for(var ignored:primitives)step();for(var ignored:edges)step();return new OrderedAlternative(id,boundary,primitives,edges);}
        ReferenceEpisode reference(int first,int last,List<SourceContinuitySnapshot.SourceBandRef> witnesses){allocate(64+16L*witnesses.size());for(var ignored:witnesses)step();return new ReferenceEpisode(first,last,witnesses);}
        Assignment assignment(SourceContinuitySnapshot.SourceBandRef ref,Set<Integer> components){allocate(256+96L*components.size());for(var ignored:components)step();return new Assignment(ref,components);}
        History history(int count,ReferenceEpisode reference,List<List<Assignment>> rows,boolean complete,String origin){allocate(96+32L*rows.size());for(var row:rows){step();allocate(32+16L*row.size());for(var ignored:row)step();}return new History(count,reference,rows,complete,origin);}
        void finish(){open();budget.step();transitions++;for(var ignored:retained)budget.step();open();}
        void retain(History history,List<String> boundaries,List<EventEdge> gaps){
            step();if(!history.complete()){evidence.add(EvidenceReason.INCOMPLETE_HISTORY);return;}
            // One slot stays available for a complete ensemble despite arbitrarily many elementary leaves.
            int available=history.componentCount()>1||hasEnsemble?limits.maxRetained():limits.maxRetained()-1;
            if(retained.size()>=available){policy.add(PolicyReason.RETENTION_LIMIT);return;}
            if(parentHistory==null)throw new IllegalStateException("Missing whole parent derivation");
            for(var token:retained){step();var d=token.derivation;if(same(d.history(),history)&&same(d.parentHistory(),parentHistory)&&d.parentEnsembleEligible()==parentEnsembleEligible&&d.elementaryRank()==parentRank&&equalList(d.boundaryChoices(),boundaries)&&equalList(d.gapChoices(),gaps))return;}
            long bytes=256+96L*history.assignments().size()+96L*boundaries.size()+96L*gaps.size()+64+16L*history.reference().witnesses().size();
            for(var row:history.assignments()){step();for(var a:row){step();bytes+=320+96L*a.components().size();}}
            bytes+=192+96L*parentHistory.assignments().size()+64+16L*parentHistory.reference().witnesses().size();for(var row:parentHistory.assignments()){step();for(var a:row){step();bytes+=320+96L*a.components().size();}}
            if(bytes>limits.maxSummaryBytes()-summaryUsed)throw new PlannedStop(PolicyReason.SUMMARY_LIMIT);
            // Parent rank is recovered from the exact unprojected reference in the callback below.
            Derivation d=new Derivation(history,freeze(boundaries),freeze(gaps),parentReference,parentRank,parentHistory,parentEnsembleEligible);
            if(transitions+1+retained.size()+1>limits.maxTransitions()){stoppedStage=stage;throw new PlannedStop(PolicyReason.TRANSITION_LIMIT);}
            summaryUsed+=bytes;retained.add(new Token(run,input,budget,d));if(history.componentCount()>1&&firstEnsembleDebit<0){firstEnsembleDebit=transitions;firstEnsembleReserve=1+retained.size();}candidateVisits[CandidateVisit.RETAINED.ordinal()]++;hasEnsemble|=history.componentCount()>1;
            if(retained.size()==limits.maxRetained())throw new PlannedStop(PolicyReason.RETENTION_LIMIT);
        }
        ReferenceEpisode parentReference;int parentRank=-1;History parentHistory;boolean parentEnsembleEligible;
        private boolean equalList(List<?> a,List<?> z){step();if(a.size()!=z.size())return false;for(int i=0;i<a.size();i++){step();if(!Objects.equals(a.get(i),z.get(i)))return false;}return true;}
        private boolean same(History a,History z){
            step();if(a.componentCount()!=z.componentCount()||!a.reference().equals(z.reference())||a.assignments().size()!=z.assignments().size())return false;
            for(int r=0;r<a.assignments().size();r++){step();var x=a.assignments().get(r);var y=z.assignments().get(r);if(x.size()!=y.size())return false;for(int k=0;k<x.size();k++){step();if(!x.get(k).equals(y.get(k)))return false;}}return true;
        }
    }
    static final class Branch implements AutoCloseable {
        private Gate gate;private final long mark;Branch(Gate gate,long mark){this.gate=gate;this.mark=mark;}
        public void close(){if(gate!=null){gate.used=mark;gate=null;}}
    }
    /** Scratch claims are suballocations of the pre-reserved arena, never another Budget/pool. */
    static final class Arena {
        private final Gate gate;Arena(Gate gate){this.gate=gate;}
        Claim reserve(long bytes){gate.allocate(bytes);return new Claim(gate,bytes);}
        boolean isClosed(){return gate.budget.owner.isClosed();}
    }
    static final class Claim implements AutoCloseable {
        private Gate gate;private final long bytes;Claim(Gate gate,long bytes){this.gate=gate;this.bytes=bytes;}
        public void close(){if(gate!=null){gate.release(bytes);gate=null;}}
    }
    /** Whole backing is charged before any row-frame mark; appends cannot resize it. */
    private static final class FixedRowPrefix<T> extends ArrayList<T> {
        final Gate gate;final int capacity;FixedRowPrefix(Gate gate,int capacity){super(capacity);this.gate=gate;this.capacity=capacity;}
        public boolean add(T value){gate.step();if(size()>=capacity)throw new IllegalStateException("Row-prefix capacity exceeded");return super.add(value);}
        public void add(int index,T value){gate.step();if(size()>=capacity)throw new IllegalStateException("Row-prefix capacity exceeded");super.add(index,value);}
        public T remove(int index){gate.step();return super.remove(index);}
        public void clear(){gate.step();while(!isEmpty())remove(size()-1);}
    }
    private static final class ChargedList<T> extends ArrayList<T> {
        final Gate gate;ChargedList(Gate gate){this.gate=gate;}
        public boolean add(T value){gate.allocate(64);return super.add(value);}
        public void add(int index,T value){gate.allocate(64);super.add(index,value);}
        public boolean addAll(Collection<? extends T> values){for(var value:values){gate.step();add(value);}return !values.isEmpty();}
        public T remove(int index){gate.step();T value=super.remove(index);gate.release(32);return value;}
        public boolean contains(Object value){for(var item:this){gate.step();if(Objects.equals(item,value))return true;}return false;}
        public int indexOf(Object value){for(int i=0;i<size();i++){gate.step();if(Objects.equals(get(i),value))return i;}return -1;}
        public void clear(){gate.step();while(!isEmpty())remove(size()-1);}
    }
    private static final class ChargedSet<T> extends LinkedHashSet<T> {
        final Gate gate;ChargedSet(Gate gate){this.gate=gate;}
        public int hashCode(){int hash=0;for(var value:this){gate.step();hash+=Objects.hashCode(value);}return hash;}
        public boolean equals(Object other){gate.step();if(other==this)return true;if(!(other instanceof Set<?> values)||size()!=values.size())return false;for(var value:values){gate.step();if(!contains(value))return false;}return true;}
        public boolean add(T value){gate.step();if(super.contains(value))return false;gate.allocate(96);return super.add(value);}
        public boolean remove(Object value){gate.step();if(!super.remove(value))return false;gate.release(48);return true;}
        public boolean addAll(Collection<? extends T> values){boolean change=false;for(var value:values){gate.step();change|=add(value);}return change;}
        public void clear(){gate.step();var iterator=super.iterator();while(iterator.hasNext()){gate.step();iterator.next();iterator.remove();gate.release(48);}}
    }
    private static final class ChargedMap<K,V> extends LinkedHashMap<K,V> {
        final Gate gate;ChargedMap(Gate gate){this.gate=gate;}
        public V put(K key,V value){gate.step();if(!super.containsKey(key))gate.allocate(128);return super.put(key,value);}
        public V putIfAbsent(K key,V value){gate.step();V prior=super.get(key);if(prior==null)put(key,value);return prior;}
        public void putAll(Map<? extends K,? extends V> other){for(var entry:other.entrySet()){gate.step();put(entry.getKey(),entry.getValue());}}
        public V computeIfAbsent(K key,java.util.function.Function<? super K,? extends V> fn){gate.step();V value=super.get(key);if(value==null){value=fn.apply(key);put(key,value);}return value;}
        public V merge(K key,V value,java.util.function.BiFunction<? super V,? super V,? extends V> fn){gate.step();V old=super.get(key);V result=old==null?value:fn.apply(old,value);put(key,result);return result;}
    }
    private static final class ChargedQueue<T> extends ArrayDeque<T> {
        final Gate gate;ChargedQueue(Gate gate){this.gate=gate;}
        public boolean add(T value){gate.allocate(64);return super.add(value);}
        public T remove(){gate.step();T value=super.remove();gate.release(32);return value;}
    }
    static Result analyzeDeclared(Input input,Limits limits,SourceContinuitySnapshot.Budget budget){
        Objects.requireNonNull(input);Objects.requireNonNull(limits);Objects.requireNonNull(budget);
        budget.cancellation.checkpoint();if(budget.owner.isClosed())throw new IllegalStateException("Closed bounded owner");
        try(var scratch=budget.owner.reserve(limits.maxScratchBytes());var publication=budget.owner.reserve(limits.maxSummaryBytes())){
            Gate gate=new Gate(input,limits,budget);
            boolean closure=false;
            try {
                var proposal=GatedCoarsenedDeclaredGrammar.orderedProposal(input.rows(),gate);closure=true;gate.phase="EVIDENCE_INDEX";gate.stage=Stage.EVIDENCE_INDEX;
                Map<EventEdge,DecisionEdge> values=gate.map();
                for(var fact:input.links()){
                    gate.step();var edge=new EventEdge(fact.from(),fact.to(),fact.to().row()!=fact.from().row()+1);
                    if(!proposal.edges().contains(edge)||values.putIfAbsent(edge,fact)!=null)throw new IllegalArgumentException("Foreign/duplicate declared receipt");
                    if(fact.status()==FactStatus.UNKNOWN)gate.evidence.add(EvidenceReason.REQUIRED_EVENT_UNKNOWN);
                }
                // Missing gap receipts have no ordinary alternative edge to expose
                // them during filtering. An absent required fact is still UNKNOWN.
                for(var edge:proposal.edges()){gate.step();if(!values.containsKey(edge))gate.evidence.add(EvidenceReason.REQUIRED_EVENT_UNKNOWN);}
                if(proposal.status()!=Status.COMPLETE)gate.evidence.add(EvidenceReason.INCOMPLETE_CHART);
                else traverse(proposal,values,gate);
            } catch(PlannedStop stop){gate.policy.add(stop.reason);if(gate.stage==Stage.INGRESS_PREFIX||gate.stoppedStage==Stage.INGRESS_PREFIX)gate.ingressPrefixStop="INTERRUPTED";if(!closure)gate.policy.add(PolicyReason.LOCAL_CLOSURE_UNEXPLORED);}
            gate.finish();Result result=new Result(gate,closure);
            publication.adopt(result);return result;
        }
    }
    private static void traverse(GatedCoarsenedDeclaredGrammar.OrderedProposal proposal,Map<EventEdge,DecisionEdge> values,Gate gate){
        gate.phase="HISTORY_GRAMMAR";gate.stage=Stage.SLOT_AVAILABILITY;
        var screenInput=GatedCoarsenedDeclaredGrammar.prepareScreenInput(proposal.rows(),values,gate);
        gate.stage=Stage.GAP_FEASIBILITY;
        gate.sourceOriginal=proposal.gaps().size();
        var view=CoarsenedGapSearchFeasibility.filter(proposal,screenInput,gate);
        gate.sourceOriginal=proposal.gaps().size();gate.sourceDistinct=view.certificates().size();gate.sourceRetained=view.gaps().size();
        if(view.gaps().size()!=proposal.gaps().size())gate.policy.add(PolicyReason.SOURCE_GAP_PRUNING);
        for(var certificate:view.certificates().values()) {gate.step();for(var reason:certificate.reasons()){gate.step();gate.sourceReasons[reason.ordinal()]++;}if(certificate.reasons().contains(CoarsenedGapSearchFeasibility.Reason.UNCERTAIN_COMPLETE_BYPASS)||certificate.reasons().contains(CoarsenedGapSearchFeasibility.Reason.INCOMPLETE_ENDPOINT))gate.evidence.add(EvidenceReason.SOURCE_BYPASS_UNCERTAIN);}
        gate.sourceComplete=true;
        gate.stage=Stage.SLOT_AVAILABILITY;
        // Complete closure exists before measured contradictions prune a boundary language.
        Map<String,Set<SourceContinuitySnapshot.SourceBandRef>> deletions=gate.map(),returns=gate.map();
        for(var gap:view.gaps()){
            gate.step();deletions.computeIfAbsent(gap.deletion(),ignored->gate.set()).add(gap.edge().from());
            returns.computeIfAbsent(gap.returning(),ignored->gate.set()).add(gap.edge().to());
        }
        gate.stage=Stage.ALTERNATIVE_FILTER;
        List<List<OrderedAlternative>> filtered=gate.list();
        for(var boundary:proposal.boundaries()){
            gate.step();List<OrderedAlternative> alternatives=gate.list();
            for(var alternative:boundary){
                gate.step();boolean admissible=true;
                for(var edge:alternative.edges()){
                    gate.step();var fact=values.get(edge);
                    if(fact==null||fact.status()==FactStatus.UNKNOWN){gate.evidence.add(EvidenceReason.REQUIRED_EVENT_UNKNOWN);admissible=false;}
                    else if(fact.status()==FactStatus.NONPOSITIVE)admissible=false;
                }
                if(admissible){
                    gate.stage=Stage.SLOT_AVAILABILITY;
                    for(var primitive:alternative.primitives()){
                        gate.step();
                        if(primitive.kind()==EventKind.DISAPPEARANCE&&!deletions.getOrDefault(alternative.id(),Set.of()).contains(primitive.from().get(0))
                                ||primitive.kind()==EventKind.RETURN&&!returns.getOrDefault(alternative.id(),Set.of()).contains(primitive.to().get(0))){
                            admissible=false;
                            boolean originalPartner=false;
                            for(var original:proposal.gaps()){
                                gate.step();
                                if(primitive.kind()==EventKind.DISAPPEARANCE&&original.deletion().equals(alternative.id())&&original.edge().from().equals(primitive.from().get(0))
                                        ||primitive.kind()==EventKind.RETURN&&original.returning().equals(alternative.id())&&original.edge().to().equals(primitive.to().get(0))){originalPartner=true;break;}
                            }
                            if(originalPartner)gate.sourcePrunedAlternatives++;else gate.geometricPrunedAlternatives++;
                            break;
                        }
                    }
                    gate.stage=Stage.ALTERNATIVE_FILTER;
                }
                if(admissible)alternatives.add(alternative);
            }filtered.add(alternatives);
        }
        filtered=CoarsenedIngressPrefixFeasibility.filter(proposal.rows(),filtered,gate);
        if(gate.ingressPrefixRejected>0)gate.policy.add(PolicyReason.INGRESS_PREFIX_PRUNING);
        var selected=new GatedCoarsenedDeclaredGrammar.OrderedProposal(proposal.rows(),filtered,view.gaps(),proposal.edges(),proposal.status());
        GatedCoarsenedDeclaredGrammar.walkAlternatives(selected,0,gate.list(),choice->{
            Set<String> ids=gate.set();for(var a:choice){gate.step();ids.add(a.id());}
            List<GapChoice> possible=gate.list();for(var gap:view.gaps()){gate.step();if(ids.contains(gap.deletion())&&ids.contains(gap.returning())&&GatedCoarsenedDeclaredGrammar.selectedOutside(choice,gap,gate))possible.add(gap);}
            GatedCoarsenedDeclaredGrammar.matchGaps(possible,0,gate.list(),gate.set(),gate.set(),gaps->{
                var events=GatedCoarsenedDeclaredGrammar.admittedEvents(proposal,choice,gaps,values,gate);
                if(events==null)return;
                gate.admittedRealizations++;
                var screenRealization=GatedCoarsenedDeclaredGrammar.prepareScreenRealization(events,gate);
                Set<EventEdge> admission=gate.set();List<String> boundaryIds=gate.list();List<EventEdge> gapEdges=gate.list();
                for(var a:choice){gate.step();admission.addAll(a.edges());boundaryIds.add(a.id());}
                for(var gap:gaps){gate.step();admission.add(gap.edge());gapEdges.add(gap.edge());}
                var decision=GatedCoarsenedDeclaredGrammar.walkDecision(proposal.rows(),events,gate,AUTHORITY,gate.input.fixedPorts(),admission,h->considerCandidate(screenInput,screenRealization,h,boundaryIds,gapEdges,gate));
                if(decision.status()==Status.UNRESOLVED_CAPACITY)gate.evidence.add(EvidenceReason.COMPONENT_CAPACITY);
            },gate,new boolean[]{false});
        },gate,new boolean[]{false});
    }
    /** Fixed counters describe completed assessment visits; retention is a separate event.
     * Updates are fixed admission/retention bookkeeping under the existing explicit gate. */
    static void considerCandidate(GatedCoarsenedDeclaredGrammar.ScreenInput input,GatedCoarsenedDeclaredGrammar.ScreenRealization realization,History history,List<String> boundaries,List<EventEdge> gaps,Gate gate){
        gate.step();if(!history.complete()){gate.candidateVisits[CandidateVisit.INCOMPLETE.ordinal()]++;gate.evidence.add(EvidenceReason.INCOMPLETE_HISTORY);return;}
        var check=GatedCoarsenedDeclaredGrammar.screenForCandidate(input,realization,history,gaps,gate);
        if(check.screen()==ScreenStatus.UNKNOWN){gate.candidateVisits[CandidateVisit.OWNED_UNKNOWN.ordinal()]++;gate.evidence.add(EvidenceReason.SCREEN_UNKNOWN);return;}
        if(check.screen()==ScreenStatus.CONFLICT){gate.candidateVisits[CandidateVisit.OWNED_CONFLICT.ordinal()]++;return;}
        gate.candidateVisits[CandidateVisit.OWNED_CLEAR.ordinal()]++;
        if(check.complete())gate.retain(history,boundaries,gaps);
    }

}
