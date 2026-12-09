package org.openstreetmap.josm.plugins.wayheatmaptracer;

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
import java.lang.management.ManagementFactory;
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
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.DataSource;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.Version;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.PluginInformation;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.AlignWayAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.actions.OpenHighwayReviewAction;
import org.openstreetmap.josm.plugins.wayheatmaptracer.config.PluginPreferences;
import org.openstreetmap.josm.plugins.wayheatmaptracer.imagery.ManagedHeatmapLayer;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.AlignmentSourceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.GeometryCleanupConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.InferenceMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.IntensitySamplingMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.ManagedHeatmapConfig;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.RecoverySettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TrackerMode;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.TracingSettings;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ManagedReviewRasterReader;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanOptions;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewScanSnapshot.OsmProvenance;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.ReviewSourceCapabilities.Permission;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CredentialSnapshot;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileAddress;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileCache;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.ManagedTileGeneration;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileDecoderClassifier;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchCoordinator;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileFetchStatus;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TilePurpose;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TileReliabilityPolicy;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.TransportResponse;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.HighwayReviewDialog;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Shortcut;

/** Qualifies the published validation artifact using two independent, offline JOSM launches. */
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
        OSM_UNCHANGED_AFTER_RESTART, MANAGED_OPACITY, ORDINARY_TRACING_PREVIEW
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
            require("child".equals(args[6]) && (phase.equals("first") || phase.equals("restart") || phase.equals("sample")),
                    "Invalid JOSM launch phase");
            assertClassOrigin(WayHeatmapTracerPlugin.class, candidate, args[3]);
            assertClassOrigin(HighwayReviewDialog.class, candidate, args[3]);
            assertClassOrigin(MainApplication.class, Path.of(args[4]), args[5]);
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
            confirmReset(panel, "Clear all statuses", "all saved areas", 2);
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

        edt(() -> {
            MainApplication.getLayerManager().setActiveLayer(fixture.limited());
            map().zoomTo(missing.viewport());
            return null;
        });
        await("area reset enabled in subset layer", () -> button(panel, "Clear statuses in downloaded area").isEnabled());
        confirmReset(panel, "Clear statuses in downloaded area", "active downloaded area", 1);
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

        confirmReset(panel, "Clear all statuses", "all saved areas, sources and activities", 1);
        await("global reset reopens both areas without scanning", () ->
                hasLabel(panel, "Scan: COMPLETE") && matches(rowTexts(panel), "To review", "Missing way", SUSPICIOUS_DEVIATIONS));
        passed(run, Check.GLOBAL_RESET);

        edt(() -> { MainApplication.getLayerManager().setActiveLayer(fixture.noFootprint()); return null; });
        await("no known downloaded footprint is explained and disables workflow", () ->
                hasLabel(panel, "No known downloaded OSM area in the active layer")
                && !button(panel, "Prepare imagery").isEnabled()
                && !button(panel, "Scan for missing paths").isEnabled()
                && !button(panel, "Clear statuses in downloaded area").isEnabled());
        require(fixture.noFootprint().getDataSet().getDataSources().isEmpty(), "No-footprint fixture has source bounds");
        passed(run, Check.NO_DOWNLOAD_FOOTPRINT);
        require(calls.get() == 0, "Cached prepare or local scan triggered transport after restart");
        require(edt(fixture::snapshot).equals(before), "Review changed OSM or Undo/Redo after restart");
        passed(run, Check.OSM_UNCHANGED_AFTER_RESTART);
    }

    private static void ordinaryTracing(Path run) throws Exception {
        var fixture = PublicGuiSmokeFixture.create(run.resolve("tracing"));
        var config = config(15);
        PluginPreferences.save(config);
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
            require(message.contains(scope) && message.contains("Affected saved areas: " + count),
                    "Reset confirmation did not disclose the expected scope and count");
            pane.setValue(JOptionPane.OK_OPTION);
            return null;
        });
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
        edt(() -> {
            descendants(panel, JComboBox.class).stream()
                    .filter(combo -> combo.getItemCount() == 4 && "All".equals(combo.getItemAt(1)))
                    .findFirst().orElseThrow().setSelectedIndex(1);
            return null;
        });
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
            require(button.isEnabled(), "Button unavailable: " + text);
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
        summary.append("\n  ]\n}\n");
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
