# User guide

Start with the [platform downloads and build options](../README.md#get-the-app).

## Launch on macOS

Choose ARM64 for Apple Silicon or x64 for Intel in the [desktop release](https://github.com/ghosticus-dev/img-to-svg/releases/tag/v0.3.0-desktop). Download the matching checksum and verify the ZIP using `shasum -a 256 -c <checksum-file>`, substituting the downloaded checksum filename. Extract the archive and move the app to Applications. The bundle includes Java. It is ad-hoc signed and unnotarized. See [Apple’s Gatekeeper guidance](https://support.apple.com/en-us/102445) if a trusted, verified download is blocked.

## Import and convert

PNG, JPEG and WebP inputs can be up to 4,194,304 pixels and 16,384 pixels per side. Android also limits encoded input to 32 MiB. Start with Balanced. Choose Clean for simpler contours, Detailed to retain small features or Reference for grid-based tracing. Try **Keep all** when automatic background removal takes out part of a full-bleed image.

**Minimum Feature Size** is an area in source pixels. A connected patch of one color with fewer pixels joins its surroundings, in every layer. At 4 px², a 2 × 2 dot stays and a 1 × 3 mark goes. Set it to *Off* to keep single pixels. Raise it gradually for noisy scans and inspect fine lettering at high zoom before cutting. Reference keeps its original, simpler filter, which skips small gaps enclosed by the artwork.

**Background** offers *Auto*, a color picked from the image, or keeping everything. Raise the tolerance if a rim of background remains, lower it if artwork disappears. Areas of the background color that the artwork encloses are kept. On desktop, **Show what will be removed** marks the detected background with pink stripes before you convert. Auto also removes a sky or backdrop that dominates the border.

**Round corners**, under Advanced settings on desktop, rounds sharp corners during conversion. It is off by default and has no effect in Reference.

### Convert part of an image

On desktop, choose **Selected area** under *Area to convert* and drag a rectangle on the image. Drag its handles to adjust it, inside it to move it, or outside it to draw a new one. The area converts as if you had cropped the image: background, colors and minimum size only consider what is inside. The document keeps the size of the whole image and the artwork stays in place, so the exported size and origin do not change. Nothing outside is converted and the source image is untouched.

Stacked mode generates a backing from the exterior of the foreground, fills enclosed gaps and retains disconnected pieces. Separated keeps per-color geometry. Outline only produces the backing by itself.

## Review and edit

Compare the source and vector, isolate a layer or inspect outlines. Everything below can be undone. The base silhouette is locked by default. On desktop, press **F1** for shortcuts. On a Mac, use Command where this guide says Ctrl.

### Select

| To | Do this on desktop |
| --- | --- |
| Select a shape | Click it with the **Shape** tool, or in the list below the layers |
| Add or remove one | Ctrl+click |
| Select a range in a list | Shift+click |
| Select an area | Use the **Area** tool, or Shift+drag with the Shape tool. *Lasso* draws freely |
| Select everything in the chosen layers | Ctrl+A |
| Clear | Esc |

The Area tool selects shapes that lie wholly inside. A large shape that only passes through is left alone unless you turn on **Touching**. Delete removes whole shapes with the Shape and Area tools, and only nodes with the **Node** tool.

On Android, turn on **Select several** and tap shapes in the active layer, or tap **All**.

### Layers

Use **+** to add an empty layer. **Move to layer…** moves the selected shapes, from any number of layers, into another one. They keep their position and take that layer's color. An empty layer takes theirs. On desktop, select several layers with Ctrl or Shift and merge them. On Android, a layer's menu merges it with the one below. Merged layers share one color, and every shape remains separate.

If you hide a layer, shapes moved to it are hidden too.

### Clean up paths

**Refine** offers three tools for the selected shapes or layers, and on desktop for the whole document. Each shows the result and the node count before you apply it.

- **Simplify** removes nodes. Higher strength allows curves to move further, up to the distance shown.
- **Smooth** evens out bumps and keeps the number of nodes. *Keep sharp corners* is on by default.
- **Round** replaces sharp corners with arcs. On desktop, pick nodes with the Node tool to round only those.

Edges shared with a neighboring color change on both sides, so no gap opens. Turn off *Keep neighbors joined* to change only the chosen shapes. Where a change would make lines cross, the tool does less there and says so.

### Side panel

On desktop, the button beside Home, or Ctrl+\, collapses the left panel. Settings and the view stay as they were, and the app remembers the choice.

## Save and export

Conversion creates a local project. Windows stores its library in `%LOCALAPPDATA%/Img-to-SVG`, macOS in `~/Library/Application Support/Img-to-SVG`, and Android in app-private storage. Export an editable `.imgsvg` package to transfer a project, including its source image. Desktop can also exchange project folders.

Export SVG or DXF as a combined file, separate files per layer, the selected layer or the base alone. Set a physical width or height in millimeters or inches. Standard layered DXF retains coincident boundaries. The single-pass option is available when the backing is excluded and can produce open runs. Overlapping shapes in one layer keep all their outlines in DXF. Use Union first if a cutter should follow only the outer edge. Inspect the output and its scale before fabrication.
