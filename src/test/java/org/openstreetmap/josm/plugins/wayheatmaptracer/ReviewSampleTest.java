package org.openstreetmap.josm.plugins.wayheatmaptracer;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ReviewSampleTest {
    @Test void onlyExactOwnedSourceAndTilesAreReadable() {
        var sample = new ReviewSample();
        var source = sample.source();
        var address = sample.addresses().get(0);
        var identity = sample.identify(source, address, new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken()).orElseThrow();
        assertTrue(sample.read(identity, new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken()).isPresent());
        var other = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource(
                new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope("other", "other", "all"), source.generation(), "hot", source.zoom());
        var token = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken();
        assertTrue(sample.identify(other, address, token).isEmpty());
        var altered = new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity(
                source, address, "0".repeat(64));
        assertTrue(sample.read(altered, token).isEmpty());
        token.cancel();
        assertTrue(sample.read(identity, token).isEmpty());
    }
}
