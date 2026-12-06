package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.util.Objects;

/** Independent, credential-free permission decisions for a review imagery source. */
public record ReviewSourceCapabilities(Permission localAnalysis, Permission retention,
        Permission backgroundAcquisition) {
    public ReviewSourceCapabilities {
        Objects.requireNonNull(localAnalysis); Objects.requireNonNull(retention);
        Objects.requireNonNull(backgroundAcquisition);
    }

    /** Injectable policy boundary for separately authorized sources and synthetic fixtures. */
    @FunctionalInterface
    public interface Resolver {
        ReviewSourceCapabilities resolve(ReviewScanInput.ScanSource source);
    }

    /** An explicit allow or a refusal with a safe, user-facing reason. */
    public record Permission(boolean allowed, String reason) {
        public Permission {
            Objects.requireNonNull(reason);
            if (!allowed && reason.isBlank()) throw new IllegalArgumentException("A refusal needs a reason");
        }
        public static Permission allow() { return new Permission(true, ""); }
        public static Permission deny(String reason) { return new Permission(false, reason); }
    }

    /** No production source has established permission for this workflow yet. */
    public static ReviewSourceCapabilities resolve(ReviewScanInput.ScanSource source) {
        Objects.requireNonNull(source);
        var unknown = Permission.deny("Permission for this review workflow has not been established.");
        return new ReviewSourceCapabilities(unknown, unknown, unknown);
    }
}
