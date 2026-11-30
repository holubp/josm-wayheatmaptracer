package org.openstreetmap.josm.plugins.wayheatmaptracer.model;

import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.ClosedWayGeometry;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement.RefinementEditOverride;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernSingleWayEditPlanAdapter.MoveChordPermit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Immutable complete before/after network edit reviewed and applied as one transaction. */
public record AlignmentEditPlan(
    PrimitiveKey selectedWayKey,
    OccurrenceRange selectedRange,
    NetworkSnapshot before,
    NetworkSnapshot after,
    LocalMetricFrame metricFrame,
    RecoveryPermissions permissions,
    String settingsHash,
    String evidenceHash,
    String parameterHash,
    String routeIdentity,
    Map<PrimitiveKey, List<GeographicPoint>> finalPreviewWays,
    ValidationReport validation,
    NetworkSnapshot disconnectionSource,
    Map<Integer, PrimitiveKey> disconnectedOccurrenceReplacements,
    AlignmentMode disconnectionGeometryMode,
    LegacyMoveChordAuthority.Facts moveChordFacts,
    MoveChordPermit moveChordPermit
) {
    private static final double MAXIMUM_JUNCTION_RELOCATION_METERS = 20.0;
    private static final double MOVEMENT_DISTANCE_EPSILON_METERS = 1.0e-6;

    /** Historical plans have no occurrence replacement authority. */
    public AlignmentEditPlan(PrimitiveKey selectedWayKey, OccurrenceRange selectedRange,
            NetworkSnapshot before, NetworkSnapshot after, LocalMetricFrame metricFrame,
            RecoveryPermissions permissions, String settingsHash, String evidenceHash,
            String parameterHash, String routeIdentity,
            Map<PrimitiveKey, List<GeographicPoint>> finalPreviewWays, ValidationReport validation) {
        this(selectedWayKey, selectedRange, before, after, metricFrame, permissions, settingsHash,
                evidenceHash, parameterHash, routeIdentity, finalPreviewWays, validation,
                null, Map.of(), null);
    }

    /** Preserves historical plans without Move-chord facts or live permission. */
    public AlignmentEditPlan(PrimitiveKey selectedWayKey, OccurrenceRange selectedRange,
            NetworkSnapshot before, NetworkSnapshot after, LocalMetricFrame metricFrame,
            RecoveryPermissions permissions, String settingsHash, String evidenceHash,
            String parameterHash, String routeIdentity,
            Map<PrimitiveKey, List<GeographicPoint>> finalPreviewWays, ValidationReport validation,
            NetworkSnapshot disconnectionSource, Map<Integer, PrimitiveKey> disconnectedOccurrenceReplacements,
            AlignmentMode disconnectionGeometryMode) {
        this(selectedWayKey, selectedRange, before, after, metricFrame, permissions, settingsHash,
                evidenceHash, parameterHash, routeIdentity, finalPreviewWays, validation, disconnectionSource,
                disconnectedOccurrenceReplacements, disconnectionGeometryMode, null, null);
    }

    /** Copies state and proves identity, authority, geometry, preview, and permission invariants. */
    public AlignmentEditPlan {
        PostprocessingValidationWork.visit();
        if (selectedWayKey == null || selectedWayKey.type() != PrimitiveKey.Type.WAY || selectedRange == null
            || before == null || after == null || metricFrame == null || permissions == null || validation == null
            || finalPreviewWays == null || !before.datasetIdentity().equals(after.datasetIdentity())
            || before.sourceGeneration() != after.sourceGeneration()
            || !before.closure().equals(after.closure())
            || !before.primitives().containsKey(selectedWayKey) || !after.primitives().containsKey(selectedWayKey)) {
            throw new IllegalArgumentException("Edit plan snapshots, closure, or selected way are inconsistent");
        }
        settingsHash = requireText(settingsHash, "settingsHash");
        evidenceHash = requireText(evidenceHash, "evidenceHash");
        parameterHash = requireText(parameterHash, "parameterHash");
        routeIdentity = requireText(routeIdentity, "routeIdentity");
        Map<PrimitiveKey, List<GeographicPoint>> previewCopy = new LinkedHashMap<>();
        finalPreviewWays.forEach((key, points) -> {PostprocessingValidationWork.charge(points.size()+1L);previewCopy.put(key, List.copyOf(points));});
        finalPreviewWays = Map.copyOf(previewCopy);
        PostprocessingValidationWork.charge(previewCopy.size()+(long)disconnectedOccurrenceReplacements.size());
        disconnectedOccurrenceReplacements = Map.copyOf(disconnectedOccurrenceReplacements);
        DetachedWay selected = requireWay(before, selectedWayKey);
        if (selectedRange.lastIndex() >= selected.nodeKeys().size()) {
            throw new IllegalArgumentException("Selected occurrence range exceeds source way");
        }
        if (ClosedWayOccurrences.canonical(selected.nodeKeys())) {
            DetachedWay proposed = requireWay(after, selectedWayKey);
            PrimitiveKey seam = selected.nodeKeys().get(0);
            if (!ClosedWayOccurrences.canonical(proposed.nodeKeys()) || !seam.equals(proposed.nodeKeys().get(0))
                || !Objects.equals(before.primitives().get(seam), after.primitives().get(seam))
                || !Objects.equals(before.incomingReferrerWatches().get(seam), after.incomingReferrerWatches().get(seam))
                || ClosedWayOccurrences.ownsClosingPair(selected.nodeKeys(), selectedRange)
                    && !ClosedWayOccurrences.protectedPair(before, selected, selectedRange)
                || !ClosedWayGeometry.preservesDetachedRing(before.primitives(), selected, after.primitives(), proposed)) {
                throw new IllegalArgumentException("Edit plan changes the protected closure or winding of the selected way");
            }
        }
        validateIdentityNamespaces(before, after);
        validateProposedReferrerWatches(before, after);
        Set<PrimitiveKey> writeSet = writeSet(before, after);
        if (writeSet.isEmpty()) {
            throw new IllegalArgumentException("An edit plan must contain a material change");
        }
        validateDisconnectionAuthority(selectedWayKey, selectedRange, before, after, permissions,
                disconnectionSource, disconnectedOccurrenceReplacements, disconnectionGeometryMode);
        validateCreatedAndRemoved(before, after, writeSet, disconnectedOccurrenceReplacements);
        validateNodeMovementAuthority(before, after, selectedWayKey, selectedRange, permissions,
            metricFrame);
        Set<PrimitiveKey> changedExisting = writeSet.stream().peek(meteredValue -> PostprocessingValidationWork.visit())
            .filter(before.primitives()::containsKey).collect(Collectors.toUnmodifiableSet());
        if (!before.closure().editableExistingKeys().containsAll(changedExisting)) {
            throw new IllegalArgumentException("Structural diff exceeds explicit primitive edit authority");
        }
        validateSemanticChanges(before, after, writeSet, permissions, selectedWayKey);
        validateOccurrenceAuthority(before, after, writeSet, permissions, selectedWayKey,
                disconnectedOccurrenceReplacements);
        boolean usesMoveChord = validateMetricAuthority(before, after, writeSet, metricFrame,
                selected, selectedRange, permissions);
        var measuredChords = usesMoveChord
                ? LegacyMoveChordAuthority.derive(before, after, selected, selectedRange, metricFrame, permissions) : null;
        if (!Objects.equals(measuredChords, moveChordFacts) || usesMoveChord && moveChordFacts == null
                || moveChordPermit != null && moveChordFacts == null) {
            throw new IllegalArgumentException("Move chord facts differ from the exact plan");
        }
        if (usesMoveChord && (validation.disposition() != ValidationReport.Disposition.REVIEW_REQUIRED
                || !validation.findingCodes().contains(LegacyMoveChordAuthority.REVIEW_FINDING)
                || !moveChordFacts.overRadiusOccurrences().isEmpty()
                    && !validation.findingCodes().contains(RefinementEditOverride.REVIEW_FINDING))) {
            throw new IllegalArgumentException("Move chord beyond the edit corridor requires explicit review");
        }
        if (moveChordPermit != null)
            moveChordPermit.requirePlan(before, after, selectedWayKey, selectedRange, metricFrame, permissions,
                    settingsHash, evidenceHash, parameterHash, routeIdentity, validation, moveChordFacts);
        Set<PrimitiveKey> affectedWays = affectedWayKeys(before, after, writeSet);
        validateDecisionReferrerPayload(before, after, writeSet, affectedWays,
            selectedWayKey, selectedRange);
        if (!finalPreviewWays.keySet().equals(affectedWays)) {
            throw new IllegalArgumentException("Final preview must contain exactly every affected way geometry");
        }
        validatePreviewMatchesAfter(after, finalPreviewWays);
    }

    /** Returns all changed, created, and removed typed primitive identities. */
    public Set<PrimitiveKey> writePrimitiveKeys() {
        return writeSet(before, after);
    }

    private static void validateDisconnectionAuthority(PrimitiveKey selectedKey, OccurrenceRange range,
            NetworkSnapshot before, NetworkSnapshot after, RecoveryPermissions permissions,
            NetworkSnapshot source, Map<Integer, PrimitiveKey> replacements, AlignmentMode mode) {
        var intent = permissions.sharedNodeDisconnectionIntent();
        if (intent.isEmpty()) {
            if (source != null || !replacements.isEmpty() || mode != null
                    || !after.proposedPortReplacements().isEmpty()) {
                throw new IllegalArgumentException("Empty intent cannot carry disconnection plan authority");
            }
            return;
        }
        var planner = org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.SharedNodeDisconnectionPlanner
                .replacements(source, intent);
        org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.SharedNodeDisconnectionPlanner
                .requireSourceParity(source, before, intent);
        if (!planner.equals(replacements) || !intent.selectedWayKey().equals(selectedKey)
                || !intent.selectedRange().equals(range)
                || mode != AlignmentMode.PRECISE_SHAPE && mode != AlignmentMode.MOVE_EXISTING_NODES
                || permissions.junctionPolicy() != JunctionPolicy.FIXED || permissions.reconstructIncidentWays()) {
            throw new IllegalArgumentException("Disconnection plan lacks exact replacement authority");
        }
        Map<ExternalPort, PrimitiveKey> expectedPorts = new LinkedHashMap<>();
        for (var port : before.closure().externalPorts()) {
            PostprocessingValidationWork.visit();
            if (port.wayKey().equals(selectedKey) && replacements.containsKey(port.boundaryOccurrenceIndex())) {
                expectedPorts.put(port, replacements.get(port.boundaryOccurrenceIndex()));
            }
        }
        if (!after.proposedPortReplacements().equals(expectedPorts)) {
            throw new IllegalArgumentException("Disconnection proposed ports differ from exact chosen boundary authority");
        }
        DetachedWay original = requireWay(before, selectedKey);
        DetachedWay proposed = requireWay(after, selectedKey);
        Map<PrimitiveKey, PrimitiveKey> normalized = new LinkedHashMap<>();
        replacements.forEach((index, replacement) -> { PostprocessingValidationWork.visit();
            PrimitiveKey originalKey = original.nodeKeys().get(index);
            if (!Objects.equals(before.primitives().get(originalKey), after.primitives().get(originalKey))
                    || before.primitives().containsKey(replacement)
                    || !(after.primitives().get(replacement) instanceof DetachedNode newNode)
                    || !newNode.tags().isEmpty() || newNode.deleted()
                    || proposed.nodeKeys().stream().peek(meteredValue -> PostprocessingValidationWork.visit()).filter(replacement::equals).count() != 1
                    || proposed.nodeKeys().contains(originalKey)
                    || !after.incomingReferrerWatches().getOrDefault(replacement, Set.of()).equals(Set.of(selectedKey))) {
                throw new IllegalArgumentException("Disconnection replacement is missing or changes its original/referrers");
            }
            if ((index == range.firstIndex() || index == range.lastIndex())
                    && !newNode.coordinate().equals(((DetachedNode) before.primitives().get(originalKey)).coordinate())) {
                throw new IllegalArgumentException("Disconnection cannot move a fixed selected endpoint");
            }
            normalized.put(replacement, originalKey);
        });
        before.primitives().forEach((key, primitive) -> { PostprocessingValidationWork.visit();
            boolean contextual = key.type() != PrimitiveKey.Type.NODE && !key.equals(selectedKey)
                    || key.type() == PrimitiveKey.Type.NODE && before.incomingReferrerWatches().get(key)
                            .stream().peek(meteredValue -> PostprocessingValidationWork.visit()).anyMatch(ref -> ref.type() == PrimitiveKey.Type.WAY && !ref.equals(selectedKey));
            if (contextual && !Objects.equals(primitive, after.primitives().get(key))) {
                throw new IllegalArgumentException("Disconnection must preserve every contextual primitive");
            }
        });
        if (mode == AlignmentMode.MOVE_EXISTING_NODES) {
            Set<PrimitiveKey> added = new LinkedHashSet<>(after.primitives().keySet());
            added.removeAll(before.primitives().keySet());
            if (!added.equals(Set.copyOf(replacements.values()))
                    || !original.nodeKeys().equals(proposed.nodeKeys().stream().peek(meteredValue -> PostprocessingValidationWork.visit())
                            .map(key -> normalized.getOrDefault(key, key)).toList())) {
                throw new IllegalArgumentException("Move Nodes creates only exact chosen occurrence replacements");
            }
        }
    }

    /** Returns every way whose visible geometry changes, including shared-node movement. */
    public Set<PrimitiveKey> affectedWayKeys() {
        return affectedWayKeys(before, after, writePrimitiveKeys());
    }

    /** Returns proposed plan-local nodes absent from the before snapshot. */
    public Map<PrimitiveKey, DetachedPrimitive> createdPrimitives() {
        return difference(after.primitives(), before.primitives().keySet());
    }

    /** Returns explicitly authorized existing shape nodes absent from the after snapshot. */
    public Map<PrimitiveKey, DetachedPrimitive> removedPrimitives() {
        return difference(before.primitives(), after.primitives().keySet());
    }

    /** Returns the schema-versioned identity that review confirmation binds to. */
    public String canonicalHash() {
        boolean completeFrame = metricFrame.hasCompleteNumericalIdentity();
        CanonicalEncoder encoder = new CanonicalEncoder().field(
                completeFrame ? "alignment-edit-plan-v5" : "alignment-edit-plan-v4");
        NetworkSnapshot.encodeKey(encoder, selectedWayKey);
        encoder.field(selectedRange.firstIndex()).field(selectedRange.lastIndex())
            .field(before.canonicalHash()).field(after.canonicalHash())
            .field(metricFrame.projectionId())
            .field(Double.toHexString(metricFrame.origin().latitudeDegrees()))
            .field(Double.toHexString(metricFrame.origin().longitudeDegrees()))
            .field(metricFrame.distortionCertificate().method())
            .field(Double.toHexString(metricFrame.distortionCertificate().maximumRelativeDistanceError()))
            .field(Double.toHexString(metricFrame.distortionCertificate().southWest().latitudeDegrees()))
            .field(Double.toHexString(metricFrame.distortionCertificate().southWest().longitudeDegrees()))
            .field(Double.toHexString(metricFrame.distortionCertificate().northEast().latitudeDegrees()))
            .field(Double.toHexString(metricFrame.distortionCertificate().northEast().longitudeDegrees()));
        if (completeFrame) {
            encoder.field(Double.toHexString(metricFrame.distortionCertificate().eastMetersPerRadian()))
                .field(Double.toHexString(metricFrame.distortionCertificate().northMetersPerRadian()));
        }
        encoder.field(settingsHash).field(evidenceHash).field(parameterHash).field(routeIdentity)
            .field(permissions.canonicalIdentity()).field(validation.disposition().name());
        if (disconnectionSource != null) {
            encoder.field("disconnection-plan-v1").field(disconnectionSource.canonicalHash())
                    .field(disconnectionGeometryMode.name());
            disconnectedOccurrenceReplacements.entrySet().stream().peek(meteredValue -> PostprocessingValidationWork.visit()).sorted(PostprocessingValidationWork.comparator(Map.Entry.comparingByKey()))
                    .forEach(entry -> NetworkSnapshot.encodeKey(encoder.field(entry.getKey()), entry.getValue()));
        }
        if (before.semanticWitness() != null) {
            encoder.field("semantic-witness").field(before.semanticWitness().canonicalHash());
        }
        if (moveChordFacts != null) {
            encoder.field("legacy-move-chords-v1").field(moveChordFacts.chordStarts().size());
            moveChordFacts.chordStarts().forEach(encoder::field);
            encoder.field(moveChordFacts.overRadiusOccurrences().size());
            moveChordFacts.overRadiusOccurrences().forEach(encoder::field);
        }
        validation.findingCodes().forEach(code -> encoder.field("finding").field(code));
        finalPreviewWays.entrySet().stream().peek(meteredValue -> PostprocessingValidationWork.visit()).sorted(PostprocessingValidationWork.comparator(Map.Entry.comparingByKey())).forEach(entry -> { PostprocessingValidationWork.visit();
            NetworkSnapshot.encodeKey(encoder.field("preview-way"), entry.getKey());
            entry.getValue().forEach(point -> encoder.field(Double.toHexString(point.latitudeDegrees()))
                .field(Double.toHexString(point.longitudeDegrees())));
        });
        return encoder.sha256();
    }

    private static void validateIdentityNamespaces(NetworkSnapshot before, NetworkSnapshot after) {
        if (!before.primitives().keySet().equals(before.closure().primitiveKeys())
            || before.primitives().keySet().stream().peek(meteredValue -> PostprocessingValidationWork.visit())
                .anyMatch(key -> key.identityKind() != PrimitiveKey.IdentityKind.OSM_UNIQUE)) {
            throw new IllegalArgumentException("Before snapshot must materialize the complete existing closure");
        }
        Set<PrimitiveKey> added = new LinkedHashSet<>(after.primitives().keySet());
        added.removeAll(before.primitives().keySet());
        if (added.stream().peek(meteredValue -> PostprocessingValidationWork.visit()).anyMatch(key -> key.identityKind() != PrimitiveKey.IdentityKind.PLAN_LOCAL
            || key.type() != PrimitiveKey.Type.NODE)) {
            throw new IllegalArgumentException("Only plan-local nodes may be created by v0.22 alignment");
        }
    }

    private static void validateProposedReferrerWatches(NetworkSnapshot before,
        NetworkSnapshot after) {
        Map<PrimitiveKey, Set<PrimitiveKey>> expected = new LinkedHashMap<>();
        Map<PrimitiveKey, Set<PrimitiveKey>> beforeInternal = before.internalIncomingReferrers();
        Map<PrimitiveKey, Set<PrimitiveKey>> afterInternal = after.internalIncomingReferrers();
        for (PrimitiveKey target : after.primitives().keySet()) {
            PostprocessingValidationWork.visit();
            Set<PrimitiveKey> refs = new LinkedHashSet<>(afterInternal.get(target));
            if (before.primitives().containsKey(target)) {
                Set<PrimitiveKey> external = new LinkedHashSet<>(
                    before.incomingReferrerWatches().get(target));
                external.removeAll(beforeInternal.get(target));
                refs.addAll(external);
            }
            expected.put(target, Set.copyOf(refs));
        }
        Set<PrimitiveKey> removed = new LinkedHashSet<>(before.primitives().keySet());
        removed.removeAll(after.primitives().keySet());
        for (PrimitiveKey target : removed) {
            PostprocessingValidationWork.visit();
            Set<PrimitiveKey> external = new LinkedHashSet<>(
                before.incomingReferrerWatches().get(target));
            external.removeAll(beforeInternal.get(target));
            if (!external.isEmpty()) {
                throw new IllegalArgumentException(
                    "Removed primitive retains an external referrer watch");
            }
        }
        if (!expected.equals(after.incomingReferrerWatches())) {
            throw new IllegalArgumentException(
                "Proposed referrer watches do not match the exact derived graph");
        }
    }

    private static void validateCreatedAndRemoved(NetworkSnapshot before, NetworkSnapshot after,
        Set<PrimitiveKey> writeSet, Map<Integer, PrimitiveKey> replacements) {
        Set<PrimitiveKey> added = new LinkedHashSet<>(after.primitives().keySet());
        added.removeAll(before.primitives().keySet());
        if (!before.closure().mayCreateNodes() && !replacements.values().containsAll(added)) {
            throw new IllegalArgumentException("Closure does not authorize new nodes");
        }
        for (PrimitiveKey key : added) {
            PostprocessingValidationWork.visit();
            DetachedNode node = (DetachedNode) after.primitives().get(key);
            if (!node.tags().isEmpty()) {
                throw new IllegalArgumentException("Plan-local alignment shape nodes must be untagged");
            }
        }
        Set<PrimitiveKey> removed = new LinkedHashSet<>(before.primitives().keySet());
        removed.removeAll(after.primitives().keySet());
        if (!before.closure().removableExistingNodeKeys().containsAll(removed)) {
            throw new IllegalArgumentException("Removed primitives exceed the explicit safe-removal set");
        }
        for (PrimitiveKey key : removed) {
            PostprocessingValidationWork.visit();
            DetachedPrimitive primitive = before.primitives().get(key);
            if (!(primitive instanceof DetachedNode node) || !node.tags().isEmpty()) {
                throw new IllegalArgumentException("Only authorized untagged unreferenced nodes may be removed");
            }
            Set<PrimitiveKey> oldReferrers = before.incomingReferrerWatches().get(key);
            if (!writeSet.containsAll(oldReferrers)) {
                throw new IllegalArgumentException("Every old referrer of a removed node must be rewritten");
            }
        }
    }

    private static void validateNodeMovementAuthority(NetworkSnapshot before, NetworkSnapshot after,
        PrimitiveKey selectedWayKey, OccurrenceRange selectedRange, RecoveryPermissions permissions,
        LocalMetricFrame metricFrame) {
        Set<PrimitiveKey> movable = before.closure().movableExistingNodeKeys();
        Set<PrimitiveKey> protectedNodes = before.closure().protectedExistingNodeKeys();
        for (Map.Entry<PrimitiveKey, DetachedPrimitive> entry : before.primitives().entrySet()) {
            PostprocessingValidationWork.visit();
            if (!(entry.getValue() instanceof DetachedNode oldNode)
                || !(after.primitives().get(entry.getKey()) instanceof DetachedNode newNode)
                || oldNode.coordinate().equals(newNode.coordinate())) {
                continue;
            }
            PrimitiveKey nodeKey = entry.getKey();
            if (!movable.contains(nodeKey) || protectedNodes.contains(nodeKey)) {
                throw new IllegalArgumentException("Moved existing node lacks explicit movement authority");
            }
            for (DetachedPrimitive primitive : before.primitives().values()) {
            PostprocessingValidationWork.visit();
                if (!(primitive instanceof DetachedWay way)) {
                    continue;
                }
                for (int occurrence = 0; occurrence < way.nodeKeys().size(); occurrence++) {
            PostprocessingValidationWork.visit();
                    if (!way.nodeKeys().get(occurrence).equals(nodeKey)) {
                        continue;
                    }
                    boolean occurrenceEditable = occurrenceAuthorized(before.closure(), way.key(), occurrence);
                    boolean selectedBoundary = way.key().equals(selectedWayKey)
                        && (occurrence == selectedRange.firstIndex() || occurrence == selectedRange.lastIndex());
                    if (!occurrenceEditable
                        || selectedBoundary && permissions.junctionPolicy() == JunctionPolicy.FIXED) {
                        throw new IllegalArgumentException("Moved node occurrence is fixed by selection authority");
                    }
                    if (selectedBoundary && permissions.junctionPolicy() == JunctionPolicy.REATTACH
                            && !nodeSharedWithSelected(before, nodeKey, selectedWayKey)) {
                        throw new IllegalArgumentException(
                                "Junction reattachment cannot move an ordinary selected endpoint");
                    }
                    if (selectedBoundary && permissions.junctionPolicy() == JunctionPolicy.REATTACH
                            && metricFrame.toMetric(oldNode.coordinate()).distanceTo(
                                    metricFrame.toMetric(newNode.coordinate()))
                                > MAXIMUM_JUNCTION_RELOCATION_METERS
                                    + MOVEMENT_DISTANCE_EPSILON_METERS) {
                        throw new IllegalArgumentException(
                                "Junction reattachment exceeds the 20 metre relocation bound");
                    }
                    if (!way.key().equals(selectedWayKey) && !permissions.reconstructIncidentWays()
                        && !nodeSharedWithSelected(before, nodeKey, selectedWayKey)) {
                        throw new IllegalArgumentException(
                            "Incident shape-node movement requires reconstruction permission");
                    }
                }
            }
        }
    }

    private static boolean occurrenceAuthorized(ClosureDescriptor closure, PrimitiveKey wayKey, int occurrence) {
        List<OccurrenceRange> ranges = closure.editableWayOccurrences().get(wayKey);
        return ranges != null && ranges.stream().peek(meteredValue -> PostprocessingValidationWork.visit()).anyMatch(range -> occurrence >= range.firstIndex()
            && occurrence <= range.lastIndex());
    }

    private static boolean nodeSharedWithSelected(NetworkSnapshot snapshot, PrimitiveKey nodeKey,
        PrimitiveKey selectedWayKey) {
        Set<PrimitiveKey> referrers = snapshot.incomingReferrerWatches().get(nodeKey);
        return referrers.contains(selectedWayKey) && referrers.stream().peek(meteredValue -> PostprocessingValidationWork.visit())
            .anyMatch(key -> key.type() == PrimitiveKey.Type.WAY && !key.equals(selectedWayKey));
    }

    private static void validateSemanticChanges(NetworkSnapshot before, NetworkSnapshot after,
        Set<PrimitiveKey> writes, RecoveryPermissions permissions, PrimitiveKey selectedWayKey) {
        for (PrimitiveKey key : writes) {
            PostprocessingValidationWork.visit();
            DetachedPrimitive oldValue = before.primitives().get(key);
            DetachedPrimitive newValue = after.primitives().get(key);
            if (oldValue == null || newValue == null) {
                continue;
            }
            if (!oldValue.tags().equals(newValue.tags())) {
                throw new IllegalArgumentException("Alignment edit plans cannot retag existing primitives");
            }
            if (oldValue instanceof DetachedRelation oldRelation
                && newValue instanceof DetachedRelation newRelation) {
                if (permissions.junctionPolicy() != JunctionPolicy.REATTACH
                    || !relationSemanticsPreserved(before, after, oldRelation, newRelation)) {
                    throw new IllegalArgumentException("Relation member edits exceed reattachment semantics");
                }
            }
            if (oldValue instanceof DetachedWay && !key.equals(selectedWayKey)
                && permissions.junctionPolicy() != JunctionPolicy.REATTACH) {
                throw new IllegalArgumentException("Incident-way edits require explicit junction reattachment");
            }
        }
    }

    private static boolean relationSemanticsPreserved(NetworkSnapshot beforeSnapshot,
        NetworkSnapshot afterSnapshot, DetachedRelation before, DetachedRelation after) {
        if (before.members().equals(after.members())) {
            return true;
        }
        if (!"restriction".equals(before.tags().get("type"))
            || before.members().size() != after.members().size()) {
            return false;
        }
        int differences = 0;
        PrimitiveKey oldVia = null;
        PrimitiveKey newVia = null;
        for (int index = 0; index < before.members().size(); index++) {
            PostprocessingValidationWork.visit();
            DetachedRelationMember left = before.members().get(index);
            DetachedRelationMember right = after.members().get(index);
            if (left.equals(right)) {
                continue;
            }
            differences++;
            if (!"via".equals(left.role()) || !left.role().equals(right.role())
                || left.memberKey().type() != PrimitiveKey.Type.NODE
                || right.memberKey().type() != PrimitiveKey.Type.NODE) {
                return false;
            }
            oldVia = left.memberKey();
            newVia = right.memberKey();
        }
        if (differences != 1 || oldVia == null || newVia == null) {
            return false;
        }
        PrimitiveKey from = uniqueWayMember(before.members(), "from");
        PrimitiveKey to = uniqueWayMember(before.members(), "to");
        return from != null && to != null
            && beforeSnapshot.closure().removableExistingNodeKeys().contains(oldVia)
            && !afterSnapshot.primitives().containsKey(oldVia)
            && !beforeSnapshot.primitives().containsKey(newVia)
            && newVia.identityKind() == PrimitiveKey.IdentityKind.PLAN_LOCAL
            && wayContains(beforeSnapshot, from, oldVia) && wayContains(beforeSnapshot, to, oldVia)
            && wayContains(afterSnapshot, from, newVia) && wayContains(afterSnapshot, to, newVia);
    }

    private static PrimitiveKey uniqueWayMember(List<DetachedRelationMember> members, String role) {
        PrimitiveKey result = null;
        for (DetachedRelationMember member : members) {
            PostprocessingValidationWork.visit();
            if (!role.equals(member.role())) {
                continue;
            }
            if (result != null || member.memberKey().type() != PrimitiveKey.Type.WAY) {
                return null;
            }
            result = member.memberKey();
        }
        return result;
    }

    private static boolean wayContains(NetworkSnapshot snapshot, PrimitiveKey wayKey, PrimitiveKey nodeKey) {
        DetachedPrimitive primitive = snapshot.primitives().get(wayKey);
        return primitive instanceof DetachedWay way && way.nodeKeys().contains(nodeKey);
    }

    private static void validateOccurrenceAuthority(NetworkSnapshot before, NetworkSnapshot after,
        Set<PrimitiveKey> writes, RecoveryPermissions permissions, PrimitiveKey selectedWay,
        Map<Integer, PrimitiveKey> replacements) {
        for (PrimitiveKey key : writes) {
            PostprocessingValidationWork.visit();
            DetachedPrimitive oldValue = before.primitives().get(key);
            DetachedPrimitive newValue = after.primitives().get(key);
            if (oldValue instanceof DetachedWay oldWay && newValue instanceof DetachedWay newWay
                && !oldWay.nodeKeys().equals(newWay.nodeKeys())) {
                List<OccurrenceRange> ranges = before.closure().editableWayOccurrences().get(key);
                List<PrimitiveKey> normalized = newWay.nodeKeys();
                if (key.equals(selectedWay) && !replacements.isEmpty()) {
                    Map<PrimitiveKey, PrimitiveKey> originals = new LinkedHashMap<>();
                    replacements.forEach((index, replacement) -> originals.put(replacement, oldWay.nodeKeys().get(index)));
                    normalized = newWay.nodeKeys().stream().peek(meteredValue -> PostprocessingValidationWork.visit()).map(node -> originals.getOrDefault(node, node)).toList();
                }
                if (ranges == null || !sequenceChangesAuthorized(oldWay.nodeKeys(), normalized, ranges,
                    before.closure().protectedExistingNodeKeys(),
                    before.closure().movableExistingNodeKeys(), permissions.junctionPolicy(), key.equals(selectedWay))) {
                    throw new IllegalArgumentException("Way node-list change exceeds editable occurrence ranges");
                }
            }
        }
    }

    private static boolean sequenceChangesAuthorized(List<PrimitiveKey> before, List<PrimitiveKey> after,
        List<OccurrenceRange> ranges, Set<PrimitiveKey> protectedNodes,
        Set<PrimitiveKey> movableNodes, JunctionPolicy junctionPolicy, boolean selectedWay) {
        boolean closingPair = selectedWay && ClosedWayOccurrences.canonical(before)
            && ClosedWayOccurrences.canonical(after) && before.get(0).equals(after.get(0));
        if (!closingPair && (new HashSet<>(before).size() != before.size() || new HashSet<>(after).size() != after.size())) {
            return false;
        }
        boolean[] editable = new boolean[before.size()];
        for (OccurrenceRange range : ranges) {
            PostprocessingValidationWork.visit();
            if (range.lastIndex() >= before.size()) {
                return false;
            }
            for (int index = range.firstIndex(); index <= range.lastIndex(); index++) {
            PostprocessingValidationWork.visit();
                editable[index] = !protectedNodes.contains(before.get(index));
            }
        }
        List<Integer> fixedBeforeIndexes = new ArrayList<>();
        for (int index = 0; index < before.size(); index++) {
            PostprocessingValidationWork.visit();
            if (!editable[index]) {
                fixedBeforeIndexes.add(index);
            }
        }
        int previousBefore = -1;
        int previousAfter = -1;
        for (int beforeIndex : fixedBeforeIndexes) {
            PostprocessingValidationWork.visit();
            int afterIndex = closingPair && beforeIndex == before.size() - 1 ? after.size() - 1
                : after.indexOf(before.get(beforeIndex));
            if (afterIndex <= previousAfter || !authorizedGap(before, editable, ranges,
                previousBefore + 1, beforeIndex - 1, after.subList(previousAfter + 1, afterIndex),
                before.subList(previousBefore + 1, beforeIndex), movableNodes, junctionPolicy)) {
                return false;
            }
            previousBefore = beforeIndex;
            previousAfter = afterIndex;
        }
        return authorizedGap(before, editable, ranges, previousBefore + 1, before.size() - 1,
            after.subList(previousAfter + 1, after.size()), before.subList(previousBefore + 1, before.size()),
            movableNodes, junctionPolicy);
    }

    private static boolean authorizedGap(List<PrimitiveKey> before, boolean[] editable,
        List<OccurrenceRange> ranges, int from, int to, List<PrimitiveKey> afterGap,
        List<PrimitiveKey> beforeGap, Set<PrimitiveKey> movableNodes,
        JunctionPolicy junctionPolicy) {
        boolean canChange = false;
        for (int index = from; index <= to; index++) {
            PostprocessingValidationWork.visit();
            canChange |= editable[index];
        }
        if (canChange || afterGap.equals(beforeGap)) {
            return true;
        }
        if (!beforeGap.isEmpty() || afterGap.isEmpty() || from != to + 1
            || from <= 0 || from >= before.size()
            || afterGap.stream().peek(meteredValue -> PostprocessingValidationWork.visit()).anyMatch(key -> key.type() != PrimitiveKey.Type.NODE
                || key.identityKind() != PrimitiveKey.IdentityKind.PLAN_LOCAL
                    && (junctionPolicy != JunctionPolicy.REATTACH || !movableNodes.contains(key)
                        || !before.contains(key)))) {
            return false;
        }
        int leftOccurrence = from - 1;
        int rightOccurrence = from;
        return ranges.stream().peek(meteredValue -> PostprocessingValidationWork.visit()).anyMatch(range -> range.firstIndex() <= leftOccurrence
            && range.lastIndex() >= rightOccurrence);
    }

    private static boolean validateMetricAuthority(NetworkSnapshot before, NetworkSnapshot after,
        Set<PrimitiveKey> writes, LocalMetricFrame frame, DetachedWay selected, OccurrenceRange selectedRange,
        RecoveryPermissions permissions) {
        MetricRegion editRegion = before.closure().editRegion();
        for (PrimitiveKey key : writes) {
            PostprocessingValidationWork.visit();
            DetachedPrimitive oldValue = before.primitives().get(key);
            DetachedPrimitive newValue = after.primitives().get(key);
            if (oldValue instanceof DetachedNode oldNode && newValue instanceof DetachedNode newNode
                && !oldNode.coordinate().equals(newNode.coordinate())) {
                MetricPoint oldPoint = frame.toMetric(oldNode.coordinate());
                MetricPoint newPoint = frame.toMetric(newNode.coordinate());
                if (!editRegion.containsSegment(oldPoint, newPoint)) {
                    throw new IllegalArgumentException("Moved node leaves the authorized edit region");
                }
            } else if (oldValue == null && newValue instanceof DetachedNode newNode) {
                if (!editRegion.contains(frame.toMetric(newNode.coordinate()))) {
                    throw new IllegalArgumentException("Created node lies outside the authorized edit region");
                }
            } else if (oldValue instanceof DetachedNode oldNode && newValue == null
                && !editRegion.contains(frame.toMetric(oldNode.coordinate()))) {
                throw new IllegalArgumentException("Removed node lies outside the authorized edit region");
            }
        }
        boolean usesMoveChord = false;
        for (PrimitiveKey key : affectedWayKeys(before, after, writes)) {
            PostprocessingValidationWork.visit();
            if (!(after.primitives().get(key) instanceof DetachedWay way)) {
                continue;
            }
            for (int index = 1; index < way.nodeKeys().size(); index++) {
            PostprocessingValidationWork.visit();
                PrimitiveKey leftKey = way.nodeKeys().get(index - 1);
                PrimitiveKey rightKey = way.nodeKeys().get(index);
                DetachedNode left = requireNode(after, leftKey);
                DetachedNode right = requireNode(after, rightKey);
                if (segmentGeometryUnchanged(before, key, leftKey, rightKey,
                    left.coordinate(), right.coordinate())) {
                    continue;
                }
                if (org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.SharedNodeDisconnectionPlanner
                        .exactBoundaryIdentityChange(before, after.primitives(), key, index - 1,
                                after.proposedPortReplacements()) != null) {
                    continue;
                }
                MetricPoint leftPoint = frame.toMetric(left.coordinate());
                MetricPoint rightPoint = frame.toMetric(right.coordinate());
                if (!editRegion.containsSegment(leftPoint, rightPoint)) {
                    if (!key.equals(selected.key()) || !way.nodeKeys().equals(selected.nodeKeys())
                            || !LegacyMoveChordAuthority.covers(before, selected, selectedRange, permissions, frame,
                                    index - 1, leftPoint, rightPoint)) {
                        throw new IllegalArgumentException("Changed way segment leaves the authorized edit region");
                    }
                    usesMoveChord = true;
                }
            }
        }
        return usesMoveChord;
    }

    private static boolean segmentGeometryUnchanged(NetworkSnapshot before, PrimitiveKey wayKey,
        PrimitiveKey leftKey, PrimitiveKey rightKey, GeographicPoint left, GeographicPoint right) {
        DetachedPrimitive value = before.primitives().get(wayKey);
        if (!(value instanceof DetachedWay way)) {
            return false;
        }
        for (int index = 1; index < way.nodeKeys().size(); index++) {
            PostprocessingValidationWork.visit();
            if (way.nodeKeys().get(index - 1).equals(leftKey) && way.nodeKeys().get(index).equals(rightKey)) {
                return requireNode(before, leftKey).coordinate().equals(left)
                    && requireNode(before, rightKey).coordinate().equals(right);
            }
        }
        return false;
    }

    private static void validatePreviewMatchesAfter(NetworkSnapshot after,
        Map<PrimitiveKey, List<GeographicPoint>> previews) {
        previews.forEach((wayKey, preview) -> { PostprocessingValidationWork.visit();
            DetachedWay way = requireWay(after, wayKey);
            List<GeographicPoint> applied = way.nodeKeys().stream().peek(meteredValue -> PostprocessingValidationWork.visit())
                .map(key -> requireNode(after, key).coordinate()).toList();
            if (!applied.equals(preview)) {
                throw new IllegalArgumentException("Reviewed preview does not equal the proposed after-state");
            }
        });
    }

    private static Set<PrimitiveKey> retainedNodesWithChangedIncidence(NetworkSnapshot before,
        NetworkSnapshot after, PrimitiveKey selectedWayKey, OccurrenceRange selectedRange) {
        Map<PrimitiveKey, Map<PrimitiveKey, List<DirectedNeighbors>>> beforeIncidence =
            wayIncidence(before);
        Map<PrimitiveKey, Map<PrimitiveKey, List<DirectedNeighbors>>> afterIncidence =
            wayIncidence(after);
        Set<PrimitiveKey> result = new LinkedHashSet<>();
        for (PrimitiveKey key : before.primitives().keySet()) {
            PostprocessingValidationWork.visit();
            Map<PrimitiveKey, List<DirectedNeighbors>> oldOccurrences =
                beforeIncidence.getOrDefault(key, Map.of());
            Map<PrimitiveKey, List<DirectedNeighbors>> newOccurrences =
                afterIncidence.getOrDefault(key, Map.of());
            if (key.type() != PrimitiveKey.Type.NODE
                || !(after.primitives().get(key) instanceof DetachedNode)
                || oldOccurrences.equals(newOccurrences)) {
                continue;
            }
            if (!permittedFixedBoundaryCut(before, after, key, selectedWayKey, selectedRange,
                oldOccurrences, newOccurrences)) {
                result.add(key);
            }
        }
        return Set.copyOf(result);
    }

    private static Map<PrimitiveKey, Map<PrimitiveKey, List<DirectedNeighbors>>> wayIncidence(
        NetworkSnapshot snapshot) {
        Map<PrimitiveKey, Map<PrimitiveKey, List<DirectedNeighbors>>> mutable = new LinkedHashMap<>();
        snapshot.primitives().values().stream().peek(meteredValue -> PostprocessingValidationWork.visit())
            .filter(DetachedWay.class::isInstance)
            .map(DetachedWay.class::cast)
            .sorted(PostprocessingValidationWork.comparator(java.util.Comparator.comparing(DetachedWay::key)))
            .forEach(way -> { PostprocessingValidationWork.visit();
                Map<PrimitiveKey, List<DirectedNeighbors>> occurrencesByNode = new LinkedHashMap<>();
                for (int index = 0; index < way.nodeKeys().size(); index++) {
            PostprocessingValidationWork.visit();
                    PrimitiveKey node = way.nodeKeys().get(index);
                    occurrencesByNode.computeIfAbsent(node, ignored -> new ArrayList<>()).add(
                        new DirectedNeighbors(neighbor(way.nodeKeys(), index - 1),
                            neighbor(way.nodeKeys(), index + 1)));
                }
                occurrencesByNode.forEach((node, occurrences) -> mutable
                    .computeIfAbsent(node, ignored -> new LinkedHashMap<>())
                    .put(way.key(), List.copyOf(occurrences)));
            });
        Map<PrimitiveKey, Map<PrimitiveKey, List<DirectedNeighbors>>> result = new LinkedHashMap<>();
        mutable.forEach((node, ways) -> result.put(node, Map.copyOf(ways)));
        return Map.copyOf(result);
    }

    private static PrimitiveKey neighbor(List<PrimitiveKey> nodes, int index) {
        return index >= 0 && index < nodes.size() ? nodes.get(index) : null;
    }

    private static boolean permittedFixedBoundaryCut(NetworkSnapshot before,
        NetworkSnapshot after, PrimitiveKey nodeKey, PrimitiveKey selectedWayKey,
        OccurrenceRange selectedRange,
        Map<PrimitiveKey, List<DirectedNeighbors>> oldOccurrences,
        Map<PrimitiveKey, List<DirectedNeighbors>> newOccurrences) {
        if (!before.closure().protectedExistingNodeKeys().contains(nodeKey)
            || !before.primitives().get(nodeKey).equals(after.primitives().get(nodeKey))
            || !before.incomingReferrerWatches().get(nodeKey)
                .equals(after.incomingReferrerWatches().get(nodeKey))) {
            return false;
        }
        DetachedWay beforeWay = requireWay(before, selectedWayKey);
        DetachedWay afterWay = requireWay(after, selectedWayKey);
        if (nodeKey.equals(beforeWay.nodeKeys().get(0))
            && ClosedWayOccurrences.protectedPair(before, beforeWay, selectedRange)
            && ClosedWayOccurrences.canonical(afterWay.nodeKeys()) && nodeKey.equals(afterWay.nodeKeys().get(0))) {
            Map<PrimitiveKey, List<DirectedNeighbors>> otherBefore = new LinkedHashMap<>(oldOccurrences);
            Map<PrimitiveKey, List<DirectedNeighbors>> otherAfter = new LinkedHashMap<>(newOccurrences);
            var oldSeam = otherBefore.remove(selectedWayKey);
            var newSeam = otherAfter.remove(selectedWayKey);
            return oldSeam != null && oldSeam.size() == 2 && newSeam != null && newSeam.size() == 2
                && otherBefore.equals(otherAfter)
                && occurrenceAuthorized(before.closure(), selectedWayKey, 1)
                && occurrenceAuthorized(before.closure(), selectedWayKey, beforeWay.nodeKeys().size() - 2);
        }
        int beforeOccurrence = uniqueOccurrence(beforeWay.nodeKeys(), nodeKey);
        int afterOccurrence = uniqueOccurrence(afterWay.nodeKeys(), nodeKey);
        if (beforeOccurrence < 0 || afterOccurrence < 0) {
            return false;
        }
        boolean firstBoundary = beforeOccurrence == selectedRange.firstIndex();
        boolean lastBoundary = beforeOccurrence == selectedRange.lastIndex();
        if (firstBoundary == lastBoundary) {
            return false;
        }
        Map<PrimitiveKey, List<DirectedNeighbors>> otherBefore =
            new LinkedHashMap<>(oldOccurrences);
        Map<PrimitiveKey, List<DirectedNeighbors>> otherAfter =
            new LinkedHashMap<>(newOccurrences);
        otherBefore.remove(selectedWayKey);
        otherAfter.remove(selectedWayKey);
        if (!otherBefore.equals(otherAfter)) {
            return false;
        }
        if (firstBoundary) {
            return sameOutwardNeighbor(before, after,
                    neighbor(beforeWay.nodeKeys(), beforeOccurrence - 1),
                    neighbor(afterWay.nodeKeys(), afterOccurrence - 1))
                && occurrenceAuthorized(before.closure(), selectedWayKey, beforeOccurrence + 1);
        }
        return sameOutwardNeighbor(before, after,
                neighbor(beforeWay.nodeKeys(), beforeOccurrence + 1),
                neighbor(afterWay.nodeKeys(), afterOccurrence + 1))
            && occurrenceAuthorized(before.closure(), selectedWayKey, beforeOccurrence - 1);
    }

    private static boolean sameOutwardNeighbor(NetworkSnapshot before, NetworkSnapshot after,
        PrimitiveKey beforeNeighbor, PrimitiveKey afterNeighbor) {
        if (!Objects.equals(beforeNeighbor, afterNeighbor)) {
            return false;
        }
        if (beforeNeighbor == null) {
            return true;
        }
        return before.primitives().get(beforeNeighbor).equals(after.primitives().get(afterNeighbor));
    }

    private static int uniqueOccurrence(List<PrimitiveKey> nodes, PrimitiveKey nodeKey) {
        int occurrence = -1;
        for (int index = 0; index < nodes.size(); index++) {
            PostprocessingValidationWork.visit();
            if (!nodes.get(index).equals(nodeKey)) {
                continue;
            }
            if (occurrence >= 0) {
                return -1;
            }
            occurrence = index;
        }
        return occurrence;
    }

    private record DirectedNeighbors(PrimitiveKey predecessor, PrimitiveKey successor) {
    }

    private static void validateDecisionReferrerPayload(NetworkSnapshot before,
        NetworkSnapshot after, Set<PrimitiveKey> writes, Set<PrimitiveKey> affectedWays,
        PrimitiveKey selectedWayKey, OccurrenceRange selectedRange) {
        Set<PrimitiveKey> targets = writes.stream().peek(meteredValue -> PostprocessingValidationWork.visit())
            .filter(before.primitives()::containsKey)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        targets.addAll(affectedWays);
        targets.addAll(retainedNodesWithChangedIncidence(
            before, after, selectedWayKey, selectedRange));
        if (!before.primitives().keySet().containsAll(affectedWays)
            || !after.primitives().keySet().containsAll(affectedWays)) {
            throw new IllegalArgumentException(
                "Every affected way requires complete decision payload");
        }
        for (PrimitiveKey target : targets) {
            PostprocessingValidationWork.visit();
            if (before.primitives().containsKey(target)
                && !before.primitives().keySet().containsAll(
                    before.incomingReferrerWatches().get(target))) {
                throw new IllegalArgumentException(
                    "Changed primitive has identity-only before-state referrers");
            }
            if (after.primitives().containsKey(target)
                && !after.primitives().keySet().containsAll(
                    after.incomingReferrerWatches().get(target))) {
                throw new IllegalArgumentException(
                    "Changed primitive has identity-only proposed-state referrers");
            }
        }
    }

    private static Set<PrimitiveKey> writeSet(NetworkSnapshot before, NetworkSnapshot after) {
        Set<PrimitiveKey> keys = new LinkedHashSet<>(before.primitives().keySet());
        keys.addAll(after.primitives().keySet());
        keys.removeIf(key -> before.primitives().containsKey(key) && after.primitives().containsKey(key)
            && before.primitives().get(key).equals(after.primitives().get(key)));
        return Set.copyOf(keys);
    }

    private static Set<PrimitiveKey> affectedWayKeys(NetworkSnapshot before, NetworkSnapshot after,
        Set<PrimitiveKey> writes) {
        Set<PrimitiveKey> result = writes.stream().peek(meteredValue -> PostprocessingValidationWork.visit()).filter(key -> key.type() == PrimitiveKey.Type.WAY)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        writes.stream().peek(meteredValue -> PostprocessingValidationWork.visit()).filter(key -> key.type() == PrimitiveKey.Type.NODE).forEach(node -> { PostprocessingValidationWork.visit();
            before.incomingReferrerWatches().getOrDefault(node, Set.of()).stream().peek(meteredValue -> PostprocessingValidationWork.visit())
                .filter(key -> key.type() == PrimitiveKey.Type.WAY).forEach(result::add);
            after.incomingReferrerWatches().getOrDefault(node, Set.of()).stream().peek(meteredValue -> PostprocessingValidationWork.visit())
                .filter(key -> key.type() == PrimitiveKey.Type.WAY).forEach(result::add);
        });
        return Set.copyOf(result);
    }

    private static DetachedWay requireWay(NetworkSnapshot snapshot, PrimitiveKey key) {
        DetachedPrimitive value = snapshot.primitives().get(key);
        if (!(value instanceof DetachedWay way)) {
            throw new IllegalArgumentException("Expected detached way is missing");
        }
        return way;
    }

    private static DetachedNode requireNode(NetworkSnapshot snapshot, PrimitiveKey key) {
        DetachedPrimitive value = snapshot.primitives().get(key);
        if (!(value instanceof DetachedNode node)) {
            throw new IllegalArgumentException("Expected detached node is missing");
        }
        return node;
    }

    private static Map<PrimitiveKey, DetachedPrimitive> difference(Map<PrimitiveKey, DetachedPrimitive> values,
        Set<PrimitiveKey> excluded) {
        Map<PrimitiveKey, DetachedPrimitive> result = new LinkedHashMap<>();
        values.forEach((key, value) -> { PostprocessingValidationWork.visit();
            if (!excluded.contains(key)) {
                result.put(key, value);
            }
        });
        return Map.copyOf(result);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
