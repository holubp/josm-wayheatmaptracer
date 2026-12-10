package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.EventQueue;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.TimeUnit;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.*;
import org.openstreetmap.josm.io.OsmWriter;

/** Local, non-exhaustive evidence of edits to one chosen dataset. No network access. */
public final class ReviewOsmEvidence {
    private ReviewOsmEvidence() { }
    /** Geographic bounding box for a small affected segment, in degrees. */
    public record Extent(double minLon, double minLat, double maxLon, double maxLat) { }
    private record Point(double lon, double lat) { }
    private record Item(String type, long id, int version, boolean deleted, boolean modified, boolean incomplete,
                        Map<String,String> tags, List<String> members, List<List<Point>> geometry) { }
    /** Immutable comparison state; the OSM file is written independently. */
    public static final class Snapshot {
        private final DataSet identity;
        private final Map<String,Item> items;
        private final List<Extent> bounds;
        private Snapshot(DataSet identity, Map<String,Item> items, List<Extent> bounds) { this.identity = identity; this.items = Map.copyOf(items); this.bounds = List.copyOf(bounds); }
        /** Records incomplete and deleted objects because JOSM readers can omit their known state. */
        public void writeIncompleteJson(Path path) throws IOException {
            try (BufferedWriter out = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                out.write("{\"schema\":1,\"incomplete\":["); boolean first = true;
                for (Item item : new TreeMap<>(items).values()) if (item.incomplete || item.deleted) {
                    if (!first) out.write(','); first = false;
                    out.write("{\"type\":"+quote(item.type)+",\"id\":"+item.id+",\"version\":"+item.version+",\"incomplete\":"+item.incomplete+",\"deleted\":"+item.deleted+",\"modified\":"+item.modified+",\"tags\":{");
                    boolean firstTag = true;
                    for (var entry : new TreeMap<>(item.tags).entrySet()) { if (!firstTag) out.write(','); firstTag = false; out.write(quote(entry.getKey())+":"+quote(entry.getValue())); }
                    out.write("},\"members\":["); boolean firstMember = true;
                    for (String member : item.members) { if (!firstMember) out.write(','); firstMember = false; out.write(quote(member)); }
                    out.write("],\"geometry\":["); boolean firstLine = true;
                    for (List<Point> line : item.geometry) { if (!firstLine) out.write(','); firstLine = false; out.write('['); boolean firstPoint = true;
                        for (Point point : line) { if (!firstPoint) out.write(','); firstPoint = false; out.write("["+point.lon+","+point.lat+"]"); } out.write(']'); }
                    out.write("]}");
                }
                out.write("]}\n");
            }
        }
    }
    /** Delta is descriptive, not an exhaustive ground-truth inventory. */
    public static final class Delta {
        private final List<String> changes;
        private final List<Extent> extents;
        private final boolean boundsChanged;
        private final boolean extentsTruncated;
        private Delta(List<String> changes, List<Extent> extents, boolean boundsChanged, boolean extentsTruncated) {
            this.changes = List.copyOf(changes); this.extents = List.copyOf(extents); this.boundsChanged = boundsChanged; this.extentsTruncated = extentsTruncated;
        }
        public List<Extent> extents() { return extents; }
        public boolean extentsTruncated() { return extentsTruncated; }
        public void writeJson(Path path) throws IOException {
            try (BufferedWriter out = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                out.write("{\"schema\":1,\"semantics\":\"non_exhaustive_local_dataset_comparison\",\"download_bounds_changed\":" + boundsChanged + ",\"extents_truncated\":" + extentsTruncated + ",\"changes\":[");
                out.write(String.join(",", changes)); out.write("],\"extents\":[");
                boolean first = true;
                for (Extent e : extents) { if (!first) out.write(','); first = false;
                    out.write("{\"minLon\":"+e.minLon+",\"minLat\":"+e.minLat+",\"maxLon\":"+e.maxLon+",\"maxLat\":"+e.maxLat+"}"); }
                out.write("]}\n");
            }
        }
    }
    /** The dataset could not be locked within the export time limit. */
    public static final class Busy extends IOException {
        public Busy() { super("OSM dataset is busy"); }
    }
    /** Capture under the dataset read lock; call on a worker thread. */
    public static Snapshot capture(DataSet data, Path targetOsm) throws IOException {
        checkCaptureArguments(data, targetOsm);
        Lock lock = data.getReadLock();
        lock.lock();
        try { return captureLocked(data, targetOsm); }
        finally { lock.unlock(); }
    }
    /** Capture for export, allowing at most two seconds to acquire the read lock. */
    public static Snapshot captureForExport(DataSet data, Path targetOsm) throws IOException {
        return captureForExport(data, targetOsm, 2000);
    }
    static Snapshot captureForExport(DataSet data, Path targetOsm, long timeoutMillis) throws IOException {
        checkCaptureArguments(data, targetOsm);
        Lock lock = data.getReadLock();
        try {
            if (!lock.tryLock(timeoutMillis, TimeUnit.MILLISECONDS)) throw new Busy();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for OSM dataset", ex);
        }
        try { return captureLocked(data, targetOsm); }
        finally { lock.unlock(); }
    }
    private static void checkCaptureArguments(DataSet data, Path targetOsm) {
        Objects.requireNonNull(data);
        Objects.requireNonNull(targetOsm);
        if (EventQueue.isDispatchThread()) throw new IllegalStateException("OSM evidence capture must run off the EDT");
    }
    private static Snapshot captureLocked(DataSet data, Path targetOsm) throws IOException {
            Map<String,Item> items = new TreeMap<>();
            for (OsmPrimitive p : data.allPrimitives()) {
                String type = p.getType().getAPIName();
                List<String> members = new ArrayList<>();
                if (p instanceof Way w) for (Node n : w.getNodes()) members.add("node/"+n.getUniqueId());
                if (p instanceof Relation r) for (RelationMember m : r.getMembers()) members.add(m.getType().getAPIName()+"/"+m.getUniqueId()+"/"+m.getRole());
                List<List<Point>> geometry = geometry(p);
                items.put(type+"/"+p.getUniqueId(), new Item(type,p.getUniqueId(),p.getVersion(),p.isDeleted(),p.isModified(),p.isIncomplete(),Map.copyOf(p.getKeys()),List.copyOf(members),geometry));
            }
            List<Extent> bounds = new ArrayList<>();
            for (Bounds b : data.getDataSourceBounds()) bounds.add(new Extent(b.getMinLon(),b.getMinLat(),b.getMaxLon(),b.getMaxLat()));
            try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(targetOsm, StandardCharsets.UTF_8))) {
                EvidenceWriter writer = new EvidenceWriter(out); writer.write(data);
                if (out.checkError()) throw new IOException("Failed to write OSM evidence");
            }
            return new Snapshot(data, items, bounds);
    }
    private static final class EvidenceWriter extends OsmWriter {
        EvidenceWriter(PrintWriter out) { super(out, false, "0.6"); }
        @Override protected boolean shouldWrite(OsmPrimitive p) { return true; }
        @Override public void writeDataSources(DataSet data) {
            for (Bounds b : data.getDataSourceBounds()) out.printf(Locale.ROOT,"  <bounds minlat='%s' minlon='%s' maxlat='%s' maxlon='%s' />%n",b.getMinLat(),b.getMinLon(),b.getMaxLat(),b.getMaxLon());
        }
    }
    private static List<List<Point>> geometry(OsmPrimitive p) {
        List<List<Point>> result = new ArrayList<>();
        if (p instanceof Node n) { Point pt = point(n); if (pt != null) result.add(List.of(pt)); }
        if (p instanceof Way w) {
            List<Point> run = new ArrayList<>();
            for (Node n : w.getNodes()) { Point pt = point(n); if (pt == null) { if (!run.isEmpty()) result.add(List.copyOf(run)); run.clear(); } else run.add(pt); }
            if (!run.isEmpty()) result.add(List.copyOf(run));
        }
        return List.copyOf(result);
    }
    private static Point point(Node n) { LatLon c = n.getCoor(); return c == null || !Double.isFinite(c.lat()) || !Double.isFinite(c.lon()) ? null : new Point(c.lon(),c.lat()); }
    /** Compares keyed snapshots; positive-ID additions may be downloads or imports. */
    public static Delta compare(Snapshot before, Snapshot after) {
        Objects.requireNonNull(before);
        Objects.requireNonNull(after);
        if (before.identity != after.identity) throw new IllegalArgumentException("Snapshots must come from the same dataset");
        Set<String> keys = new TreeSet<>(before.items.keySet());
        keys.addAll(after.items.keySet());
        Set<String> changedGeometry = new HashSet<>();
        for (String key : keys) {
            Item a = before.items.get(key), b = after.items.get(key);
            if ((a == null || b == null || !a.geometry.equals(b.geometry)) && !key.startsWith("relation/")) changedGeometry.add(key);
        }
        Set<String> affectedRelations = affectedRelations(before, after, changedGeometry);
        List<String> changes = new ArrayList<>();
        ExtentCollector extents = new ExtentCollector();
        for (String key : keys) {
            Item a = before.items.get(key), b = after.items.get(key);
            boolean indirect = affectedRelations.contains(key);
            if (Objects.equals(a, b) && !indirect) continue;
            Item x = b == null ? a : b;
            List<String> kinds = new ArrayList<>();
            if (a == null) {
                if (x.id < 0) kinds.add("local_addition");
                else {
                    kinds.add("positive_id_appearance_uncertain_download_or_import");
                    if (x.modified) kinds.add("observed_modified_baseline_unavailable");
                    if (x.deleted) kinds.add("observed_deleted_baseline_unavailable");
                }
            }
            else if (b == null) kinds.add("removed_from_dataset_uncertain");
            else {
                if (a.deleted != b.deleted) kinds.add(b.deleted ? "deletion" : "undeletion");
                if (!a.tags.equals(b.tags)) kinds.add("tags");
                if (!a.members.equals(b.members)) kinds.add("membership");
                if (!a.geometry.equals(b.geometry)) kinds.add("geometry");
                if (a.version != b.version) kinds.add("version_changed_origin_uncertain");
                if (a.modified != b.modified || a.incomplete != b.incomplete) kinds.add("state");
            }
            if (indirect) kinds.add("member_geometry");
            changes.add("{\"type\":\"" + x.type + "\",\"id\":" + x.id + ",\"kinds\":[" + kinds.stream().map(k -> "\""+k+"\"").reduce((u,v)->u+","+v).orElse("") + "]}");
            // New positive IDs, removals and version changes can be downloads or imports.
            boolean local = a == null ? x.id < 0 || x.modified || x.deleted : b != null && a.version == b.version;
            if (!local) continue;
            if (x.type.equals("relation")) {
                if (a == null && (x.modified || x.deleted)) extents.addRelation(after, key);
                continue;
            }
            if (a == null) extents.addGeometry(b.geometry);
            else if (x.type.equals("node")) {
                if (!a.geometry.equals(b.geometry) || !a.tags.equals(b.tags) || a.deleted != b.deleted) {
                    extents.addGeometry(a.geometry); extents.addGeometry(b.geometry);
                }
            } else if (!a.geometry.equals(b.geometry)) {
                extents.addChangedSegments(a.geometry, b.geometry);
            } else if (!a.tags.equals(b.tags) || a.deleted != b.deleted || !a.members.equals(b.members)) {
                extents.addGeometry(a.geometry);
            }
        }
        return new Delta(changes, extents.boxes, !before.bounds.equals(after.bounds), extents.truncated);
    }

    private static Set<String> affectedRelations(Snapshot before, Snapshot after, Set<String> changed) {
        Map<String, Set<String>> parents = new HashMap<>();
        for (Snapshot snapshot : List.of(before, after)) {
            for (var entry : snapshot.items.entrySet()) {
                if (!entry.getKey().startsWith("relation/")) continue;
                for (String member : entry.getValue().members) {
                    int role = member.indexOf('/', member.indexOf('/') + 1);
                    if (role >= 0) parents.computeIfAbsent(member.substring(0, role), k -> new HashSet<>()).add(entry.getKey());
                }
            }
        }
        Set<String> affected = new HashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>(changed);
        while (!queue.isEmpty()) for (String parent : parents.getOrDefault(queue.remove(), Set.of())) {
            if (affected.add(parent)) queue.add(parent);
        }
        return affected;
    }

    private record Segment(Point a, Point b) { }
    private static final class ExtentCollector {
        private static final int LIMIT = 4096;
        private final List<Extent> boxes = new ArrayList<>();
        private boolean truncated;
        void addRelation(Snapshot snapshot, String root) {
            ArrayDeque<String> pending = new ArrayDeque<>();
            Set<String> visited = new HashSet<>();
            pending.add(root);
            while (!pending.isEmpty()) {
                String key = pending.remove();
                if (!visited.add(key)) continue;
                if (visited.size() > LIMIT || boxes.size() >= LIMIT) { truncated = true; break; }
                Item item = snapshot.items.get(key);
                if (item == null) continue;
                addGeometry(item.geometry);
                if (item.type.equals("relation")) for (String member : item.members) {
                    int role = member.indexOf('/', member.indexOf('/') + 1);
                    if (role >= 0) pending.add(member.substring(0, role));
                }
            }
        }
        void addChangedSegments(List<List<Point>> before, List<List<Point>> after) {
            Set<Segment> a = segments(before), b = segments(after);
            for (Segment segment : a) if (!b.contains(segment)) addSegment(segment.a, segment.b);
            for (Segment segment : b) if (!a.contains(segment)) addSegment(segment.a, segment.b);
        }
        private static Set<Segment> segments(List<List<Point>> geometry) {
            Set<Segment> result = new LinkedHashSet<>();
            for (List<Point> line : geometry) for (int i = 1; i < line.size(); i++) result.add(new Segment(line.get(i - 1), line.get(i)));
            return result;
        }
        void addGeometry(List<List<Point>> geometry) {
            for (List<Point> line : geometry) {
                if (line.size() == 1) addBox(line.get(0), line.get(0));
                for (int i = 1; i < line.size(); i++) addSegment(line.get(i-1), line.get(i));
            }
        }
        private void addSegment(Point a, Point b) {
            double dx = b.lon - a.lon;
            if (dx > 180) dx -= 360;
            if (dx < -180) dx += 360;
            int count = (int) Math.ceil(Math.max(Math.abs(a.lat-b.lat), Math.abs(dx)) / .005);
            if (count > 10) { truncated = true; addBox(a, a); addBox(b, b); return; }
            count = Math.max(1, count);
            for (int i=0; i<count; i++) {
                double t1=(double)i/count, t2=(double)(i+1)/count;
                double lon1=a.lon+dx*t1, lon2=a.lon+dx*t2;
                double lat1=a.lat+(b.lat-a.lat)*t1, lat2=a.lat+(b.lat-a.lat)*t2;
                double boundary=dx > 0 ? 180 : -180;
                if ((dx > 0 && lon1 < boundary && lon2 > boundary)
                        || (dx < 0 && lon1 > boundary && lon2 < boundary)) {
                    double t=(boundary-a.lon)/dx;
                    double lat=a.lat+(b.lat-a.lat)*t;
                    addBox(new Point(normalize(lon1),lat1),new Point(boundary,lat));
                    addBox(new Point(-boundary,lat),new Point(normalize(lon2),lat2));
                } else {
                    double n1=normalize(lon1), n2=normalize(lon2);
                    if (Math.abs(n1-n2)>180) {
                        if (Math.abs(n1)==180) n1=-n1;
                        if (Math.abs(n2)==180) n2=-n2;
                    }
                    addBox(new Point(n1,lat1),new Point(n2,lat2));
                }
            }
        }
        private double normalize(double lon) { return lon > 180 ? lon - 360 : lon < -180 ? lon + 360 : lon; }
        private void addBox(Point a, Point b) {
            if (boxes.size() >= LIMIT) { truncated = true; return; }
            double pad=.0003;
            boxes.add(new Extent(Math.max(-180,Math.min(a.lon,b.lon)-pad),Math.max(-90,Math.min(a.lat,b.lat)-pad),Math.min(180,Math.max(a.lon,b.lon)+pad),Math.min(90,Math.max(a.lat,b.lat)+pad)));
        }
    }
    private static String quote(String value) {
        StringBuilder b = new StringBuilder("\"");
        for (int i=0;i<value.length();i++) { char c=value.charAt(i); switch (c) {
            case '\\': b.append("\\\\"); break;
            case '"': b.append("\\\""); break;
            case '\n': b.append("\\n"); break;
            case '\r': b.append("\\r"); break;
            case '\t': b.append("\\t"); break;
            default: if (c < 32) b.append(String.format(Locale.ROOT,"\\u%04x",(int)c)); else b.append(c);
        } }
        return b.append('"').toString();
    }
}
