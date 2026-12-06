# G011 execution checkpoint

- **Checkpoint:** 2026-12-06, active, detector and status work started
- **Goal:** [G011 missing-highway review](../../../superpowers/docs/goals/2026-12-06-g011-missing-highway-review.md)
- **Design:** [approved design](../specs/2026-12-06-missing-highway-review-design.md)
  at `24e59a298727e24b5ac119c723e866ea88a8f603`
- **Plan:** [reviewed implementation plan](2026-12-06-missing-highway-review-implementation.md)
  with SHA-256 `37510314abc167786682cefc18322ca4791e856236b994c082db2d828d002ec1`
- **Planning baseline:** RC23 `96497d2a8a3f7a96cfffe4edc56a77fc6d154a8c`
- **Integration revision / worktrees:** `codex/g011-integration` at `f2a5b9d4` contains the snapshot contract and shared tiles. Tile source `8b4cda17` is on `codex/g011-tiles`. Snapshot source `226119bd` is on `codex/g011-snapshot`. Detector and status worktrees are based on integration `82f93985`. All are under `build/worktrees/`.
- **Evidence:** Astra xhigh reviewed the plan against RC23. The corrections
  are in the linked plan. The isolated Gradle 9.4.1 wrapper runs offline on Termux with Java 21.
  Task 2 RED reproduced the absent scan contract at compileTestJava.
  Task 1 exact-commit offline Gradle run on `65011eb4` passed 107 tests in seven suites with zero failures or skips. See `build/g011-green-commit.log` in the tile worktree. Independent review flagged native cancellation, shared queue admission, placeholder classification and a cache replacement race. The original worker is repairing these in the same worktree. Task 2 reported six focused tests passing and reproduced a stale revision when incomplete geometry arrived. The worker is now checking the revision fix, bounded enumeration and local reader contract. Live source readiness is open.

| Task | Status | Depends on | Next evidence |
| --- | --- | --- | --- |
| 1. Shared tiles and local-only reads | Reviewed, tested and integrated at `f2a5b9d4` | Confirmed base | Recheck with the preparation worker and combined integration. Headed host qualification is Task 7. |
| 2. Coverage and immutable snapshot | Contract landed at `82f93985`, local coverage repair pending | Confirmed base | Mask localizable incomplete geometry only in its affected neighbourhood. Verify separate component scale and confirm display of remaining genuinely unknown geography. |
| 3. Detector and area grouping | In progress, Sol high, `codex/g011-detector` | Task 2 contract landed | Supported outside length, both labels and seam and switchback controls. |
| 4. Geographic status and resets | In progress, Terra medium, `codex/g011-status` | Task 2 contract landed | Hand-built footprint tests for overlap, restart and both reset scopes. |
| 5. Preparation and provider pauses | Pending | Tasks 1–2 | Bounded missing-tile scheduling and preserved provider retry deadlines. |
| 6. Manual scan and JOSM panel | Pending | Tasks 1–5 | Controlled scan lifecycle, status composition and real panel controls. |
| 7. Integrated qualification | Pending | Task 6 | Exact JAR public and headed evidence, independent review and local held-out results. |

**Next action:** Finish Task 2's local uncertainty correction without changing the landed scan interface, then start preparation. Tasks 3 and 4 are running independently from integration `82f93985`. Serialize heavy Gradle runs on the tablet and review exact candidate commits as they are ready.

**Task 6 host evidence:** JOSM 19555 exposes dataset and data-source change listeners. Use both for stale scan ownership. Its ordinary download task adds a `DataSource` with a bound and the text origin `OpenStreetMap server` for multiple reader paths. The pinned Overpass adapter strips download bounds for custom queries it considers partial. The OSM file reader accepts an arbitrary bounds origin. Use the host's verified full-coverage path and test native ordinary, filtered and opened-file cases. A parser postprocessor receives only dataset and progress monitor and cannot certify a download type on its own. Resolve production OSM provenance separately from imagery capability and headless fixture provenance.

**Opening-batch review evidence:** Task 1 repaired native lifecycle and foreground admission, guarded refresh against deletion by validation of an older original and rejected ambiguous 404/204 responses visibly. The corrected worktree passed 112 focused tests and the last two rendered-cache assertions passed in the direct host run. Independent closure requires one stronger spatial control for small isolated opaque artifacts before merge. Task 2 reproduced and corrected stale identity from multiple incomplete ways. The detector supplies a physical comparison halo independently of the minimum outside length. Native JOSM creates untagged way placeholders for missing relation members. Treat that case separately from incomplete highway geometry when provenance already establishes a complete download. Recheck the remaining geographic and work bounds before integrating.

**Task 2 receipt:** `226119bd` passed `ReviewScanSnapshotTest` (18) and `V022CoordinateFrameTest` (7) offline on the exact commit with zero failures and skips. Independent review approved the contract for downstream work, with a correction still required for located incomplete highway segments that currently block distant trusted islands. Antimeridian and polar requests have an explicit coordinate-support refusal. The current latitude scale can be overly conservative across distant islands. Live OSM provenance and the detector's declared halo still need end-to-end verification.

**Recovery:** The prior controller and worker handles ended. Their worktrees and test drafts were preserved. New workers resumed the same tile, detector and status branches. Keep the next heavy Gradle runs sequential on this host. A repeated direct JUnit run reproduced the tile teardown race as `DirectoryNotEmptyException` while a display worker was staging a cache file.

**Task 1 receipt:** Exact clean worker commit `8b4cda17` passed 112 tests in seven offline public-profile Gradle suites with zero failures and skips. This includes pinned JOSM layer lifecycle, prepared-source, acquisition, cancellation, health, Legacy ridge and GUI contract tests. The cache test retains and drains the submitted display futures. The direct teardown stress reproduced 3 failures in 60 runs before the repair and none in 60 afterwards. Worker evidence is at `g011-tiles/build/g011-task1-final-8b4cda17.log` and `g011-tiles/build/g011-flood-*.log`. The four tile commits were integrated without changes. The transport still treats bare 204/404 as unconfirmed. Headed and live source qualification are open.

**Provider evidence:** [Strava's current terms, section 19](https://www.strava.com/legal/terms) expressly prohibit automated access or collection under the general terms. The [OSM permission record](https://wiki.openstreetmap.org/wiki/Permissions/Strava) records permission to trace. No separate authorization for G011 background acquisition or area-wide analysis and retention was identified. Verify scheduler and the panel against synthetic or otherwise authorized sources. Live Strava capability needs separate evidence.

At each batch, record the base and candidate revisions, worktree and
owner, changed files, RED and GREEN commands and results, review
disposition and the next dependency. At integration, record exact JAR and
host identities, CI attempt, any private verification receipt location
and whether live source authority and mapper evaluation are satisfied.
Leave the live gate open if those are unavailable. Never store private
inputs or credentials in this ledger.
