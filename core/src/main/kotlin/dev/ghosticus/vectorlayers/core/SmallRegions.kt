package dev.ghosticus.vectorlayers.core

import java.util.BitSet
import kotlin.math.max
import kotlin.math.min

/**
 * Colors the flat-interior palette missed. A narrow iris in a JPEG or a 1.5 px stroke has no flat
 * interior, so it would be painted with unrelated inks. A pixel counts as evidence when no palette
 * color matches it, it is not a blend of two colors nearby, and neighbors agree with it.
 */
internal fun unexplained(image: Raster, labels: IntArray, seeds: BitSet, colors: List<Int>, background: Int?, room: Int, compressed: Boolean): List<Int> {
    if (room <= 0 || colors.isEmpty()) return emptyList()
    val (w, h) = image.metadata.size
    val known = if (background == null) colors else colors + background
    val nearest = HashMap<Int, Int>()
    fun match(rgb: Int) = nearest.getOrPut(rgb) { known.indices.minBy { rgbDistance(known[it], rgb) } }
    val evidence = ArrayList<Int>()
    val present = BooleanArray(known.size)
    for (i in labels.indices) {
        val rgb = labels[i]
        if (rgb < 0 || (!compressed && seeds[i]) || rgbDistance(known[match(rgb)], rgb) < 2500) continue
        val x = i % w
        val y = i / w
        if (x == 0 || y == 0 || x == w-1 || y == h-1) continue
        // Compression bleeds color along strong edges in bands one or two pixels wide. Require a
        // small solid patch, or a ridge with the same color on both sides, which a band is not.
        val solid = alike(image, i, w) >= 6
        // JPEG variation can split a solid accent across several underpopulated palette bins.
        if (seeds[i] && !solid) continue
        if (!solid && !ridge(image, i, w)) continue
        present.fill(false)
        if (background != null) present[known.lastIndex] = true
        for (row in max(0, y-3)..min(h-1, y+3)) for (col in max(0, x-3)..min(w-1, x+3)) {
            val j = row*w+col
            if (labels[j] >= 0) { val k = match(labels[j]); if (rgbDistance(known[k], labels[j]) < 900) present[k] = true }
        }
        // A muted accent can fall inside the normal edge tolerance. Only
        // tighten it for solid JPEG patches, never for isolated fringe pixels.
        var blend = false
        for (a in known.indices) if (present[a]) for (b in a+1 until known.size)
            if (present[b] && !blend) blend = nearMix(rgb, known[a], known[b], if (compressed && solid) 600 else 1500)
        // A faint stroke can be partial coverage of an ink whose solid areas are elsewhere.
        if (!solid && background != null && !blend) blend = colors.any { nearMix(rgb, background, it) }
        if (!blend) evidence.add(rgb)
    }
    val found = ArrayList<Int>()
    var left: List<Int> = evidence
    while (found.size < room && left.size >= MIN_EVIDENCE) {
        val mode = left.groupingBy { key(it) }.eachCount().maxByOrNull { it.value }!!.key
        var center = Bin().apply { left.forEach { if (key(it) == mode) add(it) } }.color().rgb
        repeat(3) { center = Bin().apply { left.forEach { if (rgbDistance(it, center) < 1600) add(it) } }.takeIf { it.count > 0 }?.color()?.rgb ?: center }
        val support = left.count { rgbDistance(it, center) < 1600 }
        if (support >= MIN_EVIDENCE && (known + found).none { rgbDistance(it, center) < 2500 }) found.add(center)
        left = left.filter { rgbDistance(it, center) >= 3600 && key(it) != mode }
    }
    return found.filter { rgb -> background == null || (colors + found).none { it != rgb && nearMix(rgb, background, it, if (compressed) 600 else 1500) } }
}
private const val MIN_EVIDENCE = 12

/** Neighbors out of eight whose source color is close to pixel [i], which must not lie on the edge. */
internal fun alike(image: Raster, i: Int, w: Int): Int {
    var count = 0
    for (row in -1..1) for (col in -1..1)
        if ((row != 0 || col != 0) && rgbDistance(image[i+row*w+col] and 0xffffff, image[i] and 0xffffff) < 1200) count++
    return count
}

/** True where [i] is the crest of a stroke at most three pixels wide over one surrounding color. */
internal fun ridge(image: Raster, i: Int, w: Int): Boolean {
    val n = image.metadata.size.pixelCount.toInt()
    val x = i % w
    if (x < 2 || x >= w-2 || i < 2*w || i >= n-2*w) return false
    val rgb = image[i] and 0xffffff
    for (step in intArrayOf(1, w, w+1, w-1)) {
        val a = image[i-2*step] and 0xffffff
        val b = image[i+2*step] and 0xffffff
        if (image[i-2*step] ushr 24 < 255 || image[i+2*step] ushr 24 < 255 || rgbDistance(a, b) > 900) continue
        val strength = rgbDistance(rgb, a)
        if (strength < 2500) continue
        if (strength >= rgbDistance(image[i-step] and 0xffffff, a)*.98 && strength >= rgbDistance(image[i+step] and 0xffffff, a)*.98) return true
    }
    return false
}

/** The color whose blend with [background] best explains a pixel, or -1 when it covers under 30%. */
internal fun coveringInk(rgb: Int, background: Int, colors: List<Lab>, among: (Int) -> Boolean): Int {
    var best = -1
    var residual = Double.MAX_VALUE
    var coverage = 0.0
    for (k in colors.indices) if (among(k)) {
        val length = rgbDistance(colors[k].rgb, background).toDouble()
        if (length < 2500) continue
        val near = rgbDistance(rgb, background).toDouble()
        val t = ((near+length-rgbDistance(rgb, colors[k].rgb))/(2*length)).coerceIn(0.0, 1.0)
        val off = near-2*t*(near+length-rgbDistance(rgb, colors[k].rgb))/2+t*t*length
        if (off < residual) { residual = off; best = k; coverage = t }
    }
    return if (coverage >= .3) best else -1
}

/**
 * One-pixel diagonal strokes touch only at corners and would trace as a row of separate squares.
 * Joins such steps by giving the ink whichever cell beside the corner holds more of its color.
 * Only line-like runs qualify; isolated pairs, checkerboards and broad areas stay as they are.
 */
internal fun bridgeHairlines(labels: IntArray, w: Int, colors: List<Int>, image: Raster, background: Int? = null) {
    val h = labels.size/w
    val before = labels.copyOf()
    fun degree(i: Int, ink: Int): Int {
        var count = 0
        for (row in max(0, i/w-1)..min(h-1, i/w+1)) for (col in max(0, i%w-1)..min(w-1, i%w+1))
            if (row*w+col != i && before[row*w+col] == ink) count++
        return count
    }
    // The run carries on past [i] without turning back beside [from], as at a checkerboard corner.
    fun continues(i: Int, from: Int, ink: Int): Boolean {
        val dx = i%w-from%w
        val dy = i/w-from/w
        return (-1..1).any { row -> (-1..1).any { col ->
            val x = i%w+col
            val y = i/w+row
            col*dx+row*dy > 0 && x in 0 until w && y in 0 until h && before[y*w+x] == ink
        } }
    }
    for (y in 0 until h-1) for (x in 0 until w-1) for (flip in 0..1) {
        val a = y*w+x+flip
        val b = (y+1)*w+x+1-flip
        val ink = before[a]
        val p = y*w+x+1-flip
        val q = (y+1)*w+x+flip
        if (ink < 0 || before[b] != ink || labels[p] == ink || labels[q] == ink) continue
        fun pull(i: Int): Double {
            val rgb = image[i] and 0xffffff
            val other = colors.getOrNull(before[i]) ?: return if (image[i] ushr 24 in 1..254) (image[i] ushr 24)/255.0 else
                0.5-.5*rgbDistance(rgb, colors[ink])/195075.0
            val length = rgbDistance(other, colors[ink]).toDouble()
            return if (length == 0.0) 0.0 else (rgbDistance(rgb, other)+length-rgbDistance(rgb, colors[ink]))/(2*length)
        }
        val degreeMax = max(degree(a, ink), degree(b, ink))
        // Antialiasing can give the crest a third neighbor. Require continuation
        // in both directions and never overwrite another ink in this case.
        val line = when {
            degreeMax <= 2 -> continues(a, b, ink) || continues(b, a, ink)
            degreeMax == 3 && labels[p] < 0 && labels[q] < 0 &&
                background != null && (nearMix(image[p] and 0xffffff, background, colors[ink]) ||
                    nearMix(image[q] and 0xffffff, background, colors[ink])) ->
                continues(a, b, ink) && continues(b, a, ink)
            else -> false
        }
        if (line) labels[if (pull(p) >= pull(q)) p else q] = ink
    }
}

/**
 * Applies Minimum Feature Size. The threshold is the area in source pixels of a four-connected
 * region of one color: every region smaller than [minimum] is removed, on every layer, before
 * tracing, so the backing silhouette is built from the filtered result too.
 *
 * A removed region takes the color it touches most, so no hole opens inside artwork; one that
 * touches only background becomes background. Enclosed gaps below the threshold are filled in the
 * same way. A [minimum] of 1 disables the filter. Smallest regions go first and merges are
 * re-measured, so fragments that together form a large enough feature are kept.
 */
internal fun enforceMinimum(labels: IntArray, w: Int, queue: IntArray, colors: List<Int>, minimum: Int) {
    if (minimum <= 1) return
    val votes = IntArray(colors.size+1)
    val seen = BitSet(labels.size)
    // Merging never creates a small region that lacks one of the original starts, so later passes
    // revisit only those and the cost does not grow with the threshold.
    var starts = IntArray(0)
    var size = 0
    while (size < minimum) {
        var changed = false
        var smallest = Int.MAX_VALUE
        val pending = ArrayList<Int>()
        seen.clear()
        for (index in 0 until if (size == 0) labels.size else starts.size) {
            val start = if (size == 0) index else starts[index]
            if (seen[start]) continue
            val ink = labels[start]
            var head = 0
            var end = 1
            var edge = false
            queue[0] = start
            seen.set(start)
            votes.fill(0)
            while (head < end) {
                val i = queue[head++]
                if (isEdge(i, w, labels.size)) edge = true
                neighbors(i, w, labels.size) { j ->
                    if (labels[j] != ink) votes[labels[j]+1]++
                    else if (!seen[j]) { seen.set(j); queue[end++] = j }
                }
            }
            if (end >= minimum || end == labels.size || ink < 0 && edge) continue
            pending.add(start)
            if (end > size) { smallest = min(smallest, end); continue }
            // Contact length decides; similar color breaks ties. Background is only a last
            // resort for a speck that artwork surrounds on more than half of its outline.
            val inks = votes.sum()-votes[0]
            val fill = if (inks == 0 || votes[0] > inks) -1 else colors.indices.filter { votes[it+1] > 0 }
                .maxWith(compareBy<Int> { votes[it+1] }.thenByDescending { if (ink < 0) 0 else rgbDistance(colors[it], colors[ink]) })
            for (k in 0 until end) labels[queue[k]] = fill
            changed = true
        }
        starts = pending.toIntArray()
        if (!changed) { if (smallest == Int.MAX_VALUE) return; size = smallest }
    }
}

private fun isEdge(i: Int, w: Int, n: Int) = i < w || i >= n-w || i % w == 0 || i % w == w-1
