package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ProbabilisticPreparationRefusal;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedNode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedPrimitive;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.EvidenceSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.NetworkSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ObservationOwnership;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.PrimitiveKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ScalarEvidenceField;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesis;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesisSet;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceRequest;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBModels.Reference;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ParentTraceReference;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyBReferenceFactory;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.LocalScalarProfileExtractor;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.evidence.ImageOrientationDescriptor;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.Accounted;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.TraceEngineRun;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.TraceMemoryLimitException;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.TraceWorkUsage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.BudgetReportingTraceEngine;

/** Standalone B engine using full scalar profiles and exact finite-state longitudinal inference. */
public final class ProbabilisticTraceEngine implements BudgetReportingTraceEngine {
    /** Caller-owned capability boundary for B's experimental weak-signal semantics. */
    public enum ReliabilityPolicy { DIRECT_LONGITUDINAL_V2, BASELINE }

    /** Returns the reliability policy actually selected for a modern probabilistic engine. */
    public static ReliabilityPolicy reliabilityPolicyFor(TrackerMode mode) {
        return switch (mode) {
            case PROBABILISTIC -> ReliabilityPolicy.DIRECT_LONGITUDINAL_V2;
            case HYBRID -> ReliabilityPolicy.BASELINE; // Historical receipt metadata only; all A+B factories refuse execution.
            default -> throw new IllegalArgumentException("Mode does not execute probabilistic B");
        };
    }

    /** Declares the work policy executed by this route, independently of shared numeric defaults. */
    public static String reliabilityPolicyVersionFor(TrackerMode mode) {
        return reliabilityPolicyFor(mode) == ReliabilityPolicy.BASELINE
                ? "baseline-v1" : "direct-longitudinal-10";
    }

    /** Returns the state-lattice policy for the actual B/Hybrid engine routing. */
    public static String stateSamplingPolicyVersionFor(TrackerMode mode) {
        return reliabilityPolicyFor(mode) == ReliabilityPolicy.BASELINE
                ? ProbabilisticStateBuilder.baselineStateSamplingPolicyVersion()
                : EvidenceModelParameters.defaults().stateSamplingPolicyVersion();
    }

    private final String fieldName;
    private final EvidenceModelParameters parameters;
    private final ReliabilityPolicy reliabilityPolicy;
    private final boolean liveSourceCohorts;

    /** Creates B for one named scalar field and the normative v0 parameter set. */
    public ProbabilisticTraceEngine(String fieldName) {
        this(fieldName, EvidenceModelParameters.defaults(),
                ReliabilityPolicy.DIRECT_LONGITUDINAL_V2);
    }

    /** Creates B for one named scalar field and explicit versioned parameters. */
    public ProbabilisticTraceEngine(String fieldName, EvidenceModelParameters parameters) {
        this(fieldName, parameters, ReliabilityPolicy.DIRECT_LONGITUDINAL_V2);
    }

    /** Creates a probabilistic engine with an explicit reliability capability. */
    public ProbabilisticTraceEngine(String fieldName, EvidenceModelParameters parameters,
            ReliabilityPolicy reliabilityPolicy) {
        // Preserve the pinned descriptor/compound and historical replay callers of this constructor.
        this(fieldName, parameters, reliabilityPolicy, false);
    }

    /** Normal direct and parent-bound Refine B. Deprecated Legacy→B keeps its historical constructor. */
    public static ProbabilisticTraceEngine current(String fieldName) {
        return new ProbabilisticTraceEngine(fieldName, EvidenceModelParameters.defaults(),
            ReliabilityPolicy.DIRECT_LONGITUDINAL_V2, true);
    }

    private ProbabilisticTraceEngine(String fieldName, EvidenceModelParameters parameters,
            ReliabilityPolicy reliabilityPolicy, boolean liveSourceCohorts) {
        if (fieldName == null || fieldName.isBlank() || parameters == null
                || reliabilityPolicy == null) {
            throw new IllegalArgumentException("Probabilistic engine configuration is incomplete");
        }
        this.fieldName = fieldName;
        this.parameters = parameters;
        this.reliabilityPolicy = reliabilityPolicy;
        this.liveSourceCohorts = liveSourceCohorts;
    }

    @Override
    public TraceHypothesisSet trace(TraceRequest request, EvidenceSnapshot evidence,
            NetworkSnapshot network, CancellationProbe cancellation) {
        return traceWithUsage(request, evidence, network, cancellation).result();
    }

    @Override
    public TraceEngineRun traceWithUsage(TraceRequest request, EvidenceSnapshot evidence,
            NetworkSnapshot network, CancellationProbe cancellation) {
        AttemptMemoryLedger ledger = AttemptMemoryLedger.production();
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();
        try {
            return traceWithUsage(request, evidence, network, cancellation, owner).value();
        } finally {
            owner.close();
        }
    }

    @Override
    public Accounted<TraceEngineRun> traceWithUsage(TraceRequest request, EvidenceSnapshot evidence,
            NetworkSnapshot network, CancellationProbe cancellation,
            AttemptMemoryLedger.Owner attemptOwner) {
        return traceAccounted(request, evidence, network, null, null, cancellation, attemptOwner);
    }

    /** Runs unchanged B inference around a factual Legacy reference, with original OSM authority. */
    public TraceEngineRun traceRefinedWithUsage(Reference reference, NetworkSnapshot network,
            CancellationProbe cancellation) {
        AttemptMemoryLedger ledger = AttemptMemoryLedger.production();
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();
        try {
            return traceRefinedWithUsage(reference, network, cancellation, owner).value();
        } finally {
            owner.close();
        }
    }

    /** Retains normal B result ownership within one shared Hybrid attempt memory ledger. */
    public Accounted<TraceEngineRun> traceRefinedWithUsage(Reference reference, NetworkSnapshot network,
            CancellationProbe cancellation, AttemptMemoryLedger.Owner attemptOwner) {
        if (reference == null) { throw new IllegalArgumentException("A bound reference is required"); }
        return traceAccounted(reference.request(), reference.evidence(), network, reference, null,
                cancellation, attemptOwner);
    }

    /** Same native B inference around an explicitly validated stepwise parent in either geometry mode. */
    public Accounted<TraceEngineRun> traceRefinedWithUsage(ParentTraceReference parent, TraceRequest request,
            EvidenceSnapshot evidence, NetworkSnapshot network, CancellationProbe cancellation,
            AttemptMemoryLedger.Owner attemptOwner) {
        var scope=java.util.Objects.requireNonNull(attemptOwner).child("stepwise-b-validation");
        try(var workspace=parent.reserveBindingWorkspace(evidence,scope)) {
            var run=traceRefinedWithUsage(parent,request,evidence,network,cancellation,scope,workspace);
            return new Accounted<>(run.value(),scope);
        }catch(RuntimeException|Error failure){scope.close();throw failure;}
    }
    /** Same actual native B call, borrowing only a typed workspace owned by this operation. */
    public Accounted<TraceEngineRun> traceRefinedWithUsage(ParentTraceReference parent,TraceRequest request,
            EvidenceSnapshot evidence,NetworkSnapshot network,CancellationProbe cancellation,
            AttemptMemoryLedger.Owner attemptOwner,ParentTraceReference.BindingWorkspace workspace) {
        workspace.requireCapacity(parent,evidence,attemptOwner);
        parent.requireBinding(request,evidence,network,cancellation);
        return traceAccounted(request,evidence,network,null,parent,cancellation,attemptOwner);
    }

    private Accounted<TraceEngineRun> traceAccounted(TraceRequest request,
            EvidenceSnapshot evidence, NetworkSnapshot network,
            Reference reference, ParentTraceReference parent, CancellationProbe cancellation, AttemptMemoryLedger.Owner attemptOwner) {
        if (attemptOwner == null) {
            throw new IllegalArgumentException("Attempt memory owner is required");
        }
        AttemptMemoryLedger.Owner engineOwner = attemptOwner.child("probabilistic-engine");
        AttemptMemoryLedger.Owner candidateOwner = engineOwner.child("candidate-result");
        AttemptMemoryLedger.Owner workingOwner = engineOwner.child("probabilistic-working-set");
        EngineWork work = new EngineWork();
        try {
            TraceEngineRun result = traceInternal(request, evidence, network, cancellation,
                    reference, parent, candidateOwner, workingOwner, work);
            closeIfOpen(workingOwner, null);
            candidateOwner.transferTo(engineOwner);
            candidateOwner.close();
            return new Accounted<>(result, engineOwner);
        } catch (java.util.concurrent.CancellationException exception) {
            closeIfOpen(workingOwner, exception);
            closeIfOpen(candidateOwner, exception);
            try {
                return nativeFailure(request, TraceHypothesisSet.Status.CANCELLED,
                        "cancelled", work, engineOwner);
            } catch (ProbabilisticInference.MemoryLimit diagnosticFailure) {
                closeIfOpen(engineOwner, exception);
                exception.addSuppressed(diagnosticFailure);
                throw exception;
            }
        } catch (ProbabilisticProfileFactory.ProfileWindowUnavailableException exception) {
            closeIfOpen(workingOwner, null);
            closeIfOpen(candidateOwner, null);
            try {
                return nativeFailure(request, TraceHypothesisSet.Status.NO_ROUTE,
                        exception.getMessage(), work, engineOwner);
            } catch (RuntimeException | Error failure) {
                closeIfOpen(engineOwner, failure);
                throw failure;
            }
        } catch (ProbabilisticProfileFactory.RasterPreparationLimit exception) {
            work.preparationRefusal = new ProbabilisticPreparationRefusal(work.preparationPhase,
                exception.debit(), Optional.of(exception.work()));
            return resourceFailure(request, exception.getMessage(), "sampled profiles",
                    null, work, engineOwner, candidateOwner, workingOwner);
        } catch (SourceContinuitySnapshot.PreparationLimit exception) {
            work.preparationRefusal = new ProbabilisticPreparationRefusal(work.preparationPhase,
                exception.debit(), Optional.empty());
            return resourceFailure(request, exception.getMessage(), "source cohort preparation",
                    null, work, engineOwner, candidateOwner, workingOwner);
        } catch (ProbabilisticStateBuilder.OriginalDomainUnavailableException exception) {
            return resourceFailure(request, exception.getMessage(), "original state domain",
                    null, work, engineOwner, candidateOwner, workingOwner);
        } catch (ProbabilisticProfileFactory.ProfileBoundaryResourceLimitException exception) {
            return resourceFailure(request, exception.getMessage(), "profile boundary authority",
                    null, work, engineOwner, candidateOwner, workingOwner);
        } catch (LongitudinalModeReliability.ResourceLimitException exception) {
            return resourceFailure(request, exception.getMessage(), "sampled profiles",
                    null, work, engineOwner, candidateOwner, workingOwner);
        } catch (ProbabilisticContinuationProposals.ResourceLimitException exception) {
            return resourceFailure(request, exception.getMessage(), "continuation proposals",
                    null, work, engineOwner, candidateOwner, workingOwner);
        } catch (LocalScalarProfileExtractor.ResourceLimitException exception) {
            return resourceFailure(request, exception.getMessage(), "sampled profiles",
                    ledgerCause(exception), work, engineOwner, candidateOwner, workingOwner);
        } catch (ImageOrientationDescriptor.ResourceLimitException exception) {
            return resourceFailure(request, exception.getMessage(), "orientation descriptor",
                    ledgerCause(exception), work, engineOwner, candidateOwner, workingOwner);
        } catch (ProbabilisticInference.MemoryLimit exception) {
            return resourceFailure(request, exception.getMessage(), exception.stage(),
                    exception.limitCause(), work, engineOwner, candidateOwner, workingOwner);
        } catch (AttemptMemoryLedger.ResourceLimitException exception) {
            return resourceFailure(request, exception.getMessage(), "attempt memory",
                    exception, work, engineOwner, candidateOwner, workingOwner);
        } catch (TraceMemoryLimitException exception) {
            Throwable cause = exception.getCause();
            if (!(cause instanceof AttemptMemoryLedger.ResourceLimitException limit)) throw exception;
            work.nativePairVisits = exception.pairVisits();
            work.transitions = exception.transitions();
            return resourceFailure(request, exception.getMessage(), exception.stage(), limit,
                    work, engineOwner, candidateOwner, workingOwner);
        } catch (RuntimeException | Error exception) {
            closeIfOpen(workingOwner, exception);
            closeIfOpen(candidateOwner, exception);
            closeIfOpen(engineOwner, exception);
            throw exception;
        }
    }

    private Accounted<TraceEngineRun> resourceFailure(TraceRequest request, String explanation,
            String stage, AttemptMemoryLedger.ResourceLimitException originalLimit,
            EngineWork work, AttemptMemoryLedger.Owner engineOwner,
            AttemptMemoryLedger.Owner candidateOwner, AttemptMemoryLedger.Owner workingOwner) {
        closeIfOpen(workingOwner, null);
        closeIfOpen(candidateOwner, null);
        try {
            return nativeFailure(request, TraceHypothesisSet.Status.RESOURCE_LIMIT,
                    explanation, work, engineOwner);
        } catch (ProbabilisticInference.MemoryLimit diagnosticFailure) {
            AttemptMemoryLedger.ResourceLimitException refusal = diagnosticFailure.limitCause();
            closeIfOpen(engineOwner, diagnosticFailure);
            Throwable cause = originalLimit == null ? refusal : originalLimit;
            if (originalLimit != null) cause.addSuppressed(refusal);
            throw new TraceMemoryLimitException(stage, work.pairVisits(), work.transitions,
                    engineOwner.currentBytes(), engineOwner.peakBytes(), refusal.limitBytes(),
                    cause);
        }
    }

    private static AttemptMemoryLedger.ResourceLimitException ledgerCause(RuntimeException exception) {
        Throwable cause = exception.getCause();
        if (!(cause instanceof AttemptMemoryLedger.ResourceLimitException limit)) {
            throw exception;
        }
        return limit;
    }

    private static void closeIfOpen(AttemptMemoryLedger.Owner owner, Throwable primary) {
        if (owner.isClosed()) return;
        try {
            owner.close();
        } catch (RuntimeException | Error closeFailure) {
            if (primary != null) primary.addSuppressed(closeFailure);
            else throw closeFailure;
        }
    }

    private TraceEngineRun traceInternal(TraceRequest request, EvidenceSnapshot evidence,
        NetworkSnapshot network, CancellationProbe cancellation,
        Reference reference, ParentTraceReference parent, AttemptMemoryLedger.Owner candidateOwner,
        AttemptMemoryLedger.Owner workingOwner, EngineWork work) {
        long started = System.nanoTime();
        cancellation.checkpoint();
        validateSnapshots(request, evidence, network);
        if (request.samplerId().endsWith(LegacyBReferenceFactory.REFERENCE_SAMPLER_SUFFIX)
                && reference == null) {
            throw new IllegalArgumentException("A bound reference is required for Legacy refinement sampling");
        }
        if (reference != null) {
            new LegacyBReferenceFactory().validateReferenceAuthority(reference, network, cancellation);
        }
        if (parent != null) parent.requireBinding(request, evidence, network, cancellation);
        if (request.samplerId().endsWith(ParentTraceReference.SAMPLER_SUFFIX) && parent == null)
            throw new IllegalArgumentException("A bound stepwise reference is required");
        ScalarEvidenceField field = evidence.fields().get(fieldName);
        if (field == null) {
            workingOwner.close();
            TraceHypothesisSet unavailable = emptySet(request,
                    TraceHypothesisSet.Status.NO_ROUTE,
                    "scalar evidence field is unavailable", 0, 0, candidateOwner);
            return accountedRun(unavailable, 0, 0, candidateOwner);
        }
        AttemptMemoryLedger.Owner sourceOwner = workingOwner.child("selected-source");
        List<MetricPoint> source = parent != null ? ProbabilisticInference.allocated(sourceOwner,
                    ProbabilisticInference.listBytes(parent.points().size()), "stepwise reference points",
                    () -> new ArrayList<>(parent.points()))
                : reference == null ? selectedPolyline(request, evidence, network, sourceOwner)
                : ProbabilisticInference.allocated(sourceOwner,
                    ProbabilisticInference.listBytes(reference.section().reference().size()),
                    "refinement reference points", () -> new ArrayList<>(reference.section().reference()));
        boolean fixedEndpoints = parent != null || reference != null || request.permissions().junctionPolicy() == JunctionPolicy.FIXED;
        long profileSamplingStarted = System.nanoTime();
        var factory = new ProbabilisticProfileFactory();
        SourceBalancedB.Role wanted = null;
        if (liveSourceCohorts && reference == null && parameters.equals(EvidenceModelParameters.defaults())
                && SourceBalancedB.supports(request.budgets())) {
            if (parent != null) wanted = SourceBalancedB.Role.FIXED_PORT_SPARSE;
            else if (!fixedEndpoints) wanted = SourceBalancedB.Role.BALANCED;
        }
        SourceContinuitySnapshot.Budget preparation = wanted == null ? null
            : new SourceContinuitySnapshot.Budget(cancellation, workingOwner);
        var produced = preparation == null ? null : factory.createWithMeasuredFootprints(source, request.profileChainage(),
            request.permissions().ordinaryRadiusMeters(), fixedEndpoints, evidence, field, parameters, preparation,
            ProbabilisticStateBuilder.OriginalStatePolicy.EXPERIMENTAL_AXIS_ZERO_REQUIRED_V1);
        List<ProbabilisticProfile> profiles = produced == null ? factory.create(source,
            request.profileChainage(), request.permissions().ordinaryRadiusMeters(), fixedEndpoints,
            evidence, field, parameters, cancellation,
            reliabilityPolicy == ReliabilityPolicy.DIRECT_LONGITUDINAL_V2, workingOwner) : produced.source().profiles();
        sourceOwner.close();
        long profileSamplingNanos = System.nanoTime() - profileSamplingStarted;
        logReliability(profiles);
        if (parameters.orientationWeight() > 0.0
            && profiles.stream().anyMatch(ProbabilisticProfile::orientationResourceLimited)) {
            TraceHypothesisSet limited = emptySet(request,
                    TraceHypothesisSet.Status.RESOURCE_LIMIT,
                    "orientation descriptor resource limit", 0, 0, candidateOwner);
            workingOwner.close();
            return accountedRun(limited, 0, 0, candidateOwner);
        }
        long stateObservationStarted = System.nanoTime();
        work.preparationPhase = ProbabilisticPreparationRefusal.Phase.SOURCE_COHORT_PREPARATION;
        var cohortOwner = produced == null ? null : workingOwner.child("source-cohort-selection");
        var cohortBudget = cohortOwner == null ? null : preparation.scoped(cohortOwner);
        SourceBalancedB.Prepared prepared;
        try {
            if (produced == null) {
                prepared = null;
            } else {
                var progress = cohortBudget.own(AttemptMemoryLedger.objectBytes(24),
                    SourceCoarsenedLocalizationCostView.PreparationWork::new);
                try {
                    prepared = SourceBalancedB.prepare(produced, wanted, parameters, request.budgets(),
                        cohortBudget, progress).orElse(null);
                } finally {
                    work.stateCount = progress.originalStates;
                    work.hardPairVisits = progress.entered;
                    org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
                        "b.sourceCohort.hardPairsEntered", progress.entered);
                    org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
                        "b.sourceCohort.hardPairsAdmitted", progress.hardAdmitted);
                    org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
                        "b.sourceCohort.preparation", preparation.consumed());
                }
            }
        } catch (SourceCoarsenedObservationHistory.SelectedHistoryRefusal
                | SourceCoarsenedLocalizationCostView.NoViableGraph
                | EnsembleLocalizationFactors.UnsupportedFactorGeometry refusal) {
            workingOwner.close();
            return accountedRun(emptySet(request, TraceHypothesisSet.Status.NO_ROUTE,
                "Selected source cohort could not prove its original graph: " + refusal.getMessage(),
                work.stateCount, 0, candidateOwner),
                work.pairVisits(), 0, candidateOwner);
        }
        if (prepared == null && cohortOwner != null) cohortOwner.close();
        List<InferenceProfile> evaluated;
        long stateCount = 0;
        int minimumStates = Integer.MAX_VALUE;
        int maximumStates = 0;
        int admittedContinuationPositions = 0;
        if (prepared != null) {
            evaluated = prepared.evaluated();
            stateCount = prepared.originalStates();
            work.stateCount = stateCount;
            org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
                "b.sourceCohort.originalPairSlotsReserved", prepared.preparationPairs());
            for (var profile : evaluated) {
                minimumStates = Math.min(minimumStates, profile.cells().size());
                maximumStates = Math.max(maximumStates, profile.cells().size());
            }
        } else {
            evaluated = ProbabilisticInference.allocated(workingOwner,
                    ProbabilisticInference.listBytes(profiles.size()), "evaluated profiles",
                    () -> new ArrayList<>(profiles.size()));
            double[] continuationOffsets = reliabilityPolicy == ReliabilityPolicy.DIRECT_LONGITUDINAL_V2
                    ? ProbabilisticContinuationProposals.build(profiles, cancellation, workingOwner,
                        parameters.localization()) : null;
            ProbabilisticStateBuilder stateBuilder = new ProbabilisticStateBuilder();
            ProbabilisticObservationModel observationModel = new ProbabilisticObservationModel();
            for (ProbabilisticProfile profile : profiles) {
                cancellation.checkpoint();
                AttemptMemoryLedger.Owner evaluatedOwner = workingOwner.child(
                        "evaluated-profile-" + profile.profileIndex());
                AttemptMemoryLedger.Owner latticeOwner = evaluatedOwner.child("state-lattice");
                StateSpaceBuildResult stateResult = continuationOffsets == null
                        ? stateBuilder.build(profile, request.budgets().maximumStatesPerProfile(), latticeOwner)
                        : stateBuilder.buildWithProposal(profile, request.budgets().maximumStatesPerProfile(),
                            continuationOffsets[profile.profileIndex()], latticeOwner);
                if (stateResult.status() == StateSpaceBuildResult.Status.STATE_LIMIT) {
                    TraceHypothesisSet limited = emptySet(request,
                            TraceHypothesisSet.Status.RESOURCE_LIMIT,
                            "STATE_LIMIT at profile " + profile.profileIndex() + ": "
                                + stateResult.explanation(), stateCount, 0, candidateOwner);
                    workingOwner.close();
                    return accountedRun(limited, 0, 0, candidateOwner);
                }
                ProbabilisticStateLattice lattice = stateResult.lattice().orElseThrow();
                if ("baseline-plus-continuation-position".equals(stateResult.explanation())) {
                    admittedContinuationPositions++;
                } else if (continuationOffsets != null) {
                    continuationOffsets[profile.profileIndex()] = Double.NaN;
                }
                stateCount += lattice.cells().size();
                work.stateCount = stateCount;
                minimumStates = Math.min(minimumStates, lattice.cells().size());
                maximumStates = Math.max(maximumStates, lattice.cells().size());
                AttemptMemoryLedger.Owner baselineOwner = evaluatedOwner.child("baseline-observation");
                InferenceProfile evaluatedProfile = observationModel.evaluate(profile, lattice, parameters,
                        reliabilityPolicy == ReliabilityPolicy.DIRECT_LONGITUDINAL_V2, baselineOwner);
                baselineOwner.transferTo(evaluatedOwner);
                evaluated.add(evaluatedProfile);
            }
        }
        long stateObservationNanos = System.nanoTime() - stateObservationStarted;
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.continuationPositionsAdmitted", admittedContinuationPositions);
        long inferenceStarted = System.nanoTime();
        var solver = new ProbabilisticInference();
        ProbabilisticInferenceResult inference = prepared == null
            ? solver.solve(evaluated, parameters, request.budgets(), evidence.decisionRegion(), cancellation, workingOwner,
                ProbabilisticExecutionPolicy.Mode.EXACT_DOMINANCE_V2)
            : solver.solveSealedCosts(evaluated, parameters, prepared.nativeBudgets(), evidence.decisionRegion(),
                cancellation, cohortOwner, prepared.costs(), work);
        work.nativePairVisits = inference.evaluatedPairVisits();
        boolean conditional = prepared != null;
        work.transitions = inference.evaluatedTransitions();
        work.rawAlternatives = inference.rawPaths().size();
        long inferenceNanos = System.nanoTime() - inferenceStarted;
        boolean usableRoutes = inference.status() == ProbabilisticInferenceResult.Status.COMPLETE
                || inference.status() == ProbabilisticInferenceResult.Status.AMBIGUOUS
                || inference.status() == ProbabilisticInferenceResult.Status.REVIEW_REQUIRED;
        long materializationStarted = System.nanoTime();
        List<TraceHypothesis> hypotheses = usableRoutes
                ? accountedHypotheses(inference, profiles, evaluated, evidence,
                    candidateOwner, workingOwner, conditional) : List.of();
        long materializationNanos = System.nanoTime() - materializationStarted;
        TraceHypothesisSet.Status status = switch (inference.status()) {
            case COMPLETE -> conditional ? TraceHypothesisSet.Status.AMBIGUOUS : TraceHypothesisSet.Status.COMPLETE;
            case AMBIGUOUS, REVIEW_REQUIRED -> TraceHypothesisSet.Status.AMBIGUOUS;
            case ALL_MISSING, NO_ROUTE, NUMERIC_FAILURE -> TraceHypothesisSet.Status.NO_ROUTE;
            case RESOURCE_LIMIT -> TraceHypothesisSet.Status.RESOURCE_LIMIT;
        };
        var accounting = inference.workAccounting();
        if (conditional && accounting.isPresent()) {
            var nativeWork = accounting.orElseThrow();
            String actual = prepared.role() == SourceBalancedB.Role.BALANCED
                ? ProbabilisticExecutionPolicy.BALANCED_COHORT_VERSION : ProbabilisticExecutionPolicy.SPARSE_COHORT_VERSION;
            accounting = Optional.of(new org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceWorkAccounting(
                actual, nativeWork.forwardBackwardScores(), nativeWork.kBestScores(),
                nativeWork.logicalKBestExtensions(), nativeWork.refusedScoreAttempts()));
        }
        TraceHypothesisSet result = accountedSet(candidateOwner, workingOwner, hypotheses,
                status, inference.alternativeSearchTruncated(), stateCount,
                inference.evaluatedTransitions(), conditional && usableRoutes
                    ? "Conditional source cohort requires review" : inference.explanation(), accounting,
                Optional.ofNullable(work.preparationRefusal));
        if (preparation != null) {
            org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
                "b.sourceCohort.preparation", preparation.consumed());
        }
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.profileMs", millis(profileSamplingNanos));
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.stateObservationMs", millis(stateObservationNanos));
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.inferenceMs", millis(inferenceNanos));
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.materializeMs", millis(materializationNanos));
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.totalMs", millis(System.nanoTime() - started));
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.profiles", profiles.size());
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.states", stateCount);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.minStates", minimumStates == Integer.MAX_VALUE ? 0 : minimumStates);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.maxStates", maximumStates);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "trace.hypotheses", hypotheses.size());
        TraceEngineRun run = accountedRun(result, work.pairVisits(),
                inference.rawPaths().size(), candidateOwner);
        workingOwner.close();
        return run;
    }

    private void logReliability(List<ProbabilisticProfile> profiles) {
        int count = 0;
        double minimumAmplitude = 1.0, totalAmplitude = 0.0, maximumAmplitude = 0.0;
        double minimumCorroboration = 1.0, totalCorroboration = 0.0, maximumCorroboration = 0.0;
        double minimumPosition = 1.0, totalPosition = 0.0, maximumPosition = 0.0;
        for (ProbabilisticProfile profile : profiles) {
            for (ProbabilisticProfile.Mode mode : profile.modes()) {
                count++;
                minimumAmplitude = Math.min(minimumAmplitude, mode.scalarAmplitudeReliability());
                totalAmplitude += mode.scalarAmplitudeReliability();
                maximumAmplitude = Math.max(maximumAmplitude, mode.scalarAmplitudeReliability());
                minimumCorroboration = Math.min(minimumCorroboration, mode.branchCoherence());
                totalCorroboration += mode.branchCoherence();
                maximumCorroboration = Math.max(maximumCorroboration, mode.branchCoherence());
                minimumPosition = Math.min(minimumPosition, mode.positionalReliability());
                totalPosition += mode.positionalReliability();
                maximumPosition = Math.max(maximumPosition, mode.positionalReliability());
            }
        }
        if (count == 0) {
            org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
                "reliability.modes", 0);
            return;
        }
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.modes", count);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.amplitudeMin", minimumAmplitude);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.amplitudeMean", totalAmplitude / count);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.amplitudeMax", maximumAmplitude);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.corroborationMin", minimumCorroboration);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.corroborationMean", totalCorroboration / count);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.corroborationMax", maximumCorroboration);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.positionMin", minimumPosition);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.positionMean", totalPosition / count);
        org.openstreetmap.josm.plugins.wayheatmaptracer.util.ModernDiagnosticCounters.record(
            "reliability.positionMax", maximumPosition);
    }

    static int diagnosticEntryCount(boolean conditional) {
        // Each route has fourteen shared entries and either a historical partition or three conditional entries.
        return conditional ? 17 : 15;
    }

    private List<TraceHypothesis> accountedHypotheses(ProbabilisticInferenceResult inference,
            List<ProbabilisticProfile> sampledProfiles, List<InferenceProfile> profiles,
            EvidenceSnapshot evidence,
            AttemptMemoryLedger.Owner resultOwner, AttemptMemoryLedger.Owner workingOwner, boolean conditional) {
        int hypothesisCount = inference.distinctPaths().size();
        int diagnosticCount = diagnosticEntryCount(conditional);
        long outputBytes = ProbabilisticInference.listBytes(hypothesisCount);
        long temporaryBytes = ProbabilisticInference.listBytes(hypothesisCount) * 3L
                + mapBytes(hypothesisCount);
        for (ProbabilisticPath path : inference.distinctPaths()) {
            outputBytes = Math.addExact(outputBytes, AttemptMemoryLedger.objectBytes(88));
            outputBytes = Math.addExact(outputBytes,
                    ProbabilisticInference.listBytes(path.points().size()));
            outputBytes = Math.addExact(outputBytes, mapBytes(diagnosticCount));
            temporaryBytes = Math.addExact(temporaryBytes,
                    ProbabilisticInference.listBytes(path.points().size()));
            temporaryBytes = Math.addExact(temporaryBytes, mapBytes(diagnosticCount));
        }
        AttemptMemoryLedger.Owner temporaryOwner = workingOwner.child("hypothesis-builders");
        AttemptMemoryLedger.Reservation output = reserve(resultOwner, outputBytes,
                "engine result materialization");
        AttemptMemoryLedger.Reservation temporary = reserve(temporaryOwner, temporaryBytes,
                "engine result materialization");
        try {
            for (ProbabilisticPath path : inference.distinctPaths()) {
                resultOwner.retain(path.points());
                for (MetricPoint point : path.points()) resultOwner.retain(point);
            }
            List<TraceHypothesis> hypotheses = toHypotheses(inference, sampledProfiles,
                    profiles, evidence, conditional);
            output.adopt(hypotheses);
            return hypotheses;
        } catch (RuntimeException | Error exception) {
            output.close();
            throw exception;
        } finally {
            temporary.close();
            temporaryOwner.close();
        }
    }

    private static TraceHypothesisSet accountedSet(AttemptMemoryLedger.Owner resultOwner,
            AttemptMemoryLedger.Owner workingOwner, List<TraceHypothesis> hypotheses,
            TraceHypothesisSet.Status status, boolean alternativesTruncated, long stateCount,
            long transitions, String explanation,
            java.util.Optional<org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceWorkAccounting> accounting,
            Optional<ProbabilisticPreparationRefusal> preparationRefusal) {
        AttemptMemoryLedger.Reservation output = reserve(resultOwner,
                AttemptMemoryLedger.objectBytes(72) + (preparationRefusal.isPresent() ? 256L : 0L)
                    + (accounting.isPresent() ? executionReceiptBytes() : 0L), "engine result materialization");
        AttemptMemoryLedger.Owner validationOwner = workingOwner.child("result-validation");
        AttemptMemoryLedger.Reservation validation = reserve(validationOwner,
                mapBytes(hypotheses.size()) * 2L, "engine result materialization");
        try {
            var receipt = accounting.map(stage -> {
                var copy = new org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceWorkAccounting(
                        stage.executionPolicy(), stage.forwardBackwardScores(), stage.kBestScores(),
                        stage.logicalKBestExtensions(), stage.refusedScoreAttempts());
                return new org.openstreetmap.josm.plugins.wayheatmaptracer.model.ExecutionWorkReceipt(
                        List.of(copy), 0L);
            });
            TraceHypothesisSet result = new TraceHypothesisSet(TrackerMode.PROBABILISTIC,
                    hypotheses, status, alternativesTruncated, stateCount, transitions,
                    explanation, receipt, preparationRefusal);
            output.adopt(result);
            return result;
        } catch (RuntimeException | Error exception) {
            output.close();
            throw exception;
        } finally {
            validation.close();
            validationOwner.close();
        }
    }

    private static AttemptMemoryLedger.Reservation reserve(AttemptMemoryLedger.Owner owner,
            long bytes, String stage) {
        try {
            return owner.reserve(bytes);
        } catch (AttemptMemoryLedger.ResourceLimitException exception) {
            throw new ProbabilisticInference.MemoryLimit(stage, exception);
        }
    }

    /** Conservative inventory for copied stage, receipt, list storage and Optional. */
    private static long executionReceiptBytes() {
        return AttemptMemoryLedger.objectBytes(40)
                + AttemptMemoryLedger.objectBytes(24)
                + AttemptMemoryLedger.objectBytes(24)
                + AttemptMemoryLedger.referenceArrayBytes(1)
                + AttemptMemoryLedger.objectBytes(8);
    }

    private static long mapBytes(long entries) {
        return AttemptMemoryLedger.objectBytes(48)
                + AttemptMemoryLedger.referenceArrayBytes(hashTableCapacity(entries))
                + Math.multiplyExact(entries, AttemptMemoryLedger.objectBytes(48));
    }

    private static long hashTableCapacity(long entries) {
        long required = Math.max(16L, Math.multiplyExact(entries, 2L));
        long capacity = 16L;
        while (capacity < required) capacity = Math.multiplyExact(capacity, 2L);
        return capacity;
    }

    private List<TraceHypothesis> toHypotheses(ProbabilisticInferenceResult inference,
        List<ProbabilisticProfile> sampledProfiles, List<InferenceProfile> profiles,
        EvidenceSnapshot evidence, boolean conditional) {
        List<TraceHypothesis> result = new ArrayList<>();
        List<ProbabilisticPath> distinctPaths = inference.distinctPaths();
        List<String> exportedBranches = exportedBranchSignatures(distinctPaths);
        int index = 0;
        for (ProbabilisticPath path : distinctPaths) {
            List<ObservationOwnership> support = supportOnFinalCurve(path, sampledProfiles, profiles, evidence);
            Map<String, Double> diagnostics = new LinkedHashMap<>();
            if (conditional) {
                diagnostics.put("conditionalSourceCohort", 1.0);
                diagnostics.put("conditionalLogPartition", inference.logPartition());
                diagnostics.put("conditionalPathMass", path.conditionalPosteriorMass());
            } else {
                diagnostics.put("logPartition", inference.logPartition());
            }
            diagnostics.put("logBaseMeasure", path.logBaseMeasure());
            diagnostics.put("measuredMeters", inference.gapSummary().measuredMeters());
            diagnostics.put("absentMeters", inference.gapSummary().absentMeters());
            diagnostics.put("longestInternalGapMeters", inference.gapSummary().longestInternalGapMeters());
            diagnostics.put("temperature", parameters.temperature());
            diagnostics.put("turnWeight", parameters.turnWeight());
            diagnostics.put("orientationWeight", parameters.orientationWeight());
            var completion = inference.completion().orElseThrow();
            diagnostics.put("bTerminalCompletionPolicyV1", 1.0);
            diagnostics.put("effectiveRawAlternativeLimit", (double) completion.effectiveRawLimit());
            diagnostics.put("effectiveDistinctAlternativeLimit", (double) completion.effectiveDistinctLimit());
            diagnostics.put("completePathsAtSaturation", (double) completion.completePathsAtSaturation());
            diagnostics.put("terminalCountSaturated", completion.terminalCountSaturated() ? 1.0 : 0.0);
            diagnostics.put("rawEnumerationCapped", completion.rawEnumerationCapped() ? 1.0 : 0.0);
            diagnostics.put("requestedDiversityReached", completion.requestedDiversityReached() ? 1.0 : 0.0);
            String exportedBranch = exportedBranches.get(index);
            var posterior = conditional ? OptionalDouble.empty()
                : OptionalDouble.of(path.conditionalPosteriorMass());
            result.add(new TraceHypothesis("probabilistic-" + index++, exportedBranch,
                path.points(), support, path.energy(), posterior, diagnostics));
        }
        return List.copyOf(result);
    }

    private static List<ObservationOwnership> supportOnFinalCurve(ProbabilisticPath path,
        List<ProbabilisticProfile> sampledProfiles, List<InferenceProfile> profiles,
        EvidenceSnapshot evidence) {
        List<MetricPoint> points = path.points();
        int[] states = path.stateIndices();
        List<ObservationOwnership> result = new ArrayList<>(points.size());
        for (int index = 0; index < points.size(); index++) {
            MetricPoint point = points.get(index);
            InferenceProfile evaluated = profiles.get(index);
            ObservationOwnership profileOwnership = evaluated.ownership();
            if (!evidence.routePositionAuthorized(point)) {
                result.add(ObservationOwnership.NO_RASTER);
            } else if (profileOwnership == ObservationOwnership.CORE_CENSORED
                    || profileOwnership == ObservationOwnership.SHOULDER_CENSORED
                    || profileOwnership == ObservationOwnership.NO_RASTER
                    || profileOwnership == ObservationOwnership.NO_SIGNAL_VALID_RASTER) {
                result.add(profileOwnership);
            } else if (directlyOwnedByMeasuredMode(sampledProfiles.get(index), evaluated,
                    states[index])) {
                result.add(ObservationOwnership.DIRECT_TWO_SIDED);
            } else {
                result.add(ObservationOwnership.INFERRED_GAP);
            }
        }
        return List.copyOf(result);
    }

    static List<String> exportedBranchSignatures(List<ProbabilisticPath> paths) {
        if (paths == null) {
            throw new IllegalArgumentException("Exported alternatives are missing");
        }
        Map<String, Integer> occurrences = new LinkedHashMap<>();
        List<String> result = new ArrayList<>(paths.size());
        for (ProbabilisticPath path : paths) {
            int occurrence = occurrences.merge(path.branchSignature(), 1, Integer::sum) - 1;
            result.add(occurrence == 0 ? path.branchSignature()
                    : path.branchSignature() + "#alternative-" + occurrence);
        }
        return List.copyOf(result);
    }

    private static boolean directlyOwnedByMeasuredMode(ProbabilisticProfile sampled,
            InferenceProfile evaluated, int stateIndex) {
        LateralStateCell cell = evaluated.cells().get(stateIndex);
        double offset = cell.offsetMeters();
        double tolerance = 1e-9 * Math.max(1.0, sampled.sourcePitchMeters());
        return sampled.modes().stream().anyMatch(mode ->
                mode.id().equals(cell.branchLabel())
                    && offset + tolerance >= mode.coreMinimumMeters()
                    && offset - tolerance <= mode.coreMaximumMeters());
    }

    private static List<MetricPoint> selectedPolyline(TraceRequest request,
        EvidenceSnapshot evidence, NetworkSnapshot network, AttemptMemoryLedger.Owner owner) {
        DetachedPrimitive primitive = network.primitives().get(request.selectedWayKey());
        if (!(primitive instanceof DetachedWay way)
            || request.selectedRange().lastIndex() >= way.nodeKeys().size()
            || request.selectedRange().size() < 2) {
            throw new IllegalArgumentException("Selected occurrence range is absent from the network snapshot");
        }
        AttemptMemoryLedger.Owner builder = owner.child("source-list-builder");
        int pointCount = request.selectedRange().size();
        List<MetricPoint> result = ProbabilisticInference.allocated(builder,
                ProbabilisticInference.listBytes(pointCount),
                "sampled profiles", () -> new ArrayList<>(pointCount));
        for (int index = request.selectedRange().firstIndex(); index <= request.selectedRange().lastIndex(); index++) {
            PrimitiveKey nodeKey = way.nodeKeys().get(index);
            DetachedPrimitive nodePrimitive = network.primitives().get(nodeKey);
            if (!(nodePrimitive instanceof DetachedNode node)) {
                throw new IllegalArgumentException("Selected way node is absent from the network snapshot");
            }
            result.add(ProbabilisticInference.allocated(builder,
                    AttemptMemoryLedger.objectBytes(16), "sampled profiles",
                    () -> evidence.coordinateFrame().toMetric(node.coordinate())));
        }
        try {
            List<MetricPoint> retained = ProbabilisticInference.allocated(owner,
                    ProbabilisticInference.listBytes(result.size()), "sampled profiles",
                    () -> List.copyOf(result));
            for (MetricPoint point : result) owner.retain(point);
            return retained;
        } finally {
            builder.close();
        }
    }

    private static void validateSnapshots(TraceRequest request, EvidenceSnapshot evidence,
        NetworkSnapshot network) {
        if (request == null || evidence == null || network == null
            || request.engine() != TrackerMode.PROBABILISTIC
            || !request.evidenceSnapshotId().equals(evidence.snapshotId())
            || !request.evidenceContentHash().equals(evidence.canonicalHash())
            || !request.networkSnapshotId().equals(network.snapshotId())
            || !request.networkContentHash().equals(network.canonicalHash())
            || !request.evidenceResolution().equals(evidence.resolution())
            || network.role() != org.openstreetmap.josm.plugins.wayheatmaptracer.model.SnapshotRole.CAPTURED_BEFORE) {
            throw new IllegalArgumentException("Probabilistic request does not match immutable snapshots");
        }
    }

    private static long millis(long nanos) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(nanos);
    }

    private static TraceEngineRun run(TraceHypothesisSet result,
            long pairVisits, int rawAlternatives) {
        return new TraceEngineRun(result, new TraceWorkUsage(pairVisits,
            result.evaluatedTransitions(), rawAlternatives, result.hypotheses().size()));
    }

    private static TraceEngineRun accountedRun(TraceHypothesisSet result,
            long pairVisits, int rawAlternatives, AttemptMemoryLedger.Owner owner) {
        return ProbabilisticInference.allocated(owner,
                AttemptMemoryLedger.objectBytes(24) + AttemptMemoryLedger.objectBytes(32),
                "engine result", () -> {
                    TraceWorkUsage usage = new TraceWorkUsage(pairVisits,
                            result.evaluatedTransitions(), rawAlternatives,
                            result.hypotheses().size());
                    return new TraceEngineRun(result, usage, owner.peakBytes());
                });
    }

    private static Accounted<TraceEngineRun> nativeFailure(TraceRequest request,
            TraceHypothesisSet.Status status, String explanation, EngineWork work,
            AttemptMemoryLedger.Owner engineOwner) {
        AttemptMemoryLedger.Owner diagnostic = engineOwner.child("native-failure-result");
        try {
            TraceEngineRun run = failureRun(request, status, explanation, work, diagnostic);
            diagnostic.transferTo(engineOwner);
            diagnostic.close();
            return new Accounted<>(run, engineOwner);
        } catch (RuntimeException | Error exception) {
            closeIfOpen(diagnostic, exception);
            throw exception;
        }
    }

    private static TraceEngineRun failureRun(TraceRequest request,
            TraceHypothesisSet.Status status, String explanation, EngineWork work,
            AttemptMemoryLedger.Owner owner) {
        TraceHypothesisSet result = ProbabilisticInference.allocated(owner,
                AttemptMemoryLedger.objectBytes(72) + (work.preparationRefusal == null ? 0L : 256L),
                "engine failure result", () -> new TraceHypothesisSet(request.engine(), List.of(),
                    status, false, work.stateCount, work.transitions, explanation, Optional.empty(),
                    Optional.ofNullable(work.preparationRefusal)));
        return ProbabilisticInference.allocated(owner,
                AttemptMemoryLedger.objectBytes(24) + AttemptMemoryLedger.objectBytes(32),
                "engine failure result", () -> {
                    TraceWorkUsage usage = new TraceWorkUsage(work.pairVisits(),
                            work.transitions, 0, 0);
                    return new TraceEngineRun(result, usage, owner.peakBytes());
                });
    }

    private static final class EngineWork implements ProbabilisticInference.WorkProgress {
        private long stateCount;
        private ProbabilisticPreparationRefusal preparationRefusal;
        private ProbabilisticPreparationRefusal.Phase preparationPhase = ProbabilisticPreparationRefusal.Phase.PROFILE_SAMPLING;
        private long hardPairVisits;
        private long nativePairVisits;
        private long transitions;
        private int rawAlternatives;

        @Override public void computed(long pairs, long scores) {
            nativePairVisits = pairs;
            transitions = scores;
        }

        @Override public void preparationRefused(ProbabilisticPreparationRefusal refusal) {
            preparationRefusal = refusal;
        }

        private long pairVisits() {
            return Math.addExact(hardPairVisits, nativePairVisits);
        }
    }

    private static TraceHypothesisSet emptySet(TraceRequest request,
            TraceHypothesisSet.Status status, String explanation, long states, long transitions,
            AttemptMemoryLedger.Owner owner) {
        return ProbabilisticInference.allocated(owner, AttemptMemoryLedger.objectBytes(72),
                "engine result materialization",
                () -> new TraceHypothesisSet(request.engine(), List.of(), status,
                    false, states, transitions, explanation));
    }
}
