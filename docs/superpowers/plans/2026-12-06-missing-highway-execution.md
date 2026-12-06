# G011 execution checkpoint

- **Checkpoint:** 2026-12-06, active, detector and status work started
- **Goal:** [G011 missing-highway review](../../../superpowers/docs/goals/2026-12-06-g011-missing-highway-review.md)
- **Design:** [approved design](../specs/2026-12-06-missing-highway-review-design.md)
  at `24e59a298727e24b5ac119c723e866ea88a8f603`
- **Plan:** [reviewed implementation plan](2026-12-06-missing-highway-review-implementation.md)
  with SHA-256 `37510314abc167786682cefc18322ca4791e856236b994c082db2d828d002ec1`
- **Planning baseline:** RC23 `96497d2a8a3f7a96cfffe4edc56a77fc6d154a8c`
- **Integration revision / worktrees:** `codex/g011-integration` contains the plan and the initial evidence checkpoint at `35aebd6e`. Task 1 uses `codex/g011-tiles` with Sol high and has candidate commit `65011eb4`. Task 2 uses `codex/g011-snapshot` at RC23 with Terra medium. All three are under `build/worktrees/`.
- **Evidence:** Astra xhigh reviewed the plan against RC23. The corrections
  are in the linked plan. The isolated Gradle 9.4.1 wrapper runs offline on Termux with Java 21.
  Task 2 RED reproduced the absent scan contract at compileTestJava.
  Task 1 exact-commit offline Gradle run on `65011eb4` passed 107 tests in seven suites with zero failures or skips. See `build/g011-green-commit.log` in the tile worktree. Independent review flagged native cancellation, shared queue admission, placeholder classification and a cache replacement race. The original worker is repairing these in the same worktree. Task 2 reported six focused tests passing and reproduced a stale revision when incomplete geometry arrived. The worker is now checking the revision fix, bounded enumeration and local reader contract. Live source readiness is open.

| Task | Status | Depends on | Next evidence |
| --- | --- | --- | --- |
| 1. Shared tiles and local-only reads | Review repair `efb37c24`, one classifier correction open | Confirmed base | Native JOSM zoom, precache and cache-clear tests passed. Qualify the final narrow-line versus opaque-marker classifier with the exact-commit suite. |
| 2. Coverage and immutable snapshot | Contract landed at `82f93985`, local coverage repair pending | Confirmed base | Mask localizable incomplete geometry only in its affected neighbourhood. Verify separate component scale and confirm display of remaining genuinely unknown geography. |
| 3. Detector and area grouping | In progress, Sol high, `codex/g011-detector` | Task 2 contract landed | Supported outside length, both labels and seam and switchback controls. |
| 4. Geographic status and resets | In progress, Terra medium, `codex/g011-status` | Task 2 contract landed | Hand-built footprint tests for overlap, restart and both reset scopes. |
| 5. Preparation and provider pauses | Pending | Tasks 1–2 | Bounded missing-tile scheduling and preserved provider retry deadlines. |
| 6. Manual scan and JOSM panel | Pending | Tasks 1–5 | Controlled scan lifecycle, status composition and real panel controls. |
| 7. Integrated qualification | Pending | Task 6 | Exact JAR public and headed evidence, independent review and local held-out results. |

**Next action:** Recheck final Task 1 classifier evidence and integrate reviewed tile commits. Finish Task 2's local uncertainty correction without changing the landed scan interface. Both tasks must qualify before starting preparation. Tasks 3 and 4 are now running independently from integration `82f93985`. Their worktrees are under `build/worktrees/`.

**Task 6 host evidence:** JOSM 19555 exposes dataset and data-source change listeners. Use both for stale scan ownership. Its ordinary download task adds a `DataSource` with a bound and the text origin `OpenStreetMap server` for multiple reader paths. The OSM file reader accepts an arbitrary bounds origin. These fields prove the recorded footprint only. They cannot alone establish complete highway context for a known filtered download or distinguish downloaded data from an imported claim. Resolve production OSM provenance separately from imagery capability and headless fixture provenance.

**Opening-batch review evidence:** Task 1 repaired native lifecycle and foreground admission, guarded refresh against deletion by validation of an older original and rejected ambiguous 404/204 responses visibly. The corrected worktree passed 112 focused tests and the last two rendered-cache assertions passed in the direct host run. Independent closure requires one stronger spatial control for small isolated opaque artifacts before merge. Task 2 reproduced and corrected stale identity from multiple incomplete ways. The detector supplies a physical comparison halo independently of the minimum outside length. Native JOSM creates untagged way placeholders for missing relation members. Treat that case separately from incomplete highway geometry when provenance already establishes a complete download. Recheck the remaining geographic and work bounds before integrating.

**Task 2 receipt:** `226119bd` passed `ReviewScanSnapshotTest` (18) and `V022CoordinateFrameTest` (7) offline on the exact commit with zero failures and skips. Independent review approved the contract for downstream work, with a correction still required for located incomplete highway segments that currently block distant trusted islands. Antimeridian and polar requests have an explicit coordinate-support refusal. The current latitude scale can be overly conservative across distant islands. Live OSM provenance and the detector's declared halo still need end-to-end verification.

At each batch, record the base and candidate revisions, worktree and
owner, changed files, RED and GREEN commands and results, review
disposition and the next dependency. At integration, record exact JAR and
host identities, CI attempt, any private verification receipt location
and whether live source authority and mapper evaluation are satisfied.
Leave the live gate open if those are unavailable. Never store private
inputs or credentials in this ledger.
