# Illustrated tracing methods paper implementation plan

> **For agentic workers:** Use superpowers:executing-plans or superpowers:subagent-driven-development to implement this plan task by task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Write a short illustrated paper that helps a mapper choose among Legacy, Corridor A and Probabilistic B and recognise when smoothing helps or harms a turn.

**Architecture:** Use the same three public examples from the opening pictures through the method sections. Generate the example lines with the released plugin. Keep the reproduction instructions with the figures so the paper can concentrate on what the mapper sees.

**Tech stack:** RC20 Java tracing and refinement code, existing Gradle/JUnit fixture infrastructure, deterministic figure rendering, GitHub Markdown and math.

**Spec:** [Approved paper design](../specs/2026-11-29-tracing-methods-paper-design.md)

## Global constraints

- Describe `v0.22.0-rc.20` at `eefa07114e5ff888a83550262064ca7ea0cb8a7c`. Use public inputs throughout. Leave private captures, tiles, locations and reference lines local.
- Aim for 1,200–1,500 words of main text. Use as many illustrations as the explanation needs. Introduce the first ones in the motivation.
- Keep the plugin and its settings intact. Any extra example-generation code belongs in test or documentation tooling.
- Hold the starting way, raster, detector, mode and settings common across direct comparisons wherever the interfaces allow. Label any difference.

## Review focus

1. A reader can distinguish a detector's interpretation of a colour from a tracer's choice of a route.
2. A synthetic generating line, an input way and a computed preview have distinct labels and line styles.
3. A comparison reveals which version of B ran and whether it started from the original way or another method's result.
4. Reduced or refused smoothing is visible in the outcome. A turn that still cuts the corner deserves mention even if it passed the guards.
5. Readers can find the same spot across figures and follow the argument with the equations covered.

### Task 1. Collect the evidence for three recurring examples

**Files.** Create `docs/methods/README.md` as the reproduction note. Use the standalone `docs/methods/MethodsPaperExamples.java` against the released JAR. Keep intermediate output under `build/methods-paper/`.

- [x] Verify the tag with `git rev-parse 'v0.22.0-rc.20^{commit}'`. Read `PublicGuiSmokeFixture` for a public raster and way entering the plugin, `SyntheticHeatmapScene` for independent input and reference geometry, and `RefinementSmoothingAdapterTest` for binding a selected parent. Reuse their setup where appropriate.
- [x] Prepare three deterministic scenes. Give the **bright bend** a displaced starting way. In **two thin strands**, preserve two continuous ridges while their relative strengths change sides. In the **wrinkled switchback**, keep the genuine apex and a nearby small wobble visible in the same crop. Record generator parameters and scale. Inspect the rasters before running the methods.
- [x] Run Legacy, A and B in Precise Shape on the common bright bend and two-strand inputs. Use actual production geometry and record how each detector raster entered the calculation. On the switchback, run the selected parent tracer and pass that exact preview independently to Medium and Strong Smoothen. Record the original input and the selected parent separately. If refinement is illustrated, save its parent too.
- [x] Save the mode, detector, B execution path, outcome, coordinate frame, final preview coordinates and smoothing disposition with each run. Record a refused attempt by its reason. Never draw a substitute output. Associate every numbered example with its emitter and regeneration command in the reproduction note. Use the `javac` and `java` commands in `docs/methods/README.md`.
- [x] Regenerate once with identical settings. Compare the input rasters, resulting coordinates and dispositions; exclude timestamps and timings from the comparison. Spot-check one exported point against the production result in each coordinate frame. Record actual outcomes before drafting claims of advantage.

### Task 2. Draw the figures

**Files.** Place the illustrated panels in `docs/methods/`. Keep a small rendering script there if the capture tooling does not already reproduce the figures.

- [x] Make opening panels for all three cases showing the heatmap and input way. Mark the same two sampling cuts in the thin-strands case wherever it recurs. Plot the measured signal across those cuts to explain how peak brightness can change sides along two continuous traces.
- [x] Overlay each method’s stored preview at the same scale and crop. Add details where they matter, such as a single band dividing or the line turning at the apex. Label a conceptual sketch explicitly if one is useful. Supply the actual output separately.
- [x] Render parent, Medium and Strong for the switchback using the same limits. Inspect the approach, apex and exit; note a smaller wobble, loss of turn width, a rejected change or an unchanged parent as the evidence warrants.
- [x] Inspect at normal reading width and on a narrow display. Keep the signal visible, distinguish lines without relying on colour alone, and give every image a caption and alt text. Record how to regenerate the panels in the reproduction note.

### Task 3. Write and verify the paper

**Files.** Create root `METHODS.md`. Add one introductory link in `README.md`.

- [x] Open with the three pictures and the choices they pose. Explain what a cross-section measures. Give Legacy, A, B and Smoothen one section each. Revisit the named examples to explain where each method helps and where it struggles. Close with the practical distinction between a proposed line, a result requiring review and an edit the mapper can apply.
- [x] Trace every formula back to the tagged source. Start with `RidgeTracker` for seed, continuation and weak evidence; `CorridorEngineAdapter` and its delegates for bands, association and mode-specific behaviour; `ProbabilisticTraceEngine` and its dispatch callers for B's objective and actual execution path; `RefinementSmoothingAdapter` for Gaussian proposals, anchors and guards. Explain each rule first in words, then define the equation's symbols, units and score direction. Put revision-pinned source pointers at the end.
- [x] Explain Move Existing Nodes, Precise Shape, selecting a detector result, stepping back and applying the reviewed geometry. Give distinct examples of image ambiguity, a computation limit and a safety refusal where relevant. Restrict numeric speed comparisons to comparable measured runs.
- [x] Check every output panel against its saved geometry and every comparative claim against its panel. Read once with equations covered. Render the Markdown with GitHub-compatible maths, inspect figures and formulas at desktop and narrow width, follow the README and source links, then run `git diff --check`. Record any rendering check that could not be performed.
- [x] Review the complete documentation and figure-generation delta. Commit only the paper, README link, public assets and the tooling or instructions needed to reproduce them.

## Completion evidence

The exporter ran twice offline on the released RC20 JAR; 78 corresponding inputs, geometries and receipts matched byte for byte. Both fixed-end B examples used the earlier calculation. Medium and Strong independently changed the same switchback preview. The paper gives the accepted tip displacements. Seven illustrations, relative links, GitHub-dialect Markdown structure and equation syntax were checked locally. Hosted GitHub rendering was outside the local check.

One independent Sol review checked the tagged sources, receipts, geometry and wording. The final figures distinguish generating lines, original ways and previews. The text identifies the B execution conditions and probability denominator, identifies the illustrative pixel columns and describes the accepted corner cut.
