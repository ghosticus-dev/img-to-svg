# Img-to-SVG

An offline Android project for turning one flat-color illustration into editable SVG paths and layered DXF contours. The conversion engine runs in Kotlin/JVM. The Android module supplies a PNG, JPEG and WebP decoder and a Compose launcher. Use the development harness to inspect a conversion. Import, review and export controls are still planned for the app.

## Try the engine

See [SETUP.md](SETUP.md) for the pinned Windows toolchain and preview command. The public test suite generates its own images. For example, this Kotlin snippet traces a red square with a transparent center.

```kotlin
import dev.ghosticus.vectorlayers.core.*
import dev.ghosticus.vectorlayers.core.model.RasterSize

fun example(): String {
    val pixels = IntArray(64) { i ->
        if (i % 8 in 2..5 && i / 8 in 2..5) 0 else 0xffff0000.toInt()
    }
    val raster = Raster(Metadata(RasterSize(8, 8)), pixels)
    val result = Converter().convert(raster, Settings(background = Background.PRESERVE))
    return Svg.render(result.original, ExportOptions(widthMm = 20.0))
}
```

## What the engine preserves

- Original dimensions and pixel coordinates. Oversize inputs fail explicitly. Partial alpha uses a configurable threshold.
- A deterministic palette, independent masks, stable RGB-based layer IDs, disconnected components, nested holes and settings in an immutable conversion snapshot. Timings are separate.
- Closed polylines with conservative stair simplification. The masks partition the foreground. Color order carries no depth meaning. Adjacent colors share boundaries without intentional bleed. Some SVG viewers may show antialiasing hairlines.
- SVG uses a compound even-odd path per group. ASCII DXF 2004 uses closed LWPOLYLINE entities on named true-color layers. DXF represents boundaries, including each hole. Adjacent layers may cut a shared line twice. Review or deduplicate toolpaths before fabrication.
- Both writers accept a selection of layer IDs and an optional physical width in millimeters. Use `writeNew` to create a file without replacing an existing one.

## Verification and limits

The Phase I build produced a debug APK and passed 18 JVM tests. The latest lint run reported zero errors and two manifest warnings. Tests cover colors, connectivity, holes, reproducibility, scaling, file safety, XML, DXF and pixel coverage. Android decoding and device performance still need device tests.

Designed for illustrations with clear fills. Fine shading can merge, antialiased edges can produce speckles and curves retain visible steps. Auto background detection can remove a dominant border color from full-bleed or solid images. Choose preserve mode in those cases. No cloud services or account are required.

## Roadmap and distribution

Review conversion quality before adding saved projects, undo, node and layer editing, and an Android review workflow. The project is under private development. A distribution license will be selected before public release.
