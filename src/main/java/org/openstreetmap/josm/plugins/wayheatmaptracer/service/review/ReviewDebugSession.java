package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.PathIterator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Row;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;

/** Private, explicit recording of one edit layer. A save is a snapshot, including unfinished attempts. */
public final class ReviewDebugSession {
    public interface Extras { void write(Path directory) throws IOException; }
    public enum Label { EXISTING_HIGHWAY_CLOSE_ENOUGH, EXISTING_HIGHWAY_DISPLACED, MISSING_WAY, OTHER_FALSE_DETECTION }
    private final Path root;
    private final List<Scan> scans = new ArrayList<>();
    private final List<JsonObject> events = new ArrayList<>(), annotations = new ArrayList<>();
    private final List<org.openstreetmap.josm.data.Bounds> labelBounds = new ArrayList<>();
    private final Instant started = Instant.now();
    private int droppedEvents, published;
    private final String buildVersion;

    public ReviewDebugSession(Path root) throws IOException {
        this(root, "unknown");
    }
    public ReviewDebugSession(Path root, String buildVersion) throws IOException {
        this.root = root;
        this.buildVersion = buildVersion;
        Files.createDirectory(root.resolve("scans"));
        Files.createDirectory(baseline());
    }
    public Path baseline() { return root.resolve("baseline"); }

    public synchronized Scan scan(Footprint viewport, ReviewScanOptions options) {
        published = 0;
        if (scans.size() >= 32) {
            event("scan-recording-limit", Json.createObjectBuilder());
            return null;
        }
        var result = new Scan(scans.size() + 1, viewport, options);
        scans.add(result);
        return result;
    }

    public synchronized void event(String kind, JsonObjectBuilder details) {
        if (events.size() == 2048) { droppedEvents++; return; }
        events.add(details.add("time", Instant.now().toString()).add("event", kind).build());
    }

    public synchronized boolean canLabel() { return published > 0; }
    public synchronized int publishedScanId() { return published; }
    public synchronized List<org.openstreetmap.josm.data.Bounds> labelBounds() { return List.copyOf(labelBounds); }

    /** Unlabelled findings and unchanged map areas carry no implied annotation. */
    public synchronized void label(List<Row> rows, Label value, Long existingWayId) {
        if (!canLabel() || rows.isEmpty() || rows.stream().anyMatch(row -> row.portions().isEmpty()))
            throw new IllegalStateException("Select a finding from the current recorded scan.");
        if (annotations.size() + rows.size() > 4096) throw new IllegalStateException("Recording label limit reached.");
        for (Row row : rows) {
            var a = Json.createObjectBuilder().add("scan", published).add("rowKey", row.key().value())
                    .add("label", value.name()).add("footprintLonLatRings", rings(row.footprint()))
                    .add("time", Instant.now().toString());
            var reasons = Json.createArrayBuilder();
            row.reasons().stream().sorted().forEach(x -> reasons.add(x.name()));
            a.add("detectedReasons", reasons);
            var references = Json.createArrayBuilder();
            row.portions().stream().flatMap(part -> part.comparison().stream())
                    .flatMap(comparison -> comparison.decision().stream())
                    .map(d -> d.originalRow() + ":" + d.originalPart()).distinct()
                    .forEach(references::add);
            a.add("originalPortions", references);
            String identity = scans.get(published - 1).identity;
            if (identity != null) a.add("scanIdentity", identity);
            if (existingWayId != null) a.add("mapperSelectedWayId", existingWayId);
            annotations.add(a.build());
            var b = row.footprint().area().getBounds2D();
            if (!b.isEmpty()) labelBounds.add(new org.openstreetmap.josm.data.Bounds(
                    b.getMinY(), b.getMinX(), b.getMaxY(), b.getMaxX()));
        }
    }

    public final class Scan implements ReviewScanEvidence.Recording {
        private final int id;
        private final JsonObject clicked;
        private ReviewScanEvidence.Outcome outcome;
        private ReviewScanEvidence.Outcome ownerDecision;
        private String identity;
        private String lastPhase = "requested";
        private Instant changed = Instant.now();
        private int progress = -1;
        private Scan(int id, Footprint viewport, ReviewScanOptions options) {
            this.id = id;
            clicked = Json.createObjectBuilder().add("requestedAt", changed.toString())
                    .add("minimumTraceLengthMetres", options.minimumOutsideLengthMetres())
                    .add("highwayToleranceMetres", options.highwayToleranceMetres())
                    .add("traceSensitivity", options.traceSensitivity().name())
                    .add("traceSensitivityPolicy", options.traceSensitivity().policyId())
                    .add("requestedViewportLonLatRings", rings(viewport)).build();
        }
        @Override public void scanIdentity(String value) {
            synchronized (ReviewDebugSession.this) { identity = value; }
        }
        @Override public Path directory() { return root.resolve("scans/" + id); }
        @Override public void phase(String stage) {
            synchronized (ReviewDebugSession.this) {
                lastPhase = stage;
                changed = Instant.now();
                event("scan-phase", Json.createObjectBuilder().add("scan", id).add("phase", stage));
            }
        }
        @Override public void problem(String stage, Throwable error) {
            synchronized (ReviewDebugSession.this) {
                event("scan-exception", Json.createObjectBuilder().add("scan", id).add("stage", stage)
                        .add("exception", safeException(error)));
            }
        }
        @Override public void progress(int percent) {
            synchronized (ReviewDebugSession.this) {
                if (progress != percent) {
                    progress = percent;
                    changed = Instant.now();
                }
            }
        }
        @Override public void finished(ReviewScanEvidence.Outcome result) {
            synchronized (ReviewDebugSession.this) {
                outcome = result;
                changed = Instant.now();
                if (id == scans.size() && result.committed()) published = id;
            }
        }
        @Override public void resolved(ReviewScanEvidence.Outcome result) {
            synchronized (ReviewDebugSession.this) { ownerDecision = result; changed = Instant.now(); }
        }
        private JsonObject details() {
            var result = Json.createObjectBuilder(clicked).add("scan", id).add("lastPhase", lastPhase)
                    .add("lastChange", changed.toString()).add("state", outcome == null ? "in-progress" : outcome.state().name());
            if (identity != null) result.add("scanIdentity", identity);
            if (progress >= 0) result.add("progressPercent", progress);
            if (ownerDecision != null) result.add("ownerState", ownerDecision.state().name())
                    .add("ownerFailure", ownerDecision.failure().name()).add("awaitingWriter", outcome == null);
            if (outcome != null) result.add("failure", outcome.failure().name())
                    .add("published", outcome.committed()).add("evidenceWritten", outcome.evidenceWritten());
            return result.build();
        }
    }

    public static JsonArrayBuilder rings(Footprint footprint) {
        var result = Json.createArrayBuilder();
        if (footprint == null) return result;
        var it = footprint.area().getPathIterator(null, 1e-8);
        JsonArrayBuilder ring = null;
        double[] xy = new double[6];
        for (; !it.isDone(); it.next()) {
            int kind = it.currentSegment(xy);
            if (kind == PathIterator.SEG_MOVETO) ring = Json.createArrayBuilder();
            if (kind == PathIterator.SEG_CLOSE) {
                result.add(ring);
                ring = null;
            } else if (ring != null) ring.add(Json.createArrayBuilder().add(xy[0]).add(xy[1]));
        }
        if (ring != null) result.add(ring);
        return result;
    }

    /** Exception messages can carry server URLs or headers. Retain the causal stack without messages. */
    public static JsonArrayBuilder safeException(Throwable failure) {
        var result = Json.createArrayBuilder();
        for (int i = 0; i < 6 && failure != null; i++, failure = failure.getCause())
            result.add(Json.createObjectBuilder().add("class", failure.getClass().getName())
                    .add("stack", stack(failure.getStackTrace())));
        return result;
    }
    private static JsonArrayBuilder stack(StackTraceElement[] frames) {
        var result = Json.createArrayBuilder();
        for (var f : java.util.Arrays.stream(frames).limit(40).toList())
            result.add(f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber());
        return result;
    }

    public void save(Path target, Thread reviewWorker, Extras extras) throws IOException {
        if (Files.exists(target)) throw new java.nio.file.FileAlreadyExistsException(target.toString());
        var completed = new ArrayList<Path>();
        JsonObject manifest;
        synchronized (this) {
            var attempts = Json.createArrayBuilder();
            for (var scan : scans) {
                attempts.add(scan.details());
                // Once finished, this directory has no live writer. A failed partial write is not replay input.
                if (scan.outcome != null && scan.outcome.evidenceWritten()) completed.add(scan.directory());
            }
            var json = Json.createObjectBuilder().add("schema", "missing-highway-recording/1")
                    .add("pluginVersion", buildVersion).add("startedAt", started.toString())
                    .add("snapshotAt", Instant.now().toString()).add("groundTruthExhaustive", false)
                    .add("scans", attempts).add("events", Json.createArrayBuilder(events))
                    .add("droppedEvents", droppedEvents).add("annotations", Json.createArrayBuilder(annotations));
            if (reviewWorker != null) json.add("reviewWorker", Json.createObjectBuilder()
                    .add("state", reviewWorker.getState().name()).add("stack", stack(reviewWorker.getStackTrace())));
            manifest = json.build();
        }
        Path staging = Files.createTempDirectory(root, "snapshot-");
        Path archive = null;
        try {
            Files.writeString(staging.resolve("session.json"), manifest.toString());
            extras.write(staging);
            archive = Files.createTempFile(target.toAbsolutePath().getParent(), ".wayheatmap-review-", ".part");
            try (var zip = new ZipOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(archive)))) {
                add(zip, staging, staging);
                add(zip, root, baseline());
                for (Path scan : completed) add(zip, root, scan);
            }
            Files.move(archive, target);
        } finally {
            if (archive != null) Files.deleteIfExists(archive);
            remove(staging);
        }
    }
    private static void add(ZipOutputStream zip, Path base, Path dir) throws IOException {
        try (var paths = Files.walk(dir)) {
            var it = paths.filter(Files::isRegularFile).iterator();
            while (it.hasNext()) {
                Path p = it.next();
                zip.putNextEntry(new ZipEntry(base.relativize(p).toString().replace(java.io.File.separatorChar, '/')));
                Files.copy(p, zip);
                zip.closeEntry();
            }
        }
    }
    public void discard() throws IOException { remove(root); }
    private static void remove(Path directory) throws IOException {
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
