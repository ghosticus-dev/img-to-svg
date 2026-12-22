package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.edit.*
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditState
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.*

private const val ZOOM = 3

private fun EditState.render(size: RasterSize): BufferedImage {
    val out = BufferedImage(size.width * ZOOM, size.height * ZOOM, BufferedImage.TYPE_INT_RGB)
    val g = out.createGraphics()
    g.color = Color.MAGENTA; g.fillRect(0, 0, out.width, out.height)
    g.scale(ZOOM.toDouble(), ZOOM.toDouble())
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
    for (layer in layers) {
        val path = Path2D.Double(Path2D.WIND_NON_ZERO)
        PathGeometry.emit(layer.rings, object : PathSink {
            override fun moveTo(x: Double, y: Double) = path.moveTo(x, y)
            override fun lineTo(x: Double, y: Double) = path.lineTo(x, y)
            override fun cubicTo(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double) = path.curveTo(x1, y1, x2, y2, x, y)
            override fun close() = path.closePath()
        })
        g.color = Color(layer.rgb); g.fill(path)
    }
    g.dispose()
    return out
}

/** Total direction change in radians, summed over contours: bumps add to it, clean curves do not. */
internal fun roughness(rings: List<Ring>): Double = rings.sumOf { ring ->
    val p = ring.samplePoints(.05)
    p.indices.sumOf { i ->
        val a = (p[i] - p[(i + p.size - 1) % p.size]).unit(); val b = (p[(i + 1) % p.size] - p[i]).unit()
        acos(a.dot(b).coerceIn(-1.0, 1.0))
    }
}

/**
 * Path tools on fresh conversions of the Phase IV corpus and optional local images. `changedPct` is
 * the share of pixels that look different afterwards, `gaps` counts artwork pixels that became bare.
 */
fun main(args: Array<String>) {
    val root = File(args.first()).apply { mkdirs() }
    val tools = listOf("simplify-0.25" to PathTool.Simplify(.25), "simplify-0.5" to PathTool.Simplify(.5), "simplify-1" to PathTool.Simplify(1.0),
        "simplify-2" to PathTool.Simplify(2.0), "smooth-50" to PathTool.Smooth(.5), "smooth-100" to PathTool.Smooth(1.0), "round-3" to PathTool.Round(3.0))
    val csv = StringBuilder("case,tool,nodesBefore,nodesAfter,changedContours,limited,changedPct,gaps,roughBefore,roughAfter,ms,errors\n")
    fun measure(name: String, raster: Raster) {
        val size = raster.metadata.size
        val start = EditState.initial(Converter().convert(raster, Preset.BALANCED.settings()).original)
        val before = start.render(size)
        ImageIO.write(before, "png", File(root, "$name-before.png"))
        val refs = start.layers.flatMap { DocumentCommands.shapesIn(it) }.toSet()
        for ((label, tool) in tools) {
            PathTools.run(start, refs, tool, size)
            val time = System.nanoTime()
            val result = PathTools.run(start, refs, tool, size)
            val ms = (System.nanoTime() - time) / 1e6
            val after = result.state.render(size)
            ImageIO.write(after, "png", File(root, "$name-$label.png"))
            var changed = 0; var gaps = 0
            for (y in 0 until after.height) for (x in 0 until after.width) {
                val a = before.getRGB(x, y); val b = after.getRGB(x, y)
                if (a != b) { changed++; if (b == Color.MAGENTA.rgb) gaps++ }
            }
            val errors = GeometryValidator.validateState(result.state, size, LayerMode.SEPARATED).errors.size
            csv.append(listOf(name, label, result.nodesBefore, result.nodesAfter, result.changedContours, result.limited,
                "%.3f".format(100.0 * changed / (after.width * after.height)), gaps, "%.0f".format(roughness(start.layers.flatMap { it.rings })),
                "%.0f".format(roughness(result.state.layers.flatMap { it.rings })), "%.1f".format(ms), errors).joinToString(",")).append('\n')
        }
    }
    for (case in corpus) if (case.name in setOf("jpeg-q75", "jpeg-png", "resampled", "illustration", "curves-dark", "corners", "compound", "thin-lines")) measure(case.name, case.raster())
    for (path in args.drop(1)) {
        val image = ImageIO.read(File(path))
        measure("local-" + File(path).nameWithoutExtension, Raster(Metadata(RasterSize(image.width, image.height)), image.getRGB(0, 0, image.width, image.height, null, 0, image.width)))
    }
    File(root, "tools.csv").writeText(csv.toString())
}
