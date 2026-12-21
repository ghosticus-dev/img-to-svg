# Changelog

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
