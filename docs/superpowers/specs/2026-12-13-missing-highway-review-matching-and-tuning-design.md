# Missing Highway Review after 0.23.2

**Design for review · 13 December 2026**

Scope covers the mapper feedback and experiments since 0.23.2. The comparison
release is `v0.23.3` (`eb53522`). The unreleased starting point is `c431ef5`
on `codex/missing-highway-shared-band`. This document records proposals.
It grants no approval to implement, change defaults or publish a release.

[Decisions](#1-decisions-a-mapper-should-see) · [Parameter tuning](#2-parameter-tuning-and-validation) · [Feedback](#3-review-diagnostics-and-feedback)

A mapper should be able to work through the review list without repeatedly
dismissing pieces of roads already on the map. A real missing link, even a
short, faint or curved one, must remain visible. Corrections belong in the
ordinary scan for everyone. A mapper should not need a filter or a more
restrictive length setting to make the scan useful.

This extends the [original review design](2026-12-06-missing-highway-review-design.md).
It covers the manual scan of the current view, using the existing assessed
OSM and imagery coverage. It changes no OSM objects, alignment engines,
tile acquisition, permissions or authentication.

## What has already changed

| Status | Behaviour to retain |
| --- | --- |
| Included in 0.23.3 | The [guide](../../../USER-GUIDE.md#keyboard-shortcuts) lists the shortcuts requested by the plugin and explains how to check the actual JOSM assignments. The [cookie instructions](../../../SETTINGS.md#paste-from-the-josm-strava-heatmap-extension) show the browser extension's Cookie Header copy control with private details hidden. |
| [Released in 0.23.3](../../../release-notes/0.23.3.md) | Save review ZIP remembers the last successful destination folder. The panel restores open or closed and docked or floating state. A short pixel staircase can match a road across a simple join, including a bridge approach. |
| Local, `9d9f736` | **Copy debug info** copies the selected finding directly from the review panel. |
| Local, `42b1a9d` through `c431ef5` | A short, directly observed trace can be explained by the same measured heatmap band as a road. The repair covers interruptions inside a run, entire short runs, and smaller supported stretches. It also checks the observed span when an unsupported end would otherwise veto the match. |
| Offline proposals only | Finding shape and direction, position-only matching, multi-arm junctions, more reliable displacement decisions, and distinguishing a shoulder from a separate trace. See the tests below. |

### Approaches

1. **Raise the minimum length, widen the tolerance or hide likely errors.**
   Cheap to try, but short real paths disappear. Applying an 8 m cutoff to
   the frozen list would lose 47 accepted missing-way portions along with
   31 false ones. Hiding rows with at least half the observed edges near a
   road also hides alignment issues. Keep these comparisons for evaluation.
   The maintainer ruled out an opt-in workaround as the fix.
2. **Match the whole finding to a finite stretch of road.** This is the
   first priority. Use its shape to judge whether its direction
   means anything. Check how far it follows the road, what happens at
   junctions and where it actually leaves the tolerance. This addresses
   breaks caused by pixel steps. Geometry alone cannot identify all weak
   side bands.
3. **Follow both heatmap bands over distance.** Use this complementary
   second priority where the apparent trace is on the shoulder of a brighter
   one. It costs more and requires separate examples of real parallel paths.
   Keep the effect of this change measurable separately from road matching.

The maintainer chose road matching first, shoulder handling second, and
preservation of genuine detections throughout. The numerical rules below
are candidates for evaluation. None is a new user preference.

## 1. Decisions a mapper should see

| Evidence on an assessed stretch | Expected behaviour |
| --- | --- |
| One trace follows a mapped highway within tolerance, including a split way or small pixel zigzag | No alert for the explained stretch. |
| One sustained trace follows a plausible road outside tolerance, with good imagery and no independent trace on that road | **Suspicious deviation**. Retain the affected interval only. |
| A distinct sustained second trace runs beside an independently supported mapped road | **Missing way** where the second trace lacks its own mapped counterpart. Never suggest moving the supported road onto it. |
| A real crossing, branch, continuation past the road end or gap in the map | Keep the qualifying unmapped stretch, even if part touches a road. |
| A weak fringe belongs to the main band and the mapped road follows it | Neither a missing way nor a deviation for that fringe. |
| Required OSM or imagery coverage is missing | Preserve the scanner's unknown or partial state there. Never count it as a correct rejection. |

A closest approach is only one measurement. For example, a 7 m trace might
cross a road at 0 m distance and still be a real path. Conversely, four
aligned steps and a single sideways pixel can all belong to one road.

Three reviewed findings concern an existing highway whose position may
need improvement. Do not count them as missing ways or as false alarms
removed. Show a deviation only when the sustained displacement meets the
configured rule. If the entire trace is explained inside tolerance, omit
the alert and report that outcome separately in evaluation. A desire to
improve precision below tolerance does not change the mapper's setting.

### 1A. Identify the road before judging the offset

The existing detector compares directly observed edge midpoints against
finite highway segments. Its normal direction check allows 32° in either
travel direction. A local chord can repair a pixel step. The search radius
is `T + max(6 m, T)`, so at a sideways tolerance `T = 7 m` it already
considers candidates up to 14 m away. A candidate inside the search radius
does not by itself explain the trace.

- Compare the ordered trace with a finite segment or a connected sequence.
  Require sustained progress along the same road, independent of digitising
  direction. Never extend a segment indefinitely or accumulate progress by
  repeatedly snapping points to its end. Consider other plausible roads
  before choosing one. A single failed heading test must not turn a whole
  matched stretch into **Missing way**.
- Locate transitions into and out of the tolerance along the geometry.
  Split at the actual boundary and sum directly supported ground length
  along each continuous eligible stretch, including bends and the closing
  seam of a loop. A link across a gap adds no measured length. Keep
  comparison overlap independent of the reporting minimum.
- Preserve the local shared-band checks. A recovery needs finite advancing
  projections, observed support between road and trace, weaker flanks on
  both sides and no competing explanation. The bounded fallback for a
  staircase can inspect 6 m farther at each end only if the **entire**
  strip is assessed, including between samples. A slit of unknown coverage
  invalidates that proof. Neither an unobserved end nor a neighbouring
  match can supply missing evidence.
- Keep older valid matches when a new test is inconclusive. An inconclusive
  fallback leaves the original classification for review. A competing
  independent branch or a second persistent band vetoes suppression.

### 1B. Decide whether the finding has a useful direction

Use the scan's provisional grouped rows before UI filters. Only a row
containing exactly one open **Missing way** portion qualifies. Skip the
entire row if it has several portions or reasons. Do not test its members
separately. Freeze eligibility for this pass so removing a neighbour
cannot make a second row eligible. Retain the current capacity accounting.
Apply successful matches back to measured intervals and produce one final
consistent set of decisions for the list, map, recording and replay.

Measure the row's footprint in local ground metres, including holes,
before drawing any selection highlight. Panning, zooming and line
thickness on screen must have no effect.

Compute the principal axes from the area-weighted covariance of that
footprint. Project the outline onto each axis and measure the two full
spans. Let **L** be the longer span, **W** its perpendicular width and
**R = L/W**. Compare the endpoint distance with the length along the
centreline, **C = chord / length**. Keep observed length separately.
Use the smaller angle between the long axis and the road, ignoring which
way each line was drawn. Skip the new rule for invalid, clipped, degenerate,
mixed-reason or multipart geometry, or when the axes are unstable.

**Elongated finding.** First reproduce the offline candidate on a single
open Missing way portion of at most 20 m centreline length. The trial used
all of the following together.

- R ≥ 2.5 and C ≥ 0.80. Maximum direction difference 30°.
- Choose the finite road segment with the smallest maximum centreline
  distance. Require all projections within its ends, a projected span of
  at least 6 m, and maximum offset at most 3.5 m at T = 7 m.
- An observed edge must intersect the segment. The smaller excursion to
  either side must be at most half a native source pixel. This protects
  crossings that travel appreciably on both sides. A gap cannot prove
  contact. Projected span and observed support are distinct measurements.

For production evaluation, require an unambiguous, progressing match and
apply the safeguards in 1A. Test offsets capped at `min(T / 2, 3.5 m)`
as a conservative starting choice. Report the difference from the offline
candidate. Do not assume the three additional successes will transfer.

**Compact or hoof-shaped finding.** A nearly round outline or a trace
doubling back on itself gives a poor heading. Drop the angle test in the
position-only experiment. Compare the *whole* footprint to the same finite
road or connected chain. Check endpoint proximity, direct contact and
whether the outline encloses a loop. Also compare net turning of at least
90° combined with C below 0.80. Test low R and low C together and separately.
If they disagree, do not infer a reliable direction from a short chord.

Position alone failed the curved crossing tests. Keep this branch out of
default suppression unless independent heatmap or continuation evidence
separates it from a real bend, loop, switchback or branch. A compact shape
remains eligible for the existing shared-band proof.

### 1C. Two-way joins and branching junctions

Count incident arms at the shared node. A through road meeting one side road
has three arms even when only two ways are present. The simple join repair
requires exactly two incident segments and a near-straight continuation.
Other vertex checks can cover small gaps, but they do not solve the
following reproducible failure.

| Same recorded bridge heatmap, changed comparison geometry | 0.23.3 and local build | Required |
| --- | --- | --- |
| Original approach and bridge | No alert | No alert |
| Add one perpendicular arm on either side at the join | Same 5.36 m false alert returns | No alert on the through road |
| Add both arms at the join | Same alert returns | No alert on the through road |
| Crossing without a shared endpoint | No alert | No invented connection |

Only the first case is the original map. The added roads are controlled
variations. Within 7 m of a multi-arm node in the reviewed scan there was
one remaining confirmed false alert, one alignment case and one accepted
finding. A junction exclusion circle would miss a valid finding.

The proposed extension looks for one route through the junction.

- At a shared node, test plausible incoming and outgoing arm pairs against
  the observed trace before and after the join. Require one continuous,
  finite, advancing explanation with compatible direction where measurable.
  Test the existing 32° continuation limit first. Reject a pair supported
  solely by proximity to the junction point.
- An unused perpendicular arm should not defeat a unique through match.
  A tie, unsupported transition, plausible independent spur or divergence
  leaves the disputed stretch reviewable. Never pool unrelated arms to
  manufacture the minimum length. Bound the work and honour cancellation.
- The current comparison snapshot stores segment coordinates and way IDs.
  Equal coordinates do not prove a shared OSM node. For new cross-way
  recovery, carry verifiable endpoint identity from the frozen OSM input.
  Keep older recordings readable and skip the new inference when identity
  cannot be established. A bridge approach may share a node across a layer
  change. An overpass crossing or coincident but separate nodes do not join.
- Test T, Y, X, shallow forks, sharp bends, three or more ways, split ways
  in both directions, a bridge above another road, and a real missing
  branch leaving each type. Verify that only the explained portion changes.

### 1D. A fringe or an independent path

Use the review scanner's native decoded intensity for the recorded palette.
At several positions along the trace take transverse profiles through both
candidate centres, extending beyond the ends only inside assessed imagery.
Track how the two centres, width, relative strength and intervening dip
change together. Check whether each centre continues independently when
the brighter band turns, widens or tapers. Test a genuine second path that
diverges and rejoins, including one where the on-road trace is weaker.

Require positive evidence of a shared core or a fringe following the same
band without an independent centre before suppressing a finding. A single
valley, weak intensity, straight pixel row, parallelism or absence of a
road candidate is insufficient. A strong trace already on the mapped road
also weighs against a deviation. If the two explanations remain
indistinguishable, preserve the current finding and document the uncertainty.
Compare any lower-priority display idea separately. It cannot count as a
detector improvement. No palette remapping based on one Gray recording.

## 2. Parameter tuning and validation

### Evidence and denominators

The fully reviewed 0.23.3 scan used Gray, all activities, zoom 15, Faint,
5 m minimum and 7 m tolerance. Its **160 rows contained 163 portions**.
The mapper reported 43 rows and authorised counting the remaining 117
as accepted for this scan. Of the 43, 39 were false alerts, three concerned
alignment and one was a deviation comparison with no confirmed verdict.
There were no OSM edits in this session. A repeat in the partial scan is
a consistency check, not an extra labelled case.

The local build removed nine confirmed false rows. Its 151 rows contain
154 unchanged portions, retaining all accepted rows. Of the 30 confirmed
false alerts left, 29 are Missing way and one is a deviation. The earlier
count of 31 predates the extended staircase check.

The offline comparison used 38 replay configurations across 13 private
recordings. The following counts are **additional** to the nine local fixes.
The generated curves test whether a geometric rule could hide a genuine
crossing. They do not measure a field error rate.

| Offline rule | False rows removed | Accepted rows lost | Generated crossings lost out of 252 |
| --- | ---: | ---: | ---: |
| R below 2.5 and 7 m proximity alone | 9 | 2 | Untested |
| Guarded compact and elongated tests, 7 m | 5 | 0 | 68 |
| Same combined tests, 6.5 m | 5 | 0 | 58 |
| Elongated test alone | 3 | 0 | 0 |

The 7 m combined test also hid two distinct unlabelled historical geometries.
The elongated rule changed none of the 36 older configurations. All of these
runs informed design and must be treated as development evidence.

### Tuning protocol

Freeze the input, assessed area, original unsorted detector output, list
order and labels before tuning. Identify a portion by scan, original row
and part plus its ordered geometry and observed-edge flags. Use the
original order only to reconcile reports. After regrouping, compare the
actual stretches. Match repeated reports once. Keep the local evidence
index, hashes, profiles, registration, versions and replay results private.

The internal ledger's companion `review-evidence-2026-12-13.md` identifies
the original review labels, scan numbers, 13 source ZIPs, 38 configurations,
bridge variants and expected output checksums. Verify hashes before replay.
Use recorded road segments as detector input. For topology tests validate
their coordinates and segment indices against the frozen baseline nodes.
The private index is outside Git. If unavailable, recover it from the
original evidence before claiming equivalent results. No previously
unused region is established in this set. A generalisation claim needs an
independent area, reserved before tuning or newly recorded.

**Separate the effects of three controls.** A new installation uses 10 m
minimum, 7 m tolerance and Faint continuous traces. Preserve stored settings
and test the mapper's 5 m minimum as a first-class case. Re-run the detector
at 5, 10, 15 and 25 m with tolerance fixed. The proposed distance trials
use 5, 6, 7, 8 and 9 m tolerance at fixed 5 m and 10 m minima. Test Standard
and Faint separately. Compare the normal search radius with 1.25 and 1.5
times that radius offline, keeping the acceptance distance fixed. If a
wider neighbourhood needs more context, compare only common assessed
coverage and account for any loss of coverage. Do not fetch extra tiles.

**Reproduce the shape experiment.** The previous 26,208 combinations used
the Cartesian product below. These values describe the experiment. The value 1.01 disables the directional arm for valid chords.

| Quantity | Values tried |
| --- | --- |
| Area span ratio R | 1.5, 1.75, 2, 2.25, 2.4, 2.5, 2.6, 2.75, 3, 3.5, 4, 4.5, 5 |
| Chord fraction C | 0.65, 0.70, 0.75, 0.775, 0.80, 0.825, 0.85, 0.90, 1.01 |
| Compact radius in metres | 4, 5, 6, 6.5, 7, 8, 9. Directional distance was half this value. |
| Maximum axis angle | 10°, 15°, 20°, 25°, 30°, 32°, 35°, 40° |
| Minimum projected span in metres | 5, 6, 7, 8 |

In that comparison, eligible compact cases had both ratios below the
cutoffs, direct support throughout, a measured crossing, endpoint distance
greater than W, one endpoint within W/2 of the road and the outline within
the radius. The elongated cases passed both lower bounds and the tests
in 1B. For exact reproduction use the recorded outline flattened at
8 mm, the local native pixel pitch, and the original single-segment
comparison. The screen considered only single-portion Missing way
candidates covered within 10 m by a continuous chain of one mapped way.
The 7 m axis-only comparison measured centreline coverage along that
chain. It did not require a measured crossing. Apply the 20 m cap to both. Use the grid as an offline screen on
cached measurements. Separate the two radii in subsequent tests and check
points just below, on and above each boundary. Never run a parameter sweep
during an interactive scan.

**Test one change at a time.** Compare against both 0.23.3 and the local
candidate, then combine only independently useful rules. Test the road
match, junction extension, displacement classification and shoulder test
separately. For the latter, measure persistence along the trace, movement
of the two centres, dip relative to the weaker peak, and continuity beyond
the candidate. Start from the scanner's existing native profiles. Vary
one quantity around its current value before testing interactions. Keep
the existing decoder and the distinction between Standard and Faint.

Record the local shared-core thresholds as a reference. On a normalised
0–1 profile, the minimum across the band must reach 0.18 and at least
90% of the maximum. Its drop to the brighter of the two outer samples
must reach both 0.15 and 24% of the maximum. Test the plateau fraction
and flank drop independently against broad mapped bands and two distinct
nearby lines. These are shared-band checks, separate from sensitivity
at trace extraction. Any attempt to relax them must retain the competing
line controls.

**Choose for preservation first.** Disqualify settings that lose a known
genuine path, remove a genuine deviation, hide an independent crossing or
reduce assessed coverage to improve the score. Among the survivors, favour
fewer false alerts and correctly classified alignment issues across areas.
Prefer a stable range of neighbouring settings to an isolated optimum.
Record rejected alternatives and conflicting cases. Re-run finalists
through the full Java detector, grouping, recording and list display.

For each trial record the build, inputs, settings, per-rule counts, gained
and lost directly supported metres, class changes and resource use.
Include a control with that rule disabled. Compare one parameter above
and below the chosen value with all others frozen. Treat a result specific
to one image, orientation or threshold boundary as unresolved.

### What counts as evidence

- Keep overlapping views, alternative palettes, scans of the same roads
  and repeated exports together when dividing tuning and validation data.
  Compare held-out geographic groups and freeze the choice before a fresh
  independent field check. Report missing independent evidence explicitly.
  Repeat across Gray, BlueRed, Blue, Hot and Purple where available, and at
  more than one native resolution using generated examples if necessary.
- In the older edited examples, compare road segments before and after each
  edit. Score only new or moved geometry inside assessed coverage. Measure
  recovered length, longest continuous stretch, fragmentation and missed
  length using the [existing field scoring rule](../plans/2026-12-10-g011-rc5-field-detection.md).
  Register once into the map frame. At intervals of at most 1 m require
  distance ≤7 m, angle ≤32° in either direction and positive overlap with
  finite, observed geometry. These scoring limits stay fixed as the scan
  controls vary. Clip at coverage and support boundaries, count each metre
  once and break a continuous run at gaps or changes of portion. Report
  each reference's lost metres and any reduction in longest run, even
  when gains elsewhere compensate. A prior 20 m proximity check on the
  98 edited segments only flagged outputs needing inspection.
  Include faint curves and loops. Report extracted trace coverage separately
  from reported coverage. Inspect every changed finding near an edit.
  Unedited space and unlabelled historical removals remain unknown.
- For generated crossings use radii 2 to 5 m in 0.5 m steps, arcs 100° to
  180° in 10° steps and rotations 0° to 60° in 15° steps. Sample each arc
  in 12 equal angular steps around a centre on the road. Keep curves at
  least 5 m long extending more than 0.5 m to both sides. The reference
  set contains 252 curves at 1.554 m per native pixel with round strokes
  two pixels wide. Also test real trace extraction from generated rasters,
  subpixel shifts, reversed order, broken coverage, stopped roads, forks,
  short diagonal steps and true parallel paths. Geometry-only successes
  do not prove that the scanner found the path.
- Preserve all 117 accepted rows with their real constituent portions and
  reasons. For those rows compare each portion's ordered points, reason
  and observed-edge flags exactly, ignoring row renumbering. A regrouping
  is acceptable only if all original portions remain individually intact,
  mixed findings stay together and unrelated stretches do not join.
  Shortening, reclassifying or splitting a genuine portion fails automatic
  preservation even if part remains. Review such a change against independent
  evidence before revising any expected result. The looser distance test for
  edited examples does not apply to these rows.
- Account for all 39 false alerts, the three alignment cases and the
  unconfirmed comparison separately. Keep the nine established fixes.
  Retain the unconfirmed comparison unchanged pending a verdict. Explain
  each split, merge, boundary change, reclassification, deletion and new
  alert. Moving an error from **Missing way** to **Suspicious deviation**
  is still an error when the road is correct.
- Keep a private comparison table of difficult pairs. Include accepted
  extensions past finite road ends, paths without a shared bright core,
  nearly identical weak bands with opposite verdicts, a horizontal
  pixel-row artefact without a road candidate and the false deviation
  beside a correctly positioned road. A rule cannot depend on a fixture
  ID, way ID, location, row number or the order in which the user reviewed it.
- Track elapsed scan time, peak memory, road comparisons, capacity exits
  and cancellation against identical inputs. Keep existing work limits,
  bounded spatial searches and scan progress. Treat a failed or incomplete
  replay as missing evidence. A successful empty scan over an assessed
  positive scores zero recovery. Compare partial scans only on the common
  assessed ground and report excluded ground and capacity failures.

The target is to clear all confirmed false alerts while retaining genuine
ones. Report residuals honestly if the evidence cannot distinguish them.
The reviewed list permits a count of false alerts among returned results.
It provides no whole-map count of true negatives or missed ways. Use
independently labelled positives and known mapped controls for those tests.
A partial improvement must not be presented as completion of that target.

## 3. Review, diagnostics and feedback

- Keep **Copy debug info** next to **To review** and enabled for one
  inspectable row. One press copies plain multiline text for every displayed
  portion, without an intermediate dialog, trailing whitespace or literal
  backslashes at line endings. On a busy clipboard leave selection intact
  and give a retry message. Check the actual clipboard in docked and floating
  windows. Identify the original scan when edits have made the result stale.
- Keep the existing location, layer, profile, lengths, tolerance, closest
  candidate, angle and edge counts. Distinguish the nearest candidate from
  the road that explained a stretch. Proposed additional diagnostics are
  a stable scan-local row and portion reference, the decision and failed
  check, observed overlap, offset range, length outside tolerance, axis
  spans and reliability, junction alternatives and band evidence. Keep
  the copied summary short and the detailed per-edge evidence in the
  private recording. Mark unavailable measurements explicitly.
- Make the recording workflow easy to find in [Troubleshooting](../../../TROUBLESHOOTING.md#record-a-scan).
  While recording, **Settings & details → Label selected finding…** can
  label the current selection. The mapper can record one verdict as each
  finding is encountered, or apply the same verdict to multiple selected
  rows. Never require preselection of all mistakes. Keep past labels as
  selection changes. Explain the optional OSM way link and the four choices
  for a close enough road, a road needing movement, a missing way and
  another false detection. No map edit is required.
- Preserve the original ordering and assessment history in private
  evidence so a reviewer can resume after a partial pass, reconcile
  duplicate reports and verify the last reviewed row. Record which rows
  were actually assessed when known. **Ignore** and **Done** are progress
  marks. Never infer acceptance from silence without an explicit review
  convention for that scan. Here “resume” means reconstructing progress
  from recorded label events and explicit mapper feedback. The last label
  alone does not establish a completed prefix. No cross-restart JOSM
  review session or automatic assessment of viewed rows is proposed.
  Verify repeated saves while recording, cancellation, export failures,
  a missing previous folder, reopening the panel and restarting JOSM.
- Keep recordings, screenshots with identifying content, mapper edits,
  labels and raw replay outputs private. Use read-only private inputs and
  internal scratch storage. Never include credentials, cookies or signed
  URLs. Public tests use generated or approved public data only.

## Implementation boundaries and open evidence

The proposed designs in sections 1B–1D and the new diagnostic fields
await review. The builder chooses the bounded search structure, tie handling that leaves
ambiguity visible, compatible recording extensions and the smallest useful
diagnostic text. The main integration points are `HighwayGapDetector`,
`ReviewScanInput`, `ReviewScanOptions`, `ReviewFieldRecorder` and
`HighwayReviewDialog`. Preserve the existing review session, status marks,
multi-selection, filters and navigation. No new sensitivity mode, automatic
editing, broad threshold increase or release is part of this design.

The directional rule still needs a production replay. Compact bends,
shoulders and junctions need separate evidence of improvement. Check
transfer to other regions independently. A road-matching
change that passes its preservation checks and removes additional verified
false findings can qualify independently on the development branch, in
the ordinary scan. Retain unsuccessful compact or shoulder rules as
experiments only. Record each unresolved alert and what evidence would
distinguish it. Such a milestone does not close the overall target.
A new 0.23.x release remains on hold pending the maintainer's decision.
