# Phase 01 · Conversion engine

The initial Android concept needed a way to turn flat raster fills into separately editable outlines. The Kotlin/JVM engine applied alpha and border-connected background removal, segmented the remaining pixels into a palette, and traced closed grid contours with explicit hole nesting. SVG used even-odd compound paths and DXF represented closed color boundaries.

The final build passed 18 JVM tests, assembled the debug APK and reported zero lint errors with two warnings. Six runs across three illustrations had zero per-layer pixel-center mismatches. Default runs produced 21, 136 and 271 rings. Detail produced 146, 477 and 1,555 rings for the same inputs, with only small improvements in whole-canvas mean absolute RGB error. Pixel-center agreement measured fidelity to the segmented masks.

The review compared SVG coordinates and DXF vertices directly. External rendering, CAD import and device behavior remained open. Stair steps and small fragments led to the fitted tracing work.

[Implementation checkpoint](https://github.com/ghosticus-dev/img-to-svg/commit/985f3d3) · [Development timeline](README.md)
