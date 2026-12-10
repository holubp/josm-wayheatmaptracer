package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import javax.imageio.ImageIO;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.PreparedTile;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;

/** Worker-thread, disk-only bridge to generation-bound managed original PNGs. */
public final class ManagedReviewRasterReader implements PreparedRasterReader {
    private final TileFetchCoordinator coordinator;

    public ManagedReviewRasterReader(TileFetchCoordinator coordinator) {
        this.coordinator = Objects.requireNonNull(coordinator);
    }

    @Override
    public ScanLease openScan(ReviewScanInput.ScanSource source) {
        var lease = coordinator.openPreparedScan(source.generation());
        return new ScanLease() {
            @Override public Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource captured,
                    ManagedTileAddress address, CancellationToken token) {
                if (!source.equals(captured) || !matches(source, address)) return Optional.empty();
                return identity(lease.flatMap(scan -> scan.readAndBind(address, token)), source, address);
            }

            @Override public Optional<ReviewScanInput.TileIdentity> identifyOriginal(ReviewScanInput.ScanSource captured,
                    ManagedTileAddress address, CancellationToken token,
                    BiConsumer<ReviewScanInput.TileIdentity, byte[]> observer) {
                if (!source.equals(captured) || !matches(source, address)) return Optional.empty();
                return lease.flatMap(scan -> scan.readAndBind(address, token)).flatMap(tile -> {
                    var identified = identity(Optional.of(tile), source, address);
                    identified.ifPresent(value -> observer.accept(value, tile.pngBytes()));
                    return identified;
                });
            }

            @Override public Optional<BufferedImage> read(ReviewScanInput.TileIdentity identity, CancellationToken token) {
                if (!source.equals(identity.source())) return Optional.empty();
                return decode(lease.flatMap(scan -> scan.readAndBind(identity.address(), token)), identity, token);
            }

            @Override public boolean publishIfCurrent(Runnable commit) {
                return lease.isPresent() && lease.get().publishIfCurrent(commit);
            }

            @Override public void close() {
                lease.ifPresent(TileFetchCoordinator.PreparedScan::close);
            }
        };
    }

    @Override
    public Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource source,
            ManagedTileAddress address, CancellationToken token) {
        Objects.requireNonNull(source); Objects.requireNonNull(address); Objects.requireNonNull(token);
        if (!matches(source, address)) return Optional.empty();
        return identity(coordinator.readPrepared(source.generation(), address, token), source, address);
    }

    private static Optional<ReviewScanInput.TileIdentity> identity(Optional<PreparedTile> prepared,
            ReviewScanInput.ScanSource source, ManagedTileAddress address) {
        return prepared.filter(tile -> valid(tile, source, address))
            .map(tile -> new ReviewScanInput.TileIdentity(source, address, tile.contentSha256()));
    }

    @Override
    public Optional<BufferedImage> read(ReviewScanInput.TileIdentity identity, CancellationToken token) {
        Objects.requireNonNull(identity); Objects.requireNonNull(token);
        var source = identity.source();
        var address = identity.address();
        if (!matches(source, address)) return Optional.empty();
        return decode(coordinator.readPrepared(source.generation(), address, token), identity, token);
    }

    private static Optional<BufferedImage> decode(Optional<PreparedTile> prepared,
            ReviewScanInput.TileIdentity identity, CancellationToken token) {
        if (prepared.isEmpty() || !valid(prepared.get(), identity.source(), identity.address())
                || !identity.sha256().equals(prepared.get().contentSha256())) return Optional.empty();
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(prepared.get().pngBytes()));
            return image == null || token.isCancelled() ? Optional.empty() : Optional.of(image);
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    private static boolean matches(ReviewScanInput.ScanSource source, ManagedTileAddress address) {
        return address.activity().equals(source.scope().activity()) && address.color().equals(source.palette())
            && address.zoom() == source.zoom();
    }

    private static boolean valid(PreparedTile tile, ReviewScanInput.ScanSource source, ManagedTileAddress address) {
        if (!tile.generation().equals(source.generation()) || !tile.address().equals(address)) return false;
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(tile.pngBytes()));
            return digest.equals(tile.contentSha256());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
