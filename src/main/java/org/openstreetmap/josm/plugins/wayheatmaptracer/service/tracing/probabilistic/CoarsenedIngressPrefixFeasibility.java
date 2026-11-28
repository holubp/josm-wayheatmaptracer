package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import java.util.*;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.SourceCoarsenedObservationHistory.*;

final class CoarsenedIngressPrefixFeasibility {
    static List<List<OrderedAlternative>> filter(List<List<Band>> rows, List<List<OrderedAlternative>> domains,
            BoundedCoarsenedProposalPolicy.Gate gate) {
        var previous=gate.stage;gate.stage=BoundedCoarsenedProposalPolicy.Stage.INGRESS_PREFIX;
        try {
            gate.allocate(32+8L*domains.size());boolean[][] keep=new boolean[domains.size()][];
            for(int r=0;r<domains.size();r++){gate.step();gate.allocate(32+domains.get(r).size());keep[r]=new boolean[domains.get(r).size()];for(int i=0;i<keep[r].length;i++){gate.step();keep[r][i]=true;}}
            try(var branch=gate.branch()){
                int first=0;while(first<rows.size()&&rows.get(first).isEmpty()){gate.step();first++;}
                if(first<rows.size()){
                    Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> ancestry=gate.map();
                    for(int i=0;i<rows.get(first).size();i++){gate.step();gate.allocate(32);ancestry.put(rows.get(first).get(i).ref(),Set.of(i));}
                    for(int r=first;r<domains.size();r++){
                        gate.step();gate.ingressPrefixBoundary=r;var domain=domains.get(r);boolean hasReturn=false;
                        for(var a:domain){gate.step();for(var p:a.primitives()){gate.step();if(p.kind()==EventKind.RETURN)hasReturn=true;}}
                        if(hasReturn){gate.ingressPrefixStop="RETURN";break;}
                        if(domain.size()==1){
                            gate.step();gate.ingressPrefixTested++;var next=GatedCoarsenedDeclaredGrammar.ingressStep(domain.get(0),rows,ancestry,List.of(),gate);
                            gate.ingressPrefixBoundaries++;
                            if(next==null){keep[r][0]=false;gate.ingressPrefixRejected++;gate.ingressPrefixStop="EMPTY";break;}
                            for(var e:next.entrySet()){gate.step();ancestry.put(e.getKey(),e.getValue());}
                            continue;
                        }
                        Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> common=null;boolean divergent=false;int survivors=0;
                        for(int i=0;i<domain.size();i++){
                            gate.step();gate.ingressPrefixTested++;var next=GatedCoarsenedDeclaredGrammar.ingressStep(domain.get(i),rows,ancestry,List.of(),gate);
                            if(next==null){keep[r][i]=false;gate.ingressPrefixRejected++;continue;}
                            survivors++;var full=gate.<SourceContinuitySnapshot.SourceBandRef,Set<Integer>>map();
                            for(var e:ancestry.entrySet()){gate.step();full.put(e.getKey(),e.getValue());}
                            for(var e:next.entrySet()){gate.step();full.put(e.getKey(),e.getValue());}
                            if(common==null)common=full;else if(!equalMaps(common,full,gate))divergent=true;
                        }
                        gate.ingressPrefixBoundaries++;
                        if(survivors==0){gate.ingressPrefixStop="EMPTY";break;}
                        if(divergent){gate.ingressPrefixStop="DIVERGENCE";break;}
                        ancestry=common;
                    }
                }
            }
            List<List<OrderedAlternative>> output=gate.list();
            for(int r=0;r<domains.size();r++){gate.step();var list=gate.<OrderedAlternative>list();for(int i=0;i<keep[r].length;i++){gate.step();if(keep[r][i])list.add(domains.get(r).get(i));}output.add(list);}
            if(gate.ingressPrefixStop.equals("COMPLETED"))gate.ingressPrefixBoundary=-1;return output;
        } catch(RuntimeException failure) {gate.ingressPrefixStop="INTERRUPTED";throw failure;} finally {gate.stage=previous;}
    }
    static boolean equalMaps(Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> a,Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> b,BoundedCoarsenedProposalPolicy.Gate gate){
        gate.step();if(a.size()!=b.size())return false;
        for(var e:a.entrySet()){gate.step();var other=b.get(e.getKey());if(other==null||other.size()!=e.getValue().size())return false;for(var v:e.getValue()){gate.step();if(!other.contains(v))return false;}}
        return true;
    }
}
