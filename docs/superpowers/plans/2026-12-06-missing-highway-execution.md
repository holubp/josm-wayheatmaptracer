# G011 execution checkpoint

- **Checkpoint:** 2026-12-06, active, opening tasks in verification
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
| 1. Shared tiles and local-only reads | Candidate tested, repairs in progress | Confirmed base | Cover real JOSM cancellation and foreground admission, distinguish a narrow ridge from a one-pixel error marker, and preserve a concurrently refreshed original. Re-review corrected commit. |
| 2. Coverage and immutable snapshot | In progress | Confirmed base | True download union, holes and bound tile content with a fake local reader. |
| 3. Detector and area grouping | Pending | Task 2 contract | Supported outside length, both labels and seam and switchback controls. |
| 4. Geographic status and resets | Pending | Task 2 contract | Hand-built footprint tests for overlap, restart and both reset scopes. |
| 5. Preparation and provider pauses | Pending | Tasks 1–2 | Bounded missing-tile scheduling and preserved provider retry deadlines. |
| 6. Manual scan and JOSM panel | Pending | Tasks 1–5 | Controlled scan lifecycle, status composition and real panel controls. |
| 7. Integrated qualification | Pending | Task 6 | Exact JAR public and headed evidence, independent review and local held-out results. |

**Next action:** Resolve the Task 1 review against JOSM 19555. Host zoom, cache clear and precache cancellation depend on the loader type. Bare 404/204 responses stay unconfirmed unless an approved source supplies a positive spatial-absence signal. Check that the display wording reflects this and document shared-cache clear behavior. Collect the Task 2 commit and broader test results. Integrate each after review into `codex/g011-integration`. Task 2 completion unlocks the detector and area store. Task 5 also needs the shared tile changes.

**Task 6 host evidence:** JOSM 19555 exposes dataset and data-source change listeners. Use both for stale scan ownership. Its ordinary download task adds a `DataSource` with a bound and the text origin `OpenStreetMap server` for multiple reader paths. The OSM file reader accepts an arbitrary bounds origin. These fields prove the recorded footprint only. They cannot alone establish complete highway context for a known filtered download or distinguish downloaded data from an imported claim. Resolve production OSM provenance separately from imagery capability and headless fixture provenance.

At each batch, record the base and candidate revisions, worktree and
owner, changed files, RED and GREEN commands and results, review
disposition and the next dependency. At integration, record exact JAR and
host identities, CI attempt, any private verification receipt location
and whether live source authority and mapper evaluation are satisfied.
Leave the live gate open if those are unavailable. Never store private
inputs or credentials in this ledger.
