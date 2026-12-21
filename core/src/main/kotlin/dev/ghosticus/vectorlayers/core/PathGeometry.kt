package dev.ghosticus.vectorlayers.core

/**
 * Receives drawing commands for a filled, even-odd path. Each platform adapts its own path
 * type (android.graphics.Path, a Compose Path, Skia or Java2D) with a few lines.
 */
interface PathSink {
    fun moveTo(x: Double, y: Double)
    fun lineTo(x: Double, y: Double)
    fun cubicTo(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double)
    fun close()
}

/**
 * Walks ring geometry exactly as the SVG writer emits it: fitted rings as their line and cubic
 * Bézier segments, grid (Reference) rings as their polygons. Holes are separate closed
 * subpaths and rely on the even-odd fill rule.
 */
object PathGeometry {
    fun emit(rings: List<Ring>, sink: PathSink) {
        for (ring in rings) {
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
}
