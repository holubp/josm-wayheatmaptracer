package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.image.BufferedImage;
import java.util.Optional;
import java.util.function.BiConsumer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;

/** Local-only access to an identified original tile. Identify succeeds only for a locally readable, usable original and binds its digest; read returns a detached image for that exact digest or refuses changed content. Neither method starts transport. */
public interface PreparedRasterReader {
    Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource source, ManagedTileAddress address, CancellationToken token);
    Optional<BufferedImage> read(ReviewScanInput.TileIdentity identity, CancellationToken token);

    /** Optionally observes the exact encoded original during the same local identify operation. */
    default Optional<ReviewScanInput.TileIdentity> identifyOriginal(ReviewScanInput.ScanSource source,
            ManagedTileAddress address, CancellationToken token,
            BiConsumer<ReviewScanInput.TileIdentity, byte[]> observer) {
        return identify(source, address, token);
    }


    /**
     * Opens the reader held from scan capture until owner-thread publication or abandonment.
     * The default serves readers backed by immutable imagery.
     */
    default ScanLease openScan(ReviewScanInput.ScanSource source) {
        return new ScanLease() {
            @Override public Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource scanSource,
                    ManagedTileAddress address, CancellationToken token) {
                return PreparedRasterReader.this.identify(scanSource, address, token);
            }

            @Override public Optional<ReviewScanInput.TileIdentity> identifyOriginal(ReviewScanInput.ScanSource scanSource,
                    ManagedTileAddress address, CancellationToken token,
                    BiConsumer<ReviewScanInput.TileIdentity, byte[]> observer) {
                return PreparedRasterReader.this.identifyOriginal(scanSource, address, token, observer);
            }

            @Override public Optional<BufferedImage> read(ReviewScanInput.TileIdentity identity, CancellationToken token) {
                return PreparedRasterReader.this.read(identity, token);
            }

            @Override public boolean publishIfCurrent(Runnable commit) {
                commit.run();
                return true;
            }

            @Override public void close() { }
        };
    }

    /** An attempt-owned reader which releases its observations when closed by either thread. */
    interface ScanLease extends PreparedRasterReader, AutoCloseable {
        /**
         * Commits detached state if the captured originals are current.
         * The action must be free of I/O and UI callbacks.
         */
        boolean publishIfCurrent(Runnable commit);

        /** Releases this lease. Safe to call more than once. */
        @Override void close();
    }
}
