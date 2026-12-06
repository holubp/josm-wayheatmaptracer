package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;

class ReviewAreaStoreTest {
    @TempDir Path dir;
    private final FeatureScope a = new FeatureScope("provider", "series", "ride");
    private final FeatureScope b = new FeatureScope("provider", "series", "run");
    private static Footprint box(double x, double y, double w, double h) {
        return new Footprint(new Area(new Rectangle2D.Double(x, y, w, h)));
    }
    private static boolean has(ReviewAreaStore.View v, FeatureScope scope, ReviewStatus status, double x, double y) {
        return v.segments(scope, box(-20, -20, 80, 80)).stream()
                .anyMatch(s -> s.status() == status && s.footprint().area().contains(x, y));
    }
    @Test void markedAreaSurvivesRestartAndRepartitioning() throws Exception {
        Path file = dir.resolve("statuses");
        try (var store = new ReviewAreaStore(file)) {
            store.mark(a, box(0, 0, 10, 10), ReviewStatus.DONE).join();
        }
        try (var store = new ReviewAreaStore(file)) {
            assertTrue(has(store.view(), a, ReviewStatus.DONE, 9, 5));
            assertFalse(has(store.view(), b, ReviewStatus.DONE, 9, 5));
            assertEquals(1, store.view().marks().size());
        }
    }
    @Test void reopenedOverlapCannotResurrectOlderMark() throws Exception {
        Path file = dir.resolve("statuses");
        try (var store = new ReviewAreaStore(file)) {
            store.mark(a, box(0, 0, 10, 10), ReviewStatus.DONE).join();
            store.mark(a, box(2, 2, 6, 6), ReviewStatus.IGNORED).join();
            store.mark(a, box(4, 4, 2, 2), ReviewStatus.TO_REVIEW).join();
        }
        try (var store = new ReviewAreaStore(file)) {
            assertFalse(has(store.view(), a, ReviewStatus.DONE, 5, 5));
            assertFalse(has(store.view(), a, ReviewStatus.IGNORED, 5, 5));
            assertTrue(has(store.view(), a, ReviewStatus.TO_REVIEW, 5, 5));
            assertTrue(has(store.view(), a, ReviewStatus.IGNORED, 3, 3));
        }
    }
    @Test void shortNewTipAndFilledHoleStayOpen() throws Exception {
        Area marked = box(0, 0, 10, 10).area(); marked.subtract(box(3, 3, 2, 2).area());
        try (var store = new ReviewAreaStore(dir.resolve("statuses"))) {
            store.mark(a, new Footprint(marked), ReviewStatus.DONE).join();
            assertFalse(has(store.view(), a, ReviewStatus.DONE, 4, 4));
            assertFalse(has(store.view(), a, ReviewStatus.DONE, 10.01, 5));
            assertTrue(has(store.view(), a, ReviewStatus.TO_REVIEW, 4, 4));
            assertTrue(has(store.view(), a, ReviewStatus.TO_REVIEW, 10.01, 5));
        }
    }
    @Test void areaResetClearsHiddenAndAbsentRecordsAcrossSources() throws Exception {
        Path file = dir.resolve("statuses");
        try (var store = new ReviewAreaStore(file)) {
            store.mark(a, box(0, 0, 10, 10), ReviewStatus.DONE).join();
            store.mark(b, box(0, 0, 10, 10), ReviewStatus.IGNORED).join();
            var preview = store.previewClear(Optional.of(box(0, 0, 5, 10)));
            assertEquals(2, preview.affectedCount());
            assertEquals(ReviewAreaStore.ClearDisposition.APPLIED, store.confirmClear(preview).join().disposition());
            assertFalse(has(store.view(), a, ReviewStatus.DONE, 2, 2));
            assertFalse(has(store.view(), b, ReviewStatus.IGNORED, 2, 2));
            assertTrue(has(store.view(), a, ReviewStatus.DONE, 8, 2));
            var stale = store.previewClear(Optional.empty());
            store.mark(a, box(20, 20, 2, 2), ReviewStatus.DONE).join();
            assertEquals(ReviewAreaStore.ClearDisposition.STALE, store.confirmClear(stale).join().disposition());
            store.confirmClear(store.previewClear(Optional.empty())).join();
            assertTrue(store.view().marks().isEmpty());
        }
        try (var store = new ReviewAreaStore(file)) { assertTrue(store.view().marks().isEmpty()); }
    }
    @Test void failedSaveAndCorruptionDoNotChangePriorViewOrBytes() throws Exception {
        Path file = dir.resolve("statuses");
        try (var store = new ReviewAreaStore(file)) {
            store.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE).join();
            var before = store.view();
            byte[] bytes = Files.readAllBytes(file);
            Files.delete(file); Files.createDirectory(file);
            assertThrows(CompletionException.class, () -> store.mark(a, box(2, 2, 1, 1), ReviewStatus.DONE).join());
            assertSame(before, store.view());
            Files.delete(file); Files.write(file, bytes);
        }
        byte[] corrupt = {1, 2, 3}; Files.write(file, corrupt);
        assertThrows(Exception.class, () -> new ReviewAreaStore(file));
        assertArrayEquals(corrupt, Files.readAllBytes(file));
    }
    @Test void closeSettlesAcceptedOperationsAndViewIsDetached() throws Exception {
        Path file = dir.resolve("statuses");
        var store = new ReviewAreaStore(file);
        var first = store.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE);
        var second = store.mark(a, box(2, 0, 1, 1), ReviewStatus.IGNORED);
        store.close();
        first.join(); second.join();
        var view = store.view();
        view.marks().get(0).footprint().area().reset();
        assertTrue(has(view, a, ReviewStatus.DONE, .5, .5));
        assertThrows(IllegalStateException.class, () -> store.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE));
        try (var reopened = new ReviewAreaStore(file)) {
            assertTrue(has(reopened.view(), a, ReviewStatus.DONE, .5, .5));
            assertTrue(has(reopened.view(), a, ReviewStatus.IGNORED, 2.5, .5));
        }
    }
    @Test void resetWithHolePreservesDecisionInHoleAfterRestart() throws Exception {
        Path file = dir.resolve("statuses");
        try (var store = new ReviewAreaStore(file)) {
            store.mark(a, box(0, 0, 10, 10), ReviewStatus.DONE).join();
            Area reset = box(0, 0, 10, 10).area(); reset.subtract(box(3, 3, 2, 2).area());
            store.confirmClear(store.previewClear(Optional.of(new Footprint(reset)))).join();
        }
        try (var store = new ReviewAreaStore(file)) {
            assertTrue(has(store.view(), a, ReviewStatus.DONE, 4, 4));
            assertFalse(has(store.view(), a, ReviewStatus.DONE, 1, 1));
        }
    }

    @Test void resetPreviewCannotBeUsedInAnotherStore() throws Exception {
        try (var first = new ReviewAreaStore(dir.resolve("one")); var second = new ReviewAreaStore(dir.resolve("two"))) {
            first.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE).join();
            second.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE).join();
            assertEquals(ReviewAreaStore.ClearDisposition.STALE,
                    second.confirmClear(first.previewClear(Optional.empty())).join().disposition());
            assertTrue(has(second.view(), a, ReviewStatus.DONE, .5, .5));
        }
    }

}
