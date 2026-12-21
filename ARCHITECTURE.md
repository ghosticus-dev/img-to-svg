# Architecture

Img-to-SVG is split so that everything except platform integration can be shared between the Android app and a planned Windows desktop app. The desktop app is not implemented yet; this document describes the boundary it will build on.

## Modules

| Module | Type | Depends on | Owns |
|---|---|---|---|
| `core` | Kotlin/JVM library (JDK 17) | Kotlin stdlib, kotlinx.serialization JSON | Conversion engine, project model and format, editing, export, shared workflow rules |
| `app` | Android application | `core`, AndroidX, Compose | Android adapters, Compose UI, lifecycle |
| `desktop` (planned) | Compose Desktop application | `core` | Desktop adapters and UI |

`core` uses only JDK APIs that exist on both Android and desktop JVMs (`java.nio.file`, `java.util.zip`, `java.security`). `TestPlatformBoundary` fails the build if a core source imports Android, AndroidX, AWT, ImageIO, Swing, JavaFX or Skia.

## What `core` provides

| Package | Responsibility |
|---|---|
| `core` | Raster and settings, palette segmentation, grid tracing, shared-boundary curve fitting, base silhouette, `Snapshot`, SVG and DXF writers, `EncodedImage` integrity checks, `PathGeometry`. |
| `core.project` | `Project`, `EditState`, `LayerEdit` and `EditHistory`, `ProjectCodec` (versioned JSON), `ProjectStore` (atomic folder store), `ProjectExport` and `ExportPlan`. |
| `core.workflow` | Logic a front end would otherwise duplicate: `ConversionOptions` and `BackgroundChoice` (the settings people choose, mapped to engine `Settings`), `ConversionProgress` and `ConversionMessages`, `ImageImport` (limits, format sniffing, integrity, readable errors), and `ProjectSession` (open project, undo/redo, save tracking). |

Everything in `core` is synchronous and has no threading model of its own. Front ends call it from background threads or coroutines, and can cancel a conversion by throwing from its `ProgressListener`.

## Platform adapters

Each platform supplies a small set of adapters; nothing else needs to change.

| Concern | Interface or entry point in `core` | Android implementation | Desktop implementation (planned) |
|---|---|---|---|
| Decoding PNG/JPEG/WebP | `RasterDecoder` (`decode`, `bounds`) | `AndroidRasterDecoder` (BitmapFactory, sRGB) | A JVM codec. ImageIO has no WebP support, so a WebP decoder is needed. |
| Reading the chosen file | `ImageImport.checkDeclared` and `decode(bytes, displayName, decoder)` | `ImageImporter`: Storage Access Framework picker and `ContentResolver` | File dialog or drag and drop, then `Files.readAllBytes` |
| Project storage location | `ProjectStore(root: Path)` | `filesDir/projects` | Per-user application data folder, e.g. `%LOCALAPPDATA%\Img-to-SVG\projects` |
| Rendering paths | `PathGeometry.emit(rings, PathSink)` | `Geometry` → `android.graphics.Path`, `PathCache` | `PathSink` → Compose `Path` or Skia path |
| Thumbnails | `ProjectStore.writeThumbnail(id, pngBytes)` | `Thumbnails` (Android `Canvas`, PNG) | Skia or Compose image encoding |
| Writing exports | `ExportPlan.of(project, selectedLayer)` → `ExportFile` text | `ExportWriter`: `CreateDocument` and `OpenDocumentTree` | Save dialog or folder chooser, then a new file per `ExportFile` |
| Lifecycle and saving | `ProjectSession.saveTicket()` and `saved()`, `ProjectStore.save` | `AppViewModel`: debounced save on an application scope, flush on `onStop`, `SavedStateHandle` | Debounced save on edit, flush on window close |
| Preferences | none | `SharedPreferences` (last opened project) | Platform preferences. The library listing is already sorted by modification time. |

## Project format

A project is one folder named by its UUID inside the store root:

```
<uuid>/
  source.png | source.jpg | source.webp   original bytes, verified by SHA-256
  original.json                           immutable first conversion (settings, masks, geometry)
  project.json                            current editable state and export preferences
  project.json.bak                        last good state, used if project.json is damaged
  thumbnail.png                           regenerable preview
```

The format is identical on every platform:

- UTF-8 JSON with an explicit `format` name and `schemaVersion`. A reader rejects newer versions instead of guessing.
- File references are fixed, relative names (`source.png` etc.). No absolute paths, URIs or platform objects are stored.
  - The original file's name is kept only for display, with any directory part removed when it is saved or loaded.
- Coordinates are source pixels; colors are `#rrggbb`; masks are deflated bitsets in Base64; timestamps are UTC epoch milliseconds.
- Loading validates every field, reference and size limit. Java object serialization is never used.
- Saves are atomic (temporary file, flush, move), so a folder copied between an Android device and a desktop opens as long as it is complete. `TestWorkflow` checks this by moving a project between store roots.

## Path to a desktop module

1. Add `include(":desktop")` with the Compose Multiplatform plugin, depending on `:core`.
2. Implement the adapters above: a `RasterDecoder` with WebP support, file dialogs, a `PathSink` for Compose `Path`, thumbnail encoding, and a store root under the user's application data.
3. Rebuild the screens in Compose Desktop. The Android screens use Android-only pieces (activity result launchers, `BackHandler`, `android.graphics` rendering), so they are not shared as-is. Their state and decisions already live in `core.workflow`. A later step could move the composables into a shared Compose Multiplatform UI module.
4. Run the same `core` test suite on the desktop JVM. It already runs there: the JVM tests are executed on Windows as part of `scripts/build.ps1`.
