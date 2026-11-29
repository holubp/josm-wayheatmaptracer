package org.openstreetmap.josm.plugins.wayheatmaptracer.service.refinement;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.OptionalDouble;
import jakarta.json.Json;
import org.junit.jupiter.api.Test;

class RefinementVisualDiagnosticsTest {
    @Test void visibleOverviewUsesAttestedProjectionAndOmitsDisagreeingGroundResolution() {
        var left = new LegacyVisibleSource.PaintedChunk(0,0,2,2,0,0,2,2,6,6,
            OptionalDouble.of(3),15,"EPSG:4326");
        var right = new LegacyVisibleSource.PaintedChunk(2,0,2,2,2,0,4,2,6,12,
            OptionalDouble.of(3),15,"EPSG:4326");
        var frame = LegacyVisibleSource.PaintedFrame.common(4,2,List.of(left,right)).orElseThrow();
        assertFalse(frame.commonResolution());
        var output = Json.createObjectBuilder();
        RefinementVisualDiagnostics.registerVisibleFrame(output,frame);
        var json=output.build();
        assertEquals("EPSG:4326",json.getString("projection"));
        assertEquals(1.0,json.getJsonNumber("projectionUnitsPerStoredPixel").doubleValue());
        assertEquals(2.0,json.getJsonNumber("topNorth").doubleValue());
        assertTrue(json.isNull("groundMetersPerStoredPixel"));
        assertTrue(json.isNull("nativeGroundMetersPerPixel"));
        assertTrue(json.isNull("zoom"));
    }
}
