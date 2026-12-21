# Phase III-C — Adaptive conversion quality

The comparison uses the shared Kotlin engine at `585f348` and the Phase III-C working tree. The baseline ran before engine edits. All 20 decoded inputs matched byte for byte as PNG files. Each run traced four presets in Separated mode with default settings on Windows x64, Microsoft JDK 17 and a 512 MiB heap. The [benchmark source](../../core/src/test/kotlin/dev/ghosticus/vectorlayers/core/AdaptiveBenchmark.kt) and [run instructions](../TESTING.md#geometry-and-export-verification) reproduce the matrix.

## Visual comparison

![Raster, baseline and Phase III-C renders of JPEG, resampled, transparent and opaque artwork](iiic/comparison.png)

The first three rows magnify the native 64 px render four times with nearest-neighbor sampling. The last shows the 256 px render at native size. The white page behind transparent pixels lets the shapes be compared at the same contrast.

## Measurements

[Baseline CSV](iiic/baseline.csv) · [Phase III-C CSV](iiic/candidate.csv)

Each preset covers 64, 128, 256, 512 and 1024 px. The artwork includes overlapping fills, a triangular point, a rounded tag, a circular inset, a disconnected accent, a rule and hand-drawn “Hi”. Variants use transparent or white backgrounds, a JDK JPEG round trip and bicubic downsampling to two thirds followed by enlargement. These are controlled variations on one design. Results for a photo or another illustration may differ.

Counts and file bytes are sums across 20 images. A component is an exterior ring per ink. Fragments are components with grid area at most four pixels, including genuine details. Each closed segment contributes one anchor, each cubic two additional controls. The topology check counts cases with ten components and one hole, the clean artwork's expected counts. Matching counts alone cannot prove feature identity.

Foreground IoU compares vector alpha ≥128 with blue <220 in the clean white-backed target, a threshold specific to these inks. RGB MAE averages absolute sRGB channel errors on white, from 0 to 255. Both metrics use the antialiased Java2D vector render at input size, averaged equally per case. Adjacent fills drawn separately can produce antialiasing seams. Conversion time is the median of single engine timings excluding rendering and export. Heap is the maximum sum of JVM heap pool peaks reset after requesting GC before each conversion. This includes resident test data and can combine peaks from different instants. Timing includes JIT effects and host load.

| Preset | Components | Fragments | Anchors / segments | Cubics | Topology matches | Mean IoU | RGB MAE |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Clean | 234 → 200 | 18 → 12 | 3,416 → 2,410 | 1,366 → 1,233 | 14 → 20 | .98352 → .98948 | 2.015 → 1.129 |
| Balanced | 235 → 201 | 21 → 12 | 5,004 → 2,795 | 1,907 → 1,434 | 14 → 19 | .98453 → .98968 | 1.734 → 1.097 |
| Detailed | 413 → 204 | 155 → 12 | 12,153 → 3,886 | 2,587 → 1,640 | 12 → 19 | .98412 → .99073 | 1.671 → .992 |
| Reference, both runs | 412 | 143 | 34,972 | 0 | 12 | .98527 | 1.770 |

| Preset | SVG bytes | DXF bytes | Median ms | Maximum heap MiB |
| --- | ---: | ---: | ---: | ---: |
| Clean | 85,642 → 69,970 | 356,340 → 374,194 | 13.81 → 14.46 | 46.60 → 52.55 |
| Balanced | 125,657 → 81,836 | 384,220 → 380,032 | 10.40 → 10.86 | 45.57 → 53.56 |
| Detailed | 236,981 → 104,561 | 497,330 → 391,478 | 11.43 → 8.79 | 45.58 → 53.57 |
| Reference | 273,877 → 273,877 | 673,620 → 673,620 | 8.13 → 7.57 | 44.04 → 44.03 |

## Where results changed

- The 64 px Balanced JPEG went from 20 components to 11 and from 279 anchors to 92. The corresponding resample went from 19 components to 10 and from 217 anchors to 83. The separate accent and rule are visible again. The resampled lettering is heavier than the original. The JPEG inset retains an extra shade. At 64 px JPEG, Detailed produced 14 components and Clean produced 10.
- All 60 fitted cases used fewer anchors. RGB error rose in 5 Clean, 10 Balanced and 10 Detailed cases. The largest increase was Detailed on 64 px transparent art, from 1.38 to 2.11. The largest foreground IoU drop was Balanced on the same input, from .98281 to .97624. High-contrast small curves and a partially covered triangle tip remain sensitive to placement.
- DXF grew in 15 Clean, 10 Balanced and 4 Detailed cases. Clean grew 5.0% overall. A smaller Bézier representation can still require more flattened DXF vertices. Balanced took longer in 16 cases. Peak heap increased in all fitted presets. Even Reference timing varied between runs, so the table supports only descriptive performance comparisons.
- The initial thin-stroke rule promoted repeated colors along resampling fringes. Balanced at 1024 px resampled rose from 12 to 47 components in that experiment. Requiring matching flanks brought the final count to 10. A first threshold for faint strokes lost the dot over the “i” at 64 px. Testing local peaks and adjacent coverage recovered it. A broader peak rule also created spurs at line ends, prompting the stronger-neighbor check.

## Regression checks

All 160 conversions returned zero per-layer geometry errors. Independent resvg rendering opened all 160 SVGs at the expected dimensions. ezdxf audited all 160 DXFs without errors and confirmed closed polylines with at least three vertices and matching ring counts. All 20 Reference SVGs, DXFs and preview PNGs matched their baseline bytes.

The Windows run passed 97 core tests, 17 desktop tests and 13 portable self-checks. Debug APK assembly and lint completed with zero lint errors, seven warnings and one hint. Five instrumented tests passed on a read-only Android 15 emulator. The optional benchmark ran all 36 combinations of three private fixtures, four presets and three layer modes. Warm conversion times ranged from 89.1 to 367.7 ms with sampled peaks up to 40.2 MB Java and 17.1 MB native. Two early ADB streaming attempts truncated the fixture copies. Staging via ADB push and checking byte counts resolved those decode failures. macOS packaging and runtime checks require a Mac and remain unverified for this phase.

## Implementation and sources

- The shared core samples low-amplitude color differences, JPEG metadata and eight-pixel block seams. Images up to 256 px on their longest side use a separate palette support threshold. Flat samples, isolated accents and thin strokes with matching flanks supply palette evidence. Local color projection helps distinguish an edge mixture from an unrelated ink. Cleanup ranks neighbors by contact length and color distance, checks source residuals, and stops at convergence or the preset pass limit. Minimum Feature Size extends eligibility for uncertain components. A disconnected component surrounded entirely by background is protected during absorption.
- Each canonical chain samples both sides of a grid edge. Alpha surplus or projection onto the two adjacent colors estimates displacement. Refined turns corroborate grid corners. Long stable runs stay straight. Centered Kåsa fits test radial residuals and turn direction before emitting editable cubic arcs. Collinear merging checks intermediate points against the combined chord. Junctions, reversed shared uses, original grid nodes, local rollback, area checks and DXF validation remain in the conversion path. Reference bypasses the adaptive passes. Project schema, editor and export representations stay compatible.
- Goku’s Streamlit wrapper delegates conversion to a bundled CLI and exposes palette, detail and comparison controls. Its wrapper documents v0.4.2. The algorithm reference for this phase was Daniel Mevit’s MIT-licensed **Vecto v0.4.3**. Its edge-aware sampling, repeated absorption, coverage recovery, corner validation, primitive ordering and benchmark design informed this independent Kotlin implementation. The existing Img-to-SVG shared graph and Bézier fitter supply the underlying geometry. No upstream source or executable was bundled. [Goku wrapper](https://github.com/goku-open/goku-image-to-svg-tool/blob/main/utils.py) · [Vecto algorithm index at v0.4.3](https://github.com/damt-xyz/vecto/blob/v0.4.3/docs/ai/ALGORITHM_INDEX.md) · [Vecto license](https://github.com/damt-xyz/vecto/blob/v0.4.3/LICENSE)
