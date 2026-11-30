package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing;

import java.util.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.CorridorResourceLimitException.Metric;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.CorridorResourceLimitException.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.FrozenReplayCodec;
import org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15.ScalarReplayFingerprint;

/** Small immutable A-only receipt. No tracker, domain, source field or candidate geometry is retained. */
public final class CorridorExecutionReceipt {
    public enum Phase { SAMPLING, SOURCE_CERTIFICATE, TRACKING, ADAPTING, COMPLETED }
    public enum Availability { COMPLETE, UNAVAILABLE }
    private static final int MAX_TRACK_DIAGNOSTICS=512;

    /** Exact single-component row mapping encoded with constant storage. */
    public record Mapping(int originalCount,int leftOriginalRow,int rightOriginalRow){
        public Mapping {
            if(originalCount<2||leftOriginalRow<0||rightOriginalRow>=originalCount||rightOriginalRow<=leftOriginalRow+1)
                throw new IllegalArgumentException("Invalid native correspondence mapping");
        }
        public int consumedCount(){return rightOriginalRow-leftOriginalRow-1;}
        public int workingCount(){return originalCount-consumedCount();}
        public int originalRow(int working){
            if(working<0||working>=workingCount())throw new IndexOutOfBoundsException(working);
            return working<=leftOriginalRow?working:working+consumedCount();
        }
    }
    public record TrackWork(String trackId,CorridorCenterlineOptimizer.PreparedWork preparation,
        CorridorCenterlineOptimizer.HardGeometryWork hardGeometry,String admissionStatus,long contactTests,
        long pairTests,long rayTests,long nativeChecks,long adjacentObjectiveEntries,Optional<Mapping> mapping,
        Optional<CorridorAwareTracker.GapDomainDisposition> gapDisposition){ }
    public record Totals(long originalStates,long retainedUnaryEvaluations,long bridgeUnaryEvaluations,
        long admissionContacts,long admissionPairs,long adjacentObjectiveEntries,long solverStarts,
        long attemptedTransitions,long testedTriples,long rejectedTriples,long scoredTransitions,OptionalLong gapAdmissionUnits,
        OptionalLong observedAdmissionUnits){
        public long unaryEvaluations(){return Math.addExact(retainedUnaryEvaluations,bridgeUnaryEvaluations);}
        public long pairVisits(){return Math.addExact(Math.addExact(Math.addExact(Math.addExact(admissionContacts,admissionPairs),adjacentObjectiveEntries),gapAdmissionUnits.orElse(0)),observedAdmissionUnits.orElse(0));}
    }

    /** Sealed provenance from an actual prepared optimization, never an interpreted diagnostic flag. */
    public static final class CandidateProvenance {
        private final String hypothesisId,trackId;
        private final Mapping mapping;
        private final CleanupEvidenceStatus cleanupStatus;
        private CandidateProvenance(String hypothesisId,String trackId,Mapping mapping,CleanupEvidenceStatus cleanupStatus){
            this.hypothesisId=hypothesisId;this.trackId=trackId;this.mapping=mapping;this.cleanupStatus=cleanupStatus;
        }
        public String hypothesisId(){return hypothesisId;}
        public String trackId(){return trackId;}
        public Mapping mapping(){return mapping;}
        public CleanupEvidenceStatus cleanupStatus(){return cleanupStatus;}
        public boolean cleanupUnavailable(){return mapping.consumedCount()>0&&cleanupStatus==CleanupEvidenceStatus.MISALIGNED_CANDIDATE_ROWS;}
    }

    private final String requestHash,evidenceHash,networkHash,resultHash,certificateStatus,networkSnapshotId,settingsHash;
    private final OptionalInt sourceOccurrences,fixedSourceCoordinates;
    private final Optional<String> certificateIdentity;
    private final Phase phase;
    private final Optional<DetachedScalarProfileSampler.RadiusThreeWork> sampling;
    /** Typed preflight facts only. No exception message or failed allocation is retained. */
    public record SamplingRefusal(Reason reason, Map<Metric, Long> facts) {
        public SamplingRefusal {
            Objects.requireNonNull(reason);
            facts = Map.copyOf(facts);
            var expected = EnumSet.of(Metric.ORIGINAL_ANCHORS, Metric.RASTER_WIDTH, Metric.RASTER_HEIGHT,
                Metric.LIMIT_COMPONENT_BYTES, Metric.RESERVED_SAMPLING_BYTES);
            if (reason != Reason.ARITHMETIC_OVERFLOW) expected.add(Metric.REQUESTED_SAMPLING_BYTES);
            if (reason == Reason.ATTEMPT_BYTES_CAP) {
                expected.add(Metric.CURRENT_ATTEMPT_BYTES);
                expected.add(Metric.LIMIT_ATTEMPT_BYTES);
            }
            if (!facts.keySet().equals(expected) || facts.values().stream().anyMatch(value -> value < 0)
                    || facts.get(Metric.ORIGINAL_ANCHORS) < 2 || facts.get(Metric.ORIGINAL_ANCHORS) > Integer.MAX_VALUE
                    || facts.get(Metric.RASTER_WIDTH) < 1 || facts.get(Metric.RASTER_WIDTH) > Integer.MAX_VALUE
                    || facts.get(Metric.RASTER_HEIGHT) < 1 || facts.get(Metric.RASTER_HEIGHT) > Integer.MAX_VALUE
                    || facts.get(Metric.RESERVED_SAMPLING_BYTES) != 0) {
                throw new IllegalArgumentException("Inconsistent sampler refusal facts");
            }
            long component = facts.get(Metric.LIMIT_COMPONENT_BYTES);
            long requested = facts.getOrDefault(Metric.REQUESTED_SAMPLING_BYTES, 0L);
            if (component <= 0 || component > DetachedScalarProfileSampler.MAX_ESTIMATED_BYTES) {
                throw new IllegalArgumentException("Invalid sampling component cap");
            }
            boolean consistent = switch (reason) {
                case ARITHMETIC_OVERFLOW -> true;
                case COMPONENT_BYTES_CAP -> requested > component;
                case ATTEMPT_BYTES_CAP -> {
                    long limit = facts.get(Metric.LIMIT_ATTEMPT_BYTES);
                    long current = facts.get(Metric.CURRENT_ATTEMPT_BYTES);
                    yield limit > 0 && limit <= AttemptMemoryLedger.MAX_RETRY_BYTES
                        && current <= AttemptMemoryLedger.MAX_RETRY_BYTES
                        && (limit <= AttemptMemoryLedger.MAX_BYTES || current <= limit)
                        && requested <= component && requested > limit - current;
                }
                default -> false;
            };
            if (!consistent) throw new IllegalArgumentException("Sampling refusal does not match its limit");
        }
    }
    private final Optional<SamplingRefusal> samplingRefusal;
    /** The actual tracker/optimizer guard that refused admitted work. */
    public record AdmissionRefusal(CorridorResourceLimitException.Stage stage, Reason reason, Map<Metric, Long> facts) {
        public AdmissionRefusal {
            Objects.requireNonNull(stage);
            Objects.requireNonNull(reason);
            facts = Map.copyOf(facts);
            if (stage == CorridorResourceLimitException.Stage.SAMPLING || facts.values().stream().anyMatch(value -> value < 0))
                throw new IllegalArgumentException("Invalid A admission refusal");
        }
    }
    private final Optional<AdmissionRefusal> admissionRefusal;
    private final OptionalInt discoveredTracks;
    private final Map<String,TrackWork> tracks;
    private final int visitedTracks;
    private final Map<String,CandidateProvenance> candidates;
    private final Totals totals;
    private final CorridorTraceInput.ExecutionPolicy executionPolicy;
    private final Optional<Map<String,CorridorCenterlineOptimizer.OriginalCostPolicy>> originalCostPolicies;
    private final OptionalLong originalCostPolicyMetadataBytes;
    private CorridorExecutionReceipt(String requestHash,String evidenceHash,String networkHash,String resultHash,
        String certificateStatus,Optional<String> certificateIdentity,String networkSnapshotId,String settingsHash,
        OptionalInt sourceOccurrences,OptionalInt fixedSourceCoordinates,Phase phase,
        Optional<DetachedScalarProfileSampler.RadiusThreeWork> sampling,Optional<SamplingRefusal> samplingRefusal,Optional<AdmissionRefusal> admissionRefusal,OptionalInt discoveredTracks,
        Map<String,TrackWork> tracks,int visitedTracks,Map<String,CandidateProvenance> candidates,Totals totals,CorridorTraceInput.ExecutionPolicy executionPolicy,
        Optional<Map<String,CorridorCenterlineOptimizer.OriginalCostPolicy>> originalCostPolicies,OptionalLong originalCostPolicyMetadataBytes){
        this.requestHash=requestHash;this.evidenceHash=evidenceHash;this.networkHash=networkHash;this.resultHash=resultHash;
        this.certificateStatus=certificateStatus;this.certificateIdentity=certificateIdentity;this.phase=phase;this.sampling=sampling;this.samplingRefusal=samplingRefusal;this.admissionRefusal=admissionRefusal;
        this.networkSnapshotId=networkSnapshotId;this.settingsHash=settingsHash;this.sourceOccurrences=sourceOccurrences;this.fixedSourceCoordinates=fixedSourceCoordinates;
        this.discoveredTracks=discoveredTracks;this.tracks=Map.copyOf(tracks);this.visitedTracks=visitedTracks;
        this.candidates=Map.copyOf(candidates);this.totals=totals;
        this.executionPolicy=executionPolicy;
        this.originalCostPolicies=originalCostPolicies.map(Map::copyOf);this.originalCostPolicyMetadataBytes=originalCostPolicyMetadataBytes;
    }
    public CorridorTraceInput.ExecutionPolicy executionPolicy(){return executionPolicy;}
    public Optional<Map<String,CorridorCenterlineOptimizer.OriginalCostPolicy>> originalCostPolicies(){return originalCostPolicies;}
    public OptionalLong originalCostPolicyMetadataBytes(){return originalCostPolicyMetadataBytes;}
    public String requestHash(){return requestHash;} public String evidenceHash(){return evidenceHash;}
    public String networkHash(){return networkHash;} public String resultHash(){return resultHash;}
    public String networkSnapshotId(){return networkSnapshotId;} public String settingsHash(){return settingsHash;}
    public OptionalInt sourceOccurrences(){return sourceOccurrences;} public OptionalInt fixedSourceCoordinates(){return fixedSourceCoordinates;}
    /** The compatibility run-memory seam is not connected to a factual A heap owner. */
    public Availability retainedHeapPeakAvailability(){return Availability.UNAVAILABLE;}
    public String certificateStatus(){return certificateStatus;} public Optional<String> certificateIdentity(){return certificateIdentity;}
    public Phase phase(){return phase;} public Optional<DetachedScalarProfileSampler.RadiusThreeWork> sampling(){return sampling;}
    public Optional<SamplingRefusal> samplingRefusal(){return samplingRefusal;}
    public Optional<AdmissionRefusal> admissionRefusal(){return admissionRefusal;}
    public Availability samplingAvailability(){return sampling.isPresent()?Availability.COMPLETE:Availability.UNAVAILABLE;}
    public OptionalInt discoveredTracks(){return discoveredTracks;}
    public Map<String,TrackWork> tracks(){return tracks;} public int visitedTracks(){return visitedTracks;}
    public boolean trackDiagnosticsTruncated(){return tracks.size()!=visitedTracks;}
    public Map<String,CandidateProvenance> candidates(){return candidates;} public Totals totals(){return totals;}

    /** Validates the actual frozen invocation and entire native raw result before consuming provenance. */
    public void requireBinding(TraceRequest request,EvidenceSnapshot evidence,NetworkSnapshot network,TraceHypothesisSet result){
        if(!requestHash.equals(FrozenReplayCodec.canonicalRequestHash(request))||!evidenceHash.equals(evidence.canonicalHash())
            ||!networkHash.equals(network.canonicalHash())||!resultHash.equals(ScalarReplayFingerprint.sha256(result)))
            throw new IllegalArgumentException("A execution receipt binding differs");
    }

    static Mapping mapping(CorridorWorkingSchedule schedule){
        return new Mapping(schedule.originalCount(),schedule.leftOriginalRow(),schedule.rightOriginalRow());
    }
    static Totals totals(CorridorAwareTracker tracker){
        var direct = tracker == null ? null : tracker.splitMoveWork().orElse(null);
        if (direct != null) {
            return new Totals(direct.generatedStates(), direct.unaryEvaluations(), 0, 0, 0,
                direct.adjacentEntries(), direct.solverStarts(), direct.transitions(), 0, 0,
                direct.transitions(), OptionalLong.empty(), OptionalLong.empty());
        }
        long[] sums=new long[13];boolean[] gapAvailable={false}, observedAvailable={false};
        if(tracker!=null)tracker.visitCorrespondenceWork((id,item)->{
            var p=item.preparation();var h=item.hardGeometry();var a=item.admission();
            // These are two snapshots of the SAME retained-unary quantity. Ordinary resource
            // failure may publish the hard-work snapshot before prepared-work completion.
            long[] values={p.originalStates(),Math.max(p.retainedUnaryEvaluations(),h.profileCostEvaluations()),p.bridgeUnaryEvaluations(),
                a.map(CorridorWorkingSchedule.Preparation::contactTests).orElse(0L),a.map(CorridorWorkingSchedule.Preparation::pairTests).orElse(0L),
                item.adjacentObjectiveEntries(),p.solverStarts(),h.attemptedTransitions(),h.testedTriples(),h.rejectedTriples(),h.scoredTransitions()};
            for(int i=0;i<values.length;i++)sums[i]=Math.addExact(sums[i],values[i]);
            p.gapWork().ifPresent(gap->{gapAvailable[0]=true;sums[11]=Math.addExact(sums[11],gap.admissionUnits());});
            p.observedWork().ifPresent(observed->{observedAvailable[0]=true;sums[12]=Math.addExact(sums[12],observed.admissionUnits());});
        });
        return new Totals(sums[0],sums[1],sums[2],sums[3],sums[4],sums[5],sums[6],sums[7],sums[8],sums[9],sums[10],gapAvailable[0]?OptionalLong.of(sums[11]):OptionalLong.empty(),observedAvailable[0]?OptionalLong.of(sums[12]):OptionalLong.empty());
    }
    static CorridorExecutionReceipt freeze(TraceRequest request,EvidenceSnapshot evidence,NetworkSnapshot network,
        TraceHypothesisSet result,Phase phase,Optional<DetachedScalarProfileSampler.RadiusThreeWork> sampling,
        Optional<SamplingRefusal> samplingRefusal,Optional<AdmissionRefusal> admissionRefusal,CorridorSourceProtection.Certificate certificate,CorridorAwareTracker tracker,CorridorAwareTracker.TrackingResult tracked){
        var work=new LinkedHashMap<String,TrackWork>();int[] visited={0};
        if(tracker!=null){
            tracker.visitCorrespondenceWork((id,item)->{
                visited[0]++;
                if(work.size()==MAX_TRACK_DIAGNOSTICS)return;
                var a=item.admission().orElse(null);
                work.put(id,new TrackWork(id,item.preparation(),item.hardGeometry(),a==null?"UNAVAILABLE":a.status(),
                    a==null?0:a.contactTests(),a==null?0:a.pairTests(),a==null?0:a.rayTests(),a==null?0:a.nativeChecks(),item.adjacentObjectiveEntries(),
                    a==null||!a.admitted()?Optional.empty():Optional.of(mapping(a.schedule())),item.gapDisposition()));
            });
        }
        var provenance=new LinkedHashMap<String,CandidateProvenance>();
        if(tracked!=null&&tracker!=null)for(var hypothesis:result.hypotheses()){
            var prepared=tracker.preparedOptimization(hypothesis.branchSignature()).orElse(null);
            if(prepared==null)continue;
            var candidate=tracked.candidates().stream().filter(c->c.id().equals(hypothesis.branchSignature())).findFirst().orElseThrow();
            var map=mapping(prepared.schedule());
            if(candidate.offsetsPx().size()!=map.workingCount()||hypothesis.points().size()!=map.workingCount()
                ||candidate.cleanupEvidence().status()!=CleanupEvidenceStatus.MISALIGNED_CANDIDATE_ROWS)
                throw new IllegalArgumentException("Prepared candidate lost actual mapping/cleanup provenance");
            provenance.put(hypothesis.id(),new CandidateProvenance(hypothesis.id(),candidate.id(),map,candidate.cleanupEvidence().status()));
        }
        var input=request.corridorInput().orElseThrow();
        // Direct Move retains aggregate counters only. A positive entered count and an empty row
        // map explicitly mark the omitted per-track diagnostics rather than asserting zero visits.
        int visitedTracks = tracker == null ? 0 : tracker.splitMoveVisitedTracks().orElse(visited[0]);
        var policies=tracker!=null&&input.directPositionCostPolicy()?tracker.executedCostPolicies():Map.<String,CorridorCenterlineOptimizer.OriginalCostPolicy>of();
        var available=!policies.isEmpty();
        return new CorridorExecutionReceipt(FrozenReplayCodec.canonicalRequestHash(request),evidence.canonicalHash(),network.canonicalHash(),
            ScalarReplayFingerprint.sha256(result),certificate==null?"UNAVAILABLE":certificate.status(),
            certificate==null?Optional.empty():Optional.of(certificate.identity()),network.snapshotId(),request.settingsHash(),
            certificate==null?OptionalInt.empty():OptionalInt.of(certificate.occurrences().size()),
            certificate==null?OptionalInt.empty():OptionalInt.of((int)certificate.occurrences().stream().filter(CorridorSourceProtection.Occurrence::fixedCoordinate).count()),phase,sampling,samplingRefusal,admissionRefusal,
            tracker==null?OptionalInt.empty():tracker.correspondenceDiscoveredTracks(),work,visitedTracks,provenance,totals(tracker),input.executionPolicy(),
            available?Optional.of(policies):Optional.empty(),available?OptionalLong.of(tracker.executedCostPolicyMetadataBytes()):OptionalLong.empty());
    }
}
