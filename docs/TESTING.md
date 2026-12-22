# Testing and regression checks

See [setup](SETUP.md) for the build environment and [historical phase reports](phases/README.md) for recorded results.

| Check | Command or entry point | Scope |
| --- | --- | --- |
| JVM unit tests | `:core:test` | Segmentation, tracing, geometry, project recovery, workflow and platform boundary |
| Desktop tests | `:desktop:test` | Synthetic decoding, persistence, exchange and Compose UI. UI checks need a graphical session. |
| Android build | `:app:assembleDebug :app:lintDebug` | Debug assembly and static analysis |
| Android instrumentation | `:app:connectedDebugAndroidTest` | Decoding, storage and canvas gestures on a connected emulator or device. The optional reference benchmark requires local images. |
| Desktop packaging | `:desktop:portableZip` | Host-specific portable bundle. Windows has `scripts/check-portable.ps1`. macOS packaging checks the extracted app. |

## Phase IV corpus

| Task | Writes to `fixtures/outputs/iv/` |
| --- | --- |
| `:core:phaseIVBenchmark -PrunName=candidate` | Renders, SVG, DXF and `metrics.csv` for 19 generated images and four presets |
| `:core:phaseIVTools` | Simplify, smooth and round on the same images, with `tools.csv` |
| `:core:phaseIVExports` | Edited documents for `scripts/validate-phase-iv.py` |

`validate-phase-iv.py` uses the Python environment from [setup](SETUP.md#compare-fitted-presets). It renders each SVG with resvg, compares it with a separate drawing of the document and checks DXF contours and areas with ezdxf and shapely. It exits with an error if any document fails.

For a baseline, build the core classes of the older commit and run the current benchmark against them, so both use the same inputs. Reference SVG and DXF files must match byte for byte. See the [Phase IV report](phases/phase-04-quality-and-editing.md) for the metrics.

For local artwork, append `"-Partwork=path/to/mark.png;path/to/compressed.jpg"` to `:core:phaseIVBenchmark`. Use distinct filenames and the same files for both runs. Local rows have no clean target, so inspect the SVG alongside the input and compare shape counts, small regions and geometry errors. Keep source images and derived renders in ignored directories. Compare every `*-REFERENCE.svg` and `*-REFERENCE.dxf` byte for byte.

Run `:desktop:test -PuiShots=<folder>` to save screenshots from the interface tests.

## Geometry and export verification

Run `:core:adaptiveBenchmark -PrunName=candidate` to write generated inputs, vector renders, SVG, DXF and per-case measurements under `fixtures/outputs/iiic/candidate/`. Use a separate run name for the baseline. For the pre-III-C commit, copy the benchmark task from `core/build.gradle.kts` and its `AdaptiveBenchmark.kt` test source into a separate checkout. Use the same JDK, run the task alone and compare input PNG bytes before interpreting differences. See the [Phase III-C report](phases/phase-03c-adaptive-quality.md) for metric definitions.

Use synthetic cases for small features, holes, shared boundaries and invalid edits. The `:core:preview`, `:core:quality` and `:core:stacked` harnesses accept a local PNG via `-Pinput=path/to/example.png`. See [fixture instructions](../fixtures/README.md) for output locations. The optional `scripts/validate-quality.py` uses resvg and ezdxf to render SVG and parse DXF independently, then compares contours and shared cut sets.

Regenerate baseline and candidate outputs from identical inputs and settings in separate directories. Compare SVG, DXF and PNG files byte for byte and assess timing and heap CSVs separately. Record the commits, fixture set and any unintended differences. A match shows that the captured files were unchanged for those cases. Visual review, independent parsers, runtime tests and fabrication checks answer different questions.
