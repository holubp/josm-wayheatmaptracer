package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Attempt-scoped accounting for caller-declared retained allocations owned by modern tracing work.
 * Ledger bookkeeping is not recursively charged and this limit is not a total JVM heap limit.
 * Identity indexes retain bucket arrays and one map node per live charge/owner lease, plus the
 * identity/hash fields in each charge. Collision tree nodes may be larger than ordinary nodes;
 * arrays can retain their historical capacity after removal. Zero-byte identities have no count
 * cap. None of this bookkeeping changes the caller payload reservation/receipt contract.
 */
public final class AttemptMemoryLedger {
    public static final long MAX_BYTES = 256L * 1024L * 1024L;
    public static final long MAX_RETRY_BYTES = 2 * MAX_BYTES;

    private static final long OBJECT_HEADER_BYTES = 16;
    private static final long ARRAY_HEADER_BYTES = 16;
    private static final long ARRAY_ALIGNMENT_BYTES = 8;
    private static final long REFERENCE_BYTES = 8;

    private final long limitBytes;
    private Map<IdentityKey, Charge> charges = new HashMap<>();
    private Thread exchangePreflight;
    private volatile long currentBytes;
    private volatile long peakBytes;
    private Owner root;
    private Owner retryOwner;

    /** Creates a testable ledger whose cap may be reduced, but never raised above production. */
    public AttemptMemoryLedger(long limitBytes) {
        if (limitBytes <= 0 || limitBytes > MAX_BYTES) {
            throw new IllegalArgumentException("limitBytes must be between 1 and " + MAX_BYTES);
        }
        this.limitBytes = limitBytes;
    }

    /** Creates a ledger with the ordinary per-attempt production limit. */
    public static AttemptMemoryLedger production() {
        return new AttemptMemoryLedger(MAX_BYTES);
    }

    /** Ordinary admission ceiling, regardless of any confirmed retry scope. */
    public long limitBytes() {
        return limitBytes;
    }

    /** Returns the unique root owner for this attempt. */
    public synchronized Owner rootOwner() {
        rejectExchangeMutation();
        if (root != null) {
            throw new IllegalStateException("attempt root owner already created");
        }
        root = new Owner(this, null, "attempt", limitBytes);
        return root;
    }

    /** Current additional retained bytes, excluding closed reservations and unowned identities. */
    public synchronized long currentBytes() {
        return currentBytes;
    }

    /** Highest additional retained byte count reached during this attempt. */
    public synchronized long peakBytes() {
        return peakBytes;
    }

    /** Approximate display values without waiting for a reservation exchange on the worker. */
    public UsageObservation observeUsage() {
        long current = currentBytes;
        return new UsageObservation(current, Math.max(current, peakBytes), limitBytes);
    }

    public record UsageObservation(long currentBytes, long peakBytes, long limitBytes) { }

    /** Factual live bytes, effective cap and requested change at one refused admission. */
    public record AdmissionRefusal(long requestedBytes, long currentBytes, long limitBytes) { }

    /** Conservative aligned charge for a primitive or reference array. */
    public static long arrayBytes(long length, long elementBytes) {
        if (length < 0 || elementBytes < 0) {
            throw new IllegalArgumentException("array dimensions and element size must be non-negative");
        }
        return alignedSize(ARRAY_HEADER_BYTES, Math.multiplyExact(length, elementBytes));
    }

    /** Conservative aligned charge for an object plus caller-supplied field storage. */
    public static long objectBytes(long fieldBytes) {
        if (fieldBytes < 0) {
            throw new IllegalArgumentException("fieldBytes must be non-negative");
        }
        return alignedSize(OBJECT_HEADER_BYTES, fieldBytes);
    }

    /** Conservative charge for an array of object references. */
    public static long referenceArrayBytes(long length) {
        return arrayBytes(length, REFERENCE_BYTES);
    }

    private static long alignedSize(long headerBytes, long payloadBytes) {
        long unaligned = Math.addExact(headerBytes, payloadBytes);
        long remainder = unaligned % ARRAY_ALIGNMENT_BYTES;
        return remainder == 0 ? unaligned
                : Math.addExact(unaligned, ARRAY_ALIGNMENT_BYTES - remainder);
    }

    private synchronized Reservation reserve(Owner owner, long bytes) {
        return reserveWithin(owner, owner.limitBytes, bytes);
    }
    private synchronized Reservation reserveWithin(Owner owner,long maximumAttemptBytes,long bytes) {
        rejectExchangeMutation();
        owner.ensureOpen();
        if (bytes < 0 || maximumAttemptBytes<0) {
            throw new IllegalArgumentException("reservation bytes must be non-negative");
        }
        long effectiveLimit = Math.min(owner.limitBytes, maximumAttemptBytes);
        if (bytes > effectiveLimit - currentBytes) {
            throw limited(owner, bytes, effectiveLimit);
        }
        currentBytes = Math.addExact(currentBytes, bytes);
        peakBytes = Math.max(peakBytes, currentBytes);
        Reservation reservation = new Reservation(this, owner, bytes);
        owner.reservations.add(reservation);
        return reservation;
    }

    private synchronized MemoryLease adopt(Reservation reservation, Object identity) {
        rejectExchangeMutation();
        reservation.owner.ensureOpen();
        reservation.ensureActive();
        Objects.requireNonNull(identity, "newlyAllocatedIdentity");
        if (charges.containsKey(new IdentityKey(identity))) {
            throw new IllegalStateException("identity is already accounted by this attempt");
        }
        Charge charge = new Charge(identity, reservation.bytes);
        MemoryLease lease = new MemoryLease(this, reservation.owner, identity, charge);
        charges.put(charge, charge);
        if (!reservation.owner.reservations.remove(reservation)) {
            charges.remove(charge);
            charge.references = 0; // The sole unpublished-adoption rollback invalidates its certificate.
            throw new IllegalStateException("reservation is not owned by its recorded owner");
        }
        reservation.state = Reservation.State.ADOPTED;
        reservation.owner.leases.put(charge, lease);
        return lease;
    }

    private synchronized void release(Reservation reservation) {
        rejectExchangeMutation();
        if (reservation.state == Reservation.State.ADOPTED) {
            return;
        }
        reservation.ensureActive();
        if (!reservation.owner.reservations.remove(reservation)) {
            throw new IllegalStateException("reservation is not owned by its recorded owner");
        }
        subtract(reservation.bytes);
        reservation.state = Reservation.State.CLOSED;
    }

    private synchronized MemoryLease retain(Owner owner, Object identity) {
        rejectExchangeMutation();
        owner.ensureOpen();
        Objects.requireNonNull(identity, "identity");
        Charge charge = charges.get(new IdentityKey(identity));
        if (charge == null) {
            throw new IllegalArgumentException("identity is not accounted by this attempt");
        }
        if (owner.leases.containsKey(charge)) {
            throw new IllegalStateException("owner already retains this identity");
        }
        checkLeasePublication(owner, owner, charge);
        charge.references = Math.addExact(charge.references, 1);
        MemoryLease lease = new MemoryLease(this, owner, identity, charge);
        owner.leases.put(charge, lease);
        return lease;
    }

    private synchronized MemoryLease retainIfAbsent(Owner owner, Object identity) {
        owner.ensureOpen();
        Objects.requireNonNull(identity, "identity");
        MemoryLease existing = owner.leases.get(new IdentityKey(identity));
        if (existing != null) {
            if (!existing.active || charges.get(existing.charge) != existing.charge) {
                throw new IllegalStateException("owner contains an invalid memory lease");
            }
            return existing;
        }
        return retain(owner, identity);
    }

    private synchronized MemoryLease fork(MemoryLease lease, Owner coOwner) {
        lease.ensureActive();
        if (lease.ledger != coOwner.ledger) {
            throw new IllegalArgumentException("co-owner must belong to the same attempt ledger");
        }
        return retain(coOwner, lease.identity);
    }

    private synchronized void transfer(Owner source, Owner destination) {
        rejectExchangeMutation();
        source.ensureOpen();
        destination.ensureOpen();
        if (source.ledger != destination.ledger) {
            throw new IllegalArgumentException("destination must belong to the same attempt ledger");
        }
        if (source == destination) {
            return;
        }
        for (Owner ancestor = destination; ancestor != null; ancestor = ancestor.parent) {
            if (ancestor == source) {
                throw new IllegalArgumentException("destination cannot be inside the source owner subtree");
            }
        }
        List<Owner> subtree = new ArrayList<>();
        collectOwners(source, subtree);
        IdentityHashMap<Object, List<MemoryLease>> incoming = new IdentityHashMap<>();
        for (Owner owner : subtree) {
            if (owner == destination) {
                continue;
            }
            for (MemoryLease lease : owner.leases.values()) {
                if (!lease.active || charges.get(lease.charge) != lease.charge) {
                    throw new IllegalStateException("source subtree contains an invalid memory lease");
                }
                incoming.computeIfAbsent(lease.identity, ignored -> new ArrayList<>()).add(lease);
            }
        }
        for (Object identity : incoming.keySet()) {
            MemoryLease existing = destination.leases.get(new IdentityKey(identity));
            if (existing != null && (!existing.active || charges.get(existing.charge) != existing.charge)) {
                throw new IllegalStateException("destination contains an invalid memory lease");
            }
            List<MemoryLease> leases = incoming.get(identity);
            Charge charge = leases.get(0).charge;
            for (MemoryLease lease : leases) {
                if (lease.charge != charge) {
                    throw new IllegalStateException("identity has inconsistent retained-memory charges");
                }
            }
            if (existing == null) {
                checkLeasePublication(source, destination, charge);
            }
            int discarded = existing == null ? leases.size() - 1 : leases.size();
            if (charge.references <= discarded) {
                throw new IllegalStateException("memory lease reference count underflow during transfer");
            }
        }
        for (Owner owner : subtree) {
            if (owner == destination) {
                continue;
            }
            owner.leases.clear();
        }
        for (var entry : incoming.entrySet()) {
            Object identity = entry.getKey();
            List<MemoryLease> leases = entry.getValue();
            MemoryLease keep = destination.leases.get(new IdentityKey(identity));
            int discardedFrom = 0;
            if (keep == null) {
                keep = leases.get(0);
                keep.owner = destination;
                destination.leases.put(keep.charge, keep);
                discardedFrom = 1;
            }
            for (int index = discardedFrom; index < leases.size(); index++) {
                MemoryLease discarded = leases.get(index);
                discarded.charge.references--;
                discarded.active = false;
            }
        }
    }

    private void checkLeasePublication(Owner source, Owner destination, Charge charge) {
        // With one elevated subtree, every owner outside it retains the ordinary ceiling.
        // At an elevated total, sharing an ordinary-pinned identity cannot extend elevated retention.
        if (currentBytes > destination.limitBytes && !hasOrdinaryLease(root, charge)) {
            throw limited(source, 0, destination.limitBytes);
        }
    }

    private ResourceLimitException limited(Owner owner, long requestedBytes, long refusalLimitBytes) {
        return limited(owner, requestedBytes, currentBytes, refusalLimitBytes);
    }

    private ResourceLimitException limited(Owner owner, long requestedBytes, long baseBytes, long refusalLimitBytes) {
        var refusal = new AdmissionRefusal(requestedBytes, baseBytes, refusalLimitBytes);
        for (Owner ancestor = owner; ancestor != null; ancestor = ancestor.parent) {
            ancestor.lastRefusal = refusal;
        }
        return new ResourceLimitException(requestedBytes, baseBytes, refusalLimitBytes, peakBytes);
    }

    private boolean hasOrdinaryLease(Owner owner, Charge charge) {
        if (owner == retryOwner) {
            return false;
        }
        if (owner.leases.containsKey(charge)) {
            return true;
        }
        for (Owner child : owner.children) {
            if (hasOrdinaryLease(child, charge)) {
                return true;
            }
        }
        return false;
    }

    private void rejectExchangeMutation() {
        if(exchangePreflight==Thread.currentThread())throw new IllegalStateException("Ledger mutation during retained-group preflight");
    }

    private synchronized long retainedExchangeEntries(Owner source,Owner destination) {
        source.ensureOpen();destination.ensureOpen();
        if(destination.ledger!=this)throw new IllegalArgumentException("Retained exchange requires one ledger");
        // Include one slot per global charge and destination lease. Each source lease can
        // appear in both the lease staging and its grouped-reference staging.
        return Math.addExact(Math.addExact(8L,(long)charges.size()+destination.leases.size()),exchangeOwnerEntries(source));
    }

    private static long exchangeOwnerEntries(Owner owner) {
        long count=1L+owner.reservations.size()+2L*owner.leases.size();
        for(var child:owner.children)count=Math.addExact(count,exchangeOwnerEntries(child));
        return count;
    }

    /** All validation/allocation precedes the one monitored, nonthrowing state transition. */
    private synchronized MemoryLease replace(Owner source,Owner destination,Object identity,long bytes,CancellationProbe probe) {
        rejectExchangeMutation();source.ensureOpen();Objects.requireNonNull(destination).ensureOpen();
        Objects.requireNonNull(identity);Objects.requireNonNull(probe);
        if(bytes<0||source==destination||destination.ledger!=this)throw new IllegalArgumentException("Retained-group exchange requires distinct same-ledger owners and nonnegative bytes");
        for(var ancestor=destination;ancestor!=null;ancestor=ancestor.parent)
            if(ancestor==source)throw new IllegalArgumentException("Retained destination cannot be inside completed work");
        var owners=new ArrayList<Owner>();var reservations=new ArrayList<Reservation>();var leases=new ArrayList<MemoryLease>();
        var references=new IdentityHashMap<Charge,Integer>();long reclaimable=0;
        Map<IdentityKey,Charge> stagedCharges;Map<IdentityKey,MemoryLease> stagedDestination;
        MemoryLease replacement;Charge retainedCharge;boolean addReference=false;long post;
        exchangePreflight=Thread.currentThread();
        try {
            probe.checkpoint();owners.add(source);
            for(int index=0;index<owners.size();index++) {
                probe.checkpoint();var owner=owners.get(index);owner.ensureOpen();owners.addAll(owner.children);
                for(var reservation:owner.reservations) {
                    probe.checkpoint();reservation.ensureActive();
                    if(reservation.owner!=owner||reservation.ledger!=this)throw new IllegalStateException("Invalid completed reservation owner");
                    reclaimable=Math.addExact(reclaimable,reservation.bytes);reservations.add(reservation);
                }
                for(var lease:owner.leases.values()) {
                    probe.checkpoint();lease.ensureActive();
                    if(lease.owner!=owner||charges.get(lease.charge)!=lease.charge)throw new IllegalStateException("Invalid completed retained lease");
                    references.merge(lease.charge,1,Math::addExact);leases.add(lease);
                }
            }
            for(var entry:references.entrySet()) {
                probe.checkpoint();var charge=entry.getKey();
                if(entry.getValue()>charge.references)throw new IllegalStateException("Completed lease reference count underflow");
                if(entry.getValue()==charge.references)reclaimable=Math.addExact(reclaimable,charge.bytes);
            }
            if(reclaimable>currentBytes)throw new IllegalStateException("Completed retained accounting underflow");
            var existing=charges.get(new IdentityKey(identity));
            boolean outside=existing!=null&&existing.references>references.getOrDefault(existing,0);
            if(outside&&existing.bytes!=bytes)throw new IllegalArgumentException("Retained group conflicts with an existing co-owned charge");
            long added=outside?0:bytes;long base=currentBytes-reclaimable;
            if (added > destination.limitBytes - base) {
                throw limited(source, added, base, destination.limitBytes);
            }
            post=Math.addExact(base,added);
            stagedCharges=new HashMap<>();
            for(var entry:charges.entrySet()) {
                probe.checkpoint();var charge=entry.getValue();
                if(charge.references<=0)throw new IllegalStateException("Invalid global retained charge");
                if(references.getOrDefault(charge,0)!=charge.references)stagedCharges.put(entry.getKey(),charge);
            }
            retainedCharge=outside?existing:new Charge(identity,bytes);stagedCharges.put(retainedCharge,retainedCharge);
            stagedDestination=new HashMap<>();
            for(var entry:destination.leases.entrySet()) {
                probe.checkpoint();var lease=entry.getValue();lease.ensureActive();
                if(lease.owner!=destination||charges.get(lease.charge)!=lease.charge)throw new IllegalStateException("Invalid destination retained lease");
                stagedDestination.put(entry.getKey(),lease);
            }
            replacement=stagedDestination.get(retainedCharge);
            if(replacement==null) {
                if(outside)Math.addExact(retainedCharge.references,1);
                replacement=new MemoryLease(this,destination,identity,retainedCharge);stagedDestination.put(retainedCharge,replacement);addReference=outside;
            }
            probe.checkpoint();
        } finally {exchangePreflight=null;}
        // No callbacks, allocations, arithmetic admission or potentially rejecting operations below.
        for(int index=0;index<reservations.size();index++)reservations.get(index).state=Reservation.State.CLOSED;
        for(int index=0;index<leases.size();index++){var lease=leases.get(index);lease.active=false;lease.charge.references--;}
        for(int index=owners.size()-1;index>=0;index--) {
            var owner=owners.get(index);owner.reservations.clear();owner.leases.clear();
            retireOwner(owner);
        }
        if(addReference)retainedCharge.references++;
        charges=stagedCharges;destination.leases=stagedDestination;currentBytes=post;peakBytes=Math.max(peakBytes,post);
        return replacement;
    }

    private static void collectOwners(Owner owner, List<Owner> output) {
        output.add(owner);
        for (Owner child : owner.children) {
            collectOwners(child, output);
        }
    }

    private synchronized void close(Owner owner) {
        rejectExchangeMutation();
        if (owner.closed) {
            return;
        }
        for (Owner child : List.copyOf(owner.children)) {
            close(child);
        }
        for (Reservation reservation : List.copyOf(owner.reservations)) {
            release(reservation);
        }
        for (MemoryLease lease : List.copyOf(owner.leases.values())) {
            close(lease);
        }
        retireOwner(owner);
    }

    private void retireOwner(Owner owner) {
        owner.closed = true;
        owner.children.clear();
        if (owner.parent != null) {
            owner.parent.children.remove(owner);
        }
        if (owner == retryOwner) {
            retryOwner = null;
        }
    }

    private synchronized void close(MemoryLease lease) {
        rejectExchangeMutation();
        lease.ensureActive();
        Owner owner = lease.owner;
        Charge charge = lease.charge;
        // Under this monitor, positive references certify canonical global publication.
        // Final release and the sole adoption rollback invalidate that certificate.
        if (charge.references <= 0 || !owner.leases.remove(charge, lease)) {
            throw new IllegalStateException("memory lease is not registered with its owner");
        }
        charge.references--;
        lease.active = false;
        if (charge.references == 0) {
            // Charge.equals compares referents, so only the returned object's identity is proof.
            if (charges.remove(charge) != charge) {
                throw new IllegalStateException("memory lease is not registered with its owner");
            }
            subtract(charge.bytes);
        }
    }

    private void subtract(long bytes) {
        if (bytes < 0 || currentBytes < bytes) {
            throw new IllegalStateException("attempt memory accounting underflow");
        }
        currentBytes -= bytes;
    }

    /** A scoped accounting owner; closing it releases its subtree, reservations and leases. */
    public static final class Owner implements AutoCloseable {
        private final AttemptMemoryLedger ledger;
        private final Owner parent;
        private final String name;
        private final long limitBytes;
        private final Set<Owner> children = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Reservation> reservations = Collections.newSetFromMap(new IdentityHashMap<>());
        private Map<IdentityKey, MemoryLease> leases = new HashMap<>();
        private boolean closed;
        private volatile AdmissionRefusal lastRefusal;

        private Owner(AttemptMemoryLedger ledger, Owner parent, String name, long limitBytes) {
            this.ledger = ledger;
            this.parent = parent;
            this.name = name;
            this.limitBytes = limitBytes;
        }

        public Owner child(String childName) {
            validateChildName(childName);
            synchronized (ledger) {
                ledger.rejectExchangeMutation();
                ensureOpen();
                return addChild(childName, limitBytes);
            }
        }

        /**
         * Opens the sole elevated scope for a confirmed retry on this shared ledger.
         * Close it when the retry settles. Its descendants inherit the absolute shared
         * ceiling, and live charges outside the scope still count toward that ceiling.
         */
        public Owner confirmedRetryChild(String childName, long retryLimitBytes) {
            validateChildName(childName);
            synchronized (ledger) {
                ledger.rejectExchangeMutation();
                ensureOpen();
                if (retryLimitBytes <= ledger.limitBytes || retryLimitBytes > MAX_RETRY_BYTES) {
                    throw new IllegalArgumentException("retry limit must exceed the ordinary limit and be at most "
                            + MAX_RETRY_BYTES);
                }
                if (ledger.retryOwner != null) {
                    throw new IllegalStateException("a confirmed retry scope is already open");
                }
                Owner retry = addChild(childName, retryLimitBytes);
                ledger.retryOwner = retry;
                return retry;
            }
        }

        private static void validateChildName(String childName) {
            Objects.requireNonNull(childName, "childName");
            if (childName.isBlank()) {
                throw new IllegalArgumentException("childName must not be blank");
            }
        }

        private Owner addChild(String childName, long childLimitBytes) {
            Owner child = new Owner(ledger, this, childName, childLimitBytes);
            children.add(child);
            return child;
        }

        /** Returns this owner's admission ceiling for total live bytes on the shared ledger. */
        public long limitBytes() {
            return limitBytes;
        }

        /** Most recent admission refusal in this subtree, including after the scope closes. */
        public Optional<AdmissionRefusal> lastAdmissionRefusal() {
            return Optional.ofNullable(lastRefusal);
        }

        public Reservation reserve(long bytes) {
            return ledger.reserve(this, bytes);
        }
        /** Atomically retires completed work after its exact retained graph and borrowed groups are pinned. */
        public MemoryLease replaceWithRetainedGroup(Owner destination,Object identity,long bytes) {
            return replaceWithRetainedGroup(destination,identity,bytes,CancellationProbe.NONE);
        }
        /** The caller supplies its same operation's nonblocking cancellation/deadline probe. */
        public MemoryLease replaceWithRetainedGroup(Owner destination,Object identity,long bytes,CancellationProbe probe) {
            return ledger.replace(this,destination,identity,bytes,probe);
        }
        /** Conservative preflight slots to admit before entering the non-mutating exchange callback. */
        public long retainedExchangeEntries(Owner destination) {
            return ledger.retainedExchangeEntries(this,destination);
        }
        /** Atomic tighter total-attempt admission within this owner's ceiling. */
        public Reservation reserveWithin(long maximumAttemptBytes,long bytes) {
            return ledger.reserveWithin(this,maximumAttemptBytes,bytes);
        }
        /** Identity relation only, for attributing one context's reservations to same-ledger children. */
        public boolean sharesLedgerWith(Owner other){return other!=null&&ledger==other.ledger;}

        /** Adds an uncharged co-ownership reference to an identity charged earlier in this attempt. */
        public MemoryLease retain(Object alreadyAccountedIdentity) {
            return ledger.retain(this, alreadyAccountedIdentity);
        }

        /** Co-owns an accounted identity once, returning this owner's existing lease on repeats. */
        public MemoryLease retainIfAbsent(Object alreadyAccountedIdentity) {
            return ledger.retainIfAbsent(this, alreadyAccountedIdentity);
        }

        /** Returns the current attempt-wide retained charge, regardless of which owner holds it. */
        public long currentBytes() {
            return ledger.currentBytes();
        }

        /** Returns the attempt-wide retained-byte high-water mark. */
        public long peakBytes() {
            return ledger.peakBytes();
        }

        /** Atomically moves all retained identities to another owner in the same attempt. */
        public void transferTo(Owner destination) {
            ledger.transfer(this, Objects.requireNonNull(destination, "destination"));
        }

        public boolean isClosed() {
            synchronized (ledger) {
                return closed;
            }
        }

        private void ensureOpen() {
            if (closed) {
                throw new IllegalStateException("memory owner is closed: " + name);
            }
        }

        @Override
        public void close() {
            ledger.close(this);
        }
    }

    /** A temporary pre-allocation charge that can be released or atomically adopted by identity. */
    public static final class Reservation implements AutoCloseable {
        private final AttemptMemoryLedger ledger;
        private final Owner owner;
        private final long bytes;
        private State state = State.ACTIVE;

        private Reservation(AttemptMemoryLedger ledger, Owner owner, long bytes) {
            this.ledger = ledger;
            this.owner = owner;
            this.bytes = bytes;
        }

        public long bytes() {
            return bytes;
        }

        /** Read-only proof that this exact owner's preallocation charge is still active. */
        public boolean isActiveFor(Owner expectedOwner) {
            synchronized (ledger) {
                return owner == expectedOwner && !owner.closed && state == State.ACTIVE;
            }
        }

        public MemoryLease adopt(Object newlyAllocatedIdentity) {
            return ledger.adopt(this, newlyAllocatedIdentity);
        }

        private void ensureActive() {
            if (state != State.ACTIVE) {
                throw new IllegalStateException("reservation is already closed or adopted");
            }
        }

        @Override
        public void close() {
            ledger.release(this);
        }

        private enum State {
            ACTIVE,
            ADOPTED,
            CLOSED
        }
    }

    /** One owner's reference to an identity-keyed retained allocation. */
    public static final class MemoryLease implements AutoCloseable {
        private final AttemptMemoryLedger ledger;
        private Owner owner;
        private final Object identity;
        private final Charge charge;
        private boolean active = true;

        private MemoryLease(AttemptMemoryLedger ledger, Owner owner, Object identity, Charge charge) {
            this.ledger = ledger;
            this.owner = owner;
            this.identity = identity;
            this.charge = charge;
        }

        public long bytes() {
            return charge.bytes;
        }

        public MemoryLease fork(Owner coOwner) {
            return ledger.fork(this, Objects.requireNonNull(coOwner, "coOwner"));
        }

        private void ensureActive() {
            if (!active) {
                throw new IllegalStateException("memory lease is already closed");
            }
        }

        @Override
        public void close() {
            ledger.close(this);
        }
    }

    /** Lookup probes and canonical charges share exactly the same symmetric identity relation. */
    private static class IdentityKey {
        private final Object identity;
        private final int cachedIdentityHash;

        private IdentityKey(Object identity) {
            this.identity = identity;
            this.cachedIdentityHash = System.identityHashCode(identity);
        }

        @Override
        public final int hashCode() {
            return cachedIdentityHash;
        }

        @Override
        public final boolean equals(Object other) {
            return other instanceof IdentityKey key && identity == key.identity;
        }
    }

    private static final class Charge extends IdentityKey {
        private final long bytes;
        private int references = 1;

        private Charge(Object identity, long bytes) {
            super(identity);
            this.bytes = bytes;
        }
    }

    /** Typed refusal raised before the ledger admits a reservation that would exceed its cap. */
    public static final class ResourceLimitException extends RuntimeException {
        private final long requestedBytes;
        private final long currentBytes;
        private final long limitBytes;

        private final long observedPeakBytes;

        private ResourceLimitException(long requestedBytes, long currentBytes, long limitBytes, long observedPeakBytes) {
            super("attempt memory limit exceeded: current=" + currentBytes + ", requested="
                    + requestedBytes + ", limit=" + limitBytes);
            this.requestedBytes = requestedBytes;
            this.currentBytes = currentBytes;
            this.limitBytes = limitBytes;
            this.observedPeakBytes = observedPeakBytes;
        }

        public long requestedBytes() {
            return requestedBytes;
        }

        public long currentBytes() {
            return currentBytes;
        }

        public long limitBytes() {
            return limitBytes;
        }

        long observedPeakBytes() {
            return observedPeakBytes;
        }
    }
}
