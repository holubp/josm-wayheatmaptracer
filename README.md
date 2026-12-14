# WayHeatmapTracer

![A way following a heatmap trace](src/main/resources/images/wayheatmaptracer.svg)

Use this JOSM plugin to [align a mapped path with a heatmap](#how-it-works)
or [look for missing paths](#missing-highway-review). You decide what to
change. The plugin never uploads edits.

**0.23.2** is the first release intended for general distribution.
[Eight illustrated examples](USER-GUIDE.md) · [Settings](SETTINGS.md) · [Troubleshooting](TROUBLESHOOTING.md) · [Keyboard shortcuts](USER-GUIDE.md#keyboard-shortcuts)

## Install or update

Use **JOSM 19555 or newer** with **Java 17 or newer**.

1. Open **Preferences → Plugins** in JOSM and click **Download list**.
2. Search for `wayheatmaptracer`. Tick the plugin to install it, or use
   **Update plugins** if you have an earlier version.
3. Confirm the changes, restart JOSM and check the version in **Plugins**.

If WayHeatmapTracer is absent from the list, close JOSM and put
[wayheatmaptracer.jar](https://github.com/holubp/josm-wayheatmaptracer/releases/download/v0.23.4/wayheatmaptracer.jar)
in the `plugins` folder of your [JOSM user data directory](https://josm.openstreetmap.de/wiki/Help/Preferences#JOSMpreferencedatacachedirectories).
Keep the file name unchanged. Start JOSM, enable the plugin in **Preferences → Plugins**
and restart if prompted. See the [0.23.4 release notes](release-notes/0.23.4.md).

## Try it

**Try the sample.** With no layers open, choose
**More tools → Open missing-highway sample**. Click **Scan for missing paths**
and select a finding. Close the generated layer to leave the sample.

**Use your own map.** Download the area in JOSM. With a visible heatmap
you can [align a way](#how-it-works) now. Scanning requires the managed layer.

## 1. Configure Heatmap Access

Open **More tools → Heatmap Layer Settings** (`Ctrl+Shift+U`).
Use your own Strava session for OpenStreetMap editing. **JOSM saves cookies
in plain text.** [Check storage and removal](#credential-storage-and-removal) first.

![Paste cookie header above the four empty fields in Heatmap Layer Settings.](docs/guide/access.png)

1. Use the **JOSM Strava Heatmap** browser extension to copy **Cookie Header**.
   In JOSM, click **Paste cookie header...**, press `Ctrl+V`, then `Enter` to
   fill the four fields. [See the illustrated steps](SETTINGS.md#paste-from-the-josm-strava-heatmap-extension)
   or [copy the four values individually](SETTINGS.md#copy-the-four-values).
2. Check that all four fields are filled. Start with **all** activities,
   **hot** and **Color mapping**. Press **OK** to save.
3. On first use, read the [OSM editing purpose](docs/strava-imagery-use.md).
   **Continue** activates the layer. **Cancel** stops activation but leaves
   the values you just saved. A successful access check is silent.

### Credential storage and removal

JOSM stores the four values **in plain text** in your local preferences.
They are visible when you reopen settings. The plugin sends them in an
HTTPS cookie header for managed tile requests. Use a private computer
profile, protect preference backups and clear any clipboard history.
Never put cookies, preference files or screenshots of these fields in a
bug report.

To stop using managed imagery, clear all four fields, click **OK** and
remove **WayHeatmapTracer Heatmap** from the Layers panel. Changing the
cache generation does not clear credentials. Clearing the fields does not
revoke your browser session or erase backups, cached tiles or exported ZIPs.

## How it works

Start with a familiar forest path. New installations use **Legacy**
and **Move Existing Nodes**.

1. Select the way. For a section, also select the two nodes bounding it.
2. Choose **More tools → Align Way to Heatmap** (`Ctrl+Shift+Y`).
3. Compare the solid blue proposal with the dashed orange original. Pan,
   zoom or hide a layer to check bends and junctions. If you see several
   proposals, select each one to compare it on the map.
4. Choose **Apply** to make one undoable JOSM edit, or **Cancel** to
   leave the way alone.

![Diagram of a proposed blue path following the heatmap around a bend. The original orange path cuts across it.](docs/guide/preview.svg)

Heat shows where people travelled. Check the route and access against
other evidence, especially where a path forks or crosses private land.

## Stepwise review

You can apply the first proposal directly. To improve it, select a line
in the preview and try one change.

| What you see | What to try |
| --- | --- |
| The line jumps between two paths | [Refine using A](USER-GUIDE.md#4-two-parallel-traces) |
| The line misses the centre of a clear bend | [Refine using B](USER-GUIDE.md#5-a-clear-bend) |
| The line wiggles along a smooth path | [Smoothen](USER-GUIDE.md#6-a-wobbly-switchback) |
| Too few nodes to follow the bends | [Run in Precise Shape](USER-GUIDE.md#2-a-rough-sketch) |

Use **Undo** and **Redo** in the preview to compare results before applying.

## Missing Highway Review

1. In Web Mercator, activate the editable OSM layer, show one managed
   heatmap and open **More tools → Missing Highway Review**.
2. Click **Scan this view**. The plugin checks OSM coverage as needed
   and scans the displayed heatmap. A [partial scan](TROUBLESHOOTING.md#the-scan-is-partial)
   leaves some areas unchecked.
3. Select a row to inspect it. **Keep zoom** centres the finding at your
   current scale. **Next** moves through the list.

![Review panel with Scan this view, Keep zoom and three sample findings.](docs/guide/review.png)

**Missing way** suggests a separate path. **Suspicious deviations**
suggest a misplaced way. [Compare the two cases](USER-GUIDE.md#7-a-possible-missing-path).
Make any edits yourself in JOSM. **Ignore**, **Done** and **To review**
mark your progress for this session.

## More help

[Choose settings](SETTINGS.md) · [Keyboard shortcuts](USER-GUIDE.md#keyboard-shortcuts) · [Report a problem privately](TROUBLESHOOTING.md#report-a-problem)

[How the algorithms work](METHODS.md) · [Build, test and analyse diagnostics](DEVELOPMENT.md)

## Licence

Copyright © 2026 Petr Holub. WayHeatmapTracer is free software under the
[GNU General Public License, version 2](LICENSE) or, at your option, any later
version (`GPL-2.0-or-later`). It comes without warranty. This licence covers
the plugin. Third-party imagery and OpenStreetMap data have their own terms.
