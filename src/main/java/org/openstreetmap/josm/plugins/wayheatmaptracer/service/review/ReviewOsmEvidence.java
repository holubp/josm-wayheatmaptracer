package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.EventQueue;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.Lock;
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
        private Delta(List<String> changes, List<Extent> extents, boolean boundsChanged) {
            this.changes = List.copyOf(changes); this.extents = List.copyOf(extents); this.boundsChanged = boundsChanged;
        }
        public List<Extent> extents() { return extents; }
        public void writeJson(Path path) throws IOException {
            try (BufferedWriter out = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                out.write("{\"schema\":1,\"semantics\":\"non_exhaustive_local_dataset_comparison\",\"download_bounds_changed\":" + boundsChanged + ",\"changes\":[");
                out.write(String.join(",", changes)); out.write("],\"extents\":[");
                boolean first = true;
                for (Extent e : extents) { if (!first) out.write(','); first = false;
                    out.write("{\"minLon\":"+e.minLon+",\"minLat\":"+e.minLat+",\"maxLon\":"+e.maxLon+",\"maxLat\":"+e.maxLat+"}"); }
                out.write("]}\n");
            }
        }
    }
    /** Capture under the dataset read lock; call on a worker thread. */
    public static Snapshot capture(DataSet data, Path targetOsm) throws IOException {
        Objects.requireNonNull(data); Objects.requireNonNull(targetOsm);
        if (EventQueue.isDispatchThread()) throw new IllegalStateException("OSM evidence capture must run off the EDT");
        Lock lock = data.getReadLock(); lock.lock();
        try {
            Map<String,Item> items = new TreeMap<>();
            for (OsmPrimitive p : data.allPrimitives()) {
                String type = p.getType().getAPIName();
                List<String> members = new ArrayList<>();
                if (p instanceof Way w) for (Node n : w.getNodes()) members.add("node/"+n.getUniqueId());
                if (p instanceof Relation r) for (RelationMember m : r.getMembers()) members.add(m.getType().getAPIName()+"/"+m.getUniqueId()+"/"+m.getRole());
                List<List<Point>> geometry = geometry(p, new HashSet<>());
                items.put(type+"/"+p.getUniqueId(), new Item(type,p.getUniqueId(),p.getVersion(),p.isDeleted(),p.isModified(),p.isIncomplete(),Map.copyOf(p.getKeys()),List.copyOf(members),geometry));
            }
            List<Extent> bounds = new ArrayList<>();
            for (Bounds b : data.getDataSourceBounds()) bounds.add(new Extent(b.getMinLon(),b.getMinLat(),b.getMaxLon(),b.getMaxLat()));
            try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(targetOsm, StandardCharsets.UTF_8))) {
                EvidenceWriter writer = new EvidenceWriter(out); writer.write(data);
                if (out.checkError()) throw new IOException("Failed to write OSM evidence");
            }
            return new Snapshot(data, items, bounds);
        } finally { lock.unlock(); }
    }
    private static final class EvidenceWriter extends OsmWriter {
        EvidenceWriter(PrintWriter out) { super(out, false, "0.6"); }
        @Override protected boolean shouldWrite(OsmPrimitive p) { return true; }
        @Override public void writeDataSources(DataSet data) {
            for (Bounds b : data.getDataSourceBounds()) out.printf(Locale.ROOT,"  <bounds minlat='%s' minlon='%s' maxlat='%s' maxlon='%s' />%n",b.getMinLat(),b.getMinLon(),b.getMaxLat(),b.getMaxLon());
        }
    }
    private static List<List<Point>> geometry(OsmPrimitive p, Set<String> seen) {
        String key = p.getType().getAPIName()+"/"+p.getUniqueId();
        if (!seen.add(key)) return List.of();
        List<List<Point>> result = new ArrayList<>();
        if (p instanceof Node n) { Point pt = point(n); if (pt != null) result.add(List.of(pt)); }
        if (p instanceof Way w) {
            List<Point> run = new ArrayList<>();
            for (Node n : w.getNodes()) { Point pt = point(n); if (pt == null) { if (!run.isEmpty()) result.add(List.copyOf(run)); run.clear(); } else run.add(pt); }
            if (!run.isEmpty()) result.add(List.copyOf(run));
        }
        if (p instanceof Relation r) for (RelationMember m : r.getMembers()) result.addAll(geometry(m.getMember(), seen));
        return List.copyOf(result);
    }
    private static Point point(Node n) { LatLon c = n.getCoor(); return c == null || !Double.isFinite(c.lat()) || !Double.isFinite(c.lon()) ? null : new Point(c.lon(),c.lat()); }
    /** Compares keyed snapshots; positive-ID additions may be downloads or imports. */
    public static Delta compare(Snapshot before, Snapshot after) {
        Objects.requireNonNull(before); Objects.requireNonNull(after);
        if (before.identity != after.identity) throw new IllegalArgumentException("Snapshots must come from the same dataset");
        Set<String> keys = new TreeSet<>(before.items.keySet()); keys.addAll(after.items.keySet());
        List<String> changes = new ArrayList<>(); List<Extent> boxes = new ArrayList<>();
        for (String key : keys) {
            Item a = before.items.get(key), b = after.items.get(key); if (Objects.equals(a,b)) continue;
            Item x = b == null ? a : b;
            List<String> kinds = new ArrayList<>();
            if (a == null) kinds.add(x.id < 0 ? "local_addition" : "positive_id_appearance_uncertain_download_or_import");
            else if (b == null) kinds.add("removed_from_dataset_uncertain");
            else {
                if (a.deleted != b.deleted) kinds.add(b.deleted ? "deletion" : "undeletion");
                if (!a.tags.equals(b.tags)) kinds.add("tags");
                if (!a.members.equals(b.members)) kinds.add("membership");
                if (!a.geometry.equals(b.geometry)) kinds.add("geometry");
                if (a.version != b.version) kinds.add("version_changed_origin_uncertain");
                if (a.modified != b.modified || a.incomplete != b.incomplete) kinds.add("state");
            }
            changes.add("{\"type\":\""+x.type+"\",\"id\":"+x.id+",\"kinds\":["+kinds.stream().map(k -> "\""+k+"\"").reduce((u,v)->u+","+v).orElse("")+"]}");
            if (a != null) addExtents(boxes,a.geometry); if (b != null) addExtents(boxes,b.geometry);
        }
        return new Delta(changes, boxes, !before.bounds.equals(after.bounds));
    }
    private static void addExtents(List<Extent> boxes, List<List<Point>> geometry) {
        for (List<Point> line : geometry) {
            if (line.size() == 1) addBox(boxes,line.get(0),line.get(0));
            for (int i=1;i<line.size();i++) {
                Point a=line.get(i-1), b=line.get(i);
                int count=(int)Math.ceil(Math.max(Math.abs(a.lat-b.lat),Math.abs(a.lon-b.lon))/.005);
                if (count > 10000) throw new IllegalArgumentException("Affected segment too long for bounded imagery extents");
                count=Math.max(1,count);
                for (int j=0;j<count;j++) addBox(boxes, interpolate(a,b,(double)j/count),interpolate(a,b,(double)(j+1)/count));
            }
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
    private static Point interpolate(Point a, Point b, double t) { return new Point(a.lon+(b.lon-a.lon)*t,a.lat+(b.lat-a.lat)*t); }
    private static void addBox(List<Extent> boxes, Point a, Point b) {
        double pad=.0003;
        boxes.add(new Extent(Math.max(-180,Math.min(a.lon,b.lon)-pad),Math.max(-90,Math.min(a.lat,b.lat)-pad),Math.min(180,Math.max(a.lon,b.lon)+pad),Math.min(90,Math.max(a.lat,b.lat)+pad)));
    }
}
