# Phase 03b · macOS compatibility

User requirements prompted an Apple Silicon and Intel build from the same desktop module. The app added macOS data paths, Command shortcuts and a native Quit path that waits for pending saves. Native JDK builds generated application bundles with ad-hoc signatures. Packaging verified both extracted and embedded Skiko binaries after early checks encountered the unused architecture inside the JAR.

The [recorded Actions run](https://github.com/ghosticus-dev/img-to-svg/actions/runs/50716886312) ran core and desktop tests on macOS 15 hosts, checked packaged binaries and signatures, and passed 10 ARM64 and 11 Intel self-checks. Downloaded ZIP checksums matched runner values. Windows regression checks passed 90 core tests, 17 desktop tests and 10 extracted-app self-checks without changes to the conversion or project formats.

The Intel runner verified native deployment targets for Monterey 12.7.6. With the JVM sized as if 4 GiB were available, a synthetic 1024 × 768 image passed 12 preset/mode combinations. Maximum heap was 768 MiB, highest sampled conversion heap was 47.2 MB and peak headless RSS was 168,497,152 bytes. The observations come from a macOS 15 runner. Physical Mac launch, interactive performance, Gatekeeper and real memory pressure remain under owner verification.

[Implementation checkpoint](https://github.com/ghosticus-dev/img-to-svg/commit/f79b9e1) · [Development timeline](README.md)
