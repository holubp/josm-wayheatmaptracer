# Troubleshooting WayHeatmapTracer

[First use](README.md) · [Examples](USER-GUIDE.md) · [Settings](SETTINGS.md)

| Symptom | Start here |
| --- | --- |
| Missing menu or shortcut | [Check the installation](#i-cannot-find-the-plugin) |
| The map is blank, or a warning appears | [Check the heatmap](#the-heatmap-is-blank) |
| Align follows the wrong path | [Check the selected stretch](#the-preview-follows-the-wrong-path) |
| Apply is disabled or a refinement fails | [Read the reason](#i-cannot-apply-the-preview) |
| Missing Highway Review skips areas or finds nothing | [Check coverage](#the-scan-is-partial) |
| The plugin missed a line or flagged a mapped road | [Inspect one place](#why-was-this-line-skipped) |
| The scan appears stuck | [Save a recording while it is stuck](#record-a-scan) |

## I cannot find the plugin

Check the installed version under **Preferences → Plugins**. Enable
`wayheatmaptracer` and restart JOSM. [Check the requirements and installation
steps](README.md#install-or-update). Look in **More tools**. If the menu
works but a shortcut does something else, check **Preferences → Keyboard
Shortcuts** for conflicts or a saved assignment.

## The heatmap is blank

Open **Heatmap Layer Settings** (`Ctrl+Shift+U`) in a view with known activity.
Check the activity, colour and layer visibility. Save the settings. With
managed access, the plugin checks up to five visible locations at zoom 15
in the selected colour. Success is silent. Seeing a cached image alone
does not confirm that fresh tiles are available.

| Message or symptom | What to do |
| --- | --- |
| Authentication failed | [Replace all four access values](SETTINGS.md#copy-the-four-values) from a fresh signed-in session and save. |
| Rate limited | Wait until the displayed retry time. Repainting or toggling a layer cannot shorten the wait. |
| No tile at probe coordinate | Try another area with known activity. It may be a local gap. Confirmed missing tiles appear transparent. |
| Wrong image even after refreshing access | Use **Bypass managed tile cache...** once, then **OK**. This requests fresh tiles and keeps the saved credentials. |
| Another layer says “No tiles at this zoom level” | Check which layer issued the warning. Try a supported zoom and check the managed source separately. |

For a visible layer without managed access, check its exact title and
[which source is selected](SETTINGS.md#starting-alignment).

## The preview follows the wrong path

1. Check which way and endpoints are selected. If only one stretch is
   wrong, [work between junctions](USER-GUIDE.md#3-a-long-way-with-junctions).
2. Compare the candidate lines. At a fork, check where each one goes.
   Try **Refine using A** if the preview switches paths, or narrow the
   [search distance](SETTINGS.md#search-distance) and align again.
3. If straight segments cut the corners, try **Precise Shape**. If the
   intended line is invisible or ambiguous, cancel and use other evidence.

## I cannot apply the preview

- **Review required.** Inspect the entire selected line and read the
  warnings. Confirm only when you can justify that exact proposal.
  A blocked proposal cannot be confirmed.
- **No route or weak signal.** Check the imagery, compare other available
  candidates and try a shorter stretch. A smooth line spanning a gap may
  have little evidence underneath.
- **Incomplete data, shared nodes or a repeated node.** Download missing
  data, including required relation members. Keep shared connections unless
  you can verify a change. Try a simpler section with unique endpoints.
- **The existing nodes cannot follow the proposed shape.** Use **Retry A
  in Precise Shape** or **Retry B in Precise Shape** when offered. If the
  first alignment itself fails, select the way again and use the shortcut for
  **WayHeatmapTracer: Align Way to Heatmap Precisely**. [Find the active shortcut](USER-GUIDE.md#keyboard-shortcuts).
- **Read-only preview.** Some A/B results covering several stretches on
  a rendered layer cannot be applied safely. Try one stretch or configured
  managed imagery.
- **The source changed.** After editing the selected way, changing settings
  or switching sources, start a fresh alignment. Do the same if JOSM cannot
  safely redo the edit.

### A refinement reached a limit

Try a shorter section first. **Cancel** stops the operation. When the
**Refinement limits** prompt appears, read both checked boxes before
confirming. One permits extra computation or memory use. The other
permits a larger edit. Untick any permission you do not want to grant.
The decision concerns that operation. Other safety checks still apply.

If the optional step fails, inspect the previous proposal. You can
usually select another result or apply a valid earlier proposal. Export
diagnostics before starting a fresh alignment if you want to report the failure.

## The scan is partial

Use an editable OSM layer, Web Mercator and one visible managed heatmap.
Click **Scan this view**. The first scan checks downloaded areas against
the active OSM API. Repeat scans reuse current checks. **Verify OSM
coverage** repeats just that step.

Open **Settings & details → Coverage overlay**. Distinguish missing imagery,
unverified OSM coverage and too little surrounding information to compare
a trace. Download the necessary OSM area, let the heatmap load normally,
then scan again. Verification and scanning request no additional heatmap
tiles. **Prepare imagery** is unavailable in the ordinary panel.

If the scan reached its result limit, zoom into the skipped area and scan
that view. If the list looks empty, clear **In view only**, choose **All
types** and set **Show findings** to **All**. In a short sidebar, scroll
to reach additional controls. Choose **Back to findings** to return.

## Why was this line skipped?

Centre the spot on the map. In **Settings & details**, click **Explain map
centre**. The last scan reports coverage and, when available, the nearest
measured stretch within 5 m. Check whether it matched a road, fell short
of the minimum length or qualified as a finding. Visible dots may never
have formed a continuous line. [Compare the scan thresholds](SETTINGS.md#scan-thresholds).

### A mapped road appears as a missing way

Select **one** finding and click **Copy debug info** beside **To review**.
Paste the report into a private note to check the measurements and the way ID. A nearby road may only cross
the trace briefly. A second parallel strip may also exist. If a single
strip closely follows the mapped road throughout, treat it as a possible
false alarm. The report includes coordinates and can include OSM identifiers.
Use its original scan ID and row and part numbers to find the corresponding
evidence in a private recording. Edits and filters can change the displayed
finding while its original comparison stays the same. The closest comparison
candidate may differ from the way that explained a stretch. The report marks
unavailable measurements explicitly. Recordings retain scan references, available
measurements and review labels within the existing recording size limit.

## Report a problem

Start with the plugin version, the steps you took, what you expected and
what happened. Keep ZIPs and copied reports private. Review the contents
before sharing. Credentials are redacted from exports, but locations,
edits, imagery and logs can still be sensitive. Never share cookies,
preference files or signed URLs.

### Record a scan

If recording is already on and the scan has stopped responding, click
**Save review ZIP…** now. Do this before cancelling or restarting JOSM.
If you were not recording, start a recording and try to reproduce the issue.

In **Settings & details**, click **Start recording**
before editing. Wait for **Recording**, then scan as many views as needed in the
same OSM layer. Each attempt keeps its own footprint, thresholds, coverage,
and results, including views with no findings. You can draw missing ways or
adjust existing ones in that layer. The ZIP compares the layer before and
after. Unmarked areas are unknown, and the examples need not be exhaustive.

If a **Missing way** finding follows an existing highway, select the finding
and open **Settings & details → Label selected finding…**. Choose **Existing
highway is close enough**, **Existing highway needs moving**, **A way is missing**,
or **Other false detection**. Label findings one at a time, or select several
and apply the same verdict. You can also select an OSM way and tick the optional
box to link its ID. Labelling works without changing the map. Labels accumulate
across selection changes and repeated saves. **Ignore** and **Done** are progress
marks, not assessments.

To reconstruct a partial review, use the saved label events and explicit mapper
feedback, including their scan and original portion references. The last label
does not establish that earlier findings were assessed. Unlabelled findings
remain unknown; JOSM does not restore the review session after restart.

Click **Save review ZIP…** before closing JOSM. The export
runs on a separate worker. It records the scan's last observed phase, progress,
worker stack, available exception frames and local tile activity. **End recording**
removes the temporary capture. You can save again to a new filename before ending.
Each recording accepts 32 scan attempts. If the panel reports that limit,
save the ZIP and start a fresh recording.

The ZIP contains both OSM snapshots, observed edits, optional labels, the
scan-time imagery available to the recorder, and cached imagery near examples.
Its manifests identify missing tiles, unverified OSM coverage and any capture
limits. The plugin cannot reconstruct earlier JOSM network traffic. Recording
and saving make no imagery requests. Share the file privately because it contains real
map locations, edits and imagery.

### Save an alignment failure

1. While the preview or failure message is still open, choose **More tools
   → Diagnostics → Export Last Alignment Diagnostics** (`Ctrl+Alt+Shift+D`).
   For a failed refinement, keep the affected candidate selected. Export
   before another attempt replaces it.
2. Use **Copy file path** or **Copy folder path** to locate the ZIP.
   Alignment and calibration exports go in `wayheatmaptracer` under Java’s
   temporary directory. Review recordings use the destination you choose.
3. If more detail is needed, enable **Verbose logging** in Heatmap Layer
   Settings. For Legacy you can also turn on **Debug overlay**. Reproduce
   the same steps and export again.

A failed attempt may produce a smaller file with only the information
available up to the failure. [What the diagnostic files contain](DEVELOPMENT.md#alignment-diagnostics).
