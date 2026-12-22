package dev.ghosticus.vectorlayers.core

/**
 * Receives drawing commands for a path filled by the non-zero winding rule. Each platform adapts its own path
 * type (android.graphics.Path, a Compose Path, Skia or Java2D) with a few lines.
 */
interface PathSink {
    fun moveTo(x: Double, y: Double)
    fun lineTo(x: Double, y: Double)
    fun cubicTo(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double)
    fun close()
}

/**
 * Walks ring geometry: fitted rings as their line and cubic Bézier segments, grid (Reference)
 * rings as their polygons. Every exterior is wound one way and every hole the other, so the
 * non-zero rule fills the union of the shapes even where two shapes of a layer overlap.
 */
object PathGeometry {
    fun emit(rings: List<Ring>, sink: PathSink) {
        for (source in rings) {
            val ring = oriented(source)
            if (ring.segments.isEmpty()) {
                ring.nodes.forEachIndexed { i, p ->
                    if (i == 0) sink.moveTo(p.x.toDouble(), p.y.toDouble()) else sink.lineTo(p.x.toDouble(), p.y.toDouble())
                }
            } else {
                val start = ring.segments.first().a
                sink.moveTo(start.x, start.y)
                for (s in ring.segments) {
                    val c1 = s.c1
                    val c2 = s.c2
                    if (c1 == null || c2 == null) sink.lineTo(s.b.x, s.b.y) else sink.cubicTo(c1.x, c1.y, c2.x, c2.y, s.b.x, s.b.y)
                }
            }
            sink.close()
        }
    }

    /** [ring] with exteriors wound positively and holes negatively. */
    fun oriented(ring: Ring): Ring {
        val area = windingArea(ring)
        if (area == 0.0 || (area < 0) == ring.hole) return ring
        return Ring(ring.nodes.asReversed(), ring.parent, ring.hole, ring.segments.asReversed().map { it.reversed() })
    }

    /** Exact signed area enclosed by lines and cubic Béziers. */
    fun windingArea(ring: Ring): Double {
        if (ring.segments.isEmpty()) {
            var twice = 0.0
            for (i in ring.nodes.indices) {
                val a = ring.nodes[i]
                val b = ring.nodes[(i + 1) % ring.nodes.size]
                twice += a.x.toDouble() * b.y - b.x.toDouble() * a.y
            }
            return twice / 2
        }
        return ring.segments.sumOf { s ->
            val c1 = s.c1
            val c2 = s.c2
            if (c1 == null || c2 == null) s.a.cross(s.b) / 2
            else (6 * s.a.cross(c1) + 3 * s.a.cross(c2) + s.a.cross(s.b) + 3 * c1.cross(c2) + 3 * c1.cross(s.b) + 6 * c2.cross(s.b)) / 20
        }
    }
}
