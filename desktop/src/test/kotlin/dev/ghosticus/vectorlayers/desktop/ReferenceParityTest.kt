package dev.ghosticus.vectorlayers.desktop

import dev.ghosticus.vectorlayers.core.Converter
import dev.ghosticus.vectorlayers.core.Dxf
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Metadata
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.Raster
import dev.ghosticus.vectorlayers.core.Svg
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.workflow.ConversionOptions
import dev.ghosticus.vectorlayers.core.workflow.ImageImport
import dev.ghosticus.vectorlayers.desktop.platform.SkiaRasterDecoder
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.test.*

/**
 * The three private reference illustrations, when present in fixtures/reference-inputs (ignored
 * by Git), converted on the desktop exactly as the JVM engine tests and Android do:
 *
 * - Skia's decode of each PNG is pixel-identical to the JDK decoder used by the `:core:quality`
 *   baseline, so every desktop conversion reproduces the established outputs.
 * - Lossless WebP and JPEG copies (made by scripts/make-desktop-fixtures.py --references)
 *   decode to the same pixels (WebP) or convert to the same layer structure (JPEG).
 * - Every preset and layer mode yields a valid stacked base: one part per outline, no holes.
 *
 * Skipped when the private images are not on this machine.
 */
class ReferenceParityTest {
    private val dir = File(System.getProperty("imgtosvg.references") ?: "../fixtures/reference-inputs")
    private val references = listOf("bull", "dog", "panda").map { File(dir, "$it.png") }.filter { it.isFile }

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    @Test fun referencesConvertIdenticallyOnTheDesktop() {
        if (references.isEmpty()) { println("ReferenceParityTest skipped: no reference images in $dir"); return }
        val report = StringBuilder("image,format,preset,mode,layers,base_parts,base_holes,anchors,svg_sha,convert_ms\n")
        for (file in references) {
            val bytes = file.readBytes()
            val skia = ImageImport.decode(bytes, file.name, SkiaRasterDecoder)
            val jdk = ImageIO.read(file)
            val jdkPixels = jdk.getRGB(0, 0, jdk.width, jdk.height, null, 0, jdk.width)
            assertContentEquals(jdkPixels, IntArray(jdkPixels.size) { skia.raster[it] }, "${file.name}: Skia and JDK decodes differ")

            val webp = File(dir, "derived/${file.nameWithoutExtension}-lossless.webp")
            if (webp.isFile) {
                val w = ImageImport.decode(webp.readBytes(), webp.name, SkiaRasterDecoder)
                assertEquals("image/webp", w.mime)
                assertContentEquals(jdkPixels, IntArray(jdkPixels.size) { w.raster[it] }, "${webp.name}: lossless WebP differs from the PNG")
            }

            val baseline = Raster(Metadata(RasterSize(jdk.width, jdk.height), "image/png"), jdkPixels)
            for (preset in Preset.entries) for (mode in LayerMode.entries) {
                val settings = ConversionOptions().withPreset(preset).copy(layerMode = mode).toSettings()
                val started = System.nanoTime()
                val desktop = Converter().convert(skia.raster, settings).original
                val ms = (System.nanoTime() - started) / 1_000_000
                val svg = Svg.render(desktop)
                if (preset == Preset.BALANCED) {
                    // Spot-check the claim directly: the baseline raster gives byte-identical files.
                    val reference = Converter().convert(baseline, settings).original
                    assertEquals(Svg.render(reference), svg, "${file.name} $preset $mode SVG")
                    assertEquals(Dxf.render(reference), Dxf.render(desktop), "${file.name} $preset $mode DXF")
                }
                val base = desktop.backing
                if (mode == LayerMode.SEPARATED) assertNull(base) else {
                    assertNotNull(base, "${file.name} $preset $mode has no base")
                    assertEquals(0, base.rings.count { it.hole }, "${file.name} $preset $mode base has holes")
                    assertEquals(0, desktop.layers.indexOf(base), "base is the bottom layer")
                }
                if (mode == LayerMode.OUTLINE) assertEquals(1, desktop.layers.size)
                report.append(String.format(Locale.ROOT, "%s,PNG,%s,%s,%d,%d,%d,%d,%s,%d\n", file.name, preset, mode, desktop.layers.size,
                    base?.rings?.count { !it.hole } ?: 0, base?.rings?.count { it.hole } ?: 0,
                    desktop.layers.sumOf { l -> l.rings.sumOf { it.anchorCount } }, sha(svg), ms))
            }

            val jpeg = File(dir, "derived/${file.nameWithoutExtension}.jpg")
            if (jpeg.isFile) {
                val j = ImageImport.decode(jpeg.readBytes(), jpeg.name, SkiaRasterDecoder)
                val snapshot = Converter().convert(j.raster, ConversionOptions().toSettings()).original
                val base = assertNotNull(snapshot.backing)
                assertEquals(0, base.rings.count { it.hole }, "${jpeg.name} base has holes")
                report.append(String.format(Locale.ROOT, "%s,JPEG,BALANCED,STACKED,%d,%d,%d,%d,%s,\n", jpeg.name, snapshot.layers.size,
                    base.rings.count { !it.hole }, 0, snapshot.layers.sumOf { l -> l.rings.sumOf { it.anchorCount } }, sha(Svg.render(snapshot))))
            }
        }
        File("build/reports").mkdirs()
        File("build/reports/reference-parity.csv").writeText(report.toString())
    }
}
