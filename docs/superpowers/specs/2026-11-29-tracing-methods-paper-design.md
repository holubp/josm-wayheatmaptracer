# Design for *How WayHeatmapTracer follows a heatmap*

## Reader and purpose

Write a short illustrated methods paper for an OpenStreetMap mapper who can recognise a good slide on the map and wants to understand how the plugin found it. After reading, they should be able to explain why two methods can draw different lines on the same heatmap, when each of Legacy, Corridor A and Probabilistic B has an advantage, and what Smoothen can change after tracing.

Deliver `METHODS.md` at the repository root, with a link near the introduction of `README.md`. Describe the re-released `v0.22.0-rc.20`, source revision `eefa07114e5ff888a83550262064ca7ea0cb8a7c`. Cite that revision in the paper. Aim for 1,200–1,500 words of main text. Let a small figure take the place of a long explanation.

## Approaches considered

One section per example makes comparisons easy but splits the explanation of a method across the paper. The chosen structure gives each method its own section and carries the same examples through them. Readers can follow a single case across sections or go straight to the method they use.

## Build the motivation around the examples

Introduce the examples with pictures where they first matter. Use a few memorable names that stay the same throughout. The following examples are proposed starting points. The author can choose better public fixtures that answer the same questions.

| Example | What the reader should see | Where to bring it back |
| --- | --- | --- |
| A bright bend | The mapped way lies to one side of a clear ribbon. Can a quick slide find it? Once close, how well does each result follow the centre around the bend? | Motivation, Legacy, A and B |
| Two thin strands | Both strands continue along the path, but the brighter one changes sides. Mark two cross-sections that show why joining the brightest spots would make a zigzag. | Motivation, explanation of sampling, comparison of all three tracers |
| A wrinkled switchback | A small sideways wobble and a genuine tight turn occur close together. Show the tip as well as the approach so a shortcut is visible. | Motivation, tracing a turn, before and after Smoothen |

Use the opening to explain why the plugin offers a choice. For Legacy, look for a case where a fast first pass from a displaced way is useful. For A, look for a case where following a strip of signal through neighbouring slices helps keep the line on course. For B, examine how precisely it centres a well-supported bend and how it handles competing strands. These are questions to test against the examples. Describe the advantage the output actually shows. A tie, a poor match or a run that stops at its work limit is a legitimate result. Keep the final comparison short because the reader has already seen the evidence.

## What each section must explain

- **What the plugin sees.** Start with the original way over the heatmap and one cut across the path. Use the same cut to show the signal read from the pixels. Explain how colour becomes a signal and why a bright pixel alone cannot tell us the true location of a path. Introduce distance along the way, sideways offset and signal strength here. Distinguish a colour detector from the algorithm that joins positions into a path.
- **Legacy.** Follow one choice from a peak in a cross-section to the next position and the complete proposed line. Explain how the tracker starts, handles a stretch with little signal, and produces alternatives. Identify a strength and show where a locally attractive peak can lead it astray.
- **Corridor A.** Illustrate how a single slice can contain several bands, what lets successive bands count as the same strip, and how the method chooses a line through it. Show what happens when strips merge or separate. Use the released Move or Precise calculation for the illustrated run and explain material differences between them.
- **Probabilistic B.** Explain how B weighs several sideways positions across successive slices and what makes a sudden jump costly. Distinguish evidence for a position from confidence that a whole route is right. State when RC20 uses its V2 path, when it can use the earlier B calculation, and which ran for each B figure.
- **Smoothen.** Begin with the selected preview and identify its parent method and colour detector. Put the original preview, Medium and Strong side by side. Explain what the released Gaussian smoothing changes, how scale and allowed movement are measured, which points stay fixed, and what happens if the proposed shape cuts a corner, crosses itself or fails another final check. Distinguish an unchanged preview from a successful geometry change.
- **From preview to edit.** Briefly explain what Move Existing Nodes and Precise Shape permit, how the mapper can step back and try another result, and why a plausible line can still require review or have no Apply option. Separate a shortage of image evidence from a safety refusal or a computation limit.

## Mathematics, figures and evidence

Give a plain-language explanation first. Follow it with the smallest set of equations needed to describe the actual choice, using GitHub Markdown math. Define symbols, units and which direction represents a better score. Where several rules act in sequence, a short sequence of steps can accompany the formula. Distinguish an illustrative rule such as “join the brightest spots” from the rule the released engine actually uses. Keep specialist terms only when they earn their place, and explain them on first use.

Place every figure next to the passage that needs it, including in the motivation. Use as many panels or close-ups as improve understanding. Repeat the base image, crop, scale, colours and line styles when comparing methods. Label the input way, each actual output and any reference line distinctly. Keep the heatmap visible under the overlay. Each figure needs alt text and a caption pointing out one feature the reader can find. Use relative asset links that work on GitHub.

Use shareable fixtures. Public synthetic heatmaps may have a known generating line. A mapper's preferred line on real imagery is a judgement and must be labelled as such. Keep private captures, tiles, coordinates and curated references local. Use actual RC20 output for claimed results, and label hand-drawn explanations as diagrams. For each comparison record the fixture, mode, detector, settings affecting the result and whether all methods began from the same way. If a panel shows B refining Legacy, identify the intermediate geometry. Give enough information alongside the assets or in a short source note for another contributor to regenerate the comparison. Support speed claims with comparable measurements if giving numbers.

## Editorial acceptance

Read the paper once with the equations covered. A mapper should still understand what each method uses, a reason to choose it and a reason to inspect its answer. Then check each equation and figure against the tagged implementation, including the actual path taken by B and Smoothen. Start with `RidgeTracker`, `CorridorEngineAdapter`, `ProbabilisticTraceEngine` and `RefinementSmoothingAdapter`, following their production calls. Keep the source pointers together at the end. Verify that the README link, figures and maths render. The author chooses the precise fixture variants, panel count and notation within these requirements.
