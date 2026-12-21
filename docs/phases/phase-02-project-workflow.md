# Phase 02 · Project workflow

The Android workflow grew from a conversion harness into a library with conversion settings, review, layer controls and export. Stacked conversion filled enclosed gaps to create an exterior-only backing. Projects kept original image bytes, the conversion snapshot and current edits separately. Versioned JSON, atomic saves and backup recovery allowed projects to reopen after interrupted writes.

The phase reported 66 JVM tests and five Android instrumentation tests on an Android 15 x86_64 emulator. All 225 Phase I-A SVG and DXF quality files matched the baseline byte for byte. Over 36 warmed combinations of three illustrations, four presets and three modes, emulator conversion took 76–288 ms with sampled heap at or below 29.6 MB. A separate 2048 × 2048 Detailed/Stacked run took 3,374 ms with 99.1 MB sampled heap. These are emulator observations.

Runtime review led to image-integrity and rename-dialog focus fixes. The subsequent [workflow extraction](https://github.com/ghosticus-dev/img-to-svg/commit/bfae87e) moved input rules, path emission, session state and export planning into the shared core before desktop integration. Physical Android devices remained untested.

[Implementation checkpoint](https://github.com/ghosticus-dev/img-to-svg/commit/22aba9c) · [Development timeline](README.md)
