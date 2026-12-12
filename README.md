# WayHeatmapTracer

`WayHeatmapTracer` is a JOSM plugin for tracing or realigning selected OSM paths, tracks, and roads against heatmap imagery when the visible activity pattern is clearer than the existing mapped geometry.

Use [Missing Highway Review](#missing-highway-review) to find trails that may be missing from OpenStreetMap or mapped in the wrong place. The scanner checks the displayed heatmap against your open OSM layer and leaves all edits to you.

See [How WayHeatmapTracer follows a heatmap](METHODS.md) for an illustrated comparison of Legacy, Corridor A, Probabilistic B and Smoothen.

The plugin is meant for mappers who already inspect imagery manually, but want help turning a clear heatmap corridor into editable OSM geometry. With managed Strava access configured, it samples fixed-resolution source tiles. Without managed access, it asks JOSM to render the heatmap layer over the selected segment at the required working resolution. **Legacy v0.2-compatible** tracing is the default starting algorithm; a saved Corridor-aware A or Probabilistic B choice is preserved. The modeless review offers explicit refinement and smoothing; nothing is applied until the mapper confirms.

Geometry cleanup is a separate, opt-in stage for future slide candidates. It is configured independently from heatmap sampling and never changes existing OSM geometry merely because its settings dialog was opened or accepted.

## Why This Exists

Heatmaps are useful in places where normal imagery is ambiguous, outdated, obscured by vegetation, or unavailable. They can reveal:

- the real worn line of a footpath through woods or fields
- the commonly used side of a broad track or service road
- the center of a trail that has drifted away from older GPS traces
- missing paths visible from repeated activity but not from aerial imagery
- places where two paths merge, split, or run close together

Doing this entirely by hand in JOSM is slow: the mapper repeatedly compares the way, the heatmap band, junction constraints, and downloaded-area safety. `WayHeatmapTracer` exists to make that workflow faster while keeping the mapper in control. It does not upload data, does not decide tagging, and does not remove the need to check the result against local knowledge, imagery, GPS traces, and OSM mapping rules.

## When To Use It

Use this plugin when:

- an existing way is close to a clear heatmap corridor and needs geometric alignment
- a path or track is visible in heatmap data but hard to draw accurately by hand
- a long way should be aligned one junction-bounded segment at a time
- a high-traffic road or path has a broad heatmap band and the likely center needs to be inferred
- you want to compare multiple plausible heatmap ridges before applying a move

Prefer ordinary manual editing when:

- the heatmap is weak, sparse, or clearly offset from other trusted sources
- the heatmap may represent private, temporary, forbidden, or non-mappable activity
- the edit would change complex junction topology that you cannot verify
- the surrounding area is not downloaded, unless you intentionally enable the local/no-download drawing option for scratch work

## How It Works

The normal workflow is:

1. Configure the plugin-managed heatmap source once in `More tools -> Heatmap Layer Settings`.
2. Select one OSM way, or select one way plus two nodes to limit the operation to a segment.
3. For long ways, optionally run `More tools -> Select Longest Junctionless Segment` (`Ctrl+Shift+J`). This only changes the selection. Select only the way for its globally longest non-branching section. You can also select one node alone when exactly one live way contains it, or select the way plus one node to target the section containing that node.
4. Run `More tools -> Align Way to Heatmap` or press `Ctrl+Shift+Y`.
5. Inspect the modeless preview, switch ridge candidates if needed, pan/zoom the map, and toggle layers on/off while the preview stays visible. Candidates are labeled `Applicable`, `Review required`, or `Blocked`. A meaningful-signal candidate with incomplete longitudinal evidence can be explicitly confirmed after you review its exact final preview; ordinary 7-10 m half-width searches remain supported, and wider retry is explicit and run-scoped. The confirmation is session-local, is cleared when the candidate changes, and is rejected if the source changes before Apply.
6. Apply the result only if the proposed geometry is justified by the heatmap and other evidence.

Select only the way to align a closed ring such as a roundabout. The closing node stays fixed, even with junction adjustment enabled. To align part of a ring, choose two nodes that each occur once in the way. This selects the arc between those nodes in stored way order.

For longer ways, `Select Longest Junctionless Segment` uses endpoints and shared-way nodes to divide the way into maximal candidate ranges, then removes branching or uncertain junction nodes from each candidate's ends. It chooses the longest remaining range with at least two occurrences. A junction can remain an endpoint only when exactly two complete, non-degenerate ways in the active data layer meet there at their respective endpoints. With one node selected alone, the containing way is inferred only when exactly one live way in the active data layer refers to that node and the way has complete geometry. If the node belongs to multiple live ways, select the intended way too. With a way and one node selected, the selector considers the original adjacent ranges containing the hint, trims their junction endpoints, and chooses the longer eligible result. An unsafe junction hint is excluded from the returned range; a safe end-to-end continuation can remain an endpoint. The hint is replaced by the chosen range's two safe endpoints, ready for immediate alignment. Repeated-node ambiguity is rejected and may require splitting the way or choosing a simpler section.

WayHeatmapTracer 0.23.1 requires JOSM revision 19555 or newer.
[Download wayheatmaptracer.jar](https://github.com/holubp/josm-wayheatmaptracer/releases/download/v0.23.1/wayheatmaptracer.jar)
and install it in your JOSM profile's plugin directory. Restart JOSM and
confirm that the Plugins dialog reports `0.23.1`. See the
[release notes](release-notes/0.23.1.md) for changes and known limitations.

## Current Capabilities

- Create or refresh a plugin-managed heatmap TMS layer from user-supplied access values. Confirmed HTTP 404 tiles in spatially empty Strava areas are painted transparently instead of showing JOSM's `No tiles at this zoom level` error; authentication, rate-limit, transport, and invalid-image failures remain visible.
- Choose Strava activity and color for the managed heatmap layer (`all`, `ride`, `run`, `water`, `winter` and `hot`, `blue`, `bluered`, `purple`, `gray`)
- Align from managed fixed-resolution Strava source tiles, or from the JOSM-rendered heatmap imagery layer using the `0.2.0` rendered-layer sampler and ridge tracker when managed access is unavailable
- Optionally run the same visible-layer detector with multiple color classifiers (`hot`, `blue`, `bluered`, `purple`, `gray`, internal `dual`, and experimental combined-intensity detectors) and show the resulting candidates in the preview
- Optionally bypass palette color mapping and sample scalar rendered-pixel intensity directly from luminance, max RGB channel, or alpha for non-Strava or diagnostic scalar imagery
- Use cross-section gradient evidence, intensity/prominence, raw/B3/B5 peak-center agreement, and source-pixel roughness when ranking ridge candidates and confirming longitudinal stability
- Resolve ridge geometry through reliable anchor profiles and constrained intervals, reducing short weak side excursions near crossings
- Treat source-tile resolution as a real evidence limit: sub-source-pixel alternating wiggles are penalized, while sustained bends remain available as candidate geometry
- Choose Legacy, Corridor-aware A or Probabilistic B as the starting algorithm, then optionally refine or smooth the selected result; these optional operations never run automatically.
- In corridor-aware mode, combine complementary intermittent recording strands into an additional `sparse corridor` candidate when their longitudinal union is coherent. Direct child evidence and bounded interpolation remain distinct, every elementary child stays selectable, and persistent deep-valley parallel roads remain separate.
- In corridor-aware mode, map RGB to scalar intensity first, interpolate corridor edges and intensity evidence between source samples, then build local L0/L1/L2 Gaussian levels from the imagery already acquired for the slide. Source pixels define evidence uncertainty, not a grid to which the result must snap.
- In corridor-aware mode, associate the same longitudinal strand through short gaps, fit confidence-weighted 5 m and 12 m robust corridor references, and add a 32 m reference only for weak signal without sustained motion. One exact second-order centerline optimization follows that evidence; temporary side traces cannot authorize a lateral switch, while sustained weak turns and switchbacks retain the local reference.
- In corridor-aware mode, constrain fixed anchors before geometry is built, derive endpoint approach direction from the selected branch rather than the connected road, and keep movable endpoints/junctions within both a source-position prior and a hard 10 metre/configured-search limit. Missing reliable branch-approach evidence lowers candidate ranking and remains visible in diagnostics, but does not alone disable Apply; independently detected foldbacks, terminal kinks, or genuine pre-junction crossings still do.
- Show the slide-time rendered tile zoom used by JOSM in the preview dialog when the heatmap layer exposes one
- Optionally allow alignment in local/no-download layers, bypassing downloaded-area checks for heatmap-only drawing
- Optionally allow junction and endpoint nodes to move with the traced heatmap geometry
- Resolve the heatmap source as a managed source-tile configuration or as a visible imagery layer by managed layer, exact selected layer title, or regex
- Align one selected way, or one way plus two selected nodes on that way
- Offer two alignment modes:
  `Move Existing Nodes` keeps the node count and only moves non-fixed interior nodes
  `Precise Shape` rebuilds the selected segment from the traced heatmap centerline, reusing existing nodes where possible and adding or removing interior nodes as needed
- Apply operations use JOSM undo/redo commands. Undoing a precise-shape slide restores its original topology, coordinates, and primitive modified flags, so a layer that was clean before the slide becomes clean again.
- Keep fixed segment endpoints and shared interior nodes anchored while previewing/applying the result
- Treat shared interior nodes as fixed anchors to avoid distorting branching topology
- In the modern alignment path, a crossing, touch or overlap with independently captured, unchanged contextual geometry requires review instead of being blocked solely by that contact. Inspect the exact preview before confirming; for waterways, verify whether a bridge, culvert, tunnel or ford is needed. No tags or connections are inferred, other geometry remains unchanged, and shared nodes stay protected by default. Self-intersections, unsafe geometry, missing authority and stale sources remain blocked.
- Select the globally longest endpoint/junction-bounded segment, or select a node on an unambiguous way, or a way plus a node, to target the containing segment
- Configure optional future-slide geometry cleanup, which can reduce heatmap-traced points and, in its combined mode, apply constrained smoothing before reduction while preserving fixed anchors
- Refuse to edit when the selected segment or proposed aligned geometry would extend outside the downloaded JOSM area
- Refuse to apply a preview if the selected way or source node coordinates changed while the modeless preview was open
- Refuse unsafe repeated-node selections where a selected node also occurs elsewhere in the way
- Keep no-signal, too-weak, and structurally unsafe detector outcomes visible for diagnosis. No-signal candidates, structural/topology/assignment failures, stale-source failures, and downloaded-area failures are blocked and cannot be confirmed or applied. Meaningful-signal candidates with incomplete longitudinal evidence are review-required: their exact final preview can be inspected and explicitly confirmed before Apply. A core clipped by the search boundary is signal-existence evidence, never a measured center; only a bounded short gap between compatible observations may be bridged. Wider retry remains explicit and run-scoped.
- Detect multiple nearby ridge candidates and allow the user to pick one
- Show a modeless preview overlay before applying, including a legend, labeled alternative ridge candidates, and a ridge selector that updates the preview before confirmation
- Export a redacted last-slide debug bundle for remote debugging, including exact settings, sampled color schemes, logs, original/preview geometry, scoring details, sparse-bundle/direct/interpolated CSV evidence, and heatmap tile images
- Package logs on the JOSM machine with a small bash helper

## Current Limits

- Survey mode is not implemented yet.
- Access values are kept out of docs and diagnostics, but the current plugin stores them in JOSM preferences rather than OS-backed secure storage.
- Heatmap interpretation is strongest for `hot`, `bluered`, and `purple`. `gray` and `blue` are supported but may still need additional tuning in difficult cases. `gray` is treated as a dual-color scheme because high-activity traces can become pink/magenta rather than merely brighter gray; `purple` uses the real purple/lavender palette path rather than strict old magenta-only hue matching.
- Strava's current public access appears to expose signed rendered PNG tiles, not the old raw numeric heat-density tile feed used by Strava Slide. Direct intensity modes therefore operate on rendered pixel channels and are intended for scalar imagery, diagnostics, and future compatible sources.
- New installations default to Legacy; saved Legacy/A/B starts remain selected. Sparse-corridor parents remain hypotheses, not declarations that several traces are one OSM way.
- Parallel-way awareness is opt-in and applies only to the corridor-aware tracker. It uses downloaded nearby `highway=*` ways as read-only ranking context; it never edits those ways and cannot prove lane or carriageway semantics on its own.
- With complete managed Strava access values, `Stable fixed scale` and `Raw high-resolution` align from fetched source tiles rather than the current screen capture. This makes sliding independent of the current JOSM zoom and allows the selected way to extend outside the current viewport.
- Without managed Strava access values, alignment falls back to the legacy visible rendered-layer path. In that fallback mode, the plugin temporarily renders the selected segment plus the search corridor through a normal-resolution virtual JOSM viewport. If one viewport would be too large, it pans that virtual viewport over the extent and stitches the rendered chunks for sampling, then restores the user's previous viewport.
- Fixed source-tile inference uses the configured inference zoom, validation zoom, search half-width meters, and sample step meters. The fixed-scale sampling reference remains source tile z15, 6.0x reference raster, 0.389 m/px reference view, and about 1.56 m sampling step. New or missing search-width preferences default to a 25 m half-width, allowing realistic lateral displacement beyond the earlier 7.01 m search. Explicitly saved widths are preserved.

## Corridor A Tracing Policy

New Corridor A Precise Shape captures use `corridor-a-r7-owned-measured-core-cost-v1`.
The prepared correspondence solve retains priority and its existing behavior. Otherwise,
the exact optimizer uses directly measured heatmap centers as position targets, with a
smaller competing pull from the smoothed corridor reference. It retains the original
lateral choices and bounded gap rules. This addresses unsupported zigzags while preserving
supported bends; weak or ambiguous imagery can still require review.

Predicted points and clipped cores do not acquire measured-position authority. Sparse
parent corridors remain alternatives alongside their individual strands, and their broad
envelopes do not prove that a bright trace runs through the middle. Final image support,
protected anchors, topology and immutable Apply assignments remain independently checked.
MOVE and other engines retain their behavior. Older R3–R6 replay inputs retain their
explicit policies, including the historical R5 shoulder restriction. Diagnostics distinguish
the requested policy from the policy actually executed; unavailable observations stay
unavailable. Public synthetic tests provide implementation evidence, with real-case and
release qualification performed separately.

## Offline Confidence Calibration

The v0.22 offline calibration helper fits a fixed regularized logistic model only from independently human-labeled geographic groups, then evaluates its frozen coefficients on a disjoint deterministic holdout. Its model hash binds the parameter, domain, feature encoding, solver, and fixed reliability-gate settings. Public status distinguishes fitted/evaluated from validated: every populated predeclared probability bin needs sufficient independent-site support and a conservative group-level reliability bound within the fixed limit, otherwise empirical confidence remains unavailable. Actual outcome losses and predictions are averaged within a site to total site weight one; public JSON exposes no site identifiers. A numerical 1% severe-error certificate separately counts only eligible sites (an eligible site with any qualifying wrong outcome is an error); an empty eligible cohort is unavailable and even a certificate never grants Apply permission or bypasses deterministic geometry policy.

## Build

Requirements:

- Java 17+
- Gradle wrapper included (`sh gradlew`)
- Python 3.11+ available as `python3` for the debug export/analyzer integration test

Build:

```bash
sh gradlew clean build
```

### GitHub Actions CI

GitHub Actions runs the public validation profile on Java 17 and Python 3.11,
then runs the synthetic GUI smoke task under Xvfb after public validation
passes. CI makes no AI service calls. Its retained artifacts are limited to
public JUnit XML and HTML reports, the public runner's `summary.json` and
`status.json`, the smoke task's compact summary, and the verified plugin jar
after a public PASS. Private OSM data, heatmap tiles, captures, benchmark
inputs, and raw execution logs stay outside CI artifacts. Controlled timing and
private benchmark runs remain local workflows; shared CI results are not used
as release timing evidence.

The private benchmark retains strict RC6 equality by default. Its explicitly
approved RC10 mode allows the reviewed fitting and junction-protection changes
while retaining source, repeatability, native-plan, cancellation and 2× speed
checks. See [the benchmark host guide](scripts/v022-benchmark-host.md) for the
manifest choice and recorded differences.

### Plugin jar

The plugin jar is produced at:

```text
build/libs/wayheatmaptracer.jar
```

For unattended local validation, use Python 3.10+ and install the test
dependencies in the environment that runs the checks. The scripts use
`pytest`; the workflow-structure test also uses PyYAML. They do not depend on
`pytest-subtests`:

```bash
python3 -m pip install "pytest==9.1.1" "PyYAML==6.0.2"
```

Then run the public validation profile and keep the JSON status, stage logs,
JUnit reports, and a verified plugin jar outside `build/`:

```bash
python3 scripts/run-validation.py --profile public --output /tmp/josm-validation
```

Use `--background` to launch a plain local process, then inspect its durable
state with `--status --output /tmp/josm-validation`. `--resume` reuses only
successful stages whose source, inputs, and environment identity still match.
The identity includes the installed pytest version. Java build, report, and JAR
evidence use the same advisory build lock as the private benchmark; do not
delete that lock file while validation is running.
The private `rc` profile also requires explicit benchmark and strict replay
manifest paths plus an explicit private fixture manifest; its inputs and reports
stay local and are never part of CI. A public result records
`private_fixture_scope: not-executed`; it does not claim private fixture, RC, or
release validation.

```bash
python3 scripts/run-validation.py --profile rc \
  --benchmark-manifest /path/to/private-benchmark.json \
  --replay-manifest /path/to/private-replay.json \
  --fixture-manifest /path/to/private-fixtures.json \
  --output /tmp/josm-private-validation
```

The fixture manifest is an external JSON file with this exact schema and three
archive keys. Each SHA-256 is checked against the archive bytes before Gradle
starts and bound into resume identity; archives may remain in the local checkout
or be stored elsewhere. Do not add these files or reports to CI artifacts.

```json
{
  "schemaVersion": 1,
  "fixtures": {
    "fixtureRegression": {"path": "/private/wayheatmaptracer-testing.zip", "sha256": "<64 hex digits>"},
    "heatmapArchive": {"path": "/private/extracted-tiles.zip", "sha256": "<64 hex digits>"},
    "sparseCorridorDebug": {"path": "/private/last-slide-debug.zip", "sha256": "<64 hex digits>"}
  }
}
```

An explicit Gradle `-PvalidationProfile=public` excludes only the five tagged
private archive cases. `-PvalidationProfile=rc` runs the full suite and requires
all three archive paths. Calling `./gradlew test` without a profile preserves
the historical full-suite behavior, including the sparse replay's optional
assumption when no explicit archive property is supplied.

## Optimum JOSM Workflow

### 1. Configure Heatmap Access

1. Install and use the JOSM Strava Heatmap workflow in Firefox so the Strava heatmap is available there.
2. Copy the cookie header from the Firefox/JOSM heatmap helper. The copied text should contain the cookie names `CloudFront-Key-Pair-Id`, `CloudFront-Policy`, `CloudFront-Signature`, and `_strava_idcf`.
3. In JOSM, open `More tools -> Heatmap Layer Settings` or press `Ctrl+Shift+U`.
4. Click `Paste cookie header...`. The text field receives focus automatically; press `Ctrl+V` to paste the copied header, then `Enter` (or `OK`) to parse it. `Escape` cancels without changing the fields.
5. Check that the four cookie fields were split into the visible fields in the settings dialog.
6. Choose the Strava activity (`all`, `ride`, `run`, `water`, or `winter`) and the visible Strava color (`hot`, `blue`, `bluered`, `purple`, or `gray`).
7. With `Color mapping`, enable `Run alternative detector mappings on current source` for Legacy on either source or for A and B on managed tiles. On managed tiles, enable `Aggregate all managed color schemes into one intensity map` to fuse all base colors into an `all-colors-combined` candidate. Leave both options off for visible-layer A and B.
8. Leave `Intensity source` at `Color mapping` for normal Strava heatmap work. Visible-layer A and B require it. On supported routes, use `Direct luminance`, `Direct max channel`, or `Direct alpha` for imagery where pixel brightness or opacity already gives the intended intensity.
9. For managed tiles, start with inference zoom `15`, validation zoom `13`, search half-width `25`, and sample step `1.56`. For Legacy, select `Stable fixed scale`. The half-width is the search distance on each side of the original way. Existing installations retain their saved width. Set `Search half-width (m)` to `25` to use the wider search.
10. Press `OK`. If access values are complete, the plugin refreshes the managed heatmap layer and asynchronously performs a fresh-network check on a deterministic stencil of up to five selected-color z15 tiles in the visible area. A validated response proves fresh network access; cache-only diagnostics prove only that a validated tile is cached. Successful checks do not open any UI message and are recorded only in verbose diagnostics, while authentication, rate-limit, network, unusable-image, and inconclusive no-tile outcomes remain warning dialogs. If every probe coordinate has no tile, the message is spatially inconclusive and does not claim the source is unavailable everywhere. Layer recreation itself is not proof of access.

Do not paste cookie examples into files, issues, commits, or screenshots. The debug export redacts credentials, but manually copied cookies are still secrets.

### 2. Recommended Settings

- `Alignment mode`: use `Move Existing Nodes` for normal OSM ways whose node count should remain stable. Use `Precise Shape` when drawing from a rough sketch or when the existing geometry is too coarse.
- `Starting algorithm` offers Legacy, Corridor-aware A and experimental Probabilistic B. Legacy uses managed tiles when access is configured and the visible layer otherwise. `Alignment source` selects the source for A and B. Automatic prefers managed tiles when access is configured. Refinement keeps the original capture and sampling. Refine and Smoothen use the displayed stage’s edit mode. In Move Existing Nodes, each A/B menu can run one refinement in Precise Shape.
- `Inference mode` applies to Legacy on managed tiles. `Stable fixed scale` uses calibrated fixed-scale sampling and avoids broad z15 heat dilation. `Raw high-resolution` uses the source tiles directly. All three algorithms use the configured inference and validation zooms and metre-based sample step on managed tiles.
- On managed tiles, rough 2-5 node sketches use the same configured `Search half-width (m)`. The 25 m default accommodates displaced paths. A narrower width can help when nearby parallel traces make the intended branch ambiguous.
- When a preview offers `Retry with wider search...`, the button re-runs the complete unchanged selection once at the larger physical half-width you enter, capped at 14 m. The retry is run-scoped and captures fresh profiles.
- With a visible layer, Legacy uses the pixel half-width and step. A and B use the pixel step and the larger of the pixel half-width converted to ground metres and the configured metric search half-width. On managed tiles, all three algorithms use the metric search half-width and sample step.
- `Geometry cleanup...`: opens the dedicated cleanup dialog, also available as `More tools -> Geometry Cleanup Settings...`. Cleanup is disabled by default and applies to future Corridor-aware A candidates in Precise Shape mode.
- `Geometry cleanup`: choose one effective operation: `Off`, `Reduce points only`, `Conservative`, `Balanced`, `Strong`, or `Custom`. Selecting a named cleanup choice enables constrained cleanup for future slides; upgrading an old disabled configuration remains `Off`. Every constrained choice evaluates the same fixed 6/10/20 m evidence bank, then applies its own monotonic ripple strength, Laplacian strength/pass count, reduction deviation, and fit-retention limits. `Reduce points only` never moves retained coordinates.
- An enabled choice may add one cleaned sibling while retaining the raw candidate. The preview opens on a valid changed cleaned sibling of the highest-ranked applicable base candidate and prominently reports whether cleanup was unchanged, partial, fully applied, skipped, or rejected. A nonadjacent protected anchor freezes only its smallest safely bounded neighborhood; independent intervals may still be cleaned, and the preview reports both changed intervals and unchanged protected neighborhoods. Unsupported, interpolated, off-raster, no-signal, and scale-conflicted points remain exact local boundaries; they do not automatically disable cleanup on independent valid intervals.
- `Intensity source`: `Color mapping` is the default for Strava heatmaps. Direct modes use pixel luminance, max channel, or alpha and run a single detector. Legacy supports direct modes on either source, and A and B support them on managed tiles. Visible-layer A and B require Color mapping with both detector expansion options off.
- `Run alternative detector mappings on current source` requires `Color mapping`. On managed tiles, Legacy, A and B apply the variants to the selected managed color. On a visible layer, only Legacy applies the variants to the single rendered heatmap. Corridor-response alternatives include `hot-corridor`, `blue-corridor`, `bluered-corridor`, `purple-corridor`, `gray-corridor`, and the internal `dual-corridor`. These apply the same shoulder-preserving response after native palette-to-intensity conversion and then run the selected shared tracker. Additional calibration variants include `bluered-cool`, `gray-magenta`, `gray-strict`, and `purple-strict`. Experimental `bluered-combined`, `gray-combined`, and `multi-combined` modes first fuse named color-to-intensity mappings into one intensity field, then run the same ridge tracker on that fused field.
- Candidate ordering evaluates the selected palette first, a proven complete managed `all-colors-combined` source second, and selected-raster alternative mappings after those source tiers. Every requested mapping remains listed with its outcome, including source or resource unavailability.
- `Aggregate all managed color schemes into one intensity map` requires managed source tiles and `Color mapping`. It downloads and locally caches the base `hot`, `blue`, `bluered`, `purple`, and `gray` source tiles for the selected segment, converts each through its native semantic intensity mapping, fuses those intensities with the calibrated p=1.25 weighted power mean, and runs ridge tracking on that fused field. The aggregate candidate requires all five base source colors at every required zoom in the same sampling frame. If a required color is unavailable, the selected-palette candidate remains available and the aggregate failure is recorded.
- `Show aggregate intensity layer`: adds a non-editable `WayHeatmapTracer aggregate intensity` layer after the settings dialog is accepted, even if the aggregate detector candidate itself is disabled. The layer sits immediately above the managed Strava layer, fetches the managed base colors for the visible map area, and visualizes the scalar aggregate field as white on transparent at 80% opacity. A tile is displayed only when all five source colors are usable; incomplete, authentication-blocked, and rate-limited states remain explicitly unavailable rather than rendering a misleading subset. Aggregation uses weighted native semantic intensities with a conservative power-mean emphasis on high-intensity evidence. This visualization is diagnostic only: enabling it does not add palettes to an alignment run or change candidates.
- `Enable preview candidate rating mode`: default off. The Legacy preview adds `++`, `+`, `0`, `-`, `--` ratings and negative tags for `off-the-line`, `jumping`, `unnecessary kinks`, and `bad junction shapes`.
- `Use nearby parallel ways as alignment context` is a saved compatibility option. The ordinary A and B action rejects it on both sources and Legacy ignores it. The saved wider-discovery option does not run a wider search in ordinary alignment.
- `Allow aligning without downloaded OSM area`: default off. Enable only for intentional local heatmap-only drawing when no OSM server area is downloaded.
- `Adjust junction and endpoint nodes` is a Legacy option and defaults to off. A and B use their own junction policy. Incident-way reconstruction requires the Reattach policy and an eligible junction.
- `Verbose logging` applies to all three algorithms. `Debug overlay` is available in the Legacy preview.
- `Bypass managed tile cache...`: use after expired cookies or failed authentication may have caused placeholder or low-quality tiles to be cached. It changes the managed layer URL and starts a new plugin source-tile cache generation, so both JOSM's visible managed layer and the fixed-resolution sampler fetch fresh tiles after you press `OK`.

Requested default shortcuts (JOSM may reassign conflicts or use your saved assignment; check Preferences → Keyboard Shortcuts for the actual binding):

- `Ctrl+Shift+Y`: align using the mode saved in settings.
- `Alt+Ctrl+Shift+S`: align once in `Precise Shape` mode without changing saved settings.
- `Alt+Ctrl+Shift+M`: align once in `Move Existing Nodes` mode without changing saved settings.

### 3. Align Existing Ways

1. Download the OSM area around the way unless you intentionally enabled the no-download option.
2. Select exactly one way. To align only part of it, select the way and the two endpoint nodes of the segment.
3. For long ways, run `More tools -> Select Longest Junctionless Segment` with only the way selected for its globally longest eligible range after branching junction nodes are trimmed. To work near a particular location, select one node alone if exactly one live way contains it, or select the way plus one node to disambiguate a shared node. The helper replaces the hint with the chosen range's two safe endpoints. At a junction, it chooses the longer eligible adjacent result.
4. The selected segment does not need to be fully visible on screen. With managed Strava access the plugin samples source tiles; without managed access it temporarily renders the selected extent through one or more normal-resolution JOSM viewport captures and then restores the previous viewport.
5. Run `More tools -> Align Way to Heatmap` or press `Ctrl+Shift+Y`.
6. In the preview, inspect the solid blue proposed result, orange dashed original segment, and dashed labeled alternative ridges.
7. Use the ridge selector if another candidate better matches the heatmap and ground evidence.
8. When preview candidate rating mode is enabled in settings, rate candidates with `++`, `+`, `0`, `-`, or `--` and tag negative features. Ratings are exported with the last-slide debug bundle for detector calibration.
9. While the preview is open, pan/zoom the map and toggle layer visibility in the layer list as needed. The preview dialog is modeless, and candidate switching/rating uses the geometry captured at slide time rather than reprojecting through the later viewport.
10. Avoid editing the selected way while the preview is open. If the way nodes or source coordinates change, the plugin refuses to switch/apply the stale preview and asks you to run the slide again.
11. If geometry cleanup is enabled, compare the raw candidate with its separately labeled cleaned candidate. A changed valid cleaned sibling opens initially, while the raw sibling remains selectable. The detail line reports the selected candidate's actual cleanup outcome and point/operation counts. A cleaned candidate is applicable only when its retained heatmap evidence, protected anchors, assignments, and topology checks all pass.
12. Press `Apply` only when the proposed geometry is justified. Press `Cancel` to leave the OSM data unchanged.

The plugin also refuses repeated-node selections where a node in the selected segment appears more than once in the same way, because the same OSM node cannot safely represent two independent slide positions. Split the way or select a simpler segment before aligning.

For rough new paths, draw a simple way approximately along the heatmap trace, select it, set `Alignment mode` to `Precise Shape`, and run alignment. Rough sketches no longer force precise-shape mode automatically because the live sliding path is kept compatible with the visible-layer algorithm.

### Menus And Shortcuts

All actions are under JOSM `More tools`:

The shortcut keys below are requested defaults. JOSM may reassign a conflict or use a saved assignment; check Preferences → Keyboard Shortcuts for the actual binding.

- `Align Way to Heatmap`: `Ctrl+Shift+Y`
- `Alt+Ctrl+Shift+S`: align once in Precise Shape mode (shortcut only)
- `Alt+Ctrl+Shift+M`: align once in Move Existing Nodes mode (shortcut only)
- `Heatmap Layer Settings`: `Ctrl+Shift+U`
- `Geometry Cleanup Settings`: no default shortcut
- `Select Longest Junctionless Segment`: `Ctrl+Shift+J`
- `Diagnostics -> Export Last Alignment Diagnostics`: `Alt+Ctrl+Shift+D`
- `Diagnostics -> Export Heatmap Calibration Tiles`: `Alt+Ctrl+Shift+P`

### Missing Highway Review

When you first enable managed Strava imagery, **Continue** saves your
OSM-editing acknowledgement in your JOSM preferences. You can cancel and
return later. [How the plugin uses Strava imagery](docs/strava-imagery-use.md).

With an editable OSM layer and one visible managed heatmap, open
**More tools → Missing Highway Review** in Web Mercator. Click **Scan this
view** to review the current map viewport using the heatmap tiles already
displayed. The first scan automatically checks downloaded areas in this
view against the active OSM API. It then scans the verified parts without
another click. Repeat scans reuse current checks. **Verify OSM coverage**
lets you repeat the check on its own. Neither action changes your OSM data
or requests extra heatmap tiles.
Imagery gaps, unverified OSM and areas without enough comparison context
appear as separate coverage reasons. Wait for more imagery to load normally
and click Scan again to include it.

**Missing way** identifies a sustained ridge with no plausible mapped
highway, or a separate ridge where the nearby highway has its own support.
The map comparison uses ways tagged `highway=*`. A mapped Nordic ski piste
carrying only ski-route and piste tags can still appear as a missing highway.
Beside a strong trace centred on a mapped highway, a faint side band needs
a sustained dark gap to count as a separate path. **Explain map centre**
can identify a weak band that the scanner set aside.
**Suspicious deviations** identify a sustained displaced ridge that may
correspond to the mapped highway. Use **All types** above the list to show
just missing ways or suspicious deviations. The list also respects the review
status chosen in **Settings & details**.

Tick **In view only** to work through findings where you are looking. Pan or
zoom to update the list immediately. A finding stays in the list if a stretch
of the chosen type crosses the view, even when both ends are off-screen.
Click a row or use **Previous** and **Next** to highlight a finding at the
current scale. Ctrl-click to add or remove individual findings, or Shift-click
to select a range. **Fit selection** or Enter with the list focused brings
the whole selection into view. Untick **In view only** to browse the full
list again and automatically centre the map as you select findings.

Tick **Keep zoom** to centre each new selection at the current scale, including
when you use **Previous** or **Next**. **Fit selection** and Enter still zoom
to the whole selection. When both checkboxes are on, selecting a single item
centres it. Selecting a range keeps the view still so the filter stays put.

Select one finding and click **Debug info** beside **To review** to see what the
scan measured. **Copy** puts the report on the clipboard. It includes map
coordinates and may include OSM way IDs, so share it privately. A road
candidate is a segment the detector considered. It may have been too short,
too far away or too poorly aligned to explain the heatmap line.

Select one area to mark it. **Ignore**,
**Done**, and **To review** update geographic marks for the current session.
The review leaves OSM data and Undo/Redo history intact.

After a scan, you can hide the heatmap, edit the map, undo or redo edits,
and keep working through the same list. Highlights and **Debug info** refer
to the original scan. When **OSM data changed** appears, show the heatmap
and click **Scan this view** to check your edits. Changing the data layer,
heatmap source or scan settings requires a new scan.

**Record a case for debugging.** In **Settings & details**, click **Start recording**
before editing. Wait for **Recording**, then scan as many views as needed in the
same OSM layer. Each attempt keeps its own footprint, thresholds, coverage,
and results, including views with no findings. You can draw missing ways or
adjust existing ones in that layer. The ZIP compares the layer before and
after. Unmarked areas are unknown, and the examples need not be exhaustive.

If a **Missing way** finding follows an existing highway, select the finding
and open **Settings & details → Label selected finding…**. Choose **Existing
highway is close enough** or **Existing highway needs moving**. You can also
select the OSM way and tick the box to link its ID. Labelling works without
changing the map. **Ignore** and **Done** are progress marks for your own review.

Click **Save review ZIP…** before closing JOSM. If a scan appears stuck,
save it **while it is stuck**, before cancelling or restarting. The export
runs on a separate worker. It records the scan's last observed phase, progress,
worker stack, available exception frames and local tile activity. **End recording**
removes the temporary capture. You can save again to a new filename before ending.
Each recording accepts 32 scan attempts. If the panel reports that limit,
save the ZIP and start a fresh recording.

The ZIP contains both OSM snapshots, observed edits, optional labels, the
scan-time imagery available to the recorder, and cached imagery near examples.
Its manifests identify missing tiles, unverified OSM coverage and any capture
limits. The plugin cannot reconstruct earlier JOSM network traffic. Recording
and saving make no imagery requests. Share the file privately: it contains real
map locations, edits and imagery.

Open **Settings & details** for the scan thresholds, coverage, map-centre
inspector and status resets. **Back to findings** returns to the list.
Both scan thresholds show ground metres beside the value.
**Minimum trace length** defaults to
10 m of supported length along one linked trace outside a plausible mapped
highway. The scanner can bridge a small interruption, but the gap contributes
zero metres. The distance follows bends. On a loop, one continuous missing
stretch can count across the point where the scanner started. A crossing,
faint patch or break in coverage may still split the loop into several findings.
Separate traces are measured independently. **Highway tolerance**
defaults to 7 m sideways. A trace running 3 m alongside a mapped
track should count as mapped. A different trace that crosses the same track
can still qualify on either side.

**Trace sensitivity** controls which faint lines the scanner can recognise.
**Faint continuous traces** is the default. It follows dim bends and thin
diagonal steps when the same line continues on both sides. A short cluster
of dots can still be skipped. Choose **Standard** or increase the minimum
length to see fewer findings. Click **Scan this view** after changing these
settings. Upgrading keeps previously saved values.

On recognised Strava tiles, the scanner reads the order of the colours in
the original PNG. With the same imagery, coverage and settings, a trace
should give the same finding in Hot, Blue-red, Purple, Blue and Gray.
Blue-red hides the faintest band, so the scanner leaves that band out in
all five schemes. Faint uses the weakest shared band only where a line
continues on both sides. Very thin diagonal traces can still be missed
where pixels touch only at their corners. Other image formats and
unrecognised palettes still use the rendered colours. Scanning uses only
the selected layer. This change does not affect way alignment.

To compare two similar places, pan each one to the centre of the map and
click **Explain map centre**. The last scan reports the local coverage and,
where available, the nearest measured stretch within 5 m. It distinguishes a
mapped trace, a short stretch, and a qualifying finding. When the detector
could not link a line there, the image can still contain visible marks.
Use **Coverage overlay** to see how far an unassessed region extends.
If a scan reaches its result limit, review the completed areas first. Zoom in
and scan the skipped area separately.

Use **Alt+Shift+Right** and **Alt+Shift+Left** to navigate, **Alt+Shift+I**
to ignore a finding, and **Alt+Shift+E** to mark it done. The shortcuts
work with focus on the review panel or map. JOSM keeps existing assignments.
You can change the review shortcuts in JOSM's shortcut settings.

**Prepare imagery** is unavailable in the ordinary panel. With no layers
open, choose
**More tools → Open missing-highway sample** to try both finding types
without an account or editable data. Click **Scan for missing paths** in
the sample. Its decisions last for that visit. Close the generated layer
to leave.

## Debugging And Reporting Bad Slides

When a slide is wrong:

1. Open `More tools -> Heatmap Layer Settings`.
2. Enable `Verbose logging` and `Debug overlay`.
3. Re-run the slide and choose/apply/cancel the preview in the same way that produced the problem.
4. Run `More tools -> Export Last Alignment Diagnostics`.
5. Use `Copy file path` or `Copy folder path` from the export dialog.
6. Share the generated zip, not raw cookies or tokenized URLs.

In RC11, modern capture failures and rejected/no-route previews leave the UI usable,
so you can run `Export Last Alignment Diagnostics` while the failure window remains
open. An incomplete-relation failure still requires downloading the missing relation
members before retrying. When a full export is unavailable, a small failure bundle
records the failure phase and available inference work; it does not claim to contain
the frozen inputs or an Apply plan. Geometry and topology safety blocks remain active.

For a failed **Refine A**, **Refine B**, or **Smoothen** action, export while the
review window still shows the affected candidate. Look in
`latest-refinement-action.json` for the action, phase, reason, and parent. An
edit-envelope refusal identifies the offending edge by its zero-based index.
For a budget refusal, `corridor-execution.csv` and `b-preparation-refusals.json`
carry the producer's work and limit facts when available. The refinement lineage
can also carry per-attempt refusal facts. In a compact refinement export,
look for `refinement-native-resource-refusals.json`. A missing measurement is
distinct from a measured zero.

`refinement-visual-context.json` identifies the selected geometry and held
source imagery when the full Legacy context is too large. If a matching source
can be registered, `private/refinement-source-overview.png` shows a bounded
overview. Use the registration in the JSON to locate the geometry on the image.
`refinement-candidate-quality.json` links stored findings and measurements to
candidate geometry in the review history.
`refinement-export-omissions.json` records payloads omitted from a compact export.

The debug bundle is focused on the latest slide attempt. It includes:

- exact redacted settings used for that slide, including intensity source
- selected activity, visible color, sampled color schemes, and direct intensity source when enabled
- immutable original selected geometry, proposed preview geometry, and, after Apply, the actual resulting segment as separate OSM files
- raw candidate ridge geometries and final fixed-anchor preview geometries as separate OSM files, including review-required and blocked candidates
- optional checksummed `geometry-quality.csv` (schema 1), separating raw, stored final-preview, and actual applied path measurements. It reports ground length, defined turns, and zero-length segments using a certified local metric frame. Missing slide-time projection information or a mismatch between the selected and stored preview produces an explicit unavailable result with blank measurements. Older bundles remain readable; Legacy's historical zero-valued corridor fields are not evidence of measured straightness or safety.
- `candidate-metrics.csv`, with detector, visible color, intensity source, source tier, applicability, typed disposition and reason codes, raw score, measurable-quality score, detector prior, calibrated score, longitudinal coverage and gap details, support ratio, mean intensity, mean gradient strength, objective-derived and physical longitudinal stability, SNR, ambiguity, corridor existence/localization confidence, normalized optimizer cost, containment, tube residuals, source-pixel high-frequency residuals/deltas/acceleration, turns, forward-progress violations, unsupported excursions, endpoint quality, edge-pinning, and safety warnings for each candidate
- `profile-peaks.csv`, with every detected cross-section peak, including offset, intensity, prominence, noise floor, support width, gradient strength/balance, native-vs-filtered maximum agreement, raw/B3/B5 center positions, scale agreement, center uncertainty, filter parameters, and synthetic-center flag
- `palette-samples.csv`, with every profile's slide-time raster anchor/normal, strongest evidence, strongest gradient evidence, and peak counts for quick detector calibration and geometric reconstruction
- `profile-intensity.csv`, with every in-raster and off-raster cross-section offset plus native, B3, B5, and profile-normalized scalar intensity
- `corridor-bands.csv`, with nested shoulder/core boundaries, robust centers, valley ratios, confidence, uncertainty, and parent/child identity
- `corridor-tracks.csv`, with longitudinal associations, bridged gaps, support, parent/child grouping, and lane/carriageway ambiguity evidence
- `corridor-tube.csv`, with the robust physical-distance center/tangent, core and shoulder bounds, uncertainty, confidence, scale conflicts, and raw/B3/B5 center evidence
- `association-decisions.csv`, with the selected strand transitions, predicted and observed offsets, source-pixel residuals, and gap decisions including profile count and physical distance
- `endpoint-approaches.csv`, with fixed or movable boundary constraints, selected branch anchors, Hermite guide targets, and explicit unsupported reasons
- `junction-safety.csv` and `junction-context.osm`, with the exact final-preview junction crossing evidence and only the adjacent connected segments that were evaluated
- `optimizer-costs.csv`, with the selected offset and data, continuity, acceleration, tube, endpoint, containment, and total costs plus exact-state/evaluation counts for every profile/track
- `geometry-cleanup-local-shape.csv`, with coordinate-free direct provenance, scale conflict, motion/turn support, wrinkle intervention, bend protection, and ambiguity for every retained candidate profile
- `detector-performance.csv`, with per-detector sampling, extraction, scale association, tracking/grouping, exact optimization, diagnostic serialization, projection, total/unaccounted time, and operation counts
- `parallel-context.json`, with redacted nearby OSM ids, assignment-relevant tags, distances, directions, overlap, and candidate reservation costs
- selected candidate, raw candidate scores, calibrated ranking scores, SNR/evidence details, sampled offsets, roughness metrics, screen-space ridge points, and projected East/North ridge points
- optional human candidate ratings and negative feature tags entered in the preview dialog, stored in both `candidate-ratings.json` and `status.json`
- `detector-attempts.json`, with every requested source/mapping pair, terminal status, reason, and produced candidate ids
- `tile-acquisition.json`, with the numeric cache generation, required/optional request purpose, safe tile identity, cache/network status, HTTP status, content type, attempt count, elapsed time, circuit state, cache-hit counts, and suppressed-retry counts. It contains no Cookie header, signed URL, response body, or credential-derived fingerprint.
- `scale-space.csv`, with L0/L1/L2 transforms, extracted bands, persistence, compatible coarse centers, conflicts, and parallel-parent merges
- visible-rendered-layer sampling details: source tile zoom captured while JOSM rendered the slide viewport, whether a virtual viewport/chunked capture was used, requested and actual capture bounds, viewport size and bounds, projection units per view pixel, measured ground metres per view/raster pixel, optional native tile resolution and raster footprint, tracker normalization policy, configured and effective cross-section width/step, physical profile count/path length and min/median/p95/max profile spacing, capture size, chunk count, and estimated visible tile range
- managed all-color aggregate visualization, when source mosaics are available, as `aggregate-intensity/all-colors-combined-z*.png` plus `aggregate-intensity/metadata.json`
- per-detector profile evidence: cross-section anchors, normals, detected peak offsets/intensities, peak support widths, gradient strength/balance, synthetic center flags, combined detector component weights, and per-detector support statistics
- verbose/debug log lines captured for that slide
- rendered heatmap layer capture used by visible-layer sampling

Format-14 adds typed candidate disposition, reason codes, review confirmation and revalidation status, and immutable reviewed/applied preview identities. Format-13 adds search-boundary completeness/side/measured-center fields and cleanup eligible/changed/frozen interval counts. Wider-search retry lineage is retained in the redacted per-slide verbose log. Format-12 adds coordinate-free local-shape evidence and records the highest-ranked applicable base, initial preview candidate, and current selection separately. Format-11 added `tile-acquisition.json`; format 10 keeps robust ripple trend/residual evidence plus a separate cleanup-only absolute short-wave turn cost. Older formats remain readable and missing newer fields are unavailable rather than false zeros. Format-6 introduced runtime/build identity, unit-explicit sampling scale, bridge ownership, checksummed detailed CSV artifacts, and per-detector performance. Format-5 visible-rendered metre fields remain untrusted, and format 4 also has mutable post-Apply original-geometry risks. The export intentionally avoids Strava cookies, signed headers, response bodies, and full signed URLs.

Legacy now stores each candidate's final reconstructed preview before assessment. New self-crossings, nonadjacent touches, and overlapping segments block Apply. An existing contact is preserved automatically only when both affected segments uniquely match the original directed segments exactly. If changed or simplified segments prevent that proof, the preview reports that inheritance is unproven. Sharp bends alone are not blocked. Apply rechecks the unchanged source and the exact displayed preview; this safety check does not improve the tracker’s fit to the heatmap.

### Managed Tile Troubleshooting

1. Save settings while the map is centered on a location that should have the selected activity/color tile, then read the selected-source check result. A visible JOSM fallback tile does not prove that the direct z15 check succeeded.
2. For authentication failure, paste fresh access values and save. Credential changes advance the numeric tile generation automatically.
3. For a suspected stale or bad cached response, use `Bypass managed tile cache...`, accept settings, and let the selected-source check run again.
4. For rate limiting, wait until the reported retry time. Repainting or toggling the aggregate layer does not bypass the pause.
5. `No tile at probe coordinate` is location-specific; center the map on another known heatmap location and save settings again.
6. The managed Strava layer paints confirmed spatial HTTP 404 tiles transparently. A `No tiles at this zoom level` notice caused by another layer, zoom condition, or unclassified failure remains separate from plugin-direct selected-source and five-color diagnostics.

For local numerical analysis of nested bundles and repeated slides:

```bash
python3 scripts/analyze-debug-bundles.py problems.zip --raw-csv build/debug-candidates.csv
python3 scripts/analyze-slide-undulations.py problems.zip --csv build/undulations.csv --json build/undulations.json
python3 scripts/validate-sampling-scale.py --pretty
```

For refinement lineage archives, the analyzers report unavailable current metrics
instead of treating nested Legacy root diagnostics as the refinement result.

For a bounded privacy scan and deterministic manifest of many local archives,
run `scripts/calibrate-lateral-stability.py` with an explicit `--archive-root`,
include patterns, an ignored `build/` output directory, and
`--manifest-only --strict`. The shared reader takes one immutable snapshot of each
non-symlink outer file, validates nested depth, paths, entry types, CRCs, bounded
stored/deflated/BZIP2/LZMA content, compression ratios, encryption, and duplicate
contents without extraction. It scans the validated text inventory and ZIP comments
for credential-like material without echoing values. Quarantined archives are
excluded from the training/validation/holdout split lock.

### Offline Format-15 Replay (development)

The v0.22 corpus tool recognizes legacy diagnostic bundles and the exact frozen
Format-15 production signature. Inventory errors remain typed failures in strict
replay, including when other cases succeed. Generate the manifest with
`scripts/v022-corpus.py inventory`, then run the `v022Replay` Gradle task with
`--strict --offline`, an explicit engine list, output path, and empty ablation
configuration. Current production replay covers frozen scalar inference and final
geometry. A bundle may record one versioned scalar or final-geometry output fingerprint
for a requested engine. The CLI reports reproduction fidelity separately from positive
quality, so a faithfully reproduced no-route or resource-limited result still fails
quality. Bundles without the level-specific artifact remain readable and report fidelity
unavailable. Raster preprocessing, full edit plans, and deterministic expected
cancellation remain unfinished.

Development Legacy→B Hybrid bundles additionally freeze the actual Legacy raster and
occurrence/simplification policy. They retain actual Legacy seeds, B references,
section choices, fallback reasons and measured quality in `legacy-b-provenance.bin`,
with native B work separately recorded in `legacy-b-native-work.json`. Live export
and offline expected-output recording use the same production implementation.
Strict replay recomputes this intermediate record; matching archive checksums alone
cannot substitute different intermediate outputs. These captures contain private
geometry and imagery and must stay out of public CI inputs.

Format-15 interval bundles from the ordinary modern preview also carry one bounded
private frozen source frame, the original partition authority, and each interval's
production request. The strict interval runner recomputes the partition and every
interval through the production engines before comparing the composed preview and
plan identity. Its interval-production capability is separate from `FULL_EDIT_PLAN`,
which remains unavailable. Older interval artifact-only bundles remain readable but
cannot pass strict interval replay. Use `More tools -> Export Last Alignment
Diagnostics` immediately after each reference attempt; keep human case annotations
separate from Apply or Cancel, which are not quality labels.

New explicit-disconnection bundles retain the original source, chosen occurrences,
replacement identities, proposed ports, contact evidence and exact confirmation
identity in versioned frozen artifacts and `disconnection-review.json`. Production
replay recomputes the plan and compares this evidence. New contact-only previews
also export checksummed `contact-review.json`. Older archives keep their original
wire/fingerprint identities; missing newer fields provide no disconnection authority
or implied contact/confirmation evidence. These checks do not claim general
`FULL_EDIT_PLAN` replay or replaying the JOSM Apply transaction.

## Palette Calibration Workflow

For color-scheme tuning, use `More tools -> Export Heatmap Calibration Tiles` after selecting the relevant way or way segment. The plugin downloads and exports redacted tile images for the same selected segment across the base Strava color schemes: `hot`, `blue`, `bluered`, `purple`, and `gray`. The bundle contains mosaics, source tiles, and tile metadata, but not cookies or signed URLs.

Analyze a calibration bundle or an existing last-slide debug bundle offline:

```bash
python3 scripts/heatmap-palette-lab.py /path/to/heatmap-calibration.zip --output-dir build/palette-lab --copy-images
```

The script also accepts image directories and extracted JOSM cache tiles. It writes `images.csv`, `palette-clusters.csv`, and `scheme-summary.csv`; add `--write-pixels` when you need per-color samples for deeper fitting. Add `--analyze-filters` to write `filter-summary.csv`, which compares the planned B3 and B5 profile filters against raw cross-section centers for each exported image. This is intended to let palette parameters and convolution filters be tuned numerically from real rendered tiles instead of by visual guessing.

## Private Install Workflow

1. Build the jar on the development machine.
2. Copy the jar to the JOSM machine.
3. Install it into the local JOSM plugins directory.
4. Start JOSM, then open `More tools` and configure the heatmap layer access values.
5. In the settings dialog, enter the exact cookie values named `CloudFront-Key-Pair-Id`, `CloudFront-Policy`, `CloudFront-Signature`, and `_strava_idcf`, or use `Paste cookie header...` to split a copied cookie header into those fields.
6. Select the desired Strava activity and color for the managed layer.
7. Choose either `Move Existing Nodes` or `Precise Shape`. Configure future cleanup through `Geometry cleanup...`; leave the effective cleanup choice at `Off` when only the raw slide candidate is required.
8. Use `Select Longest Junctionless Segment` after selecting only a way for the globally longest eligible range after junction trimming, after selecting one node that belongs to exactly one live way, or after selecting the way plus one node to disambiguate a shared node.
9. Test `Align Way to Heatmap`.
10. If the result is wrong, enable `Verbose logging` and `Debug overlay` before rerunning.
11. Export the last alignment diagnostics bundle from the plugin menu after each reference attempt.

Helper scripts:
- `scripts/install-private-plugin.sh`
- `scripts/package-debug-bundle.sh` for older manual log/tile collection workflows
- `scripts/analyze-debug-bundles.py` to aggregate exported debug bundles by visible color, detector, subjective rating, SNR, and roughness
- `scripts/heatmap-palette-lab.py` to extract rendered heatmap palette clusters and current color-to-intensity scores from debug bundles, calibration bundles, or image/cache tile dumps

## Extract Tiles From JOSM Cache

If you cannot provide screenshots directly, you can extract cached TMS tiles from a local JOSM cache directory.

1. Close JOSM first, or copy the cache directory to a temporary folder so the cache files are not being written while you read them.
2. List the available TMS layer prefixes:

```bash
sh gradlew extractJosmTmsCache --args="--cache-dir /path/to/JOSM/cache/tiles --list-prefixes"
```

3. Pick the prefix that matches the heatmap layer title and extract a sample set:

```bash
sh gradlew extractJosmTmsCache --args="--cache-dir /path/to/JOSM/cache/tiles --prefix 'Your Heatmap Layer Title' --out-dir build/extracted-tiles --limit 200"
```

4. Share a small subset of the extracted image tiles, not the raw cache database files.

The extractor reads JOSM's current `TMS_BLOCK_v2.key` and `TMS_BLOCK_v2.data` cache format directly.

## Security and Documentation Rules

- Raw tokenized URLs are not shown in docs or example commands.
- Short-lived access values must be treated as secrets.
- Diagnostics exports are redacted by default.
- The plugin name is neutral and does not use third-party product branding.

## Strava Heatmap Support

The plugin explicitly supports a Strava heatmap imagery workflow for OSM improvement, but the plugin itself is branded as `WayHeatmapTracer`.

The documentation avoids publishing a raw tokenized imagery URL, but the settings dialog uses the real cookie field names so users can copy the values accurately.

### Stepwise review

The development branch is still completing integration and release qualification
for this workflow.

The ordinary action runs the saved starting algorithm once. **Refine using A**,
**Refine using B** and **Smoothen** operate on the exact selected result, including
a previously smoothed result. Each operation uses the selected parent’s detector.
Choose among the available results after computation. The preview shows
the current edit mode and the node changes from the proposed edit plan. Review Undo
and Redo restore cached geometry, choices, findings and mode without rerunning work.

In Move Existing Nodes, open the arrow beside Refine using A or Refine using B and
choose **Run in Precise Shape** to refine the selected preview in that mode. If an
A or B route only failed because the existing nodes could not represent its shape,
the originating preview offers **Retry A in Precise Shape** or **Retry B in Precise Shape**.
When a sibling succeeds, use Undo to return to the exact originating preview.
The retry uses the original capture and edit limits. Successful Precise results pass
their mode to later steps. If the starting Move result has no usable parent because
it needs additional shape points, start a fresh Precise Shape alignment.

When the starting A/B result already matches OSM, you can still refine or smooth
it. Accepting that unchanged result leaves data and Undo history intact.

Medium and Strong smoothing are alternatives from the same unsmoothed selected
parent. Changing strength does not smooth the Medium result again. Original
movement permissions, fixed and shared anchors, and whole-preview safety checks
continue to apply. An unavailable or rejected optional result retains its parent.

Rendered raw high-resolution input can exceed the bounded work available for a
new refinement capture. That attempt reports a resource refusal and keeps the
selected stage usable; it does not silently change resolution or run a detector
with incomplete evidence.

The result review hides while optional work runs. A modeless progress window
provides Cancel, and the diagnostics menu and shortcut remain available. Returning
to an earlier stage or selecting another retained root composition keeps its saved
forward branch; only a successfully published replacement changes that branch.
Intermediate previews do not edit OSM. One final Apply creates the edit command,
whose Undo and Redo use stored coordinates. Export diagnostics through the menu or
shortcut, including after failure or cancellation.

Connections are preserved by default. In the modern preview, use **Disconnect
selected way at shared nodes…** to choose individual shared-node occurrences or
all eligible occurrences. The chooser explains unavailable tagged, relation-sensitive
or incomplete cases and reports the connections being removed. It starts a fresh
preview; review the highlighted disconnection locations and confirm that exact plan
before Apply. The choice lasts only for this preview session. Original shared nodes
and all other ways stay unchanged, and disconnection plus sliding is one Undo operation.

Independent crossings, touches and overlaps require review rather than creating
connections automatically. For a stream crossing, check the required bridge,
culvert, tunnel or ford handling yourself; the plugin does not infer or change tags.

Choose the engine in settings and collect the fourteen reference cases through the
ordinary action, which records the actual source policy,
route choices, and final composed geometry. Managed tiles are preferred when access
is configured; otherwise the ordinary action captures the selected visible imagery.

Select at least two consecutive nodes without repeated node identities. The modeless preview lets you inspect final-route candidates, switch candidates, pan/zoom, and use `Cancel` or `Close`; closing, repeating, or superseding an action cancels pending work. Source, settings, projection, or relevant OSM changes reject a stale preview. All modern routes run common final validation.

An applicable managed-source interval plan can Apply as one JOSM command after source
and network validation; Undo/Redo preserves the complete edit transaction. Generic
visible-layer interval previews are currently read-only because JOSM does not expose
an authoritative render revision for a safe interval Apply. Narrow single-range
visible A/B Apply remains subject to its existing source, geometry, and settings
guards. Review-required routes need explicit session-local confirmation; blocked
routes cannot Apply. A failed stale Redo shows a failure and requires a fresh
alignment attempt.
