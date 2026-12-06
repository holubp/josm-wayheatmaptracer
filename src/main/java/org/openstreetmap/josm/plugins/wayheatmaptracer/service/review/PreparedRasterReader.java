package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import java.awt.image.BufferedImage;
import java.util.Optional;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;

/** Local-only access to an identified original tile. Identify succeeds only for a locally readable, usable original and binds its digest; read returns a detached image for that exact digest or refuses changed content. Neither method starts transport. */
public interface PreparedRasterReader {
    Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource source, ManagedTileAddress address, CancellationToken token);
    Optional<BufferedImage> read(ReviewScanInput.TileIdentity identity, CancellationToken token);
}
