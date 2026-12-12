# Development Notes

For mapper instructions see [Quick start](README.md), [eight examples](USER-GUIDE.md),
[settings](SETTINGS.md) and [troubleshooting](TROUBLESHOOTING.md).

| Developer task | Reference |
| --- | --- |
| Build and qualify a JAR | [Build](#build) · [CI](#github-actions-ci) · [Validation profiles](#plugin-jar) · [Host qualification](#missing-highway-review-host-qualification) · [Versioning](#release-versioning) |
| Check a tracing change | [Selection](#selection-and-live-review) · [Settings](#advanced-alignment-settings) · [Corridor A policy](#corridor-a-tracing-policy) · [Regression fixtures](#fixture-based-regression-testing) |
| Inspect a failure | [Diagnostic files](#alignment-diagnostics) · [Tile failures](#managed-tile-troubleshooting) · [Bundle analysis](#local-bundle-analysis) |
| Replay or calibrate | [Format 15](#offline-format-15-replay-development) · [Confidence](#offline-confidence-calibration) · [Palettes](#palette-calibration-workflow) · [Cache extraction](#extract-tiles-from-josm-cache) |

The [methods figure guide](docs/methods/README.md) explains how to reproduce the paper’s examples offline against the released plugin JAR.

Benchmark comparison defaults to strict RC6 equality. The separately approved
`rc10-approved-numerical-readonly-v1` contract pins its two numerical parameter
identities and admits only original-OSM-bound read-only context extensions and
factual fixed-interval protection. Verify candidate authority and partition
against fresh original capture, not merely against another field of the same
archive. Native replay must preserve output-component, execution-work and
stored-plan validation checks; independently repeat each version. Keep replay
outside timed action latency. The operational manifest and mandatory two-case,
2× speed and cancellation gates are documented in
[the benchmark host guide](scripts/v022-benchmark-host.md).

Modern background attempts cancel the latest active state of their own sequence.
Worker cancellation or interruption retains the captured snapshot; late workers
cannot cancel a replacement attempt or overwrite an already terminal outcome.
Capture completion submits work only while it still owns the capturing state.
An attempt cancelled during capture returns its cancelled outcome without queueing
work; a rejected executor submission terminates the owned attempt as failed.
The default executor allows one running and one pending attempt. A cancelled
pending task retains its slot until drained; overload fails explicitly.

Modern edit-plan Apply and Undo must be called on the EDT by the owning UI/Undo
transaction. Off-thread calls fail before dispatching any mutation. Removed
uploaded nodes remain modified deletion tombstones for upload; never-uploaded
unused nodes leave dataset membership. Undo/redo restores the exact recorded state.

Pure corridor processing accepts `ProfileSamplingLocation` values with explicit
raster coordinates and ground chainage. `DetachedProfileSamplingLocation` derives
and validates its geographic, local metric, and raster association through immutable
transforms. Only the legacy `ProfileSamplingAnchor` provides a JOSM projected
coordinate; requesting that coordinate from a detached profile fails explicitly.
This input contract is a prerequisite for the modern A adapter, whose production
capture and pipeline integration remain separate work.

`MetricRegion.intersectsSegment` tests segment interiors, boundary contacts, and
collinear overlaps against each polygon in the region union. It preserves gaps
between polygons; endpoint containment alone cannot establish spatial exclusion.
`CollisionEnvelopeQuery` uses that helper after clipping geographic segments to the
certified local frame. Its versioned scan limits apply before copying way nodes.
Unknown/incomplete ways and ambiguous antipodal longitude arcs produce an explicit
indeterminate failure; fully known remote geometry is excluded normally. Live
snapshot producers and Apply/preview validation still require integration.

Modern scalar capture uses explicit analytic input transforms and resamples into an
exact metric grid. Managed world-pixel boundaries and visible first-pixel-center
conventions remain distinct. The immutable field records both vertex validity and
complete interpolation-cell support, so gaps cannot disappear between valid output
vertices. Filtering propagates that support; consumers use `sampleBilinear` instead
of reconstructing interpolation from four valid vertices alone.

Capture admission checks separate 512 MiB peak-working and 256 MiB retained-component
limits before pixel processing. Checked accounting includes output fields, geometry,
resolution samples, lineage strings and their backing arrays. These component limits
do not replace the required shared attempt budget for capture, solvers and refitting.
Live capture producers plus raster and full-edit-plan replay still require integration.

The isolated `GeometricCurvatureOperator` evaluates fine-mesh curvature against
explicit inverse-metre targets with exact Huber loss and current-length quadrature.
Its analytic gradient includes the derivative of those weights. Count admission
precedes target copying, and staged inverse-length arithmetic avoids overflow and
subnormal intermediate precision loss. Regression tests cover straight unequal
spacing, collinear insertion, nonzero targets, both Huber branches, finite differences,
and coordinate scales through `1e162`. This helper has no production refitter caller;
frozen image fields and supported target inference remain required before integration
into the fitting objective.

Modern probabilistic profiles retain independently localized lateral modes using
local prominence, noise, and uncertainty. A stronger distant ridge must not erase
a weaker coherent mode. Image direction is measured around each lateral mode by
an 18-heading two-sided descriptor; unknown, censored, and resource-limited support
remain explicit. Direction costs consume the selected mode's support, including
the narrowly identified legacy constructor path. This component evidence does not
complete shared final-geometry localization, live capture, or modern routing.

Shared modern route evaluation re-extracts local scalar modes along the proposed
route normal. Presence and localization remain separate: uniform brightness does
not establish a center, while faint coherent contrast can provide measured support.
Ambiguous or censored evidence remains non-direct, including at invalid-support
boundaries. The image engine's ownership and candidate summaries consume those
fresh measurements; topology-only occurrences remain protected from that upgrade.

Zero-length image-search connectors advance the ordered anchor phase without
resetting incoming heading. Final evaluation skips their zero physical contribution
while preserving occurrence identity for topology checks. Capture-cell validity is
shared by route sampling, probabilistic profiles and measured image orientation.
The route query re-extracts modes and is not a frozen differentiable objective:
production refitting still requires frozen branch-owned fields and curvature targets.

## Build And Test

Build and run the test suite from repo root:

```bash
sh gradlew test build
```

The built plugin jar is written to `build/libs/wayheatmaptracer.jar`.

Debug calibration bundles can be summarized with:

```bash
python3 scripts/analyze-debug-bundles.py /path/to/debug-bundles --raw-csv build/debug-candidates.csv
```

The script expects exported last-slide debug bundles. It reads old bundles with `candidate-metrics.csv` and `candidate-ratings.json`, and uses the corridor CSV files when present. It groups detector performance by visible color, intensity source, subjective rating, SNR, gradient evidence, corridor existence/localization confidence, longitudinal coverage, containment, center wander, lateral acceleration, endpoint approach, Gaussian-scale persistence/drift/conflicts, detector-attempt status, grouping decision, and negative feature tags. Format-5 inputs also report plugin version, ranking components, topology evidence, and physical-distance sanity warnings; format 4 and older are explicitly marked as potentially containing raster-space values in metre-labelled columns.

Format-6 bundles additionally report authoritative projected/ground/native scale fields, canonical bridge ownership, and `detector-performance.csv`. The analyzer reports each detector's sampling, extraction, scale association, tracking/grouping, exact optimization, diagnostics serialization, projection, total/unaccounted time, and transition-to-profile-cost ratio. Format-5 visible-rendered metre fields are explicitly marked untrusted because they used JOSM projection units as metres; managed format-5 source-tile distances remain usable.

Slide roughness and heatmap plateau behavior can be quantified with:

```bash
python3 scripts/analyze-slide-undulations.py /path/to/debug-or-outer.zip --csv build/undulations.csv --json build/undulations.json
```

This script accepts either last-slide debug zips or outer zips containing them. It reports before/after geometry roughness, selected candidate roughness, high-frequency lateral offset residuals, profile support widths, peak counts, gradients, SNR, and source-pixel-scale roughness so detector and smoothing changes can be tuned from exported evidence instead of screenshots.

When consecutive bundles represent repeated slides, the script recognizes that the earlier applied geometry is the later original geometry and reports point growth, length change, bidirectional mean/p95/maximum drift, applicable-candidate count, and warning deltas.

Validate the independent pixel-to-ground conversion matrix with:

```bash
python3 scripts/validate-sampling-scale.py --pretty
```

The validator covers zooms 10-16, 256/512-pixel tiles, representative latitudes, projected capture scales, raster scales 1/6/24, and 1/6/28-metre round trips.

### Missing Highway Review host qualification

Ordinary branch and pull-request CI runs `missingHighwayGuiSmoke` after
public validation, using its validated plugin JAR and pinned JOSM 19555 host.
Release qualification gives the smoke the same verified package as the
JUnit shards and the other GUI scenarios. A passing smoke is required before
that package can be promoted. The smoke requires a headed display, verifies
the loaded code sources, and reports the SHA-256 digests of both JARs and of
the host receipt.
Two isolated JOSM launches share only the synthetic fixture's persisted
decisions and cache. The smoke receipt is
`build/reports/missing-highway-gui-smoke/summary.json`.

To reproduce using an existing public validation artifact and the host
prepared by `scripts/prepare-ci-josm19555.py`, run under a headed display
or Xvfb. The host receipt must be beside the host JAR.

```sh
xvfb-run -a sh gradlew missingHighwayGuiSmoke \
  -Pjosm19555HostJar=/path/to/JOSM-Linux-java11-19555.jar \
  -PpublicCandidateJar=/path/to/public-validation/artifacts/wayheatmaptracer.jar
```

Synthetic qualification exercises denial, manual wait and scan, native
review UI and shortcuts, persistence, both resets, OSM and history
invariants, managed opacity and ordinary tracing. Live readiness also
requires documented authority and a usable imagery source, plus a held-out
mapper evaluation. Keep private example inputs outside the repository.

## Coordinate And Scale Contract

| Space | Owning type or field | Permitted use |
| --- | --- | --- |
| Geographic latitude/longitude | `LatLon`, `Bounds` | Downloaded-area checks and ground-distance measurement |
| JOSM projected coordinates | `EastNorth`, `ProjectionBounds` | Capture bounds, OSM geometry, and raster projection |
| Projection units per view pixel | `RenderedCapture.projectionUnitsPerViewPixel` | `MapView.zoomTo` and capture raster transforms only |
| View pixels | cross-section width/step settings | Visible rendered-layer search policy |
| Capture raster pixels | `Point2D`, `SamplingScale.rasterScale` | Scalar sampling, profiles, and candidate optimization |
| Native tile pixels | `SamplingScale.nativeSource*` | Source-resolution uncertainty/normalization only when zoom and tile size are known |
| Ground metres | `ProjectionGroundScale`, profile cumulative distance | Physical diagnostics, gap limits, junction constraints, and corridor-aware quality |
| Legacy compatibility units | `trackerNormalizationMethod=legacy-rendered-pixel-compatibility` | `LEGACY_V02` decision behavior only; never exported as physical/native scale |

One slide constructs one immutable `SamplingScale` and shares it across every mapping and aggregate candidate. Preview pan/zoom must not recompute it.

## Geometry Cleanup Contract

Geometry cleanup is an independent, configuration-only candidate stage. The
settings are captured in the immutable slide configuration and are disabled by
default. Accepting the settings dialog does not read, move, simplify, retag, or
delete any JOSM primitive. A later slide may retain the raw final-preview
candidate and add at most one cleaned sibling. Candidate selection and the
existing `ReplaceWaySegmentCommand` remain the only route that can mutate OSM
data, so undo and redo replay the same stored proposed-node coordinates.

The schema-2 UI exposes one effective choice rather than independent mode and
preset selectors:

- `Off`: preserve the raw candidate and do not request cleanup.
- `Reduce points only`: run constrained Douglas-Peucker-style chord reduction.
- `Conservative`, `Balanced`, or `Strong`: enable constrained ripple
  regularization, normal-only Laplacian smoothing, and point reduction with one
  complete named parameter set.
- `Custom`: use edited constrained-cleanup strengths and limits.

All constrained choices use the same deterministic physical half-window bank
of 6, 10, and 20 metres. Presets vary intervention strength, Laplacian strength,
pass count, maximum reduction deviation, and minimum heatmap-fit retention; a
larger preset does not lose evidence merely because it has a larger historical
ripple-scale value. A point-count reduction is never a ranking bonus: the
cleaned sibling must compete on the same evidence and safety metrics as the raw
candidate.

### Cleanup Equations And Units

All cleanup geometry is in projected `EastNorth`, but corridor distances and
configured tolerances are ground metres. For each profile, the common shape
classifier examines contiguous direct evidence in fixed 6/10/20 m half-windows.
It normalizes lateral values by native source-pixel pitch, performs exactly
three Huber-IRLS iterations for affine and conditionally quadratic trends, and
measures robust residual amplitude, reversal spacing, raw/B3/B5/core agreement,
physical coverage, and uncertainty. The resulting bounded values are separate:

```text
wrinkle_i = shortReversalExposure * residualAmplitude * reliability * (1 - bend_i)
intervention_i = wrinkle_i * (1 - bend_i)^2 * (1 - ambiguity_i) * reliability
```

Wrinkle attribution remains diagnostic even when authorization is zero. Scale
conflicts, predicted-only rows, insufficient two-sided span, boundaries, and
unsupported profiles cannot authorize intervention. Directly supported bends,
apices, S-curves, and switchbacks receive bend protection and do not acquire a
negative reward or a new center target.

For normal-only Laplacian smoothing, `x_i` is the current projected point,
`n_i` the slide-time lateral unit normal, and `q_i` the chainage-weighted
interpolation of neighboring points at `d_i`. The proposed scalar lateral move
is:

```text
laplacianOffset_i = (q_i - x_i) dot n_i
delta_i = lambda * intervention_i * (1 - bendProtection_i)
          * (1 - ambiguity_i) * laplacianOffset_i
```

`delta_i` is clamped to at most `0.75` native source pixels per accepted pass,
then reduced by backtracking if corridor containment, raw/B3/B5 fit retention,
supported-turn preservation, or topology validation fails. Only the normal
component is applied; longitudinal position and tangent are not freely
averaged. Protected endpoints, junctions, shared/tagged nodes, inserted
topology anchors, and locally frozen evidence split smoothing intervals and
remain exact. Each eligible interval backtracks and accepts or reverts
independently, followed by one whole-geometry safety check.

Final-preview reconstruction can insert a protected junction or endpoint target between two
sampled ridge profiles. Cleanup reconciles that longer preview monotonically against the original
profile sequence and, only in its private working geometry, replaces the nearest redundant raw
point with the exact anchor. The borrowed profile row is marked unsupported: it supplies existing
chainage/transform ordering at an immutable interval boundary, but contributes no direct signal,
fit, motion, or turn authorization. The raw candidate remains byte-for-byte selectable.

Point reduction evaluates a chord between retained points using cumulative
ground-distance fraction, not raster-pixel fraction:

```text
f_i = (d_i - d_start) / (d_end - d_start)
q_i = (1 - f_i) * x_start + f_i * x_end
deviation_i = abs((q_i - x_i) dot n_i) * groundMetresPerRasterPixel
```

A chord is accepted only when its interior samples are in raster, have signal,
have directly observed authorization somewhere in the span, stay inside the
selected corridor shoulder, retain the configured minimum fit in each of the
raw, light B3 `[1,2,1]/4`, and standard B5 `[1,4,6,4,1]/16` scalar bands, and
stay within the configured metre deviation. Unsupported, no-signal, off-raster,
non-monotonic, or topology-contaminated spans fail closed instead of being
bridged by invented evidence. Frozen, highly ambiguous, and bend-supported
profiles become mandatory retained points; valid spans on either side may
still reduce independently.

The raw, B3, and B5 bands are computed after the selected palette or direct
intensity source has been converted to scalar intensity. B3 is the light
stability comparison and B5 is the broader denoised fit band; filtering RGB
channels before semantic color-to-intensity conversion is not equivalent and
must not be introduced. Cleanup compares the three bands and does not replace
the detector's cross-scale centerline optimization.

### Evidence, Provenance, And Safety

Cleanup evidence is candidate-owned but shares one immutable detector sampling
frame. Each movable final-preview point must map monotonically and one-to-one to
one slide-time profile with a projected lateral transform, cumulative ground
chainage, raster support, and provenance. Inserted fixed/shared/tagged/junction
anchors are represented as protected boundaries; the adapter must not fabricate
heatmap evidence for them. An inserted anchor may replace only one immediately
adjacent raw-profile occurrence; borrowing a remote chainage/transform fails
closed. Duplicated, unmapped, non-monotonic, or stale global
mappings skip cleanup or reject the proposed sibling. Interpolated,
unsupported, off-raster, no-signal, and scale-conflicted local profiles are
immutable boundaries. Safe independent intervals may still produce one
`PARTIALLY_CLEANED` sibling. A failed cleanup never hides or disables the raw
candidate merely because cleanup was requested.

Before a cleaned candidate is shown as applicable, the service must rebuild a
fresh immutable proposed-node assignment map from the cleaned preview. It must
then rerun self-intersection, foldback, terminal-approach, connected-way
crossing, vertex-touch, collinear-overlap, and protected-anchor checks on that
stored final geometry. The raw candidate's map must never be copied after point
reduction. Preview and apply must continue to use slide-time projected geometry
and stale-source validation; cleanup must not mutate the dataset outside the
existing apply command.

Cleanup-conditioned optimizer costs and the suppression of compatibility
simplification are active only for `CORRIDOR_AWARE` + `PRECISE_SHAPE`. In Move
Existing Nodes or legacy tracking, the raw ridge is computed with an effective
disabled cleanup configuration; the originally requested setting is retained
only so the later sibling stage can report that cleanup was ineligible.

### Configuration And Migration

Cleanup preferences have schema version 2 and one stored effective choice plus
the compatibility mode/preset and numeric fields. The first read of the
legacy `simplifyEnabled` and `simplifyTolerancePx` keys migrates an enabled
legacy setting to `Reduce points only`, copies its numeric value into the new
ground-metre deviation field, and writes the current schema. Schema-1 `NONE`
stays `Off`; malformed numeric settings also fail closed to `Off`. New
installations load disabled cleanup. Saving keeps old keys synchronized only
for downgrade compatibility; runtime behavior reads the new schema.

### Cleanup Diagnostics And Compatibility

The exporter uses additive format 12 while preserving formats 1-11. Format 9 added dedicated,
checksummed `geometry-cleanup.csv` and `geometry-cleanup-anchors.csv` artifacts.
The first records the raw parent, cleaned sibling, mode/preset, outcome, point
counts, accepted passes/chords, fit/deviation metrics, rejection reasons, and
physical units. The anchor artifact records occurrence identity, protected
status, source profile mapping, cumulative metres, provenance, raster support,
and fresh assignment status. Parent/child identity is an explicit field, not
parsed from a candidate label. Existing analyzers must treat missing format-9
artifacts as unavailable rather than zero and must continue reading older
bundles; the analyzers validate exact CSV checksums and CSV escaping.

Format 10 extends `optimizer-costs.csv` without changing older columns. Ripple
classification removes a confidence/uncertainty-weighted robust affine trend
inside a contiguous direct-evidence window, requires sufficient physical span,
and measures residual amplitude in native source pixels. The unsupported factor
describes attribution; trend authorization separately prevents uncertain,
scale-conflicted, parent-merged, or incomplete evidence from moving geometry.
Cleanup-enabled optimization adds a weak Huber absolute short-wave turn cost to
the existing exact second-order DP. It remains distinct from tube-relative
curvature, uses source-pixel spacing, is attenuated by endpoint guidance, and is
exactly zero when cleanup/ripple regularization is disabled.

Format 12 adds checksummed `geometry-cleanup-local-shape.csv` with
coordinate-free provenance and wrinkle/bend/ambiguity authorization values.
`status.json` and `diagnostics.json` record the highest-ranked applicable base
candidate, the candidate initially shown, and the current selection separately.
Older bundles remain readable and missing shape evidence is unavailable, never
measured zero.

Cleanup diagnostics must also record the full redacted cleanup configuration,
source tier, raw and cleaned geometry separately, retained indexes, protected
anchors, evidence status, failure reason, and final safety findings. No cookie,
signed header, or signed URL may enter the bundle.

### Performance And Failure Semantics

Retained cleanup evidence is bounded by the configured memory cap and is shared
across candidates where possible. Primitive arrays and precomputed profile
values are preferred so the optional stage does not duplicate complete rasters.
The exact corridor optimizer remains the authoritative tracker; cleanup must
not add a hidden second slide, global beam pruning, or completed-geometry
consensus. A missing ground scale, excessive memory request, misaligned
evidence, invalid topology, or insufficient direct authorization is an explicit
skipped/rejected result with diagnostics, not a silent fallback to projected
units or a forced geometry move.

The v0.19.0 calibration gate is reproducible through
`GeometryCleanupCalibrationTest` and `GeometryCleanupPerformanceTest`. The
acceptance harness runs the complete final-preview cleanup path with retained
projected transforms and independently shaped raw/B3/B5 bands. It requires at
least 40% RMS suppression for unsupported 5, 10, and 20 m ripples, at most 0.25
source-pixel center bias across 0.5/1.0/2.0 m-per-raster-pixel controls, at least
90% sine/switchback amplitude retention, and the configured per-band fit floor.
Sparse/no-signal and outlier controls must fail closed; selected parallel,
protected endpoint, and protected junction controls must retain identity and
coordinates.

The performance fixture uses 128, 256, and 512 ordinary profiles. Retained
evidence estimates are 172160, 344320, and 688640 bytes respectively. It records
warm median evidence-construction, constrained-Laplacian, and reduction times
separately, bounds each doubled-input ratio with scheduler/GC slack, and keeps
simplification attempts below four per profile. Exact-optimizer transition and
profile-cost counts remain unchanged when ripple regularization is enabled;
cleanup does not invoke a second optimizer. Format-9 diagnostic serialization
retains one linear candidate/anchor row set with checksums, covered separately
by `LastSlideDebugBundleTest`.

Rendered palette samples can be collected from debug bundles, calibration tile bundles, extracted JOSM cache tiles, or plain image directories with:

```bash
python3 scripts/heatmap-palette-lab.py /path/to/images-or-bundles --output-dir build/palette-lab --copy-images
```

Use `More tools -> Export Heatmap Calibration Tiles` in JOSM to create a redacted tile bundle for the selected way/segment across `hot`, `blue`, `bluered`, `purple`, and `gray`. The bundle must not contain cookies, signed headers, or signed URLs. Add `--analyze-filters` to emit `filter-summary.csv`, which reports B3/B5 profile-filter center shifts, width changes, and peak-count changes against raw scanlines. Use the palette lab outputs to tune color-to-intensity transformations and convolution filters numerically, then cover any palette or filter behavior changes with fixture or ridge-tracker tests.

## Modern Failure Diagnostics

RC11 keeps modern capture, no-route and interval-preview failures modeless so the
ordinary diagnostics export remains accessible. Close and check the current attempt
owner before publishing terminal failure evidence; a stale callback cannot replace
the latest attempt's bundle. Capture failures have no fabricated frozen replay input.

`failure-summary.json` is additive Format-15 evidence with fixed local phase/cause
codes and numeric work counters, never arbitrary exception/source text. `SOURCE_RUN`
describes one detector, not the availability of all alternatives. Interval export
fallbacks use `INTERVAL_SOURCE_BATCH`, actual batch work and status counts; they must
not invent a single full-way inference. Export-budget failure remains distinct from
solver exhaustion. Incomplete required relations and topology blocks remain enforced.

The cookie pane owns its initial-focus selection through `JOptionPane.selectInitialValue()`;
a delayed window-open focus request can be superseded by the pane's later selection.
The graphical regression exercises actual Paste-button opening, immediate Ctrl+V,
pane focus selection, Enter parsing and Escape cancellation using synthetic values.

## Release Versioning

For changes involving Strava imagery, apply the [standing imagery-use decision](docs/strava-imagery-use.md). Reuse it for routine releases. Review only changes to the documented operation or its provider basis.

The maintainer designated **0.23.2** as the first version for general distribution. Keep patch releases for bug fixes. Update `version` and the ISO release date `pluginDate` together in `gradle.properties`. Keep the plugin link, icon and licence in the JAR. Verify clean installation and upgrade through JOSM’s plugin manager.

Use the same release naming convention as the JOSM AudioWptMarker plugin:

- Git tag: `v<version>`, for example `v0.8.5`
- GitHub release title: exactly `v<version>`
- Primary jar asset: `wayheatmaptracer.jar`
- Versioning belongs in the Git tag, GitHub release name, and jar manifest `Plugin-Version`, not in the primary release asset filename.
- Commit subject can describe the change, but the published release name should stay version-only.

JOSM plugin sources expect a stable jar URL. Do not publish a versioned filename such as `wayheatmaptracer-0.8.5.jar` as the primary asset. The stable URL for plugin-list use is:

```text
https://github.com/holubp/josm-wayheatmaptracer/releases/latest/download/wayheatmaptracer.jar
```

When creating GitHub releases from the command line, use `--notes-file` or another newline-safe mechanism so release notes contain real newlines, not literal `\n` text.

After the first broader-use release:

- `1.x.x` releases are for major functionality or architecture changes.
- `1.1.x`-style minor releases are for smaller new features and improvements.
- `1.1.1`-style patch releases are only for bug fixes.

## Fixture-Based Regression Testing

The repository now supports an offline regression harness driven by a fixture archive named `wayheatmaptracer-testing.zip` in repo root.

Expected archive contents:

- `example_before.osm`
- `example_after.osm`
- `ride-hot.zip`
- `ride-blue.zip`
- `ride-bluered.zip`
- `ride-purple.zip`
- `ride-gray.zip`

The regression test:

1. detects only ways whose geometry changed between `before` and `after`
2. extracts the changed subsegment using shared prefix/suffix node refs
3. stitches the per-color cached tiles into offline mosaics
4. runs the production heatmap sampler and ridge tracker against those mosaics
5. compares traced output to the manually checked `after` geometry using tolerant curve metrics
6. enforces a configurable metric acceptance envelope around the full modified `after` way
7. regenerates visual overlay layers for acceptable limits and failing traces

Current scope:

- the harness filters out degenerate cases such as single-node changes and extremely short segments
- it is intended to catch regressions in centerline detection and ridge tracking, not to reproduce every UI detail of JOSM interaction
- if stricter future checks are needed, add a small manifest that records the intended color and selection mode for each changed way
- the acceptance envelope radius defaults to `18.0` meters and can be overridden with `-Dwayheatmaptracer.fixture.acceptableOffsetMeters=<meters>`
- `acceptable-limits.osm` contains left/right side lines plus rounded start/end cap arcs; `violations.osm` contains traces that exceed either the curve metrics or the acceptance envelope

## Core Runtime Flow

### Managed Tile Reliability Contract

Plugin-direct managed tile requests use one plugin-owned coordinator. The fixed
sampler, live all-color diagnostic layer, and selected-source probe share strict
address/generation identity, bounded transport reads, validated atomic positive
cache writes, single-flight requests, a priority queue, bounded memory, negative
failure eligibility, and generation-level authentication/rate-limit circuits.
The managed visible TMS layer remains owned by JOSM. Its custom display loader
replaces only a successful HTTP 404 response that JOSM has already classified
as `noTileAtZoom` with a transient transparent PNG. The original negative cache
entry remains unchanged, and plugin-direct alignment, aggregate, and probe
paths continue to receive `NO_TILE`. Authentication, rate-limit, transport, and
decode failures are never converted to empty imagery.

The coordinator accepts three foreground workers, at most 512 admitted queued
requests, an 8 MiB encoded response, a 96 MiB source cache, and 512 scheduled
eligibility callbacks. Required selected-source requests outrank optional
aggregate and live visualization work. A required transient transport failure
may be attempted once more before its deadline; live visualization failures are
not immediately retried. Authentication remains blocked until generation
change, while `Retry-After` controls rate-limit eligibility.

`AlignmentTileSourcePlan` is the authority for alignment acquisition. The
selected palette is required. Other palettes are acquired only when the
all-color detector is explicitly enabled and color mapping is active. Showing
the diagnostic aggregate layer and running alternative mappings on the current
source never expand this plan. An explicitly requested all-color detector still
requires complete matching `hot`, `blue`, `bluered`, `purple`, and `gray`
mosaics at every required zoom in the patch-compatible 0.20.x behavior.

The aggregate layer paint path may calculate visible keys, publish an idempotent
schedule signal, and draw an already-complete image. It must not read disk,
perform network I/O, decode PNGs, aggregate source rasters, block, or make a
failed key immediately eligible. Layer destruction cancels its subscriptions
and prevents late publication; plugin destruction closes the shared runtime.

Credential changes and explicit bypass advance one monotonic numeric generation
used by JOSM's managed URL and every plugin-direct URL/cache key. Do not persist
or derive a credential fingerprint. `CredentialSnapshot`, configuration, parsed
cookie values, exceptions, UI, logs, and format-11 `tile-acquisition.json` must
never reveal credential-derived characters, Cookie headers, signed URLs, error
bodies, or arbitrary server messages.

The selected-source settings check is asynchronous and tests a deterministic stencil of at most five selected
z15 tile near the current map center. It reports plugin-cache and fresh-network
success separately in verbose diagnostics without opening a success message; failed or
inconclusive checks remain modal warnings. JOSM-visible fallback imagery is not evidence of direct
source availability. Fixed sampler acquisition remains synchronously awaited by
the current alignment action; moving mutable JOSM selection/data access to a
worker remains a separately gated minor-version change.

1. `AlignWayAction` resolves the editable way segment, validates downloaded-area coverage unless the opt-in local drawing bypass is enabled, and opens a per-slide diagnostic session.
2. `AlignmentService` resolves managed Strava source tiles when complete access values are configured; otherwise it resolves a visible heatmap imagery layer.
3. Managed mosaic origins and tile/crop corners are pixel boundaries. A decoded raster index `(i,j)` is the sample at world-pixel center `(i+0.5,j+0.5)`: world-to-sample conversion subtracts `0.5` before virtual oversampling, and candidate projection adds it back. Aggregate visualization corners remain boundary coordinates. For the visible-layer fallback, `RenderedHeatmapSampler` renders the imagery layer through JOSM into an oversampled raster and records the rendered tile zoom before restoring the user's viewport. The capture uses the required working view resolution over the selected segment extent; if one virtual viewport is too large, the service pans a virtual viewport over the extent and stitches the rendered chunks before sampling. JOSM's capture scale is projection units per view pixel. `ProjectionGroundScale` measures geographic ground scale at slide-time geometry quantiles, while `SamplingScale` separately records ground metres per view/raster pixel, optional native tile resolution, and the tracker normalization policy. The legacy tracker retains its historical six-raster-pixel compatibility normalization; corridor-aware tracking uses factual native resolution when known.
4. No-signal profiles get the 0.2.0 zero-offset fallback peak, but true empty fallback peaks are marked as unsupported so the tracker can bridge them without treating them as real heatmap evidence. Profiles whose anchors are outside the captured rendered raster are marked as off-raster so alignment can fail before applying invented geometry.
5. `TrackerMode.CORRIDOR_AWARE` was the 0.20.0 default and remains available as explicit A refinement and for historical replay. It maps source pixels to scalar intensity before filtering, crops to the selected search envelope plus halo, and builds local Gaussian levels. Each next level applies separable B5 `[1,4,6,4,1]/16` in both axes and globally fixed-phase 2x decimation. Managed native mosaics use exact 1x/2x/4x source pitches. The oversampled rendered fallback retains fine rendered L0 for localization and selects the nearest globally phased pyramid reductions around 2x and 4x its reported/estimated source-pixel pitch. Missing kernel support is invalid rather than zero-filled, the estimated extra value/mask storage is capped at 128 MiB, and no synthetic level performs a tile request. Complete all-color detection aggregates native scalar L0 fields first and builds one pyramid from the aggregate. Current-source alternatives each build from their own scalar mapping.
6. `TrackerMode.LEGACY_V02` starts every new live session. It routes profiles through `RidgeTracker` and preserves the 0.2.0-compatible dynamic-programming behavior with the existing longitudinal consistency filter and anchored intervals. Do not change its peak extraction, smoothing, ranking, or fallback behavior as part of corridor-aware calibration.
7. Every sampled profile carries one `ProfileSamplingAnchor`: projected source coordinate, sampled-raster coordinate, and monotonic cumulative geographic ground distance in metres. Raster coordinates remain the image-sampling and screen-geometry space. Gap limits, robust-tube windows, endpoint searches, longitudinal coverage, and every other metre threshold consume only cumulative ground distance. The visible path retains its existing selected-vertex anchors and the managed path retains its existing resampled anchors; this contract does not redistribute profiles. Gaussian levels reuse the exact same anchors and normals and express every band back in common L0 sampled-raster coordinates. L0 evaluates two interleaved lateral phases to remove half-source-pixel localization bias, but dilates the B3/B5 kernel indexes so their physical support and source-pixel uncertainty floor stay unchanged; L1/L2 retain one phase. Compatible levels require at least 50% shoulder overlap relative to the narrower band or center separation within `max(0.5 source pixel, combined uncertainty)`. Persistence weights are L0 `0.50`, L1 `0.35`, and L2 `0.15`. Coarse evidence is an uncertainty-gated fallback prior for one fine optimizer, never post-hoc geometry consensus: its positional weight is proportional to `(1 - fine localization confidence)^2`, while persistence remains available at every confidence. A coarse parent shared by fine parallel children contributes persistence but no midpoint; an incompatible nearby coarse trace is a conflict and contributes no prior.
8. Corridor boundaries are linearly interpolated between adjacent valid scalar samples after palette mapping. Invalid raster gaps split intervals and are never interpolated across. Candidate intensity uses the same adjacent-sample interpolation for raw, B3, and B5 values. Source pixels therefore define localization uncertainty and normalization, not the lateral state grid.
9. `CorridorTracker` predicts lateral offset from the preceding physical slope. A residual above 1.5 source pixels requires coherent same-direction support in following profiles; `scaleConflict` and `parentMerge` evidence cannot authorize that move. Unsupported gaps are bounded by both 16 profiles and 20 metres. The higher-index/right observation canonically owns an approved bridge marker regardless of traversal direction, and bidirectional seed merging preserves equivalent bridge approval.
10. `CorridorTubeBuilder` fits robust lines to the selected fine strand against cumulative metres: a local `5 m` half-window clamped to 5-9 observations, a stability `12 m` half-window clamped to 9-17 observations, and a weak-signal reference at `32 m` clamped to 17-33 observations. All use two Huber reweighting iterations. The 32 m reference is blended in continuously only as prominence falls below `0.35` and sustained motion support falls; it does not replace the 5/12 m references. `motionSupport` blends stability toward local geometry only for at least 8 m of coherent same-track motion, including a single sustained apex. Repeated reversals, center disagreement, and scale conflict reduce support. Bounded-interpolation bundle observations carry 45% tube weight. The tube remains pre-optimizer evidence, not replacement geometry or a post-optimization smoother.
11. The optimizer's slope is `deltaOffsetPx / profileSpacingPx`; do not divide that dimensionless value by source-pixel size again. Curvature uses actual candidate segment headings relative to the effective local/stability tube heading and mean source-pixel spacing. Within a broad intensity plateau, variations inside `epsilon=clamp(0.02 + 0.5*mean(|raw-B3|,|B3-B5|),0.02,0.10)` have equal peak-fit cost. Unsupported sub-quarter-source-pixel differences from the stability reference are also equivalent. Non-sustained lateral acceleration receives a `1.15x` multiplier. A continuous weak-prominence/unsupported-motion factor strengthens the tube prior up to its named bound without affecting strong evidence or fully supported motion; low-intensity sine and switchback regressions enforce at least 90% amplitude retention.
12. `CorridorCenterlineOptimizer` keeps at most 21 lateral states per profile, including mandatory raw/B3/B5, core, shoulder, tube, compatible coarse, and endpoint-guide states. It solves the complete second-order dynamic program keyed by `(previousOffset,currentOffset)` with deterministic backpointers. Profile/offset costs, points, headings, and continuity terms are precomputed once, and row-major indexed pair tables preserve the former `LinkedHashMap` insertion and tie order. For `P` profiles and at most `S` states, transition count remains `O(P*S^3)`, expensive invariant evaluation is `O(P*S + P*S^2)`, and pair-state memory is `O(S^2)`; there is no beam pruning, detector pruning, post-optimization moving average, geometry consensus, or hidden rerun. Default data weights are core distance `0.55`, shoulder distance `4.0`, tube center `0.55`, and compatible coarse center `4.0`.
13. Endpoint approaches search 8-15 metres inward for a reliable strand anchor, falling back to the farthest nearer reliable profile. A combined sparse parent may contribute only direct-union, non-multimodal, conflict-free interior evidence; bounded interpolation and ambiguous parent evidence cannot authorize endpoint movement. A cubic Hermite guide joins the constrained endpoint to the selected branch's effective stability/local tube. Fixed endpoints stay exact; movable endpoints remain opt-in and clamped. Precise preview cleanup may remove only a short endpoint-adjacent hook inside the bounded 3-12 m terminal window when a direct shortcut materially reduces the turn; supported turns outside that condition survive. Geometry-dependent safety is then recomputed on the stored final preview.
14. Corridor confidence is continuous. Signal existence combines prominence, boundary gradients, and raw/B3/B5 agreement. Localization confidence combines edge balance, nested-center agreement, core definition, and uncertainty. A weak isolated observation is provisional; longitudinal persistence is required to create a useful track. A persistent fine weak strand remains valid when coarse levels lose it. Do not reintroduce the legacy absolute `0.14`, `0.20`, or `0.30` gates into the corridor-aware path.
15. Elementary strands remain unchanged through longitudinal association. `CorridorGrouping` evaluates all track pairs and forms only all-pairs-compatible groups, preventing transitive A-B-C merging when A-C is incompatible. A sparse parent requires at least 70% direct child-union support and at most 20 degrees tangent difference; interpolation requires evidence on both sides and remains bounded to 16 profiles/20 metres. Strong separation requires both children to cover at least 70% over 20 metres, stable order at least 90%, a deep valley (`<=0.40`) in at least 60% of joint observations, and at least 1.5 source-pixel separation. Dense shallow-valley behavior retains the `>=0.65` parent rule. Parent and child candidates remain visible; heatmap evidence never silently declares lane semantics.
16. Candidates carry diagnostic evidence metadata and projected `EastNorth` geometry for preview/export. Corridor-aware candidates additionally carry unweighted physical metrics: effective-tube residual, overall and non-sustained high-frequency residual, unsupported alternating reversal count/ratio, first/second lateral differences in source pixels, turns and curvature changes in degrees, forward-progress violations, physical gap length, endpoint turn, and true longitudinal persistence. Blocking ripple requires non-sustained p95 above `0.60` source pixel, at least four reversals, and ratio above `0.08`; the sparse quality target is `<=0.40` source pixel. Coverage for a sparse parent counts only direct child-union profiles as observed; approved interpolation is a bridge, never direct support. Debug format 8 adds `corridor-bundles.csv` and `bundle-points.csv` with contributor provenance, uncertainty, occupancy, grouping evidence, and checksums. Formats 1-7 remain readable as unavailable rather than zero-valued sparse evidence. Format 9 adds cleanup-specific checksummed artifacts without changing the meaning of earlier fields.
17. The current-source detector option and the managed all-color aggregate option are independent. When current-source alternative mappings are enabled, detector variants are applied to the selected rendered/manual source or the selected managed color source. In this codebase, detector variant names mean scalar intensity mappings; after intensity conversion, the selected tracker mode runs on that scalar field. When managed all-color aggregation is enabled, source-tile sampling downloads and caches the base Strava colors and adds `all-colors-combined`: each color is converted through its native semantic intensity mapping, the scalar intensity fields are fused with the calibrated weighted power mean (`p=1.25`), and only then are corridors/ridges extracted. The aggregate candidate requires complete matching `hot`, `blue`, `bluered`, `purple`, and `gray` source mosaics; partial aggregates must fail clearly. Finished candidate geometries are never merged across detectors.
18. `ParallelWayContextResolver` and `CorridorAssignmentService` run only when both corridor-aware tracking and the existing opt-in context setting are enabled. They inspect downloaded nearby `highway=*` geometry and limited relevant tags, adjust candidate ranking, and never edit contextual primitives.
19. `AlignmentService` projects every candidate back into map coordinates and stores both the raw tracker ridge and its final candidate-specific preview after fixed-anchor reconstruction and permitted cleanup. Corridor-aware candidates also own an immutable stable-node-id to proposed-`EastNorth` map. `PreviewNodeAssignmentPlanner` derives that map without dataset mutation; precise preview safety and `ReplaceWaySegmentCommand` must consume the same assignments. Movable topology endpoints clip the final preview to their bounded local projection, and protected interior nodes are inserted explicitly. Self-intersection, foldback, terminal-turn, and connected-way crossing checks use this final proposed topology. Connected-way findings retain original/proposed junctions, resolved adjacent way and candidate segments, intersection, distance, and tolerance. The chosen candidate prepares either:
   `Move Existing Nodes` preview geometry
   `Precise Shape` preview geometry
20. `AlignWayAction` refuses candidate switching or apply if the modeless preview source way, segment node identities, dataset membership, or source coordinates changed after the slide was computed.
21. `ReplaceWaySegmentCommand` applies the precise-shape result by first validating the candidate-owned protected-node assignments against the shared pure planner, before any mutation. It then assigns reusable mutable nodes monotonically to preview path-length fractions with a bounded sequence dynamic program. Fixed and soft-anchor slots are excluded, unmatched preview slots create nodes, and dropped nodes are removed only when untagged and unreferenced. Reused node target coordinates are immutable command state and must be replayed on every execute/redo. Replacement planning completes without dataset mutation before the base JOSM command snapshots every affected primitive; undo therefore restores the pre-slide primitive modified flags as well as topology and coordinates.

Full-way selections with 2-5 nodes may be recognized as sketch-like for UI/debug context, but the current visible-layer path keeps the configured alignment mode to preserve predictable runtime behavior.

### Segment Selection Contract

`Select Longest Heatmap Segment` is a selection-only preprocessing action for the alignment workflow. It creates no command and does not modify OSM primitives. Maximal candidate ranges are consecutive pairs of the selected way's endpoints and nodes shared by another way. Shared nodes are legal inclusive endpoints, but no shared-way node may occur in a candidate's open interior.

With only one way selected, the action chooses the geometrically longest eligible maximal range. With one way plus one uniquely occurring node selected, it chooses the longest eligible maximal range containing that occurrence. A selected junction belongs to both adjacent ranges; strict greater-than comparison chooses the longer side and preserves the earlier range in exact ties. The helper replaces the hint with the selected way and the two range endpoints, which preserves `SelectionResolver`'s existing zero-or-two-node contract.

Every emitted range must satisfy `SelectionIntegrity`'s whole-way repeated-node rule. An unsafe maximal range is skipped rather than shortened at arbitrary points; if no eligible global or hinted range remains, the selection is left unchanged and the action reports an error. Candidate enumeration and repeated-occurrence indexing are linear in the way's node count.

The preview overlay uses solid blue for an applicable selected result, amber dashes for a review-required result, red dashes for a blocked result, orange dashes for the original segment, and labeled dashed lines for alternatives. The preview dialog is modeless so the mapper can pan/zoom and toggle layer visibility while the overlay remains active. The ridge selector shows the exact final preview for review-required candidates; explicit session-local confirmation enables Apply only after revalidation. Blocked slide-time geometry remains available for diagnosis without enabling Apply. Any Apply-time revalidation failure closes the stale preview and requires a fresh slide instead of leaving an enabled confirmation behind.
Candidate changes during preview must use each candidate's slide-time `EastNorth` geometry. Do not reproject candidate screen/raster points through the current `MapView`, because the user may have panned or zoomed before rating or selecting alternatives.

### 0.18.1 Review Hardening

The `0.17.1` and `0.18.0` review identified compatibility and evidence-boundary defects without changing either tracker objective. Legacy precise candidates deliberately expose no existing-node assignment map, so precise replacement treats null and empty maps as the legacy planning path. Corridor-aware precise candidates require their immutable assignment map and fail closed when it is missing. Replacement planning records reused-node targets without mutating dataset coordinates; execute/redo remains the only mutation phase.

Corridor grouping now requires the full independent coverage, physical span, stable ordering, valley, and separation proof before declaring persistent parallel strands separate. A short deep-valley overlap remains an ambiguous parent/children interpretation. Predicted parent contributors may define the interpolated geometric envelope, but only direct-union contributors supply observed signal statistics or longitudinal motion support. Interpolation-only parent profiles keep the 5/12/32-metre windows physically bounded instead of importing distant observations to meet minimum sample counts.

Final-preview topology validation includes proper crossings, endpoint/vertex contacts, and collinear overlaps. Shared-junction contact is ignored only inside the source-resolution-aware junction tolerance; remote contact with an incident way is still blocking. Regression tests cover legacy precise apply, deferred node mutation, vertex self-touch, connected-way endpoint contact, collinear overlap, short-overlap grouping, predicted-signal isolation, interpolation-only motion, and unbounded sparse gaps.

The last-slide debug bundle is created from `DiagnosticsRegistry` and `LastSlideDebugBundle`. It is intentionally focused on the most recent slide attempt and should include redacted settings, sampled colors, intensity source, selected candidate, optional human candidate ratings and negative feature tags from the opt-in preview rating mode, candidate evidence/scoring, raw and calibrated ranking scores, original/preview geometry, candidate ridge geometry, visible-layer sampling metadata, the rendered heatmap capture, managed all-color aggregate visualization when available, and per-slide verbose/debug logs. Format 5 records the runtime plugin version and a short SHA-256 jar identity when available; immutable pre-command geometry in `original-segment.osm`; the proposed result in `preview-segment.osm`; actual post-command geometry in `applied-segment.osm`; raw and final candidate geometry separately; physical profile count/path/spacing; longitudinal coverage and separate measurable-quality/detector-prior ranking components; and structured junction evidence in `junction-safety.csv` plus minimal `junction-context.osm`. Format 7 adds `proposed-node-positions.csv`, original/proposed junction coordinates, and fully resolved proposed candidate/connected segments. Formats 1-6 remain readable and analyzers report proposed topology as unavailable when it was not exported. Existing corridor CSVs remain available. Format-4 post-Apply originals may reflect mutable nodes and its metre-labelled corridor fields may contain raster-space values, so analyzers label those values untrusted rather than silently correcting them. Legacy runs retain compatible empty evidence where applicable. Never include cookies, signed headers, cache credentials, or full signed URLs in diagnostics.

For external regression bundles, both analyzers discover nested debug ZIPs recursively without extracting them first:

```bash
python3 scripts/analyze-debug-bundles.py problems-3.zip --raw-csv build/candidates.csv
python3 scripts/analyze-slide-undulations.py problems-3.zip --csv build/undulations.csv
```

Refinement lineage archives may contain `legacy-root-diagnostics.zip` as historical
context only. Both analyzers exclude those metrics from current-result rows and
report current refinement metrics unavailable, including when root context is
absent. Nested privacy scanning and archive limits still apply to that context.

Bulk private-corpus inventory must use the bounded shared reader and an explicit root:

```bash
python3 scripts/calibrate-geometry-fidelity.py \
  --archive-root /path/to/local/repository \
  --include 'last-slide-debug*.zip' --include 'problems-*.zip' \
  --discover-osm --output-dir build/geometry-fidelity-input --manifest-only --strict
```

The script does not extract archives. It enforces nested-ZIP, byte, ratio,
entry, XML, gzip, and path limits; emits only redacted labels, hashes,
coordinate-free way signatures, replayability metadata, and conservative
pairing decisions; and writes local output below ignored `build/`. The reusable
`scripts/wayheatmap_analysis/shape_evidence.py` module provides the same bounded
6/10/20 m affine/quadratic classifier for offline synthetic or exported scalar
analysis without accepting or emitting geographic coordinates.

The manifest contains relative paths and snapshot hashes only. Outer filesystem
symlinks, unsafe ZIP metadata, resource-limit violations, or credential-like text
quarantine an archive without echoing the matched value. Validation and hashing use
the same immutable in-memory snapshot to avoid time-of-check/time-of-use drift.
Stored, deflated, BZIP2, and LZMA members remain readable within explicit compressed,
uncompressed, member, materialization, depth, and entry-count limits. Privacy scanning
covers the deduplicated validated member-name inventory, bounded text-like contents,
and ZIP comments. Quarantined hashes never enter `split-lock.json`.
Safe traversal validates hashes and duplicate members before invoking callbacks.
Its peak-materialization budget includes active ZIP inventories, retained member
objects and names, decoded text, and simultaneous mutable/immutable nested payload
copies. Privacy consumers scan bounded decoded chunks and retain findings only;
they must not accumulate all decoded member text outside the reader's budget.

Old bundles remain readable. The analyzers preserve old raw values but flag format-4 physical columns and post-Apply original geometry as untrusted. These commands analyze exported outcomes and do not replay a new tracker implementation against old imagery.

Format-15 frozen production bundles are recognized by their complete replay
manifest/input/identity/request/evidence-frame signature; legacy candidate-metrics
bundles remain recognized. `v022Replay` verifies nested outer and bundle hashes,
runs requested scalar/final engines, and treats every corpus inventory error as a
typed strict failure. Exported identities reject absolute paths and signed values
before persistence, and codec collection admission is symmetric on encode/decode.
The optional `expected-scalar-output.json` binds its producing archive build, exact
frozen input and parameters, captured/requested engine, and scalar level. Its streamed
canonical fingerprint includes ordered hypotheses and branches, exact metric coordinate
bits, typed observation ownership, optional posterior presence/value, objective, every
numeric diagnostic sorted by key, completion status, truncation, and solver counters.
It excludes only the free-form explanation because that text is diagnostic rather than
solver output. Missing or different-engine expectations are unavailable; malformed,
stale, or changed matching-engine expectations are fidelity mismatches. Producer and
reader enforce the same 16 KiB UTF-8 JSON envelope, accept only executable modern
engine fields, and reject malformed Unicode. `expected-final-output.json` uses the same
admission and identity rules, then fingerprints the executed inference and ordered final
routes: raw/final hypotheses, typed existing/generated point identities, complete
assignments and source ownership, quality disposition and ordered findings with physical
metrics, cleanup status, and geometry-change flag. Point-keyed maps follow final point
order. Positive quality validation remains independent. Raster preprocessing, full edit
plans, and deterministic cancellation replay remain unsupported.

### Modern Numerical Policies

Engine B inference uses `java17-fdlibm53-v1`: Java 17 ordered binary64
arithmetic and the specified `StrictMath` fdlibm 5.3 transcendental functions.
The shared metric distances, image orientation, final support and cost leaves
use `shared-modern-cost-fdlibm53-v1`. Both policies are part of B refinement and
historical Hybrid parameter identities; A and Direction-aware Image bind the shared policy only.
This does not certify all A/Image engine arithmetic. Legacy V02 is unchanged.
The correction preserves arithmetic order, thresholds, state space, comparison
rules and exact fingerprints; it introduces no output rounding or tolerance.
Both policies bind `ordered-compensated-java17-v1` for marginal normalization,
uniform observation width and orientation ray weights. This reducer fixes the
sequential compensated operation order and infinity fallback, replacing
implementation-dependent stream sums. The integer-valued scalar filter kernel
sum already remains exact.

New current computations can carry a checksummed, bounded
`numerical-policy.json` declaration bound to the captured/computed engines,
frozen input and parameters. Strict archive replay requires a supported
declaration before inference. Older archives remain readable for inspection;
direct frozen-input replay is an explicit comparison with the current engine,
and cannot attest or repair their original arithmetic backend. An export caller
must explicitly declare a current computation: accepting historic input/output
objects alone cannot establish which backend produced them. Published reference
algorithms, exact analytic controls and graph regressions validate the policy.
Optional cleanup and refitting have arithmetic outside this bounded policy;
their complete final output still requires exact replay verification.

Engine B completion uses a separate
`terminal-path-count-cumulative-work-v1` execution policy. The existing exact
k-best traversal counts every admitted complete state sequence, including
discarded prefixes, with bounded counters saturated at `K + 1`. A completed
run reports alternative truncation only when more than `K` terminal paths
exist and the requested `D` physically distinct routes were not reached.
Resource exhaustion has no completion proof and does not itself set the
alternative-truncation flag. Forward/backward and k-best transitions consume
one cumulative per-invocation allowance; the reported count includes the first
attempted transition over budget. Ordinary B uses the `96 / 8M / 128M / 32 / 8`
state, pair, transition, raw and distinct limits. The named `8 / 4`
experimental preview policy remains available only to explicit callers;
frozen requests retain their recorded budgets.

The numerical contract follows the Java 17
[StrictMath specification](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/StrictMath.html)
and [strict expression rules](https://docs.oracle.com/javase/specs/jls/se17/html/jls-15.html#jls-15.4).

## Corridor-Aware Promotion Contract

The maintainer approved `CORRIDOR_AWARE` as the default for `0.20.0`; that is historical context, not the current live preference rule. New live sessions now use Legacy, and saved A/B/Image/Hybrid starting choices migrate to Legacy. Versioned readers and historical engine IDs retain their recorded semantics. Geometry cleanup remains independently disabled by default. The historical promotion verification included the full Gradle suite, `wayheatmaptracer-testing.zip`, palette fixtures and the broad-corridor, sparse-corridor, switchback, endpoint, topology and ambiguity regressions; do not weaken those engine gates.

## v0.21 Search-Edge And Local-Cleanup Contract

Corridor-aware extraction classifies every band as complete, shoulder-censored,
core-censored, or fully censored, with the affected side. The physical safety
margin is derived from the lateral sample step and native source-pixel pitch.
A core-censored observation records only signal existence: it cannot seed a
track, supply a center, count as direct coverage, authorize a bend or endpoint,
or authorize cleanup. An internal censored run is applicable only when the
existing tracker bridges compatible observations within 16 profiles and 20 m;
otherwise coverage is incomplete. A meaningful-signal incomplete candidate is review-required: the modeless preview shows its exact final geometry and requires explicit session-local confirmation before Apply. A search-edge
label requires censored evidence intersecting that selected bridge projection; an
unrelated clipped parallel mode does not relabel the bridge. A tested robust
multi-point extrapolation was intentionally rejected because it fragmented the
public complementary sparse corridor and private sparse replay; deeper semantic
strand identity remains in the deferred multimodal plan. Legacy
v0.2 tracking does not consume this classification.

A corridor core is treated as laterally complete when both threshold crossings are bracketed by valid below-threshold samples inside the configured decision window. Native source-pixel pitch remains localization uncertainty and does not reserve a fixed margin at both edges. Profile filtering cannot import signal from outside that window. Ordinary 7-10 m operation remains supported, and one-shot retry is bounded to the calibrated 7.01-14 m half-width range; optional nearby-way displacement scoring uses a fixed 7.01 m physical normalization, so widening does not make remote corridors cheaper.

The modeless preview explains complete, bridged, and unresolved search-edge
coverage. An explicit 'Retry with wider search...' performs a fresh full-segment
run using a bounded physical half-width override. The override is not persisted,
does not stitch old profiles, and revalidates source geometry, layer identity,
and managed-source identity before acquisition.

A nonadjacent protected cleanup anchor freezes its nearest safely bounded
neighborhood rather than disabling unrelated intervals. Cleanup reports carry factual
eligible, changed, and frozen interval counts; all-rejected local attempts are
reported as rejected, not unchanged. Each remaining interval
is processed independently, frozen geometry is exact, and at most one partial
cleaned sibling is produced after fresh assignment and whole-preview safety
checks. Preview status distinguishes skipped, unchanged, partial, full, and
rejected outcomes. Format 14 adds typed candidate disposition, reason codes, review confirmation, revalidation status, and reviewed/applied preview identities. Format 13 adds band-boundary fields and cleanup interval
counts; retry widths and reasons are retained in credential-safe slide logging.

The selected-source access check bypasses cache reads and tests a deterministic
stencil of at most five visible z15 coordinates. A cached tile proves only cached
availability, and all-NO_TILE results are spatially inconclusive. JOSM's visual
TMS path treats a confirmed spatial HTTP 404 as transparent, without changing
plugin-direct source availability semantics.

## Guardrails

- JOSM downloaded-area validation must use geographic `Bounds` and `LatLon`, not projected `EastNorth` against `DataSourceArea`.
- Raster candidate points are tracked in oversampled capture space and must be divided by `RenderedHeatmapSampler.RASTER_SCALE` before converting back through the slide-time capture bounds. Do not reproject them through the current `MapView` after the user has panned/zoomed.
- Metre logic must read `ProfileSamplingAnchor.cumulativeGroundDistanceMeters`; raster anchors and oversampling ratios are not physical distance. Keep visible and managed profile locations unchanged unless a separate sampling change is explicitly approved.
- Visible-layer alignment requires the selected segment to be inside the captured raster. Do not let off-raster fallback profiles silently drive endpoints toward zero offset.
- Managed Strava alignment may route live alignment through `TileHeatmapSampler` when complete managed access values are configured. Keep the legacy visible-layer path as the no-managed-access fallback, and do not add post-hoc geometry consensus, parallel-way scoring, or internal refinement unless the maintainer explicitly asks for that behavior. Combined detectors must operate by intensity-level fusion before ridge detection.
- Stable fixed-scale inference at the default z15 zoom should sample the source tile raster directly. Broad max-dilation at z15 erases cross-section gradients and can make an off-center way appear already aligned; lower-zoom dilation, if used, must remain small and covered by `TileHeatmapSamplerTest`.
- Saturated broad corridors should be centered using their high-intensity core before ridge tracking. Cross-section denoising runs after color-to-intensity mapping and keeps raw, B3 `[1,2,1]`, and B5 `[1,4,6,4,1]` profile evidence. B5 is the primary extraction profile because it kept the fixture regression stable; B3 remains exported as the lighter stability comparison. Both filters use signal-gated power means (`p=2.0` for normal/high signal, `p=1.25` for weak profiles) and conservative blends so empty background is not spread into weak traces. Fine-scale half-phase samples reuse those kernels at doubled index stride, so localization becomes sub-source-pixel without narrowing the denoising filter. Peak and anchor scoring should prefer positions where raw/B3/B5 centers agree. Longitudinal smoothing should treat alternating motion below roughly one source heatmap pixel as aliasing, while preserving sustained low-frequency curvature or switchbacks; cover both behaviors in `HeatmapFixtureArchiveTest` and `RidgeTrackerTest`.
- Rough sketch selections use the configured managed search half-width; do not silently widen them. Candidate applicability must also reject structurally unsafe traces with abrupt lateral jumps or acceleration, because a high-SNR heatmap trace can still be the wrong parallel trace.
- Direct intensity modes are rendered-pixel scalar modes, not a Strava raw-data API. Keep `Color mapping` as the default for Strava PNG tiles unless a documented and permitted raw scalar source is added.
- Repeated-node selections are unsafe because one OSM node cannot carry two independent slide positions. Reject selected segments where a segment node occurs more than once in the way, including occurrences outside the selected range, unless a future implementation explicitly models occurrence identity.
- Modeless previews must be invalidated before candidate switching and before apply when the underlying way node sequence or source node coordinates have changed.
- No-signal candidates may be exported for diagnostics but must not be applicable. Short unsupported runs can be bridged only when there is real heatmap signal before or after the gap.
- Corridor-aware candidates whose informative track terminates locally or contains an unapproved longitudinal gap are review-required only when meaningful signal remains and no structural, topology, assignment, stale-source, or downloaded-area failure exists. They show the exact final preview and require explicit session-local confirmation; no-signal and unsafe candidates remain blocked. Detector priors must not promote them automatically over complete candidates.
- Connected-way safety checks inspect only segments directly adjacent to the shared junction and ignore intersections inside a source-resolution-aware junction tolerance. Short lateral excursions are measured against the robust corridor tube, so a sharp shape supported by both the tube and heatmap is not rejected merely because raw profile offsets reverse.
- Geometry-dependent safety checks use each candidate's cached final preview after fixed-anchor reconstruction. Debug export must preserve raw tracker geometry separately from final preview geometry, and immutable original geometry separately from actual post-Apply geometry.
- In precise mode, simplification must not be followed by uniform redistribution of points. The simplified centerline density is intentional and should be preserved.
- In precise mode, simplification should run after fixed anchors are restored and per fixed-anchor interval. Do not simplify the whole traced centerline before interval reconstruction, because that can erase all points from one leg of an orthogonal or multi-part segment.
- Downloaded-area bypass and junction/endpoint movement are both opt-in settings. Keep defaults protective.
- When junction/endpoint movement is enabled in precise mode, simplification is ignored so selected or shared nodes are not simplified out of the way.
- If simplification or junction movement removes existing points in precise mode, dropped untagged/unreferenced nodes must be removed from the dataset to avoid leaving stray unconnected nodes behind.
- Tests should protect the 0.2-compatible visible-layer behavior even when that behavior is known to be simpler than the later experimental fixed-tile line.

## Palette Notes

- `hot` is a single-ramp brightness scheme: white/yellow center > orange > red/dark red.
- `blue` is a single-ramp blue/cyan scheme: white or light cyan/blue core > medium cyan/blue > dark saturated blue shoulder.
- `purple` is a single-ramp purple/magenta scheme: bright purple/magenta core > medium purple > dark purple.
- `bluered` is a dual-color semantic scheme: red/magenta high-activity center > purple transition > blue/cyan lower-activity shoulder. Hue and saturation must dominate raw blue/cyan vividness.
- `gray` is dual-color in practice: weak/medium traces may be gray/blue-gray, while high-activity traces can become pink/magenta. The classifier should score both the neutral ramp and the magenta/violet center while still exporting raw scores for calibration.
- `dual` is an internal rendered-layer classifier retained for palette regression tests and preview alternatives. It classifies the same visible rendered layer rather than fetching a separate source tile.
- Every base detector mapping has a `-corridor` response variant. The response is applied after native palette-to-intensity conversion and before shared profile filtering, band extraction, and ridge/corridor tracking. Keep response curves separate from tracker behavior; a detector suffix must not select a different geometric tracker.
- `bluered-combined`, `gray-combined`, and `multi-combined` are combined-intensity classifiers. Maintain them as weighted compositions of named single classifiers, not as separate ridge-tracker behavior.
- Direct `luminance`, `value`, and `alpha` source modes bypass palette mappings entirely and should be tested against scalar/transparent fixtures rather than palette-ordering assertions.

The palette ranking is heuristic and should be changed together with regression tests in `HeatmapFixtureArchiveTest`.

### Bounded modern referrer watches

`NetworkSnapshot.incomingReferrerWatches` records complete incoming way/relation
identities separately from materialized primitive payloads. This lets unchanged
remote network branches remain outside a bounded capture without hiding changes
to their references. Every captured primitive needs an explicit watch entry;
production constructors never infer completeness from the captured subset.

`AlignmentEditPlan` derives proposed watches from the captured external baseline
and the proposed internal references. It requires incident payloads for moved or
removed nodes and changed ordered incidence, including retained-node detachment
and reordering. A protected selected boundary may retain identity-only external
watches only while its occurrence and outward node payload stay exact. The apply
command compares these complete watches against live referrers. This prerequisite
does not establish live capture integration or resolve the host failed-redo gate.

### Detached A scalar input

`DetachedScalarProfileSampler` supplies the actual Corridor-aware tracker with
profiles from an immutable scalar evidence snapshot and frozen sampling locations.
It preserves raw/B3/B5 evidence and keeps output raster pitch distinct from native
source uncertainty. Scalar data never passes through RGB palette conversion.

Raster support and decision authorization are separate. Every interval between
lateral samples must have complete raster support and remain within the decision
region before its endpoints may contribute route-position evidence. Valid halo
pixels remain available to filtering. Unsupported intervals propagate through
filters and peak extraction instead of becoming zero-filled complete ridges.
Cancellation is checked during filtering, plateau scans, peak construction and
materialization. Legacy sampling retains its original overloads and arithmetic.

`DetachedScalarProfileSamplerTest` compares exact Legacy profile evidence on a
fully supported frame and invokes the production tracker. It also covers sampled
and unsampled holes, a concave decision-region notch, valid parallel modes, halo
filter contribution and cancellation. This is an input prerequisite: the modern
A TraceEngine adapter and live modern engine integration are still required.

### Bounded network snapshot producer

`NetworkSnapshotCapture` reads the live dataset under its read lock on the EDT,
then returns immutable detached network values. It derives collision membership,
complete necessary way/relation payloads, incoming identity watches and fixed
ports from the actual inventory. Unchanged remote branches may terminate at
identity-only watches. Capture membership does not grant editing authority.

The input carries explicit selection and accepted movement/recovery permissions.
Tagged movement without feature handling is rejected. Junction reattachment may
authorize receiving-way occurrences along a frozen locus; independent incident
shape-node movement still requires reconstruction permission. Necessary nested
relations use iterative, budgeted traversal, with checks before queue expansion.

`V022NetworkSnapshotCaptureTest` covers real EDT datasets, detachment and exact
unchanged state, bounded closure and query membership, permissions, invalid inputs,
resource limits and 20,000 nested relations. The producer is a prerequisite; live
action/preview integration, total-attempt accounting and failed-redo history
requirements remain open.

### Modern A engine adapter

`CorridorEngineAdapter` implements `TraceEngine` using the production detached
scalar sampler and Corridor-aware tracker. Its request carries exact frozen
`CorridorTraceInput` locations and physical lateral step; missing or mismatched
inputs fail closed. Fixed endpoint constraints retain topology-only support when
the endpoint is away from the measured ridge. Output uses the captured raster
transform, and counters come from actual optimizer diagnostics.

Before exact optimization, the modern entry point admits the complete conservative
state/pair/transition bound and raw alternative count. Existing tracker overloads
and arithmetic remain unchanged. A, image search and Hybrid explicitly expose
unavailable posterior probabilities; B retains its conditional probabilities.
Unknown probability must not become a cross-engine ranking penalty when the
currently unused preview adapter is wired. Common final ranking is posterior-free.

The adapter has direct production parity, fixed-anchor, provenance, snapshot,
resource and availability regressions. An independent rotated 2 m raster probe
verified coordinate conversion. Live modern engine/UI integration, refitting,
production replay and complete attempt-wide accounting remain unfinished.


### Modern final-route provenance

Common final processing preserves typed existing node occurrences separately from generated candidate points. Retaining an existing identity and fixing its coordinate are independent constraints: removal-only nodes may be omitted by authorized reduction, but retain their original coordinate if kept. Movable non-removable nodes retain identity while following their explicit movement authority. Final assignments and protected positions are immutable, checked against the detached selected way, and evaluated on actual final geometry.

Fresh point and segment support is measured again after refitting or reduction; original support remains diagnostic provenance. Fresh no-signal and boundary-censored ownership cannot become direct support by borrowing source flags. Exact consecutive coincident existing occurrences remain distinct topology identities. A prepared zero-length connector index preserves their geometric adjacency with linear construction and constant-time queries; generated duplicates, remote touches, different-way/nonconsecutive identities and overlaps receive no exemption. This detached pipeline work does not complete the live modern preview or edit-plan integration.


Frozen image refitting uses exact clipped 6/10/20 metre windows with physical quadrature. Boundary interpolation retains both contributing profiles' branch and orientation authority; missing or competing contributors cannot authorize a zero-curvature target. Window lookup is indexed to intersecting physical cells, and the modern pipeline carries cooperative cancellation through cleanup, refitting, final branch re-extraction, and point reduction.

### Offline confidence calibration

The v0.22 calibration module fits regularized logistic coefficients on independent geographic training groups and evaluates a deterministic disjoint holdout. Exact duplicate outcomes do not add weight, and each site contributes total weight one across its actual outcomes. The serialized model binds the domain, geometry parameters, immutable feature encoding, solver configuration and predeclared reliability policy. Group counts or solver convergence alone never establish calibration. Every populated fixed probability bin must satisfy the declared independent-site support and simultaneous reliability bound.

Severe-error certification uses the eligible high-confidence site population, with any qualifying wrong outcome making its site an error. Empty populations are unavailable. Numerical input failures produce typed errors or explicit unavailable status; saturated probabilities zero and one remain valid. These offline outputs never authorize Apply or bypass deterministic geometry checks. Parameter search, production ablations, independent/private evaluation and live confidence consumption remain separate unfinished release requirements.

### Stepwise live review and historical previews

New live starts use Legacy. The modeless review exposes A and B as explicit refinements, retains review Undo/Redo history and applies only the final confirmed result. Smoothing remains unavailable pending its separate qualification. Deprecated standalone preview factories refuse before starting work; historical A/B/Image/Hybrid engines and readers remain available for their internal and replay contracts. The earlier read-only A/B preview described in prior releases is historical, not a current menu entry.

### Current modern contact and disconnection planning contracts

Modern independent crossings, touches and overlaps use one certified contact
assessment: unchanged contextual geometry without shared incidence at that contact
is review-required. Shared-incidence, self-intersection, authority and stale-source
failures retain their blocking checks. A waterway warning asks the mapper to verify
bridge, culvert, tunnel or ford handling; the planner does not infer those tags.

The disconnection backend retains the immutable factual capture from before fixed
islands are imposed. Explicit intent binds that initial source hash. Effective
capture must preserve primitive, coordinate, tag, referrer, region and port facts,
with original movement/removal authority only a subset of that initial authority.
Choosing a junction releases its island restrictions only for originally movable
ordinary nodes; original shared nodes and other ways remain protected and unchanged.

The plan binds source, chosen original occurrences, geometry mode, deterministic
replacement nodes and exact proposed external-port identities. Candidate-owned
assignments target replacements while retaining original occurrence provenance.
Move Nodes can create only those explicit replacements. A shared private-constructor
port proof recognizes an authorized boundary identity change only when its original
GEOGRAPHIC boundary/outside coordinates and adjacency are unchanged. Model region
checks and contact classification consume the same proof; changed geometry gains
no edit-region or certification exception.

Capture authority specifications bind selection, permission and source to the full
request; interval subrequests also retain its geometry mode and engine. Nonempty
attempts derive exact interval requests from the full source, preserving legitimate
interval chainage and remaining budgets. Inference engines must match their owning
requests. Every chosen occurrence
needs an actual retained production route with positive finite direct support and
no hard quality finding, even if its disposition claims review. Frozen/no-route,
cancelled, resource-limited or inconsistent results cannot supply clone authority.

The modeless chooser keeps occurrence choices session-local and recomputes through
a fresh owned capture; clearing a previous choice restores empty authority.
Versioned `FrozenReplayCodec` envelopes preserve initial source, mode, occurrence
replacements and proposed ports. Empty constructors and historical hashes retain
their native behavior; absent fields never grant disconnection authority.
New ordinary and interval contact receipts bind actual contacts, plan and exact
confirmation identity to production replay. Non-FIXED contact-only captures retain
factual diagnostics but explicitly refuse unsupported contact/edit-plan replay;
supported disconnection capture keeps the existing FIXED selected-way-only policy.
The live contracts remain enforced by `IntervalTraceBatch`,
`SharedNodeDisconnectionPlanner` and `AlignmentEditPlan`.

### Corridor A measured-position policy

New ordinary visible and managed Precise Shape captures bind
`R7_OWNED_MEASURED_CORE_COST_V1` and its distinct capture hash. Recognized R3/R4/R5
captures and frozen R6 requests retain their own identities; MOVE stays historical.
In a legitimately non-admitted original domain, `DIRECT_MEASURED_CORE_V2` keeps
the R4 state/gap graph, omits the extra synthetic tube amplification and uses
`band.centerOffsetPx()` on both equivalent-peak branches only for directly
supported, positionally measured bands. Other rows retain R6 arithmetic. Prepared
ADMITTED solves remain historical, and cancellation/resource/binding failures
cannot enter an alternative solve. Core clipping and predicted contributors do
not supply measured centers; a direct sparse-parent envelope is not a bright
midpoint certificate.

Receipts snapshot actual domain policies, retain at most 512 observations and
charge 128 bytes per retained entry within the existing combined admission cap.
Absent observations remain unavailable. R6/R7 CSV cost-policy schema 1 is
additive; older policy encodings/layouts remain unchanged. State and transition
inventories stay fixed across intentional objective changes, while cumulative
allocations after strict cost improvement can differ and must be reported.

Portable geometry regressions distinguish raw tracker points from the final
union of generated and existing-node identities. Compare protected coordinates,
typed assignments and geometric coverage instead of assuming equal cardinality.
Near-collinear distance oracles use local-vector projection and a residual norm;
subtracting squared distances can create false failures at tight tolerances.

### Modern source freshness in the current development build

For modern managed-source Apply/Redo, the command receipt reads the current
plugin-owned tile coordinator, its actual acquired generation, persisted source
settings, and current projection on each execution. Direct managed acquisition
copies tile pixels into a detached mosaic before inference; JOSM display filters
do not own that mosaic. A visible-rendered capture of `ManagedHeatmapLayer` is
preview-only for Apply: JOSM 19555 exposes a live mutable image-processor list,
and filter/offset settings can mutate before their change callbacks acquire the
plugin's visible epoch monitor. The epoch is therefore not an enforceable
render-input lease. The action refuses that route before creating a command;
source checks do not paint or fetch tiles while the dataset write lock is held.
Generic third-party visible imagery still lacks a provider-wide render lease;
its separate Apply/Redo policy must be resolved before claiming full source
freshness or release readiness.

## Selection and live review

Select only the way to align a closed ring such as a roundabout. The closing node stays fixed, even with junction adjustment enabled. To align part of a ring, choose two nodes that each occur once in the way. This selects the arc between those nodes in stored way order.

For longer ways, `Select Longest Junctionless Segment` uses endpoints and shared-way nodes to divide the way into maximal candidate ranges, then removes branching or uncertain junction nodes from each candidate's ends. It chooses the longest remaining range with at least two occurrences. A junction can remain an endpoint only when exactly two complete, non-degenerate ways in the active data layer meet there at their respective endpoints. With one node selected alone, the containing way is inferred only when exactly one live way in the active data layer refers to that node and the way has complete geometry. If the node belongs to multiple live ways, select the intended way too. With a way and one node selected, the selector considers the original adjacent ranges containing the hint, trims their junction endpoints, and chooses the longer eligible result. An unsafe junction hint is excluded from the returned range; a safe end-to-end continuation can remain an endpoint. The hint is replaced by the chosen range's two safe endpoints, ready for immediate alignment. Repeated-node ambiguity is rejected and may require splitting the way or choosing a simpler section.

### Stepwise review

The ordinary action runs the saved starting algorithm once. **Refine using A**,
**Refine using B** and **Smoothen** operate on the exact selected result, including
a previously smoothed result. Each operation uses the selected parent’s detector.
Choose among the available results after computation. The preview shows
the current edit mode and the node changes from the proposed edit plan. Review Undo
and Redo restore cached geometry, choices, findings and mode without rerunning work.

In Move Existing Nodes, open the arrow beside Refine using A or Refine using B and
choose **Run in Precise Shape** to refine the selected preview in that mode. If an
A or B route only failed because the existing nodes could not represent its shape,
the originating preview offers **Retry A in Precise Shape** or **Retry B in Precise Shape**.
When a sibling succeeds, use Undo to return to the exact originating preview.
The retry uses the original capture and edit limits. Successful Precise results pass
their mode to later steps. If the starting Move result has no usable parent because
it needs additional shape points, start a fresh Precise Shape alignment.

When the starting A/B result already matches OSM, you can still refine or smooth
it. Accepting that unchanged result leaves data and Undo history intact.

Medium and Strong smoothing are alternatives from the same unsmoothed selected
parent. Changing strength does not smooth the Medium result again. Original
movement permissions, fixed and shared anchors, and whole-preview safety checks
continue to apply. An unavailable or rejected optional result retains its parent.

Rendered raw high-resolution input can exceed the bounded work available for a
new refinement capture. That attempt reports a resource refusal and keeps the
selected stage usable; it does not silently change resolution or run a detector
with incomplete evidence.

The result review hides while optional work runs. A modeless progress window
provides Cancel, and the diagnostics menu and shortcut remain available. Returning
to an earlier stage or selecting another retained root composition keeps its saved
forward branch; only a successfully published replacement changes that branch.
Intermediate previews do not edit OSM. One final Apply creates the edit command,
whose Undo and Redo use stored coordinates. Export diagnostics through the menu or
shortcut, including after failure or cancellation.

Connections are preserved by default. In the modern preview, use **Disconnect
selected way at shared nodes…** to choose individual shared-node occurrences or
all eligible occurrences. The chooser explains unavailable tagged, relation-sensitive
or incomplete cases and reports the connections being removed. It starts a fresh
preview; review the highlighted disconnection locations and confirm that exact plan
before Apply. The choice lasts only for this preview session. Original shared nodes
and all other ways stay unchanged, and disconnection plus sliding is one Undo operation.

Independent crossings, touches and overlaps require review rather than creating
connections automatically. For a stream crossing, check the required bridge,
culvert, tunnel or ford handling yourself; the plugin does not infer or change tags.

Use the selected way alone or select it with the two nodes bounding a
section. The preview permits panning, zooming and switching candidates.
Use `Cancel` or `Close`, or supersede an action to cancel pending work. A change to
the source, settings, projection or relevant OSM data invalidates an old
preview. Modern routes share final validation.

An applicable managed-source interval plan can Apply as one JOSM command after source
and network validation; Undo/Redo preserves the complete edit transaction. Generic
visible-layer interval previews are currently read-only because JOSM does not expose
an authoritative render revision for a safe interval Apply. Narrow single-range
visible A/B Apply remains subject to its existing source, geometry, and settings
guards. Review-required routes need explicit session-local confirmation; blocked
routes cannot Apply. A failed stale Redo shows a failure and requires a fresh
alignment attempt.

## Advanced alignment settings

See [settings by task](SETTINGS.md) for user-facing recommendations.
The following is the implementation reference for saved controls and
candidate handling.

- `Alignment mode`: use `Move Existing Nodes` for normal OSM ways whose node count should remain stable. Use `Precise Shape` when drawing from a rough sketch or when the existing geometry is too coarse.
- `Starting algorithm` offers Legacy, Corridor-aware A and experimental Probabilistic B. Legacy uses managed tiles when access is configured and the visible layer otherwise. `Alignment source` selects the source for A and B. Automatic prefers managed tiles when access is configured. Refinement keeps the original capture and sampling. Refine and Smoothen use the displayed stage’s edit mode. In Move Existing Nodes, each A/B menu can run one refinement in Precise Shape.
- `Inference mode` applies to Legacy on managed tiles. `Stable fixed scale` uses calibrated fixed-scale sampling and avoids broad z15 heat dilation. `Raw high-resolution` uses the source tiles directly. All three algorithms use the configured inference and validation zooms and metre-based sample step on managed tiles.
- On managed tiles, rough 2-5 node sketches use the same configured `Search half-width (m)`. The 25 m default accommodates displaced paths. A narrower width can help when nearby parallel traces make the intended branch ambiguous.
- When a preview offers `Retry with wider search...`, the button re-runs the complete unchanged selection once at the larger physical half-width you enter, capped at 14 m. The retry is run-scoped and captures fresh profiles.
- With a visible layer, Legacy uses the pixel half-width and step. A and B use the pixel step and the larger of the pixel half-width converted to ground metres and the configured metric search half-width. On managed tiles, all three algorithms use the metric search half-width and sample step.
- `Geometry cleanup...`: opens the dedicated cleanup dialog, also available as `More tools -> Geometry Cleanup Settings...`. Cleanup is disabled by default and applies to future Corridor-aware A candidates in Precise Shape mode.
- `Geometry cleanup`: choose one effective operation: `Off`, `Reduce points only`, `Conservative`, `Balanced`, `Strong`, or `Custom`. Selecting a named cleanup choice enables constrained cleanup for future slides; upgrading an old disabled configuration remains `Off`. Every constrained choice evaluates the same fixed 6/10/20 m evidence bank, then applies its own monotonic ripple strength, Laplacian strength/pass count, reduction deviation, and fit-retention limits. `Reduce points only` never moves retained coordinates.
- An enabled choice may add one cleaned sibling while retaining the raw candidate. The preview opens on a valid changed cleaned sibling of the highest-ranked applicable base candidate and prominently reports whether cleanup was unchanged, partial, fully applied, skipped, or rejected. A nonadjacent protected anchor freezes only its smallest safely bounded neighborhood; independent intervals may still be cleaned, and the preview reports both changed intervals and unchanged protected neighborhoods. Unsupported, interpolated, off-raster, no-signal, and scale-conflicted points remain exact local boundaries; they do not automatically disable cleanup on independent valid intervals.
- `Intensity source`: `Color mapping` is the default for Strava heatmaps. Direct modes use pixel luminance, max channel, or alpha and run a single detector. Legacy supports direct modes on either source, and A and B support them on managed tiles. Visible-layer A and B require Color mapping with both detector expansion options off.
- `Run alternative detector mappings on current source` requires `Color mapping`. On managed tiles, Legacy, A and B apply the variants to the selected managed color. On a visible layer, only Legacy applies the variants to the single rendered heatmap. Corridor-response alternatives include `hot-corridor`, `blue-corridor`, `bluered-corridor`, `purple-corridor`, `gray-corridor`, and the internal `dual-corridor`. These apply the same shoulder-preserving response after native palette-to-intensity conversion and then run the selected shared tracker. Additional calibration variants include `bluered-cool`, `gray-magenta`, `gray-strict`, and `purple-strict`. Experimental `bluered-combined`, `gray-combined`, and `multi-combined` modes first fuse named color-to-intensity mappings into one intensity field, then run the same ridge tracker on that fused field.
- Candidate ordering evaluates the selected palette first, a proven complete managed `all-colors-combined` source second, and selected-raster alternative mappings after those source tiers. Every requested mapping remains listed with its outcome, including source or resource unavailability.
- `Aggregate all managed color schemes into one intensity map` requires managed source tiles and `Color mapping`. It downloads and locally caches the base `hot`, `blue`, `bluered`, `purple`, and `gray` source tiles for the selected segment, converts each through its native semantic intensity mapping, fuses those intensities with the calibrated p=1.25 weighted power mean, and runs ridge tracking on that fused field. The aggregate candidate requires all five base source colors at every required zoom in the same sampling frame. If a required color is unavailable, the selected-palette candidate remains available and the aggregate failure is recorded.
- `Show aggregate intensity layer`: adds a non-editable `WayHeatmapTracer aggregate intensity` layer after the settings dialog is accepted, even if the aggregate detector candidate itself is disabled. The layer sits immediately above the managed Strava layer, fetches the managed base colors for the visible map area, and visualizes the scalar aggregate field as white on transparent at 80% opacity. A tile is displayed only when all five source colors are usable; incomplete, authentication-blocked, and rate-limited states remain explicitly unavailable rather than rendering a misleading subset. Aggregation uses weighted native semantic intensities with a conservative power-mean emphasis on high-intensity evidence. This visualization is diagnostic only: enabling it does not add palettes to an alignment run or change candidates.
- `Enable preview candidate rating mode`: default off. The Legacy preview adds `++`, `+`, `0`, `-`, `--` ratings and negative tags for `off-the-line`, `jumping`, `unnecessary kinks`, and `bad junction shapes`.
- `Use nearby parallel ways as alignment context` is a saved compatibility option. The ordinary A and B action rejects it on both sources and Legacy ignores it. The saved wider-discovery option does not run a wider search in ordinary alignment.
- `Allow aligning without downloaded OSM area`: default off. Enable only for intentional local heatmap-only drawing when no OSM server area is downloaded.
- `Adjust junction and endpoint nodes` is a Legacy option and defaults to off. A and B use their own junction policy. Incident-way reconstruction requires the Reattach policy and an eligible junction.
- `Verbose logging` applies to all three algorithms. `Debug overlay` is available in the Legacy preview.
- `Bypass managed tile cache...`: use after expired cookies or failed authentication may have caused placeholder or low-quality tiles to be cached. It changes the managed layer URL and starts a new plugin source-tile cache generation, so both JOSM's visible managed layer and the fixed-resolution sampler fetch fresh tiles after you press `OK`.

### Candidate inspection

1. When preview candidate rating mode is enabled in settings, rate candidates with `++`, `+`, `0`, `-`, or `--` and tag negative features. Ratings are exported with the last-slide debug bundle for detector calibration.
2. While the preview is open, pan/zoom the map and toggle layer visibility in the layer list as needed. The preview dialog is modeless, and candidate switching/rating uses the geometry captured at slide time rather than reprojecting through the later viewport.
3. Avoid editing the selected way while the preview is open. If the way nodes or source coordinates change, the plugin refuses to switch/apply the stale preview and asks you to run the slide again.
4. If geometry cleanup is enabled, compare the raw candidate with its separately labeled cleaned candidate. A changed valid cleaned sibling opens initially, while the raw sibling remains selectable. The detail line reports the selected candidate's actual cleanup outcome and point/operation counts. A cleaned candidate is applicable only when its retained heatmap evidence, protected anchors, assignments, and topology checks all pass.

## Alignment capability reference

- Create or refresh a plugin-managed heatmap TMS layer from user-supplied access values. Confirmed HTTP 404 tiles in spatially empty Strava areas are painted transparently instead of showing JOSM's `No tiles at this zoom level` error; authentication, rate-limit, transport, and invalid-image failures remain visible.
- Choose Strava activity and color for the managed heatmap layer (`all`, `ride`, `run`, `water`, `winter` and `hot`, `blue`, `bluered`, `purple`, `gray`)
- Align from managed fixed-resolution Strava source tiles, or from the JOSM-rendered heatmap imagery layer using the `0.2.0` rendered-layer sampler and ridge tracker when managed access is unavailable
- Optionally run the same visible-layer detector with multiple color classifiers (`hot`, `blue`, `bluered`, `purple`, `gray`, internal `dual`, and experimental combined-intensity detectors) and show the resulting candidates in the preview
- Optionally bypass palette color mapping and sample scalar rendered-pixel intensity directly from luminance, max RGB channel, or alpha for non-Strava or diagnostic scalar imagery
- Use cross-section gradient evidence, intensity/prominence, raw/B3/B5 peak-center agreement, and source-pixel roughness when ranking ridge candidates and confirming longitudinal stability
- Resolve ridge geometry through reliable anchor profiles and constrained intervals, reducing short weak side excursions near crossings
- Treat source-tile resolution as a real evidence limit: sub-source-pixel alternating wiggles are penalized, while sustained bends remain available as candidate geometry
- Choose Legacy, Corridor-aware A or Probabilistic B as the starting algorithm, then optionally refine or smooth the selected result; these optional operations never run automatically.
- In corridor-aware mode, combine complementary intermittent recording strands into an additional `sparse corridor` candidate when their longitudinal union is coherent. Direct child evidence and bounded interpolation remain distinct, every elementary child stays selectable, and persistent deep-valley parallel roads remain separate.
- In corridor-aware mode, map RGB to scalar intensity first, interpolate corridor edges and intensity evidence between source samples, then build local L0/L1/L2 Gaussian levels from the imagery already acquired for the slide. Source pixels define evidence uncertainty, not a grid to which the result must snap.
- In corridor-aware mode, associate the same longitudinal strand through short gaps, fit confidence-weighted 5 m and 12 m robust corridor references, and add a 32 m reference only for weak signal without sustained motion. One exact second-order centerline optimization follows that evidence; temporary side traces cannot authorize a lateral switch, while sustained weak turns and switchbacks retain the local reference.
- In corridor-aware mode, constrain fixed anchors before geometry is built, derive endpoint approach direction from the selected branch rather than the connected road, and keep movable endpoints/junctions within both a source-position prior and a hard 10 metre/configured-search limit. Missing reliable branch-approach evidence lowers candidate ranking and remains visible in diagnostics, but does not alone disable Apply; independently detected foldbacks, terminal kinks, or genuine pre-junction crossings still do.
- Show the slide-time rendered tile zoom used by JOSM in the preview dialog when the heatmap layer exposes one
- Optionally allow alignment in local/no-download layers, bypassing downloaded-area checks for heatmap-only drawing
- Optionally allow junction and endpoint nodes to move with the traced heatmap geometry
- Resolve the heatmap source as a managed source-tile configuration or as a visible imagery layer by managed layer, exact selected layer title, or regex
- Align one selected way, or one way plus two selected nodes on that way
- Offer two alignment modes:
  `Move Existing Nodes` keeps the node count and only moves non-fixed interior nodes
  `Precise Shape` rebuilds the selected segment from the traced heatmap centerline, reusing existing nodes where possible and adding or removing interior nodes as needed
- Apply operations use JOSM undo/redo commands. Undoing a precise-shape slide restores its original topology, coordinates, and primitive modified flags, so a layer that was clean before the slide becomes clean again.
- Keep fixed segment endpoints and shared interior nodes anchored while previewing/applying the result
- Treat shared interior nodes as fixed anchors to avoid distorting branching topology
- In the modern alignment path, a crossing, touch or overlap with independently captured, unchanged contextual geometry requires review instead of being blocked solely by that contact. Inspect the exact preview before confirming; for waterways, verify whether a bridge, culvert, tunnel or ford is needed. No tags or connections are inferred, other geometry remains unchanged, and shared nodes stay protected by default. Self-intersections, unsafe geometry, missing authority and stale sources remain blocked.
- Select the globally longest endpoint/junction-bounded segment, or select a node on an unambiguous way, or a way plus a node, to target the containing segment
- Configure optional future-slide geometry cleanup, which can reduce heatmap-traced points and, in its combined mode, apply constrained smoothing before reduction while preserving fixed anchors
- Refuse to edit when the selected segment or proposed aligned geometry would extend outside the downloaded JOSM area
- Refuse to apply a preview if the selected way or source node coordinates changed while the modeless preview was open
- Refuse unsafe repeated-node selections where a selected node also occurs elsewhere in the way
- Keep no-signal, too-weak, and structurally unsafe detector outcomes visible for diagnosis. No-signal candidates, structural/topology/assignment failures, stale-source failures, and downloaded-area failures are blocked and cannot be confirmed or applied. Meaningful-signal candidates with incomplete longitudinal evidence are review-required: their exact final preview can be inspected and explicitly confirmed before Apply. A core clipped by the search boundary is signal-existence evidence, never a measured center; only a bounded short gap between compatible observations may be bridged. Wider retry remains explicit and run-scoped.
- Detect multiple nearby ridge candidates and allow the user to pick one
- Show a modeless preview overlay before applying, including a legend, labeled alternative ridge candidates, and a ridge selector that updates the preview before confirmation
- Export a redacted last-slide debug bundle for remote debugging, including exact settings, sampled color schemes, logs, original/preview geometry, scoring details, sparse-bundle/direct/interpolated CSV evidence, and heatmap tile images
- Package logs on the JOSM machine with a small bash helper

## Current Limits

- Survey mode is not implemented yet.
- Access values are kept out of docs and diagnostics, but the current plugin stores them in JOSM preferences rather than OS-backed secure storage.
- Heatmap interpretation is strongest for `hot`, `bluered`, and `purple`. `gray` and `blue` are supported but may still need additional tuning in difficult cases. `gray` is treated as a dual-color scheme because high-activity traces can become pink/magenta rather than merely brighter gray; `purple` uses the real purple/lavender palette path rather than strict old magenta-only hue matching.
- Managed Strava imagery consists of rendered PNG tiles. The plugin estimates intensity from pixel colours. It has no access to individual activities or raw activity counts.

- New installations default to Legacy; saved Legacy/A/B starts remain selected. Sparse-corridor parents remain hypotheses, not declarations that several traces are one OSM way.
- In the earlier corridor-aware tracker, parallel-way awareness was opt-in. The ordinary Legacy action now ignores this compatibility setting and A/B reject it. The compatibility implementation uses downloaded nearby `highway=*` ways as read-only ranking context; it never edits those ways and cannot prove lane or carriageway semantics on its own.
- With complete managed Strava access values, `Stable fixed scale` and `Raw high-resolution` align from fetched source tiles rather than the current screen capture. This makes sliding independent of the current JOSM zoom and allows the selected way to extend outside the current viewport.
- Without managed Strava access values, alignment falls back to the legacy visible rendered-layer path. In that fallback mode, the plugin temporarily renders the selected segment plus the search corridor through a normal-resolution virtual JOSM viewport. If one viewport would be too large, it pans that virtual viewport over the extent and stitches the rendered chunks for sampling, then restores the user's previous viewport.
- Fixed source-tile inference uses the configured inference zoom, validation zoom, search half-width meters, and sample step meters. The fixed-scale sampling reference remains source tile z15, 6.0x reference raster, 0.389 m/px reference view, and about 1.56 m sampling step. New or missing search-width preferences default to a 25 m half-width, allowing realistic lateral displacement beyond the earlier 7.01 m search. Explicitly saved widths are preserved.

## Corridor A Tracing Policy

New Corridor A Precise Shape captures use `corridor-a-r7-owned-measured-core-cost-v1`.
The prepared correspondence solve retains priority and its existing behavior. Otherwise,
the exact optimizer uses directly measured heatmap centers as position targets, with a
smaller competing pull from the smoothed corridor reference. It retains the original
lateral choices and bounded gap rules. This addresses unsupported zigzags while preserving
supported bends; weak or ambiguous imagery can still require review.

Predicted points and clipped cores do not acquire measured-position authority. Sparse
parent corridors remain alternatives alongside their individual strands, and their broad
envelopes do not prove that a bright trace runs through the middle. Final image support,
protected anchors, topology and immutable Apply assignments remain independently checked.
MOVE and other engines retain their behavior. Older R3–R6 replay inputs retain their
explicit policies, including the historical R5 shoulder restriction. Diagnostics distinguish
the requested policy from the policy actually executed; unavailable observations stay
unavailable. Public synthetic tests provide implementation evidence, with real-case and
release qualification performed separately.

## Offline Confidence Calibration

The v0.22 offline calibration helper fits a fixed regularized logistic model only from independently human-labeled geographic groups, then evaluates its frozen coefficients on a disjoint deterministic holdout. Its model hash binds the parameter, domain, feature encoding, solver, and fixed reliability-gate settings. Public status distinguishes fitted/evaluated from validated: every populated predeclared probability bin needs sufficient independent-site support and a conservative group-level reliability bound within the fixed limit, otherwise empirical confidence remains unavailable. Actual outcome losses and predictions are averaged within a site to total site weight one; public JSON exposes no site identifiers. A numerical 1% severe-error certificate separately counts only eligible sites (an eligible site with any qualifying wrong outcome is an error); an empty eligible cohort is unavailable and even a certificate never grants Apply permission or bypasses deterministic geometry policy.

## Build

Requirements:

- Java 17+
- Gradle wrapper included (`sh gradlew`)
- Python 3.11+ available as `python3` for the debug export/analyzer integration test

Build:

```bash
sh gradlew clean build
```

### GitHub Actions CI

GitHub Actions runs the public validation profile on Java 17 and Python 3.11,
then runs the synthetic GUI smoke task under Xvfb after public validation
passes. CI makes no AI service calls. Its retained artifacts are limited to
public JUnit XML and HTML reports, the public runner's `summary.json` and
`status.json`, the smoke task's compact summary, and the verified plugin jar
after a public PASS. Private OSM data, heatmap tiles, captures, benchmark
inputs, and raw execution logs stay outside CI artifacts. Controlled timing and
private benchmark runs remain local workflows; shared CI results are not used
as release timing evidence.

The private benchmark retains strict RC6 equality by default. Its explicitly
approved RC10 mode allows the reviewed fitting and junction-protection changes
while retaining source, repeatability, native-plan, cancellation and 2× speed
checks. See [the benchmark host guide](scripts/v022-benchmark-host.md) for the
manifest choice and recorded differences.

### Plugin jar

The plugin jar is produced at:

```text
build/libs/wayheatmaptracer.jar
```

For unattended local validation, use Python 3.10+ and install the test
dependencies in the environment that runs the checks. The scripts use
`pytest`; the workflow-structure test also uses PyYAML. They do not depend on
`pytest-subtests`:

```bash
python3 -m pip install "pytest==9.1.1" "PyYAML==6.0.2"
```

Then run the public validation profile and keep the JSON status, stage logs,
JUnit reports, and a verified plugin jar outside `build/`:

```bash
python3 scripts/run-validation.py --profile public --output /tmp/josm-validation
```

Use `--background` to launch a plain local process, then inspect its durable
state with `--status --output /tmp/josm-validation`. `--resume` reuses only
successful stages whose source, inputs, and environment identity still match.
The identity includes the installed pytest version. Java build, report, and JAR
evidence use the same advisory build lock as the private benchmark; do not
delete that lock file while validation is running.
The private `rc` profile also requires explicit benchmark and strict replay
manifest paths plus an explicit private fixture manifest; its inputs and reports
stay local and are never part of CI. A public result records
`private_fixture_scope: not-executed`; it does not claim private fixture, RC, or
release validation.

```bash
python3 scripts/run-validation.py --profile rc \
  --benchmark-manifest /path/to/private-benchmark.json \
  --replay-manifest /path/to/private-replay.json \
  --fixture-manifest /path/to/private-fixtures.json \
  --output /tmp/josm-private-validation
```

The fixture manifest is an external JSON file with this exact schema and three
archive keys. Each SHA-256 is checked against the archive bytes before Gradle
starts and bound into resume identity; archives may remain in the local checkout
or be stored elsewhere. Do not add these files or reports to CI artifacts.

```json
{
  "schemaVersion": 1,
  "fixtures": {
    "fixtureRegression": {"path": "/private/wayheatmaptracer-testing.zip", "sha256": "<64 hex digits>"},
    "heatmapArchive": {"path": "/private/extracted-tiles.zip", "sha256": "<64 hex digits>"},
    "sparseCorridorDebug": {"path": "/private/last-slide-debug.zip", "sha256": "<64 hex digits>"}
  }
}
```

An explicit Gradle `-PvalidationProfile=public` excludes only the five tagged
private archive cases. `-PvalidationProfile=rc` runs the full suite and requires
all three archive paths. Calling `./gradlew test` without a profile preserves
the historical full-suite behavior, including the sparse replay's optional
assumption when no explicit archive property is supplied.

## Alignment diagnostics

[Collect a failure report](TROUBLESHOOTING.md#save-an-alignment-failure).
Inspect archives locally. Some fields exist only for particular engines,
source types and export formats.

Since RC11, modern capture failures and rejected/no-route previews leave the UI usable,
so you can run `Export Last Alignment Diagnostics` while the failure window remains
open. An incomplete-relation failure still requires downloading the missing relation
members before retrying. When a full export is unavailable, a small failure bundle
records the failure phase and available inference work; it does not claim to contain
the frozen inputs or an Apply plan. Geometry and topology safety blocks remain active.

For a failed **Refine using A**, **Refine using B**, or **Smoothen** action, export while the
review window still shows the affected candidate. Look in
`latest-refinement-action.json` for the action, phase, reason, and parent. An
edit-envelope refusal identifies the offending edge by its zero-based index.
For a budget refusal, `corridor-execution.csv` and `b-preparation-refusals.json`
carry the producer's work and limit facts when available. The refinement lineage
can also carry per-attempt refusal facts. In a compact refinement export,
look for `refinement-native-resource-refusals.json`. A missing measurement is
distinct from a measured zero.

`refinement-visual-context.json` identifies the selected geometry and held
source imagery when the full Legacy context is too large. If a matching source
can be registered, `private/refinement-source-overview.png` shows a bounded
overview. Use the registration in the JSON to locate the geometry on the image.
`refinement-candidate-quality.json` links stored findings and measurements to
candidate geometry in the review history.
`refinement-export-omissions.json` records payloads omitted from a compact export.

The debug bundle covers the latest slide attempt. Depending on the available evidence, it can contain the following files and measurements.

- exact redacted settings used for that slide, including intensity source
- selected activity, visible color, sampled color schemes, and direct intensity source when enabled
- immutable original selected geometry, proposed preview geometry, and, after Apply, the actual resulting segment as separate OSM files
- raw candidate ridge geometries and final fixed-anchor preview geometries as separate OSM files, including review-required and blocked candidates
- optional checksummed `geometry-quality.csv` (schema 1), separating raw, stored final-preview, and actual applied path measurements. It reports ground length, defined turns, and zero-length segments using a certified local metric frame. Missing slide-time projection information or a mismatch between the selected and stored preview produces an explicit unavailable result with blank measurements. Older bundles remain readable; Legacy's historical zero-valued corridor fields are not evidence of measured straightness or safety.
- `candidate-metrics.csv`, with detector, visible color, intensity source, source tier, applicability, typed disposition and reason codes, raw score, measurable-quality score, detector prior, calibrated score, longitudinal coverage and gap details, support ratio, mean intensity, mean gradient strength, objective-derived and physical longitudinal stability, SNR, ambiguity, corridor existence/localization confidence, normalized optimizer cost, containment, tube residuals, source-pixel high-frequency residuals/deltas/acceleration, turns, forward-progress violations, unsupported excursions, endpoint quality, edge-pinning, and safety warnings for each candidate
- `profile-peaks.csv`, with every detected cross-section peak, including offset, intensity, prominence, noise floor, support width, gradient strength/balance, native-vs-filtered maximum agreement, raw/B3/B5 center positions, scale agreement, center uncertainty, filter parameters, and synthetic-center flag
- `palette-samples.csv`, with every profile's slide-time raster anchor/normal, strongest evidence, strongest gradient evidence, and peak counts for quick detector calibration and geometric reconstruction
- `profile-intensity.csv`, with every in-raster and off-raster cross-section offset plus native, B3, B5, and profile-normalized scalar intensity
- `corridor-bands.csv`, with nested shoulder/core boundaries, robust centers, valley ratios, confidence, uncertainty, and parent/child identity
- `corridor-tracks.csv`, with longitudinal associations, bridged gaps, support, parent/child grouping, and lane/carriageway ambiguity evidence
- `corridor-tube.csv`, with the robust physical-distance center/tangent, core and shoulder bounds, uncertainty, confidence, scale conflicts, and raw/B3/B5 center evidence
- `association-decisions.csv`, with the selected strand transitions, predicted and observed offsets, source-pixel residuals, and gap decisions including profile count and physical distance
- `endpoint-approaches.csv`, with fixed or movable boundary constraints, selected branch anchors, Hermite guide targets, and explicit unsupported reasons
- `junction-safety.csv` and `junction-context.osm`, with the exact final-preview junction crossing evidence and only the adjacent connected segments that were evaluated
- `optimizer-costs.csv`, with the selected offset and data, continuity, acceleration, tube, endpoint, containment, and total costs plus exact-state/evaluation counts for every profile/track
- `geometry-cleanup-local-shape.csv`, with coordinate-free direct provenance, scale conflict, motion/turn support, wrinkle intervention, bend protection, and ambiguity for every retained candidate profile
- `detector-performance.csv`, with per-detector sampling, extraction, scale association, tracking/grouping, exact optimization, diagnostic serialization, projection, total/unaccounted time, and operation counts
- `parallel-context.json`, with redacted nearby OSM ids, assignment-relevant tags, distances, directions, overlap, and candidate reservation costs
- selected candidate, raw candidate scores, calibrated ranking scores, SNR/evidence details, sampled offsets, roughness metrics, screen-space ridge points, and projected East/North ridge points
- optional human candidate ratings and negative feature tags entered in the preview dialog, stored in both `candidate-ratings.json` and `status.json`
- `detector-attempts.json`, with every requested source/mapping pair, terminal status, reason, and produced candidate ids
- `tile-acquisition.json`, with the numeric cache generation, required/optional request purpose, safe tile identity, cache/network status, HTTP status, content type, attempt count, elapsed time, circuit state, cache-hit counts, and suppressed-retry counts. It contains no Cookie header, signed URL, response body, or credential-derived fingerprint.
- `scale-space.csv`, with L0/L1/L2 transforms, extracted bands, persistence, compatible coarse centers, conflicts, and parallel-parent merges
- visible-rendered-layer sampling details: source tile zoom captured while JOSM rendered the slide viewport, whether a virtual viewport/chunked capture was used, requested and actual capture bounds, viewport size and bounds, projection units per view pixel, measured ground metres per view/raster pixel, optional native tile resolution and raster footprint, tracker normalization policy, configured and effective cross-section width/step, physical profile count/path length and min/median/p95/max profile spacing, capture size, chunk count, and estimated visible tile range
- managed all-color aggregate visualization, when source mosaics are available, as `aggregate-intensity/all-colors-combined-z*.png` plus `aggregate-intensity/metadata.json`
- per-detector profile evidence: cross-section anchors, normals, detected peak offsets/intensities, peak support widths, gradient strength/balance, synthetic center flags, combined detector component weights, and per-detector support statistics
- verbose/debug log lines captured for that slide
- rendered heatmap layer capture used by visible-layer sampling

Format-14 adds typed candidate disposition, reason codes, review confirmation and revalidation status, and immutable reviewed/applied preview identities. Format-13 adds search-boundary completeness/side/measured-center fields and cleanup eligible/changed/frozen interval counts. Wider-search retry lineage is retained in the redacted per-slide verbose log. Format-12 adds coordinate-free local-shape evidence and records the highest-ranked applicable base, initial preview candidate, and current selection separately. Format-11 added `tile-acquisition.json`; format 10 keeps robust ripple trend/residual evidence plus a separate cleanup-only absolute short-wave turn cost. Older formats remain readable and missing newer fields are unavailable rather than false zeros. Format-6 introduced runtime/build identity, unit-explicit sampling scale, bridge ownership, checksummed detailed CSV artifacts, and per-detector performance. Format-5 visible-rendered metre fields remain untrusted, and format 4 also has mutable post-Apply original-geometry risks. The export intentionally avoids Strava cookies, signed headers, response bodies, and full signed URLs.

Legacy now stores each candidate's final reconstructed preview before assessment. New self-crossings, nonadjacent touches, and overlapping segments block Apply. An existing contact is preserved automatically only when both affected segments uniquely match the original directed segments exactly. If changed or simplified segments prevent that proof, the preview reports that inheritance is unproven. Sharp bends alone are not blocked. Apply rechecks the unchanged source and the exact displayed preview; this safety check does not improve the tracker’s fit to the heatmap.

### Managed Tile Troubleshooting

1. Save settings while the map is centered on a location that should have the selected activity/color tile, then read the selected-source check result. A visible JOSM fallback tile does not prove that the direct z15 check succeeded.
2. For authentication failure, paste fresh access values and save. Credential changes advance the numeric tile generation automatically.
3. For a suspected stale or bad cached response, use `Bypass managed tile cache...`, accept settings, and let the selected-source check run again.
4. For rate limiting, wait until the reported retry time. Repainting or toggling the aggregate layer does not bypass the pause.
5. `No tile at probe coordinate` is location-specific; center the map on another known heatmap location and save settings again.
6. The managed Strava layer paints confirmed spatial HTTP 404 tiles transparently. A `No tiles at this zoom level` notice caused by another layer, zoom condition, or unclassified failure remains separate from plugin-direct selected-source and five-color diagnostics.

### Local bundle analysis

For local numerical analysis of nested bundles and repeated slides:

```bash
python3 scripts/analyze-debug-bundles.py problems.zip --raw-csv build/debug-candidates.csv
python3 scripts/analyze-slide-undulations.py problems.zip --csv build/undulations.csv --json build/undulations.json
python3 scripts/validate-sampling-scale.py --pretty
```

For refinement lineage archives, the analyzers report unavailable current metrics
instead of treating nested Legacy root diagnostics as the refinement result.

For a bounded privacy scan and deterministic manifest of many local archives,
run `scripts/calibrate-lateral-stability.py` with an explicit `--archive-root`,
include patterns, an ignored `build/` output directory, and
`--manifest-only --strict`. The shared reader takes one immutable snapshot of each
non-symlink outer file, validates nested depth, paths, entry types, CRCs, bounded
stored/deflated/BZIP2/LZMA content, compression ratios, encryption, and duplicate
contents without extraction. It scans the validated text inventory and ZIP comments
for credential-like material without echoing values. Quarantined archives are
excluded from the training/validation/holdout split lock.

## Offline Format-15 Replay (development)

The v0.22 corpus tool recognizes legacy diagnostic bundles and the exact frozen
Format-15 production signature. Inventory errors remain typed failures in strict
replay, including when other cases succeed. Generate the manifest with
`scripts/v022-corpus.py inventory`, then run the `v022Replay` Gradle task with
`--strict --offline`, an explicit engine list, output path, and empty ablation
configuration. Current production replay covers frozen scalar inference and final
geometry. A bundle may record one versioned scalar or final-geometry output fingerprint
for a requested engine. The CLI reports reproduction fidelity separately from positive
quality, so a faithfully reproduced no-route or resource-limited result still fails
quality. Bundles without the level-specific artifact remain readable and report fidelity
unavailable. Raster preprocessing, full edit plans, and deterministic expected
cancellation remain unfinished.

Development Legacy→B Hybrid bundles additionally freeze the actual Legacy raster and
occurrence/simplification policy. They retain actual Legacy seeds, B references,
section choices, fallback reasons and measured quality in `legacy-b-provenance.bin`,
with native B work separately recorded in `legacy-b-native-work.json`. Live export
and offline expected-output recording use the same production implementation.
Strict replay recomputes this intermediate record; matching archive checksums alone
cannot substitute different intermediate outputs. These captures contain private
geometry and imagery and must stay out of public CI inputs.

Format-15 interval bundles from the ordinary modern preview also carry one bounded
private frozen source frame, the original partition authority, and each interval's
production request. The strict interval runner recomputes the partition and every
interval through the production engines before comparing the composed preview and
plan identity. Its interval-production capability is separate from `FULL_EDIT_PLAN`,
which remains unavailable. Older interval artifact-only bundles remain readable but
cannot pass strict interval replay. Use `More tools -> Export Last Alignment
Diagnostics` immediately after each reference attempt; keep human case annotations
separate from Apply or Cancel, which are not quality labels.

New explicit-disconnection bundles retain the original source, chosen occurrences,
replacement identities, proposed ports, contact evidence and exact confirmation
identity in versioned frozen artifacts and `disconnection-review.json`. Production
replay recomputes the plan and compares this evidence. New contact-only previews
also export checksummed `contact-review.json`. Older archives keep their original
wire/fingerprint identities; missing newer fields provide no disconnection authority
or implied contact/confirmation evidence. These checks do not claim general
`FULL_EDIT_PLAN` replay or replaying the JOSM Apply transaction.

### Capturing the fourteen alignment reference cases

Choose the engine in settings and collect the fourteen reference cases through the
ordinary action, which records the actual source policy,
route choices, and final composed geometry. Managed tiles are preferred when access
is configured; otherwise the ordinary action captures the selected visible imagery.

## Palette Calibration Workflow

For color-scheme tuning, use `More tools -> Diagnostics -> Export Heatmap Calibration Tiles` after selecting the relevant way or way segment. The plugin downloads and exports original tile images for the same selected segment across the base Strava color schemes: `hot`, `blue`, `bluered`, `purple`, and `gray`. The bundle contains mosaics, source tiles, and tile metadata, but not cookies or signed URLs.

Analyze a calibration bundle or an existing last-slide debug bundle offline:

```bash
python3 scripts/heatmap-palette-lab.py /path/to/heatmap-calibration.zip --output-dir build/palette-lab --copy-images
```

The script also accepts image directories and extracted JOSM cache tiles. It writes `images.csv`, `palette-clusters.csv`, and `scheme-summary.csv`; add `--write-pixels` when you need per-color samples for deeper fitting. Add `--analyze-filters` to write `filter-summary.csv`, which compares the planned B3 and B5 profile filters against raw cross-section centers for each exported image. This is intended to let palette parameters and convolution filters be tuned numerically from real rendered tiles instead of by visual guessing.

## Developer tools

To test a local build, follow the [manual installation steps](README.md#install-or-update)
using the JAR from [your build](#plugin-jar). Keep test profiles separate
from profiles containing saved access values.

The following scripts support local development.

- `scripts/install-private-plugin.sh`
- `scripts/package-debug-bundle.sh` for older manual log/tile collection workflows
- `scripts/analyze-debug-bundles.py` to aggregate exported debug bundles by visible color, detector, subjective rating, SNR, and roughness
- `scripts/heatmap-palette-lab.py` to extract rendered heatmap palette clusters and current color-to-intensity scores from debug bundles, calibration bundles, or image/cache tile dumps

## Extract Tiles From JOSM Cache

If you cannot provide screenshots directly, you can extract cached TMS tiles from a local JOSM cache directory.

1. Close JOSM first, or copy the cache directory to a temporary folder so the cache files are not being written while you read them.
2. List the available TMS layer prefixes:

```bash
sh gradlew extractJosmTmsCache --args="--cache-dir /path/to/JOSM/cache/tiles --list-prefixes"
```

3. Pick the prefix that matches the heatmap layer title and extract a sample set:

```bash
sh gradlew extractJosmTmsCache --args="--cache-dir /path/to/JOSM/cache/tiles --prefix 'Your Heatmap Layer Title' --out-dir build/extracted-tiles --limit 200"
```

4. Keep cache databases private. Review extracted tiles locally before sharing anything.

The extractor reads JOSM's current `TMS_BLOCK_v2.key` and `TMS_BLOCK_v2.data` cache format directly.
