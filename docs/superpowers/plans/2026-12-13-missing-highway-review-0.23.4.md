# Missing Highway Review 0.23.4 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Reduce false missing-way and deviation reports in ordinary scans, preserve genuine paths and publish a verified stable 0.23.4 release while retaining the published 0.23.3 release.

**Architecture:** Keep the existing ridge extractor and frozen comparison input. Test road continuity and junctions on observed edges, then check directionality only on eligible, provisionally grouped rows. Publish one set of decisions to the map, list, point explanation and recording. Compare each change with the frozen baseline before combining it.

**Tech Stack:** Java 17, JOSM 19555, Gradle 9.4.1, JUnit 5, Java2D, Python 3 and the existing private offline replay tools.

**Spec:** [Approved design at 844b6d6](../specs/2026-12-13-missing-highway-review-matching-and-tuning-design.md). Read both documents. The maintainer subsequently chose **0.23.4**. The approved design is unchanged. The maintainer subsequently authorised extending this plan through publication.

## Global Constraints

- Use the internal `codex/missing-highway-shared-band` line. The working detector is `c431ef5`. Preserve the seven local changes since `v0.23.3`, including direct copy, terminal-span and shared-band repairs. Never replace `v0.23.3` (`eb53522`) or its JAR.
- Manual current-view scan only. Use frozen native imagery, registration, active editable-layer highways including hidden and locally edited ways, and assessed masks. Zero extra provider requests. No OSM edits, Undo commands or changes to alignment, authentication or tile acquisition.
- New installs keep 10 m minimum, 7 m sideways tolerance and Faint continuous traces. Keep saved preferences, Standard, existing palette decoders and the 5 m minimum use case. All qualified fixes run by default. No display filter, new mode, automatic widening or runtime tuning.
- Ground distances in metres, native source pixels for resolution, unsigned direction modulo 180°. Gaps add no support. Preserve unknown, partial, capacity and cancellation semantics. Keep 1,000 portions, 120,000 centres, 200,000 roads, 12 million road visits and recording limits. Charge new spatial work to the existing budget.
- Never commit captures, field IDs, hashes of private data, coordinates, labels, credentials, replay outputs or host-specific paths. Read private inputs in place. Put all scratch writes on internal storage. Only generated or approved public cases go to CI.
- Preserve all 117 accepted rows including 120 portions. Clear all 39 confirmed errors as the overall target. Nine already clear locally. Account separately for three alignment cases and retain the one unconfirmed comparison unchanged. Never use a location, label, identifier or list order to make a detector decision. Do not equate fewer rows with success.
- One source writer at a time. Parallelise read-only scoring of frozen builds and independent generated controls. Run a single Gradle test process at a time locally. Keep a single private ledger of revision, JAR hash, commands, results, unresolved cases and next step.

## Review Focus

- A real continuation just past a finite road end must survive, even when the preceding trace hugs the road. Task 2.
- A bridge with a side arm can look like a through road and a separate spur. Preserve the spur and never join vertically separated roads. Task 3.
- An apparent near-parallel trace can be one portion of a mixed row. Skip the entire row and preserve independent crossings. Task 4.
- Dim paths beside saturated bands can resemble noise. Retain independent paths and ambiguous cases even on a single native pixel row. Task 5.
- A mapper may edit, hide the layer, change selection or save twice during review. Never copy or label the wrong scan. Task 6.

---

## File map and execution conventions

Read the private ledger first. Confirm the checkout contains the approved spec and that `git diff v0.23.3..c431ef5` is present. Use these shell variables from that checkout. If the scratch pointers have expired, locate the matching private index and verified inputs before claiming equivalent replay. Continue generated work independently.

```sh
pkg=org.openstreetmap.josm.plugins.wayheatmaptracer
rel=$(printf '%s' "$pkg" | tr . /)
src=src/main/java/$rel
testroot=src/test/java/$rel
s=$src/service/review
u=$testroot/service/review
smoke=src/tools/java/$rel/MissingHighwayGuiSmokeMain.java
d=$(cat "$TMPDIR/g011-band-implementation-path")
index=$d/review-evidence-2026-12-13.md
lab=$d/qualification-0234
jar=$PWD/build/libs/wayheatmaptracer.jar
test -r "$index" || exit 1
host=$(awk -F'`' '/JOSM-Linux-java11-19555.jar/ {print $2; exit}' "$index")
test -f "$host" && test -f "$(dirname "$host")/host-runtime.json" || exit 1
mkdir -p "$lab/references" || exit 1
review_gradle() {
  sh gradlew --offline --no-daemon --max-workers=2 -PvalidationProfile=public \
    -Pjosm19555HostJar="$host" "$@"
}
review_test() { review_gradle test --tests "$pkg.service.review.$1"; }
review_commit() {
  message=$1
  shift
  git add -- "$@" && git diff --cached --check -- "$@" &&
    git commit -m "$message" -- "$@"
}
```

- `$s/HighwayGapDetector.java` owns the private edge, path, raster, road-index and output-budget types. Keep orchestration and access to those types here. Extract only the independent geometry calculations to `$s/FindingGeometry.java`.
- `$s/ReviewScanInput.java`, `ReviewScanSnapshot.java` and `ReviewScanEvidence.java` own identity across capture, raster conversion and private replay. `ReviewArea.java` carries a bounded summary to `ReviewFindingReport.java`. `ReviewDebugSession.java` owns assessments.
- `$u/HighwayGapDetectorTest.java` already contains the private generated `Scene` and `CASE_OPTIONS`. Add scene-based cases there. Use companion tests for pure geometry, capture and reporting. Extend the existing headed smoke, never a second UI harness.
- `$lab` is private, outside Git. Store the frozen control and each variant separately. Reuse `$d/hoof` measurements only after verifying their inputs. Its original scripts assume particular JAR hashes and output paths. Never replace those files, remove their checks or point an unmodified script at a new binary.
- In the test snippets, assertions specify the contract inside the named test. Use existing scene and result accessors. For each red run require the intended failure, not a build environment error. If a baseline already passes an example, keep it as a control and isolate the failing case before editing production code. Commit only qualified changes. If a hypothesis fails preservation, retain the evidence privately and continue the independent tasks.

### Task 1 — Reproduce the reference and establish a loss detector

**Files:** Private only. Read `$index`, `$d/compare.py`, `$d/verify-edited-truth.py`, `$d/hoof/{FieldReplay.java,axes.py,finalgrid.py,report.py}` and `$d/hoof/junction/bridge.py`. Create `$lab/{FieldReplay.java,compare_field.py,test_compare_field.py}` using copies of the existing tools. Reuse the [field scoring contract](2026-12-10-g011-rc5-field-detection.md).

**Interfaces:** `compare_field.py --index FILE --jar JAR --host JOSM --out NEW_DIR --set current|bridge|all` runs the exact JAR and writes a private receipt plus one row per changed portion. `all` includes the 38 indexed configurations. `bridge` adds the controlled variants. `score(reference, observed) -> dict` returns the keys below. Exit nonzero on invalid provenance, unscorable mandatory controls, changed accepted evidence, lost established fixes or coverage regressions.

- [ ] **1.1 Write failing scorer tests.** In `test_compare_field.py`, use generated segments at stations 0–8 and 17–25 m on one reference. Include reversed ordering, a nearby return leg, changed reason, a one-edge deletion, an unavailable mask, an assessed empty scan and a capacity refusal.

```python
# test_disjoint_intervals, test_lost_edge_and_changed_reason, test_empty_vs_refused
assert (score_result["metres"], score_result["longest"]) == (16, 8)
assert changed["accepted_losses"] == 1
assert empty["metres"] == 0 and refused["metres"] is None
```

- [ ] **1.2 Run** `python3 -B -m unittest discover -s "$lab" -p test_compare_field.py`. Confirm a missing scorer or the incorrect pooled distance fails.
- [ ] **1.3 Bind inputs.** Check every archived digest and both reference binaries. Before rebuilding, copy the indexed 0.23.3 and c431ef5 JARs to `$lab/references/0.23.3.jar` and `$lab/references/c431ef5.jar`. Verify each copy and the host against the original index. On resumption use those verified files even if the build path now contains a different JAR. Never overwrite the references. Reuse the pinned Java observer with a new per-run directory, verified class origin and control run without observation. Keep raw and map-frame results separate. Compare category masks geometrically, including holes. Record attempt state, source identity, dimensions, offset, profile, wall time, peak heap-pool sum, visits and capacity reason. Mark unavailable counters explicitly.
- [ ] **1.4 Implement scoring.** Match original scan and ordered direct-edge signatures with multiplicity, independent of list reordering. Preserve reason, flags and every point exactly on accepted portions, keep mixed groups together and flag unrelated merges. Count repeats once. Split changed OSM segments at support, assessment and projection boundaries in intervals ≤1 m. Register once, require ≤7 m distance, ≤32° and positive advancing finite overlap. Credit each reference metre and observed edge at most once. Break the longest run on any gap or portion change. Compare recovered length, longest run, fragmentation and missed length per reference, including faint curves and loops. Inspect every changed result near an edit. Unlabelled ground remains unknown. Track extracted and reported coverage independently. A 20 m proximity screen is only an inspection list.
- [ ] **1.5 Verify.** Repeat 1.2, then run the command below twice with unique output directories, once per reference binary. The original scan has 160 rows and 163 portions. The local scan has 151 and 154, retaining all accepted portions. Expect 29 residual false Missing way rows and one false deviation. Check the partial repeat separately. Verify 13 archives and 38 configurations, including all older changes against the 98 edited segments. Record the original 0.23.3 result as the reference, not as a failure to retain later fixes.

```sh
replay() {
  python3 -B "$lab/compare_field.py" --index "$index" --jar "$1" \
    --host "$host" --out "$lab/$2" --set "$3"
}
for ref in 0.23.3 c431ef5; do
  replay "$lab/references/$ref.jar" "control-$ref" all || exit 1
done
```

- [ ] **1.6 Checkpoint.** Hash the scorer, observer and receipts in the private ledger. For later trials use `replay "$jar" "$trial" current` with a unique trial name for each run, replacing `current` with `bridge` or `all` where specified. Keep a private comparison table of the difficult pairs from spec §2, including weak bands with opposite verdicts. Reserve unseen geography before tuning if available. All 13 existing sessions have informed design. No repository commit for private harness files.

### Task 2 — Follow a finite road through a missed edge and classify the actual displacement

**Files:** Modify `$s/HighwayGapDetector.java` and `$u/HighwayGapDetectorTest.java`. Retain `$u/DirectTerminalSpanTest.java` as a regression suite.

**Interfaces:** Consume `measureRoadOverlap`, `coherentRoad`, `recoverContinuousRoads`, `recoverDirectTerminalSpan`, `recoverSharedBand`, `classifyAlongRoad` and `refineRoadEnds`. Add private `boolean explainRoadBreak(List<RidgeEdge> edges, Evidence[] labels, int start, int end, RoadIndex roads, Raster raster, Area assessed, ReviewScanOptions options)` for a half-open disputed interval, returning true only on an atomic proven match. Reuse the existing `MeasuredPath` and `RidgeEdge.slice` for boundary cuts.

- [ ] **2.1 Write failing scenes.** Use the residual reports to derive a generated advancing 5–8 m staircase with one incompatible pixel on an otherwise mapped road. Include a reversed split segment, a 5 m real extension, an existing road ending within an observed edge, a gap at the cut, a disappearing road core and a competing nearby segment. Run both sensitivities. In `outsideLengthIsClippedBeforeReporting` use a directly measured 10 m linear offset ramp from 5 to 9 m against T = 7 m. The outer 5 m qualifies at 5 m only. Check the cut on ideal measured edges separately from raster quantisation.

```java
// continuousRoadSurvivesOnePixel / outsideLengthIsClippedBeforeReporting
assertTrue(portions(mapped).isEmpty());
assertEquals(5.0, outside.supportedLengthMetres(), 1e-6);
assertEquals(Reason.SUSPICIOUS_DEVIATION, outside.reason());
assertEquals(Reason.MISSING_WAY, extension.reason());
assertTrue(portions(belowMinimum).isEmpty());
```

- [ ] **2.2 Run** `review_test HighwayGapDetectorTest`. Isolate whether the failing stretch lost the road candidate, the overlap, or the boundary fraction. Inspect the specific measured edges.
- [ ] **2.3 Repair association.** Reuse the existing 32° local chord, 6 m comparison overlap and finite endpoints. Search within `T + max(6 m,T)`. Resolve an isolated failed match only with unique advancing projections, directly observed support and the continuous core and flank checks from the approved design. Never copy a neighbour's classification. Retain all c431ef5 strip and ambiguity checks. Bound the new check to a short disputed interval ≤12 m, matching the existing shared-band cap. Use a temporary candidate first.
- [ ] **2.4 Repair classification.** Evaluate continuity before cutting at the distance boundary. Trace the same plausible road across a change in tolerance state without declaring the entire trace missing. Split finite endpoint and lateral transitions exactly, including reversed traversal and a closed seam. Keep a single lookup sample per source edge. A genuinely displaced single line needs enough sustained comparison and measured outside length. A separate path beside a supported road stays missing. Unknown comparison evidence stays unknown. Do not credit unsupported endpoints. Preserve the existing short mapped-run exception.
- [ ] **2.5 Verify** `review_test HighwayGapDetectorTest && review_test DirectTerminalSpanTest && review_gradle jar`, then repeat 1.5 with `--set current` and the new JAR. All controls must survive. Review the three alignment outcomes individually. Classifying a correct road as displaced does not resolve a false alert.
- [ ] **2.6 Commit** `review_commit "Follow finite mapped road support across short trace interruptions" "$s/HighwayGapDetector.java" "$u/HighwayGapDetectorTest.java"` if the change resolves a reproduced defect. Otherwise document the rejected hypothesis and keep only useful passing controls.

### Task 3 — Explain the through route at a junction without losing a real branch

**Files:** Modify `$s/{ReviewScanInput,ReviewScanSnapshot,ReviewScanEvidence,HighwayGapDetector}.java` and `$u/{ReviewScanSnapshotTest,ReviewScanEvidenceTest,HighwayGapDetectorTest}.java`. Extend private `$lab/FieldReplay.java` and copy the bridge variant generator into `$lab`.

**Interfaces:** Append `Optional<EndpointIds> endpoints` to `ReviewScanInput.HighwaySegment`, with nested `ReviewScanInput.EndpointIds(long from, long to)`. Preserve the six-argument constructor as unknown. In the detector add `Optional<RoadHit> joinedEndHit(List<RidgeEdge> edges, int missing, Road incoming, Road outgoing, RoadIndex roads, ReviewScanOptions options)`. Consume the result only after the existing coherence, finite advance and reclassification checks.

- [ ] **3.1 Write failing tests** `branchDoesNotBreakUniqueThroughMatch`, `separateNodesCannotAuthoriseAJunction`, `topologyOnlyEditChangesRevision`, `recordsOptionalEndpointIdentity`. Extend Scene with an endpoint-aware road overload. Keep `ambiguousJoinCannotRescueShortStaircase` unchanged as the unknown-identity case. Add left and right T arms, both arms, Y ties, X, a sharp bend, reversed segments, a genuine departing path and a no-node overpass.

```java
assertTrue(portions(throughWithPerpendicularArm).isEmpty());
assertEquals(Reason.MISSING_WAY, departingSpur.reason());
assertFalse(portions(ambiguousFork).isEmpty());
assertFalse(portions(coincidentButSeparate).isEmpty());
assertNotEquals(beforeRevision, afterNodeReplacement);
```

- [ ] **3.2 Run** `review_test HighwayGapDetectorTest` and the bridge replay. Confirm the original/control crossing are clear and all three synthetic branch additions restore the original 5.36 m false alert on c431ef5.
- [ ] **3.3 Carry topology.** Copy the two node unique IDs under the existing dataset lock, preserve them through raster registration and revision hashing and write optional paired `fromNodeId` and `toNodeId` in comparison-highways.json. Include local negative IDs. Unavailable identity stays empty. For legacy private replays add an explicit topology-enriched run only after validating frozen way, index, endpoint coordinates and registration against unchanged baseline nodes. Preserve the unmodified legacy run. Attach synthetic arms to the verified join ID only for connected variants.
- [ ] **3.4 Select a pair.** Keep the current simple-join behaviour for older snapshots. Check known endpoint IDs in `sharedVertex`, `vertexHit` and `terminalContinuation` so coincident but distinct nodes cannot authorise a join. For more arms require matching identity and exactly one pair advancing through the same vertex with compatible approach and departure and ≤32° change. Test each side against the observed stations and finite projections. Exclude an unused orthogonal arm from that pair alone. Fail closed on a second explanation, incomplete topology, turn away, sustained branch or reversal. Charge each visit, stop on a second valid pair, never enumerate paths through the network.
- [ ] **3.5 Verify** `review_gradle test --tests "$pkg.service.review.*" jar` and repeat 1.5 for `bridge` and `current`. All five enriched bridge variants should be clear, including the no-node crossing without any invented join. The real independent branch must remain. Compare native and legacy topology receipts separately.
- [ ] **3.6 Commit** the seven Java files with `review_commit "Recognise a unique mapped continuation through branching junctions" "$s/ReviewScanInput.java" "$s/ReviewScanSnapshot.java" "$s/ReviewScanEvidence.java" "$s/HighwayGapDetector.java" "$u/ReviewScanSnapshotTest.java" "$u/ReviewScanEvidenceTest.java" "$u/HighwayGapDetectorTest.java"`. Keep the original synthetic reproducer and private results out of Git.

### Task 4 — Test whole-finding direction without suppressing compact crossings

**Files:** Create `$s/FindingGeometry.java` and `$u/FindingGeometryTest.java`. Modify `$s/HighwayGapDetector.java` and `$u/HighwayGapDetectorTest.java`. Reproduce the shape experiment privately from `$d/hoof/{axes.py,sweep.py,finalstudy.py,checks.py,fold.py,finalgrid.py,stress-final.py}`.

**Interfaces:** Package-private `FindingGeometry` with nested `record Axes(double ux, double uy, double length, double width, double chordFraction)` and `static Optional<Axes> measure(Area metricFootprint, List<Point2D.Double> metricCentreline)`. In the detector add `Optional<Road> directionalMatch(PendingPortion part, FindingGeometry.Axes axes, RoadIndex roads, Raster raster, Area assessed, ReviewScanOptions options)`. Use the source edge list by identity and its half-open indices to reconcile a pending portion to its measured run.

- [ ] **4.1 Write failing geometry and detector tests.** Include a translated rotated rectangle with a hole, the same reversed line, a square, zero length and a clipped footprint. Add `onlySingleOpenMissingRowCanBeExplained` with a near-road portion grouped with a deviation, two missing portions, a clipped arm and an independent path. For a directly observed pixel wobble on a mapped road require agreement across results, point lookup and recording.

```java
// axesUseAreaAndPerpendicularSpan / onlySingleOpenMissingRowCanBeExplained
assertEquals(2.5, axes.length() / axes.width(), 1e-6);
assertEquals(1.0, Math.abs(axes.ux()*reverse.ux() + axes.uy()*reverse.uy()), 1e-6);
assertTrue(FindingGeometry.measure(new Area(), points).isEmpty());
assertEquals(2, mixed.areas().get(0).portions().size());
assertEquals(RidgeDecision.MATCHED, wobble.ridges().nearest(lon, lat).orElseThrow().decision());
assertEquals(1, observed.stream().filter(e -> e.from().equals(first)).count());
```

- [ ] **4.2 Run** `review_test FindingGeometryTest` and `review_test HighwayGapDetectorTest`. First expect the missing geometry API and a retained false alert in the isolated wobble case. Keep the existing mapped-road staircase and true crossing controls.
- [ ] **4.3 Implement geometry.** Use the unstretched scan footprint and centreline in the same ground-metre frame, translated to a nearby origin. Flatten at 0.008 m. Sum signed polygon area and first and second moments for every ring. Use `0.5 * atan2(2*covXY, varX-varY)`, measure full projected extents along the resulting axis and perpendicular, swap if needed. Return empty for nonfinite, zero or numerically indeterminate geometry. Compute chord fraction on the open centreline. Never derive direction from viewport zoom, an endpoint pixel or the longest edge alone.
- [ ] **4.4 Reproduce the offline rule first.** On the indexed c431ef5 output reproduce R ≥2.5, C ≥0.80, maximum 20 m centreline, angle ≤30°, projected span ≥6 m, maximum offset ≤3.5 m, all projections inside one finite road. Require an actual observed edge intersection and ≤0.5 native pixel excursion on the smaller side. Check that the prior directional-only screen selects exactly three additional false rows and no accepted, comparison, older or generated arc controls. Any mismatch needs reconciliation before integration.
- [ ] **4.5 Reconcile grouping.** Move the existing `groupAreas` call inside `compare` after the original capacity decision and footprint creation. Save the unclipped-vs-assessed flag before intersection. Map retained SupportedPortion instances to their pending ranges by identity. Freeze grouped membership once. Only one open, unclipped Missing way portion in the entire grouped row can qualify. Skip mixed and multipart rows and capacity-excluded evidence. Preserve ordering, accounting and the existing unknown masks. Never refill a budget slot after recovery.
- [ ] **4.6 Apply the qualified test.** Search the existing index for the unique finite segment minimising maximum centreline distance, with direction-independent forward progress. Cap offset at `min(T / 2, 3.5 m)`. Retain the independent path, competing road, genuine crossing and coverage vetoes in the design. For an explained portion update its edge witnesses and measured decision, then drop just that provisional row. Emit `recordRuns(shortRuns, …)` followed by `recordRuns(runs, …)` once each after decisions. Preserve all unaffected runs, including capacity exclusions, and observer order. No second grouping or UI filtering. Test identical observer-on and observer-off decisions.
- [ ] **4.7 Verify** `review_gradle test --tests "$pkg.service.review.*" jar` and Task 1.5 on all configurations. Track exact differences from the offline three. Check the original 252 arcs, real raster extraction, rotated and shifted variants and both pitches. Do not waive a missing positive because the net count improved. If unqualified, withhold this production change.
- [ ] **4.8 Commit** `review_commit "Check sustained direction on individually grouped missing traces" "$s/FindingGeometry.java" "$u/FindingGeometryTest.java" "$s/HighwayGapDetector.java" "$u/HighwayGapDetectorTest.java"` only with a demonstrated gain. Keep geometry-only experiments private if unused.

### Task 5 — Distinguish shared shoulders from independent weak paths and tune parameters

**Files:** Private `$lab/tune.py`, `$lab/test_tune.py`, `$lab/FieldReplay.java`. For a qualified trial modify `$s/HighwayGapDetector.java` and `$u/HighwayGapDetectorTest.java`. Leave `ReviewPalette.java`, `ReviewScanOptions.java` and preference defaults unchanged.

**Interfaces:** `tune.py --index FILE --trials DIR --out NEW_DIR --mode reproduce|explore|validate` reads named, versioned receipts from the trial directory. `rank(trials) -> list` rejects losses before sorting improvements. If independent evidence qualifies, add detector-private `boolean followsSameBand(List<RidgeEdge> edges, int start, int end, Raster raster, Area assessed, ReviewScanOptions options, ComparisonWork work)` for one ordered half-open interval. No user-accessible experiment switch.

- [ ] **5.1 Pin the false-positive trap.** In `test_tune.py` assert the following from the frozen shape inputs. Generate the 252 crossings exactly as specified in section 2. Add `shoulderNeedsSustainedCommonCentre` and `independentWeakPathSurvivesTwoStrongFlanks` in the Java scene suite. Include a taper, a turning road, rejoining paths, a weaker on-road ridge, a horizontal weak pixel row, a nearby road with a correct centre and a missing flank.

```python
# test_reproduce_shape_controls, test_preservation_precedes_count
assert len(grid) == 26208 and len(arcs) == 252
assert (plain.accepted_lost, combined.arcs_lost, tighter.arcs_lost) == (2, 68, 58)
assert (directional.false_removed, directional.arcs_lost) == (3, 0)
assert rank([combined, tighter, directional]) == [directional]
```

```java
assertTrue(portions(provenFringe).isEmpty());
assertEquals(Reason.MISSING_WAY, distinctPath.reason());
assertEquals(Reason.SUSPICIOUS_DEVIATION, realDisplacement.reason());
assertEquals(beforeUnknown, afterUnknown);
```

- [ ] **5.2 Run** `python3 -B -m unittest discover -s "$lab" -p test_tune.py` and `review_test HighwayGapDetectorTest`. Confirm the scorer rejects the wrong ranking and identify exactly where a true fringe survives. Keep unproved cases out of production changes.
- [ ] **5.3 Reproduce and separate the trials.** Use the exact five-dimensional grid in spec §2 on cached features. Record maximum perpendicular offset, projected span, shape ratio, chord fraction and measured contact. Compare the axis-only position rule, guarded compact rule, directional-only rule and both combined. For compact shapes compare the complete footprint, endpoint distances, contact and loop enclosure. Also test net turn ≥90° with C <0.80, low R and low C separately. As negative controls, reproduce the frozen 8 m list cutoff losing 47 accepted missing portions alongside 31 false ones and count the alignment issues a half-near-road display filter would hide. Neither filter counts as a detector improvement. Split the compact and directional radii for follow-up trials. Position alone cannot suppress a compact bend in production.
- [ ] **5.4 Test real scan controls.** Use 5/10/15/25 m minima at T = 7 m, then T = 5/6/7/8/9 m at fixed 5 and 10 m minima. Cross both sensitivities. In an isolated offline build test 1, 1.25 and 1.5 times the search radius with T held fixed. Recompute required comparison support for each trial, use only frozen available coverage and report every exclusion. A missing halo is unavailable evidence. Deduplicate identical configurations. Cache feature comparisons, use at most two isolated replay workers, then run full Java scans for the finalists. Do not use a length-only filter to estimate actual scan results.
- [ ] **5.5 Test longitudinal evidence.** Sample cross-sections along directly supported intervals at no more than half-native-pixel spacing. Check independent continuation just beyond both ends where assessed imagery permits it. Compare both centres, widths, weaker-peak dip and persistence as the brighter band changes. Check both observed flanks and the whole strip. Start at the current shared-core floor 0.18, flat fraction 0.90 and flank drop `max(0.15, 0.24 * peak)`. Vary the flat fraction alone at 0.85/0.90/0.95 and the relative drop alone at 0.20/0.24/0.28. Keep the absolute floor and drop fixed. These trial neighbours are planning choices. Test any interaction only if needed. Compare against keeping the existing rule unchanged.
- [ ] **5.6 Qualify separately.** Require positive shared-band evidence at every used station, finite coverage, an independently supported mapped road and no persistent second centre. Retain the current decision on contradictory or indistinguishable profiles. A correct mapped road plus a proven fringe must not become a deviation. Never treat “no road candidate” or “weak and parallel” as proof. A compact-arm proposal must additionally pass all curved controls with independent evidence. Withhold unproven rules, including a shoulder variant with no discriminating evidence.
- [ ] **5.7 Validate and decide.** Run each mode of `tune.py` in order with separate output directories and repeat the Python and Java tests. Group overlapping geography, palettes and repeated exports together. Compare rule-off, rule-only and combined builds. Prefer settings stable one step either side. Report gains and losses by region, palette, native pitch, label and severity. Freeze JAR and settings before independent geography. If unavailable, record that limitation and continue local qualification without claiming generalisation. Use generated fixtures for missing resolutions. No changes to the user defaults. Run this command once per stage with `mode` set to `reproduce`, `explore` and `validate` respectively, checking the result before advancing.

```sh
python3 -B "$lab/tune.py" --index "$index" --trials "$lab" \
  --mode "$mode" --out "$lab/tuning-$mode"
```
- [ ] **5.8 Checkpoint.** If the change passes Task 1.5 and new controls, run `review_commit "Distinguish a measured road fringe from an independent path" "$s/HighwayGapDetector.java" "$u/HighwayGapDetectorTest.java"`. Otherwise retain the rejected-trial table privately. Keep speculative reproductions in the private harness until a fix is demonstrated. Never disable, remove or weaken a regression to get green.

### Task 6 — Make every assessment and copied report traceable

**Files:** Modify `$s/{ReviewArea,HighwayGapDetector,ReviewScanEvidence,ReviewFindingReport,HighwayReviewController,ReviewDebugSession}.java`, `$u/{HighwayReviewControllerTest,ReviewScanEvidenceTest,ReviewDebugSessionTest}.java`, `$smoke` and `TROUBLESHOOTING.md`. Check `$s/ReviewRasterRegistration.java`, `$src/ReviewFieldRecorder.java`, `$src/ui/HighwayReviewDialog.java` and `$testroot/ui/HighwayReviewDialogTest.java` before editing. Carry forward existing working UI.

**Interfaces:** Extend `ReviewArea.RoadComparison` with `Optional<DecisionSummary> decision`, preserving the existing five-argument constructor. Add nested `ReviewArea.DecisionSummary(int originalRow, int originalPart, String rule, OptionalLong explainingWay, OptionalDouble observedOverlapMetres, OptionalDouble outsideMetres, OptionalDouble minOffsetMetres, OptionalDouble maxOffsetMetres)`. Restrict rule text to fixed reason codes. Keep unavailable values empty. Add `ReviewFindingReport.format(Row, Context, ScanState, boolean stale)` and keep the three-argument call compatible.

- [ ] **6.1 Write failing tests** `reportUsesFrozenRunAfterEdit`, `labelHistorySurvivesRepeatedSaves`, `mixedAndClippedReportsKeepSourceIndices` and `copyAllPartsBeyondTwelve`. Include delayed scan replacement and status-filter changes. Test additive recording data against an older reading path.

```java
assertTrue(report.contains("Original scan"));
assertTrue(report.contains("13. MISSING_WAY"));
assertFalse(report.contains("\\"));
assertEquals(report.stripTrailing(), report);
assertEquals(List.of(1, 1, 2), annotationScanIds);
assertEquals(originalPart, clippedPart);
```

- [ ] **6.2 Run** `review_gradle test --tests "$pkg.service.review.*" --tests "$pkg.ui.HighwayReviewDialogTest"`. Verify the current 12-part omission and absent source references. Do not repeat the already working one-click copy rewrite.
- [ ] **6.3 Bind measurements once.** Assign one-based source ordinals on the final grouped native result before filtering. Keep each original comparison through map registration and display clipping. Record nearest candidate separately from explaining road, rule or failed check, directly observed overlap, offset range, length outside tolerance, axis spans and stability, junction alternatives and band evidence where measured. Carry bounded typed per-edge details from classification to `RidgeNotes.capture` and the private evidence writer. Preserve the existing CSV columns and legacy constructors. Use optional additive detail records keyed by scan and original edge ordinal, including suppressed decisions. Reuse existing recording byte budgets and truncation reporting. No invented measurements or second road search.
- [ ] **6.4 Preserve review context.** Use the published snapshot's identity and stale state in `findingReport`. Render all displayed portions in compact plain text, removing the 12-part omission while respecting the scan's portion bound. A busy clipboard must preserve selection and show a retry message. Retain original scan/row/part references on each label alongside the existing area key. A change of dataset, published scan or selection during confirmation aborts labelling, even on a reused key. Never infer a completed prefix from the last label.
- [ ] **6.5 Exercise the UI.** Extend the headed smoke with one-by-one and same-verdict multi-row recording, the optional OSM link, all four verdicts, mixed findings, repeated saves, cancellation, an invalid previous folder and open/closed and docked/floating restoration. Check clipboard text after editing and hiding imagery. Check multi-selection, type and viewport filters, Keep zoom and Previous/Next. Inspect labels after a rescan. Repeat the restoration and clipboard checks after restarting JOSM. Keep Ignore and Done separate from evidence. Document reconstruction from labels and explicit feedback only. No cross-restart review restoration.
- [ ] **6.6 Verify** the 6.2 suites and `review_gradle jar`, then with a real or isolated virtual display run `review_gradle missingHighwayGuiSmoke -PpublicCandidateJar="$jar"`. Require successful JUnit and `build/reports/missing-highway-gui-smoke/summary.json` for the supplied JAR. Confirm no request, map mutation, credential leakage or false success on a failed export.
- [ ] **6.7 Commit** only changed files from the Task 6 list. Add explicit paths for any modified recording or dialog code and its tests to this command.

```sh
review_commit "Keep scan decisions and assessment history traceable from copied reports" \
  "$s/ReviewArea.java" "$s/HighwayGapDetector.java" "$s/ReviewScanEvidence.java" \
  "$s/ReviewFindingReport.java" "$s/HighwayReviewController.java" "$s/ReviewDebugSession.java" \
  "$u/HighwayReviewControllerTest.java" "$u/ReviewScanEvidenceTest.java" \
  "$u/ReviewDebugSessionTest.java" "$smoke" TROUBLESHOOTING.md
```

### Task 7 — Qualify the combined changes for 0.23.4

**Files:** Prepare `gradle.properties`, `release-notes/0.23.4.md`, `USER-GUIDE.md`, `SETTINGS.md`, `TROUBLESHOOTING.md` and `README.md` where applicable. Use existing `.github/workflows/build.yml`, `scripts/ci/rc-qualification.py` and `scripts/run-validation.py` unchanged.

**Interfaces:** Task 1 comparison command, Task 5 trial table, Task 6 headed smoke. Produce a private qualification receipt tied to one commit and one JAR digest.

- [ ] **7.1 Audit the combined result.** Run `git diff --check v0.23.3 HEAD`, inspect every change from the tag and verify all controls in the spec. Record any unqualified rules separately. Compare the original and final list by cause, including row splits, mergers, new alerts and reclassifications. Do not extrapolate whole-map true negatives or missed ways from a review of returned results. Any lost genuine finding, unexplained coverage change, broken workflow or silently dropped evidence blocks qualification. Leave partial successes on the development branch. Do not claim all false alarms resolved until all 39 are accounted for as resolved.
- [ ] **7.2 Check release identity before changing metadata.** `test "$(git rev-parse 'v0.23.3^{}')" = eb53522a440ac6a852f23cd9315f7d31087ffbd7` must succeed. Verify the untouched 0.23.3 JAR SHA-256 from the private receipt. `grep -Fx 'version=0.23.4' gradle.properties` should fail before preparation. Check for an existing 0.23.4 tag or release before reserving that name.
- [ ] **7.3 Prepare the local candidate.** Set `version=0.23.4`, use the actual candidate date for `pluginDate` and write notes for qualified behaviour only. Retain Java 17, JOSM 19555, licence, icon and versioned links. State the 10 m/7 m/Faint defaults, 5 m testing caveat and known residuals. Update affected guide passages. Use `review_commit "Prepare WayHeatmapTracer 0.23.4" gradle.properties release-notes/0.23.4.md USER-GUIDE.md SETTINGS.md TROUBLESHOOTING.md README.md` with only the changed paths. No version edits to historical notes or receipts.
- [ ] **7.4 Verify exact source and artifact.** Run the commands below. Expect zero failures, no regression in existing limits, a 0.23.4 manifest, successful headed receipt and matching private case accounting. Compare like-for-like wall time, visits, heap, cancellations, exclusions and assessed coverage with both controls. Include attempts yielding no findings. Investigate outliers before making performance claims.

```sh
git diff --check v0.23.3 HEAD
python3 -m pytest -q scripts/tests
python3 scripts/validate-sampling-scale.py --pretty
review_gradle test jar
unzip -p "$jar" META-INF/MANIFEST.MF | tr -d '\r' | grep -Fx 'Plugin-Version: 0.23.4'
review_gradle missingHighwayGuiSmoke -PpublicCandidateJar="$jar"
sha256sum "$jar"
git status --short --branch
```

- [ ] **7.5 Replay the candidate** with Task 1.5 `current`, `bridge` and `all` and the frozen held-out assessment when available. Run one independent completion review on the combined delta. A failed trial must not erase the nine existing fixes. Report how many false alerts remain by cause, what happened to the three alignment rows and whether all positives remain. Record any field evidence still needed.
- [ ] **7.6 Qualify the exact candidate on GitHub.** Confirm the remote version is unused, audit the full source delta and push the frozen commit to `codex/rc-qualification-0.23.4`. Start the existing parallel public Build qualification while local private verification continues. Require all candidate checks, including the full sharded JUnit suite, the headed checks and the existing Legacy timing gates. The successful exact-commit JUnit shards satisfy the broad Java test gate. Download the qualified JAR and evidence, and run `GITHUB_SHA="$sha" GITHUB_REF_NAME=v0.23.4 python3 scripts/ci/rc-qualification.py verify-tag "$qualified" "$run" "$attempt"` from the exact clean commit. Repeat private qualification locally on the exact downloaded JAR. Keep private captures, labels and replay outputs local.
- [ ] **7.7 Publish the stable release.** After all public and private qualification passes, create and push the annotated `v0.23.4` tag on the qualified commit. Verify the remote tag's peeled commit and keep the previous stable release intact. Publish a non-draft, non-prerelease GitHub release with the qualified `wayheatmaptracer.jar` and committed release notes. The stable-tag rebuild can run alongside public asset verification, following the approved stable release order. Never move a conflicting tag or replace an existing release asset.
- [ ] **7.8 Verify distribution.** Download the published JAR into a fresh directory, compare its bytes to the qualified artifact and verify version and JOSM compatibility metadata. Verify the stable-tag rebuild and its JAR digest. Fast-forward the public default branch only after checking ancestry, and verify clean JOSM installation and the update from 0.23.3 through the published plugin source. Record the exact commit, candidate and tag runs, digests, public download URL, install/update results and known residuals in the release receipt.
