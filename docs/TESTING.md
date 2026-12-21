# Testing and regression checks

See [setup](SETUP.md) for the build environment and [historical phase reports](phases/README.md) for recorded results.

| Check | Command or entry point | Scope |
| --- | --- | --- |
| JVM unit tests | `:core:test` | Segmentation, tracing, geometry, project recovery, workflow and platform boundary |
| Desktop tests | `:desktop:test` | Synthetic decoding, persistence, exchange and Compose UI. UI checks need a graphical session. |
| Android build | `:app:assembleDebug :app:lintDebug` | Debug assembly and static analysis |
| Android instrumentation | `:app:connectedDebugAndroidTest` | Decoding, storage and canvas gestures on a connected emulator or device. The optional reference benchmark requires local images. |
| Desktop packaging | `:desktop:portableZip` | Host-specific portable bundle. Windows has `scripts/check-portable.ps1`. macOS packaging checks the extracted app. |

## Geometry and export verification

Use synthetic cases for small features, holes, shared boundaries and invalid edits. The `:core:preview`, `:core:quality` and `:core:stacked` harnesses accept a local PNG via `-Pinput=path/to/example.png`. See [fixture instructions](../fixtures/README.md) for output locations. The optional `scripts/validate-quality.py` uses resvg and ezdxf to render SVG and parse DXF independently, then compares contours and shared cut sets.

Regenerate baseline and candidate outputs from identical inputs and settings in separate directories. Compare SVG, DXF and PNG files byte for byte and assess timing and heap CSVs separately. Record the commits, fixture set and any unintended differences. A match shows that the captured files were unchanged for those cases. Visual review, independent parsers, runtime tests and fabrication checks answer different questions.
