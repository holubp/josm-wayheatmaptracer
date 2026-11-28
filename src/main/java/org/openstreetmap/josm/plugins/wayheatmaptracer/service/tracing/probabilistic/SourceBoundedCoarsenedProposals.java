package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import java.util.*;
import static org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.SourceCoarsenedObservationHistory.*;

/** Experimental exact captured-context bridge, with no factory-only/live-freshness attestation. */
final class SourceBoundedCoarsenedProposals {
    private SourceBoundedCoarsenedProposals(){}
    static final class Token {
        private final Object run;
        private final ProducerFacts facts;
        private final BoundedCoarsenedProposalPolicy.Input input;
        private final BoundedCoarsenedProposalPolicy.Result result;
        private final BoundedCoarsenedProposalPolicy.Token original;
        private Token(Object run,ProducerFacts facts,BoundedCoarsenedProposalPolicy.Input input,BoundedCoarsenedProposalPolicy.Result result,BoundedCoarsenedProposalPolicy.Token original){this.run=run;this.facts=facts;this.input=input;this.result=result;this.original=original;}
    }
    static final class Result {
        private final Object run;
        private final ProducerFacts facts;
        private final BoundedCoarsenedProposalPolicy.Input input;
        private final BoundedCoarsenedProposalPolicy.Result description;
        private final List<Token> handles;
        private final SourceContinuitySnapshot.Budget budget;
        private Result(Object run,ProducerFacts facts,BoundedCoarsenedProposalPolicy.Input input,BoundedCoarsenedProposalPolicy.Result description,List<Token> handles,SourceContinuitySnapshot.Budget budget){this.run=run;this.facts=facts;this.input=input;this.description=description;this.handles=List.copyOf(handles);this.budget=budget;}
        List<Token> handles(){facts.open(budget);return handles;}
        BoundedCoarsenedProposalPolicy.Result description(){facts.open(budget);return description;}
        /** Authenticates the opaque original token before exposing any binding input. */
        Checked checked(Token token,SourceContinuitySnapshot.Budget b){
            facts.open(b);b.step();if(token==null||token.run!=run||token.facts!=facts||token.input!=input||token.result!=description||b!=budget)throw new IllegalArgumentException("Foreign source token/result/input/Budget");
            boolean member=false;for(var handle:handles){b.step();if(handle==token)member=true;}if(!member)throw new IllegalArgumentException("Unretained source token");
            // Unchanged engine performs its own original run/input/Token/lifetime check.
            var d=description.derivation(token.original,input,b);return b.own(64L,()->new Checked(facts,d));
        }
    }
    record Checked(ProducerFacts facts,BoundedCoarsenedProposalPolicy.Derivation derivation){}
    static Result analyze(ProducerFacts facts,BoundedCoarsenedProposalPolicy.Limits limits,SourceContinuitySnapshot.Budget b){
        b.cancellation.checkpoint();if(b.owner.isClosed())throw new IllegalStateException("Closed source proposal owner");
        if(facts==null)throw new IllegalArgumentException("Measured producer facts required");
        var input=facts.input(b);Objects.requireNonNull(limits);
        var original=BoundedCoarsenedProposalPolicy.analyzeDeclared(input,limits,b);
        try(var publication=b.owner.reserve(256L+128L*original.retained().size())){
            Object run=new Object();List<Token> tokens=new ArrayList<>();
            for(var token:original.retained()){b.step();tokens.add(new Token(run,facts,input,original,token));}
            for(var ignored:tokens)b.step();facts.open(b);b.step();var answer=new Result(run,facts,input,original,tokens,b);publication.adopt(answer);return answer;
        }
    }
}
