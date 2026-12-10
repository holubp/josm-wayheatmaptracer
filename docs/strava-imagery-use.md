# Strava Global Heatmap in WayHeatmapTracer

**Standing maintainer decision, 10 December 2026.** The supported purpose is human-reviewed editing of OpenStreetMap in JOSM. Routine release qualification reuses this decision and its tests. Reopen the affected decision when a feature changes the purpose, acquisition, retention or sharing of imagery, when the relevant terms or provider guidance materially change, or when evidence shows that the implementation exceeds its documented behaviour.

## What supports this decision

The 2014 correspondence concerned use of heatmap tiles in JOSM for editing. In 2019 a mapper specifically asked about finding, visiting and adding missing paths to OSM. Strava supported continuing that practice. Its general terms also restrict automated access and collection. The current-view decision below is the project's interpretation of this evidence. Strava has not specifically endorsed this plugin. [Original correspondence](https://lists.openstreetmap.org/pipermail/talk/2019-November/083564.html) · [OSM permission record](https://wiki.openstreetmap.org/wiki/Permissions/Strava) · [Strava Terms of Service](https://www.strava.com/legal/terms)

| Operation | Standing decision and release evidence |
|---|---|
| Current-view Missing Highway Review | A mapper opens an editable OSM layer, displays the heatmap and clicks **Scan this view**. Compare displayed originals with verified OSM coverage locally. Scan and rescan issue zero Strava requests. Gaps remain unassessed. The mapper chooses any subsequent edit. Review marks for this live workflow are session-local. |
| Imagery loading and existing tracing | The visible layer loads tiles as the mapper views the map. Managed tracing and its selected-source probe have their own request paths. Preserve their established scope. Changing the detector, sidebar or one-time acknowledgement does not extend it. |
| Off-screen **Prepare imagery** | Restrict live Strava prefetch to what written provider clarification expressly covers. Pending that clarification, develop and test preparation with generated imagery and a local server. A small downloaded OSM area, rate limiting, a valid login and a mapper acknowledgement do not establish an off-screen acquisition grant. This open question belongs exclusively to that extension. |
| Development and GitHub releases | Public CI uses generated or redistribution-cleared fixtures and a local transport for provider behaviour. Public artifacts use code, the JAR and approved test evidence. Keep real heatmap captures, private archives and credentials out of public jobs and artifacts. A live mapper trial can stay local. |

## First use

The optional missing-highway debug recording is an explicit local save by the mapper
for diagnosing the OSM editing workflow. It copies the locally available scan inputs
and cached original tiles near annotated findings and edits. The mapper chooses the
ZIP destination and whether to transfer it privately. Use generated recordings in
public tests. The recorder makes no imagery requests.

Show this once when the mapper first enables managed Strava imagery. **Continue** records the acknowledgement locally across plugin upgrades. **Cancel** leaves activation unconfirmed and makes no activation request. The acknowledgement records the mapper's purpose and grants no additional provider capabilities.

> I’m using the Strava Global Heatmap to review or edit OpenStreetMap. I’ll check each suggestion before changing the map.
>
> **Continue** · **Cancel**

## The one outstanding provider question

If pursuing live prefetch, the maintainer can ask Strava: “May an OSM mapper click Prepare once in JOSM to fetch only uncached Global Heatmap tiles at one zoom inside their downloaded OSM editing area, using their own access and a bounded tile count, solely for local review of possible edits? Which interface, caps, cache lifetime and rate limits should the plugin use? It would support cancellation and honour Retry-After.”

Give the proposed caps when making the request. Record the date, permitted interface and applicable limits here when an answer is available. Reference correspondence privately where required. Pending an answer, the current-view workflow and unrelated releases keep their existing gates.
