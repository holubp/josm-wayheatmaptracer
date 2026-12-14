# Eight ways to use WayHeatmapTracer

[Install and set up](README.md#install-or-update) · [Settings](SETTINGS.md) · [Troubleshooting](TROUBLESHOOTING.md) · [Shortcuts](#keyboard-shortcuts)

| What are you trying to do? | Start here |
| --- | --- |
| Correct a mapped way | [1. Forest path](#1-a-displaced-forest-path) · [2. Rough sketch](#2-a-rough-sketch) · [3. Junctions](#3-a-long-way-with-junctions) |
| Improve a preview | [4. Parallel traces](#4-two-parallel-traces) · [5. Bend](#5-a-clear-bend) · [6. Switchback](#6-a-wobbly-switchback) |
| Find places to investigate | [7. Missing path](#7-a-possible-missing-path) · [8. Misplaced path](#8-a-possible-deviation) |

In JOSM, a *way* is the line you edit. A *node* is a point on it. A *trace*
here means a strip of activity on the heatmap. Several people travelling along
one trail can leave several strips. One bright strip can also hide two trails.
Check the ground evidence before you change the map.

## 1. A displaced forest path

**Problem.** The aerial photo shows only trees. You know the trail bends
north, but the mapped path cuts across a clear band of activity.

**What to click.** Download the area and display the heatmap. Select the path
and press `Ctrl+Shift+Y`. On a new installation this runs **Legacy** in
**Move Existing Nodes**. If you have changed the defaults, you can check them
in **More tools → Heatmap Layer Settings**.

![The blue proposal follows a bend, while the dashed orange mapped way runs almost straight between the same endpoints.](docs/guide/preview.svg)

**What to expect.** The solid blue line shows the proposed way. The dashed
orange line shows the original. The endpoints stay put. Zoom out to check
both ends, then zoom in on the bend. The preview stays open while you pan,
zoom and toggle layers. If the result fits, **Apply** makes one JOSM edit.
Use **Cancel** or **Close** to leave the map unchanged.

**Watch for** a short jump from one trace to another. Look at the whole
route, including the approach to a fork. A brighter track may lead to a
different destination. If none of the proposals fits, cancel.

## 2. A rough sketch

**Problem.** A verified path winds through a clearing. Your sketch has only
three nodes. However far you move the middle one, the way still has only
two straight sections.

**What to click.** Draw a rough way close to the path, including the main
turns. Select it and use **WayHeatmapTracer: Align Way to Heatmap Precisely**
to run **Precise Shape** once. [Find its active keyboard shortcut](#keyboard-shortcuts).
Alternatively, set **Alignment mode** in settings and align normally.

![With only three existing nodes the preview misses two bends. Precise Shape can add points to follow both.](docs/guide/shape.svg)

**What to expect.** Precise Shape can add or remove points and reuse existing
nodes. Compare the node changes in the preview. From a Move preview you can
also open the arrow beside **Refine using A** or **Refine using B** and
choose **Run in Precise Shape**. Later steps use that mode until you undo
the change. The saved starting mode stays as it was.

**Watch for** the wrong branch on a rough sketch. The plugin uses your
[usual search width](SETTINGS.md#search-distance) even for a two-node
sketch. Draw the intended bends more closely if several paths are nearby.

## 3. A long way with junctions

**Problem.** You want to correct a stretch of track without moving either
of its two junctions.

**What to click.** Select the way, press `Ctrl+Shift+J` (**Select Longest
Junctionless Segment**) and check which endpoints JOSM selected. Then press
`Ctrl+Shift+Y`. To choose a particular stretch, select a node inside it
before pressing `Ctrl+Shift+J`. Include the way in your selection if several
ways share that node.

![Two orange T junctions. The selected stretch starts one node after the first junction and ends one node before the next.](docs/guide/junctions.svg)

**What to expect.** The first shortcut only changes the selection. With a
way alone it chooses the longest usable stretch. At a branching junction
it stops one node short. A simple end-to-end continuation can stay at the
end of the selected stretch.

**Watch for** a short stretch with too few safe nodes. To choose your own
limits, select the way and exactly two nodes on it, then align directly.
For a roundabout, select the way alone to trace the whole ring. The closing
node stays fixed. Two unique nodes on a ring select the arc between them in
the way’s stored order. Check that arc before applying.

### Shared nodes and crossings

Keep connections unless you know the way should be separate. A crossing
with another way does not automatically connect the two. For example, check
a stream crossing for a bridge, culvert or ford. You decide the tags.

If you need to separate an existing connection, **Disconnect selected way
at shared nodes…** opens a chooser in supported previews. Check every
highlighted location in the new preview before confirming. Tagged nodes,
relations and incomplete data can rule this out. Disconnecting and aligning
form one undoable edit. [Exact conditions](DEVELOPMENT.md#stepwise-review).

## Comparing proposals

Each proposed line is called a *candidate*. Select one in the preview to
see it on the map. Different ways of reading the same colours can produce
different proposals. Select the one that best follows the path **before**
clicking a refinement button.

![Move preview controls with Undo, Redo, the A and B refinement menus and the smoothing strength next to Smoothen.](docs/guide/refine.png)

*In Move mode the arrows beside A and B let you switch to Precise Shape for a refinement.*

The review window hides while the operation runs. You can cancel the
calculation. When the window returns, compare the available results. Use
**Undo** in the review to go back, select another candidate and try a
different refinement. **Redo** restores a saved result. A successful new
refinement replaces the forward history for that choice.

For example, try Legacy → A → B. If B cuts a bend, use **Undo** once to
return to A. Apply A directly or try **Smoothen**. No intermediate step
edits the OSM layer. After **Apply**, use JOSM’s own Undo to reverse the edit.

| Preview status | What to do |
| --- | --- |
| Applicable | Check the line and connections before applying. |
| Review required | Read the warning, inspect the entire proposal and confirm only if you can justify it. Changing candidates clears confirmation. |
| Blocked | Inspect the reason. Choose another proposal, work on a shorter section or cancel. |

The plots below use invented heatmaps and real [recorded example runs](docs/methods/README.md)
from version 0.22.0-rc.20. Each tracer started independently from the same
original way in Precise Shape. They illustrate what to look for when comparing
results. A refinement starts from your selected line and may look different.
The plots use cyan for the proposal and dashed amber for the original.

## 4. Two parallel traces

**Problem.** A footpath runs beside a track. The preview starts on one and
ends on the other, although there is no connection between them.

![Legacy follows the bright bend in the upper plot. Below, the cyan preview jumps from the lower strand to the upper one between L and R.](docs/methods/trace-legacy.png)

**What to click.** Choose the best starting proposal and click **Refine
using A**. Follow the line from left to right, paying attention to the
section between L and R.

![In the same example, Corridor A stays on the upper strand at both L and R.](docs/methods/trace-a.png)

**What to expect.** Corridor A tries to follow one continuous strip. In
the lower plot it stays on the upper strip even where the lower one is
brighter.

**Watch for** a continuous line on the *wrong* path. Check which junctions
it reaches. If you need the lower strip, compare the other candidates or
return to the previous result.

## 5. A clear bend

**Problem.** The preview follows the right trail but flattens the crown
of a bend that stands out clearly on the heatmap.

**What to click.** Select that preview and click **Refine using B**.
Compare the start, middle and end of the bend using review Undo and Redo.

![Probabilistic B follows the bright bend closely in the upper plot. It changes strands in the lower plot.](docs/methods/trace-b.png)

**What to expect.** Experimental B can place the way close to the centre of
a strong trace. In this example the top bend rises 5 m above the original
way. B puts the crown about 5.3 m above it.

**Watch for** a shortcut between weaker lines, as in the lower plot.
A good fit on the bright bend tells you little about the next fork.
B can take longer. If necessary, work on a shorter stretch.

## 6. A wobbly switchback

**Problem.** The approach to a hairpin zigzags slightly. The tight turn at
the end is real and must stay.

**What to click.** Choose the best preview. Select **Medium** next to
**Smoothen**, then click **Smoothen**. Compare with **Strong**. Use **Undo** to return to the original
if both lose the shape.

![A switchback before smoothing, with Medium and with Strong. The stronger setting pulls the tip farther inside the bend.](docs/methods/smoothen.png)

**What to expect.** Both strengths start from the same selected geometry.
Changing strength lets you compare them fairly. Here both reduce the wiggle
on the lower arm.

**Watch for** the turn getting narrower, a new crossing or a shortcut across
the tip. Strong pulls this tip about 2.4 m inward compared with the
unsmoothed line. A result can pass the checks and still be worse.

## 7. A possible missing path

**Problem.** A strip of activity follows a mapped track. A second strip runs
beside it, separated by a clear gap.

**What to click.** Open your editable OSM layer and one visible managed
heatmap in Web Mercator. Choose **More tools → Missing Highway Review**
and **Scan this view**. In **All types**, choose **Missing ways**.
Select a row, then zoom out to check where the two paths meet.

![On the left two separate strips are visible and one follows the dashed orange way. On the right a single strip runs beside the way.](docs/guide/two-findings.svg)

**What to expect.** On the left the mapped way already has activity on it.
The other strip may be a missing path. Check aerial imagery, survey notes
or your own GPS tracks. If you can verify a separate path, draw and tag it
yourself in JOSM.

**Watch for** a faint edge of a busy road, temporary activity or a line
with no public access. A small sideways offset can also produce a false
alarm, including near road joins. Short traces at mapped joins are handled
more carefully, but review each remaining alert. The scan compares against
`highway=*` ways. A ski piste with only piste tags can therefore show up.

## 8. A possible deviation

**Problem.** In the right-hand example above there is just one strong
trace, offset from the mapped road. The road may be misplaced.

**What to click.** Filter for **Suspicious deviations** and select a row.
Tick **Keep zoom** to centre the next result without changing scale.
Hide the heatmap to check other imagery. Select one finding and use
**Copy debug info** if you want to see the distance to the nearest road considered.

![Example review panel. Use All types to filter, Keep zoom to preserve scale and Fit selection to see the selected findings together.](docs/guide/review.png)

**What to expect.** The finding points you to a place to investigate. If
you verify that the existing way needs moving, select the OSM way itself
and follow [example 1](#1-a-displaced-forest-path). Show the heatmap and
scan again to check the edited map.

**Watch for** a whole area shifted in the same direction. Compare several
nearby features before moving a single road. The heatmap itself may be offset.

## Working through the list

- Choose **Ignore** for a suggestion you have ruled out, **Done** after
  checking it, or **To review** to reopen it. Select one area at a time
  to mark it. Marks last for this session and leave OSM data unchanged.
  Use **Settings & details → Show findings** to revisit marked areas.
- **In view only** limits the list to findings crossing the current view.
  Pan or zoom to update it. Even a line with both ends off-screen can qualify.
- Ctrl-click individual rows or Shift-click a range. **Fit selection**
  or `Enter` with the list focused shows the whole selection.
  [See how the two zoom options interact](SETTINGS.md#map-navigation).
- In 0.23.2 you can keep reviewing after edits, Undo, Redo or hiding the
  heatmap. Highlights and **Copy debug info** still describe the original scan.
  When **OSM data changed** appears, show the heatmap and rescan.
  Changing the data layer, heatmap source or scan settings needs a new scan.

## Keyboard shortcuts

| Action | Shortcut requested by the plugin |
| --- | --- |
| Heatmap Layer Settings | `Ctrl+Shift+U` |
| Align Way to Heatmap using saved settings | `Ctrl+Shift+Y` |
| Select Longest Junctionless Segment | `Ctrl+Shift+J` |
| Move Existing Nodes once | `Ctrl+Alt+Shift+M` |
| Precise Shape once | `Ctrl+Alt+Shift+S` |
| Previous or next finding | `Alt+Shift+Left` or `Alt+Shift+Right` |
| Ignore or mark done | `Alt+Shift+I` or `Alt+Shift+E` |
| Export Last Alignment Diagnostics | `Ctrl+Alt+Shift+D` |
| Export Heatmap Calibration Tiles | `Ctrl+Alt+Shift+P` |

JOSM can assign a different key when a shortcut conflicts. For example, on a
clean JOSM 19555 profile, **Save Session As** used `Ctrl+Alt+Shift+S` and JOSM
assigned `Alt+Shift+F1` to **WayHeatmapTracer: Align Way to Heatmap Precisely**.
To find or change your current binding, search for **WayHeatmapTracer** or
**Missing highway review** in **Preferences → Keyboard Shortcuts**.
[JOSM keyboard shortcut settings](https://josm.openstreetmap.de/wiki/Help/Preferences/Shortcuts)

The two one-time alignment commands are shortcut-only. Both exports are
under **More tools → Diagnostics**. Review shortcuts work while the sidebar
is open and focus is on the map or in the panel, outside text fields. If a
review key is already taken, assign a free key in preferences or use the
sidebar button.
