package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.edit.GeometryValidator
import dev.ghosticus.vectorlayers.core.edit.IssueSeverity
import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.awt.*
import java.awt.geom.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import java.util.BitSet
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.*
import kotlin.random.Random

/**
 * Phase IV corpus. Each case has a clean target drawn without antialiasing, so every connected
 * region of the design is known. Uses only API that existed before Phase IV: the same class can
 * run against an older core jar for a like-for-like baseline.
 */
internal class Case(
    val name: String, val background: Int?, val degrade: (BufferedImage) -> BufferedImage = { it },
    val mime: String = "image/png", val settings: (Settings) -> Settings = { it }, val draw: (Graphics2D) -> Unit
) {
    val size = 256

    fun paint(antialias: Boolean): BufferedImage {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        if (background != null) { g.color = Color(background); g.fillRect(0, 0, size, size) }
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
            if (antialias) RenderingHints.VALUE_ANTIALIAS_ON else RenderingHints.VALUE_ANTIALIAS_OFF)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        draw(g)
        g.dispose()
        return image
    }

    fun raster(): Raster {
        val input = degrade(paint(true))
        return Raster(Metadata(RasterSize(size, size), mime), input.getRGB(0, 0, size, size, null, 0, size))
    }
}

internal fun jpeg(quality: Float): (BufferedImage) -> BufferedImage = { image ->
    val rgb = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
    rgb.createGraphics().apply { drawImage(image, 0, 0, null); dispose() }
    val bytes = ByteArrayOutputStream()
    val writer = ImageIO.getImageWritersByFormatName("jpg").next()
    ImageIO.createImageOutputStream(bytes).use { out ->
        writer.output = out
        val p = writer.defaultWriteParam
        p.compressionMode = ImageWriteParam.MODE_EXPLICIT
        p.compressionQuality = quality
        writer.write(null, IIOImage(rgb, null, null), p)
    }
    writer.dispose()
    ImageIO.read(bytes.toByteArray().inputStream())
}

/** Per-pixel noise plus an optional left-to-right brightness drift, both in 8-bit levels. */
internal fun noise(amplitude: Int, drift: Int = 0): (BufferedImage) -> BufferedImage = { image ->
    val random = Random(41)
    val out = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until image.height) for (x in 0 until image.width) {
        val p = image.getRGB(x, y)
        val d = drift * x / image.width - drift / 2
        fun c(shift: Int) = ((p shr shift and 255) + d + random.nextInt(-amplitude, amplitude + 1)).coerceIn(0, 255) shl shift
        out.setRGB(x, y, (p and (255 shl 24)) or c(16) or c(8) or c(0))
    }
    out
}

internal fun resample(fraction: Double): (BufferedImage) -> BufferedImage = { image ->
    fun scaled(source: BufferedImage, n: Int) = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB).also {
        it.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            drawImage(source, 0, 0, n, n, null)
            dispose()
        }
    }
    scaled(scaled(image, (image.width * fraction).toInt()), image.width)
}

private fun star(cx: Double, cy: Double, outer: Double, inner: Double, points: Int) = Path2D.Double().apply {
    for (i in 0 until points * 2) {
        val r = if (i % 2 == 0) outer else inner
        val a = PI * i / points - PI / 2
        if (i == 0) moveTo(cx + r * cos(a), cy + r * sin(a)) else lineTo(cx + r * cos(a), cy + r * sin(a))
    }
    closePath()
}

private fun emblem(g: Graphics2D) {
    g.color = Color(0xe8b23a); g.fill(Ellipse2D.Double(40.0, 40.0, 176.0, 176.0))
    g.color = Color(0xb3261e); g.fill(Ellipse2D.Double(58.0, 58.0, 140.0, 140.0))
    g.color = Color(0xf7efe0); g.fill(star(128.0, 128.0, 60.0, 26.0, 5))
    g.color = Color(0x2f5fd0); g.fill(Ellipse2D.Double(114.0, 114.0, 28.0, 28.0))
}

private fun illustration(g: Graphics2D) {
    fun oval(c: Int, x: Double, y: Double, w: Double, h: Double) { g.color = Color(c); g.fill(Ellipse2D.Double(x, y, w, h)) }
    val ink = 0x231a17
    oval(ink, 40.0, 26.0, 60.0, 64.0); oval(ink, 156.0, 26.0, 60.0, 64.0)
    oval(0xc98a4b, 46.0, 32.0, 48.0, 52.0); oval(0xc98a4b, 162.0, 32.0, 48.0, 52.0)
    oval(0xe9b8a0, 57.0, 42.0, 26.0, 30.0); oval(0xe9b8a0, 173.0, 42.0, 26.0, 30.0)
    oval(ink, 34.0, 44.0, 188.0, 180.0); oval(0xc98a4b, 40.0, 50.0, 176.0, 168.0)
    oval(0xa96c34, 52.0, 158.0, 70.0, 44.0); oval(0xf0d9b5, 78.0, 128.0, 100.0, 82.0)
    for (x in listOf(78.0, 146.0)) {
        oval(ink, x, 88.0, 32.0, 38.0); oval(0xffffff, x + 4, 92.0, 24.0, 30.0)
        oval(0x3a6b35, x + 8, 98.0, 16.0, 20.0); oval(ink, x + 11, 102.0, 10.0, 13.0); oval(0xffffff, x + 12, 103.0, 4.0, 4.0)
    }
    oval(ink, 110.0, 136.0, 36.0, 24.0); oval(0xffffff, 118.0, 140.0, 8.0, 4.0)
    g.color = Color(ink)
    g.stroke = BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    g.draw(Line2D.Double(128.0, 158.0, 128.0, 174.0))
    g.draw(QuadCurve2D.Double(128.0, 174.0, 112.0, 192.0, 98.0, 178.0)); g.draw(QuadCurve2D.Double(128.0, 174.0, 144.0, 192.0, 158.0, 178.0))
    g.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    for (d in listOf(-8.0, 0.0, 8.0)) {
        g.draw(Line2D.Double(72.0, 162.0 + d, 48.0, 158.0 + 2 * d)); g.draw(Line2D.Double(184.0, 162.0 + d, 208.0, 158.0 + 2 * d))
    }
    oval(0xd0574f, 118.0, 184.0, 20.0, 14.0)
}

private fun curves(g: Graphics2D) {
    g.color = Color(0x18ab96); g.fill(Ellipse2D.Double(20.3, 20.7, 90.0, 90.0))
    g.color = Color(0x7b4bb3); g.fill(Ellipse2D.Double(130.0, 24.0, 104.0, 62.0))
    g.color = Color(0xe0602b); g.fill(RoundRectangle2D.Double(24.0, 140.0, 96.0, 84.0, 40.0, 40.0))
    g.color = Color(0x192849)
    g.fill(Path2D.Double().apply {
        moveTo(140.0, 200.0); curveTo(150.0, 110.0, 190.0, 250.0, 236.0, 120.0); lineTo(240.0, 180.0)
        curveTo(200.0, 260.0, 160.0, 160.0, 140.0, 236.0); closePath()
    })
}

private fun compound(g: Graphics2D) {
    g.color = Color(0x1f5f58)
    val ring = Area(Ellipse2D.Double(16.0, 16.0, 120.0, 120.0)).apply {
        subtract(Area(Ellipse2D.Double(36.0, 36.0, 80.0, 80.0))); add(Area(Ellipse2D.Double(56.0, 56.0, 40.0, 40.0)))
        subtract(Area(Ellipse2D.Double(68.0, 68.0, 16.0, 16.0)))
    }
    g.fill(ring)
    g.fill(Area(Rectangle(150, 20, 88, 100)).apply { for (y in 0..2) for (x in 0..2) subtract(Area(Rectangle(160 + 26 * x, 30 + 30 * y, 16, 20))) })
    g.color = Color(0xb3261e)
    g.fill(Area(star(76.0, 194.0, 54.0, 30.0, 8)).apply { subtract(Area(star(76.0, 194.0, 26.0, 12.0, 6))) })
    g.fill(Area(Polygon(intArrayOf(150, 240, 195), intArrayOf(230, 230, 140), 3)).apply { subtract(Area(Ellipse2D.Double(180.0, 188.0, 30.0, 30.0))) })
}

internal val corpus: List<Case> = listOf(
    Case("bg-white", 0xffffff, draw = ::emblem),
    Case("bg-black", 0x000000, draw = ::emblem),
    Case("bg-navy", 0x1b2a55, draw = ::emblem),
    Case("bg-transparent", null, draw = ::emblem),
    Case("bg-uneven", 0x6f8f7a, noise(5, 26), draw = ::emblem),
    Case("bg-similar", 0xd9d2c4, noise(2)) { g ->
        g.color = Color(0xf1ead9); g.fill(Ellipse2D.Double(40.0, 40.0, 176.0, 176.0))
        g.color = Color(0x5b3a24); g.fill(star(128.0, 128.0, 66.0, 30.0, 5))
        g.color = Color(0xd9d2c4); g.fill(Ellipse2D.Double(112.0, 112.0, 32.0, 32.0))
    },
    Case("bg-bleed", 0x2e7d9a) { g ->
        // The subject runs off two edges, so the background holds less than half of the border.
        g.color = Color(0xf2b544); g.fill(Rectangle(0, 190, 256, 66)); g.color = Color(0x5b3a24); g.fill(Rectangle(180, 40, 76, 216))
        g.color = Color(0xf7efe0); g.fill(Ellipse2D.Double(40.0, 30.0, 70.0, 70.0))
    },
    Case("jpeg-q75", 0xffffff, jpeg(.75f), "image/jpeg", draw = ::illustration),
    Case("jpeg-q35", 0xffffff, jpeg(.35f), "image/jpeg", draw = ::illustration),
    Case("jpeg-png", 0x3f7fbf, jpeg(.5f), draw = ::emblem),
    Case("noise", 0xffffff, noise(12), draw = ::illustration),
    Case("resampled", 0xffffff, resample(.6), draw = ::illustration),
    Case("antialiased", 0xffffff, draw = ::curves),
    Case("curves-dark", 0x14161c, draw = ::curves),
    Case("illustration", 0xffffff, draw = ::illustration),
    Case("compound", null, draw = ::compound),
    Case("corners", 0xffffff) { g ->
        g.color = Color(0x192849); g.fill(star(72.0, 72.0, 58.0, 18.0, 5)); g.fill(Polygon(intArrayOf(140, 240, 230), intArrayOf(20, 34, 110), 3))
        g.color = Color(0xb3261e); g.rotate(.3, 72.0, 190.0); g.fill(Rectangle(32, 150, 80, 80)); g.rotate(-.3, 72.0, 190.0)
        g.color = Color(0x2e7d32); g.fill(star(190.0, 186.0, 56.0, 34.0, 12))
    },
    Case("thin-lines", 0xffffff) { g ->
        g.color = Color(0x192849)
        for (i in 0 until 5) { g.stroke = BasicStroke(1f + i * .5f); g.draw(Line2D.Double(16.0, 20.5 + 14 * i, 240.0, 20.5 + 14 * i)) }
        g.color = Color(0xb3261e)
        for (i in 0 until 5) { g.stroke = BasicStroke(1f + i * .5f); g.draw(Line2D.Double(20.0 + 26 * i, 230.0, 90.0 + 26 * i, 100.0)) }
        g.color = Color(0x2f5fd0); g.stroke = BasicStroke(1.5f); g.draw(Ellipse2D.Double(180.0, 150.0, 60.0, 60.0))
    }
)

/** Isolated squares of exactly 1, 2, 4, 9 and 25 px on background, ink and a second color. */
internal fun speckled(n: Int = 96): Raster {
    val pixels = IntArray(n * n) { i -> val x = i % n; if (x in 32 until 64) 0xff2060c0.toInt() else 0xffffffff.toInt() }
    for ((k, area) in SPECK_AREAS.withIndex()) for (left in listOf(8, 44, 80)) {
        for (p in 0 until area) {
            val side = ceil(sqrt(area.toDouble())).toInt()
            pixels[(10 + 16 * k + p / side) * n + left + p % side] = if (left == 44) 0xffffe040.toInt() else 0xffc02020.toInt()
        }
    }
    return Raster(Metadata(RasterSize(n, n), "image/png"), pixels)
}
internal val SPECK_AREAS = listOf(1, 2, 4, 9, 25)

private fun near(a: Int, b: Int, limit: Int = 4800): Boolean {
    var d = 0
    for (s in 0..16 step 8) { val v = (a shr s and 255) - (b shr s and 255); d += v * v }
    return d <= limit
}

/** Four-connected components of equal values; entries are pixel lists, [skip] values are ignored. */
private fun components(values: IntArray, w: Int, skip: Int): List<List<Int>> {
    val seen = BitSet(values.size)
    return buildList {
        for (s in values.indices) if (!seen[s] && values[s] != skip) {
            val list = arrayListOf(s); seen.set(s); var h = 0
            while (h < list.size) {
                val i = list[h++]
                fun go(j: Int) { if (!seen[j] && values[j] == values[s]) { seen.set(j); list.add(j) } }
                if (i % w > 0) go(i - 1); if (i % w < w - 1) go(i + 1); if (i >= w) go(i - w); if (i + w < values.size) go(i + w)
            }
            add(list)
        }
    }
}

private fun draw(layers: List<Layer>, n: Int, background: Int?): BufferedImage {
    val out = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    if (background != null) { g.color = Color(background); g.fillRect(0, 0, n, n) }
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    for (layer in layers) { g.color = Color(layer.rgb); g.fill(layer.bezierPath()) }
    g.dispose()
    return out
}

/**
 * Args: output folder, then optional local images (never committed). Columns `unwanted` counts
 * components whose pixels mostly contradict the clean design; `kept` is the share of the design's
 * regions of three or more pixels still present in their color.
 */
fun main(args: Array<String>) {
    val root = File(args.first()).apply { mkdirs() }
    val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == MemoryType.HEAP }
    val csv = StringBuilder("case,preset,layers,shapes,holes,small,unwanted,regions,kept,nodes,background,iou,rgbMAE,ms,heapMiB,svgBytes,dxfBytes,errors\n")
    fun measure(name: String, raster: Raster, preset: Preset, case: Case?) {
        val (w, h) = raster.metadata.size
        val base = preset.settings()
        val settings = case?.settings?.invoke(base) ?: base
        Converter().convert(raster, settings)
        System.gc(); pools.forEach { it.resetPeakUsage() }
        val first = Converter().convert(raster, settings)
        val heap = pools.sumOf { it.peakUsage.used } / 1048576.0
        val ms = (listOf(first) + List(4) { Converter().convert(raster, settings) }).map { (it.segmentationNs + it.tracingNs) / 1e6 }.sorted()[2]
        val snap = first.original
        val rings = snap.layers.flatMap { it.rings }
        val labels = IntArray(w * h) { -1 }
        snap.layers.forEach { l -> for (i in labels.indices) if (l.mask[i]) labels[i] = l.rgb }
        val parts = components(labels, w, -1)
        var unwanted = ""; var regions = ""; var kept = ""; var iou = ""; var mae = ""; var removed = ""
        if (case != null) {
            val clean = case.paint(false)
            val truth = IntArray(w * h) { val p = clean.getRGB(it % w, it / w); if (p ushr 24 < 128) -1 else p and 0xffffff }
            // Background reached from the border is what automatic detection should remove.
            val outside = BitSet(w * h)
            for (part in components(IntArray(w * h) { if (truth[it] == (case.background ?: -1)) 0 else 1 }, w, 1))
                if (part.any { it % w == 0 || it % w == w - 1 || it < w || it >= w * h - w }) part.forEach(outside::set)
            // Antialiased pixels beside an edge may take either side's color.
            fun matches(i: Int): Boolean {
                val x = i % w; val y = i / w
                for (r in max(0, y - 1)..min(h - 1, y + 1)) for (c in max(0, x - 1)..min(w - 1, x + 1)) {
                    val t = truth[r * w + c]
                    if (t >= 0 && !outside[r * w + c] && near(t, labels[i])) return true
                }
                return false
            }
            unwanted = parts.count { p -> p.count(::matches) * 2 < p.size }.toString()
            val wanted = components(IntArray(w * h) { if (outside[it]) -1 else truth[it] }, w, -1).filter { it.size >= 3 }
            regions = wanted.size.toString()
            kept = "%.4f".format(wanted.count { p -> p.count { labels[it] >= 0 && near(labels[it], truth[it]) } * 2 >= p.size } / wanted.size.toDouble())
            val mask = BitSet(w * h).apply { set(0, w * h); andNot(outside); for (i in 0 until w * h) if (truth[i] < 0) clear(i) }
            val got = BitSet(w * h).apply { for (i in 0 until w * h) if (labels[i] >= 0) set(i) }
            val both = (mask.clone() as BitSet).apply { and(got) }.cardinality(); val either = (mask.clone() as BitSet).apply { or(got) }.cardinality()
            iou = "%.5f".format(both.toDouble() / either)
            val target = Case(case.name, case.background ?: 0xffffff, draw = case.draw).paint(true)
            val actual = draw(snap.layers, w, case.background ?: 0xffffff)
            var sum = 0L
            for (y in 0 until h) for (x in 0 until w) for (s in 0..16 step 8)
                sum += abs((target.getRGB(x, y) shr s and 255) - (actual.getRGB(x, y) shr s and 255))
            mae = "%.3f".format(sum / (3.0 * w * h))
            removed = snap.backgroundRgb?.toString(16)?.padStart(6, '0') ?: "none"
        }
        ImageIO.write(draw(snap.layers, max(w, h), 0xffffff), "png", File(root, "$name-$preset.png"))
        val svg = if (snap.layers.isEmpty()) "" else Svg.render(snap); val dxf = if (snap.layers.isEmpty()) "" else Dxf.render(snap)
        File(root, "$name-$preset.svg").writeText(svg); File(root, "$name-$preset.dxf").writeText(dxf)
        val errors = snap.layers.sumOf { l -> GeometryValidator.validateRings(l.id, l.name, l.rings, raster.metadata.size).count { it.severity == IssueSeverity.ERROR } }
        csv.append(listOf(name, preset, snap.layers.size, rings.count { !it.hole }, rings.count { it.hole }, parts.count { it.size <= 4 },
            unwanted, regions, kept, rings.sumOf { it.anchorCount }, removed, iou, mae, "%.2f".format(ms), "%.1f".format(heap), svg.length, dxf.length, errors).joinToString(",")).append('\n')
    }
    for (case in corpus) {
        val raster = case.raster()
        ImageIO.write(BufferedImage(case.size, case.size, BufferedImage.TYPE_INT_ARGB).also { b ->
            for (i in 0 until case.size * case.size) b.setRGB(i % case.size, i / case.size, raster[i]) }, "png", File(root, "${case.name}.png"))
        for (preset in Preset.entries) measure(case.name, raster, preset, case)
    }
    for (preset in Preset.entries) measure("specks", speckled(), preset, null)
    for (path in args.drop(1)) {
        val file = File(path); val image = ImageIO.read(file)
        val raster = Raster(Metadata(RasterSize(image.width, image.height), if (file.extension.lowercase() in setOf("jpg", "jpeg")) "image/jpeg" else "image/png"),
            image.getRGB(0, 0, image.width, image.height, null, 0, image.width))
        for (preset in Preset.entries) measure("local-" + file.nameWithoutExtension + "-" + file.extension, raster, preset, null)
    }
    File(root, "metrics.csv").writeText(csv.toString())
}
