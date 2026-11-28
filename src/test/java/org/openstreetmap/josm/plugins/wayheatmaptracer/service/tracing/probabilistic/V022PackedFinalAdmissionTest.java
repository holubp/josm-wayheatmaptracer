package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.AttemptMemoryLedger;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.CancellationProbe;

class V022PackedFinalAdmissionTest {
    private record Pair(int row, int from, int to, boolean authorized) implements PackedFinalAdmission.Edge { }

    @Test void cursorVisitsOriginalOrderAndChargesEveryWordAdvanceAndTuple() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
            var input = List.of(new Pair(2, 1, 0, true), new Pair(1, 7, 1, true),
                new Pair(1, 0, 0, true), new Pair(0, 0, 7, true));
            var packed = PackedFinalAdmission.build(new int[] {1, 8, 2, 1}, input, budget,
                new PackedFinalAdmission.Progress());
            long before = budget.consumed();
            List<Pair> actual = new ArrayList<>();
            packed.forEach((row, from, to) -> actual.add(new Pair(row, from, to, true)));
            assertEquals(List.of(input.get(3), input.get(2), input.get(1), input.get(0)), actual);
            assertEquals(2 + 1 + 2 + 4, budget.consumed() - before,
                "Entry/exit, one word, two row advances and four admitted edges");
            assertFalse(packed.allowed(1, 7, 0));
            var ordered = PackedFinalAdmission.build(new int[] {1, 8, 2, 1}, actual, budget,
                new PackedFinalAdmission.Progress());
            assertEquals(ordered.digest(), packed.digest());
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void malformedDimensionsAndDuplicateUnauthorizedOrForeignEdgesRefuse() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
            for (int[] widths : new int[][] {{}, {1}, {0, 1}, {-1, 2}, {Integer.MAX_VALUE, Integer.MAX_VALUE}}) {
                assertThrows(IllegalArgumentException.class, () -> PackedFinalAdmission.build(widths, List.of(),
                    budget, new PackedFinalAdmission.Progress()));
            }
            var pair = new Pair(0, 0, 0, true);
            assertThrows(IllegalArgumentException.class, () -> PackedFinalAdmission.build(new int[] {1, 1},
                List.of(pair, pair), budget, new PackedFinalAdmission.Progress()));
            for (var invalid : List.of(new Pair(0, 1, 0, true), new Pair(1, 0, 0, true),
                    new Pair(0, 0, -1, true), new Pair(0, 0, 0, false))) {
                assertThrows(IllegalArgumentException.class, () -> PackedFinalAdmission.build(new int[] {1, 1},
                    List.of(invalid), budget, new PackedFinalAdmission.Progress()));
            }
            var left = PackedFinalAdmission.build(new int[] {1, 2}, List.of(), budget,
                new PackedFinalAdmission.Progress());
            var right = PackedFinalAdmission.build(new int[] {2, 1}, List.of(), budget,
                new PackedFinalAdmission.Progress());
            assertNotEquals(left.digest(), right.digest());
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void everySlotOfEachThreeByThreeMaskMatchesDecodedOriginalKeys() {
        var ledger = AttemptMemoryLedger.production();
        try (var owner = ledger.rootOwner()) {
            var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
            for (int mask = 0; mask < 512; mask++) {
                List<Pair> expected = new ArrayList<>();
                for (int from = 0; from < 3; from++) {
                    for (int to = 0; to < 3; to++) {
                        if ((mask & (1 << (3 * from + to))) != 0) expected.add(new Pair(0, from, to, true));
                    }
                }
                var packed = PackedFinalAdmission.build(new int[] {3, 3}, expected, budget,
                    new PackedFinalAdmission.Progress());
                List<Pair> actual = new ArrayList<>();
                packed.forEach((row, from, to) -> actual.add(new Pair(row, from, to, true)));
                assertEquals(expected, actual);
                for (int from = 0; from < 3; from++) {
                    for (int to = 0; to < 3; to++) {
                        assertEquals(expected.contains(new Pair(0, from, to, true)), packed.allowed(0, from, to));
                    }
                }
            }
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void cancellationPreparationCapClosedOwnerAndMemoryRefuse() {
        var ledger = AttemptMemoryLedger.production();
        PackedFinalAdmission held;
        try (var owner = ledger.rootOwner()) {
            var cancelled = new SourceContinuitySnapshot.Budget(() -> true, owner);
            assertThrows(CancellationException.class, () -> PackedFinalAdmission.build(new int[] {2, 2},
                List.of(), cancelled, new PackedFinalAdmission.Progress()));
            var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
            for (long i = 0; i < SourceContinuitySnapshot.Budget.MAX_UNITS - 20; i++) budget.step();
            var progress = new PackedFinalAdmission.Progress();
            assertThrows(IllegalStateException.class, () -> PackedFinalAdmission.build(new int[] {2, 2},
                List.of(), budget, progress));
            assertTrue(progress.headerBytes > 0);
            assertEquals(0, progress.writtenBits);
            held = PackedFinalAdmission.build(new int[] {1, 1}, List.of(),
                new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner), new PackedFinalAdmission.Progress());
        }
        assertThrows(IllegalStateException.class, held::digest);
        assertEquals(0, ledger.currentBytes());
        var tiny = new AttemptMemoryLedger(16);
        try (var owner = tiny.rootOwner()) {
            var budget = new SourceContinuitySnapshot.Budget(CancellationProbe.NONE, owner);
            assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () -> PackedFinalAdmission.build(
                new int[] {2, 2}, List.of(), budget, new PackedFinalAdmission.Progress()));
        }
        assertEquals(0, tiny.currentBytes());
    }
}
