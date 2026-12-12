package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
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
    private static final int MAX_REQUESTS = 16;
    // Ordinary OSM map API limit. A server with a lower limit still rejects the map request.
    private static final double MAX_AREA_SQUARE_DEGREES = 0.25;
    private static final double BOUNDS_EPSILON = 1e-8;
    private static final Map<DataSet, UUID> DATASET_IDENTITIES = new WeakHashMap<>();

    public enum Reason {
        VERIFICATION_REQUIRED, NO_RECORDED_COVERAGE, ZOOM_IN, WRONG_SERVER, TRANSFER_FAILED,
        INCOMPLETE_RESPONSE, UNEXPLAINED_HIGHWAY, UNRESOLVED_CONFLICT, NO_MATCHING_OSM_EVIDENCE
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

    /** Opaque identity for owner-thread checks during live scan publication. */
    public static final class ApiIdentity {
        private final String server;

        private ApiIdentity(String server) { this.server = server; }

        @Override public boolean equals(Object other) {
            return other instanceof ApiIdentity identity && Objects.equals(server, identity.server);
        }

        @Override public int hashCode() { return Objects.hashCode(server); }

        @Override public String toString() { return "ApiIdentity[redacted]"; }
    }

    private record Request(Bounds bounds, boolean witnessRequired) { }

    public static final class Plan {
        private final Snapshot local;
        private final String server;
        private final List<Request> requests;
        private final List<Issue> issues;

        private Plan(Snapshot local, String server, List<Request> requests, List<Issue> issues) {
            this.local = local;
            this.server = server;
            this.requests = List.copyOf(requests);
            this.issues = List.copyOf(issues);
        }

        /** Opaque API binding established when the detached request was planned. */
        public ApiIdentity apiIdentity() { return new ApiIdentity(server); }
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
        return plan(layer, viewport, token, false);
    }

    /** Empty only when the current receipt is sufficient to start scanning without any reads. */
    public Optional<Plan> planForScan(OsmDataLayer layer, Footprint viewport, CancellationToken token) {
        var plan = plan(layer, viewport, token, true);
        return plan.requests.isEmpty() && plan.issues.isEmpty() ? Optional.empty() : Optional.of(plan);
    }

    private Plan plan(OsmDataLayer layer, Footprint viewport, CancellationToken token, boolean forScan) {
        Snapshot local = snapshot(layer.getDataSet(), token);
        String server = currentServer();
        Receipt previous;
        synchronized (receipts) {
            previous = receipts.get(layer.getDataSet());
        }
        Area verified = new Area();
        var rejected = new LinkedHashMap<Rectangle2D, Issue>();
        if (forScan && sameReceipt(previous, local, server)) {
            verified = previous.coverage.verified().area();
            verified.intersect(viewport.area());
            // A failed comparison in a large box says nothing about a smaller box within it.
            for (var issue : previous.coverage.issues()) {
                check(token);
                switch (issue.reason()) {
                    case UNEXPLAINED_HIGHWAY, UNRESOLVED_CONFLICT, NO_MATCHING_OSM_EVIDENCE ->
                        rejected.put(issue.footprint().bounds(), issue);
                    default -> { } // A failed read or an oversized view can succeed on the next click.
                }
            }
        }
        var requests = new LinkedHashMap<Bounds, Boolean>();
        var issues = new ArrayList<Issue>();
        var cachedIssues = new ArrayList<Issue>();
        for (var source : local.sources()) {
            check(token);
            for (var bounds : ReviewScanSnapshot.clipBounds(List.of(source.bounds()), viewport)) {
                if (verified.contains(bounds.asRect())) continue;
                var previousIssue = rejected.get(bounds.asRect());
                if (previousIssue != null) {
                    cachedIssues.add(previousIssue);
                    continue;
                }
                String recorded = normalizeServer(source.origin());
                boolean generic = recorded == null && !looksLikeUrl(source.origin());
                if (server == null || !generic && !server.equals(recorded)) {
                    issues.add(issue(Reason.WRONG_SERVER, bounds));
                } else if (bounds.getArea() > MAX_AREA_SQUARE_DEGREES) {
                    var skipped = new Area(bounds.asRect());
                    skipped.subtract(verified);
                    issues.add(new Issue(Reason.ZOOM_IN, new Footprint(skipped)));
                } else {
                    requests.merge(bounds, generic, (existing, incoming) -> existing && incoming);
                }
            }
        }
        if (requests.size() > MAX_REQUESTS) {
            requests.clear();
            Area skipped = viewport.area();
            skipped.subtract(verified);
            issues.add(new Issue(Reason.ZOOM_IN, new Footprint(skipped)));
        }
        if (verified.isEmpty() && requests.isEmpty() && issues.isEmpty()) {
            issues.addAll(cachedIssues);
            if (issues.isEmpty()) issues.add(new Issue(Reason.NO_RECORDED_COVERAGE, viewport));
        }
        var bounded = requests.entrySet().stream().map(entry -> new Request(entry.getKey(), entry.getValue())).toList();
        return new Plan(local, server, bounded, issues);
    }

    /** The only network entry point. The successful responses are read and compared off the editor. */
    public Result verify(Plan plan, CancellationToken token) {
        return verify(plan, token, null);
    }

    @FunctionalInterface
    public interface ReadObserver {
        void observe(Bounds bounds, String stage, Throwable error);
    }

    public Result verify(Plan plan, CancellationToken token, ReadObserver observer) {
        var issues = new ArrayList<>(plan.issues);
        Area verified = new Area();
        for (var request : plan.requests) {
            check(token);
            var bounds = request.bounds();
            Reason problem;
            if (!Objects.equals(plan.server, currentServer())) {
                problem = Reason.WRONG_SERVER;
            } else {
                try {
                    if (observer != null) observer.observe(bounds, "requested", null);
                    DataSet response = downloader.read(plan.server, new Bounds(bounds), token);
                    if (observer != null) observer.observe(bounds, "received", null);
                    check(token);
                    problem = Objects.equals(plan.server, currentServer())
                            ? reconcile(plan.local, request, response, token) : Reason.WRONG_SERVER;
                } catch (ApiChangedException changed) {
                    if (observer != null) observer.observe(bounds, "api-changed", changed);
                    problem = Reason.WRONG_SERVER;
                } catch (OsmTransferException failure) {
                    if (observer != null) observer.observe(bounds, "transfer-failed", failure);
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

    /** A fully validated replacement for one revision of this coverage registry. */
    public static final class ValidatedReceipt {
        private final DataSet dataset;
        private final Receipt previous;
        private final Receipt next;

        private ValidatedReceipt(DataSet dataset, Receipt previous, Receipt next) {
            this.dataset = dataset;
            this.previous = previous;
            this.next = next;
        }

        /** Includes coverage retained from earlier, still current checks. */
        public boolean hasVerifiedArea(Footprint viewport) {
            Area area = next.coverage.verified().area();
            area.intersect(viewport.area());
            return !area.isEmpty();
        }
    }

    /** Rechecks the complete content revision and composes the receipt on a worker. */
    public Optional<ValidatedReceipt> validate(OsmDataLayer layer, Result result, CancellationToken token) {
        DataSet data = layer.getDataSet();
        Snapshot current = snapshot(data, token);
        check(token);
        if (!current.dataset().equals(result.plan.local.dataset())
                || !current.revision().equals(result.plan.local.revision())
                || !Objects.equals(result.plan.server, currentServer())) return Optional.empty();
        Receipt old;
        synchronized (receipts) {
            old = receipts.get(data);
        }
        var verified = result.coverage.verified().area();
        var issues = new ArrayList<Issue>();
        if (sameReceipt(old, current, result.plan.server)) {
            Area rechecked = new Area(verified);
            for (var issue : result.issues()) rechecked.add(issue.footprint().area());
            verified.add(old.coverage.verified().area());
            for (var issue : old.coverage.issues()) {
                // Never reuse a leftover fragment as if it were the original failed request.
                if (!rechecked.intersects(issue.footprint().bounds())) issues.add(issue);
            }
        }
        issues.addAll(result.issues());
        for (var issue : result.issues()) verified.subtract(issue.footprint().area());
        check(token);
        var next = new Receipt(result.plan.server, new Coverage(current.dataset(), current.revision(), verified, issues));
        return Optional.of(new ValidatedReceipt(data, old, next));
    }

    /** Installs a validated receipt under the native owner's revision guard without waiting for a writer. */
    public boolean publish(OsmDataLayer layer, ValidatedReceipt validated,
            java.util.function.BooleanSupplier currentOwner, CancellationToken token) {
        DataSet data = layer.getDataSet();
        if (data != validated.dataset || token.isCancelled()) return false;
        Lock lock = data.getReadLock();
        if (!lock.tryLock()) return false;
        try {
            synchronized (receipts) {
                if (receipts.get(data) != validated.previous || !Objects.equals(validated.next.server, currentServer())
                        || token.isCancelled() || !currentOwner.getAsBoolean()) return false;
                receipts.put(data, validated.next);
                return true;
            }
        } finally {
            lock.unlock();
        }
    }

    /** Validates and publishes synchronously when the caller already runs on a worker. */
    public boolean accept(OsmDataLayer layer, Result result, CancellationToken token) {
        Lock lock = layer.getDataSet().getReadLock();
        lock.lock();
        try {
            return validate(layer, result, token).map(receipt -> publish(layer, receipt, () -> true, token)).orElse(false);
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

    private static Reason reconcile(Snapshot local, Request query, DataSet response, CancellationToken token) {
        Bounds request = query.bounds();
        if (response == null || response.getRemark() != null && !response.getRemark().isBlank()
                || response.getDataSourceBounds().stream().noneMatch(bounds -> sameBounds(request, bounds)))
            return Reason.INCOMPLETE_RESPONSE;
        if (local.hasConflictIn(request, token)) return Reason.UNRESOLVED_CONFLICT;
        var remote = snapshot(response, token);
        boolean witnessed = false;
        for (var serverWay : remote.ways().values()) {
            check(token);
            if (serverWay.relationStub()) continue;
            if (serverWay.incomplete() || serverWay.deleted() || serverWay.id() <= 0 || serverWay.version() <= 0
                    || !serverWay.validNodes()) return Reason.INCOMPLETE_RESPONSE;
            if (!serverWay.highway()) continue;
            var localWay = local.ways().get(serverWay.id());
            if (local.hasConflict(serverWay) || localWay != null && local.hasConflict(localWay)) return Reason.UNRESOLVED_CONFLICT;
            if (localWay == null || !localWay.accountsFor(serverWay)) return Reason.UNEXPLAINED_HIGHWAY;
            if (query.witnessRequired() && serverWay.hasNodeIn(request) && localWay.exactUnmodifiedMatch(serverWay))
                witnessed = true;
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
        return query.witnessRequired() && !witnessed ? Reason.NO_MATCHING_OSM_EVIDENCE : null;
    }

    private static boolean sameBounds(Bounds a, Bounds b) {
        return !b.crosses180thMeridian() && Math.abs(a.getMinLat() - b.getMinLat()) < BOUNDS_EPSILON
                && Math.abs(a.getMaxLat() - b.getMaxLat()) < BOUNDS_EPSILON
                && Math.abs(a.getMinLon() - b.getMinLon()) < BOUNDS_EPSILON
                && Math.abs(a.getMaxLon() - b.getMaxLon()) < BOUNDS_EPSILON;
    }

    private record RecordedSource(Bounds bounds, String origin) { }

    private record NodeState(long id, int version, LatLon coordinate, Map<String, String> tags,
            boolean modified, boolean incomplete, boolean deleted) {
        boolean located() { return coordinate != null && coordinate.isValid(); }
        boolean valid() { return located() && !incomplete && !deleted; }

        boolean canAffect(Bounds bounds) {
            return !deleted && (!located() || bounds.contains(coordinate));
        }
    }

    private record ConflictVersions<T>(T mine, T theirs) { }

    private record WayState(long id, int version, boolean highway, Map<String, String> tags,
            boolean modified, boolean incomplete, boolean deleted, boolean relationStub, List<NodeState> nodes) {
        boolean validNodes() { return nodes.size() >= 2 && nodes.stream().allMatch(NodeState::valid); }

        boolean hasNodeIn(Bounds bounds) {
            return nodes.stream().anyMatch(node -> node.coordinate() != null && bounds.contains(node.coordinate()));
        }

        boolean exactUnmodifiedMatch(WayState other) {
            return !modified && !deleted && !incomplete && nodes.stream().noneMatch(NodeState::modified)
                    && id == other.id && version == other.version && tags.equals(other.tags) && nodes.equals(other.nodes);
        }

        boolean canAffect(Bounds bounds, Map<Long, ConflictVersions<NodeState>> nodeConflicts) {
            if (deleted) return false;
            if (incomplete || nodes.size() < 2) return true;
            NodeState first = nodes.get(0);
            for (int i = 1; i < nodes.size(); i++) {
                NodeState next = nodes.get(i);
                NodeState alternateFirst = alternateGeometry(first, nodeConflicts);
                NodeState alternateNext = alternateGeometry(next, nodeConflicts);
                // The endpoints can resolve independently. Include each plausible incident segment.
                if (segmentCanAffect(first, next, bounds)
                        || alternateFirst != first && segmentCanAffect(alternateFirst, next, bounds)
                        || alternateNext != next && segmentCanAffect(first, alternateNext, bounds)
                        || alternateFirst != first && alternateNext != next && segmentCanAffect(alternateFirst, alternateNext, bounds))
                    return true;
                first = next;
            }
            return false;
        }

        private static boolean segmentCanAffect(NodeState first, NodeState next, Bounds bounds) {
            if (!first.located() || !next.located()) return true;
            var a = first.coordinate();
            var b = next.coordinate();
            if (Math.abs(a.lon() - b.lon()) > 180 || Math.abs(a.lat()) >= 90 || Math.abs(b.lat()) >= 90
                    || Math.abs(bounds.getMinLat()) >= 90 || Math.abs(bounds.getMaxLat()) >= 90) return true;
            double south = mercatorY(bounds.getMinLat());
            var projected = new Rectangle2D.Double(bounds.getMinLon(), south,
                    bounds.getMaxLon() - bounds.getMinLon(), mercatorY(bounds.getMaxLat()) - south);
            return projected.intersectsLine(a.lon(), mercatorY(a.lat()), b.lon(), mercatorY(b.lat()));
        }

        private static double mercatorY(double latitude) {
            return Math.log(Math.tan(Math.PI / 4 + Math.toRadians(latitude) / 2));
        }

        private static NodeState alternateGeometry(NodeState node, Map<Long, ConflictVersions<NodeState>> conflicts) {
            var pair = conflicts.get(node.id());
            if (pair == null) return node;
            var alternate = node.equals(pair.theirs()) ? pair.mine() : pair.theirs();
            return alternate.deleted() ? node : alternate;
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
            Map<Long, ConflictVersions<WayState>> wayConflicts, Map<Long, ConflictVersions<NodeState>> nodeConflicts) {
        boolean hasConflict(WayState way) {
            return wayConflicts.containsKey(way.id()) || way.nodes().stream().anyMatch(node -> nodeConflicts.containsKey(node.id()));
        }

        boolean hasConflictIn(Bounds bounds, CancellationToken token) {
            for (var pair : wayConflicts.values()) {
                check(token);
                var mine = pair.mine();
                var theirs = pair.theirs();
                if (!mine.highway() && !theirs.highway() && !mine.incomplete() && !theirs.incomplete()) continue;
                if (mine.canAffect(bounds, nodeConflicts) || theirs.canAffect(bounds, nodeConflicts)) return true;
            }
            if (nodeConflicts.isEmpty()) return false;
            for (var pair : nodeConflicts.values()) {
                check(token);
                if (pair.mine().canAffect(bounds) || pair.theirs().canAffect(bounds)) return true;
            }
            for (var way : ways.values()) {
                check(token);
                if (way.highway() && way.nodes().stream().anyMatch(node -> nodeConflicts.containsKey(node.id()))
                        && way.canAffect(bounds, nodeConflicts)) return true;
            }
            return false;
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
                ways.put(way.getUniqueId(), copyWay(way));
            }
            var wayConflicts = new TreeMap<Long, ConflictVersions<WayState>>();
            var nodeConflicts = new TreeMap<Long, ConflictVersions<NodeState>>();
            for (var conflict : data.getConflicts()) {
                check(token);
                if (conflict.getMy() instanceof Way mine && conflict.getTheir() instanceof Way theirs) {
                    wayConflicts.put(mine.getUniqueId(), new ConflictVersions<>(copyWay(mine), copyWay(theirs)));
                } else if (conflict.getMy() instanceof Node mine && conflict.getTheir() instanceof Node theirs) {
                    nodeConflicts.put(mine.getUniqueId(), new ConflictVersions<>(copyNode(mine), copyNode(theirs)));
                }
            }
            var dataset = identity(data);
            String revision = digest(dataset, sources, ways, wayConflicts, nodeConflicts);
            return new Snapshot(dataset, revision, sources, java.util.Collections.unmodifiableMap(ways),
                    java.util.Collections.unmodifiableMap(wayConflicts), java.util.Collections.unmodifiableMap(nodeConflicts));
        } finally {
            lock.unlock();
        }
    }

    private static WayState copyWay(Way way) {
        var nodes = way.getNodes().stream().map(ReviewOsmCoverage::copyNode).toList();
        boolean stub = way.isIncomplete() && nodes.isEmpty() && !way.hasKeys()
                && way.getReferrers().stream().anyMatch(referrer -> referrer instanceof Relation && !referrer.isDeleted());
        return new WayState(way.getUniqueId(), way.getVersion(), way.hasKey("highway"), copyTags(way.getKeys()),
                way.isModified(), way.isIncomplete(), way.isDeleted(), stub, nodes);
    }

    private static NodeState copyNode(Node node) {
        return new NodeState(node.getUniqueId(), node.getVersion(), node.getCoor(), copyTags(node.getKeys()),
                node.isModified(), node.isIncomplete(), node.isDeleted());
    }

    private static Map<String, String> copyTags(Map<String, String> tags) {
        return tags.isEmpty() ? Map.of() : new TreeMap<>(tags);
    }

    private static UUID identity(DataSet data) {
        synchronized (DATASET_IDENTITIES) {
            return DATASET_IDENTITIES.computeIfAbsent(data, unused -> UUID.randomUUID());
        }
    }

    private static String digest(UUID dataset, List<RecordedSource> sources, Map<Long, WayState> ways,
            Map<Long, ConflictVersions<WayState>> wayConflicts, Map<Long, ConflictVersions<NodeState>> nodeConflicts) {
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
                for (var way : ways.values()) writeWay(output, way);
                output.writeInt(wayConflicts.size());
                for (var pair : wayConflicts.values()) {
                    writeWay(output, pair.mine());
                    writeWay(output, pair.theirs());
                }
                output.writeInt(nodeConflicts.size());
                for (var pair : nodeConflicts.values()) {
                    writeNode(output, pair.mine());
                    writeNode(output, pair.theirs());
                }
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

    private static void writeWay(DataOutputStream output, WayState way) throws IOException {
        output.writeLong(way.id());
        output.writeInt(way.version());
        output.writeBoolean(way.modified());
        output.writeBoolean(way.incomplete());
        output.writeBoolean(way.deleted());
        output.writeBoolean(way.relationStub());
        writeTags(output, way.tags());
        output.writeInt(way.nodes().size());
        for (var node : way.nodes()) writeNode(output, node);
    }

    private static void writeNode(DataOutputStream output, NodeState node) throws IOException {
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
        writeTags(output, node.tags());
    }

    private static void writeTags(DataOutputStream output, Map<String, String> tags) throws IOException {
        output.writeInt(tags.size());
        for (var tag : tags.entrySet()) {
            writeString(output, tag.getKey());
            writeString(output, tag.getValue());
        }
    }

    public ApiIdentity apiIdentity() { return new ApiIdentity(currentServer()); }

    private String currentServer() { return normalizeServer(apiServer.get()); }

    private static boolean looksLikeUrl(String origin) {
        if (origin == null) return false;
        String value = origin.strip();
        return value.startsWith("//") || value.contains("://") || value.matches("(?i)^[a-z][a-z0-9+.-]*:.*")
                || value.matches("(?i)^https?/.*");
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
                client.setMaxRedirects(0).useCache(false).setHeader("Cache-Control", "no-cache");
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
