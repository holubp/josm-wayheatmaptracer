package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.*;

class ReviewOsmEvidenceTest {
    @TempDir Path dir;
    @org.junit.jupiter.api.BeforeAll static void setup() {
        org.openstreetmap.josm.spi.preferences.Config.setPreferencesInstance(new org.openstreetmap.josm.spi.preferences.MemoryPreferences());
    }
    @Test void capturesDeletedBodiesAndComparesMovedWayAndLocalAddition() throws Exception {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(49, 16)); Node b = new Node(new LatLon(49.001, 16.001));
        data.addPrimitive(a); data.addPrimitive(b);
        Way w = new Way(); w.setNodes(List.of(a, b)); data.addPrimitive(w);
        Relation r = new Relation(); r.addMember(new RelationMember("part", w)); data.addPrimitive(r);
        r.setDeleted(true);
        var baseline = ReviewOsmEvidence.capture(data, dir.resolve("before.osm"));
        String xml = Files.readString(dir.resolve("before.osm"));
        assertTrue(xml.contains("ref='" + w.getUniqueId() + "'"));
        assertTrue(xml.contains("id='" + r.getUniqueId() + "'"));
        var parsed = org.openstreetmap.josm.io.OsmReader.parseDataSet(Files.newInputStream(dir.resolve("before.osm")), null);
        assertEquals(1, parsed.getRelations().size());
        assertTrue(parsed.getRelations().iterator().next().isDeleted());
        baseline.writeIncompleteJson(dir.resolve("sidecar.json"));
        assertTrue(Files.readString(dir.resolve("sidecar.json")).contains("way/" + w.getUniqueId() + "/part"));
        a.setCoor(new LatLon(49.0002, 16));
        Node added = new Node(new LatLon(49.002, 16.002)); data.addPrimitive(added);
        var current = ReviewOsmEvidence.capture(data, dir.resolve("after.osm"));
        var delta = ReviewOsmEvidence.compare(baseline, current);
        delta.writeJson(dir.resolve("delta.json"));
        String json = Files.readString(dir.resolve("delta.json"));
        assertTrue(json.contains("local_addition"));
        assertTrue(json.contains("geometry"));
        assertTrue(delta.extents().stream().anyMatch(e -> e.minLat() <= 49 && e.maxLat() >= 49.0002));
    }
    @Test void stripsOriginsAndDetectsTagsDeletionAndForeignData() throws Exception {
        DataSet data = new DataSet();
        data.addDataSource(new org.openstreetmap.josm.data.DataSource(new org.openstreetmap.josm.data.Bounds(49,16,49.01,16.01), "https://secret.invalid/token"));
        Node node = new Node(123, 1); node.setCoor(new LatLon(49,16)); data.addPrimitive(node);
        var before = ReviewOsmEvidence.capture(data,dir.resolve("one.osm"));
        assertFalse(Files.readString(dir.resolve("one.osm")).contains("secret.invalid"));
        node.put("highway", "crossing"); node.setDeleted(true);
        var after = ReviewOsmEvidence.capture(data,dir.resolve("two.osm"));
        var delta = ReviewOsmEvidence.compare(before,after); delta.writeJson(dir.resolve("changes.json"));
        String json = Files.readString(dir.resolve("changes.json"));
        assertTrue(json.contains("deletion")); assertTrue(json.contains("tags"));
        node.setOsmId(123, 2);
        var refreshed = ReviewOsmEvidence.capture(data,dir.resolve("refreshed.osm"));
        ReviewOsmEvidence.compare(after,refreshed).writeJson(dir.resolve("version.json"));
        assertTrue(Files.readString(dir.resolve("version.json")).contains("version_changed_origin_uncertain"));
        var other = ReviewOsmEvidence.capture(new DataSet(),dir.resolve("other.osm"));
        assertThrows(IllegalArgumentException.class, () -> ReviewOsmEvidence.compare(before,other));
    }
    @Test void recordsIncompleteReferencesInSidecar() throws Exception {
        DataSet data = new DataSet(); Node incomplete = new Node(456); data.addPrimitive(incomplete);
        Relation relation = new Relation(); relation.addMember(new RelationMember("missing", incomplete)); data.addPrimitive(relation);
        var snapshot = ReviewOsmEvidence.capture(data,dir.resolve("incomplete.osm"));
        snapshot.writeIncompleteJson(dir.resolve("incomplete.json"));
        assertTrue(Files.readString(dir.resolve("incomplete.json")).contains("456"));
        var parsed = org.openstreetmap.josm.io.OsmReader.parseDataSet(Files.newInputStream(dir.resolve("incomplete.osm")), null);
        assertNotNull(parsed);
        assertEquals(1, parsed.getRelations().size());
        assertTrue(parsed.getRelations().iterator().next().getMember(0).getMember().isIncomplete());
    }
    @Test void downloadedObjectsAndIndirectRelationsDoNotExpandEditExtents() throws Exception {
        DataSet data = new DataSet();
        Node node = new Node(10, 1); node.setCoor(new LatLon(49, 16)); data.addPrimitive(node);
        Node distant = new Node(11, 1); distant.setCoor(new LatLon(49.5, 16.5)); data.addPrimitive(distant);
        Way way = new Way(20, 1); way.setNodes(List.of(node, distant)); data.addPrimitive(way);
        Relation relation = new Relation(30, 1); relation.addMember(new RelationMember("route", way)); data.addPrimitive(relation);
        var before = ReviewOsmEvidence.capture(data, dir.resolve("priority-before.osm"));
        node.setCoor(new LatLon(49.0001, 16));
        Node downloaded = new Node(100, 1); downloaded.setCoor(new LatLon(60, 30)); data.addPrimitive(downloaded);
        var after = ReviewOsmEvidence.capture(data, dir.resolve("priority-after.osm"));
        var delta = ReviewOsmEvidence.compare(before, after);
        assertFalse(delta.extents().isEmpty());
        assertTrue(delta.extents().stream().allMatch(e -> e.maxLat() < 50));
        delta.writeJson(dir.resolve("priority.json"));
        String json = Files.readString(dir.resolve("priority.json"));
        assertTrue(json.contains("positive_id_appearance_uncertain_download_or_import"));
        assertTrue(json.contains("member_geometry"));
    }
    @Test void longAndDatelineSegmentsDoNotAbortOrSpanWorld() throws Exception {
        DataSet data = new DataSet();
        var before = ReviewOsmEvidence.capture(data, dir.resolve("long-before.osm"));
        Node a = new Node(new LatLon(0, 179.999)); Node b = new Node(new LatLon(0, -179.999));
        Node c = new Node(new LatLon(60, -100));
        Node edge = new Node(new LatLon(0, 180));
        data.addPrimitive(a); data.addPrimitive(b); data.addPrimitive(c); data.addPrimitive(edge);
        Way way = new Way(); way.setNodes(List.of(a,edge,b,c)); data.addPrimitive(way);
        var delta = ReviewOsmEvidence.compare(before, ReviewOsmEvidence.capture(data, dir.resolve("long-after.osm")));
        assertTrue(delta.extents().size() <= 4096);
        assertTrue(delta.extents().stream().allMatch(e -> e.maxLon() - e.minLon() < .02));
        delta.writeJson(dir.resolve("long.json"));
        assertTrue(Files.readString(dir.resolve("long.json")).contains("extents_truncated\":true"));
    }

}
