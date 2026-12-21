# User guide

Start with the [platform downloads and build options](../README.md#get-the-app).

## Launch on macOS

Choose ARM64 for Apple Silicon or x64 for Intel in the [desktop release](https://github.com/ghosticus-dev/img-to-svg/releases/tag/v0.3.0-desktop). Download the matching checksum and verify the ZIP using `shasum -a 256 -c <checksum-file>`, substituting the downloaded checksum filename. Extract the archive and move the app to Applications. The bundle includes Java. It is ad-hoc signed and unnotarized. See [Apple’s Gatekeeper guidance](https://support.apple.com/en-us/102445) if a trusted, verified download is blocked.

## Import and convert

PNG, JPEG and WebP inputs can be up to 4,194,304 pixels and 16,384 pixels per side. Android also limits encoded input to 32 MiB. Start with Balanced. Choose Clean for simpler contours, Detailed to retain small features or Reference for grid-based tracing. Try **Keep all** when automatic background removal takes out part of a full-bleed image.

For a noisy scan or a small resampled logo, raise **Minimum Feature Size** gradually. It is an area in source pixels. Clean, Balanced and Detailed give uncertain patches below that area a stronger chance of merging with a neighboring fill. Isolated artwork and well-supported accents can survive below the threshold. Inspect fine lettering and holes at high zoom before cutting. A heavily blurred stroke can share the same colors as an edge fringe.

Stacked mode generates a backing from the exterior of the foreground, fills enclosed gaps and retains disconnected pieces. Separated keeps per-color geometry. Outline only produces the backing by itself.

## Review and edit

Compare the source and vector, isolate a layer or inspect outlines. Layers can be reordered, hidden, locked, renamed, recolored and deleted. Use Shape mode to move or resize shapes, fill holes or combine shapes. Use Node mode to adjust anchors and handles. Use undo to step back. The backing is locked by default. On desktop, press **F1** for shortcuts.

## Save and export

Conversion creates a local project. Windows stores its library in `%LOCALAPPDATA%/Img-to-SVG`, macOS in `~/Library/Application Support/Img-to-SVG`, and Android in app-private storage. Export an editable `.imgsvg` package to transfer a project, including its source image. Desktop can also exchange project folders.

Export SVG or DXF as a combined file, separate files per layer, the selected layer or the base alone. Set a physical width or height in millimeters or inches. Standard layered DXF retains coincident boundaries. The single-pass option is available when the backing is excluded and can produce open runs. Inspect the output and its scale before fabrication.
