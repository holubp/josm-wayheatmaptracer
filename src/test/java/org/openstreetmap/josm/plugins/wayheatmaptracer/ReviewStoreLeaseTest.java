package org.openstreetmap.josm.plugins.wayheatmaptracer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewAreaStore;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewStatus;

class ReviewStoreLeaseTest {
    @TempDir Path directory;

    @Test
    void deniedAccessDoesNotCreateStoreOrDirectory() throws Exception {
        Path statusFile = directory.resolve("review").resolve("status.bin");
        var lease = new ReviewStoreLease(statusFile);
        try {
            assertTrue(lease.open(false).isEmpty());
            assertFalse(Files.exists(statusFile.getParent()));
        } finally {
            lease.release();
        }
    }

    @Test
    void replacementWaitsForWritesAndCanClearExistingDecisionsWhileDenied() throws Exception {
        Path statusFile = directory.resolve("status.bin");
        var first = new ReviewStoreLease(statusFile);
        var second = new ReviewStoreLease(statusFile);
        try {
            var original = first.open(true).orElseThrow();
            assertFalse(second.ready().isDone());
            var accepted = original.mark(new FeatureScope("fixture", "heatmap", "run"),
                    new Footprint(new Area(new Rectangle2D.Double(14, 50, .001, .001))), ReviewStatus.DONE);
            first.release();
            second.ready().get(5, TimeUnit.SECONDS);
            accepted.get(5, TimeUnit.SECONDS);
            var reopened = second.open(false).orElseThrow();
            assertEquals(1, reopened.view().marks().size());
            var cleared = reopened.confirmClear(reopened.previewClear(Optional.empty())).get(5, TimeUnit.SECONDS);
            assertEquals(ReviewAreaStore.ClearDisposition.APPLIED, cleared.disposition());
            assertTrue(cleared.view().marks().isEmpty());
        } finally {
            first.release();
            second.release();
        }
    }
}
