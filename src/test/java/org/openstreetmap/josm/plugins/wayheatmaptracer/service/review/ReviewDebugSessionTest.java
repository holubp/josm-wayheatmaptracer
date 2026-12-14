package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import jakarta.json.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewDebugSessionTest {
    @TempDir Path temp;

    @Test void noEditLabelLinksToItsScanAcrossDisjointViewsAndDoesNotLabelUnknownAreas() throws Exception {
        var session = new ReviewDebugSession(Files.createDirectory(temp.resolve("areas")));
        var firstArea = new ReviewScanInput.Footprint(new Area(new Rectangle2D.Double(14, 50, .01, .02)));
        var otherArea = new ReviewScanInput.Footprint(new Area(new Rectangle2D.Double(15, 49, .02, .01)));
        var opts = new ReviewScanOptions(25, 7);
        var first = session.scan(firstArea, opts);
        var committed = new ReviewScanEvidence.Outcome(HighwayReviewController.ScanState.COMPLETE,
                HighwayReviewController.Failure.NONE, true, false);
        first.scanIdentity("test-scan-id");
        first.finished(committed);
        var scope = new ReviewScanInput.FeatureScope("managed", "heatmap", "all");
        var row = new HighwayReviewController.Row(new HighwayReviewController.AreaKey("row-1"), scope,
                ReviewStatus.TO_REVIEW, firstArea, java.util.Set.of(ReviewArea.Reason.MISSING_WAY),
                java.util.List.of(new HighwayReviewController.DisplayPortion(ReviewArea.Reason.MISSING_WAY,
                        java.util.List.of(new ReviewArea.GeographicPoint(14.001, 50.002),
                                new ReviewArea.GeographicPoint(14.002, 50.003)))));
        session.label(java.util.List.of(row), ReviewDebugSession.Label.EXISTING_HIGHWAY_CLOSE_ENOUGH, 37L);
        Path early = temp.resolve("early.zip");
        session.save(early, null, dir -> {});
        session.label(java.util.List.of(row), ReviewDebugSession.Label.MISSING_WAY, null);
        var second = session.scan(otherArea, opts);
        assertFalse(session.canLabel());
        second.finished(committed);
        session.label(java.util.List.of(row), ReviewDebugSession.Label.OTHER_FALSE_DETECTION, null);
        var oldMark = new HighwayReviewController.Row(row.key(), scope, ReviewStatus.IGNORED, firstArea,
                java.util.Set.of(), java.util.List.of());
        assertThrows(IllegalStateException.class, () -> session.label(java.util.List.of(oldMark),
                ReviewDebugSession.Label.MISSING_WAY, null));
        Path target = temp.resolve("areas.zip");
        session.save(target, null, dir -> {});
        try (var zip = new ZipFile(target.toFile());
             var reader = Json.createReader(zip.getInputStream(zip.getEntry("session.json")))) {
            var manifest = reader.readObject();
            var scans = manifest.getJsonArray("scans");
            assertEquals(2, scans.size());
            assertEquals("test-scan-id", scans.getJsonObject(0).getString("scanIdentity"));
            assertNotEquals(scans.getJsonObject(0).get("requestedViewportLonLatRings"),
                    scans.getJsonObject(1).get("requestedViewportLonLatRings"));
            var annotations = manifest.getJsonArray("annotations");
            assertEquals(3, annotations.size());
            assertEquals(java.util.List.of(1, 1, 2), annotations.stream().map(v -> v.asJsonObject().getInt("scan")).toList());
            assertEquals(1, annotations.getJsonObject(0).getInt("scan"));
            assertEquals(37, annotations.getJsonObject(0).getInt("mapperSelectedWayId"));
            assertEquals("test-scan-id", annotations.getJsonObject(0).getString("scanIdentity"));
            assertFalse(annotations.getJsonObject(2).containsKey("scanIdentity"));
            assertFalse(manifest.getBoolean("groundTruthExhaustive"));
        }
    }

    @Test void saveWhileScanIsStalledKeepsTraceAndCanBeRepeated() throws Exception {
        var session = new ReviewDebugSession(Files.createDirectory(temp.resolve("session")));
        var requested = new ReviewScanInput.Footprint(new Area(new Rectangle2D.Double(14, 50, .01, .02)));
        var scan = session.scan(requested, new ReviewScanOptions(25, 7));
        scan.phase("entered-capture");
        scan.progress(39);
        scan.resolved(new ReviewScanEvidence.Outcome(HighwayReviewController.ScanState.CANCELLED,
                HighwayReviewController.Failure.NONE, false, false));
        scan.problem("scan-worker", new IllegalArgumentException("Cookie=private"));
        var out = temp.resolve("debug.zip");
        assertThrows(IOException.class, () -> session.save(out, null, dir -> { throw new IOException("disk"); }));
        assertFalse(Files.exists(out));
        session.save(out, null, dir -> Files.writeString(dir.resolve("edit-note.txt"), "ground truth"));
        try (var zip = new ZipFile(out.toFile())) {
            var manifest = new String(zip.getInputStream(zip.getEntry("session.json")).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertFalse(manifest.contains("private"));
            assertTrue(manifest.contains("IllegalArgumentException"));
            assertTrue(manifest.contains("entered-capture"));
            assertTrue(manifest.contains("in-progress"));
            assertTrue(manifest.contains("14.0"));
            assertTrue(manifest.contains("ReviewDebugSessionTest"));
            try (var reader = Json.createReader(new java.io.StringReader(manifest))) {
                var attempt = reader.readObject().getJsonArray("scans").getJsonObject(0);
                assertEquals(39, attempt.getInt("progressPercent"));
                assertEquals("CANCELLED", attempt.getString("ownerState"));
                assertTrue(attempt.getBoolean("awaitingWriter"));
            }
            assertNotNull(zip.getEntry("edit-note.txt"));
        }
        assertThrows(IOException.class, () -> session.save(out, null, dir -> {}));
    }
}
