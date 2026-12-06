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
    private final Path file;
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
        this.file = Objects.requireNonNull(file).toAbsolutePath();
        current = Files.exists(this.file) ? read(this.file) : new View(0, List.of());
    }
    public View view() { return current; }
    public ResetPreview previewClear(Optional<Footprint> footprint) {
        Objects.requireNonNull(footprint); View v = current; int count = 0;
        for (Mark mark : v.marks) {
            if (footprint.isEmpty()) count++;
            else { Area a = mark.footprint().area(); a.intersect(footprint.get().area()); if (!a.isEmpty()) count++; }
        }
        return new ResetPreview(this, footprint, count, v.revision);
    }
    public CompletableFuture<View> mark(FeatureScope scope, Footprint footprint, ReviewStatus status) {
        Mark mark = new Mark(scope, footprint, status);
        if (footprint.area().isEmpty()) throw new IllegalArgumentException("Empty footprint");
        return submit(() -> {
            List<Mark> next = new ArrayList<>();
            for (Mark prior : current.marks) {
                if (!prior.scope().equals(scope)) { next.add(prior); continue; }
                Area remainder = prior.footprint().area(); remainder.subtract(footprint.area());
                if (!remainder.isEmpty()) next.add(new Mark(scope, new Footprint(remainder), prior.status()));
            }
            if (status != ReviewStatus.TO_REVIEW) next.add(mark);
            return publish(next);
        });
    }
    public CompletableFuture<ClearResult> confirmClear(ResetPreview preview) {
        Objects.requireNonNull(preview);
        return submit(() -> {
            View v = current;
            if (preview.owner != this || preview.revision() != v.revision) return new ClearResult(ClearDisposition.STALE, v);
            List<Mark> next = new ArrayList<>();
            if (preview.footprint().isPresent()) for (Mark mark : v.marks) {
                Area remainder = mark.footprint().area(); remainder.subtract(preview.footprint().get().area());
                if (!remainder.isEmpty()) next.add(new Mark(mark.scope(), new Footprint(remainder), mark.status()));
            }
            return new ClearResult(ClearDisposition.APPLIED, publish(next));
        });
    }
    private View publish(List<Mark> marks) throws IOException {
        View next = new View(Math.addExact(current.revision, 1), marks); write(next); current = next; return next;
    }
    private synchronized <T> CompletableFuture<T> submit(Callable<T> task) {
        if (closed) throw new IllegalStateException("Store is closed");
        CompletableFuture<T> result = new CompletableFuture<>();
        worker.execute(() -> { try { result.complete(task.call()); } catch (Throwable e) { result.completeExceptionally(e); } });
        return result;
    }
    /** Stop accepting work; previously accepted operations settle on the worker. */
    @Override public synchronized void close() {
        if (!closed) { closed = true; worker.shutdown(); }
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
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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
