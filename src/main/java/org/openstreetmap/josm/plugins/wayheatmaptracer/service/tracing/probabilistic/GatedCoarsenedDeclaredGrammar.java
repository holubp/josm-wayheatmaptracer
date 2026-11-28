package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;
import java.util.*;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.SourceCoarsenedObservationHistory.*;
/** Explicit gated extraction of the existing declared grammar; no source/numeric/native API. */
final class GatedCoarsenedDeclaredGrammar {
    record OrderedProposal(List<List<Band>> rows,List<List<OrderedAlternative>> boundaries,List<GapChoice> gaps,Set<EventEdge> edges,Status status) {}
    private record Slot(OrderedAlternative alternative,SourceContinuitySnapshot.SourceBandRef flank,SourceContinuitySnapshot.SourceBandRef left,SourceContinuitySnapshot.SourceBandRef right,boolean valid) {}
    private record SlotSide(SourceContinuitySnapshot.SourceBandRef ref,boolean known) {}
    private record Outside(SourceContinuitySnapshot.SourceBandRef left,SourceContinuitySnapshot.SourceBandRef right) {}
    private static SelectionCheck refused(String reason){return new SelectionCheck(ScreenStatus.UNKNOWN,false,List.of(reason));}
    private static double wrap(double x){while(x>Math.PI)x-=2*Math.PI;while(x< -Math.PI)x+=2*Math.PI;return x;}
    static OrderedProposal orderedProposal(List<List<Band>> input,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.LOCAL_CLOSURE;try{
        b.step();if(b.owner.isClosed())throw new IllegalStateException("Closed proposal owner");
        List<List<Band>> rows=b.list();for(int r=0;r<input.size();r++){b.step();List<Band> row=b.list();Set<SourceContinuitySnapshot.SourceBandRef> refs=b.set();for(var band:input.get(r)){b.step();if(band.ref().row()!=r||!refs.add(band.ref()))throw new IllegalArgumentException("Foreign/duplicate proposal band");row.add(band);}row.sort((a,z)->{b.step();return Double.compare(a.coreMinimum(),z.coreMinimum());});rows.add(b.freeze(row));}
        List<List<OrderedAlternative>> boundaries=b.list();Set<EventEdge> edges=b.set();List<Slot> deletes=b.list(),returns=b.list();
        Status status=participatingChart(rows,b)?Status.COMPLETE:Status.INCOMPLETE;
        for(int r=0;r+1<rows.size();r++){b.step();var left=rows.get(r);var right=rows.get(r+1);List<OrderedAlternative> alternatives=b.list();
            if(left.size()==right.size()){List<Primitive> primitives=b.list();List<EventEdge> ordinary=b.list();for(int i=0;i<left.size();i++){b.step();for(int j=0;j<right.size();j++){b.step();var a=left.get(i);var z=right.get(j);if(projectedOverlap(a,z)||i==j&&compatibleMotion(left,right,b)){ordinary.add(new EventEdge(a.ref(),z.ref(),false));primitives.add(b.primitive(EventKind.CONTINUATION,List.of(a.ref()),List.of(z.ref())));}}}alternatives.add(b.alternative("ordinary:"+r,r,primitives,ordinary));}
            else if(!left.isEmpty()&&!right.isEmpty())edits(left,right,r,0,0,b.list(),alternatives,b);
            else alternatives.add(b.alternative("unavailable:"+r,r,List.of(),List.of()));
            for(var alternative:alternatives){b.step();edges.addAll(alternative.edges());slots(alternative,left,right,deletes,returns,b);}
            boundaries.add(b.freeze(alternatives));
        }
        List<GapChoice> gaps=b.list();
        for(var deletion:deletes){b.step();for(var returning:returns){b.step();if(!deletion.valid()||!returning.valid())continue;var a=deletion.flank();var z=returning.flank();if(z.row()<=a.row()+1||z.row()-a.row()>16||rows.get(z.row()).get(0).chainage()-rows.get(a.row()).get(0).chainage()>20)continue;
            if(!outsidePath(boundaries,a.row()+1,z.row()-1,deletion.left(),deletion.right(),returning.left(),returning.right(),b))continue;
            var edge=new EventEdge(a,z,true);gaps.add(new GapChoice(edge,deletion.alternative().id(),returning.alternative().id(),deletion.left(),deletion.right(),returning.left(),returning.right()));edges.add(edge);
        }}
        for(var row:rows){b.step();for(var ignored:row){b.step();}}for(var row:boundaries){b.step();for(var ignored:row){b.step();}}for(var ignored:edges){b.step();}for(var ignored:gaps){b.step();}b.owner.reserve(512L+rows.size()*64L+edges.size()*96L+gaps.size()*128L);return new OrderedProposal(rows,boundaries,gaps,edges,status);
    }finally{b.stage=previousStage;}}
    private static final class EditFrame {
        final int i,j,restore;int nextSize=1;boolean entered,returned;
        EditFrame(int i,int j,int restore){this.i=i;this.j=j;this.restore=restore;}
    }
    /** Same recursive grammar order, carried by an explicitly owned bounded stack. */
    private static void edits(List<Band> left,List<Band> right,int boundary,int i,int j,List<Primitive> prefix,List<OrderedAlternative> result,BoundedCoarsenedProposalPolicy.Gate b){
        var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.EDITS;
        int capacity=Math.addExact(Math.addExact(left.size(),right.size()),1);long bytes=32+8L*capacity;b.allocate(bytes);EditFrame[] stack=new EditFrame[capacity];int depth=0;
        b.allocate(64);stack[depth++]=new EditFrame(i,j,prefix.size());try{
            while(depth>0){var f=stack[depth-1];
                if(!f.entered){b.step();f.entered=true;if(f.i==left.size()&&f.j==right.size()){
                    List<EventEdge> edges=b.list();for(var primitive:prefix){b.step();for(var from:primitive.from()){b.step();for(var to:primitive.to()){b.step();edges.add(new EventEdge(from,to,false));}}}
                    for(var ignored:prefix)b.step();for(var ignored:edges)b.step();b.owner.reserve(128L+prefix.size()*128L+edges.size()*64L);result.add(b.alternative("event:"+boundary+":"+result.size(),boundary,prefix,edges));
                    stack[--depth]=null;b.release(64);trim(prefix,f.restore);continue;
                }}
                boolean splitting=left.size()<right.size();int max=splitting?right.size()-f.j-(left.size()-f.i-1):left.size()-f.i-(right.size()-f.j-1);
                if((splitting?f.i<left.size():f.j<right.size())&&f.nextSize<=max){
                    b.step();int size=f.nextSize++;int restore=prefix.size();
                    if(splitting)prefix.add(b.primitive(size==1?EventKind.CONTINUATION:EventKind.SPLIT,List.of(left.get(f.i).ref()),copyRefs(right,f.j,size,b)));
                    else prefix.add(b.primitive(size==1?EventKind.CONTINUATION:EventKind.MERGE,copyRefs(left,f.i,size,b),List.of(right.get(f.j).ref())));
                    b.allocate(64);stack[depth++]=new EditFrame(splitting?f.i+1:f.i+size,splitting?f.j+size:f.j+1,restore);continue;
                }
                if(!f.returned){f.returned=true;boolean allowed=splitting?f.j<right.size()&&right.size()-f.j>left.size()-f.i:f.i<left.size()&&left.size()-f.i>right.size()-f.j;
                    if(allowed){int restore=prefix.size();prefix.add(splitting?b.primitive(EventKind.RETURN,List.of(),List.of(right.get(f.j).ref())):b.primitive(EventKind.DISAPPEARANCE,List.of(left.get(f.i).ref()),List.of()));
                        b.allocate(64);stack[depth++]=new EditFrame(splitting?f.i:f.i+1,splitting?f.j+1:f.j,restore);continue;
                    }
                }
                stack[--depth]=null;b.release(64);trim(prefix,f.restore);
            }
        }finally{b.release(bytes);b.stage=previousStage;}
    }
    private static List<SourceContinuitySnapshot.SourceBandRef> copyRefs(List<Band> rows,int first,int count,BoundedCoarsenedProposalPolicy.Gate b){
        b.allocate(96+16L*count);List<SourceContinuitySnapshot.SourceBandRef> refs=new ArrayList<>(count);for(int k=0;k<count;k++){b.step();refs.add(rows.get(first+k).ref());}return List.copyOf(refs);
    }
    private static void slots(OrderedAlternative alternative,List<Band> left,List<Band> right,List<Slot> deletes,List<Slot> returns,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.SLOTS;try{
        for(var primitive:alternative.primitives()){b.step();if(primitive.kind()==EventKind.DISAPPEARANCE){var ref=primitive.from().get(0);int index=indexOfRef(left,ref,b);var a=outside(alternative,left,index,-1,true,b);var z=outside(alternative,left,index,1,true,b);deletes.add(new Slot(alternative,ref,a.ref(),z.ref(),a.known()&&z.known()));}
            if(primitive.kind()==EventKind.RETURN){var ref=primitive.to().get(0);int index=indexOfRef(right,ref,b);var a=outside(alternative,right,index,-1,false,b);var z=outside(alternative,right,index,1,false,b);returns.add(new Slot(alternative,ref,a.ref(),z.ref(),a.known()&&z.known()));}}
    }finally{b.stage=previousStage;}}
    private static int indexOfRef(List<Band> row,SourceContinuitySnapshot.SourceBandRef ref,BoundedCoarsenedProposalPolicy.Gate b){for(int i=0;i<row.size();i++){b.step();if(row.get(i).ref().equals(ref))return i;}return -1;}
    private static boolean containsRef(List<SourceContinuitySnapshot.SourceBandRef> refs,SourceContinuitySnapshot.SourceBandRef ref,BoundedCoarsenedProposalPolicy.Gate b){for(var value:refs){b.step();if(value.equals(ref))return true;}return false;}
    private static boolean disjoint(Set<Integer> a,Set<Integer> z,BoundedCoarsenedProposalPolicy.Gate b){for(int rank:a){b.step();if(z.contains(rank))return false;}return true;}
    private static SlotSide outside(OrderedAlternative a,List<Band> row,int index,int direction,boolean forward,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.OUTSIDE_PATH;try{
        for(int i=index+direction;i>=0&&i<row.size();i+=direction){b.step();var ref=row.get(i).ref();for(var primitive:a.primitives()){b.step();var from=forward?primitive.from():primitive.to();var to=forward?primitive.to():primitive.from();if(containsRef(from,ref,b)&&from.size()==1&&to.size()==1)return new SlotSide(to.get(0),true);if(containsRef(from,ref,b)&&!to.isEmpty())return new SlotSide(null,false);}}
        return new SlotSide(null,true);
    }finally{b.stage=previousStage;}}
    private static boolean outsidePath(List<List<OrderedAlternative>> boundaries,int first,int last,SourceContinuitySnapshot.SourceBandRef left,SourceContinuitySnapshot.SourceBandRef right,SourceContinuitySnapshot.SourceBandRef wantedLeft,SourceContinuitySnapshot.SourceBandRef wantedRight,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.OUTSIDE_PATH;try{
        Set<Outside> current=b.set();current.add(new Outside(left,right));
        for(int r=first;r<last;r++){b.step();Set<Outside> next=b.set();for(var state:current){b.step();for(var alternative:boundaries.get(r)){b.step();var a=carry(alternative,state.left(),b);var z=carry(alternative,state.right(),b);if((state.left()==null||a!=null)&&(state.right()==null||z!=null)&&(a==null||!a.equals(z)))next.add(new Outside(a,z));}}b.owner.reserve(64L+next.size()*64L);current=next;if(current.isEmpty())return false;}
        return current.contains(new Outside(wantedLeft,wantedRight));
    }finally{b.stage=previousStage;}}
    private static SourceContinuitySnapshot.SourceBandRef carry(OrderedAlternative alternative,SourceContinuitySnapshot.SourceBandRef from,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.OUTSIDE_PATH;try{if(from==null)return null;SourceContinuitySnapshot.SourceBandRef result=null;for(var primitive:alternative.primitives()){b.step();if(containsRef(primitive.from(),from,b)){if(primitive.from().size()!=1||primitive.to().size()!=1||result!=null)return null;result=primitive.to().get(0);}}return result;}finally{b.stage=previousStage;}}
    static List<DecisionEdge> admittedEvents(OrderedProposal p,List<OrderedAlternative> choice,List<GapChoice> gaps,Map<EventEdge,DecisionEdge> values,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.INGRESS;try{
        List<Slot> deletes=b.list(),returns=b.list();for(var a:choice){b.step();slots(a,p.rows().get(a.boundary()),p.rows().get(a.boundary()+1),deletes,returns,b);}
        if(gaps.size()!=deletes.size()||gaps.size()!=returns.size())return null;
        Set<String> ids=b.set();Set<EventEdge> edges=b.set();for(var a:choice){b.step();ids.add(a.id());edges.addAll(a.edges());}
        Set<SourceContinuitySnapshot.SourceBandRef> from=b.set(),to=b.set();for(var gap:gaps){b.step();if(!p.gaps().contains(gap)||!ids.contains(gap.deletion())||!ids.contains(gap.returning())||!selectedOutside(choice,gap,b)||!from.add(gap.edge().from())||!to.add(gap.edge().to()))return null;edges.add(gap.edge());}
        List<DecisionEdge> admitted=b.list();for(var edge:edges){b.step();var value=values.get(edge);if(value==null||value.status()==FactStatus.UNKNOWN||value.status()==FactStatus.NONPOSITIVE)return null;admitted.add(value);}
        return conservedIngress(choice,gaps,p.rows(),b)?b.freeze(admitted):null;
    }finally{b.stage=previousStage;}}
    record ScreenInput(List<List<Band>> rows,Map<SourceContinuitySnapshot.SourceBandRef,Band> bands,Map<EventEdge,DecisionEdge> evidence) {}
    record ScreenRealization(Map<SourceContinuitySnapshot.SourceBandRef,Set<SourceContinuitySnapshot.SourceBandRef>> adjacency) {}
    /** Input-only indexes are owned outside realization branches, never rebuilt per sibling. */
    static ScreenInput prepareScreenInput(List<List<Band>> rows,Map<EventEdge,DecisionEdge> evidence,BoundedCoarsenedProposalPolicy.Gate b){
        var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.SCREEN;try{
            Map<SourceContinuitySnapshot.SourceBandRef,Band> bands=b.map();for(var row:rows){b.step();for(var band:row){b.step();bands.put(band.ref(),band);}}
            b.allocate(128);b.inputScreenIndexBuilds++;return new ScreenInput(rows,Collections.unmodifiableMap(bands),Collections.unmodifiableMap(evidence));
        }finally{b.stage=previousStage;}
    }
    /** One exact selected-event graph; ownership is still evaluated for every candidate. */
    static ScreenRealization prepareScreenRealization(List<? extends DecisionEdge> admitted,BoundedCoarsenedProposalPolicy.Gate b){
        var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.SCREEN;try{
            Map<SourceContinuitySnapshot.SourceBandRef,Set<SourceContinuitySnapshot.SourceBandRef>> adjacency=b.map();for(var edge:admitted){b.step();if(edge.status()!=FactStatus.SUPPORTED&&edge.status()!=FactStatus.MODEL_MISSING)continue;adjacency.computeIfAbsent(edge.from(),k->b.set()).add(edge.to());adjacency.computeIfAbsent(edge.to(),k->b.set()).add(edge.from());}
            for(var entry:adjacency.entrySet()){b.step();b.allocate(32);entry.setValue(Collections.unmodifiableSet(entry.getValue()));}
            b.allocate(96);b.realizationScreenIndexBuilds++;return new ScreenRealization(Collections.unmodifiableMap(adjacency));
        }finally{b.stage=previousStage;}
    }
    static SelectionCheck screenForCandidate(ScreenInput input,ScreenRealization realization,History candidate,List<EventEdge> gaps,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.SCREEN;try{
        var rows=input.rows();var bands=input.bands();var evidence=input.evidence();var adjacency=realization.adjacency();
        b.step();b.screenCalls++;try(var branch=b.branch();var temporary=b.owner.reserve(b.decisionBytes(rows,evidence.size()))){
            List<String> reasons=b.list();boolean unknown=false,conflict=false;
            for(var gap:gaps){b.step();var a=bands.get(gap.from());var z=bands.get(gap.to());if(a==null||z==null||z.ref().row()<=a.ref().row()+1||!(z.chainage()>a.chainage()))return refused("CORRUPT_SCREEN_GAP");
                var left=subset(candidate,gap.from(),b);var right=subset(candidate,gap.to(),b);Set<Integer> missing=b.set(left);missing.retainAll(right);Set<SourceContinuitySnapshot.SourceBandRef> external=null;
                if(left.isEmpty()&&right.isEmpty()){
                    Set<SourceContinuitySnapshot.SourceBandRef> component=b.set();ArrayDeque<SourceContinuitySnapshot.SourceBandRef> queue=b.queue();component.add(gap.from());queue.add(gap.from());
                    while(!queue.isEmpty()){b.step();var ref=queue.remove();for(var next:adjacency.getOrDefault(ref,Set.of())){b.step();if(component.add(next))queue.add(next);}}
                    Map<Integer,Integer> width=b.map();boolean k1=component.contains(gap.to());for(var ref:component){b.step();if(width.merge(ref.row(),1,Integer::sum)>1||!subset(candidate,ref,b).isEmpty())k1=false;}
                    if(k1){external=component;missing=Set.of(0);}else{unknown=true;reasons.add("OUTSIDE_COMPONENT_OWNERSHIP_AMBIGUOUS:"+gap);continue;}
                }else if(missing.isEmpty()){unknown=true;reasons.add("MISSING_SUBSET_OWNERSHIP_UNAVAILABLE:"+gap);continue;}
                record PathState(SourceContinuitySnapshot.SourceBandRef ref,boolean uncertain,boolean borrowed){}
                Set<PathState> current=b.set();current.add(new PathState(a.ref(),!a.observedComplete(),false));
                for(int r=a.ref().row()+1;r<=z.ref().row();r++){b.step();
                    Set<PathState> next=b.set();if(rows.get(r).isEmpty()){current=next;break;}double t=(rows.get(r).get(0).chainage()-a.chainage())/(z.chainage()-a.chainage());double low=a.coreMinimum()+t*(z.coreMinimum()-a.coreMinimum()),high=a.coreMaximum()+t*(z.coreMaximum()-a.coreMaximum());
                    for(var state:current){b.step();for(var band:rows.get(r)){b.step();if(r==z.ref().row()&&!band.ref().equals(z.ref()))continue;if(r<z.ref().row()&&(band.coreMaximum()<low||band.coreMinimum()>high))continue;
                        var edge=evidence.get(new EventEdge(state.ref(),band.ref(),false));if(edge!=null&&(edge.status()==FactStatus.NONPOSITIVE||edge.status()==FactStatus.MODEL_MISSING))continue;
                        boolean uncertain=state.uncertain()||!band.observedComplete()||edge==null||edge.status()==FactStatus.UNKNOWN;
                        boolean represented=external==null?subset(candidate,band.ref(),b).containsAll(missing):external.contains(band.ref());
                        next.add(new PathState(band.ref(),uncertain,state.borrowed()||r<z.ref().row()&&!represented));
                    }}current=next;
                }
                boolean gapConflict=false,gapUnknown=!a.observedComplete()||!z.observedComplete();for(var state:current){b.step();if(state.uncertain())gapUnknown=true;else if(state.borrowed())gapConflict=true;}
                if(gapConflict){conflict=true;reasons.add("CONTINUOUS_OBSERVED_BYPASS_OWNERSHIP_CONFLICT:"+gap);}else if(gapUnknown){unknown=true;reasons.add("BYPASS_EVIDENCE_UNKNOWN:"+gap);}
            }
            return new SelectionCheck(conflict?ScreenStatus.CONFLICT:unknown?ScreenStatus.UNKNOWN:ScreenStatus.CLEAR,!conflict&&!unknown,reasons);
        }
    }finally{b.stage=previousStage;}}
    private static Set<Integer> subset(History h,SourceContinuitySnapshot.SourceBandRef ref,BoundedCoarsenedProposalPolicy.Gate b){if(ref.row()<0||ref.row()>=h.assignments().size())return Set.of();for(var a:h.assignments().get(ref.row())){b.step();if(a.ref().equals(ref))return a.components();}return Set.of();}
    private static boolean conservedIngress(List<OrderedAlternative> choice,List<GapChoice> gaps,List<List<Band>> rows,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.INGRESS;try{
        long bands=0;int widest=0;for(var row:rows){b.step();bands=Math.addExact(bands,row.size());widest=Math.max(widest,row.size());}
        try(var branch=b.branch();var scratch=b.owner.reserve(Math.addExact(1024L,Math.multiplyExact(bands,128L+64L*widest)))){
        Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> ancestry=b.map();
        if(rows.isEmpty())return false;int first=0;while(first<rows.size()&&rows.get(first).isEmpty()){b.step();first++;}
        if(first==rows.size())return false;for(int i=0;i<rows.get(first).size();i++){b.step();ancestry.put(rows.get(first).get(i).ref(),Set.of(i));}
        for(int r=first;r<choice.size();r++){b.step();var next=ingressStep(choice.get(r),rows,ancestry,gaps,b);if(next==null)return false;ancestry.putAll(next);}
        return true;
    }
    }finally{b.stage=previousStage;}}
    static Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> ingressStep(OrderedAlternative alternative,List<List<Band>> rows,Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> ancestry,List<GapChoice> gaps,BoundedCoarsenedProposalPolicy.Gate b){
            int r=alternative.boundary();Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> next=b.map();
            for(var primitive:alternative.primitives()){b.step();Set<Integer> labels=b.set();Set<Set<Integer>> distinct=b.set();
                if(primitive.kind()==EventKind.RETURN){var target=primitive.to().get(0);GapChoice witness=null;for(var gap:gaps){b.step();if(gap.edge().to().equals(target)){if(witness!=null&&!witness.edge().from().equals(gap.edge().from()))return null;witness=gap;}}if(witness==null||!ancestry.containsKey(witness.edge().from()))return null;labels.addAll(ancestry.get(witness.edge().from()));}
                else for(var from:primitive.from()){b.step();var inherited=ancestry.get(from);if(inherited==null)return null;distinct.add(inherited);labels.addAll(inherited);}
                if(primitive.kind()==EventKind.MERGE&&distinct.size()>1)for(var outside:rows.get(r)){b.step();if(containsRef(primitive.from(),outside.ref(),b))continue;boolean bypass=false;for(var edge:alternative.edges()){b.step();if(edge.from().equals(outside.ref())&&!containsRef(primitive.to(),edge.to(),b))bypass=true;}var inherited=ancestry.get(outside.ref());if(bypass&&inherited!=null&&!disjoint(labels,inherited,b))return null;}
                Set<Integer> frozen=b.immutableSet(b.set(labels));
                for(var to:primitive.to()){b.step();var previous=next.putIfAbsent(to,frozen);if(previous!=null&&!previous.equals(frozen))return null;}
            }
            if(next.size()!=rows.get(r+1).size())return null;return next;
    }
    static boolean selectedOutside(List<OrderedAlternative> choice,GapChoice gap,BoundedCoarsenedProposalPolicy.Gate b){var left=gap.leftAfter();var right=gap.rightAfter();for(int r=gap.edge().from().row()+1;r<gap.edge().to().row()-1;r++){b.step();var alternative=choice.get(r);var a=carry(alternative,left,b);var z=carry(alternative,right,b);if(left!=null&&a==null||right!=null&&z==null||a!=null&&a.equals(z))return false;left=a;right=z;}return Objects.equals(left,gap.leftBefore())&&Objects.equals(right,gap.rightBefore());}
    private record SlotEndpoint(String alternative,SourceContinuitySnapshot.SourceBandRef ref) {}
    private record Requirements(List<SlotEndpoint> disappearing,List<SlotEndpoint> returning) {}
    private record SlotIndex(Map<String,Requirements> requirements,Map<String,Integer> domains,
                             Map<SlotEndpoint,List<GapChoice>> partners,int[][] suffix) {}
    /** Complete geometric closure only. Unselected domains remain conservative supersets. */
    private static SlotIndex slotIndex(OrderedProposal p,List<Integer> variables,BoundedCoarsenedProposalPolicy.Gate b){
        var previous=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.SLOT_PROPAGATION;try{
            Map<String,Requirements> requirements=b.map();Map<String,Integer> domains=b.map();Map<SlotEndpoint,List<GapChoice>> partners=b.map();
            for(int r=0;r<p.boundaries().size();r++){b.step();for(var alternative:p.boundaries().get(r)){b.step();domains.put(alternative.id(),r);List<SlotEndpoint> d=b.list(),t=b.list();
                for(var primitive:alternative.primitives()){b.step();if(primitive.kind()==EventKind.DISAPPEARANCE){b.allocate(64);d.add(new SlotEndpoint(alternative.id(),primitive.from().get(0)));}else if(primitive.kind()==EventKind.RETURN){b.allocate(64);t.add(new SlotEndpoint(alternative.id(),primitive.to().get(0)));}}
                b.allocate(64);requirements.put(alternative.id(),new Requirements(b.freeze(d),b.freeze(t)));
            }}
            for(var gap:p.gaps()){b.step();b.allocate(128);partners.computeIfAbsent(new SlotEndpoint(gap.deletion(),gap.edge().from()),k->b.list()).add(gap);partners.computeIfAbsent(new SlotEndpoint(gap.returning(),gap.edge().to()),k->b.list()).add(gap);}
            b.allocate(192+16L*(variables.size()+1));int[][] suffix=new int[4][variables.size()+1];
            for(int v=variables.size()-1;v>=0;v--){b.step();int minD=Integer.MAX_VALUE,minR=Integer.MAX_VALUE,maxD=0,maxR=0;
                for(var alternative:p.boundaries().get(variables.get(v))){b.step();var req=requirements.get(alternative.id());int d=req.disappearing().size(),r=req.returning().size();minD=Math.min(minD,d);maxD=Math.max(maxD,d);minR=Math.min(minR,r);maxR=Math.max(maxR,r);}
                suffix[0][v]=Math.addExact(suffix[0][v+1],minD);suffix[1][v]=Math.addExact(suffix[1][v+1],maxD);suffix[2][v]=Math.addExact(suffix[2][v+1],minR);suffix[3][v]=Math.addExact(suffix[3][v+1],maxR);
            }
            b.allocate(96);return new SlotIndex(requirements,domains,partners,suffix);
        }finally{b.stage=previous;}
    }
    private static boolean compatibleChoice(String id,SlotIndex index,List<OrderedAlternative> choice,BoundedCoarsenedProposalPolicy.Gate b){
        b.step();Integer row=index.domains().get(id);return row!=null&&(choice.get(row)==null||choice.get(row).id().equals(id));
    }
    private static boolean slotSupport(List<SlotEndpoint> required,boolean disappearance,SlotIndex index,List<OrderedAlternative> choice,BoundedCoarsenedProposalPolicy.Gate b){
        if(required.isEmpty())return true;Set<SourceContinuitySnapshot.SourceBandRef> union=b.set();
        for(var slot:required){b.step();boolean supported=false;for(var gap:index.partners().getOrDefault(slot,List.of())){b.step();if(compatibleChoice(gap.deletion(),index,choice,b)&&compatibleChoice(gap.returning(),index,choice,b)){supported=true;union.add(disappearance?gap.edge().to():gap.edge().from());}}if(!supported)return false;}
        // A necessary endpoint-capacity condition, never an enumerated matching.
        return union.size()>=required.size();
    }
    private static boolean possiblePrefix(SlotIndex index,List<OrderedAlternative> choice,List<SlotEndpoint> disappearing,List<SlotEndpoint> returning,int next,BoundedCoarsenedProposalPolicy.Gate b){
        var previous=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.SLOT_PROPAGATION;try(var branch=b.branch()){
            b.step();int d=disappearing.size(),r=returning.size();var suffix=index.suffix();
            if((long)d+suffix[0][next]>(long)r+suffix[3][next]||(long)r+suffix[2][next]>(long)d+suffix[1][next])return false;
            return slotSupport(disappearing,true,index,choice,b)&&slotSupport(returning,false,index,choice,b);
        }finally{b.stage=previous;}
    }
    private static <T> void trim(List<T> values,int size){while(values.size()>size)values.remove(values.size()-1);}
    static void walkAlternatives(OrderedProposal p,int row,List<OrderedAlternative> prefix,java.util.function.Consumer<List<OrderedAlternative>> accept,BoundedCoarsenedProposalPolicy.Gate b,boolean[] stop){
        var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.ALTERNATIVE_PRODUCT;try{
            b.step();List<OrderedAlternative> choice=b.list();List<Integer> variables=b.list();
            for(int r=0;r<p.boundaries().size();r++){b.step();var options=p.boundaries().get(r);if(options.isEmpty())return;choice.add(options.size()==1?options.get(0):null);if(options.size()>1)variables.add(r);}
            var index=slotIndex(p,variables,b);List<SlotEndpoint> disappearing=b.list(),returning=b.list();
            for(var alternative:choice){b.step();if(alternative!=null){var req=index.requirements().get(alternative.id());disappearing.addAll(req.disappearing());returning.addAll(req.returning());}}
            if(!possiblePrefix(index,choice,disappearing,returning,0,b)){b.prunedPrefixes++;return;}
            int count=variables.size();b.allocate(96+12L*count);int[] options=new int[count],dMark=new int[count],rMark=new int[count];
            if(count==0){try(var branch=b.branch()){b.fullProducts++;accept.accept(b.freeze(choice));}return;}
            options[0]=-1;dMark[0]=disappearing.size();rMark[0]=returning.size();int depth=0;
            while(depth>=0&&!stop[0]){
                b.step();trim(disappearing,dMark[depth]);trim(returning,rMark[depth]);int boundary=variables.get(depth);int at=++options[depth];var alternatives=p.boundaries().get(boundary);
                if(at>=alternatives.size()){b.step();choice.set(boundary,null);depth--;continue;}
                var alternative=alternatives.get(at);b.step();choice.set(boundary,alternative);var req=index.requirements().get(alternative.id());disappearing.addAll(req.disappearing());returning.addAll(req.returning());
                if(!possiblePrefix(index,choice,disappearing,returning,depth+1,b)){b.prunedPrefixes++;continue;}
                if(depth==count-1){try(var branch=b.branch()){b.fullProducts++;accept.accept(b.freeze(choice));}}
                else{depth++;options[depth]=-1;dMark[depth]=disappearing.size();rMark[depth]=returning.size();}
            }
        }finally{b.stage=previousStage;}
    }

    private static final class GapFrame {
        final int index;final GapChoice undo;int phase;boolean entered;
        GapFrame(int index,GapChoice undo){this.index=index;this.undo=undo;}
    }
    /** Include-first matching with explicit frames; no candidate-owned verdict is cached. */
    static void matchGaps(List<GapChoice> gaps,int index,List<GapChoice> prefix,Set<SourceContinuitySnapshot.SourceBandRef> from,Set<SourceContinuitySnapshot.SourceBandRef> to,java.util.function.Consumer<List<GapChoice>> accept,BoundedCoarsenedProposalPolicy.Gate b,boolean[] stop){
        var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.GAP_MATCH;
        long bytes=32+8L*(gaps.size()-index+1);b.allocate(bytes);GapFrame[] stack=new GapFrame[gaps.size()-index+1];int depth=0;b.allocate(64);stack[depth++]=new GapFrame(index,null);
        try{
            while(depth>0){var frame=stack[depth-1];boolean pop=stop[0];
                if(!frame.entered){b.step();frame.entered=true;if(frame.index==gaps.size()){if(!stop[0])accept.accept(b.freeze(prefix));pop=true;}}
                if(!pop&&frame.phase==0){frame.phase=1;var gap=gaps.get(frame.index);if(!from.contains(gap.edge().from())&&!to.contains(gap.edge().to())){
                    from.add(gap.edge().from());to.add(gap.edge().to());prefix.add(gap);b.allocate(64);stack[depth++]=new GapFrame(frame.index+1,gap);continue;
                }}
                if(!pop&&frame.phase==1){frame.phase=2;b.allocate(64);stack[depth++]=new GapFrame(frame.index+1,null);continue;}
                stack[--depth]=null;b.release(64);if(frame.undo!=null){prefix.remove(prefix.size()-1);from.remove(frame.undo.edge().from());to.remove(frame.undo.edge().to());}
            }
        }finally{b.release(bytes);b.stage=previousStage;}
    }
    private static boolean projectedOverlap(Band a,Band z){double nx=a.normal().xMeters()+z.normal().xMeters(),ny=a.normal().yMeters()+z.normal().yMeters(),length=Math.hypot(nx,ny);if(!(length>0))return false;nx/=length;ny/=length;double aa=dotPoint(a,a.footMinimum(),nx,ny),ab=dotPoint(a,a.footMaximum(),nx,ny),za=dotPoint(z,z.footMinimum(),nx,ny),zb=dotPoint(z,z.footMaximum(),nx,ny);return Math.max(Math.min(aa,ab),Math.min(za,zb))<=Math.min(Math.max(aa,ab),Math.max(za,zb));}
    private static double dotPoint(Band a,double d,double nx,double ny){return(a.anchor().xMeters()+a.normal().xMeters()*d)*nx+(a.anchor().yMeters()+a.normal().yMeters()*d)*ny;}
    private static boolean compatibleMotion(List<Band> a,List<Band> z,BoundedCoarsenedProposalPolicy.Gate b){if(a.size()!=z.size()||a.isEmpty())return false;for(int i=0;i<a.size();i++){b.step();if(i>0&&(a.get(i).coreMinimum()<=a.get(i-1).coreMaximum()||z.get(i).coreMinimum()<=z.get(i-1).coreMaximum()))return false;var x=a.get(i).centre();var y=z.get(i).centre();double dx=y.xMeters()-x.xMeters(),dy=y.yMeters()-x.yMeters(),ax=z.get(i).anchor().xMeters()-a.get(i).anchor().xMeters(),ay=z.get(i).anchor().yMeters()-a.get(i).anchor().yMeters();if(!(Math.hypot(dx,dy)>0)||!(dx*ax+dy*ay>0))return false;}return true;}
    private static boolean compatibleEpisode(List<List<Band>> rows,int first,int last,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.EPISODES;try{int count=rows.get(first).size();if(count==1)return true;if(last==first)return false;for(int a=0;a<count;a++){b.step();for(int z=a+1;z<count;z++){b.step();try(var branch=b.branch();var scratch=b.owner.reserve(128L+Math.multiplyExact(32L,last-first+1L))){List<Double> angles=b.list();for(int r=first;r<last;r++){b.step();if(!compatibleMotion(rows.get(r),rows.get(r+1),b))return false;var p=rows.get(r).get(a).centre();var q=rows.get(r+1).get(a).centre();var u=rows.get(r).get(z).centre();var v=rows.get(r+1).get(z).centre();angles.add(Math.abs(wrap(Math.atan2(q.yMeters()-p.yMeters(),q.xMeters()-p.xMeters())-Math.atan2(v.yMeters()-u.yMeters(),v.xMeters()-u.xMeters()))));}angles.sort((x,y)->{b.step();return Double.compare(x,y);});int m=angles.size()/2;double median=angles.size()%2==0?.5*(angles.get(m-1)+angles.get(m)):angles.get(m);if(median>Math.toRadians(20))return false;}}}return true;}finally{b.stage=previousStage;}}
    static DeclaredResult walkDecision(List<List<Band>> inputRows,List<? extends DecisionEdge> inputLinks,BoundedCoarsenedProposalPolicy.Gate b,String origin,Set<Integer> topology,Set<EventEdge> orderedAdmission,java.util.function.Consumer<History> visitor){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.HISTORY_GRAPH;try{
        boolean selectedDiagnostic=visitor!=null;
        b.step();if(inputRows.isEmpty())return new DeclaredResult(Status.INCOMPLETE,List.of());List<List<Band>> rows=b.list();Map<SourceContinuitySnapshot.SourceBandRef,Band> all=b.map();for(int r=0;r<inputRows.size();r++){b.step();List<Band> row=b.list();for(var band:inputRows.get(r)){b.step();if(band.ref().row()!=r)throw new IllegalArgumentException("Foreign band");var prior=all.putIfAbsent(band.ref(),band);if(prior==null)row.add(band);else if(!prior.equals(band))throw new IllegalArgumentException("Conflicting source-reference alias");}row.sort((x,y)->{b.step();return Double.compare(x.coreMinimum(),y.coreMinimum());});rows.add(b.freeze(row));}if(!selectedDiagnostic)b.owner.reserve(512L+all.size()*512L+inputLinks.size()*128L);inputLinks=b.list(inputLinks); // Outer admission already rejects duplicate EventEdge keys; never hash full receipts.
        if(!participatingChart(rows,b))return new DeclaredResult(Status.INCOMPLETE,List.of());
        Map<SourceContinuitySnapshot.SourceBandRef,Set<SourceContinuitySnapshot.SourceBandRef>> adjacency=b.map();for(var ref:all.keySet()){b.step();adjacency.put(ref,b.set());}List<DecisionEdge> usable=b.list();boolean unknown=false;
        Map<SourceContinuitySnapshot.SourceBandRef,Integer> gapOut=b.map(),gapIn=b.map();for(var link:inputLinks){b.step();if(link.status()==FactStatus.MODEL_MISSING){b.step();gapOut.merge(link.from(),1,Integer::sum);gapIn.merge(link.to(),1,Integer::sum);}}
        for(var link:inputLinks){b.step();var a=all.get(link.from());var z=all.get(link.to());if(a==null||z==null)throw new IllegalArgumentException("Foreign event band");if(link.status()==FactStatus.UNKNOWN)unknown=true;if(link.status()==FactStatus.NONPOSITIVE)continue;boolean geometry;if(orderedAdmission!=null)geometry=orderedAdmission.contains(new EventEdge(a.ref(),z.ref(),z.ref().row()!=a.ref().row()+1));else{int i=indexOfRef(rows.get(a.ref().row()),a.ref(),b),j=indexOfRef(rows.get(z.ref().row()),z.ref(),b);geometry=projectedOverlap(a,z)||a.ref().row()+1==z.ref().row()&&i==j&&compatibleMotion(rows.get(a.ref().row()),rows.get(z.ref().row()),b);}if(!geometry)continue;if(link.status()==FactStatus.MODEL_MISSING&&(z.ref().row()-a.ref().row()>16||z.chainage()-a.chainage()>20||gapOut.get(a.ref())!=1||gapIn.get(z.ref())!=1)){unknown=true;continue;}adjacency.get(a.ref()).add(z.ref());adjacency.get(z.ref()).add(a.ref());usable.add(link);}
        b.indexLinks(usable);List<History> histories=selectedDiagnostic?null:b.list();boolean[] emitted={false},allComplete={true},cohortEmitted={false};java.util.function.Consumer<History> output=h->{b.step();if(h.componentCount()>1){b.parentHistory=h;b.parentEnsembleEligible=true;b.parentReference=h.reference();b.parentRank=-1;}emitted[0]=true;allComplete[0]&=h.complete();if(selectedDiagnostic){if(isOrderedCohort(h,rows,b))cohortEmitted[0]=true;visitor.accept(h);}else histories.add(h);};Set<SourceContinuitySnapshot.SourceBandRef> visited=b.set();for(var first:all.keySet()){b.step();if(visited.add(first)){Set<SourceContinuitySnapshot.SourceBandRef> component=b.set();ArrayDeque<SourceContinuitySnapshot.SourceBandRef> queue=b.queue();queue.add(first);while(!queue.isEmpty()){b.step();var ref=queue.remove();component.add(ref);for(var next:adjacency.get(ref)){b.step();if(visited.add(next))queue.add(next);}}List<List<Band>> members=b.list();for(var row:rows){b.step();b.allocate(256+16L*row.size());members.add(row.stream().peek(ignored -> b.step()).filter(x->component.contains(x.ref())).toList());}int k=members.stream().peek(ignored -> b.step()).mapToInt(List::size).max().orElse(0);if(k>8)return new DeclaredResult(Status.UNRESOLVED_CAPACITY,List.of());
            try(var elementaryScratch=b.owner.reserve(256L+64L*members.size())){
            List<int[]> episodes=b.list(),elementaryEpisodes=b.list();double span=-1,elementarySpan=-1;
            for(int r=0;r<members.size();){b.step();
                b.step();if(topology.contains(r)||members.get(r).size()!=k){r++;continue;}int last=r;while(last+1<members.size()&&!topology.contains(last+1)&&members.get(last+1).size()==k&&compatibleMotion(members.get(last),members.get(last+1),b)){b.step();last++;}
                int[] candidate={r,last};double length=members.get(last).get(0).chainage()-members.get(r).get(0).chainage();
                // Elementary witnesses are actual resolved observations. They do not
                // assert that different families form an angle-compatible ensemble.
                if(length>elementarySpan){elementarySpan=length;elementaryEpisodes.clear();}if(length==elementarySpan)elementaryEpisodes.add(candidate);
                if(!compatibleEpisode(members,r,last,b)){unknown=true;r=last+1;continue;}
                if(length>span){span=length;episodes.clear();}if(length==span)episodes.add(candidate);r=last+1;
            }
            // Preserve the original admitted-ensemble/projection traversal order.
            // Additional elementary witnesses follow it and share the same cap/budget.
            List<int[]> construction=b.list(episodes);for(var e:elementaryEpisodes){b.step();if(!containsEpisode(episodes,e,b))construction.add(e);}
            for(var episode:construction){b.step();int start=episode[0],end=episode[1];boolean ensemble=containsEpisode(episodes,episode,b);b.allocate(256+16L*members.get(start).size());var witnesses=members.get(start).stream().peek(ignored -> b.step()).map(Band::ref).toList();var reference=b.reference(start,end,witnesses);Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks=b.map();for(int r=start;r<=end;r++){b.step();for(int j=0;j<k;j++){b.step();masks.put(members.get(r).get(j).ref(),1<<j);}}
            for(int r=start-1;r>=0;r--){b.step();for(var band:members.get(r)){b.step();int mask=0;for(var edge:b.outgoing.getOrDefault(band.ref(),List.of())){b.step();if(edge.to().row()<=start)mask|=masks.getOrDefault(edge.to(),0);}masks.put(band.ref(),mask);}}
            for(int r=end+1;r<members.size();r++){b.step();for(var band:members.get(r)){b.step();int mask=0;for(var edge:b.incoming.getOrDefault(band.ref(),List.of())){b.step();if(edge.from().row()>=end)mask|=masks.getOrDefault(edge.from(),0);}masks.put(band.ref(),mask);}}
            java.util.function.Consumer<List<List<Assignment>>> productVisitor=product->{
                boolean complete=product.size()==members.size();for(int r=0;r<product.size();r++){b.step();if(!members.get(r).isEmpty()&&product.get(r).isEmpty())complete=false;}
                boolean valid=complete&&consistent(product,usable,b);var parent=b.history(k,reference,product,valid,origin);b.parentHistory=parent;b.parentEnsembleEligible=ensemble;b.parentReference=reference;b.parentRank=-1;if(ensemble)output.accept(parent);
                if(k>1)for(int rank=0;rank<k;rank++){b.step();List<List<Assignment>> elementary=b.list();for(var row:product){b.step();List<Assignment> selected=b.list();for(var assignment:row){b.step();if(assignment.components().contains(rank))selected.add(b.assignment(assignment.ref(),Set.of(0)));}elementary.add(b.freeze(selected));}boolean elementaryValid=ensemble&&valid||independentlyValidElementary(elementary,members,all,usable,b);b.parentHistory=parent;b.parentEnsembleEligible=ensemble;b.parentReference=reference;b.parentRank=rank;output.accept(b.history(1,b.reference(start,end,List.of(witnesses.get(rank))),elementary,elementaryValid,origin));}
            };
            visitRowProducts(members,masks,usable,0,b.rowPrefix(members.size()),b,productVisitor,ensemble);

            }
            }
        }}
        // The complete ordered-cohort interpretation is independent of whether its
        // elementary observations share a merge/split component in the event graph.
        int count=rows.get(0).size();if(topology.isEmpty()&&count>=2&&count<=8&&rows.stream().peek(ignored -> b.step()).allMatch(row->row.size()==count)){
            boolean supported=compatibleEpisode(rows,0,rows.size()-1,b);for(int r=0;r+1<rows.size();r++){b.step();if(!compatibleMotion(rows.get(r),rows.get(r+1),b))supported=false;for(int k=0;k<count;k++){b.step();var from=rows.get(r).get(k).ref();var to=rows.get(r+1).get(k).ref();if(!b.connected(from,to,true))supported=false;}}
            if(supported){b.allocate(512);List<List<Assignment>> assignments=b.list();for(var row:rows){b.step();List<Assignment> values=b.list();for(int k=0;k<count;k++){b.step();values.add(b.assignment(row.get(k).ref(),Set.of(k)));}assignments.add(values);}if(selectedDiagnostic){if(!cohortEmitted[0])output.accept(b.history(count,b.reference(0,rows.size()-1,rows.get(0).stream().peek(ignored -> b.step()).map(Band::ref).toList()),assignments,true,origin));}else if(histories.stream().peek(ignored -> b.step()).noneMatch(h->h.componentCount()==count&&h.assignments().equals(assignments)))histories.add(0,b.history(count,b.reference(0,rows.size()-1,rows.get(0).stream().peek(ignored -> b.step()).map(Band::ref).toList()),assignments,true,origin));}
        }
        if(selectedDiagnostic)return new DeclaredResult(!unknown&&emitted[0]&&allComplete[0]?Status.COMPLETE:Status.INCOMPLETE,List.of());if(histories.size()>8)return new DeclaredResult(Status.UNRESOLVED_CAPACITY,List.of());boolean complete=!unknown&&!histories.isEmpty()&&histories.stream().peek(ignored -> b.step()).allMatch(History::complete);return new DeclaredResult(complete?Status.COMPLETE:Status.INCOMPLETE,histories);
    }finally{b.incoming=null;b.outgoing=null;b.connections=null;b.parentHistory=null;b.parentReference=null;b.parentRank=-1;b.stage=previousStage;}}
    private static boolean containsEpisode(List<int[]> episodes,int[] target,BoundedCoarsenedProposalPolicy.Gate b){b.step();for(var episode:episodes){b.step();if(episode[0]==target[0]&&episode[1]==target[1])return true;}return false;}
    private static boolean independentlyValidElementary(List<List<Assignment>> elementary,List<List<Band>> members,Map<SourceContinuitySnapshot.SourceBandRef,Band> all,List<? extends DecisionEdge> links,BoundedCoarsenedProposalPolicy.Gate b){
        int first=-1,last=-1,firstMember=-1,lastMember=-1;
        for(int r=0;r<elementary.size();r++){b.step();
            b.step();if(!members.get(r).isEmpty()){if(firstMember<0)firstMember=r;lastMember=r;}
            var row=elementary.get(r);if(row.size()>1)return false;
            if(!row.isEmpty()){var a=row.get(0);var band=all.get(a.ref());if(band==null||!band.observedComplete()||a.ref().row()!=r||!a.components().equals(Set.of(0)))return false;if(first<0)first=r;last=r;}
        }
        return first>=0&&first==firstMember&&last==lastMember&&consistent(elementary,links,b);
    }
    private static boolean participatingChart(List<List<Band>> rows,BoundedCoarsenedProposalPolicy.Gate b){int sign=0;for(int r=0;r+1<rows.size();r++){b.step();if(rows.get(r).isEmpty()||rows.get(r+1).isEmpty())continue;var a=rows.get(r).get(0);var z=rows.get(r+1).get(0);if(!(z.chainage()>a.chainage())||a.normal().xMeters()*z.normal().xMeters()+a.normal().yMeters()*z.normal().yMeters()<=0)return false;double low=Math.min(a.footMinimum(),z.footMinimum()),high=Math.max(rows.get(r).get(rows.get(r).size()-1).footMaximum(),rows.get(r+1).get(rows.get(r+1).size()-1).footMaximum());double ax=z.anchor().xMeters()-a.anchor().xMeters(),ay=z.anchor().yMeters()-a.anchor().yMeters(),nx=z.normal().xMeters()-a.normal().xMeters(),ny=z.normal().yMeters()-a.normal().yMeters();for(double t:new double[]{0,1}){b.step();for(double d:new double[]{low,high}){b.step();double x=ax+d*nx,y=ay+d*ny,u=a.normal().xMeters()+t*nx,v=a.normal().yMeters()+t*ny,det=x*v-y*u,tol=16*Math.ulp(Math.max(1,Math.hypot(x,y)*Math.hypot(u,v)));if(!Double.isFinite(det)||Math.abs(det)<=tol)return false;int current=det>0?1:-1;if(sign!=0&&current!=sign)return false;sign=current;}}}return true;}
    private static boolean isOrderedCohort(History h,List<List<Band>> rows,BoundedCoarsenedProposalPolicy.Gate b){if(h.assignments().size()!=rows.size()||h.componentCount()!=rows.get(0).size())return false;for(int r=0;r<rows.size();r++){b.step();if(h.assignments().get(r).size()!=h.componentCount())return false;for(int k=0;k<h.componentCount();k++){b.step();var a=h.assignments().get(r).get(k);if(!a.ref().equals(rows.get(r).get(k).ref())||!a.components().equals(Set.of(k)))return false;}}return true;}
    private static boolean visitPartitions(List<Band> row,Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks,int index,int remaining,List<Assignment> prefix,BoundedCoarsenedProposalPolicy.Gate b,java.util.function.Predicate<List<Assignment>> visitor){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.PARTITIONS;try{
        b.step();if(index==row.size())return remaining!=0||visitor.test(b.freeze(prefix));if(remaining==0)return true;int first=Integer.numberOfTrailingZeros(remaining),mask=0;
        for(int last=first;last<8&&(remaining&(1<<last))!=0;last++){b.step();mask|=1<<last;if((mask&masks.getOrDefault(row.get(index).ref(),0))!=mask)continue;Set<Integer> components=b.set();for(int k=first;k<=last;k++){b.step();components.add(k);}prefix.add(b.assignment(row.get(index).ref(),components));boolean keep=visitPartitions(row,masks,index+1,remaining&~mask,prefix,b,visitor);prefix.remove(prefix.size()-1);if(!keep)return false;}return true;
    }finally{b.stage=previousStage;}}
    /** Local partitions have at most eight ranks; only the row dimension is unbounded. */
    private static final class PartitionCursor {
        final List<Band> row;final Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks;final BoundedCoarsenedProposalPolicy.Gate b;final List<Assignment> prefix;
        final int[] position=new int[9],remaining=new int[9],next=new int[9],mask=new int[9],restore=new int[9];final boolean[] entered=new boolean[9];int depth;
        PartitionCursor(List<Band> row,Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks,int universe,BoundedCoarsenedProposalPolicy.Gate b){this.row=row;this.masks=masks;this.b=b;prefix=b.list();remaining[0]=universe;}
        private void pop(){int size=restore[depth--];trim(prefix,size);}
        List<Assignment> next(){
            while(depth>=0){int d=depth;
                if(!entered[d]){b.step();entered[d]=true;if(position[d]==row.size()){var result=remaining[d]==0?b.freeze(prefix):null;pop();if(result!=null)return result;continue;}if(remaining[d]==0){pop();continue;}next[d]=Integer.numberOfTrailingZeros(remaining[d]);}
                int last=next[d];if(last>=8||(remaining[d]&(1<<last))==0){pop();continue;}b.step();next[d]++;mask[d]|=1<<last;
                if((mask[d]&masks.getOrDefault(row.get(position[d]).ref(),0))!=mask[d])continue;
                Set<Integer> components=b.set();int first=Integer.numberOfTrailingZeros(remaining[d]);for(int k=first;k<=last;k++){b.step();components.add(k);}int size=prefix.size();prefix.add(b.assignment(row.get(position[d]).ref(),components));
                depth++;position[depth]=position[d]+1;remaining[depth]=remaining[d]&~mask[d];restore[depth]=size;next[depth]=0;mask[depth]=0;entered[depth]=false;
            }return null;
        }
    }
    private static final class RowFrame {
        final int row;final long mark;final PartitionCursor cursor;boolean any,fallback,child;
        RowFrame(int row,long mark,PartitionCursor cursor){this.row=row;this.mark=mark;this.cursor=cursor;}
    }
    private static RowFrame rowFrame(List<List<Band>> rows,Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks,int row,BoundedCoarsenedProposalPolicy.Gate b){
        b.step();long mark=b.used;b.allocate(96);PartitionCursor cursor=null;
        if(row<rows.size()){int universe=0;for(var band:rows.get(row)){b.step();universe|=masks.getOrDefault(band.ref(),0);}if((universe&~255)!=0)throw new IllegalStateException("Unbounded component mask");b.allocate(512);cursor=new PartitionCursor(rows.get(row),masks,universe,b);}
        return new RowFrame(row,mark,cursor);
    }
    private static void visitRowProducts(List<List<Band>> rows,Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks,List<? extends DecisionEdge> links,int row,List<List<Assignment>> prefix,BoundedCoarsenedProposalPolicy.Gate b,java.util.function.Consumer<List<List<Assignment>>> visitor,boolean requireJointConsistency){
        var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.PARTITIONS;try(var scope=b.branch()){
            b.allocate(32+8L*(rows.size()+1));RowFrame[] stack=new RowFrame[rows.size()+1];int depth=0;stack[depth++]=rowFrame(rows,masks,row,b);
            while(depth>0){var frame=stack[depth-1];
                if(frame.row==rows.size()){
                    try{visitor.accept(b.freeze(prefix));}finally{b.parentHistory=null;b.parentReference=null;b.parentRank=-1;}
                    b.step();stack[--depth]=null;b.used=frame.mark;continue;
                }
                if(frame.child){prefix.remove(prefix.size()-1);frame.child=false;}
                var option=frame.cursor.next();
                if(option!=null){frame.any=true;prefix.add(option);if(!requireJointConsistency||consistentExtension(prefix,b)){frame.child=true;stack[depth++]=rowFrame(rows,masks,frame.row+1,b);}else prefix.remove(prefix.size()-1);}
                else if(!frame.any&&!frame.fallback){frame.fallback=true;prefix.add(List.of());frame.child=true;stack[depth++]=rowFrame(rows,masks,frame.row+1,b);}
                else{b.step();stack[--depth]=null;b.used=frame.mark;}
            }
        }finally{b.stage=previousStage;}
    }
    /** The prefix was already checked; only the appended row creates new obligations. */
    private static boolean consistentExtension(List<List<Assignment>> prefix,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.CONSISTENCY;try{
        b.step();var current=prefix.get(prefix.size()-1);
        for(var assignment:current){b.step();for(int rank:assignment.components()){
            b.step();SourceContinuitySnapshot.SourceBandRef previous=null;
            for(int r=prefix.size()-2;r>=0&&previous==null;r--){b.step();for(var prior:prefix.get(r)){b.step();if(prior.components().contains(rank)){previous=prior.ref();break;}}}
            if(previous!=null&&!b.connected(previous,assignment.ref(),false))return false;
        }}return true;
    }finally{b.stage=previousStage;}}
    private static boolean consistent(List<List<Assignment>> rows,List<? extends DecisionEdge> links,BoundedCoarsenedProposalPolicy.Gate b){var previousStage=b.stage;b.stage=BoundedCoarsenedProposalPolicy.Stage.CONSISTENCY;try{try(var branch=b.branch()){Map<Integer,SourceContinuitySnapshot.SourceBandRef> previous=b.map();for(var row:rows){b.step();for(var assignment:row){b.step();for(int rank:assignment.components()){b.step();var before=previous.put(rank,assignment.ref());if(before!=null&&!b.connected(before,assignment.ref(),false))return false;}}}return true;}}finally{b.stage=previousStage;}}

}
