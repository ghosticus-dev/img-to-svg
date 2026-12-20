# Regression fixtures

The JVM tests generate original synthetic images in memory. See `TestEngine.kt` for topology, raster coverage and export checks. They require no private artwork.

Keep local reference images in the ignored `reference-inputs/` folder and generated previews in `outputs/`. See [SETUP.md](../SETUP.md) for the single-image preview command.
