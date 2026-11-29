package org.openstreetmap.josm.plugins.wayheatmaptracer.model;

import java.util.Objects;
import java.util.Optional;

/** A refused debit against a B preparation counter, including charges made by the sealed kernel. */
public record ProbabilisticPreparationRefusal(Phase phase, Debit debit, Optional<RasterWork> rasterWork,
        boolean nativeSolverEntered) {
    public ProbabilisticPreparationRefusal(Phase phase, Debit debit, Optional<RasterWork> rasterWork) {
        this(phase, debit, rasterWork, false);
    }

    public enum Phase { PROFILE_SAMPLING, SOURCE_COHORT_PREPARATION, SEALED_COST_ADMISSION, NATIVE_INFERENCE }
    public enum Resource { BRIDGE_FEATURES, INTERVAL_SAMPLING, SOURCE_COHORT_UNITS }
    public enum RequestKind { DEBIT, QUERY_UPPER_BOUND, CAP_EXCEEDANCE_SENTINEL }

    /** A rejected increment, or an explicitly labeled conservative admission bound. */
    public record Debit(Resource resource, RequestKind requestKind, long acceptedUnits, long requestedUnits,
            long limitUnits) {
        public Debit {
            Objects.requireNonNull(resource);
            Objects.requireNonNull(requestKind);
            if (acceptedUnits < 0 || limitUnits <= 0 || acceptedUnits > limitUnits
                    || requestedUnits <= limitUnits - acceptedUnits) {
                throw new IllegalArgumentException("Invalid refused B preparation work");
            }
        }
    }

    /** Observed cumulative work in the same raster interval context at the refusal. */
    public record RasterWork(long samplingUnits, long featureUnits) {
        public RasterWork {
            if (samplingUnits < 0 || featureUnits < 0) throw new IllegalArgumentException("Negative B raster work");
        }
    }

    public ProbabilisticPreparationRefusal {
        Objects.requireNonNull(phase);
        Objects.requireNonNull(debit);
        Objects.requireNonNull(rasterWork);
        var resource = debit.resource();
        if ((phase == Phase.NATIVE_INFERENCE) != nativeSolverEntered
                || (phase == Phase.SEALED_COST_ADMISSION || phase == Phase.NATIVE_INFERENCE) && resource != Resource.SOURCE_COHORT_UNITS) {
            throw new IllegalArgumentException("B refusal phase and native entry disagree");
        }
        if (resource == Resource.SOURCE_COHORT_UNITS ? rasterWork.isPresent()
                : rasterWork.isEmpty() || debit.acceptedUnits() != (resource == Resource.BRIDGE_FEATURES
                        ? rasterWork.orElseThrow().featureUnits() : rasterWork.orElseThrow().samplingUnits())) {
            throw new IllegalArgumentException("B refusal does not agree with its producing counter");
        }
    }
}
