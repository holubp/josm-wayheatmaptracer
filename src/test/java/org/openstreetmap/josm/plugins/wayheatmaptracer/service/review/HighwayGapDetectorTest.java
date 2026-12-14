package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.Reason;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.SupportedPortion;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ComparisonSupport;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.EndpointIds;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.HighwaySegment;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.RidgeDecision;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileDecoderClassifier;

class HighwayGapDetectorTest {
    private static final ReviewScanOptions CASE_OPTIONS = new ReviewScanOptions(5, 7,
            ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS);
    private static final double DIM = 45.0 / 255;

    @Test void nativeColoursReportTheSameUnmappedTraceAndExcludeTheSameMappedTrace() {
        for (var sensitivity : ReviewScanOptions.TraceSensitivity.values()) {
            var options = new ReviewScanOptions(25, 7, sensitivity);
            List<ReviewArea.GeographicPoint> reference = null;
            for (String colour : List.of("hot", "bluered", "purple", "blue", "gray")) {
                Scene scene = indexedTrace(colour, 255, false);
                var hits = portions(scene.scan(options));
                assertEquals(1, hits.size(), colour);
                assertEquals(Reason.MISSING_WAY, hits.get(0).reason());
                if (reference == null) reference = hits.get(0).points();
                assertEquals(reference, hits.get(0).points(), colour);
                scene.road(1, -45, 2, 45, 2);
                assertTrue(portions(scene.scan(options)).isEmpty(), colour);
            }
        }
    }

    @Test void lowestDisplayBandDoesNotBecomeASeparatePurpleRoad() {
        for (String colour : List.of("purple", "blue", "gray", "hot", "bluered")) {
            var scene = indexedTrace(colour, 22, false);
            assertTrue(portions(scene.scan(CASE_OPTIONS)).isEmpty(), colour);
        }
    }

    @Test void weakContinuousLineRequiresFaintAcrossTheFullAndCroppedRamps() {
        for (String colour : List.of("hot", "bluered", "purple", "blue", "gray")) {
            var scene = indexedTrace(colour, 50, false);
            assertTrue(portions(scene.scan(new ReviewScanOptions(25, 7))).isEmpty(), colour);
            var faint = portions(scene.scan(new ReviewScanOptions(25, 7,
                    ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS)));
            assertEquals(1, faint.size(), colour);
            assertTrue(faint.get(0).supportedLengthMetres() > 50, colour);
        }
    }

    @Test void firstSharedBandNeedsLongitudinalSupportInFaintMode() {
        for (String colour : List.of("hot", "bluered", "purple", "blue", "gray")) {
            Scene continuous = indexedTrace(colour, 36, false);
            assertTrue(portions(continuous.scan(new ReviewScanOptions(5, 7))).isEmpty());
            assertEquals(1, portions(continuous.scan(CASE_OPTIONS)).size(), colour);

            Scene fragments = indexedTrace(colour, 36, false);
            // Five consecutive pixels span more than 5 m at z15, but do not
            // corroborate enough of the weakest band to establish a 5 m line.
            for (var entry : fragments.tiles.entrySet()) {
                var raster = entry.getValue().getRaster();
                for (int x = 0; x < Scene.TILE; x++) {
                    if (Math.floorMod(entry.getKey().x() * Scene.TILE + x, 9) >= 5) raster.setSample(x, 0, 0, 0);
                }
            }
            assertTrue(portions(fragments.scan(CASE_OPTIONS)).isEmpty(), colour);
        }
    }

    @Test void firstSharedBandCanFollowAnObliqueLineAcrossTileCorners() {
        Scene scene = indexedTrace("hot", 0, false);
        for (var entry : scene.tiles.entrySet()) {
            int left = (entry.getKey().x() - scene.tileX) * Scene.TILE;
            int top = (entry.getKey().y() - scene.tileY) * Scene.TILE;
            // Two neighbouring rows across a diagonal keep its midpoint supported.
            for (int x = -16; x <= 16; x++) {
                for (int y = x - 1; y <= x; y++) {
                    if (x >= left && x < left + Scene.TILE && y >= top && y < top + Scene.TILE) {
                        entry.getValue().getRaster().setSample(x - left, y - top, 0, 36);
                    }
                }
            }
        }
        assertTrue(portions(scene.scan(new ReviewScanOptions(5, 7))).isEmpty());
        var faint = portions(scene.scan(CASE_OPTIONS));
        assertEquals(1, faint.size());
        assertTrue(faint.get(0).supportedLengthMetres() > 50);
    }

    @Test void faintOnePixelBendSurvivesChangesOfPixelRowButNotBlankGaps() {
        var options = new ReviewScanOptions(10, 7, ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS);
        for (boolean broken : List.of(false, true)) {
            Scene scene = indexedTrace("gray", 0, false);
            for (var entry : scene.tiles.entrySet()) {
                int left = (entry.getKey().x() - scene.tileX) * Scene.TILE;
                int top = (entry.getKey().y() - scene.tileY) * Scene.TILE;
                for (int x = -24; x <= 24; x++) {
                    if (broken && Math.floorMod(x, 6) == 0) continue;
                    int y = (int) Math.round(5 * Math.sin(x / 8.0));
                    if (x >= left && x < left + Scene.TILE && y >= top && y < top + Scene.TILE) {
                        entry.getValue().getRaster().setSample(x - left, y - top, 0, 36);
                    }
                }
            }
            assertTrue(portions(scene.scan(new ReviewScanOptions(10, 7))).isEmpty());
            var hits = portions(scene.scan(options));
            if (broken) {
                assertTrue(hits.isEmpty(), "Short marks separated by empty columns must stay separate");
            } else {
                assertEquals(1, hits.size());
                assertTrue(hits.get(0).supportedLengthMetres() > 60);
                scene.road(1, -48, 0, 48, 0);
                assertTrue(portions(scene.scan(new ReviewScanOptions(10, 10, options.traceSensitivity()))).isEmpty());
            }
        }
    }

    @Test void shortRunsOfCornerTouchingPixelsDoNotEstablishAWeakLine() {
        Scene scene = indexedTrace("gray", 0, false);
        var tile = scene.tiles.get(new ManagedTileAddress("all", "gray", scene.zoom, scene.tileX, scene.tileY));
        // Ten dim points touching at their corners without a longer continuation.
        for (int i = 0; i < 10; i++) tile.getRaster().setSample(3 + i, 3 + i, 0, 36);
        assertTrue(portions(scene.scan(CASE_OPTIONS)).isEmpty());
    }

    @Test void continuousCircuitsStayClosedAcrossPixelPhasesAndTileCorners() {
        for (double width : new double[]{1, 2, 3}) {
            for (double phase : new double[]{0, .25, .5}) {
                var scene = circuit(width, phase, false);
                for (var sensitivity : ReviewScanOptions.TraceSensitivity.values()) {
                    var parts = portions(scene.scan(new ReviewScanOptions(25, 7, sensitivity)));
                    String context = "width " + width + " phase " + phase + " " + sensitivity;
                    assertEquals(1, parts.size(), context);
                    var points = parts.get(0).points();
                    assertEquals(points.get(0), points.get(points.size() - 1), context);
                    assertEquals(2 * Math.PI * 40, parts.get(0).supportedLengthMetres(), 10, context);
                }
            }
        }
    }

    @Test void shortFragmentsAlongOneMappedHighwayDoNotBecomeAMissingWay() {
        var scene = new Scene(55, .5, 15);
        // Two isolated hot spots interrupt centre extraction. The remaining
        // one-, two- and one-edge fragments all sit on the same road.
        scene.paint(-5 * scene.pitch, -.1, 5 * scene.pitch, .1, (x, y) -> {
            long column = Math.round(Math.abs(x) / scene.pitch);
            return column == 2 || column == 5 ? 1 : .4;
        });
        scene.road(1, -25, 0, 25, 0);
        var observed = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var result = scene.scan(new ReviewScanOptions(5, 7), new HighwayGapDetector(), observed::add);
        assertTrue(observed.stream().filter(ReviewScanEvidence.RidgeEdge::direct)
                .mapToDouble(ReviewScanEvidence.RidgeEdge::edgeSupportedMetres).sum() >= 5, observed::toString);
        assertTrue(result.areas().isEmpty(), observed::toString);
    }

    @Test void aMappedRidgeWithAMissingCentreIsStillExplainedByTheRoad() {
        var scene = new Scene(55, .5, 15);
        scene.paint(-4 * scene.pitch, -.1, 4 * scene.pitch, .1, (x, y) -> {
            long column = Math.round(Math.abs(x) / scene.pitch);
            return column == 0 || column == 4 ? 1 : .4;
        });
        var options = new ReviewScanOptions(5, 7);
        assertPortion(scene.scan(options), Reason.MISSING_WAY, 5, 6);
        scene.road(1, -25, 0, 25, 0);
        assertTrue(portions(scene.scan(options)).isEmpty(), "one highway covers both sides and the join");
    }

    @Test void reconnectingAContinuousRidgeDoesNotCreditSkippedCellsAsMeasuredLength() {
        var scene = circuit(1, .25, false);
        var recorded = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var parts = portions(scene.scan(new ReviewScanOptions(25, 7), new HighwayGapDetector(), recorded::add));
        assertEquals(1, parts.size());
        var bridges = recorded.stream().filter(e -> !e.direct()).toList();
        assertFalse(bridges.isEmpty());
        assertTrue(bridges.stream().allMatch(e -> e.edgeSupportedMetres() == 0));
        double measured = recorded.stream().filter(ReviewScanEvidence.RidgeEdge::direct)
                .mapToDouble(ReviewScanEvidence.RidgeEdge::edgeSupportedMetres).sum();
        assertEquals(measured, parts.get(0).supportedLengthMetres(), 1e-6);
        assertTrue(portions(scene.scan(new ReviewScanOptions(measured + .1, 7))).isEmpty());
    }

    @Test void adjacentParallelCircuitsRemainTwoIndependentTraces() {
        var scene = new Scene(50, .5, 15);
        scene.paint(-46, -46, 46, 46, (x, y) -> {
            double radius = Math.hypot(x, y);
            double distance = Math.min(Math.abs(radius - 34), Math.abs(radius - 40));
            return Math.exp(-.5 * distance * distance);
        });
        var parts = portions(scene.scan(new ReviewScanOptions(25, 7)));
        boolean inner = false, outer = false;
        for (var part : parts) {
            var radii = part.points().stream().mapToDouble(p -> Math.hypot(
                    (p.lon() - scene.lon(scene.originX)) * scene.grid / 360,
                    imageY(scene.grid, p.lat()) - scene.originY) * scene.pitch).summaryStatistics();
            assertTrue(radii.getMax() - radii.getMin() < 2, radii::toString);
            if (radii.getAverage() < 37) inner = true;
            else outer = true;
        }
        assertTrue(inner && outer);
    }

    @Test void aShortMappedArcIsRecognisedEvenWhenTheWalkStartsInItsMiddle() {
        var scene = circuit(2, 0, false);
        var options = new ReviewScanOptions(25, 7);
        var ring = portions(scene.scan(options)).get(0);
        var loop = ring.points();
        int n = loop.size() - 1;
        // Each half of this 9 m road is below the 6 m comparison threshold.
        for (int centre : new int[]{n / 2, 0}) {
            scene.roads.clear();
            for (int j = 0; j < 6; j++) {
                int i = Math.floorMod(centre - 3 + j, n);
                var a = loop.get(i);
                var b = loop.get(i + 1);
                scene.roads.add(new HighwaySegment(1, j, a.lon(), a.lat(), b.lon(), b.lat()));
            }
            var parts = portions(scene.scan(options));
            assertEquals(1, parts.size());
            assertEquals(ring.supportedLengthMetres() - 9, parts.get(0).supportedLengthMetres(),
                    2, "mapped arc centred on occurrence " + centre);
        }
    }

    @Test void minimumLengthAppliesToTheWholeUnmappedArcAcrossTheStartOfACircuit() {
        var scene = circuit(2, 0, false);
        var options = new ReviewScanOptions(25, 7);
        var loop = portions(scene.scan(options)).get(0).points();
        assertEquals(loop.get(0), loop.get(loop.size() - 1));
        // Leave about 36 m centred on the arbitrary start of the walk. Neither half qualifies alone.
        int n = loop.size() - 1;
        int skip = (int) Math.round(n * 18 / (2 * Math.PI * 40));
        for (int i = skip; i < n - skip; i++) {
            var a = loop.get(i);
            var b = loop.get(i + 1);
            scene.roads.add(new HighwaySegment(1, i, a.lon(), a.lat(), b.lon(), b.lat()));
        }
        assertPortion(scene.scan(options), Reason.MISSING_WAY, 25, 46);
        scene.roads.clear();
        for (int i = 0; i < n; i++) {
            var a = loop.get(i);
            var b = loop.get(i + 1);
            scene.roads.add(new HighwaySegment(1, i, a.lon(), a.lat(), b.lon(), b.lat()));
        }
        assertTrue(portions(scene.scan(options)).isEmpty());
    }

    @Test void missingPixelsInACircuitRemainAnOpenBreak() {
        var scene = circuit(2, .25, true);
        for (var sensitivity : ReviewScanOptions.TraceSensitivity.values()) {
            var parts = portions(scene.scan(new ReviewScanOptions(25, 7, sensitivity)));
            assertEquals(1, parts.size());
            for (var part : parts) {
                var points = part.points();
                assertFalse(points.get(0).equals(points.get(points.size() - 1)));
                for (int i = 1; i < points.size(); i++) {
                    var a = points.get(i - 1);
                    var b = points.get(i);
                    assertFalse(a.lon() > 0 && b.lon() > 0
                            && (a.lat() - scene.lat(scene.originY)) * (b.lat() - scene.lat(scene.originY)) <= 0);
                }
            }
        }
    }

    private static Scene circuit(double width, double phase, boolean gap) {
        Scene scene = indexedTrace("hot", 0, false);
        for (var entry : scene.tiles.entrySet()) {
            int left = (entry.getKey().x() - scene.tileX) * Scene.TILE;
            int top = (entry.getKey().y() - scene.tileY) * Scene.TILE;
            var raster = entry.getValue().getRaster();
            for (int y = Math.max(top, -42); y <= Math.min(top + Scene.TILE - 1, 42); y++) {
                for (int x = Math.max(left, -42); x <= Math.min(left + Scene.TILE - 1, 42); x++) {
                    if (gap && x > 0 && y == 0) continue;
                    double offset = (Math.hypot(x - phase, y - phase) * scene.pitch - 40) / width;
                    raster.setSample(x - left, y - top, 0, (int) Math.round(255 * Math.exp(-.5 * offset * offset)));
                }
            }
        }
        return scene;
    }

    @Test void indexedCalibrationIsRestrictedToTheExpectedSourceAndPalette() {
        BufferedImage hot = indexedTrace("hot", 255, false).tiles.values().iterator().next();
        var standard = ReviewScanOptions.TraceSensitivity.STANDARD;
        assertNull(ReviewPalette.levels(Scene.source(15), hot, standard));
        var strava = new ReviewScanInput.FeatureScope("strava", "global-heatmap", "all");
        var generation = new ManagedTileGeneration(1);
        assertNull(ReviewPalette.levels(new ScanSource(strava, generation, "blue", 15), hot, standard));
        var source = new ScanSource(strava, generation, "hot", 15);
        byte[] levels = ReviewPalette.levels(source, hot, standard);
        assertNotNull(levels);
        assertEquals(0, levels[0]);
        assertEquals(255, Byte.toUnsignedInt(levels[255]));
        for (int i = 1; i < levels.length; i++) {
            assertTrue(Byte.toUnsignedInt(levels[i]) >= Byte.toUnsignedInt(levels[i - 1]));
        }
    }

    @Test void unknownIndexedImageStillUsesTheRenderedColour() {
        // A white line can be stored at a low index in an arbitrary PNG.
        assertEquals(1, portions(indexedTrace("hot", 22, true).scan(CASE_OPTIONS)).size());
    }

    // Generated PNG-style ramps and a single strand crossing a tile boundary at native z15.
    private static Scene indexedTrace(String colour, int level, boolean reordered) {
        Scene scene = new Scene(50, .5, 15);
        scene.nativeColour = colour;
        int offset = colour.equals("bluered") ? 25 : 0;
        int[] anchors = switch (colour) {
            case "hot" -> new int[] {0x310026, 0xffffff};
            case "blue" -> new int[] {0x10004b, 0xffffff};
            case "gray" -> new int[] {0xc7d5a4, 0x4b699d};
            case "purple" -> new int[] {0x1e006f, 0xf7f4ff};
            case "bluered" -> new int[] {0xcbeff9, 0xff0f1d};
            default -> throw new IllegalArgumentException(colour);
        };
        int[] ramp = new int[256];
        int last = 255 - offset;
        double crop = offset == 0 ? 0 : .6;
        for (int i = 0; i <= last; i++) {
            int alpha = (int) Math.round(255 * Math.pow(Math.max(0, i - crop) / (last - crop), .2));
            ramp[i] = alpha << 24;
            for (int shift : new int[] {0, 8, 16}) {
                int lo = (anchors[0] >> shift) & 255, hi = (anchors[1] >> shift) & 255;
                ramp[i] |= (lo + (hi - lo) * i / last) << shift;
            }
        }
        if (reordered) ramp[22] = 0xffffffff;
        var model = new IndexColorModel(8, 256, ramp, 0, true, 0, java.awt.image.DataBuffer.TYPE_BYTE);
        scene.tiles.clear();
        for (int y = scene.tileY - 1; y <= scene.tileY; y++) {
            for (int x = scene.tileX - 1; x <= scene.tileX; x++) {
                var tile = new BufferedImage(Scene.TILE, Scene.TILE, BufferedImage.TYPE_BYTE_INDEXED, model);
                if (y == scene.tileY) {
                    for (int i = 0; i < 24; i++) {
                        tile.getRaster().setSample(x == scene.tileX ? i : Scene.TILE - 1 - i, 0, 0,
                                Math.max(0, level - offset));
                    }
                }
                scene.tiles.put(new ManagedTileAddress("all", colour, scene.zoom, x, y), tile);
            }
        }
        return scene;
    }

    @Test void continuousDimStraightAndBendAreReportableAtTwoNativePitches() {
        for (int zoom : new int[] {15, 16}) {
            for (double bend : new double[] {0, 3}) {
                Scene scene = new Scene(50, .5, zoom);
                dimTrace(scene, -31, 31, 0, bend);
                double longest = requireSupportedRidge(scene, Reason.MISSING_WAY,
                        y -> bend * Math.sin(y / 16), bend == 0 ? 50 : 5, "continuous");
                assertTrue(longest >= (bend == 0 ? 50 : 5),
                        () -> "longest direct run " + longest + " at zoom " + zoom);
            }
        }
    }

    @Test void faintBendWithOneWeakShoulderHasContinuousDirectSupport() {
        for (int zoom : new int[] {15, 16}) {
            Scene scene = new Scene(50, .5, zoom);
            asymmetricFaintRidge(scene, -31, 31);
            assertTrue(portions(scene.scan(new ReviewScanOptions(25, 7))).isEmpty());
            assertTrue(requireSupportedRidge(scene, Reason.MISSING_WAY, x -> 3 * Math.sin(x / 16),
                    25, "continuous dim bend with one low-contrast shoulder") >= 25);
        }
    }

    @Test void faintContinuityCannotJoinAcrossBlankOrUnassessedGround() {
        for (boolean unknown : new boolean[] {false, true}) {
            Scene scene = new Scene(50, .5, 15);
            if (unknown) {
                asymmetricFaintRidge(scene, -31, 31);
                scene.hole = scene.box(-4, -10, 4, 10);
            } else {
                asymmetricFaintRidge(scene, -31, -4);
                asymmetricFaintRidge(scene, 4, 31);
            }
            var result = portions(scene.scan(CASE_OPTIONS));
            double middle = scene.lon(scene.originX);
            assertTrue(result.stream().anyMatch(p -> p.points().stream().allMatch(q -> q.lon() < middle)));
            assertTrue(result.stream().anyMatch(p -> p.points().stream().allMatch(q -> q.lon() > middle)));
            for (var portion : result) {
                boolean left = portion.points().get(0).lon() < middle;
                assertTrue(portion.points().stream().allMatch(point -> (point.lon() < middle) == left));
            }
        }
    }

    private static void asymmetricFaintRidge(Scene scene, double start, double end) {
        scene.paint(start, -16, end, 16, (x, y) -> {
            double offset = y - 3 * Math.sin(x / 16);
            double shoulder = offset < 0 ? 0 : .10;
            double profile = Math.max(0, Math.min(1, (1.4 - Math.abs(offset) / scene.pitch) / .95));
            return shoulder + (.22 - shoulder) * profile;
        });
    }

    @Test void shortWeakMarksDoNotBecomeAReportedLine() {
        Scene scene = new Scene(50, .5, 15);
        for (int x = -26; x <= 20; x += 15) {
            asymmetricFaintRidge(scene, x, x + 7);
        }
        assertTrue(portions(scene.scan(CASE_OPTIONS)).isEmpty());
    }

    @Test void asymmetricDimMappedRidgeDistinguishesASeparateParallelPath() {
        Scene scene = new Scene(50, .5, 16);
        scene.road(17, -45, 0, 45, 0);
        scene.paint(-38, -12, 38, 6, (x, y) -> {
            double shoulder = y < 0 ? .10 : 0;
            double profile = Math.max(0, Math.min(1, (1.4 - Math.abs(y) / scene.pitch) / .95));
            return shoulder + (.22 - shoulder) * profile;
        });
        assertTrue(portions(scene.scan(CASE_OPTIONS)).isEmpty(), "mapped line");
        double other = scene.pitch * Math.rint(12 / scene.pitch);
        dimTrace(scene, -31, 31, other, 0);
        assertTrue(requireSupportedRidge(scene, Reason.MISSING_WAY, x -> other, 25,
                "separate parallel path with a valley towards the mapped line") >= 25);
    }

    @Test void unresolvedNotchBesideWeakMappedRidgeCannotProveASecondPath() {
        Scene scene = new Scene(50, .5, 16);
        scene.road(17, -45, 0, 45, 0);
        // The dark row between the two peaks is narrower than one native pixel
        // at the valley threshold. Repeating it along the road adds no lateral resolution.
        double[] rows = {.17, .17, .17, .17, .17, .17, .17, .16, .30, .15, .15, .15,
                .19, .21, .03, .21, .17, .17, .17, .15, .28, .11, .02, .02, .02};
        scene.paint(-34, -9 * scene.pitch, 34, 17 * scene.pitch, (x, y) -> {
            int row = 8 + (int) Math.round(y / scene.pitch);
            return row >= 0 && row < rows.length ? rows[row] : 0;
        });
        var reported = portions(scene.scan(new ReviewScanOptions(25, 7,
                ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS)));
        assertTrue(reported.stream().anyMatch(p -> p.reason() == Reason.SUSPICIOUS_DEVIATION));
        assertTrue(reported.stream().noneMatch(p -> p.reason() == Reason.MISSING_WAY));
    }

    @Test void scatteredMarksFlatGlowAndBroadShoulderRemainQuietAtTwoNativePitches() {
        for (int zoom : new int[] {15, 16}) {
            Scene flecks = new Scene(50, .5, zoom);
            for (int i = -20; i < 20; i += 5) {
                dimTrace(flecks, i, i + 1.25, 4 * (i % 3), 0);
            }
            assertTrue(portions(flecks.scan(CASE_OPTIONS)).isEmpty(), "flecks at zoom " + zoom);

            Scene felt = new Scene(50, .5, zoom);
            felt.paint(-30, -30, 30, 30, (x, y) -> DIM);
            assertTrue(portions(felt.scan(CASE_OPTIONS)).isEmpty(), "flat glow at zoom " + zoom);

            Scene shoulder = new Scene(50, .5, zoom);
            shoulder.road(22, -50, 0, 50, 0);
            shoulder.broadRidge(-39, 39, 5, 22);
            shoulder.paint(-34, 8, 34, 20, (x, y) -> DIM * Math.max(0, 1 - Math.abs(y - 14) / 5));
            assertTrue(portions(shoulder.scan(CASE_OPTIONS)).isEmpty(), "shoulder at zoom " + zoom);
        }
    }

    @Test void interruptedDimRidgeDoesNotReportOrCountBlankAndUnknownGap() {
        for (int zoom : new int[] {15, 16}) {
            for (boolean hole : new boolean[] {false,true}) {
                Scene scene = new Scene(50, .5, zoom);
                if (hole) {
                    scene.hole = scene.box(-5, -12, 5, 12);
                    dimTrace(scene,-31, 31, 0, 0);
                } else {
                    dimTrace(scene,-31,-11,0,0);
                    dimTrace(scene,11,31,0,0);
                }
                var observed = new ArrayList<ReviewScanEvidence.RidgeEdge>();
                var result = scene.scan(CASE_OPTIONS, new HighwayGapDetector(), observed::add);
                var reported = portions(result);
                assertEquals(2, reported.size());
                assertEquals(!hole, scene.contains(result, Coverage.ASSESSED, 0, 0));
                for (var portion : reported) {
                    double first = portion.points().get(0).lon();
                    assertTrue(portion.points().stream().allMatch(q -> (q.lon() < scene.lon(scene.originX))
                            == (first < scene.lon(scene.originX))));
                    assertTrue(portion.supportedLengthMetres() < (hole ? 28 : 23));
                }
                assertTrue(observed.stream().filter(ReviewScanEvidence.RidgeEdge::direct).noneMatch(edge ->
                        Math.abs((edge.from().lon()+edge.to().lon())/2 - scene.lon(scene.originX))
                                < scene.lon(scene.originX+4/scene.pitch) - scene.lon(scene.originX)));
            }
        }
    }

    @Test void separateWeakLineAndUnaccompaniedDeviationKeepTheirLabels() {
        for (int zoom : new int[] {15, 16}) {
            Scene second = new Scene(50, .5, zoom);
            second.road(17, -45, 0, 45, 0);
            second.ridge(-46, 0, 46, 0, .85, 2.5);
            dimTrace(second, -31, 31, second.pitch * Math.rint(12 / second.pitch), 0);
            double ridgeY = second.pitch * Math.rint(12 / second.pitch);
            assertTrue(requireSupportedRidge(second, Reason.MISSING_WAY, x -> ridgeY, 20, "separate") >= 20);

            Scene displaced = new Scene(50, .5, zoom);
            displaced.road(17, -45, 0, 45, 0);
            final double measuredY = displaced.pitch * Math.rint(12 / displaced.pitch);
            dimTrace(displaced, -31, 31, measuredY, 0);
            assertTrue(requireSupportedRidge(displaced, Reason.SUSPICIOUS_DEVIATION, x -> measuredY, 20, "deviation")
                    >= 20);

            Scene mapped = new Scene(50, .5, zoom);
            mapped.road(17, -45, 0, 45, 0);
            dimTrace(mapped, -31, 31, 0, 0);
            assertTrue(portions(mapped.scan(CASE_OPTIONS)).isEmpty(), "mapped dim line at zoom " + zoom);
        }
    }

    @Test void separateWeakLineBesideDimMappedRidgeWithValleyShouldStillBeMissing() {
        for (int zoom : new int[] {15, 16}) {
            Scene scene = new Scene(50, .5, zoom);
            scene.road(17, -45, 0, 45, 0);
            dimTrace(scene, -38, 38, 0, 0);
            double ridgeY = scene.pitch * Math.rint(12 / scene.pitch);
            dimTrace(scene, -31, 31, ridgeY, 0);
            var outcome = scene.scan(CASE_OPTIONS);
            var labels = portions(outcome).stream().map(SupportedPortion::reason).toList();
            assertEquals(List.of(Reason.MISSING_WAY), labels, "Two dim lines with a valley at zoom " + zoom);
        }
    }

    @Test void weakBroadOnRoadShoulderDoesNotExplainDimSeparateRidgeWithoutValleyEvidence() {
        for (int zoom : new int[] {15, 16}) {
            Scene scene = new Scene(50, .5, zoom);
            scene.road(17, -45, 0, 45, 0);
            scene.paint(-37, -8, 37, 8, (x, y) ->
                    DIM * Math.max(0, Math.min(1, (7 - Math.abs(y)) / 5)));
            double ridgeY = scene.pitch * Math.rint(12 / scene.pitch);
            dimTrace(scene, -31, 31, ridgeY, 0);
            assertTrue(requireSupportedRidge(scene, Reason.SUSPICIOUS_DEVIATION,
                    x -> ridgeY, 20, "dim shoulder plus distinct ridge") >= 20);
        }
    }

    @Test void strongReferenceStillReportsAtTwoPitches() {
        for (int zoom : new int[] {15, 16}) {
            Scene scene = new Scene(50, .5, zoom);
            scene.ridge(-31,0,31,0,.92,2.4);
            assertTrue(requireSupportedRidge(scene, Reason.MISSING_WAY, x -> 0, 50, "strong") >= 50);
        }
    }

    private static double imageY(double size, double latitude) {
        double sin = Math.sin(Math.toRadians(latitude));
        return (.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI)) * size;
    }

    private static void dimTrace(Scene scene, double start, double end, double yOffset, double bend) {
        double support = 2 * scene.pitch;
        scene.paint(start, yOffset - Math.abs(bend) - support, end, yOffset + Math.abs(bend) + support, (x, y) -> {
            double centre = yOffset + bend * Math.sin(x / 16);
            return DIM * Math.max(0, Math.min(1, (1.4 - Math.abs(y-centre)/scene.pitch) / .95));
        });
    }

    private static double requireSupportedRidge(Scene scene, Reason reason, java.util.function.DoubleUnaryOperator reference,
            double required, String name) {
        var observed = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var result = scene.scan(CASE_OPTIONS, new HighwayGapDetector(), observed::add);
        var reported = portions(result);
        assertFalse(reported.isEmpty(), "expected " + name + " at pitch " + scene.pitch);
        var wanted = reported.stream().filter(p -> p.reason() == reason).toList();
        assertEquals(reported.size(), wanted.size(), name + " at pitch " + scene.pitch);
        assertTrue(wanted.stream().anyMatch(p -> p.supportedLengthMetres() >= required), name);
        double run = 0, longest = 0;
        ReviewArea.GeographicPoint previousEnd = null;
        for (var edge : observed) {
            double y = (scene.originY - imageY(scene.grid,(edge.from().lat()+edge.to().lat())/2)) * scene.pitch;
            double x = ((edge.from().lon()+edge.to().lon())/2 - scene.lon(scene.originX))
                    * scene.grid / 360 * scene.pitch;
            boolean usable = edge.direct() && Math.abs(y - reference.applyAsDouble(x)) <= 2.0
                    && edge.decision().equals(reason == Reason.MISSING_WAY ? "MISSING" : "DEVIATION");
            if (!usable || !edge.from().equals(previousEnd)) run = 0;
            if (usable) {
                run += edge.edgeSupportedMetres();
                longest = Math.max(longest, run);
            }
            previousEnd = usable ? edge.to() : null;
        }
        return longest;
    }

    private static final ReviewScanOptions STANDARD = new ReviewScanOptions(20, 6);
    private static final ReviewScanOptions SIDE_BAND_OPTIONS = new ReviewScanOptions(20, 7);

    @Test void recordingCapturesRejectedAndAcceptedEdgesWithActualRoadWitnesses() {
        Scene scene = new Scene(0, 0);
        scene.ridge(-27, 21, 27, 21, .95, 1.1);
        scene.road(413, -30, 23, 30, 23);
        scene.ridge(-6, 0, 6, 0, .95, 1.1);
        scene.ridge(-27, -21, 27, -21, .95, 1.1);
        var edges = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var result = scene.scan(STANDARD, new HighwayGapDetector(), edges::add);
        assertPortion(result, Reason.MISSING_WAY, 45, 59);
        assertTrue(edges.stream().anyMatch(edge -> edge.direct() && "MATCHED".equals(edge.decision())
                && edge.road() != null && edge.road().wayId() == 413
                && edge.road().distanceMetres() > 0 && edge.road().distanceMetres() < 4));
        assertTrue(edges.stream().anyMatch(edge -> "MISSING".equals(edge.decision()) && edge.road() == null));
        assertTrue(edges.stream().anyMatch(edge -> "SHORT".equals(edge.decision()) && edge.supportedMetres() < 20));
    }

    @Test void locationInspectionDistinguishesMappedShortMissingAndUnassessed() {
        Scene scene = new Scene(0, 0);
        scene.ridge(-27, 21, 27, 21, .95, 1.1);
        scene.road(1, -30, 23, 30, 23);
        scene.ridge(-6, 0, 6, 0, .95, 1.1);
        scene.ridge(-27, -21, 27, -21, .95, 1.1);
        var result = scene.scan();
        int reads = scene.readCalls;
        var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
        var mapped = registration.toMap(result);
        double lon = scene.lon(scene.originX);
        java.util.function.DoubleFunction<String> at = y ->
                mapped.explain(lon, scene.lat(scene.originY - y / scene.pitch), STANDARD);
        assertTrue(at.apply(21).contains("follows a mapped highway"), at.apply(21));
        assertTrue(at.apply(0).contains("Reporting requires 20.0 m"), at.apply(0));
        assertTrue(at.apply(-21).startsWith("Missing way."), at.apply(-21));
        assertTrue(at.apply(-42).contains("No linked heatmap line"), at.apply(-42));
        assertTrue(at.apply(200).contains("outside the assessed"), at.apply(200));
        assertEquals(reads, scene.readCalls);
    }

    @Test void oneSceneSeparatesExplainedDeviationMissingAndWaiting() {
        Scene one = displaced(30, 9);
        assertPortion(one.scan(), Reason.SUSPICIOUS_DEVIATION, 24, 35);
        assertTrue(one.scan(new ReviewScanOptions(35, 6)).areas().isEmpty());
        assertTrue(one.scan(new ReviewScanOptions(20, 10)).areas().isEmpty());
        assertTrue(displaced(30, 4).scan().areas().isEmpty());
        assertTrue(displaced(16, 9).scan().areas().isEmpty());

        Scene both = displaced(30, 9);
        both.ridge(-16, -3, 16, -3, .52, 1.1);
        assertPortion(both.scan(), Reason.MISSING_WAY, 24, 35);
        both.road(2, -20, 6, 20, 6);
        assertTrue(both.scan().areas().isEmpty());

        Scene shoulder = displaced(30, 9);
        shoulder.ridge(-16, -3, 16, -3, .33, 11);
        assertPortion(shoulder.scan(), Reason.SUSPICIOUS_DEVIATION, 24, 35);

        Scene missing = displaced(30, -9);
        missing.unknown = missing.tiles.keySet().stream().filter(tile -> tile.y() == missing.tileY - 1).toList();
        var waiting = missing.scan();
        assertTrue(waiting.areas().isEmpty());
        assertTrue(missing.contains(waiting, Coverage.UNKNOWN_IMAGERY, 1, -6));
        assertFalse(missing.contains(waiting, Coverage.ASSESSED, 1, -6));
        assertTrue(missing.contains(waiting, Coverage.ASSESSED, 1, -43));

        Scene half = displaced(64, 9);
        half.ridge(-31, -3, 0, -3, .55, 1.1);
        var areas = half.scan();
        var portions = portions(areas);
        assertEquals(List.of(Reason.MISSING_WAY, Reason.SUSPICIOUS_DEVIATION),
                portions.stream().map(SupportedPortion::reason).sorted().toList());
        assertTrue(portions.stream().allMatch(p -> p.supportedLengthMetres() > 24 && p.supportedLengthMetres() < 37),
                portions.toString());
        assertEquals(1, areas.areas().size());
    }

    @Test void isolatedOnRoadMarkDoesNotInterruptASustainedDeviation() {
        Scene scene = displaced(30, 9);
        assertPortion(scene.scan(), Reason.SUSPICIOUS_DEVIATION, 24, 35);

        scene.ridge(-1, -3, 1, -3, .90, 1.2);
        assertPortion(scene.scan(), Reason.SUSPICIOUS_DEVIATION, 24, 35);
    }

    @Test void aNativePixelStaircaseCanFollowADisplacedRoad() {
        var options = new ReviewScanOptions(10, 7, ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS);
        Scene scene = new Scene(50, .5, 15);
        scene.road(1, -32, 0, 32, 0);
        double low = 6 * scene.pitch, high = 7 * scene.pitch;
        scene.ridge(-22, low, -2, low, .95, 1.5);
        scene.ridge(-2, low, 0, high, .95, 1.5);
        scene.ridge(0, high, 22, high, .95, 1.5);
        var result = scene.scan(options);
        assertEquals(Optional.of(RidgeDecision.DEVIATION), scene.decision(result, -1, (low + high) / 2));
        assertPortion(result, Reason.SUSPICIOUS_DEVIATION, 42, 48);

        scene.ridge(-26, 0, 26, 0, .95, 2.5);
        assertPortion(scene.scan(options), Reason.MISSING_WAY, 42, 48);

        scene.road(2, -26, (low + high) / 2, 26, (low + high) / 2);
        assertTrue(portions(scene.scan(options)).isEmpty());
    }

    @Test void shortWeakSidebandNeedsAContinuousDominantRoadToBeShadowed() {
        for (double direction : new double[] {1, -1}) {
            Scene scene = shortSideband(7, .39);
            scene.broadRidge(-35, 35, 3.8, 11.6);
            assertEquals(Optional.of(RidgeDecision.MISSING), scene.decision(scene.scan(CASE_OPTIONS), 0, 12));
            scene.road(1, -40 * direction, 0, 40 * direction, 0);
            var recorded = new ArrayList<ReviewScanEvidence.RidgeEdge>();
            var result = scene.scan(CASE_OPTIONS, new HighwayGapDetector(), recorded::add);
            assertEquals(Optional.of(RidgeDecision.SHADOWED), scene.decision(result, 0, 12));
            assertTrue(portions(result).isEmpty());
            var shadows = recorded.stream().filter(edge -> edge.detail().rule() == ReviewArea.DecisionRule.SHORT_ROAD_SHADOW)
                    .toList();
            assertFalse(shadows.isEmpty());
            for (var edge : shadows) {
                assertEquals("SHADOWED", edge.decision());
                var detail = edge.detail();
                assertEquals(1, detail.explainingWay().orElseThrow());
                assertNotNull(detail.band());
                assertNotNull(detail.valley());
                assertTrue(detail.band().minimumCoreIntensity() > detail.band().maximumFlankIntensity());
                assertTrue(detail.valley().sampledLowSpanSourcePixels() < 1);
            }
        }
    }

    @Test void shortIndependentSidebandsRemainMissingBesideAMappedRoad() {
        for (Scene scene : List.of(shortSideband(6, .39), shortSideband(5, .92))) {
            scene.road(1, -40, 0, 40, 0);
            assertPortion(scene.scan(CASE_OPTIONS), Reason.MISSING_WAY, 5, 8);
            scene.broadRidge(-35, 35, 3.8, 7.8);
            assertPortion(scene.scan(CASE_OPTIONS), Reason.MISSING_WAY, 5, 8);
        }
    }

    @Test void shortStrongSidebandOrTruncatedRoadDoNotProveAShadow() {
        Scene strong = shortSideband(5, .92);
        strong.road(1, -40, 0, 40, 0);
        strong.broadRidge(-35, 35, 3.8, 11.6);
        assertPortion(strong.scan(CASE_OPTIONS), Reason.MISSING_WAY, 5, 8);

        Scene stub = shortSideband(7, .39);
        stub.road(1, -2.7, 0, 2.7, 0);
        stub.broadRidge(-35, 35, 3.8, 11.6);
        assertPortion(stub.scan(CASE_OPTIONS), Reason.MISSING_WAY, 5, 8);
    }

    private static Scene shortSideband(double length, double strength) {
        Scene scene = new Scene(50, .35, 15);
        scene.ridge(-length / 2, 12, length / 2, 12, strength, 2.4);
        return scene;
    }

    @Test void dominantBroadMappedTraceDoesNotFlagAnAttachedWeakSideband() {
        for (double phase : new double[] {0, .35, .65}) {
            Scene scene = nativeSideband(phase, .39);
            scene.broadRidge(-35, 35, 3.8, 11.6);
            var result = scene.scan(SIDE_BAND_OPTIONS);
            assertTrue(portions(result).isEmpty(), () -> "Phase " + phase + ": "
                    + portions(result).stream().map(SupportedPortion::reason).toList());
            assertTrue(scene.contains(result, Coverage.ASSESSED, 0, 12));
            // The narrow sideband is resolved at this phase. At other phases the
            // native samples may have too little lateral contrast to form a ridge.
            if (phase == .35) assertEquals(Optional.of(RidgeDecision.SHADOWED), scene.decision(result, 0, 12));
        }
    }

    @Test void nearFlatAlignedCoreTakesPrecedenceOverAnIsolatedLateralPeakTest() {
        Scene scene = nativeSideband(.35, .39);
        scene.paint(-35, -11.8, 35, 11.8, (x, y) -> {
            double distance = Math.abs(y);
            if (distance <= 3.5) return 1 - .02 * distance;
            if (distance <= 5.3) return .93 - .2 * (distance - 3.5);
            return .57 * Math.max(0, (11.8 - distance) / 6.5);
        });
        var result = scene.scan(SIDE_BAND_OPTIONS);
        assertTrue(portions(result).isEmpty(), portions(result).toString());
        assertEquals(Optional.of(RidgeDecision.SHADOWED), scene.decision(result, 0, 12));
        var recorded = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        scene.scan(SIDE_BAND_OPTIONS, new HighwayGapDetector(), recorded::add);
        var proof = recorded.stream().filter(edge -> edge.decision().equals("SHADOWED"))
                .map(ReviewScanEvidence.RidgeEdge::detail).filter(detail -> detail.band() != null).findFirst().orElseThrow();
        assertTrue(proof.band().minimumCoreIntensity() > proof.band().maximumFlankIntensity());
        assertTrue(proof.valley().sampledLowSpanSourcePixels() < 1);
    }

    @Test void weakSecondaryTraceWithAClearValleyIsStillMissingBesideABroadMappedTrace() {
        for (double phase : new double[] {0, .35, .65}) {
            Scene scene = nativeSideband(phase, .39);
            scene.broadRidge(-35, 35, 3.8, 7.8);
            assertPortion(scene.scan(SIDE_BAND_OPTIONS), Reason.MISSING_WAY, 36, 58);
        }
    }

    @Test void strongSecondaryTraceWithAClearValleyIsMissingBesideABroadMappedTrace() {
        for (double phase : new double[] {0, .35, .65}) {
            Scene scene = nativeSideband(phase, .92);
            scene.broadRidge(-35, 35, 3.8, 7.8);
            assertPortion(scene.scan(SIDE_BAND_OPTIONS), Reason.MISSING_WAY, 36, 58);
        }
    }

    @Test void aComparableSideBandRemainsAReviewFindingWithoutEvidenceOfAWeakShoulder() {
        Scene scene = nativeSideband(.35, .92);
        scene.broadRidge(-35, 35, 3.8, 11.6);
        var result = scene.scan(SIDE_BAND_OPTIONS);
        assertFalse(portions(result).isEmpty());
        assertFalse(scene.decision(result, 0, 12).filter(RidgeDecision.SHADOWED::equals).isPresent());
    }

    @Test void aDeepValleyFartherFromTheSidebandStillSeparatesTheTwoTraces() {
        Scene scene = nativeSideband(.35, .39);
        scene.broadRidge(-35, 35, 3.8, 4.2);
        scene.paint(-27, 7.4, 27, 12, (x, y) -> y >= 7.4 && y <= 12 ? .21 : 0);
        assertPortion(scene.scan(SIDE_BAND_OPTIONS), Reason.MISSING_WAY, 36, 58);
    }

    @Test void sameWeakTraceWithoutTheBroadMappedTraceIsStillADeviation() {
        for (double phase : new double[] {0, .35, .65}) {
            assertPortion(nativeSideband(phase, .39).scan(SIDE_BAND_OPTIONS), Reason.SUSPICIOUS_DEVIATION, 36, 58);
        }
    }

    @Test void aBrightCrossingDoesNotExplainTheWeakDisplacedLine() {
        Scene scene = nativeSideband(.35, .39);
        scene.paint(-8, -18, 8, 7, (x, y) -> y >= -18 && y <= 7
                ? Math.max(0, Math.min(1, (8 - Math.abs(x)) / 4))
                : 0);
        assertPortion(scene.scan(SIDE_BAND_OPTIONS), Reason.SUSPICIOUS_DEVIATION, 36, 58);
    }

    @Test void uniformOnRoadGlowDoesNotExplainTheWeakDisplacedLine() {
        Scene scene = nativeSideband(.35, .39);
        scene.flatBand(-70, 70, -67, 8.5);
        assertPortion(scene.scan(SIDE_BAND_OPTIONS), Reason.SUSPICIOUS_DEVIATION, 36, 58);
    }

    @Test void unknownCoverageBetweenTheBroadCoreAndSideBandCannotSupportAClassification() {
        Scene scene = nativeSideband(.35, .39);
        scene.broadRidge(-35, 35, 3.8, 11.6);
        scene.hole = scene.box(-27, 3, 27, 3.8);
        var result = scene.scan(SIDE_BAND_OPTIONS);
        assertTrue(portions(result).isEmpty(), portions(result).toString());
        assertTrue(scene.contains(result, Coverage.UNKNOWN_IMAGERY, 0, 12));
        assertFalse(scene.contains(result, Coverage.ASSESSED, 0, 12));
        assertTrue(scene.decision(result, 0, 12).isEmpty());
    }

    @Test void alternatingOnRoadCentresDoNotFormAnIndependentLine() {
        Scene alternating = displaced(30, 9);
        for (int x = -16; x < 16; x += 2) {
            double y = ((x + 16) / 2) % 2 == 0 ? -5 : -1;
            alternating.ridge(x, y, x + 2, y, .90, 1.1);
        }
        assertPortion(alternating.scan(), Reason.SUSPICIOUS_DEVIATION, 24, 35);

        Scene shifted = displaced(30, 9);
        shifted.ridge(-16, -4.5, 16, -4.5, .52, 1.1);
        assertPortion(shifted.scan(), Reason.MISSING_WAY, 24, 35);
    }

    @Test void shortPixelStaircaseNeedsACompleteAlignedRoadWitness() {
        for (double direction : new double[] {1, -1}) {
            var options = new ReviewScanOptions(5, 7);
            Scene scene = new Scene(50, 0, 15);
            // The first step is oblique at native pitch. The detector places
            // its first centre 2.24 m north of the origin and the rest near 0.
            scene.ridge(-3.5, 1.2, -2.2, 0, .95, 1.5);
            scene.ridge(-2.2, 0, 3.5, 0, .95, 1.5);
            assertPortion(scene.scan(options), Reason.MISSING_WAY, 6, 9);
            scene.road(1, 0, -15, 0, 15);
            assertPortion(scene.scan(options), Reason.MISSING_WAY, 6, 9);
            scene.roads.clear();
            scene.road(2, -2 * direction, 0, 2 * direction, 0);
            assertPortion(scene.scan(options), Reason.MISSING_WAY, 6, 9);
            scene.roads.clear();
            scene.road(3, -15 * direction, 0, 15 * direction, 0);
            assertPortion(scene.scan(options), Reason.MISSING_WAY, 6, 9);
            scene.roads.clear();
            // This road covers the entire short strand within two metres.
            scene.road(4, -15 * direction, .5, 15 * direction, .5);
            assertPortion(scene.scan(new ReviewScanOptions(5, 1)), Reason.MISSING_WAY, 6, 9);
            var observed = new ArrayList<ReviewScanEvidence.RidgeEdge>();
            var result = scene.scan(options, new HighwayGapDetector(), observed::add);
            assertTrue(portions(result).isEmpty());
            assertTrue(observed.stream().anyMatch(edge -> edge.decision().equals("MATCHED")));
            assertTrue(observed.stream().filter(edge -> edge.decision().equals("MATCHED"))
                    .allMatch(edge -> edge.direct() && edge.road() != null && edge.road().wayId() == 4));
        }
    }

    @Test void shortStaircaseFollowsSplitRoadInEitherDirection() {
        for (var options : List.of(CASE_OPTIONS, new ReviewScanOptions(5, 7))) {
            for (double sign : new double[] {1, -1}) {
                for (int split = 0; split < 4; split++) {
                    Scene scene = staircaseAtJoin(sign);
                    if (split == 0) scene.road(10, -15, .5, 15, .5);
                    else {
                        scene.road(10, -15, .5, .5, .5);
                        if (split == 3) scene.road(20, 15, .9, .5, .5);
                        else scene.road(split == 1 ? 10 : 20, .5, .5, 15, .5);
                    }
                    var seen = new ArrayList<ReviewScanEvidence.RidgeEdge>();
                    var result = scene.scan(options, new HighwayGapDetector(), seen::add);
                    assertTrue(portions(result).isEmpty(), seen::toString);
                    assertEquals(4, seen.size());
                    assertTrue(seen.stream().allMatch(e -> e.direct() && e.road() != null
                            && e.decision().equals("MATCHED")));
                    assertEquals(7.287449, seen.stream().mapToDouble(ReviewScanEvidence.RidgeEdge::edgeSupportedMetres)
                            .sum(), .00001);
                    assertEquals(split == 0 ? 1 : 2, seen.stream().map(e -> e.road().segmentIndex()).distinct().count());
                }
            }
        }
    }

    @Test void ambiguousJoinCannotRescueShortStaircase() {
        Scene gap = staircaseAtJoin(1);
        gap.road(10, -15, .5, .5, .5);
        gap.road(20, .54, .5, 15, .5);
        assertUnmatchedStaircase(gap, CASE_OPTIONS);
        Scene bend = staircaseAtJoin(1);
        bend.road(10, -15, .5, .5, .5);
        bend.road(20, .5, .5, .5, 15);
        assertUnmatchedStaircase(bend, CASE_OPTIONS);
        Scene branch = staircaseAtJoin(1);
        branch.road(10, -15, .5, .5, .5);
        branch.road(20, .5, .5, 15, .5);
        branch.road(30, .5, .5, .5, 5);
        assertUnmatchedStaircase(branch, CASE_OPTIONS);
    }

    @Test void branchDoesNotBreakUniqueThroughMatch() {
        for (double direction : new double[] {1, -1}) {
            for (int arms : new int[] {1, 2, 3}) {
                Scene scene = staircaseAtJoin(direction);
                double junction = direction * .5;
                scene.road(10, -15 * direction, .5, junction, .5, 1, -2);
                // Reverse the other road's source order. The shared node has a local ID.
                scene.road(20, 15 * direction, .5, junction, .5, 3, -2);
                if ((arms & 1) != 0) scene.road(30, junction, .5, junction, 15, -2, 4);
                if ((arms & 2) != 0) scene.road(40, junction, -15, junction, .5, 5, -2);
                assertMatchedShortTrace(scene, 7.287449);
            }
        }
    }

    @Test void shortTipLeavingTheConnectedJunctionRemainsMissing() {
        for (double direction : new double[] {1, -1}) {
            for (boolean fourArms : new boolean[] {false, true}) {
                Scene scene = staircaseAtJoin(direction);
                double junction = direction * .5;
                scene.road(10, -15 * direction, 0, junction, 0, 1, 2);
                scene.road(20, 15 * direction, 0, junction, 0, 3, 2);
                scene.road(30, junction, 0, junction, 15, 2, 4);
                if (fourArms) scene.road(40, junction, -15, junction, 0, 5, 2);
                assertUnmatchedStaircase(scene, CASE_OPTIONS);
            }
        }
    }

    @Test void coincidentDisconnectedEndpointDoesNotDefeatASplitRoad() {
        Scene scene = staircaseAtJoin(1);
        scene.road(10, -15, .5, .5, .5, 1, 2);
        scene.road(20, .5, .5, 15, .5, 2, 3);
        scene.road(30, .5, .5, .5, 15, 4, 5);
        assertMatchedShortTrace(scene, 7.287449);
    }

    @Test void separateNodesCannotAuthoriseAJunction() {
        for (double direction : new double[] {1, -1}) {
            Scene scene = staircaseAtJoin(direction);
            double junction = direction * .5;
            scene.road(10, -15 * direction, .5, junction, .5, 1, 2);
            scene.road(20, junction, .5, 15 * direction, .5, 3, 4);
            assertUnmatchedStaircase(scene, CASE_OPTIONS);

            Scene terminal = new Scene(50, .5);
            paintShortTrace(terminal, -3.2, 3.2);
            terminal.road(10, -18 * direction, .2, 2.55 * direction, .15, 1, 2);
            terminal.road(20, 20 * direction, 1.6, 2.55 * direction, .15, 3, 4);
            assertPortion(terminal.scan(CASE_OPTIONS), Reason.MISSING_WAY, 5, 7);
        }
    }

    @Test void knownForkAndSharpBendCannotRescueShortStaircase() {
        Scene fork = staircaseAtJoin(1);
        fork.road(10, -15, .5, .5, .5, 1, 2);
        fork.road(20, .5, .5, 15, 1.5, 2, 3);
        assertMatchedShortTrace(fork, 7.287449);
        HighwaySegment firstDeparture = fork.roads.remove(1);
        fork.road(30, .5, .5, 15, -.5, 2, 4);
        assertMatchedShortTrace(fork, 7.287449);
        fork.roads.add(firstDeparture);
        assertUnmatchedStaircase(fork, CASE_OPTIONS);
        var recorded = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        fork.scan(CASE_OPTIONS, new HighwayGapDetector(), recorded::add);
        var ambiguity = recorded.stream().map(edge -> edge.detail().junction()).filter(java.util.Objects::nonNull)
                .filter(check -> check.outcome() == ReviewScanEvidence.JunctionOutcome.AMBIGUOUS)
                .findFirst().orElseThrow();
        assertEquals(3, ambiguity.coordinateArms());
        assertEquals(3, ambiguity.connectedArms());
        assertTrue(ambiguity.alternativesTested() >= 1);
        assertEquals(1, ambiguity.matchingAlternativesAtLeast());

        Scene bend = staircaseAtJoin(1);
        bend.road(10, -15, .5, .5, .5, 1, 2);
        bend.road(20, .5, .5, .5, 15, 2, 3);
        assertUnmatchedStaircase(bend, CASE_OPTIONS);
    }

    @Test void crossingWithoutSharedNodeLeavesAUniqueThroughMatch() {
        Scene scene = staircaseAtJoin(1);
        scene.road(10, -15, .5, .5, .5, 1, 2);
        scene.road(20, .5, .5, 15, .5, 2, 3);
        scene.road(30, .5, -15, .5, 15, 4, 5);
        assertMatchedShortTrace(scene, 7.287449);
    }

    @Test void sharedBandRequiresFlatStrongCoreAndBothObservedFlanks() {
        assertTrue(HighwayGapDetector.sharedBandCore(.92, 1, .2, .3));
        assertFalse(HighwayGapDetector.sharedBandCore(.89, 1, .2, .3));
        assertFalse(HighwayGapDetector.sharedBandCore(.17, .18, 0, 0));
        assertFalse(HighwayGapDetector.sharedBandCore(.92, 1, .2, .8));
        assertFalse(HighwayGapDetector.sharedBandCore(.92, 1, Double.NaN, .2));
    }

    @Test void wholeMissingBandNeedsTwoOrderedDirectNativeWitnesses() throws Exception {
        assertTrue(wholeBandWitness(2, false, false, false));
        assertFalse(wholeBandWitness(1, false, false, false));
        assertFalse(wholeBandWitness(2, true, false, false));
        assertFalse(wholeBandWitness(2, false, true, false));
        assertFalse(wholeBandWitness(2, false, false, true));
    }

    private static boolean wholeBandWitness(int hits, boolean reverseStations, boolean otherRoad,
            boolean indirect) throws Exception {
        Class<?> point = nestedType("RidgePoint"), roadType = nestedType("Road"), hitType = nestedType("RoadHit");
        Object road = construct("Road", new Class<?>[] {double.class, double.class, double.class, double.class},
                -10., 0., 20., 0.);
        Object other = construct("Road", new Class<?>[] {double.class, double.class, double.class, double.class},
                -10., 1., 20., 1.);
        List<Object> edges = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Object a = construct("RidgePoint", new Class<?>[] {nestedType("Pixel"), double.class, double.class,
                    double.class, double.class, double.class}, null, (double) i, 1., 1., 0., 1.);
            Object b = construct("RidgePoint", new Class<?>[] {nestedType("Pixel"), double.class, double.class,
                    double.class, double.class, double.class}, null, (double) i + 1, 1., 1., 0., 1.);
            Object hit = i < hits ? construct("RoadHit", new Class<?>[] {roadType, double.class, double.class,
                    double.class, double.class, double.class}, otherRoad && i == 1 ? other : road,
                    reverseStations ? 2.5 - i : i + .5, 0., 1., 0., 1.) : null;
            edges.add(construct("RidgeEdge", new Class<?>[] {point, point, double.class, double.class,
                    double.class, double.class, double.class, double.class, boolean.class, hitType, double.class,
                    int.class, hitType, nestedType("RoadProof")},
                    a, b, i + .5, 1., 1., 0., 1., 1., !(indirect && i == 2), hit, .5, i + 1, hit, null));
        }
        Object work = construct("ComparisonWork", new Class<?>[] {CancellationToken.class}, new CancellationToken());
        var method = HighwayGapDetector.class.getDeclaredMethod("standaloneBandWitness", List.class,
                ReviewScanOptions.class, nestedType("ComparisonWork"));
        method.setAccessible(true);
        return method.invoke(null, edges, CASE_OPTIONS, work) != null;
    }

    @Test void wholeMissingDirectBandRequiresOneFlatMeasuredEnvelope() throws Exception {
        assertEquals(List.of("EXPLAINED", "EXPLAINED", "EXPLAINED"), recoverWholeBand(false, false));
        assertEquals(List.of("MISSING", "MISSING", "MISSING"), recoverWholeBand(true, false));
        assertEquals(List.of("MISSING", "MISSING", "MISSING"), recoverWholeBand(false, true));
    }

    @Test void boundedDirectIslandRequiresEnoughSupportedLengthAndOneRoad() throws Exception {
        assertEquals(List.of("MISSING", "EXPLAINED", "EXPLAINED", "EXPLAINED", "EXPLAINED", "EXPLAINED", "EXPLAINED"),
                recoverBand(false, false, 6, true));
        assertEquals(List.of("MISSING", "MISSING", "MISSING", "MISSING", "MISSING"),
                recoverBand(false, false, 4, true));
        assertEquals(List.of("MISSING", "MISSING", "MISSING", "MISSING", "MISSING", "MISSING", "MISSING"),
                recoverBand(false, true, 6, true));
        assertEquals(List.of("MISSING", "MISSING", "MISSING", "MISSING", "MISSING", "MISSING", "MISSING"),
                recoverBand(true, false, 6, true));
        assertEquals(List.of("MISSING", "MISSING", "MISSING", "MISSING", "MISSING", "MISSING", "MISSING", "DEVIATION"),
                recoverBand(false, false, 6, true, true));
    }

    @Test void roadAlignedStaircaseNeedsMeasuredCorePastBothEnds() throws Exception {
        List<String> matched = java.util.Collections.nCopies(6, "EXPLAINED");
        List<String> missing = java.util.Collections.nCopies(6, "MISSING");
        assertEquals(matched, recoverBand(false, false, 6, false, false, Staircase.FULL_CORE));
        assertEquals(missing, recoverBand(false, false, 6, false, false, Staircase.ROAD_END));
        assertEquals(missing, recoverBand(false, false, 6, false, false, Staircase.MISSING_CORE));
        assertEquals(missing, recoverBand(false, false, 6, false, false, Staircase.UNASSESSED));
        assertEquals(missing, recoverBand(false, true, 6, false, false, Staircase.FULL_CORE));
    }

    private enum Staircase { FULL_CORE, ROAD_END, MISSING_CORE, UNASSESSED }

    private static List<String> recoverWholeBand(boolean separated, boolean competingRoad) throws Exception {
        return recoverBand(separated, competingRoad, 3, false);
    }

    private static List<String> recoverBand(boolean separated, boolean competingRoad, int count, boolean island) throws Exception {
        return recoverBand(separated, competingRoad, count, island, false);
    }

    private static List<String> recoverBand(boolean separated, boolean competingRoad, int count, boolean island,
            boolean directClassBoundary) throws Exception {
        return recoverBand(separated, competingRoad, count, island, directClassBoundary, null);
    }

    @SuppressWarnings("unchecked")
    private static List<String> recoverBand(boolean separated, boolean competingRoad, int count, boolean island,
            boolean directClassBoundary, Staircase staircase) throws Exception {
        Class<?> point = nestedType("RidgePoint"), roadType = nestedType("Road"), hitType = nestedType("RoadHit");
        Object road = construct("Road", new Class<?>[] {double.class, double.class, double.class, double.class},
                staircase == Staircase.ROAD_END ? 100.25 : 90., 100.5, 120., 100.5);
        List<Object> roads = new ArrayList<>();
        roads.add(road);
        if (competingRoad) roads.add(construct("Road", new Class<?>[] {double.class, double.class,
                double.class, double.class}, 90., 103.5, 120., 103.5));
        var token = new CancellationToken();
        Object work = construct("ComparisonWork", new Class<?>[] {CancellationToken.class}, token);
        Object index = construct("RoadIndex", new Class<?>[] {List.class, nestedType("ComparisonWork")}, roads, work);
        List<Object> edges = new ArrayList<>();
        int total = count + (island ? 1 : 0) + (directClassBoundary ? 1 : 0);
        double ridgeY = island ? 101.5 : 102.5;
        for (int i = 0; i < total; i++) {
            double x = 100.5 + i;
            double ay = staircase == null ? ridgeY : 100.5 + (i % 2) * .7;
            double by = staircase == null ? ridgeY : 100.5 + ((i + 1) % 2) * .7;
            double middleY = (ay + by) / 2;
            double dy = by - ay, pixels = Math.hypot(1, dy);
            Object a = construct("RidgePoint", new Class<?>[] {nestedType("Pixel"), double.class, double.class,
                    double.class, double.class, double.class}, null, x, ay, 1., 0., 1.);
            Object b = construct("RidgePoint", new Class<?>[] {nestedType("Pixel"), double.class, double.class,
                    double.class, double.class, double.class}, null, x + 1, by, 1., 0., 1.);
            Object hit = i < 2 && !island || island && (i == 1 || i == 2) ? construct("RoadHit", new Class<?>[] {roadType, double.class, double.class,
                    double.class, double.class, double.class}, road, x + .5, 100.5, 1., 0., middleY - 100.5) : null;
            edges.add(construct("RidgeEdge", new Class<?>[] {point, point, double.class, double.class,
                    double.class, double.class, double.class, double.class, boolean.class, hitType, double.class,
                    int.class, hitType, nestedType("RoadProof")},
                    a, b, x + .5, middleY, 1. / pixels, dy / pixels, pixels, 1., !island || i != 0, hit, .5, i + 1, hit, null));
        }
        Object frame = construct("Frame", new Class<?>[] {int.class}, 0);
        Area area = new Area(new Rectangle2D.Double(-180, -85, 360, 170));
        Object raster = construct("Raster", new Class<?>[] {nestedType("Frame"), Area.class, ScanSource.class,
                PreparedRasterReader.class, CancellationToken.class, int.class, ReviewScanOptions.TraceSensitivity.class},
                frame, area, null, null, token, 1, ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS);
        int tileSize = TileDecoderClassifier.TILE_SIZE;
        byte[] values = new byte[tileSize * tileSize];
        int left = staircase == Staircase.MISSING_CORE ? 98 : 0;
        for (int y = 99; y <= 103; y++) for (int x = left; x < tileSize; x++) {
            values[y * tileSize + x] = (byte) (separated && y == 101 ? 30 : 255);
        }
        var field = nestedType("Raster").getDeclaredField("tiles");
        field.setAccessible(true);
        ((Map<Object, Object>) field.get(raster)).put(construct("Pixel", new Class<?>[] {long.class, long.class}, 0L, 0L),
                construct("ScalarTile", new Class<?>[] {byte[].class, boolean.class}, values, true));
        if (!separated && !competingRoad && !island) {
            var band = HighwayGapDetector.class.getDeclaredMethod("sharedBandEdge", nestedType("RidgeEdge"),
                    roadType, nestedType("Raster"), Area.class, nestedType("ComparisonWork"));
            band.setAccessible(true);
            var profile = (ReviewScanEvidence.BandProfile) band.invoke(null, edges.get(0), road, raster, area, work);
            assertNotNull(profile, "flat band evidence");
            assertEquals(1, profile.minimumCoreIntensity(), 1e-12);
            assertEquals(1, profile.maximumCoreIntensity(), 1e-12);
            assertEquals(0, profile.maximumFlankIntensity(), 1e-12);
        }
        Class<?> evidence = nestedType("Evidence");
        Object labels = java.lang.reflect.Array.newInstance(evidence, total);
        for (int i = 0; i < total; i++) java.lang.reflect.Array.set(labels, i, evidence.getEnumConstants()[1]);
        if (directClassBoundary) java.lang.reflect.Array.set(labels, total - 1, evidence.getEnumConstants()[2]);
        var method = HighwayGapDetector.class.getDeclaredMethod("recoverSharedBand", List.class, labels.getClass(),
                nestedType("RoadIndex"), nestedType("Raster"), Area.class, ReviewScanOptions.class);
        method.setAccessible(true);
        Area assessed = new Area(area);
        if (staircase == Staircase.UNASSESSED) {
            double degreesPerPixel = 360. / tileSize;
            assessed.subtract(new Area(new Rectangle2D.Double(95.1 * degreesPerPixel - 180, -85,
                    .3 * degreesPerPixel, 170)));
        }
        method.invoke(null, edges, labels, index, raster, assessed, CASE_OPTIONS);
        List<String> result = new ArrayList<>();
        for (int i = 0; i < total; i++) result.add(java.lang.reflect.Array.get(labels, i).toString());
        return result;
    }

    private static Class<?> nestedType(String name) throws Exception {
        return Class.forName(HighwayGapDetector.class.getName() + "$" + name);
    }

    private static Object construct(String name, Class<?>[] types, Object... args) throws Exception {
        var constructor = nestedType(name).getDeclaredConstructor(types);
        constructor.setAccessible(true);
        return constructor.newInstance(args);
    }

    @Test void broadMappedBandWithSmallStaircaseRemainsExplained() {
        Scene scene = new Scene(50, .5, 16);
        scene.road(1, -40, 0, 40, 0);
        scene.paint(-30, -7, 30, 7, (x, y) -> {
            double centre = x > 0 && x < 5 ? .7 : 0;
            double core = Math.max(0, Math.min(1, (6 - Math.abs(y)) / 3));
            return Math.min(1, .94 * core + .06 * Math.max(0, 1 - Math.abs(y - centre) / 1.5));
        });
        var recorded = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var result = scene.scan(CASE_OPTIONS, new HighwayGapDetector(), recorded::add);
        assertTrue(portions(result).isEmpty(), recorded::toString);
        assertTrue(recorded.stream().anyMatch(edge -> edge.decision().equals("MATCHED")), recorded::toString);
    }

    @Test void broadMappedBandAtTJunctionKeepsIndependentBranch() {
        Scene scene = new Scene(50, .5, 16);
        scene.broadRidge(-35, 35, 3, 5);
        scene.road(1, -40, 0, 40, 0);
        scene.road(2, 0, 0, 0, -20);
        scene.ridge(0, 0, 25, 20, .95, 1.5);
        assertTrue(requireSupportedRidge(scene, Reason.MISSING_WAY, x -> .8 * x, 12,
                "independent branch at mapped T junction") >= 12);
    }

    @Test void knownJunctionPreservesDepartingSpur() {
        Scene scene = new Scene(50, .5, 16);
        scene.broadRidge(-35, 35, 3, 5);
        scene.road(1, -40, 0, 0, 0, 1, 2);
        scene.road(1, 0, 0, 40, 0, 2, 3);
        scene.road(2, 0, 0, 0, -20, 2, 4);
        scene.ridge(0, 0, 25, 20, .95, 1.5);
        assertTrue(requireSupportedRidge(scene, Reason.MISSING_WAY, x -> .8 * x, 12,
                "independent branch at a known three-arm junction") >= 12);
    }

    @Test void shortJoinRequiresFiniteForwardSupport() {
        Scene stub = staircaseAtJoin(1);
        stub.road(10, -3.4, .5, .5, .5);
        stub.road(20, .5, .5, 15, .5);
        assertUnmatchedStaircase(stub, CASE_OPTIONS);
        Scene distant = staircaseAtJoin(1);
        distant.road(10, -15, .5, .5, .5);
        distant.road(20, .5, .5, 15, .5);
        assertUnmatchedStaircase(distant, new ReviewScanOptions(5, 1));
    }

    private static Scene staircaseAtJoin(double sign) {
        Scene scene = new Scene(50, 0, 15);
        scene.ridge(-3.5 * sign, 1.2, -2.2 * sign, 0, .95, 1.5);
        scene.ridge(-2.2 * sign, 0, 3.5 * sign, 0, .95, 1.5);
        return scene;
    }

    private static void assertUnmatchedStaircase(Scene scene, ReviewScanOptions options) {
        var seen = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var result = scene.scan(options, new HighwayGapDetector(), seen::add);
        assertPortion(result, Reason.MISSING_WAY, 7, 7.5);
        assertTrue(seen.stream().anyMatch(edge -> edge.road() == null && edge.decision().equals("MISSING")));
    }

    @Test void shortTraceCanEndAcrossASharedRoadVertex() {
        for (double direction : new double[] {1, -1}) {
            Scene scene = new Scene(50, .5);
            paintShortTrace(scene, -3.2, 3.2);
            var unmapped = scene.scan(CASE_OPTIONS);
            assertPortion(unmapped, Reason.MISSING_WAY, 5, 7);
            double length = portions(unmapped).get(0).supportedLengthMetres();
            scene.road(1, -18 * direction, .2, 2.55 * direction, .15);
            scene.road(2, 2.59 * direction, .15, 20 * direction, 1.6);
            assertPortion(scene.scan(CASE_OPTIONS), Reason.MISSING_WAY, 5, 7);
            scene.roads.remove(1);
            scene.road(2, 2.55 * direction, .15, 2.55 * direction, 15);
            assertPortion(scene.scan(CASE_OPTIONS), Reason.MISSING_WAY, 5, 7);
            scene.roads.remove(1);
            scene.road(2, 20 * direction, 1.6, 2.55 * direction, .15);
            assertMatchedShortTrace(scene, length);
        }
    }

    @Test void mappedTraceWithASkippedCentreCanEndAcrossASharedRoadVertex() {
        Scene scene = new Scene(55, .5, 15);
        scene.paint(-4 * scene.pitch, -.1, 4 * scene.pitch, .1, (x, y) -> {
            long column = Math.round(Math.abs(x) / scene.pitch);
            return column == 0 || column == 4 ? 1 : .4;
        });
        var unmapped = scene.scan(CASE_OPTIONS);
        assertPortion(unmapped, Reason.MISSING_WAY, 5, 6);
        double vertex = 2.45 * scene.pitch;
        scene.road(1, -15, .5, vertex, .5);
        scene.road(1, vertex, .5, 15, .5 + (15 - vertex) * .2);
        var observed = assertMatchedShortTrace(scene, portions(unmapped).get(0).supportedLengthMetres());
        assertTrue(observed.stream().anyMatch(edge -> !edge.direct() && edge.edgeSupportedMetres() == 0
                && edge.decision().equals("MATCHED")), observed::toString);
    }

    private static List<ReviewScanEvidence.RidgeEdge> assertMatchedShortTrace(Scene scene, double length) {
        var recorded = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var result = scene.scan(CASE_OPTIONS, new HighwayGapDetector(), recorded::add);
        assertTrue(portions(result).isEmpty(), recorded::toString);
        assertEquals(length, recorded.stream().filter(edge -> edge.direct() && edge.decision().equals("MATCHED"))
                .mapToDouble(ReviewScanEvidence.RidgeEdge::edgeSupportedMetres).sum(), 1e-6, recorded::toString);
        return recorded;
    }

    @Test void alignedShortTraceHasFiniteRoadSupportInBothDirections() {
        var options = new ReviewScanOptions(5, 7);
        for (boolean split : new boolean[] {false, true}) {
            for (double halfLength : new double[] {3.2, 3.55}) {
                Scene scene = new Scene(50, .5);
                paintShortTrace(scene, -halfLength, halfLength);
                double observed = halfLength < 3.4 ? 5.38 : 6.14;
                assertPortion(scene.scan(options), Reason.MISSING_WAY, observed - .02, observed + .02);
                scene.road(1, 0, -0.5, 0, 0.5);
                assertEquals(Optional.of(RidgeDecision.MISSING), scene.decision(scene.scan(options), 0, 0));
                scene.roads.clear();
                if (split) {
                    scene.road(2, 4, .4, 0, .4);
                    scene.road(3, 0, .4, -4, .4);
                } else {
                    scene.road(2, -4, .4, 4, .4);
                }
                var result = scene.scan(options);
                assertEquals(Optional.of(RidgeDecision.MATCHED), scene.decision(result, 0, 0));
                assertTrue(portions(result).isEmpty());
            }
        }
    }

    @Test void disconnectedRoadEndsDoNotCombineToExplainAShortTrace() {
        var options = new ReviewScanOptions(5, 7);
        Scene scene = new Scene(50, .5);
        paintShortTrace(scene, -3.2, 3.2);
        scene.road(1, -4, .4, -.04, .4);
        scene.road(2, 4, .4, .04, .4);
        var result = scene.scan(options);
        assertEquals(Optional.of(RidgeDecision.MISSING), scene.decision(result, 0, 0));
        assertPortion(result, Reason.MISSING_WAY, 5.36, 5.40);
    }

    @Test void mappedInteriorAndFiniteRoadEndLeaveAReportableExtensionInBothDirections() {
        for (var sensitivity : ReviewScanOptions.TraceSensitivity.values()) {
            var options = new ReviewScanOptions(5, 7, sensitivity);
            for (double direction : new double[] {1, -1}) {
                Scene scene = new Scene(50, .5);
                paintShortTrace(scene, -16, 16);
                double observedEnd = 40 * scene.pitch;
                double roadEnd = observedEnd - 5.05;
                scene.road(1, direction * -17, .4, direction * roadEnd, .4);
                var result = scene.scan(options);
                assertEquals(Optional.of(RidgeDecision.MATCHED), scene.decision(result, 0, 0));
                assertEquals(Optional.of(RidgeDecision.MISSING), scene.decision(result, direction * 14, 0));
                assertPortion(result, Reason.MISSING_WAY, 5, 5.2);
            }
        }
    }

    @Test void finiteRoadEndInsideTheTerminalObservedEdgeClipsItsGeometryAndSupport() {
        for (var sensitivity : ReviewScanOptions.TraceSensitivity.values()) {
            var options = new ReviewScanOptions(.1, 7, sensitivity);
            for (double direction : new double[] {1, -1}) {
                Scene scene = new Scene(50, .5);
                paintShortTrace(scene, -16, 16);
                double observedEnd = 40 * scene.pitch;
                double roadEnd = observedEnd - .15;
                scene.road(1, direction * -17, .4, direction * roadEnd, .4);
                double roadEndLon = scene.lon(scene.originX + direction * roadEnd / scene.pitch);
                double observedEndLon = scene.lon(scene.originX + direction * 40);
                var edges = new ArrayList<ReviewScanEvidence.RidgeEdge>();
                var result = scene.scan(options, new HighwayGapDetector(), edges::add);
                var ending = portions(result).stream().filter(portion -> portion.points().stream()
                        .anyMatch(point -> Math.abs(point.lon() - roadEndLon) < 1e-10)).toList();
                assertEquals(1, ending.size());
                assertEquals(Reason.MISSING_WAY, ending.get(0).reason());
                assertEquals(.15, ending.get(0).supportedLengthMetres(), 1e-5);
                assertTrue(ending.get(0).points().stream().anyMatch(point -> Math.abs(point.lon() - observedEndLon) < 1e-10));
                double centre = scene.lat(scene.originY);
                var horizontal = edges.stream().filter(edge -> edge.direct()
                        && Math.abs(edge.from().lat() - centre) < 1e-8 && Math.abs(edge.to().lat() - centre) < 1e-8).toList();
                double explained = horizontal.stream().filter(edge -> "MATCHED".equals(edge.decision()))
                        .mapToDouble(ReviewScanEvidence.RidgeEdge::edgeSupportedMetres).sum();
                double missing = horizontal.stream().filter(edge -> "MISSING".equals(edge.decision()))
                        .mapToDouble(ReviewScanEvidence.RidgeEdge::edgeSupportedMetres).sum();
                assertEquals(.15, missing, 1e-5);
                assertEquals(80 * scene.pitch, explained + missing, 1e-5);
            }
        }
    }

    @Test void shorterNearerRoadDoesNotInterruptACoherentMappedTrace() {
        var options = new ReviewScanOptions(5, 7);
        Scene scene = new Scene(50, .5);
        paintShortTrace(scene, -4.4, 4.4);
        scene.road(1, -1.3, .1, 1.3, .1);
        assertPortion(scene.scan(options), Reason.MISSING_WAY, 7.65, 7.70);
        scene.road(2, 8, .4, -8, .4);
        var result = scene.scan(options);
        assertEquals(Optional.of(RidgeDecision.MATCHED), scene.decision(result, 0, 0));
        assertTrue(portions(result).isEmpty());
    }

    @Test void fullRoadWitnessBehindNearerFragmentsWorksFromEitherEnd() {
        var options = new ReviewScanOptions(5, 7);
        double[][][] distractors = {{{-6, .08}}, {{-.08, 6}}, {{-6, -.04}, {.04, 6}}};
        for (double[][] fragments : distractors) {
            Scene scene = new Scene(50, .5);
            paintShortTrace(scene, -4.4, 4.4);
            for (double[] range : fragments) scene.road(1 + scene.roads.size(), range[0], .1, range[1], .1);
            assertPortion(scene.scan(options), Reason.MISSING_WAY, 7.65, 7.70);
            scene.road(10, -8, .4, 8, .4);
            var edges = new ArrayList<ReviewScanEvidence.RidgeEdge>();
            var result = scene.scan(options, new HighwayGapDetector(), edges::add);
            assertEquals(Optional.of(RidgeDecision.MATCHED), scene.decision(result, 0, 0));
            assertTrue(portions(result).isEmpty());
            assertTrue(edges.stream().anyMatch(edge -> "MATCHED".equals(edge.decision()) && edge.road() != null
                    && edge.road().wayId() == 10));
        }
    }

    @Test void reportedCountsAndOffsetsUseTheSameCandidateObservations() throws Exception {
        Class<?> point = nestedType("RidgePoint"), roadType = nestedType("Road"), hit = nestedType("RoadHit");
        Object a = construct("RidgePoint", new Class<?>[] {nestedType("Pixel"), double.class, double.class,
                double.class, double.class, double.class}, null, 0., 0., 1., 0., 1.);
        Object b = construct("RidgePoint", new Class<?>[] {nestedType("Pixel"), double.class, double.class,
                double.class, double.class, double.class}, null, 1., 0., 1., 0., 1.);
        Object frame = construct("Frame", new Class<?>[] {int.class}, 0);
        Object road = construct("Road", new Class<?>[] {HighwaySegment.class, nestedType("Frame")},
                new HighwaySegment(21, 0, 0, 0, 1, 0), frame);
        Class<?>[] hitTypes = {roadType, double.class, double.class, double.class, double.class, double.class};
        Object explanatoryHit = construct("RoadHit", hitTypes, road, .5, 0., 1., 0., 1.);
        Object offsetCandidate = construct("RoadHit", hitTypes, road, .5, 0., 1., 0., 9.);
        Class<?>[] edgeTypes = {point, point, double.class, double.class, double.class, double.class,
                double.class, double.class, boolean.class, hit, double.class, int.class, hit, nestedType("RoadProof")};
        Object withCandidate = construct("RidgeEdge", edgeTypes,
                a, b, .5, 0., 1., 0., 1., 1., true, explanatoryHit, .5, 1, offsetCandidate, null);
        Object withoutCandidate = construct("RidgeEdge", edgeTypes,
                a, b, .5, 0., 1., 0., 1., 1., true, explanatoryHit, .5, 2, null, null);
        Object portion = construct("PendingPortion", new Class<?>[] {List.class, int.class, int.class, Reason.class,
                double.class}, List.of(withCandidate, withoutCandidate), 0, 2, Reason.MISSING_WAY, 2.);
        var method = nestedType("PendingPortion").getDeclaredMethod("comparison",
                ReviewScanOptions.class, CancellationToken.class, int.class, int.class);
        method.setAccessible(true);
        var comparison = (ReviewArea.RoadComparison) method.invoke(portion,
                new ReviewScanOptions(5, 7), new CancellationToken(), 1, 1);
        assertEquals(2, comparison.direct());
        assertEquals(1, comparison.compared());
        assertEquals(0, comparison.withinTolerance());
        assertEquals(9, comparison.closest().orElseThrow().distanceMetres());
        assertEquals(9, comparison.decision().orElseThrow().maxOffsetMetres().orElseThrow());
        assertTrue(comparison.decision().orElseThrow().outsideMetres().isEmpty());
    }

    @Test void groupedFindingsReceiveStableOneBasedSourceOrdinals() {
        var result = indexedTrace("hot", 50, false).scan(CASE_OPTIONS);
        assertFalse(result.areas().isEmpty());
        for (int row = 0; row < result.areas().size(); row++) {
            var portions = result.areas().get(row).portions();
            for (int part = 0; part < portions.size(); part++) {
                var d = portions.get(part).comparison().orElseThrow().decision().orElseThrow();
                assertEquals(row + 1, d.originalRow());
                assertEquals(part + 1, d.originalPart());
            }
        }
    }

    @Test void recordedFiniteRoadProofIsAttachedOnlyToProvenMatchedEdges() {
        Scene scene = new Scene(50, .5);
        paintShortTrace(scene, -25, 25);
        scene.road(23, -31, .3, 31, .3);
        var edges = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        scene.scan(new ReviewScanOptions(10, 7), new HighwayGapDetector(), edges::add);
        var proven = edges.stream().filter(e -> e.detail().observedOverlapMetres().isPresent()).toList();
        assertFalse(proven.isEmpty());
        assertTrue(proven.stream().allMatch(e -> e.decision().equals("MATCHED")
                && e.detail().originalEdge() > 0 && e.detail().observedOverlapMetres().orElseThrow() > 0
                && e.detail().explainingWay().orElseThrow() == 23));
        assertTrue(proven.stream().allMatch(e -> e.detail().rule() == ReviewArea.DecisionRule.FINITE_ROAD_OVERLAP
                || e.detail().rule() == ReviewArea.DecisionRule.FINITE_FULL_COVERAGE));
    }

    @Test void shallowCrossingWithinToleranceIsNotAMissingWay() {
        Scene scene = new Scene(50, .5);
        paintShortTrace(scene, -25, 25);
        double slope = Math.tan(Math.toRadians(5));
        scene.road(23, -31, -31 * slope, 31, 31 * slope);
        var edges = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var result = scene.scan(new ReviewScanOptions(10, 7, ReviewScanOptions.TraceSensitivity.FAINT_CONTINUOUS),
                new HighwayGapDetector(), edges::add);
        assertTrue(portions(result).isEmpty());
        assertTrue(edges.stream().anyMatch(edge -> "MATCHED".equals(edge.decision()) && edge.road() != null
                && edge.road().wayId() == 23 && edge.road().distanceMetres() < 1));
    }

    @Test void lateralToleranceBoundaryRetainsTheSustainedDeviationAndRoadWitness() {
        for (var sensitivity : ReviewScanOptions.TraceSensitivity.values()) {
            var options = new ReviewScanOptions(5, 7, sensitivity);
            Scene scene = new Scene(50, .5);
            paintShortTrace(scene, -25, 25);
            double slope = .12;
            double boundary = .08;
            double intercept = 7 * Math.hypot(1, slope) - boundary * slope;
            scene.road(5, -31, intercept - 31 * slope, 31, intercept + 31 * slope);
            var edges = new ArrayList<ReviewScanEvidence.RidgeEdge>();
            var result = scene.scan(options, new HighwayGapDetector(), edges::add);
            assertPortion(result, Reason.SUSPICIOUS_DEVIATION, 24.3, 24.8);
            var evidence = portions(result).get(0).comparison().orElseThrow();
            assertEquals(5, evidence.closest().orElseThrow().wayId());
            assertTrue(evidence.closest().orElseThrow().distanceMetres() >= 7);
            assertTrue(evidence.compared() > 0);
            assertEquals(0, evidence.withinTolerance());
            assertEquals(portions(result).get(0).supportedLengthMetres(), evidence.supportedMetres());
            double expectedLon = scene.lon(scene.originX + boundary / scene.pitch);
            var transition = portions(result).get(0).points().stream().mapToDouble(p -> p.lon()).min().orElseThrow();
            assertEquals(expectedLon, transition, 1e-9);
            assertTrue(edges.stream().anyMatch(edge -> "MATCHED".equals(edge.decision()) && edge.road() != null
                    && edge.road().wayId() == 5 && (Math.abs(edge.from().lon() - transition) < 1e-10
                    || Math.abs(edge.to().lon() - transition) < 1e-10)));
            assertTrue(edges.stream().anyMatch(edge -> "DEVIATION".equals(edge.decision()) && edge.road() != null
                    && edge.road().wayId() == 5 && (Math.abs(edge.from().lon() - transition) < 1e-10
                    || Math.abs(edge.to().lon() - transition) < 1e-10)));
        }
    }

    @Test void finiteRoadSplitRetainsTheOriginalWitnessOnItsMissingSlice() {
        var options = new ReviewScanOptions(5, 7);
        Scene scene = new Scene(50, .5);
        paintShortTrace(scene, -16, 16);
        double boundary = .08;
        scene.road(1, -17, .4, boundary, .4);
        scene.road(2, 0, 8.5, 1.3, 8.5);
        var edges = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var result = scene.scan(options, new HighwayGapDetector(), edges::add);
        assertPortion(result, Reason.MISSING_WAY, 15.26, 15.29);
        double splitLon = scene.lon(scene.originX + boundary / scene.pitch);
        double ridgeLat = scene.lat(scene.originY);
        var splitEdges = edges.stream().filter(edge -> edge.direct() && Math.abs(edge.from().lat() - ridgeLat) < 1e-8
                && (Math.abs(edge.from().lon() - splitLon) < 1e-10 || Math.abs(edge.to().lon() - splitLon) < 1e-10)).toList();
        assertEquals(2, splitEdges.size());
        var explained = splitEdges.stream().filter(edge -> "MATCHED".equals(edge.decision())).findFirst().orElseThrow();
        var missing = splitEdges.stream().filter(edge -> "MISSING".equals(edge.decision())).findFirst().orElseThrow();
        assertNotNull(explained.road());
        assertNotNull(missing.road());
        assertEquals(1, explained.road().wayId());
        assertEquals(2, missing.road().wayId());
        assertEquals(8.5, missing.road().distanceMetres(), 1e-4);
        assertEquals(scene.pitch, explained.edgeSupportedMetres() + missing.edgeSupportedMetres(), 1e-5);
    }

    private static void paintShortTrace(Scene scene, double west, double east) {
        scene.paint(west, -1.1, east, 1.1,
                (x, y) -> x >= west && x <= east ? .95 * Math.max(0, 1 - Math.abs(y) / 1.1) : 0);
    }

    @Test void shortRoadCannotExplainRidgeLengthByRepeatingItsEndpoints() {
        Scene scene = displaced(30, 9);
        scene.roads.clear();
        assertPortion(scene.scan(), Reason.MISSING_WAY, 24, 35);

        scene.road(2, -.5, -3, .5, -3);
        assertPortion(scene.scan(), Reason.MISSING_WAY, 24, 35);

        Scene insideTolerance = displaced(30, 4);
        insideTolerance.roads.clear();
        insideTolerance.road(2, -.5, -3, .5, -3);
        assertPortion(insideTolerance.scan(), Reason.MISSING_WAY, 24, 35);
    }

    @Test void onRoadCoverageHoleKeepsTheCorrespondingCandidateUnassessed() {
        Scene scene = displaced(30, 9);
        scene.hole = scene.box(-4, -4, 4, -2);

        ReviewScanResult result = scene.scan();
        assertTrue(result.areas().isEmpty());
        assertTrue(scene.contains(result, Coverage.UNKNOWN_IMAGERY, 0, 6));
        assertFalse(scene.contains(result, Coverage.ASSESSED, 0, 6));
    }

    @Test void longCoveredWingsSurviveAnUnassessedComparisonInterval() {
        Scene scene = new Scene(0, 0);
        scene.ridge(-35, 6, 35, 6, .95, 1.1);
        scene.road(1, -40, -3, 40, -3);
        scene.hole = scene.box(-4, -4, 4, -2);

        ReviewScanResult result = scene.scan();
        List<SupportedPortion> wings = portions(result);
        assertEquals(2, result.areas().size());
        assertEquals(2, wings.size());
        assertTrue(wings.stream().allMatch(wing -> wing.reason() == Reason.SUSPICIOUS_DEVIATION
                && wing.supportedLengthMetres() > 24 && wing.supportedLengthMetres() < 34), wings.toString());
        assertTrue(scene.contains(result, Coverage.UNKNOWN_IMAGERY, 0, 6));
        assertFalse(scene.contains(result, Coverage.ASSESSED, 0, 6));
        assertTrue(scene.contains(result, Coverage.ASSESSED, -20, 6));
        assertTrue(scene.contains(result, Coverage.ASSESSED, 20, 6));
    }

    @Test void matchingUsesPhysicalStretchesAcrossTileAndWaySplits() {
        for (Scene scene : List.of(new Scene(0, 0), new Scene(50, .35), new Scene(0, .5))) {
            scene.ridge(-16, 9, 16, 9, 1, 1.15);
            scene.road(1, 0, -11, 0, 23);
            assertPortion(scene.scan(), Reason.MISSING_WAY, 26, 36);
            scene.reverseTiles = true;
            assertPortion(scene.scan(), Reason.MISSING_WAY, 26, 36);
        }

        Scene switchback = new Scene(0, .2);
        double[][] path = {{-22, 0}, {18, 0}, {23, 1.7}, {25, 5}, {23, 8.3}, {18, 10}, {-22, 10}};
        for (int i = 1; i < path.length; i++) {
            double[] a = path[i - 1];
            double[] b = path[i];
            switchback.ridge(a[0], a[1], b[0], b[1], .85, 1.1);
        }
        assertPortion(switchback.scan(), Reason.MISSING_WAY, 77, 100);
        for (int i = 1; i < path.length; i++) {
            double[] a = path[i - 1];
            double[] b = path[i];
            switchback.road(10, a[0], a[1], b[0], b[1]);
        }
        assertTrue(switchback.scan().areas().isEmpty());
        switchback.roads.clear();
        for (int i = path.length - 1; i > 0; i--) {
            double[] a = path[i];
            double[] b = path[i - 1];
            switchback.road(i, a[0], a[1], b[0], b[1]);
        }
        assertTrue(switchback.scan().areas().isEmpty());
    }

    @Test void shortLateralRidgeVariationDoesNotMakeAParallelTrackMissing() {
        var options = new ReviewScanOptions(25, 7);
        Scene scene = new Scene(50, .33);
        double step = 3.0 / 8;
        for (double x = -24; x < 24; x += step) {
            double y = 2 + .4 * Math.sin(x * 2 * Math.PI / 3);
            double nextY = 2 + .4 * Math.sin((x + step) * 2 * Math.PI / 3);
            scene.ridge(x, y, x + step, nextY, .95, 1);
        }

        assertPortion(scene.scan(options), Reason.MISSING_WAY, 45, 60);
        scene.road(1, 0, -22, 0, 25);
        assertPortion(scene.scan(options), Reason.MISSING_WAY, 45, 60);
        scene.roads.clear();
        scene.road(2, -25, 0, 25, 0);
        var result = scene.scan(options);
        assertTrue(scene.contains(result, Coverage.ASSESSED, 0, 2));
        assertTrue(result.areas().isEmpty(), () -> result.areas().stream().map(ReviewArea::reasons).toList().toString());
    }

    @Test void sharedTrackVerticesCountAsActualPositionsAcrossWaySplits() {
        var options = new ReviewScanOptions(25, 7);
        Scene scene = new Scene(50, .25);
        scene.ridge(-23, 2, 23, 2, .95, 1.1);
        for (int i = 0; i < 18; i++) {
            double x = -26 + 3 * i;
            double y = i % 2 == 0 ? .25 : -.25;
            scene.road(1, x, y, x + 3, -y);
        }
        var result = scene.scan(options);
        assertTrue(scene.contains(result, Coverage.ASSESSED, 0, 2));
        assertTrue(result.areas().isEmpty(), () -> result.areas().stream().map(ReviewArea::reasons).toList().toString());

        scene.roads.clear();
        for (int i = 17; i >= 0; i--) {
            double x = -26 + 3 * i;
            double y = i % 2 == 0 ? .25 : -.25;
            scene.road(i + 2, x + 3, -y, x, y);
        }
        assertTrue(scene.scan(options).areas().isEmpty());

        scene.roads.clear();
        for (int i = 0; i < 18; i++) {
            double x = -26 + 3 * i;
            double y = i % 2 == 0 ? .25 : -.25;
            scene.road(i + 2, x + .08, y, x + 2.92, -y);
        }
        assertPortion(scene.scan(options), Reason.MISSING_WAY, 42, 51);
    }

    @Test void nearbyIndependentTracksExplainTheirOwnRidges() {
        var options = new ReviewScanOptions(25, 7);
        Scene scene = new Scene(50, .25);
        scene.ridge(-23, 2, 23, 2, .95, .9);
        scene.ridge(-23, 6, 23, 6, .75, .9);
        for (int i = 0; i < 18; i++) {
            double x = -26 + 3 * i;
            double y = i % 2 == 0 ? .25 : -.25;
            scene.road(1, x, y, x + 3, -y);
            scene.road(2, x + 3, 8 + y, x, 8 - y);
        }
        var result = scene.scan(options);
        assertTrue(scene.contains(result, Coverage.ASSESSED, 0, 2));
        assertTrue(scene.contains(result, Coverage.ASSESSED, 0, 6));
        assertTrue(result.areas().isEmpty(), () -> result.areas().stream().map(ReviewArea::reasons).toList().toString());
    }

    @Test void aConnectedTrackExplainsARidgeWhenItsProjectedFeetSkipAcrossInsideCorners() {
        var options = new ReviewScanOptions(25, 7);
        Scene scene = new Scene(50, .25);
        scene.ridge(-23, -2.8, 23, -2.8, .95, 1.1);
        double step = 2.4;
        double amplitude = Math.tan(Math.toRadians(31)) * step / 2;
        for (int i = 0; i < 22; i++) {
            double x = -26.4 + step * i;
            double y = i % 2 == 0 ? amplitude : -amplitude;
            scene.road(1, x, y, -26.4 + step * (i + 1), -y);
        }
        var result = scene.scan(options);
        assertTrue(scene.contains(result, Coverage.ASSESSED, 0, -2.8));
        assertTrue(result.areas().isEmpty(), () -> result.areas().stream().map(ReviewArea::reasons).toList().toString());

        scene.roads.clear();
        double trim = .08;
        for (int i = 0; i < 22; i++) {
            double x = -26.4 + step * i;
            double y = (i % 2 == 0 ? amplitude : -amplitude) * (1 - 2 * trim / step);
            scene.road(i + 2, x + trim, y, x + step - trim, -y);
        }
        assertPortion(scene.scan(options), Reason.MISSING_WAY, 42, 51);
    }

    @Test void supportDoesNotAddShortNoiseOrBridgeAHole() {
        Scene gaps = new Scene(0, 0);
        gaps.ridge(-32, 5, -17, 5, 1, 1.2);
        gaps.ridge(-11, 5, 4, 5, 1, 1.2);
        gaps.ridge(9, 5, 22, 5, 1, 1.2);
        gaps.ridge(32, 5, 33, 5, 1, 1.2);
        assertTrue(gaps.scan().areas().isEmpty());

        Scene bands = new Scene(0, 0);
        bands.flatBand(-30, 30, 0, 16);
        assertTrue(bands.scan().areas().isEmpty());

        Scene hole = new Scene(0, 0);
        hole.ridge(-34, 5, 34, 5, 1, 1.1);
        hole.hole = hole.box(-16, -3, 16, 12);
        var result = hole.scan();
        assertTrue(result.areas().isEmpty());
        assertFalse(hole.contains(result, Coverage.ASSESSED, 0, 5));
    }

    @Test void groupsCloseParallelEvidenceOnlyAfterBothStretchesQualify() {
        Scene parallel = new Scene(0, .25);
        parallel.ridge(-20, 5, 20, 5, .9, 1.0);
        parallel.ridge(-18, 7.75, 18, 7.75, .8, 1.0);
        var grouped = parallel.scan();
        assertEquals(1, grouped.areas().size());
        assertEquals(2, grouped.areas().get(0).portions().size());

        Scene perpendicular = new Scene(0, .25);
        perpendicular.ridge(-30, 5, 0, 5, .9, 1.0);
        perpendicular.ridge(2, 6, 2, 38, .8, 1.0);
        assertEquals(2, perpendicular.scan().areas().size());
    }

    @Test void unpreparedAddressesDoNotUseTheDecodedTileCapacity() {
        Scene partial = displaced(30, 9);
        partial.unpreparedTiles = 65;
        assertPortion(partial.scan(), Reason.SUSPICIOUS_DEVIATION, 24, 35);
        assertEquals(4, partial.readCalls);
    }

    @Test void moreThan64ActiveTilesKeepOneFullLengthFindingAcrossTheSeam() {
        Scene scene = displaced(30, 9);
        var local = scene.scan();
        scene.readsByAddress.clear();
        scene.unpreparedTiles = 61;
        scene.extraTilesPrepared = true;

        var result = scene.scan();
        assertPortion(result, Reason.SUSPICIOUS_DEVIATION, 24, 35);
        assertEquals(portions(local).get(0).points(), portions(result).get(0).points());
        assertEquals(portions(local).get(0).supportedLengthMetres(), portions(result).get(0).supportedLengthMetres());
        assertTrue(scene.contains(result, Coverage.ASSESSED, 0, 6));
        assertTrue(scene.contains(result, Coverage.ASSESSED, (123 * Scene.TILE + 5) * scene.pitch, -5));
        assertFalse(scene.contains(result, Coverage.CAPACITY, 0, 6));
        assertEquals(65, scene.readsByAddress.size());
    }

    @Test void excessiveHighwaySegmentsStillRefuseWithCoverageBeforeReading() {
        Scene scene = displaced(30, 9);
        scene.roads.addAll(java.util.Collections.nCopies(200_000, scene.roads.get(0)));
        var result = scene.scan();
        assertTrue(result.areas().isEmpty());
        assertTrue(scene.contains(result, Coverage.CAPACITY, 0, 6));
        assertFalse(scene.contains(result, Coverage.ASSESSED, 0, 6));
        assertEquals(0, scene.readCalls);
    }

    @Test void outputLimitKeepsCompleteAreasAndConservesAssessedGround() {
        Scene scene = new Scene(0, 0);
        for (int latitudeOffset : List.of(-32, 0, 32)) {
            scene.ridge(-27, latitudeOffset, 27, latitudeOffset, .95, 1.1);
        }
        var fullNotes = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var full = scene.scan(STANDARD, new HighwayGapDetector(64, 4), fullNotes::add);
        assertEquals(3, portions(full).size());
        assertSameScan(full, scene.scan(STANDARD, new HighwayGapDetector(64, 3)));

        var limitedNotes = new ArrayList<ReviewScanEvidence.RidgeEdge>();
        var limited = scene.scan(STANDARD, new HighwayGapDetector(64, 2), limitedNotes::add);
        assertEquals(2, portions(limited).size());
        assertEquals(fullNotes, limitedNotes, "Overflow must record observations exactly once");
        for (var retained : portions(limited)) {
            assertTrue(portions(full).stream().anyMatch(original -> original.reason() == retained.reason()
                    && original.points().equals(retained.points())
                    && original.supportedLengthMetres() == retained.supportedLengthMetres()
                    && original.footprint().area().equals(retained.footprint().area())));
        }
        var assessed = limited.coverage().get(Coverage.ASSESSED).area();
        var capacity = limited.coverage().get(Coverage.CAPACITY).area();
        var shared = new Area(assessed);
        shared.intersect(capacity);
        assertTrue(shared.isEmpty());
        assessed.add(capacity);
        assessed.exclusiveOr(full.coverage().get(Coverage.ASSESSED).area());
        assertTrue(assessed.isEmpty());

        var registration = new ReviewRasterRegistration("EPSG:3857", 18, -24);
        var registered = registration.toMap(limited);
        for (var original : portions(full)) {
            var point = original.points().get(original.points().size() / 2);
            var mapPoint = registration.toMap(new org.openstreetmap.josm.data.coor.LatLon(point.lat(), point.lon()));
            String explanation = registered.explain(mapPoint.lon(), mapPoint.lat(), STANDARD);
            if (capacity.contains(point.lon(), point.lat())) {
                assertTrue(explanation.startsWith("Unassessed here."), explanation);
            } else {
                assertTrue(explanation.startsWith("Missing way."), explanation);
            }
        }
    }

    @Test void smallCachesPreserveCoverageGroupingLabelsAndGeometryAcrossSeams() {
        Scene mixed = displaced(64, 9);
        mixed.ridge(-31, -3, 0, -3, .55, 1.1);
        Scene hole = displaced(70, 9);
        hole.hole = hole.box(-4, -4, 4, -2);
        for (Scene scene : List.of(mixed, hole)) {
            var expected = scene.scan();
            assertEquals(2, portions(expected).size());
            for (int cacheSize : List.of(1, 2)) {
                scene.readsByAddress.clear();
                var actual = scene.scan(STANDARD, new HighwayGapDetector(cacheSize));
                assertSameScan(expected, actual);
                assertTrue(scene.readsByAddress.values().stream().anyMatch(reads -> reads > 1));
            }
        }
    }

    @Test void anUnusedPreparedTileStillHasItsFrozenIdentityRead() {
        Scene scene = displaced(30, 9);
        scene.extraUnused = new ManagedTileAddress("all", "hot", scene.zoom, scene.tileX + 7, scene.tileY);
        scene.changed = scene.extraUnused;
        var result = scene.scan();
        assertTrue(result.areas().isEmpty());
        assertTrue(scene.contains(result, Coverage.CHANGED_IMAGERY, 0, 6));
        assertEquals(1, scene.readsByAddress.get(scene.extraUnused));
    }

    @Test void changedTileAfterEvictionRefusesTheWholeScan() {
        Scene scene = displaced(30, 9);
        // The first tile is cached during validation and then evicted while sampling its neighbour.
        scene.changedOnReread = scene.tiles.keySet().iterator().next();
        var result = scene.scan(STANDARD, new HighwayGapDetector(1));
        assertTrue(result.areas().isEmpty());
        assertTrue(scene.contains(result, Coverage.CHANGED_IMAGERY, 0, 6));
        assertFalse(scene.contains(result, Coverage.ASSESSED, 0, 6));
        assertEquals(2, scene.readsByAddress.get(scene.changedOnReread));
    }

    @Test void cancelledCacheMissAbortsTheWholeScan() {
        Scene scene = displaced(30, 9);
        scene.cancelOnReread = true;
        assertThrows(CancellationException.class, () -> scene.scan(STANDARD, new HighwayGapDetector(1)));
        assertEquals(scene.tiles.size() + 1, scene.readCalls);
    }

    private static void assertSameScan(ReviewScanResult expected, ReviewScanResult actual) {
        assertEquals(expected.coverage().keySet(), actual.coverage().keySet());
        expected.coverage().forEach((reason, footprint) ->
                assertTrue(footprint.area().equals(actual.coverage().get(reason).area()), reason.toString()));
        assertEquals(expected.areas().size(), actual.areas().size());
        for (int i = 0; i < expected.areas().size(); i++) {
            var expectedArea = expected.areas().get(i);
            var actualArea = actual.areas().get(i);
            assertTrue(expectedArea.footprint().area().equals(actualArea.footprint().area()));
            assertEquals(expectedArea.portions().size(), actualArea.portions().size());
            for (int j = 0; j < expectedArea.portions().size(); j++) {
                var expectedPortion = expectedArea.portions().get(j);
                var actualPortion = actualArea.portions().get(j);
                assertEquals(expectedPortion.reason(), actualPortion.reason());
                assertEquals(expectedPortion.points(), actualPortion.points());
                assertEquals(expectedPortion.supportedLengthMetres(), actualPortion.supportedLengthMetres());
                assertTrue(expectedPortion.footprint().area().equals(actualPortion.footprint().area()));
            }
        }
    }

    @Test void nativePixelsTooCoarseToResolveTheComparisonAreUnassessed() {
        int zoom = 13;
        var source = Scene.source(zoom);
        var address = new ManagedTileAddress("all", "hot", zoom, 1 << (zoom - 1), 1 << (zoom - 1));
        var identity = new TileIdentity(source, address, "a".repeat(64));
        var region = new Footprint(new Area(new Rectangle2D.Double(.001, -.002, .002, .001)));
        var empty = new Footprint(new Area());
        var input = new ReviewScanInput(source, STANDARD, region, region, empty, empty, empty, empty,
                Optional.of(HighwayGapDetector.comparisonSupport(STANDARD)), List.of(), java.util.Set.of(address),
                Map.of(address, identity), "synthetic");
        PreparedRasterReader reader = new PreparedRasterReader() {
            @Override public Optional<TileIdentity> identify(ScanSource s, ManagedTileAddress a, CancellationToken t) {
                throw new AssertionError("detect must read the frozen digest directly");
            }

            @Override public Optional<BufferedImage> read(TileIdentity id, CancellationToken t) {
                return Optional.of(new BufferedImage(Scene.TILE, Scene.TILE, BufferedImage.TYPE_INT_RGB));
            }
        };
        var result = new HighwayGapDetector().detect(input, reader, new CancellationToken());
        assertTrue(result.coverage().get(Coverage.ASSESSED).area().isEmpty());
        assertTrue(result.coverage().get(Coverage.UNKNOWN_COMPARISON_SUPPORT).area().contains(.002, -.0015));
    }

    @Test void refusesChangedDigestAndInadequateDeclaredSupport() {
        Scene changed = displaced(30, 9);
        changed.changed = changed.tiles.keySet().iterator().next();
        var result = changed.scan();
        assertTrue(result.areas().isEmpty());
        assertTrue(changed.contains(result, Coverage.CHANGED_IMAGERY, 0, 6));

        Scene insufficient = displaced(30, 9);
        insufficient.support = new ComparisonSupport(1);
        var unassessed = insufficient.scan();
        assertTrue(unassessed.areas().isEmpty());
        assertTrue(insufficient.contains(unassessed, Coverage.UNKNOWN_COMPARISON_SUPPORT, 0, 6));

        assertEquals(HighwayGapDetector.comparisonSupport(STANDARD),
                HighwayGapDetector.comparisonSupport(new ReviewScanOptions(200, 6)));
        assertTrue(HighwayGapDetector.comparisonSupport(new ReviewScanOptions(20, 10)).requiredHaloMetres()
                > HighwayGapDetector.comparisonSupport(STANDARD).requiredHaloMetres());
    }

    @Test void cancelledTileReadAbortsBeforeStartingAnotherTile() {
        Scene scene = displaced(30, 9);
        scene.cancelFirstRead = true;
        assertThrows(CancellationException.class, scene::scan);
        assertEquals(1, scene.readCalls);
    }

    private static Scene displaced(double length, double separation) {
        Scene scene = new Scene(0, 0);
        double mapped = separation < 0 ? 3 : -3;
        scene.road(1, -length / 2 - 6, mapped, length / 2 + 6, mapped);
        scene.ridge(-length / 2, mapped + separation, length / 2, mapped + separation, .95, 1.1);
        return scene;
    }

    private static Scene nativeSideband(double pixelPhase, double strength) {
        Scene scene = new Scene(50, pixelPhase, 15);
        scene.road(1, -40, 0, 40, 0);
        scene.ridge(-24, 12, 24, 12, strength, 2.4);
        return scene;
    }

    private static void assertPortion(ReviewScanResult result, Reason reason, double low, double high) {
        var portions = portions(result);
        assertEquals(1, portions.size(), portions.toString());
        assertEquals(reason, portions.get(0).reason());
        double length = portions.get(0).supportedLengthMetres();
        assertTrue(length >= low && length <= high, () -> "Expected length " + low + " to " + high + ", got " + length);
    }

    private static List<SupportedPortion> portions(ReviewScanResult result) {
        return result.areas().stream().flatMap(area -> area.portions().stream()).toList();
    }

    private static final class Scene implements PreparedRasterReader {
        private static final int TILE = 512;
        private static final double CIRCUMFERENCE = 40_075_016.6856;
        final int zoom;
        final int tileX;
        final int tileY;
        final double grid;
        final double originX;
        final double originY;
        final double pitch;
        final Map<ManagedTileAddress, BufferedImage> tiles = new LinkedHashMap<>();
        final Map<ManagedTileAddress, Integer> readsByAddress = new LinkedHashMap<>();
        final List<HighwaySegment> roads = new ArrayList<>();
        final BufferedImage blank = new BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_RGB);
        List<ManagedTileAddress> unknown = List.of();
        ManagedTileAddress changed;
        ManagedTileAddress changedOnReread;
        ManagedTileAddress extraUnused;
        Area hole = new Area();
        ComparisonSupport support;
        boolean reverseTiles;
        boolean cancelFirstRead;
        boolean cancelOnReread;
        int readCalls;
        int unpreparedTiles;
        boolean extraTilesPrepared;
        String nativeColour;

        Scene(double latitude, double pixelPhase) {
            this(latitude, pixelPhase, 17);
        }

        Scene(double latitude, double pixelPhase, int zoom) {
            this.zoom = zoom;
            tileX = 1 << (zoom - 1);
            grid = (1L << zoom) * (double) TILE;
            double sin = Math.sin(Math.toRadians(latitude));
            double worldY = grid * (.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI));
            tileY = (int) Math.round(worldY / TILE);
            originX = tileX * TILE + pixelPhase;
            originY = tileY * TILE + pixelPhase;
            pitch = CIRCUMFERENCE * Math.cos(Math.toRadians(lat(tileY * TILE))) / grid;
            for (int y = tileY - 1; y <= tileY; y++) {
                for (int x = tileX - 1; x <= tileX; x++) {
                    tiles.put(new ManagedTileAddress("all", "hot", zoom, x, y),
                            new BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_RGB));
                }
            }
        }

        void road(long id, double x0, double y0, double x1, double y1) {
            road(id, x0, y0, x1, y1, Optional.empty());
        }

        void road(long id, double x0, double y0, double x1, double y1, long from, long to) {
            road(id, x0, y0, x1, y1, Optional.of(new EndpointIds(from, to)));
        }

        private void road(long id, double x0, double y0, double x1, double y1, Optional<EndpointIds> endpoints) {
            roads.add(new HighwaySegment(id, roads.size(), lon(originX + x0 / pitch), lat(originY - y0 / pitch),
                    lon(originX + x1 / pitch), lat(originY - y1 / pitch), endpoints));
        }

        void ridge(double x0, double y0, double x1, double y1, double strength, double width) {
            paint(Math.min(x0, x1) - width, Math.min(y0, y1) - width,
                    Math.max(x0, x1) + width, Math.max(y0, y1) + width, (x, y) -> {
                        double dx = x1 - x0;
                        double dy = y1 - y0;
                        double fraction = Math.max(0, Math.min(1, ((x - x0) * dx + (y - y0) * dy) / (dx * dx + dy * dy)));
                        double distance = Math.hypot(x - x0 - fraction * dx, y - y0 - fraction * dy);
                        return strength * Math.max(0, 1 - distance / width);
                    });
        }

        void flatBand(double west, double east, double south, double north) {
            paint(west, south, east, north, (x, y) -> x >= west && x < east && y >= south && y < north ? 1 : 0);
        }

        void broadRidge(double west, double east, double coreHalfWidth, double outerHalfWidth) {
            paint(west, -outerHalfWidth, east, outerHalfWidth, (x, y) -> x >= west && x <= east
                    ? Math.max(0, Math.min(1, (outerHalfWidth - Math.abs(y)) / (outerHalfWidth - coreHalfWidth)))
                    : 0);
        }

        private void paint(double west, double south, double east, double north, Signal signal) {
            for (int iy = (int) Math.floor(originY - north / pitch); iy <= (int) (originY - south / pitch); iy++) {
                for (int ix = (int) Math.floor(originX + west / pitch); ix <= (int) (originX + east / pitch); ix++) {
                    BufferedImage image = tiles.get(new ManagedTileAddress("all", "hot", zoom, ix / TILE, iy / TILE));
                    int pixel = (int) Math.round(255 * signal.value((ix + .5 - originX) * pitch,
                            (originY - iy - .5) * pitch));
                    int old = image.getRGB(ix % TILE, iy % TILE) & 255;
                    image.setRGB(ix % TILE, iy % TILE, Math.max(old, pixel) * 0x010101);
                }
            }
        }

        ReviewScanResult scan() {
            return scan(STANDARD);
        }

        ReviewScanResult scan(ReviewScanOptions options) {
            return scan(options, new HighwayGapDetector());
        }

        ReviewScanResult scan(ReviewScanOptions options, HighwayGapDetector detector) {
            return scan(options, detector, null);
        }

        ReviewScanResult scan(ReviewScanOptions options, HighwayGapDetector detector,
                java.util.function.Consumer<ReviewScanEvidence.RidgeEdge> evidence) {
            ScanSource source = nativeColour == null ? source(zoom) : new ScanSource(
                    new ReviewScanInput.FeatureScope("strava", "global-heatmap", "all"),
                    new ManagedTileGeneration(1), nativeColour, zoom);
            Area downloaded = box(-72, -69, 72, 69);
            downloaded.subtract(hole);
            Area unknownImagery = new Area();
            for (var address : unknown) {
                double south = lat((address.y() + 1) * TILE);
                double west = lon(address.x() * TILE);
                unknownImagery.add(new Area(new Rectangle2D.Double(west, south,
                        lon((address.x() + 1) * TILE) - west, lat(address.y() * TILE) - south)));
            }
            var outside = new ArrayList<ManagedTileAddress>();
            for (int i = 0; i < unpreparedTiles; i++) {
                var address = new ManagedTileAddress("all", "hot", zoom, tileX + 3 + 2 * i, tileY);
                outside.add(address);
                double west = lon(address.x() * TILE);
                double east = lon((address.x() + 1) * TILE);
                double south = lat((tileY + 1) * TILE);
                double north = lat(tileY * TILE);
                Area tile = new Area(new Rectangle2D.Double(west, south, east - west, north - south));
                if (!extraTilesPrepared) unknownImagery.add(tile);
                downloaded.add(tile);
            }
            unknownImagery.intersect(downloaded);
            Area assessable = new Area(downloaded);
            assessable.subtract(unknownImagery);
            var addresses = tiles.keySet().stream().sorted(reverseTiles
                    ? Comparator.comparingInt(ManagedTileAddress::x).thenComparingInt(ManagedTileAddress::y).reversed()
                    : Comparator.comparingInt(ManagedTileAddress::y).thenComparingInt(ManagedTileAddress::x)).toList();
            Map<ManagedTileAddress, TileIdentity> manifest = new LinkedHashMap<>();
            for (var address : addresses) {
                if (!unknown.contains(address)) {
                    manifest.put(address, new TileIdentity(source, address, "a".repeat(64)));
                }
            }
            if (extraTilesPrepared) {
                for (var address : outside) manifest.put(address, new TileIdentity(source, address, "a".repeat(64)));
            }
            Footprint empty = new Footprint(new Area());
            var eligible = new java.util.LinkedHashSet<>(addresses);
            eligible.addAll(outside);
            if (extraUnused != null) {
                eligible.add(extraUnused);
                manifest.put(extraUnused, new TileIdentity(source, extraUnused, "a".repeat(64)));
            }
            var input = new ReviewScanInput(source, options, new Footprint(downloaded), new Footprint(assessable),
                    new Footprint(unknownImagery), empty, empty, empty,
                    Optional.of(support == null ? HighwayGapDetector.comparisonSupport(options) : support),
                    roads, eligible, manifest, "synthetic");
            return detector.detect(input, this, new CancellationToken(), percent -> { }, evidence);
        }

        Area box(double west, double south, double east, double north) {
            double lon = lon(originX + west / pitch);
            double lat = lat(originY - south / pitch);
            return new Area(new Rectangle2D.Double(lon, lat,
                    lon(originX + east / pitch) - lon, lat(originY - north / pitch) - lat));
        }

        boolean contains(ReviewScanResult result, Coverage coverage, double x, double y) {
            Footprint footprint = result.coverage().getOrDefault(coverage, new Footprint(new Area()));
            return footprint.area().contains(lon(originX + x / pitch), lat(originY - y / pitch));
        }

        Optional<RidgeDecision> decision(ReviewScanResult result, double x, double y) {
            return result.ridges().nearest(lon(originX + x / pitch), lat(originY - y / pitch))
                    .map(ReviewScanResult.RidgeMeasurement::decision);
        }

        @Override public Optional<TileIdentity> identify(ScanSource source, ManagedTileAddress address, CancellationToken token) {
            throw new AssertionError("detect must read the frozen digest directly");
        }

        @Override public Optional<BufferedImage> read(TileIdentity identity, CancellationToken token) {
            readCalls++;
            var address = identity.address();
            boolean reread = readsByAddress.merge(address, 1, Integer::sum) > 1;
            if (cancelFirstRead || (cancelOnReread && reread)) token.cancel();
            return address.equals(changed) || (reread && address.equals(changedOnReread))
                    || !identity.sha256().equals("a".repeat(64))
                    ? Optional.empty() : Optional.of(tiles.getOrDefault(address, blank));
        }

        private static ScanSource source(int zoom) {
            return new ScanSource(new ReviewScanInput.FeatureScope("synthetic", "review", "all"),
                    new ManagedTileGeneration(1), "hot", zoom);
        }

        private double lon(double pixel) {
            return pixel / grid * 360 - 180;
        }

        private double lat(double pixel) {
            return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * pixel / grid))));
        }
    }

    @FunctionalInterface private interface Signal {
        double value(double x, double y);
    }
}
