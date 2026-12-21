# Img-to-SVG: A Human-Directed Multi-Model Software Development Workflow

## From Android concept to standalone desktop app

The project began with a practical requirement. A flat illustration needed to become a set of editable color layers with a single solid backing. Producing each layer manually made it hard to maintain the same boundaries across pieces. The owner conceived an Android application to make that workflow accessible and chose to keep it free, open source and usable offline.

Standalone desktop builds extended that idea to users working with local files and vector tools at a computer. Windows came first. A real requirement for macOS led to Intel and Apple Silicon packages from the shared desktop code. Native dialogs, storage and shortcuts mattered because the workflow needed to feel familiar on each platform. The [user guide](USER_GUIDE.md) describes the resulting workflow.

## Human ownership and multi-model work

The owner defined the product, designed the application workflow and planned the implementation phases. The owner made architectural and scope decisions, set acceptance criteria, reviewed implementation reports and generated outputs, and directed corrective work when implementation or verification left gaps. Runtime feedback and release approval also stayed with the owner. Implementation and technical review involved AI assistance.

The project used OpenAI Codex, Google Antigravity and Anthropic Claude across implementation, investigation, review, verification and iteration. The available evidence supports their participation in the workflow. It gives limited grounds for attributing individual changes to specific tools or comparing their performance. Git checkpoints record code changes and phase reports record observations.

The workflow used a bounded phase objective, acceptance checks and a reviewed checkpoint. A subsequent review could start from the committed code, the previous evidence and a specific question. This made it possible to use different environments for different kinds of work, such as investigating a geometry invariant or checking a packaged launch. A reviewer could challenge assumptions by inspecting artifacts or exercising a different path. Independence depended on evidence and review design, especially where agents shared the same fixtures and assumptions.

The phase boundaries helped manage context by giving each pass a stable starting point. They also created work for the owner: requirements needed to be precise, reports could omit a failure mode, and a successor had to verify that inherited assumptions still held. A human approval gate made the acceptance decision explicit. Regression fixtures made some decisions repeatable across tools and sessions.

## Engineering evolution

Segmentation grouped opaque pixels into color masks and traced their borders. The first export tests checked that contours covered the same pixel centers and remained closed in the expected layer. Bézier refinement reduced editing complexity. Fitting shared edges once and reusing them in reverse kept adjacent layers aligned. The engine retained the grid geometry as a fallback when a fit failed validation.

The backing silhouette converted the foreground into an exterior outline with enclosed gaps filled. This supplied the uninterrupted base required by the layered workflow. Projects then separated the stored source, original conversion, editable state and export preferences, so later edits could be saved and reviewed independently of the initial trace.

Early separation of tracing from Android allowed the workflow rules and platform-neutral path geometry to move into the Kotlin core. Windows reused that core with desktop decoding, rendering and file dialogs. Shape and node editing added commands shared by both UIs. Geometry hardening added stronger checks around ring topology, backing integrity and linked boundaries. macOS shared the Compose Desktop UI and added native packaging, data paths, keyboard conventions and save-on-Quit integration. See [architecture](ARCHITECTURE.md) and the [phase reports](phases/README.md).

## What verification established

Unit tests covered masks, contours, hole nesting, shared edges, curve subdivision, boolean operations, validation and save recovery. Synthetic fixtures exercised specific geometry invariants and provided publishable inputs for automated builds. Three private illustrations exercised simple, intermediate and complex artwork. Phase I-A independently rendered 108 SVG files with resvg and parsed 117 DXF files with ezdxf. Those checks measured renderer and parser interoperability and inspected closure, layer metadata and sampled contour agreement.

Android instrumentation and interactive checks were performed on an API 35 x86_64 emulator. A separate Android–Windows project exchange verified that a layer recolor survived transfer in both directions. The Windows package was checked with an extracted path containing spaces and with JAVA_HOME unset and a restricted PATH as described in the [Windows phase](phases/phase-02a-windows-desktop.md). Owner runtime testing verified Windows. The macOS runners verified packaging, signatures, native architecture, headless conversion and project round trips. Physical Mac testing is in progress.

The Windows and geometry-hardening checkpoints reproduced **393 files byte for byte**, including 144 SVG, 141 DXF and 108 PNG. Timing and heap CSVs were measured separately. Byte equality establishes that the selected files from the baseline and candidate runs were identical with those inputs and settings. It cannot establish that the baseline was correct, that arbitrary inputs behave the same, or that interactive editing and physical toolpaths work. Independent rendering, file parsing, platform-specific checks and human review covered different parts of the workflow. Fabrication hardware remains unverified.

## Checkpoints, versions and release artifacts

Git commits anchored each phase and its corrective passes. Phase identifiers organize the development history. The desktop release tag identifies downloadable packages, while project schema version 1 controls compatibility when opening files. The macOS bundle version is separate packaging metadata with its own platform constraints.

Pinned development tools and the Gradle wrapper make the build recipe repeatable. Windows packaging is documented as a local build. GitHub Actions builds both macOS architectures and tests the extracted packages before uploading short-lived artifacts. GitHub Releases provides the desktop downloads. SHA-256 digests let users compare an archive to the published artifact. The byte-identical comparison concerned converted files. The project records no guarantee that independent app package builds reproduce identical archives. See [setup](SETUP.md) and the [desktop release](https://github.com/ghosticus-dev/img-to-svg/releases/tag/v0.3.0-desktop).

## Lessons and open questions

Model collaboration was most concrete when implementation could be checked against a shared fixture, a geometry invariant or an artifact. Independent review was valuable when it exercised a different path. The shutdown save check, geometry hardening and earlier image integrity fixes illustrate how code can pass a suite while a real workflow still exposes a gap. Phase reports provided continuity across sessions, and the owner translated runtime observations into corrective work.

The work is a personal development case study. There was no controlled assignment of equivalent tasks, standardized scoring or cost measurement across models. Future work could investigate whether the shared workflow can carry over to a browser and how to represent multiple source images in one project. Physical platform testing and feedback from people using layered artwork will inform which of those questions matters most.
