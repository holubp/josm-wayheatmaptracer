package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import org.junit.jupiter.api.Test;

class ReviewScanSnapshotTest {
    @org.junit.jupiter.api.io.TempDir static java.nio.file.Path directory;
    @org.junit.jupiter.api.BeforeAll static void setup() {
        org.openstreetmap.josm.spi.preferences.Config.setPreferencesInstance(new org.openstreetmap.josm.spi.preferences.MemoryPreferences());
        org.openstreetmap.josm.spi.preferences.Config.setBaseDirectoriesProvider(new org.openstreetmap.josm.spi.preferences.IBaseDirectories() {
            public java.io.File getPreferencesDirectory(boolean create) { return directory.toFile(); }
            public java.io.File getUserDataDirectory(boolean create) { return directory.toFile(); }
            public java.io.File getCacheDirectory(boolean create) { return directory.toFile(); }
        });
        org.openstreetmap.josm.data.projection.ProjectionRegistry.setProjection(org.openstreetmap.josm.data.projection.Projections.getProjectionByCode("EPSG:3857"));
    }
    @Test void footprintCopiesGeometryAndPreservesHolesAndIslands() {
        Area geometry = new Area(new Rectangle2D.Double(0, 0, 4, 4));
        geometry.subtract(new Area(new Rectangle2D.Double(1, 1, 1, 1)));
        geometry.add(new Area(new Rectangle2D.Double(10, 0, 1, 1)));
        ReviewScanInput.Footprint footprint = new ReviewScanInput.Footprint(geometry);
        geometry.reset();
        Area copy = footprint.area();
        assertTrue(copy.contains(0.5, 0.5));
        assertFalse(copy.contains(1.5, 1.5));
        assertTrue(copy.contains(10.5, 0.5));
        copy.reset();
        assertTrue(footprint.area().contains(0.5, 0.5));
    }
    @Test void unknownContextIsNotAssessable() {
        var data = new org.openstreetmap.josm.data.osm.DataSet();
        data.addDataSource(new org.openstreetmap.josm.data.DataSource(new org.openstreetmap.josm.data.Bounds(0, 0, 0.01, 0.01), "test"));
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var result = ReviewScanSnapshot.capture(layer, source, new ReviewScanOptions(20, 10), new PreparedRasterReader() {
            public java.util.Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource s, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress a, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken c) { return java.util.Optional.empty(); }
            public java.util.Optional<java.awt.image.BufferedImage> read(ReviewScanInput.TileIdentity t, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken c) { return java.util.Optional.empty(); }
        }, new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken());
        assertFalse(result.downloaded().area().isEmpty());
        assertTrue(result.assessable().area().isEmpty());
        assertTrue(result.unknownOsm().area().contains(0.005, 0.005));
    }
    @Test void clipsToDownloadUnionWithHolesAndSeparateIslands() {
        var data = new org.openstreetmap.josm.data.osm.DataSet();
        addBounds(data, 0, 0, .01, .04); addBounds(data, .03, 0, .04, .04);
        addBounds(data, .01, 0, .03, .01); addBounds(data, .01, .03, .03, .04);
        addBounds(data, .1, .1, .11, .11);
        var result = capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertTrue(result.downloaded().area().contains(.005, .005));
        assertFalse(result.downloaded().area().contains(.02, .02));
        assertTrue(result.downloaded().area().contains(.105, .105));
        assertFalse(result.downloaded().area().contains(.07, .07));
        assertFalse(result.assessable().area().isEmpty());
    }
    @Test void keepsLocalAndHiddenWaysAndExcludesDeleted() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .02, .02);
        var a = new org.openstreetmap.josm.data.osm.Node(new org.openstreetmap.josm.data.coor.LatLon(.005, .005));
        var b = new org.openstreetmap.josm.data.osm.Node(new org.openstreetmap.josm.data.coor.LatLon(.006, .006));
        data.addPrimitive(a); data.addPrimitive(b);
        var way = new org.openstreetmap.josm.data.osm.Way(); way.put("highway", "path"); way.setNodes(java.util.List.of(a,b));
        data.addPrimitive(way); way.setDisabledState(true);
        var deleted = new org.openstreetmap.josm.data.osm.Way(); deleted.put("highway", "path"); deleted.setNodes(java.util.List.of(a,b));
        data.addPrimitive(deleted); deleted.setDeleted(true);
        var result = capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertEquals(1, result.highways().size()); assertEquals(way.getUniqueId(), result.highways().get(0).wayId());
        a.setCoor(new org.openstreetmap.josm.data.coor.LatLon(.007,.007));
        assertEquals(.005, result.highways().get(0).lat1());
    }
    @Test void recordsEndpointIdentityAndLegacyConstructorMeansUnknown() {
        var old = new ReviewScanInput.HighwaySegment(1, 0, 0, 0, 1, 1);
        assertTrue(old.endpoints().isEmpty());

        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .02, .02);
        var a = new org.openstreetmap.josm.data.osm.Node(new org.openstreetmap.josm.data.coor.LatLon(.005, .005));
        assertTrue(a.getUniqueId() < 0);
        var b = new org.openstreetmap.josm.data.osm.Node(102, 1);
        b.setCoor(new org.openstreetmap.josm.data.coor.LatLon(.006, .006));
        data.addPrimitive(a); data.addPrimitive(b);
        var way = new org.openstreetmap.josm.data.osm.Way(103, 1);
        way.put("highway", "path"); way.setNodes(java.util.List.of(a, b)); data.addPrimitive(way);
        var result = capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertEquals(java.util.Optional.of(new ReviewScanInput.EndpointIds(a.getUniqueId(), 102)),
                result.highways().get(0).endpoints());
    }
    @Test void readsOnlyTheBoundTileContent() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .002, .002);
        var reader = new BlankReader(); var result = capture(data, reader, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertFalse(result.tileManifest().isEmpty());
        var identity = result.tileManifest().values().iterator().next();
        reader.version = "b".repeat(64);
        assertTrue(reader.read(identity, new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken()).isEmpty());
        assertEquals("a".repeat(64), identity.sha256());
    }
    @Test void largeSparseFootprintDoesNotEnumerateItsBoundingBox() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .001, .001); addBounds(data, 30, 100, 30.001, 100.001);
        assertTrue(capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD).eligibleAddresses().size() < 20);
    }
    @Test void detachedScopeMatchesCaptureForHolesAndIslands() {
        var data = new org.openstreetmap.josm.data.osm.DataSet();
        addBounds(data, 0, 0, .01, .04); addBounds(data, .03, 0, .04, .04);
        addBounds(data, .01, 0, .03, .01); addBounds(data, .01, .03, .03, .04);
        addBounds(data, .1, .1, .11, .11);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var token = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken();
        var scope = ReviewScanSnapshot.captureScope(layer, source, token);
        var captured = ReviewScanSnapshot.capture(layer, source, new ReviewScanOptions(20,10), new BlankReader(), token);
        var difference = scope.downloaded().area(); difference.exclusiveOr(captured.downloaded().area());
        assertTrue(difference.isEmpty());
        assertFalse(scope.downloaded().area().contains(.02, .02));
        assertTrue(scope.downloaded().area().contains(.105, .105));
        assertEquals(captured.eligibleAddresses(), scope.eligibleAddresses());
        assertThrows(UnsupportedOperationException.class, () -> scope.eligibleAddresses().clear());
        scope.downloaded().area().reset();
        assertTrue(scope.downloaded().area().contains(.105, .105));
    }
    @Test void cancelledEmptyScopeDoesNotPublish() {
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(new org.openstreetmap.josm.data.osm.DataSet(), "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var token = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken(); token.cancel();
        assertThrows(java.util.concurrent.CancellationException.class, () -> ReviewScanSnapshot.captureScope(layer, source, token));
    }
    private static void addBounds(org.openstreetmap.josm.data.osm.DataSet d, double south, double west, double north, double east) {
        d.addDataSource(new org.openstreetmap.josm.data.DataSource(new org.openstreetmap.josm.data.Bounds(south,west,north,east), "test"));
    }
    private static ReviewScanInput capture(org.openstreetmap.josm.data.osm.DataSet data, PreparedRasterReader reader, ReviewScanSnapshot.OsmProvenance provenance) {
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        return ReviewScanSnapshot.capture(new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null), source, new ReviewScanOptions(20,10), reader, new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken(), provenance, new ReviewScanInput.ComparisonSupport(30));
    }
    private static class BlankReader implements PreparedRasterReader {
        String version = "a".repeat(64);
        public java.util.Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource source, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress address, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken token) { return java.util.Optional.of(new ReviewScanInput.TileIdentity(source,address,version)); }
        public java.util.Optional<java.awt.image.BufferedImage> read(ReviewScanInput.TileIdentity id, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken token) { return version.equals(id.sha256()) ? java.util.Optional.of(new java.awt.image.BufferedImage(1,1,java.awt.image.BufferedImage.TYPE_INT_ARGB)) : java.util.Optional.empty(); }
    }
    @Test void liveScopeClipsBeforeEnumerationAndKeepsDownloadHoles() {
        var data = new org.openstreetmap.josm.data.osm.DataSet();
        addBounds(data, -40, -100, 40, .004);
        addBounds(data, -40, .006, 40, 100);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var view = new ReviewScanInput.Footprint(new Area(new Rectangle2D.Double(0, 0, .01, .01)));
        var registration = new ReviewRasterRegistration("EPSG:3857", 0, 0);
        var token = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken();
        var scope = ReviewScanSnapshot.captureLiveScope(layer, source, view, registration, token);
        assertEquals(1, scope.eligibleAddresses().size());
        assertTrue(scope.downloaded().area().contains(.002, .005));
        assertFalse(scope.downloaded().area().contains(.005, .005));
        assertTrue(scope.downloaded().area().contains(.008, .005));
        assertFalse(scope.downloaded().area().contains(.02, .005));
        var oversized = new ReviewScanInput.Footprint(new Area(new Rectangle2D.Double(-50, -30, 100, 60)));
        assertThrows(ReviewScanSnapshot.CapacityException.class,
                () -> ReviewScanSnapshot.captureLiveScope(layer, source, oversized, registration, token));
    }

    @Test void liveDetectorUsesVerifiedImageAndFrameAndKeepsLocallyKnownCrossingRoads() {
        var data = new org.openstreetmap.josm.data.osm.DataSet();
        data.addDataSource(new org.openstreetmap.josm.data.DataSource(
                new org.openstreetmap.josm.data.Bounds(.002, .001, .008, .004), "https://api.openstreetmap.org"));
        data.addDataSource(new org.openstreetmap.josm.data.DataSource(
                new org.openstreetmap.josm.data.Bounds(.002, .006, .008, .009), "https://api.openstreetmap.org"));
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"),
                new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var address = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress("all", "hot", 15, 16384, 16383);
        var registration = new ReviewRasterRegistration("EPSG:3857", 25, -19);
        var tileBounds = ReviewScanSnapshot.tileBounds(address);
        var tileFootprint = new ReviewScanInput.Footprint(registration.toMap(new Area(tileBounds)));
        var view = new ReviewScanInput.Footprint(new Area(new Rectangle2D.Double(.001, .002, .008, .006)));
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        var coverage = new ReviewOsmCoverage(() -> "https://api.openstreetmap.org", (server, request, token) -> {
            requests.incrementAndGet();
            var response = new org.openstreetmap.josm.data.osm.DataSet();
            // The western request succeeds, while the eastern answer covers no requested area.
            if (request.getMinLon() < .005) response.addDataSource(new org.openstreetmap.josm.data.DataSource(request, null));
            return response;
        });
        var token = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken();
        var initial = coverage.verify(coverage.plan(layer, view, token), token);
        assertTrue(coverage.accept(layer, initial, token));
        var identity = new ReviewScanInput.TileIdentity(source, address, "a".repeat(64));
        var tile = new ReviewScanSnapshot.DisplayTile(identity, tileFootprint);
        var image = new java.awt.image.BufferedImage(512, 512, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int x = 70; x <= 370; x++) {
            if (x > 132 && x < 296) continue;
            image.setRGB(x, 300, 0xFFFFFF);
            image.setRGB(x, 299, 0x404040);
            image.setRGB(x, 301, 0x404040);
        }
        var reader = new BlankReader() {
            @Override
            public java.util.Optional<java.awt.image.BufferedImage> read(ReviewScanInput.TileIdentity id,
                    org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken cancellation) {
                return id.equals(identity) ? java.util.Optional.of(image) : java.util.Optional.empty();
            }
        };
        var options = new ReviewScanOptions(25, 7);
        var support = HighwayGapDetector.comparisonSupport(options);
        var input = ReviewScanSnapshot.captureLive(layer, source, view, registration, java.util.List.of(tile),
                options, coverage.coverage(layer, token), reader, token, support);
        var centre = input.priorityCentre().orElseThrow();
        var mappedCentre = registration.toMap(new org.openstreetmap.josm.data.coor.LatLon(centre.lat(), centre.lon()));
        assertEquals(.005, mappedCentre.lon(), 1e-10);
        assertEquals(.005, mappedCentre.lat(), 1e-10);
        assertTrue(registration.toMap(input.unknownOsm().area()).contains(.007, .005));
        var found = registration.toMap(new HighwayGapDetector().detect(input, reader, token));
        assertEquals(1, found.areas().size());
        var first = found.areas().get(0);
        assertTrue(first.footprint().area().getBounds2D().getMaxX() < .004);
        assertTrue(first.reasons().contains(ReviewArea.Reason.MISSING_WAY));
        var point = first.portions().get(0).points().get(0);
        assertTrue(found.explain(point.lon(), point.lat(), options).startsWith("Missing way."));
        assertTrue(found.explain(.007, .005, options).contains("Verify OSM coverage"));
        double paintedLatitude = registration.toMap(new org.openstreetmap.josm.data.coor.LatLon(
                tileBounds.getMaxY() - 300.5 * tileBounds.getHeight() / 512, .002)).lat();
        assertEquals(paintedLatitude, point.lat(), .00004);
        assertEquals(2, requests.get());

        // The mapped track is two ground metres from the registered ridge at this latitude.
        // Both nodes lie outside the verification query and viewport, so the map response
        // can omit the track even though the editor already has it.
        double trackLatitude = paintedLatitude + Math.toDegrees(2 / 6_378_137d);
        var start = new org.openstreetmap.josm.data.osm.Node(new org.openstreetmap.josm.data.coor.LatLon(trackLatitude, 0));
        var end = new org.openstreetmap.josm.data.osm.Node(new org.openstreetmap.josm.data.coor.LatLon(trackLatitude, .010));
        var track = new org.openstreetmap.josm.data.osm.Way(500, 1);
        track.setNodes(java.util.List.of(start, end));
        track.put("highway", "track");
        track.setDisabledState(true);
        data.addPrimitiveRecursive(track);

        // A separate local incomplete highway near the edge invalidates just its known neighbourhood.
        var partial = new org.openstreetmap.josm.data.osm.Node(900);
        partial.setCoor(new org.openstreetmap.josm.data.coor.LatLon(.006, .0014));
        var complete = new org.openstreetmap.josm.data.osm.Node(new org.openstreetmap.josm.data.coor.LatLon(.006, .0018));
        var partialWay = new org.openstreetmap.josm.data.osm.Way();
        partialWay.put("highway", "path");
        partialWay.setNodes(java.util.List.of(partial, complete));
        data.addPrimitiveRecursive(partialWay);

        assertTrue(coverage.coverage(layer, token).verified().area().isEmpty());
        assertTrue(coverage.accept(layer, coverage.verify(coverage.plan(layer, view, token), token), token));
        var rescanned = ReviewScanSnapshot.captureLive(layer, source, view, registration, java.util.List.of(tile),
                options, coverage.coverage(layer, token), reader, token, support);
        var registeredTrack = rescanned.highways().stream().filter(segment -> segment.wayId() == track.getUniqueId())
                .findFirst().orElseThrow();
        assertEquals(java.util.Optional.of(new ReviewScanInput.EndpointIds(start.getUniqueId(), end.getUniqueId())),
                registeredTrack.endpoints());
        var registeredStart = registration.toRaster(start.getCoor());
        assertEquals(registeredStart.lon(), registeredTrack.lon1(), 1e-12);
        assertEquals(registeredStart.lat(), registeredTrack.lat1(), 1e-12);
        assertEquals(java.util.List.of(track.getUniqueId()),
                rescanned.highways().stream().map(ReviewScanInput.HighwaySegment::wayId).toList());
        assertTrue(registration.toMap(rescanned.unknownOsm().area()).contains(.0016, .006));
        assertTrue(registration.toMap(rescanned.assessable().area()).contains(.0025, .006));
        var afterTrack = registration.toMap(new HighwayGapDetector().detect(rescanned, reader, token));
        assertTrue(afterTrack.coverage().get(ReviewScanResult.Coverage.ASSESSED).area().contains(.0025, paintedLatitude));
        assertTrue(afterTrack.areas().isEmpty());
        assertTrue(afterTrack.explain(point.lon(), point.lat(), options).contains("follows a mapped highway"));
        assertEquals(4, requests.get());
    }

    @Test void scanPriorityUsesProjectedCentreRatherThanAverageLatitude() {
        var registration = new ReviewRasterRegistration("EPSG:3857", 25, -19);
        var viewport = new Rectangle2D.Double(10, 50, .2, .1);
        var nativeCentre = registration.rasterViewCentre(viewport);
        var mapped = registration.toMap(new org.openstreetmap.josm.data.coor.LatLon(nativeCentre.lat(), nativeCentre.lon()));
        assertEquals(10.1, mapped.lon(), 1e-10);
        assertEquals(50.05002604617205, mapped.lat(), 1e-10);
    }

    @Test void refusesHugeFootprintWithoutUnboundedEnumeration() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, -40, -100, 40, 100);
        assertThrows(ReviewScanSnapshot.CapacityException.class, () -> capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        assertThrows(ReviewScanSnapshot.CapacityException.class, () -> ReviewScanSnapshot.captureScope(layer, source, new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken()));
    }
    @Test void missingImageryIsNotAssessable() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .01, .03);
        var reader = new BlankReader() {
            @Override public java.util.Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource source, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress address, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken token) {
                return address.x() % 2 == 0 ? super.identify(source,address,token) : java.util.Optional.empty();
            }
        };
        var result = capture(data, reader, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertFalse(result.unknownImagery().area().isEmpty());
        var overlap = result.assessable().area(); overlap.intersect(result.unknownImagery().area()); assertTrue(overlap.isEmpty());
    }
    @Test void incompleteGeometryCannotBeAssessed() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .01, .01);
        var node = new org.openstreetmap.josm.data.osm.Node(123);
        var known = new org.openstreetmap.josm.data.osm.Node(new org.openstreetmap.josm.data.coor.LatLon(.005,.005));
        data.addPrimitive(node); data.addPrimitive(known);
        var way = new org.openstreetmap.josm.data.osm.Way(); way.put("highway","path"); way.setNodes(java.util.List.of(node,known)); data.addPrimitive(way);
        var result = capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertTrue(result.assessable().area().isEmpty()); assertFalse(result.unknownOsm().area().isEmpty());
    }
    @Test void locatedIncompleteSegmentOnlyAffectsItsNeighbourhood() {
        var data = new org.openstreetmap.josm.data.osm.DataSet();
        addBounds(data, 0, 0, .01, .01); addBounds(data, .1, .1, .11, .11);
        var node = new org.openstreetmap.josm.data.osm.Node(123);
        node.setCoor(new org.openstreetmap.josm.data.coor.LatLon(.005, .005));
        assertTrue(node.isIncomplete());
        var known = new org.openstreetmap.josm.data.osm.Node(new org.openstreetmap.josm.data.coor.LatLon(.005, .006));
        data.addPrimitive(node); data.addPrimitive(known);
        var way = new org.openstreetmap.josm.data.osm.Way(); way.put("highway", "path"); way.setNodes(java.util.List.of(node, known)); data.addPrimitive(way);
        var result = capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertFalse(result.assessable().area().contains(.0055, .005));
        assertTrue(result.assessable().area().contains(.105, .105));
        assertTrue(result.assessable().area().contains(.002, .002));
        assertTrue(result.assessable().area().contains(.0055, .00545)); // About 50 m away: one 30 m halo, not two.
        assertTrue(result.unknownOsm().area().contains(.0055, .005));
        var overlap = result.unknownOsm().area(); overlap.intersect(result.boundaryMargin().area());
        assertTrue(overlap.isEmpty());
    }
    @Test void distantHighLatitudeIslandDoesNotOverErodeLowLatitudeIsland() {
        var data = new org.openstreetmap.josm.data.osm.DataSet();
        addBounds(data, 0, 0, .01, .01); addBounds(data, 80, 100, 80.01, 100.01);
        var result = capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertTrue(result.assessable().area().contains(.0005, .005));
    }
    @Test void incompleteGeometryChangesTheFrozenRevision() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .01, .01);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var options = new ReviewScanOptions(20,10); var reader = new BlankReader(); var token = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken();
        var before = ReviewScanSnapshot.capture(layer, source, options, reader, token, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        var unknown = new org.openstreetmap.josm.data.osm.Way(123); data.addPrimitive(unknown);
        var after = ReviewScanSnapshot.capture(layer, source, options, reader, token, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertNotEquals(before.layerRevision(), after.layerRevision());
    }
    @Test void revisionCanBeCheckedWithoutReadingImageryAndBindsProvenance() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .01, .01);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var reader = new BlankReader() {
            @Override public java.util.Optional<java.awt.image.BufferedImage> read(ReviewScanInput.TileIdentity id, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken token) { throw new AssertionError("capture decoded imagery"); }
        };
        var result = ReviewScanSnapshot.capture(layer, source, new ReviewScanOptions(20,10), reader, new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertEquals(result.layerRevision(), ReviewScanSnapshot.revision(layer, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
        assertNotEquals(result.layerRevision(), ReviewScanSnapshot.revision(layer, ReviewScanSnapshot.OsmProvenance.UNKNOWN));
    }
    @Test void revisionChangesWhenAdditionalIncompleteGeometryAppears() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .01, .01);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        data.addPrimitive(new org.openstreetmap.josm.data.osm.Way(123));
        String first = ReviewScanSnapshot.revision(layer, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        data.addPrimitive(new org.openstreetmap.josm.data.osm.Way(124));
        assertNotEquals(first, ReviewScanSnapshot.revision(layer, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
    }
    @Test void topologyOnlyNodeReplacementChangesRevision() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .01, .01);
        var first = new org.openstreetmap.josm.data.osm.Node(201, 1);
        first.setCoor(new org.openstreetmap.josm.data.coor.LatLon(.002, .002));
        var second = new org.openstreetmap.josm.data.osm.Node(202, 1);
        second.setCoor(new org.openstreetmap.josm.data.coor.LatLon(.008, .008));
        var replacement = new org.openstreetmap.josm.data.osm.Node(203, 1);
        replacement.setCoor(second.getCoor());
        data.addPrimitive(first); data.addPrimitive(second); data.addPrimitive(replacement);
        var way = new org.openstreetmap.josm.data.osm.Way(204, 1);
        way.put("highway", "path"); way.setNodes(java.util.List.of(first, second)); data.addPrimitive(way);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        String before = ReviewScanSnapshot.revision(layer, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        way.setNodes(java.util.List.of(first, replacement));
        assertNotEquals(before, ReviewScanSnapshot.revision(layer, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD));
    }
    @Test void cancelledEmptyScanDoesNotPublish() {
        var data = new org.openstreetmap.josm.data.osm.DataSet();
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var token = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken(); token.cancel();
        assertThrows(java.util.concurrent.CancellationException.class, () -> ReviewScanSnapshot.capture(layer, source, new ReviewScanOptions(20,10), new BlankReader(), token));
    }
    @Test void fixedDetectorSupportMakesCoverageIndependentOfMinimumLength() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .01, .01);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var token = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken(); var support = new ReviewScanInput.ComparisonSupport(30);
        var shortResult = ReviewScanSnapshot.capture(layer, source, new ReviewScanOptions(20,10), new BlankReader(), token, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD, support);
        var longResult = ReviewScanSnapshot.capture(layer, source, new ReviewScanOptions(200,10), new BlankReader(), token, ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD, support);
        var difference = shortResult.assessable().area(); difference.exclusiveOr(longResult.assessable().area()); assertTrue(difference.isEmpty());
        assertFalse(shortResult.assessable().area().isEmpty());
    }
    @Test void missingSupportRemainsUnassessed() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, 0, 0, .01, .01);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var missing = ReviewScanSnapshot.capture(layer, source, new ReviewScanOptions(20,10), new BlankReader(), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertTrue(missing.assessable().area().isEmpty()); assertFalse(missing.unknownSupport().area().isEmpty()); assertTrue(missing.comparisonSupport().isEmpty());
    }
    @Test void parsedRelationOnlyPlaceholderDoesNotPoisonCompleteDownload() throws Exception {
        String xml = "<osm version='0.6'><bounds minlat='0' minlon='0' maxlat='0.01' maxlon='0.01'/>" +
                "<relation id='1' version='1'><member type='way' ref='123' role='outer'/><tag k='type' v='multipolygon'/></relation></osm>";
        var data = org.openstreetmap.josm.io.OsmReader.parseDataSet(new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)), org.openstreetmap.josm.gui.progress.NullProgressMonitor.INSTANCE);
        var result = capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.COMPLETE_DOWNLOAD);
        assertTrue(result.unknownOsm().area().isEmpty()); assertFalse(result.assessable().area().isEmpty());
        var unknown = capture(data, new BlankReader(), ReviewScanSnapshot.OsmProvenance.UNKNOWN);
        assertFalse(unknown.unknownOsm().area().isEmpty());
    }
    @Test void sourceNormalizesComponentsLikeAddress() {
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", " RIDE "), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), " HOT ", 15);
        assertEquals("ride", source.scope().activity()); assertEquals("hot", source.palette());
    }
    @Test void cancellationDuringLastIdentificationCannotPublish() {
        var data = new org.openstreetmap.josm.data.osm.DataSet(); addBounds(data, .001, .001, .002, .002);
        var token = new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken();
        var reader = new BlankReader() {
            @Override public java.util.Optional<ReviewScanInput.TileIdentity> identify(ReviewScanInput.ScanSource source, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress address, org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken t) { var id = super.identify(source,address,t); t.cancel(); return id; }
        };
        var source = new ReviewScanInput.ScanSource(new ReviewScanInput.FeatureScope("test", "heatmap", "all"), new org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration(1), "hot", 15);
        var layer = new org.openstreetmap.josm.gui.layer.OsmDataLayer(data, "test", null);
        assertThrows(java.util.concurrent.CancellationException.class, () -> ReviewScanSnapshot.capture(layer, source, new ReviewScanOptions(20,10), reader, token));
    }
}
