package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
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
    public Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource source,
            ManagedTileAddress address, CancellationToken token) {
        Objects.requireNonNull(source); Objects.requireNonNull(address); Objects.requireNonNull(token);
        if (!matches(source, address)) return Optional.empty();
        return coordinator.readPrepared(source.generation(), address, token)
            .filter(tile -> valid(tile, source, address))
            .map(tile -> new ReviewScanInput.TileIdentity(source, address, tile.contentSha256()));
    }

    @Override
    public Optional<BufferedImage> read(ReviewScanInput.TileIdentity identity, CancellationToken token) {
        Objects.requireNonNull(identity); Objects.requireNonNull(token);
        var source = identity.source();
        var address = identity.address();
        if (!matches(source, address)) return Optional.empty();
        var prepared = coordinator.readPrepared(source.generation(), address, token);
        if (prepared.isEmpty() || !valid(prepared.get(), source, address)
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
