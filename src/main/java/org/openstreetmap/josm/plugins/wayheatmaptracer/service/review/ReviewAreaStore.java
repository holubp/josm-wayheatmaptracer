package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;

/** Atomic local geographic decisions. Construct off the EDT; mutations are serialized. */
public final class ReviewAreaStore implements AutoCloseable {
    private static final int MAGIC = 0x47523031, VERSION = 1, LIMIT = 1000000, MAX_BYTES = 16 * 1024 * 1024;
    private static final Set<Path> OWNED = new HashSet<>();
    @FunctionalInterface interface AtomicMover { void move(Path source, Path target) throws IOException; }
    private final Path file;
    private final AtomicMover mover;
    private final CompletableFuture<Void> drained = new CompletableFuture<>();
    private int pending;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile View current;
    private boolean closed;

    public record Mark(FeatureScope scope, Footprint footprint, ReviewStatus status) {
        public Mark { Objects.requireNonNull(scope); Objects.requireNonNull(footprint); Objects.requireNonNull(status); }
    }
    public record Segment(Footprint footprint, ReviewStatus status) { }
    public static final class View {
        private final long revision;
        private final List<Mark> marks;
        private View(long revision, List<Mark> marks) { this.revision = revision; this.marks = List.copyOf(marks); }
        public long revision() { return revision; }
        public List<Mark> marks() { return marks; }
        /** Intersects each current decision with the queried area; the remainder is open. */
        public List<Segment> segments(FeatureScope scope, Footprint footprint) {
            Objects.requireNonNull(scope); Area remaining = Objects.requireNonNull(footprint).area();
            List<Segment> result = new ArrayList<>();
            for (int i = marks.size() - 1; i >= 0; i--) {
                Mark mark = marks.get(i);
                if (!scope.equals(mark.scope())) continue;
                Area intersection = mark.footprint().area(); intersection.intersect(remaining);
                if (!intersection.isEmpty()) { result.add(new Segment(new Footprint(intersection), mark.status())); remaining.subtract(intersection); }
            }
            if (!remaining.isEmpty()) result.add(new Segment(new Footprint(remaining), ReviewStatus.TO_REVIEW));
            return List.copyOf(result);
        }
    }
    public static final class ResetPreview {
        private final ReviewAreaStore owner;
        private final Optional<Footprint> footprint;
        private final int affectedCount;
        private final long revision;
        private ResetPreview(ReviewAreaStore owner, Optional<Footprint> footprint, int affectedCount, long revision) {
            this.owner = owner; this.footprint = footprint; this.affectedCount = affectedCount; this.revision = revision;
        }
        public Optional<Footprint> footprint() { return footprint; }
        public int affectedCount() { return affectedCount; }
        public long revision() { return revision; }
    }
    public enum ClearDisposition { APPLIED, STALE }
    public record ClearResult(ClearDisposition disposition, View view) { }

    public ReviewAreaStore(Path file) throws IOException {
        this(file, (source, target) -> Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
    }
    ReviewAreaStore(Path file, AtomicMover mover) throws IOException {
        this.file = Objects.requireNonNull(file).toAbsolutePath().normalize();
        this.mover = Objects.requireNonNull(mover);
        synchronized (OWNED) {
            if (!OWNED.add(this.file)) throw new IOException("Review store is already open or draining");
        }
        try { current = Files.exists(this.file) ? read(this.file) : new View(0, List.of()); }
        catch (IOException | RuntimeException e) { synchronized (OWNED) { OWNED.remove(this.file); } worker.shutdown(); throw e; }
    }
    public View view() { return current; }
    public ResetPreview previewClear(Optional<Footprint> footprint) {
        return previewClear(this, current, footprint);
    }

    static View emptyDecisions() { return new View(0, List.of()); }

    static ResetPreview previewClear(ReviewAreaStore owner, View view, Optional<Footprint> footprint) {
        Objects.requireNonNull(footprint);
        int count = 0;
        for (Mark mark : view.marks) {
            if (footprint.isEmpty()) count++;
            else {
                Area intersection = mark.footprint().area();
                intersection.intersect(footprint.get().area());
                if (!intersection.isEmpty()) count++;
            }
        }
        return new ResetPreview(owner, footprint, count, view.revision);
    }

    static View replaceDecision(View view, FeatureScope scope, Footprint footprint, ReviewStatus status) {
        Mark mark = new Mark(scope, footprint, status);
        if (footprint.area().isEmpty()) throw new IllegalArgumentException("Empty footprint");
        List<Mark> next = new ArrayList<>();
        for (Mark prior : view.marks) {
            if (!prior.scope().equals(scope)) {
                next.add(prior);
                continue;
            }
            Area remainder = prior.footprint().area();
            remainder.subtract(footprint.area());
            if (!remainder.isEmpty()) next.add(new Mark(scope, new Footprint(remainder), prior.status()));
        }
        if (status != ReviewStatus.TO_REVIEW) next.add(mark);
        return new View(Math.addExact(view.revision, 1), next);
    }

    static View clearDecisions(View view, Optional<Footprint> footprint) {
        List<Mark> next = new ArrayList<>();
        if (footprint.isPresent()) for (Mark mark : view.marks) {
            Area remainder = mark.footprint().area();
            remainder.subtract(footprint.get().area());
            if (!remainder.isEmpty()) next.add(new Mark(mark.scope(), new Footprint(remainder), mark.status()));
        }
        return new View(Math.addExact(view.revision, 1), next);
    }

    public CompletableFuture<View> mark(FeatureScope scope, Footprint footprint, ReviewStatus status) {
        Objects.requireNonNull(scope);
        Objects.requireNonNull(status);
        if (footprint.area().isEmpty()) throw new IllegalArgumentException("Empty footprint");
        return submit(() -> publish(replaceDecision(current, scope, footprint, status)));
    }

    public CompletableFuture<ClearResult> confirmClear(ResetPreview preview) {
        Objects.requireNonNull(preview);
        return submit(() -> {
            View view = current;
            if (preview.owner != this || preview.revision() != view.revision) return new ClearResult(ClearDisposition.STALE, view);
            return new ClearResult(ClearDisposition.APPLIED, publish(clearDecisions(view, preview.footprint())));
        });
    }

    private View publish(View next) throws IOException {
        write(next);
        current = next;
        return next;
    }

    private synchronized <T> CompletableFuture<T> submit(Callable<T> task) {
        if (closed) throw new IllegalStateException("Store is closed");
        CompletableFuture<T> result = new CompletableFuture<>();
        pending++;
        worker.execute(() -> {
            T value = null; Throwable failure = null;
            try { value = task.call(); } catch (Throwable e) { failure = e; }
            try {
                if (failure == null) result.complete(value); else result.completeExceptionally(failure);
            } finally {
                boolean released;
                synchronized (this) { pending--; released = releaseIfDrained(); }
                if (released) drained.complete(null);
            }
        });
        return result;
    }
    /** Completes when close has released the path after all accepted writes have finished. */
    public CompletableFuture<Void> drain() { return drained.copy(); }
    /** Stop accepting work without waiting on the calling thread. */
    @Override public void close() {
        boolean released;
        synchronized (this) {
            if (closed) return;
            closed = true; worker.shutdown(); released = releaseIfDrained();
        }
        if (released) drained.complete(null);
    }
    /** Called under this store's lock. */
    private boolean releaseIfDrained() {
        if (!closed || pending != 0) return false;
        synchronized (OWNED) { OWNED.remove(file); }
        return true;
    }
    private void write(View view) throws IOException {
        Path parent = file.getParent(); Files.createDirectories(parent);
        Path temp = Files.createTempFile(parent, ".review-area-", ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new BoundedOutputStream(Files.newOutputStream(temp))))) {
                out.writeInt(MAGIC); out.writeInt(VERSION); out.writeLong(view.revision); out.writeInt(view.marks.size());
                for (Mark m : view.marks) {
                    out.writeUTF(m.scope().provider()); out.writeUTF(m.scope().series()); out.writeUTF(m.scope().activity()); out.writeUTF(m.status().name());
                    Area area = m.footprint().area();
                    PathIterator it = area.getPathIterator(null); int size = 0;
                    while (!it.isDone()) {
                        if (++size > LIMIT) throw new IOException("Footprint is too large");
                        it.next();
                    }
                    out.writeInt(size); it = area.getPathIterator(null); double[] coords = new double[6];
                    while (!it.isDone()) {
                        int type = it.currentSegment(coords); int n = coordinateCount(type);
                        out.writeByte(type); for (int i = 0; i < n; i++) out.writeDouble(coords[i]);
                        it.next();
                    }
                }
            }
            mover.move(temp, file);
        } finally { Files.deleteIfExists(temp); }
    }
    private static View read(Path file) throws IOException {
        if (Files.size(file) > MAX_BYTES) throw new IOException("Review store is too large");
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) throw new IOException("Unsupported review store");
            long rev = in.readLong(); if (rev < 0) throw new IOException("Invalid revision");
            int count = checkedCount(in.readInt()); List<Mark> marks = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                FeatureScope scope = new FeatureScope(in.readUTF(), in.readUTF(), in.readUTF()); ReviewStatus status = ReviewStatus.valueOf(in.readUTF());
                int size = checkedCount(in.readInt()); Path2D.Double path = new Path2D.Double(Path2D.WIND_NON_ZERO);
                for (int j = 0; j < size; j++) {
                    int type = in.readUnsignedByte(), n = coordinateCount(type); double[] c = new double[n];
                    for (int k = 0; k < n; k++) { c[k] = in.readDouble(); if (!Double.isFinite(c[k])) throw new IOException("Invalid coordinate"); }
                    switch (type) { case PathIterator.SEG_MOVETO -> path.moveTo(c[0], c[1]); case PathIterator.SEG_LINETO -> path.lineTo(c[0], c[1]); case PathIterator.SEG_QUADTO -> path.quadTo(c[0], c[1], c[2], c[3]); case PathIterator.SEG_CUBICTO -> path.curveTo(c[0], c[1], c[2], c[3], c[4], c[5]); case PathIterator.SEG_CLOSE -> path.closePath(); default -> throw new IOException("Invalid path"); }
                }
                Area area = new Area(path); if (area.isEmpty()) throw new IOException("Empty footprint"); marks.add(new Mark(scope, new Footprint(area), status));
            }
            if (in.read() != -1) throw new IOException("Trailing review store bytes"); return new View(rev, marks);
        } catch (IllegalArgumentException | IllegalStateException e) { throw new IOException("Invalid review store", e); }
    }
    private static final class BoundedOutputStream extends FilterOutputStream {
        private int count;
        BoundedOutputStream(OutputStream out) { super(out); }
        @Override public void write(int b) throws IOException {
            if (count == MAX_BYTES) throw new IOException("Review store is too large");
            out.write(b); count++;
        }
        @Override public void write(byte[] b, int off, int len) throws IOException {
            if (len > MAX_BYTES - count) throw new IOException("Review store is too large");
            out.write(b, off, len); count += len;
        }
    }
    private static int checkedCount(int value) throws IOException { if (value < 0 || value > LIMIT) throw new IOException("Invalid record count"); return value; }
    private static int coordinateCount(int type) throws IOException {
        return switch (type) { case PathIterator.SEG_MOVETO, PathIterator.SEG_LINETO -> 2; case PathIterator.SEG_QUADTO -> 4; case PathIterator.SEG_CUBICTO -> 6; case PathIterator.SEG_CLOSE -> 0; default -> throw new IOException("Invalid path segment"); };
    }
}
