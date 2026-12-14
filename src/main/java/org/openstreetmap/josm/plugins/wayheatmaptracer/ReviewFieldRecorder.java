package org.openstreetmap.josm.plugins.wayheatmaptracer;

import java.awt.Component;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import jakarta.json.Json;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.review.*;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;
import org.openstreetmap.josm.plugins.wayheatmaptracer.ui.HighwayReviewDialog;

/** EDT-owned recording controls. Export has its own worker, independent of the scan queue. */
final class ReviewFieldRecorder {
    private final Component parent;
    private final HighwayReviewDialog dialog;
    private final ReviewHostServices services;
    private final Supplier<ReviewHostServices.LiveView> captureView;
    private final Supplier<OsmDataLayer> layer;
    private final Supplier<HighwayReviewController.View> state;
    private final Supplier<Thread> scanThread;
    private final ExecutorService scanQueue;
    private final String buildVersion;
    private final ExecutorService files = Executors.newSingleThreadExecutor(task -> {
        Thread t = new Thread(task, "wayheatmaptracer-review-export");
        t.setDaemon(true);
        return t;
    });
    private static final String EXPORT_DIRECTORY = "wayheatmaptracer.missingHighway.exportDirectory";
    private static final String INTRO = "Records the active OSM layer, your edits and local imagery. Start before scanning or editing.";
    private String notice = INTRO;
    private boolean closed, writing;
    private Recording active;

    private static final class Recording {
        final DataSet dataset;
        final ReviewRecordingImagery imagery;
        volatile ReviewDebugSession session;
        volatile ReviewOsmEvidence.Snapshot before;
        volatile boolean ready;
        Recording(DataSet dataset, ReviewHostServices services) {
            this.dataset = dataset;
            imagery = new ReviewRecordingImagery(services.coordinator());
        }
    }

    ReviewFieldRecorder(Component parent, HighwayReviewDialog dialog, ReviewHostServices services,
            Supplier<ReviewHostServices.LiveView> captureView, Supplier<OsmDataLayer> layer,
            Supplier<HighwayReviewController.View> state, Supplier<Thread> scanThread, ExecutorService scanQueue, String buildVersion) {
        this.parent = parent;
        this.dialog = dialog;
        this.services = services;
        this.captureView = captureView;
        this.layer = layer;
        this.state = state;
        this.scanThread = scanThread;
        this.scanQueue = scanQueue;
        this.buildVersion = buildVersion == null ? "unknown" : buildVersion;
    }

    void refresh() {
        boolean ready = active != null && active.ready;
        dialog.recordingControls(!closed && active == null && layer.get() != null, ready && !writing,
                ready && sameLayer() && active.session.canLabel() && !state.get().stale()
                        && !state.get().selectedRows().isEmpty()
                        && state.get().selectedRows().stream().noneMatch(row -> row.portions().isEmpty()), notice);
    }
    private boolean sameLayer() {
        OsmDataLayer current = layer.get();
        return active != null && current != null && current.getDataSet() == active.dataset;
    }
    void start() {
        if (closed || active != null || layer.get() == null) return;
        Recording r = new Recording(layer.get().getDataSet(), services);
        active = r;
        rememberDisplay(r);
        notice = "Preparing the baseline. Wait for ‘Recording’ before editing or scanning.";
        refresh();
        files.execute(() -> {
            try {
                r.session = new ReviewDebugSession(Files.createTempDirectory("wayheatmap-review-"),
                        buildVersion);
                Path dir = r.session.baseline();
                try {
                    r.before = ReviewOsmEvidence.captureForExport(r.dataset, dir.resolve("before.osm"));
                    r.before.writeIncompleteJson(dir.resolve("before-extra.json"));
                } catch (ReviewOsmEvidence.Busy busy) {
                    r.session.event("baseline-unavailable-dataset-busy", Json.createObjectBuilder());
                }
                SwingUtilities.invokeLater(() -> {
                    if (active != r || closed) return;
                    r.ready = true;
                    notice = r.before == null
                            ? "Recording diagnostic events. OSM is busy. Restart this recording before editing if you need an edit comparison."
                            : "Recording. Scan one or more views, label examples or edit this OSM layer, then save the ZIP.";
                    refresh();
                });
            } catch (IOException | RuntimeException error) {
                SwingUtilities.invokeLater(() -> {
                    if (active != r || closed) return;
                    end();
                    notice = "Could not capture the OSM baseline (" + error.getClass().getSimpleName() + "). Check space and start again.";
                    refresh();
                });
            }
        });
    }

    private void rememberDisplay(Recording r) {
        if (!sameLayer()) return;
        try {
            var display = captureView.get().display();
            r.imagery.remember(display.source(), display.registration());
        } catch (RuntimeException unavailable) {
            if (r.session != null) r.session.event("no-current-display",
                    Json.createObjectBuilder().add("exception", ReviewDebugSession.safeException(unavailable)));
        }
    }

    void event(String kind, jakarta.json.JsonObjectBuilder details) {
        if (recording()) active.session.event(kind, details);
    }
    boolean recording() { return sameLayer() && active.ready; }
    ReviewOsmCoverage.ReadObserver verificationObserver() {
        if (!recording()) return null;
        var session = active.session;
        return (bounds, stage, error) -> {
            var detail = Json.createObjectBuilder().add("stage", stage).add("bboxLonLat", Json.createArrayBuilder()
                    .add(bounds.getMinLon()).add(bounds.getMinLat()).add(bounds.getMaxLon()).add(bounds.getMaxLat()));
            if (error != null) detail.add("exception", ReviewDebugSession.safeException(error));
            session.event("osm-map-read", detail);
        };
    }
    ReviewDebugSession.Scan scan(ReviewHostServices.LiveView view, ReviewScanOptions options,
                                 ReviewScanInput.Footprint fallback) {
        if (!sameLayer() || !active.ready) return null;
        if (view != null) active.imagery.remember(view.display().source(), view.display().registration());
        var attempt = active.session.scan(view == null ? fallback : view.display().viewport(), options);
        if (attempt == null) {
            notice = "32 scans recorded. Save this ZIP and start another recording to capture further scans.";
            refresh();
        }
        return attempt;
    }

    void label() {
        if (!sameLayer() || !active.ready || !active.session.canLabel()) return;
        var view = state.get();
        if (view.stale() || view.selectedRows().isEmpty()) return;
        var choices = new JComboBox<>(new String[]{"Existing highway is close enough", "Existing highway needs moving",
                "A way is missing", "Other false detection"});
        var ways = active.dataset.getSelectedWays();
        var selectedWay = ways.size() == 1 ? ways.iterator().next() : null;
        Long id = selectedWay == null ? null : selectedWay.getUniqueId();
        var link = new JCheckBox(id == null ? "Select one OSM way to link it (optional)" : "Link selected OSM way " + id);
        link.setEnabled(id != null);
        var r = active;
        var selected = view.selectedRows();
        int scanId = r.session.publishedScanId();
        if (JOptionPane.showConfirmDialog(parent, new Object[]{"Your assessment of the selected findings", choices, link},
                "Label finding for debug ZIP", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        if (r != active || !sameLayer() || view != state.get() || r.session.publishedScanId() != scanId
                || state.get().stale() || !selected.equals(state.get().selectedRows())) return;
        if (link.isSelected()) {
            var currentWays = r.dataset.getSelectedWays();
            if (selectedWay == null || currentWays.size() != 1 || currentWays.iterator().next() != selectedWay
                    || selectedWay.isDeleted() || selectedWay.getDataSet() != r.dataset || selectedWay.getUniqueId() != id) {
                notice = "The selected OSM way changed. Select it again before labelling.";
                refresh();
                return;
            }
        }
        try {
            r.session.label(selected, ReviewDebugSession.Label.values()[choices.getSelectedIndex()], link.isSelected() ? id : null);
            notice = "Assessment recorded for " + selected.size() + " selected finding(s).";
        } catch (IllegalStateException unavailable) { notice = unavailable.getMessage(); }
        refresh();
    }
    void chooseSave() {
        if (active == null || !active.ready || writing) return;
        var chooser = new JFileChooser();
        var lastDirectory = new java.io.File(Config.getPref().get(EXPORT_DIRECTORY, ""));
        if (lastDirectory.isDirectory()) chooser.setCurrentDirectory(lastDirectory);
        chooser.setDialogTitle("Save private missing-highway review ZIP");
        chooser.setSelectedFile(new java.io.File(chooser.getCurrentDirectory(),
                "missing-highway-review-" + System.currentTimeMillis() + ".zip"));
        if (chooser.showSaveDialog(parent) == JFileChooser.APPROVE_OPTION) save(chooser.getSelectedFile().toPath());
    }
    void save(Path target) {
        var r = active;
        if (r == null || !r.ready || writing) return;
        rememberDisplay(r);
        writing = true;
        notice = "Saving a private snapshot. Recording continues.";
        refresh();
        var view = state.get();
        var savedState = Json.createObjectBuilder().add("recordedLayerActive", sameLayer());
        if (sameLayer()) savedState.add("scanState", view.scanState().name()).add("failure", view.failure().name())
                .add("stale", view.stale()).add("scanEnabled", view.actions().canScan())
                .add("displayedRows", view.rows().size());
        r.session.event("save-request", savedState);
        files.execute(() -> {
            String result;
            boolean saved = false;
            try {
                var incomplete = new java.util.concurrent.atomic.AtomicBoolean();
                r.session.save(target, scanThread.get(), dir -> {
                    Path edited = Files.createDirectory(dir.resolve("edited"));
                    var bounds = new java.util.ArrayList<>(r.session.labelBounds());
                    var osmStatus = Json.createObjectBuilder().add("baselineAvailable", r.before != null);
                    try {
                        var after = ReviewOsmEvidence.captureForExport(r.dataset, edited.resolve("after.osm"));
                        after.writeIncompleteJson(edited.resolve("after-extra.json"));
                        osmStatus.add("after", "captured").add("afterCapturedAt", java.time.Instant.now().toString());
                        if (r.before != null) {
                            var delta = ReviewOsmEvidence.compare(r.before, after);
                            delta.writeJson(edited.resolve("changes.json"));
                            delta.extents().forEach(b -> bounds.add(new Bounds(b.minLat(), b.minLon(), b.maxLat(), b.maxLon())));
                        }
                    } catch (ReviewOsmEvidence.Busy busy) {
                        incomplete.set(true);
                        osmStatus.add("after", "dataset-busy");
                    }
                    Files.writeString(edited.resolve("snapshot-status.json"), osmStatus.build().toString());
                    r.imagery.write(dir, bounds, new CancellationToken());
                });
                saved = true;
                result = "Saved " + target.getFileName() + (incomplete.get()
                        ? ". The OSM layer was busy. Save again later to include its edits."
                        : ". Recording continues until you end it.");
            } catch (java.nio.file.FileAlreadyExistsException exists) {
                result = "That file already exists. Choose a new ZIP filename.";
            } catch (IOException | RuntimeException error) {
                r.session.event("export-failure", Json.createObjectBuilder().add("exception", ReviewDebugSession.safeException(error)));
                result = "ZIP could not be saved (" + error.getClass().getSimpleName() + "). Check space and retry. Recording is retained.";
            }
            String message = result;
            Path savedDirectory = saved ? target.toAbsolutePath().normalize().getParent() : null;
            SwingUtilities.invokeLater(() -> {
                if (savedDirectory != null) Config.getPref().put(EXPORT_DIRECTORY, savedDirectory.toString());
                if (r == active && !closed) { writing = false; notice = message; refresh(); }
            });
        });
    }

    void confirmEnd() {
        if (active != null && !writing && JOptionPane.showConfirmDialog(parent,
                "End this recording and discard its temporary files? Any ZIP already saved is kept.",
                "End recording", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) end();
    }
    private void end() {
        var r = active;
        active = null;
        writing = false;
        if (r != null) {
            r.imagery.close();
            // The archive writer and scan writer must both finish before removing their private spool.
            scanQueue.execute(() -> files.execute(() -> {
                if (r.session != null) try { r.session.discard(); }
                catch (IOException error) { org.openstreetmap.josm.tools.Logging.warn("Could not remove review recording temporary files."); }
            }));
        }
        notice = INTRO;
        if (!closed) refresh();
    }
    void close() {
        closed = true;
        end();
        scanQueue.execute(files::shutdown);
    }
}
