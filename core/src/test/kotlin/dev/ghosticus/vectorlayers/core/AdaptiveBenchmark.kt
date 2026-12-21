package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.edit.GeometryValidator
import dev.ghosticus.vectorlayers.core.edit.IssueSeverity
import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import javax.imageio.ImageIO
import kotlin.math.abs

internal fun artwork(n: Int, transparent: Boolean): BufferedImage {
    val image = BufferedImage(n,n,BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    g.scale(n/64.0,n/64.0)
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    if (!transparent) {
        g.color = Color.WHITE
        g.fillRect(0,0,64,64)
    }
    val navy = Color(0x192849)
    g.color = navy
    g.fillOval(4,4,46,46)
    g.color = Color(0x18ab96)
    g.fillOval(8,8,38,38)
    g.color = navy
    g.fillPolygon(intArrayOf(10,25,40),intArrayOf(36,13,36),3)
    g.color = Color(0xffb534)
    g.fillRoundRect(31,27,28,19,10,10)
    g.color = navy
    g.fillOval(47,32,9,9)
    g.fillRect(6,55,35,1)
    g.fillRect(55,8,2,2)
    g.fillRect(45,51,1,8)
    g.fillRect(49,51,1,8)
    g.fillRect(46,54,3,1)
    g.fillRect(53,53,1,6)
    g.fillRect(53,51,1,1)
    g.dispose()
    return image
}

internal fun render(image: BufferedImage, size: Int): BufferedImage {
    val result = BufferedImage(size,size,BufferedImage.TYPE_INT_RGB)
    val g = result.createGraphics()
    g.color = Color.WHITE
    g.fillRect(0,0,size,size)
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.drawImage(image,0,0,size,size,null)
    g.dispose()
    return result
}

fun main(args: Array<String>) {
    val root = File("fixtures/outputs/iiic",args.single()).apply { mkdirs() }
    val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == MemoryType.HEAP }
    val csv = File(root,"metrics.csv")
    csv.writeText("size,input,preset,layers,components,fragments,holes,anchors,segments,cubics,iou,rgbMAE,ms,heapBytes,svgBytes,dxfBytes,errors\n")
    for (n in listOf(64,128,256,512,1024)) {
        val target = render(artwork(n,false),n)
        val jpeg = ByteArrayOutputStream().apply { ImageIO.write(target,"jpg",this) }
        val inputs = mapOf("alpha" to artwork(n,true), "opaque" to target,
            "jpeg" to ImageIO.read(jpeg.toByteArray().inputStream()),
            "resized" to render(render(target,n*2/3),n))
        for ((kind,input) in inputs) {
            val raster = Raster(Metadata(RasterSize(n,n),if (kind=="jpeg") "image/jpeg" else "image/png"),
                input.getRGB(0,0,n,n,null,0,n))
            ImageIO.write(input,"png",File(root,"$n-$kind.png"))
            for (preset in Preset.entries) {
                val name = "$n-$kind-$preset"
                System.gc()
                pools.forEach { it.resetPeakUsage() }
                val result = Converter().convert(raster,preset.settings())
                val heap = pools.sumOf { it.peakUsage.used }
                val snap = result.original
                val rings = snap.layers.flatMap { it.rings }
                val out = BufferedImage(n,n,BufferedImage.TYPE_INT_ARGB)
                val g = out.createGraphics()
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                for (layer in snap.layers) {
                    g.color = Color(layer.rgb)
                    g.fill(layer.bezierPath())
                }
                g.dispose()
                ImageIO.write(out,"png",File(root,"$name.png"))
                val rgb = render(out,n)
                var intersection = 0
                var union = 0
                var difference = 0L
                for (y in 0 until n) for (x in 0 until n) {
                    val a = target.getRGB(x,y)
                    val b = rgb.getRGB(x,y)
                    val actual = out.getRGB(x,y) ushr 24 >= 128
                    val expected = (a and 255) < 220
                    if (actual && expected) intersection++
                    if (actual || expected) union++
                    for (shift in 0..16 step 8) difference += abs((a shr shift and 255)-(b shr shift and 255))
                }
                fun export(extension: String, data: String) = File(root,"$name.$extension").apply { writeText(data) }.length()
                val errors = snap.layers.sumOf { layer ->
                    GeometryValidator.validateRings(layer.id,layer.name,layer.rings,raster.metadata.size)
                        .count { it.severity == IssueSeverity.ERROR }
                }
                val anchors = rings.sumOf { it.anchorCount }
                val row = listOf(n,kind,preset,snap.layers.size,rings.count { !it.hole },
                    rings.count { !it.hole && abs(signedArea(it.nodes.map(Point::vec))) <= 4 },
                    rings.count { it.hole },anchors,anchors,rings.sumOf { r -> r.segments.count { it.c1 != null } },
                    intersection.toDouble()/union,difference/(3.0*n*n),(result.segmentationNs+result.tracingNs)/1e6,
                    heap,export("svg",Svg.render(snap)),export("dxf",Dxf.render(snap)),errors)
                csv.appendText(row.joinToString(",")+"\n")
            }
        }
    }
}
