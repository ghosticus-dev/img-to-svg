package dev.ghosticus.vectorlayers.core

import java.util.BitSet
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What a conversion would remove as background. [mask] holds the removed opaque pixels; [rgb] is
 * the background color, or null when nothing is removed by color. [tolerance] is the distance
 * actually used, which can be lower than requested to protect artwork of a similar color.
 */
class DetectedBackground(val rgb: Int?, val mask: BitSet, val tolerance: Double)

/** Above this requested tolerance automatic detection no longer protects similar artwork. */
const val PROTECTED_TOLERANCE = 10.0

/**
 * Finds the background exactly as [Palette] removes it, so front ends can preview it before
 * converting. Only pixels connected to the image border through background are removed; an
 * enclosed detail of the same color stays.
 */
fun detectBackground(image: Raster, settings: Settings): DetectedBackground {
    settings.region?.let { region ->
        // A region is judged by its own border, as if the image had been cropped.
        val part = detectBackground(image.cropped(region), settings.copy(region = null))
        return DetectedBackground(part.rgb, part.mask.placed(region, image.metadata.size), part.tolerance)
    }
    val rgb = when (settings.background) {
        Background.PRESERVE, Background.CANVAS -> null
        Background.MANUAL -> settings.manualRgb
        Background.AUTO -> if (settings.preset == Preset.REFERENCE) dominantBorderBin(image, settings)
            else return detectAdaptive(image, settings)
    } ?: return DetectedBackground(null, BitSet(), settings.backgroundTolerance)
    val color = Lab(rgb)
    val limit = settings.backgroundTolerance * settings.backgroundTolerance
    val mask = floodFromBorder(image, settings.alphaThreshold) { i ->
        val sample = image[i] and 0xffffff
        sample == rgb || limit > 0 && color.distance(Lab(sample)) <= limit
    }
    return DetectedBackground(rgb, mask, settings.backgroundTolerance)
}

private fun isBorder(i: Int, w: Int, n: Int) = i < w || i >= n-w || i % w == 0 || i % w == w-1

private inline fun floodFromBorder(image: Raster, alpha: Int, accept: (Int) -> Boolean): BitSet {
    val w = image.metadata.size.width
    val n = image.metadata.size.pixelCount.toInt()
    val mask = BitSet(n)
    val queue = IntArray(n)
    var end = 0
    // Visit through a single loop so the acceptance test is inlined once.
    var head = 0
    var next = 0
    while (true) {
        val from = if (head < end) queue[head++] else -1
        if (from < 0) {
            while (next < n && !isBorder(next, w, n)) next++
            if (next == n) break
        }
        for (side in 0 until if (from < 0) 1 else 4) {
            val i = when {
                from < 0 -> next++
                side == 0 -> if (from % w > 0) from-1 else continue
                side == 1 -> if (from % w < w-1) from+1 else continue
                side == 2 -> if (from >= w) from-w else continue
                else -> if (from+w < n) from+w else continue
            }
            if (mask[i] || image[i] ushr 24 < alpha || !accept(i)) continue
            mask.set(i)
            queue[end++] = i
        }
    }
    return mask
}

/** Reference rule: one coarse histogram bin must hold most of the border. */
private fun dominantBorderBin(image: Raster, settings: Settings): Int? {
    val w = image.metadata.size.width
    val n = image.metadata.size.pixelCount.toInt()
    val bins = arrayOfNulls<Bin>(32768)
    var perimeter = 0
    for (i in 0 until n) if (isBorder(i, w, n)) {
        perimeter++
        if (image[i] ushr 24 < settings.alphaThreshold) continue
        val rgb = image[i] and 0xffffff
        (bins[key(rgb)] ?: Bin().also { bins[key(rgb)] = it }).add(rgb)
    }
    return bins.filterNotNull().maxByOrNull { it.count }?.takeIf { it.count*2 > perimeter }?.color()?.rgb
}

// Border colors form a cluster rather than one exact value. A linear surface per channel follows
// uneven lighting, and the spread of the residuals measures noise.
private fun detectAdaptive(image: Raster, settings: Settings): DetectedBackground {
    val (w, h) = image.metadata.size
    val n = w*h
    val nothing = DetectedBackground(null, BitSet(), settings.backgroundTolerance)
    val border = (0 until n).filter { isBorder(it, w, n) }
    val opaque = border.filter { image[it] ushr 24 >= settings.alphaThreshold }
    if (opaque.isEmpty()) return nothing
    val labs = arrayOfNulls<Lab>(16384)
    fun lab(rgb: Int): Lab {
        val slot = (rgb*-1640531527) ushr 18
        return labs[slot]?.takeIf { it.rgb == rgb } ?: Lab(rgb).also { labs[slot] = it }
    }
    val samples = opaque.map { lab(image[it] and 0xffffff) }

    // Chain neighboring border pixels into clusters: a slow drift stays connected, an edge does not.
    val mode = opaque.groupingBy { key(image[it] and 0xffffff) }.eachCount().maxByOrNull { it.value }!!.key
    val start = opaque.indices.filter { key(samples[it].rgb) == mode }
    val center = Bin().apply { start.forEach { add(samples[it].rgb) } }.color()
    val reach = max(settings.backgroundTolerance, 4.0)
    var members = opaque.indices.filter { samples[it].distance(center) <= reach*reach }
    var surface = Surface.fit(members.map { opaque[it] }, members.map { samples[it] }, w, h)
    repeat(4) {
        val near = opaque.indices.filter { surface.distance(opaque[it], samples[it]) <= reach*.8 }
        if (near.size <= members.size) return@repeat
        members = near
        surface = Surface.fit(members.map { opaque[it] }, members.map { samples[it] }, w, h)
    }
    val share = members.size.toDouble()/border.size
    if (share <= .5) {
        // Artwork that runs off the canvas can cover most of the border. Accept a clear leader
        // that also owns at least two corners.
        val inside = members.toHashSet()
        val rest = opaque.indices.filter { it !in inside }.groupingBy { key(samples[it].rgb) }.eachCount()
        val runnerUp = rest.keys.maxOfOrNull { k -> // Neighboring bins belong to one shade.
            rest.entries.sumOf { (other, count) ->
                if (abs((k shr 10)-(other shr 10)) <= 1 && abs((k shr 5 and 31)-(other shr 5 and 31)) <= 1 &&
                    abs((k and 31)-(other and 31)) <= 1) count else 0
            }
        } ?: 0
        val held = members.mapTo(HashSet()) { opaque[it] }
        val corners = listOf(0, w-1, n-w, n-1).distinct().count { it in held }
        if (share < .35 || corners < 2 || members.size < runnerUp*1.5) return nothing
    }
    val color = Bin().apply { members.forEach { add(samples[it].rgb) } }.color()
    val noise = sqrt(members.sumOf { val d = surface.distance(opaque[it], samples[it]); d*d } / members.size)
    val requested = settings.backgroundTolerance
    if (requested == 0.0) {
        val mask = floodFromBorder(image, settings.alphaThreshold) { image[it] and 0xffffff == center.rgb }
        return DetectedBackground(center.rgb, mask, 0.0)
    }

    val raw = FloatArray(n) { i ->
        if (image[i] ushr 24 < settings.alphaThreshold) Float.MAX_VALUE else surface.distance(i, lab(image[i] and 0xffffff)).toFloat()
    }
    val smooth = FloatArray(n)
    val quiet = max(1.0, noise*2)
    for (i in 0 until n) if (raw[i] > quiet && raw[i] < reach*1.5) {
        var r = 0; var g = 0; var b = 0; var count = 0
        for (row in max(0, i/w-1)..min(h-1, i/w+1)) for (col in max(0, i%w-1)..min(w-1, i%w+1)) {
            val p = image[row*w+col]
            if (p ushr 24 < settings.alphaThreshold) continue
            r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255; count++
        }
        smooth[i] = surface.distance(i, lab((r/count shl 16) or (g/count shl 8) or b/count)).toFloat()
    } else smooth[i] = raw[i]
    val limit = if (requested > PROTECTED_TOLERANCE) requested else protect(smooth, w, requested, noise)
    val mask = floodFromBorder(image, settings.alphaThreshold) { i ->
        raw[i] <= limit || limit < requested && raw[i] <= max(requested, noise*3) && smooth[i] <= limit*.5
    }
    return DetectedBackground(color.rgb, mask, limit)
}

/**
 * Artwork close to the background forms a solid patch at one distance. Edge blends are too narrow
 * to fill a 3 x 3 window, and compression ringing breaks into pieces too small to count.
 * Returns a tolerance partway to the nearest such patch, or [requested] when there is none.
 */
private fun protect(distances: FloatArray, w: Int, requested: Double, noise: Double): Double {
    val n = distances.size
    val low = max(2.0, noise*3)
    val high = requested*1.25
    val solid = BooleanArray(n)
    for (i in w until n-w) {
        val d = distances[i]
        if (d < low || d >= high || i % w == 0 || i % w == w-1) continue
        var same = true
        for (row in -1..1) for (col in -1..1) if (abs(distances[i+row*w+col]-d) > .8) same = false
        solid[i] = same
    }
    val enough = max(48, n/1000)
    val queue = IntArray(n)
    var nearest = Double.MAX_VALUE
    for (start in w until n-w) if (solid[start]) {
        val level = distances[start]
        solid[start] = false
        queue[0] = start
        var end = 1
        var at = 0
        var sum = 0.0
        while (at < end) {
            val i = queue[at++]
            sum += distances[i]
            for (j in intArrayOf(i-1, i+1, i-w, i+w)) if (solid[j] && abs(distances[j]-level) < 1) {
                solid[j] = false
                queue[end++] = j
            }
        }
        if (end >= enough) nearest = min(nearest, sum/end)
    }
    return if (nearest == Double.MAX_VALUE) requested else min(requested, max(nearest*.6, noise*2))
}

/** Least-squares plane a + bx + cy for each OKLab channel. */
private class Surface(private val c: Array<DoubleArray>, private val w: Int, private val h: Int) {
    fun distance(i: Int, color: Lab): Double {
        val x = (i % w).toDouble()/w - .5
        val y = (i / w).toDouble()/h - .5
        val l = color.light - (c[0][0]+c[0][1]*x+c[0][2]*y)
        val a = color.red - (c[1][0]+c[1][1]*x+c[1][2]*y)
        val b = color.yellow - (c[2][0]+c[2][1]*x+c[2][2]*y)
        return 100*sqrt(l*l+a*a+b*b)
    }

    companion object {
        fun fit(at: List<Int>, colors: List<Lab>, w: Int, h: Int): Surface {
            val n = at.size.toDouble()
            val xs = DoubleArray(at.size) { (at[it] % w).toDouble()/w - .5 }
            val ys = DoubleArray(at.size) { (at[it] / w).toDouble()/h - .5 }
            val mx = xs.sum()/n
            val my = ys.sum()/n
            var xx = 0.0; var xy = 0.0; var yy = 0.0
            for (i in xs.indices) { xx += (xs[i]-mx)*(xs[i]-mx); xy += (xs[i]-mx)*(ys[i]-my); yy += (ys[i]-my)*(ys[i]-my) }
            val det = xx*yy-xy*xy
            // Border samples from one side only cannot fix both slopes.
            val sloped = det > 1e-4*n*n
            return Surface(Array(3) { channel ->
                fun value(i: Int) = when (channel) { 0 -> colors[i].light; 1 -> colors[i].red; else -> colors[i].yellow }
                val mean = colors.indices.sumOf(::value)/n
                var xv = 0.0; var yv = 0.0
                for (i in xs.indices) { xv += (xs[i]-mx)*(value(i)-mean); yv += (ys[i]-my)*(value(i)-mean) }
                val bx = if (sloped) (xv*yy-yv*xy)/det else 0.0
                val by = if (sloped) (yv*xx-xv*xy)/det else 0.0
                doubleArrayOf(mean-bx*mx-by*my, bx, by)
            }, w, h)
        }
    }
}
