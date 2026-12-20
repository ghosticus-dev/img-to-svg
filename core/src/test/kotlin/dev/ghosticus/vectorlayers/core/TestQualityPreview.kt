package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import javax.imageio.ImageIO

internal fun Layer.bezierPath(): Path2D.Double {
    if (rings.first().segments.isEmpty()) return path()
    return Path2D.Double(Path2D.WIND_EVEN_ODD).apply {
        for (ring in rings) {
            val p = ring.segments.first().a
            moveTo(p.x,p.y)
            for (s in ring.segments) {
                if (s.c1 == null) lineTo(s.b.x,s.b.y)
                else curveTo(s.c1.x,s.c1.y,s.c2!!.x,s.c2.y,s.b.x,s.b.y)
            }
            closePath()
        }
    }
}

fun main(args: Array<String>) {
    val input = File(args.single())
    val root = File("fixtures/outputs/ia/${input.nameWithoutExtension}")
    require(!input.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
    val src = requireNotNull(ImageIO.read(input))
    val w = src.width
    val h = src.height
    val raster = Raster(Metadata(RasterSize(w,h),"image/png"),src.getRGB(0,0,w,h,null,0,w))
    val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == MemoryType.HEAP }
    for (preset in listOf(Preset.REFERENCE,Preset.BALANCED,Preset.CLEAN,Preset.DETAILED)) {
        val dir = File(root,preset.name.lowercase())
        dir.mkdirs()
        System.gc()
        pools.forEach { it.resetPeakUsage() }
        val result = Converter().convert(raster,preset.settings())
        val heap = pools.sumOf { it.peakUsage.used }
        val snapshot = result.original
        val flat = BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB)
        val overlay = BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
        val g = overlay.createGraphics()
        g.drawImage(src,0,0,null)
        g.color = Color.CYAN
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON)
        val palette = StringBuilder("id,pixels,components,rings,anchors,cubics\n")
        fun export(name: String, options: ExportOptions) {
            for (writer in listOf(Svg,Dxf))
                File(dir,"$name.${writer.extension}").writeText(writer.render(snapshot,options))
        }
        export("trace",ExportOptions())
        if (preset != Preset.REFERENCE)
            File(dir,"single-pass.dxf").writeText(Dxf.render(snapshot,ExportOptions(singlePass = true)))
        for (layer in snapshot.layers) {
            export(layer.id,ExportOptions(setOf(layer.id)))
            for (i in 0 until w*h) if (layer.mask[i]) flat.setRGB(i%w,i/w,layer.rgb or -0x1000000)
            g.draw(layer.bezierPath())
            val anchors = layer.rings.sumOf { it.anchorCount }
            val cubics = layer.rings.sumOf { r -> r.segments.count { it.c1 != null } }
            palette.appendLine("${layer.id},${layer.mask.pixels},${layer.components},${layer.rings.size},$anchors,$cubics")
        }
        g.dispose()
        ImageIO.write(flat,"png",File(dir,"flat.png"))
        ImageIO.write(overlay,"png",File(dir,"overlay.png"))
        File(dir,"palette.csv").writeText(palette.toString())
        val rings = snapshot.layers.flatMap { it.rings }
        val metrics = listOf(snapshot.layers.size,snapshot.layers.sumOf { it.components },rings.size,
            rings.sumOf { it.anchorCount },rings.sumOf { r -> r.segments.count { it.c1 != null } },
            (result.segmentationNs+result.tracingNs)/1e6,heap,File(dir,"trace.svg").length(),
            File(dir,"trace.dxf").length()).joinToString(",")
        File(dir,"metrics.csv").writeText("layers,components,rings,anchors,cubics,ms,heap,svg,dxf\n$metrics\n")
        println("${input.name} $preset $metrics")
    }
}
