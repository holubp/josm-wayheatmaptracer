package org.openstreetmap.josm.plugins.wayheatmaptracer;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.downloadtasks.DownloadOsmTask;
import org.openstreetmap.josm.actions.downloadtasks.DownloadParams;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.Version;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.progress.NullProgressMonitor;
import org.openstreetmap.josm.plugins.PluginInformation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.AlignWayAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.OpenHighwayReviewAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.ManagedHeatmapLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.ManagedImageryService;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentSourceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoverySettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TracingSettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.HighwayReviewController;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ManagedReviewRasterReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot.OsmProvenance;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities.Permission;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileCache;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileRuntime;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileDecoderClassifier;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TilePurpose;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileReliabilityPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TransportResponse;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.HighwayReviewDialog;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.StravaOsmEditingAcknowledgement;
import org.openstreetmap.josm.plugins.wayheatmaptracer.util.PluginDirectories;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Shortcut;

/** Qualifies the packaged artifact in isolated JOSM launches using only public synthetic inputs. */
public final class MissingHighwayGuiSmokeMain {
    private static final String HOST_SHA = "d2e2310e24fdf8f4b2d18094997446e443d5894e86f6eeac27a4241bad40338e";
    private static final String DENIED = "Synthetic review permission denied";
    private static final String SUSPICIOUS_DEVIATIONS = "Suspicious deviations";
    private static final int ZOOM = 16;
    private static final int TILE = 512;
    private static final int GRID = (1 << ZOOM) * TILE;
    private static final int KEY_MODIFIERS = InputEvent.ALT_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK;

    private enum Check {
        PUBLIC_SAMPLE_WORKFLOW, PINNED_HOST_RECEIPT, HEADED_DISPLAY, FIRST_JOSM_EXACT_JAR, DENIED_CAPABILITY,
        PREPARATION_IDLE_UNTIL_MANUAL_SCAN, LOCAL_SCAN_DURING_PREPARATION, TWO_REVIEW_CLASSIFICATIONS,
        OUTSIDE_VIEWPORT_CLICK_AND_HIGHLIGHT, ALREADY_SELECTED_ROW_RECENTRES, MAP_SHORTCUTS_AND_CONFLICT,
        OSM_UNCHANGED_BEFORE_RESTART, RESTARTED_JOSM_EXACT_JAR, GEOGRAPHIC_STATUS_RESTORED,
        DOWNLOADED_AREA_RESET, GLOBAL_RESET, NO_DOWNLOAD_FOOTPRINT,
        OSM_UNCHANGED_AFTER_RESTART, MANAGED_OPACITY, ORDINARY_TRACING_PREVIEW,
        LIVE_STOCK_DOWNLOAD_AND_MANAGED_DISPLAY, LIVE_VERIFY_BEFORE_ASSESSMENT, LIVE_CLASSIFIED_CONTROLS,
        LIVE_COVERAGE_HOLE_AND_MISSING_TILE, LIVE_NAVIGATION_MARKS_AND_RESCAN,
        LIVE_SCAN_WITHOUT_REQUESTS, LIVE_EDIT_LAYER_AND_HISTORY_UNCHANGED, LIVE_VERIFY_PREEXISTING_DOWNLOAD,
        LIVE_TRACE_SENSITIVITY_MANUAL_RESCAN, LIVE_OSM_EDIT_AND_UNDO_REQUIRE_RESCAN,
        LIVE_FILTER_VISIBLE_FINDINGS_AND_FIT, LIVE_REVIEW_SURVIVES_EDITS_AND_HIDING,
        LIVE_ASSESSMENT_HISTORY_AND_REPEATED_SAVE, RESTARTED_REVIEW_WINDOW_AND_CLIPBOARD
    }

    private MissingHighwayGuiSmokeMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 7) {
            runChild(args);
            return;
        }
        if (args.length != 4) throw new IllegalArgumentException("summary, candidate, host and host receipt required");
        Path report = Path.of(args[0]).toAbsolutePath();
        Files.createDirectories(report.getParent());
        Path run = Files.createTempDirectory(report.getParent(), "isolated-");
        String candidateSha = "";
        String hostSha = "";
        String hostReceiptSha = "";
        boolean passed = false;
        String errorType = "";
        try {
            Path candidate = Path.of(args[1]).toRealPath();
            Path host = Path.of(args[2]).toRealPath();
            Path receipt = Path.of(args[3]).toRealPath();
            candidateSha = digest(candidate);
            hostSha = digest(host);
            require(Files.isRegularFile(receipt) && Files.size(receipt) <= 4096, "Invalid pinned host receipt size");
            hostReceiptSha = digest(receipt);
            String hostMetadata = Files.readString(receipt);
            require(hostSha.equals(HOST_SHA)
                    && field(hostMetadata, "sha256", hostSha)
                    && field(hostMetadata, "revision", "19555")
                    && field(hostMetadata, "assetName", host.getFileName().toString())
                    && field(hostMetadata, "hostVariant", "official-linux-java11-19555"),
                    "Pinned JOSM 19555 receipt does not identify the host JAR");
            passed(run, Check.PINNED_HOST_RECEIPT);
            require(!GraphicsEnvironment.isHeadless(), "A headed display is required");
            passed(run, Check.HEADED_DISPLAY);
            launch(run, "sample", candidate, candidateSha, host, hostSha);
            launch(run, "first", candidate, candidateSha, host, hostSha);
            launch(run, "restart", candidate, candidateSha, host, hostSha);
            launch(run, "live", candidate, candidateSha, host, hostSha);
            launch(run, "live-preexisting", candidate, candidateSha, host, hostSha);
            require(digest(candidate).equals(candidateSha) && digest(host).equals(hostSha),
                    "Candidate or host bytes changed during the smoke");
            for (Check check : Check.values()) {
                require(Files.isRegularFile(run.resolve(check.name())), "Required check skipped: " + check);
            }
            passed = true;
        } catch (Exception | AssertionError problem) {
            errorType = problem.getClass().getSimpleName();
            problem.printStackTrace(System.err);
        } finally {
            writeReceipt(report, run, passed, errorType, candidateSha, hostSha, hostReceiptSha);
        }
        System.exit(passed ? 0 : 1);
    }

    private static void launch(Path run, String phase, Path candidate, String candidateSha, Path host, String hostSha)
            throws Exception {
        Path home = Files.createDirectory(run.resolve(phase));
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(ManagementFactory.getRuntimeMXBean().getInputArguments());
        command.addAll(List.of("-Duser.home=" + home, "-Djosm.home=" + home,
                "-Djosm.pref=" + home.resolve("preferences"), "-Djosm.userdata=" + home.resolve("userdata"),
                "-Djosm.cache=" + home.resolve("cache"), "-Duser.language=en", "-Duser.country=US",
                "-Dwayheatmaptracer.benchmark.offline=true", "-cp", System.getProperty("java.class.path"),
                MissingHighwayGuiSmokeMain.class.getName(), phase, run.toString(), candidate.toString(), candidateSha,
                host.toString(), hostSha, "child"));
        var process = new ProcessBuilder(command).inheritIO().start();
        if (!process.waitFor(5, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            process.waitFor(10, TimeUnit.SECONDS);
            throw new IllegalStateException("JOSM process timeout in " + phase);
        }
        require(process.exitValue() == 0, "JOSM process failed in " + phase);
    }

    private static void runChild(String[] args) {
        try {
            String phase = args[0];
            Path run = Path.of(args[1]);
            Path candidate = Path.of(args[2]);
            require("child".equals(args[6]) && List.of("first", "restart", "sample", "live", "live-preexisting").contains(phase),
                    "Invalid JOSM launch phase");
            assertClassOrigin(WayHeatmapTracerPlugin.class, candidate, args[3]);
            assertClassOrigin(HighwayReviewDialog.class, candidate, args[3]);
            assertClassOrigin(MainApplication.class, Path.of(args[4]), args[5]);
            if (phase.startsWith("live")) {
                liveReview(run, candidate, phase.equals("live-preexisting"));
                System.exit(0);
            }
            MainApplication.main(new String[]{"--offline=ALL"});
            require(Version.getInstance().getVersion() == 19555, "Loaded JOSM revision differs");
            ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
            boolean restart = phase.equals("restart");
            if (phase.equals("sample")) publicSample(run, candidate);
            else {
                passed(run, restart ? Check.RESTARTED_JOSM_EXACT_JAR : Check.FIRST_JOSM_EXACT_JAR);
                reviewWorkflow(run, candidate, restart);
            }
            System.exit(0);
        } catch (Throwable problem) {
            problem.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void reviewWorkflow(Path run, Path candidate, boolean restart) throws Exception {
        var config = config(ZOOM);
        PluginPreferences.save(config);
        // Preserve one deterministic generation in the two isolated synthetic profiles.
        Config.getPref().putLong("wayheatmaptracer.cacheBuster", config.cacheBuster());
        PluginPreferences.saveReviewOptions(new ReviewScanOptions(20, 6));
        Scene missing = new Scene((1 << (ZOOM - 1)) + 2, false);
        Scene deviation = new Scene(missing.tileX() + 2, true);
        ReviewFixture fixture = edt(() -> ReviewFixture.create(missing, deviation));
        var releaseTransport = new CountDownLatch(restart ? 0 : 1);
        var calls = new AtomicInteger();
        var classifier = new TileDecoderClassifier();
        try (var coordinator = new TileFetchCoordinator((request, credentials) -> {
            calls.incrementAndGet();
            require(request.purpose() == TilePurpose.REVIEW_PREPARATION, "Only preparation may use the fake transport");
            Scene scene = missing.address().equals(request.address()) ? missing
                    : deviation.address().equals(request.address()) ? deviation : null;
            require(scene != null, "Preparation tried to fetch outside the downloaded area");
            try {
                require(releaseTransport.await(25, TimeUnit.SECONDS), "Fixture did not issue the manual scan");
                return new TransportResponse(TileFetchStatus.SUCCESS_NETWORK, 200, "image/png",
                        scene.png(), null, Duration.ZERO, "");
            } catch (Exception e) {
                throw new IllegalStateException("Fake transport failed", e);
            }
        }, new ManagedTileCache(run.resolve("tiles"), classifier), classifier, TileReliabilityPolicy.defaults())) {
            coordinator.updateActiveGeneration(new ManagedTileGeneration(config.cacheBuster()));
            var reader = new ManagedReviewRasterReader(coordinator);
            var fingerprints = edt(fixture::snapshot);
            var existingCalls = new AtomicInteger();
            var reserved = restart ? null : edt(() -> reserveNext(existingCalls));
            if (!restart) {
                var refusal = Permission.deny(DENIED);
                var denied = open(candidate, new ReviewHostServices(coordinator,
                        source -> new ReviewSourceCapabilities(refusal, refusal, refusal), reader,
                        source -> Optional.empty(), layer -> OsmProvenance.COMPLETE_DOWNLOAD,
                        run.resolve("denied-status.bin")));
                try {
                    await("denied capability shown in panel", () -> hasLabel(denied.panel(), DENIED));
                    require(edt(() -> !button(denied.panel(), "Prepare imagery").isEnabled()
                            && !button(denied.panel(), "Scan for missing paths").isEnabled()
                            && rows(denied.panel()).getModel().getSize() == 0), "Denied review controls were enabled");
                    require(calls.get() == 0 && !Files.exists(run.resolve("denied-status.bin")), "Denied review had side effects");
                    passed(run, Check.DENIED_CAPABILITY);
                } finally {
                    edt(() -> { denied.plugin().destroy(); return null; });
                }
            }

            var allowed = Permission.allow();
            var session = open(candidate, new ReviewHostServices(coordinator,
                    source -> new ReviewSourceCapabilities(allowed, allowed, allowed), reader,
                    source -> Optional.of(CredentialSnapshot.fromConfig(config)),
                    layer -> OsmProvenance.COMPLETE_DOWNLOAD, run.resolve("statuses.bin")));
            try {
                if (restart) {
                    restartFlow(run, session.panel(), fixture, fingerprints, missing, calls);
                    ordinaryTracing(run);
                } else {
                    firstFlow(run, session.panel(), missing, deviation, releaseTransport, calls, reserved, existingCalls);
                    require(edt(fixture::snapshot).equals(fingerprints), "Review changed OSM or Undo/Redo before restart");
                    require(Files.size(run.resolve("statuses.bin")) > 0, "Geographic decisions were not saved");
                    passed(run, Check.OSM_UNCHANGED_BEFORE_RESTART);
                }
            } finally {
                releaseTransport.countDown();
                edt(() -> {
                    session.plugin().destroy();
                    if (reserved != null) {
                        MainApplication.unregisterActionShortcut(reserved.action(), reserved.shortcut());
                    }
                    return null;
                });
            }
        }
    }

    private static void publicSample(Path run, Path candidate) throws Exception {
        require(edt(() -> MainApplication.getLayerManager().getLayers().isEmpty()), "Sample must start without layers");
        PluginPreferences.saveReviewOptions(new ReviewScanOptions(70, 30));
        var beforeHistory = edt(MissingHighwayGuiSmokeMain::history);
        var normalDialogPreferences = dialogPreferences();
        Path liveStatus = Config.getDirs().getUserDataDirectory(false).toPath().resolve("wayheatmaptracer/highway-review-status.bin");
        byte[] liveBefore = Files.exists(liveStatus) ? Files.readAllBytes(liveStatus) : null;
        var plugin = edt(() -> {
            var value = new WayHeatmapTracerPlugin(new PluginInformation(candidate.toFile()));
            MainApplication.addAndFireMapFrameListener(value);
            menuItem(item -> "Open missing-highway sample".equals(item.getText())).doClick(0);
            return value;
        });
        try {
            await("public sample panel", () -> MainApplication.getMap() != null
                    && descendants(MainApplication.getMap(), HighwayReviewDialog.class).stream().anyMatch(HighwayReviewDialog::isShowing));
            var panel = edt(() -> descendants(MainApplication.getMap(), HighwayReviewDialog.class).stream()
                    .filter(HighwayReviewDialog::isShowing).findFirst().orElseThrow());
            require(edt(() -> MainApplication.getLayerManager().getEditLayer() == null
                    && MainApplication.getLayerManager().getLayers().size() == 1), "Sample introduced edit data");
            await("sample scan available", () -> button(panel, "Scan for missing paths").isEnabled());
            click(panel, "Scan for missing paths");
            await("sample classifications", () -> hasLabel(panel, "Scan: COMPLETE")
                    && matches(rowTexts(panel), "To review", "Missing way", SUSPICIOUS_DEVIATIONS));
            var map = edt(MissingHighwayGuiSmokeMain::map);
            var missing = new Scene((1 << (ZOOM - 1)) + 2, false);
            var deviation = new Scene(missing.tileX() + 2, true);
            edt(() -> { map.zoomTo(missing.viewport()); return null; });
            clickRow(new Robot(), panel, MissingHighwayGuiSmokeMain::deviationRow);
            await("sample navigation", () -> visible(map, deviation.ridge()));
            click(panel, "Ignore");
            selectAll(panel);
            await("sample ignore", () -> rowTexts(panel).stream().anyMatch(row -> status(row, "Ignored")));
            clickRow(new Robot(), panel, row -> normalize(row).contains("missing way"));
            await("sample done available", () -> button(panel, "Done").isEnabled());
            click(panel, "Done");
            await("sample done", () -> rowTexts(panel).stream().anyMatch(row -> status(row, "Done")));
            require(edt(() -> MainApplication.getLayerManager().getEditLayer() == null), "Sample exposed an edit layer");
            confirmReset(panel, "Clear all marks", "all saved areas", 2);
            await("sample reset completed", () -> button(panel, "Scan for missing paths").isEnabled());
            click(panel, "Scan for missing paths");
            await("sample reset reopens findings", () -> matches(rowTexts(panel), "To review", "Missing way", SUSPICIOUS_DEVIATIONS));
            clickRow(new Robot(), panel, row -> normalize(row).contains("missing way"));
            await("sample mark available after reset", () -> button(panel, "Done").isEnabled());
            click(panel, "Done");
            await("sample saved before close", () -> rowTexts(panel).stream().anyMatch(row -> status(row, "Done")));
            require(PluginPreferences.loadReviewOptions().equals(new ReviewScanOptions(70, 30)), "Sample changed live options");
            require(dialogPreferences().equals(normalDialogPreferences), "Sample changed live dialog preferences");
            require(edt(MissingHighwayGuiSmokeMain::history).equals(beforeHistory), "Sample changed undo history");
            require(Arrays.equals(liveBefore, Files.exists(liveStatus) ? Files.readAllBytes(liveStatus) : null), "Sample changed live status");
            edt(() -> { MainApplication.getLayerManager().removeLayer(MainApplication.getLayerManager().getLayers().get(0)); return null; });
            await("sample removed through layer UI", () -> MainApplication.getLayerManager().getLayers().isEmpty());
            edt(() -> { menuItem(item -> "Open missing-highway sample".equals(item.getText())).doClick(0); return null; });
            await("fresh sample panel", () -> MainApplication.getMap() != null && descendants(MainApplication.getMap(), HighwayReviewDialog.class).stream().anyMatch(HighwayReviewDialog::isShowing));
            var fresh = edt(() -> descendants(MainApplication.getMap(), HighwayReviewDialog.class).stream().filter(HighwayReviewDialog::isShowing).findFirst().orElseThrow());
            require(edt(() -> rowTexts(fresh).isEmpty()), "Sample statuses survived a visit");
            await("fresh sample scan available", () -> button(fresh, "Scan for missing paths").isEnabled());
            click(fresh, "Scan for missing paths");
            await("fresh sample dispositions", () -> matches(rowTexts(fresh), "To review", "Missing way", SUSPICIOUS_DEVIATIONS));
            edt(() -> { MainApplication.getLayerManager().addLayer(new OsmDataLayer(new DataSet(), "Live control", null)); return null; });
            await("live layer closes sample", () -> MainApplication.getLayerManager().getLayers().size() == 1
                    && MainApplication.getLayerManager().getEditLayer() != null);
            edt(() -> { MainApplication.getLayerManager().removeLayer(MainApplication.getLayerManager().getEditLayer()); return null; });
            passed(run, Check.PUBLIC_SAMPLE_WORKFLOW);
        } finally {
            edt(() -> { plugin.destroy(); return null; });
        }
        await("sample layer removed", () -> MainApplication.getLayerManager().getLayers().isEmpty());
    }

    private static void liveReview(Path run, Path candidate, boolean preexisting) throws Exception {
        try (var api = new LiveMapApi()) {
            MainApplication.main(new String[]{"--offline=JOSM_WEBSITE,CACHE_UPDATES,CERTIFICATES",
                    "--set=osm-server.url=" + api.url()});
            require(Version.getInstance().getVersion() == 19555, "Loaded JOSM revision differs");
            ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
            var config = config(LiveScene.ZOOM);
            PluginPreferences.save(config);
            Config.getPref().putLong("wayheatmaptracer.cacheBuster", config.cacheBuster());
            PluginPreferences.saveReviewOptions(new ReviewScanOptions(30, 6));
            LiveScene.seedTiles(config.cacheBuster());
            var plugin = preexisting ? null : loadProductionPlugin(candidate);
            try {
                for (var bounds : LiveScene.downloadBounds()) {
                    var download = new DownloadOsmTask();
                    var future = edt(() -> download.download(new DownloadParams(), bounds, NullProgressMonitor.INSTANCE));
                    future.get(20, TimeUnit.SECONDS);
                    require(!download.isFailed(), "Stock JOSM download failed");
                }
                var layer = edt(() -> MainApplication.getLayerManager().getEditLayer());
                var dataset = layer.getDataSet();
                require(edt(() -> dataset.getWays().size() == 3 && dataset.getDataSources().size() == 3
                        && dataset.getDataSources().stream().allMatch(source -> "OpenStreetMap server".equals(source.origin))
                        && dataset.getWays().stream().allMatch(way -> !way.isModified() && way.getVersion() == 7)),
                        "Expected generic stock origin and two unchanged highway witness regions and the witness-free middle download");
                require(api.mapCalls.get() == 3 && api.uncachedMapCalls.get() == 0,
                        "Expected three stock reads before explicit coverage verification");
                if (preexisting) plugin = loadProductionPlugin(candidate);

                require(!PluginPreferences.hasAcknowledgedStravaOsmEditingPurpose(),
                        "A new profile with synthetic credentials must still ask on first use");
                answerImageryPrompt("Cancel", false);
                answerImageryPrompt("Continue", true);
                var imagery = edt(() -> {
                    var managed = (ManagedHeatmapLayer) ManagedImageryService.applyOrUpdateManagedLayer();
                    managed.getDisplaySettings().setAutoZoom(false);
                    managed.setZoomLevel(LiveScene.ZOOM);
                    MainApplication.getLayerManager().setActiveLayer(layer);
                    return managed;
                });
                Path status = Config.getDirs().getUserDataDirectory(false).toPath()
                        .resolve("wayheatmaptracer/highway-review-status.bin");
                var originalHistory = edt(() -> seedLiveHistory(dataset));
                var original = edt(() -> primitiveStates(dataset));
                var originalCoverage = edt(() -> List.copyOf(dataset.getDataSources()));
                var panel = openProductionPanel();
                var map = edt(MissingHighwayGuiSmokeMain::map);
                settleLiveDisplay(imagery, map);
                // Keep the real displayed cache fixed while counting requests attributable to review actions.
                edt(() -> { imagery.getDisplaySettings().setAutoLoad(false); return null; });
                settleLiveDisplay(imagery, map);
                require(edt(() -> hasLabel(panel, "Session-only marks")
                        && button(panel, "Scan this view").isShowing()
                        && button(panel, "Verify OSM coverage").isShowing()
                        && !button(panel, "Prepare imagery").isShowing()),
                        "Ordinary menu did not open the production session workflow");
                if (!preexisting) passed(run, Check.LIVE_STOCK_DOWNLOAD_AND_MANAGED_DISPLAY);

                var beforeFirstScan = liveQueries(api);
                if (!preexisting) {
                    click(panel, "Settings & details");
                    click(panel, "Start recording");
                    await("recording baseline ready", () -> button(panel, "Save review ZIP…").isEnabled());
                    click(panel, "Back to findings");
                }
                assertOneClickScanDoesNotRepaint(map, panel);
                var afterFirstScan = liveQueries(api);
                require(edt(() -> hasLabel(panel, "OSM coverage partly verified")
                        && hasLabel(panel, "unchanged mapped highway node") && hasLabel(panel, "OSM coverage unknown")),
                        "Automatic verification must explain the witness-free hole");
                var beforeVerifiedScan = liveQueries(api);
                require(beforeVerifiedScan.osmMap() == 6 && beforeVerifiedScan.osmUncachedMap() == 3
                        && beforeVerifiedScan.osmCapabilities() == beforeFirstScan.osmCapabilities()
                        && beforeVerifiedScan.tileTransport() == beforeFirstScan.tileTransport(),
                        "Scan must only make the three uncached OSM verification reads: " + beforeVerifiedScan);
                if (!preexisting) passed(run, Check.LIVE_VERIFY_BEFORE_ASSESSMENT);

                click(panel, "Scan this view");
                await("verified scan completion", () -> !button(panel, "Cancel scan").isEnabled() && hasLabel(panel, "Scan complete"));
                require(edt(() -> hasLabel(panel, "Scan complete with partial coverage") && hasLabel(panel, "Area assessed")
                        && hasLabel(panel, "Imagery unavailable") && hasLabel(panel, "OSM coverage unknown")
                        && matches(rowTexts(panel), "To review", "Missing way", SUSPICIOUS_DEVIATIONS)),
                        "Expected two ordinary classifications and distinct unassessed areas; "
                                + edt(() -> rowTexts(panel) + " " + visibleLabels(panel)));
                var afterVerifiedScan = liveQueries(api);
                require(afterVerifiedScan.equals(beforeVerifiedScan), "Verified Scan made a request");

                if (!preexisting) {
                    verifyFindingFilters(panel, map);
                    require(afterVerifiedScan.equals(liveQueries(api)), "Filtering or fitting made a request");
                    passed(run, Check.LIVE_FILTER_VISIBLE_FINDINGS_AND_FIT);
                    verifyLiveFindings(run, panel, map);
                    settleLiveDisplay(imagery, map);
                    var beforeRescan = liveQueries(api);
                    require(beforeRescan.osmMap() == afterVerifiedScan.osmMap()
                            && beforeRescan.osmUncachedMap() == afterVerifiedScan.osmUncachedMap()
                            && beforeRescan.osmCapabilities() == afterVerifiedScan.osmCapabilities(),
                            "Navigation or session marks made an OSM request");
                    edt(() -> {
                        var scan = button(panel, "Scan this view");
                        var cancel = button(panel, "Cancel scan");
                        require(scan.isEnabled() && !cancel.isEnabled(), "Expected an idle scan before rescan");
                        scan.doClick(0);
                        require(cancel.isEnabled() && hasLabel(panel, "Checking OSM coverage"),
                                "Rescan click did not start a fresh scan");
                        return null;
                    });
                    await("the completed rescan retained each finding's session mark", () -> {
                        var marked = rowTexts(panel);
                        return !button(panel, "Cancel scan").isEnabled()
                                && hasLabel(panel, "Scan complete with partial coverage")
                                && marked.size() == 2
                                && marked.stream().anyMatch(row -> deviationRow(row) && status(row, "Ignored"))
                                && marked.stream().anyMatch(row -> normalize(row).contains("missing way")
                                        && status(row, "Done"));
                    });
                    edt(() -> { rows(panel).setSelectedIndex(0); return null; });
                    await("fresh selection can be labelled", () -> button(panel, "Copy debug info").isEnabled());
                    click(panel, "Settings & details");
                    labelFinding(panel, 3, false, JOptionPane.OK_OPTION);
                    click(panel, "Back to findings");
                    var afterRescan = liveQueries(api);
                    require(afterRescan.equals(beforeRescan), "Rescan made a request");
                    writeLiveRequests(run, "live", beforeFirstScan, afterFirstScan, beforeVerifiedScan, afterVerifiedScan,
                            Optional.of(beforeRescan), Optional.of(afterRescan));
                    passed(run, Check.LIVE_NAVIGATION_MARKS_AND_RESCAN);
                    passed(run, Check.LIVE_SCAN_WITHOUT_REQUESTS);
                    assertLiveSensitivity(run, api, panel, imagery, map);
                    assertNarrowLiveCoverage(imagery, map, panel);
                    assertRevokedLiveCoverage(api, imagery, map, panel);
                }

                require(edt(() -> MainApplication.getLayerManager().getEditLayer() == layer
                        && MainApplication.getLayerManager().getLayers().size() == 2
                        && primitiveStates(dataset).equals(original)
                        && List.copyOf(dataset.getDataSources()).equals(originalCoverage)
                        && history().equals(originalHistory)), "Live review changed the edit layer, OSM, or Undo/Redo");
                require(!Files.exists(status), "Live review created a persistent status file");
                require(api.unexpectedCalls.get() == 0, "Loopback API received an unexpected endpoint");
                if (preexisting) {
                    verifyRetainedReview(run, api, panel, imagery, map, dataset);
                    verifyUnassessedAndCancelledScan(api, imagery, map, panel);
                    writeLiveRequests(run, "live-preexisting", beforeFirstScan, afterFirstScan, beforeVerifiedScan, afterVerifiedScan,
                            Optional.empty(), Optional.empty());
                    passed(run, Check.LIVE_VERIFY_PREEXISTING_DOWNLOAD);
                } else {
                    passed(run, Check.LIVE_EDIT_LAYER_AND_HISTORY_UNCHANGED);
                    assertEditKeepsRevokedCoverageHidden(run, panel, dataset);
                    // This is a new, intentional mapper edit, made after the review-only assertions.
                    edt(() -> {
                        dataset.addPrimitive(new Node(new LatLon(LiveScene.MISSING.lat(), LiveScene.MISSING.lon())));
                        return null;
                    });
                    saveFieldRecording(run, panel);
                    verifyReviewWindowPreferences();
                }
            } finally {
                var loaded = plugin;
                if (loaded != null) edt(() -> { loaded.destroy(); return null; });
            }
        }
    }

    private static void assertLiveSensitivity(Path run, LiveMapApi api, HighwayReviewDialog panel,
            ManagedHeatmapLayer imagery, MapView map) throws Exception {
        var before = liveQueries(api);
        edt(() -> {
            button(panel, "Settings & details").doClick(0);
            var label = descendants(panel, JLabel.class).stream()
                    .filter(item -> "Trace sensitivity".equals(item.getText())).findFirst().orElseThrow();
            var sensitivity = (JComboBox<?>) label.getLabelFor();
            require("Standard".equals(sensitivity.getSelectedItem().toString()), "Unexpected default sensitivity");
            label.setFont(label.getFont().deriveFont(16f));
            sensitivity.setFont(sensitivity.getFont().deriveFont(16f));
            MainApplication.getMainFrame().validate();
            sensitivity.scrollRectToVisible(new Rectangle(0, 0, sensitivity.getWidth(), sensitivity.getHeight()));
            require(label.isShowing() && sensitivity.isShowing()
                            && sensitivity.getVisibleRect().width >= sensitivity.getPreferredSize().width
                            && sensitivity.getVisibleRect().height >= sensitivity.getPreferredSize().height,
                    "Trace sensitivity is unavailable at increased font size");
            sensitivity.setSelectedIndex(1);
            require("Faint continuous traces".equals(sensitivity.getSelectedItem().toString()),
                    "Unclear faint sensitivity caption");
            return null;
        });
        await("sensitivity update requests a new manual scan",
                () -> hasLabel(panel, "Scan settings changed") && !button(panel, "Cancel scan").isEnabled());
        click(panel, "Back to findings");
        // Labelling the retained finding can centre its row. Return to the verified fixture viewport.
        settleLiveDisplay(imagery, map);
        edt(() -> {
            button(panel, "Scan this view").doClick(0);
            require(button(panel, "Cancel scan").isEnabled(), "Faint sensitivity manual scan did not start");
            return null;
        });
        await("sensitivity rescan completed", () -> !button(panel, "Cancel scan").isEnabled()
                && hasLabel(panel, "Scan complete") && !rowTexts(panel).isEmpty());
        require(before.equals(liveQueries(api)), "A sensitivity change or rescan made an extra request");
        passed(run, Check.LIVE_TRACE_SENSITIVITY_MANUAL_RESCAN);
        edt(() -> {
            button(panel, "Settings & details").doClick(0);
            var label = descendants(panel, JLabel.class).stream()
                    .filter(item -> "Trace sensitivity".equals(item.getText())).findFirst().orElseThrow();
            var sensitivity = (JComboBox<?>) label.getLabelFor();
            sensitivity.setSelectedIndex(0);
            var dock = descendants(MainApplication.getMap(), javax.swing.JSplitPane.class).stream()
                    .filter(split -> split.getOrientation() == javax.swing.JSplitPane.HORIZONTAL_SPLIT
                            && split.getRightComponent() != null
                            && SwingUtilities.isDescendingFrom(panel, split.getRightComponent()))
                    .findFirst().orElseThrow();
            int divider = dock.getDividerLocation();
            try {
                dock.setDividerLocation(dock.getWidth() - dock.getDividerSize() - 280);
                MainApplication.getMainFrame().validate();
                sensitivity.scrollRectToVisible(new Rectangle(0, 0, sensitivity.getWidth(), sensitivity.getHeight()));
                require(panel.getWidth() <= 300 && sensitivity.getVisibleRect().width >= sensitivity.getPreferredSize().width
                                && sensitivity.getVisibleRect().height >= sensitivity.getPreferredSize().height,
                        "The sensitivity control is clipped in the narrow dock");
            } finally {
                dock.setDividerLocation(divider);
                MainApplication.getMainFrame().validate();
            }
            button(panel, "Back to findings").doClick(0);
            return null;
        });
    }

    private static void verifyRetainedReview(Path run, LiveMapApi api, HighwayReviewDialog panel,
            ManagedHeatmapLayer imagery, MapView map, DataSet data) throws Exception {
        var initial = edt(() -> rowTexts(panel));
        var node = data.getPrimitiveById(LiveScene.STANDALONE_NODE_ID, OsmPrimitiveType.NODE);
        var undo = UndoRedoHandler.getInstance();
        var before = liveQueries(api);
        edt(() -> {
            rows(panel).setSelectionInterval(0, 1);
            return null;
        });
        await("both findings selected", () -> rows(panel).getSelectedIndices().length == 2
                && overlayColor(map, LiveScene.MISSING, Color.MAGENTA, 6)
                && overlayColor(map, LiveScene.DEVIATION, Color.CYAN, 6));
        edt(() -> { imagery.setVisible(false); return null; });
        require(edt(() -> rowTexts(panel).equals(initial) && rows(panel).getSelectedIndices().length == 2
                && overlayColor(map, LiveScene.MISSING, Color.MAGENTA, 6)
                && overlayColor(map, LiveScene.DEVIATION, Color.CYAN, 6)),
                "Hiding the heatmap must keep the selection and both highlighted findings");
        click(panel, "Scan this view");
        await("hidden layer cannot supply a new scan", () -> hasLabel(panel, "Show a managed Strava heatmap")
                && rowTexts(panel).equals(initial) && !button(panel, "Cancel scan").isEnabled());
        edt(() -> { imagery.setVisible(true); imagery.setOpacity(0); return null; });
        require(edt(() -> rowTexts(panel).equals(initial)), "Zero opacity erased the previous scan");
        edt(() -> { imagery.setOpacity(1); imagery.setVisible(true); return null; });
        await("showing the heatmap keeps findings and clears the hidden-layer warning",
                () -> rowTexts(panel).equals(initial) && !hasLabel(panel, "Show a managed Strava heatmap"));
        clickRow(new Robot(), panel, row -> normalize(row).contains("missing way"));
        await("single selected finding", () -> selected(panel, "Missing way") && button(panel, "Done").isEnabled());
        String originalReport = copyFinding(panel);
        edt(() -> { undo.add(new ChangePropertyCommand(node, "note", "Intentional mapper edit")); return null; });
        await("edit flags the retained scan", () -> hasLabel(panel, "OSM data changed")
                && rowTexts(panel).equals(initial) && selected(panel, "Missing way")
                && overlayColor(map, LiveScene.MISSING, Color.MAGENTA, 6) && button(panel, "Done").isEnabled());
        String staleReport = copyFinding(panel);
        require(staleReport.contains("result is stale") && scanIdentity(staleReport).equals(scanIdentity(originalReport)),
                "Editing changed the copied scan identity");
        click(panel, "Next");
        await("navigation after edit", () -> selected(panel, SUSPICIOUS_DEVIATIONS));
        click(panel, "Previous");
        await("return after edit", () -> selected(panel, "Missing way"));
        click(panel, "Done");
        selectAll(panel);
        await("mark after edit", () -> rowTexts(panel).stream().anyMatch(row -> status(row, "Done")));
        var marked = edt(() -> rowTexts(panel));
        for (Runnable action : List.<Runnable>of(undo::undo, undo::redo, undo::undo)) {
            edt(() -> { action.run(); return null; });
            require(edt(() -> hasLabel(panel, "OSM data changed") && rowTexts(panel).equals(marked)),
                    "Undo or Redo lost review findings or session marks");
        }
        require(before.equals(liveQueries(api)), "Browsing the previous scan made a network request");
        settleLiveDisplay(imagery, map);
        // Interrupt a replacement after verification, before any worker results can be installed.
        var interrupted = new AtomicBoolean();
        edt(() -> {
            var progress = descendants(panel, javax.swing.JProgressBar.class).get(0);
            progress.addPropertyChangeListener("string", event -> {
                if ("Scanning: 0%".equals(event.getNewValue()) && interrupted.compareAndSet(false, true)) {
                    imagery.setVisible(false);
                }
            });
            button(panel, "Scan this view").doClick(0);
            return null;
        });
        await("hide during replacement cancels only the pending scan", () -> interrupted.get()
                && !button(panel, "Cancel scan").isEnabled() && hasLabel(panel, "Scan cancelled")
                && hasLabel(panel, "OSM data changed") && rowTexts(panel).equals(marked));
        edt(() -> { rows(panel).setSelectedIndex(0); return null; });
        await("cancelled rescan retains inspection and marking", () -> button(panel, "Copy debug info").isEnabled()
                && button(panel, "Ignore").isEnabled());
        String hiddenReport = copyFinding(panel);
        require(hiddenReport.contains("result is stale") && scanIdentity(hiddenReport).equals(scanIdentity(originalReport)),
                "Hiding imagery during rescan changed the copied scan identity");
        edt(() -> { imagery.setVisible(true); return null; });
        settleLiveDisplay(imagery, map);
        click(panel, "Scan this view");
        await("fresh scan clears the edit notice and retains the mark", () -> !button(panel, "Cancel scan").isEnabled()
                && !hasLabel(panel, "OSM data changed") && hasLabel(panel, "Scan complete")
                && rowTexts(panel).equals(marked));
        passed(run, Check.LIVE_REVIEW_SURVIVES_EDITS_AND_HIDING);
    }

    private static void assertEditKeepsRevokedCoverageHidden(Path run, HighwayReviewDialog panel, DataSet data)
            throws Exception {
        var node = data.getPrimitiveById(LiveScene.STANDALONE_NODE_ID, OsmPrimitiveType.NODE);
        edt(() -> {
            UndoRedoHandler.getInstance().add(new ChangePropertyCommand(node, "note", "Review stale after edit"));
            return null;
        });
        await("OSM edit cannot restore revoked findings", () -> hasLabel(panel, "OSM data changed")
                && rowTexts(panel).stream().noneMatch(row -> normalize(row).contains("missing way") || deviationRow(row))
                && !button(panel, "Done").isEnabled());
        click(panel, "Scan this view");
        await("manual scan completes after the edit",
                () -> !button(panel, "Cancel scan").isEnabled() && !hasLabel(panel, "OSM data changed")
                        && (hasLabel(panel, "Scan complete") || hasLabel(panel, "No area assessed")));
        edt(() -> {
            UndoRedoHandler.getInstance().undo();
            return null;
        });
        await("Undo cannot restore revoked findings", () -> hasLabel(panel, "OSM data changed")
                && rowTexts(panel).stream().noneMatch(row -> normalize(row).contains("missing way") || deviationRow(row))
                && !button(panel, "Done").isEnabled());
        passed(run, Check.LIVE_OSM_EDIT_AND_UNDO_REQUIRE_RESCAN);
    }

    private static void assertOneClickScanDoesNotRepaint(MapView map, HighwayReviewDialog panel) throws Exception {
        var reviewRepaints = new AtomicInteger();
        var otherEdtRepaints = new AtomicInteger();
        var stack = StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE,
                StackWalker.Option.SHOW_HIDDEN_FRAMES));
        MapView.RepaintListener listener = (delay, x, y, width, height) -> {
            // JOSM notifies the listener synchronously on the repaint request's stack.
            boolean fromReview = stack.walk(frames -> frames.anyMatch(frame -> {
                Class<?> owner = frame.getDeclaringClass().getNestHost();
                return owner == HighwayReviewHost.class || owner == HighwayReviewController.class
                        || owner == HighwayReviewDialog.class;
            }));
            if (fromReview) {
                reviewRepaints.incrementAndGet();
            } else if (SwingUtilities.isEventDispatchThread()) {
                otherEdtRepaints.incrementAndGet();
            }
        };
        try {
            edt(() -> {
                map.addRepaintListener(listener);
                button(panel, "Scan this view").doClick(0);
                require(button(panel, "Cancel scan").isEnabled() && !button(panel, "Scan this view").isEnabled()
                        && hasLabel(panel, "Checking OSM coverage"), "First Scan must start OSM verification");
                // Exercise the non-review branch with a synchronous repaint during the scan.
                int before = otherEdtRepaints.get();
                map.repaint(0L, 0, 0, 1, 1);
                require(otherEdtRepaints.get() > before, "Observer missed the unrelated MapView repaint");
                return null;
            });
            await("one click verifies and scans the assessable parts", () -> hasLabel(panel, "Scan complete with partial coverage")
                    && matches(rowTexts(panel), "To review", "Missing way", SUSPICIOUS_DEVIATIONS)
                    && !button(panel, "Cancel scan").isEnabled());
        } finally {
            edt(() -> { map.removeRepaintListener(listener); return null; });
        }
        require(reviewRepaints.get() == 0,
                "First Scan requested " + reviewRepaints.get() + " review-originated MapView repaints");
    }

    private static void verifyUnassessedAndCancelledScan(LiveMapApi api, ManagedHeatmapLayer imagery,
            MapView map, HighwayReviewDialog panel) throws Exception {
        var before = liveQueries(api);
        edt(() -> {
            button(panel, "Scan this view").doClick(0);
            button(panel, "Cancel scan").doClick(0);
            require(!button(panel, "Cancel scan").isEnabled() && button(panel, "Scan this view").isEnabled()
                    && hasLabel(panel, "OSM verification cancelled"), "Cancellation must stop the queued scan");
            map.zoomTo(LiveScene.bounds(328, 330, 257, 258));
            return null;
        });
        await("painted view in the witness-free download", () -> imagery.captureReviewDisplay(map)
                .filter(display -> LiveScene.downloadBounds().get(1).asRect().contains(display.viewport().area().getBounds2D()))
                .isPresent());
        for (int click = 0; click < 2; click++) {
            click(panel, "Scan this view");
            await("unverified area stays blocked with the reason on the findings page", () ->
                    !button(panel, "Cancel scan").isEnabled() && descendants(panel, JLabel.class).stream()
                            .anyMatch(label -> label.isShowing() && label.getText() != null
                                    && label.getText().contains("unchanged mapped highway node")));
            require(api.uncachedMapCalls.get() == before.osmUncachedMap() + 1,
                    "Only the new, smaller request should reach the API");
        }
        require(liveQueries(api).tileTransport() == before.tileTransport(), "Rechecking fetched heatmap tiles");
    }

    private static void assertNarrowLiveCoverage(ManagedHeatmapLayer imagery, MapView map,
            HighwayReviewDialog panel) throws Exception {
        var witness = LiveScene.ROADS.get(2).end();
        edt(() -> { map.zoomTo(LiveScene.bounds(471, 473, 256, 259)); return null; });
        await("painted narrow view includes the unchanged highway endpoint", () ->
                imagery.captureReviewDisplay(map).filter(display ->
                        display.viewport().area().contains(witness.lon(), witness.lat())
                        && display.tiles().containsKey(LiveScene.address(0, 0))).isPresent());
        click(panel, "Verify OSM coverage");
        await("verified narrow view", () -> hasLabel(panel, "OSM coverage verified for this view"));
        click(panel, "Scan this view");
        await("narrow view is entirely comparison margin", () -> hasLabel(panel, "Boundary margin")
                && hasLabel(panel, "Widen the view") && !hasLabel(panel, "Scan complete"));

        settleLiveDisplay(imagery, map);
        click(panel, "Scan this view");
        await("wider verified view restores assessment and retained marks", () ->
                hasLabel(panel, "Area assessed") && hasLabel(panel, "Scan complete with partial coverage")
                && rowTexts(panel).stream().anyMatch(row -> normalize(row).contains("missing way") && status(row, "Done")));
    }

    private static void assertRevokedLiveCoverage(LiveMapApi api, ManagedHeatmapLayer imagery, MapView map,
            HighwayReviewDialog panel) throws Exception {
        edt(() -> { rows(panel).setSelectedIndex(0); return null; });
        await("selected assessed row can be marked", () -> button(panel, "Done").isEnabled());
        settleLiveDisplay(imagery, map);
        api.addUnexplainedHighway = true;
        click(panel, "Verify OSM coverage");
        await("reverification revokes old assessments", () -> hasLabel(panel, "Download the visible area from the active OSM API")
                && hasLabel(panel, "Results stale") && !button(panel, "Done").isEnabled()
                && !button(panel, "Ignore").isEnabled() && !button(panel, "To review").isEnabled()
                && rowTexts(panel).stream().noneMatch(row -> normalize(row).contains("missing way") || deviationRow(row)));
        click(panel, "Scan this view");
        await("fresh scan keeps session decisions while removing revoked evidence", () -> {
            var marks = rowTexts(panel);
            return !button(panel, "Cancel scan").isEnabled() && !hasLabel(panel, "Results stale")
                    && marks.size() == 2 && marks.stream().anyMatch(row -> status(row, "Done"))
                    && marks.stream().anyMatch(row -> status(row, "Ignored"))
                    && marks.stream().noneMatch(row -> normalize(row).contains("missing way") || deviationRow(row));
        });
    }

    private static History seedLiveHistory(DataSet data) {
        var node = data.getPrimitiveById(LiveScene.STANDALONE_NODE_ID, OsmPrimitiveType.NODE);
        require(node != null, "Stock OSM download did not contain the standalone node");
        var undo = UndoRedoHandler.getInstance();
        undo.add(new ChangePropertyCommand(node, "note", "Synthetic history control"));
        undo.add(new ChangePropertyCommand(node, "note", "Synthetic redo control"));
        undo.undo();
        var result = history();
        require(!result.undo().isEmpty() && !result.redo().isEmpty(), "Expected existing Undo and Redo history");
        return result;
    }

    private static WayHeatmapTracerPlugin loadProductionPlugin(Path candidate) throws Exception {
        return edt(() -> {
            var plugin = new WayHeatmapTracerPlugin(new PluginInformation(candidate.toFile()));
            MainApplication.addAndFireMapFrameListener(plugin);
            return plugin;
        });
    }

    private static HighwayReviewDialog openProductionPanel() throws Exception {
        edt(() -> {
            var menu = menuItem(item -> item.getAction() instanceof OpenHighwayReviewAction);
            require(menu.isEnabled(), "Ordinary review menu is disabled with both layers open");
            menu.doClick(0);
            MainApplication.getMainFrame().validate();
            return null;
        });
        await("ordinary live review panel", () -> ordinaryPanel().isPresent());
        return edt(() -> ordinaryPanel().orElseThrow());
    }

    private static Optional<HighwayReviewDialog> ordinaryPanel() {
        return descendants(MainApplication.getMap(), HighwayReviewDialog.class).stream()
                .filter(HighwayReviewDialog::isShowing).findFirst();
    }

    private static void settleLiveDisplay(ManagedHeatmapLayer imagery, MapView map) throws Exception {
        edt(() -> { map.zoomTo(LiveScene.viewport()); return null; });
        await("production layer painted the original native tile across the planned test view", () ->
                imagery.isVisible() && imagery.getOpacity() > 0
                && imagery.captureReviewDisplay(map).filter(display ->
                        display.source().zoom() == LiveScene.ZOOM
                        && display.tiles().containsKey(LiveScene.address(0, 0))
                        && !display.tiles().containsKey(LiveScene.address(1, 0))
                        && display.viewport().area().contains(LiveScene.MISSING_TILE.lon(), LiveScene.MISSING_TILE.lat())
                        && display.viewport().area().contains(LiveScene.OSM_HOLE.lon(), LiveScene.OSM_HOLE.lat())).isPresent());
        await("display requests settled", () -> {
            var stats = ManagedTileRuntime.initializedCoordinator().stats();
            return stats.queued() == 0 && stats.inFlight() == 0;
        });
    }

    private static void verifyFindingFilters(HighwayReviewDialog panel, MapView map) throws Exception {
        var type = edt(() -> descendants(panel, JComboBox.class).stream()
                .filter(c -> c.isShowing() && c.getItemCount() > 0 && "All types".equals(c.getItemAt(0))).findFirst()
                .orElseThrow(() -> new AssertionError("Finding type selector must be visible above the list")));
        var local = edt(() -> descendants(panel, JCheckBox.class).stream()
                .filter(c -> "In view only".equals(c.getText()) && c.isShowing()).findFirst().orElseThrow());
        var originalView = edt(map::getRealBounds);
        edt(() -> {
            require(!local.isSelected(), "Results should initially include all locations");
            local.doClick(0);
            type.setSelectedItem("Missing ways");
            return null;
        });
        await("only the missing way is listed", () -> matches(rowTexts(panel), "To review", "Missing way"));
        edt(() -> { type.setSelectedItem("Suspicious deviations"); return null; });
        await("only the deviation is listed", () -> matches(rowTexts(panel), "To review", SUSPICIOUS_DEVIATIONS));
        edt(() -> { type.setSelectedItem("All types"); return null; });
        await("both findings in view", () -> rowTexts(panel).size() == 2);
        clickRow(new Robot(), panel, row -> normalize(row).contains("missing way"));
        click(panel, "Next");
        await("next changes selection without moving the map", () -> selected(panel, SUSPICIOUS_DEVIATIONS)
                && originalView.equals(map.getRealBounds()));
        edt(() -> { rows(panel).setSelectionInterval(0, 1); return null; });
        await("multi-selection leaves this view in place", () -> rows(panel).getSelectedIndices().length == 2
                && button(panel, "Fit selection").isEnabled() && !button(panel, "Copy debug info").isEnabled()
                && originalView.equals(map.getRealBounds()));
        click(panel, "Fit selection");
        await("explicit fit brings both selected findings into a closer view", () -> !originalView.equals(map.getRealBounds())
                && rows(panel).getSelectedIndices().length == 2
                && visible(map, LiveScene.MISSING) && visible(map, LiveScene.DEVIATION));
        var keep = edt(() -> descendants(panel, JCheckBox.class).stream()
                .filter(c -> "Keep zoom".equals(c.getText()) && c.isShowing()).findFirst().orElseThrow());
        var before = edt(map::getCenter);
        double scale = edt(map::getScale);
        edt(() -> { keep.doClick(0); return null; });
        clickRow(new Robot(), panel, row -> normalize(row).contains("missing way"));
        edt(() -> {
            require(!map.getCenter().equals(before) && visible(map, LiveScene.MISSING)
                    && Math.abs(map.getScale() - scale) < 1e-9,
                    "Keep zoom must centre the newly selected finding. Scale " + scale + " -> " + map.getScale()
                    + ", centre " + before + " -> " + map.getCenter() + ", selected " + rows(panel).getSelectedValuesList()
                    + ", enabled=" + keep.isSelected() + ", visible=" + visible(map, LiveScene.MISSING));
            return null;
        });
        edt(() -> {
            panel.getToolkit().getSystemClipboard().setContents(
                    new java.awt.datatransfer.StringSelection("clipboard before copy"), null);
            return null;
        });
        click(panel, "Copy debug info");
        edt(() -> {
            var clipboard = panel.getToolkit().getSystemClipboard();
            String report = (String) clipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor);
            require(showingDialog("Finding debug info").isEmpty(), "Copy debug info opened a dialog");
            require(report.startsWith("WayHeatmapTracer ") && report.contains("MISSING_WAY")
                    && report.contains("direct edges=") && !report.contains("SUSPICIOUS_DEVIATION"),
                    "Clipboard must contain measurements for only the selected finding");
            require(report.equals(report.stripTrailing()) && !report.contains("\\"),
                    "Finding report must contain plain text without trailing whitespace or backslashes");
            return null;
        });
        edt(() -> { keep.doClick(0); return null; });
        edt(() -> { map.zoomTo(LiveScene.bounds(130, 148, 252, 263)); return null; });
        await("pan limits rows to the missing way", () -> matches(rowTexts(panel), "To review", "Missing way"));
        edt(() -> { map.zoomTo(LiveScene.bounds(530, 550, 252, 263)); return null; });
        await("empty local view offers recovery", () -> rowTexts(panel).isEmpty()
                && !button(panel, "Fit selection").isEnabled() && button(panel, "Show all locations").isShowing());
        click(panel, "Show all locations");
        await("all locations restores findings", () -> !local.isSelected() && rowTexts(panel).size() == 2);
        edt(() -> { map.zoomTo(LiveScene.viewport()); return null; });
    }

    private static void verifyLiveFindings(Path run, HighwayReviewDialog panel, MapView map) throws Exception {
        click(panel, "Settings & details");
        edt(() -> {
            setCoverageOverlay(panel, "Unverified OSM");
            require(overlayColor(map, LiveScene.OSM_HOLE, new Color(50, 120, 255, 80), 0)
                    && !overlayColor(map, LiveScene.ALIGNED, new Color(50, 120, 255, 80), 0),
                    "OSM coverage overlay missed the interior gap or included the aligned control");
            setCoverageOverlay(panel, "Missing imagery");
            require(overlayColor(map, LiveScene.MISSING_TILE, new Color(50, 120, 255, 80), 0)
                    && !overlayColor(map, LiveScene.ALIGNED, new Color(50, 120, 255, 80), 0),
                    "Imagery coverage overlay missed the unavailable tile or included the aligned control");
            setCoverageOverlay(panel, "Assessed area");
            require(overlayColor(map, LiveScene.ALIGNED, new Color(50, 120, 255, 80), 0),
                    "Aligned negative control was not assessed");
            setCoverageOverlay(panel, "Off");
            return null;
        });
        click(panel, "Back to findings");
        passed(run, Check.LIVE_COVERAGE_HOLE_AND_MISSING_TILE);

        var robot = new Robot();
        edt(() -> {
            rows(panel).setSelectionInterval(0, 1);
            return null;
        });
        await("both selected findings visible together", () -> rows(panel).getSelectedIndices().length == 2
                && overlayColor(map, LiveScene.MISSING, Color.MAGENTA, 6)
                && overlayColor(map, LiveScene.DEVIATION, Color.CYAN, 6)
                && !button(panel, "Ignore").isEnabled());
        clickRow(robot, panel, row -> normalize(row).contains("missing way"));
        await("selected Missing way highlighted the separate ridge", () -> selected(panel, "Missing way")
                && overlayColor(map, LiveScene.MISSING, Color.MAGENTA, 6));
        var dataset = edt(() -> MainApplication.getLayerManager().getEditDataSet());
        var previousSelection = edt(() -> List.copyOf(dataset.getSelected()));
        edt(() -> { dataset.setSelected(dataset.getWays().iterator().next()); return null; });
        click(panel, "Settings & details");
        labelFinding(panel, 0, true, JOptionPane.OK_OPTION);
        labelFinding(panel, 0, true, JOptionPane.OK_OPTION, () -> dataset.setSelected(List.of()));
        labelFinding(panel, 1, false, JOptionPane.OK_OPTION);
        labelFinding(panel, 3, false, JOptionPane.CANCEL_OPTION);
        click(panel, "Back to findings");
        edt(() -> {
            dataset.setSelected(previousSelection);
            rows(panel).setSelectionInterval(0, 1);
            return null;
        });
        await("both findings selected for one verdict", () -> rows(panel).getSelectedIndices().length == 2);
        click(panel, "Settings & details");
        labelFinding(panel, 2, false, JOptionPane.OK_OPTION);
        click(panel, "Back to findings");
        clickRow(robot, panel, row -> normalize(row).contains("missing way"));
        click(panel, "Next");
        await("Next selected and highlighted the displaced ridge", () -> selected(panel, SUSPICIOUS_DEVIATIONS)
                && overlayColor(map, LiveScene.DEVIATION, Color.CYAN, 6));
        passed(run, Check.LIVE_CLASSIFIED_CONTROLS);
        click(panel, "Ignore");
        selectAll(panel);
        await("session Ignore", () -> rowTexts(panel).stream().anyMatch(row -> deviationRow(row) && status(row, "Ignored")));
        clickRow(robot, panel, row -> normalize(row).contains("missing way"));
        click(panel, "Done");
        await("session Done", () -> rowTexts(panel).stream().anyMatch(row ->
                normalize(row).contains("missing way") && status(row, "Done")));
    }

    private static void labelFinding(HighwayReviewDialog panel, int verdict, boolean linkWay, int answer) throws Exception {
        labelFinding(panel, verdict, linkWay, answer, () -> { });
    }

    private static void labelFinding(HighwayReviewDialog panel, int verdict, boolean linkWay, int answer,
            Runnable beforeAnswer) throws Exception {
        await("label action enabled", () -> button(panel, "Label selected finding…").isEnabled());
        SwingUtilities.invokeLater(() -> button(panel, "Label selected finding…").doClick(0));
        await("field label dialog", () -> showingDialog("Label finding for debug ZIP").isPresent());
        edt(() -> {
            var dialog = showingDialog("Label finding for debug ZIP").orElseThrow();
            descendants(dialog, JComboBox.class).get(0).setSelectedIndex(verdict);
            if (linkWay) {
                var link = descendants(dialog, JCheckBox.class).get(0);
                require(link.isEnabled() && link.getText().startsWith("Link selected OSM way"), "OSM link unavailable");
                link.setSelected(true);
            }
            beforeAnswer.run();
            descendants(dialog, JOptionPane.class).get(0).setValue(answer);
            return null;
        });
        await("label dialog closed", () -> showingDialog("Label finding for debug ZIP").isEmpty());
    }

    private static String copyFinding(HighwayReviewDialog panel) throws Exception {
        click(panel, "Copy debug info");
        return edt(() -> copiedFinding(panel));
    }

    private static String copiedFinding(HighwayReviewDialog panel) throws Exception {
        var clipboard = panel.getToolkit().getSystemClipboard();
        String report = (String) clipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor);
        require(report.startsWith("WayHeatmapTracer ") && report.contains("Original scan row ")
                && report.equals(report.stripTrailing()) && !report.contains("\\"), "Invalid copied report");
        scanIdentity(report);
        return report;
    }

    private static String scanIdentity(String report) {
        return report.lines().filter(line -> line.startsWith("Original scan ID: ")).findFirst().orElseThrow();
    }

    private static Optional<JDialog> showingDialog(String title) {
        return Arrays.stream(Window.getWindows()).filter(JDialog.class::isInstance).map(JDialog.class::cast)
                .filter(d -> d.isShowing() && title.equals(d.getTitle())).findFirst();
    }

    private static void saveFieldRecording(Path run, HighwayReviewDialog panel) throws Exception {
        Path directory = Files.createDirectory(run.resolve("review-export")).toAbsolutePath();
        Path target = directory.resolve("generated-review-session.zip");
        click(panel, "Settings & details");
        String directoryPref = "wayheatmaptracer.missingHighway.exportDirectory";
        edt(() -> { Config.getPref().put(directoryPref, directory.resolve("missing-directory").toString()); return null; });
        exportReviewZip(panel, target, JOptionPane.OK_OPTION, null);
        await("private review ZIP saved", () -> Files.isRegularFile(target)
                && button(panel, "Save review ZIP…").isEnabled() && hasLabel(panel, "Saved " + target.getFileName()));
        jakarta.json.JsonArray firstAnnotations;
        try (var zip = new java.util.zip.ZipFile(target.toFile())) {
            for (String required : List.of("session.json", "baseline/before.osm", "edited/after.osm",
                    "edited/changes.json", "tile-activity.json"))
                require(zip.getEntry(required) != null, "Recording missing " + required);
            var session = jakarta.json.Json.createReader(zip.getInputStream(zip.getEntry("session.json"))).readObject();
            require(session.getJsonArray("scans").size() >= 3, "Missing individual scans");
            firstAnnotations = session.getJsonArray("annotations");
            require(firstAnnotations.stream().map(a -> a.asJsonObject().getString("label")).toList().equals(List.of(
                    "EXISTING_HIGHWAY_CLOSE_ENOUGH", "EXISTING_HIGHWAY_DISPLACED", "MISSING_WAY", "MISSING_WAY",
                    "OTHER_FALSE_DETECTION")), "Assessment choices, cancelled label or progress marks were recorded incorrectly");
            require(firstAnnotations.getJsonObject(0).containsKey("mapperSelectedWayId"), "Missing OSM link");
            for (var entry : firstAnnotations) {
                var annotation = entry.asJsonObject();
                var scan = session.getJsonArray("scans").getJsonObject(annotation.getInt("scan") - 1);
                require(!annotation.getJsonArray("originalPortions").isEmpty()
                        && annotation.getString("scanIdentity").equals(scan.getString("scanIdentity")),
                        "Assessment lost its original scan references");
            }
            require(firstAnnotations.getJsonObject(4).getInt("scan") > firstAnnotations.getJsonObject(3).getInt("scan"),
                    "Assessment after rescan was linked to the earlier scan");
            require(zip.stream().anyMatch(e -> e.getName().endsWith("/map-result.json")), "No registered findings");
            boolean standardRecorded = false, faintRecorded = false;
            for (var entry : zip.stream().filter(e -> e.getName().endsWith("/input.json")).toList()) {
                try (var reader = jakarta.json.Json.createReader(zip.getInputStream(entry))) {
                    var input = reader.readObject();
                    String sensitivity = input.getString("traceSensitivity", "");
                    String policy = input.getString("traceSensitivityPolicy", "");
                    standardRecorded |= sensitivity.equals("STANDARD") && policy.equals("ridge-standard-018-v4");
                    faintRecorded |= sensitivity.equals("FAINT_CONTINUOUS") && policy.equals("ridge-faint-continuity-v5");
                }
            }
            require(standardRecorded && faintRecorded, "The ZIP did not identify both actual scan policies");
            require(zip.stream().anyMatch(e -> e.getName().endsWith(".png")), "No actual local raster");
            String delta = new String(zip.getInputStream(zip.getEntry("edited/changes.json")).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            require(delta.contains("local_addition"), "Missing mapper edit");
        }
        Path cancelled = directory.resolve("cancelled.zip");
        exportReviewZip(panel, cancelled, JOptionPane.CANCEL_OPTION, directory);
        require(!Files.exists(cancelled), "Cancelling export produced a ZIP");

        Path failed = directory.resolve("missing-parent").resolve("failed.zip");
        exportReviewZip(panel, failed, JOptionPane.OK_OPTION, directory);
        await("failed export reported without ending the recording", () -> hasLabel(panel, "ZIP could not be saved")
                && button(panel, "Save review ZIP…").isEnabled());
        require(!Files.exists(failed), "Failed export produced a ZIP");

        Path second = directory.resolve("second-review-session.zip");
        exportReviewZip(panel, second, JOptionPane.OK_OPTION, directory);
        await("second review ZIP saved", () -> Files.isRegularFile(second) && hasLabel(panel, "Saved " + second.getFileName()));
        try (var zip = new java.util.zip.ZipFile(second.toFile());
             var reader = jakarta.json.Json.createReader(zip.getInputStream(zip.getEntry("session.json")))) {
            require(firstAnnotations.equals(reader.readObject().getJsonArray("annotations")),
                    "Repeated ZIP save lost or reordered assessments");
        }
        passed(run, Check.LIVE_ASSESSMENT_HISTORY_AND_REPEATED_SAVE);
    }

    private static void exportReviewZip(HighwayReviewDialog panel, Path target, int answer, Path expectedDirectory)
            throws Exception {
        String title = "Save private missing-highway review ZIP";
        SwingUtilities.invokeLater(() -> button(panel, "Save review ZIP…").doClick(0));
        await("private review ZIP chooser", () -> showingDialog(title).isPresent());
        edt(() -> {
            var chooser = descendants(showingDialog(title).orElseThrow(), javax.swing.JFileChooser.class).get(0);
            if (expectedDirectory != null)
                require(expectedDirectory.equals(chooser.getCurrentDirectory().toPath()), "ZIP directory did not persist");
            else
                require(Files.isDirectory(chooser.getCurrentDirectory().toPath()), "Invalid previous ZIP directory was restored");
            chooser.setSelectedFile(target.toFile());
            if (answer == JOptionPane.OK_OPTION) chooser.approveSelection();
            else chooser.cancelSelection();
            return null;
        });
        await("private review ZIP chooser closed", () -> showingDialog(title).isEmpty());
    }

    private static void verifyReviewWindowPreferences() throws Exception {
        edt(() -> {
            var frame = MainApplication.getMap();
            var review = frame.getToggleDialog(HighwayReviewDialog.class);
            var nativeDetach = org.openstreetmap.josm.gui.dialogs.ToggleDialog.class.getDeclaredMethod("detach");
            nativeDetach.setAccessible(true);
            review.collapse();
            nativeDetach.invoke(review);
            var window = javax.swing.SwingUtilities.getWindowAncestor(review);
            require(window instanceof JDialog && window.isShowing(), "Review did not detach");
            if (button(review, "Copy debug info").isEnabled()) {
                button(review, "Copy debug info").doClick(0);
                copiedFinding(review);
            }
            window.dispatchEvent(new java.awt.event.WindowEvent(window, java.awt.event.WindowEvent.WINDOW_CLOSING));
            require(!review.isDialogShowing(), "Closing floating review should hide it");
            review.unfurlDialog();
            require(javax.swing.SwingUtilities.getWindowAncestor(review) instanceof JDialog,
                    "Reopening review should restore floating layout");

            var prefs = org.openstreetmap.josm.spi.preferences.Config.getPref();
            String key = review.getPreferencePrefix();
            require(prefs.getBoolean(key + ".visible", false) && !prefs.getBoolean(key + ".docked", true),
                    "Floating and open state was not saved");
            // Recreate a panel with the same preference identity, as JOSM does on startup.
            var restored = new HighwayReviewDialog(new HighwayReviewDialog.Operations() { },
                    new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7),
                    frame.mapView);
            frame.addToggleDialog(restored);
            try {
                require(restored.isDialogShowing()
                        && javax.swing.SwingUtilities.getWindowAncestor(restored) instanceof JDialog,
                        "New review panel did not restore floating and open state");
            } finally {
                frame.removeToggleDialog(restored);
                restored.destroy();
            }
            button(review, "Dock in sidebar").doClick(0);
            require(review.isDialogInDefaultView() && review.isShowing(), "Dock button did not restore sidebar");
            review.getToggleAction().actionPerformed(null);
            var closed = new HighwayReviewDialog(new HighwayReviewDialog.Operations() { },
                    new org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions(25, 7),
                    frame.mapView);
            try {
                require(!closed.isDialogShowing() && prefs.getBoolean(key + ".docked", false),
                        "New review panel did not restore the closed, docked state");
            } finally {
                closed.destroy();
                review.unfurlDialog();
            }
            return null;
        });
    }

    private static void setCoverageOverlay(HighwayReviewDialog panel, String mode) {
        var combo = descendants(panel, JComboBox.class).stream().filter(c -> c.getItemCount() > 0
                && "Off".equals(c.getItemAt(0))).findFirst().orElseThrow();
        combo.scrollRectToVisible(new Rectangle(0, 0, combo.getWidth(), combo.getHeight()));
        require(combo.isShowing() && !combo.getVisibleRect().isEmpty(), "Coverage selector is not visible");
        combo.setSelectedItem(mode);
    }

    private static boolean overlayColor(MapView map, LatLon location, Color color, int tolerance) {
        var overlay = map.getTemporaryLayers().stream().filter(HighwayReviewDialog.MapHighlight.class::isInstance)
                .findFirst().orElseThrow();
        var point = map.getPoint(location);
        var image = new BufferedImage(map.getWidth(), map.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try { overlay.paint(g, map, map.getRealBounds()); } finally { g.dispose(); }
        for (int y = Math.max(0, point.y - tolerance); y <= Math.min(image.getHeight() - 1, point.y + tolerance); y++) {
            for (int x = Math.max(0, point.x - tolerance); x <= Math.min(image.getWidth() - 1, point.x + tolerance); x++) {
                Color actual = new Color(image.getRGB(x, y), true);
                if (actual.getAlpha() == color.getAlpha() && Math.abs(actual.getRed() - color.getRed()) <= 2
                        && Math.abs(actual.getGreen() - color.getGreen()) <= 2 && Math.abs(actual.getBlue() - color.getBlue()) <= 2) {
                    return true;
                }
            }
        }
        return false;
    }

    private static LiveQueries liveQueries(LiveMapApi api) {
        return new LiveQueries(api.mapCalls.get(), api.uncachedMapCalls.get(), api.capabilitiesCalls.get(),
                ManagedTileRuntime.initializedCoordinator().stats().transportExecutions());
    }

    private record LiveQueries(int osmMap, int osmUncachedMap, int osmCapabilities, long tileTransport) {
        String json() {
            return String.format("{\"osmMap\":%d,\"osmUncachedMap\":%d,\"osmCapabilities\":%d,\"tileTransport\":%d}",
                    osmMap, osmUncachedMap, osmCapabilities, tileTransport);
        }
    }

    private static void writeLiveRequests(Path run, String phase, LiveQueries beforeInitialScan,
            LiveQueries afterInitialScan, LiveQueries beforeScan, LiveQueries afterScan,
            Optional<LiveQueries> beforeRescan, Optional<LiveQueries> afterRescan) throws IOException {
        var json = new StringBuilder("{\"beforeScanWithAutoVerify\":").append(beforeInitialScan.json())
                .append(",\"afterScanWithAutoVerify\":").append(afterInitialScan.json())
                .append(",\"beforeVerifiedScan\":").append(beforeScan.json())
                .append(",\"afterVerifiedScan\":").append(afterScan.json());
        beforeRescan.ifPresent(counts -> json.append(",\"beforeRescan\":").append(counts.json()));
        afterRescan.ifPresent(counts -> json.append(",\"afterRescan\":").append(counts.json()));
        Files.writeString(run.resolve(phase + "-requests.json"), json.append('}').toString());
    }

    private static java.util.Map<String, String> dialogPreferences() {
        var prefs = Config.getPref();
        var result = new java.util.TreeMap<String, String>();
        prefs.getKeySet().stream().filter(key -> key.contains("wayheatmaptracer-missinghighway"))
                .forEach(key -> result.put(key, prefs.get(key)));
        return result;
    }

    private static void firstFlow(Path run, HighwayReviewDialog panel, Scene missing, Scene deviation,
            CountDownLatch releaseTransport, AtomicInteger calls, ExistingShortcut reserved,
            AtomicInteger existingCalls) throws Exception {
        Robot robot = new Robot();
        await("prepare button enabled", () -> button(panel, "Prepare imagery").isEnabled());
        click(panel, "Prepare imagery");
        awaitOffEdt("preparation reached fake transport", () -> calls.get() > 0);
        require(edt(() -> hasLabel(panel, "Scan: IDLE") && rowTexts(panel).isEmpty()),
                "Prepare started analysis without a manual request");
        passed(run, Check.PREPARATION_IDLE_UNTIL_MANUAL_SCAN);
        click(panel, "Scan for missing paths");
        await("empty local scan while preparation is blocked", () -> hasLabel(panel, "Scan: No local imagery"));
        require(rowTexts(panel).isEmpty(), "Empty local scan produced findings");
        passed(run, Check.LOCAL_SCAN_DURING_PREPARATION);

        var map = edt(MissingHighwayGuiSmokeMain::map);
        edt(() -> { map.zoomTo(missing.viewport()); return null; });
        await("initial viewport excludes deviation", () -> visible(map, missing.ridge()) && !visible(map, deviation.ridge()));
        releaseTransport.countDown();
        await("preparation completed", () -> hasLabel(panel, "Preparation: READY"));
        require(edt(() -> hasLabel(panel, "Scan: No local imagery") && rowTexts(panel).isEmpty()),
                "Tile arrival unexpectedly restarted the scan");
        click(panel, "Scan for missing paths");
        await("complete scan with two classifications", () -> hasLabel(panel, "Scan: COMPLETE")
                && matches(rowTexts(panel), "To review", "Missing way", SUSPICIOUS_DEVIATIONS));
        require(calls.get() == 2, "Expected one acquisition per downloaded tile");
        passed(run, Check.TWO_REVIEW_CLASSIFICATIONS);

        // A physical row click must pan the real map and register the geographic overlay.
        edt(() -> { map.zoomTo(missing.viewport()); return null; });
        require(edt(() -> !visible(map, deviation.ridge())), "Deviation row was not off-screen");
        clickRow(robot, panel, MissingHighwayGuiSmokeMain::deviationRow);
        await("physical click selected the deviation row", () -> selected(panel, SUSPICIOUS_DEVIATIONS));
        await("selected deviation row attached the geographic highlight",
                () -> map.getTemporaryLayers().stream().anyMatch(HighwayReviewDialog.MapHighlight.class::isInstance));
        await("selected deviation row brought it into view and left missing way off-screen",
                () -> visible(map, deviation.ridge()) && !visible(map, missing.ridge()));
        passed(run, Check.OUTSIDE_VIEWPORT_CLICK_AND_HIGHLIGHT);

        edt(() -> { map.zoomTo(missing.viewport()); return null; });
        await("pan kept the same selected row off-screen", () ->
                selected(panel, SUSPICIOUS_DEVIATIONS) && !visible(map, deviation.ridge()));
        clickRow(robot, panel, MissingHighwayGuiSmokeMain::deviationRow);
        await("clicking the still-selected row recentered and highlighted it again", () ->
                selected(panel, SUSPICIOUS_DEVIATIONS) && visible(map, deviation.ridge()) && !visible(map, missing.ridge())
                        && map.getTemporaryLayers().stream().anyMatch(HighwayReviewDialog.MapHighlight.class::isInstance));
        passed(run, Check.ALREADY_SELECTED_ROW_RECENTRES);

        focusMap(map);
        require(edt(() -> MainApplication.getRegisteredActionShortcut(reserved.shortcut()) == reserved.action()),
                "Review replaced an existing JOSM keyboard binding");
        press(robot, reserved.shortcut().getKeyStroke());
        awaitOffEdt("pre-existing row-independent shortcut invoked", () -> existingCalls.get() == 1);
        press(robot, reviewStroke("previous", KeyEvent.VK_LEFT));
        await("map previous selected missing area", () -> selected(panel, "Missing way") && visible(map, missing.ridge()));
        press(robot, reviewStroke("ignore", KeyEvent.VK_I));
        await("map Ignore persisted", () -> matches(rowTexts(panel), "To review", SUSPICIOUS_DEVIATIONS));
        selectAll(panel);
        await("review filter exposes ignored area", () -> rowTexts(panel).stream().anyMatch(s -> status(s, "Ignored")));
        clickRow(robot, panel, MissingHighwayGuiSmokeMain::deviationRow);
        await("deviation can be marked from the map", () -> selected(panel, SUSPICIOUS_DEVIATIONS)
                && button(panel, "Done").isEnabled());
        focusMap(map);
        press(robot, reviewStroke("done", KeyEvent.VK_E));
        await("map Done persisted", () -> statuses(rowTexts(panel), "Ignored", "Done"));
        require(calls.get() == 2, "Review interaction issued a transport request");
        passed(run, Check.MAP_SHORTCUTS_AND_CONFLICT);
    }

    private static void restartFlow(Path run, HighwayReviewDialog panel, ReviewFixture fixture, OsmSnapshot before,
            Scene missing, AtomicInteger calls) throws Exception {
        selectAll(panel);
        await("restart displays both saved footprints before scanning", () -> hasLabel(panel, "Scan: IDLE")
                && statuses(rowTexts(panel), "Ignored", "Done") && button(panel, "Prepare imagery").isEnabled());
        click(panel, "Prepare imagery");
        await("restarted preparation finishing from cache", () -> hasLabel(panel, "Preparation: READY")
                && button(panel, "Scan for missing paths").isEnabled());
        require(edt(() -> hasLabel(panel, "Scan: IDLE")), "Tile arrival alone started a scan");
        click(panel, "Scan for missing paths");
        await("geographic decisions survive a fresh manual scan", () -> hasLabel(panel, "Scan: COMPLETE")
                && rowTexts(panel).size() == 2
                && rowTexts(panel).stream().anyMatch(s -> status(s, "Ignored") && s.contains("Missing way"))
                && rowTexts(panel).stream().anyMatch(s -> status(s, "Done") && deviationRow(s)));
        passed(run, Check.GEOGRAPHIC_STATUS_RESTORED);

        var map = edt(MissingHighwayGuiSmokeMain::map);
        focusMap(map);
        press(new Robot(), reviewStroke("next", KeyEvent.VK_RIGHT));
        await("map Next selected a saved review area in the conflict-free session",
                () -> rows(panel).getSelectedIndex() >= 0);
        await("restarted scan has a copiable finding", () -> button(panel, "Copy debug info").isEnabled());
        copyFinding(panel);

        edt(() -> {
            MainApplication.getLayerManager().setActiveLayer(fixture.limited());
            map().zoomTo(missing.viewport());
            return null;
        });
        await("area reset enabled in subset layer", () -> button(panel, "Clear area marks").isEnabled());
        confirmReset(panel, "Clear area marks", "active downloaded area", 1);
        await("area reset cleared the inside mark and retained the outside mark",
                () -> onlyOutsideMarkRemains(rowTexts(panel)));
        edt(() -> { MainApplication.getLayerManager().setActiveLayer(fixture.full()); return null; });
        await("outside-area decision retained and full-layer scan ready after area reset", () ->
                onlyOutsideMarkRemains(rowTexts(panel)) && button(panel, "Scan for missing paths").isEnabled());
        click(panel, "Scan for missing paths");
        await("reset Missing way reopens while Suspicious deviations stays Done", () -> hasLabel(panel, "Scan: COMPLETE")
                && rowTexts(panel).size() == 2
                && rowTexts(panel).stream().anyMatch(row -> status(row, "To review") && row.contains("Missing way"))
                && rowTexts(panel).stream().anyMatch(row -> status(row, "Done") && deviationRow(row)));
        passed(run, Check.DOWNLOADED_AREA_RESET);

        confirmReset(panel, "Clear all marks", "all saved areas, sources and activities", 1);
        await("global reset reopens both areas without scanning", () ->
                hasLabel(panel, "Scan: COMPLETE") && matches(rowTexts(panel), "To review", "Missing way", SUSPICIOUS_DEVIATIONS));
        passed(run, Check.GLOBAL_RESET);

        edt(() -> { MainApplication.getLayerManager().setActiveLayer(fixture.noFootprint()); return null; });
        await("no known downloaded footprint is explained and disables workflow", () ->
                hasLabel(panel, "No known downloaded OSM area in the active layer")
                && !button(panel, "Prepare imagery").isEnabled()
                && !button(panel, "Scan for missing paths").isEnabled()
                && !button(panel, "Clear area marks").isEnabled());
        require(fixture.noFootprint().getDataSet().getDataSources().isEmpty(), "No-footprint fixture has source bounds");
        passed(run, Check.NO_DOWNLOAD_FOOTPRINT);
        require(calls.get() == 0, "Cached prepare or local scan triggered transport after restart");
        require(edt(fixture::snapshot).equals(before), "Review changed OSM or Undo/Redo after restart");
        passed(run, Check.OSM_UNCHANGED_AFTER_RESTART);
        verifyReviewWindowPreferences();
        passed(run, Check.RESTARTED_REVIEW_WINDOW_AND_CLIPBOARD);
    }

    private static void answerImageryPrompt(String choice, boolean expected) throws Exception {
        var result = new FutureTask<>(() -> StravaOsmEditingAcknowledgement.confirm(MainApplication.getMainFrame()));
        SwingUtilities.invokeLater(result);
        await("first-use imagery acknowledgement", () -> {
            for (Window window : Window.getWindows()) {
                if (window instanceof JDialog dialog && dialog.isShowing() && dialog.isModal()
                        && dialog.getTitle().equals("WayHeatmapTracer")) {
                    button(dialog, choice).doClick(0);
                    return true;
                }
            }
            return false;
        });
        require(result.get(10, TimeUnit.SECONDS) == expected
                        && PluginPreferences.hasAcknowledgedStravaOsmEditingPurpose() == expected,
                "Unexpected result of imagery acknowledgement " + choice);
    }

    private static void ordinaryTracing(Path run) throws Exception {
        var fixture = PublicGuiSmokeFixture.create(run.resolve("tracing"));
        var config = config(15);
        PluginPreferences.save(config);
        PluginPreferences.acknowledgeStravaOsmEditingPurpose();
        PluginPreferences.saveTracingSettings(new TracingSettings(TracingSettings.CURRENT_SCHEMA_VERSION,
                TrackerMode.PROBABILISTIC, RecoverySettings.defaults(7.01), false, AlignmentSourceMode.MANAGED_TILES));
        PluginPreferences.saveGeometryCleanup(GeometryCleanupConfig.disabled());
        fixture.seedTiles();
        var tracing = edt(() -> {
            var layer = new OsmDataLayer(fixture.dataSet(), "Synthetic tracing", null);
            MainApplication.getLayerManager().addLayer(layer);
            var imagery = new ArrayList<ManagedHeatmapLayer>();
            PublicGuiSmokeMain.addOfflineManagedLayer(config, managed -> {
                MainApplication.getLayerManager().addLayer(managed);
                imagery.add(managed);
            });
            MainApplication.getLayerManager().setActiveLayer(layer);
            fixture.dataSet().setSelected(fixture.selectedWay());
            var result = imagery.get(0);
            result.setOpacity(.41);
            require(Math.abs(result.getOpacity() - .41) < 1e-6, "Managed layer opacity control had no effect");
            return result;
        });
        passed(run, Check.MANAGED_OPACITY);
        var dataBefore = edt(() -> primitiveStates(fixture.dataSet()));
        var historyBefore = edt(MissingHighwayGuiSmokeMain::history);
        edt(() -> {
            var align = menuItem(item -> item.getAction() instanceof AlignWayAction action
                    && action.forcedAlignmentMode() == null);
            require(align.isEnabled(), "Ordinary Align action is unavailable");
            align.doClick(0);
            return null;
        });
        require(PluginPreferences.loadTracingSettings().engine() == TrackerMode.PROBABILISTIC,
                "Ordinary tracing did not retain the configured Probabilistic B engine");
        awaitOffEdt("registered Align produced a real modeless Probabilistic B preview",
                () -> edt(() -> preview().isPresent()), 165);
        verifyOrdinaryPreview(edt(() -> preview().orElseThrow()));
        require(edt(() -> Math.abs(tracing.getOpacity() - .41) < 1e-6
                && primitiveStates(fixture.dataSet()).equals(dataBefore) && history().equals(historyBefore)),
                "Opening the ordinary preview changed managed opacity, OSM, or history");
        passed(run, Check.ORDINARY_TRACING_PREVIEW);
    }

    private static Optional<JDialog> preview() {
        return Arrays.stream(Window.getWindows()).filter(JDialog.class::isInstance).map(JDialog.class::cast)
                .filter(dialog -> dialog.isShowing() && !dialog.isModal() && dialog.getTitle().endsWith("Alignment Preview"))
                .findFirst();
    }

    private static void verifyOrdinaryPreview(JDialog preview) throws Exception {
        var apply = edt(() -> button(preview, "Apply"));
        var confirm = edt(() -> button(preview, "Confirm review"));
        if (edt(() -> confirm.isShowing() && confirm.isEnabled())) {
            var invocation = new FutureTask<Void>(() -> { confirm.doClick(0); return null; });
            SwingUtilities.invokeLater(invocation);
            await("ordinary preview confirmed review or opened its confirmation",
                    () -> invocation.isDone() || reviewConfirmation(preview).isPresent());
            edt(() -> {
                reviewConfirmation(preview).ifPresent(pane -> pane.setValue(JOptionPane.YES_OPTION));
                return null;
            });
            invocation.get(30, TimeUnit.SECONDS);
        }
        await("the ordinary preview is visible and has an applicable route",
                () -> preview.isShowing() && !preview.isModal() && apply.isShowing() && apply.isEnabled());
    }

    private static Optional<JOptionPane> reviewConfirmation(JDialog preview) {
        return Arrays.stream(Window.getWindows()).filter(JDialog.class::isInstance).map(JDialog.class::cast)
                .filter(dialog -> dialog.isShowing() && dialog.isModal() && dialog.getOwner() == preview
                        && "Confirm reviewed candidate".equals(dialog.getTitle()))
                .flatMap(dialog -> descendants(dialog, JOptionPane.class).stream())
                .filter(pane -> pane.getOptionType() == JOptionPane.YES_NO_OPTION).findFirst();
    }

    private static Session open(Path candidate, ReviewHostServices services) throws Exception {
        var plugin = edt(() -> {
            var loaded = new WayHeatmapTracerPlugin(new PluginInformation(candidate.toFile()), services);
            var menu = menuItem(item -> item.getAction() instanceof OpenHighwayReviewAction);
            require(menu.isEnabled(), "Review action did not attach to JOSM map frame");
            menu.doClick(0);
            MainApplication.getMainFrame().validate();
            return loaded;
        });
        await("native docked review panel is showing", () -> descendants(MainApplication.getMap(), HighwayReviewDialog.class)
                .stream().anyMatch(HighwayReviewDialog::isShowing));
        return edt(() -> new Session(plugin, descendants(MainApplication.getMap(), HighwayReviewDialog.class)
                .stream().filter(HighwayReviewDialog::isShowing).findFirst().orElseThrow()));
    }

    private static JMenuItem menuItem(Predicate<JMenuItem> matches) {
        return Arrays.stream(MainApplication.getMenu().moreToolsMenu.getMenuComponents())
                .filter(JMenuItem.class::isInstance).map(JMenuItem.class::cast).filter(matches).findFirst().orElseThrow();
    }

    private static void confirmReset(HighwayReviewDialog panel, String action, String scope, int count) throws Exception {
        click(panel, "Settings & details");
        var control = edt(() -> {
            var reset = button(panel, action);
            int x = reset.getWidth() / 2;
            int y = reset.getHeight() / 2;
            reset.scrollRectToVisible(new Rectangle(x, y, 1, 1));
            require(reset.isShowing() && reset.getVisibleRect().contains(x, y) && reset.isEnabled(),
                    "Reset action is not reachable in the dock: " + action);
            return reset;
        });
        SwingUtilities.invokeLater(() -> control.doClick(0));
        await("visible reset confirmation", () -> Arrays.stream(Window.getWindows())
                .anyMatch(window -> window instanceof JDialog dialog && dialog.isShowing() && dialog.isModal()
                        && dialog.getTitle().equals("Confirm status reset")));
        edt(() -> {
            var dialog = Arrays.stream(Window.getWindows())
                    .filter(window -> window instanceof JDialog d && d.isShowing() && d.getTitle().equals("Confirm status reset"))
                    .map(JDialog.class::cast).findFirst().orElseThrow();
            var pane = descendants(dialog, JOptionPane.class).get(0);
            var message = pane.getMessage().toString();
            require(message.contains(scope) && message.lines().anyMatch(line -> line.equals("Affected areas: " + count)),
                    "Reset confirmation did not disclose the expected scope and count");
            pane.setValue(JOptionPane.OK_OPTION);
            return null;
        });
        click(panel, "Back to findings");
    }

    private static ExistingShortcut reserveNext(AtomicInteger calls) {
        require(Shortcut.findShortcut(KeyEvent.VK_RIGHT, KEY_MODIFIERS).isEmpty(),
                "Synthetic pre-existing binding conflicts with stock JOSM");
        var shortcut = Shortcut.registerShortcut("missing-highway-smoke:existing", "Synthetic existing JOSM shortcut",
                KeyEvent.VK_RIGHT, Shortcut.ALT_SHIFT);
        var action = new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { calls.incrementAndGet(); }
        };
        MainApplication.registerActionShortcut(action, shortcut);
        require(shortcut.getKeyStroke() != null, "JOSM did not assign the synthetic existing shortcut");
        return new ExistingShortcut(shortcut, action);
    }

    private static KeyStroke reviewStroke(String operation, int expectedKey) throws Exception {
        return edt(() -> {
            var shortcut = Shortcut.findShortcut(expectedKey, KEY_MODIFIERS).orElseThrow();
            require(shortcut.getShortText().equals("wayheatmaptracer:review-" + operation)
                    && MainApplication.getRegisteredActionShortcut(shortcut) != null, "JOSM review shortcut is unbound: " + operation);
            return shortcut.getKeyStroke();
        });
    }

    private static void press(Robot robot, KeyStroke stroke) {
        require((stroke.getModifiers() & KEY_MODIFIERS) == KEY_MODIFIERS, "Unexpected review key modifier");
        robot.keyPress(KeyEvent.VK_ALT);
        robot.keyPress(KeyEvent.VK_SHIFT);
        robot.keyPress(stroke.getKeyCode());
        robot.keyRelease(stroke.getKeyCode());
        robot.keyRelease(KeyEvent.VK_SHIFT);
        robot.keyRelease(KeyEvent.VK_ALT);
        robot.waitForIdle();
    }

    private static void focusMap(MapView map) throws Exception {
        edt(() -> { map.requestFocusInWindow(); return null; });
        await("map owns keyboard focus", () -> map.isFocusOwner());
    }

    private static boolean visible(MapView map, LatLon point) {
        return map.getRealBounds().contains(point);
    }

    private static MapView map() { return MainApplication.getMap().mapView; }

    private static void selectAll(HighwayReviewDialog panel) throws Exception {
        click(panel, "Settings & details");
        edt(() -> {
            var combo = descendants(panel, JComboBox.class).stream()
                    .filter(c -> c.getItemCount() == 4 && "All".equals(c.getItemAt(1)))
                    .findFirst().orElseThrow();
            combo.scrollRectToVisible(new Rectangle(0, 0, combo.getWidth(), combo.getHeight()));
            require(combo.isShowing() && !combo.getVisibleRect().isEmpty(), "Finding filter is not visible");
            combo.setSelectedIndex(1);
            return null;
        });
        click(panel, "Back to findings");
    }

    private static void clickRow(Robot robot, HighwayReviewDialog panel, Predicate<String> matches) throws Exception {
        var received = new AtomicBoolean();
        var target = edt(() -> {
            JList<?> rows = rows(panel);
            int index = 0;
            while (index < rows.getModel().getSize() && !matches.test(rows.getModel().getElementAt(index).toString())) index++;
            require(index < rows.getModel().getSize(), "Target row missing");
            rows.ensureIndexIsVisible(index);
            var cell = rows.getCellBounds(index, index);
            var clippedCell = cell.intersection(rows.getVisibleRect());
            require(rows.isShowing() && !clippedCell.isEmpty(),
                    "Target row is clipped: cell=" + cell + ", visible list=" + rows.getVisibleRect());
            var point = new Point(clippedCell.x + Math.min(24, clippedCell.width / 2),
                    clippedCell.y + clippedCell.height / 2);
            SwingUtilities.convertPointToScreen(point, rows);
            var listener = new MouseAdapter() {
                @Override public void mouseReleased(MouseEvent event) {
                    if (SwingUtilities.isLeftMouseButton(event) && cell.contains(event.getPoint())) {
                        received.set(true);
                    }
                }
            };
            rows.addMouseListener(listener);
            return new RowClick(rows, point, listener);
        });
        try {
            robot.mouseMove(target.point().x, target.point().y);
            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
            robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
            robot.waitForIdle();
            require(received.get(), "Robot did not deliver a left-button release to the visible review row");
        } finally {
            edt(() -> {
                target.list().removeMouseListener(target.listener());
                return null;
            });
        }
    }

    private record RowClick(JList<?> list, Point point, MouseAdapter listener) { }

    private static boolean selected(HighwayReviewDialog panel, String reason) {
        Object selected = rows(panel).getSelectedValue();
        return selected != null && normalize(selected.toString()).contains(normalize(reason));
    }

    private static boolean deviationRow(String row) {
        return normalize(row).contains(normalize(SUSPICIOUS_DEVIATIONS));
    }

    private static boolean onlyOutsideMarkRemains(List<String> rows) {
        return rows.stream().filter(row -> status(row, "Done")).count() == 1
                && rows.stream().noneMatch(row -> status(row, "Ignored"));
    }

    private static JList<?> rows(HighwayReviewDialog panel) { return descendants(panel, JList.class).get(0); }

    private static List<String> rowTexts(HighwayReviewDialog panel) {
        var model = rows(panel).getModel();
        var list = new ArrayList<String>();
        for (int index = 0; index < model.getSize(); index++) list.add(model.getElementAt(index).toString());
        return list;
    }

    private static boolean matches(List<String> rows, String status, String... reasons) {
        return rows.size() == reasons.length && Arrays.stream(reasons).allMatch(reason ->
                rows.stream().anyMatch(row -> status(row, status) && normalize(row).contains(normalize(reason))));
    }

    private static boolean statuses(List<String> rows, String... statuses) {
        return rows.size() == statuses.length && Arrays.stream(statuses).allMatch(status ->
                rows.stream().anyMatch(row -> status(row, status)));
    }

    private static boolean status(String row, String status) {
        return normalize(row).startsWith(normalize(status));
    }

    private static List<String> visibleLabels(Container parent) {
        return descendants(parent, JLabel.class).stream().filter(JLabel::isShowing).map(JLabel::getText)
                .filter(label -> label != null && !label.isBlank()).toList();
    }

    private static boolean hasLabel(Container parent, String fragment) {
        String expected = normalize(fragment);
        return descendants(parent, JLabel.class).stream()
                .map(JLabel::getText)
                .filter(text -> text != null)
                .anyMatch(text -> normalize(text).contains(expected));
    }

    private static String normalize(String text) {
        return text.toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
    }

    private static JButton button(Container parent, String text) {
        return descendants(parent, JButton.class).stream().filter(button -> text.equals(button.getText()))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing button: " + text));
    }

    private static void click(Container parent, String text) throws Exception {
        edt(() -> {
            var button = button(parent, text);
            require(button.isShowing() && button.isEnabled(), "Button unavailable: " + text);
            button.doClick(0);
            return null;
        });
    }

    private static <T extends Component> List<T> descendants(Container root, Class<T> type) {
        var result = new ArrayList<T>();
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) result.add(type.cast(child));
            if (child instanceof Container nested) result.addAll(descendants(nested, type));
        }
        return result;
    }

    private static ManagedHeatmapConfig config(int zoom) {
        return new ManagedHeatmapConfig("synthetic-key", "synthetic-policy", "synthetic-signature", "synthetic-session",
                "all", "hot", "", ".*", AlignmentMode.PRECISE_SHAPE, TrackerMode.PROBABILISTIC,
                false, false, false, false, false, false, false, false, false, false,
                7, 4, 3.0, InferenceMode.RAW_HIGH_RESOLUTION, zoom, zoom - 1, 7.01, 1.56,
                IntensitySamplingMode.COLOR_MAPPING, 0L);
    }

    private static <T> T edt(Callable<T> task) throws Exception {
        var result = new FutureTask<>(task);
        SwingUtilities.invokeLater(result);
        return result.get(30, TimeUnit.SECONDS);
    }

    private static void await(String description, Callable<Boolean> condition) throws Exception {
        awaitOffEdt(description, () -> edt(condition));
    }

    private static void awaitOffEdt(String description, Callable<Boolean> condition) throws Exception {
        awaitOffEdt(description, condition, 55);
    }

    private static void awaitOffEdt(String description, Callable<Boolean> condition, int timeoutSeconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        do {
            if (condition.call()) return;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("Timed out waiting for " + description);
    }

    private static boolean field(String json, String name, String value) {
        return Pattern.compile("\"" + name + "\"\\s*:\\s*\"" + Pattern.quote(value) + "\"").matcher(json).find();
    }

    private static void assertClassOrigin(Class<?> type, Path jar, String expected) throws Exception {
        Path origin = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        require(origin.equals(jar.toRealPath()) && expected.equals(digest(origin)),
                "Unexpected code-source origin or digest for " + type.getSimpleName());
    }

    private static String digest(Path file) throws Exception {
        var sha = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(file)) {
            var buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) sha.update(buffer, 0, count);
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static void writeReceipt(Path path, Path run, boolean pass, String errorType, String jar, String host,
            String hostReceipt) throws Exception {
        var summary = new StringBuilder("{\n  \"schema\":\"missing-highway-gui-smoke-1\",\n")
                .append("  \"status\":\"").append(pass ? "PASS" : "FAIL").append("\",\n")
                .append("  \"errorType\":\"").append(errorType).append("\",\n")
                .append("  \"candidateSha256\":\"").append(jar).append("\",\n")
                .append("  \"hostSha256\":\"").append(host).append("\",\n")
                .append("  \"hostReceiptSha256\":\"").append(hostReceipt).append("\",\n")
                .append("  \"gitSha\":\"").append(validatedEnvironment("GITHUB_SHA", "[a-f0-9]{40}")).append("\",\n")
                .append("  \"runId\":\"").append(validatedEnvironment("GITHUB_RUN_ID", "[0-9]+")).append("\",\n")
                .append("  \"runAttempt\":\"").append(validatedEnvironment("GITHUB_RUN_ATTEMPT", "[0-9]+")).append("\",\n")
                .append("  \"checks\":[\n");
        boolean first = true;
        for (Check check : Check.values()) {
            if (!first) summary.append(",\n");
            first = false;
            summary.append("    {\"id\":\"").append(check.name()).append("\",\"status\":\"")
                    .append(Files.isRegularFile(run.resolve(check.name())) ? "PASS" : "REQUIRED_NOT_PASSED")
                    .append("\"}");
        }
        summary.append("\n  ],\n  \"liveRequests\":{");
        first = true;
        for (String phase : List.of("live", "live-preexisting")) {
            Path counts = run.resolve(phase + "-requests.json");
            if (!Files.isRegularFile(counts)) continue;
            if (!first) summary.append(',');
            first = false;
            summary.append("\n    \"").append(phase).append("\":").append(Files.readString(counts));
        }
        summary.append("\n  }\n}\n");
        Path temporary = Files.createTempFile(path.getParent(), "smoke-receipt-", ".json");
        Files.writeString(temporary, summary);
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String validatedEnvironment(String key, String format) {
        String value = System.getenv(key);
        return value != null && value.matches(format) ? value : "";
    }

    private static void passed(Path run, Check check) throws Exception {
        Files.createFile(run.resolve(check.name()));
        System.out.println("MISSING_HIGHWAY_SMOKE_PASS " + check.name());
    }

    private static void require(boolean condition, String failure) {
        if (!condition) throw new IllegalStateException(failure);
    }

    private record Session(WayHeatmapTracerPlugin plugin, HighwayReviewDialog panel) { }
    private record ExistingShortcut(Shortcut shortcut, AbstractAction action) { }

    /** One native tile contains separated controls; the east tile is intentionally unseeded. */
    private static final class LiveScene {
        private static final int ZOOM = 15;
        private static final int TILE_X = (1 << (ZOOM - 1)) + 2;
        private static final int TILE_Y = 9500;
        private static final int STANDALONE_NODE_ID = 9091;
        private static final double RIDGE_Y = 257.5;
        private static final LatLon MISSING = point(139, RIDGE_Y);
        private static final LatLon DEVIATION = point(258, RIDGE_Y);
        private static final LatLon ALIGNED = point(421, RIDGE_Y);
        private static final LatLon OSM_HOLE = point(329, RIDGE_Y);
        private static final LatLon MISSING_TILE = point(550, RIDGE_Y);
        // Eight native pixels here are about 9.5 m, between the 6 m explanation
        // tolerance and 12 m comparison radius. Only the first road has its own ridge.
        private static final double ROAD_OFFSET = 8;
        private static final List<Road> ROADS = List.of(new Road(901, 139, RIDGE_Y + ROAD_OFFSET),
                new Road(902, 258, RIDGE_Y + ROAD_OFFSET), new Road(903, 421, RIDGE_Y));

        private record Road(int id, int x, double y) {
            LatLon start() { return point(x - 51, y); }
            LatLon end() { return point(x + 51, y); }
        }

        static ManagedTileAddress address(int dx, int dy) {
            return new ManagedTileAddress("all", "hot", ZOOM, TILE_X + dx, TILE_Y + dy);
        }

        static List<Bounds> downloadBounds() {
            return List.of(bounds(73, 321, 190, 340), bounds(321, 337, 190, 340), bounds(337, 580, 190, 340));
        }

        static Bounds viewport() { return bounds(42, 600, 165, 365); }

        private static Bounds bounds(int left, int right, int top, int bottom) {
            return new Bounds(point(left, bottom), point(right, top));
        }

        private static LatLon point(double x, double y) {
            double grid = (1 << ZOOM) * (double) TILE;
            double worldX = TILE_X * (double) TILE + x;
            double worldY = TILE_Y * (double) TILE + y;
            return new LatLon(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * worldY / grid)))),
                    worldX / grid * 360 - 180);
        }

        private static void ridge(BufferedImage image, int centerX, double centerY) {
            int left = centerX - 40;
            int right = centerX + 40;
            for (int y = (int) centerY - 3; y <= (int) centerY + 3; y++) {
                for (int x = left - 3; x <= right + 3; x++) {
                    double distance = Math.hypot(x - Math.max(left, Math.min(x, right)), y + .5 - centerY);
                    int intensity = (int) Math.round(255 * Math.max(0, 1 - distance / 2.1));
                    image.setRGB(x, y, intensity * 0x010101);
                }
            }
        }

        static void seedTiles(long generation) throws IOException {
            var cache = new ManagedTileCache(PluginDirectories.ensurePluginDataDirectory().toPath()
                    .resolve("managed-source-tile-cache"), new TileDecoderClassifier());
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 2; x++) {
                    if (x == 1 && y == 0) continue;
                    var image = new BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_RGB);
                    if (x == 0 && y == 0) {
                        ROADS.forEach(road -> ridge(image, road.x(), RIDGE_Y));
                        ridge(image, ROADS.get(0).x(), ROADS.get(0).y());
                    }
                    var path = cache.path(new ManagedTileGeneration(generation), address(x, y));
                    Files.createDirectories(path.getParent());
                    require(ImageIO.write(image, "png", path.toFile()), "Could not write synthetic cache tile");
                }
            }
        }

        static byte[] osmXml(Bounds bounds, boolean addUnexplainedHighway) {
            var xml = new StringBuilder("<osm version=\"0.6\" generator=\"public-live-review-smoke\">")
                .append("<bounds origin=\"OpenStreetMap server\" minlat=\"").append(bounds.getMinLat())
                .append("\" minlon=\"").append(bounds.getMinLon()).append("\" maxlat=\"").append(bounds.getMaxLat())
                .append("\" maxlon=\"").append(bounds.getMaxLon()).append("\"/>");
            // Stock JOSM keeps a data source for a nonempty download. A standalone
            // node makes the middle rectangle nonempty without supplying a highway witness.
            if (bounds.contains(OSM_HOLE)) appendNode(xml, STANDALONE_NODE_ID, OSM_HOLE);
            for (var road : ROADS) {
                var a = road.start();
                var b = road.end();
                if (a.lat() < bounds.getMinLat() || a.lat() > bounds.getMaxLat()
                        || a.lon() > bounds.getMaxLon() || b.lon() < bounds.getMinLon()) continue;
                appendNode(xml, road.id() * 10 + 1, a);
                appendNode(xml, road.id() * 10 + 2, b);
                xml.append("<way id=\"").append(road.id()).append("\" version=\"7\"><nd ref=\"")
                        .append(road.id() * 10 + 1).append("\"/><nd ref=\"").append(road.id() * 10 + 2)
                        .append("\"/><tag k=\"highway\" v=\"path\"/></way>");
            }
            if (addUnexplainedHighway && bounds.contains(MISSING)) {
                appendNode(xml, 9041, MISSING);
                appendNode(xml, 9042, point(159, RIDGE_Y));
                xml.append("<way id=\"904\" version=\"1\"><nd ref=\"9041\"/><nd ref=\"9042\"/><tag k=\"highway\" v=\"path\"/></way>");
            }
            return xml.append("</osm>").toString().getBytes(StandardCharsets.UTF_8);
        }

        private static void appendNode(StringBuilder xml, int id, LatLon location) {
            xml.append("<node id=\"").append(id).append("\" version=\"4\" lat=\"").append(location.lat())
                    .append("\" lon=\"").append(location.lon()).append("\"/>");
        }
    }

    private static final class LiveMapApi implements AutoCloseable {
        private final HttpServer server;
        private final AtomicInteger mapCalls = new AtomicInteger();
        private final AtomicInteger uncachedMapCalls = new AtomicInteger();
        private final AtomicInteger capabilitiesCalls = new AtomicInteger();
        private final AtomicInteger unexpectedCalls = new AtomicInteger();
        private volatile boolean addUnexplainedHighway;

        LiveMapApi() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        String url() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/api"; }

        private void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                var path = exchange.getRequestURI().getPath();
                var query = exchange.getRequestURI().getQuery();
                byte[] content;
                if (path.equals("/api/capabilities") || path.equals("/api/0.6/capabilities")) {
                    capabilitiesCalls.incrementAndGet();
                    content = """
                            <osm version="0.6"><api><version minimum="0.6" maximum="0.6"/>
                            <area maximum="0.25"/><status database="online" api="online" gpx="online"/>
                            </api></osm>
                            """.getBytes(StandardCharsets.UTF_8);
                } else if (path.equals("/api/0.6/map") && query != null && query.startsWith("bbox=")) {
                    String[] edges = query.substring(5).split(",");
                    if (edges.length != 4) {
                        unexpectedCalls.incrementAndGet();
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    var bounds = new Bounds(Double.parseDouble(edges[1]), Double.parseDouble(edges[0]),
                            Double.parseDouble(edges[3]), Double.parseDouble(edges[2]));
                    mapCalls.incrementAndGet();
                    if ("no-cache".equals(exchange.getRequestHeaders().getFirst("Cache-Control"))) {
                        uncachedMapCalls.incrementAndGet();
                    }
                    content = LiveScene.osmXml(bounds, addUnexplainedHighway);
                } else {
                    unexpectedCalls.incrementAndGet();
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "text/xml");
                exchange.sendResponseHeaders(200, content.length);
                exchange.getResponseBody().write(content);
            }
        }

        @Override public void close() { server.stop(0); }
    }

    /** Two small downloaded rectangles comfortably inside separate native tiles. */
    private record Scene(int tileX, boolean hasNearbyRoad) {
        private static final int TILE_Y = 19000;
        private static final double RIDGE_Y = 256.5;

        ManagedTileAddress address() { return new ManagedTileAddress("all", "hot", ZOOM, tileX, TILE_Y); }
        LatLon ridge() { return point(256, RIDGE_Y); }
        Bounds footprint() { return new Bounds(point(80, 411), point(432, 101)); }
        Bounds viewport() { return new Bounds(point(200, 310), point(312, 202)); }

        LatLon point(double pixelX, double pixelY) {
            double worldX = tileX * (double) TILE + pixelX;
            double worldY = TILE_Y * (double) TILE + pixelY;
            return new LatLon(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * worldY / GRID)))),
                    worldX / GRID * 360 - 180);
        }

        byte[] png() throws Exception {
            var image = new BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_RGB);
            for (int y = 252; y < 261; y++) {
                for (int x = 208; x < 305; x++) {
                    double distance = Math.hypot(x - Math.max(213, Math.min(x, 299)), y + .5 - RIDGE_Y);
                    int intensity = (int) Math.round(255 * Math.max(0, 1 - distance / 2.1));
                    image.setRGB(x, y, intensity * 0x010101);
                }
            }
            var stream = new ByteArrayOutputStream();
            require(ImageIO.write(image, "png", stream), "No PNG image writer for fixture");
            return stream.toByteArray();
        }

        void addWay(DataSet data, long id) {
            double pixelY = RIDGE_Y + (hasNearbyRoad ? 15 : 100);
            var first = new Node(id * 10 + 1, 3);
            var second = new Node(id * 10 + 2, 4);
            first.setCoor(point(197, pixelY));
            second.setCoor(point(315, pixelY));
            first.put("source", "synthetic");
            var way = new Way(id, 7);
            way.setNodes(List.of(first, second));
            way.put("highway", "path");
            way.put("name", "Synthetic review control");
            data.addPrimitive(first);
            data.addPrimitive(second);
            data.addPrimitive(way);
        }
    }

    private record ReviewFixture(OsmDataLayer full, OsmDataLayer limited, OsmDataLayer noFootprint) {
        static ReviewFixture create(Scene missing, Scene deviation) {
            var full = addLayer("Two downloaded areas", true, missing, deviation);
            var limited = addLayer("First downloaded area only", true, missing);
            var noFootprint = addLayer("No recorded download", false, missing);
            MainApplication.getLayerManager().setActiveLayer(full);
            var history = UndoRedoHandler.getInstance();
            var tagged = full.getDataSet().getWays().iterator().next();
            history.add(new ChangePropertyCommand(tagged, "survey:marker", "fixture-undo"));
            history.add(new ChangePropertyCommand(tagged, "survey:marker", "fixture-redo"));
            history.undo();
            require(!history.getUndoCommands().isEmpty() && !history.getRedoCommands().isEmpty(),
                    "Fixture must begin with existing Undo and Redo entries");
            return new ReviewFixture(full, limited, noFootprint);
        }

        private static OsmDataLayer addLayer(String name, boolean includeBounds, Scene... scenes) {
            var data = new DataSet();
            long id = 100;
            for (Scene scene : scenes) {
                if (includeBounds) data.addDataSource(new DataSource(scene.footprint(), "synthetic-download"));
                scene.addWay(data, id++);
            }
            var layer = new OsmDataLayer(data, name, null);
            MainApplication.getLayerManager().addLayer(layer);
            return layer;
        }

        OsmSnapshot snapshot() {
            return new OsmSnapshot(List.of(full, limited, noFootprint).stream()
                    .map(layer -> primitiveStates(layer.getDataSet())).toList(), history());
        }
    }

    private record OsmSnapshot(List<List<PrimitiveState>> layers, History history) { }
    private record PrimitiveState(long id, String type, int version, java.util.Map<String, String> tags,
            List<Boolean> flags, LatLon coordinate, List<Long> occurrences) { }

    private static List<PrimitiveState> primitiveStates(DataSet data) {
        return data.<OsmPrimitive>getPrimitives(primitive -> true).stream().map(primitive ->
                new PrimitiveState(primitive.getUniqueId(), primitive.getType().name(), primitive.getVersion(),
                        java.util.Map.copyOf(primitive.getKeys()),
                        List.of(primitive.isModified(), primitive.isDeleted(), primitive.isIncomplete(), primitive.isVisible()),
                        primitive instanceof Node node ? node.getCoor() : null,
                        primitive instanceof Way way ? way.getNodes().stream().map(Node::getUniqueId).toList() : List.of()))
                .sorted(Comparator.comparing(PrimitiveState::type).thenComparingLong(PrimitiveState::id)).toList();
    }

    private record History(List<?> undo, List<?> redo) { }

    private static History history() {
        var history = UndoRedoHandler.getInstance();
        return new History(List.copyOf(history.getUndoCommands()), List.copyOf(history.getRedoCommands()));
    }
}
