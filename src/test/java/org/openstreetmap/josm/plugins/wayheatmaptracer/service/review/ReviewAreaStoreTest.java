package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.io.IOException;
import java.nio.file.StandardCopyOption;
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
            store.close(); store.drain().join();
        }
        try (var store = new ReviewAreaStore(file)) {
            assertTrue(has(store.view(), a, ReviewStatus.DONE, 9, 5));
            assertFalse(has(store.view(), b, ReviewStatus.DONE, 9, 5));
            assertEquals(1, store.view().marks().size());
            store.close(); store.drain().join();
        }
    }
    @Test void reopenedOverlapCannotResurrectOlderMark() throws Exception {
        Path file = dir.resolve("statuses");
        try (var store = new ReviewAreaStore(file)) {
            store.mark(a, box(0, 0, 10, 10), ReviewStatus.DONE).join();
            store.mark(a, box(2, 2, 6, 6), ReviewStatus.IGNORED).join();
            store.mark(a, box(4, 4, 2, 2), ReviewStatus.TO_REVIEW).join();
            store.close(); store.drain().join();
        }
        try (var store = new ReviewAreaStore(file)) {
            assertFalse(has(store.view(), a, ReviewStatus.DONE, 5, 5));
            assertFalse(has(store.view(), a, ReviewStatus.IGNORED, 5, 5));
            assertTrue(has(store.view(), a, ReviewStatus.TO_REVIEW, 5, 5));
            assertTrue(has(store.view(), a, ReviewStatus.IGNORED, 3, 3));
            store.close(); store.drain().join();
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
            store.close(); store.drain().join();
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
            store.close(); store.drain().join();
        }
        try (var store = new ReviewAreaStore(file)) { assertTrue(store.view().marks().isEmpty());
            store.close(); store.drain().join();
        }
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
            store.close(); store.drain().join();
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
        first.join(); second.join(); store.drain().join();
        var view = store.view();
        view.marks().get(0).footprint().area().reset();
        assertTrue(has(view, a, ReviewStatus.DONE, .5, .5));
        assertThrows(IllegalStateException.class, () -> store.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE));
        try (var reopened = new ReviewAreaStore(file)) {
            assertTrue(has(reopened.view(), a, ReviewStatus.DONE, .5, .5));
            assertTrue(has(reopened.view(), a, ReviewStatus.IGNORED, 2.5, .5));
            reopened.close(); reopened.drain().join();
        }
    }
    @Test void resetWithHolePreservesDecisionInHoleAfterRestart() throws Exception {
        Path file = dir.resolve("statuses");
        try (var store = new ReviewAreaStore(file)) {
            store.mark(a, box(0, 0, 10, 10), ReviewStatus.DONE).join();
            Area reset = box(0, 0, 10, 10).area(); reset.subtract(box(3, 3, 2, 2).area());
            store.confirmClear(store.previewClear(Optional.of(new Footprint(reset)))).join();
            store.close(); store.drain().join();
        }
        try (var store = new ReviewAreaStore(file)) {
            assertTrue(has(store.view(), a, ReviewStatus.DONE, 4, 4));
            assertFalse(has(store.view(), a, ReviewStatus.DONE, 1, 1));
            store.close(); store.drain().join();
        }
    }

    @Test void resetPreviewCannotBeUsedInAnotherStore() throws Exception {
        try (var first = new ReviewAreaStore(dir.resolve("one")); var second = new ReviewAreaStore(dir.resolve("two"))) {
            first.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE).join();
            second.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE).join();
            assertEquals(ReviewAreaStore.ClearDisposition.STALE,
                    second.confirmClear(first.previewClear(Optional.empty())).join().disposition());
            assertTrue(has(second.view(), a, ReviewStatus.DONE, .5, .5));
            first.close(); second.close(); first.drain().join(); second.drain().join();
        }
    }

    @Test void reopenWaitsForOwnershipReleaseAfterAcceptedWritesDrain() throws Exception {
        Path file = dir.resolve("statuses");
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        var store = new ReviewAreaStore(file, (source, target) -> {
            entered.countDown();
            try { if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("timed out"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        });
        var accepted = store.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE);
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertThrows(IOException.class, () -> new ReviewAreaStore(file));
            javax.swing.SwingUtilities.invokeAndWait(store::close);
            assertFalse(store.drain().isDone());
            assertThrows(IOException.class, () -> new ReviewAreaStore(dir.resolve(".").resolve("statuses")));
        } finally { release.countDown(); }
        accepted.join(); store.drain().join();
        try (var reopened = new ReviewAreaStore(file)) {
            assertTrue(has(reopened.view(), a, ReviewStatus.DONE, .5, .5));
            reopened.close(); reopened.drain().join();
        }
    }
    @Test void preReplaceFailureRetainsOriginalFileForFreshLoad() throws Exception {
        Path file = dir.resolve("statuses");
        try (var store = new ReviewAreaStore(file)) { store.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE).join();
            store.close(); store.drain().join();
        }
        byte[] original = Files.readAllBytes(file);
        var failing = new ReviewAreaStore(file, (source, target) -> { throw new IOException("injected before replacement"); });
        assertThrows(CompletionException.class, () -> failing.mark(a, box(2, 0, 1, 1), ReviewStatus.IGNORED).join());
        failing.close(); failing.drain().join();
        assertArrayEquals(original, Files.readAllBytes(file));
        try (var reopened = new ReviewAreaStore(file)) {
            assertTrue(has(reopened.view(), a, ReviewStatus.DONE, .5, .5));
            assertFalse(has(reopened.view(), a, ReviewStatus.IGNORED, 2.5, .5));
            reopened.close(); reopened.drain().join();
        }
    }

    @Test void closeFromCompletionCallbackDoesNotBlockWorker() throws Exception {
        Path file = dir.resolve("statuses");
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        var store = new ReviewAreaStore(file, (source, target) -> {
            entered.countDown();
            try { if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("timed out"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        });
        var pending = store.mark(a, box(0, 0, 1, 1), ReviewStatus.DONE);
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        var callback = pending.thenRun(() -> {
            assertTrue(Thread.currentThread().getName().startsWith("pool-"));
            store.close();
        });
        release.countDown();
        callback.get(10, TimeUnit.SECONDS);
        store.drain().get(10, TimeUnit.SECONDS);
        try (var reopened = new ReviewAreaStore(file)) {
            assertTrue(has(reopened.view(), a, ReviewStatus.DONE, .5, .5));
            reopened.close(); reopened.drain().join();
        }
    }

}
