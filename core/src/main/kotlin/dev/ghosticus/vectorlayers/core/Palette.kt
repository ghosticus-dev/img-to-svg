package dev.ghosticus.vectorlayers.core

import java.util.BitSet
import kotlin.math.pow

private val linear = DoubleArray(256) {
    val c = it / 255.0
    if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
}

// Squared Euclidean distance in OKLab, with lightness scaled to 0..100.
private class Color(val rgb: Int) {
    private val r = linear[rgb shr 16]
    private val g = linear[rgb shr 8 and 255]
    private val b = linear[rgb and 255]
    private val l = Math.cbrt(.4122214708*r + .5363325363*g + .0514459929*b)
    private val m = Math.cbrt(.2119034982*r + .6806995451*g + .1073969566*b)
    private val s = Math.cbrt(.0883024619*r + .2817188376*g + .6299787005*b)
    private val light = .2104542553*l + .793617785*m - .0040720468*s
    private val red = 1.9779984951*l - 2.428592205*m + .4505937099*s
    private val yellow = .0259040371*l + .7827717662*m - .808675766*s
    val brightness = r + g + b
    fun distance(other: Color): Double {
        val x = light - other.light
        val y = red - other.red
        val z = yellow - other.yellow
        return 10000 * (x*x + y*y + z*z)
    }
}

private fun key(rgb: Int) =
    ((rgb shr 9) and 0x7c00) or ((rgb shr 6) and 0x3e0) or ((rgb shr 3) and 31)

internal fun rgbDistance(a: Int, b: Int): Int {
    val r = (a shr 16) - (b shr 16)
    val g = (a shr 8 and 255) - (b shr 8 and 255)
    val blue = (a and 255) - (b and 255)
    return r*r + g*g + blue*blue
}

private class Bin {
    var count = 0
    var flat = 0
    var isolatedAccent = false
    private var r = 0
    private var g = 0
    private var b = 0
    fun add(rgb: Int) {
        count++
        r += rgb shr 16
        g += rgb shr 8 and 255
        b += rgb and 255
    }
    fun color(): Color {
        fun avg(sum: Int) = (sum + count / 2) / count
        return Color((avg(r) shl 16) or (avg(g) shl 8) or avg(b))
    }
}

private inline fun neighbors(i: Int, width: Int, n: Int, visit: (Int) -> Unit) {
    if (i % width > 0) visit(i - 1)
    if (i % width < width - 1) visit(i + 1)
    if (i >= width) visit(i - width)
    if (i + width < n) visit(i + width)
}

internal data class RasterProfile(val small: Boolean, val noisy: Boolean, val compressed: Boolean)

// Sample horizontal differences in otherwise quiet neighborhoods. Compare
// eight-pixel seams with the interior to detect re-encoded JPEGs in PNGs.
internal fun profile(image: Raster): RasterProfile {
    val (w,h) = image.metadata.size
    var quiet = 0
    var varied = 0
    var seams = 0
    var blocks = 0
    for (y in 0 until h step maxOf(1,h/128)) for (x in 1 until w) {
        val i = y*w+x
        if (image[i] ushr 24 != 255 || image[i-1] ushr 24 != 255) continue
        val d = rgbDistance(image[i] and 0xffffff,image[i-1] and 0xffffff)
        if (d > 1200) continue
        quiet++
        if (d >= 9) varied++
        if (x%8 == 0) {
            blocks++
            if (d >= 9) seams++
        }
    }
    val noisy = varied > 12 && varied*12 > quiet
    val compressed = image.metadata.mime.equals("image/jpeg",true) ||
        (seams > 8 && seams.toLong()*quiet > 2L*blocks*varied)
    return RasterProfile(maxOf(w,h) <= 256,noisy,compressed)
}

object Palette : Segmenter {
    override fun separate(image: Raster, settings: Settings): Separation {
        val size = image.metadata.size
        val w = size.width
        val n = size.pixelCount.toInt()
        val quality = if (settings.preset == Preset.REFERENCE) null else profile(image)
        val degraded = quality != null && (quality.noisy || quality.compressed)
        val labels = IntArray(n) { i ->
            if (image[i] ushr 24 < settings.alphaThreshold) -1 else image[i] and 0xffffff
        }
        fun border(i: Int) = i < w || i >= n-w || i % w == 0 || i % w == w-1
        val bins = arrayOfNulls<Bin>(32768)
        fun add(rgb: Int): Bin {
            val k = key(rgb)
            val bin = bins[k] ?: Bin().also { bins[k] = it }
            bin.add(rgb)
            return bin
        }
        var perimeter = 0
        for (i in labels.indices) if (border(i)) {
            perimeter++
            if (labels[i] >= 0) add(labels[i])
        }
        val dominant = bins.filterNotNull().maxByOrNull { it.count }
        val background = when (settings.background) {
            Background.PRESERVE, Background.CANVAS -> null
            Background.MANUAL -> Color(settings.manualRgb)
            Background.AUTO -> dominant?.takeIf { it.count * 2 > perimeter }?.color()
        }
        val queue = IntArray(n)
        if (background != null) {
            var end = 0
            val tolerance = settings.backgroundTolerance
            fun enqueue(i: Int) {
                val rgb = labels[i]
                if (rgb >= 0 && (rgb == background.rgb ||
                        tolerance > 0 && background.distance(Color(rgb)) <= tolerance*tolerance)) {
                    labels[i] = -1
                    queue[end++] = i
                }
            }
            for (i in labels.indices) if (border(i)) enqueue(i)
            var head = 0
            while (head < end) neighbors(queue[head++], w, n, ::enqueue)
        }

        // Favor samples from flat interiors. Also accept isolated, contrasting
        // dots surrounded by a single color, and thin lines with equal neighbors.
        bins.fill(null)
        val seeds = BitSet(n)
        for (i in labels.indices) {
            val rgb = labels[i]
            if (rgb < 0) continue
            val bin = add(rgb)
            var same = 0
            var total = 0
            var uniform = true
            var last = -2
            neighbors(i, w, n) { j ->
                val other = labels[j]
                if (other >= 0 && rgbDistance(other,rgb) <= 625) same++
                if (last != -2 && other != last) uniform = false
                last = other
                total++
            }
            val thin = quality != null && !degraded && same == 2 &&
                i >= w && i+w < n && i%w > 0 && i%w < w-1 &&
                ((labels[i-1] == rgb && labels[i+1] == rgb && labels[i-w] == labels[i+w]) ||
                    (labels[i-w] == rgb && labels[i+w] == rgb && labels[i-1] == labels[i+1]))
            if (same == total || (quality == null && same >= 2 && n <= 4096) ||
                (uniform && same == 0) || (same >= 2 && total < 4) || thin) {
                if (quality != null && uniform && last < 0) bin.isolatedAccent = true
                if (uniform && last >= 0 && rgbDistance(rgb,last) > 30000)
                    bin.isolatedAccent = true
                bin.flat++
                seeds.set(i)
            }
        }
        val ranked = bins.filterNotNull().sortedWith(compareByDescending<Bin> { it.flat }.thenByDescending { it.count })
        val colors = mutableListOf<Color>()
        val distance = settings.colorTolerance * settings.colorTolerance
        for (bin in ranked) {
            if (colors.size == settings.maxColors) break
            val required = when {
                quality == null -> minOf(6,n/5000)
                degraded && quality.small -> if (settings.preset == Preset.DETAILED) 2 else 4
                else -> maxOf(1,minOf(6,n/5000))
            }
            if (bin.flat < required && colors.isNotEmpty() && settings.colorTolerance > 0) {
                if (settings.preset == Preset.REFERENCE) break
                if (!bin.isolatedAccent) continue
            }
            val color = bin.color()
            if (colors.none { it.distance(color) <= distance || rgbDistance(it.rgb,color.rgb) < distance*40 }) colors.add(color)
        }
        val lookup = IntArray(bins.size) { k ->
            val sample = bins[k]?.color()
            if (sample == null) -1 else colors.indices.minBy { colors[it].distance(sample) }
        }
        for (i in labels.indices) if (labels[i] >= 0) labels[i] = lookup[key(labels[i])]
        val darkest = colors.indices.minByOrNull { colors[it].brightness } ?: return Separation(background?.rgb, emptyMap())
        // Mixed edge samples often match unrelated inks elsewhere in the
        // illustration. Reclassify against nearby interior samples only.
        for (i in labels.indices) {
            if (labels[i] < 0 || seeds[i]) continue
            val rgb = image[i] and 0xffffff
            val x = i % w
            val y = i / w
            var best = Int.MAX_VALUE
            var choice = labels[i]
            for (row in maxOf(0,y-3)..minOf(size.height-1,y+3)) {
                for (col in maxOf(0,x-3)..minOf(w-1,x+3)) {
                    val j = row*w+col
                    if (!seeds[j]) continue
                    val candidate = labels[j]
                    val cost = rgbDistance(rgb,colors[candidate].rgb) +
                        32*((row-y)*(row-y)+(col-x)*(col-x))
                    if (cost < best) {
                        best = cost
                        choice = candidate
                    }
                }
            }
            // A one-pixel ink line may have no interior sample of its own.
            // Allow the darkest ink to compete where both sides are lighter.
            val darkCost = rgbDistance(rgb,colors[darkest].rgb)
            if (best < Int.MAX_VALUE && darkCost < best && darkCost < 30000) {
                choice = darkest
                best = darkCost
            }
            if (quality != null && background != null && settings.background == Background.AUTO &&
                best == Int.MAX_VALUE && nearMix(rgb,background.rgb,colors[darkest].rgb)) {
                // A resampled hairline can have no fully covered sample.
                val strength = rgbDistance(rgb,background.rgb)
                fun signal(j: Int) = rgbDistance(image[j] and 0xffffff,background.rgb)
                var strongest = 0
                neighbors(i,w,n) { j -> strongest = maxOf(strongest,signal(j)) }
                // A faint stroke can straddle two rows. Keep comparable samples
                // on its crest, excluding the shoulders of much darker pixels.
                fun crest(step: Int): Boolean {
                    val a = signal(i-step)
                    val b = signal(i+step)
                    return minOf(a,b)*2 < strength && maxOf(a,b) <= strength*1.35
                }
                val ridge = strength*4 >= strongest && strength*6 >= darkCost &&
                    ((x > 0 && x+1 < w && crest(1)) || (y > 0 && y+1 < size.height && crest(w)))
                labels[i] = if (strength >= darkCost || strength > strongest || ridge) darkest else -2
                continue
            }
            if (background != null && settings.background == Background.AUTO && best < Int.MAX_VALUE) {
                neighbors(i,w,n) { j ->
                    if (labels[j] == -1 && image[j] ushr 24 >= settings.alphaThreshold &&
                        rgbDistance(rgb,background.rgb) < best) choice = -2
                }
            }
            if (best < Int.MAX_VALUE && (choice < 0 ||
                    rgbDistance(rgb,colors[labels[i]].rgb) > 225 || (best < 48000 && n > 4096))) labels[i] = choice
        }
        for (i in labels.indices) if (labels[i] == -2) labels[i] = -1
        if (settings.preset != Preset.REFERENCE) {
            refine(labels, w, queue, colors.map { it.rgb }, settings, image, requireNotNull(quality), background?.rgb)
        } else if (settings.minPixels > 1) {
            // Remove dithering between similar inks without blurring contrasting boundaries.
            val votes = IntArray(colors.size)
            labels.copyInto(queue)
            for (i in labels.indices) {
                val ink = queue[i]
                if (ink < 0 || i < w || i >= n-w || i % w == 0 || i % w == w-1) continue
                votes.fill(0)
                for (row in -1..1) for (col in -1..1) {
                    val other = queue[i+row*w+col]
                    if (other >= 0 && other != ink && ++votes[other] == 5 &&
                        rgbDistance(colors[ink].rgb,colors[other].rgb) < distance*100) labels[i] = other
                }
            }
            clean(labels, w, queue, settings.minPixels, colors.size)
        }
        val masks = List(colors.size) { BitSet(n) }
        labels.forEachIndexed { i, label -> if (label >= 0) masks[label].set(i) }
        val layers = colors.indices.filter { !masks[it].isEmpty }.associate {
            colors[it].rgb to Mask(masks[it])
        }
        return Separation(background?.rgb, layers)
    }

    private fun clean(labels: IntArray, w: Int, queue: IntArray, minimum: Int, count: Int) {
        val seen = BitSet(labels.size)
        val votes = IntArray(count + 1)
        for (start in labels.indices) {
            val label = labels[start]
            if (label < 0 || seen[start]) continue
            var head = 0
            var end = 1
            queue[0] = start
            seen.set(start)
            votes.fill(0)
            while (head < end) neighbors(queue[head++], w, labels.size) { j ->
                if (labels[j] != label) votes[labels[j]+1]++
                else if (!seen[j]) {
                    seen.set(j)
                    queue[end++] = j
                }
            }
            if (end < minimum && end < labels.size) {
                val replacement = votes.indices.maxBy { votes[it] } - 1
                for (i in 0 until end) labels[queue[i]] = replacement
            }
        }
    }
}
