# Development setup

Img-to-SVG is a Kotlin/Jetpack Compose Android project with a standalone JVM core. The instructions below support a reproducible Windows x64 development environment. A network connection is needed during initial setup and dependency downloads; the conversion engine operates offline.

## Pinned development stack

| Component | Version |
|---|---|
| JDK | Microsoft OpenJDK 17.0.21.1-1 (Windows x64) |
| Gradle | 8.13 |
| Android Gradle Plugin | 8.11.1 |
| Kotlin JVM, Android & Compose compiler plugins | 2.2.21 |
| Compose BOM | 2025.10.01 |
| Activity Compose | 1.11.0 |
| compileSdk / targetSdk | 36 / 36 |
| minSdk | 26 |
| SDK build tools | 35.0.0 |
| Android CLI tools | Windows release archive 15859902 |

These versions are intentionally conservative and pinned rather than automatically tracking the newest versions. AGP 8.11 supports API 36, Gradle 8.13 and Java 17; Kotlin 2.2.21's published compatibility range includes AGP 8.11.1 and Gradle 8.13. API 26 is an initial minimum supported Android version, subject to device testing. The engine uses the standard JVM and Android APIs. No NDK or new third-party vectorization dependency is required.

## Bootstrap on a network-enabled Windows x64 computer

1. Clone the repository and open PowerShell in its root directory.
2. Run `.\scripts\bootstrap.ps1` (see command block below; if policy prevents running scripts, review them and use an already permitted shell). The script uses only project-local `.tools/` directories, downloads archives from official vendor URLs, checks Gradle and Android CLI archives against published SHA-256 values, retrieves Microsoft's version-specific JDK checksum from its official endpoint, and verifies that archive before extraction.
3. Review and accept the Android SDK license prompts only if you agree to them. No license acceptance is automated.
4. The bootstrap installs Platform Tools, Android API 36 and Build Tools 35.0.0, verifies the Gradle 8.13 wrapper JAR against Gradle's published hash, and writes ignored `local.properties`.
5. Run the build script, which sets local environment variables for the process, then executes core tests, Android lint, and debug APK assembly.

```powershell
git clone https://github.com/ghosticus-dev/img-to-svg.git
Set-Location img-to-svg
.\scripts\bootstrap.ps1
.\scripts\build.ps1
```

After a successful build, expected APK: `app/build/outputs/apk/debug/app-debug.apk`. Core test report: `core/build/reports/tests/test/index.html`.

After bootstrap, the equivalent direct Gradle tasks (with JDK 17 and SDK configured) are:

```powershell
.\gradlew.bat :core:test :app:assembleDebug :app:lintDebug
```

Android Studio is optional; install a compatible release from the official Android Studio download page to use its IDE/SDK Manager or Device Manager. A physical Android phone with USB debugging or an emulator (API 26+) can test the launcher once the build succeeds. The initial dependency fetch requires internet, but the app declares no INTERNET permission.

## Build verification

The Phase I-A build passed 26 tests (3 size checks, 15 original engine tests and 8 quality tests), assembled the debug APK and reported 0 lint errors. The two remaining manifest warnings concern the missing launcher icon and backup rules. Version advisories depend on available metadata. No device or emulator run has been performed. The Android decoder compiles against API 36 and uses BitmapFactory with an sRGB target and scaling disabled.

Generated SDK paths, caches, build outputs and private fixtures are ignored. After moving an existing checkout, stale incremental dex paths may require `.\gradlew.bat :app:clean :core:clean` with the project JDK and SDK configured. Then rerun the build script.

## Inspect one PNG on the JVM

From the root in a PowerShell session with the local toolchain configured, supply a trusted local PNG. The dot-sourced build script also sets the session environment.

```powershell
. .\scripts\build.ps1
.\gradlew.bat --offline :core:preview "-Pinput=fixtures/reference-inputs/example.png"
```

Replace the example filename with your own. The preview uses JDK ImageIO in the test source set. Use the Android adapter for WebP. The harness regenerates files under `fixtures/outputs/<stem>/default` and `detail`. Use distinct stems and fresh output folders to avoid stale masks. Each has a palette CSV, binary masks, flat and vector PNGs, cyan contour overlay, comparison metrics and both vector files. Keep private inputs and outputs out of Git.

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

- `core` owns Raster, Settings, Segmenter, Tracer, Snapshot and VectorWriter. `app` owns AndroidRasterDecoder and the launcher. Conversion runs synchronously. Call it off the UI thread when integrating.
- Inputs keep original dimensions. Limits are 4,194,304 pixels and 16,384 per side, plus 32 MiB encoded on Android. Very complex boundaries can exceed geometry limits. No automatic resampling.
- Alpha below 128 is transparent by default. AUTO requires a majority border bin and uses four-connected removal. MANUAL takes a 24-bit RGB and color tolerance. PRESERVE keeps opaque background colors. Alpha applies independently in all modes.
- Reference defaults use up to 24 colors, OKLab tolerance 5.6 on a 100-point scale, background tolerance 10, minimum component area 2 pixels and simplification 0.45 pixels. Set minimum area to 1 to disable cleanup. Set simplification to 0 for exact grid edges. Five-bit channel bins still combine close samples at zero color tolerance.
- The original preview’s detail variant uses 40 colors maximum, tolerances 5.3 and 7, area 1 and exact grid edges. It can retain substantial noise. Inspect masks before selecting layers.
- For Reference the JVM suite checks exact per-layer pixel-center coverage. A diagonal shortcut deviates at most 1/√5 pixel from its original stairs and leaves centers on their original side. Random two-color fixtures also check shared boundaries at quarter-pixel offsets.
- Coordinates start at the upper left. DXF uses height minus Y and unitless pixel units by default. Physical width sets uniform scale and millimeter units. See the [W3C SVG path specification](https://www.w3.org/TR/SVG2/paths.html) and [Autodesk LWPOLYLINE reference](https://help.autodesk.com/cloudhelp/2024/ENU/AutoCAD-DXF/files/GUID-748FC305-F3F2-4F74-825A-61F04D757A50.htm).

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

