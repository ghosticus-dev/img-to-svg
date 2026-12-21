# Img-to-SVG

An offline Android app that turns a flat-color illustration into layered vector artwork for fabrication: one editable SVG/DXF layer per color plus a solid base silhouette that sits underneath. Everything runs on the device. The app requests no network or storage permissions, and projects never leave app-private storage unless you export them.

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
  - Layer panel: show/hide, lock, rename, recolor, move up/down and delete, with undo/redo and "Reset to original". The base is labeled, pinned to the bottom and can be shown alone. "Convert again" makes a new project and leaves your edits intact.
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

The Android app adds the Compose UI and platform adapters (decoding, document access, storage location, rendering, lifecycle) on top of this module. A Windows desktop app is planned on the same engine and project format. [ARCHITECTURE.md](ARCHITECTURE.md) describes the module boundary and adapters.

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

- 66 JVM tests covering the engine, presets, stacked layers, project format, storage recovery, edits, exports, image-file integrity, the shared workflow and the platform boundary.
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

Planned, not implemented: a Windows desktop app, node and handle editing, path merge/split, freehand tools, multi-image projects. Cloud sync, accounts and ads are not planned. The project is under private development; a distribution license will be chosen before any public release.
