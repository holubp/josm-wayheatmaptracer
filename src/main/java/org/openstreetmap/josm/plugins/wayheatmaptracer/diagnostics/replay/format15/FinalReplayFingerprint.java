package org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.format15;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernTracePipeline;

/** Canonical, bounded final-geometry replay output fingerprint. */
final class FinalReplayFingerprint {
    static final int SCHEMA_VERSION = 1;
    static final int DISCONNECTION_SCHEMA_VERSION = 2;
    static int schema(Format15ReplayRunner.Result output) {
        if(output.routes().stream().anyMatch(route->route.lineage().variant()!=ModernTracePipeline.RouteVariant.BASE))return 3;
        return output.disconnectionPlanReviews().isEmpty() ? SCHEMA_VERSION : DISCONNECTION_SCHEMA_VERSION;
    }
    private static final int MAX_ROUTES = 4_096;
    private static final int MAX_AGGREGATE_ITEMS = 500_000;

    private FinalReplayFingerprint() {
    }

    static String sha256(Format15ReplayRunner.Result output) {
        if (output == null || output.level()
                != org.openstreetmap.josm.plugins.wayheatmaptracer.diagnostics.replay.ReplayLevel.FINAL_GEOMETRY
                || output.routes().size() > MAX_ROUTES) {
            throw new IllegalArgumentException("final-output-invalid");
        }
        long items = ReplayOutputAdmission.rootItems(output);
        if (items > MAX_AGGREGATE_ITEMS) {
            throw new IllegalArgumentException("final-output-budget");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (DataOutputStream data = new DataOutputStream(
                    new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                data.writeInt(schema(output));
                ScalarReplayFingerprint.writeString(data,
                    ScalarReplayFingerprint.sha256(output.inference()));
                data.writeInt(output.routes().size());
                for (ModernTracePipeline.Route route : output.routes()) {
                    writeRoute(data, route);
                }
                if (!output.disconnectionPlanReviews().isEmpty())
                    ReplayOutputCanonical.writePlanReviews(data, output.disconnectionPlanReviews());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        } catch (IOException exception) {
            throw new IllegalStateException("Final digest stream failed", exception);
        }
    }

    private static void writeRoute(DataOutputStream data, ModernTracePipeline.Route route)
            throws IOException {
        ReplayOutputCanonical.writeRoute(data, route);
    }
}
