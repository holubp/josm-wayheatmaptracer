package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementModels.*;
class RefinementEngineAdapterTest {
 @Test void refinedNativeMetadataKeepsTypedSlotsAndFactualReferenceRowsWithoutInventingBasis(){
  for(var engine:List.of(TrackerMode.CORRIDOR_AWARE,TrackerMode.PROBABILISTIC)) {
   var root=RefinementParentFixtures.authority(AlignmentMode.PRECISE_SHAPE);
   var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
   try(var owner=AttemptMemoryLedger.production().rootOwner()) {
    var run=new RefinementEngineAdapter(engine,"native").run(parent,root.evidence(),TraceBudgets.defaults(),CancellationProbe.NONE,owner).value();
    for(var route:run.finalized().orElseThrow().routes()) {
     var provenance=run.finalProvenance().get(route.hypothesis().id());
     assertEquals(route.pointIds(),provenance.pointIds());assertEquals(route.hypothesis().points().size(),provenance.referenceChainages().size());
     assertTrue(provenance.nativeBasis().isEmpty(),"Refined finalization never produced a native control basis");
     assertEquals(route.quality(),provenance.quality());
     assertEquals(run.nativeRun().orElseThrow().corridorReceipt(),provenance.corridorReceipt());
     var nativeTrace=provenance.nativeTrace().orElseThrow();
     assertEquals(route.rawHypothesis().id(),nativeTrace.nativeCandidateId());
     assertEquals(route.rawHypothesis().points(),nativeTrace.points().stream().map(ModernTracePipeline.NativePoint::point).toList());
     assertEquals(run.nativePointReferenceChainages().get(route.rawHypothesis().id()),nativeTrace.points().stream().map(ModernTracePipeline.NativePoint::referenceChainage).toList());
     assertEquals(route.rawHypothesis().support(),nativeTrace.points().stream().map(ModernTracePipeline.NativePoint::ownership).toList());
     assertEquals(0,provenance.referenceChainages().get(0));
     assertEquals(parent.occurrenceChainage(parent.originalRange().lastIndex()),provenance.referenceChainages().get(provenance.referenceChainages().size()-1),1e-7);
    }
   }
  }
 }
 @Test void actualAPreciseRefinesSelectedParentAndFinalizesAgainstOriginalAuthority(){run(TrackerMode.CORRIDOR_AWARE,AlignmentMode.PRECISE_SHAPE);}
 @Test void actualAMoveRefinesSelectedParentAndAssessesExistingNodeOutput(){run(TrackerMode.CORRIDOR_AWARE,AlignmentMode.MOVE_EXISTING_NODES);}
 @Test void actualBPreciseRefinesSelectedParentAndFinalizesAgainstOriginalAuthority(){run(TrackerMode.PROBABILISTIC,AlignmentMode.PRECISE_SHAPE);}
 @Test void actualBMoveRefinesSelectedParentAndAssessesExistingNodeOutput(){run(TrackerMode.PROBABILISTIC,AlignmentMode.MOVE_EXISTING_NODES);}
 private void run(TrackerMode engine,AlignmentMode mode){
  var root=RefinementParentFixtures.authority(mode);var hash=root.network().canonicalHash();
  var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
  try(var owner=AttemptMemoryLedger.production().rootOwner()) {
   var accounted=new RefinementEngineAdapter(engine,"native").run(parent,root.evidence(),TraceBudgets.defaults(),CancellationProbe.NONE,owner);
   try(var resultOwner=accounted.owner()) {
    var run=accounted.value();assertEquals(1,run.nativeCalls());assertTrue(run.unavailable().isEmpty());
    var nativeRun=run.nativeRun().orElseThrow();assertEquals(engine,nativeRun.result().engine());assertFalse(nativeRun.result().hypotheses().isEmpty(),nativeRun.result().explanation());
    assertTrue(nativeRun.usage().transitions()>0);assertEquals(mode,run.request().geometryMode());
    assertEquals(root.request().permissions(),run.request().permissions());assertEquals(hash,run.request().networkContentHash());
    if(engine==TrackerMode.CORRIDOR_AWARE) {
     var receipt=nativeRun.corridorReceipt().orElseThrow();
     receipt.requireBinding(run.request(),root.evidence(),root.network(),nativeRun.result());
     assertEquals(CorridorTraceInput.ExecutionPolicy.R8_OWNED_MEASURED_CORE_RETAINED_ROWS_V1,
         receipt.executionPolicy());
     var sampling=receipt.sampling().orElseThrow();
     assertEquals(sampling.originalAnchorCount(),sampling.temporaryAnchorCount());
     assertEquals(sampling.sampledProfileCount(),sampling.retainedProfileCount());
     assertThrows(IllegalArgumentException.class,()->new CorridorEngineAdapter("native").traceWithUsage(
         run.request(),root.evidence(),root.network(),CancellationProbe.NONE),
         "A naked request must never acquire selected-parent authority");
    }
    var result=run.finalized().orElseThrow();assertEquals(nativeRun.result().hypotheses().size(),result.routes().size(),"No implicit smoothing sibling");
    var route=result.routes().get(0);assertTrue(route.rawHypothesis().points().stream().anyMatch(p->p.yMeters()>53.2));
    assertEquals(parent.frozenAnchors().get(0),route.hypothesis().points().get(0));
    assertEquals(parent.frozenAnchors().get(4),route.hypothesis().points().get(route.pointIds().size()-1));
    assertEquals(5,run.finalCorrespondence().get(route.hypothesis().id()).size());
    assertEquals(route.rawHypothesis().points().size(),run.nativePointReferenceChainages().get(route.hypothesis().id()).size());
    if(mode==AlignmentMode.MOVE_EXISTING_NODES){assertEquals(5,route.pointIds().size());assertEquals(List.of(0,1,2,3,4),route.pointIds().stream().map(i->((FinalRoutePointId.ExistingWayNodeOccurrence)i).originalOccurrenceIndex()).toList());assertEquals(5,route.existingAssignments().size());}
    assertEquals(hash,root.network().canonicalHash());assertSame(root.network(),parent.root().network());
   }
  }
 }

 @Test void multiNodePreciseBRemovalHasAnOriginalAuthorityEditPlan(){
  var root=RefinementParentFixtures.authority(AlignmentMode.PRECISE_SHAPE);var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
  try(var owner=AttemptMemoryLedger.production().rootOwner()) {
   var run=new RefinementEngineAdapter(TrackerMode.PROBABILISTIC,"native").run(parent,root.evidence(),TraceBudgets.defaults(),CancellationProbe.NONE,owner).value();
   var plan=new ModernSingleWayEditPlanAdapter().adaptRefined(run,root.evidence(),0);
   assertSame(root.network(),plan.before());var after=(DetachedWay)plan.after().primitives().get(root.request().selectedWayKey());
   var original=(DetachedWay)root.network().primitives().get(root.request().selectedWayKey());for(var key:original.nodeKeys().subList(1,4))assertFalse(after.nodeKeys().contains(key));
  }
 }
 @Test void cleanupEnabledRootStillRunsOnlyOneUnsmoothedAStage(){
  var root=RefinementParentFixtures.authority(AlignmentMode.PRECISE_SHAPE,true,false,false);assertFalse(root.effectiveConfig().cleanup().isDisabled());
  var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
  try(var owner=AttemptMemoryLedger.production().rootOwner()) {
   var run=new RefinementEngineAdapter(TrackerMode.CORRIDOR_AWARE,"native").run(parent,root.evidence(),TraceBudgets.defaults(),CancellationProbe.NONE,owner).value();
   assertEquals(1,run.nativeCalls());assertEquals(run.nativeRun().orElseThrow().result().hypotheses().size(),run.finalized().orElseThrow().routes().size());
   assertTrue(run.finalized().orElseThrow().routes().stream().allMatch(r->r.lineage().variant()==ModernTracePipeline.RouteVariant.BASE));
  }
 }
 @Test void genuinelyUnrepresentableMoveRetainsInspectableBlockedNativeCurve(){
  var root=RefinementParentFixtures.authority(AlignmentMode.MOVE_EXISTING_NODES,false,true,false);var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
  try(var owner=AttemptMemoryLedger.production().rootOwner()) {
   var run=new RefinementEngineAdapter(TrackerMode.CORRIDOR_AWARE,"native").run(parent,root.evidence(),TraceBudgets.defaults(),CancellationProbe.NONE,owner).value();
   var route=run.finalized().orElseThrow().routes().get(0);assertTrue(route.rawHypothesis().points().size()>2);assertEquals(2,route.pointIds().size());
   assertEquals(org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator.Disposition.HARD_BLOCKED,route.quality().disposition());
   assertTrue(route.quality().findings().stream().anyMatch(f->f.code()==org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.FinalGeometryEvaluator.FindingCode.PRECISE_SHAPE_REQUIRED));
  }
 }
 @Test void alreadyRepresentableMoveKeepsItsExactNativeFinalizationAndUsesNoPlacementWork() {
  var parent = RefinementPipelineTest.straightScene(ParentBackedComposerTest.parent(AlignmentMode.MOVE_EXISTING_NODES));
  var ticket = RefinementPipelineTest.ticket(parent, TrackerMode.CORRIDOR_AWARE);
  var budget = RefinementPipeline.OperationBudget.production(TraceBudgets.defaults());
  try (var owner = AttemptMemoryLedger.production().rootOwner()) {
   var context = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext(
       64_000_000L, owner.limitBytes(), budget.finalDeadlineNanos(), CancellationProbe.NONE, owner);
   var result = new RefinementPipeline().run(ticket, parent, RefinementPipelineTest.plan(ticket, parent, true),
       new RefinementPipeline.Adapters(RefinementPipelineTest.sources(parent), RefinementPipeline.productionRunner(), owner),
       budget, CancellationProbe.NONE, CancellationProbe.NONE, context, ignored -> { });
   assertFalse(result.candidates().isEmpty(), () -> result.rejected().toString());
   var run = result.attempts().get(0).run().orElseThrow();
   assertEquals(1, run.nativeCalls());
   assertEquals(run.actualWork(), result.actualWork().orElseThrow());
   for (var selected : result.candidates()) {
    var composition = selected.assessed().candidate();
    var route = run.finalized().orElseThrow().routes().stream()
        .filter(r -> r.hypothesis().id().equals(composition.spans().get(0).nativeId())).findFirst().orElseThrow();
    assertEquals(route.hypothesis().points(), composition.points());
    assertEquals(route.pointIds(), composition.pointIds());
    assertEquals(run.finalProvenance().get(route.hypothesis().id()),
        selected.sourceSpans().get(0).nativeProvenance().orElseThrow());
   }
   assertEquals(0, context.counters().get(
       org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext.Kind.MOVE_FIT));
  }
 }
 @Test void fittedMoveOnAPartialSelectionPreservesOutsideOccurrencesAndOriginalLineage() {
  var base = ParentBackedComposerTest.parent(AlignmentMode.MOVE_EXISTING_NODES);
  var old = base.root();
  var before = old.network();
  var request = old.request();
  var way = (DetachedWay) before.primitives().get(request.selectedWayKey());
  var earlier = PrimitiveKey.existing(PrimitiveKey.Type.NODE, 101);
  var later = PrimitiveKey.existing(PrimitiveKey.Type.NODE, 102);
  var frame = old.evidence().coordinateFrame();
  var primitives = new LinkedHashMap<>(before.primitives());
  primitives.put(earlier, new DetachedNode(earlier, frame.toGeographic(new MetricPoint(10, 50)), Map.of(), false, false));
  primitives.put(later, new DetachedNode(later, frame.toGeographic(new MetricPoint(150, 50)), Map.of(), false, false));
  var keys = new ArrayList<>(way.nodeKeys());
  keys.add(0, earlier);
  keys.add(later);
  primitives.put(way.key(), new DetachedWay(way.key(), keys, way.tags(), false, false));
  var range = new OccurrenceRange(1, 5);
  var closure = before.closure();
  var protectedKeys = new HashSet<>(closure.protectedExistingNodeKeys());
  protectedKeys.add(earlier);
  protectedKeys.add(later);
  var partialClosure = new ClosureDescriptor(closure.scope(), closure.queryVersion(), primitives.keySet(),
      closure.editableExistingKeys(), closure.movableExistingNodeKeys(), protectedKeys, Set.of(),
      Map.of(way.key(), List.of(range)), List.of(), closure.collisionEnvelope(), closure.editRegion(), false, true, true, true);
  var network = new NetworkSnapshot("partial-move", SnapshotRole.CAPTURED_BEFORE, before.datasetIdentity(),
      before.sourceGeneration(), partialClosure, primitives, V022SnapshotFixtures.closedWorldReferrerWatches(primitives));
  var partialRequest = new TraceRequest(way.key(), range, request.engine(), request.geometryMode(), request.permissions(),
      request.budgets(), request.evidenceSnapshotId(), request.evidenceContentHash(), network.snapshotId(),
      network.canonicalHash(), request.settingsHash(), request.parameterHash(), request.samplerId(),
      request.configuredSampleStepMeters(), request.profileChainage(), request.evidenceResolution());
  var root = new RefinementRootAuthority(network, partialRequest, old.evidence(), old.effectiveConfig(),
      old.projectionCode(), old.sourceIdentity());
  var arcs = base.correspondence().stream()
      .map(a -> new ParentArc(a.originalOccurrence() + 1, a.parentEdge(), a.fraction())).toList();
  var parent = new ParentTraceReference(root, base.parentStage(), base.parentChoice(), base.nativeCandidateId(),
      base.parentPalette(), base.parentIdentity(), base.points(), arcs);
  var ticket = RefinementPipelineTest.ticket(parent, TrackerMode.CORRIDOR_AWARE);
  try (var owner = AttemptMemoryLedger.production().rootOwner()) {
   var result = new RefinementPipeline().run(ticket, parent, RefinementPipelineTest.plan(ticket, parent, true),
       new RefinementPipeline.Adapters(RefinementPipelineTest.sources(parent), RefinementPipeline.productionRunner(), owner),
       RefinementPipeline.OperationBudget.production(TraceBudgets.defaults()), CancellationProbe.NONE);
   var candidate = result.candidates().stream().filter(r -> r.sourceSpans().get(0).nativeProvenance().orElseThrow()
       .moveFit().isPresent()).findFirst().orElseThrow(() -> new AssertionError(result.rejected()));
   var geometry = candidate.assessed().candidate();
   assertEquals(arcs, geometry.correspondence());
   assertEquals(List.of(1, 2, 3, 4, 5), geometry.pointIds().stream()
       .map(FinalRoutePointId.ExistingWayNodeOccurrence.class::cast)
       .map(FinalRoutePointId.ExistingWayNodeOccurrence::originalOccurrenceIndex).toList());
   assertEquals(parent.occurrencePosition(1), geometry.points().get(0));
   assertEquals(parent.occurrencePosition(5), geometry.points().get(4));
   var plan = new ModernSingleWayEditPlanAdapter().adaptRefinement(parent, candidate.assessed(),
       root.evidence(), ticket, Optional.empty());
   assertEquals(keys, ((DetachedWay) plan.after().primitives().get(way.key())).nodeKeys());
   for (var untouched : List.of(earlier, later)) {
    assertEquals(network.primitives().get(untouched), plan.after().primitives().get(untouched));
    assertFalse(plan.writePrimitiveKeys().contains(untouched));
   }
  }
 }

 @Test void nativeEntryNotificationRequiresTheActualInvocationBoundary(){
  var root=RefinementParentFixtures.authority(AlignmentMode.PRECISE_SHAPE);var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
  var entries=new java.util.concurrent.atomic.AtomicInteger();
  try(var owner=AttemptMemoryLedger.production().rootOwner()) {
   var adapter=new RefinementEngineAdapter(TrackerMode.PROBABILISTIC,"native",entries::incrementAndGet);
   var refused=adapter.run(parent,root.evidence(),TraceBudgets.defaults(),()->{throw new java.util.concurrent.CancellationException();},owner).value();
   assertEquals(0,refused.nativeCalls());assertEquals(0,entries.get());
   var actual=adapter.run(parent,root.evidence(),new TraceBudgets(root.request().budgets().maximumStatesPerProfile(),1,1,1,1),CancellationProbe.NONE,owner).value();
   assertEquals(1,actual.nativeCalls());assertEquals(1,entries.get());assertTrue(actual.nativeRun().isPresent());
  }
 }
 @Test void preCancelledOperationRecordsZeroCallsWithoutInventingNativeFailure(){
  var root=RefinementParentFixtures.authority(AlignmentMode.PRECISE_SHAPE);var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
  try(var owner=AttemptMemoryLedger.production().rootOwner()) {
   var run=new RefinementEngineAdapter(TrackerMode.PROBABILISTIC,"native").run(parent,root.evidence(),TraceBudgets.defaults(),()->{throw new java.util.concurrent.CancellationException();},owner).value();
   assertEquals(0,run.nativeCalls());assertTrue(run.nativeRun().isEmpty());assertEquals(TraceWorkUsage.none(),run.actualWork());
  }
 }
 @Test void nativeResourceReceiptIsRetainedAndNeverFinalizedAsACompleteStage(){
  var root=RefinementParentFixtures.authority(AlignmentMode.PRECISE_SHAPE);var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue"));
  try(var owner=AttemptMemoryLedger.production().rootOwner()) {
   var run=new RefinementEngineAdapter(TrackerMode.CORRIDOR_AWARE,"native").run(parent,root.evidence(),new TraceBudgets(root.request().budgets().maximumStatesPerProfile(),1,1,1,1),CancellationProbe.NONE,owner).value();
   assertEquals(1,run.nativeCalls());assertEquals(TraceHypothesisSet.Status.RESOURCE_LIMIT,run.nativeRun().orElseThrow().result().status());assertTrue(run.finalized().isEmpty());
   assertEquals(run.nativeRun().orElseThrow().usage(),run.actualWork());assertEquals(0,run.nativeRun().orElseThrow().corridorReceipt().orElseThrow().totals().solverStarts());
  }
 }

 @Test void removedPreciseCutBoundariesRemainExactAndNeverBecomeObservedEvidence(){
  var root=RefinementParentFixtures.authority(AlignmentMode.PRECISE_SHAPE);var parent=new ParentReferenceBinder().bind(root,new StageId(UUID.randomUUID()),RefinementParentFixtures.parent(root,"blue")).slice(new OccurrenceRange(1,3));
  try(var owner=AttemptMemoryLedger.production().rootOwner()) {
   var run=new RefinementEngineAdapter(TrackerMode.PROBABILISTIC,"native").run(parent,root.evidence(),TraceBudgets.defaults(),CancellationProbe.NONE,owner).value();
   var route=run.finalized().orElseThrow().routes().get(0);assertInstanceOf(FinalRoutePointId.GeneratedCandidatePoint.class,route.pointIds().get(0));
   assertEquals(run.reference().frozenAnchors().get(1),route.hypothesis().points().get(0));
   assertEquals(run.reference().frozenAnchors().get(3),route.hypothesis().points().get(route.pointIds().size()-1));
   assertEquals(ObservationOwnership.FIXED_TOPOLOGY_ONLY,route.hypothesis().support().get(0));
   assertEquals(ObservationOwnership.FIXED_TOPOLOGY_ONLY,route.hypothesis().support().get(route.pointIds().size()-1));
   assertEquals(ObservationOwnership.FIXED_TOPOLOGY_ONLY,route.sourceOwnership().get(route.pointIds().get(0)));
  }
 }
}
