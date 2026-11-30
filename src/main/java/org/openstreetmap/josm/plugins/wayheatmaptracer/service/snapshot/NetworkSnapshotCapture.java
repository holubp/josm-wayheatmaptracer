package org.openstreetmap.josm.plugins.wayheatmaptracer.service.snapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.Lock;

import javax.swing.SwingUtilities;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ClosureDescriptor;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedNode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedPrimitive;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedRelation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedRelationMember;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.DetachedWay;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ExternalPort;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.JunctionPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.LocalMetricFrame;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricRegion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.NetworkSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.NonTransportSemanticWitness;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.OccurrenceRange;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.PrimitiveKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoveryPermissions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.SnapshotRole;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.LiveBPreviewService.PreciseRefinementReceiptPermit;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.SelectionIntegrity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork;

/** Captures one bounded, detached network snapshot from JOSM's EDT. */
public final class NetworkSnapshotCapture {
    private static final int MAXIMUM_AUTHORITY_IDENTITIES = 250_000;
    private static final int MAXIMUM_AUTHORITY_OCCURRENCES = 1_000_000;

    /** Production capture limits aligned with the v0.22 snapshot and collision-query contracts. */
    public static final Limits DEFAULT_LIMITS = new Limits(250_000, 1_000_000,
        250_000, 1_000_000, 1_000_000, 1_000_000);

    private NetworkSnapshotCapture() {
    }

    /** Immutable caller-owned selection and edit authority used to derive the live closure. */
    public record Specification(String snapshotId, String datasetIdentity, long sourceGeneration,
        PrimitiveKey selectedWayKey, OccurrenceRange selectedRange, LocalMetricFrame metricFrame,
        MetricRegion collisionEnvelope, MetricRegion editRegion,
        Map<PrimitiveKey, List<OccurrenceRange>> editableWayOccurrences,
        Set<PrimitiveKey> editableExistingKeys, Set<PrimitiveKey> movableExistingNodeKeys,
        Set<PrimitiveKey> removableExistingNodeKeys, Set<PrimitiveKey> explicitlyProtectedNodeKeys,
        boolean mayCreateNodes, RecoveryPermissions permissions,
        List<ExternalPort> readOnlyPorts, boolean fixedReceiverGeometry,
        NetworkSnapshot disconnectionSource) {
        /** Preserves callers without pre-island disconnection source evidence. */
        public Specification(String snapshotId, String datasetIdentity, long sourceGeneration,
                PrimitiveKey selectedWayKey, OccurrenceRange selectedRange, LocalMetricFrame metricFrame,
                MetricRegion collisionEnvelope, MetricRegion editRegion,
                Map<PrimitiveKey, List<OccurrenceRange>> editableWayOccurrences,
                Set<PrimitiveKey> editableExistingKeys, Set<PrimitiveKey> movableExistingNodeKeys,
                Set<PrimitiveKey> removableExistingNodeKeys, Set<PrimitiveKey> explicitlyProtectedNodeKeys,
                boolean mayCreateNodes, RecoveryPermissions permissions,
                List<ExternalPort> readOnlyPorts, boolean fixedReceiverGeometry) {
            this(snapshotId, datasetIdentity, sourceGeneration, selectedWayKey, selectedRange,
                    metricFrame, collisionEnvelope, editRegion, editableWayOccurrences,
                    editableExistingKeys, movableExistingNodeKeys, removableExistingNodeKeys,
                    explicitlyProtectedNodeKeys, mayCreateNodes, permissions, readOnlyPorts,
                    fixedReceiverGeometry, null);
        }

        /** Carries the original conservative source for strict final/stale recapture validation. */
        public Specification withDisconnectionSource(NetworkSnapshot source) {
            return new Specification(snapshotId, datasetIdentity, sourceGeneration, selectedWayKey,
                    selectedRange, metricFrame, collisionEnvelope, editRegion, editableWayOccurrences,
                    editableExistingKeys, movableExistingNodeKeys, removableExistingNodeKeys,
                    explicitlyProtectedNodeKeys, mayCreateNodes, permissions, readOnlyPorts,
                    fixedReceiverGeometry, permissions.sharedNodeDisconnectionIntent().isEmpty() ? null : source);
        }
        /** Preserves historical authority without extending its read-only boundary closure. */
        public Specification(String snapshotId, String datasetIdentity, long sourceGeneration,
                PrimitiveKey selectedWayKey, OccurrenceRange selectedRange,
                LocalMetricFrame metricFrame, MetricRegion collisionEnvelope, MetricRegion editRegion,
                Map<PrimitiveKey, List<OccurrenceRange>> editableWayOccurrences,
                Set<PrimitiveKey> editableExistingKeys, Set<PrimitiveKey> movableExistingNodeKeys,
                Set<PrimitiveKey> removableExistingNodeKeys, Set<PrimitiveKey> explicitlyProtectedNodeKeys,
                boolean mayCreateNodes, RecoveryPermissions permissions, List<ExternalPort> readOnlyPorts) {
            this(snapshotId, datasetIdentity, sourceGeneration, selectedWayKey, selectedRange,
                    metricFrame, collisionEnvelope, editRegion, editableWayOccurrences,
                    editableExistingKeys, movableExistingNodeKeys, removableExistingNodeKeys,
                    explicitlyProtectedNodeKeys, mayCreateNodes, permissions, readOnlyPorts, false);
        }
        /** Preserves callers that do not carry fixed-island read-only port proofs. */
        public Specification(String snapshotId, String datasetIdentity, long sourceGeneration,
                PrimitiveKey selectedWayKey, OccurrenceRange selectedRange,
                LocalMetricFrame metricFrame, MetricRegion collisionEnvelope,
                MetricRegion editRegion,
                Map<PrimitiveKey, List<OccurrenceRange>> editableWayOccurrences,
                Set<PrimitiveKey> editableExistingKeys,
                Set<PrimitiveKey> movableExistingNodeKeys,
                Set<PrimitiveKey> removableExistingNodeKeys,
                Set<PrimitiveKey> explicitlyProtectedNodeKeys, boolean mayCreateNodes,
                RecoveryPermissions permissions) {
            this(snapshotId, datasetIdentity, sourceGeneration, selectedWayKey, selectedRange,
                    metricFrame, collisionEnvelope, editRegion, editableWayOccurrences,
                    editableExistingKeys, movableExistingNodeKeys, removableExistingNodeKeys,
                    explicitlyProtectedNodeKeys, mayCreateNodes, permissions, List.of());
        }

        /** Copies detached authority inputs and rejects incomplete or oversized specifications. */
        public Specification {
            if (snapshotId == null || snapshotId.isBlank() || datasetIdentity == null
                || datasetIdentity.isBlank() || sourceGeneration < 0 || selectedWayKey == null
                || selectedRange == null || metricFrame == null || collisionEnvelope == null
                || editRegion == null || editableWayOccurrences == null
                || editableExistingKeys == null || movableExistingNodeKeys == null
                || removableExistingNodeKeys == null || explicitlyProtectedNodeKeys == null
                || permissions == null || readOnlyPorts == null
                || readOnlyPorts.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("Network capture specification is incomplete");
            }
            if (disconnectionSource != null && permissions.sharedNodeDisconnectionIntent().isEmpty()) {
                throw new IllegalArgumentException("Empty intent cannot carry a bound disconnection source");
            }
            long authorityIdentities = (long) editableWayOccurrences.size() + editableExistingKeys.size()
                + movableExistingNodeKeys.size() + removableExistingNodeKeys.size()
                + explicitlyProtectedNodeKeys.size() + readOnlyPorts.size();
            if (authorityIdentities > MAXIMUM_AUTHORITY_IDENTITIES) {
                throw new IllegalArgumentException("Network capture authority inventory exceeds its budget");
            }
            long occurrenceCount = 0;
            for (Map.Entry<PrimitiveKey, List<OccurrenceRange>> entry : editableWayOccurrences.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    throw new IllegalArgumentException("Network capture occurrence authority is incomplete");
                }
                occurrenceCount += entry.getValue().size();
                if (occurrenceCount > MAXIMUM_AUTHORITY_OCCURRENCES) {
                    throw new IllegalArgumentException("Network capture occurrence authority exceeds its budget");
                }
            }
            Map<PrimitiveKey, List<OccurrenceRange>> ranges = new LinkedHashMap<>();
            for (Map.Entry<PrimitiveKey, List<OccurrenceRange>> entry : editableWayOccurrences.entrySet()) {
                ranges.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
            editableWayOccurrences = Map.copyOf(ranges);
            editableExistingKeys = Set.copyOf(editableExistingKeys);
            movableExistingNodeKeys = Set.copyOf(movableExistingNodeKeys);
            removableExistingNodeKeys = Set.copyOf(removableExistingNodeKeys);
            explicitlyProtectedNodeKeys = Set.copyOf(explicitlyProtectedNodeKeys);
            readOnlyPorts = List.copyOf(readOnlyPorts);
        }

        /** Retains only ports actually present in the initial authority capture. */
        public Specification withReadOnlyPortsFrom(NetworkSnapshot initial,
                Set<ExternalPort> provedPorts) {
            if (initial == null || provedPorts == null
                    || initial.role() != SnapshotRole.CAPTURED_BEFORE
                    || !snapshotId.equals(initial.snapshotId())
                    || !datasetIdentity.equals(initial.datasetIdentity())
                    || sourceGeneration != initial.sourceGeneration()
                    || !initial.closure().externalPorts().containsAll(provedPorts)) {
                throw new IllegalArgumentException("Read-only ports lack initial capture proof");
            }
            return new Specification(snapshotId, datasetIdentity, sourceGeneration,
                    selectedWayKey, selectedRange, metricFrame, collisionEnvelope, editRegion,
                    editableWayOccurrences, editableExistingKeys, movableExistingNodeKeys,
                    removableExistingNodeKeys, explicitlyProtectedNodeKeys, mayCreateNodes,
                    permissions, List.copyOf(provedPorts), fixedReceiverGeometry, disconnectionSource);
        }

        /** Requests bounded read-only geometry for fixed B interval authority, never edit authority. */
        public Specification withFixedReceiverGeometry() {
            return new Specification(snapshotId, datasetIdentity, sourceGeneration,
                    selectedWayKey, selectedRange, metricFrame, collisionEnvelope, editRegion,
                    editableWayOccurrences, editableExistingKeys, movableExistingNodeKeys,
                    removableExistingNodeKeys, explicitlyProtectedNodeKeys, mayCreateNodes,
                    permissions, readOnlyPorts, true, disconnectionSource);
        }
    }

    /** Explicit hard limits for every live scan and retained detached inventory. */
    public record Limits(int maximumExaminedPrimitives, int maximumExaminedReferences,
        int maximumMaterializedPrimitives, int maximumMaterializedReferences,
        int maximumWatchIdentities, int maximumTagEntries) {
        /** Requires positive hard bounds. */
        public Limits {
            if (maximumExaminedPrimitives <= 0 || maximumExaminedReferences <= 0
                || maximumMaterializedPrimitives <= 0 || maximumMaterializedReferences <= 0
                || maximumWatchIdentities <= 0 || maximumTagEntries <= 0) {
                throw new IllegalArgumentException("Network capture limits must be positive");
            }
        }
    }

    /**
     * Immutable proof that one exact specification produced one snapshot from one live dataset.
     *
     * <p>Only a successful capture can create this receipt. The dataset reference is retained solely
     * for identity validation at a later locked command boundary.</p>
     */
    public static final class CapturedSnapshot {
        private final DataSet dataSet;
        private final Specification specification;
        private final NetworkSnapshot snapshot;
        private final Set<PrimitiveKey> originalLegacyMovable;
        private final CollisionEnvelopeQuery.Definition collisionQuery;
        private final List<Integer> selectedVersions;
        private final boolean nativeMove;
        private final CapturedSnapshot preciseOriginal;

        private CapturedSnapshot(DataSet dataSet, Specification specification,
                NetworkSnapshot snapshot, Set<PrimitiveKey> originalLegacyMovable,
                CollisionEnvelopeQuery.Definition collisionQuery, boolean nativeMove) {
            this.dataSet = dataSet;
            this.specification = specification;
            this.snapshot = snapshot;
            this.originalLegacyMovable = Set.copyOf(originalLegacyMovable);
            this.collisionQuery = collisionQuery;
            this.nativeMove = nativeMove;
            this.preciseOriginal = null;
            selectedVersions = currentSelectedVersions();
        }

        private CapturedSnapshot(CapturedSnapshot target, CapturedSnapshot original) {
            dataSet = target.dataSet;
            specification = target.specification;
            snapshot = target.snapshot;
            originalLegacyMovable = target.originalLegacyMovable;
            collisionQuery = target.collisionQuery;
            selectedVersions = target.selectedVersions;
            nativeMove = false;
            preciseOriginal = original;
        }

        NetworkSnapshot recapture(DataSet actual) {
            if(actual!=dataSet)throw new IllegalStateException("Original capture dataset changed");
            var lock = dataSet.getReadLock();
            lock.lock();
            try {
                if (!selectedVersions.equals(currentSelectedVersions())) {
                    throw new IllegalStateException("Original selected OSM versions changed");
                }
                return capture(actual,specification,DEFAULT_LIMITS,originalLegacyMovable,collisionQuery);
            } finally {
                lock.unlock();
            }
        }

        private List<Integer> currentSelectedVersions() {
            var selected = dataSet.getPrimitiveById(specification.selectedWayKey().id(), OsmPrimitiveType.WAY);
            if (!(selected instanceof Way way)) {
                throw new IllegalStateException("Original selected way is unavailable");
            }
            var versions = new ArrayList<Integer>(way.getNodesCount() + 1);
            versions.add(way.getVersion());
            for (var node : way.getNodes()) {
                PostprocessingValidationWork.visit();
                versions.add(node.getVersion());
            }
            return List.copyOf(versions);
        }

        /** Proves that two live captures used the same original selected way and occurrence states. */
        public void requireSameSelectedSource(CapturedSnapshot target) {
            var wayKey = specification.selectedWayKey();
            if (target.dataSet != dataSet || target.snapshot == snapshot
                    || !specification.datasetIdentity().equals(target.specification.datasetIdentity())
                    || specification.sourceGeneration() != target.specification.sourceGeneration()
                    || !wayKey.equals(target.specification.selectedWayKey())
                    || !specification.selectedRange().equals(target.specification.selectedRange())
                    || !specification.metricFrame().equals(target.specification.metricFrame())
                    || !specification.permissions().equals(target.specification.permissions())
                    || !selectedVersions.equals(target.selectedVersions)) {
                throw new IllegalStateException("Precise capture differs from the original selected source");
            }
            var way = (DetachedWay) snapshot.primitives().get(wayKey);
            requireSameSourcePrimitive(wayKey, target);
            for (var key : way.nodeKeys()) {
                PostprocessingValidationWork.visit();
                requireSameSourcePrimitive(key, target);
            }
        }

        private void requireSameSourcePrimitive(PrimitiveKey key, CapturedSnapshot target) {
            if (!Objects.equals(snapshot.primitives().get(key), target.snapshot.primitives().get(key))
                    || !Objects.equals(snapshot.incomingReferrerWatches().get(key),
                            target.snapshot.incomingReferrerWatches().get(key))) {
                throw new IllegalStateException("Original selected way geometry or referrers changed");
            }
        }

        /** Returns the exact immutable capture specification. */
        public Specification specification() {
            return specification;
        }

        /** Returns the exact detached snapshot produced by the capture. */
        public NetworkSnapshot snapshot() {
            return snapshot;
        }
        /** Revalidates this exact dataset/closure receipt; the returned view grants no new authority. */
        public NetworkSnapshot requireCurrent(DataSet actual) {
            var current=recapture(actual);
            if(!current.canonicalHash().equals(snapshot.canonicalHash())
                    ||!org.openstreetmap.josm.plugins.wayheatmaptracer.model.NonTransportSemanticWitness.sameKnownFacts(snapshot.semanticWitness(),current.semanticWitness()))
                throw new IllegalStateException("Original captured network closure changed");
            return current;
        }

        boolean belongsTo(DataSet candidate) {
            return dataSet == candidate;
        }

        boolean restrictsShapeInsertion() {
            return nativeMove || isOriginalLegacyMoveCapture();
        }

        boolean requiresExactPlan() {
            return preciseOriginal != null;
        }

        void requirePairedOriginalCurrent(DataSet actual) {
            if (preciseOriginal != null) preciseOriginal.requireCurrent(actual);
        }

        boolean isOriginalLegacyMoveCapture() {
            return collisionQuery == CollisionEnvelopeQuery.ORIGINAL_LEGACY_MOVE;
        }
    }

    /** Captures using the production limits. */
    public static NetworkSnapshot capture(DataSet dataSet, Specification specification) {
        return capture(dataSet, specification, DEFAULT_LIMITS);
    }

    /**
     * Captures and returns an unforgeable receipt binding the specification, result, and dataset.
     */
    public static CapturedSnapshot captureBound(DataSet dataSet, Specification specification) {
        return captureBound(dataSet, specification, false);
    }

    /** Keeps native Move's live insertion policy on the receipt without altering frozen transport. */
    public static CapturedSnapshot captureNativeBound(DataSet dataSet, Specification specification, AlignmentMode mode) {
        return captureBound(dataSet, specification, Objects.requireNonNull(mode) == AlignmentMode.MOVE_EXISTING_NODES);
    }

    /** Pairs the approved target and original Move receipts without recapturing either graph. */
    public static CapturedSnapshot sealPreciseRefinement(DataSet dataSet, CapturedSnapshot original,
            CapturedSnapshot target, PreciseRefinementReceiptPermit permit) {
        if (permit == null || !permit.authorizes(dataSet, original, target)
                || !original.belongsTo(dataSet) || !target.belongsTo(dataSet)
                || !original.restrictsShapeInsertion() || target.restrictsShapeInsertion()) {
            throw new IllegalArgumentException("Precise receipt requires its exact live refinement capture");
        }
        original.requireSameSelectedSource(target);
        return new CapturedSnapshot(target, original);
    }

    private static CapturedSnapshot captureBound(DataSet dataSet, Specification specification, boolean nativeMove) {
        Objects.requireNonNull(dataSet);
        var lock = dataSet.getReadLock();
        lock.lock();
        try {
            NetworkSnapshot snapshot = capture(dataSet, specification, DEFAULT_LIMITS);
            return new CapturedSnapshot(dataSet, specification, snapshot, Set.of(),
                CollisionEnvelopeQuery.DEFINITION, nativeMove);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Separate original Legacy opt-in authority. Generic modern bounded-move capture remains endpoint-only.
     * The sealed receipt retains these original selected identities through final locked recapture.
     */
    public static CapturedSnapshot captureOriginalLegacyBound(DataSet dataSet, Specification specification,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.SelectionContext selection,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentConfig config) {
        if(!SwingUtilities.isEventDispatchThread() || config.heatmap().trackerMode()!=org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode.LEGACY_V02
                || selection.way().getDataSet()!=dataSet || !PrimitiveKey.existing(PrimitiveKey.Type.WAY,selection.way().getUniqueId()).equals(specification.selectedWayKey())
                || selection.startIndex()!=specification.selectedRange().firstIndex() || selection.endIndex()!=specification.selectedRange().lastIndex()
                || config.heatmap().adjustJunctionNodes() != (specification.permissions().junctionPolicy()==JunctionPolicy.LEGACY_BOUNDED_MOVE))
            throw new IllegalArgumentException("Original Legacy selection and movement intent differ from capture");
        var lock = dataSet.getReadLock();
        lock.lock();
        try {
            var selectedNodes = selection.segmentNodes();
            if (selection.endIndex() >= selection.way().getNodesCount()
                    || !selection.way().getNodes().subList(selection.startIndex(), selection.endIndex() + 1)
                            .equals(selectedNodes)) {
                throw new IllegalArgumentException("Original Legacy selection differs from live way geometry");
            }
            var permitted=new LinkedHashSet<PrimitiveKey>();
            for(var node:selectedNodes)if(!selection.fixedNodes().contains(node)&&!node.hasKeys()
                    &&node.getReferrers().stream().noneMatch(ref->ref instanceof Relation))permitted.add(key(node));
            if(!permitted.containsAll(specification.movableExistingNodeKeys()))
                throw new IllegalArgumentException("Original Legacy capture cannot grant protected or foreign movement");
            var query = CollisionEnvelopeQuery.DEFINITION;
            if (config.heatmap().alignmentMode() == org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode.MOVE_EXISTING_NODES) {
                specification = originalLegacyMoveSpecification(specification, selection);
                query = CollisionEnvelopeQuery.ORIGINAL_LEGACY_MOVE;
            }
            var snapshot=captureLocked(dataSet,specification,DEFAULT_LIMITS,permitted,query);
            return new CapturedSnapshot(dataSet, specification, snapshot, permitted, query, false);
        } finally {
            lock.unlock();
        }
    }

    private static Specification originalLegacyMoveSpecification(Specification specification,
            org.openstreetmap.josm.plugins.wayheatmaptracer.model.SelectionContext selection) {
        if (specification.mayCreateNodes() || !specification.removableExistingNodeKeys().isEmpty()
                || !specification.permissions().sharedNodeDisconnectionIntent().isEmpty()
                || specification.permissions().widerDiscovery()
                || specification.permissions().reconstructIncidentWays()
                || specification.permissions().junctionPolicy() == JunctionPolicy.REATTACH) {
            throw new IllegalArgumentException("Original Legacy Move permits only existing-node movement");
        }
        var frame = specification.metricFrame();
        var points = selection.segmentNodes().stream()
                .map(node -> frame.toMetric(new GeographicPoint(node.lat(), node.lon()))).toList();
        double radius = specification.permissions().ordinaryRadiusMeters();
        var decision = org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.MetricCorridorRegion
                .aroundPolyline(points, radius);
        if (!decision.equals(specification.editRegion())) {
            throw new IllegalArgumentException("Original Legacy Move edit region differs from the selected route");
        }
        var expanded = org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.MetricCorridorRegion
                .aroundPolyline(points, org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementEditOverride
                        .MAXIMUM_RADIUS_MULTIPLIER * radius);
        // The wider rectangles subsume the narrow originals. Keep every additional context polygon.
        var originalPolygons = Set.copyOf(decision.polygons());
        var polygons = new java.util.ArrayList<>(expanded.polygons());
        specification.collisionEnvelope().polygons().stream().filter(p -> !originalPolygons.contains(p))
                .forEach(polygons::add);
        return new Specification(specification.snapshotId(), specification.datasetIdentity(),
                specification.sourceGeneration(), specification.selectedWayKey(), specification.selectedRange(),
                frame, new MetricRegion(polygons), specification.editRegion(), specification.editableWayOccurrences(),
                specification.editableExistingKeys(), specification.movableExistingNodeKeys(),
                specification.removableExistingNodeKeys(), specification.explicitlyProtectedNodeKeys(),
                false, specification.permissions(), specification.readOnlyPorts(), specification.fixedReceiverGeometry(),
                specification.disconnectionSource());
    }

    /**
     * Verifies additive evidence directly against the live OSM input without expanding its core.
     * Used by the private original-input host as well as tests of witness admission.
     */
    public static void requireSemanticWitnessCurrent(DataSet dataSet, NetworkSnapshot core) {
        requireSemanticWitnessCurrent(dataSet, core, true);
    }

    /** Rechecks original read-only relation evidence while the selected geometry is applied. */
    public static void requireSemanticWitnessCurrentForUndo(DataSet dataSet, NetworkSnapshot core) {
        requireSemanticWitnessCurrent(dataSet, core, false);
    }

    private static void requireSemanticWitnessCurrent(DataSet dataSet, NetworkSnapshot core, boolean compareCore) {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Semantic witness validation must execute on the EDT");
        }
        if (core == null || core.semanticWitness() == null || !core.semanticWitness().matches(core)) {
            throw new IllegalStateException("Semantic witness is absent or belongs to another core");
        }
        Lock lock = dataSet.getReadLock();
        lock.lock();
        try {
            Inventory inventory = Inventory.scan(dataSet, DEFAULT_LIMITS);
            Materializer materializer = new Materializer(dataSet, inventory, DEFAULT_LIMITS);
            if (compareCore) core.primitives().keySet().stream().sorted().forEach(materializer::include);
            if (compareCore && (!materializer.detach().equals(core.primitives())
                    || !materializer.watches().equals(core.incomingReferrerWatches()))
                    || !core.semanticWitness().hasSameKnownFactsAs(materializer.semanticWitness(core))) {
                throw new IllegalStateException("Semantic witness differs from original live OSM input");
            }
        } finally {
            lock.unlock();
        }
    }

    static NetworkSnapshot capture(DataSet dataSet, Specification specification, Limits limits) {
        return capture(dataSet,specification,limits,Set.of(),CollisionEnvelopeQuery.DEFINITION);
    }
    private static NetworkSnapshot capture(DataSet dataSet, Specification specification, Limits limits,
            Set<PrimitiveKey> originalLegacyMovable, CollisionEnvelopeQuery.Definition collisionQuery) {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Network snapshot capture must execute on the EDT");
        }
        Objects.requireNonNull(dataSet, "dataSet");
        Objects.requireNonNull(specification, "specification");
        Objects.requireNonNull(limits, "limits");
        Lock readLock = dataSet.getReadLock();
        readLock.lock();
        try {
            return captureLocked(dataSet, specification, limits, originalLegacyMovable, collisionQuery);
        } finally {
            readLock.unlock();
        }
    }

    private static NetworkSnapshot captureLocked(DataSet dataSet, Specification specification,
        Limits limits, Set<PrimitiveKey> originalLegacyMovable, CollisionEnvelopeQuery.Definition collisionQuery) {
        Inventory inventory = Inventory.scan(dataSet, limits);
        validateAuthority(dataSet, specification, inventory, originalLegacyMovable);
        CollisionEnvelopeQuery.Result query = CollisionEnvelopeQuery.execute(
            dataSet, specification.metricFrame(), specification.collisionEnvelope(), collisionQuery);
        Materializer materializer = new Materializer(dataSet, inventory, limits);
        materializer.include(specification.selectedWayKey());
        query.intersectingWayKeys().stream().sorted().forEach(materializer::include);
        specification.editableExistingKeys().stream().sorted().forEach(materializer::include);
        specification.readOnlyPorts().stream().map(ExternalPort::wayKey).distinct()
                .sorted().forEach(materializer::include);
        if (specification.fixedReceiverGeometry()) {
            Way selected = (Way) inventory.require(specification.selectedWayKey());
            Set<PrimitiveKey> receivers = new LinkedHashSet<>();
            for (int index : new int[] {specification.selectedRange().firstIndex(),
                    specification.selectedRange().lastIndex()}) {
                inventory.referrers(key(selected.getNode(index))).stream()
                        .filter(ref -> ref.type() == PrimitiveKey.Type.WAY
                                && !ref.equals(specification.selectedWayKey()))
                        .sorted().forEach(receivers::add);
            }
            for (PrimitiveKey receiver : receivers) {
                materializer.include(receiver);
                if (specification.permissions().junctionPolicy() == JunctionPolicy.REATTACH) {
                    // Retain the relation core already required by movable-junction authority
                    // when a later fixed recapture removes the receiver's edit permission.
                    inventory.referrers(receiver).stream().filter(ref -> ref.type() == PrimitiveKey.Type.RELATION)
                            .sorted().forEach(materializer::include);
                }
                Way way = (Way) inventory.require(receiver);
                for (Node node : way.getNodes()) {
                    // One factual geometric hop only. Its new nodes do not expand this query.
                    inventory.referrers(key(node)).stream().filter(ref -> ref.type() == PrimitiveKey.Type.WAY)
                            .sorted().forEach(materializer::include);
                }
            }
        }

        Set<PrimitiveKey> decisionNodes = decisionRelevantNodes(specification, inventory);
        Set<PrimitiveKey> affectedWays = new LinkedHashSet<>(
            specification.editableWayOccurrences().keySet());
        for (PrimitiveKey node : decisionNodes) {
            for (PrimitiveKey referrer : inventory.referrers(node)) {
                materializer.include(referrer);
                if (referrer.type() == PrimitiveKey.Type.WAY) {
                    affectedWays.add(referrer);
                }
            }
        }
        for (PrimitiveKey way : affectedWays) {
            for (PrimitiveKey referrer : inventory.referrers(way)) {
                if (referrer.type() == PrimitiveKey.Type.RELATION) {
                    materializer.include(referrer);
                }
            }
        }
        for (PrimitiveKey editable : specification.editableExistingKeys()) {
            if (editable.type() == PrimitiveKey.Type.RELATION) {
                inventory.referrers(editable).forEach(materializer::include);
            }
        }
        validateRemovalAndMovementAuthority(specification, inventory);

        Set<PrimitiveKey> capturedKeys = materializer.keys();
        Set<PrimitiveKey> movable = requireCaptured(specification.movableExistingNodeKeys(), capturedKeys,
            "movable node");
        Set<PrimitiveKey> removable = requireCaptured(specification.removableExistingNodeKeys(), capturedKeys,
            "removable node");
        Set<PrimitiveKey> protectedNodes = capturedKeys.stream()
            .filter(key -> key.type() == PrimitiveKey.Type.NODE
                && !movable.contains(key) && !removable.contains(key))
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        protectedNodes.addAll(requireCaptured(specification.explicitlyProtectedNodeKeys(),
            capturedKeys, "protected node"));
        List<ExternalPort> ports = externalPorts(specification, inventory);
        ClosureDescriptor closure = new ClosureDescriptor(ClosureDescriptor.Scope.EDIT_COMPONENT,
            query.definition().version(), capturedKeys, specification.editableExistingKeys(),
            movable, Set.copyOf(protectedNodes), removable, specification.editableWayOccurrences(),
            ports, specification.collisionEnvelope(), specification.editRegion(),
            specification.mayCreateNodes(), true, true, true);
        Map<PrimitiveKey, DetachedPrimitive> primitives = materializer.detach();
        Map<PrimitiveKey, Set<PrimitiveKey>> watches = materializer.watches();
        NetworkSnapshot core = new NetworkSnapshot(specification.snapshotId(), SnapshotRole.CAPTURED_BEFORE,
            specification.datasetIdentity(), specification.sourceGeneration(), closure, primitives, watches);
        NonTransportSemanticWitness witness = materializer.semanticWitness(core);
        NetworkSnapshot captured = new NetworkSnapshot(core.snapshotId(), core.role(), core.datasetIdentity(),
                core.sourceGeneration(), core.closure(), core.primitives(),
                core.incomingReferrerWatches(), witness);
        validateDisconnectionIntent(captured, specification);
        return captured;
    }

    /** Binds explicit occurrence permission to this exact factual source capture. */
    private static void validateDisconnectionIntent(NetworkSnapshot source,
            Specification specification) {
        var intent = specification.permissions().sharedNodeDisconnectionIntent();
        if (intent.isEmpty()) {
            return;
        }
        if (specification.disconnectionSource() != null) {
            org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.SharedNodeDisconnectionPlanner
                    .requireSourceParity(specification.disconnectionSource(), source, intent);
            source = specification.disconnectionSource();
        }
        if (!intent.selectedWayKey().equals(specification.selectedWayKey())
                || !intent.selectedRange().equals(specification.selectedRange())
                || !intent.sourceNetworkIdentity().equals(source.canonicalHash())) {
            throw new IllegalStateException("Disconnection intent is not bound to this factual source capture");
        }
        DetachedPrimitive selected = source.primitives().get(specification.selectedWayKey());
        if (!(selected instanceof DetachedWay way)) {
            throw new IllegalStateException("Disconnection intent selected way is absent from source capture");
        }
        for (Map.Entry<Integer, PrimitiveKey> request : intent.originalNodeKeys().entrySet()) {
            int occurrence = request.getKey();
            if (occurrence < specification.selectedRange().firstIndex()
                    || occurrence > specification.selectedRange().lastIndex()
                    || occurrence >= way.nodeKeys().size()
                    || !way.nodeKeys().get(occurrence).equals(request.getValue())) {
                throw new IllegalStateException("Disconnection intent occurrence differs from source capture");
            }
        }
    }

    private static void validateAuthority(DataSet dataSet, Specification specification,
        Inventory inventory, Set<PrimitiveKey> originalLegacyMovable) {
        if (specification.selectedWayKey().type() != PrimitiveKey.Type.WAY
            || specification.selectedWayKey().identityKind() != PrimitiveKey.IdentityKind.OSM_UNIQUE) {
            throw new IllegalStateException("Selected way identity is invalid");
        }
        OsmPrimitive selectedPrimitive = inventory.require(specification.selectedWayKey());
        if (!(selectedPrimitive instanceof Way selected) || selected.isDeleted() || selected.isIncomplete()
            || selected.hasIncompleteNodes() || selected.getNodesCount() < 2
            || specification.selectedRange().lastIndex() >= selected.getNodesCount()) {
            throw new IllegalStateException("Selected way or occurrence range is incomplete");
        }
        SelectionIntegrity.requireNoRepeatedNodeOccurrences(selected,
            specification.selectedRange().firstIndex(), specification.selectedRange().lastIndex());
        Set<PrimitiveKey> allAuthority = new LinkedHashSet<>(specification.editableExistingKeys());
        allAuthority.addAll(specification.movableExistingNodeKeys());
        allAuthority.addAll(specification.removableExistingNodeKeys());
        allAuthority.addAll(specification.explicitlyProtectedNodeKeys());
        for (PrimitiveKey key : allAuthority) {
            if (key.identityKind() != PrimitiveKey.IdentityKind.OSM_UNIQUE) {
                throw new IllegalStateException("Capture authority requires existing primitive identities");
            }
            OsmPrimitive primitive = inventory.require(key);
            if (primitive.getDataSet() != dataSet || primitive.isDeleted() || primitive.isIncomplete()) {
                throw new IllegalStateException("Capture authority refers to unusable live data: " + key);
            }
        }
        if (!specification.editableExistingKeys().containsAll(specification.movableExistingNodeKeys())
            || !specification.editableExistingKeys().containsAll(specification.removableExistingNodeKeys())
            || !java.util.Collections.disjoint(specification.movableExistingNodeKeys(),
                specification.removableExistingNodeKeys())
            || !java.util.Collections.disjoint(specification.explicitlyProtectedNodeKeys(),
                specification.movableExistingNodeKeys())
            || !java.util.Collections.disjoint(specification.explicitlyProtectedNodeKeys(),
                specification.removableExistingNodeKeys())
            || specification.movableExistingNodeKeys().stream().anyMatch(key -> key.type() != PrimitiveKey.Type.NODE)
            || specification.removableExistingNodeKeys().stream().anyMatch(key -> key.type() != PrimitiveKey.Type.NODE)
            || specification.explicitlyProtectedNodeKeys().stream()
                .anyMatch(key -> key.type() != PrimitiveKey.Type.NODE)) {
            throw new IllegalStateException("Capture node authority is inconsistent");
        }
        validateOccurrenceAuthority(specification, inventory);
        boolean incidentOccurrenceAuthority = specification.editableWayOccurrences().keySet().stream()
            .anyMatch(key -> !key.equals(specification.selectedWayKey()));
        if (specification.editableExistingKeys().stream().anyMatch(key ->
            key.type() == PrimitiveKey.Type.RELATION
                && specification.permissions().junctionPolicy() != JunctionPolicy.REATTACH)
            || incidentOccurrenceAuthority
                && specification.permissions().junctionPolicy() == JunctionPolicy.FIXED
            || incidentOccurrenceAuthority
                && specification.permissions().junctionPolicy() == JunctionPolicy.LEGACY_BOUNDED_MOVE
                && !legacyIncidentMoveAuthority(specification, inventory, selected, originalLegacyMovable)
            || specification.permissions().junctionPolicy() == JunctionPolicy.REATTACH
                && !boundedReattachmentAuthority(specification, inventory, selected)) {
            throw new IllegalStateException("Capture authority exceeds accepted recovery permissions");
        }
        if (specification.permissions().junctionPolicy() == JunctionPolicy.FIXED) {
            PrimitiveKey first = key(selected.getNode(specification.selectedRange().firstIndex()));
            PrimitiveKey last = key(selected.getNode(specification.selectedRange().lastIndex()));
            if (specification.movableExistingNodeKeys().contains(first)
                || specification.movableExistingNodeKeys().contains(last)) {
                throw new IllegalStateException("Fixed selected boundaries cannot be movable");
            }
        }
    }

    private static boolean legacyIncidentMoveAuthority(Specification specification,
            Inventory inventory, Way selected, Set<PrimitiveKey> originalLegacyMovable) {
        Set<PrimitiveKey> selectedBoundaries = Set.of(
            key(selected.getNode(specification.selectedRange().firstIndex())),
            key(selected.getNode(specification.selectedRange().lastIndex())));
        for (Map.Entry<PrimitiveKey, List<OccurrenceRange>> entry
                : specification.editableWayOccurrences().entrySet()) {
            if (entry.getKey().equals(specification.selectedWayKey())) {
                continue;
            }
            Way incident = (Way) inventory.require(entry.getKey());
            for (OccurrenceRange range : entry.getValue()) {
                if (range.size() != 1) {
                    return false;
                }
                PrimitiveKey node = key(incident.getNode(range.firstIndex()));
                if ((!selectedBoundaries.contains(node) && !originalLegacyMovable.contains(node))
                        || !specification.movableExistingNodeKeys().contains(node)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean boundedReattachmentAuthority(Specification specification,
            Inventory inventory, Way selected) {
        Set<PrimitiveKey> selectedRangeNodes = new LinkedHashSet<>();
        for (int index = specification.selectedRange().firstIndex();
                index <= specification.selectedRange().lastIndex(); index++) {
            selectedRangeNodes.add(key(selected.getNode(index)));
        }
        Set<PrimitiveKey> movableSharedJunctions = selectedRangeNodes.stream()
                .filter(specification.movableExistingNodeKeys()::contains)
                .filter(node -> inventory.referrers(node).stream()
                        .filter(key -> key.type() == PrimitiveKey.Type.WAY).count() > 1)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        Set<PrimitiveKey> selectedBoundaries = Set.of(
                key(selected.getNode(specification.selectedRange().firstIndex())),
                key(selected.getNode(specification.selectedRange().lastIndex())));
        if (specification.movableExistingNodeKeys().stream()
                .filter(selectedBoundaries::contains)
                .anyMatch(node -> !movableSharedJunctions.contains(node))) {
            return false;
        }
        for (PrimitiveKey editable : specification.editableExistingKeys()) {
            if (editable.type() == PrimitiveKey.Type.WAY
                    && !editable.equals(specification.selectedWayKey())
                    && !specification.editableWayOccurrences().containsKey(editable)) {
                return false;
            }
        }
        Set<PrimitiveKey> locallyAuthorizedNodes = new LinkedHashSet<>(selectedRangeNodes);
        for (Map.Entry<PrimitiveKey, List<OccurrenceRange>> entry
                : specification.editableWayOccurrences().entrySet()) {
            if (entry.getKey().equals(specification.selectedWayKey())) {
                continue;
            }
            Way incident = (Way) inventory.require(entry.getKey());
            if (new LinkedHashSet<>(incident.getNodes()).size() != incident.getNodesCount()) {
                return false;
            }
            Map<PrimitiveKey, Node> junctions = new LinkedHashMap<>();
            for (Node node : incident.getNodes()) {
                if (movableSharedJunctions.contains(key(node))) {
                    junctions.put(key(node), node);
                }
            }
            if (junctions.isEmpty()) {
                return false;
            }
            List<OccurrenceRange> expected = List.of();
            try {
                for (Node junction : junctions.values()) {
                    expected = JunctionAuthorityBounds.mergeOccurrenceRanges(expected,
                            List.of(JunctionAuthorityBounds.localOccurrenceRange(
                                    incident, junction, specification.metricFrame())));
                }
            } catch (IllegalArgumentException failure) {
                return false;
            }
            List<OccurrenceRange> supplied = JunctionAuthorityBounds.mergeOccurrenceRanges(
                    List.of(), entry.getValue());
            if (!expected.equals(supplied)) {
                return false;
            }
            for (OccurrenceRange range : expected) {
                for (int index = range.firstIndex(); index <= range.lastIndex(); index++) {
                    PrimitiveKey node = key(incident.getNode(index));
                    locallyAuthorizedNodes.add(node);
                    if (specification.movableExistingNodeKeys().contains(node)
                            && !movableSharedJunctions.contains(node)
                            && (index == range.firstIndex() || index == range.lastIndex()
                                || !inventory.referrers(node).equals(Set.of(entry.getKey())))) {
                        return false;
                    }
                }
            }
        }
        return specification.movableExistingNodeKeys().stream()
                .allMatch(locallyAuthorizedNodes::contains);
    }

    private static void validateOccurrenceAuthority(Specification specification, Inventory inventory) {
        if (!specification.editableWayOccurrences().containsKey(specification.selectedWayKey())) {
            throw new IllegalStateException("Selected way requires explicit occurrence authority");
        }
        for (Map.Entry<PrimitiveKey, List<OccurrenceRange>> entry
            : specification.editableWayOccurrences().entrySet()) {
            if (entry.getKey().type() != PrimitiveKey.Type.WAY
                || !specification.editableExistingKeys().contains(entry.getKey())
                || entry.getValue().isEmpty()) {
                throw new IllegalStateException("Editable way occurrence authority is inconsistent");
            }
            OsmPrimitive primitive = inventory.require(entry.getKey());
            if (!(primitive instanceof Way way) || way.getNodesCount() < 2) {
                throw new IllegalStateException("Editable occurrence way is incomplete");
            }
            int previousLast = -1;
            for (OccurrenceRange range : entry.getValue().stream()
                .sorted(Comparator.comparingInt(OccurrenceRange::firstIndex)).toList()) {
                if (range.lastIndex() >= way.getNodesCount() || range.firstIndex() <= previousLast) {
                    throw new IllegalStateException("Editable occurrence range is invalid");
                }
                if (entry.getKey().equals(specification.selectedWayKey())
                    && (range.firstIndex() < specification.selectedRange().firstIndex()
                        || range.lastIndex() > specification.selectedRange().lastIndex())) {
                    throw new IllegalStateException("Selected way authority exceeds the selected range");
                }
                previousLast = range.lastIndex();
            }
        }
    }

    private static Set<PrimitiveKey> decisionRelevantNodes(Specification specification,
        Inventory inventory) {
        Set<PrimitiveKey> result = new LinkedHashSet<>(specification.movableExistingNodeKeys());
        result.addAll(specification.removableExistingNodeKeys());
        specification.editableWayOccurrences().forEach((wayKey, ranges) -> {
            Way way = (Way) inventory.require(wayKey);
            for (OccurrenceRange range : ranges) {
                for (int index = range.firstIndex(); index <= range.lastIndex(); index++) {
                    PrimitiveKey node = key(way.getNode(index));
                    boolean fixedSelectedBoundary = wayKey.equals(specification.selectedWayKey())
                            && (index == specification.selectedRange().firstIndex()
                                || index == specification.selectedRange().lastIndex())
                            && specification.explicitlyProtectedNodeKeys().contains(node);
                    // Fixed outer boundaries need only their referrer-identity watch. Interior
                    // protected islands need complete read-only referrers to prove their bounds.
                    // Movable/removable boundaries remain in result from the initial authority.
                    if (!fixedSelectedBoundary) result.add(node);
                }
            }
        });
        return Set.copyOf(result);
    }

    private static void validateRemovalAndMovementAuthority(Specification specification,
        Inventory inventory) {
        for (PrimitiveKey key : specification.removableExistingNodeKeys()) {
            OsmPrimitive primitive = inventory.require(key);
            if (!(primitive instanceof Node node) || node.getNumKeys() != 0
                || !specification.editableExistingKeys().containsAll(inventory.referrers(key))) {
                throw new IllegalStateException("Removable node is tagged or has noneditable referrers");
            }
        }
        for (PrimitiveKey key : specification.movableExistingNodeKeys()) {
            Node node = (Node) inventory.require(key);
            if (node.getNumKeys() != 0) {
                throw new IllegalStateException(
                    "Movable node is tagged and lacks an explicit location-feature decision");
            }
            for (PrimitiveKey referrer : inventory.referrers(key)) {
                if (referrer.type() != PrimitiveKey.Type.WAY) {
                    continue;
                }
                if (!specification.editableExistingKeys().contains(referrer)
                    || !allOccurrencesAuthorized((Way) inventory.require(referrer), key,
                        specification.editableWayOccurrences().get(referrer))) {
                    throw new IllegalStateException("Movable node has a fixed incident way occurrence");
                }
                if (!referrer.equals(specification.selectedWayKey())
                    && !specification.permissions().reconstructIncidentWays()
                    && !inventory.referrers(key).contains(specification.selectedWayKey())) {
                    throw new IllegalStateException(
                        "Incident shape-node movement requires reconstruction permission");
                }
            }
        }
    }

    private static boolean allOccurrencesAuthorized(Way way, PrimitiveKey node,
        List<OccurrenceRange> ranges) {
        if (ranges == null) {
            return false;
        }
        boolean found = false;
        for (int index = 0; index < way.getNodesCount(); index++) {
            if (!key(way.getNode(index)).equals(node)) {
                continue;
            }
            found = true;
            int occurrence = index;
            if (ranges.stream().noneMatch(range -> occurrence >= range.firstIndex()
                && occurrence <= range.lastIndex())) {
                return false;
            }
        }
        return found;
    }

    private static List<ExternalPort> externalPorts(Specification specification,
        Inventory inventory) {
        List<ExternalPort> result = new ArrayList<>();
        specification.editableWayOccurrences().entrySet().stream()
            .sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                Way way = (Way) inventory.require(entry.getKey());
                List<OccurrenceRange> portRanges = entry.getKey().equals(specification.selectedWayKey())
                    ? List.of(specification.selectedRange()) : entry.getValue();
                portRanges.stream().sorted(Comparator.comparingInt(OccurrenceRange::firstIndex))
                    .forEach(range -> {
                        if (range.firstIndex() > 0
                            && !occurrenceAuthorized(portRanges, range.firstIndex() - 1)) {
                            result.add(port(way, range.firstIndex(), range.firstIndex() - 1,
                                ExternalPort.Side.BEFORE));
                        }
                        if (range.lastIndex() + 1 < way.getNodesCount()
                            && !occurrenceAuthorized(portRanges, range.lastIndex() + 1)) {
                            result.add(port(way, range.lastIndex(), range.lastIndex() + 1,
                                ExternalPort.Side.AFTER));
                        }
                    });
            });
        for (ExternalPort retained : specification.readOnlyPorts()) {
            Way way = (Way) inventory.require(retained.wayKey());
            int boundary = retained.boundaryOccurrenceIndex();
            int outside = boundary + (retained.side() == ExternalPort.Side.BEFORE ? -1 : 1);
            if (way.isDeleted() || way.isIncomplete() || way.hasIncompleteNodes()
                    || boundary < 0 || boundary >= way.getNodesCount()
                    || outside < 0 || outside >= way.getNodesCount()
                    || !inventory.referrers(retained.boundaryNodeKey())
                            .contains(retained.wayKey())
                    || !inventory.referrers(retained.outsideNeighborKey())
                            .contains(retained.wayKey())
                    || !retained.equals(port(way, boundary, outside, retained.side()))) {
                throw new IllegalStateException("Read-only external port changed after capture");
            }
            if (!result.contains(retained)) result.add(retained);
        }
        return List.copyOf(result);
    }

    private static boolean occurrenceAuthorized(List<OccurrenceRange> ranges, int occurrence) {
        return ranges.stream().anyMatch(range -> occurrence >= range.firstIndex()
            && occurrence <= range.lastIndex());
    }

    private static ExternalPort port(Way way, int boundaryIndex, int outsideIndex,
        ExternalPort.Side side) {
        Node boundary = way.getNode(boundaryIndex);
        Node outside = way.getNode(outsideIndex);
        if (!outside.isLatLonKnown()) {
            throw new IllegalStateException("External port has unknown outside geometry");
        }
        return new ExternalPort(key(way), key(boundary), key(outside), boundaryIndex, side,
            new GeographicPoint(outside.lat(), outside.lon()));
    }

    private static Set<PrimitiveKey> requireCaptured(Set<PrimitiveKey> values,
        Set<PrimitiveKey> captured, String description) {
        if (!captured.containsAll(values)) {
            throw new IllegalStateException("Capture omitted authorized " + description + " identities");
        }
        return Set.copyOf(values);
    }

    private static PrimitiveKey key(OsmPrimitive primitive) {
        PrimitiveKey.Type type = primitive instanceof Node ? PrimitiveKey.Type.NODE
            : primitive instanceof Way ? PrimitiveKey.Type.WAY
                : primitive instanceof Relation ? PrimitiveKey.Type.RELATION : null;
        if (type == null) {
            throw new IllegalStateException("Unsupported live primitive type: "
                + primitive.getClass().getName());
        }
        return PrimitiveKey.existing(type, primitive.getUniqueId());
    }

    private static final class Inventory {
        private final DataSet dataSet;
        private final Limits limits;
        private final Map<PrimitiveKey, OsmPrimitive> primitives = new LinkedHashMap<>();
        private final Map<PrimitiveKey, Set<PrimitiveKey>> incoming = new LinkedHashMap<>();
        private int examinedReferences;
        private int storedReferrers;

        private Inventory(DataSet dataSet, Limits limits) {
            this.dataSet = dataSet;
            this.limits = limits;
        }

        static Inventory scan(DataSet dataSet, Limits limits) {
            Inventory inventory = new Inventory(dataSet, limits);
            int examinedPrimitives = 0;
            for (OsmPrimitive primitive : dataSet.allPrimitives()) {
                PostprocessingValidationWork.visit();
                if (examinedPrimitives >= limits.maximumExaminedPrimitives()) {
                    throw new IllegalStateException("Network capture primitive budget exceeded");
                }
                examinedPrimitives++;
                PrimitiveKey key = key(primitive);
                if (inventory.primitives.put(key, primitive) != null) {
                    throw new IllegalStateException("Duplicate typed primitive identity in live dataset: " + key);
                }
                inventory.incoming.computeIfAbsent(key, ignored -> new LinkedHashSet<>());
                if (primitive instanceof Way way) {
                    inventory.scanWay(way);
                } else if (primitive instanceof Relation relation) {
                    inventory.scanRelation(relation);
                }
            }
            return inventory;
        }

        private void scanWay(Way way) {
            chargeExaminedReferences(way.getNodesCount());
            PrimitiveKey referrer = key(way);
            for (int index = 0; index < way.getNodesCount(); index++) {
                addReferrer(key(way.getNode(index)), referrer);
            }
        }

        private void scanRelation(Relation relation) {
            chargeExaminedReferences(relation.getMembersCount());
            PrimitiveKey referrer = key(relation);
            for (int index = 0; index < relation.getMembersCount(); index++) {
                RelationMember member = relation.getMember(index);
                addReferrer(key(member.getMember()), referrer);
            }
        }

        private void chargeExaminedReferences(int amount) {
            if (amount < 0 || amount > limits.maximumExaminedReferences() - examinedReferences) {
                throw new IllegalStateException("Network capture reference scan budget exceeded");
            }
            examinedReferences += amount;
        }

        private void addReferrer(PrimitiveKey target, PrimitiveKey referrer) {
            PostprocessingValidationWork.visit();
            if (incoming.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).add(referrer)) {
                if (storedReferrers >= limits.maximumExaminedReferences()) {
                    throw new IllegalStateException("Network capture referrer index budget exceeded");
                }
                storedReferrers++;
            }
        }

        OsmPrimitive require(PrimitiveKey key) {
            OsmPrimitive primitive = primitives.get(key);
            if (primitive == null || primitive.getDataSet() != dataSet) {
                throw new IllegalStateException("Required live primitive is missing: " + key);
            }
            return primitive;
        }

        Set<PrimitiveKey> referrers(PrimitiveKey key) {
            return incoming.getOrDefault(key, Set.of());
        }
    }

    private static final class Materializer {
        private final DataSet dataSet;
        private final Inventory inventory;
        private final Limits limits;
        private final Set<PrimitiveKey> included = new LinkedHashSet<>();
        private int payloadReferences;
        private int tagEntries;

        private Materializer(DataSet dataSet, Inventory inventory, Limits limits) {
            this.dataSet = dataSet;
            this.inventory = inventory;
            this.limits = limits;
        }

        void include(PrimitiveKey key) {
            ArrayDeque<PrimitiveKey> pending = new ArrayDeque<>();
            pending.addLast(key);
            while (!pending.isEmpty()) {
                PrimitiveKey current = pending.removeLast();
                if (included.contains(current)) {
                    continue;
                }
                OsmPrimitive primitive = inventory.require(current);
                if (primitive.getDataSet() != dataSet || primitive.isDeleted() || primitive.isIncomplete()) {
                    throw new IllegalStateException("Required primitive is incomplete or deleted: " + current);
                }
                if (included.size() >= limits.maximumMaterializedPrimitives()) {
                    throw new IllegalStateException("Network capture materialized primitive budget exceeded");
                }
                chargeTags(primitive.getNumKeys());
                included.add(current);
                if (primitive instanceof Node node) {
                    if (!node.isLatLonKnown()) {
                        throw new IllegalStateException("Required node has unknown coordinates: " + current);
                    }
                } else if (primitive instanceof Way way) {
                    if (way.hasIncompleteNodes() || way.getNodesCount() < 2) {
                        throw new IllegalStateException("Required way geometry is incomplete: " + current);
                    }
                    chargePayloadReferences(way.getNodesCount());
                    for (int index = way.getNodesCount() - 1; index >= 0; index--) {
                        pending.addLast(key(way.getNode(index)));
                    }
                } else if (primitive instanceof Relation relation) {
                    if (relation.hasIncompleteMembers()) {
                        throw new IllegalStateException("Required relation members are incomplete: " + current);
                    }
                    chargePayloadReferences(relation.getMembersCount());
                    for (int index = relation.getMembersCount() - 1; index >= 0; index--) {
                        pending.addLast(key(relation.getMember(index).getMember()));
                    }
                }
            }
        }

        private void chargePayloadReferences(int amount) {
            if (amount < 0 || amount > limits.maximumMaterializedReferences() - payloadReferences) {
                throw new IllegalStateException("Network capture materialized reference budget exceeded");
            }
            payloadReferences += amount;
        }

        private void chargeTags(int amount) {
            if (amount < 0 || amount > limits.maximumTagEntries() - tagEntries) {
                throw new IllegalStateException("Network capture tag budget exceeded");
            }
            tagEntries += amount;
        }

        Set<PrimitiveKey> keys() {
            return Set.copyOf(included);
        }

        Map<PrimitiveKey, DetachedPrimitive> detach() {
            Map<PrimitiveKey, DetachedPrimitive> result = new LinkedHashMap<>();
            included.stream().sorted(PostprocessingValidationWork.naturalOrder()).forEach(key -> {
                PostprocessingValidationWork.visit();
                result.put(key, detach(inventory.require(key)));
            });
            return Map.copyOf(result);
        }

        Map<PrimitiveKey, Set<PrimitiveKey>> watches() {
            long total = 0;
            for (PrimitiveKey key : included.stream().sorted(PostprocessingValidationWork.naturalOrder()).toList()) {
                PostprocessingValidationWork.visit();
                Set<PrimitiveKey> refs = inventory.referrers(key);
                total += refs.size();
                if (total > limits.maximumWatchIdentities()) {
                    throw new IllegalStateException("Network capture watch identity budget exceeded");
                }
            }
            Map<PrimitiveKey, Set<PrimitiveKey>> result = new LinkedHashMap<>();
            for (PrimitiveKey key : included.stream().sorted(PostprocessingValidationWork.naturalOrder()).toList()) {
                PostprocessingValidationWork.visit();
                Set<PrimitiveKey> refs = inventory.referrers(key);
                result.put(key, Set.copyOf(refs));
            }
            return Map.copyOf(result);
        }

        NonTransportSemanticWitness semanticWitness(NetworkSnapshot core) {
            Map<PrimitiveKey, NonTransportSemanticWitness.RelationEvidence> relations = new LinkedHashMap<>();
            Map<PrimitiveKey, Boolean> memberCompleteness = new LinkedHashMap<>();
            ArrayDeque<PrimitiveKey> pending = new ArrayDeque<>();
            core.primitives().values().stream().filter(DetachedWay.class::isInstance)
                    .map(DetachedPrimitive::key).sorted().forEach(way -> inventory.referrers(way)
                            .stream().filter(key -> key.type() == PrimitiveKey.Type.RELATION)
                            .sorted().forEach(pending::addLast));
            long watched = core.incomingReferrerWatches().values().stream().mapToLong(Set::size).sum();
            while (!pending.isEmpty()) {
                PostprocessingValidationWork.visit();
                PrimitiveKey relationKey = pending.removeFirst();
                if (relations.containsKey(relationKey)) continue;
                Relation relation = (Relation) inventory.require(relationKey);
                if (core.primitives().size() + relations.size() >= limits.maximumMaterializedPrimitives()) {
                    throw new IllegalStateException("Semantic witness primitive budget exceeded");
                }
                chargeTags(relation.getNumKeys());
                chargePayloadReferences(relation.getMembersCount());
                Set<PrimitiveKey> parents = Set.copyOf(inventory.referrers(relationKey));
                watched += parents.size();
                if (watched > limits.maximumWatchIdentities()) {
                    throw new IllegalStateException("Semantic witness watch budget exceeded");
                }
                List<NonTransportSemanticWitness.Member> members = new ArrayList<>();
                for (RelationMember member : relation.getMembers()) {
                    PostprocessingValidationWork.visit();
                    OsmPrimitive primitive = member.getMember();
                    boolean complete = memberCompleteness.computeIfAbsent(key(primitive),
                            ignored -> semanticMemberComplete(primitive));
                    members.add(new NonTransportSemanticWitness.Member(key(primitive), member.getRole(), complete));
                }
                relations.put(relationKey, new NonTransportSemanticWitness.RelationEvidence(
                        relationKey, relation.getKeys(), members,
                        !relation.isIncomplete() && !relation.hasIncompleteMembers(),
                        relation.isDeleted(), relation.isModified(), parents,
                        java.util.Optional.of(!relation.isIncomplete())));
                parents.stream().sorted().forEach(pending::addLast);
            }
            return new NonTransportSemanticWitness(core.canonicalHash(), core.datasetIdentity(),
                    core.sourceGeneration(), relations);
        }

        private boolean semanticMemberComplete(OsmPrimitive primitive) {
            if (primitive.getDataSet() != dataSet || primitive.isDeleted() || primitive.isIncomplete()) return false;
            if (primitive instanceof Way way) {
                inventory.chargeExaminedReferences(way.getNodesCount());
                if (way.getNodesCount() < 2) return false;
                for (Node node : way.getNodes()) {
                    PostprocessingValidationWork.visit();
                    if (node.getDataSet() != dataSet || node.isDeleted() || node.isIncomplete()
                            || !node.isLatLonKnown()) return false;
                }
            } else if (primitive instanceof Node node) {
                return node.isLatLonKnown();
            } else if (primitive instanceof Relation relation) {
                inventory.chargeExaminedReferences(relation.getMembersCount());
                return !relation.hasIncompleteMembers();
            }
            return true;
        }

        private static DetachedPrimitive detach(OsmPrimitive primitive) {
            PrimitiveKey key = key(primitive);
            Map<String, String> tags = Map.copyOf(primitive.getKeys());
            if (primitive instanceof Node node) {
                return new DetachedNode(key, new GeographicPoint(node.lat(), node.lon()), tags,
                    false, node.isModified());
            }
            if (primitive instanceof Way way) {
                List<PrimitiveKey> nodes = new ArrayList<>(way.getNodesCount());
                for (int index = 0; index < way.getNodesCount(); index++) {
                    PostprocessingValidationWork.visit();
                    nodes.add(key(way.getNode(index)));
                }
                return new DetachedWay(key, nodes, tags, false, way.isModified());
            }
            Relation relation = (Relation) primitive;
            List<DetachedRelationMember> members = new ArrayList<>(relation.getMembersCount());
            for (int index = 0; index < relation.getMembersCount(); index++) {
                PostprocessingValidationWork.visit();
                RelationMember member = relation.getMember(index);
                members.add(new DetachedRelationMember(key(member.getMember()), member.getRole()));
            }
            return new DetachedRelation(key, members, tags, false, relation.isModified());
        }
    }
}
