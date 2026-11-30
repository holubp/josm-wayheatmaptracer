package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class V022AttemptMemoryLedgerTest {
    @Test
    void historicalRetryPeakCanExplainButCannotFabricateAnOrdinaryRefusalReceipt() {
        var ledger = new AttemptMemoryLedger(100);
        try (var root = ledger.rootOwner()) {
            try (var retry = root.confirmedRetryChild("confirmed retry", 150)) {
                retry.reserve(125);
            }
            var refusal = assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () -> root.reserve(101));
            var receipt = new TraceMemoryLimitException("test", 0, 0, 0, 125, 100, refusal);
            assertEquals(125, receipt.peakBytes());
            assertThrows(IllegalArgumentException.class,
                () -> new TraceMemoryLimitException("test", 0, 0, 0, 126, 100, refusal));
        }
    }
    @Test
    void admissionRefusalObservationOnlyPropagatesToTheFailingOwnersAncestors() {
        var ledger = new AttemptMemoryLedger(100);
        try (var root = ledger.rootOwner();
                var operation = root.child("current operation");
                var unrelated = root.child("another operation");
                var nested = operation.child("native engine")) {
            assertTrue(operation.lastAdmissionRefusal().isEmpty());
            root.reserve(55);
            unrelated.reserve(45);
            assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () -> unrelated.reserve(1));
            assertTrue(operation.lastAdmissionRefusal().isEmpty());
            assertTrue(nested.lastAdmissionRefusal().isEmpty());

            assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () -> nested.reserveWithin(98, 3));
            var refusal = operation.lastAdmissionRefusal().orElseThrow();
            assertEquals(3, refusal.requestedBytes());
            assertEquals(100, refusal.currentBytes());
            assertEquals(98, refusal.limitBytes());
            assertEquals(refusal, nested.lastAdmissionRefusal().orElseThrow());
            assertEquals(1, unrelated.lastAdmissionRefusal().orElseThrow().requestedBytes());

            operation.close();
            assertEquals(refusal, operation.lastAdmissionRefusal().orElseThrow());
        }
    }


    @Test
    void confirmedRetrySharesAccountingAndOnlyItsDescendantsCanUseTheExtraBytes() {
        var ledger = new AttemptMemoryLedger(100);
        try (var root = ledger.rootOwner();
                var ordinary = root.child("ordinary");
                var retry = root.confirmedRetryChild("confirmed retry", 150);
                var nested = retry.child("nested")) {
            assertEquals(100, ledger.limitBytes());
            assertEquals(100, ordinary.limitBytes());
            assertEquals(150, retry.limitBytes());
            assertEquals(150, nested.limitBytes());
            ordinary.reserve(80);
            assertEquals(100, assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                    () -> ordinary.reserveWithin(150, 21)).limitBytes());
            nested.reserve(30);
            assertEquals(110, root.currentBytes());
            assertEquals(100, assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                    () -> ordinary.reserve(1)).limitBytes());
            assertEquals(125, assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                    () -> nested.reserveWithin(125, 16)).limitBytes());
            nested.reserveWithin(200, 40);
            assertEquals(150, assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                    () -> nested.reserveWithin(200, 1)).limitBytes());
            assertEquals(150, ledger.peakBytes());
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void confirmedRetryRequiresABoundedCeilingAndOnlyOneLiveScope() {
        var ledger = new AttemptMemoryLedger(100);
        try (var root = ledger.rootOwner()) {
            assertThrows(IllegalArgumentException.class, () -> root.confirmedRetryChild("unchanged", 100));
            assertThrows(IllegalArgumentException.class,
                    () -> root.confirmedRetryChild("too large", 512L * 1024 * 1024 + 1));
            var retry = root.confirmedRetryChild("first approval", 150);
            var nested = retry.child("first work");
            nested.reserve(130);
            assertThrows(IllegalStateException.class, () -> root.confirmedRetryChild("parallel", 150));
            assertThrows(IllegalStateException.class, () -> retry.confirmedRetryChild("recursive", 160));
            retry.close();
            assertEquals(0, ledger.currentBytes());
            assertThrows(IllegalStateException.class, () -> nested.reserve(1));
            assertThrows(IllegalStateException.class, () -> retry.confirmedRetryChild("stale", 150));
            try (var next = root.confirmedRetryChild("later approval", 140)) {
                next.reserve(140);
                assertEquals(140, ledger.currentBytes());
            }
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void retainedGroupExchangeUsesTheRetryDestinationCeiling() {
        var ledger = new AttemptMemoryLedger(100);
        try (var root = ledger.rootOwner();
                var ordinary = root.child("ordinary");
                var retry = root.confirmedRetryChild("confirmed retry", 150);
                var work = retry.child("work");
                var target = retry.child("in-flight result")) {
            ordinary.reserve(25);
            work.reserve(115);
            var result = new Object();
            var lease = work.replaceWithRetainedGroup(target, result, 120);
            assertTrue(work.isClosed());
            assertEquals(120, lease.bytes());
            assertEquals(145, ledger.currentBytes());
            assertSame(lease, target.retainIfAbsent(result));
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void retainedGroupRefusedForOrdinaryDestinationCanSettleUnderItsCeiling() {
        var ledger = new AttemptMemoryLedger(100);
        try (var root = ledger.rootOwner();
                var ordinary = root.child("persistent result");
                var retry = root.confirmedRetryChild("confirmed retry", 150)) {
            ordinary.reserve(25);
            var scratch = retry.reserve(110);
            var result = new Object();
            var refusal = assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                    () -> retry.replaceWithRetainedGroup(ordinary, result, 76));
            assertEquals(100, refusal.limitBytes());
            assertEquals(25, refusal.currentBytes());
            assertEquals(76, refusal.requestedBytes());
            assertEquals(135, ledger.currentBytes());
            assertFalse(retry.isClosed());
            assertTrue(scratch.isActiveFor(retry));
            assertThrows(IllegalArgumentException.class, () -> ordinary.retain(result));

            var lease = retry.replaceWithRetainedGroup(ordinary, result, 75);
            assertEquals(100, ledger.currentBytes());
            assertEquals(75, lease.bytes());
            assertTrue(retry.isClosed());
            assertFalse(scratch.isActiveFor(retry));
            try (var next = root.confirmedRetryChild("later approval", 140)) {
                assertEquals(140, next.limitBytes());
            }
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void elevatedOnlyIdentitiesCannotMoveIntoOrdinaryOwnershipAboveTheOrdinaryCeiling() {
        var ledger = new AttemptMemoryLedger(100);
        try (var root = ledger.rootOwner();
                var ordinary = root.child("ordinary");
                var retry = root.confirmedRetryChild("confirmed retry", 150)) {
            var shared = new Object();
            var originalOwner = root.child("original owner");
            originalOwner.reserve(20).adopt(shared);
            retry.retain(shared);
            var scratch = retry.reserve(35);
            var retained = new Object();
            var elevatedLease = retry.reserve(75).adopt(retained);
            assertEquals(130, ledger.currentBytes());

            assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () -> ordinary.retain(retained));
            assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () -> elevatedLease.fork(ordinary));
            assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () -> retry.transferTo(ordinary));
            assertSame(elevatedLease, retry.retainIfAbsent(retained));
            assertEquals(130, ledger.currentBytes());
            assertEquals(20, ordinary.retain(shared).bytes());
            originalOwner.transferTo(ordinary);

            scratch.close();
            retry.transferTo(ordinary);
            retry.close();
            assertEquals(95, ledger.currentBytes());
            assertSame(elevatedLease, ordinary.retainIfAbsent(retained));
        }
        assertEquals(0, ledger.currentBytes());
    }

    @Test void retainedGroupPreflightRefusesReentrantMutationAndResetsItsGuard() {
        var ledger=new AttemptMemoryLedger(100);
        try(var root=ledger.rootOwner();var source=root.child("work");var target=root.child("retained")) {
            var capacity=source.reserve(80);
            assertThrows(IllegalStateException.class,()->source.replaceWithRetainedGroup(target,new Object(),30,()->{source.reserve(0);return false;}));
            assertEquals(80,ledger.currentBytes());assertTrue(capacity.isActiveFor(source));assertFalse(source.isClosed());
            source.replaceWithRetainedGroup(target,new Object(),30);assertEquals(30,ledger.currentBytes());
        }
    }
    @Test void retainedGroupExchangeUsesPostTotalAndPreservesBorrowedCoowners() {
        var ledger=new AttemptMemoryLedger(100);
        try(var root=ledger.rootOwner();var source=root.child("completed-work");var target=root.child("retained");var other=root.child("borrowed")) {
            source.reserve(80);Object borrowed=new Object();source.reserve(10).adopt(borrowed);
            other.retain(borrowed);target.retain(borrowed);
            Object result=new Object();source.replaceWithRetainedGroup(target,result,30);
            assertTrue(source.isClosed());assertEquals(40,ledger.currentBytes());assertEquals(90,ledger.peakBytes());
            assertEquals(30,target.retainIfAbsent(result).bytes());assertEquals(10,target.retainIfAbsent(borrowed).bytes());
            other.close();assertEquals(40,ledger.currentBytes());target.close();assertEquals(0,ledger.currentBytes());
        }
    }
    @Test void retainedGroupRefusalConflictAndCancellationLeaveOriginalOwnershipIntact() {
        var ledger=new AttemptMemoryLedger(100);
        try(var root=ledger.rootOwner();var source=root.child("completed-work");var target=root.child("retained");var other=root.child("shared")) {
            Object shared=new Object();source.reserve(60).adopt(shared);other.retain(shared);other.reserve(30);
            assertThrows(AttemptMemoryLedger.ResourceLimitException.class,()->source.replaceWithRetainedGroup(target,new Object(),20));
            assertFalse(source.isClosed());assertEquals(90,ledger.currentBytes());assertEquals(60,source.retainIfAbsent(shared).bytes());
            assertThrows(IllegalArgumentException.class,()->source.replaceWithRetainedGroup(target,shared,59));
            assertFalse(source.isClosed());assertEquals(90,ledger.currentBytes());
            assertThrows(java.util.concurrent.CancellationException.class,()->source.replaceWithRetainedGroup(target,new Object(),1,()->true));
            assertFalse(source.isClosed());assertEquals(90,ledger.currentBytes());
        }
        assertEquals(0,ledger.currentBytes());
    }
    @Test void retainedGroupExchangeRejectsInvalidOwnerRelationsAndOverflowWithoutMutation() {
        var ledger=new AttemptMemoryLedger(100);var foreignLedger=new AttemptMemoryLedger(100);
        try(var root=ledger.rootOwner();var source=root.child("work");var target=root.child("retained");var inside=source.child("inside");var foreign=foreignLedger.rootOwner()) {
            var reservation=source.reserve(80);
            assertThrows(IllegalArgumentException.class,()->source.replaceWithRetainedGroup(source,new Object(),1));
            assertThrows(IllegalArgumentException.class,()->source.replaceWithRetainedGroup(inside,new Object(),1));
            assertThrows(IllegalArgumentException.class,()->source.replaceWithRetainedGroup(foreign,new Object(),1));
            assertThrows(IllegalArgumentException.class,()->source.replaceWithRetainedGroup(target,new Object(),-1));
            assertThrows(AttemptMemoryLedger.ResourceLimitException.class,()->source.replaceWithRetainedGroup(target,new Object(),Long.MAX_VALUE));
            assertTrue(reservation.isActiveFor(source));assertFalse(source.isClosed());assertEquals(80,ledger.currentBytes());
        }
    }
    @Test void concurrentObservationNeverSeesUnmeteredRetainedGroupDuringExchange() throws Exception {
        var ledger=new AttemptMemoryLedger(100);
        try(var root=ledger.rootOwner();var source=root.child("work");var target=root.child("retained")) {
            source.reserve(90);var started=new java.util.concurrent.CountDownLatch(1);var replaced=new java.util.concurrent.CountDownLatch(1);
            var stop=new java.util.concurrent.atomic.AtomicBoolean();var failure=new java.util.concurrent.atomic.AtomicReference<Throwable>();
            var observer=new Thread(()->{try{while(!stop.get()) {long current=ledger.currentBytes();if(current!=90&&current!=30)throw new AssertionError("Unmetered exchange state");started.countDown();if(current==30)replaced.countDown();}}catch(Throwable problem){failure.set(problem);started.countDown();replaced.countDown();}});
            observer.start();try {
                assertTrue(started.await(5,java.util.concurrent.TimeUnit.SECONDS));source.replaceWithRetainedGroup(target,new Object(),30);
                assertTrue(replaced.await(5,java.util.concurrent.TimeUnit.SECONDS));assertEquals(null,failure.get());
            } finally {stop.set(true);observer.join(5000);assertFalse(observer.isAlive());}
            assertEquals(30,ledger.currentBytes());
        }
    }
    @Test
    void admitsBelowAndExactlyAtLimitAndTracksPeakSeparately() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();

        AttemptMemoryLedger.Reservation first = owner.reserve(4);
        assertEquals(4, ledger.currentBytes());
        assertEquals(4, ledger.peakBytes());
        AttemptMemoryLedger.Reservation second = owner.reserve(6);
        assertEquals(10, ledger.currentBytes());
        assertEquals(10, ledger.peakBytes());
        first.close();
        assertEquals(6, ledger.currentBytes());
        assertEquals(10, ledger.peakBytes());
        second.close();
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void rejectsOneByteOverAndInvalidLimitsOrEstimates() {
        assertEquals(AttemptMemoryLedger.MAX_BYTES, AttemptMemoryLedger.production().limitBytes());
        assertThrows(IllegalArgumentException.class, () -> new AttemptMemoryLedger(0));
        assertThrows(IllegalArgumentException.class,
                () -> new AttemptMemoryLedger(AttemptMemoryLedger.MAX_BYTES + 1));
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();
        owner.reserve(10);
        assertThrows(AttemptMemoryLedger.ResourceLimitException.class, () -> owner.reserve(1));
        assertThrows(IllegalArgumentException.class, () -> owner.reserve(-1));
        assertEquals(10, ledger.currentBytes());
    }

    @Test
    void rejectsLongOverflowRatherThanWrapping() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();
        owner.reserve(1);
        assertThrows(AttemptMemoryLedger.ResourceLimitException.class,
                () -> owner.reserve(Long.MAX_VALUE));
        assertThrows(ArithmeticException.class,
                () -> AttemptMemoryLedger.arrayBytes(Long.MAX_VALUE, 8));
        assertEquals(1, ledger.currentBytes());
    }

    @Test
    void ownerReportsAttemptCurrentAndPeakAfterReleaseAndRefusal() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();
        AttemptMemoryLedger.Reservation first = owner.reserve(8);
        assertEquals(8, owner.currentBytes());
        assertEquals(8, owner.peakBytes());
        first.close();

        AttemptMemoryLedger.Reservation second = owner.reserve(5);
        assertEquals(5, owner.currentBytes());
        assertEquals(8, owner.peakBytes());
        AttemptMemoryLedger.ResourceLimitException refusal = assertThrows(
                AttemptMemoryLedger.ResourceLimitException.class, () -> owner.reserve(6));
        assertEquals(5, refusal.currentBytes());
        assertEquals(5, owner.currentBytes());
        assertEquals(8, owner.peakBytes());
        second.close();
    }

    @Test
    void reservationAdoptionKeepsChargeAndIsAtomic() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();
        Object identity = new Object();
        AttemptMemoryLedger.Reservation reservation = owner.reserve(10);
        AttemptMemoryLedger.MemoryLease lease = reservation.adopt(identity);
        assertEquals(10, ledger.currentBytes());
        assertEquals(10, ledger.peakBytes());
        reservation.close(); // AutoCloseable cleanup is harmless after adoption transferred its charge.
        assertEquals(10, ledger.currentBytes());
        lease.close();
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void identityCanBeSharedAtFullCapacityAndReleasesOnLastOwner() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner root = ledger.rootOwner();
        AttemptMemoryLedger.Owner child = root.child("shared");
        AttemptMemoryLedger.Owner forkOwner = root.child("fork");
        Object identity = new Object();
        AttemptMemoryLedger.MemoryLease rootLease = root.reserve(10).adopt(identity);

        AttemptMemoryLedger.MemoryLease childLease = child.retain(identity);
        AttemptMemoryLedger.MemoryLease fork = rootLease.fork(forkOwner);
        assertEquals(10, ledger.currentBytes());
        assertThrows(IllegalArgumentException.class, () -> child.retain(new Object()));
        rootLease.close();
        assertEquals(10, ledger.currentBytes());
        childLease.close();
        assertEquals(10, ledger.currentBytes());
        fork.close();
        assertEquals(0, ledger.currentBytes());
        assertEquals(10, ledger.peakBytes());
    }

    @Test
    void idempotentRetainUsesTheOwnerLeaseTableAtACompletelyFullCap() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner root = ledger.rootOwner();
        AttemptMemoryLedger.Owner child = root.child("idempotent-shared");
        Object identity = new Object();
        AttemptMemoryLedger.MemoryLease source = root.reserve(10).adopt(identity);

        AttemptMemoryLedger.MemoryLease first = child.retainIfAbsent(identity);
        AttemptMemoryLedger.MemoryLease repeated = child.retainIfAbsent(identity);

        assertSame(first, repeated);
        assertThrows(IllegalStateException.class, () -> child.retain(identity),
                "the original strict retain contract still rejects a duplicate owner lease");
        assertThrows(IllegalArgumentException.class,
                () -> child.retainIfAbsent(new Object()));
        assertEquals(10L, ledger.currentBytes());
        assertEquals(10L, ledger.peakBytes());
        source.close();
        assertEquals(10L, ledger.currentBytes());
        child.close();
        assertEquals(0L, ledger.currentBytes());
    }

    @Test
    void rejectsDuplicateAdoptionWithoutDoubleCharging() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();
        Object identity = new Object();
        AttemptMemoryLedger.MemoryLease existing = owner.reserve(3).adopt(identity);
        AttemptMemoryLedger.Reservation duplicate = owner.reserve(2);
        assertThrows(IllegalStateException.class, () -> duplicate.adopt(identity));
        duplicate.close();
        assertEquals(3, ledger.currentBytes());
        existing.close();
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void ownershipTransferMovesAllLeasesWithoutChangingCharge() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner root = ledger.rootOwner();
        AttemptMemoryLedger.Owner source = root.child("source");
        AttemptMemoryLedger.Owner nestedSource = source.child("nested");
        AttemptMemoryLedger.Owner destination = root.child("destination");
        Object firstIdentity = new Object();
        Object secondIdentity = new Object();
        AttemptMemoryLedger.MemoryLease first = source.reserve(3).adopt(firstIdentity);
        nestedSource.reserve(4).adopt(secondIdentity);

        source.transferTo(destination);
        assertEquals(7, ledger.currentBytes());
        source.close();
        assertEquals(7, ledger.currentBytes());
        first.close();
        assertEquals(4, ledger.currentBytes());
        destination.close();
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void ownershipTransferRejectsDescendantDestinationBeforeMovingAnyLease() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner root = ledger.rootOwner();
        AttemptMemoryLedger.Owner source = root.child("source");
        AttemptMemoryLedger.Owner descendant = source.child("descendant");
        source.reserve(3).adopt(new Object());

        assertThrows(IllegalArgumentException.class, () -> source.transferTo(descendant));
        assertEquals(3, ledger.currentBytes());
        source.close();
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void ownershipTransferMergesDestinationAndDescendantCoOwnersByIdentity() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner root = ledger.rootOwner();
        AttemptMemoryLedger.Owner source = root.child("source");
        AttemptMemoryLedger.Owner descendant = source.child("descendant");
        AttemptMemoryLedger.Owner destination = root.child("destination");
        Object identity = new Object();
        AttemptMemoryLedger.MemoryLease rootLease = root.reserve(4).adopt(identity);
        destination.retain(identity);
        source.retain(identity);
        descendant.retain(identity);

        source.transferTo(destination);
        assertEquals(4, ledger.currentBytes());
        source.close();
        assertEquals(4, ledger.currentBytes());
        rootLease.close();
        assertEquals(4, ledger.currentBytes());
        destination.close();
        assertEquals(0, ledger.currentBytes());
        assertEquals(4, ledger.peakBytes());
    }

    @Test
    void nestedRootCloseReleasesCoOwnedIdentityAndInvalidatesOutstandingHandles() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner root = ledger.rootOwner();
        AttemptMemoryLedger.Owner left = root.child("left");
        AttemptMemoryLedger.Owner right = root.child("right");
        Object identity = new Object();
        AttemptMemoryLedger.MemoryLease leftLease = left.reserve(5).adopt(identity);
        AttemptMemoryLedger.MemoryLease rightLease = right.retain(identity);
        AttemptMemoryLedger.Reservation outstanding = right.reserve(2);
        assertEquals(7, root.currentBytes());

        root.close();
        assertEquals(0, root.currentBytes());
        assertEquals(7, root.peakBytes());
        assertThrows(IllegalStateException.class, leftLease::close);
        assertThrows(IllegalStateException.class, rightLease::close);
        assertThrows(IllegalStateException.class, outstanding::close);
        root.close();
        assertEquals(0, root.currentBytes());
    }

    @Test
    void separateCopiesAndReplacementReservationsCoexist() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(12);
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();
        byte[] oldArray = new byte[4];
        byte[] newArray = new byte[4];
        assertNotSame(oldArray, newArray);
        AttemptMemoryLedger.MemoryLease oldLease = owner.reserve(6).adopt(oldArray);
        AttemptMemoryLedger.Reservation replacement = owner.reserve(6);
        assertEquals(12, ledger.currentBytes());
        AttemptMemoryLedger.MemoryLease newLease = replacement.adopt(newArray);
        assertEquals(12, ledger.currentBytes());
        newLease.close();
        assertEquals(6, ledger.currentBytes());
        oldLease.close();
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void cancellationOwnerCloseReleasesReservationsAndRetainedObjects() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner root = ledger.rootOwner();
        AttemptMemoryLedger.Owner child = root.child("in-flight");
        child.reserve(2);
        child.reserve(3).adopt(new Object());
        root.close();
        assertEquals(0, ledger.currentBytes());
        assertEquals(5, ledger.peakBytes());
        assertThrows(IllegalStateException.class, () -> child.reserve(1));
    }

    @Test
    void reservationAndLeaseDoubleCloseAreDetected() {
        AttemptMemoryLedger ledger = new AttemptMemoryLedger(10);
        AttemptMemoryLedger.Owner owner = ledger.rootOwner();
        AttemptMemoryLedger.Reservation reservation = owner.reserve(1);
        reservation.close();
        assertThrows(IllegalStateException.class, reservation::close);
        AttemptMemoryLedger.MemoryLease lease = owner.reserve(2).adopt(new Object());
        lease.close();
        assertThrows(IllegalStateException.class, lease::close);
        assertEquals(0, ledger.currentBytes());
    }

    @Test
    void chargeHelpersUseCheckedConservativeAlignedSizes() {
        assertEquals(24, AttemptMemoryLedger.arrayBytes(1, 1));
        assertEquals(32, AttemptMemoryLedger.arrayBytes(2, 8));
        assertEquals(24, AttemptMemoryLedger.objectBytes(1));
        assertEquals(24, AttemptMemoryLedger.referenceArrayBytes(1));
        assertThrows(IllegalArgumentException.class,
                () -> AttemptMemoryLedger.arrayBytes(1, -1));
    }
}
