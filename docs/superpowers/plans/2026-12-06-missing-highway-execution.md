# G011 execution checkpoint

- **Checkpoint:** 2026-12-06, ready for implementation
- **Goal:** [G011 missing-highway review](../../../superpowers/docs/goals/2026-12-06-g011-missing-highway-review.md)
- **Design:** [approved design](../specs/2026-12-06-missing-highway-review-design.md)
  at `24e59a298727e24b5ac119c723e866ea88a8f603`
- **Plan:** [reviewed implementation plan](2026-12-06-missing-highway-review-implementation.md)
  with SHA-256 `37510314abc167786682cefc18322ca4791e856236b994c082db2d828d002ec1`
- **Planning baseline:** RC23 `96497d2a8a3f7a96cfffe4edc56a77fc6d154a8c`
- **Integration revision / worktrees:** unset until execution
- **Evidence:** Astra xhigh reviewed the plan against RC23. The corrections
  are in the linked plan. Implementation tests and live source readiness
  have no evidence yet.

| Task | Status | Depends on | Next evidence |
| --- | --- | --- | --- |
| 1. Shared tiles and local-only reads | Pending | Confirmed base | One original PNG shared across display and preparation. Zero scan transport. |
| 2. Coverage and immutable snapshot | Pending | Confirmed base | True download union, holes and bound tile content with a fake local reader. |
| 3. Detector and area grouping | Pending | Task 2 contract | Supported outside length, both labels and seam and switchback controls. |
| 4. Geographic status and resets | Pending | Task 2 contract | Hand-built footprint tests for overlap, restart and both reset scopes. |
| 5. Preparation and provider pauses | Pending | Tasks 1–2 | Bounded missing-tile scheduling and preserved provider retry deadlines. |
| 6. Manual scan and JOSM panel | Pending | Tasks 1–5 | Controlled scan lifecycle, status composition and real panel controls. |
| 7. Integrated qualification | Pending | Task 6 | Exact JAR public and headed evidence, independent review and local held-out results. |

**Next action:** On execution authorization, confirm the integration
baseline and start Tasks 1 and 2 in parallel under Sol 6.2 medium. Do not
use the unrelated dirty primary checkout for implementation.

At each batch, record the base and candidate revisions, worktree and
owner, changed files, RED and GREEN commands and results, review
disposition and the next dependency. At integration, record exact JAR and
host identities, CI attempt, any private verification receipt location
and whether live source authority and mapper evaluation are satisfied.
Leave the live gate open if those are unavailable. Never store private
inputs or credentials in this ledger.
