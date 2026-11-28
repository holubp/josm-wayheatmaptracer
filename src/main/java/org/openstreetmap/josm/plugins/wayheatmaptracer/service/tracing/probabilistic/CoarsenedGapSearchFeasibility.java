package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;
import java.util.*;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.SourceCoarsenedObservationHistory.*;
/** Input-owned necessary condition for genuine selected disappearance/return gaps. */
final class CoarsenedGapSearchFeasibility {
    enum Reason { CERTAIN_COMPLETE_BYPASS, UNCERTAIN_COMPLETE_BYPASS, INCOMPLETE_ENDPOINT }
    record Certificate(boolean noClear, Set<Reason> reasons) {}
    record View(List<GapChoice> gaps, Map<EventEdge, Certificate> certificates) {}
    static View filter(GatedCoarsenedDeclaredGrammar.OrderedProposal proposal, GatedCoarsenedDeclaredGrammar.ScreenInput input, BoundedCoarsenedProposalPolicy.Gate gate) {
        int width=0;for(var row:input.rows()){gate.step();width=Math.max(width,row.size());}
        gate.allocate(64+2L*width);byte[] current=new byte[width], next=new byte[width];
        Map<EventEdge,Certificate> certificates=gate.map();List<GapChoice> kept=gate.list();
        for(var gap:proposal.gaps()){
            gate.step();var edge=gap.edge();var certificate=certificates.get(edge);
            if(certificate==null){
                gate.step();var a=input.bands().get(edge.from());var z=input.bands().get(edge.to());
                if(a==null||z==null||z.ref().row()<=a.ref().row()+1||!(z.chainage()>a.chainage()))throw new IllegalArgumentException("Invalid closure gap");
                for(int i=0;i<width;i++){gate.step();current[i]=0;next[i]=0;}
                var first=input.rows().get(a.ref().row());
                for(int i=0;i<first.size();i++){gate.step();if(first.get(i).ref().equals(a.ref()))current[i]=(byte)(a.observedComplete()?1:2);}
                for(int r=a.ref().row()+1;r<=z.ref().row();r++){
                    gate.step();var prev=input.rows().get(r-1);var row=input.rows().get(r);
                    for(int j=0;j<width;j++){gate.step();next[j]=0;}
                    if(row.isEmpty()){byte[] swap=current;current=next;next=swap;break;}
                    double t=(row.get(0).chainage()-a.chainage())/(z.chainage()-a.chainage());
                    double low=a.coreMinimum()+t*(z.coreMinimum()-a.coreMinimum()),high=a.coreMaximum()+t*(z.coreMaximum()-a.coreMaximum());
                    for(int j=0;j<row.size();j++){
                        gate.step();var band=row.get(j);
                        if(r==z.ref().row()&&!band.ref().equals(z.ref()))continue;
                        if(r<z.ref().row()&&(band.coreMaximum()<low||band.coreMinimum()>high))continue;
                        for(int i=0;i<prev.size();i++){
                            gate.step();gate.sourcePairs++;byte state=current[i];if(state==0)continue;
                            gate.allocate(64);DecisionEdge receipt;try{receipt=input.evidence().get(new EventEdge(prev.get(i).ref(),band.ref(),false));}finally{gate.release(64);}
                            if(receipt!=null&&(receipt.status()==FactStatus.NONPOSITIVE||receipt.status()==FactStatus.MODEL_MISSING))continue;
                            boolean uncertain=!band.observedComplete()||receipt==null||receipt.status()==FactStatus.UNKNOWN;
                            gate.step();next[j]|=uncertain?2:state;
                        }
                    }
                    byte[] swap=current;current=next;next=swap;
                }
                byte terminal=0;var last=input.rows().get(z.ref().row());for(int j=0;j<last.size();j++){gate.step();if(last.get(j).ref().equals(z.ref()))terminal=current[j];}
                gate.allocate(128);EnumSet<Reason> reasons=EnumSet.noneOf(Reason.class);
                if((terminal&1)!=0)reasons.add(Reason.CERTAIN_COMPLETE_BYPASS);
                if((terminal&2)!=0)reasons.add(Reason.UNCERTAIN_COMPLETE_BYPASS);
                if(!a.observedComplete()||!z.observedComplete())reasons.add(Reason.INCOMPLETE_ENDPOINT);
                certificate=new Certificate(!reasons.isEmpty(),Collections.unmodifiableSet(reasons));gate.sourceInterruptedCache=true;certificates.put(edge,certificate);gate.sourceInterruptedCache=false;
            }
            if(!certificate.noClear()){gate.sourceInterruptedFilter=true;kept.add(gap);gate.sourceInterruptedFilter=false;}
        }
        gate.allocate(128);return new View(Collections.unmodifiableList(kept),Collections.unmodifiableMap(certificates));
    }
}
