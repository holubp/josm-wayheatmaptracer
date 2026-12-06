package org.openstreetmap.josm.plugins.wayheatmaptracer.tile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.Optional;

/** Generation-scoped positive disk cache with validated reads and atomic writes. */
public final class ManagedTileCache {
    private final Path root;
    private final TileDecoderClassifier classifier;
    private final int maximumBodyBytes;
    private final Runnable beforeInvalidRemoval;
    private long writeRevision;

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
            removeInvalid(file, observedRevision);
        }
        return Optional.empty();
    }

    private synchronized long captureWriteRevision() {
        return writeRevision;
    }

    private synchronized void removeInvalid(Path file, long observedRevision) {
        // A force-refresh may have replaced the old invalid bytes during validation.
        if (observedRevision != writeRevision) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Later requests can retry validation.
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
        try (PreparedWrite prepared = prepareWrite(request, bytes)) {
            if (prepared != null) prepared.commit();
        }
    }

    /** Writes temporary bytes only; the coordinator separately guards final publication. */
    PreparedWrite prepareWrite(TileRequest request, byte[] bytes) {
        Path target = path(request.generation(), request.address());
        Path temporary = null;
        try {
            Files.createDirectories(target.getParent());
            temporary = Files.createTempFile(target.getParent(), ".whtr-", ".tmp");
            Files.write(temporary, bytes);
            return new PreparedWrite(temporary, target);
        } catch (IOException failure) {
            if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            return null;
        }
    }

    /** Temp cleanup is outside the coordinator fence, including refusal and move failure. */
    final class PreparedWrite implements AutoCloseable {
        private final Path temporary, target;
        PreparedWrite(Path temporary, Path target) { this.temporary = temporary; this.target = target; }
        void commit() {
            synchronized (ManagedTileCache.this) {
                try {
                    try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                    catch (AtomicMoveNotSupportedException unsupported) {
                        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    writeRevision++;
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
