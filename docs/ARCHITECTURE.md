# Architecture

Android, Windows and macOS share the engine, workflow rules and project storage. Windows and macOS share one Compose Desktop UI. Android has its own UI and platform integration.

## Modules

| Module | Type | Depends on | Owns |
|---|---|---|---|
| `core` | Kotlin/JVM library (JDK 17) | Kotlin stdlib, kotlinx.serialization JSON | Conversion engine, project model and format, editing, export, shared workflow rules |
| `app` | Android application | `core`, AndroidX, Compose | Android adapters, Compose UI, lifecycle |
| `desktop` | Compose Desktop application | `core` | Desktop adapters and UI |

`core` uses only JDK APIs that exist on both Android and desktop JVMs (`java.nio.file`, `java.util.zip`, `java.security`). `TestPlatformBoundary` fails the build if a core source imports Android, AndroidX, AWT, ImageIO, Swing, JavaFX or Skia.

## What `core` provides

| Package | Responsibility |
|---|---|
| `core` | Raster and settings, palette segmentation, grid tracing, shared-boundary curve fitting, base silhouette, `Snapshot`, SVG and DXF writers, `EncodedImage` integrity checks, `PathGeometry`. |
| `core.project` | `Project`, `EditState`, `LayerEdit` and `EditHistory`, `ProjectCodec` (versioned JSON), `ProjectStore` (atomic folder store), `ProjectExport` and `ExportPlan`. |
| `core.edit` | Platform-independent interactive vector editing: `RingEditing` (shape grouping, hit testing, transforms, de Casteljau subdivision, anchor/handle editing, hierarchy rebuild), `BooleanOps` (planar union/subtract, backing regeneration, hole filling, fragment cleanup), `GeometryValidator` (integrity checks and backing-containment warnings), and `GeometryCommands`. |
| `core.workflow` | Logic a front end would otherwise duplicate: `ConversionOptions` and `BackgroundChoice` (the settings people choose, mapped to engine `Settings`), `ConversionProgress` and `ConversionMessages`, `ImageImport` (limits, format sniffing, integrity, readable errors), and `ProjectSession` (open project, undo/redo, save tracking). |

### Document commands and overlapping shapes

`DocumentCommands` holds edits that span layers: move, delete, scale, translate, add and merge layers, and selection by region. `PathTools` holds simplify, smooth and round. Both return a complete new `EditState` or a reason for refusing, so each is one undo step and both front ends behave alike.

A layer is a set of independent shapes, each an exterior with its holes. Shapes of one layer may touch or overlap. They fill as a union: `Layer.overlapping` selects the non-zero rule in SVG and on screen, and other layers keep the even-odd rule and their earlier markup. Self-crossing contours, misplaced holes and any overlap on the base are still errors. Color is a property of the layer.

`PathTools` splits contours into chains between junctions. Neighbors that share a chain, in either direction, get the same result. If a changed contour is invalid, the tool reduces its strength around that contour and tries again.

### Regions

`Settings.region` converts a rectangle as if the image were cropped and places the result back on the full canvas. `Settings.cornerRadius` rounds during conversion. Both are optional fields in schema version 1.

Everything in `core` is synchronous and has no threading model of its own. Front ends call it from background threads or coroutines, and can cancel a conversion by throwing from its `ProgressListener`.

## Platform adapters

Each platform supplies a small set of adapters; nothing else needs to change.

| Concern | Interface or entry point in `core` | Android implementation | Desktop implementation |
|---|---|---|---|
| Decoding PNG/JPEG/WebP | `RasterDecoder` (`decode`, `bounds`) | `AndroidRasterDecoder` (BitmapFactory, sRGB) | SkiaRasterDecoder via Skiko and SkCodec |
| Reading the chosen file | `ImageImport.checkDeclared` and `decode(bytes, displayName, decoder)` | `ImageImporter`: Storage Access Framework picker and `ContentResolver` | File dialog or drag and drop, then `Files.readAllBytes` |
| Project storage location | `ProjectStore(root: Path)` | `filesDir/projects` | Per-user application data folder, e.g. `%LOCALAPPDATA%\Img-to-SVG\projects` |
| Rendering paths | `PathGeometry.emit(rings, PathSink)` | `Geometry` → `android.graphics.Path`, `PathCache` | `PathSink` → Compose `Path` or Skia path |
| Thumbnails | `ProjectStore.writeThumbnail(id, pngBytes)` | `Thumbnails` (Android `Canvas`, PNG) | Skia or Compose image encoding |
| Writing exports | `ExportPlan.of(project, selectedLayer)` → `ExportFile` text | `ExportWriter`: `CreateDocument` and `OpenDocumentTree` | Save dialog or folder chooser, then a new file per `ExportFile` |
| Lifecycle and saving | `ProjectSession.saveTicket()` and `saved()`, `ProjectStore.save` | `AppViewModel`: debounced save on an application scope, flush on `onStop`, `SavedStateHandle` | Debounced save on edit, flush on window close |
| Preferences | none | `SharedPreferences` (last opened project) | DesktopEnvironment writes settings.properties in the data directory. |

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

## Desktop runtime and project exchange

`Main` handles startup, menus and window events. `AppState` coordinates background conversion, editing, debounced saves and exports. Closing the window waits asynchronously for pending changes. Compose Desktop draws the canvas and layer controls. The macOS Quit handler routes Command+Q through the same shutdown path. AWT supplies native file dialogs and file lists for drops. The desktop data directory defaults to `~/Library/Application Support/Img-to-SVG` on macOS and `%LOCALAPPDATA%\Img-to-SVG` on Windows. In descending priority, `--data-dir`, `imgtosvg.dataDir` and `IMG_TO_SVG_DATA_DIR` override the default.

Gradle resolves Compose and Skiko for the host JVM architecture. The desktop build renders ICO and ICNS icons from the same logo paths. Each host builds a jlink runtime and a jpackage application image. On macOS, `scripts/package-macos.sh` ad-hoc signs the staged runtime and bundle, archives them with `ditto` to preserve permissions and symlinks, then checks the extracted app and runs its headless self-check.

Skiko exposes the Skia codec stack already shipped for rendering, including WebP support. Skiko uses Apache 2.0 and Skia uses a BSD-style license. The ZIP includes third-party notices and JDK legal files. The measured Windows x64 distribution occupies about 114 MB extracted, including a 66 MB jlink runtime and 48 MB of app files.

`core.project.ProjectPackage` writes a project folder or wraps the same data in a reproducible ZIP with the `.imgsvg` extension. Its versioned manifest lists file sizes and SHA-256 digests. Imports restrict entry names, bound decompression and verify contents before passing them to `ProjectStore`. A conflicting project ID creates a copy. Checksums detect corruption but cannot authenticate the sender.

Desktop opens packages and project folders. Android uses folders in private storage and supports `.imgsvg` package import and export via the system document picker (`OpenDocument` / `CreateDocument`). Interoperability tests also transfer those files using a debug build and adb.
