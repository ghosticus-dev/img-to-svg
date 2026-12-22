# Img-to-SVG

Img-to-SVG turns flat-color PNG, JPEG and WebP artwork into editable SVG and DXF layers. It was built for people who need a separate vector shape for each color and a solid backing silhouette for layered artwork. Conversion runs offline and projects are saved locally. An editable project can also be shared as an `.imgsvg` package.

## Get the app

| Platform | Availability |
| --- | --- |
| Windows x64 | Download `Img-to-SVG-Windows-x64.zip` from the [desktop release](https://github.com/ghosticus-dev/img-to-svg/releases/tag/v0.3.0-desktop), extract the whole archive and run `Img-to-SVG.exe`. The owner verified the Windows runtime. |
| macOS | The same release lists ARM64 (Apple Silicon) and x64 (Intel) builds. Automated packaging and headless checks passed on both architectures. Physical Mac testing is in progress. See the [launch instructions](docs/USER_GUIDE.md#launch-on-macos). |
| Android | [Build a debug APK](docs/SETUP.md) from source. The workflow was exercised on an Android 15 emulator. API 26 is the configured minimum. |

## Convert an image

For small logos and compressed images, start with Balanced. Clean merges more uncertain color patches. Detailed favors smaller features. Reference keeps the original grid trace. See the [measurements and visual comparisons](docs/phases/phase-04-quality-and-editing.md).

1. Import an image and choose a preset and background option. On desktop, preview the background or select part of the image.
2. Convert with **Stacked** for color layers over a solid backing, **Separated** for individual colors, or **Outline only** for the backing by itself.
3. Compare the trace with the source. Adjust layers, shapes or Bézier nodes as needed, and simplify, smooth or round paths.
4. Export visible or selected layers as SVG or DXF. Save an editable package to continue on another device.

The tracer is designed for illustrations with clear fills. Photos and gradients can create unwanted patches, and tiny features can disappear. Review the result at the intended physical scale. CAD application imports and fabrication hardware remain unverified.

A shared Kotlin/JVM core handles tracing, geometry validation, editing, project files and export. Android supplies its own Compose UI and platform adapters. Windows and macOS share the Compose Desktop UI.

## Documentation

- [User guide](docs/USER_GUIDE.md)
- [Development setup](docs/SETUP.md), [architecture](docs/ARCHITECTURE.md) and [testing](docs/TESTING.md)
- [Changelog](CHANGELOG.md) and [contributing](CONTRIBUTING.md)
- [Development case study](docs/DEVELOPMENT_CASE_STUDY.md), [phase reports](docs/phases/README.md) and [GitHub Wiki](https://github.com/ghosticus-dev/img-to-svg/wiki)

Licensed under the [Apache License 2.0](LICENSE). Desktop distributions include third-party notices and bundled JDK legal files.

## Image copyright

Converting an image to SVG or DXF leaves the original image's copyright with its rights holder. Only convert, use, or share artwork if you own the rights, have permission, or are otherwise allowed by law.
