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
