# Development setup

Img-to-SVG is a Kotlin/Jetpack Compose Android project with a standalone JVM core. The instructions below support a reproducible Windows x64 development environment. A network connection is needed during initial setup and dependency downloads; the planned application itself operates offline.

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

These versions are intentionally conservative and pinned rather than automatically tracking the newest versions. AGP 8.11 supports API 36, Gradle 8.13 and Java 17; Kotlin 2.2.21's published compatibility range includes AGP 8.11.1 and Gradle 8.13. API 26 is an initial minimum supported Android version, subject to device testing. No NDK is needed for this skeleton. OpenCV/native or other vectorization dependencies will be evaluated during the engine phase, not installed preemptively.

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

Android Studio is optional; install a compatible release from the official Android Studio download page to use its IDE/SDK Manager or Device Manager. A physical Android phone with USB debugging or an emulator (API 26+) can test the launcher once the build succeeds. The initial dependency fetch requires internet, but the eventual application itself is designed to run offline.

## Build verification

The initial scaffold has passed debug APK assembly, three Kotlin core tests, and Android Lint with zero errors. Advisory warnings are expected at this development stage. Emulator and physical-device execution have not yet been verified.

Project-specific SDK files, the JDK, caches and build artifacts are excluded from Git. The build script refreshes the ignored SDK path relative to the checkout if it is relocated. The Gradle wrapper is tracked so contributors can build with the pinned version.

## Architecture

- `app`: Android UI and device integration, with future file I/O and project persistence. The app declares no INTERNET permission.
- `core`: standalone JVM domain model; planned geometry, vectorization, and export logic without Android or Compose dependencies.
- `scripts`: local developer bootstrap and build verification.

The next implementation milestone is the conversion pipeline, followed by project persistence and interactive review/editing. The current `RasterSize` model tests provide a verified starting point, not an implemented tracing engine.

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

