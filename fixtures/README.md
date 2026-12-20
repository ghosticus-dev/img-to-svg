# Regression fixtures

The JVM tests generate original synthetic images in memory. See `TestEngine.kt` for topology, raster coverage and export checks. They require no private artwork.

Keep local reference images in the ignored `reference-inputs/` folder and generated previews in `outputs/`. See [SETUP.md](../SETUP.md) for the single-image preview command.

The stacked-layer preview (`:core:stacked`) writes to `outputs/ii/<stem>/`. The instrumented `referenceBenchmark` test reads copies of the reference images from app-private storage on the device; see SETUP.md. Generated previews and benchmark results contain private artwork or measurements of it and stay out of Git.
