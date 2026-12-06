package org.openstreetmap.josm.plugins.wayheatmaptracer.tile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Generation-scoped positive disk cache with validated reads and atomic writes. */
public final class ManagedTileCache {
    private final Path root;
    private final TileDecoderClassifier classifier;
    private final int maximumBodyBytes;
    private final Runnable beforeInvalidRemoval;
    private long writeRevision;
    private final Set<ContentLease> contentLeases = new HashSet<>();

    /**
     * Creates a cache rooted at the plugin managed-source tile directory.
     *
     * @param root cache root retaining the legacy generation layout
     * @param classifier shared validated tile classifier
     */
    public ManagedTileCache(Path root, TileDecoderClassifier classifier) {
        this(root, classifier, TileReliabilityPolicy.defaults().maximumBodyBytes());
    }

    /**
     * Creates a cache with an explicit encoded-entry limit.
     *
     * @param root cache root retaining the legacy generation layout
     * @param classifier shared validated tile classifier
     * @param maximumBodyBytes maximum encoded cache entry size
     */
    public ManagedTileCache(Path root, TileDecoderClassifier classifier, int maximumBodyBytes) {
        this(root, classifier, maximumBodyBytes, () -> { });
    }

    ManagedTileCache(Path root, TileDecoderClassifier classifier, int maximumBodyBytes, Runnable beforeInvalidRemoval) {
        this.root = root;
        this.classifier = classifier;
        this.maximumBodyBytes = maximumBodyBytes;
        this.beforeInvalidRemoval = Objects.requireNonNull(beforeInvalidRemoval);
    }

    /**
     * Reads and validates an existing v0.20.0-compatible cache entry.
     *
     * @param request tile identity and generation
     * @return validated cache result, or empty when absent/corrupt
     */
    public Optional<TileFetchResult> read(TileRequest request) {
        return readValidated(request.generation(), request.address(), true).map(tile ->
            new TileFetchResult(request.address(), request.generation(), request.purpose(),
                TileFetchStatus.SUCCESS_DISK_CACHE, tile.decoded().image(), tile.bytes(), 200, "image/png", null, 0,
                null, tile.decoded().quality(), "", ""));
    }

    Optional<PreparedTile> readPrepared(ManagedTileGeneration generation, ManagedTileAddress address) {
        return readValidated(generation, address, false).map(tile ->
            new PreparedTile(address, generation, tile.decoded().quality().sha256(), tile.bytes()));
    }

    private Optional<CachedPng> readValidated(ManagedTileGeneration generation, ManagedTileAddress address,
        boolean removeInvalid) {
        long observedRevision = removeInvalid ? captureWriteRevision() : 0L;
        Path file = path(generation, address);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            byte[] bytes;
            boolean overLimit;
            try (InputStream stream = Files.newInputStream(file)) {
                bytes = stream.readNBytes(maximumBodyBytes);
                overLimit = stream.read() != -1;
            }
            if (!overLimit) {
                DecodedTile decoded = classifier.decodeAndClassify(address, "image/png", bytes);
                if (decoded.usable()) {
                    return Optional.of(new CachedPng(bytes, decoded));
                }
            }
        } catch (IOException ignored) {
            // Unreadable entries are unavailable.
        }
        if (removeInvalid) {
            beforeInvalidRemoval.run();
            removeInvalid(generation, address, file, observedRevision);
        }
        return Optional.empty();
    }

    private synchronized long captureWriteRevision() {
        return writeRevision;
    }

    private synchronized void removeInvalid(ManagedTileGeneration generation, ManagedTileAddress address,
        Path file, long observedRevision) {
        // A force-refresh may have replaced the old invalid bytes during validation.
        if (observedRevision != writeRevision) return;
        try {
            if (Files.deleteIfExists(file)) recordContentChange(generation, address, null);
        } catch (IOException ignored) {
            // Later requests can retry validation.
        }
    }

    /**
     * Watches versions published through this shared cache instance. Reads still validate contents on disk.
     * External filesystem changes can be detected by a later read, but are outside the publication fence.
     */
    synchronized ContentLease leaseContents(ManagedTileGeneration generation) {
        var lease = new ContentLease(generation);
        contentLeases.add(lease);
        return lease;
    }

    /** Called with the cache monitor held after a successful move or removal. */
    private void recordContentChange(ManagedTileGeneration generation, ManagedTileAddress address, String digest) {
        for (var lease : contentLeases) {
            if (!lease.generation.equals(generation)) continue;
            var observation = lease.observations.get(address);
            if (observation != null) observation.record(digest);
        }
    }

    final class ContentLease implements AutoCloseable {
        private final ManagedTileGeneration generation;
        // Guarded by the cache monitor. A null map marks a closed lease.
        private Map<ManagedTileAddress, ReadObservation> observations = new HashMap<>();
        private boolean changed;

        private ContentLease(ManagedTileGeneration generation) {
            this.generation = generation;
        }

        ReadObservation observe(ManagedTileAddress address) {
            synchronized (ManagedTileCache.this) {
                return observations == null ? null : observations.computeIfAbsent(address, ReadObservation::new);
            }
        }

        boolean publishIfCurrent(Runnable publish) {
            synchronized (ManagedTileCache.this) {
                if (observations == null || changed) return false;
                publish.run();
                return true;
            }
        }

        @Override public void close() {
            synchronized (ManagedTileCache.this) {
                contentLeases.remove(this);
                observations = null;
            }
        }

        final class ReadObservation {
            private final ManagedTileAddress address;
            // Before binding, also records changes during the unlocked file read.
            private String digest;
            private boolean invalid;
            private boolean bound;

            private ReadObservation(ManagedTileAddress address) {
                this.address = address;
            }

            Optional<PreparedTile> bind(Optional<PreparedTile> loaded) {
                synchronized (ManagedTileCache.this) {
                    if (observations == null || observations.get(address) != this) return Optional.empty();
                    if (loaded.isEmpty()) {
                        if (bound) record(null);
                        else observations.remove(address);
                    } else {
                        bound = true;
                        record(loaded.get().contentSha256());
                    }
                    return loaded;
                }
            }

            private void record(String version) {
                if (version == null || digest != null && !digest.equals(version)) invalid = true;
                else digest = version;
                if (bound && invalid) changed = true;
            }
        }
    }

    private record CachedPng(byte[] bytes, DecodedTile decoded) { }

    /**
     * Atomically writes one already validated positive tile.
     *
     * @param request tile identity and generation
     * @param bytes validated PNG bytes
     */
    public void write(TileRequest request, byte[] bytes) {
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            try (PreparedWrite prepared = prepareWrite(request, bytes, digest)) {
                if (prepared != null) prepared.commit();
            }
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    /** Writes temporary bytes only; the coordinator separately guards final publication. */
    PreparedWrite prepareWrite(TileRequest request, byte[] bytes, String digest) {
        Path target = path(request.generation(), request.address());
        Path temporary = null;
        try {
            Files.createDirectories(target.getParent());
            temporary = Files.createTempFile(target.getParent(), ".whtr-", ".tmp");
            Files.write(temporary, bytes);
            return new PreparedWrite(temporary, target, request, digest);
        } catch (IOException failure) {
            if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            return null;
        }
    }

    /** Temp cleanup is outside the coordinator fence, including refusal and move failure. */
    final class PreparedWrite implements AutoCloseable {
        private final Path temporary, target;
        private final TileRequest request;
        private final String digest;

        PreparedWrite(Path temporary, Path target, TileRequest request, String digest) {
            this.temporary = temporary;
            this.target = target;
            this.request = request;
            this.digest = digest;
        }
        void commit() {
            synchronized (ManagedTileCache.this) {
                try {
                    try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                    catch (AtomicMoveNotSupportedException unsupported) {
                        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    writeRevision++;
                    recordContentChange(request.generation(), request.address(), digest);
                } catch (IOException ignored) { /* Cache failure does not invalidate an owned network tile. */ }
            }
        }
        @Override public void close() {
            try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
        }
    }

    /**
     * Returns the credential-free legacy-compatible cache path.
     *
     * @param generation cache generation
     * @param address tile address
     * @return cache file path
     */
    public Path path(ManagedTileGeneration generation, ManagedTileAddress address) {
        return root.resolve("cache-" + generation.value()).resolve(address.activity()).resolve(address.color())
            .resolve(Integer.toString(address.zoom())).resolve(Integer.toString(address.x()))
            .resolve(address.y() + ".png");
    }
}
