# Which setting should I change?

[First use](README.md) · [Examples](USER-GUIDE.md) · [Troubleshooting](TROUBLESHOOTING.md)

| I want to… | Where to go |
| --- | --- |
| Connect a heatmap or replace expired cookies | [Paste a cookie header](#paste-from-the-josm-strava-heatmap-extension) |
| Keep the same nodes or follow a tighter bend | [Starting alignment](#starting-alignment) |
| Stop following a neighbouring path | [Search distance](#search-distance) |
| Compare proposals from different colours | [Colour choices](#colour-choices) |
| Find shorter or fainter paths | [Scan thresholds](#scan-thresholds) |
| Review findings without zooming in | [Map navigation](#map-navigation) |

Alignment changes one selected way after your approval. Missing Highway
Review looks for areas to inspect. Their distance settings are independent.

## Paste from the JOSM Strava Heatmap extension

For **alignment with an existing visible heatmap**, leave the four access
fields empty. For the **managed layer** and Missing Highway Review, use your
own signed-in Strava session for OpenStreetMap editing. The plugin needs four
access values. Read how JOSM stores and removes them before you paste. [Credential storage and removal](README.md#credential-storage-and-removal)

1. Install the **JOSM Strava Heatmap** browser extension in Firefox or a
   Chromium browser. [Extension and installation links](https://github.com/zekefarwell/josm-strava-heatmap#installation)
2. Sign in to Strava, open the [Global Heatmap](https://www.strava.com/maps/global-heatmap),
   and click the orange grid on the right side of the map.

   ![Orange grid button that opens the extension panel.](docs/guide/strava-extension-button.png)

3. In the extension panel, click the copy icon beside **Cookie Header**.

   ![Cookie Header and its copy button, with all cookie values hidden.](docs/guide/strava-copy-cookie-header.png)

4. In JOSM, open **More tools → Heatmap Layer Settings**. Click
   **Paste cookie header...**, press `Ctrl+V` and then `Enter`.
   Confirm all four access fields are filled.
5. [Choose the activity and colour and save](#save-and-check-access).
   WayHeatmapTracer uses its own activity and colour settings for the
   managed layer. The extension’s **Open in JOSM** button serves a different
   workflow that adds the imagery directly.

## Copy the four values

1. Open the Global Heatmap in your browser and sign in to Strava. In the
   browser’s developer tools, open **Network**, reload the heatmap and
   select a successful heatmap tile request. Look in its request cookies.
2. In JOSM open **More tools → Heatmap Layer Settings** (`Ctrl+Shift+U`).
   Copy just these four values into their matching fields.

   | Cookie name | Field contents |
   | --- | --- |
   | `CloudFront-Key-Pair-Id` | Key pair ID |
   | `CloudFront-Policy` | Policy |
   | `CloudFront-Signature` | Signature |
   | `_strava_idcf` | Session value |

If you assemble a header manually, use semicolon-separated `name=value`
pairs without the `Cookie:` prefix. Copy only the four cookie values above.

### Save and check access

Choose the activity and colour, leave **Intensity source** at
**Color mapping** and press **OK** to save. On first use, **Continue**
records your acknowledgement of the [OSM editing purpose](docs/strava-imagery-use.md).
**Cancel** stops activation and its network check. The values were already
saved when you pressed **OK**.

With a map open, the plugin checks up to five visible tile locations.
Success is silent. If it reports an authentication error, replace all
four values from a fresh session. An area with no tiles cannot establish
whether your session works. Try a view with known activity.

**Strava activity** selects `all`, `ride`, `run`, `water` or `winter`.
For example, try `run` to help distinguish a footpath beside a popular cycle
route. **Strava color** changes the displayed palette. The choices are
`hot`, `blue`, `bluered`, `purple` and `gray`.

## Starting alignment

Open **More tools → Heatmap Layer Settings** (`Ctrl+Shift+U`). Changes
apply to the next alignment. Existing installations keep saved choices.

| Control | Start with | Change it when… |
| --- | --- | --- |
| Starting algorithm | Legacy | You regularly prefer [Corridor A on parallel traces](USER-GUIDE.md#4-two-parallel-traces) or [experimental B on clear bends](USER-GUIDE.md#5-a-clear-bend). Either is also available in the preview. |
| Alignment mode | Move Existing Nodes | A few straight segments cannot represent the path. **Precise Shape** can change the number of nodes. |
| Alignment source (A and B) | Automatic | You deliberately want to use another visible imagery layer. Automatic prefers the managed tiles when configured. |
| Intensity source | Color mapping | You have imagery where brightness or transparency directly indicates activity. |

**Legacy** uses managed tiles when configured. Otherwise the plugin looks
for the visible managed layer, then **Exact heatmap layer title**, then
a name matching **Fallback layer regex**. A regex is a pattern for matching
layer names. Use the exact title if several layers might match.

With **managed tiles**, the plugin reads the original images at a fixed
zoom. With **visible imagery**, it asks JOSM to render the selected extent
and restores your view afterwards. You can align a way that extends beyond
the screen. Missing Highway Review, by contrast, scans the current view.

## Search distance

For managed tiles, start with **Search half-width (m)** of **25**.
That means 25 m on each side of the way. This also applies to rough sketches.
If a parallel road lies 15 m away and the intended trace is only 3 m away,
try a narrower search, for example 7 m. If the correct trail falls outside
the search, widen it again or improve the sketch.

**Retry with wider search...**, when offered, runs the unchanged selection
again with fresh measurements. That one-time retry has a separate 14 m
ceiling. It cannot widen a search already at 25 m.

| Sampling control | What it changes |
| --- | --- |
| Inference zoom and validation zoom | Managed tile levels used to trace and check the way. Start with 15 and 13. |
| Sample step | Spacing between samples on managed imagery. Start with 1.56 m. |
| Inference mode | For managed Legacy, start with **Stable fixed scale**. **Raw high-resolution** uses source tiles directly and may need more resources. |
| Cross-section half-width and step | Distances in pixels for rendered imagery. Legacy uses both directly. A and B use the pixel step and the larger of the converted pixel half-width and the search half-width in metres. |

## Colour choices

Three options with similar names have different effects.

| Option | What it does |
| --- | --- |
| **Run alternative detector mappings on current source** | Tries other ways of interpreting the same image. Useful when the best proposal is hard to spot. |
| **Aggregate all managed color schemes into one intensity map** | Requests all five colours and combines their evidence into another candidate. All five must be available. |
| **Show aggregate intensity layer** | Displays the combined intensity in white on a separate layer. It loads colours for display and does not change the alignment choices. |

The first two options require **Color mapping**. Managed tiles support both.
For visible imagery, Legacy supports the first. For visible A or B use
**Color mapping** with both options off. Direct luminance, max channel
and alpha each run one detector. They work with Legacy on either source
and A or B on managed tiles.

## How the scanner reads colours

**Missing Highway Review** scans only the selected heatmap. On
recognised Strava tiles the scanner uses the colour order in the original PNG.
With matching coverage and settings, expect similar results across the five
colour schemes. The scanner skips the faintest band in every scheme because
Blue-red hides it.
The weakest shared band needs a continuous line on either side in Faint mode.
Other image formats or unrecognised palettes use rendered colours.

## Junctions and cleanup

- Leave **Adjust junction and endpoint nodes** off to keep Legacy anchors
  fixed. A and B have their own **Junction policy**. Rebuilding connected
  ways requires **Reattach** and an eligible junction. Inspect every connection.
- Leave **Allow aligning without downloaded OSM area** off for ordinary
  editing. It is for local scratch drawing without downloaded OSM coverage.
- Leave **Use nearby parallel ways as alignment context** off. Legacy
  ignores this saved compatibility option and ordinary A and B reject it.
  The saved wider discovery radius does not expand ordinary searches.
- Open **More tools → Geometry Cleanup Settings...** or use **Geometry
  cleanup...** in settings. Cleanup is off by default. It affects future Corridor A
  Precise Shape candidates. **Reduce points only** keeps the coordinates
  of retained points. Conservative, Balanced, Strong and Custom can also
  change the shape. Compare the original and cleaned proposals when both
  are offered. The preview reports skipped and partial changes.
- For an existing preview, use [Smoothen](USER-GUIDE.md#6-a-wobbly-switchback)
  instead. Saving cleanup settings alone never edits OSM.

## Scan thresholds

Open **Missing Highway Review → Settings & details**. After a change,
click **Scan this view** again. Upgrades keep your previous settings.

![Minimum trace length follows the curved line. Highway tolerance measures sideways to the dashed mapped way.](docs/guide/distances.svg)

| Setting | New installation | How to tune it |
| --- | --- | --- |
| Minimum trace length | 10 m along a trace | Try 5 m for short connections or 25 m to skip small fragments. |
| Highway tolerance | 7 m sideways | Increase it if small offsets beside mapped roads are distracting. A larger value may hide a separate nearby path. |
| Trace sensitivity | Faint continuous traces | Choose Standard to suppress more weak marks. |

Length follows bends. For example, two supported stretches of 6 m and
5 m on the same linked line contribute 11 m, even if they curve. A small
gap may be bridged but adds no length. Separate traces do not add together.
On a loop, one stretch can continue past the scanner’s starting point.
A crossing, a weak patch or incomplete coverage may split it. The 5 m setting
can reveal short connections, but also produces more alerts to inspect; test
it in a familiar area before relying on it.

A single trace 3 m beside a track and following its direction should
usually count as mapped at 7 m tolerance. A path crossing the track can
still qualify on either side. A distinct parallel strip can also qualify
if the road has its own trace and the two are clearly separated.

Faint can follow dim bends and diagonal steps when the line continues.
A few isolated dots or pixels touching only at their corners may still be
missed. [Check what the scanner saw](TROUBLESHOOTING.md#why-was-this-line-skipped).

## Map navigation

| In view only | Keep zoom | When you select a finding |
| --- | --- | --- |
| Off | Off | The map fits the selection. |
| Off | On | The map centres the selection at the current scale. |
| On | Off | The map stays still and the list follows the view. |
| On | On | One finding is centred. A range leaves the map still so the filter stays stable. |

**Fit selection** or `Enter` with the list focused always shows the whole
selection. Use **All types** to switch between missing ways and suspicious
deviations. In **Settings & details**, use **Show findings** for status
filters, **Coverage overlay** for skipped areas, and **Clear area marks**
or **Clear all marks** to reset progress. **Back to findings** returns to the list.

## Diagnostics

Use **Verbose logging** for any starting algorithm. **Debug overlay** and
**Enable preview candidate rating mode** apply to Legacy. The latter lets
you score alternatives for calibration. Leave them off for ordinary editing.
[How to record a problem](TROUBLESHOOTING.md#report-a-problem) ·
[Technical settings and detector details](DEVELOPMENT.md#advanced-alignment-settings)
