# How WayHeatmapTracer follows a heatmap

A heatmap can show a path more clearly than the mapped way. It can also show two paths where the map has one, or a broad ribbon where the mapper needs a single line. WayHeatmapTracer proposes lines that you can inspect in JOSM. This paper follows three small examples through the algorithms shipped in **0.22.0-rc.20**.

![Three synthetic heatmaps with their original mapped ways and dotted generating lines. A straight way misses a bright bend, another runs between two strands, and a third follows a hairpin with a wavy approach.](docs/methods/examples.png)

*Start with the amber dashed way in each panel. Purple dots mark the lines used to generate the heatmap. On the bright bend the destination seems obvious. On the two strands, follow each one from left to right before deciding where to put the way. On the switchback, look for a small wrinkle on the lower arm and a much larger turn at the right.*

**Legacy** is the quick first pass when a way is displaced. **Corridor A** is useful when the main question is which continuous strip to follow. **Probabilistic B** can place a line precisely on a well-supported bend while weighing other possible positions. **Smoothen** starts from a preview you have already chosen and can take a wobble out of it. The examples below show why each choice still needs your eye. They use invented imagery with known shapes. All three tracers start from the same way and the same pixels in each comparison.

## What the plugin sees

Imagine walking along the dashed way and looking first to your left, then to your right. At intervals the plugin takes just such a **cross-section** through the image. A *detector* turns each pixel colour into a number. The mapping depends on the palette. The white centre of a Hot trace and the coloured centre of a BlueRed trace can both indicate heavy use. A *tracer* takes the measurements along the way and joins a succession of sideways positions into a line. Changing the detector can therefore give the same tracer a different answer.

![Two plots of measured pixel intensity against sideways distance. The left cut has a higher peak near minus three metres and the right cut has a higher peak near plus three metres.](docs/methods/cross-sections.png)

*Cuts L and R in the opening picture, read from bottom to top. Dots are individual grayscale source pixels. These illustrative cuts extend beyond the configured search width. Both peaks appear in both cuts. Simply joining the brighter peaks would require crossing the dark strip between them.*

## Legacy · following peaks

Legacy starts from promising peaks in the first informative cross-sections. For each starting choice, it keeps a running score for paths to peaks further along. Brightness, the slopes on either side of a peak and agreement between filtered and unfiltered measurements add evidence. A sudden sideways step loses points. Reversing the direction of that step loses more. Across an unsupported slice the tracker carries the previous offset forward. A line drawn across a gap can therefore look quite convincing even when the gap itself supplied no position.

One update of the released peak tracker can be written as

$$
S_i=S_{i-1}+E_i-0.16|\Delta_i|-0.12|\Delta_i-\Delta_{i-1}|-L_i-T_i .
$$

Here $\Delta_i$ is the change in sideways offset between slices, in tracker raster pixels. $E_i$ is the peak evidence, $L_i$ penalises an inferior local peak, and $T_i$ penalises distance from a target when retracing an anchored interval. Higher scores win. The preview also includes the later anchor and geometry steps, so this update alone does not determine every vertex.

![Legacy brings the straight way onto the bright bend. On the two strands its cyan line starts on the lower strand and switches to the upper one.](docs/methods/trace-legacy.png)

*Legacy recovers the five-metre displacement at the crown of the bend in one pass. On the lower panel it changes strands near the middle. Both halves follow bright pixels, but there is little evidence for the connecting step.*

## Corridor A · following a strip

A looks for a *band* in each slice. A band has width as well as a centre. A broad shoulder can belong to the same strip as a narrow bright core. A looks for bands that line up in successive slices, using their position and direction. It also examines the signal at coarser scales. Two thin strips can blur into one at a coarse scale; that observation can support continuing a corridor, but it does not locate a path halfway between the strips.

![Sketch of two narrow bands with separate centres in a fine slice and one broad band at a coarser scale.](docs/methods/bands.png)

*Diagram of the two-strand case. The two marks above locate possible paths. The broad band below supplies no third centre for the tracer to follow.*

Within a candidate strip, A compares sequences of sideways positions. In compact form its choice minimises a sum of position costs $D_i$, costs for consecutive positions $C_i$, and costs for changes of direction $K_i$:

$$
\sum_i D_i(u_i)+\sum_i C_i(u_{i-1},u_i)+\sum_i K_i(u_{i-2},u_{i-1},u_i).
$$

Here $u_i$ is an allowed sideways position at slice $i$. The solver remembers the last two positions because three points determine a turn. The position costs include agreement with the measured strip. In Precise Shape the released solver can work on selected rows and reconstruct intervening points. Move Existing Nodes must supply positions for the existing way nodes.

![Corridor A follows the bright bend and stays on the upper of the two thin strands through both marked cuts.](docs/methods/trace-a.png)

*A returned three choices on the strands. Its first preview stays on the upper strip even at L, where the lower strip is brighter. That preserves continuity. The image alone cannot establish which strip the mapped way represents.*

## Probabilistic B · weighing whole paths

B considers several positions in each slice. A sharp peak supported by neighbouring slices can place a point fairly precisely. Weak or spread-out evidence has less pull. B also weighs how far the line moves sideways, how its direction changes and where direct image support is missing. It scores sequences through the allowed positions and looks for distinct alternatives. Many small variations on the same bend can produce just one displayed route.

For a path $p$ in the search, its relative weight has the form

$$
w(p)=m(p)\exp[-E(p)/T] .
$$

$E(p)$ is the combined cost, $T$ sets how strongly cost differences count, and $m(p)$ accounts for how the discrete states represent position. Divide by the sum of weights of all admissible paths through the evaluated states, including paths that never appear in the preview. This gives a conditional path probability. It says how a path compares with the other possibilities represented there. It cannot tell a mapper how likely the path is to exist on the ground.

![B centres on the bright bend. Between the marked cuts on the thin strands it makes a short diagonal crossing from the lower strand to the upper.](docs/methods/trace-b.png)

*B puts the crown at 5.29 m on the generated 5 m bend. On the strands it switches sides. Both runs started from the original way with fixed endpoints. This rules out source-based V2 on an initial trace, so both used the earlier B calculation and both requested review.* RC20 can also use its source-based V2 calculation when it can identify a supported group of strands. The live selector distinguishes a balanced group on an eligible initial trace from sparse strands in an eligible refinement with fixed ends. If a case does not qualify, eligible inputs can take the earlier path. A V2 result itself requires review.

## Smoothen · removing a wrinkle

Smoothen takes the selected line and forms a weighted average of nearby positions along it. The closest parts count most. It uses the sideways component of the suggested movement, measured against the frozen capture. For a neighbour $t$ capture pixels along the line, the weight is

$$
w(t)=\exp[-t^2/(2\sigma^2)],\qquad \sigma=20/3,\qquad |t|\le20 .
$$

Medium allows up to one capture pixel of sideways movement and Strong allows two. Both look the same distance along the line. Protected points stay fixed. The plugin checks the whole proposed shape and edit plan, tries smaller movements if necessary, and can retain the parent. A crossing can trigger a safety check. A geometrically legal shortcut can still be a poor fit.

![Three views of the same switchback. Medium and Strong soften the small wobbles on the lower arm. The tip moves progressively inward from the centre of the bright turn.](docs/methods/smoothen.png)

*Both strengths started from the top Legacy preview and passed at full scale. The tip reached 21.59 m east in Legacy, 20.40 m in Medium and 19.20 m in Strong. The centre of the generated turn reaches 22 m. Strong cuts further inside the turn despite passing the safety checks.*

## From preview to edit

Move Existing Nodes keeps the node sequence. Precise Shape can change that sequence while respecting protected points. In the review window you can accept the selected detector result, refine it with A or B, or smooth it. Step back to compare against the parent or try a different choice. A review warning can mean two plausible routes compete. An exhausted work budget means the search stopped. A failed geometry or stale-data check can make Apply unavailable even on a line that looks good. Apply acts on the selected, validated preview.

The examples use [RC20 revision `eefa0711`](https://github.com/holubp/josm-wayheatmaptracer/tree/eefa07114e5ff888a83550262064ca7ea0cb8a7c). [Reproduce the figures and inspect the method sources](docs/methods/README.md).
