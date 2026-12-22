# Phase IV — Vectorization quality and editing workflow

The baseline is the engine at `dbadde0` (Phase III-C). The candidate is the Phase IV branch. Both ran on Windows x64 with Microsoft JDK 17 and a 512 MiB heap, from the same generated inputs. [Run instructions](../TESTING.md#phase-iv-corpus) reproduce the numbers.

## Conversion quality

![Source, baseline and Phase IV conversions of six generated images](iv/comparison.png)

The checkerboard marks transparency. All images use the Balanced preset and automatic background detection.

[Baseline CSV](iv/baseline.csv) · [Phase IV CSV](iv/candidate.csv)

Eighteen generated drawings cover white, black, colored, transparent, uneven and artwork-like backgrounds, JPEG at three qualities, noise, resampling, antialiasing, curves, corners, holes, thin lines and a detailed illustration. A separate sheet of isolated specks measures the size filter. Totals are sums over all 19 images.

| Preset | Shapes | Regions ≤ 4 px² | Unwanted fragments | Nodes | Details kept | Silhouette IoU | RGB error |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Clean | 227 → 202 | 48 → 11 | 40 → 1 | 3,179 → 2,861 | 90.4% → 97.2% | .876 → .993 | 1.94 → 1.05 |
| Balanced | 235 → 210 | 48 → 10 | 40 → 3 | 3,706 → 3,319 | 91.3% → 98.1% | .876 → .993 | 1.87 → .97 |
| Detailed | 291 → 254 | 50 → 10 | 50 → 2 | 5,654 → 5,036 | 91.3% → 98.3% | .876 → .993 | 1.82 → .94 |
| Reference | 500 | 246 | 244 | 31,118 | 93.5% | .875 | 2.08 |

*Unwanted fragments* are regions of at most 4 px² that match nothing in the clean drawing. *Details kept* is the share of the drawing's separate features found in the result. IoU and RGB error are averages per image. Reference has one row because its output did not change.

Fewer nodes was not a goal by itself. Curves on dark went from 23 to 76 nodes because the navy ribbon, which the baseline dropped as background, is now there.

| Preset | SVG bytes | DXF bytes | Median time | Largest heap |
| --- | ---: | ---: | ---: | ---: |
| Clean | 85,400 → 86,187 | 437,420 → 443,100 | 15.7 → 14.9 ms | 15.5 → 14.8 MiB |
| Balanced | 101,093 → 100,809 | 458,579 → 463,250 | 13.3 → 9.9 ms | 15.5 → 15.9 MiB |
| Detailed | 134,382 → 132,733 | 508,106 → 506,016 | 12.5 → 10.0 ms | 14.5 → 14.1 MiB |

Times are noisy: Reference, whose work did not change, also measured 9.1 → 5.2 ms. On the larger private illustrations the fitted presets were mostly slower and used more memory. The slowest went from about 50 to 95 ms, with the heap growing from 31 to 55 MiB.

### Where results got worse

- *Resampled* has two regions of at most 4 px² in Clean and Balanced where the baseline had none.
- *Corners* loses .0004 IoU in the fitted presets. *JPEG 35* has slightly higher RGB error in all three, and 8% more nodes in Detailed.
- *Curves on dark* has a small navy sliver beside the teal circle.
- On *Thin lines* the baseline lost the blue circle and the thinnest red line. Both are kept now, but the one-pixel diagonal is dashed and the circle has small gaps.
- Eye colors in *JPEG 35* are lost before and after.

## Changes to defaults

- **Minimum Feature Size** used to weigh uncertain patches. It is now a plain rule: a connected area of one color, counted in source pixels, must reach this size or it joins its surroundings. The default stays 2, so Clean, Balanced and Detailed drop isolated single pixels that they used to keep. Set 1 (*Off*) to keep them. This was requested as a defect fix.
- **Automatic background removal** now removes a color that dominates the border even when artwork touches the edge, and follows uneven shades. A full-bleed scene can lose its sky, as in the third comparison row. The desktop preview shows this before converting, and *Keep all* turns it off.
- **Reference** is unchanged, including its original size filter, which makes one pass and skips enclosed gaps. The new size rule applies to the other three presets. All 23 SVG and DXF pairs (19 generated images and 4 private ones) match the baseline byte for byte.

## Path tools

![Converted artwork, simplified, smoothed and rounded](iv/path-tools.png)

[CSV](iv/tools.csv). Balanced conversions, every color shape selected:

| Image | Nodes | Simplify 1 px | Smooth 100% | Round 3 px | Largest visible change |
| --- | ---: | ---: | ---: | ---: | ---: |
| JPEG 75 | 446 | 305 | 446 | 616 | 1.0% of pixels |
| Resampled | 540 | 342 | 540 | 732 | 1.2% |
| Illustration | 371 | 272 | 371 | 504 | 1.0% |
| Holes | 120 | 114 | 120 | 210 | .3% |
| Corners | 99 | 76 | 99 | 168 | .3% |

Every result passed geometry validation. Each run took under 12 ms. Rounding leaves a corner sharp where its sides are too short for an arc.

## Defects

| Reported problem | Cause | Resolution |
| --- | --- | --- |
| Isolated pixels, edge fringes, noise fragments | Fragments were judged one at a time, with a weighting that let many survive | Connected regions are measured before tracing. Fragments that together form a feature are joined instead of dropped |
| Minimum shape size had little effect | The value only weighted a merge decision and did not reach every layer or gap | One definition, applied to all layers and enclosed gaps before tracing in Clean, Balanced and Detailed. Tested with regions of known area at several thresholds |
| Background detection failed on other than flat borders | One exact border color was compared with a fixed tolerance | The border's own spread sets the range, uneven shades are followed inward, and similar artwork is protected. Enclosed areas of the same color stay |
| Move to Layer did nothing | Traced neighbors share edges. The validator treated shapes that touch within one layer as damaged and rejected the edit | Independent shapes of a layer may touch and overlap and fill as a union. A single shape is checked as strictly as before |
| Thin strokes broke up or changed color | Antialiased stroke pixels were split between neighboring colors | Narrow strokes keep one color and connect diagonally |
| Desktop previews kept growing in memory | Cached paths were never released | The cache is bounded on both platforms |

## Feature checklist

| Area | Windows and macOS | Android |
| --- | --- | --- |
| A.1–A.2 Cleaner tracing, minimum feature size | Yes | Yes |
| A.3 Background: automatic, picked color, tolerance, keep, remove | Yes | Yes |
| A.3 Background preview before conversion | Yes | No |
| B.1 Multi-selection on canvas and in lists, batch actions | Yes | One layer at a time |
| B.2 Move to layer | Yes | Yes |
| B.3 Add, name, fill, reorder and delete layers | Yes | Yes |
| B.4 Merge layers | Any selection | With the layer below |
| C.1 Rectangle and lasso, enclosed or touching | Yes | No |
| C.2–C.3 Simplify and smooth, with preview and node counts | Selection, layers or document | Selection or layer |
| C.4 Round corners as a tool | Picked or all corners | All corners |
| C.4 Round corners while converting | Yes | No |
| D.1 Collapsible side panel | Yes | Not applicable |
| D.2 Convert an area | Yes | No. Projects made this way open normally |

## Limits

- A color belongs to a layer. Shapes moved into a layer that has shapes take its color, and merged layers share one color.
- The area to convert is a rectangle. A freeform outline would cut colors along a line that is not in the artwork, so shapes would gain edges nobody drew. Converting a rectangle and deleting with the lasso avoids that.
- Overlapping shapes keep every outline in DXF, because joining them would change the document. A cutter follows both. Use *Union* first if that matters.
- Projects with overlapping shapes may be refused by 0.3.0 and earlier. Other new settings are optional fields that older versions ignore.
- Photos and gradients remain unsuitable.

## Verification

**Automated, on Windows.** 160 tests: 135 core and 25 desktop, none skipped or failed. They cover each new command with undo, redo, saving, reopening and export, and drive the desktop interface with simulated clicks and drags.

**Independent libraries.** 72 documents from nine operations, on four images in two layer modes, were rendered from SVG by resvg and compared with a separate drawing, and their DXF files were audited by ezdxf and shapely. All 72 passed. As a control, writing the overlapped files with the wrong fill rule makes the check fail.

**Packages.** The extracted Windows package passed its 11 self-checks with its own Java runtime and started normally. The Android debug build assembled and lint reported no errors.

**Not tested.**

- Nothing was run on a Mac. The macOS packages for this phase have not been built yet.
- The Android interface was compiled but not run on a device or emulator. Its new controls have no automated test.
- No CAD program or cutter has opened these files.

**Worth trying by hand.** Selecting and moving shapes on dense artwork, the feel of the lasso and of the area handles, strengths of Smooth and Round on real drawings, Command shortcuts and trackpad gestures on a Mac, and all new Android controls.
