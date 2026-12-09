# Missing-highway review implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a mapper prepare imagery, manually scan the downloaded OSM area, and review or mark geographic areas from a JOSM side panel.

**Architecture:** A shared managed tile source supplies display, tracing, and preparation. A separate read-only scanner uses a frozen local image and OSM snapshot. The review panel owns the manual scan lifecycle and keeps geographic decisions in a local store.

**Tech Stack:** Java 17, JOSM 19555, Swing, the existing managed tile coordinator, Gradle, JUnit 5, and GitHub Actions for public verification.

**Spec:** [Approved missing-highway review design](../specs/2026-12-06-missing-highway-review-design.md) at `24e59a29`.

The maintainer's 2026-12-09 approval separates optional preparation from
a single immediate local scan. The [independent local scan plan](2026-12-09-g011-independent-local-scan.md)
supersedes the pending-scan and covered-only action steps in Tasks 6 and
7. Other verification and live qualification requirements remain in force.

## Global constraints

- Use `96497d2a` (published RC23 source) as the verified planning baseline. At execution, confirm the maintainer's current integration base and start in an isolated worktree. Carry the two design commits and this plan across if absent. The primary checkout contains unrelated edits.
- Scan only after an explicit mapper request. Preparation, panning, refreshing imagery, and finishing a previous scan cannot create a new scan request. Both operations leave OSM data and Undo history untouched.
- Scope follows the active layer's downloaded union and its holes. Keep unavailable imagery, insufficient OSM context, and assessed empty imagery distinguishable. Use ground metres for both user settings.
- Preserve Legacy behavior, ordinary managed A/B tracing and replay, current opacity and capture semantics, and focused foreground access. Keep full existing public qualification gates. This plan carries no release authorization.
- Keep real fixture inputs local. Bind source capabilities independently for local analysis, geographic status retention, and background acquisition. Live production availability needs a usable authorized source. The core, UI and scheduler can be verified against local and synthetic inputs while that remains open. The implementation must not infer new Strava permissions from existing visualization access.
- Use the existing Gradle wrapper. Focused commands below use `sh gradlew --no-daemon test -PvalidationProfile=public --tests '*ClassName'`. Use the pinned local JOSM 19555 host option documented in `build.gradle.kts` where needed.

## Review focus

1. One displaced line with a missing tile over its mapped counterpart waits for evidence. Authentic empty imagery gives a deviation, while a separate on-road line changes the classification.
2. A fully mapped switchback with two parallel legs in one OSM way yields zero findings after reversing or splitting the way.
3. A narrow ridge survives the tile health check. A cache miss in the scanner causes zero transport or cache deletion.
4. Reopening overlapping old and new marks survives restart. A short newly exposed tip or an assessed former hole stays visible beyond a marked area.
5. A late shorter provider deadline, a pan, or a source settings refresh cannot shorten the applicable pause. Unavailable disk storage cannot produce a ready area or a download loop.

## File map and shared contracts

All Java paths below use `src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/` unless prefixed `test/`. A `test/` path uses the same package under `src/test/java/`. New transient scan and geometry services live in `service/review/`. Existing trace engines remain outside the new detector.

- `tile/PreparedTile.java` and `tile/TileFetchCoordinator.java` expose a local-only `Optional<PreparedTile> readPrepared(ManagedTileGeneration, ManagedTileAddress, CancellationToken)`. The value has address, generation, content SHA-256, and bounded original PNG bytes. `PreparedTile` owns the bytes. No mutable image or buffer is shared across consumers.
- `service/review/ReviewScanInput.java` defines immutable nested records `FeatureScope`, `Footprint`, `TileIdentity`, and `HighwaySegment`. `FeatureScope` is provider, heatmap series and activity. Scan identity separately includes generation, palette, zoom and tile content. Geographic footprints preserve disjoint components and holes and provide defensive geometry copies.
- `service/review/ReviewScanSnapshot.java` captures `ReviewScanInput capture(OsmDataLayer, ScanSource, ReviewScanOptions, PreparedRasterReader, CancellationToken)`. `ScanSource` is the credential-free active descriptor in `ReviewScanInput`. The input contains the downloaded and assessable masks, frozen highway segments, eligible address set, tile manifest, missing requirements and layer/data revision. The typed mask reports unknown imagery separately from unknown OSM context.
- `service/review/ReviewScanOptions.java` defines the two positive finite metre settings. `service/review/HighwayGapDetector.java` exposes `ReviewScanResult detect(ReviewScanInput, PreparedRasterReader, CancellationToken)` with findings and final coverage by reason. `PreparedRasterReader`, in the same package, exposes `Optional<TileIdentity> identify(ScanSource, ManagedTileAddress, CancellationToken)` and `Optional<BufferedImage> read(TileIdentity, CancellationToken)` with a detached image of the identified version. Use existing tile address types, no dependency on the live coordinator. A missing or mismatched tile cannot replace the captured version. `ReviewArea` carries its immutable footprint, supported portions and one or both reason labels.
- `service/review/ReviewAreaStore.java` owns `mark(FeatureScope, Footprint, ReviewStatus)`, `view()`, `previewClear(Optional<Footprint>)` and `confirmClear(ResetPreview)`. An empty optional means global reset. The immutable view contains a revision, all saved marks including dormant ones, and `segments(FeatureScope, Footprint)` for effective status portions. `ResetPreview` binds operation scope, affected count and store revision. Confirmation either applies that exact scope atomically or returns stale for a new preview. `TO_REVIEW` reopens the marked area without restoring older overlapping decisions. Store I/O runs on one serialized worker.
- `service/review/ReviewTilePreparation.java` exposes `start(PreparationInput)`, `viewportChanged(ViewportPriority)`, `cancel()`, `snapshot()`, and `subscribe(Consumer<PreparationSnapshot>)` returning an `AutoCloseable` subscription. Its nested input and result types bind layer, exact footprint, source, eligible addresses, limits and status. The snapshot identifies readable tiles, uncovered addresses and pause or refusal reasons.
- `service/review/HighwayReviewController.java` owns `prepareImagery()`, `requestScan(boolean coveredOnly)`, `cancelScan()`, `select(AreaKey)`, `navigate(int direction)`, `markSelected(ReviewStatus)` and confirmation of area/global resets. Its immutable view contains stable row handles and exact footprints, including saved decisions absent from the current scan. `ui/HighwayReviewDialog.java` renders this view and uses callbacks. It keeps no independent copy of status decisions.

## Execution ownership and dependencies

Sol 6.2 medium owns the integration branch, shared interface decisions and
`docs/superpowers/plans/2026-12-06-missing-highway-execution.md` as the
single execution ledger. Each packet identifies its exact base, files,
non-goals, tests and evidence. Pin the model and effort. Use one writer per
separate worktree and build directory. Keep normally two implementation
lanes, and at most three active children including an independent reviewer.
Do not delegate recursively.

| Work | May start after | Ownership and integration evidence |
| --- | --- | --- |
| 1 shared tiles and 2 snapshot | Verified base | Independent. Task 1 owns display and tile code. Task 2 uses a fake reader and owns only the detached scan contract. |
| 3 detector and 4 status | Task 2 contract lands | Independent. Task 3 uses a fake raster, Task 4 hand-built geographic areas. Run their composition test after merging both. |
| 5 preparation and provider limits | Tasks 1 and 2 land | Own the live tile files after Task 1. It can run alongside the detector or status work. Task 1 and Task 5 never edit the coordinator concurrently. |
| 6 integration and panel | Tasks 1–5 merge | Controller owns live adapters and integration. A bounded UI worker may use an already-landed view contract and a fake controller, on disjoint files. |
| 7 qualification | Task 6 merges | Freeze and commit the candidate harness before hosted tests. The validation ledger may subsequently record results without changing the tested runtime. |

Route bounded snapshot, persistence and Swing work to Terra medium, or
Luna where the tests and interfaces make the work mechanical. Use Sol high
for the tile/rate-limit changes or ridge matching if the failure case
requires coupled reasoning. Keep one independent review of the shared tile
and provider changes before wiring them live and one final integration
audit. Reuse the first review in the final audit unless shared behavior
changes. Sol medium integrates and closes each gate. Escalate after two
evidence-producing attempts at an unresolved technical issue, or sooner
for a serious correctness risk. Source permission and host or service
outages use the existing blocker procedure. They do not justify replacing
a meaningful test or escalating the model alone. Record completed checks
and the next dependency at each merge. Keep focused tests in the task
worktrees and use hosted CI for the integrated public suite. Avoid
concurrent heavy validation jobs on the tablet.

## Task 1: Share original tiles and prove local-only reads

**Files:** Create `tile/PreparedTile.java`. Modify `tile/TileFetchCoordinator.java`, `tile/ManagedTileCache.java`, `tile/TileDecoderClassifier.java`, `tile/TilePurpose.java`, `imagery/ManagedHeatmapLayer.java`, and `imagery/ManagedImageryService.java`. Test `test/tile/PreparedTileSourceTest.java` and `test/imagery/ManagedHeatmapLayerTest.java`. Task 1 owns any typed transport outcome needed by the adapter.

- [ ] Write `ordinaryDisplayAndPreparationShareOneOriginalPng`, `localReadNeverStartsOrJoinsTransportAndKeepsCachedDataDuringPause`, and `narrowRidgeBlankAndDisplayPlaceholderRemainDistinct`. Use a fake transport and original fixture bytes. Check a pixel between the current eight-pixel health samples, successful transport followed by a failed disk commit, and a replacement at the same address.
- [ ] Write `managedDisplaySettlesEachJobOnceAndRejectsAStaleCompletion`. Cover a fresh settings generation, cancellation, layer destruction and native callback threading. A confirmed spatial no-tile response can yield display transparency. A generic 404, authentication failure or failed decode cannot. An ordinary cold-disk hit must still load for display and tracing during a network pause.
- [ ] Run `PreparedTileSourceTest` and `ManagedHeatmapLayerTest`. Record that the shared-content and scan-only contracts fail on RC23.
- [ ] Implement `readPrepared` for worker-thread use before network circuit handling, without calling `fetch` or evicting an entry on refusal. The managed layer factory binds one immutable source and runtime to the asynchronous JOSM loader. Give display and preparation separate priorities with the same ordinary fetch identity. Keep forced probes separate. No fallback to a second remote tile loader. Preserve one completion per accepted host submission, source epochs, JOSM rendering, and the typed spatial no-tile distinction.
- [ ] Check both display and managed tracing for local data before applying remote backoff. Report readiness only after the recorded original can be read through the scanner API or retained in a bounded pinned snapshot. A memory response following a failed disk commit does not establish durable preparation. Keep the managed tracer's existing source zoom and mapping.
- [ ] Re-run both suites plus `TileAcquisitionFoundationTest`, `SelectedSourceHealthProbeTest`, `TileCoordinatorCancellationTest` and `RidgeTrackerTest`. Require exact byte reuse, zero scanner transport and existing capture behavior.
- [ ] Stage the task files only and commit `Share prepared heatmap tiles with the managed display`.

## Task 2: Capture downloaded coverage and freeze scan inputs

**Files:** Create `service/review/ReviewScanInput.java`, `ReviewScanSnapshot.java`, `ReviewScanOptions.java`, and `PreparedRasterReader.java` in that package. Test `test/service/review/ReviewScanSnapshotTest.java`.

- [ ] Write `clipsToDownloadUnionWithHolesAndSeparateIslands`, `keepsKnownMissingRoadContextOutOfAssessment`, and `readsOnlyTheBoundTileContent`. Assert the snapshot includes local highway edits and filtered-out live ways, excludes deleted ways as matches, and preserves relevant incomplete geometry as uncertainty. Use two tile versions at the same address to exercise pinned bytes or typed refusal. Panning, a presentation filter and an unrelated tile arrival must not alter the captured scope.
- [ ] Run `ReviewScanSnapshotTest` and record the missing snapshot/coverage contract.
- [ ] Implement `ReviewScanSnapshot.capture` against a fake `PreparedRasterReader` for this task. Copy the dataset under a short read lock and release it before inspecting files or doing geometry work. Clip to JOSM's union, and enumerate a bounded set of intersecting authorized addresses by component. A display filter changes visibility. A filtered import with unknown road completeness or relevant incomplete geometry makes the affected area unassessed. A required halo outside available authorized coverage also leaves a margin unassessed. Process only an identified tile version. An authentic blank remains usable coverage.
- [ ] Re-run `ReviewScanSnapshotTest` and `V022CoordinateFrameTest`. Assert complete, partial and unavailable cases, including a large sparse footprint that stays within the agreed work bounds or reports a capacity refusal.
- [ ] Stage the task files only and commit `Capture immutable missing-highway scan inputs`.

## Task 3: Detect sustained outside stretches and group review areas

**Files:** Create `service/review/HighwayGapDetector.java`, `ReviewArea.java`, `ReviewScanResult.java`, and `test/service/review/HighwayGapDetectorTest.java`. Reuse the existing semantic palette conversion and synthetic-scene support where the contracts fit.

- [ ] Write `oneSceneSeparatesExplainedDeviationMissingAndWaiting`. Use test-only settings **20 m** minimum outside length and **6 m** tolerance. Assert a 30 m supported trace at 9 m from a parallel highway is suspicious with authentic blank on-road imagery, missing with a separately resolved on-road line, and unassessed when the on-road tile is missing. A 4 m offset, a run of 16 m or a second mapped parallel highway yields no finding in the respective controls. Use a separate 64 m scene for the halfway change, with more than 20 m of qualified evidence in each portion. Assert distinct labels and lengths on both sides.
- [ ] On the 30 m at 9 m scene, set the length to **35 m** with the tolerance at **6 m** and assert no finding. Restore the length to **20 m**, set the tolerance to **10 m**, and assert the line is explained. Keep all other scene inputs identical.
- [ ] Write `matchingUsesPhysicalStretchesAcrossTileAndWaySplits` and `supportDoesNotAddShortNoiseOrBridgeAHole`. Test a fully mapped hairpin, reverse/split way IDs, a transverse crossing, two latitudes with equal ground geometry, a continuous switchback, broad shoulders, and adjacent tiles with different traversal orders. Repeat at least one ridge with a fixed physical shape at different source sampling phases.
- [ ] Run `HighwayGapDetectorTest` and record RED for the absent detector or intended classification failures.
- [ ] Freeze the detector recipe and internal constants against the small fixture before adding real inputs. Specify native pixel centres, deterministic seam ownership, two-sided transverse evidence, supported-length and gap rules, direction and fork handling, and direct overlap with plausible mapped stretches. The halo covers the wider of transverse support and the highway comparison neighbourhood. Bound tile enumeration, masks, road candidates and dense match work. Refuse with an uncovered region on exhaustion. Test cancel within a bounded block of work.
- [ ] Implement `detect` in two checks. First verify native ridge and seam evidence on synthetic fixtures. Then index geometric highway sections and compare overlapping road/ridge groups over sustained, direction-compatible overlaps. Require two sustained centres and a dip before assigning missing-way to the beside-road line. Put missing on-road imagery in the unassessed result mask. Group evidence after qualifying length and clip area footprints to assessed coverage. Retain both labels if present in an area.
- [ ] Re-run `HighwayGapDetectorTest`, `ReviewScanSnapshotTest` and the production palette tests in `RidgeTrackerTest`. Show both settings work independently. These fixture values do not set production defaults.
- [ ] Stage the task files only and commit `Find and classify sustained unmapped heatmap stretches`.

## Task 4: Persist geographic review decisions and resets

**Files:** Create `service/review/ReviewStatus.java`, `ReviewAreaStore.java`, and `test/service/review/ReviewAreaStoreTest.java`.

- [ ] Write `markedAreaSurvivesRestartAndRepartitioning`, `reopenedOverlapCannotResurrectOlderMark`, `shortNewTipAndFilledHoleStayOpen`, and `areaResetClearsHiddenAndAbsentRecordsAcrossSources`. Use disjoint downloaded areas with a hole and a saved area straddling the footprint. Show that global reset also clears the outside remainder. Simulate a failed save and assert that the previously committed decisions still load.
- [ ] Run `ReviewAreaStoreTest` and record the expected persistence and overlap failures.
- [ ] Implement `ReviewAreaStore` in the plugin data directory with a versioned record and atomic replacement. Store geographic polygons by feature scope. The latest explicit decision owns its actual footprint, including a clear action. Preserve holes. The controller consumes `segments` after detection has qualified the full stretch. Store no raw tile data or credentials. An unreadable store produces a visible error and leaves the bytes available for recovery.
- [ ] Re-run `ReviewAreaStoreTest` on hand-built geographic footprints. Check restart, overlap, unrelated-source preservation, dormant decisions, and a reset preview superseded by a later decision. The combined detector/store test belongs to Task 6.
- [ ] Stage the task files only and commit `Persist missing-highway decisions by geographic area`.

## Task 5: Prepare authorized missing tiles without overrunning the provider

**Files:** Create `service/review/ReviewTilePreparation.java` and `test/service/review/ReviewTilePreparationTest.java`. Modify `tile/HttpUrlConnectionTileTransport.java`, `TileFetchCoordinator.java`, `TileReliabilityPolicy.java` and affected tile tests.

- [ ] Write `panReprioritizesMissingTilesWithoutResettingPace`, `lateShorterRetryAfterCannotWin`, and `diskRefusalAndRepeatedFailuresPauseWithoutLooping`. Use a fake monotonic scheduler and transport. Exercise HTTP 429, 503 with and without a header, a server delay past RC23's cap, both response arrival orders, settings change in the same provider scope, a previously queued foreground retry and panning. Verify cache reads and normal foreground admission. With a healthy source verify the capped distance delay and eventual progress for the farthest eligible address. An unreadable tile stays unready.
- [ ] Run `ReviewTilePreparationTest` and the affected tile foundation tests. Record RED for the RC23 retry cap and loss of 503 deadlines.
- [ ] Implement preparation over the finite address set from Task 2. Use bounded background admissions, no occupied worker while waiting, a missing-only check at dispatch, and the typed status subscription. Record a valid server deadline under a non-secret provider limit key before scheduling a retry or discarding a stale flight in that scope. Merge deadlines by maximum and recheck at every network dispatch. Keep it across reordering and settings changes within the same scope. Pause visibly after the bounded failure allowance or on authentication, access or storage refusal. Test capability denial before any background transport.
- [ ] Re-run `ReviewTilePreparationTest`, `TileAcquisitionFoundationTest`, `TileCoordinatorCancellationTest`, and `PreparedTileSourceTest`. Require no early retry and continued foreground local reads during a provider pause.
- [ ] Stage the task files only and commit `Prepare missing imagery with bounded viewport priority`.

## Task 6: Wire the manual scan and right-hand JOSM review panel

**Files:** Create `service/review/HighwayReviewController.java`, `ManagedReviewRasterReader.java`, `ReviewSourceCapabilities.java`, `ui/HighwayReviewDialog.java`, and `actions/OpenHighwayReviewAction.java`. Modify `WayHeatmapTracerPlugin.java` and `config/PluginPreferences.java`. Test `test/service/review/HighwayReviewControllerTest.java` and `test/ui/HighwayReviewDialogTest.java`.

- [ ] Write `readyImageryDoesNotStartScanWithoutManualRequest`, `manualWaitStartsOnceOrEndsAtTerminalPreparationFailure`, and `staleOrCanceledResultCannotRestoreClearedMarks`. Exercise duplicate preparation notifications, one pending scan replaced or cancelled, layer change, edits and Undo, explicit covered-only analysis, and a mark or reset while earlier work is queued. Check that scanning a qualifying stretch across a reviewed boundary leaves its short new tip visible. Assert the footprint and missing coverage mask by interval, in addition to row counts.
- [ ] Write `selectionCentersAndHighlightsAreaWithBothReasons`, `mapAndPanelShortcutsTargetDisplayedArea`, and `resetConfirmsScopeAndCount`. Ensure Ignore and Done affect the selected area even as a filter hides it. A mapper's edit may make the displayed evidence stale without preventing Done for the same area. Then verify that a stale selection on another layer cannot change status and a changed footprint cannot silently change a pending reset.
- [ ] Run the two focused suites and capture RED for absent lifecycle and panel behavior.
- [ ] Implement the `ManagedReviewRasterReader` bridge from Task 2 to Task 1. Copy or pin the original content under the requested generation/address and verify the captured digest. Resolve analysis, retention and acquisition capability through one credential-free `ReviewSourceCapabilities.resolve(ScanSource)` before enabling or queuing actions. Unknown capability shows a reason. A denied acquisition cannot enqueue remote work. A denied retention cannot create the persistent store. Existing decisions remain clearable while imagery is unavailable. Synthetic tests inject a capability and reader through the same panel entry without creating a new imagery importer.
- [ ] Implement one controller owner for the manual request. On click freeze layer, source/generation, footprint, OSM revision, options and required addresses. On a matching ready event claim the pending request once, detach its OSM snapshot and bind the actual tile addresses and digests. A terminal preparation event ends the wait. A new covered-only scan requires an explicit click. Cancel pending and running work on relevant changes and unsubscribe. At publication combine detached findings with the current immutable status view. A reset confirmation also rechecks layer/footprint identity.
- [ ] Mount a modeless JOSM right-hand `ToggleDialog` via plugin lifecycle, with one menu entry, separate **Prepare imagery** and **Scan for missing paths** actions, status filters, both resets and the two metre inputs. Register shortcuts for Next, Previous, Ignored and Done scoped to the active review panel. Leave text entry and existing bindings usable. Show distinct preparation and scan states, uncovered areas and saved footprints even when the current scan has no matching row. Dispose listeners, workers and overlays on shutdown.
- [ ] Run both focused suites plus `PluginPreferencesTest` and `PublicGuiSmokeContractTest`. Verify stale paths with controlled queues and headless controller tests. Use headed verification in Task 7 for focus and actual JOSM docking.
- [ ] Stage the task files only and commit `Add the manual missing-highway review panel`.

## Task 7: Qualify the integrated workflow against practical examples

**Files:** Record evidence in the single execution ledger. Create `src/tools/java/org/openstreetmap/josm/plugins/wayheatmaptracer/MissingHighwayGuiSmokeMain.java` and add the `missingHighwayGuiSmoke` task in `build.gradle.kts`. Modify `.github/workflows/build.yml` to invoke the smoke explicitly. Update `README.md` and `DEVELOPMENT.md` for the delivered workflow.

- [ ] Before the held-out run, record the source capability evidence, chosen initial length and tolerance, a small set of expected missing and deviation areas, and a representative workload and resource ceiling. Use separate real examples for tuning and qualification. Require the seeded positive and negative controls in both classes. For real examples count useful expected areas, nuisance rows, duplicates and excluded coverage. Have the mapper inspect a small side-by-side overlay sample at normal zoom. Exact centreline coordinates are unnecessary for this assessment.
- [ ] Add one headed fake-source smoke in the tools source set. Load JOSM 19555 and the exact candidate JAR, with no source-tree plugin classes on the runtime classpath. Assert the loaded plugin code-source location and JAR SHA-256. Exercise denied capability through the real panel, prepare/wait/scan, a finding outside the viewport, click-to-focus, map-focused marking, restart, and both resets. Verify OSM primitive geometry, versions, tags, modification flags and Undo/Redo history before and after the queue operations. Check no downloaded footprint and ordinary tracing and opacity. A skipped required assertion fails.
- [ ] Add an explicit smoke step to ordinary branch/PR CI, dependent on the existing public validation output. Stage the harness, workflow and delivered documentation and commit `Add exact-JAR missing-highway host qualification` before collecting final evidence. The public runner's `artifacts/wayheatmaptracer.jar` is the smoke candidate. For a prepared host the commands are `xvfb-run -a python3 scripts/run-validation.py --profile public --output <evidence-directory>` and `xvfb-run -a sh gradlew missingHighwayGuiSmoke -PpublicCandidateJar=<evidence-directory>/artifacts/wayheatmaptracer.jar`. Reuse the pinned host receipt and the original JAR. Do not create a public release to run CI.
- [ ] Inspect the complete feature delta and run `git diff --check`. Stop writers, record the exact candidate SHA, and obtain one independent integration review. Run the affected suites after fixes and use hosted CI for full public evidence on the final candidate. Record SHA, JAR and host digests, run/attempt, JUnit and headed results, resource results, actual assessed areas and any inaccessible source limitation. Ledger-only updates can be committed separately. Keep private fixtures local.
- [ ] Close synthetic and live readiness separately in the ledger. Live readiness needs an authorized and usable imagery path and the held-out mapper evaluation. If those remain unavailable, preserve the verified offline result and leave that release gate open. Any later publication uses separate authorization and the normal qualification workflow.

## Acceptance cross-check

| Design section | Tasks and evidence |
| --- | --- |
| Shared local imagery and safe access | 1 and 5, exact bytes, fake transport, bounded preparation |
| True downloaded coverage and survey state | 2, 5 and 6, snapshot, unassessed masks, explicit wait or partial scan |
| Metric detector and distinct categories | 3 and 7, parameterized fixture and held-out overlay review |
| Geographic marking and reset | 4, 6 and 7, restart, overlap and local/global reset |
| Stable tracing and release boundaries | 1 and 7, production path tests, exact candidate qualification and provider authority |
