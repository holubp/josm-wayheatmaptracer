# G011 — Missing-highway review in JOSM

- **Implementation status:** NOT IMPLEMENTED
- **Execution state:** ACTIVE
- **Created / updated:** 2026-12-06
- **Selected for execution:** Yes
- **Coordinator:** Sol 6.2 medium

## Objective

Deliver a modeless JOSM review queue for sustained heatmap traces across
the active layer's downloaded area. A mapper prepares imagery, starts the
scan manually, and reviews **Missing way** and **Suspicious deviations**
areas with map highlighting and keyboard navigation. **Ignored** and
**Done** persist by geographic area and support area-wide and global
reset. The workflow preserves normal tracing, OSM data and JOSM history.

## Authority and checkpoint

- [Approved design](../../../docs/superpowers/specs/2026-12-06-missing-highway-review-design.md)
  at `24e59a29` defines behavior and scope.
- [Reviewed implementation plan](../../../docs/superpowers/plans/2026-12-06-missing-highway-review-implementation.md)
  defines seven tasks, worker ownership and verification. Astra xhigh's
  review was incorporated before saving this goal.
- [Execution ledger](../../../docs/superpowers/plans/2026-12-06-missing-highway-execution.md)
  is the checkpoint for task status, revisions, evidence and next actions.
- RC23 `96497d2a` was the planning baseline. Confirm the current integration
  base before creating worktrees. The primary checkout has unrelated work.
  Tasks 1 and 2 are in progress in separate worktrees. See the ledger.

## Completion criteria

- [ ] Shared original tiles, immutable downloaded-area snapshots and
  bounded imagery preparation pass the tile, coverage and provider tests.
- [ ] The detector implements both metre settings and both review labels.
  The manual scan, panel, navigation, persistence and both resets pass
  their focused and integrated checks.
- [ ] The exact candidate JAR passes public validation and the headed
  JOSM 19555 workflow, with an independent final review on the same revision.
- [ ] An authorized, usable imagery source and the held-out mapper review
  establish live readiness. Record unresolved evidence as open in the ledger.

## Resume

1. On instruction to implement, read the design, plan and ledger. Recheck
   Git, the active runtime goal, the base revision, worktree ownership and
   local evidence. Carry the design and plan into the isolated integration
   tree if absent.
2. Start Task 1, shared tile supply, and Task 2, detached OSM coverage,
   in separate worktrees. Give Task 2 a fake local reader. Integrate both
   before wiring them live. Use the dependency schedule in the plan for
   subsequent tasks.
3. Update the ledger after each coherent merge and verification batch,
   and before pausing or switching goals. Update this record and the index
   when the implementation or execution status changes.

Local and synthetic verification can proceed while live source capability
is unresolved. Use the approved plan's separate checks for local analysis,
geographic status storage and background acquisition. Keep private fixtures
local. Publishing a release is a separate decision.
