# Reproducing the methods figures

All three examples are synthetic. Each starts with an OSM way and a locally generated set of 512 × 512 PNG tiles. The Java exporter reads the OSM into JOSM and seeds the plugin’s managed tile cache. It runs the released code with network requests disabled. For a direct comparison it takes the first candidate in each engine’s ordered preview. The switchback runs start two separate review sessions from the same Legacy choice. No changes are applied to the dataset.

## Reproduce

Use Java 17, Python with NumPy and Pillow 10.1 or later, the [RC20 plugin JAR](https://github.com/holubp/josm-wayheatmaptracer/releases/tag/v0.22.0-rc.20) and JOSM revision 19555. The plugin used here had SHA-256 `e43dd5d74802245c09f3c08d5df53ac1e2a559d598b1463015c92f8f29a3d557`. Set `PLUGIN_JAR` and `JOSM_JAR` to the two local jar paths. From the repository root, use a fresh output directory.

```sh
out=build/methods-paper
python3 docs/methods/scenes.py "$out"
javac --release 17 -cp "$PLUGIN_JAR:$JOSM_JAR" -d "$out" docs/methods/MethodsPaperExamples.java
for scene in bend strands switchback; do
    java -Xmx600m -Djava.awt.headless=true -cp "$out:$PLUGIN_JAR:$JOSM_JAR" \
        MethodsPaperExamples "$out/$scene" || exit 1
done
python3 docs/methods/figures.py "$out"
```

The renderer checks the A and B run reports before reading their preview coordinates. If a run returned zero choices, inspect its TXT report. Run `pytest -q docs/methods/test_figures.py` to check refusal handling and coordinate validation.

Each scene directory contains the generated tiles, input OSM, preview coordinates (CSV) and result descriptions (TXT). Coordinates are local EPSG:3857 east and north in metres relative to the synthetic origin at 0.01° N, 0.01° E. The figures sample the underlying inference tile by its pixel centres, at about 1.19 m per pixel. All runs use Precise Shape, managed Hot colour mapping, raw high resolution, inference zoom 16, validation zoom 15, a configured 7.01 m search half-width and 1.56 m sample step. The spacing of points in the final output is method-dependent. Both endpoints are fixed; junction movement, simplification, cleanup and alternative detectors are off. The generator gives all examples the same deterministic dark background.

| Example | How the raster is constructed | Released outputs shown |
| --- | --- | --- |
| Bright bend | One bright Gaussian cross-section about a cosine-squared centreline, with a maximum offset of 5 m. | Legacy, A and B return apex offsets of 5.44, 5.12 and 5.29 m respectively. |
| Two thin strands | Continuous ridges centred at −2.8 and +2.8 m, each with a 0.8 m cross-sectional standard deviation. Their relative brightness reverses. The starting way lies between them. | Legacy and B change sides. A’s first of three candidates follows the upper strand. Endpoints stay on the input way. |
| Wrinkled switchback | Two arms 20 m apart joined by a 10 m radius semicircle. A tapered 10 m wavelength ripple is added to the signal on the lower arm. | Legacy’s `hot/ridge-1`, then Medium and Strong independently. Both changed the line on the first trial. |

B’s receipts on the bend and strands say `terminal-path-count-scored-work-v2`. This names the execution policy for the earlier B objective. The source-based V2 objectives have separate identifiers ending in `/source-balanced-e2-v1` or `/source-fixed-port-coarsened-v1`. Neither was selected in these two fixed-end initial runs. All four modern previews shown had a final disposition of `REVIEW_REQUIRED`.

## Method sources at the illustrated revision

- Pixel response and peak tracking. [Colour-to-intensity mapping](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/RenderedHeatmapSampler.java) · [Legacy peak and interval scores](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/RidgeTracker.java).
- Band association, allowed positions and the path objective. [Corridor tracker](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/CorridorAwareTracker.java) · [Centreline solver](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/CorridorCenterlineOptimizer.java) · [Production A adapter](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/tracing/CorridorEngineAdapter.java).
- B search and route weights. [Engine selection and profile construction](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/tracing/probabilistic/ProbabilisticTraceEngine.java) · [Source-based V2 eligibility](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/tracing/probabilistic/SourceBalancedB.java) · [Path energy, measure and probability](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/tracing/probabilistic/ProbabilisticInference.java).
- Smoothen. [Capture-pixel kernel](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/refinement/CaptureScaleFairingPolicy.java) · [Normal displacement](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/refinement/LongScaleNormalFairing.java) · [Safety checks and backtracking](https://github.com/holubp/josm-wayheatmaptracer/blob/eefa07114e5ff888a83550262064ca7ea0cb8a7c/src/main/java/org/openstreetmap/josm/plugins/wayheatmaptracer/service/refinement/RefinementSmoothingAdapter.java).
