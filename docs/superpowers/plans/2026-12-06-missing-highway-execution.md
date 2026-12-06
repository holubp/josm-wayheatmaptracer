# G011 execution checkpoint

- **Checkpoint:** 2026-12-06, active, opening tasks dispatched
- **Goal:** [G011 missing-highway review](../../../superpowers/docs/goals/2026-12-06-g011-missing-highway-review.md)
- **Design:** [approved design](../specs/2026-12-06-missing-highway-review-design.md)
  at `24e59a298727e24b5ac119c723e866ea88a8f603`
- **Plan:** [reviewed implementation plan](2026-12-06-missing-highway-review-implementation.md)
  with SHA-256 `37510314abc167786682cefc18322ca4791e856236b994c082db2d828d002ec1`
- **Planning baseline:** RC23 `96497d2a8a3f7a96cfffe4edc56a77fc6d154a8c`
- **Integration revision / worktrees:** `codex/g011-integration` at `6eb1baa5` for the plan and design checkpoint. Task 1 uses `codex/g011-tiles` at RC23 with Sol high. Task 2 uses `codex/g011-snapshot` at RC23 with Terra medium. All three are under `build/worktrees/`. The managed worktree operation failed to populate; native Git populated the isolated worktrees.
- **Evidence:** Astra xhigh reviewed the plan against RC23. The corrections
  are in the linked plan. The isolated Gradle 9.4.1 wrapper runs offline on Termux with Java 21.
  Task 2 RED reproduced the absent scan contract at compileTestJava.
  Task 1 commit `65011eb4` passed 106 focused/public regression tests in seven suites (zero failures, errors or skips). Independent review is running. Task 2 still needs its full focused run. Live source readiness is open.

| Task | Status | Depends on | Next evidence |
| --- | --- | --- | --- |
| 1. Shared tiles and local-only reads | Tested, review pending | Confirmed base | One original PNG shared across display and preparation. Zero scan transport. |
| 2. Coverage and immutable snapshot | In progress | Confirmed base | True download union, holes and bound tile content with a fake local reader. |
| 3. Detector and area grouping | Pending | Task 2 contract | Supported outside length, both labels and seam and switchback controls. |
| 4. Geographic status and resets | Pending | Task 2 contract | Hand-built footprint tests for overlap, restart and both reset scopes. |
| 5. Preparation and provider pauses | Pending | Tasks 1–2 | Bounded missing-tile scheduling and preserved provider retry deadlines. |
| 6. Manual scan and JOSM panel | Pending | Tasks 1–5 | Controlled scan lifecycle, status composition and real panel controls. |
| 7. Integrated qualification | Pending | Task 6 | Exact JAR public and headed evidence, independent review and local held-out results. |

**Next action:** Review the exact Task 1 and Task 2 commits and focused test evidence as they arrive. Integrate into `codex/g011-integration`. Task 2 completion unlocks the detector and area store; Task 5 also needs the shared tile changes.

At each batch, record the base and candidate revisions, worktree and
owner, changed files, RED and GREEN commands and results, review
disposition and the next dependency. At integration, record exact JAR and
host identities, CI attempt, any private verification receipt location
and whether live source authority and mapper evaluation are satisfied.
Leave the live gate open if those are unavailable. Never store private
inputs or credentials in this ledger.
