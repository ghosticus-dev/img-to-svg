package dev.ghosticus.vectorlayers.core

import java.util.BitSet

// Work on one partition. A reassignment simultaneously removes and adds a pixel.
internal fun refine(
    labels: IntArray, w: Int, queue: IntArray, colors: List<Int>, settings: Settings, image: Raster
) {
    val clean = settings.preset == Preset.CLEAN
    val detailed = settings.preset == Preset.DETAILED
    val limit = when {
        clean -> 90
        detailed -> 10
        else -> 36
    }
    val similar = if (clean) 6800 else if (detailed) 1900 else 3900
    val votes = IntArray(colors.size + 1)
    // A local consensus can join interrupted shading. Never smooth across
    // transparency, or replace a strongly contrasting stroke with a fill.
    repeat(if (clean) 4 else if (detailed) 1 else 2) {
        labels.copyInto(queue)
        for (i in w until labels.size-w) {
            val ink = queue[i]
            if (ink < 0 || i%w == 0 || i%w == w-1) continue
            votes.fill(0)
            for (row in -1..1) for (col in -1..1) {
                val other = queue[i+row*w+col]
                if (other >= 0 && other != ink && ++votes[other+1] == 5 &&
                    rgbDistance(colors[ink],colors[other]) < similar) labels[i] = other
            }
        }
    }
    // A first pass may join neighboring islands or expose an edge sliver.
    repeat(2) {
        val seen = BitSet(labels.size)
        for (start in labels.indices) {
            val ink = labels[start]
            if (ink < 0 || seen[start]) continue
            var end = 1
            var head = 0
            votes.fill(0)
            queue[0] = start
            seen.set(start)
            var supported = 0
            var exact = 0
            var interior = 0
            while (head < end) {
                val i = queue[head++]
                var degree = 0
                fun visit(j: Int) {
                    if (labels[j] == ink) {
                        degree++
                        if (!seen[j]) {
                            seen.set(j)
                            queue[end++] = j
                        }
                    } else votes[labels[j]+1]++
                }
                if (i%w != 0) visit(i-1)
                if (i%w != w-1) visit(i+1)
                if (i >= w) visit(i-w)
                if (i+w < labels.size) visit(i+w)
                if (degree == 4) interior++
                val residual = rgbDistance(image[i] and 0xffffff, colors[ink])
                if (residual < 900) supported++
                if (residual < 100) exact++
            }
            val shadeLimit = if (detailed) limit else if (clean) 300 else 180
            if (end > maxOf(shadeLimit, settings.minPixels) || end == labels.size) continue
            val dominant = votes.indices.maxBy { votes[it] } - 1
            val neighbor = colors.indices.filter { votes[it+1] > 0 }.minByOrNull {
                rgbDistance(colors[it],colors[ink])
            }
            val other = if (neighbor != null && rgbDistance(colors[neighbor],colors[ink]) < similar)
                neighbor else dominant
            val contrast = if (other < 0) Int.MAX_VALUE else rgbDistance(colors[ink],colors[other])
            val weak = supported * 2 < end
            val mixedEdge = votes.count { it > 0 } > 1
            // Near the silhouette, a pale remnant can be a blend of the removed
            // background and dark ink. An enclosed high-contrast glint is protected.
            val speck = mixedEdge && interior == 0 && end <= maxOf(if (detailed) 3 else 12,settings.minPixels) &&
                (weak || votes[0] > 0 || end <= 2 && supported < end)
            // Merge ambiguous patches when the source scarcely favors the
            // assigned shade over a nearby, continuous fill.
            val ambiguous = contrast < similar && end <= shadeLimit && (0 until end).sumOf {
                val pixel = image[queue[it]] and 0xffffff
                (rgbDistance(pixel,colors[other])-rgbDistance(pixel,colors[ink])).toLong()
            } < end * contrast * (if (clean) 0.65 else 0.35)
            val dither = end <= limit && contrast < similar && (interior*4 < end || weak || clean || end <= 8)
            val isolatedNoise = end <= 2 && exact == 0 && (weak || mixedEdge || contrast < 18000)
            val fringe = end < 12 && votes[0] > 0 && weak && interior < 2
            // A blend can match a real ink elsewhere almost exactly. At a
            // junction check the local color segment before keeping a dot.
            val blend = end == 1 && mixedEdge && !detailed && dominant >= 0 &&
                colors.indices.any { j ->
                    j != dominant && votes[j+1] > 0 &&
                        nearMix(image[start] and 0xffffff,colors[dominant],colors[j])
                }
            if (speck || dither || ambiguous || isolatedNoise || fringe || blend) {
                val fill = if (blend || fringe || end <= 2 && weak) dominant else other
                for (k in 0 until end) labels[queue[k]] = fill
            }
        }
    }
}

private fun nearMix(pixel: Int, a: Int, b: Int): Boolean {
    // Project the sample onto the line between the two adjacent fills.
    val aa = rgbDistance(pixel,a).toDouble()
    val bb = rgbDistance(pixel,b).toDouble()
    val length2 = rgbDistance(a,b).toDouble()
    if (length2 < 2500) return false
    val t = (aa+length2-bb)/(2*length2)
    return t in 0.10..0.90 && aa-t*t*length2 < 1500
}
