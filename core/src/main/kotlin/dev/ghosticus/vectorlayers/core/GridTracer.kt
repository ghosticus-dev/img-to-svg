package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import kotlin.math.abs

private val dx = intArrayOf(1, 0, -1, 0)
private val dy = intArrayOf(0, 1, 0, -1)

private class Loop(val nodes: List<Point>) {
    val area2 = nodes.indices.sumOf { i ->
        val a = nodes[i]
        val b = nodes[(i + 1) % nodes.size]
        a.x.toLong()*b.y - b.x.toLong()*a.y
    }
    val left = nodes.minOf { it.x }
    val right = nodes.maxOf { it.x }
    val top = nodes.minOf { it.y }
    val bottom = nodes.maxOf { it.y }

    init { require(nodes.size >= 3 && area2 != 0L) { "Degenerate contour" } }

    fun contains(x: Double, y: Double): Boolean {
        if (x <= left || x >= right || y <= top || y >= bottom) return false
        var inside = false
        var a = nodes.last()
        for (b in nodes) {
            if ((a.y > y) != (b.y > y) && x < a.x + (y-a.y)*(b.x-a.x)/(b.y-a.y)) inside = !inside
            a = b
        }
        return inside
    }
}

object GridTracer : Tracer {
    override fun trace(size: RasterSize, mask: Mask, tolerance: Double, labels: ByteArray): List<Ring> {
        val w = size.width
        val h = size.height
        val stride = w + 1
        val used = ByteArray(stride * (h + 1))
        val loops = mutableListOf<Loop>()
        fun filled(x: Int, y: Int) = x in 0 until w && y in 0 until h && mask[y*w+x]
        // Follow exposed unit edges clockwise, keeping ink on the right.
        fun edge(x: Int, y: Int, d: Int) = when (d) {
            0 -> filled(x,y) && !filled(x,y-1)
            1 -> filled(x-1,y) && !filled(x,y)
            2 -> filled(x-1,y-1) && !filled(x-1,y)
            else -> filled(x,y-1) && !filled(x-1,y-1)
        }
        var budget = 500_000
        for (i in 0 until w*h) {
            if (!mask[i] || (i >= w && mask[i-w])) continue
            val start = i + i/w
            if (used[start].toInt() and 1 != 0) continue
            val stack = ArrayList<Point>()
            val positions = HashMap<Int, Int>()
            var vertex = start
            var d = 0
            do {
                val x = vertex % stride
                val y = vertex / stride
                val bit = 1 shl d
                check(used[vertex].toInt() and bit == 0) { "Boundary edge repeated" }
                used[vertex] = (used[vertex].toInt() or bit).toByte()
                positions[vertex] = stack.size
                stack.add(Point(x,y))
                require(--budget >= 0) { "Too many boundary edges" }
                vertex += dx[d] + stride*dy[d]
                // A pinched boundary revisits a grid vertex. Split there so
                // separate simple rings can touch without a figure-eight path.
                val at = positions[vertex]
                if (at != null) {
                    val part = stack.subList(at, stack.size)
                    loops.add(Loop(simplify(part, w, h, labels, tolerance)))
                    require(loops.size <= 5000) { "Too many contours in one layer" }
                    for (p in part) positions.remove(p.y*stride+p.x)
                    part.clear()
                }
                val next = (d + 1) % 4
                d = (0..2).map { (next-it+4)%4 }.firstOrNull {
                    edge(vertex%stride, vertex/stride, it)
                } ?: error("Open boundary")
            } while (vertex != start || d != 0)
            check(stack.isEmpty())
        }
        require(loops.isNotEmpty()) { "Empty color mask" }
        return loops.map { loop ->
            // Probe just inside an edge, away from any point contact.
            val a = loop.nodes[0]
            val b = loop.nodes[1]
            val side = if (loop.area2 > 0) 0.01 else -0.01
            val x = (a.x+b.x)*0.5 - (b.y-a.y).compareTo(0)*side
            val y = (a.y+b.y)*0.5 + (b.x-a.x).compareTo(0)*side
            var parent: Int? = null
            var best = Long.MAX_VALUE
            loops.forEachIndexed { index, other ->
                val area = abs(other.area2)
                if (area > abs(loop.area2) && area < best && other.contains(x,y)) {
                    parent = index
                    best = area
                }
            }
            val hole = loop.area2 < 0
            check(parent?.let { (loops[it].area2 < 0) != hole } ?: !hole) { "Invalid nesting" }
            Ring(loop.nodes, parent, hole)
        }
    }

    private fun simplify(points: List<Point>, w: Int, h: Int, labels: ByteArray, tolerance: Double): List<Point> {
        val n = points.size
        fun p(i: Int) = points[(i+n)%n]
        val drop = BooleanArray(n)
        // A vertical-horizontal-vertical stair fits in a 1x2 box. Restrict
        // chords to even rows so they cannot consume the same vertical edge.
        // Both sides must see the same two labels, including at junctions.
        if (tolerance >= 1 / kotlin.math.sqrt(5.0)) for (i in points.indices) {
            val a = p(i-1)
            val b = p(i)
            val c = p(i+1)
            val d = p(i+2)
            if (b.y % 2 != 0 || b.y != c.y || abs(d.y-a.y) != 2) continue
            val x = minOf(b.x,c.x)
            val y = b.y
            if (x == 0 || x+1 >= w || y == 0 || y >= h) continue
            val k = y*w+x
            if (labels[k-w-1] == labels[k-1] && labels[k-w+1] == labels[k+1] &&
                labels[k-w] != labels[k] &&
                setOf(labels[k-w],labels[k],labels[k-1],labels[k+1]).size == 2) {
                drop[i] = true
                drop[(i+1)%n] = true
            }
        }
        val kept = points.filterIndexed { i, _ -> !drop[i] }
        return frozen(kept.filterIndexed { i, b ->
            val a = kept[(i+kept.size-1)%kept.size]
            val c = kept[(i+1)%kept.size]
            (b.x-a.x)*(c.y-b.y) != (c.x-b.x)*(b.y-a.y)
        })
    }
}
