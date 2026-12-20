package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import javax.imageio.ImageIO

// Private preview of stacked fabrication layers for one local PNG. Writes
// fixtures/outputs/ii/<stem>/<preset>/ (ignored by Git).
fun main(args: Array<String>) {
    val input = File(args.single())
    val root = File("fixtures/outputs/ii/${input.nameWithoutExtension}")
    require(!input.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
    val src = requireNotNull(ImageIO.read(input))
    val w = src.width
    val h = src.height
    val raster = Raster(Metadata(RasterSize(w, h), "image/png"), src.getRGB(0, 0, w, h, null, 0, w))
    val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == MemoryType.HEAP }
    val summary = StringBuilder("preset,layers,baseComponents,baseHoles,baseRings,baseAnchors,basePixels,artPixels,filledPixels,colorsIdentical,hiddenSameColor,ms,heap\n")
    for (preset in listOf(Preset.BALANCED, Preset.CLEAN, Preset.DETAILED, Preset.REFERENCE)) {
        val dir = File(root, preset.name.lowercase())
        dir.mkdirs()
        val separated = Converter().convert(raster, preset.settings()).original
        System.gc()
        pools.forEach { it.resetPeakUsage() }
        val result = Converter().convert(raster, preset.settings().copy(layerMode = LayerMode.STACKED))
        val heap = pools.sumOf { it.peakUsage.used }
        val stacked = result.original
        val outline = Converter().convert(raster, preset.settings().copy(layerMode = LayerMode.OUTLINE)).original
        val base = requireNotNull(stacked.backing)
        val colors = stacked.layers.filter { !it.isBacking }

        // Color layers must be geometrically identical to Separated mode.
        val separatedSvg = Svg.render(separated)
        val stackedColorsSvg = Svg.render(stacked, ExportOptions(ids = colors.map { it.id }.toSet()))
        val identical = separatedSvg == stackedColorsSvg
        check(Svg.render(outline) == Svg.render(stacked, ExportOptions(ids = setOf(BACKING_ID))))

        File(dir, "stacked.svg").writeText(Svg.render(stacked))
        File(dir, "stacked.dxf").writeText(Dxf.render(stacked))
        File(dir, "base.svg").writeText(Svg.render(stacked, ExportOptions(ids = setOf(BACKING_ID))))
        File(dir, "base.dxf").writeText(Dxf.render(stacked, ExportOptions(ids = setOf(BACKING_ID))))
        File(dir, "outline-only.svg").writeText(Svg.render(outline))

        fun canvas(scale: Int = 1) = BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_RGB).also {
            val g = it.createGraphics()
            for (y in 0 until h * scale step 16) for (x in 0 until w * scale step 16) {
                g.color = if ((x / 16 + y / 16) % 2 == 0) Color(236, 236, 236) else Color(250, 250, 250)
                g.fillRect(x, y, 16, 16)
            }
            g.dispose()
        }
        fun Graphics2D.smooth() = setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        fun fill(g: Graphics2D, layer: Layer, rgb: Int = layer.rgb) {
            g.color = Color(rgb)
            g.fill(layer.bezierPath())
        }
        val baseImage = canvas()
        baseImage.createGraphics().apply {
            smooth()
            fill(this, base)
            color = Color.MAGENTA
            stroke = BasicStroke(1f)
            draw(base.bezierPath())
            dispose()
        }
        val colorsOnly = canvas()
        colorsOnly.createGraphics().apply {
            smooth()
            colors.forEach { fill(this, it) }
            dispose()
        }
        val assembled = canvas()
        assembled.createGraphics().apply {
            smooth()
            fill(this, base)
            colors.filter { !stacked.matchesBacking(it) }.forEach { fill(this, it) }
            dispose()
        }
        // Exploded view: base offset below the overlays, shown in a contrasting tint.
        val offset = maxOf(12, w / 40)
        val exploded = BufferedImage(w + offset * 2, h + offset * 2, BufferedImage.TYPE_INT_RGB)
        exploded.createGraphics().apply {
            color = Color.WHITE
            fillRect(0, 0, exploded.width, exploded.height)
            smooth()
            translate(offset * 2.0, offset * 2.0)
            fill(this, base)
            translate(-offset * 2.0, -offset * 2.0)
            colors.filter { !stacked.matchesBacking(it) }.forEach { fill(this, it) }
            dispose()
        }
        ImageIO.write(baseImage, "png", File(dir, "base.png"))
        ImageIO.write(assembled, "png", File(dir, "assembled.png"))
        ImageIO.write(exploded, "png", File(dir, "exploded.png"))
        val board = BufferedImage(w * 4 + 30, h + 28, BufferedImage.TYPE_INT_RGB)
        board.createGraphics().apply {
            color = Color.WHITE
            fillRect(0, 0, board.width, board.height)
            listOf("original" to src, "base" to baseImage, "colors" to colorsOnly, "stacked" to assembled)
                .forEachIndexed { i, (label, image) ->
                    drawImage(image, i * (w + 10), 28, null)
                    color = Color.DARK_GRAY
                    font = Font(Font.SANS_SERIF, Font.PLAIN, 16)
                    drawString(label, i * (w + 10) + 4, 20)
                }
            dispose()
        }
        ImageIO.write(board, "png", File(dir, "board.png"))

        val art = colors.sumOf { it.mask.pixels }
        val hidden = colors.count { stacked.matchesBacking(it) }
        val row = listOf(preset, stacked.layers.size, base.components, base.rings.count { it.hole }, base.rings.size,
            base.rings.sumOf { it.anchorCount }, base.mask.pixels, art, base.mask.pixels - art, identical, hidden,
            "%.1f".format((result.segmentationNs + result.tracingNs) / 1e6), heap).joinToString(",")
        summary.appendLine(row)
        println("${input.name} $row base=#${base.hex}")
    }
    File(root, "summary.csv").writeText(summary.toString())
}
