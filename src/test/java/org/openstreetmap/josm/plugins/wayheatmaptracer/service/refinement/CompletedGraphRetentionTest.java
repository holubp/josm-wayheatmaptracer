package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

class CompletedGraphRetentionTest {
    @Test
    void independentlyRoundedGraphAndExchangeFitWithinTheSameByteCeiling() {
        var ledger = AttemptMemoryLedger.production();
        try (var operation = ledger.rootOwner();
                var graph = operation.child("graph-inventory");
                var working = operation.child("working");
                var destination = operation.child("destination")) {
            var capacity = new CompletedGraphRetention.InventoryCapacity(graph);
            var traversal = new RefinementRootAuthority.Inventory.Traversal(
                    CancellationProbe.NONE, 131_064, true, capacity::admit);
            traversal.allocate(97_783);
            for (int i = 0; i < 38_695; i++) working.reserve(0);
            assertEquals(38_704, working.retainedExchangeEntries(destination));
            assertEquals(50_073_600, ledger.currentBytes());

            var exchange = capacity.prepareExchange(working, destination, CancellationProbe.NONE);
            long metadataBytes = 50_073_600 + 9_916_416;
            assertEquals(metadataBytes, ledger.currentBytes());
            var retained = working.replaceWithRetainedGroup(destination, new Object(), 16, exchange);
            assertEquals(16, retained.bytes());
            assertTrue(working.isClosed());
            assertEquals(metadataBytes + 16, ledger.currentBytes());
            assertEquals(97_783, traversal.entries(), "Exchange rows must stay out of the graph inventory");
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void roundedGraphCapacityCannotSpendPastTheMetadataCeilingDuringExchange() {
        long maximumMetadata = 64L * 1024 * 1024;
        long maximumSlots = (maximumMetadata - 4096L) / 512L;
        var ledger = AttemptMemoryLedger.production();
        try (var operation = ledger.rootOwner();
                var graph = operation.child("graph-inventory");
                var working = operation.child("working");
                var destination = operation.child("destination")) {
            var capacity = new CompletedGraphRetention.InventoryCapacity(graph);
            var traversal = new RefinementRootAuthority.Inventory.Traversal(
                    CancellationProbe.NONE, (int) maximumSlots, true, capacity::admit);
            traversal.allocate(maximumSlots - 15);
            assertEquals(maximumMetadata, ledger.currentBytes(),
                    "Rounded capacity has already reserved the entire graph metadata limit");
            assertThrows(RefinementSession.Refused.class, () -> capacity.prepareExchange(working, destination, CancellationProbe.NONE));
            assertEquals(maximumMetadata, ledger.currentBytes());
            assertFalse(working.isClosed());
            assertFalse(destination.isClosed());
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void exchangeRoundingCannotOverdrawTheRemainingMetadata() {
        var ledger = AttemptMemoryLedger.production();
        try (var operation = ledger.rootOwner();
                var graph = operation.child("graph-inventory");
                var working = operation.child("working");
                var destination = operation.child("destination")) {
            var capacity = new CompletedGraphRetention.InventoryCapacity(graph);
            capacity.admit(131_008);
            for (int i = 0; i < 86; i++) working.reserve(0);
            assertEquals(95, working.retainedExchangeEntries(destination));
            long admitted = (64L * 1024 * 1024) - 28_672;
            assertEquals(admitted, ledger.currentBytes());
            assertEquals(RefinementModels.RefusalReason.PAYLOAD_LIMIT, assertThrows(RefinementSession.Refused.class,
                () -> capacity.prepareExchange(working, destination, CancellationProbe.NONE)).reason());
            assertEquals(admitted, ledger.currentBytes());
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void growthAfterAdmissionIsRefusedOnTheFirstExchangeCallback() {
        var ledger = AttemptMemoryLedger.production();
        try (var operation = ledger.rootOwner();
                var graph = operation.child("graph-inventory");
                var working = operation.child("working");
                var destination = operation.child("destination")) {
            var capacity = new CompletedGraphRetention.InventoryCapacity(graph);
            var source = working.reserve(12);
            var calls = new AtomicInteger();
            var exchange = capacity.prepareExchange(working, destination, () -> {
                calls.incrementAndGet();
                return false;
            });
            // Another owner adds a global charge between admission and the exchange monitor.
            operation.reserve(1).adopt(new Object());
            long before = ledger.currentBytes();
            var result = new Object();
            assertEquals(RefinementModels.RefusalReason.PAYLOAD_LIMIT, assertThrows(RefinementSession.Refused.class,
                () -> working.replaceWithRetainedGroup(destination, result, 16, exchange)).reason());
            assertEquals(1, calls.get());
            assertEquals(before, ledger.currentBytes());
            assertTrue(source.isActiveFor(working));
            assertFalse(working.isClosed());
            assertThrows(IllegalArgumentException.class, () -> destination.retainIfAbsent(result));
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void cancellationDuringExchangeCheckpointsLeavesAccountingUnchanged() {
        var ledger = AttemptMemoryLedger.production();
        try (var operation = ledger.rootOwner();
                var graph = operation.child("graph-inventory");
                var working = operation.child("working");
                var destination = operation.child("destination")) {
            var capacity = new CompletedGraphRetention.InventoryCapacity(graph);
            var source = working.reserve(12);
            var calls = new AtomicInteger();
            var exchange = capacity.prepareExchange(working, destination, () -> calls.incrementAndGet() == 4);
            long before = ledger.currentBytes();
            var result = new Object();
            assertThrows(CancellationException.class,
                () -> working.replaceWithRetainedGroup(destination, result, 16, exchange));
            assertEquals(4, calls.get());
            assertEquals(before, ledger.currentBytes());
            assertTrue(source.isActiveFor(working));
            assertFalse(working.isClosed());
            assertThrows(IllegalArgumentException.class, () -> destination.retainIfAbsent(result));
        }
        assertEquals(0, ledger.currentBytes());
    }
}
