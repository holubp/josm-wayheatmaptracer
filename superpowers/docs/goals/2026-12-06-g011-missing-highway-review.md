# G011 — Missing-highway review in JOSM

- **Implementation status:** COMPLETED for current-view review
- **Execution state:** COMPLETED
- **Created / updated:** 2026-12-06 / 2026-12-12
- **Selected for execution:** No
- **Coordinator:** Sol 6.2 medium

## Objective

Deliver a modeless JOSM review queue for sustained heatmap traces. In the
ordinary panel, a mapper leaves their edit layer and managed heatmap open,
uses **Verify OSM coverage for this view** when necessary and clicks
**Scan this view**. The panel highlights **Missing way** and **Suspicious
deviations**, with keyboard navigation and session-only geographic marks.
The scanner preserves normal tracing, OSM data and JOSM history. The
generated sample has its own menu entry. The preparation implementation
remains for separately authorized sources and fixture tests. It is
unavailable in the ordinary panel.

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
  Tasks 1–6 are integrated, including the manual controller and native
  panel. Candidate `7c877fd3` passed all 19 exact-JAR headed checks locally
  and in GitHub CI. The full public qualification succeeded after the
  unchanged Legacy tracker timing retry. The ordinary viewport and
  explicit verification path supersedes the earlier missing-provenance
  blocker. See the latest entry in the execution ledger for this
  candidate's headed evidence and open qualification gates.

## Completion criteria

- [x] Shared original tiles, immutable downloaded-area snapshots and
  bounded imagery preparation pass the tile, coverage and provider tests.
- [x] The detector implements both metre settings and both review labels.
  The manual scan, panel, navigation, persistence and both resets pass
  their focused and integrated checks.
- [x] The published RC1 artifact passed public validation, the then-current
  headed workflow and independent final review.
- [x] The viewport candidate passes the exact-JAR headed workflow, public
  qualification and independent final review.
- [x] The maintainer confirms the viewport workflow with their own open
  layers. Record those mapper observations separately from synthetic tests.

## Current-view outcome for 0.23.0

The maintainer used the panel with real layers and supplied recordings
of multiple scans, colour schemes and edits. The field examples informed
the detector and its defaults. The [execution checkpoint](../../../docs/superpowers/plans/2026-12-06-missing-highway-execution.md)
separates these observations from the RC9 package tests. Off-screen
preparation and persistent marks for live imagery remain outside this
workflow. See the [release notes](../../../release-notes/0.23.0.md).

## Earlier RC5 plan

The [RC5 field detection and release plan](../../../docs/superpowers/plans/2026-12-10-g011-rc5-field-detection.md)
started from published RC4 (`86b283a5`). It covered short mapped-track
matches, busy scans, faint-line sensitivity and GitHub prerelease
qualification. The notes below record the earlier viewport rollout.

## Earlier viewport rollout

1. Read the design, plan and latest ledger from `codex/g011-integration`
   in `build/worktrees/g011-integration`. Recheck the branch tip, worktree
   ownership, current worker state and test evidence. If the runtime goal
   needs to be restored, use “Implement G011 — Missing-highway review in JOSM
   using $superpowers:subagent-driven-development.”
2. Continue from the ledger's next action. Recover outstanding reviews and
   worker commits from the recorded branches before launching replacement
   work. Follow the plan's dependency schedule for subsequent tasks.
3. Update the ledger after each coherent merge and verification batch,
   and before pausing or switching goals. Update this record and the index
   when the implementation or execution status changes.

Use the distinct authorization and evidence for work that persists marks
across sessions or acquires imagery in the background. Keep the maintainer's
imagery and credentials local. Publishing a release is a separate decision.
