# Missing-highway review in JOSM

A mapper opens the ordinary review panel with editable OSM and one visible
managed heatmap, scans the current view for sustained traces that the map
does not explain, and reviews the findings one area at a time. Findings are
leads for mapping. Review leaves OSM data and Undo/Redo history untouched.

## Scanning the open map

**Scan this view** binds the active editable layer and the painted Web
Mercator viewport on click. It assesses the intersection of verified OSM
coverage and the displayed managed heatmap originals at the native painted
zoom. Preserve separate coverage reasons for unverified OSM, missing or
changed imagery, and comparison margins. Pan and zoom can change the next
scan footprint. They leave the previous result and the current attempt's
clicked footprint intact.

**Verify OSM coverage for this view** is an explicit, read-only action.
Stock JOSM 19555 records a downloaded boundary but exposes the same public
source metadata when loading equivalent imported OSM data. Where coverage
has no trusted receipt, Verify queries the active OSM API for the bounded
overlap of the viewport and recorded rectangles and reconciles the complete
response with the open layer. A generic recorded origin requires an
unchanged highway witness for each request. Preserve holes and leave
unsupported areas unassessed. The session receipt is bound to the layer,
content revision and API. A subsequent Scan uses the cached receipt
without making an OSM or imagery request.

The ordinary panel uses session-only geographic marks. Reset the marks
within the last clicked scan viewport or across the session. **Open
missing-highway sample** starts a separate visit using generated imagery and
map geometry. It needs no editable OSM layer or external source.

## Preparing and scanning a downloaded area

The plugin retains preparation support for independently authorized sources
and for fixtures that supply those permissions. **Prepare imagery** is
unavailable in the ordinary panel. A prepared-source workflow can use it
to acquire tiles, while **Scan for missing paths** uses the local
originals. The generated sample exposes the scan control.

Use the active editable OSM layer and the geographic union of its downloaded
areas, including areas outside the viewport. Holes and spaces between
downloads remain outside scope. A footprint is evidence of the search
boundary. A known filtered or incomplete highway neighbourhood may still
lack enough OSM geometry for an assessment. Explain when a layer has no
known download footprint.

**Prepare imagery** is an optional acquisition action. **Scan for missing
paths** starts a separate local-only attempt when clicked, whether or not
preparation is running or permitted. It takes one inventory of currently
readable, authorized originals inside the downloaded footprint and freezes
that manifest for this attempt. It never starts acquisition, waits for
preparation or starts again when more tiles arrive. To use newly available
imagery, click Scan again.

A scan with only part of the required imagery reports **Partial** and
shows the uncovered area as **Unassessed**. If no required imagery is
readable, show that explicitly. Treat missing tiles, placeholders and
storage refusals as unavailable. Preparation may separately show its
progress, incomplete coverage and reason for stopping. A change to source
or layer, a change to the downloaded footprint, or cancelling the scan
invalidates its result in progress. Cancelling preparation leaves a valid
scan of already-read imagery running. Keep imagery gaps, insufficient OSM
coverage and comparison boundary margins distinguishable.

### One managed tile source

The managed Strava overlay, tracing, preparation and scanning use the same
source tiles for the same activity, palette, zoom and tile address. Share
the underlying image content and its cache through the managed tile
coordinator. Adapt the plugin-owned JOSM imagery loader so a tile already
available to the overlay is also available to the scanner. Keep JOSM
painting, opacity and Legacy's rendered-layer capture behavior. The
scanner reads the original georeferenced tile pixels, independent of
screen compositing. Its local-only reads cannot start or join a transport
request, evict data or be blocked by a live network circuit. Display-only
transparency used for a spatial no-tile response is not scan evidence.

Use one selected activity, palette and native resolution per scan.
Credential-free source descriptors and tile content identities bind the
imagery to the prepared area. A forced health check or refresh can still
replace an image. Scan input must retain the specified bytes or refuse to
publish if a required tile changes or disappears. Test that ordinary
display and preparation requests for the same missing tile share one
network operation, that the stored bytes are also the scan bytes, and
that a scan miss causes zero transport.

### Background preparation

For a source that permits automatic acquisition for this use, background
preparation covers only missing tiles intersecting downloaded OSM coverage.
Start near the viewport and work outward. Increase the normal dispatch
delay with distance up to a finite cap. After panning settles, reprioritize
pending tiles around the new viewport. Retain completed and in-flight work,
the shared request pace and active server pauses. Give older requests a
turn to avoid starvation. Keep the waiting queue and working set bounded so
foreground work stays responsive. Count a tile as ready only when it is
readable by the scanner. If storage is insufficient, pause and report the
uncovered remainder without a re-download loop.

Honour the full applicable server `Retry-After`, including on HTTP 429
and 503. That deadline is independent of the normal distance-delay cap.
A pan, new preparation request, or shorter deadline in a later reply
cannot shorten the latest applicable pause for the same provider limit.
Apply that pause across the managed display, preparation and tracing
requests that share the limit. For temporary errors without a server
deadline, back off and allow only bounded retries.
Repeated limits or failures pause the preparation visibly. Authentication
or access failures stop it until resolved. Valid cached tiles remain
usable during network pauses. The recorded OSM permission is for tracing.
Confirm the scope of Strava background acquisition separately. Local scan
logic and tests can use authorized local imagery and synthetic fixtures.
Run the mapper-facing workflow only for inputs that permit local analysis
and storage of the resulting geographic review decisions. Those permissions
are independent of background acquisition.
[Strava terms](https://www.strava.com/legal/terms) ·
[OSM tracing permission](https://wiki.openstreetmap.org/wiki/Permissions/Strava)

## Detecting review areas

Use one image-first detector. Measure continuous heatmap ridges from the
imagery, then compare them with nearby live `highway=*` geometry in the
active OSM layer, including local edits and ways hidden by display filters.
The working unit for comparison is a stretch of geometry. A single OSM way
can explain two separate legs of a switchback. Reversing or splitting the
way into different IDs must not change the result.

Two mapper-adjustable settings control how much displacement is worth a
look.

- **Minimum outside length (m)** is the shortest sustained, directly
  supported part of a heatmap line outside the mapped highway's tolerance.
  Separated short marks cannot add up to reach it. Small interruptions may
  connect a stretch only where the surrounding line supports continuity.
  The interrupted metres do not count towards the length.
- **Highway tolerance (m)** is how far a trace can lie from a plausible
  mapped highway before it starts counting as outside. Use ground metres.
  A match needs sustained overlap in either travel direction along the
  same stretch. Crossing a road briefly does not explain a different path.

Both settings operate after a basic intensity and line-continuity check.
Require a discernible centre and enough observed support on both sides.
Skip isolated bright patches, broad flat bands and scattered marks. Keep
supported bends. Use physical support and the source pixel size when
choosing defaults. The builder chooses initial values and checks that the
controls behave predictably on examples. The neighbourhood used to look
for a plausible corresponding highway extends beyond the tolerance so a
nearby displacement can still be classified as such.

Apply the agreed labels to sustained evidence.

- **To review – missing way** means a qualifying stretch has no plausible
  highway match, or a second distinct line runs beside an independently
  visible line following the existing highway. The on-road line can be
  weaker if both centres remain distinguishable on the same stretch.
- **To review – suspicious deviations** means the off-road stretch has a
  plausible nearby highway, and usable imagery over that highway shows
  no independent line. Check the on-road comparison corridor for the same
  length as the candidate. If its imagery is missing, wait for it before
  assigning either label.

Compare overlapping ridges and highway stretches together. Two measured
lines that each match mapped geometry yield no finding. A broad shoulder
does not become evidence for a second line unless there are distinct
sustained centres with a visible dip. Where the evidence stays ambiguous,
keep the grouping conservative and do not claim a separate missing way.
Work in bounded tiles with enough border imagery to avoid cutting or
duplicating a finding at a tile seam.

## Area review and status

The native JOSM right-hand panel lists **review areas**. Clicking a row
centres the map and highlights the evidence. Provide status filters and
keyboard shortcuts for **Next**, **Previous**, **Ignored** and **Done**,
usable with focus in the map or panel. A mapper can return a marked area
to **To review**. Navigation defaults to open areas and keeps the selected
area stable when results are refreshed.

Group close and continuous evidence that is practical to inspect together.
An area can contain several nearby traces when they are difficult to
distinguish. Base its outline on supported evidence and a modest uncertainty
margin. Avoid joining unrelated stretches across an imagery hole or through
a brief crossing. If one area contains evidence for both labels, show both
with the corresponding stretches highlighted.

Store **Ignored** and **Done** against the geographic area that was reviewed.
Make the exact marked footprint visible and limit it to the area actually
assessed, preserving any holes. Marks survive rescans. Only the separate
workflow with retention permission writes marks across JOSM restarts for
the same imagery source and activity. Findings fully inside a
marked area share its status, even if the imagery resolves the component
traces differently later. Where marks overlap in the same scope, use the
last explicit decision for the overlap. Reopening an area clears its
currently effective status there without revealing any older marks.

Qualify each complete supported stretch before subtracting previously
reviewed areas. If a qualifying finding extends past a marked boundary or
through a hole that later became assessable, show the uncovered evidence
even when that new portion alone is shorter than the minimum length.
Saved boundaries stay fixed until the user changes them. The mapper can
reveal marked areas and see what each decision covers.

In the prepared workflow, **Clear statuses in downloaded area** clears
the marked footprint inside the active layer's downloaded union. Keep the part of a marked area outside the
union, including the portions in its holes. Apply this reset to all sources
and activities. **Clear all statuses** clears every saved decision for this
feature. Both include hidden and currently absent areas.
Show the scope and affected count before confirmation. Resetting statuses
does not scan, affect imagery or edit OSM.

Save the minimum area geometry and status locally and atomically. Store no
cookies or raw imagery in the status file. Publish only from the current
manual scan and its detached OSM and tile inputs. Invalidate a running
scan on a layer or source change, a changed downloaded footprint, or
a relevant edit or Undo on the active layer. Keep the last valid results
with an indication where their evidence is stale. A canceled or superseded
scan never overwrites a newer result or a status edit. Consult the current
status store when publishing so a late result cannot restore a cleared mark.
Keep it possible to mark the displayed area Done after the mapper's own
edit. A stale selection in a different layer or source cannot mark
another area.

## Evidence for a usable release

Use simple examples with a clear expected outcome. Avoid requiring an exact
reference centreline or defining geometric precision from a hand-drawn
trace.

- Vary a known scene. One displaced line gives **Suspicious deviations**.
  Add a weaker but discernible on-road line and it gives **Missing way**.
  Map both lines and it gives no finding. Replace the on-road line with a
  broad shoulder or remove its tile to exercise ambiguity and unassessed coverage.
  End the weaker on-road line halfway along the scene and verify that
  each stretch uses its own evidence.
  Put both mapped legs in one switchback, reverse and split the OSM way,
  and repeat across a tile seam.
- Check a clean missing path, a transverse crossing, weak discontinuous
  traces and insufficient ground length. Vary outside tolerance and
  minimum length independently. Repeat the same ground-scale example at
  different latitudes and tile positions.
- Review a small held-out set of representative real mapping areas.
  Record expected review areas found, nuisance rows and duplicates, and
  excluded coverage with reasons. Include known missing ways and known
  deviations. Report whether findings are useful to inspect at normal
  zoom. Measure time, memory and cancellation on a realistic area.
- Exercise the actual panel, status persistence and both resets. Check a
  group changing its traces inside the same marked area, meaningful new
  evidence just outside it, and a marked area straddling a download hole.
  Check status changes or resets while an earlier scan is in progress. Reopen
  an overlap between newer and older marks. After restart the overlap
  stays **To review** and adjacent marks remain.
- Exercise background scheduling against a fake source. Check cache
  reuse, no scan-triggered fetching, viewport changes, distant progress,
  foreground access, long server deadlines, repeated failures and
  storage refusal. Receive two server replies with different pause
  deadlines and verify that a later reply with a shorter deadline cannot
  shorten the pause. A replaced tile must either leave the original pinned
  input available or invalidate the scan. Mixing old and new content within
  that scan is a failure. Check a narrow ridge between the existing tile
  health check's sampled pixels, an authentic blank tile and a transparent
  display placeholder.
