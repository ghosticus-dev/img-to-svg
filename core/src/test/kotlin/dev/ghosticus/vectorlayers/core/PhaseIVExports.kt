package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.edit.*
import dev.ghosticus.vectorlayers.core.project.*
import dev.ghosticus.vectorlayers.core.workflow.ProjectSession
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * Writes documents changed by every Phase IV operation as SVG and DXF, each with a separately drawn
 * image and contour areas, for `scripts/validate-phase-iv.py` to check with independent libraries.
 */
fun main(args: Array<String>) {
    val root = File(args.first()).apply { mkdirs() }
    val temp = Files.createTempDirectory("phase-iv-exports")
    val store = ProjectStore(temp)
    try {
        for (case in corpus.filter { it.name in listOf("illustration", "compound", "jpeg-q75", "corners") }) for (mode in listOf(LayerMode.STACKED, LayerMode.SEPARATED)) {
            val raster = case.raster()
            val size = raster.metadata.size
            fun convert(change: (Settings) -> Settings = { it }) = Converter().convert(raster, change(Preset.BALANCED.settings().copy(layerMode = mode))).original
            val bytes = byteArrayOf(1)
            val source = SourceImage("source.png", "a.png", "image/png", size.width, size.height, 1L, ProjectStore.sha256(bytes), true)

            fun write(operation: String, snapshot: Snapshot, edit: (EditState) -> EditState) {
                val session = ProjectSession(store.create("x", source, bytes, snapshot))
                val next = edit(session.project.state)
                if (next != session.project.state) check(session.apply(LayerEdit.Replace(next)) == EditResult.Applied) { "$operation did not apply" }
                store.save(session.project)
                val project = store.load(session.id).project
                store.delete(session.id)
                check(GeometryValidator.validateState(project.state, size, mode).isValid) { "${case.name} $operation is invalid" }
                val dir = File(root, "${case.name}-${mode.name.lowercase()}-$operation").apply { mkdirs() }
                // One millimeter per source pixel, so coordinates compare directly.
                for (format in VectorFormat.entries) File(dir, "out.${format.extension}").writeText(ProjectExport.render(project,
                    ExportRequest(format, ExportScope.VISIBLE_COMBINED, width = size.width.toDouble(), flatnessPx = .02)).single().text)
                val shown = project.state.layers.filter { it.visible }
                File(dir, "areas.txt").writeText(shown.flatMap { l -> l.rings.map { abs(it.ringArea(.005)) } }.joinToString("\n"))
                val image = BufferedImage(size.width * 2, size.height * 2, BufferedImage.TYPE_INT_ARGB)
                val g = image.createGraphics()
                g.scale(2.0, 2.0)
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                for (layer in shown) {
                    // Shape by shape, as the document defines them: an exterior minus its own holes.
                    val area = java.awt.geom.Area()
                    layer.rings.forEachIndexed { i, r ->
                        if (r.hole) return@forEachIndexed
                        val one = java.awt.geom.Area(awt(listOf(r)))
                        layer.rings.filter { it.hole && it.parent == i }.forEach { one.subtract(java.awt.geom.Area(awt(listOf(it)))) }
                        area.add(one)
                    }
                    g.color = Color(layer.rgb); g.fill(area)
                }
                g.dispose()
                ImageIO.write(image, "png", File(dir, "expected.png"))
            }

            fun all(s: EditState) = s.layers.filter { !it.isBacking }.flatMap { DocumentCommands.shapesIn(it) }.toSet()
            fun colors(s: EditState) = s.layers.filter { !it.isBacking && it.rings.isNotEmpty() }
            fun GeometryCommandResult.on(s: EditState) = s.apply((this as? GeometryCommandResult.Ready ?: error((this as GeometryCommandResult.Rejected).reason)).edit)
            val base = convert()
            write("converted", base) { it }
            write("moved", base) { s -> DocumentCommands.moveToLayer(s, DocumentCommands.shapesIn(colors(s)[0]), colors(s).last().id, size).on(s) }
            write("merged", base) { s -> s.apply((DocumentCommands.mergeLayers(s, colors(s).map { it.id }.toSet()) as LayerResult.Ready).edit) }
            write("overlapped", base) { s ->
                val one = DocumentCommands.moveToLayer(s, DocumentCommands.shapesIn(colors(s)[0]), colors(s).last().id, size) as GeometryCommandResult.Ready
                val moved = s.apply(one.edit)
                val target = one.selection!!.first().layerId
                // Pushed onto its new neighbors, so that the export has to paint a union.
                val placed = listOf(7.0, 23.0, 41.0, 60.0, -40.0).firstNotNullOfOrNull { d ->
                    (DocumentCommands.translateShapes(moved, one.selection!!, d, d / 2, size) as? GeometryCommandResult.Ready)
                        ?.let { moved.apply(it.edit) }?.takeIf { GeometryValidator.hasOverlappingShapes(it.layer(target)!!.rings, size) }
                }
                placed ?: moved
            }
            write("simplified", base) { s -> PathTools.apply(s, all(s), PathTool.Simplify(1.0), size).on(s) }
            write("smoothed", base) { s -> PathTools.apply(s, all(s), PathTool.Smooth(1.0), size).let { if (it is GeometryCommandResult.Ready) it.on(s) else s } }
            write("rounded", base) { s -> PathTools.apply(s, all(s), PathTool.Round(3.0), size, joined = false).on(s) }
            write("region", convert { it.copy(region = PixelRect(30, 25, size.width / 2, size.height / 2)) }) { it }
            write("corner-radius", convert { it.copy(cornerRadius = 4.0) }) { it }
        }
    } finally {
        Files.walk(temp).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
    }
}

private fun awt(rings: List<Ring>) = Path2D.Double().also { path ->
    PathGeometry.emit(rings, object : PathSink {
        override fun moveTo(x: Double, y: Double) = path.moveTo(x, y)
        override fun lineTo(x: Double, y: Double) = path.lineTo(x, y)
        override fun cubicTo(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double) = path.curveTo(x1, y1, x2, y2, x, y)
        override fun close() = path.closePath()
    })
}
