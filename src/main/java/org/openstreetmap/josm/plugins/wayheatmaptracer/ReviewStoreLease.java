package org.openstreetmap.josm.plugins.wayheatmaptracer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.StoreAccess;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewAreaStore;

/** Serializes store ownership across native map frames without waiting on the EDT or analysis worker. */
final class ReviewStoreLease implements StoreAccess {
    private static final Map<Path, CompletableFuture<Void>> TAILS = new HashMap<>();
    private final Path file;
    private final boolean ephemeral;
    private final CompletableFuture<Void> ready;
    private final CompletableFuture<Void> released = new CompletableFuture<>();
    // Only the frame's serial worker touches the store.
    private ReviewAreaStore opened;

    ReviewStoreLease(Path file) { this(file, false); }

    ReviewStoreLease(Path file, boolean ephemeral) {
        this.ephemeral = ephemeral;
        this.file = file.toAbsolutePath().normalize();
        synchronized (TAILS) {
            var previous = TAILS.put(this.file, released);
            ready = previous == null ? CompletableFuture.completedFuture(null) : previous;
        }
    }

    CompletableFuture<Void> ready() { return ready.copy(); }

    @Override public Optional<ReviewAreaStore> open(boolean allowCreation) throws IOException {
        if (!ready.isDone()) throw new IllegalStateException("Prior review store has not drained");
        if (opened != null && !opened.drain().isDone()) {
            throw new IllegalStateException("Review store lease was already used");
        }
        if (!allowCreation && !Files.isRegularFile(file)) return Optional.empty();
        opened = new ReviewAreaStore(file);
        return Optional.of(opened);
    }

    /** Enqueue on the same worker after controller shutdown and any in-flight open. */
    void release() {
        if (opened != null) opened.close();
        var drained = opened == null ? CompletableFuture.<Void>completedFuture(null) : opened.drain();
        ready.thenCompose(ignored -> drained).whenComplete((ignored, error) -> {
            if (ephemeral) {
                try { Files.deleteIfExists(file); Files.deleteIfExists(file.getParent()); }
                catch (IOException ignoredCleanup) { file.toFile().deleteOnExit(); file.getParent().toFile().deleteOnExit(); }
            }
            released.complete(null);
            synchronized (TAILS) {
                TAILS.remove(file, released);
            }
        });
    }
}
