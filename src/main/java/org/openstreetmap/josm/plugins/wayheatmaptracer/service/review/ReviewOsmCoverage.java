package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Area;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.Lock;
import java.util.function.Supplier;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.gui.progress.ProgressMonitor;
import org.openstreetmap.josm.io.BoundingBoxDownloader;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.io.OsmApi;
import org.openstreetmap.josm.io.OsmTransferException;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.tools.HttpClient;

/** Session receipts for detached, explicitly requested ordinary OSM map comparisons. */
public final class ReviewOsmCoverage {
    private static final String DEFAULT_API = "https://api.openstreetmap.org";
    private static final int MAX_REQUESTS = 16;
    // Ordinary OSM map API limit. A server with a lower limit still rejects the map request.
    private static final double MAX_AREA_SQUARE_DEGREES = 0.25;
    private static final double BOUNDS_EPSILON = 1e-8;
    private static final Map<DataSet, UUID> DATASET_IDENTITIES = new WeakHashMap<>();

    public enum Reason {
        VERIFICATION_REQUIRED, NO_RECORDED_COVERAGE, ZOOM_IN, WRONG_SERVER, TRANSFER_FAILED,
        INCOMPLETE_RESPONSE, UNEXPLAINED_HIGHWAY, UNRESOLVED_CONFLICT
    }

    /** The part affected by a verification issue, in map coordinates. */
    public record Issue(Reason reason, Footprint footprint) { }

    public static final class Coverage {
        private final UUID dataset;
        private final String revision;
        private final Footprint verified;
        private final List<Issue> issues;

        private Coverage(UUID dataset, String revision, Area verified, List<Issue> issues) {
            this.dataset = dataset;
            this.revision = revision;
            this.verified = new Footprint(verified);
            this.issues = List.copyOf(issues);
        }

        public Footprint verified() { return verified; }
        public List<Issue> issues() { return issues; }

        Area verifiedFor(DataSet current, String currentRevision) {
            return dataset.equals(identity(current)) && revision.equals(currentRevision) ? verified.area() : new Area();
        }
    }

    public static final class Plan {
        private final Snapshot local;
        private final String server;
        private final List<Bounds> requests;
        private final List<Issue> issues;

        private Plan(Snapshot local, String server, List<Bounds> requests, List<Issue> issues) {
            this.local = local;
            this.server = server;
            this.requests = List.copyOf(requests);
            this.issues = List.copyOf(issues);
        }
    }

    public static final class Result {
        private final Plan plan;
        private final Coverage coverage;

        private Result(Plan plan, Area verified, List<Issue> issues) {
            this.plan = plan;
            this.coverage = new Coverage(plan.local.dataset(), plan.local.revision(), verified, issues);
        }

        public Footprint verified() { return coverage.verified(); }
        public List<Issue> issues() { return coverage.issues(); }
    }

    @FunctionalInterface
    interface MapDownload {
        DataSet read(String server, Bounds bounds, CancellationToken token) throws OsmTransferException;
    }

    private record Receipt(String server, Coverage coverage) { }
    private final Map<DataSet, Receipt> receipts = new WeakHashMap<>();
    private final Supplier<String> apiServer;
    private final MapDownload downloader;

    public ReviewOsmCoverage() {
        this(() -> OsmApi.getOsmApi().getServerUrl(), ReviewOsmCoverage::download);
    }

    ReviewOsmCoverage(Supplier<String> apiServer, MapDownload downloader) {
        this.apiServer = Objects.requireNonNull(apiServer);
        this.downloader = Objects.requireNonNull(downloader);
    }

    /** Prepare a bounded action without network I/O or access to the open layer on the download worker. */
    public Plan plan(OsmDataLayer layer, Footprint viewport, CancellationToken token) {
        Snapshot local = snapshot(layer.getDataSet(), token);
        String server = currentServer();
        var requests = new ArrayList<Bounds>();
        var issues = new ArrayList<Issue>();
        for (var source : local.sources()) {
            check(token);
            for (var bounds : ReviewScanSnapshot.clipBounds(List.of(source.bounds()), viewport)) {
                if (!sourceMatches(source.origin(), server)) issues.add(issue(Reason.WRONG_SERVER, bounds));
                else if (bounds.getArea() > MAX_AREA_SQUARE_DEGREES) issues.add(issue(Reason.ZOOM_IN, bounds));
                else if (!requests.contains(bounds)) requests.add(bounds);
            }
        }
        if (requests.size() > MAX_REQUESTS) {
            requests.clear();
            issues.add(new Issue(Reason.ZOOM_IN, viewport));
        }
        if (requests.isEmpty() && issues.isEmpty()) issues.add(new Issue(Reason.NO_RECORDED_COVERAGE, viewport));
        return new Plan(local, server, requests, issues);
    }

    /** The only network entry point. The successful responses are read and compared off the editor. */
    public Result verify(Plan plan, CancellationToken token) {
        var issues = new ArrayList<>(plan.issues);
        Area verified = new Area();
        for (var bounds : plan.requests) {
            check(token);
            Reason problem;
            if (!Objects.equals(plan.server, currentServer())) {
                problem = Reason.WRONG_SERVER;
            } else {
                try {
                    DataSet response = downloader.read(plan.server, new Bounds(bounds), token);
                    check(token);
                    problem = Objects.equals(plan.server, currentServer())
                            ? reconcile(plan.local, bounds, response, token) : Reason.WRONG_SERVER;
                } catch (ApiChangedException changed) {
                    problem = Reason.WRONG_SERVER;
                } catch (OsmTransferException failure) {
                    check(token);
                    problem = Reason.TRANSFER_FAILED;
                }
            }
            if (problem == null) verified.add(new Area(bounds.asRect()));
            else issues.add(issue(problem, bounds));
        }
        check(token);
        for (var problem : issues) verified.subtract(problem.footprint().area());
        return new Result(plan, verified, issues);
    }

    /** Publishes only into the captured dataset and matching revision, without touching editor state. */
    public boolean accept(OsmDataLayer layer, Result result, CancellationToken token) {
        DataSet data = layer.getDataSet();
        Lock lock = data.getReadLock();
        lock.lock();
        try {
            Snapshot current = snapshot(data, token);
            check(token);
            if (!current.dataset().equals(result.plan.local.dataset())
                    || !current.revision().equals(result.plan.local.revision())
                    || !Objects.equals(result.plan.server, currentServer())) return false;
            synchronized (receipts) {
                var old = receipts.get(data);
                var verified = result.coverage.verified().area();
                var issues = new ArrayList<Issue>();
                if (sameReceipt(old, current, result.plan.server)) {
                    Area next = verified;
                    verified = old.coverage.verified().area();
                    verified.add(next);
                    for (var issue : old.coverage.issues()) {
                        var unresolved = issue.footprint().area();
                        unresolved.subtract(next);
                        if (!unresolved.isEmpty()) issues.add(new Issue(issue.reason(), new Footprint(unresolved)));
                    }
                }
                issues.addAll(result.issues());
                for (var issue : result.issues()) verified.subtract(issue.footprint().area());
                receipts.put(data, new Receipt(result.plan.server,
                        new Coverage(current.dataset(), current.revision(), verified, issues)));
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** Retrieves a detached session proof without consulting the server. */
    public Coverage coverage(OsmDataLayer layer, CancellationToken token) {
        var current = snapshot(layer.getDataSet(), token);
        String server = currentServer();
        synchronized (receipts) {
            var previous = receipts.get(layer.getDataSet());
            if (sameReceipt(previous, current, server)) return previous.coverage;
        }
        return new Coverage(current.dataset(), current.revision(), new Area(), List.of());
    }

    private static boolean sameReceipt(Receipt receipt, Snapshot current, String server) {
        return receipt != null && Objects.equals(receipt.server, server) && receipt.coverage.revision.equals(current.revision());
    }

    private static Issue issue(Reason reason, Bounds bounds) {
        return new Issue(reason, new Footprint(new Area(bounds.asRect())));
    }

    private static Reason reconcile(Snapshot local, Bounds request, DataSet response, CancellationToken token) {
        if (response == null || response.getRemark() != null && !response.getRemark().isBlank()
                || response.getDataSourceBounds().stream().noneMatch(bounds -> sameBounds(request, bounds)))
            return Reason.INCOMPLETE_RESPONSE;
        var remote = snapshot(response, token);
        for (var serverWay : remote.ways().values()) {
            check(token);
            if (serverWay.relationStub()) continue;
            if (serverWay.incomplete() || serverWay.deleted() || serverWay.id() <= 0 || serverWay.version() <= 0
                    || !serverWay.validNodes()) return Reason.INCOMPLETE_RESPONSE;
            if (!serverWay.highway()) continue;
            var localWay = local.ways().get(serverWay.id());
            if (local.hasConflict(serverWay) || localWay != null && local.hasConflict(localWay)) return Reason.UNRESOLVED_CONFLICT;
            if (localWay == null || !localWay.accountsFor(serverWay)) return Reason.UNEXPLAINED_HIGHWAY;
        }
        for (var localWay : local.ways().values()) {
            check(token);
            // The map API can omit a crossing way with no node inside the box. Such a locally
            // known crossing remains comparison evidence and is included by the scan snapshot.
            if (!localWay.highway() || localWay.deleted() || !localWay.hasNodeIn(request)) continue;
            if (local.hasConflict(localWay)) return Reason.UNRESOLVED_CONFLICT;
            if (localWay.id() <= 0 || localWay.modified() || localWay.nodes().stream().anyMatch(NodeState::modified)) continue;
            var serverWay = remote.ways().get(localWay.id());
            if (serverWay == null || !serverWay.highway()) return Reason.UNEXPLAINED_HIGHWAY;
        }
        return null;
    }

    private static boolean sameBounds(Bounds a, Bounds b) {
        return !b.crosses180thMeridian() && Math.abs(a.getMinLat() - b.getMinLat()) < BOUNDS_EPSILON
                && Math.abs(a.getMaxLat() - b.getMaxLat()) < BOUNDS_EPSILON
                && Math.abs(a.getMinLon() - b.getMinLon()) < BOUNDS_EPSILON
                && Math.abs(a.getMaxLon() - b.getMaxLon()) < BOUNDS_EPSILON;
    }

    private record RecordedSource(Bounds bounds, String origin) { }

    private record NodeState(long id, int version, LatLon coordinate, boolean modified, boolean incomplete, boolean deleted) {
        boolean valid() { return coordinate != null && coordinate.isValid() && !incomplete && !deleted; }
    }

    private record WayState(long id, int version, boolean highway, Map<String, String> tags,
            boolean modified, boolean incomplete, boolean deleted, boolean relationStub, List<NodeState> nodes) {
        boolean validNodes() { return nodes.size() >= 2 && nodes.stream().allMatch(NodeState::valid); }

        boolean hasNodeIn(Bounds bounds) {
            return nodes.stream().anyMatch(node -> node.coordinate() != null && bounds.contains(node.coordinate()));
        }

        boolean accountsFor(WayState server) {
            if (incomplete || version != server.version()) return false;
            if (deleted) return modified;
            if (!validNodes()) return false;
            if (!modified && (!tags.equals(server.tags()) || nodes.size() != server.nodes().size())) return false;
            var serverNodes = new java.util.HashMap<Long, NodeState>();
            for (var node : server.nodes()) serverNodes.put(node.id(), node);
            for (int i = 0; i < nodes.size(); i++) {
                var local = nodes.get(i);
                if (!modified && server.nodes().get(i).id() != local.id()) return false;
                var remote = serverNodes.get(local.id());
                if (remote != null && (remote.version() != local.version()
                        || !Objects.equals(remote.coordinate(), local.coordinate()) && !local.modified())) return false;
            }
            return true;
        }
    }

    private record Snapshot(UUID dataset, String revision, List<RecordedSource> sources, Map<Long, WayState> ways,
            Set<Long> wayConflicts, Set<Long> nodeConflicts) {
        boolean hasConflict(WayState way) {
            return wayConflicts.contains(way.id()) || way.nodes().stream().anyMatch(node -> nodeConflicts.contains(node.id()));
        }
    }

    static String revision(DataSet data, CancellationToken token) { return snapshot(data, token).revision(); }

    private static Snapshot snapshot(DataSet data, CancellationToken token) {
        Lock lock = data.getReadLock();
        lock.lock();
        try {
            check(token);
            var sources = data.getDataSources().stream()
                    .map(source -> new RecordedSource(new Bounds(source.bounds), source.origin))
                    .sorted(Comparator.comparing(RecordedSource::toString)).toList();
            var ways = new TreeMap<Long, WayState>();
            for (var way : data.getWays()) {
                check(token);
                var nodes = way.getNodes().stream().map(node -> new NodeState(node.getUniqueId(), node.getVersion(),
                        node.getCoor(), node.isModified(), node.isIncomplete(), node.isDeleted())).toList();
                boolean stub = way.isIncomplete() && nodes.isEmpty() && !way.hasKeys()
                        && way.getReferrers().stream().anyMatch(referrer -> referrer instanceof Relation && !referrer.isDeleted());
                ways.put(way.getUniqueId(), new WayState(way.getUniqueId(), way.getVersion(), way.hasKey("highway"),
                        new TreeMap<>(way.getKeys()), way.isModified(), way.isIncomplete(), way.isDeleted(), stub, nodes));
            }
            var wayConflicts = new TreeSet<Long>();
            var nodeConflicts = new TreeSet<Long>();
            for (var conflict : data.getConflicts()) {
                var primitive = conflict.getMy();
                if (primitive instanceof Way) wayConflicts.add(primitive.getUniqueId());
                else if (primitive instanceof Node) nodeConflicts.add(primitive.getUniqueId());
            }
            var dataset = identity(data);
            String revision = digest(dataset, sources, ways, wayConflicts, nodeConflicts);
            return new Snapshot(dataset, revision, sources, java.util.Collections.unmodifiableMap(ways),
                    Set.copyOf(wayConflicts), Set.copyOf(nodeConflicts));
        } finally {
            lock.unlock();
        }
    }

    private static UUID identity(DataSet data) {
        synchronized (DATASET_IDENTITIES) {
            return DATASET_IDENTITIES.computeIfAbsent(data, unused -> UUID.randomUUID());
        }
    }

    private static String digest(UUID dataset, List<RecordedSource> sources, Map<Long, WayState> ways,
            Set<Long> wayConflicts, Set<Long> nodeConflicts) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var output = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                output.writeLong(dataset.getMostSignificantBits());
                output.writeLong(dataset.getLeastSignificantBits());
                output.writeInt(sources.size());
                for (var source : sources) {
                    var bounds = source.bounds();
                    output.writeDouble(bounds.getMinLon());
                    output.writeDouble(bounds.getMinLat());
                    output.writeDouble(bounds.getMaxLon());
                    output.writeDouble(bounds.getMaxLat());
                    output.writeBoolean(source.origin() != null);
                    if (source.origin() != null) writeString(output, source.origin());
                }
                output.writeInt(ways.size());
                for (var way : ways.values()) {
                    output.writeLong(way.id());
                    output.writeInt(way.version());
                    output.writeBoolean(way.modified());
                    output.writeBoolean(way.incomplete());
                    output.writeBoolean(way.deleted());
                    output.writeBoolean(way.relationStub());
                    output.writeInt(way.tags().size());
                    for (var tag : way.tags().entrySet()) {
                        writeString(output, tag.getKey());
                        writeString(output, tag.getValue());
                    }
                    output.writeInt(way.nodes().size());
                    for (var node : way.nodes()) {
                        output.writeLong(node.id());
                        output.writeInt(node.version());
                        output.writeBoolean(node.modified());
                        output.writeBoolean(node.incomplete());
                        output.writeBoolean(node.deleted());
                        output.writeBoolean(node.coordinate() != null);
                        if (node.coordinate() != null) {
                            output.writeDouble(node.coordinate().lon());
                            output.writeDouble(node.coordinate().lat());
                        }
                    }
                }
                writeIds(output, wayConflicts);
                writeIds(output, nodeConflicts);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeString(DataOutputStream output, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static void writeIds(DataOutputStream output, Set<Long> ids) throws IOException {
        output.writeInt(ids.size());
        for (long id : ids) output.writeLong(id);
    }

    private String currentServer() { return normalizeServer(apiServer.get()); }

    private static boolean sourceMatches(String origin, String server) {
        if (server == null) return false;
        String recorded = normalizeServer(origin);
        if (recorded != null) return recorded.equals(server);
        // JOSM's ordinary OSM response generally records the bounding box without a server URL.
        // Unknown origins are only candidates for explicit verification against the default OSM API.
        return DEFAULT_API.equals(server) && (origin == null || !origin.contains("://"));
    }

    private static String normalizeServer(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            URI uri = URI.create(url.strip());
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) return null;
            return uri.getScheme() + "://" + uri.getRawAuthority().toLowerCase(java.util.Locale.ROOT)
                    + uri.getPath().replaceFirst("/api(?:/0\\.6)?/?$", "").replaceFirst("/+$", "");
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static DataSet download(String server, Bounds bounds, CancellationToken token) throws OsmTransferException {
        var osm = new BoundingBoxDownloader(bounds) {
            @Override
            protected void adaptRequest(HttpClient client) {
                var url = client.getURL();
                if (!Objects.equals(server, normalizeServer(url.getProtocol() + "://" + url.getAuthority()
                        + url.getPath().replaceFirst("/map$", "")))) throw new ApiChangedException();
                client.setMaxRedirects(0);
            }

            @Override
            public boolean considerAsFullDownload() {
                return false; // Preserve what the reply actually contained.
            }

            @Override
            protected DataSet parseDataSet(InputStream stream, ProgressMonitor monitor) throws IllegalDataException {
                if (activeConnection == null || activeConnection.getResponse().getResponseCode() != 200
                        || activeConnection.getResponse().getHeaderField("Content-Range") != null) return null;
                return super.parseDataSet(stream, monitor);
            }
        };
        try (var registration = token.onCancellation(osm::cancel)) {
            check(token);
            return osm.parseOsm(NullProgressMonitor.INSTANCE);
        }
    }

    private static final class ApiChangedException extends RuntimeException { }

    private static void check(CancellationToken token) {
        if (token.isCancelled()) throw new CancellationException();
    }
}
