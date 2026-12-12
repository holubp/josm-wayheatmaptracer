package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.actions.downloadtasks.DownloadOsmTask;
import org.openstreetmap.josm.actions.downloadtasks.DownloadParams;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DataSourceChangeEvent;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanInput.Footprint;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.spi.preferences.MemoryPreferences;

class ReviewOsmCoverageTest {
    private static final String API = "https://api.openstreetmap.org";

    @org.junit.jupiter.api.io.TempDir static java.nio.file.Path directory;

    @BeforeAll static void setup() {
        Config.setBaseDirectoriesProvider(new org.openstreetmap.josm.spi.preferences.IBaseDirectories() {
            public java.io.File getPreferencesDirectory(boolean create) { return directory.toFile(); }
            public java.io.File getUserDataDirectory(boolean create) { return directory.toFile(); }
            public java.io.File getCacheDirectory(boolean create) { return directory.toFile(); }
        });
        Config.setPreferencesInstance(new MemoryPreferences());
        Config.setUrlsProvider(org.openstreetmap.josm.data.preferences.JosmUrls.getInstance());
        org.openstreetmap.josm.tools.HttpClient.setFactory(org.openstreetmap.josm.tools.Http1Client::new);
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    @Test void autoCheckReusesOnlyCheckedDownloadsForThisDatasetRevisionAndApi() {
        var left = new Bounds(0, 0, .01, .01);
        var right = new Bounds(0, .02, .01, .03);
        var data = new DataSet();
        data.addDataSource(new DataSource(left, API));
        data.addDataSource(new DataSource(right, null));
        var layer = new OsmDataLayer(data, "open map", null);
        var server = new AtomicReference<>(API);
        var calls = new ArrayList<Bounds>();
        var verification = new ReviewOsmCoverage(server::get, (api, bounds, token) -> {
            calls.add(bounds);
            var detached = new DataSet();
            detached.addDataSource(new DataSource(bounds, null));
            return detached;
        });
        var token = new CancellationToken();
        var first = new Footprint(new Area(left.asRect()));
        var both = new Footprint(new Area(new Bounds(0, 0, .02, .04).asRect()));
        var initial = verification.planForScan(layer, first, token).orElseThrow();
        assertTrue(calls.isEmpty());
        assertTrue(verification.accept(layer, verification.verify(initial, token), token));
        assertTrue(verification.planForScan(layer, first, token).isEmpty());
        var expanded = verification.planForScan(layer, both, token).orElseThrow();
        var result = verification.verify(expanded, token);
        assertEquals(List.of(left, right), calls);
        assertEquals(ReviewOsmCoverage.Reason.NO_MATCHING_OSM_EVIDENCE, result.issues().get(0).reason());
        assertTrue(verification.accept(layer, result, token));
        assertTrue(verification.planForScan(layer, both, token).isEmpty(), "Do not repeat a partial verification");
        var checked = verification.coverage(layer, token).verified().area();
        assertTrue(checked.contains(.005, .005));
        assertFalse(checked.contains(.025, .005), "Checked but unverified must stay unassessed");
        verification.verify(verification.plan(layer, both, token), token);
        assertEquals(List.of(left, right, left, right), calls, "Manual verification always refreshes");
        server.set("https://other.invalid");
        assertTrue(verification.planForScan(layer, both, token).isPresent());
        server.set(API);
        addPath(data, 20, .006);
        assertTrue(verification.planForScan(layer, both, token).isPresent());
    }

    @Test void failedWideCheckDoesNotHideCleanSubviewOrStartAnEmptyScanOnRepeat() {
        var wide = new Bounds(0, 0, .01, .02);
        var data = new DataSet();
        data.addDataSource(new DataSource(wide, API));
        var layer = new OsmDataLayer(data, "open map", null);
        var calls = new AtomicInteger();
        var verification = new ReviewOsmCoverage(() -> API, (server, bounds, token) -> {
            calls.incrementAndGet();
            var remote = new DataSet();
            remote.addDataSource(new DataSource(bounds, null));
            if (bounds.getMinLon() < .01) addPath(remote, 20, .006);
            return remote;
        });
        var token = new CancellationToken();
        var view = new Footprint(new Area(wide.asRect()));
        for (int click = 0; click < 2; click++) {
            var result = verification.verify(verification.planForScan(layer, view, token).orElseThrow(), token);
            assertEquals(ReviewOsmCoverage.Reason.UNEXPLAINED_HIGHWAY, result.issues().get(0).reason());
            var receipt = verification.validate(layer, result, token).orElseThrow();
            assertFalse(receipt.hasVerifiedArea(view));
            assertTrue(verification.publish(layer, receipt, () -> true, token));
            assertEquals(1, calls.get(), "No extra request for an identical conclusive failure");
        }
        var right = new Footprint(new Area(new Bounds(0, .01, .01, .02).asRect()));
        var result = verification.verify(verification.planForScan(layer, right, token).orElseThrow(), token);
        assertTrue(result.verified().area().equals(right.area()));
        assertEquals(2, calls.get(), "A smaller view can now verify successfully");
    }

    @Test void automaticRequestLimitCountsOnlyPendingReadsAndKeepsEarlierProof() {
        var data = new DataSet();
        for (int i = 0; i < 18; i++)
            data.addDataSource(new DataSource(new Bounds(0., .02 * i, .01, .02 * i + .01), API));
        var layer = new OsmDataLayer(data, "open map", null);
        var calls = new AtomicInteger();
        var verification = new ReviewOsmCoverage(() -> API, (server, bounds, token) -> {
            calls.incrementAndGet();
            var remote = new DataSet();
            remote.addDataSource(new DataSource(bounds, null));
            return remote;
        });
        var token = new CancellationToken();
        var first = new Footprint(new Area(new Bounds(0, 0, .01, .01).asRect()));
        var seventeen = new Footprint(new Area(new Bounds(0, 0, .01, .33).asRect()));
        var all = new Footprint(new Area(new Bounds(0, 0, .01, .35).asRect()));
        assertTrue(verification.accept(layer, verification.verify(verification.plan(layer, first, token), token), token));
        var over = verification.verify(verification.planForScan(layer, all, token).orElseThrow(), token);
        assertEquals(ReviewOsmCoverage.Reason.ZOOM_IN, over.issues().get(0).reason());
        assertTrue(verification.accept(layer, over, token));
        assertEquals(1, calls.get());
        assertTrue(verification.coverage(layer, token).verified().area().equals(first.area()));
        var allowed = verification.verify(verification.planForScan(layer, seventeen, token).orElseThrow(), token);
        assertEquals(17, calls.get(), "One saved check and sixteen new reads");
        assertTrue(verification.accept(layer, allowed, token));
        assertTrue(verification.planForScan(layer, seventeen, token).isEmpty());
    }

    @Test void failedTransferRemainsRetryableOnNextScan() {
        var bounds = new Bounds(0, 0, .01, .01);
        var data = new DataSet();
        data.addDataSource(new DataSource(bounds, API));
        var layer = new OsmDataLayer(data, "open map", null);
        var view = new Footprint(new Area(bounds.asRect()));
        var token = new CancellationToken();
        var verification = new ReviewOsmCoverage(() -> API, (api, box, cancel) -> {
            throw new org.openstreetmap.josm.io.OsmTransferException("offline");
        });
        var plan = verification.planForScan(layer, view, token).orElseThrow();
        assertTrue(verification.accept(layer, verification.verify(plan, token), token));
        assertTrue(verification.coverage(layer, token).verified().area().isEmpty());
        assertTrue(verification.planForScan(layer, view, token).isPresent());
    }

    @Test void verifiesOnlyTheClippedRequestsAndLeavesMissingServerHighwaysUnassessed() {
        var left = new Bounds(0, 0, .02, .01);
        var right = new Bounds(0, .02, .02, .03);
        var data = new DataSet();
        data.addDataSource(new DataSource(left, null));
        data.addDataSource(new DataSource(right, null));
        addPath(data, 20, .006);
        var layer = new OsmDataLayer(data, "OSM", null);
        var requested = new ArrayList<Bounds>();
        var verification = new ReviewOsmCoverage(() -> API, (server, bounds, token) -> {
            requested.add(new Bounds(bounds));
            var detached = new DataSet();
            detached.addDataSource(new DataSource(bounds, null));
            if (bounds.getMinLon() == .003) addPath(detached, 20, .006);
            else addPath(detached, 30, .024);
            return detached;
        });
        var view = new Footprint(new Area(new Rectangle2D.Double(.003, .002, .024, .012)));
        var token = new CancellationToken();
        assertTrue(verification.coverage(layer, token).verified().area().isEmpty());
        assertTrue(requested.isEmpty());

        var result = verification.verify(verification.plan(layer, view, token), token);
        assertEquals(2, requested.size());
        assertEquals(.003, requested.get(0).getMinLon(), 1e-12);
        assertEquals(.01, requested.get(0).getMaxLon(), 1e-12);
        assertEquals(.02, requested.get(1).getMinLon(), 1e-12);
        assertEquals(.027, requested.get(1).getMaxLon(), 1e-12);
        assertTrue(requested.stream().allMatch(bounds -> Math.abs(bounds.getMinLat() - .002) < 1e-12
                && Math.abs(bounds.getMaxLat() - .014) < 1e-12));
        assertEquals(ReviewOsmCoverage.Reason.UNEXPLAINED_HIGHWAY, result.issues().get(0).reason());
        assertFalse(verification.accept(new OsmDataLayer(new DataSet(data), "copy", null), result, token));
        assertTrue(verification.accept(layer, result, token));
        var verified = verification.coverage(layer, token).verified().area();
        assertTrue(verified.contains(.006, .006));
        assertFalse(verified.contains(.015, .006));
        assertFalse(verified.contains(.024, .006));
        assertEquals(2, requested.size());
        assertEquals(1, data.getWays().size());
        assertFalse(data.getWays().iterator().next().isModified());

        data.getWays().iterator().next().put("surface", "gravel");
        assertTrue(verification.coverage(layer, token).verified().area().isEmpty());
    }

    @Test void validatesTheDatasetOffEdtAndPublishesOnlyUnderTheCurrentOwnerGuard() throws Exception {
        var bounds = new Bounds(0, 0, .01, .01);
        var data = new DataSet();
        data.addDataSource(new DataSource(bounds, API));
        var road = addPath(data, 20, .006);
        var remote = new DataSet();
        remote.addDataSource(new DataSource(bounds, null));
        addPath(remote, 20, .006);
        var layer = new OsmDataLayer(data, "open map", null);
        var api = new AtomicReference<>(API);
        var verification = new ReviewOsmCoverage(api::get, (server, request, token) -> remote);
        var token = new CancellationToken();
        var view = new Footprint(new Area(bounds.asRect()));

        var first = verification.verify(verification.plan(layer, view, token), token);
        road.put("surface", "gravel");
        assertTrue(verification.validate(layer, first, token).isEmpty());
        road.remove("surface");

        var result = verification.verify(verification.plan(layer, view, token), token);
        var ready = verification.validate(layer, result, token).orElseThrow();
        assertTrue(verification.coverage(layer, token).verified().area().isEmpty());
        SwingUtilities.invokeAndWait(() -> assertFalse(verification.publish(layer, ready, () -> false, token)));
        assertTrue(verification.coverage(layer, token).verified().area().isEmpty());

        api.set("https://other.invalid");
        SwingUtilities.invokeAndWait(() -> assertFalse(verification.publish(layer, ready, () -> true, token)));
        api.set(API);

        // With the dataset write lock held elsewhere, the EDT refuses rather than waiting.
        var callback = new java.util.concurrent.CountDownLatch(1);
        var published = new AtomicReference<Boolean>();
        data.beginUpdate();
        try {
            SwingUtilities.invokeLater(() -> {
                try { published.set(verification.publish(layer, ready, () -> true, token)); }
                finally { callback.countDown(); }
            });
            assertTrue(callback.await(2, TimeUnit.SECONDS));
            assertEquals(false, published.get());
        } finally {
            data.endUpdate();
        }

        SwingUtilities.invokeAndWait(() -> assertTrue(verification.publish(layer, ready, () -> true, token)));
        assertFalse(verification.coverage(layer, token).verified().area().isEmpty());
        SwingUtilities.invokeAndWait(() -> assertFalse(verification.publish(layer, ready, () -> true, token)));
    }

    @Test void reconcilesExplicitLocalEditsButRejectsUnmarkedGeometryDifferencesAndConflicts() {
        var bounds = new Bounds(0, 0, .01, .01);
        var data = new DataSet();
        data.addDataSource(new DataSource(bounds, API));
        var retagged = addPath(data, 20, .002);
        retagged.remove("highway");
        retagged.setModified(true);
        var moved = addPath(data, 30, .003);
        var movedNode = moved.firstNode();
        movedNode.setCoor(new LatLon(.004, .0033));
        movedNode.setModified(true);
        var deleted = addPath(data, 40, .004);
        deleted.setDeleted(true);
        deleted.setModified(true);
        addPath(data, -50, .005);
        moved.setDisabledState(true);

        var remote = new DataSet();
        remote.addDataSource(new DataSource(bounds, null));
        addPath(remote, 20, .002);
        var remoteMoved = addPath(remote, 30, .003);
        addPath(remote, 40, .004);
        var layer = new OsmDataLayer(data, "edited map", null);
        var verification = new ReviewOsmCoverage(() -> API, (server, request, token) -> remote);
        var token = new CancellationToken();
        var view = new Footprint(new Area(bounds.asRect()));

        var result = verification.verify(verification.plan(layer, view, token), token);
        assertTrue(result.issues().isEmpty(), result.issues().toString());
        assertTrue(verification.accept(layer, result, token));

        movedNode.setModified(false);
        var unexplained = verification.verify(verification.plan(layer, view, token), token);
        assertEquals(ReviewOsmCoverage.Reason.UNEXPLAINED_HIGHWAY, unexplained.issues().get(0).reason());
        assertTrue(unexplained.verified().area().isEmpty());
        assertFalse(verification.accept(layer, result, token));

        movedNode.setModified(true);
        data.getConflicts().add(new org.openstreetmap.josm.data.conflict.Conflict<>(moved, remoteMoved));
        var conflicted = verification.verify(verification.plan(layer, view, token), token);
        assertEquals(ReviewOsmCoverage.Reason.UNRESOLVED_CONFLICT, conflicted.issues().get(0).reason());
        assertTrue(conflicted.verified().area().isEmpty());
    }

    @Test void mismatchedApiFailedTransferAndCancellationCannotCertifyCoverage() {
        var bounds = new Bounds(0, 0, .01, .01);
        var data = new DataSet();
        data.addDataSource(new DataSource(bounds, API));
        var layer = new OsmDataLayer(data, "open map", null);
        var view = new Footprint(new Area(bounds.asRect()));
        var current = new AtomicReference<>("https://another-api.invalid");
        var token = new CancellationToken();
        var calls = new AtomicInteger();
        var verification = new ReviewOsmCoverage(current::get, (server, request, cancellation) -> {
            calls.incrementAndGet();
            throw new org.openstreetmap.josm.io.OsmTransferException("local synthetic failure");
        });
        var mismatched = verification.verify(verification.plan(layer, view, token), token);
        assertEquals(ReviewOsmCoverage.Reason.WRONG_SERVER, mismatched.issues().get(0).reason());
        assertEquals(0, calls.get());
        var firstApi = verification.apiIdentity();
        current.set(API);
        assertNotEquals(firstApi, verification.apiIdentity());
        var malformed = new DataSet();
        malformed.addDataSource(new DataSource(bounds, "https:/missing-host"));
        var malformedPlan = verification.plan(new OsmDataLayer(malformed, "map", null), view, token);
        assertEquals(ReviewOsmCoverage.Reason.WRONG_SERVER, verification.verify(malformedPlan, token).issues().get(0).reason());
        assertEquals(0, calls.get());
        var plan = verification.plan(layer, view, token);
        var failed = verification.verify(plan, token);
        assertEquals(ReviewOsmCoverage.Reason.TRANSFER_FAILED, failed.issues().get(0).reason());
        assertTrue(failed.verified().area().isEmpty());
        token.cancel();
        assertThrows(java.util.concurrent.CancellationException.class, () -> verification.verify(plan, token));
        assertEquals(1, calls.get());
        assertTrue(verification.coverage(layer, new CancellationToken()).verified().area().isEmpty());
    }

    @Test void genericBoundsRequireAnExactInRequestWitnessFromTheCurrentOsmApi() {
        var bounds = new Bounds(0, 0, .01, .01);
        var token = new CancellationToken();
        var view = new Footprint(new Area(bounds.asRect()));
        var unrelated = new DataSet();
        unrelated.addDataSource(new DataSource(bounds, "OpenStreetMap server"));
        addPath(unrelated, 20, .09);
        var local = new DataSet();
        local.addDataSource(new DataSource(bounds, "OpenStreetMap server"));
        var known = addPath(local, 20, .006);
        var ordinary = new DataSet();
        ordinary.addDataSource(new DataSource(bounds, null));
        addPath(ordinary, 20, .006);
        var empty = new DataSet();
        empty.addDataSource(new DataSource(bounds, null));
        var answer = new AtomicReference<>(empty);
        var verification = new ReviewOsmCoverage(() -> API, (server, request, cancellation) -> answer.get());
        var wrong = new OsmDataLayer(unrelated, "imported from a different server", null);

        var vacuous = verification.verify(verification.plan(wrong, view, token), token);
        assertTrue(vacuous.verified().area().isEmpty());
        assertEquals("NO_MATCHING_OSM_EVIDENCE", vacuous.issues().get(0).reason().name());

        var open = new OsmDataLayer(local, "ordinary OSM layer", null);
        answer.set(ordinary);
        var verified = verification.verify(verification.plan(open, view, token), token);
        assertTrue(verified.verified().area().contains(.006, .006));
        assertTrue(verified.issues().isEmpty());

        known.put("surface", "gravel");
        known.setModified(true);
        var edited = verification.verify(verification.plan(open, view, token), token);
        assertTrue(edited.verified().area().isEmpty());
        assertEquals("NO_MATCHING_OSM_EVIDENCE", edited.issues().get(0).reason().name());
    }

    @Test void crossingConflictInEitherVersionBlocksOnlyTheAffectedRequest() {
        var data = new DataSet();
        data.addDataSource(new DataSource(new Bounds(0, .01, .01, .02), API));
        data.addDataSource(new DataSource(new Bounds(0, .03, .01, .04), API));
        data.addDataSource(new DataSource(new Bounds(0, .05, .01, .06), API));
        var mine = crossing(data, 20, .005, .025);
        var theirData = new DataSet();
        var theirs = crossing(theirData, 20, .025, .045);
        data.getConflicts().add(new org.openstreetmap.josm.data.conflict.Conflict<>(mine, theirs));
        var view = new Footprint(new Area(new Rectangle2D.Double(.01, 0, .05, .01)));
        var verification = new ReviewOsmCoverage(() -> API, (server, request, token) -> {
            var empty = new DataSet();
            empty.addDataSource(new DataSource(request, null));
            return empty;
        });
        var layer = new OsmDataLayer(data, "OSM", null);
        var token = new CancellationToken();
        var result = verification.verify(verification.plan(layer, view, token), token);
        assertFalse(result.verified().area().contains(.015, .005));
        assertFalse(result.verified().area().contains(.035, .005));
        assertTrue(result.verified().area().contains(.055, .005));
        assertEquals(List.of(ReviewOsmCoverage.Reason.UNRESOLVED_CONFLICT, ReviewOsmCoverage.Reason.UNRESOLVED_CONFLICT),
                result.issues().stream().map(ReviewOsmCoverage.Issue::reason).toList());

        // The northeast extent is in the diagonal's geographic envelope, but off its actual path.
        theirs.firstNode().setCoor(new LatLon(.07, .025));
        theirs.lastNode().setCoor(new LatLon(.005, .07));
        var diagonal = verification.verify(verification.plan(layer, view, token), token);
        assertTrue(diagonal.verified().area().contains(.055, .005));
        theirs.firstNode().setCoor(new LatLon(.005, .025));
        assertFalse(verification.accept(layer, result, token));
        var movedConflict = verification.verify(verification.plan(layer, view, token), token);
        assertFalse(movedConflict.verified().area().contains(.055, .005));
    }

    @Test void nodeConflictCanMoveACrossingIntoTheRequestOrLeaveItsLocationUnknown() {
        var data = new DataSet();
        data.addDataSource(new DataSource(new Bounds(0, .01, .01, .02), API));
        data.addDataSource(new DataSource(new Bounds(0, .03, .01, .04), API));
        var road = crossing(data, 20, .002, .005);
        var theirs = new Node(road.lastNode());
        theirs.setCoor(new LatLon(.005, .025));
        data.getConflicts().add(new org.openstreetmap.josm.data.conflict.Conflict<>(road.lastNode(), theirs));
        var view = new Footprint(new Area(new Rectangle2D.Double(.01, 0, .03, .01)));
        var verification = new ReviewOsmCoverage(() -> API, (server, request, token) -> {
            var empty = new DataSet();
            empty.addDataSource(new DataSource(request, null));
            return empty;
        });
        var layer = new OsmDataLayer(data, "OSM", null);
        var token = new CancellationToken();
        var result = verification.verify(verification.plan(layer, view, token), token);
        assertFalse(result.verified().area().contains(.015, .005));
        assertTrue(result.verified().area().contains(.035, .005));

        theirs.setCoor(null);
        var unlocated = verification.verify(verification.plan(layer, view, token), token);
        assertTrue(unlocated.verified().area().isEmpty());
        assertTrue(unlocated.issues().stream().allMatch(issue ->
                issue.reason() == ReviewOsmCoverage.Reason.UNRESOLVED_CONFLICT));
    }

    private static Way crossing(DataSet data, long id, double west, double east) {
        var way = addPath(data, id, west);
        way.firstNode().setCoor(new LatLon(.005, west));
        way.lastNode().setCoor(new LatLon(.005, east));
        return way;
    }

    @Test void stockDownloadWithClosedPanelAndImportHaveIndistinguishableSourceEvents() throws Exception {
        try (var local = new LocalMapApi()) {
            var data = new DataSet();
            var layer = new OsmDataLayer(data, "stock download destination", null);
            var events = new java.util.concurrent.CopyOnWriteArrayList<DataSourceChangeEvent>();
            data.addDataSourceListener(events::add);
            SwingUtilities.invokeAndWait(() -> MainApplication.getLayerManager().addLayer(layer));
            try {
                var bounds = new Bounds(0, 0, .01, .01);
                var download = new DownloadOsmTask();
                download.download(new DownloadParams(), bounds, NullProgressMonitor.INSTANCE).get(10, TimeUnit.SECONDS);
                SwingUtilities.invokeAndWait(() -> { });
                assertFalse(download.isFailed());
                assertEquals(1, local.requests.get());
                assertEquals(1, data.getWays().size());
                assertEquals(1, events.size());
                var downloadEvent = events.get(0);
                assertSame(data, downloadEvent.getSource());

                var importedData = new DataSet();
                var importedLayer = new OsmDataLayer(importedData, "stock import destination", null);
                var importEvent = new AtomicReference<DataSourceChangeEvent>();
                importedData.addDataSourceListener(importEvent::set);
                DataSet parsed = OsmReader.parseDataSet(new java.io.ByteArrayInputStream(
                        LocalMapApi.ordinaryMap().getBytes(StandardCharsets.UTF_8)), NullProgressMonitor.INSTANCE);
                SwingUtilities.invokeAndWait(() -> importedLayer.mergeFrom(parsed));
                assertSame(importedData, importEvent.get().getSource());
                assertEquals(downloadEvent.getAdded(), importEvent.get().getAdded());
                assertEquals(downloadEvent.getDataSources(), importEvent.get().getDataSources());
                assertEquals(1, local.requests.get());

                var verification = new ReviewOsmCoverage();
                var token = new CancellationToken();
                var verified = verification.verify(
                        verification.plan(layer, new Footprint(new Area(bounds.asRect())), token), token);
                assertTrue(verified.issues().isEmpty(), verified.issues().toString());
                assertTrue(verified.verified().area().contains(.006, .006));
                assertEquals(2, local.requests.get());
                assertEquals("no-cache", local.cacheControl.get());
            } finally {
                SwingUtilities.invokeAndWait(() -> MainApplication.getLayerManager().removeLayer(layer));
            }
        }
    }

    @Test void detachedOrdinaryApiResponseAndPartialBodyAreDistinguishedWithoutEditingTheLayer() throws Exception {
        try (var local = new LocalMapApi()) {
            var data = new DataSet();
            var bounds = new Bounds(0, 0, .01, .01);
            data.addDataSource(new DataSource(bounds, local.address));
            var original = addPath(data, 20, .006);
            var layer = new OsmDataLayer(data, "open map", null);
            var changeCount = new AtomicInteger();
            data.addDataSourceListener(event -> changeCount.incrementAndGet());
            var verification = new ReviewOsmCoverage();
            var token = new CancellationToken();
            var view = new Footprint(new Area(bounds.asRect()));

            var verified = verification.verify(verification.plan(layer, view, token), token);
            assertTrue(verified.issues().isEmpty(), verified.issues().toString());
            assertTrue(verification.accept(layer, verified, token));
            assertTrue(verification.coverage(layer, token).verified().area().contains(.006, .006));
            assertEquals(1, local.requests.get());
            assertSame(original, data.getWays().iterator().next());
            assertEquals(0, changeCount.get());

            local.partial = true;
            var partial = verification.verify(verification.plan(layer, view, token), token);
            assertEquals(ReviewOsmCoverage.Reason.INCOMPLETE_RESPONSE, partial.issues().get(0).reason());
            assertTrue(verification.accept(layer, partial, token));
            assertTrue(verification.coverage(layer, token).verified().area().isEmpty());
            assertEquals(2, local.requests.get());
            assertEquals(0, changeCount.get());
        }
    }

    private static final class LocalMapApi implements AutoCloseable {
        private final HttpServer server;
        private final String prior;
        private final String address;
        private final AtomicInteger requests = new AtomicInteger();
        private final AtomicReference<String> cacheControl = new AtomicReference<>();
        private volatile boolean partial;

        LocalMapApi() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            address = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/api/", exchange -> {
                try (exchange) {
                    var path = exchange.getRequestURI().getPath();
                    byte[] content;
                    if (path.endsWith("/capabilities")) {
                        content = """
                                <osm version="0.6"><api><version minimum="0.6" maximum="0.6"/>
                                <area maximum="0.25"/><status database="online" api="online" gpx="online"/>
                                </api></osm>
                                """.getBytes(StandardCharsets.UTF_8);
                    } else if (path.equals("/api/0.6/map") && "bbox=0.0,0.0,0.01,0.01".equals(exchange.getRequestURI().getQuery())) {
                        requests.incrementAndGet();
                        cacheControl.set(exchange.getRequestHeaders().getFirst("Cache-Control"));
                        content = ordinaryMap().getBytes(StandardCharsets.UTF_8);
                        if (partial) exchange.getResponseHeaders().set("Content-Range", "bytes 0-399/800");
                    } else {
                        exchange.sendResponseHeaders(404, -1);
                        return;
                    }
                    exchange.getResponseHeaders().set("Content-Type", "text/xml");
                    exchange.sendResponseHeaders(200, content.length);
                    exchange.getResponseBody().write(content);
                }
            });
            server.start();
            prior = Config.getPref().get("osm-server.url", null);
            Config.getPref().put("osm-server.url", address + "/api");
        }

        static String ordinaryMap() {
            return """
                    <osm version="0.6" generator="loopback">
                    <bounds minlat="0" minlon="0" maxlat="0.01" maxlon="0.01" origin="OpenStreetMap server"/>
                    <node id="120" lat="0.004" lon="0.006" version="1"/>
                    <node id="121" lat="0.008" lon="0.006" version="1"/>
                    <way id="20" version="1"><nd ref="120"/><nd ref="121"/><tag k="highway" v="path"/></way>
                    </osm>
                    """;
        }

        @Override public void close() {
            Config.getPref().put("osm-server.url", prior);
            server.stop(0);
        }
    }

    private static Way addPath(DataSet data, long id, double lon) {
        var first = new Node(new LatLon(.004, lon));
        var second = new Node(new LatLon(.008, lon));
        first.setOsmId(id + 100, 1);
        second.setOsmId(id + 101, 1);
        data.addPrimitive(first);
        data.addPrimitive(second);
        var way = id > 0 ? new Way(id, 1) : new Way();
        way.setNodes(List.of(first, second));
        way.put("highway", "path");
        data.addPrimitive(way);
        return way;
    }
}
