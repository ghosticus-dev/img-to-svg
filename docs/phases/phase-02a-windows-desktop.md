# Phase 02a · Windows desktop

The application needed a standalone desktop workflow with a bundled runtime and editable project exchange. Compose Desktop reused the shared workflow and geometry. Skia supplied desktop decoding, while native dialogs, file drops and desktop shutdown remained platform concerns. Save-on-close verification found a shutdown issue that was corrected and checked on the packaged executable.

The report recorded 70 core and 17 desktop tests, 10/10 development self-checks and 13/13 packaged self-checks with three local PNGs. The extracted launcher ran with a restricted PATH and JAVA_HOME unset. After the shutdown fix, 36 combinations took 3–7 ms to decode and 38–151 ms to convert, with 12.7–53.4 MB sampled heap excluding native allocations.

The quality and stacked harnesses reproduced 393 SVG, DXF and PNG files byte for byte. The five API 35 emulator instrumentation tests passed. Separate probes moved a project folder from Android to Windows and back, checking that the recolor survived. The Android package picker arrived in the next phase. A second Windows machine, physical phone and fabrication hardware remained outside verification.

[Implementation checkpoint](https://github.com/ghosticus-dev/img-to-svg/commit/19c8ad5) · [Development timeline](README.md)
