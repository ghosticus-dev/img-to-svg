# Img-to-SVG

Img-to-SVG runs offline on Android, Windows x64 and macOS (Apple Silicon and Intel). It turns a flat-color illustration into layered vector artwork for fabrication: one editable SVG/DXF layer per color plus a solid base silhouette that sits underneath. Everything runs on the device. The Android app requests no network or storage permissions, and projects never leave app-private storage unless you export them.

## Try the Windows build

Download `Img-to-SVG-Windows-x64.zip` from the [official v0.3.0 release](https://github.com/ghosticus-dev/img-to-svg/releases/tag/v0.3.0), or [build it locally](SETUP.md#windows-desktop). Extract the whole ZIP and open `Img-to-SVG/Img-to-SVG.exe`. Keep the app and runtime folders beside it. Java is included.

## Try the macOS build

1. Open **Apple menu → About This Mac**. For an Apple chip, choose `Img-to-SVG-macOS-ARM64.zip`. For an Intel processor, choose `Img-to-SVG-macOS-x64.zip`.
2. Sign in to GitHub, open a successful [macOS portable builds run](https://github.com/ghosticus-dev/img-to-svg/actions/workflows/macos.yml) and download the matching artifact. Extract the GitHub archive, then double-click the ZIP inside it. [Build instructions](SETUP.md#macos-desktop) cover expired artifacts and checksum verification.
3. Drag `Img-to-SVG.app` to Applications and open it. The app includes Java and needs no installer or developer tools.

The app is ad-hoc signed and has no Apple notarization. Gatekeeper may block the first launch. Only if you trust the source and have verified the download, follow [Apple’s guidance](https://support.apple.com/en-us/102445) for **System Settings → Privacy & Security → Open Anyway**. Stop if macOS reports damage or malware.

### Intel Macs with 4 GB of memory

For Monterey 12.7.6 use the x64 ZIP. The Intel build checks native deployment targets against Monterey on a newer macOS runner. Interactive use on Monterey and Intel HD Graphics 6000 remains unverified. Start with the Clean preset and an image around 1024 pixels on its longest side. Close unused applications before converting detailed images.

If the canvas appears blank or flickers, quit the app and try software rendering for one launch in Terminal.

```sh
SKIKO_RENDER_API=SOFTWARE_COMPAT /Applications/Img-to-SVG.app/Contents/MacOS/Img-to-SVG
```

## Desktop quick start

Use **Command** in place of **Ctrl** on macOS and **Command+Shift+Z** to redo. Drop a PNG, JPEG or WebP into the window and press **Ctrl+Enter**. Press **3** to compare the source and vector, **5** to inspect outlines and **1** to return to the assembled artwork. Scroll to zoom, drag to pan and double-click to fit. Press **F1** for shortcuts.

macOS stores data under `~/Library/Application Support/Img-to-SVG`. Windows stores data under `%LOCALAPPDATA%\Img-to-SVG`. Use the File menu to save an editable `.imgsvg` package or project folder. Import a package or a folder's `project.json` with **Ctrl+Shift+O**. Android uses the same project files internally and supports `.imgsvg` package import and export through the system file picker.

We're looking for testers who work with layered artwork. When reporting a tracing problem, include the preset, layer mode, export format and a small example you can share.

## What the app does today

**Library → Import → Settings → Convert → Review → Export**

- **Import** a PNG, JPEG or WebP through the system document picker. Transparent and solid backgrounds are both supported. The app shows a preview with pixel dimensions. Unsupported, oversized (over 4.2 MP or 16,384 px per side), unreadable and truncated files are rejected with a plain explanation. The original file bytes are stored unchanged in the project.
- **Conversion settings.**
  - Presets: Clean, Balanced (default), Detailed, Reference.
  - Layer modes: Stacked (default), Separated, Outline only.
  - Background: Automatic, Transparent, Manual (with an eyedropper on the preview) or Keep all.
  - Base color: automatic or custom.
  - Advanced sliders: background tolerance, color tolerance, maximum colors, minimum feature size, curve smoothing and transparency cutoff.
  - Conversion runs off the UI thread and shows progress by stage. It can be canceled, and failures are recoverable. A new conversion cannot start while one is running.
- **Stacked layers.** The base silhouette is the union of all foreground colors with enclosed gaps filled. It has no holes or interior detail and keeps disconnected parts. Its outline reuses the same fitted curves as the color layers above it. A color layer that duplicates the base color is hidden rather than deleted. Separated mode keeps the original per-color output, and Outline only produces just the silhouette.
- **Projects** are saved automatically after the first conversion. Each project keeps four things apart: the source image, an immutable original conversion, the current editable layer state and export preferences. Saves are atomic and keep a validated backup. Interrupted saves and damaged files are detected on load.
- **Library.** Continue the most recent project, open any project, rename it, duplicate it or delete it (with confirmation). Thumbnails reflect your edits.
- **Review.**
  - Canvas: pan, pinch and double-tap zoom, and fit to view.
  - Views: Vector, Original, Compare (with a divider slider), Layer (one layer alone) and Outlines. A checkerboard shows transparency. Curves are rendered as real cubic Béziers.
  - Layer panel: show/hide, lock, rename, recolor, move up/down and delete, with undo/redo and "Reset to original". The base is labeled, locked by default for new projects, pinned to the bottom, can be shown alone, and can be regenerated explicitly once unlocked. "Convert again" makes a new project and leaves your edits intact.
  - Interactive editing: dedicated **Inspect**, **Shape**, and **Node** modes on desktop and Android. Select shapes (on canvas or from the layer's shape list), move, resize, delete, move between layers, fill holes, clean up small fragments with a preview, and union/subtract shapes. In Node mode, select/move/insert/delete anchors, edit cubic Bézier handles, convert segments between curves and straight lines, toggle smooth/corner anchors, and optionally link shared boundaries in Separated mode. All edits are validated before commit and undo/redo operates in single steps.
- **Export.**
  - Formats: SVG or DXF.
  - Scope: all visible layers combined, one file per visible layer (into a folder you pick), the selected layer, or the base only.
  - Size: physical width or height in millimeters or inches, with the aspect ratio locked, plus an adjustable DXF curve tolerance.
  - Files are written through the system save dialog from the current edited state, and the project is never modified. Layered DXF keeps every layer's boundary, including shared edges. Single-pass DXF, which merges shared cuts, is offered only when the base layer is not included.

## Engine

The conversion engine lives in a plain Kotlin/JVM module (`core`) and has no Android dependencies:

- Palette segmentation and grid tracing.
- Shared-boundary curve fitting with safety rollback.
- Base-silhouette generation.
- SVG and DXF writers.
- The versioned JSON project format (kotlinx.serialization), with validation.
- Shared workflow rules: conversion options, import validation and messages, the editing session and export planning.

The Android app adds the Compose UI and platform adapters (decoding, document access, storage location, rendering, lifecycle) on top of this module. The desktop app uses the same engine and project format. [ARCHITECTURE.md](ARCHITECTURE.md) describes the module boundary and adapters.

```kotlin
import dev.ghosticus.vectorlayers.core.*
import dev.ghosticus.vectorlayers.core.model.RasterSize

fun example(): String {
    val pixels = IntArray(64) { i -> if (i % 8 in 2..5 && i / 8 in 2..5) 0 else 0xffff0000.toInt() }
    val raster = Raster(Metadata(RasterSize(8, 8)), pixels)
    val settings = Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED)
    val result = Converter().convert(raster, settings)
    return Svg.render(result.original, ExportOptions(widthMm = 20.0))
}
```

| Preset | Best for | Trade-off |
|---|---|---|
| Clean | Flat artwork and simpler cut contours | Can merge subtle shading |
| Balanced | General illustrations | Retains some small color patches |
| Detailed | Small features and closer edge tracking | More nodes and potential speckles |
| Reference | Exact pixel-grid reproduction | Stair-stepped edges, many nodes |

Bare `Settings()` keeps the legacy Separated behavior for existing callers. Each `Ring` keeps its source polygon and exposes fitted anchors and handles through `segments`, which is the basis for future node editing.

## Build and test

See [SETUP.md](SETUP.md) for the pinned Windows toolchain. `.\scripts\build.ps1` runs these:

- 90 core tests covering the engine, presets, stacked layers, geometry editing, Bézier subdivision, boolean operations, pre-commit and pre-export validation, backing protection, shared-boundary integrity, project format, storage recovery, edits, exports, image-file integrity, the shared workflow and the platform boundary.
- Desktop decoder, workflow and Compose UI tests, plus portable ZIP generation.
- Android lint.
- A debug APK build.

The instrumented suite (`:app:connectedDebugAndroidTest`) has five tests:

- Android decoding of PNG, JPEG and WebP, plus damaged and oversized input.
- Project storage.
- Pinch, pan, fit and resize behavior on the review canvas.
- An optional benchmark over private reference images.

The app has been exercised end to end on an Android 15 (API 35) x86_64 emulator. It has not yet been tested on physical phones, at the API 26 minimum, in CAD applications or on real cutters.

## Limits

Designed for illustrations with clear, flat fills. Gradients, photos and fine shading are out of scope: shading can merge, antialiased edges can leave specks, and some boundaries fall back to visible pixel steps. Automatic background removal can take out a dominant border color from full-bleed artwork; choose Keep all in that case. Always review toolpaths at physical scale before cutting.

## Roadmap

Future work includes node and handle editing, path merge/split, freehand tools, multi-image projects. Cloud sync, accounts and ads are not planned. Official builds are available on [GitHub Releases](https://github.com/ghosticus-dev/img-to-svg/releases).

## License

Img-to-SVG is licensed under the [Apache License 2.0](LICENSE). Bundled third-party components retain their respective licenses; see the distribution's third-party notices and runtime legal files.
