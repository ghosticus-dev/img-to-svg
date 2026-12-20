package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.awt.Color
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import java.lang.management.ManagementFactory
import javax.imageio.ImageIO

internal fun Layer.path() = Path2D.Double(Path2D.WIND_EVEN_ODD).apply {
    for (ring in rings) {
        ring.nodes.forEachIndexed { i, p ->
            if (i == 0) moveTo(p.x.toDouble(),p.y.toDouble()) else lineTo(p.x.toDouble(),p.y.toDouble())
        }
        closePath()
    }
}

// Independent scan conversion at exact pixel centers. Integer lattice edges and retained
// stair chords never pass through a pixel center.
internal fun coverage(snapshot: Snapshot, visit: (Layer, BufferedImage) -> Unit = { _, _ -> }): Int {
    val (w,h) = snapshot.metadata.size
    var errors = 0
    for (layer in snapshot.layers) {
        val image = BufferedImage(w,h,BufferedImage.TYPE_BYTE_BINARY)
        val rows = Array(h) { mutableListOf<Double>() }
        for (ring in layer.rings) {
            var a = ring.nodes.last()
            for (b in ring.nodes) {
                for (y in minOf(a.y,b.y) until maxOf(a.y,b.y))
                    rows[y].add(a.x + (y+0.5-a.y)*(b.x-a.x)/(b.y-a.y))
                a = b
            }
        }
        rows.forEachIndexed { y, cuts ->
            cuts.sort()
            check(cuts.size % 2 == 0)
            var at = 0
            for (x in 0 until w) {
                while (at < cuts.size && cuts[at] < x+0.5) at++
                val inside = at % 2 == 1
                if (inside) image.setRGB(x,y,-1)
                if (inside != layer.mask[y*w+x]) errors++
            }
        }
        visit(layer,image)
    }
    return errors
}

fun main(args: Array<String>) {
    val input = File(args.single())
    val source = requireNotNull(ImageIO.read(input))
    val w = source.width
    val h = source.height
    val pixels = source.getRGB(0,0,w,h,null,0,w)
    val raster = Raster(Metadata(RasterSize(w,h),"image/png"),pixels)
    val variants = mapOf("default" to Settings(), "detail" to Settings(
        maxColors = 40, colorTolerance = 5.3, minPixels = 1, simplify = 0.0, backgroundTolerance = 7.0))
    for ((variant,settings) in variants) {
        val dir = File("fixtures/outputs/${input.nameWithoutExtension}/$variant")
        require(!input.canonicalFile.toPath().startsWith(dir.canonicalFile.toPath()))
        dir.mkdirs()
        fun save(name: String, image: BufferedImage) {
            check(ImageIO.write(image,"png",File(dir,"$name.png")))
        }
        System.gc()
        val pools = ManagementFactory.getMemoryPoolMXBeans().filter {
            it.type == java.lang.management.MemoryType.HEAP
        }
        pools.forEach { it.resetPeakUsage() }
        val result = Converter().convert(raster,settings)
        val peak = pools.sumOf { it.peakUsage.used }
        val snapshot = result.original
        val flat = BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB)
        val vector = BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB)
        val overlay = BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
        val g = overlay.createGraphics()
        g.drawImage(source,0,0,null)
        g.color = Color.CYAN
        val palette = StringBuilder("id,pixels,components,holes,nodes\n")
        val errors = coverage(snapshot) { layer, image ->
            val rgb = layer.rgb or -0x1000000
            for (i in pixels.indices) {
                if (layer.mask[i]) flat.setRGB(i%w,i/w,rgb)
                if (image.getRGB(i%w,i/w) == -1) vector.setRGB(i%w,i/w,rgb)
                image.setRGB(i%w,i/w,if (layer.mask[i]) -1 else 0)
            }
            save(layer.id,image)
            g.draw(layer.path())
            palette.appendLine("${layer.id},${layer.mask.pixels},${layer.components},${layer.rings.size-layer.components},${layer.rings.sumOf { it.nodes.size }}")
        }
        g.dispose()
        save("flat",flat)
        save("vector",vector)
        save("overlay",overlay)
        File(dir,"palette.csv").writeText(palette.toString())
        for (writer in listOf(Svg,Dxf)) File(dir,"trace.${writer.extension}").writeText(writer.render(snapshot))
        val rings = snapshot.layers.flatMap { it.rings }
        var difference = 0L
        for (i in pixels.indices) {
            val actual = flat.getRGB(i%w,i/w)
            val composite = if (actual == 0) snapshot.backgroundRgb ?: 0 else actual
            for (shift in 0..16 step 8) difference += kotlin.math.abs(
                (pixels[i] shr shift and 255) - (composite shr shift and 255))
        }
        val report = """${input.name} $variant ${w}x$h bg=${snapshot.backgroundRgb?.toString(16)}
$settings
layers=${snapshot.layers.size} pixels=${snapshot.layers.sumOf { it.mask.pixels }} rings=${rings.size} nodes=${rings.sumOf { it.nodes.size }} coverageErrors=$errors compositeRgbMAE=${difference/(3.0*w*h)}
segmentMs=${result.segmentationNs/1e6} traceMs=${result.tracingNs/1e6} heapPoolPeakSumBytes=$peak"""
        File(dir,"comparison.txt").writeText(report)
        println(report)
    }
}
