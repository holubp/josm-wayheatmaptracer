# G011 execution checkpoint

- **Checkpoint:** 2026-12-06, active, shared tiles and snapshot integrated
- **Goal:** [G011 missing-highway review](../../../superpowers/docs/goals/2026-12-06-g011-missing-highway-review.md)
- **Design:** [approved design](../specs/2026-12-06-missing-highway-review-design.md)
  at `24e59a298727e24b5ac119c723e866ea88a8f603`
- **Plan:** [reviewed implementation plan](2026-12-06-missing-highway-review-implementation.md)
  with SHA-256 `37510314abc167786682cefc18322ca4791e856236b994c082db2d828d002ec1`
- **Planning baseline:** RC23 `96497d2a8a3f7a96cfffe4edc56a77fc6d154a8c`
- **Integration revision / worktrees:** `codex/g011-integration` at `11ab6b38` contains shared tiles, snapshot, detector and status store. Worker tips are `8b4cda17` on `codex/g011-tiles`, `5e2b7280` on `codex/g011-snapshot`, `4572cf2c` on `codex/g011-status`, and `c46092b8` on `codex/g011-detector`. Preparation uses integration `42c1ef0d`. All are under `build/worktrees/`.
- **Evidence:** Astra xhigh reviewed the plan against RC23. The corrections
  are in the linked plan. The isolated Gradle 9.4.1 wrapper runs offline on Termux with Java 21.
  Task 2 RED reproduced the absent scan contract at compileTestJava.
  Task 1 exact-commit offline Gradle run on `65011eb4` passed 107 tests in seven suites with zero failures or skips. See `build/g011-green-commit.log` in the tile worktree. Independent review flagged native cancellation, shared queue admission, placeholder classification and a cache replacement race. The original worker is repairing these in the same worktree. Task 2 reported six focused tests passing and reproduced a stale revision when incomplete geometry arrived. The worker is now checking the revision fix, bounded enumeration and local reader contract. Live source readiness is open.

| Task | Status | Depends on | Next evidence |
| --- | --- | --- | --- |
| 1. Shared tiles and local-only reads | Reviewed, tested and integrated at `f2a5b9d4` | Confirmed base | Recheck with the preparation worker and combined integration. Headed host qualification is Task 7. |
| 2. Coverage and immutable snapshot | Reviewed, tested and integrated at `42c1ef0d` | Confirmed base | Corrected known-coordinate uncertainty and separate latitude bands. Combined Gradle passed. Verify host provenance and missing coverage in Task 6. |
| 3. Detector and area grouping | Reviewed, tested and integrated at `11ab6b38` | Task 2 contract landed | Exact direct JUnit passed 54 tests. Repeat in the combined Gradle run. |
| 4. Geographic status and resets | Reviewed, tested and integrated at `bd963466` | Task 2 contract landed | Task 6 must use asynchronous drain before reopening, qualify a full finding before status subtraction, and bind area reset to the current layer and footprint. |
| 5. Preparation and provider pauses | In progress, Sol high, `codex/g011-preparation` | Tasks 1–2 integrated | Bounded missing-tile scheduling and preserved provider retry deadlines. |
| 6. Manual scan and JOSM panel | Source adapter started independently, live wiring pending | Landed Tasks 1–2 for adapter, Tasks 1–5 for wiring | Verify exact digest and capability refusals in `codex/g011-review-source`, then prove controlled scan lifecycle, status composition and real panel controls. |
| 7. Integrated qualification | Pending | Task 6 | Exact JAR public and headed evidence, independent review and local held-out results. |

**Next action:** Finish and review preparation, then run the combined focused Gradle suites. Once the preparation interface lands, implement the manual scan controller, JOSM panel and real pinned-host qualification. Serialize heavy Gradle runs on the tablet.

**Task 6 host evidence:** JOSM 19555 exposes dataset and data-source change listeners. Use both for stale scan ownership. Its ordinary download task adds a `DataSource` with a bound and the text origin `OpenStreetMap server` for multiple reader paths. The pinned Overpass adapter strips download bounds for custom queries it considers partial. The OSM file reader accepts an arbitrary bounds origin. Use the host's verified full-coverage path and test native ordinary, filtered and opened-file cases. A parser postprocessor receives only dataset and progress monitor and cannot certify a download type on its own. Resolve production OSM provenance separately from imagery capability and headless fixture provenance.

**Opening-batch review evidence:** Task 1 repaired native lifecycle and foreground admission, guarded refresh against deletion by validation of an older original and rejected ambiguous 404/204 responses visibly. The corrected worktree passed 112 focused tests and the last two rendered-cache assertions passed in the direct host run. Independent closure requires one stronger spatial control for small isolated opaque artifacts before merge. Task 2 reproduced and corrected stale identity from multiple incomplete ways. The detector supplies a physical comparison halo independently of the minimum outside length. Native JOSM creates untagged way placeholders for missing relation members. Treat that case separately from incomplete highway geometry when provenance already establishes a complete download. Recheck the remaining geographic and work bounds before integrating.

**Task 2 receipt:** `226119bd` passed `ReviewScanSnapshotTest` (18) and `V022CoordinateFrameTest` (7) offline on the exact commit with zero failures and skips. Independent review approved the contract for downstream work, with a correction still required for located incomplete highway segments that currently block distant trusted islands. Antimeridian and polar requests have an explicit coordinate-support refusal. The current latitude scale can be overly conservative across distant islands. Live OSM provenance and the detector's declared halo still need end-to-end verification.

**Task 2 review closure:** `5e2b7280` reproduced two failures first, then passed 27 direct JUnit tests in the same suites. It masks one comparison halo around incomplete segments with known coordinates, uses independent latitude bands for distant islands, and keeps genuinely unlocated geometry conservative. The controller inspected the exact diff before integrating it as `42c1ef0d`. At that integration revision, offline Gradle passed all 34 tests in `ReviewScanSnapshotTest`, `V022CoordinateFrameTest` and `PreparedTileSourceTest` with zero failures or skips. See `build/g011-opening-integration.log`.

**Recovery:** The prior controller and worker handles ended. Their worktrees and test drafts were preserved. New workers resumed the same tile, detector and status branches. Keep the next heavy Gradle runs sequential on this host. A repeated direct JUnit run reproduced the tile teardown race as `DirectoryNotEmptyException` while a display worker was staging a cache file.

**Task 1 receipt:** Exact clean worker commit `8b4cda17` passed 112 tests in seven offline public-profile Gradle suites with zero failures and skips. This includes pinned JOSM layer lifecycle, prepared-source, acquisition, cancellation, health, Legacy ridge and GUI contract tests. The cache test retains and drains the submitted display futures. The direct teardown stress reproduced 3 failures in 60 runs before the repair and none in 60 afterwards. Worker evidence is at `g011-tiles/build/g011-task1-final-8b4cda17.log` and `g011-tiles/build/g011-flood-*.log`. The four tile commits were integrated without changes. The transport still treats bare 204/404 as unconfirmed. Headed and live source qualification are open.

**Task 4 receipt:** `035e13ad` passed eight tests. Independent review found a stale reload risk when a store reopened before accepted writes drained and a failure test that restored its original bytes itself. Corrective `4572cf2c` passed 11 focused offline public-profile tests with zero failures or skips. It blocks a second owner of the same normalized path in the same JVM until drain, preserves accepted writes without blocking close, and verifies actual failed replacement with a fresh load. Independent re-review closed both findings. The original missing-class RED was observed, with no durable log. The corrective RED was direct compilation for the missing test seam and drain API.

**Detector review:** Exact worker `ca0ed311` passed 9 detector, 18 snapshot and 22 production ridge tests. Independent probes used the existing native synthetic scene with 20 m minimum and 6 m tolerance. A 30 m ridge 9 m from a road changed from one deviation to no findings when an isolated 2 m on-road signal was added. The same ridge with no road yielded one missing way, but a 1 m parallel mapped segment erased it by repeatedly matching one projected endpoint. Repair longitudinal support on both imagery and road sides and retain the mixed-label and reverse/split controls.

**Detector review rounds:** `922aa7a0` repaired the first two failures and passed 52 exact Gradle tests. Re-review confirmed the short-highway fix on one split and reversed road. It reproduced alternating disconnected on-road marks manufacturing continuity, and a central comparison hole suppressing both independently qualifying covered sides. Worker `c46092b8` reproduced both before the fix and passed 54 direct JUnit tests afterwards. Independent scoped re-review accepted the repair and the three commits landed at `11ab6b38`. Dense-phase cancellation is still verified by code inspection only. Held-out thresholds and capacity remain Task 7.

**Provenance review:** An independent inspection found no supported API that proves download type after the layer already exists. Bounds and origin are useful host metadata and can also be present on parsed files. Keep fixture provenance explicit and separate from live source permission. A plugin-owned OSM download would provide stronger provenance but expands scope and must not be added silently. Task 6 needs a way to handle uncertainty visibly while retaining the manual scan and clearable prior statuses.

**Sequencing decision:** The Task 6 local reader and capability resolution depend only on the already-landed tile and snapshot APIs. The bounded adapter packet started in `codex/g011-review-source` from `11ab6b38` with Terra medium while Task 5 finishes. It changes no preparation, controller, panel or plugin lifecycle files. Live wiring still waits for Task 5.

**Provider evidence:** [Strava's current terms, section 19](https://www.strava.com/legal/terms) expressly prohibit automated access or collection under the general terms. The [OSM permission record](https://wiki.openstreetmap.org/wiki/Permissions/Strava) records permission to trace. No separate authorization for G011 background acquisition or area-wide analysis and retention was identified. Verify scheduler and the panel against synthetic or otherwise authorized sources. Live Strava capability needs separate evidence.

At each batch, record the base and candidate revisions, worktree and
owner, changed files, RED and GREEN commands and results, review
disposition and the next dependency. At integration, record exact JAR and
host identities, CI attempt, any private verification receipt location
and whether live source authority and mapper evaluation are satisfied.
Leave the live gate open if those are unavailable. Never store private
inputs or credentials in this ledger.
