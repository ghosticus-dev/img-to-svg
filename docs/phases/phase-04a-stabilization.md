# Phase IV-A stabilization · 0.4.1

Compared a clean checkout at `02c8075` with `001e447` on Windows x64, JDK 17, 512 MiB benchmark heap. See [run instructions](../TESTING.md) and the [Phase IV measurements](phase-04-quality-and-editing.md).

## Review of the eight Phase IV commits

| Commits | Findings |
| --- | --- |
| `96bec86` | The diagonal bridge rejected antialiased steps with a third neighbor. Compression could split a small solid accent among bins and the edge tolerance could then discard its color. Both fixes stay in the fitted presets. |
| `ff37fa6`, `301dafd` | Independent overlapping shapes are legal. Layer moves and merges reindex contours. A color map keyed only by contour position would drift after deletion or Boolean edits. |
| `4bb9f94`, `eb87a37`, `29a35c3` | Region conversion and rounding need no change. Desktop and Android both use a single path and fill for a layer, including previews. Merge controls currently choose one color. |
| `8942fd7`, `02c8075` | The independent export audit remains useful for overlaps. The macOS bundle version differs from the product version, so About and self-check now share the release version and the archive identifies the CPU. |

## Conversion results

![Balanced source, Phase IV and IV-A comparisons for the thin strokes and quality-35 JPEG](iva/comparison.png)

[Generated corpus CSV](iva/metrics.csv). The 19 generated cases include a speck sheet without a clean target. Totals include that sheet, while averages use only cases with a target.

| Preset | Shapes | Unwanted fragments | Details kept | Nodes | Mean IoU | Median ms |
| --- | --- | --- | --- | --- | --- | --- |
| Clean | 202 → 197 | 1 → 1 | 97.22% → 97.44% | 2,861 → 2,856 | .99251 → .99244 | 15.67 → 14.61 |
| Balanced | 210 → 204 | 3 → 1 | 98.08% → 98.29% | 3,319 → 3,328 | .99251 → .99244 | 15.32 → 12.89 |
| Detailed | 254 → 245 | 2 → 2 | 98.29% → 98.29% | 5,036 → 4,998 | .99255 → .99248 | 14.85 → 12.85 |

Only five SVG/DXF pairs changed. All three fitted versions of Thin lines now have five continuous red strokes. The added pixels slightly thicken the diagonal, reducing case IoU from .95181 to .95055 and increasing Clean RGB error from 2.299 to 2.363. The thin blue arc still breaks. In JPEG 35, Clean and Balanced regain some green in both eyes, at a cost of 66 and 50 extra nodes respectively. The accent is incomplete and edge blending remains visible. Detailed already retained green. Resampled fragments and the navy sliver on dark artwork remain.

Timing and heap measurements varied. Balanced on the compressed bull took 46.26 ms versus 39.35 ms, and the panda peak heap estimate rose from 51.8 to 70.8 MiB. Other cases got faster. Even unchanged Reference median time moved from 7.31 to 7.53 ms. These runs do not establish a consistent speedup or slowdown.

## Real artwork

Compared original rasters with independent resvg renders of both Balanced exports. Cleanup estimates are visual judgments at preview scale, without timed manual editing. All five local inputs produced identical SVG and DXF bytes before and after in every preset. Private and third-party comparisons stay local.

| Input | Balanced shapes | Likely cleanup |
| --- | ---: | --- |
| Flat dog illustration | 12 | Low. Check tiny eye glints and toe lines. |
| Shaded bull PNG | 37 | Light for display. Restore faint brows and muzzle detail for close inspection. |
| Compressed bull JPEG | 34 | Moderate. Compare subtle shading and facial lines with the PNG before cutting. |
| Red panda on violet | 75 | Light for display. Auto removes violet and preserves the paw pads. Inspect tail highlights and enclosed areas. Detailed has 15 regions of at most four pixels. |
| Translucent Android SDK wordmark, 139 × 47 | 73 | Extensive. Letters disintegrate on light and dark backgrounds, with 37 regions of at most four pixels. Start from a larger opaque source if possible. |

## Appearance decision pending approval

This release retains one fill per layer. Moving to a populated layer adopts its fill. An empty destination takes a common source color when one exists. Merging applies the chosen layer fill. Undo restores the original layers and redo reapplies the operation. No document format change.

A compatible implementation needs coordinated changes across the editor, both renderers, persistence and export.

1. Give each exterior an optional RGB override, inherited by its holes. Keep the layer default for absent overrides. Carry it through contour rebuilds, reversal, simplification, rounding, duplication and reparenting. For a Boolean result with conflicting fills, require an explicit result color.
2. Capture effective colors before a move or merge and store only differences from the destination default. Preserve order within the merged set. Moving past intervening layers can still change occlusion. Make deliberate whole-layer recoloring clear overrides. Keep appearance inside the immutable edit state so one undo or redo restores both geometry and color.
3. Read existing projects unchanged. Validate RGB range and reject overrides on holes. Use a newer schema only when needed, because older readers ignore unknown fields and could silently discard mixed fills on save. Test old-file loading, save/reopen, undo/redo and reset.
4. Keep the existing single-fill rendering and byte output for unmodified layers. For mixed fills draw exteriors with their holes in paint order in both apps, thumbnails and SVG paths within the original group. Check touching seams and overlapping holes. In DXF retain layer IDs and apply entity true color (420) to each contour. A deduplicated shared cut has no unique owner and should retain the cut layer color. Check actual CAD import before promising color fidelity.

## Verification

- Windows passed 138 core and 25 desktop tests, none skipped. The extracted ZIP passed 11 self-checks using its own runtime. Android debug assembly and lint passed with two dependency warnings and one hint. No Android device was attached.
- The 96 Phase IV and 80 adaptive conversions and 56 path-tool cases reported zero geometry errors. All 44 Reference SVG/DXF pairs were byte-identical. The independent resvg, ezdxf and Shapely checks passed 72 edited documents. Maximum edge disagreement was 0.089%.
- Preview, quality and stacked harnesses completed on the three original illustrations. The separate `validate-quality.py` mask test **failed** on Detailed for the bull (0.7537%) and panda (0.6328%) against a 0.6% ceiling. The dog passed. Rebuilding `02c8075` separately reproduced all 198 PNG, SVG and DXF files for the two failing inputs byte for byte. The deviations predate IV-A. No tolerances were changed.
- No interactive macOS, external CAD, cutter or Android runtime tests were performed. The packages are ad-hoc signed and unnotarized on macOS.

## macOS packages

[GitHub Actions run 50964932673](https://github.com/ghosticus-dev/img-to-svg/actions/runs/50964932673) built the code at `001e447`. The subsequent report commit changes documentation only. Both macOS 15 runners ran the test suites, verified the ad-hoc signature, extracted the ZIP and ran the packaged self-check. Intel also passed the deployment target check and the simulated 4 GiB memory check (805 MB maximum heap). These checks do not establish interactive behavior on Monterey.

Local verification covered ZIP integrity, checksums, README, notices, Java modules, version, launcher, JVM and Skiko Mach-O headers. The configured library directory contains the correct native graphics library. The runtime JAR also retains the alternate CPU resource. About, self-check and VERSION.txt identify 0.4.1. Finder shows the jpackage bundle version 1.4.1 because its major version must be positive.

| Package | Checks | SHA-256 |
| --- | ---: | --- |
| Intel x64 | 12 | `d6b1af4d2787a9c043372d850ee6edccf86f9a3c16073353babf4f4d14c248e5` |
| Apple Silicon ARM64 | 11 | `b132309f6fe271d9276c66ccbe51b22f90333de816939e6abab1a930bae2dfb2` |

## Hands-on checklist

- Choose the archive for your processor, confirm About shows 0.4.1, open a copy of an older project and check zoom, pan and Command shortcuts.
- Convert a fine diagonal, a compressed illustration and a colored background. Inspect at high zoom, compare Auto with Keep all and check small gaps and highlights.
- Lasso shapes across layers, move and merge them, undo and redo, then save and reopen. Expect one fill per layer.
- Simplify and round a copy. Inspect holes and overlaps in SVG, then check DXF units, closed outlines and duplicate cuts in your CAD viewer before fabrication.
