package org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import java.util.LinkedHashMap;
import java.util.Map;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ProbabilisticPreparationRefusal;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceHypothesisSet;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TraceRequest;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService;

/** B producer receipts kept independently of optional full replay inputs and final geometry. */
public final class BPreparationRefusalArtifacts {
    private static final String ARTIFACT = "b-preparation-refusals.json";
    private static final int MAX_ROWS = 512;

    private BPreparationRefusalArtifacts() { }

    static Map<String, Object> members(ProbabilisticPreparationRefusal refusal) {
        var debit = refusal.debit();
        var result = new LinkedHashMap<String, Object>();
        result.put("phase", refusal.phase().name());
        result.put("resource", debit.resource().name());
        result.put("requestKind", debit.requestKind().name());
        result.put("acceptedUnits", debit.acceptedUnits());
        result.put("requestedUnits", debit.requestedUnits());
        result.put("limitUnits", debit.limitUnits());
        result.put("nativeSolverEntered", refusal.nativeSolverEntered());
        result.put("rasterWork", refusal.rasterWork().map(work -> Map.of("samplingUnits", work.samplingUnits(),
            "featureUnits", work.featureUnits())).orElse(null));
        return result;
    }

    /** Encodes the already-observed producer values for existing bounded source reports. */
    public static jakarta.json.JsonObject json(ProbabilisticPreparationRefusal refusal) {
        return Json.createObjectBuilder(members(refusal)).build();
    }

    public static Format15Bundle attach(Format15Bundle bundle, LiveBPreviewService.Computed root) {
        if (root == null || bundle.artifacts().containsKey(ARTIFACT)) return bundle;
        var rows = Json.createArrayBuilder();
        int total = 0;
        for (var attempt : root.detectorAttempts()) {
            var owner = attempt.owner();
            if (owner == null) continue;
            if (owner.partitioned()) {
                var runs = owner.intervalBatch().runs();
                for (int index = 0; index < runs.size(); index++) {
                    var run = runs.get(index);
                    if (run.result().inference().preparationRefusal().isEmpty()) continue;
                    if (total++ < MAX_ROWS) append(rows, attempt, run.request(), run.result().inference(), index);
                }
            } else if (owner.pipeline().inference().preparationRefusal().isPresent()) {
                if (total++ < MAX_ROWS) append(rows, attempt, owner.request(), owner.pipeline().inference(), null);
            }
        }
        if (total == 0) return bundle;
        var report = Json.createObjectBuilder().add("schema", 1).add("scope", "PRODUCER_DIAGNOSTICS_ONLY")
            .add("observedRefusals", total).add("truncated", total > MAX_ROWS).add("runs", rows).build();
        var artifacts = new LinkedHashMap<>(bundle.artifacts());
        artifacts.put(ARTIFACT, Format15Artifact.text(ARTIFACT, report + "\n"));
        return new Format15Bundle(bundle.buildIdentity(), bundle.sourceIdentityHash(), bundle.parameterHash(), artifacts);
    }

    private static void append(JsonArrayBuilder rows, LiveBPreviewService.DetectorAttempt attempt,
            TraceRequest request, TraceHypothesisSet inference, Integer intervalIndex) {
        var row = Json.createObjectBuilder()
            .add("scope", intervalIndex == null ? "FULL_SELECTED_SOURCE_RUN" : "INTERVAL_SOURCE_RUN")
            .add("sourceTier", safeToken(attempt.sourceTier())).add("mapping", safeToken(attempt.mapping()))
            .add("captureSourcePalette", safeToken(attempt.owner().captured().palette()))
            .add("engine", request.engine().name()).add("evidenceHash", request.evidenceContentHash())
            .add("parameterHash", request.parameterHash())
            .add("traceFirst", request.selectedRange().firstIndex()).add("traceLast", request.selectedRange().lastIndex())
            .add("inferenceStatus", inference.status().name())
            .add("scoredTransitions", inference.evaluatedTransitions())
            .add("refusal", json(inference.preparationRefusal().orElseThrow()));
        if (intervalIndex == null) row.addNull("intervalIndex"); else row.add("intervalIndex", intervalIndex);
        rows.add(row);
    }

    private static String safeToken(String value) {
        return value!=null&&value.matches("[A-Za-z0-9_-]{1,80}")?value:"UNAVAILABLE";
    }
}
