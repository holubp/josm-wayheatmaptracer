# Corridor A limit repair implementation plan

> **For agentic workers:** Use superpowers:subagent-driven-development or superpowers:executing-plans and establish RED before editing production code.

**Goal:** Allow Corridor A to preview longer selections when the actual solve fits the existing work and memory limits.

**Baseline:** Published RC19 `05c702398294c8e925c2bad421c03a3d3ec082b5`. Work on `codex/a-limits-rc19` in `build/worktrees/a-limits-rc19`. The user requested implementation and an Astra xhigh review, with RC publication held.

**Design:** [Corridor A long-selection capacity](2026-11-29-corridor-a-limit-design.md) records Astra's policy routing, numerical invariants, capacity checks and exact verification map.

## Scope and verification

- [x] A1: Reproduce direct Move's early false refusal and repair both admission and shared-operation debiting. Keep the exact optimizer state space, objective, geometry and tie order. Preserve historical work units and replay through explicit policy routing.
- [x] A2: Reproduce radius-three sampler refusal on a selection whose retained rows fit. Materialize only retained rows, keeping exact normals, sampling, scale space and evidence. Preserve historical sampler/receipt identities. Emit typed refusal with available work when the real sampling cap is exceeded. Verify direct Precise and selected-parent Refine A.
- [x] A3: Verify overlap with protected intervals, detector work sharing, frozen archive identity, strict benchmark routing, cancellations, and independent Astra xhigh review on the exact combined implementation. Run targeted public Java and source-freeze checks.
- [x] A4: Record exact committed implementation, test evidence, review outcome and any remaining field verification. Hold tag, artifact publication and release.

The hard work and memory limits stay at RC19 values. Legacy, B, smoothing, and unrelated branch/fixture state are outside this change. Local public fixtures only for this repair. No private data or artifacts are to be uploaded.

## Execution record

- Astra xhigh identified the historical Move transition/pair mismatch and pre-solver sampler materialization issue. The RC19 baseline and isolated branch were verified. The main checkout has 23 tracked changes and 276 untracked paths which are outside this repair.
- Java 17 RED against RC19 ran all 11 adapter tests. The other eight passed. Four-track Move returned `RESOURCE_LIMIT` from the mixed-unit declared optimizer cap. Both new Precise cases threw `IllegalArgumentException` from the historical radius-three materialization estimate. The intended GREEN distinguishes retained rows that fit from a genuine typed memory refusal. RED console evidence is in `$PREFIX/tmp/rc19-a-limits-red.log`.
- `305367f6f7db8ad027f730b993a407225984505b` freezes Sol's implementation for exact Astra xhigh audit. GREEN2 verified both long witnesses and the real sample refusal. Its two unresolved tests drove a deterministic mid-recurrence probe correction and a current-owner cancellation sidecar; exact focused qualification follows. The archive `wayheatmaptracer-RC19.zip` includes another direct A refusal with the same mixed-unit guard. Its separate in-window parent binding issue is reviewed independently and outside the A limit change. The release remains on hold.
- Astra's independent private-archive audit used the published RC19 containment predicate. The three identical selected Legacy parents share one edge outside the original authorized region, even though all 138 vertices are inside. All three buttons bind that parent before numerical inference. Smoothen's fallback incorrectly labels the pre-reservation failure as budget exhaustion. The standalone A/B captures instead hit work limits. A's state-space preflight omitted the failed dimension, while B consumed 7,999,999 of 8,000,000 preparation units. Parent binding and misleading fallback diagnostics are a separate repair.
- Astra exact review of `305367f6` identified inaccurate Move entered-track counts, missing typed refusal in Refine A and alternate-source exports, a finite-input sampling normalization overflow without typed evidence, and missing long capture-to-compute coverage. Follow-up RED reproduced the diagnostic defects. Sol repaired them in `44d06d455a4547bcc19b2cea25aaa1c827d0feea`. Astra xhigh cleared that exact code on scoped re-audit. A 1.4 km visible Move test compares the same capture through historical refusal and a current finalized route. Exact 250-row four-track Move used 160,899 pair visits and 2,047,827 transitions. Exact 700-row Precise estimated 58,333,134 bytes for the new sampler and 172,275,790 for the historical sampler. Python source-freeze and benchmark verification passed 24/24. Final Java verification is in flight.
- Exact `44d06d45` passed all 173 focused Java 17 tests across 18 suites. Coverage includes the long capture and native regressions, historical/current A and B dispatch, Refine and Format-15 refusal receipts, cancellation ownership, source and interval contracts, and Legacy sampling. The earlier broad local attempt was interrupted while running an unrelated image-engine replay. No full Java suite, new GitHub CI, or live private tracing has been claimed for this change. No push, tag or release.
- The broader Python run passed 268 tests and 117 subtests. One snapshot test saw Gradle's in-progress binary test report change during the run. After Gradle settled, that same test passed in isolation. The complete Python suite was executed once and that affected test was rerun serially.
