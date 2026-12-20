# Img-to-SVG

An offline Android application in development for converting raster illustrations into color-separated, editable SVG and DXF vector layers. The project is designed for users who need reusable vector artwork for design, craft, and fabrication workflows without sending their images to a cloud service.

## Project status

**Early development — foundational Android build verified.** This repository currently contains the Android/Jetpack Compose application scaffold, a platform-independent Kotlin geometry module, and a reproducible Windows development setup. Image conversion, vector editing, and SVG/DXF export are planned features, not working functionality yet.

## Intended workflow

1. Import a single raster illustration with a solid or transparent background.
2. Identify foreground colors, suppress insignificant compression/antialiasing noise, and separate color regions.
3. Trace each region into closed vector contours while preserving internal holes and meaningful detail.
4. Save the initial vector project, review layers and edit geometry or regenerate conversion settings as needed.
5. Export layered SVG or DXF files using selected layers and output dimensions.

## Engineering approach

- **Offline by design:** local image processing, without an account or cloud service.
- **Separation of concerns:** the conversion and export engine is developed as a pure Kotlin/JVM core independently of Android UI and file handling.
- **Editable output:** the vector data model will retain distinct geometry, colors, layer identity, and conversion settings rather than embedding source pixels in an SVG.
- **Geometry validation:** closed contours, holes, deterministic results, scale and coordinate transforms will be verified with automated regression tests.
- **Reproducible builds:** pinned Gradle and Android toolchain versions, checked downloads, a checked-in Gradle wrapper, and repeatable build/test/lint scripts.

## Repository structure

| Path | Responsibility |
|---|---|
| `app/` | Android application and Compose interface |
| `core/` | Platform-independent domain model and future vectorization/export engine |
| `scripts/` | Developer environment bootstrap and build verification |
| `fixtures/` | Regression-testing strategy |

## Development

Requires Java 17 and Android SDK API 36. Android 8.0 (API 26) is the initial minimum supported OS. See [SETUP.md](SETUP.md) for environment setup and build commands.

### Verified project baseline

- Android debug APK assembly
- 3 passing Kotlin core smoke tests
- Android Lint: 0 errors, 5 advisory warnings at the Phase 0 baseline

Device execution and vector conversion are not yet verified or implemented, respectively.

## Roadmap

- Raster segmentation, background detection, palette selection, and contour tracing
- SVG and DXF export with validation and regression fixtures
- Local project persistence and interactive layer/path review
- Android usability, performance, and release preparation

Multi-image sheet detection is intentionally deferred beyond the initial release.

## Distribution

This project is under private development, with a planned public source release. A distribution license will be selected before release.
