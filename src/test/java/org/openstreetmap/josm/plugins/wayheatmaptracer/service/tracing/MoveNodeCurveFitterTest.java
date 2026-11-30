package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BiPredicate;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId.ExistingWayNodeOccurrence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ObservationOwnership;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.PrimitiveKey;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.GeometryWorkContext;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.ModernTracePipeline.NativePoint;

class MoveNodeCurveFitterTest {
    private static final double PITCH = 1;
    private static final BiPredicate<MoveNodeCurveFitter.Occurrence, MetricPoint> ANY = (slot, point) -> true;

    @Test void repositionsAnExistingNodeAtAnOpenBendWithoutChangingItsIdentity() {
        var raw = List.of(sample(0, 0, 0, 0), sample(1, 5, 5, 5), sample(2, 10, 10, 0));
        var slots = List.of(slot(0, 0, 0, 0, true), slot(1, 2, 2, 2, false), slot(2, 10, 10, 0, true));
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner();
                var fitted = fit(raw, slots, ANY, owner, Long.MAX_VALUE, CancellationProbe.NONE)) {
            assertTrue(fitted.fit().isPresent());
            var result = fitted.fit().orElseThrow();
            assertEquals(slots.stream().map(MoveNodeCurveFitter.Occurrence::id).collect(java.util.stream.Collectors.toSet()),
                    result.assignments().keySet());
            assertEquals(slots.get(0).initial(), result.assignments().get(slots.get(0).id()));
            assertEquals(slots.get(2).initial(), result.assignments().get(slots.get(2).id()));
            assertTrue(result.assignments().get(slots.get(1).id()).distanceTo(raw.get(1).point()) < 2);
            assertTrue(result.searchedChainages().get(1) > slots.get(1).referenceChainage());
            assertThrows(UnsupportedOperationException.class, () -> result.assignments().clear());
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void choosesLeastMovementEvenWithinOneMillimetreOfTheSourcePitch() {
        var raw = List.of(sample(0, 0, 0, 0), sample(1, 5, 5, 2.0646), sample(2, 10, 10, 0));
        var moving = slot(1, 2, 2, .82584, false);
        var slots = List.of(slot(0, 0, 0, 0, true), moving, slot(2, 10, 10, 0, true));
        try (var owner = AttemptMemoryLedger.production().rootOwner();
                var result = fit(raw, slots, ANY, owner, Long.MAX_VALUE, CancellationProbe.NONE)) {
            var fitted = result.fit().orElseThrow();
            assertEquals(2, fitted.searchedChainages().get(1));
            assertEquals(1, fitted.assignments().get(moving.id()).distanceTo(moving.initial()), 1e-12);
            assertEquals(.9990235148, fitted.maximumOrderedErrorMeters(), 1e-9);
        }
    }

    @Test void fixedSeamAndNearbyParallelReturnKeepTheirOwnOrderedBends() {
        var raw = List.of(sample(0, 0, 0, 0), sample(1, 5, 5, 4), sample(2, 10, 10, 0),
                sample(3, 15, 5, -4), sample(4, 20, 0, 0));
        var seam = slot(0, 0, 0, 0, true);
        var duplicateSeam = new ExistingWayNodeOccurrence(seam.id().wayKey(), seam.id().nodeKey(), 4);
        var slots = List.of(seam, slot(1, 2, 2, 1.6, false), slot(2, 10, 10, 0, true),
                slot(3, 18, 2, -1.6, false), new MoveNodeCurveFitter.Occurrence(duplicateSeam, 20, seam.initial(), true));
        try (var owner = AttemptMemoryLedger.production().rootOwner();
                var first = fit(raw, slots, ANY, owner, Long.MAX_VALUE, CancellationProbe.NONE);
                var second = fit(raw, slots, ANY, owner, Long.MAX_VALUE, CancellationProbe.NONE)) {
            var f = first.fit().orElseThrow();
            assertEquals(f.assignments(), second.fit().orElseThrow().assignments());
            assertEquals(f.searchedChainages(), second.fit().orElseThrow().searchedChainages());
            assertEquals(slots.get(0).initial(), f.assignments().get(slots.get(4).id()));
            assertEquals(slots.get(2).initial(), f.assignments().get(slots.get(2).id()));
            assertTrue(f.assignments().get(slots.get(1).id()).yMeters() > 2);
            assertTrue(f.assignments().get(slots.get(3).id()).yMeters() < -2);
            for (int i = 1; i < slots.size(); i++)
                assertTrue(f.searchedChainages().get(i - 1) < f.searchedChainages().get(i));
        }
    }

    @Test void anInadequateFixedChordCannotClaimTheNearbyReturnOrMoveAnAnchor() {
        var raw = List.of(sample(0, 0, 0, 0), sample(1, 4, 4, 3), sample(2, 8, 8, 0),
                sample(3, 12, 4, 3.4), sample(4, 16, 0, 0));
        var slots = List.of(slot(0, 0, 0, 0, true), slot(1, 8, 8, 0, true),
                slot(2, 12, 4, 3.4, true), slot(3, 16, 0, 0, true));
        try (var owner = AttemptMemoryLedger.production().rootOwner();
                var result = fit(raw, slots, ANY, owner, Long.MAX_VALUE, CancellationProbe.NONE)) {
            assertEquals(MoveNodeCurveFitter.Status.NO_FIT, result.status());
        }
    }

    @Test void anUnauthorizedInitialTargetCannotBeRepairedBySearchingElsewhere() {
        var raw = List.of(sample(0, 0, 0, 0), sample(1, 5, 5, 5), sample(2, 10, 10, 0));
        var slots = List.of(slot(0, 0, 0, 0, true), slot(1, 2, 2, 2, false), slot(2, 10, 10, 0, true));
        try (var owner = AttemptMemoryLedger.production().rootOwner();
                var result = fit(raw, slots, (slot, point) -> !point.equals(slots.get(1).initial()),
                        owner, Long.MAX_VALUE, CancellationProbe.NONE)) {
            assertEquals(MoveNodeCurveFitter.Status.INITIAL_TARGET_UNAUTHORIZED, result.status());
        }
    }

    @Test void aQualifyingFlatControlRequiresNoPlacementSearch() {
        var raw = List.of(sample(0, 0, 0, 0), sample(1, 5, 5, 0), sample(2, 10, 10, 0));
        var slots = List.of(slot(0, 0, 0, 0, true), slot(1, 2, 2, 0, false), slot(2, 10, 10, 0, true));
        try (var owner = AttemptMemoryLedger.production().rootOwner();
                var result = fit(raw, slots, ANY, owner, Long.MAX_VALUE, CancellationProbe.NONE)) {
            assertEquals(MoveNodeCurveFitter.Status.UNNECESSARY, result.status());
            assertEquals(0, result.statistics().pairVisits());
            assertFalse(result.fit().isPresent());
        }
    }

    @Test void exactVisitBudgetAdmitsTheSameFitAndRefusalReleasesScratch() {
        var raw = List.of(sample(0, 0, 0, 0), sample(1, 5, 5, 5), sample(2, 10, 10, 0));
        var slots = List.of(slot(0, 0, 0, 0, true), slot(1, 2, 2, 2, false), slot(2, 10, 10, 0, true));
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            long visits;
            try (var result = fit(raw, slots, ANY, owner, Long.MAX_VALUE, CancellationProbe.NONE)) {
                visits = result.statistics().visits();
                assertTrue(result.statistics().workspaceBytes() > 0);
            }
            try (var exact = fit(raw, slots, ANY, owner, visits, CancellationProbe.NONE)) {
                assertTrue(exact.fit().isPresent());
            }
            assertThrows(GeometryWorkContext.LimitReached.class,
                    () -> fit(raw, slots, ANY, owner, visits - 1, CancellationProbe.NONE));
            assertEquals(0, ledger.currentBytes());
        }
    }

    @Test void cancellationDuringAdmittedWorkAndMemoryRefusalReleaseAllScratch() {
        var raw = List.of(sample(0, 0, 0, 0), sample(1, 5, 5, 5), sample(2, 10, 10, 0));
        var slots = List.of(slot(0, 0, 0, 0, true), slot(1, 2, 2, 2, false), slot(2, 10, 10, 0, true));
        var ledger = new AttemptMemoryLedger(8192);
        try (var owner = ledger.rootOwner()) {
            var polls = new java.util.concurrent.atomic.AtomicInteger();
            assertThrows(CancellationException.class,
                    () -> fit(raw, slots, ANY, owner, Long.MAX_VALUE, () -> polls.incrementAndGet() > 20));
            assertEquals(0, ledger.currentBytes());
            try (var occupied = owner.reserve(8128)) {
                assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                        () -> fit(raw, slots, ANY, owner, Long.MAX_VALUE, CancellationProbe.NONE));
                assertEquals(occupied.bytes(), ledger.currentBytes());
            }
        }
    }

    @Test void theWorkerProbeCanCancelDuringSearchEvenWithAnIndependentAccountingProbe() {
        var raw = List.of(sample(0, 0, 0, 0), sample(1, 5, 5, 5), sample(2, 10, 10, 0));
        var slots = List.of(slot(0, 0, 0, 0, true), slot(1, 2, 2, 2, false), slot(2, 10, 10, 0, true));
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var work = new GeometryWorkContext(Long.MAX_VALUE, owner.limitBytes(), Long.MAX_VALUE,
                    CancellationProbe.NONE, owner);
            assertThrows(CancellationException.class, () ->
                    new MoveNodeCurveFitter().fit(raw, slots, PITCH, ANY, work, owner, () -> work.visits() >= 128));
            assertTrue(work.visits() >= 128);
            assertEquals(0, ledger.currentBytes());
        }
    }

    @Test void denseNativeRowsRequireAdmissionBeforeTheirStateArraysAreAllocated() {
        var raw = java.util.stream.IntStream.rangeClosed(0, 2048).mapToObj(i -> {
            double x = i * (10.0 / 2048);
            return sample(i, x, x, Math.min(x, 10 - x));
        }).toList();
        var slots = List.of(slot(0, 0, 0, 0, true), slot(1, 2, 2, 2, false), slot(2, 10, 10, 0, true));
        var ledger = new AttemptMemoryLedger(16_384);
        try (var owner = ledger.rootOwner()) {
            var refused = assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                    () -> fit(raw, slots, ANY, owner, Long.MAX_VALUE, CancellationProbe.NONE));
            assertTrue(refused.requestedBytes() > 16_384);
            assertTrue(ledger.peakBytes() < 16_384);
            assertEquals(0, ledger.currentBytes());
        }
    }

    private static MoveNodeCurveFitter.Result fit(List<NativePoint> raw, List<MoveNodeCurveFitter.Occurrence> slots,
            BiPredicate<MoveNodeCurveFitter.Occurrence, MetricPoint> authority,
            AttemptMemoryLedger.Owner owner, long visits, CancellationProbe cancellation) {
        var context = new GeometryWorkContext(visits, owner.limitBytes(), Long.MAX_VALUE, cancellation, owner);
        return new MoveNodeCurveFitter().fit(raw, slots, PITCH, authority, context, owner, cancellation);
    }

    private static NativePoint sample(int index, double reference, double x, double y) {
        return new NativePoint(index, new MetricPoint(x, y), reference, ObservationOwnership.DIRECT_TWO_SIDED);
    }

    private static MoveNodeCurveFitter.Occurrence slot(int index, double reference, double x, double y, boolean fixed) {
        var way = PrimitiveKey.existing(PrimitiveKey.Type.WAY, 1);
        var node = PrimitiveKey.existing(PrimitiveKey.Type.NODE, index + 10);
        return new MoveNodeCurveFitter.Occurrence(new ExistingWayNodeOccurrence(way, node, index), reference,
                new MetricPoint(x, y), fixed);
    }
}
