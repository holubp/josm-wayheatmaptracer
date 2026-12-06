# Missing-highway review in JOSM

This design is for maintainer approval. It adds a survey workflow to
WayHeatmapTracer. A mapper can scan downloaded OSM coverage for sustained
heatmap traces, review each finding on the map, and keep track of decisions
between sessions.

## What the mapper does

1. Prepare imagery for the downloaded area. JOSM shows which parts have usable
   imagery and which are still missing.
2. Click **Scan for missing paths**. The scan uses the active editable OSM
   layer and the union of its downloaded areas, including areas outside the
   viewport. Holes and spaces between disjoint downloads stay outside scope.
3. Review findings in the right-hand JOSM panel. Selecting a finding centres
   the map and highlights the relevant stretch. The mapper can pan, zoom,
   change layers and edit OSM normally.
4. Mark the result **Ignored** or **Done** when there is nothing more to review.
   The mapper can also return either status to **To review**.

The scanner and its review actions leave OSM data untouched. Any mapping
changes are made through the mapper's normal JOSM editing workflow. A finding
indicates recorded movement worth examining. The mapper decides whether an
OSM highway exists and how it should be mapped.

## Imagery preparation and scan scope

Imagery preparation is independent of analysis. The scan starts only after
the mapper presses the scan button. Panning, downloading imagery, restoring
the panel or completing an imagery queue never starts analysis.

The scan consumes usable, georeferenced imagery available locally for OSM
tracing. Use one configured activity, palette and source resolution per
scan. Reuse the plugin's semantic palette conversion. Keep the chosen source
and coverage fixed for the duration of a scan. Cache misses must cause zero
transport from the scanner. Read valid local data independently of live
authentication, rate-limit and negative-fetch state. A local scan cannot join
or start a transport request or evict cached imagery. Confirm these boundaries
with a transport spy because the existing managed cache policy fetches on a
miss. Inaccessible imagery and error placeholders count as unknown coverage.
The first source adapter reads the plugin's existing validated tile cache in
read-only mode for sources authorized for local analysis and review-status
storage. The scan core also takes a georeferenced raster input so synthetic
tests can run without a cache, credentials or network. Source identity uses
non-secret provider and imagery parameters, independent of login credentials.

For a source that permits background fetching, imagery preparation may use a
separate low-priority job in the shared tile coordinator. Consider only missing
tiles intersecting downloaded OSM coverage. Start around the viewport and
move outward. Increase the normal delay with distance up to a finite cap.
After panning settles, reorder pending work around the new viewport. Retain
completed tiles, in-flight work, the shared request pace and server backoff.
Give old pending work a turn so continuous panning cannot starve the rest
of the downloaded area. Recheck cache availability at dispatch. Bound the
number of low-priority requests waiting in the shared queue, and leave the
worker free during a delay so interactive jobs can run. Honour rate limits
and stop or pause on refused access. For Strava, the documented permission
to trace into OSM leaves
background acquisition unclear under the current terms. Enable remote
preparation only when that scope is confirmed. Local analysis and storing
review decisions are separate source capabilities. [Strava terms](https://www.strava.com/legal/terms) ·
[OSM tracing permission](https://wiki.openstreetmap.org/wiki/Permissions/Strava)

The usual scan covers the whole downloaded area when imagery is ready. If
coverage is incomplete, show the uncovered area and allow an explicit
**Scan covered area** action. Label that result **Partial**. Keep areas with
missing imagery, unknown OSM coverage or insufficient context separate from
areas examined and found to have no candidates. For layers with no known
download footprint, explain why automatic coverage selection is unavailable.
Panning during a scan changes the view only. Capture or refresh the scan
inputs when the user explicitly starts a new scan. Freeze the detached OSM
geometry and the identities of the available image tiles. A downloaded
footprint declares the search area. It does not prove complete road data if
the layer was populated from a known filtered source. A finding or clear
result requires enough valid imagery for its ridge flanks and enough known
OSM geometry across the entire plausible match neighbourhood. Mark edge
margins and neighbourhoods touched by relevant incomplete way geometry
as unassessed. A valid blank tile is examined imagery. A missing tile is
unassessed imagery.

Failure, cancellation, a new scan, a layer or source change, or a relevant
geometry edit or download during scanning makes the old job ineligible to
publish. Display the last valid result with a stale indication where applicable
until the mapper runs another scan. After publication, flag affected
findings on relevant edits or Undo. Keep unrelated items available. The
scanner never starts another run on these changes.

## Detection and classification

Use the **image-first** approach. Find sustained heatmap ridges and then
compare their geometry with an index of all live `highway=*` ways in the active
layer, including local edits and ways hidden by display filters. This keeps
both categories on the same evidence and supports splitting one trace into
matched and unmatched stretches. The alternative was two detectors, one
sampling along mapped highways and one searching open areas. It can reuse
more of the current sliding machinery for already-mapped ways. It needs extra
rules to reconcile duplicate or contradictory results. Masking highway
pixels before detection can manufacture a ridge from a bright shoulder or
erase one of two parallel traces, so compare after measuring the ridges.

Use an intensity requirement together with directly supported length and
continuity in metres. Require a clear, sustained centre with usable evidence
across the trace on both sides. A bright dot, broad flat band or repeated gaps
do not establish a continuous path. Follow supported bends, including
switchbacks. End or split a finding at unresolved branches or unavailable
imagery. Work in bounded tile blocks with shared edges and deterministic
ownership so a source tile seam neither duplicates nor cuts a supported
finding. The current coarse tile health check skips pixels. Inspect valid
source pixels at the resolution chosen for detection.

- **To review – missing way.** Report a supported stretch away from any
  plausible highway match. Also report the second trace when the image shows
  two separate, sustained lines along the same stretch and one matches the
  mapped highway. The on-road trace can be weaker if it remains clearly
  distinguishable. A broad band counts as one trace unless it resolves into
  two sustained centres with a measurable separation.
- **To review – suspicious deviations.** Report a supported line that runs
  near a plausible mapped highway but follows a materially different course
  over a sustained stretch, when there is no independently supported
  on-highway line. This includes a single displaced parallel ridge. Use a
  metric tolerance tied to source resolution so ordinary alignment noise
  does not fill the queue.

A match requires sustained overlap and compatible direction with the mapped
way over the same stretch. Compare parallel ridges and candidate highways
together so two separate ridges that match two mapped highways produce no
missing-way finding. Require distinct centres and an observed dip between
them across enough of the same stretch. When a weaker second line stops,
only its supported portion can qualify. If the pairing is unresolved, do
not infer that a particular ridge is unmapped.

A short transverse crossing is evidence of contact at that location. It
does not explain a different direction along the rest of the trace.
An ambiguous group must not yield duplicate findings for the same stretch.
Keep evidence needed to explain each result, such as supported length,
classification and the nearby highway match. A finding's threshold can be
reviewed through a single sensitivity control over calibrated intensity and
continuity settings. The implementation plan will choose and validate the
initial numeric values. A setting must never permit a result in an area
without sufficient imagery or OSM context.

## Review status and reset

Use a native JOSM right-hand panel with a list, map highlighting, status
filters and keyboard shortcuts for **Next**, **Previous**, **Ignored**, and
**Done**. Navigation defaults to unresolved findings and preserves the
currently selected result when the list is refreshed. Shortcuts work when
using the map or the panel, with normal JOSM focus and conflict checks. Use
the list to revisit completed or ignored results and return them to review.

Store status locally between scans and JOSM restarts. Carry it forward only
when the same source and finding category have an unambiguous one-to-one
match to the same stretch. Require substantial overlap in both directions
along the stretch and nearby geometry. Reversing or resampling the same
line must still match. Nearby parallel findings or a scan covering only a
short part of the old finding must not inherit its status on proximity alone.
A confirmed split, merge, materially changed stretch or category change
returns to review and retires the superseded decision. Keep dormant records
when evidence is unavailable or the finding drops below the threshold so
the mapper can still clear saved decisions.
The persistence layer stores the minimum geometry and source identity needed
for matching. It stores no cookies or raw imagery and does not upload data.
Serialize status changes and resets against one current store and persist
them atomically. A scan publishes candidate geometry independently of saved
status and reads current decisions when publishing. An earlier scan cannot
overwrite an edit or restore a cleared decision, including after a restart.

Add **Clear statuses in downloaded area** and **Clear all statuses**. Both
reset **Ignored** and **Done** to **To review**, including records hidden by
filters or absent from the current scan. The area reset covers all saved
sources and uses the union of the active layer's current downloaded
areas. Each saved stretch has a stable point on its geometry for deciding
which side of a boundary it belongs to. Clear records whose point falls
inside that union, leaving records in holes and other areas intact. Disable
the area reset when no download footprint is known. The global reset applies
to all the plugin's saved missing-highway review decisions. Show the scope
and affected count before either reset and allow cancellation. Resetting
does not run a scan, delete imagery or touch OSM data.

## Evidence required before shipping

- One synthetic ridge crossing a tile seam produces one finding. Adding its
  coincident highway removes the finding. Shifting that highway slightly
  produces no finding within the tolerance, or a suspicious deviation
  when the shift is sustained and materially larger. A distinct second
  trace next to a weaker, clearly resolved on-road trace produces one
  missing-way finding. Split the mapped highway into two OSM way IDs and
  verify the classification stays the same.
- Check two parallel ridges that both match mapped roads, a weaker second
  trace that fades halfway, transverse crossings, diverging paths, broad
  shoulders, bright patches, sparse noisy strands and a supported tight
  switchback. Repeat with different tile boundaries and traversal order.
  Removing a tile or punching a hole in coverage yields a visibly partial
  result. Test an off-grid one-pixel ridge on a transparent tile, a true
  blank and an error placeholder against the local reader. Include a ridge
  inside the scope whose plausible matching road or second flank would be
  just outside known coverage.
- On held-out real mapping areas, record false findings and duplicates per
  reviewed area, recall against independently annotated or deliberately
  omitted ways, and common sources of ambiguity. Keep private captures local.
  Benchmark actual scan time, memory, tile coverage and cancellation on a
  realistically sized downloaded area.
- Verify manual start, stable selection, map-focused shortcuts, persistence
  across a restart, stale layer handling and both reset scopes. Test a
  late scan result after a status edit and after a reset, and an unreviewed
  parallel stretch that remains when an ignored stretch disappears.
  Independently exercise the imagery preparation schedule against a fake source, including
  cache hits, panning, a far tile reaching the head of the queue, backoff and
  cancellation.
