package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import java.util.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.*;

/** Post-frame same-ledger settlement. Acquisition/currentness owners are never retired here. */
final class CompletedGraphRetention {
    enum Status { NOT_ATTEMPTED, SETTLED, UNAVAILABLE }
    // Graph and exchange metadata share the same transient cap on the operation ledger.
    private static final long METADATA_BYTES=64L*1024*1024;
    private static final long METADATA_HEADER_BYTES=4096L;
    // Graph traversal slots cover identity indexes and record metadata.
    private static final long GRAPH_SLOT_BYTES=512L;
    private static final int METADATA_ENTRIES=(int)((METADATA_BYTES-METADATA_HEADER_BYTES)/GRAPH_SLOT_BYTES);
    // Exchange stages references to existing objects, not the recursive graph inventory.
    // 256 bytes per slot covers list/identity-table references, boxed counts, HashMap nodes
    // (including collision tree nodes), and spare/new map capacity while a table grows.
    private static final long EXCHANGE_SLOT_BYTES=256L;
    static final class InventoryCapacity {
        private final AttemptMemoryLedger.Owner owner;
        private long admitted;
        private boolean exchanging;
        InventoryCapacity(AttemptMemoryLedger.Owner owner){this.owner=owner;owner.reserve(METADATA_HEADER_BYTES);}
        void admit(long needed) {
            if(needed>METADATA_ENTRIES)throw new RefinementSession.Refused(RefinementModels.RefusalReason.PAYLOAD_LIMIT);
            if(needed<=admitted)return;
            if(exchanging)throw new RefinementSession.Refused(RefinementModels.RefusalReason.PAYLOAD_LIMIT);
            long rounded=Math.min(METADATA_ENTRIES,roundSlots(needed));
            owner.reserve(Math.multiplyExact(GRAPH_SLOT_BYTES,rounded-admitted));
            admitted=rounded;
        }
        CancellationProbe prepareExchange(AttemptMemoryLedger.Owner working,
                AttemptMemoryLedger.Owner destination,CancellationProbe probe) {
            if(exchanging)throw new RefinementSession.Refused(RefinementModels.RefusalReason.PAYLOAD_LIMIT);
            long exchangeSlots=working.retainedExchangeEntries(destination);
            // Preserve all already-rounded graph reservations while staging the separate exchange tables.
            long graphBytes=METADATA_HEADER_BYTES+GRAPH_SLOT_BYTES*admitted;
            long remaining=METADATA_BYTES-graphBytes;
            if(exchangeSlots>(remaining-METADATA_HEADER_BYTES)/EXCHANGE_SLOT_BYTES)
                throw new RefinementSession.Refused(RefinementModels.RefusalReason.PAYLOAD_LIMIT);
            long exchangeBytes=METADATA_HEADER_BYTES+EXCHANGE_SLOT_BYTES*roundSlots(exchangeSlots);
            if(exchangeBytes>remaining)throw new RefinementSession.Refused(RefinementModels.RefusalReason.PAYLOAD_LIMIT);
            owner.reserve(exchangeBytes);
            exchanging=true;
            return new CancellationProbe() {
                private long remainingCheckpoints=exchangeSlots;
                @Override public boolean cancelled() {
                    probe.checkpoint();
                    // The exchange monitor now excludes same-ledger growth throughout preflight.
                    if(remainingCheckpoints==exchangeSlots && working.retainedExchangeEntries(destination)>exchangeSlots
                            || remainingCheckpoints==0)
                        throw new RefinementSession.Refused(RefinementModels.RefusalReason.PAYLOAD_LIMIT);
                    remainingCheckpoints--;
                    return false;
                }
            };
        }
        private static long roundSlots(long slots) {return ((slots+63)/64)*64;}
    }
    private final RefinementRootAuthority root;
    private final AttemptMemoryLedger.Owner operation;
    private final Optional<RefinementOperationBinding.StageAuthority> target;
    private record RetainedGroup(long bytes,Set<Object> members) { }
    private final IdentityHashMap<RefinementEngineAdapter.Run,RetainedGroup> settled=new IdentityHashMap<>();
    private Status status=Status.NOT_ATTEMPTED;
    private boolean headerInCapacity;
    private CompletedGraphRetention(RefinementRootAuthority root,AttemptMemoryLedger.Owner operation,
            Optional<RefinementOperationBinding.StageAuthority> target) {
        this.root=root;this.operation=operation;this.target=target;
    }
    static CompletedGraphRetention open(RefinementRootAuthority root,AttemptMemoryLedger.Owner operation) {
        try(var header=operation.reserve(4096)) {
            var value=new CompletedGraphRetention(Objects.requireNonNull(root),operation,Optional.empty());header.adopt(value);return value;
        }
    }
    Status status(){return status;}
    void unavailable(){status=Status.UNAVAILABLE;}
    static CompletedGraphRetention forPipeline(ParentTraceReference parent,AttemptMemoryLedger.Owner operation,
            AttemptMemoryLedger.Owner capacity,AttemptMemoryLedger.Reservation reservation) {
        if(!reservation.isActiveFor(capacity)||reservation.bytes()<1_048_576L||!capacity.sharesLedgerWith(operation))
            throw new IllegalArgumentException("Pipeline metadata requires its live full assembled capacity");
        var value=new CompletedGraphRetention(parent.root(),operation,
            parent.operationBinding().flatMap(RefinementOperationBinding::publicationAuthority));value.headerInCapacity=true;return value;
    }
    private void pin(Map<Object,Long> wanted,AttemptMemoryLedger.Owner destination,IdentityHashMap<Object,Long> borrowed,RefinementRootAuthority.Inventory.Traversal traversal,boolean existingOnly) {
        for(var entry:wanted.entrySet()) {
            traversal.allocate(1);AttemptMemoryLedger.MemoryLease lease;
            try{lease=destination.retainIfAbsent(entry.getKey());}
            catch(IllegalArgumentException missing) {
                if(existingOnly)throw missing;
                // Cached producer-owned root inventory is complete, including grouped scalar identities.
                // Detached callers may not yet have admitted those original inputs in this ledger.
                try(var admitted=destination.reserve(entry.getValue())){lease=admitted.adopt(entry.getKey());}
            }
            if(lease.bytes()<entry.getValue())throw new IllegalArgumentException("Original retained group is undercosted");
            borrowed.put(entry.getKey(),lease.bytes());
        }
    }
    private IdentityHashMap<Object,Long> inputs(AttemptMemoryLedger.Owner destination,RefinementRootAuthority.Inventory.Traversal traversal) {
        var borrowed=new IdentityHashMap<Object,Long>();
        pin(root.charges(),destination,borrowed,traversal,false);
        target.ifPresent(authority -> {
            authority.retainInto(destination);
            for (var entry : authority.charges().entrySet()) {
                traversal.allocate(1);
                borrowed.merge(entry.getKey(),entry.getValue(),Math::max);
            }
        });
        return borrowed;
    }
    private void source(RetainedSmoothingSource source,AttemptMemoryLedger.Owner destination,IdentityHashMap<Object,Long> borrowed,RefinementRootAuthority.Inventory.Traversal traversal) {
        source.retainInto(destination);pin(source.charges(),destination,borrowed,traversal,true);
    }
    void settleRun(RefinementEngineAdapter.CompletedRun completed,Optional<RetainedSmoothingSource> source,CancellationProbe probe) {
        var working=completed.completedOwner();var destination=operation.child("completed-native-retained");boolean exchanged=false;
        try(var metadata=operation.child("completed-native-inventory")) {
            var capacity=new InventoryCapacity(metadata);
            var traversal=new RefinementRootAuthority.Inventory.Traversal(probe,METADATA_ENTRIES,true,capacity::admit);
            var borrowed=inputs(destination,traversal);source.ifPresent(value->source(value,destination,borrowed,traversal));
            var run=completed.run();var charges=RefinementRootAuthority.completedCharges(borrowed,traversal,run);
            // Preserve the producer-computed identity membership so Result aliases to provenance,
            // basis and receipt payload borrow the same Run group rather than charging it again.
            // Presize from the already-measured identity union: 64 bytes/member plus the
            // 256-byte header conservatively covers the actual table, set and registry record.
            traversal.allocate(charges.size());
            var members=Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>(charges.size()));
            for(Object member:charges.keySet()){probe.checkpoint();members.add(member);}
            long bytes=Math.addExact(256L,Math.multiplyExact(64L,members.size()));
            for(long value:charges.values()){probe.checkpoint();bytes=Math.addExact(bytes,value);}
            var group=new RetainedGroup(bytes,members);
            var exchange=capacity.prepareExchange(working,destination,probe);
            working.replaceWithRetainedGroup(destination,run,bytes,exchange);exchanged=true;
            settled.put(run,group);status=Status.SETTLED;
        } finally {if(!exchanged){destination.close();status=Status.UNAVAILABLE;}}
    }
    void settleResult(RefinementPipeline.Result result,AttemptMemoryLedger.Owner capacity,CancellationProbe probe) {
        var destination=operation.child("completed-pipeline-retained");boolean exchanged=false;
        try(var metadata=operation.child("completed-pipeline-inventory")) {
            var inventoryCapacity=new InventoryCapacity(metadata);
            var traversal=new RefinementRootAuthority.Inventory.Traversal(probe,METADATA_ENTRIES,true,inventoryCapacity::admit);
            var borrowed=inputs(destination,traversal);
            for(var entry:settled.entrySet()) {
                traversal.allocate(1);var lease=destination.retainIfAbsent(entry.getKey());
                var group=entry.getValue();
                if(lease.bytes()!=group.bytes())throw new IllegalArgumentException("Completed native retained group changed");
                borrowed.put(entry.getKey(),lease.bytes());
                for(Object member:group.members()){traversal.allocate(1);borrowed.put(member,group.bytes());}
            }
            for(var candidate:result.candidates())for(var source:candidate.retainedSources().values())source(source,destination,borrowed,traversal);
            var charges=RefinementRootAuthority.completedCharges(borrowed,traversal,result);
            long bytes=headerInCapacity?4096:0;for(long value:charges.values()){probe.checkpoint();bytes=Math.addExact(bytes,value);}
            var exchange=inventoryCapacity.prepareExchange(capacity,destination,probe);
            capacity.replaceWithRetainedGroup(destination,result,bytes,exchange);exchanged=true;status=Status.SETTLED;
        } finally {if(!exchanged){destination.close();status=Status.UNAVAILABLE;}}
    }
}
