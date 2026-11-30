package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.ModernReviewRoot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.PreparedRefinementRoot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.Accounted;

/** Completes a factual native first pass without another capture or inference. */
public final class ModernRefinementBootstrap {
    public PreparedRefinementRoot complete(ModernReviewRoot review,GeometryWorkContext work){return review.prepare(work);}
    public PreparedRefinementRoot complete(ModernReviewRoot review,GeometryWorkContext work,VisibleRefinementCapture.Port visibleCapture){return review.prepare(work,visibleCapture);}

    public Accounted<LiveBPreviewService.PreciseRefinementCapture> captureForPrecise(ModernReviewRoot review,
            TrackerMode engine, GeometryWorkContext work) {
        var candidate = review.selectedCandidate();
        var revision = review.selectionRevision();
        var preview = java.util.List.copyOf(review.selectedFinalGeometry());
        return new LiveBPreviewService().capturePreciseRefinement(review, review.selectedOriginalReceipt(),
            engine, candidate, revision, preview, work);
    }

    public PreparedRefinementRoot complete(ModernReviewRoot review, GeometryWorkContext work,
            VisibleRefinementCapture.Port visibleCapture, LiveBPreviewService.PreciseRefinementCapture target) {
        LegacyRefinementBootstrap.runOnEdt(() ->
            target.requireLazyCurrent(review, review.selectedOriginalReceipt(), work));
        var prepared = review.prepare(work, visibleCapture);
        try {
            LegacyRefinementBootstrap.runOnEdt(() -> {
                target.requireLazyCurrent(review, prepared.root().receipt(), work);
                target.translateLazyParent(prepared.root());
            });
            return prepared;
        } catch (RuntimeException | Error failure) {
            prepared.close();
            throw failure;
        }
    }
}
