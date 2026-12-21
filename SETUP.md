# Development setup

Img-to-SVG is a Kotlin project for Android, Windows and macOS with a standalone JVM core. The instructions below support a reproducible Windows x64 development environment. A network connection is needed during initial setup and dependency downloads; the conversion engine operates offline.

## Pinned development stack

| Component | Version |
|---|---|
| JDK | Microsoft OpenJDK 17.0.21.1-1 (Windows x64) |
| Gradle | 8.13 |
| Android Gradle Plugin | 8.11.1 |
| Kotlin JVM, Android & Compose compiler plugins | 2.2.21 |
| Compose BOM | 2025.10.01 |
| Activity Compose | 1.11.0 |
| Lifecycle ViewModel/Runtime Compose | 2.9.4 |
| kotlinx.coroutines (Android) | 1.8.1 |
| kotlinx.serialization JSON (core) | 1.9.0 |
| AndroidX Test runner / ext-junit | 1.7.0 / 1.3.0 |
| compileSdk / targetSdk | 36 / 36 |
| minSdk | 26 |
| SDK build tools | 35.0.0 |
| Android CLI tools | Windows release archive 15859902 |

These versions are intentionally conservative and pinned rather than automatically tracking the newest versions. AGP 8.11 supports API 36, Gradle 8.13 and Java 17; Kotlin 2.2.21's published compatibility range includes AGP 8.11.1 and Gradle 8.13. API 26 is an initial minimum supported Android version, subject to device testing. The engine uses the standard JVM APIs plus kotlinx.serialization for the project format. No NDK or third-party vectorization dependency is required. Lint reports newer versions of several libraries; upgrades are deliberate and separate from feature work.

## Bootstrap on a network-enabled Windows x64 computer

1. Clone the repository and open PowerShell in its root directory.
2. Run `.\scripts\bootstrap.ps1` (see command block below; if policy prevents running scripts, review them and use an already permitted shell). The script uses only project-local `.tools/` directories, downloads archives from official vendor URLs, checks Gradle and Android CLI archives against published SHA-256 values, retrieves Microsoft's version-specific JDK checksum from its official endpoint, and verifies that archive before extraction.
3. Review and accept the Android SDK license prompts only if you agree to them. No license acceptance is automated.
4. The bootstrap installs Platform Tools, Android API 36 and Build Tools 35.0.0, verifies the Gradle 8.13 wrapper JAR against Gradle's published hash, and writes ignored `local.properties`.
5. Run the build script, which sets local environment variables for the process, then executes core and desktop tests, portable packaging, Android lint and debug APK assembly.

```powershell
git clone https://github.com/ghosticus-dev/img-to-svg.git
Set-Location img-to-svg
.\scripts\bootstrap.ps1
.\scripts\build.ps1
```

After a successful build, expected APK: `app/build/outputs/apk/debug/app-debug.apk`. Core test report: `core/build/reports/tests/test/index.html`.

After bootstrap, the equivalent direct Gradle tasks (with JDK 17 and SDK configured) are:

```powershell
.\gradlew.bat :core:test :desktop:test :desktop:portableZip :app:assembleDebug :app:lintDebug
```

Android Studio is optional; install a compatible release from the official Android Studio download page to use its IDE/SDK Manager or Device Manager. The initial dependency fetch requires internet, but the app declares no INTERNET permission.

## Build verification

## macOS desktop

In [Actions → macOS portable builds](https://github.com/ghosticus-dev/img-to-svg/actions/workflows/macos.yml), select **Run workflow**, choose `main` and confirm. This manual workflow uses standard public-repository runners `macos-15` (ARM64) and `macos-15-intel` (x64), Temurin 17, Gradle caching and the checked-in wrapper. Each job runs the core and desktop tests with synthetic fixtures and packages the app. It checks the extracted launcher, JVM and native Skiko architecture, verifies the ad-hoc signature and runs the packaged self-check. Interactive testing remains separate.

Download the matching artifact from the run summary within seven days. Extract the outer archive. From that directory, verify the inner ZIP before opening it in Finder.

```sh
shasum -a 256 -c Img-to-SVG-macOS-*.zip.sha256
```

See [launch instructions](README.md#try-the-macos-build) for architecture selection and Gatekeeper. To build locally on a Mac with a native JDK 17 and Xcode command line tools, run `./gradlew :core:test :desktop:test :desktop:portableZip`. The ZIP and checksum appear in `build/dist`. To use a custom library, run `/Applications/Img-to-SVG.app/Contents/MacOS/Img-to-SVG --data-dir "$HOME/My Projects"`.

### Monterey verification

The Intel job checks the extracted app's plists and Mach-O deployment targets with `scripts/check-monterey.py`. The current x64 launcher and Java 17 runtime target macOS 11.0. Intel Skiko targets 10.13. The job fails if a native deployment target exceeds 12.7.6. The packaging script uses Python 3 on the build host only.

Intel launches use 18.75% of available RAM as the JVM maximum heap target (about 768 MiB on a 4 GiB Mac). The packaged check sets `-XX:MaxRAM=4g` for JVM sizing, runs preset and layer-mode combinations on a resized synthetic badge and records sampled heap and process memory. This does not limit the entire process to the heap budget or emulate Monterey, memory pressure or an Intel GPU.

## Windows desktop

Use the x64 JDK 17 and SDK environment above. Compose Multiplatform 1.9.3 uses Material 3 1.9.0 and Skiko 0.9.22.2. The first package build needs network access for dependencies and packaging tools.

```powershell
.\gradlew.bat :desktop:run
.\gradlew.bat :desktop:test :desktop:selfCheck :desktop:portableZip
.\scripts\check-portable.ps1
```

The ZIP lands in `build/dist/Img-to-SVG-Windows-x64.zip`. The verification script extracts it under `build/portable checks`, clears JAVA_HOME, restricts PATH to Windows directories and checks the executable's exit code and report. Pass `-Images @('C:\art\badge.png')` to benchmark additional artwork. Run the executable with `--data-dir "D:\My Projects"` to change the data location.

See `desktop/build/reports/tests/test/index.html` for results. The UI test needs a graphical session. Private reference and Android exchange checks require local inputs. Use `:desktop:test --rerun-tasks` after adding inputs.

- **Tests:** 3 size checks, 15 engine, 8 preset quality, 11 stacked-layer, 14 project/storage/edit/export, 7 image-file integrity, 7 shared-workflow and 1 platform-boundary.
- **Lint:** 0 errors. The remaining warnings are dependency-version advisories.
- **APK:** the app builds against API 36. The decoder uses BitmapFactory with an sRGB target and scaling disabled, and rejects truncated PNG, JPEG and WebP files before decoding.

## Run on an emulator or device

A phone with USB debugging (Android 8.0 / API 26 or later) or an emulator works. To create a project-local emulator with the bootstrapped SDK, set the same environment variables as `scripts/build.ps1`, plus `ANDROID_AVD_HOME` pointing to `.tools\android-user\avd`. Run `sdkmanager` only if you accept the licenses it shows.

```powershell
.\.tools\android-sdk\cmdline-tools\latest\bin\sdkmanager.bat "emulator" "system-images;android-35;default;x86_64"
.\.tools\android-sdk\cmdline-tools\latest\bin\avdmanager.bat create avd -n img2svg_api35 -k "system-images;android-35;default;x86_64"
.\.tools\android-sdk\emulator\emulator.exe -avd img2svg_api35 -no-snapshot-save
```

Install the app and run the instrumented tests:

```powershell
.\gradlew.bat :app:installDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

`connectedDebugAndroidTest` uninstalls the app when it finishes, which deletes its projects.

The optional `referenceBenchmark` test measures your own images. It reads them from the app's private `files/reference-inputs` folder. It skips itself when the folder is empty. To keep the app installed while you run it:

1. Install both APKs with `:app:installDebug :app:installDebugAndroidTest`.
2. Copy the images in through `adb shell run-as dev.ghosticus.vectorlayers`.
3. Run `adb shell am instrument -w dev.ghosticus.vectorlayers.test/androidx.test.runner.AndroidJUnitRunner`.

The results go to `files/benchmark.csv` and logcat tag `ImgToSvgTest`. The app logs each conversion's timing and memory under the tag `ImgToSvg`.

Generated SDK paths, caches, build outputs and private fixtures are ignored. After moving an existing checkout, stale incremental dex paths may require `.\gradlew.bat :app:clean :core:clean` with the project JDK and SDK configured. Then rerun the build script.

## Inspect one PNG on the JVM

From the root in a PowerShell session with the local toolchain configured, supply a trusted local PNG. The dot-sourced build script also sets the session environment.

```powershell
. .\scripts\build.ps1
.\gradlew.bat --offline :core:preview "-Pinput=fixtures/reference-inputs/example.png"
```

Replace the example filename with your own. The preview uses JDK ImageIO in the test source set. Use the Android adapter for WebP. The harness regenerates files under `fixtures/outputs/<stem>/default` and `detail`. Use distinct stems and fresh output folders to avoid stale masks. Each has a palette CSV, binary masks, flat and vector PNGs, cyan contour overlay, comparison metrics and both vector files. Keep private inputs and outputs out of Git.

## Preview stacked layers

`:core:stacked` converts one trusted PNG with every preset in Stacked mode. For each preset it writes these to `fixtures/outputs/ii/<stem>/<preset>/`:

- `board.png`: the original, the base alone, the assembled stack and an exploded view.
- The base and full-stack SVG/DXF files.
- An outline-only SVG.
- `summary.csv`.

The summary includes the base's component and hole counts, filled-gap pixels, and whether the color layers match Separated mode.

```powershell
. .\scripts\build.ps1
.\gradlew.bat --offline :core:stacked "-Pinput=fixtures/reference-inputs/example.png"
```

## Compare fitted presets

Use one trusted PNG per invocation. The quality task generates four presets, individual color files, combined SVG and DXF, measurements, flat reconstructions and overlays under `fixtures/outputs/ia/<stem>/`. Use distinct stems for distinct inputs. These are regenerable files. The original `:core:preview` task remains available for the Phase I comparison.

```powershell
. .\scripts\build.ps1
.\gradlew.bat --offline :core:quality "-Pinput=fixtures/reference-inputs/example.png"
```

Optional verification uses a separate Python 3.13 environment. These packages are development tools only. They do not ship in the APK or run during the JVM tests. Install once with network access in an isolated virtual environment, then run locally with assertions enabled.

```powershell
python -m venv .tools/quality-env
.\.tools\quality-env\Scripts\python.exe -m pip install ezdxf==1.4.5 shapely==2.2.0 Pillow==13.0.0 resvg-py==0.5.0 svgelements==1.9.6 numpy==2.5.5
.\.tools\quality-env\Scripts\python.exe scripts/validate-quality.py fixtures/reference-inputs/example.png
```

The script checks SVG paths, sampled ring validity, DXF layer colors, closure, independent exports, single-pass edge sets and geometry agreement. It creates rendered PNGs, side-by-side views and validation.csv. It applies review thresholds tuned for illustration-sized fixtures. Small or highly detailed images may exceed the relative error limits. A CAD application and actual cutter still need separate verification.

Fitted presets start from unsimplified boundaries. Clean, Balanced and Detailed use fitting thresholds of 1.12, 0.92 and 0.73 source pixels. DXF uses a separate `flatnessPx` setting from 0.001 to 1.0 with a default of 0.1. Physical scaling follows flattening. The adaptive cleanup evaluates local support and contrast even for very small islands. Use `Preset.REFERENCE` for the original pixel-center guarantee.

## Engine guide

See [ARCHITECTURE.md](ARCHITECTURE.md) for the split between the shared `core` module and platform adapters.

- `core` owns Raster, Settings, Segmenter, Tracer, the base silhouette, Snapshot, the SVG/DXF writers and the `project` package. The `project` package holds the project model, the edits with undo history, the JSON codec, the atomic file store and project export. `app` owns decoding, import, rendering, the Compose screens and the Storage Access Framework export. `Converter.convert` is synchronous; the app runs it on a background dispatcher. It reports progress through a `ProgressListener`, and throwing from that listener cancels the conversion.
- `Settings.layerMode` selects STACKED, SEPARATED or OUTLINE; it defaults to SEPARATED so existing callers are unchanged. In Stacked mode the base is the first layer (`LayerKind.BACKING`, id `backing`). Its color comes from `backingRgb` or, by default, from the most common color along the artwork's outer edge.
- Projects are stored in app-private storage as one folder per project:
  - `source.<ext>`: the original bytes, checked by SHA-256.
  - `original.json`: the immutable conversion, written once.
  - `project.json`: the current state, plus `project.json.bak`.
  - `thumbnail.png`.

  Both JSON files carry a format name and `schemaVersion`. Loading checks every field, ID, color, enum, geometry reference and size limit, and a newer schema version is rejected. Java serialization is never used.
- Inputs keep original dimensions. Limits are 4,194,304 pixels and 16,384 per side, plus 32 MiB encoded on Android. Very complex boundaries can exceed geometry limits. No automatic resampling.
- Alpha below 128 is transparent by default. AUTO requires a majority border bin and uses four-connected removal. MANUAL takes a 24-bit RGB and color tolerance. PRESERVE keeps opaque background colors. Alpha applies independently in all modes.
- Reference defaults use up to 24 colors, OKLab tolerance 5.6 on a 100-point scale, background tolerance 10, minimum component area 2 pixels and simplification 0.45 pixels. Set minimum area to 1 to disable cleanup. Set simplification to 0 for exact grid edges. Five-bit channel bins still combine close samples at zero color tolerance.
- The original preview’s detail variant uses 40 colors maximum, tolerances 5.3 and 7, area 1 and exact grid edges. It can retain substantial noise. Inspect masks before selecting layers.
- For Reference the JVM suite checks exact per-layer pixel-center coverage. A diagonal shortcut deviates at most 1/√5 pixel from its original stairs and leaves centers on their original side. Random two-color fixtures also check shared boundaries at quarter-pixel offsets.
- Coordinates start at the upper left. DXF uses height minus Y and unitless pixel units by default. A physical width in millimeters or inches (`ExportOptions.widthMm` or `widthIn`) sets a uniform scale and the matching SVG units and DXF `$INSUNITS`. See the [W3C SVG path specification](https://www.w3.org/TR/SVG2/paths.html) and [Autodesk LWPOLYLINE reference](https://help.autodesk.com/cloudhelp/2024/ENU/AutoCAD-DXF/files/GUID-748FC305-F3F2-4F74-825A-61F04D757A50.htm).

## Official references

- Android Gradle plugin 8.11 compatibility: https://developer.android.com/build/releases/agp-8-11-0-release-notes
- Kotlin Gradle compatibility: https://kotlinlang.org/docs/gradle-configure-project.html
- Compose compiler plugin setup: https://developer.android.com/develop/ui/compose/setup-compose-dependencies-and-compiler
- Compose BOM: https://developer.android.com/develop/ui/compose/bom
- Android Activity release notes: https://developer.android.com/jetpack/androidx/releases/activity
- Android CLI download & checksum: https://developer.android.com/studio/
- SDK Manager and licenses: https://developer.android.com/tools/sdkmanager
- Gradle distribution and wrapper checksums: https://gradle.org/release-checksums/
- Gradle wrapper: https://docs.gradle.org/current/userguide/gradle_wrapper.html
- Microsoft JDK download: https://learn.microsoft.com/en-us/java/openjdk/download
