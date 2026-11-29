package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing;

import java.util.concurrent.CancellationException;

/** Stops a current A click after capturing the work actually spent by its interrupted inference. */
public final class CorridorInferenceCancelledException extends CancellationException {
    private final CorridorCancellationDiagnostics diagnostics;

    CorridorInferenceCancelledException(TraceEngineRun engine) {
        super("A native inference cancelled");
        diagnostics = CorridorCancellationDiagnostics.fromInference(engine);
    }

    public CorridorCancellationDiagnostics diagnostics() { return diagnostics; }
}
