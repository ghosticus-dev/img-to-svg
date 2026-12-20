package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.util.BitSet

/**
 * The filled exterior shape of the artwork: the union of every color mask
 * with all enclosed gaps filled. Only pixels four-connected to the image
 * border through non-artwork pixels remain outside, so eyes, shading
 * boundaries and enclosed holes never cut the backing. Disconnected objects
 * stay separate components.
 */
internal fun silhouette(masks: Collection<Mask>, size: RasterSize): BitSet {
    val w = size.width
    val h = size.height
    val n = w * h
    val artwork = BitSet(n)
    for (mask in masks) artwork.or(mask.bits)
    val outside = BitSet(n)
    val queue = IntArray(n)
    var end = 0
    fun enqueue(i: Int) {
        if (!artwork[i] && !outside[i]) {
            outside.set(i)
            queue[end++] = i
        }
    }
    for (x in 0 until w) {
        enqueue(x)
        enqueue((h - 1) * w + x)
    }
    for (y in 0 until h) {
        enqueue(y * w)
        enqueue(y * w + w - 1)
    }
    var head = 0
    while (head < end) {
        val i = queue[head++]
        val x = i % w
        if (x > 0) enqueue(i - 1)
        if (x < w - 1) enqueue(i + 1)
        if (i >= w) enqueue(i - w)
        if (i + w < n) enqueue(i + w)
    }
    return BitSet(n).apply {
        set(0, n)
        andNot(outside)
    }
}

/** The color that covers the longest share of the silhouette's exterior edge. */
internal fun exteriorColor(silhouette: BitSet, masks: Map<Int, Mask>, size: RasterSize): Int {
    val w = size.width
    val n = w * size.height
    val counts = HashMap<Int, Int>()
    var i = silhouette.nextSetBit(0)
    while (i >= 0) {
        val x = i % w
        val edge = x == 0 || x == w - 1 || i < w || i >= n - w ||
            !silhouette[i - 1] || !silhouette[i + 1] || !silhouette[i - w] || !silhouette[i + w]
        if (edge) {
            for ((rgb, mask) in masks) if (mask[i]) {
                counts.merge(rgb, 1, Int::plus)
                break
            }
        }
        i = silhouette.nextSetBit(i + 1)
    }
    return counts.entries.maxWithOrNull(compareBy<Map.Entry<Int, Int>> { it.value }.thenByDescending { it.key })?.key
        ?: masks.keys.first()
}
