package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.AlignmentTileSourcePlan;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;

class RefinementPipelineTest {
    @Test void shapeOnlyIntervalResourceRefusalKeepsTheOrdinaryCompositionAndMarksItPartial() {
        var parent = moveParentWithInteriorCutAndTwoRidges();
        var ticket = ticket(parent, TrackerMode.CORRIDOR_AWARE);
        var budget = RefinementPipeline.OperationBudget.production(TraceBudgets.defaults());
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var work = new GeometryWorkContext(0,owner.limitBytes(),budget.finalDeadlineNanos(),CancellationProbe.NONE,owner);
            var result = new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),
                    new RefinementPipeline.Adapters(sources(parent),RefinementPipeline.productionRunner(),owner),
                    budget,CancellationProbe.NONE,CancellationProbe.NONE,work,ignored -> {});
            var whole = result.attempts().stream().filter(a -> a.kind()==RefinementPipeline.AttemptKind.WHOLE)
                    .findFirst().orElseThrow().run().orElseThrow();
            assertEquals(Optional.of(ParentTraceReference.Unavailable.FROZEN_INTERIOR),whole.unavailable());
            assertEquals(0,whole.nativeCalls());
            assertFalse(result.attempts().stream().anyMatch(a -> a.kind()==RefinementPipeline.AttemptKind.FROZEN));
            var locals = result.attempts().stream().filter(a -> a.kind()==RefinementPipeline.AttemptKind.INTERVAL).toList();
            assertEquals(List.of(new OccurrenceRange(0,2),new OccurrenceRange(2,4)),
                    locals.stream().map(RefinementPipeline.Attempt::range).toList());
            for (var local : locals) {
                var finalized = local.run().orElseThrow().finalized().orElseThrow();
                assertFalse(finalized.inference().alternativesTruncated());
                assertTrue(finalized.routes().stream()
                        .anyMatch(route -> route.quality().disposition()!=FinalGeometryEvaluator.Disposition.HARD_BLOCKED));
            }
            var first = locals.get(0).run().orElseThrow().finalized().orElseThrow();
            assertTrue(first.routes().stream().anyMatch(route -> RefinementPipeline.isShapeOnly(route.quality())),
                    () -> first.routes().stream().map(route -> route.quality().findings()).toList().toString());
            assertTrue(work.observedLimitRefusal(),"The optional placement must attempt admission");
            assertEquals(Outcome.PARTIAL,result.outcome());
            assertTrue(result.truncated());

            var stored = result.candidates().get(0);
            assertEquals(5,stored.assessed().candidate().points().size());
            assertEquals(parent.occurrencePosition(2),stored.assessed().candidate().points().get(2));
            assertEquals(2,stored.sourceSpans().size());
            assertTrue(stored.sourceSpans().stream().allMatch(span -> span.nativeProvenance().orElseThrow().moveFit().isEmpty()));
            var accepted = new ModernSingleWayEditPlanAdapter().adaptRefinement(parent,stored.assessed(),
                    parent.root().evidence(),ticket,Optional.empty());
            assertEquals(5,accepted.finalPreviewWays().get(accepted.selectedWayKey()).size());
        }
        assertEquals(0,ledger.currentBytes());
    }

    private static ParentTraceReference moveParentWithInteriorCutAndTwoRidges() {
        var base = RefinementParentFixtures.authority(AlignmentMode.MOVE_EXISTING_NODES);
        var e = base.evidence();
        var frame = e.coordinateFrame();
        var field = e.fields().get("native");
        int width = field.width(), height = field.height();
        var scalar = new double[width * height];
        var valid = new boolean[scalar.length];
        Arrays.fill(valid, true);
        for (int y=0; y<height; y++) for (int x=0; x<width; x++) {
            double fraction = Math.max(0, Math.min(1,(x-20)/60.));
            double bend = 50 + 5.8*Math.pow(Math.sin(Math.PI*fraction),4);
            scalar[y*width+x] = .02 + Math.max(.98*Math.exp(-.5*Math.pow((y-50)/1.16,2)),
                    .93*Math.exp(-.5*Math.pow((y-bend)/1.25,2)));
        }
        var evidence = new EvidenceSnapshot("interval-move-ridges",frame,e.transform(),e.resolution(),
                e.decisionRegion(),e.evidenceRegion(),Map.of("native",
                    new ScalarEvidenceField(width,height,scalar,valid,field.lineage())),e.sourceIdentity());
        var before = base.network();
        var r = base.request();
        var way = (DetachedWay) before.primitives().get(r.selectedWayKey());
        var cut = way.nodeKeys().get(2);
        var closure = before.closure();
        var nodes = new LinkedHashMap<>(before.primitives());
        var offCentre = way.nodeKeys().get(1);
        nodes.put(offCentre,new DetachedNode(offCentre,frame.toGeographic(new MetricPoint(35,49.15)),Map.of(),false,false));
        var fixed = new HashSet<>(closure.protectedExistingNodeKeys());
        fixed.add(cut);
        var editable = new HashSet<>(closure.editableExistingKeys());
        editable.remove(cut);
        var movable = new HashSet<>(closure.movableExistingNodeKeys());
        movable.remove(cut);
        var intervalClosure = new ClosureDescriptor(closure.scope(),closure.queryVersion(),nodes.keySet(),editable,movable,
                fixed,Set.of(),closure.editableWayOccurrences(),List.of(),closure.collisionEnvelope(),closure.editRegion(),false,true,true,true);
        var network = new NetworkSnapshot("interval-move-source",SnapshotRole.CAPTURED_BEFORE,before.datasetIdentity(),
                before.sourceGeneration(),intervalClosure,nodes,before.incomingReferrerWatches());
        var points = way.nodeKeys().stream().map(k -> frame.toMetric(((DetachedNode) nodes.get(k)).coordinate())).toList();
        var profiles = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic.ProbabilisticProfileFactory()
                .profileChainage(points,r.configuredSampleStepMeters());
        var request = new TraceRequest(way.key(),r.selectedRange(),r.engine(),r.geometryMode(),r.permissions(),r.budgets(),
                evidence.snapshotId(),evidence.canonicalHash(),network.snapshotId(),network.canonicalHash(),r.settingsHash(),
                r.parameterHash(),r.samplerId(),r.configuredSampleStepMeters(),profiles,evidence.resolution());
        var root = new RefinementRootAuthority(network,request,evidence,base.effectiveConfig(),base.projectionCode(),base.sourceIdentity());
        var arcs = List.of(new ParentArc(0,0,0),new ParentArc(1,1,0),new ParentArc(2,2,0),new ParentArc(3,3,0),new ParentArc(4,3,1));
        return new ParentTraceReference(root,new StageId(UUID.randomUUID()),new CandidateId("protected-cut"),"protected-cut",
                "blue","protected-cut",points,arcs);
    }

    @Test void shapeRetryRequiresACompletedMoveRouteWithOnlyTheShapeHardFinding() {
        var parent = ParentBackedComposerTest.parent(AlignmentMode.MOVE_EXISTING_NODES);
        var candidate = new ParentBackedComposer().compose("shape-only", parent, List.of());
        var source = new RefinementSourcePlanner.SourceRequest("blue", "blue", false, "");
        var shape = FinalGeometryEvaluator.FindingCode.PRECISE_SHAPE_REQUIRED;
        var lowConfidence = FinalGeometryEvaluator.FindingCode.INSUFFICIENT_DIRECT_SUPPORT;
        var review = new FinalGeometryEvaluator.Finding(lowConfidence, FinalGeometryEvaluator.Severity.REVIEW, 0, 1, 0);
        var onlyShape = new FinalGeometryEvaluator.Finding(shape, FinalGeometryEvaluator.Severity.HARD_BLOCK, 0, 1, 0);

        var move = new OperationTicket(new SessionId(UUID.randomUUID()), 1, new StageId(UUID.randomUUID()),
                new CandidateId("parent"), TrackerMode.CORRIDOR_AWARE, AlignmentMode.MOVE_EXISTING_NODES);
        var precise = new OperationTicket(move.session(), 2, move.parent(), move.choice(),
                move.engine(), AlignmentMode.PRECISE_SHAPE);
        var refused = assessed(candidate, List.of(review, onlyShape), FinalGeometryEvaluator.Disposition.HARD_BLOCKED);
        var sibling = assessed(candidate, List.of(review), FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED);
        var retained = new RefinementPipeline.Retained(sibling, List.of(source));
        var complete = shapeResult(Outcome.COMPLETE, source, List.of(refused, sibling), List.of(retained),
                Optional.of(TraceWorkUsage.none()));
        var actual = RefinementPipeline.shapeRefusal(move, complete).orElseThrow();
        assertEquals(shape, actual.reason());
        assertEquals(candidate.id(), actual.candidateId());
        assertEquals(source, actual.source());
        assertEquals(List.of(retained), complete.candidates());
        assertTrue(RefinementPipeline.shapeRefusal(precise, complete).isEmpty());

        // An independently assessed route remains a factual option even if a later sibling hits the budget.
        var partial = shapeResult(Outcome.RESOURCE_LIMIT, source, List.of(refused), List.of(),
                Optional.of(TraceWorkUsage.none()));
        assertTrue(RefinementPipeline.shapeRefusal(move, partial).isPresent());
        for (var outcome : List.of(Outcome.CANCELLED, Outcome.STALE, Outcome.FAILED)) {
            assertTrue(RefinementPipeline.shapeRefusal(move,
                    shapeResult(outcome, source, List.of(refused), List.of(), Optional.of(TraceWorkUsage.none()))).isEmpty(), outcome.name());
        }
        assertTrue(RefinementPipeline.shapeRefusal(move,
                shapeResult(Outcome.RESOURCE_LIMIT, source, List.of(refused), List.of(), Optional.empty())).isEmpty());

        for (var extra : List.of(FinalGeometryEvaluator.FindingCode.PROTECTED_ASSIGNMENT_MISMATCH,
                FinalGeometryEvaluator.FindingCode.PREJUNCTION_CROSSING,
                FinalGeometryEvaluator.FindingCode.CONTEXT_PROOF_UNAVAILABLE,
                FinalGeometryEvaluator.FindingCode.OPTIMIZER_FAILURE)) {
            var unrelated = new FinalGeometryEvaluator.Finding(extra, FinalGeometryEvaluator.Severity.HARD_BLOCK, 0, 1, 0);
            for (var findings : List.of(List.of(unrelated), List.of(onlyShape, unrelated))) {
                var mixed = assessed(candidate, findings, FinalGeometryEvaluator.Disposition.HARD_BLOCKED);
                assertTrue(RefinementPipeline.shapeRefusal(move, shapeResult(Outcome.NO_USABLE_RESULT, source,
                        List.of(mixed), List.of(), Optional.of(TraceWorkUsage.none()))).isEmpty(), extra.name());
            }
        }
        assertTrue(RefinementPipeline.shapeRefusal(move,
                shapeResult(Outcome.PARTIAL, source, List.of(sibling), List.of(retained), Optional.of(TraceWorkUsage.none()))).isEmpty());
        assertTrue(RefinementPipeline.shapeRefusal(move,
                shapeResult(Outcome.RESOURCE_LIMIT, source, List.of(), List.of(), Optional.of(TraceWorkUsage.none()))).isEmpty());
    }

    private static ParentBackedComposer.Assessed assessed(ParentBackedComposer.Composed candidate,
            List<FinalGeometryEvaluator.Finding> findings, FinalGeometryEvaluator.Disposition disposition) {
        var quality = new FinalGeometryEvaluator.Result(candidate.id(), disposition, findings, 10, 10, 0, 0, 0);
        return new ParentBackedComposer.Assessed(candidate, quality, List.of());
    }

    private static RefinementPipeline.Result shapeResult(Outcome outcome, RefinementSourcePlanner.SourceRequest source,
            List<ParentBackedComposer.Assessed> assessed, List<RefinementPipeline.Retained> retained, Optional<TraceWorkUsage> work) {
        return new RefinementPipeline.Result(outcome, retained, List.of(), work, false, List.of(), Optional.empty(),
                List.of(new RefinementPipeline.SourceOutcome(source, assessed, List.of())));
    }

    @Test void scalarPreparationDoesNotReserveUncreatedAssembledCandidates() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);
        var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var ledger=new AttemptMemoryLedger(4L*1024*1024);
        var entered=new java.util.concurrent.atomic.AtomicBoolean();
        try(var owner=ledger.rootOwner()) {
            var source=new RefinementPipeline.Sources(){
                public void requireCurrent(){}
                public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest request,CancellationProbe probe){
                    entered.set(true);
                    assertEquals(1_048_576L,ledger.currentBytes(),"Only pipeline metadata is live during scalar preparation");
                    throw new RefinementPipeline.SourceUnavailable();
                }
            };
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),
                    new RefinementPipeline.Adapters(source,(t,p,e,b,c,o)->{throw new AssertionError("No source");},owner),
                    RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertTrue(entered.get());
            assertEquals(Outcome.NO_USABLE_RESULT,result.outcome());
            assertTrue(result.candidates().isEmpty());
        }
        assertEquals(0,ledger.currentBytes());
    }

    @Test void completedNativeRetentionDoesNotRequireBlanketSixtyFourMiB() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var ledger=new AttemptMemoryLedger(32L*1024*1024);
        try(var owner=ledger.rootOwner();var observed=PipelineAdmissionObserver.openForTesting(value->{})) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources(parent),RefinementPipeline.productionRunner(),owner),
                RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            var receipt=observed.latest(ticket);
            assertTrue(receipt.isEmpty()||receipt.orElseThrow().gate()!=PipelineAdmissionObserver.Gate.NATIVE_RETENTION,
                ()->receipt.toString());
            assertTrue(result.attempts().stream().flatMap(a->a.run().stream()).anyMatch(run->run.outcome()==Outcome.COMPLETE&&run.actualWorkAvailability().isPresent()));
            assertTrue(result.actualWork().orElseThrow().transitions()>0);
            assertTrue(owner.currentBytes()>0,"Completed native/result owners remain accounted");
        }
        assertEquals(0,ledger.currentBytes());
    }
    @Test void cancellationFromSourceCheckpointRemainsCancellationRatherThanStale() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var source=new RefinementPipeline.Sources(){
            public void requireCurrent(){throw new java.util.concurrent.CancellationException();}
            public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest request,CancellationProbe probe){throw new AssertionError("Cancelled source must not acquire evidence");}
        };
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,false),new RefinementPipeline.Adapters(source,
                (t,p,e,b,c,o)->{throw new AssertionError("Cancelled source must not enter native inference");},owner),
                RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertEquals(Outcome.CANCELLED,result.outcome());assertTrue(result.candidates().isEmpty());
            assertTrue(result.attempts().stream().allMatch(a->a.kind()==RefinementPipeline.AttemptKind.UNATTEMPTED&&a.nativeCallAvailability().orElse(-1)==0));
            assertEquals(0,owner.currentBytes());
        }
    }
    @Test void assessmentWorkspaceStartsAfterNativeAndRefusesBeforeComposition() throws Exception {
        var root=RefinementRepairContractTest.largeRoot();
        var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
        var ticket=ticket(parent,TrackerMode.CORRIDOR_AWARE);var sourcePlan=plan(ticket,parent,true);
        var vertexMethod=RefinementPipeline.class.getDeclaredMethod("maximumAssembledVertices",ParentTraceReference.class,int.class);vertexMethod.setAccessible(true);
        long vertices=(long)vertexMethod.invoke(null,parent,new RefinementIntervalPlanner().plan(parent).size());
        var scratchMethod=RefinementPipeline.class.getDeclaredMethod("assessmentScratchBytes",ParentTraceReference.class,EvidenceSnapshot.class,long.class);scratchMethod.setAccessible(true);
        long scratch=(long)scratchMethod.invoke(null,parent,root.evidence(),vertices);
        long retention=1_048_576L;
        long candidateRetention=vertices*2048L;
        var afterNative=new AtomicLong(retention);var assessments=new java.util.concurrent.atomic.AtomicInteger();
        var production=RefinementPipeline.productionRunner();
        RefinementPipeline.Result baseline;
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            RefinementPipeline.NativeRunner observed=(t,p,e,b,c,o)->{
                assertEquals(afterNative.get(),owner.currentBytes(),"Assessment workspace must not overlap native entry");
                var run=production.run(t,p,e,b,c,o);afterNative.set(owner.currentBytes());return run;
            };
            CancellationProbe probe=()->{
                if(StackWalker.getInstance().walk(frames->frames.anyMatch(f->f.getClassName().equals(RefinementPipeline.class.getName())&&f.getMethodName().equals("assess")))) {
                    assertEquals(afterNative.get()+candidateRetention+scratch,owner.currentBytes(),"One candidate and its assessment workspace are admitted before composition");assessments.incrementAndGet();
                }
                return false;
            };
            baseline=new RefinementPipeline().run(ticket,parent,sourcePlan,new RefinementPipeline.Adapters(sources(parent),observed,owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),probe);
            assertNotEquals(Outcome.RESOURCE_LIMIT,baseline.outcome());assertTrue(assessments.get()>0);assertTrue(baseline.actualWork().orElseThrow().transitions()>0);
        }
        long separatedCap=afterNative.get()+candidateRetention+scratch;
        for(boolean oneByteShort:new boolean[]{false,true}) {
            var ledger=new AttemptMemoryLedger(separatedCap-(oneByteShort?1:0));var enteredAssessment=new java.util.concurrent.atomic.AtomicBoolean();
            try(var owner=ledger.rootOwner();var admissions=PipelineAdmissionObserver.openForTesting(value->{})) {
                CancellationProbe probe=()->{
                    if(StackWalker.getInstance().walk(frames->frames.anyMatch(f->f.getClassName().equals(RefinementPipeline.class.getName())&&f.getMethodName().equals("assess"))))enteredAssessment.set(true);
                    return false;
                };
                // Both baseline and exact-fit control retain the same real native working
                // owner: this test isolates assessment admission, not post-frame settlement.
                var result=new RefinementPipeline().run(ticket,parent,sourcePlan,new RefinementPipeline.Adapters(sources(parent),production::run,owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),probe);
                assertEquals(baseline.actualWork(),result.actualWork(),"Completed native receipt survives assessment admission refusal");
                if(oneByteShort) {
                    assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());assertFalse(enteredAssessment.get());
                    var refusal=admissions.latest(ticket).orElseThrow();assertEquals(PipelineAdmissionObserver.Gate.ASSESSMENT_SCRATCH,refusal.gate());
                    assertEquals(scratch,refusal.requestedBytes().orElseThrow());assertEquals(afterNative.get()+candidateRetention,refusal.currentBytes().orElseThrow());
                } else {assertEquals(baseline.outcome(),result.outcome());assertTrue(enteredAssessment.get());assertEquals(baseline.candidates().size(),result.candidates().size());}
            }
            assertEquals(0,ledger.currentBytes());
        }
    }
    @Test void finalCompositionRetainsFrozenInteriorWhileWholeParentInferenceRemainsBlocked() {
        var parent=RefinementIntervalPlannerTest.capturedTopologyParent(List.of(new OccurrenceRange(0,18)),Set.of(),Set.of());
        assertThrows(ParentTraceReference.UnavailableException.class,parent::requireRefinementGeometryAuthority);
        assertThrows(ParentTraceReference.UnavailableException.class,()->parent.request(TrackerMode.PROBABILISTIC,parent.root().evidence(),parent.root().request().budgets(),1));
        var composer=new ParentBackedComposer();
        var composed=composer.compose("frozen-safe-composition",parent,List.of(ParentBackedComposerTest.choice(parent,new OccurrenceRange(0,4),50.2)));
        var assessed=composer.assess(parent,composed,parent.root().evidence(),"native",CancellationProbe.NONE);
        assertNotEquals(FinalGeometryEvaluator.Disposition.HARD_BLOCKED,assessed.quality().disposition(),assessed.quality().findings().toString());
        var adapter=new ModernSingleWayEditPlanAdapter();
        var plan=assertDoesNotThrow(()->adapter.adaptRefinement(parent,assessed,parent.root().evidence()));
        var way=(DetachedWay)plan.before().primitives().get(plan.selectedWayKey());
        for(var range:parent.root().frozenGeometryProof().orElseThrow().ranges())for(int i=range.firstIndex();i<=range.lastIndex();i++) {
            var key=way.nodeKeys().get(i);assertEquals(plan.before().primitives().get(key),plan.after().primitives().get(key));
        }
        // Keep frozen endpoints exact and change only its interior. Even a forged passing
        // quality record must not let that curve or its occurrence assignments reach a plan.
        var points=new ArrayList<>(composed.points());int changed=5;
        var old=points.get(changed);points.set(changed,new MetricPoint(old.xMeters(),old.yMeters()+1));
        var assignments=new LinkedHashMap<>(composed.assignments());assignments.put(composed.pointIds().get(changed),points.get(changed));
        var corrupt=new ParentBackedComposer.Composed(composed.id(),points,composed.pointIds(),assignments,composed.correspondence(),composed.spans());
        var forged=new ParentBackedComposer.Assessed(corrupt,assessed.quality(),List.of());
        assertThrows(IllegalArgumentException.class,()->adapter.adaptRefinement(parent,forged,parent.root().evidence()));
    }
    @Test void resourceRefusalForAnExtraAssessmentKeepsTheAlreadyAssessedCandidate() throws Exception {
        var parent=straightScene(ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE));
        var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var vertexMethod=RefinementPipeline.class.getDeclaredMethod("maximumAssembledVertices",ParentTraceReference.class,int.class);
        vertexMethod.setAccessible(true);
        long vertices=(long)vertexMethod.invoke(null,parent,new RefinementIntervalPlanner().plan(parent).size());
        var scratchMethod=RefinementPipeline.class.getDeclaredMethod("assessmentScratchBytes",ParentTraceReference.class,EvidenceSnapshot.class,long.class);
        scratchMethod.setAccessible(true);
        long scratch=(long)scratchMethod.invoke(null,parent,parent.root().evidence(),vertices);
        var ledger=AttemptMemoryLedger.production();
        try(var owner=ledger.rootOwner();var admissions=PipelineAdmissionObserver.openForTesting(event->{})) {
            var production=RefinementPipeline.productionRunner();
            RefinementPipeline.NativeRunner runner=(t,p,e,b,c,o)->{
                var run=production.run(t,p,e,b,c,o);
                var nativeRun=run.nativeRun().orElseThrow();
                var route=run.finalized().orElseThrow().routes().get(0);
                // Add one controlled sibling to the same factual geometry and native work.
                // Only its independent assessment admission is under test.
                var raw=route.rawHypothesis();
                var siblingRaw=new TraceHypothesis("test-sibling","test-sibling",raw.points(),raw.support(),
                        raw.objective(),OptionalDouble.empty(),raw.diagnostics());
                var finalRoute=route.hypothesis();
                var siblingFinal=new TraceHypothesis(siblingRaw.id(),siblingRaw.branchSignature(),finalRoute.points(),
                        finalRoute.support(),finalRoute.objective(),OptionalDouble.empty(),finalRoute.diagnostics());
                var q=route.quality();
                var quality=new FinalGeometryEvaluator.Result(siblingFinal.id(),q.disposition(),q.findings(),
                        q.totalLengthMeters(),q.directlySupportedLengthMeters(),q.worstUnsupportedSpanMeters(),
                        q.meanImageCenterCost(),q.bendPreservingRoughness());
                var sibling=new ModernTracePipeline.Route(siblingRaw,siblingFinal,route.pointIds(),route.assignments(),
                        route.sourceOwnership(),quality,route.cleanupStatus(),route.geometryChanged());
                var evidence=nativeRun.result();
                var hypotheses=new TraceHypothesisSet(evidence.engine(),List.of(raw,siblingRaw),evidence.status(),
                        evidence.alternativesTruncated(),evidence.evaluatedStates(),evidence.evaluatedTransitions(),evidence.explanation());
                var work=nativeRun.usage();
                var issued=new TraceEngineRun(hypotheses,new TraceWorkUsage(work.pairVisits(),work.transitions(),
                        Math.max(2,work.rawAlternatives()),2),nativeRun.peakAdditionalRetainedBytes());
                o.reserve(AttemptMemoryLedger.MAX_BYTES-o.currentBytes()-scratch-vertices*2048L);
                return new RefinementEngineAdapter.Run(run.reference(),run.request(),run.execution(),Optional.of(issued),
                        Optional.of(new ModernTracePipeline.Result(hypotheses,List.of(route,sibling))),run.nativePointReferenceChainages(),
                        Map.of(finalRoute.id(),run.finalCorrespondence().get(finalRoute.id()),siblingFinal.id(),
                                run.finalCorrespondence().get(finalRoute.id())),run.nativeCalls(),run.unavailable(),run.outcome());
            };
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),
                    new RefinementPipeline.Adapters(sources(parent),runner,owner),
                    RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());
            assertEquals(PipelineAdmissionObserver.Gate.ASSESSMENT_SCRATCH,admissions.latest(ticket).orElseThrow().gate());
            assertEquals(1,result.sourceOutcomes().get(0).assessments().size());
            assertEquals(1,result.candidates().size(),"A later optional reservation cannot erase the completed primary");
            assertEquals(result.sourceOutcomes().get(0).assessments().get(0),result.candidates().get(0).assessed());
        }
        assertEquals(0,ledger.currentBytes());
    }
    @ParameterizedTest @ValueSource(strings={"waterway","highway"})
    void exactRefinementPlanPreservesTheEstablishedCrossingClassification(String crossingTag) {
        var root=RefinementParentFixtures.authority(AlignmentMode.MOVE_EXISTING_NODES,false,false,false,crossingTag);
        var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
        var composer=new ParentBackedComposer();
        var composed=composer.compose("crossing",parent,List.of(ParentBackedComposerTest.choice(parent,new OccurrenceRange(1,3),54)));
        var assessed=composer.assess(parent,composed,root.evidence(),"native",CancellationProbe.NONE);
        var adapter=new ModernSingleWayEditPlanAdapter();
        var review="independent-context-contact-review-required";
        assertTrue(assessed.topologyFindings().contains(review),assessed.topologyFindings().toString());
        var plan=adapter.adaptRefinement(parent,assessed,root.evidence());
        assertEquals(ValidationReport.Disposition.REVIEW_REQUIRED,plan.validation().disposition());
        assertTrue(plan.validation().findingCodes().contains(review));
        var receivingWay=PrimitiveKey.existing(PrimitiveKey.Type.WAY,100);
        assertEquals(plan.before().primitives().get(receivingWay),plan.after().primitives().get(receivingWay));
        var blocked=new ParentBackedComposer.Assessed(composed,assessed.quality(),List.of(review,"final-topology:CROSSING"));
        assertThrows(IllegalArgumentException.class,()->adapter.adaptRefinement(parent,blocked,root.evidence()));
    }
    @Test void selectedSourcePreparationDeadlineStopsBeforeTheOnlyNativeEntry() {
        var parent=ParentBackedComposerTest.copyParent();var ticket=ticket(parent,TrackerMode.PROBABILISTIC);var plan=plan(ticket,parent,true);
        var clock=new AtomicLong();var budget=new RefinementPipeline.OperationBudget(parent.root().request().budgets(),clock::get,1000,200);
        var entries=new java.util.concurrent.atomic.AtomicInteger();
        var sources=new RefinementPipeline.Sources(){
            public void requireCurrent(){}
            public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest source,CancellationProbe cancellation){
                clock.set(1001);cancellation.checkpoint();
                throw new AssertionError("Expired final probe must stop evidence preparation");
            }
        };
        try(var scope=PipelineAdmissionObserver.openForTesting(value->{});var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan,new RefinementPipeline.Adapters(sources,RefinementPipeline.productionRunner(t->entries.incrementAndGet()),owner),budget,CancellationProbe.NONE);
            assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());assertEquals(0,entries.get());
            var failed=result.attempts().stream().filter(a->a.source().equals(plan.requests().get(0))).findFirst().orElseThrow();
            assertEquals(RefinementPipeline.AttemptKind.UNAVAILABLE,failed.kind());assertEquals("source-preparation-resource-limit",failed.reason());assertEquals(0,failed.nativeCallAvailability().orElseThrow());
            assertEquals(PipelineAdmissionObserver.Gate.FINAL_DEADLINE,scope.latest(ticket).orElseThrow().gate());
            assertTrue(result.candidates().isEmpty());assertEquals(TraceWorkUsage.none(),result.actualWork().orElseThrow());
            var receipt=RefinementOperationReceipt.capture(ticket,parent,result);assertEquals(result.actualWork(),receipt.actualWork());assertEquals(Outcome.RESOURCE_LIMIT,receipt.outcome());
        }
    }
    static OperationTicket ticket(ParentTraceReference parent,TrackerMode engine) {
        return new OperationTicket(new SessionId(UUID.randomUUID()),1,parent.parentStage(),parent.parentChoice(),engine,parent.root().request().geometryMode());
    }
    static RefinementSourcePlanner.Plan plan(OperationTicket ticket,ParentTraceReference parent,boolean managed) {
        var c=parent.root().effectiveConfig().heatmap();var ordinary=AlignmentTileSourcePlan.from(c);
        var settings=new RefinementSourcePlanner.Settings(managed,c.activity(),ordinary.selectedColor(),
            ordinary.requiredZooms().stream().mapToInt(Integer::intValue).max().orElseThrow(),ordinary.requiredZooms().stream().mapToInt(Integer::intValue).min().orElseThrow(),
            new ManagedTileGeneration(Math.max(0,c.cacheBuster())),c.intensitySamplingMode()==null?IntensitySamplingMode.COLOR_MAPPING:c.intensitySamplingMode(),List.of(),c.aggregateAllColorSchemes());
        return RefinementSourcePlanner.plan(ticket,settings,parent);
    }
    static RefinementPipeline.Sources sources(ParentTraceReference parent) {
        return new RefinementPipeline.Sources() {
            public void requireCurrent() { }
            public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest request,CancellationProbe cancellation) {cancellation.checkpoint();return parent.root().evidence();}
        };
    }
    static RefinementEngineAdapter.Run refusal(ParentTraceReference parent,Outcome outcome,int nativeCalls) {
        return new RefinementEngineAdapter.Run(parent,null,Optional.empty(),Optional.empty(),Optional.empty(),Map.of(),Map.of(),nativeCalls,
            Optional.empty(),outcome);
    }
    @Test void actualAAndBInBothModesKeepNativeRefusalsInspectableAndNeverRetryAnIdenticalWholeRange() {
        for(var engine:List.of(TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC))for(var mode:AlignmentMode.values()) {
            var parent=ParentBackedComposerTest.parent(mode);var ticket=ticket(parent,engine);
            try(var owner=AttemptMemoryLedger.production().rootOwner()) {
                var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),
                    new RefinementPipeline.Adapters(sources(parent),RefinementPipeline.productionRunner(),owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
                assertNotEquals(Outcome.FAILED,result.outcome(),engine+"/"+mode+" must preserve inspectable assessed native results");
                assertTrue(result.actualWork().orElseThrow().transitions()>0);
                assertEquals(1,result.attempts().stream().filter(a->a.run().isPresent()).count());
                assertTrue(result.attempts().stream().filter(a->a.run().isPresent()).allMatch(a->a.kind()==RefinementPipeline.AttemptKind.WHOLE));
                var nativeRun=result.attempts().stream().flatMap(a->a.run().stream()).findFirst().orElseThrow();
                assertSame(parent.root().network(),nativeRun.reference().root().network());assertEquals(mode,nativeRun.request().geometryMode());
                var route=nativeRun.finalized().orElseThrow().routes().get(0);
                if(route.quality().disposition()==FinalGeometryEvaluator.Disposition.HARD_BLOCKED) {
                    if(engine==TrackerMode.CORRIDOR_AWARE && mode==AlignmentMode.MOVE_EXISTING_NODES) {
                        assertTrue(RefinementPipeline.isShapeOnly(route.quality()));
                        var fitted=result.candidates().stream().filter(value->value.sourceSpans().stream()
                                .anyMatch(span->span.span().nativeId().equals(route.hypothesis().id())
                                    &&span.nativeProvenance().flatMap(ModernTracePipeline.FinalProvenance::moveFit).isPresent()))
                                .findFirst().orElseThrow();
                        assertEquals(route.pointIds(),fitted.assessed().candidate().pointIds());
                        assertNotEquals(route.hypothesis().points(),fitted.assessed().candidate().points());
                        assertFalse(fitted.assessed().quality().has(FinalGeometryEvaluator.FindingCode.PRECISE_SHAPE_REQUIRED));
                    } else {
                        assertTrue(result.candidates().isEmpty());assertFalse(result.rejected().isEmpty());
                        for(var finding:route.quality().findings())assertTrue(result.rejected().get(0).quality().has(finding.code()),"native refusal reason lost: "+finding.code());
                    }
                } else {
                    assertFalse(result.candidates().isEmpty());
                    assertEquals(parent.frozenAnchors().get(0),result.candidates().get(0).assessed().candidate().points().get(0));
                }
            }
        }
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.EnumSource(value=Outcome.class,names={"NO_USABLE_RESULT","RESOURCE_LIMIT"})
    void localFailureRetainsSelectedParentAndDoesNotDiscardSuccessfulNativeIntervals(Outcome localFailure) {
        var parent=RefinementIntervalPlannerTest.capturedTopologyParent(List.of(new OccurrenceRange(0,18)),Set.of(),Set.of());
        var ticket=ticket(parent,TrackerMode.PROBABILISTIC);var ranges=new ArrayList<OccurrenceRange>();
        var nativeBytes=new AtomicLong(1_048_576L);
        var real=RefinementPipeline.productionRunner();
        RefinementPipeline.NativeRunner runner=(t,p,e,b,c,o)-> {
            assertEquals(nativeBytes.get(),o.currentBytes(),"WHOLE and INTERVAL native entries never hold assessment scratch");
            ranges.add(p.originalRange());
            if(p.originalRange().firstIndex()==8)return refusal(p,localFailure,0);
            var run=real.run(t,p,e,b,c,o);nativeBytes.set(o.currentBytes());return run;
        };
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources(parent),runner,owner),
                RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertFalse(result.candidates().isEmpty(),()->"outcome="+result.outcome()+" attempts="+result.attempts().stream().map(a->a.range()+":"+a.reason()).toList()+" rejections="+result.rejected().stream().map(a->a.quality().findings()).toList());var candidate=result.candidates().get(0).assessed().candidate();
            assertTrue(candidate.points().contains(parent.occurrencePosition(9)),"failed middle interval must retain selected A geometry");
            assertTrue(candidate.spans().stream().anyMatch(s->!s.parentRetained()));
            assertEquals(parent.originalRange(),ranges.get(0));assertTrue(ranges.contains(new OccurrenceRange(0,4)));
            assertTrue(ranges.contains(new OccurrenceRange(8,10)),"the local failure must really be attempted");
            assertTrue(ranges.contains(new OccurrenceRange(14,18)),"later native success must survive the failed interval");
            var whole=result.attempts().stream().filter(a->a.kind()==RefinementPipeline.AttemptKind.WHOLE).findFirst().orElseThrow().run().orElseThrow();
            assertEquals(0,whole.nativeCalls());assertTrue(whole.nativeRun().isEmpty());
        }
    }
    @Test void nativeResourceRefusalStopsAllRemainingSourcesAndIntervals() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.CORRIDOR_AWARE);
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources(parent),RefinementPipeline.productionRunner(),owner),
                RefinementPipeline.OperationBudget.production(new TraceBudgets(96,1,1,1,1)),CancellationProbe.NONE);
            assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());assertTrue(result.candidates().isEmpty());
            assertEquals(1,result.attempts().stream().filter(a->a.run().isPresent()).count());
            assertTrue(result.attempts().stream().anyMatch(a->a.kind()==RefinementPipeline.AttemptKind.UNATTEMPTED));
            assertTrue(result.actualWork().isPresent());
        }
    }
    @Test void inferenceDeadlineRetainsCompletedIntervalsWithinFinalizationReserve() {
        var parent=RefinementIntervalPlannerTest.capturedTopologyParent(List.of(new OccurrenceRange(0,18)),Set.of(),Set.of());
        var ticket=ticket(parent,TrackerMode.PROBABILISTIC);var clock=new AtomicLong();
        var budget=new RefinementPipeline.OperationBudget(TraceBudgets.defaults(),clock::get,1000,200);
        var real=RefinementPipeline.productionRunner();var calls=new ArrayList<OccurrenceRange>();
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(
                    sources(parent),(t,p,e,b,c,o)->{
                        calls.add(p.originalRange());
                        if(p.originalRange().firstIndex()==8) {
                            clock.set(800);
                            return refusal(p,Outcome.CANCELLED,0);
                        }
                        return real.run(t,p,e,b,c,o);
                    },owner),budget,CancellationProbe.NONE);
            assertTrue(calls.contains(new OccurrenceRange(8,10)));
            assertFalse(calls.contains(new OccurrenceRange(14,18)));
            assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());
            assertTrue(result.actualWork().orElseThrow().transitions()>0);
            assertFalse(result.candidates().isEmpty(),"Finalization reserve must still assemble the completed interval");
            var assembled=result.candidates().get(0).assessed().candidate();
            assertTrue(assembled.points().contains(parent.occurrencePosition(9)));
            assertTrue(assembled.points().contains(parent.occurrencePosition(16)));
        }
    }
    @Test void unknownNativeWorkAndControlledCancellationAbortAllSuccess() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        for(boolean unknown:List.of(false,true))try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources(parent),
                (t,p,e,b,c,o)->{if(!unknown)throw new CancellationException();return refusal(p,Outcome.FAILED,1);},owner),
                RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertTrue(result.candidates().isEmpty());assertEquals(unknown?Outcome.FAILED:Outcome.CANCELLED,result.outcome());
            if(unknown)assertTrue(result.actualWork().isEmpty());
        }
    }
    @Test void elapsedDeadlineAndInsufficientReservedMemoryRefuseBeforeAnyInference() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var clock=new AtomicLong();var budget=new RefinementPipeline.OperationBudget(TraceBudgets.defaults(),clock::get,100,20);clock.set(81);
        for(boolean deadline:List.of(true,false))try(var owner=new AttemptMemoryLedger(deadline?AttemptMemoryLedger.MAX_BYTES:1024).rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources(parent),
                (t,p,e,b,c,o)->{fail("native entry was not reserved");return null;},owner),deadline?budget:RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());assertTrue(result.candidates().isEmpty());
            assertEquals(TraceWorkUsage.none(),result.actualWork().orElseThrow());
        }
    }
    @Test void admissionObserverAttributesActualAssembledReservationWithoutInventingCurrentEvidence() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        try(var scope=PipelineAdmissionObserver.openForTesting(value->{});var owner=new AttemptMemoryLedger(1024).rootOwner()) {
            var result=admissionRefusal(parent,ticket,owner,sources(parent),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()));
            assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());
            var observed=scope.latest(ticket).orElseThrow();
            assertEquals(PipelineAdmissionObserver.Gate.ASSEMBLED_RETENTION,observed.gate());
            assertEquals(0,observed.currentBytes().orElseThrow());assertEquals(1024,observed.limitBytes().orElseThrow());
            assertTrue(observed.requestedBytes().orElseThrow()>1024);
            assertEquals(parent.points().size(),observed.parentPoints());assertEquals(parent.originalRange().size(),observed.selectedOccurrences());
            assertEquals(parent.root().request().configuredSampleStepMeters(),observed.rootConfiguredStepMeters());
            assertEquals(parent.root().request().profileChainage().cumulativeGroundMeters().size(),observed.rootProfileRows());
            assertEquals(parent.root().evidence().resampling().outputWidth(),observed.rootRasterWidth());
            assertTrue(observed.rowBound().orElseThrow()>0);assertTrue(observed.assembledVertexBound().orElseThrow()>observed.rowBound().orElseThrow());
            assertTrue(observed.currentEvidence().isEmpty());assertTrue(observed.elapsedNanos().isEmpty());
            assertTrue(result.attempts().stream().allMatch(a->a.kind()==RefinementPipeline.AttemptKind.UNATTEMPTED));
        }
    }
    @Test void admissionObserverDistinguishesScalarPreparationFromAssessmentScratch() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var events=new java.util.concurrent.atomic.AtomicInteger();
        for(boolean scalar:List.of(true,false))try(var scope=PipelineAdmissionObserver.openForTesting(value->events.incrementAndGet());
                var owner=new AttemptMemoryLedger(32L*1024*1024).rootOwner()) {
            var source=new RefinementPipeline.Sources(){
                public void requireCurrent() { }
                public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest source,CancellationProbe cancel){
                    if(scalar)owner.reserve(AttemptMemoryLedger.MAX_BYTES);return parent.root().evidence();
                }
            };
            events.set(0);var budget=RefinementPipeline.OperationBudget.production(TraceBudgets.defaults());
            var result=scalar?admissionRefusal(parent,ticket,owner,source,budget):new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),
                new RefinementPipeline.Adapters(source,RefinementPipeline.productionRunner()::run,owner),budget,CancellationProbe.NONE);
            assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());var observed=scope.latest(ticket).orElseThrow();assertEquals(1,events.get(),"One original admission refusal emits exactly one event");
            assertEquals(scalar?PipelineAdmissionObserver.Gate.SCALAR_PREPARATION:PipelineAdmissionObserver.Gate.ASSESSMENT_SCRATCH,observed.gate());
            assertTrue(observed.currentBytes().orElseThrow()>0);assertEquals(32L*1024*1024,observed.limitBytes().orElseThrow());
            assertTrue(observed.requestedBytes().orElseThrow()>observed.limitBytes().orElseThrow()-observed.currentBytes().orElseThrow());
            assertEquals(!scalar,observed.currentEvidence().isPresent());
            if(!scalar)assertEquals(parent.root().evidence().resampling().outputWidth(),observed.currentEvidence().orElseThrow().outputWidth());
            if(scalar)assertTrue(result.attempts().stream().allMatch(a->a.nativeCallAvailability().orElse(-1)==0));
            else {
                assertTrue(result.attempts().stream().anyMatch(a->a.nativeCallAvailability().orElse(-1)==1));
                assertTrue(result.actualWork().orElseThrow().transitions()>0,"Assessment admission failure retains completed actual native work");
            }
        }
    }
    @Test void sourcePreparationObserverPreservesOriginalNumericLedgerRefusalThroughWorkflowStyleWrapper() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var raw=new java.util.concurrent.atomic.AtomicReference<AttemptMemoryLedger.ResourceLimitException>();var events=new java.util.concurrent.atomic.AtomicInteger();
        try(var scope=PipelineAdmissionObserver.openForTesting(value->events.incrementAndGet());var owner=new AttemptMemoryLedger(32L*1024*1024).rootOwner()) {
            var source=new RefinementPipeline.Sources(){
                public void requireCurrent(){}
                public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest request,CancellationProbe cancel){
                    try{owner.reserve(AttemptMemoryLedger.MAX_BYTES);throw new AssertionError("Ledger must refuse this allocation");}
                    catch(AttemptMemoryLedger.ResourceLimitException limited){raw.set(limited);throw new RefinementPipeline.SourcePreparationFailure(Outcome.RESOURCE_LIMIT,limited);}
                }
            };
            var result=admissionRefusal(parent,ticket,owner,source,RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()));
            assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());assertNotNull(raw.get());var observed=scope.latest(ticket).orElseThrow();assertEquals(1,events.get());
            assertEquals(PipelineAdmissionObserver.Gate.SCALAR_PREPARATION,observed.gate());assertEquals(raw.get().requestedBytes(),observed.requestedBytes().orElseThrow());assertEquals(raw.get().currentBytes(),observed.currentBytes().orElseThrow());assertEquals(raw.get().limitBytes(),observed.limitBytes().orElseThrow());
            assertTrue(observed.currentEvidence().isEmpty());assertEquals("source-preparation-resource-limit",result.attempts().get(0).reason());assertTrue(result.attempts().stream().allMatch(a->a.nativeCallAvailability().orElse(-1)==0));
        }
    }
    @Test void admissionObserverUsesActualInjectedDeadlineElapsedAndPreservesUnknownMemory() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        for(long elapsed:List.of(81L,101L))try(var scope=PipelineAdmissionObserver.openForTesting(value->{});var owner=AttemptMemoryLedger.production().rootOwner()) {
            var clock=new AtomicLong();var budget=new RefinementPipeline.OperationBudget(TraceBudgets.defaults(),clock::get,100,20);clock.set(elapsed);
            var result=admissionRefusal(parent,ticket,owner,sources(parent),budget);assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());
            var observed=scope.latest(ticket).orElseThrow();
            assertEquals(elapsed==81?PipelineAdmissionObserver.Gate.INFERENCE_DEADLINE:PipelineAdmissionObserver.Gate.FINAL_DEADLINE,observed.gate());
            assertEquals(elapsed,observed.elapsedNanos().orElseThrow());assertEquals(elapsed==81?80:100,observed.deadlineNanos().orElseThrow());
            assertTrue(observed.requestedBytes().isEmpty());assertTrue(observed.currentBytes().isEmpty());assertTrue(observed.limitBytes().isEmpty());
        }
    }
    @Test void admissionObserverKeepsFirstDeadlineWhenFinalProbeAlsoExpires() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var reads=new java.util.concurrent.atomic.AtomicInteger();long[] times={0,0,81,101};
        var budget=new RefinementPipeline.OperationBudget(TraceBudgets.defaults(),()->times[reads.getAndIncrement()],100,20);
        try(var scope=PipelineAdmissionObserver.openForTesting(value->{});var owner=AttemptMemoryLedger.production().rootOwner()) {
            assertEquals(Outcome.RESOURCE_LIMIT,admissionRefusal(parent,ticket,owner,sources(parent),budget).outcome());
            var observed=scope.latest(ticket).orElseThrow();
            assertEquals(PipelineAdmissionObserver.Gate.INFERENCE_DEADLINE,observed.gate());
            assertEquals(81,observed.elapsedNanos().orElseThrow());assertEquals(80,observed.deadlineNanos().orElseThrow());
            assertEquals(4,reads.get(),"diagnostics must not read the clock again");
        }
    }
    @Test void admissionObserverScopeCloseCannotEraseNewerRegistrationOrExposeForeignTicket() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var old=PipelineAdmissionObserver.openForTesting(value->{fail("obsolete observer invoked");});
        try(var current=PipelineAdmissionObserver.openForTesting(value->{});var owner=new AttemptMemoryLedger(1024).rootOwner()) {
            old.close();admissionRefusal(parent,ticket,owner,sources(parent),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()));
            assertTrue(current.latest(ticket).isPresent());assertTrue(old.latest(ticket).isEmpty());
            assertTrue(current.latest(ticket(parent,TrackerMode.PROBABILISTIC)).isEmpty());
        }finally{old.close();}
        try(var owner=new AttemptMemoryLedger(1024).rootOwner()) {
            assertEquals(Outcome.RESOURCE_LIMIT,admissionRefusal(parent,ticket,owner,sources(parent),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults())).outcome());
        }
    }
    @Test void admissionObserverFailureCannotChangeResourceOutcomeOrInventNativeWork() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        try(var scope=PipelineAdmissionObserver.openForTesting(value->{throw new AssertionError("observer failure");});var owner=new AttemptMemoryLedger(1024).rootOwner()) {
            var result=admissionRefusal(parent,ticket,owner,sources(parent),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()));
            assertEquals(Outcome.RESOURCE_LIMIT,result.outcome());assertTrue(scope.latest(ticket).isPresent());
            assertEquals(TraceWorkUsage.none(),result.actualWork().orElseThrow());assertTrue(result.candidates().isEmpty());
        }
    }
    private static RefinementPipeline.Result admissionRefusal(ParentTraceReference parent,OperationTicket ticket,
            AttemptMemoryLedger.Owner owner,RefinementPipeline.Sources sources,RefinementPipeline.OperationBudget budget) {
        return new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources,
            (t,p,e,b,c,o)->{fail("no native entry is admitted");return null;},owner),budget,CancellationProbe.NONE);
    }
    @Test void inspectableReviewPreservesItsActualReasonAndNeverStartsFallback() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var production=RefinementPipeline.productionRunner();
        RefinementPipeline.NativeRunner reviewed=(t,p,e,b,c,o)-> {
            var run=production.run(t,p,e,b,c,o);var finalized=run.finalized().orElseThrow();var routes=new ArrayList<ModernTracePipeline.Route>();
            for(var route:finalized.routes()) {
                var q=route.quality();var finding=new FinalGeometryEvaluator.Finding(FinalGeometryEvaluator.FindingCode.SEARCH_TRUNCATED,FinalGeometryEvaluator.Severity.REVIEW,0,route.pointIds().size()-1,0);
                q=new FinalGeometryEvaluator.Result(q.id(),FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED,List.of(finding),q.totalLengthMeters(),q.directlySupportedLengthMeters(),q.worstUnsupportedSpanMeters(),q.meanImageCenterCost(),q.bendPreservingRoughness());
                routes.add(new ModernTracePipeline.Route(route.rawHypothesis(),route.hypothesis(),route.pointIds(),route.assignments(),route.sourceOwnership(),q,route.cleanupStatus(),route.geometryChanged(),route.lineage()));
            }
            return new RefinementEngineAdapter.Run(run.reference(),run.request(),run.execution(),run.nativeRun(),Optional.of(new ModernTracePipeline.Result(finalized.inference(),routes)),run.nativePointReferenceChainages(),run.finalCorrespondence(),run.nativeCalls(),run.unavailable(),run.outcome());
        };
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources(parent),reviewed,owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertFalse(result.candidates().isEmpty());var quality=result.candidates().get(0).assessed().quality();
            assertEquals(FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED,quality.disposition());assertTrue(quality.has(FinalGeometryEvaluator.FindingCode.SEARCH_TRUNCATED));
            assertEquals(1,result.attempts().stream().filter(a->a.run().isPresent()).count());
        }
    }
    @Test void currentSourceInvalidationAfterACompletedNativeCallAbortsEveryCandidateWithoutDiscardingKnownWork() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);var current=new boolean[]{true};
        var sources=new RefinementPipeline.Sources() {
            public void requireCurrent(){if(!current[0])throw new IllegalStateException("synthetic stale generation");}
            public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest s,CancellationProbe c){return parent.root().evidence();}
        };
        var real=RefinementPipeline.productionRunner();
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources,(t,p,e,b,c,o)->{var run=real.run(t,p,e,b,c,o);current[0]=false;return run;},owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertEquals(Outcome.STALE,result.outcome());assertTrue(result.candidates().isEmpty());assertTrue(result.actualWork().orElseThrow().transitions()>0);
            assertEquals(1,result.attempts().stream().filter(a->a.run().isPresent()).count());
        }
    }
    @Test void selectedDetectorConsumesOneActualBudgetAndKeepsItsProvenance() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var sourcePlan=plan(ticket,parent,true);
        var issued=new ArrayList<TraceBudgets>();var real=RefinementPipeline.productionRunner();
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,sourcePlan,new RefinementPipeline.Adapters(sources(parent),(t,p,e,b,c,o)->{issued.add(b);return real.run(t,p,e,b,c,o);},owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            var runs=result.attempts().stream().flatMap(a->a.run().stream()).toList();assertEquals(1,runs.size());
            var sum=TraceWorkUsage.none();for(int i=0;i<runs.size();i++) {
                assertEquals(TraceBudgets.defaults().maximumTransitions()-sum.transitions(),issued.get(i).maximumTransitions());
                assertEquals(TraceBudgets.defaults().maximumPairVisits()-sum.pairVisits(),issued.get(i).maximumPairVisits());
                sum=sum.plus(runs.get(i).actualWork());
            }
            assertEquals(sum,result.actualWork().orElseThrow());assertFalse(result.candidates().isEmpty());
            assertEquals(sourcePlan.requests(),result.candidates().get(0).sources());assertTrue(result.candidates().size()<=32);
            assertEquals(1,result.sourceOutcomes().stream().filter(s->!s.assessments().isEmpty()).count());
        }
    }
    @Test void identicalGeometryFromSeparateDetectorSelectionsKeepsItsOwnReviewFindings() {
        var scene=straightScene(ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE));
        var real=RefinementPipeline.productionRunner();
        RefinementPipeline.NativeRunner controlled=(t,p,e,b,c,o)-> {
            var run=real.run(t,p,e,b,c,o);
            boolean review=p.selectedSource().palette().equals("blue");var finalized=run.finalized().orElseThrow();var routes=new ArrayList<ModernTracePipeline.Route>();
            for(var route:finalized.routes()) {
                var q=route.quality();var findings=review?List.of(new FinalGeometryEvaluator.Finding(FinalGeometryEvaluator.FindingCode.SEARCH_TRUNCATED,
                    FinalGeometryEvaluator.Severity.REVIEW,0,route.pointIds().size()-1,0)):List.<FinalGeometryEvaluator.Finding>of();
                q=new FinalGeometryEvaluator.Result(q.id(),review?FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED:FinalGeometryEvaluator.Disposition.APPLICABLE,
                    findings,q.totalLengthMeters(),q.directlySupportedLengthMeters(),q.worstUnsupportedSpanMeters(),q.meanImageCenterCost(),q.bendPreservingRoughness());
                routes.add(new ModernTracePipeline.Route(route.rawHypothesis(),route.hypothesis(),route.pointIds(),route.assignments(),route.sourceOwnership(),q,route.cleanupStatus(),route.geometryChanged(),route.lineage()));
            }
            return new RefinementEngineAdapter.Run(run.reference(),run.request(),run.execution(),run.nativeRun(),Optional.of(new ModernTracePipeline.Result(finalized.inference(),routes)),run.nativePointReferenceChainages(),run.finalCorrespondence(),run.nativeCalls(),run.unavailable(),run.outcome());
        };
        var variants=new ArrayList<RefinementPipeline.Retained>();
        for(String palette:List.of("blue","hot"))try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var parent=selectedPalette(scene,palette);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources(parent),controlled,owner),
                    RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertEquals(1,result.sourceOutcomes().size());
            variants.add(result.candidates().get(0));
            for(var retained:result.candidates()) {
                assertEquals(List.of(parent.selectedSource()),retained.sources());
                assertTrue(result.sourceOutcomes().get(0).assessments().stream().anyMatch(own->own.quality().equals(retained.assessed().quality())));
            }
            var attempt=result.attempts().get(0);
            assertEquals(1,result.attempts().size());assertEquals(RefinementPipeline.AttemptKind.WHOLE,attempt.kind());
            var work=attempt.run().orElseThrow().actualWork();
            assertEquals(work,result.actualWork().orElseThrow());
            assertTrue(work.rawAlternatives()<=32);assertTrue(work.distinctAlternatives()<=8);assertTrue(result.candidates().size()<=32);
        }
        assertEquals(variants.get(0).assessed().candidate().points(),variants.get(1).assessed().candidate().points());
        assertEquals(FinalGeometryEvaluator.Disposition.REVIEW_REQUIRED,variants.get(0).assessed().quality().disposition());
        assertTrue(variants.get(0).assessed().quality().has(FinalGeometryEvaluator.FindingCode.SEARCH_TRUNCATED));
        assertFalse(variants.get(1).assessed().quality().has(FinalGeometryEvaluator.FindingCode.SEARCH_TRUNCATED));
    }
    @Test void sourceCaptureFromAnotherOperationIsRefusedBeforeAnyInference() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);var actualPlan=plan(ticket,parent,false);
        var other=plan(ticket(parent,TrackerMode.PROBABILISTIC),parent,false);
        var wrong=new RefinementPipeline.Sources() {
            public void requireCurrent(){ }
            public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest s,CancellationProbe c){return parent.root().evidence();}
            public Optional<RefinementSourcePlanner.Plan> binding(){return Optional.of(other);}
        };
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            assertThrows(IllegalArgumentException.class,()->new RefinementPipeline().run(ticket,parent,actualPlan,new RefinementPipeline.Adapters(wrong,
                (t,p,e,b,c,o)->{fail("wrong source operation reached inference");return null;},owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE));
        }
    }
    @Test void representableStraightMoveUsesActualAAndBWithoutFallback() {
        for(var engine:List.of(TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC)) {
            var parent=straightScene(ParentBackedComposerTest.parent(AlignmentMode.MOVE_EXISTING_NODES));var ticket=ticket(parent,engine);
            try(var owner=AttemptMemoryLedger.production().rootOwner()) {
                var liveWork=new GeometryWorkContext(0,AttemptMemoryLedger.MAX_BYTES,Long.MAX_VALUE,CancellationProbe.NONE,owner);
                var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),
                        new RefinementPipeline.Adapters(sources(parent),RefinementPipeline.productionRunner(),owner),
                        RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE,
                        CancellationProbe.NONE,liveWork,completed->{
                            assertTrue(liveWork.observedMaxProposalNodeDisplacementMeters().orElseThrow()>0,engine.toString());
                            assertFalse(liveWork.observedProposalNodeDisplacementRefusal());
                            assertEquals(0,liveWork.visits(),"Observing assessment must not debit auxiliary work");
                        });
                assertFalse(result.candidates().isEmpty(),"representable Move "+engine+" outcome="+result.outcome());
                assertEquals(1,result.attempts().stream().filter(a->a.run().isPresent()).count());
                var finalGeometry=result.candidates().get(0).assessed().candidate();assertEquals(5,finalGeometry.points().size());
                assertTrue(finalGeometry.pointIds().stream().allMatch(FinalRoutePointId.ExistingWayNodeOccurrence.class::isInstance));
                assertTrue(result.actualWork().orElseThrow().transitions()>0);
            }
        }
    }
    @Test void selectedPaletteGetsTheFullInitialBudgetAndPreservesTheSmallSceneNativeBestGeometry() {
        var parent=straightScene(ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE));var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        try(var baselineOwner=AttemptMemoryLedger.production().rootOwner();var owner=AttemptMemoryLedger.production().rootOwner()) {
            var baseline=new RefinementEngineAdapter(TrackerMode.PROBABILISTIC,"native").run(ticket,parent,parent.root().evidence(),TraceBudgets.defaults(),CancellationProbe.NONE,baselineOwner).value();
            var reference=baseline.finalized().orElseThrow().routes().get(0);
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources(parent),RefinementPipeline.productionRunner(),owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertEquals(1,result.attempts().stream().filter(a->a.run().isPresent()).count(),"optional refinement must use one selected detector");
            for(var attempt:result.attempts())if(attempt.run().isPresent()) {
                assertEquals(RefinementPipeline.AllocationPolicy.BASE_COVERAGE_ORDERED_EXTRAS_V2,attempt.allocationPolicy());
                assertEquals(TraceBudgets.defaults(),attempt.issuedBudgets().orElseThrow());
                assertEquals(attempt.issuedBudgets().orElseThrow(),attempt.run().get().request().budgets());
            }
            var first=result.sourceOutcomes().stream().filter(s->!s.assessments().isEmpty()).findFirst().orElseThrow().assessments().get(0);
            assertEquals(reference.hypothesis().points(),first.candidate().points(),"allocation must preserve the native best geometry in this public analytic scene");
            assertEquals(reference.quality().disposition(),first.quality().disposition(),"surface any changed native review status before accepting allocation");
            assertEquals(List.of(parent.selectedSource()),result.candidates().get(0).sources());
        }
    }
    @Test void unselectedStrongerPaletteCannotReplaceTheSelectedDetectorsEvidence() {
        var parent=ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
        var straight=straightScene(parent).root().evidence();
        var sources=new RefinementPipeline.Sources() {
            public void requireCurrent(){ }
            public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest s,CancellationProbe c){
                assertEquals(parent.selectedSource(),s,"Even better unselected evidence cannot replace the selected source");
                return parent.root().evidence();
            }
        };
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources,RefinementPipeline.productionRunner(),owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertFalse(result.candidates().isEmpty());
            assertEquals(List.of(parent.selectedSource()),result.candidates().get(0).sources());
        }
        var hot=selectedPalette(parent,"hot");var hotTicket=ticket(hot,TrackerMode.PROBABILISTIC);
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var result=new RefinementPipeline().run(hotTicket,hot,plan(hotTicket,hot,true),new RefinementPipeline.Adapters(new RefinementPipeline.Sources() {
                public void requireCurrent(){ }
                public EvidenceSnapshot evidence(RefinementSourcePlanner.SourceRequest s,CancellationProbe c){assertEquals(hot.selectedSource(),s);return straight;}
            },RefinementPipeline.productionRunner(),owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertFalse(result.candidates().isEmpty());
            assertEquals(List.of(hot.selectedSource()),result.candidates().get(0).sources());
        }
    }
    private static ParentTraceReference selectedPalette(ParentTraceReference parent,String palette) {
        return new ParentTraceReference(parent.root(),parent.parentStage(),parent.parentChoice(),parent.nativeCandidateId(),palette,
                parent.parentIdentity(),parent.points(),parent.correspondence());
    }
    @Test void actualAThenBPartialFailureKeepsTheSelectedAFinalGeometryAndOriginalAuthority() {
        var legacy=RefinementIntervalPlannerTest.capturedTopologyParent(List.of(new OccurrenceRange(0,18)),Set.of(),Set.of());
        var aTicket=ticket(legacy,TrackerMode.CORRIDOR_AWARE);var hash=legacy.root().network().canonicalHash();
        try(var owner=AttemptMemoryLedger.production().rootOwner()) {
            var a=new RefinementPipeline().run(aTicket,legacy,plan(aTicket,legacy,true),new RefinementPipeline.Adapters(sources(legacy),RefinementPipeline.productionRunner(),owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertFalse(a.candidates().isEmpty(),"actual A stage must produce an assessed parent");var selected=a.candidates().get(0);
            var geometry=selected.assessed().candidate();var parent=new ParentTraceReference(legacy.root(),new StageId(UUID.randomUUID()),new CandidateId("actual-selected-A"),geometry.id(),selected.sources().get(0).palette(),geometry.id(),geometry.points(),geometry.correspondence());
            var bTicket=new OperationTicket(aTicket.session(),2,parent.parentStage(),parent.parentChoice(),TrackerMode.PROBABILISTIC,AlignmentMode.PRECISE_SHAPE);
            var actual=RefinementPipeline.productionRunner();var called=new ArrayList<OccurrenceRange>();
            var b=new RefinementPipeline().run(bTicket,parent,plan(bTicket,parent,true),new RefinementPipeline.Adapters(sources(parent),(t,p,e,budget,c,o)-> {
                called.add(p.originalRange());if(p.originalRange().firstIndex()==8)return refusal(p,Outcome.NO_USABLE_RESULT,0);return actual.run(t,p,e,budget,c,o);
            },owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
            assertTrue(called.contains(new OccurrenceRange(8,10)));assertTrue(called.contains(new OccurrenceRange(14,18)));assertFalse(b.candidates().isEmpty());
            var result=b.candidates().get(0).assessed().candidate();double first=parent.occurrenceChainage(8),last=parent.occurrenceChainage(10);
            var retained=new ArrayList<MetricPoint>();double chainage=0;
            for(int i=0;i<parent.points().size();i++) {
                if(i>0)chainage+=parent.points().get(i-1).distanceTo(parent.points().get(i));
                if(chainage>first&&chainage<last)retained.add(parent.points().get(i));
            }
            assertFalse(retained.isEmpty());for(var point:retained)assertTrue(result.points().contains(point),"failed B interval must retain actual A vertices exactly");
            assertTrue(retained.stream().anyMatch(p->Math.abs(p.yMeters()-50.5)>1e-3),"A result must differ from the Legacy parent used by this fixture");
            assertSame(legacy.root().network(),parent.root().network());assertEquals(hash,parent.root().network().canonicalHash());
        }
    }
    @Test void selectedPaletteKeepsStrongCurvedAndCompetingRidgeBestGeometryAndBreadth() {
        for(boolean competing:List.of(false,true)) {
            var parent=curvedScene(ParentBackedComposerTest.parent(AlignmentMode.PRECISE_SHAPE),competing);var ticket=ticket(parent,TrackerMode.PROBABILISTIC);
            try(var baselineOwner=AttemptMemoryLedger.production().rootOwner();var owner=AttemptMemoryLedger.production().rootOwner()) {
                var baseline=new RefinementEngineAdapter(TrackerMode.PROBABILISTIC,"native").run(ticket,parent,parent.root().evidence(),TraceBudgets.defaults(),CancellationProbe.NONE,baselineOwner).value();
                var reference=baseline.finalized().orElseThrow().routes().get(0);
                var result=new RefinementPipeline().run(ticket,parent,plan(ticket,parent,true),new RefinementPipeline.Adapters(sources(parent),RefinementPipeline.productionRunner(),owner),RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()),CancellationProbe.NONE);
                var attempts=result.attempts().stream().filter(a->a.run().isPresent()&&a.run().get().nativeCalls()>0).toList();assertEquals(1,attempts.size());
                assertEquals(TraceBudgets.defaults(),attempts.get(0).issuedBudgets().orElseThrow());
                var assessed=result.sourceOutcomes().stream().filter(s->!s.assessments().isEmpty()).findFirst().orElseThrow().assessments().get(0);
                assertEquals(reference.hypothesis().points(),assessed.candidate().points(),"unsplit best geometry changed; competing="+competing);
                assertEquals(reference.quality().disposition(),assessed.quality().disposition(),"unsplit review status changed; competing="+competing);
                for(var attempt:attempts) {
                    var run=attempt.run().orElseThrow();assertEquals(attempt.issuedBudgets().orElseThrow(),run.request().budgets());
                    if(run.nativeRun().orElseThrow().result().alternativesTruncated())assertTrue(result.truncated(),"actual native truncation must remain visible at operation level");
                }
            }
        }
    }
    static ParentTraceReference curvedScene(ParentTraceReference parent,boolean competing) {
        var old=parent.root();var original=old.evidence();var field=original.fields().get("native");int width=field.width(),height=field.height();
        var scalar=new double[width*height];var valid=new boolean[scalar.length];Arrays.fill(valid,true);
        for(int x=0;x<width;x++) {
            double center=50+3*Math.sin(Math.PI*Math.max(0,Math.min(1,(x-20.)/120.)));
            for(int y=0;y<height;y++) {
                double primary=Math.exp(-.5*Math.pow((y-center)/1.4,2));double alternative=competing?.85*Math.exp(-.5*Math.pow((y-center-4)/1.2,2)):0;
                scalar[y*width+x]=.02+.98*Math.max(primary,alternative);
            }
        }
        var e=new EvidenceSnapshot("curved-slot-scene-"+competing,original.coordinateFrame(),original.transform(),original.resolution(),original.decisionRegion(),original.evidenceRegion(),Map.of("native",new ScalarEvidenceField(width,height,scalar,valid,field.lineage())),original.sourceIdentity());
        var r=old.request();r=new TraceRequest(r.selectedWayKey(),r.selectedRange(),r.engine(),r.geometryMode(),r.permissions(),r.budgets(),e.snapshotId(),e.canonicalHash(),r.networkSnapshotId(),r.networkContentHash(),r.settingsHash(),r.parameterHash(),r.samplerId(),r.configuredSampleStepMeters(),r.profileChainage(),e.resolution(),r.corridorInput(),r.disconnectionSource());
        var root=new RefinementRootAuthority(old.network(),r,e,old.effectiveConfig(),old.projectionCode(),old.sourceIdentity());
        return new ParentTraceReference(root,parent.parentStage(),parent.parentChoice(),parent.nativeCandidateId(),parent.parentPalette(),parent.parentIdentity(),parent.points(),parent.correspondence());
    }
    static ParentTraceReference straightScene(ParentTraceReference parent) {
        var old=parent.root();var original=old.evidence();var oldField=original.fields().get("native");int width=oldField.width(),height=oldField.height();
        var scalars=new double[width*height];var valid=new boolean[scalars.length];Arrays.fill(valid,true);
        for(int y=0;y<height;y++)for(int x=0;x<width;x++)scalars[y*width+x]=.02+.98*Math.exp(-.5*Math.pow((y-50.)/1.5,2));
        var evidence=new EvidenceSnapshot("straight-scene",original.coordinateFrame(),original.transform(),original.resolution(),original.decisionRegion(),original.evidenceRegion(),
            Map.of("native",new ScalarEvidenceField(width,height,scalars,valid,oldField.lineage())),original.sourceIdentity());
        var r=old.request();r=new TraceRequest(r.selectedWayKey(),r.selectedRange(),r.engine(),r.geometryMode(),r.permissions(),r.budgets(),evidence.snapshotId(),evidence.canonicalHash(),r.networkSnapshotId(),r.networkContentHash(),r.settingsHash(),r.parameterHash(),r.samplerId(),r.configuredSampleStepMeters(),r.profileChainage(),evidence.resolution(),r.corridorInput(),r.disconnectionSource());
        var root=new RefinementRootAuthority(old.network(),r,evidence,old.effectiveConfig(),old.projectionCode(),old.sourceIdentity());
        return new ParentTraceReference(root,parent.parentStage(),parent.parentChoice(),parent.nativeCandidateId(),parent.parentPalette(),parent.parentIdentity(),parent.points(),parent.correspondence());
    }
}
