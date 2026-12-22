# Changelog

## 0.4.1 — Phase IV-A release candidate

- Clean, Balanced and Detailed connect antialiased diagonal strokes where the intervening pixel shows ink coverage. The stroke may be slightly thicker.
- Solid color details in compressed images can survive even when JPEG variation spreads their samples across several palette bins. Weak accents and fine arcs can still break up.
- Desktop About and the packaged self-check display the release version. macOS archives include the version and architecture in `VERSION.txt`. Android debug builds identify as 0.4.1.
- Layer moves and merges still use one fill per layer. Save a copy before combining differently colored artwork. See [validation, limitations and hands-on checks](docs/phases/phase-04a-stabilization.md).

## 0.4.0 — Phase IV

- **Changed:** Minimum Feature Size is the area in source pixels of a connected single-color region and applies to every layer in Clean, Balanced and Detailed. At the default of 2 they drop isolated single pixels. Set 1 to keep them.
- **Changed:** Automatic background removal handles uneven, noisy and edge-touching backgrounds and protects similar artwork. Choose *Keep all* for full-bleed images.
- Thin strokes keep their color and stay connected more often. Fewer fragments in compressed and noisy images.
- Moving shapes between layers works for traced artwork. Shapes in one layer may touch and overlap.
- Select several shapes and layers, add layers and merge them.
- Simplify, smooth and round paths, with a preview and node counts.
- Desktop: rectangle and lasso selection, conversion of a selected area, background preview, rounded corners during conversion and a collapsible side panel.
- Reference output is unchanged. See the [Phase IV report](docs/phases/phase-04-quality-and-editing.md) for measurements and limits.

## Unreleased — Phase III-C

- Clean, Balanced and Detailed adapt palette selection and fragment cleanup to raster size, noise and compression. Minimum Feature Size gives uncertain patches below the requested area more weight during cleanup.
- Shared boundaries use source coverage, straight runs and circular fits. Circles and arcs remain editable Bézier segments in existing projects and exports.
- Added a [repeatable conversion benchmark and comparisons](docs/phases/phase-03c-adaptive-quality.md).

## v0.3.0-desktop

- Portable Windows x64 distribution with a bundled Java runtime.
- macOS Apple Silicon and Intel application bundles with native packaging and self-checks.
- Interactive shape and Bézier node editing on Android and desktop, with undo and redo.
- Geometry integrity checks before edited geometry is committed or exported.
- Editable project exchange through the shared `.imgsvg` format.

Earlier development checkpoints introduced color segmentation and vector export, then fitted curves, backing silhouettes and editable projects. See the [development timeline](docs/phases/README.md).
