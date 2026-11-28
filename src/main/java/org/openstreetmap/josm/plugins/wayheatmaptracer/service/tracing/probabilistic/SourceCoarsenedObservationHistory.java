package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import java.util.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;

/** Finite conditional MODEL histories. Numeric support never certifies physical recording/family identity. */
final class SourceCoarsenedObservationHistory {
    static final String MODEL="SOURCE_COARSENED_LOCALIZATION_V1";
    /** Inventory capability: minted only by this Context's own measurement operation. */
    static final class ProducerFacts {
        private final Context context;
        private final QueryManifest manifest;
        private final Map<ProbabilisticProfileFactory.SourceEndpointScope.Query,ProbabilisticProfileFactory.SourceMeasurement> table;
        private final List<DeclaredLink> facts;
        private final Set<Integer> ports;
        private final BoundedCoarsenedProposalPolicy.Input input;
        private ProducerFacts(Context c,QueryManifest m,Map<ProbabilisticProfileFactory.SourceEndpointScope.Query,ProbabilisticProfileFactory.SourceMeasurement> table,List<DeclaredLink> facts,Set<Integer> ports,BoundedCoarsenedProposalPolicy.Input input){context=c;manifest=m;this.table=table;this.facts=facts;this.ports=ports;this.input=input;}
        void open(SourceContinuitySnapshot.Budget b){context.open(b);manifest.proposal.open(b);if(manifest.context!=context)throw new IllegalArgumentException("Foreign producer manifest");}
        BoundedCoarsenedProposalPolicy.Input input(SourceContinuitySnapshot.Budget b){open(b);return input;}
    }
    /** Immutable original derivation and separately port-cleared factor-facing history. */
    static final class BoundDerivation {
        private final ProducerFacts inventory;
        private final BoundHistory bound;
        private final BoundedCoarsenedProposalPolicy.Derivation derivation;
        private BoundDerivation(ProducerFacts inventory,BoundHistory bound,BoundedCoarsenedProposalPolicy.Derivation derivation){this.inventory=inventory;this.bound=bound;this.derivation=derivation;}
        BoundHistory history(Context c,SourceContinuitySnapshot.Budget b){inventory.open(b);bound.facts(c);return bound;}
        BoundedCoarsenedProposalPolicy.Derivation description(SourceContinuitySnapshot.Budget b){inventory.open(b);return derivation;}
    }
    static ProducerFacts measureProducerFacts(Context c,QueryManifest manifest,SourceContinuitySnapshot.Budget b){
        selectionOpen(b);if(c==null)throw new IllegalArgumentException("Current producer required");c.open(b);
        if(manifest==null||manifest.context!=c)throw new IllegalArgumentException("Foreign producer manifest");manifest.proposal.open(b);
        if(c.producerAttempted)throw new IllegalStateException("Producer inventory is one-shot");c.producerAttempted=true;
        // Existing entry performs the one upfront admission; no separate preflight.
        var receipts=measureAll(c,manifest,b);
        long bytes=Math.addExact(512L,Math.addExact(Math.multiplyExact(192L,manifest.queries.size()),Math.addExact(Math.multiplyExact(256L,manifest.links.size()),Math.multiplyExact(128L,manifest.rows.size()))));
        for(var row:manifest.rows){b.step();bytes=Math.addExact(bytes,Math.multiplyExact(64L,row.size()));}
        try(var publication=b.owner.reserve(bytes)){
            Map<ProbabilisticProfileFactory.SourceEndpointScope.Query,ProbabilisticProfileFactory.SourceMeasurement> table=new IdentityHashMap<>();
            Set<ProbabilisticProfileFactory.SourceEndpointScope.Query> expected=Collections.newSetFromMap(new IdentityHashMap<>());
            for(var q:manifest.queries){b.step();if(!expected.add(q))throw new IllegalArgumentException("Duplicate producer query");}
            for(var m:receipts){b.step();if(m==null||!expected.contains(m.query())||table.put(m.query(),m)!=null)throw new IllegalArgumentException("Foreign/duplicate producer receipt");}
            if(table.size()!=expected.size())throw new IllegalArgumentException("Incomplete producer receipts");
            List<DeclaredLink> facts=new ArrayList<>();
            for(var link:manifest.links){b.step();if(link.existing!=null)facts.add(new DeclaredLink(link.from,link.to,FactStatus.SUPPORTED,OptionalDouble.of(link.existing.result())));else{var decision=aggregateNodeBatch(link.gap,link.queries,q->table.get(q).status(),q->table.get(q).support(),b);facts.add(new DeclaredLink(link.from,link.to,decision.status,decision.support));}}
            Set<Integer> ports=new LinkedHashSet<>();for(int r=0;r<manifest.rows.size();r++){b.step();if(c.scope.source().profiles().get(r).exactAnchorOffsetMeters().isPresent())ports.add(r);for(var ignored:manifest.rows.get(r))b.step();}
            for(var ignored:facts)b.step();for(var ignored:ports)b.step();
            var frozenFacts=List.copyOf(facts);var frozenPorts=Set.copyOf(ports);
            var input=new BoundedCoarsenedProposalPolicy.Input(manifest.rows,frozenFacts,frozenPorts,0,manifest.rows.size()-1,c.scope.source().originalStatePolicy().version());
            c.open(b);b.step();var result=new ProducerFacts(c,manifest,Collections.unmodifiableMap(table),frozenFacts,frozenPorts,input);publication.adopt(result);return result;
        }
    }
    static BoundDerivation bindBounded(Context c,QueryManifest manifest,SourceBoundedCoarsenedProposals.Result result,SourceBoundedCoarsenedProposals.Token token,SourceContinuitySnapshot.Budget b){
        selectionOpen(b);if(result==null)throw new IllegalArgumentException("Source-bound result required");
        var checked=result.checked(token,b);var inventory=checked.facts();inventory.open(b);
        if(c!=inventory.context||manifest!=inventory.manifest)throw new IllegalArgumentException("Foreign source Context/manifest");
        var d=checked.derivation();
        try(var temporary=b.owner.reserve(decisionScratchBytes(manifest.rows,inventory.facts.size()))){
        var realization=validateSelectedRealization(manifest.proposal,inventory.facts,inventory.ports,d.history(),d.boundaryChoices(),d.gapChoices(),b);
        if(!realization.check.complete||realization.check.screen!=ScreenStatus.CLEAR)throw new SelectedHistoryRefusal(realization.check);
        requireTopology(c,manifest,inventory.table,inventory.ports,d.history(),b);
        long bytes=512L+192L*d.history().assignments.size()+256L*realization.events.size();
        try(var publication=b.owner.reserve(bytes)){
            var h=clearPorts(d.history(),inventory.ports,"SOURCE_BOUND_BOUNDED_EXPERIMENTAL",b);
            var events=selectedFacts(manifest.proposal,inventory.facts,d.boundaryChoices(),d.gapChoices(),b);for(var ignored:events)b.step();
            var bound=new BoundHistory(inventory,h,events);inventory.open(b);b.step();
            var answer=new BoundDerivation(inventory,bound,d);publication.adopt(answer);return answer;
        }
        }
    }
    enum Status { COMPLETE, INCOMPLETE, UNRESOLVED_CAPACITY }
    enum FactStatus { SUPPORTED, NONPOSITIVE, UNKNOWN, MODEL_MISSING }
    record Band(SourceContinuitySnapshot.SourceBandRef ref,double chainage,MetricPoint anchor,MetricPoint normal,double coreMinimum,double coreMaximum,double footMinimum,double footMaximum,double pitch,boolean observedComplete) {
        Band(SourceContinuitySnapshot.SourceBandRef ref,double chainage,MetricPoint anchor,MetricPoint normal,double coreMinimum,double coreMaximum,double footMinimum,double footMaximum,double pitch){this(ref,chainage,anchor,normal,coreMinimum,coreMaximum,footMinimum,footMaximum,pitch,false);}
        Band{if(ref==null||anchor==null||normal==null||!Double.isFinite(chainage)||!Double.isFinite(coreMinimum)||!Double.isFinite(coreMaximum)||!Double.isFinite(footMinimum)||!Double.isFinite(footMaximum)||coreMinimum>coreMaximum||footMinimum>coreMinimum||footMaximum<coreMaximum||!(pitch>0)||Math.abs(Math.hypot(normal.xMeters(),normal.yMeters())-1)>1e-10)throw new IllegalArgumentException("Incomplete band geometry");}
        MetricPoint centre(){double d=.5*(coreMinimum+coreMaximum);return new MetricPoint(anchor.xMeters()+normal.xMeters()*d,anchor.yMeters()+normal.yMeters()*d);}
    }
    interface DecisionEdge {SourceContinuitySnapshot.SourceBandRef from();SourceContinuitySnapshot.SourceBandRef to();FactStatus status();}
    /** Unit-only declarations; deliberately not accepted by build(Context,...). */
    record DeclaredLink(SourceContinuitySnapshot.SourceBandRef from,SourceContinuitySnapshot.SourceBandRef to,FactStatus status,OptionalDouble support) implements DecisionEdge {DeclaredLink{if(from==null||to==null||to.row()<=from.row()||status==null||support==null||status==FactStatus.UNKNOWN!=support.isEmpty()||support.isPresent()&&(!Double.isFinite(support.getAsDouble())||support.getAsDouble()<0)||(status==FactStatus.SUPPORTED)!=(support.isPresent()&&support.getAsDouble()>0))throw new IllegalArgumentException("Inconsistent declared numeric fact");}}
    record DeclaredHistoryFacts(List<List<Band>> rows,List<DeclaredLink> links){DeclaredHistoryFacts{rows=rows.stream().map(List::copyOf).toList();links=List.copyOf(links);}}
    record Assignment(SourceContinuitySnapshot.SourceBandRef ref,Set<Integer> components){Assignment{components=Collections.unmodifiableSet(new LinkedHashSet<>(components));}}
    record ReferenceEpisode(int firstRow,int lastRow,List<SourceContinuitySnapshot.SourceBandRef> witnesses){ReferenceEpisode{witnesses=List.copyOf(witnesses);}}
    record History(int componentCount,ReferenceEpisode reference,List<List<Assignment>> assignments,boolean complete,String origin){History{assignments=assignments.stream().map(List::copyOf).toList();}}
    record DeclaredResult(Status status,List<History> histories){DeclaredResult{histories=List.copyOf(histories);}}
    static final class Context {
        private boolean producerAttempted;
        final SourceBandFootprints.Produced produced;final SourceContinuitySnapshot.BoundReceipt bound;final ProbabilisticProfileFactory.SourceEndpointScope scope;final SourceContinuitySnapshot.Budget budget;
        final ProbabilisticProfileFactory.RasterIntervalEvidence.DiagnosticIntervalEvidence query;
        private Context(SourceBandFootprints.Produced p,SourceContinuitySnapshot.BoundReceipt bound,ProbabilisticProfileFactory.SourceEndpointScope scope,SourceContinuitySnapshot.Budget b){produced=p;this.bound=bound;this.scope=scope;budget=b;query=new ProbabilisticProfileFactory.RasterIntervalEvidence.DiagnosticIntervalEvidence(p.footprints(),b.owner);}
        void open(SourceContinuitySnapshot.Budget b){b.cancellation.checkpoint();scope.source();if(b!=budget)throw new IllegalArgumentException("One shared source budget");}
    }
    static Context bind(SourceBandFootprints.Produced p,List<ProbabilisticStateBuilder.OriginalDomain> original,List<InferenceProfile> evaluated,SourceContinuitySnapshot.BoundReceipt bound,SourceContinuitySnapshot.Budget b){var scope=ProbabilisticProfileFactory.SourceEndpointScope.bind(p,original,evaluated,bound,b);return b.own(192L,()->new Context(p,bound,scope,b));}
    private record Link(SourceContinuitySnapshot.SourceBandRef from,SourceContinuitySnapshot.SourceBandRef to,boolean gap,List<ProbabilisticProfileFactory.SourceEndpointScope.Query> queries,SourceBandFootprints.QueryContext existing){Link{queries=List.copyOf(queries);}}
    private record Approach(int row,SourceContinuitySnapshot.SourceBandRef band,List<ProbabilisticProfileFactory.SourceEndpointScope.Query> queries){Approach{queries=List.copyOf(queries);}}
    static final class QueryManifest {
        private final Context context;private final List<List<Band>> rows;private final List<Link> links;private final List<Approach> approaches;private final List<ProbabilisticProfileFactory.SourceEndpointScope.Query> queries;private final OrderedProposal proposal;
        private QueryManifest(Context c,List<List<Band>> rows,List<Link> links,List<Approach> approaches,List<ProbabilisticProfileFactory.SourceEndpointScope.Query> queries,OrderedProposal proposal){context=c;this.proposal=proposal;this.rows=rows.stream().map(List::copyOf).toList();this.links=List.copyOf(links);this.approaches=List.copyOf(approaches);this.queries=List.copyOf(queries);}
        List<ProbabilisticProfileFactory.SourceEndpointScope.Query> queries(){context.open(context.budget);return queries;}
        long samplingUpper(){context.open(context.budget);long sum=0;for(var query:queries){context.budget.step();sum=Math.addExact(sum,query.samplingUpper());}return sum;}
    }
    static final class BoundHistory {
        private final Context context;
        private final History history;
        private final ProducerFacts inventory;
        private final boolean[] eventCoverage;

        private BoundHistory(ProducerFacts inventory, History history, List<DeclaredLink> events) {
            context = inventory.context;
            var budget = context.budget;
            inventory.open(budget);
            this.inventory = inventory;
            this.history = history;
            int edges = history.assignments().size() - 1;
            eventCoverage = budget.own(AttemptMemoryLedger.arrayBytes(edges, Byte.BYTES), () -> new boolean[edges]);
            for (int edge = 0; edge < edges; edge++) {
                budget.step();
                eventCoverage[edge] = computeCoverage(edge, events, budget);
            }
        }

        History facts(Context expected) {
            context.open(context.budget);
            inventory.open(context.budget);
            if (expected != context) throw new IllegalArgumentException("Foreign history source");
            return history;
        }

        boolean eventCovers(Context expected, int edge) {
            facts(expected);
            context.budget.step();
            return eventCoverage[edge];
        }

        /** The original event predicate is evaluated once per boundary, independent of pair indices. */
        private boolean computeCoverage(int edge, List<DeclaredLink> events, SourceContinuitySnapshot.Budget budget) {
            if (!history.complete()) return false;
            var left = history.assignments().get(edge);
            var right = history.assignments().get(edge + 1);
            if (left.isEmpty() || right.isEmpty()) {
                var profiles = context.produced.source().profiles();
                if (profiles.get(edge).exactAnchorOffsetMeters().isPresent()
                        || profiles.get(edge + 1).exactAnchorOffsetMeters().isPresent()) return true;
                for (var event : events) {
                    budget.step();
                    if (event.status() == FactStatus.MODEL_MISSING
                            && event.from().row() <= edge && event.to().row() > edge) return true;
                }
                return false;
            }
            for (var a : left) {
                for (var z : right) {
                    budget.step();
                    if (Collections.disjoint(a.components(), z.components())) continue;
                    for (var event : events) {
                        budget.step();
                        if (event.from().equals(a.ref()) && event.to().equals(z.ref())
                                && event.status() == FactStatus.SUPPORTED) return true;
                    }
                }
            }
            return false;
        }
    }

    record BatchDecision(FactStatus status,OptionalDouble support){}
    static <T> BatchDecision aggregateNodeBatch(boolean gap,List<T> nodes,java.util.function.Function<T,ProbabilisticProfileFactory.SourceMeasurement.Status> statusOf,java.util.function.ToDoubleFunction<T> supportOf,SourceContinuitySnapshot.Budget b){
        FactStatus status=FactStatus.UNKNOWN;double value=0;boolean measured=false,unsafe=false;
        for(var node:nodes){b.step();var numeric=statusOf.apply(node);if(numeric==ProbabilisticProfileFactory.SourceMeasurement.Status.SUPPORTED){status=FactStatus.SUPPORTED;value=supportOf.applyAsDouble(node);}if(numeric==ProbabilisticProfileFactory.SourceMeasurement.Status.SUPPORTED||numeric==ProbabilisticProfileFactory.SourceMeasurement.Status.NONPOSITIVE_EXCESS)measured=true;else unsafe=true;}
        if(status!=FactStatus.SUPPORTED&&measured&&!unsafe)status=gap?FactStatus.MODEL_MISSING:FactStatus.NONPOSITIVE;
        var frozen=status;var support=status==FactStatus.UNKNOWN?OptionalDouble.empty():OptionalDouble.of(value);return b.own(48L,()->new BatchDecision(frozen,support));
    }

    record BuildResult(Status status,List<BoundHistory> histories){BuildResult{histories=List.copyOf(histories);}}

    static final class UnprovedChart extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        UnprovedChart(String reason) { super(reason); }
    }

    static QueryManifest freezeQueries(Context c, SourceContinuitySnapshot.Budget b, boolean requireDirect) {
        c.open(b);
        var profiles = c.scope.source().profiles();
        b.owner.reserve(Math.addExact(768L, Math.multiplyExact(128L, profiles.size())));
        List<List<Band>> rows = new ArrayList<>(profiles.size());
        for (var profile : profiles) {
            b.step();
            int modes = profile.modes().size();
            b.owner.reserve(Math.addExact(128L, Math.multiplyExact(192L, modes)));
            List<Band> values = new ArrayList<>(modes);
            for (int index = 0; index < modes; index++) {
                b.step();
                var ref = new SourceContinuitySnapshot.SourceBandRef(profile.profileIndex(), index);
                var mode = profile.modes().get(index);
                if (mode.groupedParent() || c.produced.footprints().status(ref) != SourceBandFootprints.Status.MEASURED) {
                    throw new UnprovedChart("Incomplete observed source footprint");
                }
                var footprint = c.produced.footprints().measured(c.bound, ref);
                if (footprint.minimumOffset() > mode.coreMaximumMeters() || footprint.maximumOffset() < mode.coreMinimumMeters()) {
                    throw new UnprovedChart("Disjoint observed footprint and core");
                }
                values.add(new Band(ref, profile.chainageMeters(), profile.anchor(), profile.normalUnit(),
                    mode.coreMinimumMeters(), mode.coreMaximumMeters(),
                    Math.min(footprint.minimumOffset(), mode.coreMinimumMeters()),
                    Math.max(footprint.maximumOffset(), mode.coreMaximumMeters()), profile.sourcePitchMeters(),
                    "EXACT_TWO_SIDED_FLANK".equals(footprint.reason())));
            }
            values.sort(Comparator.comparingDouble(Band::coreMinimum));
            rows.add(List.copyOf(values));
        }
        var proposal = orderedProposal(rows, b);
        if (proposal.status != Status.COMPLETE) throw new UnprovedChart(proposal.status + " participating event chart");
        var candidates = proposal.candidates(b);
        b.owner.reserve(Math.multiplyExact(192L, candidates.size()));
        List<Link> links = new ArrayList<>(candidates.size());
        List<Approach> approaches = new ArrayList<>();
        Set<ProbabilisticProfileFactory.SourceEndpointScope.Query> all = new LinkedHashSet<>();
        for (var edge : candidates) {
            b.step();
            var left = rows.get(edge.from.row());
            var right = rows.get(edge.to.row());
            var a = left.stream().filter(x -> x.ref.equals(edge.from)).findFirst().orElseThrow();
            var z = right.stream().filter(x -> x.ref.equals(edge.to)).findFirst().orElseThrow();
            var purpose = edge.gap ? ProbabilisticProfileFactory.SourceEndpointScope.Purpose.BOUNDED_MISSING
                : left.size() == right.size() ? ProbabilisticProfileFactory.SourceEndpointScope.Purpose.OBSERVED_CONTINUATION
                : ProbabilisticProfileFactory.SourceEndpointScope.Purpose.SHARED_OBSERVATION;
            var existing = existing(c, a, z, purpose);
            if (requireDirect && existing == null) throw new UnprovedChart("Missing current direct continuation");
            var queries = existing == null ? nodePairs(c, purpose, c.scope.mode(a.ref), c.scope.mode(z.ref), b)
                : List.<ProbabilisticProfileFactory.SourceEndpointScope.Query>of();
            // The manifest's set and frozen query list are independent of each link's list.
            if (!queries.isEmpty()) b.owner.reserve(Math.multiplyExact(128L, queries.size()));
            all.addAll(queries);
            links.add(new Link(a.ref, z.ref, edge.gap, queries, existing));
        }
        for (int port : new int[]{0, rows.size() - 1}) {
            if (profiles.get(port).exactAnchorOffsetMeters().isEmpty()) continue;
            int step = port == 0 ? 1 : -1;
            int target = port + step;
            while (target >= 0 && target < rows.size() && rows.get(target).isEmpty() && Math.abs(target - port) <= 16) {
                target += step;
            }
            if (target < 0 || target >= rows.size() || Math.abs(target - port) > 16) {
                throw new UnprovedChart("Incomplete current topology approach");
            }
            for (var band : rows.get(target)) {
                b.step();
                var anchor = c.scope.anchor(port, 0);
                var mode = c.scope.mode(band.ref());
                var purpose = ProbabilisticProfileFactory.SourceEndpointScope.Purpose.TOPOLOGY_APPROACH;
                var queries = port < target ? nodePairs(c, purpose, anchor, mode, b)
                    : nodePairs(c, purpose, mode, anchor, b);
                b.owner.reserve(Math.addExact(192L, Math.multiplyExact(128L, queries.size())));
                all.addAll(queries);
                approaches.add(new Approach(port, band.ref(), queries));
            }
        }
        return new QueryManifest(c, rows, links, approaches, new ArrayList<>(all), proposal);
    }

    private static List<ProbabilisticProfileFactory.SourceEndpointScope.Query> nodePairs(Context c,
            ProbabilisticProfileFactory.SourceEndpointScope.Purpose purpose,
            ProbabilisticProfileFactory.SourceEndpointScope.Endpoint a,
            ProbabilisticProfileFactory.SourceEndpointScope.Endpoint z, SourceContinuitySnapshot.Budget b) {
        var from = a.nodes();
        var to = z.nodes();
        long pairs = Math.multiplyExact((long) from.size(), to.size());
        b.owner.reserve(Math.addExact(96L, Math.multiplyExact(24L, pairs)));
        List<ProbabilisticProfileFactory.SourceEndpointScope.Query> queries = new ArrayList<>(Math.toIntExact(pairs));
        for (var x : from) {
            for (var y : to) {
                b.step();
                queries.add(c.scope.query(purpose, x, y, b));
            }
        }
        return List.copyOf(queries);
    }

    /** MODE_CENTRE maps only to its original adjacent ordinary continuation, never an event/port/gap. */
    private static SourceBandFootprints.QueryContext existing(Context c,Band a,Band z,ProbabilisticProfileFactory.SourceEndpointScope.Purpose purpose){if(purpose!=ProbabilisticProfileFactory.SourceEndpointScope.Purpose.OBSERVED_CONTINUATION||z.ref().row()!=a.ref().row()+1)return null;var source=c.scope.source();var left=source.profiles().get(a.ref().row()).modes().get(a.ref().localOrdinal());var right=source.profiles().get(z.ref().row()).modes().get(z.ref().localOrdinal());for(var fact:c.produced.footprints().contexts()){c.budget.step();if(fact.kind()==SourceContinuitySnapshot.QueryKind.MODE_CENTRE&&fact.leftRow()==a.ref().row()&&fact.rightRow()==z.ref().row()&&fact.leftId().equals(left.id())&&fact.rightId().equals(right.id())&&fact.evidence()==source.evidence()&&fact.field()==source.field()&&fact.localization()==c.produced.footprints().parameters().localization()&&a.centre().equals(fact.left())&&z.centre().equals(fact.right())&&fact.result()>0)return fact;}return null;}
    static void preflightQueries(Context c,QueryManifest manifest,SourceContinuitySnapshot.Budget b){c.open(b);if(manifest.context!=c)throw new IllegalArgumentException("Foreign query manifest");c.query.admitQueries(manifest.queries,b);}
    static List<ProbabilisticProfileFactory.SourceMeasurement> measureAll(Context c, QueryManifest manifest,
            SourceContinuitySnapshot.Budget b) {
        preflightQueries(c, manifest, b);
        int size = manifest.queries.size();
        b.owner.reserve(Math.addExact(96L, Math.multiplyExact(24L, size)));
        List<ProbabilisticProfileFactory.SourceMeasurement> result = new ArrayList<>(size);
        for (var query : manifest.queries) {
            b.step();
            result.add(c.query.measureQuery(query, b));
        }
        return List.copyOf(result);
    }

    record EventEdge(SourceContinuitySnapshot.SourceBandRef from,SourceContinuitySnapshot.SourceBandRef to,boolean gap){}

    enum EventKind { CONTINUATION, SPLIT, MERGE, DISAPPEARANCE, RETURN }
    record Primitive(EventKind kind,List<SourceContinuitySnapshot.SourceBandRef> from,List<SourceContinuitySnapshot.SourceBandRef> to){
        Primitive{from=List.copyOf(from);to=List.copyOf(to);}
    }
    record OrderedAlternative(String id,int boundary,List<Primitive> primitives,List<EventEdge> edges){
        OrderedAlternative{primitives=List.copyOf(primitives);edges=List.copyOf(edges);}
    }
    record GapChoice(EventEdge edge,String deletion,String returning,SourceContinuitySnapshot.SourceBandRef leftAfter,SourceContinuitySnapshot.SourceBandRef rightAfter,SourceContinuitySnapshot.SourceBandRef leftBefore,SourceContinuitySnapshot.SourceBandRef rightBefore){}
    /** MODEL proposals only. Budget/owner-bound, with every mutually exclusive mapping retained. */
    static final class OrderedProposal {
        final SourceContinuitySnapshot.Budget budget;final List<List<Band>> rows;
        final List<List<OrderedAlternative>> boundaries;final List<GapChoice> gaps;final Set<EventEdge> edges;final Status status;
        private OrderedProposal(SourceContinuitySnapshot.Budget b,List<List<Band>> rows,List<List<OrderedAlternative>> alternatives,List<GapChoice> gaps,Set<EventEdge> edges,Status status){budget=b;this.rows=rows.stream().map(List::copyOf).toList();boundaries=alternatives.stream().map(List::copyOf).toList();this.gaps=List.copyOf(gaps);this.edges=Collections.unmodifiableSet(new LinkedHashSet<>(edges));this.status=status;}
        void open(SourceContinuitySnapshot.Budget b){b.cancellation.checkpoint();if(b!=budget)throw new IllegalArgumentException("Foreign proposal budget");if(b.owner.isClosed())throw new IllegalStateException("Closed proposal owner");}
        Set<EventEdge> candidates(SourceContinuitySnapshot.Budget b){open(b);return edges;}
        List<List<OrderedAlternative>> alternatives(SourceContinuitySnapshot.Budget b){open(b);return boundaries;}
    }
    private record Slot(OrderedAlternative alternative,SourceContinuitySnapshot.SourceBandRef flank,SourceContinuitySnapshot.SourceBandRef left,SourceContinuitySnapshot.SourceBandRef right,boolean valid){}
    private record SlotSide(SourceContinuitySnapshot.SourceBandRef ref,boolean known){}
    static OrderedProposal orderedProposal(List<List<Band>> input, SourceContinuitySnapshot.Budget b) {
        b.step();
        if (b.owner.isClosed()) throw new IllegalStateException("Closed proposal owner");
        // Supports both the working containers and the frozen outer row/boundary arrays.
        b.owner.reserve(Math.addExact(512L, Math.multiplyExact(128L, input.size())));
        List<List<Band>> rows = new ArrayList<>(input.size());
        for (int r = 0; r < input.size(); r++) {
            var original = input.get(r);
            b.owner.reserve(Math.addExact(128L, Math.multiplyExact(160L, original.size())));
            List<Band> row = new ArrayList<>(original.size());
            Set<SourceContinuitySnapshot.SourceBandRef> refs = new HashSet<>();
            for (var band : original) {
                b.step();
                if (band.ref.row() != r || !refs.add(band.ref)) {
                    throw new IllegalArgumentException("Foreign/duplicate proposal band");
                }
                row.add(band);
            }
            row.sort((a, z) -> {
                b.step();
                return Double.compare(a.coreMinimum, z.coreMinimum);
            });
            rows.add(List.copyOf(row));
        }
        List<List<OrderedAlternative>> boundaries = new ArrayList<>(Math.max(0, rows.size() - 1));
        Set<EventEdge> edges = new LinkedHashSet<>();
        List<Slot> deletes = new ArrayList<>();
        List<Slot> returns = new ArrayList<>();
        Status status = participatingChart(rows, b) ? Status.COMPLETE : Status.INCOMPLETE;
        for (int r = 0; r + 1 < rows.size(); r++) {
            b.step();
            var left = rows.get(r);
            var right = rows.get(r + 1);
            // Working branch containers, including the largest temporary recursive prefix.
            b.owner.reserve(256L + 16L * (left.size() + (long) right.size()));
            List<OrderedAlternative> alternatives = new ArrayList<>();
            if (left.size() == right.size()) {
                List<Primitive> primitives = new ArrayList<>();
                List<EventEdge> ordinary = new ArrayList<>();
                for (int i = 0; i < left.size(); i++) {
                    for (int j = 0; j < right.size(); j++) {
                        b.step();
                        var a = left.get(i);
                        var z = right.get(j);
                        if (projectedOverlap(a, z) || i == j && compatibleMotion(left, right, b)) {
                            b.owner.reserve(320L);
                            ordinary.add(new EventEdge(a.ref, z.ref, false));
                            primitives.add(new Primitive(EventKind.CONTINUATION, List.of(a.ref), List.of(z.ref)));
                        }
                    }
                }
                alternatives.add(new OrderedAlternative("ordinary:" + r, r, primitives, ordinary));
            } else if (!left.isEmpty() && !right.isEmpty()) {
                edits(left, right, r, 0, 0, new ArrayList<>(), alternatives, b);
            } else {
                alternatives.add(new OrderedAlternative("unavailable:" + r, r, List.of(), List.of()));
            }
            for (var alternative : alternatives) {
                b.step();
                // Both the mutable edge index and its independent frozen copy can retain these keys.
                if (!alternative.edges.isEmpty()) b.owner.reserve(Math.multiplyExact(192L, alternative.edges.size()));
                edges.addAll(alternative.edges);
                slots(alternative, left, right, deletes, returns, b);
            }
            boundaries.add(List.copyOf(alternatives));
        }
        List<GapChoice> gaps = new ArrayList<>();
        for (var deletion : deletes) {
            for (var returning : returns) {
                b.step();
                if (!deletion.valid || !returning.valid) continue;
                var a = deletion.flank;
                var z = returning.flank;
                if (z.row() <= a.row() + 1 || z.row() - a.row() > 16
                        || rows.get(z.row()).get(0).chainage - rows.get(a.row()).get(0).chainage > 20) continue;
                if (!outsidePath(boundaries, a.row() + 1, z.row() - 1, deletion.left, deletion.right,
                        returning.left, returning.right, b)) continue;
                b.owner.reserve(384L);
                var edge = new EventEdge(a, z, true);
                gaps.add(new GapChoice(edge, deletion.alternative.id, returning.alternative.id,
                    deletion.left, deletion.right, returning.left, returning.right));
                edges.add(edge);
            }
        }
        for (var row : rows) for (var ignored : row) b.step();
        for (var row : boundaries) for (var ignored : row) b.step();
        for (var ignored : edges) b.step();
        for (var ignored : gaps) b.step();
        return new OrderedProposal(b, rows, boundaries, gaps, edges, status);
    }

    private static void edits(List<Band> left, List<Band> right, int boundary, int i, int j,
            List<Primitive> prefix, List<OrderedAlternative> result, SourceContinuitySnapshot.Budget b) {
        b.step();
        if (i == left.size() && j == right.size()) {
            b.owner.reserve(256L + 32L * prefix.size());
            List<EventEdge> edges = new ArrayList<>();
            for (var primitive : prefix) {
                for (var a : primitive.from) {
                    for (var z : primitive.to) {
                        b.step();
                        b.owner.reserve(96L);
                        edges.add(new EventEdge(a, z, false));
                    }
                }
            }
            for (var ignored : prefix) b.step();
            for (var ignored : edges) b.step();
            result.add(new OrderedAlternative("event:" + boundary + ":" + result.size(), boundary, prefix, edges));
            return;
        }
        if (left.size() < right.size()) {
            if (i < left.size()) {
                for (int size = 1; size <= right.size() - j - (left.size() - i - 1); size++) {
                    b.step();
                    b.owner.reserve(192L + 24L * size);
                    var to = right.subList(j, j + size).stream().map(Band::ref).toList();
                    prefix.add(new Primitive(size == 1 ? EventKind.CONTINUATION : EventKind.SPLIT,
                        List.of(left.get(i).ref), to));
                    edits(left, right, boundary, i + 1, j + size, prefix, result, b);
                    prefix.remove(prefix.size() - 1);
                }
            }
            if (j < right.size() && right.size() - j > left.size() - i) {
                b.owner.reserve(192L);
                prefix.add(new Primitive(EventKind.RETURN, List.of(), List.of(right.get(j).ref)));
                edits(left, right, boundary, i, j + 1, prefix, result, b);
                prefix.remove(prefix.size() - 1);
            }
        } else {
            if (j < right.size()) {
                for (int size = 1; size <= left.size() - i - (right.size() - j - 1); size++) {
                    b.step();
                    b.owner.reserve(192L + 24L * size);
                    var from = left.subList(i, i + size).stream().map(Band::ref).toList();
                    prefix.add(new Primitive(size == 1 ? EventKind.CONTINUATION : EventKind.MERGE,
                        from, List.of(right.get(j).ref)));
                    edits(left, right, boundary, i + size, j + 1, prefix, result, b);
                    prefix.remove(prefix.size() - 1);
                }
            }
            if (i < left.size() && left.size() - i > right.size() - j) {
                b.owner.reserve(192L);
                prefix.add(new Primitive(EventKind.DISAPPEARANCE, List.of(left.get(i).ref), List.of()));
                edits(left, right, boundary, i + 1, j, prefix, result, b);
                prefix.remove(prefix.size() - 1);
            }
        }
    }

    private static void slots(OrderedAlternative alternative,List<Band> left,List<Band> right,List<Slot> deletes,List<Slot> returns,SourceContinuitySnapshot.Budget b){
        for(var primitive:alternative.primitives){b.step();if(primitive.kind==EventKind.DISAPPEARANCE){b.owner.reserve(256L+16L*left.size());var ref=primitive.from.get(0);int index=left.stream().map(Band::ref).toList().indexOf(ref);var a=outside(alternative,left,index,-1,true,b);var z=outside(alternative,left,index,1,true,b);deletes.add(new Slot(alternative,ref,a.ref,z.ref,a.known&&z.known));}
            if(primitive.kind==EventKind.RETURN){b.owner.reserve(256L+16L*right.size());var ref=primitive.to.get(0);int index=right.stream().map(Band::ref).toList().indexOf(ref);var a=outside(alternative,right,index,-1,false,b);var z=outside(alternative,right,index,1,false,b);returns.add(new Slot(alternative,ref,a.ref,z.ref,a.known&&z.known));}}
    }
    /** The immediately surviving outside path must be one-to-one, never a guessed branch. */
    private static SlotSide outside(OrderedAlternative a,List<Band> row,int index,int direction,boolean forward,SourceContinuitySnapshot.Budget b){
        for(int i=index+direction;i>=0&&i<row.size();i+=direction){b.step();var ref=row.get(i).ref;for(var primitive:a.primitives){b.step();var from=forward?primitive.from:primitive.to;var to=forward?primitive.to:primitive.from;if(from.contains(ref)&&from.size()==1&&to.size()==1)return new SlotSide(to.get(0),true);if(from.contains(ref)&&!to.isEmpty())return new SlotSide(null,false);}}
        return new SlotSide(null,true);
    }
    private record Outside(SourceContinuitySnapshot.SourceBandRef left,SourceContinuitySnapshot.SourceBandRef right){}
    private static boolean outsidePath(List<List<OrderedAlternative>> boundaries,int first,int last,SourceContinuitySnapshot.SourceBandRef left,SourceContinuitySnapshot.SourceBandRef right,SourceContinuitySnapshot.SourceBandRef wantedLeft,SourceContinuitySnapshot.SourceBandRef wantedRight,SourceContinuitySnapshot.Budget b){
        try (var scratch = b.owner.child("ordered-gap-outside-path")) {
            scratch.reserve(320L);
            Set<Outside> current = new LinkedHashSet<>();
            current.add(new Outside(left, right));
            for (int r = first; r < last; r++) {
                scratch.reserve(128L);
                Set<Outside> next = new LinkedHashSet<>();
                for (var state : current) {
                    for (var alternative : boundaries.get(r)) {
                        b.step();
                        var a = carry(alternative, state.left);
                        var z = carry(alternative, state.right);
                        if ((state.left == null || a != null) && (state.right == null || z != null)
                                && (a == null || !a.equals(z))) {
                            scratch.reserve(160L);
                            next.add(new Outside(a, z));
                        }
                    }
                }
                current = next;
                if (current.isEmpty()) return false;
            }
            return current.contains(new Outside(wantedLeft, wantedRight));
        }
    }
    private static SourceContinuitySnapshot.SourceBandRef carry(OrderedAlternative alternative,SourceContinuitySnapshot.SourceBandRef from){if(from==null)return null;SourceContinuitySnapshot.SourceBandRef result=null;for(var primitive:alternative.primitives)if(primitive.from.contains(from)){if(primitive.from.size()!=1||primitive.to.size()!=1||result!=null)return null;result=primitive.to.get(0);}return result;}
    static Set<EventEdge> declaredCandidates(List<List<Band>> rows,SourceContinuitySnapshot.Budget b){return orderedProposal(rows,b).candidates(b);}
    enum ScreenStatus { CLEAR, CONFLICT, UNKNOWN }
    record SelectedHistoryDescriptor(History history,List<String> boundaryChoices,List<EventEdge> gapChoices,String sourceSha,String ruleIdentity) {
        SelectedHistoryDescriptor {Objects.requireNonNull(history);boundaryChoices=List.copyOf(boundaryChoices);gapChoices=List.copyOf(gapChoices);Objects.requireNonNull(sourceSha);Objects.requireNonNull(ruleIdentity);}
    }
    record SelectionCheck(ScreenStatus screen,boolean complete,List<String> reasons) {SelectionCheck{reasons=List.copyOf(reasons);}}
    static final class SelectedHistoryRefusal extends IllegalStateException {
        final SelectionCheck check;
        SelectedHistoryRefusal(SelectionCheck check){super("CONDITIONAL_SELECTION_REFUSED: "+check.reasons());this.check=check;}
    }
    private static void selectionOpen(SourceContinuitySnapshot.Budget b){b.step();if(b.owner.isClosed())throw new IllegalStateException("Closed selected-history owner");}
    private static SelectionCheck refused(String reason){return new SelectionCheck(ScreenStatus.UNKNOWN,false,List.of(reason));}
    private static Map<EventEdge,DecisionEdge> decisionTable(OrderedProposal p,List<? extends DecisionEdge> facts,SourceContinuitySnapshot.Budget b){
        Map<EventEdge,DecisionEdge> values=new LinkedHashMap<>();for(var fact:facts){b.step();var edge=new EventEdge(fact.from(),fact.to(),fact.to().row()!=fact.from().row()+1);if(!p.edges.contains(edge)||values.putIfAbsent(edge,fact)!=null)throw new IllegalArgumentException("Foreign/duplicate selected receipt");}return values;
    }
    /** Shared ordinary/selected per-realization admission; the selected exception changes no predicate. */
    private static List<DecisionEdge> admittedEvents(OrderedProposal p,List<OrderedAlternative> choice,List<GapChoice> gaps,Map<EventEdge,DecisionEdge> values,SourceContinuitySnapshot.Budget b){
        List<Slot> deletes=new ArrayList<>(),returns=new ArrayList<>();for(var a:choice)slots(a,p.rows.get(a.boundary),p.rows.get(a.boundary+1),deletes,returns,b);
        if(gaps.size()!=deletes.size()||gaps.size()!=returns.size())return null;
        Set<String> ids=new HashSet<>();Set<EventEdge> edges=new LinkedHashSet<>();for(var a:choice){b.step();ids.add(a.id);edges.addAll(a.edges);}
        Set<SourceContinuitySnapshot.SourceBandRef> from=new HashSet<>(),to=new HashSet<>();for(var gap:gaps){b.step();if(!p.gaps.contains(gap)||!ids.contains(gap.deletion)||!ids.contains(gap.returning)||!selectedOutside(choice,gap,b)||!from.add(gap.edge.from)||!to.add(gap.edge.to))return null;edges.add(gap.edge);}
        List<DecisionEdge> admitted=new ArrayList<>();for(var edge:edges){b.step();var value=values.get(edge);if(value==null||value.status()==FactStatus.UNKNOWN||value.status()==FactStatus.NONPOSITIVE)return null;admitted.add(value);}
        return conservedIngress(choice,gaps,p.rows,b)?List.copyOf(admitted):null;
    }
    private static Status selectedDecision(OrderedProposal p,List<OrderedAlternative> choice,List<GapChoice> gaps,List<DecisionEdge> events,Set<Integer> ports,SourceContinuitySnapshot.Budget b,java.util.function.Consumer<History> visitor){
        Set<EventEdge> admission=new LinkedHashSet<>();for(var a:choice)admission.addAll(a.edges);for(var gap:gaps)admission.add(gap.edge);
        return visitDeclaredDecision(p.rows,events,ports,admission,b,visitor);
    }
    private static boolean sameHistory(History a,History z){return a.componentCount==z.componentCount&&a.reference.equals(z.reference)&&a.assignments.equals(z.assignments)&&a.complete==z.complete;}
    private record ValidatedRealization(SelectionCheck check,List<DecisionEdge> events){}
    private static ValidatedRealization invalidRealization(String reason){return new ValidatedRealization(refused(reason),List.of());}
    private static ValidatedRealization validateSelectedRealization(OrderedProposal p,List<? extends DecisionEdge> edges,Set<Integer> ports,History history,List<String> boundaryIds,List<EventEdge> gapEdges,SourceContinuitySnapshot.Budget b){
        if(p.status!=Status.COMPLETE||boundaryIds.size()!=p.boundaries.size())return invalidRealization("INCOMPLETE_CHART_OR_BOUNDARIES");
        List<OrderedAlternative> choice=new ArrayList<>();for(int r=0;r<p.boundaries.size();r++){b.step();String id=boundaryIds.get(r);var options=p.boundaries.get(r).stream().filter(a->a.id.equals(id)).toList();if(options.size()!=1)return invalidRealization("CORRUPT_BOUNDARY");choice.add(options.get(0));}
        List<GapChoice> gaps=new ArrayList<>();for(var edge:gapEdges){b.step();var options=p.gaps.stream().filter(g->g.edge.equals(edge)&&boundaryIds.contains(g.deletion)&&boundaryIds.contains(g.returning)).toList();if(options.size()!=1)return invalidRealization("CORRUPT_GAP");gaps.add(options.get(0));}
        var events=admittedEvents(p,choice,gaps,decisionTable(p,edges,b),b);if(events==null)return invalidRealization("EVENT_OR_INGRESS_OBLIGATION");
        // Exact source/ref/subset membership is visited through the shared uncapped
        // symbolic predicates, never through an ordinary capped result list.
        boolean[] found={false};var status=selectedDecision(p,choice,gaps,events,ports,b,h->{if(sameHistory(h,history))found[0]=true;});
        if(status==Status.UNRESOLVED_CAPACITY)return invalidRealization("COMPONENT_CAPACITY");
        if(!history.complete||!found[0])return invalidRealization("CORRUPT_REFERENCE_OR_ASSIGNMENT");
        return new ValidatedRealization(screenForCandidate(p.rows,edges,events,history,gapEdges,b),events);
    }
    /** Ambiguous unpinned alternatives cannot borrow the first partition's screen. */
    static SelectionCheck screenObservedBeforeMissing(List<List<Band>> rows,List<? extends DecisionEdge> edges,List<History> histories,List<EventEdge> gaps,SourceContinuitySnapshot.Budget b){
        selectionOpen(b);if(histories.isEmpty())return refused("MISSING_OWNERSHIP_UNAVAILABLE");SelectionCheck first=null;
        for(var h:histories){var check=screenForCandidate(rows,edges,edges,h,gaps,b);if(first==null)first=check;else if(first.screen!=check.screen||first.complete!=check.complete)return refused("AMBIGUOUS_UNPINNED_OWNERSHIP");}return first;
    }
    /**
     * The pinned partition owns group subsets. An outside component may supply
     * ownership only if its selected event graph proves one observation per row
     * (K1); other outside partitions remain UNKNOWN. This is a MODEL assumption.
     */
    private static SelectionCheck screenForCandidate(List<List<Band>> rows,List<? extends DecisionEdge> sourceEdges,List<? extends DecisionEdge> admitted,History candidate,List<EventEdge> gaps,SourceContinuitySnapshot.Budget b){
        selectionOpen(b);try(var temporary=b.owner.reserve(decisionScratchBytes(rows,sourceEdges.size()))){
            List<String> reasons=new ArrayList<>();boolean unknown=false,conflict=false;
            Map<SourceContinuitySnapshot.SourceBandRef,Band> bands=new HashMap<>();for(var row:rows)for(var band:row){b.step();bands.put(band.ref,band);}
            Map<EventEdge,DecisionEdge> evidence=new HashMap<>();for(var edge:sourceEdges){b.step();var key=new EventEdge(edge.from(),edge.to(),edge.to().row()!=edge.from().row()+1);if(evidence.putIfAbsent(key,edge)!=null)throw new IllegalArgumentException("Duplicate bypass receipt");}
            Map<SourceContinuitySnapshot.SourceBandRef,Set<SourceContinuitySnapshot.SourceBandRef>> adjacency=new HashMap<>();for(var edge:admitted){b.step();if(edge.status()!=FactStatus.SUPPORTED&&edge.status()!=FactStatus.MODEL_MISSING)continue;adjacency.computeIfAbsent(edge.from(),k->new HashSet<>()).add(edge.to());adjacency.computeIfAbsent(edge.to(),k->new HashSet<>()).add(edge.from());}
            for(var gap:gaps){b.step();var a=bands.get(gap.from);var z=bands.get(gap.to);if(a==null||z==null||z.ref.row()<=a.ref.row()+1||!(z.chainage>a.chainage))return refused("CORRUPT_SCREEN_GAP");
                var left=subset(candidate,gap.from);var right=subset(candidate,gap.to);Set<Integer> missing=new LinkedHashSet<>(left);missing.retainAll(right);Set<SourceContinuitySnapshot.SourceBandRef> external=null;
                if(left.isEmpty()&&right.isEmpty()){
                    Set<SourceContinuitySnapshot.SourceBandRef> component=new HashSet<>();ArrayDeque<SourceContinuitySnapshot.SourceBandRef> queue=new ArrayDeque<>();component.add(gap.from);queue.add(gap.from);
                    while(!queue.isEmpty()){b.step();var ref=queue.remove();for(var next:adjacency.getOrDefault(ref,Set.of())){b.step();if(component.add(next))queue.add(next);}}
                    Map<Integer,Integer> width=new HashMap<>();boolean k1=component.contains(gap.to);for(var ref:component){b.step();if(width.merge(ref.row(),1,Integer::sum)>1||!subset(candidate,ref).isEmpty())k1=false;}
                    if(k1){external=component;missing=Set.of(0);}else{unknown=true;reasons.add("OUTSIDE_COMPONENT_OWNERSHIP_AMBIGUOUS:"+gap);continue;}
                }else if(missing.isEmpty()){unknown=true;reasons.add("MISSING_SUBSET_OWNERSHIP_UNAVAILABLE:"+gap);continue;}
                record PathState(SourceContinuitySnapshot.SourceBandRef ref,boolean uncertain,boolean borrowed){}
                Set<PathState> current=new HashSet<>();current.add(new PathState(a.ref,!a.observedComplete,false));
                for(int r=a.ref.row()+1;r<=z.ref.row();r++){
                    Set<PathState> next=new HashSet<>();if(rows.get(r).isEmpty()){current=next;break;}double t=(rows.get(r).get(0).chainage-a.chainage)/(z.chainage-a.chainage);double low=a.coreMinimum+t*(z.coreMinimum-a.coreMinimum),high=a.coreMaximum+t*(z.coreMaximum-a.coreMaximum);
                    for(var state:current)for(var band:rows.get(r)){b.step();if(r==z.ref.row()&&!band.ref.equals(z.ref))continue;if(r<z.ref.row()&&(band.coreMaximum<low||band.coreMinimum>high))continue;
                        var edge=evidence.get(new EventEdge(state.ref,band.ref,false));if(edge!=null&&(edge.status()==FactStatus.NONPOSITIVE||edge.status()==FactStatus.MODEL_MISSING))continue;
                        boolean uncertain=state.uncertain||!band.observedComplete||edge==null||edge.status()==FactStatus.UNKNOWN;
                        boolean represented=external==null?subset(candidate,band.ref).containsAll(missing):external.contains(band.ref);
                        next.add(new PathState(band.ref,uncertain,state.borrowed||r<z.ref.row()&&!represented));
                    }current=next;
                }
                boolean gapConflict=false,gapUnknown=!a.observedComplete||!z.observedComplete;for(var state:current){b.step();if(state.uncertain)gapUnknown=true;else if(state.borrowed)gapConflict=true;}
                if(gapConflict){conflict=true;reasons.add("CONTINUOUS_OBSERVED_BYPASS_OWNERSHIP_CONFLICT:"+gap);}else if(gapUnknown){unknown=true;reasons.add("BYPASS_EVIDENCE_UNKNOWN:"+gap);}
            }
            return new SelectionCheck(conflict?ScreenStatus.CONFLICT:unknown?ScreenStatus.UNKNOWN:ScreenStatus.CLEAR,!conflict&&!unknown,reasons);
        }
    }
    private static Set<Integer> subset(History h,SourceContinuitySnapshot.SourceBandRef ref){if(ref.row()<0||ref.row()>=h.assignments.size())return Set.of();for(var a:h.assignments.get(ref.row()))if(a.ref.equals(ref))return a.components;return Set.of();}
    /** Physical digest ignores local labels/input order, preserving exact geometry/status/port bits. */
    private static void requireTopology(Context c,QueryManifest manifest,Map<ProbabilisticProfileFactory.SourceEndpointScope.Query,ProbabilisticProfileFactory.SourceMeasurement> table,Set<Integer> ports,History h,SourceContinuitySnapshot.Budget b){
        for(int port:ports){boolean supported=false;for(var a:manifest.approaches)if(a.row==port&&!subset(h,a.band).isEmpty())for(var q:a.queries){b.step();if(table.get(q).status()==ProbabilisticProfileFactory.SourceMeasurement.Status.SUPPORTED)supported=true;}if(!supported)throw new SelectedHistoryRefusal(refused("TOPOLOGY_APPROACH_UNSUPPORTED"));}
    }
    private static History clearPorts(History h,Set<Integer> ports,String origin,SourceContinuitySnapshot.Budget b){
        List<List<Assignment>> assignments=new ArrayList<>();for(int r=0;r<h.assignments.size();r++){b.step();var row=h.assignments.get(r);for(var ignored:row)b.step();assignments.add(ports.contains(r)?List.of():row);}return new History(h.componentCount,h.reference,assignments,true,origin);
    }
    private static List<DeclaredLink> selectedFacts(OrderedProposal proposal,List<DeclaredLink> facts,List<String> boundaries,List<EventEdge> gaps,SourceContinuitySnapshot.Budget b){
        Set<String> ids=new HashSet<>();for(var id:boundaries){b.step();ids.add(id);}Set<EventEdge> selected=new HashSet<>();for(var gap:gaps){b.step();selected.add(gap);}for(var boundary:proposal.boundaries)for(var a:boundary){b.step();if(ids.contains(a.id))for(var edge:a.edges){b.step();selected.add(edge);}}
        List<DeclaredLink> events=new ArrayList<>();for(var fact:facts){b.step();if(selected.contains(new EventEdge(fact.from,fact.to,fact.to.row()!=fact.from.row()+1)))events.add(fact);}return events;
    }

    /**
     * Conserved MODEL ingress labels, not recording IDs. A shared-origin split may
     * reconverge; a partial child of an outside ingress cannot change families
     * while that ingress still has an observed bypass.
     */
    private static boolean conservedIngress(List<OrderedAlternative> choice,List<GapChoice> gaps,List<List<Band>> rows,SourceContinuitySnapshot.Budget b){
        long bands=0;int widest=0;for(var row:rows){b.step();bands=Math.addExact(bands,row.size());widest=Math.max(widest,row.size());}
        try(var scratch=b.owner.reserve(Math.addExact(1024L,Math.multiplyExact(bands,128L+64L*widest)))){
        Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> ancestry=new LinkedHashMap<>();
        if(rows.isEmpty())return false;int first=0;while(first<rows.size()&&rows.get(first).isEmpty())first++;
        if(first==rows.size())return false;for(int i=0;i<rows.get(first).size();i++){b.step();ancestry.put(rows.get(first).get(i).ref,Set.of(i));}
        for(int r=first;r<choice.size();r++){var alternative=choice.get(r);Map<SourceContinuitySnapshot.SourceBandRef,Set<Integer>> next=new LinkedHashMap<>();
            for(var primitive:alternative.primitives){b.step();Set<Integer> labels=new LinkedHashSet<>();Set<Set<Integer>> distinct=new HashSet<>();
                if(primitive.kind==EventKind.RETURN){var target=primitive.to.get(0);GapChoice witness=null;for(var gap:gaps){b.step();if(gap.edge.to.equals(target)){if(witness!=null&&!witness.edge.from.equals(gap.edge.from))return false;witness=gap;}}if(witness==null||!ancestry.containsKey(witness.edge.from))return false;labels.addAll(ancestry.get(witness.edge.from));}
                else for(var from:primitive.from){b.step();var inherited=ancestry.get(from);if(inherited==null)return false;distinct.add(inherited);labels.addAll(inherited);}
                if(primitive.kind==EventKind.MERGE&&distinct.size()>1)for(var outside:rows.get(r)){b.step();if(primitive.from.contains(outside.ref))continue;boolean bypass=false;for(var edge:alternative.edges){b.step();if(edge.from.equals(outside.ref)&&!primitive.to.contains(edge.to))bypass=true;}var inherited=ancestry.get(outside.ref);if(bypass&&inherited!=null&&!Collections.disjoint(labels,inherited))return false;}
                Set<Integer> frozen=Collections.unmodifiableSet(new LinkedHashSet<>(labels));
                for(var to:primitive.to){b.step();var previous=next.putIfAbsent(to,frozen);if(previous!=null&&!previous.equals(frozen))return false;}
            }
            if(next.size()!=rows.get(r+1).size())return false;ancestry.putAll(next);
        }return true;
    }
    }

    private static boolean selectedOutside(List<OrderedAlternative> choice,GapChoice gap,SourceContinuitySnapshot.Budget b){var left=gap.leftAfter;var right=gap.rightAfter;for(int r=gap.edge.from.row()+1;r<gap.edge.to.row()-1;r++){b.step();var alternative=choice.get(r);var a=carry(alternative,left);var z=carry(alternative,right);if(left!=null&&a==null||right!=null&&z==null||a!=null&&a.equals(z))return false;left=a;right=z;}return Objects.equals(left,gap.leftBefore)&&Objects.equals(right,gap.rightBefore);}

    /** Explicit CONSERVATIVE MODEL proposal; neither overlap nor scalar positivity certifies identity. */
    private static boolean projectedOverlap(Band a,Band z){double nx=a.normal.xMeters()+z.normal.xMeters(),ny=a.normal.yMeters()+z.normal.yMeters(),length=Math.hypot(nx,ny);if(!(length>0))return false;nx/=length;ny/=length;double aa=dotPoint(a,a.footMinimum,nx,ny),ab=dotPoint(a,a.footMaximum,nx,ny),za=dotPoint(z,z.footMinimum,nx,ny),zb=dotPoint(z,z.footMaximum,nx,ny);return Math.max(Math.min(aa,ab),Math.min(za,zb))<=Math.min(Math.max(aa,ab),Math.max(za,zb));}
    private static double dotPoint(Band a,double d,double nx,double ny){return(a.anchor.xMeters()+a.normal.xMeters()*d)*nx+(a.anchor.yMeters()+a.normal.yMeters()*d)*ny;}
    private static boolean compatibleMotion(List<Band> a,List<Band> z,SourceContinuitySnapshot.Budget b){if(a.size()!=z.size()||a.isEmpty())return false;for(int i=0;i<a.size();i++){b.step();if(i>0&&(a.get(i).coreMinimum<=a.get(i-1).coreMaximum||z.get(i).coreMinimum<=z.get(i-1).coreMaximum))return false;var x=a.get(i).centre();var y=z.get(i).centre();double dx=y.xMeters()-x.xMeters(),dy=y.yMeters()-x.yMeters(),ax=z.get(i).anchor.xMeters()-a.get(i).anchor.xMeters(),ay=z.get(i).anchor.yMeters()-a.get(i).anchor.yMeters();if(!(Math.hypot(dx,dy)>0)||!(dx*ax+dy*ay>0))return false;}return true;}
    /** Existing all-pairs median-across-episode world-heading rule, never source-zero heading. */
    private static boolean compatibleEpisode(List<List<Band>> rows,int first,int last,SourceContinuitySnapshot.Budget b){int count=rows.get(first).size();if(count==1)return true;if(last==first)return false;for(int a=0;a<count;a++)for(int z=a+1;z<count;z++){try(var scratch=b.owner.reserve(128L+Math.multiplyExact(32L,last-first+1L))){List<Double> angles=new ArrayList<>();for(int r=first;r<last;r++){b.step();if(!compatibleMotion(rows.get(r),rows.get(r+1),b))return false;var p=rows.get(r).get(a).centre();var q=rows.get(r+1).get(a).centre();var u=rows.get(r).get(z).centre();var v=rows.get(r+1).get(z).centre();angles.add(Math.abs(EnsembleLocalizationFactors.wrap(Math.atan2(q.yMeters()-p.yMeters(),q.xMeters()-p.xMeters())-Math.atan2(v.yMeters()-u.yMeters(),v.xMeters()-u.xMeters()))));}angles.sort((x,y)->{b.step();return Double.compare(x,y);});int m=angles.size()/2;double median=angles.size()%2==0?.5*(angles.get(m-1)+angles.get(m)):angles.get(m);if(median>Math.toRadians(20))return false;}}return true;}
    private static DeclaredResult analyze(DeclaredHistoryFacts input,SourceContinuitySnapshot.Budget b,String origin){return analyze(input,b,origin,Set.of());}
    private static DeclaredResult analyze(DeclaredHistoryFacts input,SourceContinuitySnapshot.Budget b,String origin,Set<Integer> topology){return analyze(input,b,origin,topology,null);}
    private static DeclaredResult analyze(DeclaredHistoryFacts input,SourceContinuitySnapshot.Budget b,String origin,Set<Integer> topology,Set<EventEdge> orderedAdmission){return analyzeDecision(input.rows,input.links,b,origin,topology,orderedAdmission);}
    private static DeclaredResult analyzeDecision(List<List<Band>> rows,List<? extends DecisionEdge> links,SourceContinuitySnapshot.Budget b,String origin,Set<Integer> topology,Set<EventEdge> admission){return walkDecision(rows,links,b,origin,topology,admission,null);}
    /** Callback lifetime is one symbolic history; the caller must charge any retained copy. */
    static Status visitDeclaredDecision(List<List<Band>> rows,List<? extends DecisionEdge> links,Set<Integer> ports,Set<EventEdge> admission,SourceContinuitySnapshot.Budget b,java.util.function.Consumer<History> visitor){
        selectionOpen(b);Objects.requireNonNull(visitor);try(var scratch=b.owner.reserve(decisionScratchBytes(rows,links.size()))){return walkDecision(rows,links,b,"SELECTED_DECLARED_ONLY",ports,admission,visitor).status;}
    }
    private static long decisionScratchBytes(List<List<Band>> rows,int edgeCount){long bands=0;for(var row:rows)bands=Math.addExact(bands,row.size());return Math.addExact(8192L,Math.addExact(Math.multiplyExact(4096L,bands+edgeCount),Math.multiplyExact(8192L,rows.size())));}
    private static boolean isOrderedCohort(History h,List<List<Band>> rows){if(h.assignments.size()!=rows.size()||h.componentCount!=rows.get(0).size())return false;for(int r=0;r<rows.size();r++){if(h.assignments.get(r).size()!=h.componentCount)return false;for(int k=0;k<h.componentCount;k++){var a=h.assignments.get(r).get(k);if(!a.ref.equals(rows.get(r).get(k).ref)||!a.components.equals(Set.of(k)))return false;}}return true;}
    private static DeclaredResult walkDecision(List<List<Band>> inputRows,List<? extends DecisionEdge> inputLinks,SourceContinuitySnapshot.Budget b,String origin,Set<Integer> topology,Set<EventEdge> orderedAdmission,java.util.function.Consumer<History> visitor){
        boolean selectedDiagnostic=visitor!=null;
        b.step();if(inputRows.isEmpty())return new DeclaredResult(Status.INCOMPLETE,List.of());List<List<Band>> rows=new ArrayList<>();Map<SourceContinuitySnapshot.SourceBandRef,Band> all=new LinkedHashMap<>();for(int r=0;r<inputRows.size();r++){b.step();List<Band> row=new ArrayList<>();for(var band:inputRows.get(r)){b.step();if(band.ref.row()!=r)throw new IllegalArgumentException("Foreign band");var prior=all.putIfAbsent(band.ref,band);if(prior==null)row.add(band);else if(!prior.equals(band))throw new IllegalArgumentException("Conflicting source-reference alias");}row.sort((x,y)->{b.step();return Double.compare(x.coreMinimum,y.coreMinimum);});rows.add(List.copyOf(row));}if(!selectedDiagnostic)b.owner.reserve(512L+all.size()*512L+inputLinks.size()*128L);inputLinks=new ArrayList<>(new LinkedHashSet<>(inputLinks));
        if(!participatingChart(rows,b))return new DeclaredResult(Status.INCOMPLETE,List.of());
        Map<SourceContinuitySnapshot.SourceBandRef,Set<SourceContinuitySnapshot.SourceBandRef>> adjacency=new HashMap<>();for(var ref:all.keySet())adjacency.put(ref,new LinkedHashSet<>());List<DecisionEdge> usable=new ArrayList<>();boolean unknown=false;
        Map<SourceContinuitySnapshot.SourceBandRef,Integer> gapOut=new HashMap<>(),gapIn=new HashMap<>();for(var link:inputLinks)if(link.status()==FactStatus.MODEL_MISSING){b.step();gapOut.merge(link.from(),1,Integer::sum);gapIn.merge(link.to(),1,Integer::sum);}
        for(var link:inputLinks){b.step();var a=all.get(link.from());var z=all.get(link.to());if(a==null||z==null)throw new IllegalArgumentException("Foreign event band");if(link.status()==FactStatus.UNKNOWN)unknown=true;if(link.status()==FactStatus.NONPOSITIVE)continue;int i=rows.get(a.ref.row()).indexOf(a),j=rows.get(z.ref.row()).indexOf(z);boolean geometry=orderedAdmission!=null?orderedAdmission.contains(new EventEdge(a.ref,z.ref,z.ref.row()!=a.ref.row()+1)):projectedOverlap(a,z)||a.ref.row()+1==z.ref.row()&&i==j&&compatibleMotion(rows.get(a.ref.row()),rows.get(z.ref.row()),b);if(!geometry)continue;if(link.status()==FactStatus.MODEL_MISSING&&(z.ref.row()-a.ref.row()>16||z.chainage-a.chainage>20||gapOut.get(a.ref)!=1||gapIn.get(z.ref)!=1)){unknown=true;continue;}adjacency.get(a.ref).add(z.ref);adjacency.get(z.ref).add(a.ref);usable.add(link);}
        List<History> histories=selectedDiagnostic?null:new ArrayList<>();boolean[] emitted={false},allComplete={true},cohortEmitted={false};java.util.function.Consumer<History> output=h->{b.step();emitted[0]=true;allComplete[0]&=h.complete;if(selectedDiagnostic){if(isOrderedCohort(h,rows))cohortEmitted[0]=true;visitor.accept(h);}else histories.add(h);};Set<SourceContinuitySnapshot.SourceBandRef> visited=new HashSet<>();for(var first:all.keySet())if(visited.add(first)){List<SourceContinuitySnapshot.SourceBandRef> component=new ArrayList<>();ArrayDeque<SourceContinuitySnapshot.SourceBandRef> queue=new ArrayDeque<>();queue.add(first);while(!queue.isEmpty()){b.step();var ref=queue.remove();component.add(ref);for(var next:adjacency.get(ref))if(visited.add(next))queue.add(next);}List<List<Band>> members=new ArrayList<>();for(var row:rows){b.step();members.add(row.stream().filter(x->component.contains(x.ref)).toList());}int k=members.stream().mapToInt(List::size).max().orElse(0);if(k>8)return new DeclaredResult(Status.UNRESOLVED_CAPACITY,List.of());
            try(var elementaryScratch=b.owner.reserve(256L+64L*members.size())){
            List<int[]> episodes=new ArrayList<>(),elementaryEpisodes=new ArrayList<>();double span=-1,elementarySpan=-1;
            for(int r=0;r<members.size();){
                b.step();if(topology.contains(r)||members.get(r).size()!=k){r++;continue;}int last=r;while(last+1<members.size()&&!topology.contains(last+1)&&members.get(last+1).size()==k&&compatibleMotion(members.get(last),members.get(last+1),b))last++;
                int[] candidate={r,last};double length=members.get(last).get(0).chainage-members.get(r).get(0).chainage;
                // Elementary witnesses are actual resolved observations. They do not
                // assert that different families form an angle-compatible ensemble.
                if(length>elementarySpan){elementarySpan=length;elementaryEpisodes.clear();}if(length==elementarySpan)elementaryEpisodes.add(candidate);
                if(!compatibleEpisode(members,r,last,b)){unknown=true;r=last+1;continue;}
                if(length>span){span=length;episodes.clear();}if(length==span)episodes.add(candidate);r=last+1;
            }
            // Preserve the original admitted-ensemble/projection traversal order.
            // Additional elementary witnesses follow it and share the same cap/budget.
            List<int[]> construction=new ArrayList<>(episodes);for(var e:elementaryEpisodes){b.step();if(!containsEpisode(episodes,e,b))construction.add(e);}
            for(var episode:construction){int start=episode[0],end=episode[1];boolean ensemble=containsEpisode(episodes,episode,b);var witnesses=members.get(start).stream().map(Band::ref).toList();var reference=new ReferenceEpisode(start,end,witnesses);Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks=new HashMap<>();for(int r=start;r<=end;r++)for(int j=0;j<k;j++)masks.put(members.get(r).get(j).ref,1<<j);
            for(int r=start-1;r>=0;r--)for(var band:members.get(r)){int mask=0;for(var edge:usable){b.step();if(edge.from().equals(band.ref)&&edge.to().row()<=start)mask|=masks.getOrDefault(edge.to(),0);}masks.put(band.ref,mask);}
            for(int r=end+1;r<members.size();r++)for(var band:members.get(r)){int mask=0;for(var edge:usable){b.step();if(edge.to().equals(band.ref)&&edge.from().row()>=end)mask|=masks.getOrDefault(edge.from(),0);}masks.put(band.ref,mask);}
            java.util.function.Consumer<List<List<Assignment>>> productVisitor=product->{
                boolean complete=product.size()==members.size();for(int r=0;r<product.size();r++)if(!members.get(r).isEmpty()&&product.get(r).isEmpty())complete=false;
                boolean valid=complete&&consistent(product,usable,b);if(ensemble)output.accept(new History(k,reference,product,valid,origin));
                if(k>1)for(int rank=0;rank<k;rank++){List<List<Assignment>> elementary=new ArrayList<>();for(var row:product){List<Assignment> selected=new ArrayList<>();for(var assignment:row){b.step();if(assignment.components.contains(rank))selected.add(new Assignment(assignment.ref,Set.of(0)));}elementary.add(List.copyOf(selected));}boolean elementaryValid=ensemble&&valid||independentlyValidElementary(elementary,members,all,usable,b);output.accept(new History(1,new ReferenceEpisode(start,end,List.of(witnesses.get(rank))),elementary,elementaryValid,origin));}
            };
            if(selectedDiagnostic)visitRowProducts(members,masks,usable,0,new ArrayList<>(),b,productVisitor,ensemble);
            else{
                List<List<List<Assignment>>> choices=new ArrayList<>();for(int r=0;r<members.size();r++){b.step();List<List<Assignment>> options=new ArrayList<>();var row=members.get(r);int universe=0;for(var band:row)universe|=masks.getOrDefault(band.ref,0);partitions(row,masks,0,universe,new ArrayList<>(),options,b);if(options.isEmpty())options.add(List.of());choices.add(options);}
                List<List<List<Assignment>>> products=new ArrayList<>();combine(choices,0,new ArrayList<>(),products,b);if(products.size()>8)return new DeclaredResult(Status.UNRESOLVED_CAPACITY,List.of());
                for(var product:products){b.step();productVisitor.accept(product);if(histories.size()>8)return new DeclaredResult(Status.UNRESOLVED_CAPACITY,List.of());}
            }
            }
            }
        }
        // The complete ordered-cohort interpretation is independent of whether its
        // elementary observations share a merge/split component in the event graph.
        int count=rows.get(0).size();if(topology.isEmpty()&&count>=2&&count<=8&&rows.stream().allMatch(row->row.size()==count)){
            boolean supported=compatibleEpisode(rows,0,rows.size()-1,b);for(int r=0;r+1<rows.size();r++){if(!compatibleMotion(rows.get(r),rows.get(r+1),b))supported=false;for(int k=0;k<count;k++){b.step();var from=rows.get(r).get(k).ref;var to=rows.get(r+1).get(k).ref;if(usable.stream().noneMatch(e->e.from().equals(from)&&e.to().equals(to)&&e.status()==FactStatus.SUPPORTED))supported=false;}}
            if(supported){List<List<Assignment>> assignments=new ArrayList<>();for(var row:rows){List<Assignment> values=new ArrayList<>();for(int k=0;k<count;k++){b.step();values.add(new Assignment(row.get(k).ref,Set.of(k)));}assignments.add(values);}if(selectedDiagnostic){if(!cohortEmitted[0])output.accept(new History(count,new ReferenceEpisode(0,rows.size()-1,rows.get(0).stream().map(Band::ref).toList()),assignments,true,origin));}else if(histories.stream().noneMatch(h->h.componentCount==count&&h.assignments.equals(assignments)))histories.add(0,new History(count,new ReferenceEpisode(0,rows.size()-1,rows.get(0).stream().map(Band::ref).toList()),assignments,true,origin));}
        }
        if(selectedDiagnostic)return new DeclaredResult(!unknown&&emitted[0]&&allComplete[0]?Status.COMPLETE:Status.INCOMPLETE,List.of());if(histories.size()>8)return new DeclaredResult(Status.UNRESOLVED_CAPACITY,List.of());boolean complete=!unknown&&!histories.isEmpty()&&histories.stream().allMatch(History::complete);return new DeclaredResult(complete?Status.COMPLETE:Status.INCOMPLETE,histories);
    }
    private static boolean containsEpisode(List<int[]> episodes,int[] target,SourceContinuitySnapshot.Budget b){b.step();for(var episode:episodes){b.step();if(episode[0]==target[0]&&episode[1]==target[1])return true;}return false;}
    /** Independent elementary coverage, without borrowing a rejected joint reference.
     * Unknown censor ownership, a missing endpoint, duplicate use or unsupported
     * consecutive observation remains incomplete. A MODEL missing edge is allowed
     * only after the same realization's bounded-gap admission has accepted it.
     */
    private static boolean independentlyValidElementary(List<List<Assignment>> elementary,List<List<Band>> members,Map<SourceContinuitySnapshot.SourceBandRef,Band> all,List<? extends DecisionEdge> links,SourceContinuitySnapshot.Budget b){
        int first=-1,last=-1,firstMember=-1,lastMember=-1;
        for(int r=0;r<elementary.size();r++){
            b.step();if(!members.get(r).isEmpty()){if(firstMember<0)firstMember=r;lastMember=r;}
            var row=elementary.get(r);if(row.size()>1)return false;
            if(!row.isEmpty()){var a=row.get(0);var band=all.get(a.ref);if(band==null||!band.observedComplete||a.ref.row()!=r||!a.components.equals(Set.of(0)))return false;if(first<0)first=r;last=r;}
        }
        return first>=0&&first==firstMember&&last==lastMember&&consistent(elementary,links,b);
    }
    /** Participating observed hull only; either consistently oriented determinant sign is valid. */
    private static boolean participatingChart(List<List<Band>> rows,SourceContinuitySnapshot.Budget b){int sign=0;for(int r=0;r+1<rows.size();r++){b.step();if(rows.get(r).isEmpty()||rows.get(r+1).isEmpty())continue;var a=rows.get(r).get(0);var z=rows.get(r+1).get(0);if(!(z.chainage>a.chainage)||a.normal.xMeters()*z.normal.xMeters()+a.normal.yMeters()*z.normal.yMeters()<=0)return false;double low=Math.min(a.footMinimum,z.footMinimum),high=Math.max(rows.get(r).get(rows.get(r).size()-1).footMaximum,rows.get(r+1).get(rows.get(r+1).size()-1).footMaximum);double ax=z.anchor.xMeters()-a.anchor.xMeters(),ay=z.anchor.yMeters()-a.anchor.yMeters(),nx=z.normal.xMeters()-a.normal.xMeters(),ny=z.normal.yMeters()-a.normal.yMeters();for(double t:new double[]{0,1})for(double d:new double[]{low,high}){b.step();double x=ax+d*nx,y=ay+d*ny,u=a.normal.xMeters()+t*nx,v=a.normal.yMeters()+t*ny,det=x*v-y*u,tol=16*Math.ulp(Math.max(1,Math.hypot(x,y)*Math.hypot(u,v)));if(!Double.isFinite(det)||Math.abs(det)<=tol)return false;int current=det>0?1:-1;if(sign!=0&&current!=sign)return false;sign=current;}}return true;}
    private static void partitions(List<Band> row,Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks,int index,int remaining,List<Assignment> prefix,List<List<Assignment>> result,SourceContinuitySnapshot.Budget b){visitPartitions(row,masks,index,remaining,prefix,b,value->{result.add(value);return result.size()<=8;});}
    private static boolean visitPartitions(List<Band> row,Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks,int index,int remaining,List<Assignment> prefix,SourceContinuitySnapshot.Budget b,java.util.function.Predicate<List<Assignment>> visitor){
        b.step();if(index==row.size())return remaining!=0||visitor.test(List.copyOf(prefix));if(remaining==0)return true;int first=Integer.numberOfTrailingZeros(remaining),mask=0;
        for(int last=first;last<8&&(remaining&(1<<last))!=0;last++){b.step();mask|=1<<last;if((mask&masks.getOrDefault(row.get(index).ref,0))!=mask)continue;Set<Integer> components=new LinkedHashSet<>();for(int k=first;k<=last;k++)components.add(k);prefix.add(new Assignment(row.get(index).ref,components));boolean keep=visitPartitions(row,masks,index+1,remaining&~mask,prefix,b,visitor);prefix.remove(prefix.size()-1);if(!keep)return false;}return true;
    }
    private static void visitRowProducts(List<List<Band>> rows,Map<SourceContinuitySnapshot.SourceBandRef,Integer> masks,List<? extends DecisionEdge> links,int row,List<List<Assignment>> prefix,SourceContinuitySnapshot.Budget b,java.util.function.Consumer<List<List<Assignment>>> visitor,boolean requireJointConsistency){
        b.step();if(row==rows.size()){visitor.accept(List.copyOf(prefix));return;}int universe=0;for(var band:rows.get(row)){b.step();universe|=masks.getOrDefault(band.ref,0);}boolean[] any={false};
        visitPartitions(rows.get(row),masks,0,universe,new ArrayList<>(),b,option->{any[0]=true;prefix.add(option);if(!requireJointConsistency||consistent(prefix,links,b))visitRowProducts(rows,masks,links,row+1,prefix,b,visitor,requireJointConsistency);prefix.remove(prefix.size()-1);return true;});
        if(!any[0]){prefix.add(List.of());visitRowProducts(rows,masks,links,row+1,prefix,b,visitor,requireJointConsistency);prefix.remove(prefix.size()-1);}
    }
    private static void combine(List<List<List<Assignment>>> choices,int row,List<List<Assignment>> prefix,List<List<List<Assignment>>> result,SourceContinuitySnapshot.Budget b){b.step();if(result.size()>8)return;if(row==choices.size()){result.add(List.copyOf(prefix));return;}for(var option:choices.get(row)){prefix.add(option);combine(choices,row+1,prefix,result,b);prefix.remove(prefix.size()-1);if(result.size()>8)return;}}
    private static boolean consistent(List<List<Assignment>> rows,List<? extends DecisionEdge> links,SourceContinuitySnapshot.Budget b){Map<Integer,SourceContinuitySnapshot.SourceBandRef> previous=new HashMap<>();for(var row:rows){b.step();for(var assignment:row)for(int rank:assignment.components){b.step();var before=previous.put(rank,assignment.ref);if(before!=null&&links.stream().noneMatch(e->e.from().equals(before)&&e.to().equals(assignment.ref)&&(e.status()==FactStatus.SUPPORTED||e.status()==FactStatus.MODEL_MISSING)))return false;}}return true;}
}
