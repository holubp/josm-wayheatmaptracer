package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.json.Json;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.Failure;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController.ScanState;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewArea.GeographicPoint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.FeatureScope;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.HighwaySegment;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.ScanSource;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.TileIdentity;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanResult.Coverage;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;

class ReviewScanEvidenceTest {
    @TempDir Path directory;

    @Test void comparisonHighwaysRecordPairedEndpointIdentity() throws Exception {
        Path published = directory.resolve("topology-scan");
        var source = new ScanSource(new FeatureScope("fixture", "heatmap", "ride"),
                new ManagedTileGeneration(1), "hot", 15);
        var empty = new Footprint(new Area());
        var tile = new ManagedTileAddress("ride", "hot", 15, 16384, 16384);
        var input = new ReviewScanInput(source, new ReviewScanOptions(20, 6), empty, empty, empty, empty,
                empty, empty, Optional.empty(),
                List.of(new HighwaySegment(431, 0, .001, .002, .003, .004,
                        Optional.of(new ReviewScanInput.EndpointIds(-11, 12)))),
                Set.of(tile), Map.of(), "synthetic");
        try (var evidence = new ReviewScanEvidence(published, new CancellationToken())) {
            evidence.input(input);
        }
        try (var reader = Json.createReader(Files.newInputStream(published.resolve("comparison-highways.json")))) {
            var segment = reader.readArray().getJsonObject(0);
            assertEquals(-11, segment.getJsonNumber("fromNodeId").longValue());
            assertEquals(12, segment.getJsonNumber("toNodeId").longValue());
        }
    }

    @Test void cappedAdditiveFieldsLeaveLegacyFindingAndHighwayArtifactsReadable() throws Exception {
        Path legacy = directory.resolve("legacy");
        Path enriched = directory.resolve("enriched");
        writeDecisionArtifacts(legacy, Map.of(), false);
        writeDecisionArtifacts(enriched, Map.of(), true);

        var names = List.of("comparison-highways.json", "detector-result.json", "map-result.json");
        var caps = new java.util.HashMap<String, Long>();
        for (String name : names) {
            long legacyBytes = Files.size(legacy.resolve(name));
            assertTrue(Files.size(enriched.resolve(name)) > legacyBytes, name);
            caps.put(name, legacyBytes);
        }
        try (var reader = Json.createReader(Files.newInputStream(enriched.resolve("map-result.json")))) {
            var second = reader.readObject().getJsonArray("findings").getJsonObject(0)
                    .getJsonArray("portions").getJsonObject(1);
            var original = second.getJsonObject("originalReference");
            assertEquals(1, original.getInt("row"));
            assertEquals(2, original.getInt("part"));
            assertEquals("NO_COMPATIBLE_ROAD", second.getJsonObject("roadDecision").getString("rule"));
        }

        Path capped = directory.resolve("legacy-fits");
        writeDecisionArtifacts(capped, caps, true);
        for (String name : names) assertEquals(-1, Files.mismatch(legacy.resolve(name), capped.resolve(name)), name);
        try (var reader = Json.createReader(Files.newInputStream(capped.resolve("comparison-highways.json")))) {
            var highways = reader.readArray();
            assertEquals(2, highways.size());
            var second = highways.getJsonObject(1);
            assertEquals(431, second.getInt("wayId"));
            assertEquals(5, second.getInt("segmentIndex"));
            assertEquals(.003, second.getJsonArray("from").getJsonNumber(0).doubleValue());
            assertFalse(second.containsKey("fromNodeId"));
        }
        try (var reader = Json.createReader(Files.newInputStream(capped.resolve("artifact-status.json")))) {
            var catalog = reader.readObject();
            assertEquals("detector-result.json", catalog.getString("nativeFindingAuthority"));
            assertEquals("map-result.json", catalog.getString("mapFindingAuthority"));
            for (String name : names) {
                assertEquals("complete", catalog.getJsonObject("artifacts").getString(name));
                assertEquals("omitted-byte-limit", catalog.getJsonObject("additiveDetails").getString(name));
            }
        }

        caps.replaceAll((name, size) -> size - 1);
        Path oversized = directory.resolve("neither-fits");
        writeDecisionArtifacts(oversized, caps, true);
        try (var reader = Json.createReader(Files.newInputStream(oversized.resolve("artifact-status.json")))) {
            var catalog = reader.readObject();
            assertFalse(catalog.containsKey("additiveDetails"));
            for (String name : names) {
                assertFalse(Files.exists(oversized.resolve(name)));
                assertEquals("omitted-byte-limit", catalog.getJsonObject("artifacts").getString(name));
            }
        }
    }

    private static void writeDecisionArtifacts(Path published, Map<String, Long> caps, boolean enriched) throws Exception {
        var source = new ScanSource(new FeatureScope("fixture", "heatmap", "ride"),
                new ManagedTileGeneration(1), "hot", 15);
        var footprint = new Footprint(new Area(new Rectangle2D.Double(0, -.01, .01, .01)));
        var empty = new Footprint(new Area());
        var first = new GeographicPoint(.001, -.003);
        var last = new GeographicPoint(.003, -.003);
        var secondEnd = new GeographicPoint(.004, -.003);
        Optional<ReviewScanInput.EndpointIds> firstEndpoints = enriched
                ? Optional.of(new ReviewScanInput.EndpointIds(-11, 12)) : Optional.empty();
        Optional<ReviewScanInput.EndpointIds> lastEndpoints = enriched
                ? Optional.of(new ReviewScanInput.EndpointIds(12, 13)) : Optional.empty();
        var input = new ReviewScanInput(source, new ReviewScanOptions(20, 6), footprint, footprint, empty, empty,
                empty, empty, Optional.empty(), List.of(
                        new HighwaySegment(431, 4, first.lon(), first.lat(), last.lon(), last.lat(), firstEndpoints),
                        new HighwaySegment(431, 5, last.lon(), last.lat(), secondEnd.lon(), secondEnd.lat(), lastEndpoints)),
                Set.of(), Map.of(), "synthetic");
        var decision = new ReviewArea.DecisionSummary(1, 2, "NO_COMPATIBLE_ROAD", java.util.OptionalLong.empty(),
                java.util.OptionalDouble.empty(), java.util.OptionalDouble.empty(), java.util.OptionalDouble.empty(),
                java.util.OptionalDouble.empty());
        var comparison = new ReviewArea.RoadComparison(30, 2, 0, 0, Optional.empty(), Optional.of(decision));
        var portions = List.of(
                new ReviewArea.SupportedPortion(ReviewArea.Reason.MISSING_WAY, 30, List.of(first, last), footprint),
                new ReviewArea.SupportedPortion(ReviewArea.Reason.MISSING_WAY, 30, List.of(last, secondEnd), footprint,
                        enriched ? Optional.of(comparison) : Optional.empty()));
        var result = new ReviewScanResult(List.of(new ReviewArea(footprint, portions)), Map.of(Coverage.ASSESSED, footprint));
        try (var evidence = new ReviewScanEvidence(published, new CancellationToken(), caps)) {
            evidence.input(input);
            evidence.nativeResult(result);
            evidence.mapResult(result, source.scope());
        }
    }

    @Test void additiveDetailsAreBoundedAndLeaveLegacyCsvReadable() throws Exception {
        Path published = directory.resolve("detail-scan");
        var p = new GeographicPoint(.001, -.003);
        var detail = new ReviewScanEvidence.RidgeDetail(17, ReviewArea.DecisionRule.FINITE_ROAD_OVERLAP,
                java.util.OptionalDouble.of(12.5), java.util.OptionalLong.of(42), null);
        try (var evidence = new ReviewScanEvidence(published, new CancellationToken())) {
            for (int i = 0; i < 5000; i++) evidence.ridge(new ReviewScanEvidence.RidgeEdge(
                    p, p, true, 1, "MATCHED", 1, null, detail));
        }
        try (var reader = Json.createReader(Files.newInputStream(published.resolve("ridge-details.json")))) {
            var json = reader.readObject();
            assertTrue(json.getBoolean("truncated"));
            assertEquals(4096, json.getJsonArray("edges").size());
            var first = json.getJsonArray("edges").getJsonObject(0);
            assertEquals(1, first.getInt("csvDataRow"));
            assertEquals(17, first.getInt("originalEdge"));
            assertEquals("FINITE_ROAD_OVERLAP", first.getString("rule"));
            assertEquals(42, first.getInt("explainingWay"));
            assertFalse(first.containsKey("comparisonCandidate"));
        }
        assertTrue(Files.readAllLines(published.resolve("ridges.csv")).stream()
                .allMatch(row -> row.split(",", -1).length == 13));
        try (var reader = Json.createReader(Files.newInputStream(published.resolve("artifact-status.json")))) {
            assertEquals("truncated-row-limit", reader.readObject().getJsonObject("artifacts").getString("ridge-details.json"));
        }
    }

    @Test void optionalRidgeDetailsShareTheLegacyCsvBudget() throws Exception {
        var p = new GeographicPoint(.001, -.003);
        var q = new GeographicPoint(.004, -.003);
        var footprint = new Footprint(new Area(new Rectangle2D.Double(0, -.01, .01, .01)));
        var area = new ReviewArea(footprint, List.of(new ReviewArea.SupportedPortion(
                ReviewArea.Reason.MISSING_WAY, 30, List.of(p, q), footprint)));
        var result = new ReviewScanResult(List.of(area), Map.of(Coverage.ASSESSED, footprint));
        var detail = new ReviewScanEvidence.RidgeDetail(1, ReviewArea.DecisionRule.BROAD_ROAD_CORE,
                java.util.OptionalDouble.of(9), java.util.OptionalLong.of(42), null,
                new ReviewScanEvidence.BandProfile(.92, 1, .2), new ReviewScanEvidence.ValleyProfile(.1, .15, .75),
                new ReviewScanEvidence.JunctionCheck(ReviewScanEvidence.JunctionOutcome.AMBIGUOUS, 3,
                        3, 1, 2, 1, 1));
        var row = new ReviewScanEvidence.RidgeEdge(p, q, true, 30, "SHADOWED", 30, null, detail);
        Path full = directory.resolve("full-ridge-budget");
        try (var evidence = new ReviewScanEvidence(full, new CancellationToken())) {
            evidence.ridge(row);
            evidence.nativeResult(result);
        }
        try (var reader = Json.createReader(Files.newInputStream(full.resolve("ridge-details.json")))) {
            var edge = reader.readObject().getJsonArray("edges").getJsonObject(0);
            assertEquals(.92, edge.getJsonObject("bandProfile").getJsonNumber("minimumCoreIntensity").doubleValue());
            assertEquals(.75, edge.getJsonObject("valleyProfile").getJsonNumber("sampledLowSpanSourcePixels").doubleValue());
            assertEquals(1, edge.getJsonObject("junctionCheck").getInt("matchingAlternativesAtLeast"));
        }

        long csvBytes = Files.size(full.resolve("ridges.csv"));
        Path capped = directory.resolve("capped-ridge-budget");
        var cappedEvidence = new ReviewScanEvidence(capped, new CancellationToken(), Map.of("ridges.csv", csvBytes));
        var bufferField = ReviewScanEvidence.class.getDeclaredField("ridgeDetails");
        bufferField.setAccessible(true);
        var buffer = (List<?>) bufferField.get(cappedEvidence);
        try (cappedEvidence) {
            cappedEvidence.ridge(row);
            cappedEvidence.nativeResult(result);
            assertEquals(1, buffer.size());
        }
        assertTrue(buffer.isEmpty());
        assertEquals(-1, Files.mismatch(full.resolve("ridges.csv"), capped.resolve("ridges.csv")));
        assertEquals(-1, Files.mismatch(full.resolve("detector-result.json"), capped.resolve("detector-result.json")));
        assertFalse(Files.exists(capped.resolve("ridge-details.json")));
        try (var reader = Json.createReader(Files.newInputStream(capped.resolve("artifact-status.json")))) {
            var artifacts = reader.readObject().getJsonObject("artifacts");
            assertEquals("complete", artifacts.getString("ridges.csv"));
            assertEquals("omitted-byte-limit", artifacts.getString("ridge-details.json"));
        }
    }

    @Test void detailLimitsLeaveCompleteUnfilteredResultAndImageryManifest() throws Exception {
        Path published = directory.resolve("scan");
        var tile = new ManagedTileAddress("ride", "hot", 15, 16384, 16384);
        var source = new ScanSource(new FeatureScope("fixture", "heatmap", "ride"), new ManagedTileGeneration(1), "hot", 15);
        var identity = new TileIdentity(source, tile, "b".repeat(64));
        var assessed = new Footprint(new Area(new Rectangle2D.Double(0, -0.01, 0.01, 0.01)));
        var empty = new Footprint(new Area());
        var first = new GeographicPoint(.001, -.003);
        var second = new GeographicPoint(.004, -.003);
        var input = new ReviewScanInput(source, new ReviewScanOptions(20, 6), assessed, assessed,
                empty, empty, empty, empty, Optional.empty(),
                List.of(new HighwaySegment(431, 0, first.lon(), first.lat(), second.lon(), second.lat())),
                Set.of(tile), Map.of(tile, identity), "synthetic");
        var finding = new ReviewArea(assessed, List.of(new ReviewArea.SupportedPortion(
                ReviewArea.Reason.MISSING_WAY, 30, List.of(first, second), assessed)));
        var result = new ReviewScanResult(List.of(finding), Map.of(Coverage.ASSESSED, assessed));
        var evidence = new ReviewScanEvidence(published, new CancellationToken(),
                Map.of("ridges.csv", 270L, "comparison-highways.json", 10L, "detector-result.json", 12L));
        try (evidence) {
            var edge = new ReviewScanEvidence.RidgeEdge(first, second, true, 30, "MISSING", 30, null);
            for (int i = 0; i < 10; i++) evidence.ridge(edge);
            evidence.input(input);
            evidence.nativeResult(result);
            evidence.mapResult(result, source.scope());
            evidence.summary(new ReviewRasterRegistration("EPSG:3857", 0, 0), assessed,
                    ScanState.COMPLETE, Failure.NONE);
            assertFalse(Files.exists(published));
        }
        assertTrue(evidence.written());
        try (var reader = Json.createReader(Files.newInputStream(published.resolve("map-result.json")))) {
            var mapped = reader.readObject();
            assertEquals(1, mapped.getJsonArray("findings").size());
            assertEquals(1, mapped.getJsonObject("coverage").getJsonArray("ASSESSED").size());
        }
        try (var reader = Json.createReader(Files.newInputStream(published.resolve("tiles.json")))) {
            assertEquals(identity.sha256(), reader.readArray().getJsonObject(0).getString("identifiedSha256"));
        }
        try (var reader = Json.createReader(Files.newInputStream(published.resolve("artifact-status.json")))) {
            var statuses = reader.readObject().getJsonObject("artifacts");
            assertEquals("truncated-byte-limit", statuses.getString("ridges.csv"));
            assertEquals("omitted-byte-limit", statuses.getString("comparison-highways.json"));
            assertEquals("omitted-byte-limit", statuses.getString("detector-result.json"));
            assertEquals("complete", statuses.getString("map-result.json"));
        }
        assertFalse(Files.exists(published.resolve("comparison-highways.json")));
        assertFalse(Files.exists(published.resolve("detector-result.json")));
        var ridgeRows = Files.readAllLines(published.resolve("ridges.csv"));
        assertTrue(ridgeRows.size() > 1 && ridgeRows.size() < 11);
        assertTrue(ridgeRows.stream().allMatch(row -> row.split(",", -1).length == 13));
        try (var files = Files.walk(directory)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".")));
        }
    }
}
