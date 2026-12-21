package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.Point
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.Segment
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.flatten
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.signedArea
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Axis-aligned bounding box in source pixel coordinates. */
data class Bounds(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    val width get() = (maxX - minX).coerceAtLeast(0.0)
    val height get() = (maxY - minY).coerceAtLeast(0.0)
    val centerX get() = (minX + maxX) * 0.5
    val centerY get() = (minY + maxY) * 0.5
    val isEmpty get() = maxX < minX || maxY < minY

    fun contains(p: Vec, tolerance: Double = 0.0) =
        p.x >= minX - tolerance && p.x <= maxX + tolerance &&
            p.y >= minY - tolerance && p.y <= maxY + tolerance

    fun intersects(other: Bounds, tolerance: Double = 0.0) =
        maxX + tolerance >= other.minX && other.maxX + tolerance >= minX &&
            maxY + tolerance >= other.minY && other.maxY + tolerance >= minY

    fun union(other: Bounds) = Bounds(
        min(minX, other.minX), min(minY, other.minY),
        max(maxX, other.maxX), max(maxY, other.maxY)
    )

    companion object {
        fun of(points: Iterable<Vec>): Bounds {
            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            var any = false
            for (p in points) {
                any = true
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
            }
            return if (any) Bounds(minX, minY, maxX, maxY) else Bounds(0.0, 0.0, 0.0, 0.0)
        }

        fun unionAll(bounds: Iterable<Bounds>): Bounds? {
            var acc: Bounds? = null
            for (b in bounds) acc = if (acc == null) b else acc.union(b)
            return acc
        }
    }
}

/** A connected shape within a layer: one exterior contour plus its descendant holes. */
data class ShapeGroup(
    val rootIndex: Int,
    val ringIndices: List<Int>,
    val bounds: Bounds,
    val area: Double,
    val holeCount: Int
)

/** Identifies a specific anchor point within a layer's ring list. */
data class AnchorRef(val ringIndex: Int, val anchorIndex: Int)

/** Identifies a Bézier control handle on an anchor. */
data class HandleHit(val anchor: AnchorRef, val outgoing: Boolean)

/** Result of hitting a segment edge: which segment and curve parameter t in (0, 1). */
data class SegmentHit(val ringIndex: Int, val segmentIndex: Int, val t: Double, val point: Vec, val distance: Double)

/** Anchor tangent behavior during handle editing. */
enum class AnchorMode { CORNER, SMOOTH }

// ---- Segment helpers ----

val Segment.isCubic: Boolean get() = c1 != null && c2 != null

/** Exact de Casteljau subdivision at parameter [t] in (0, 1). */
fun Segment.splitAt(t: Double): Pair<Segment, Segment> {
    val u = t.coerceIn(1e-4, 1.0 - 1e-4)
    val v = 1.0 - u
    if (c1 == null || c2 == null) {
        val mid = (a * v + b * u).rounded()
        val safeMid = if (mid == a || mid == b) a * v + b * u else mid
        return Segment(a, safeMid) to Segment(safeMid, b)
    }
    val p01 = a * v + c1 * u
    val p12 = c1 * v + c2 * u
    val p23 = c2 * v + b * u
    val p012 = p01 * v + p12 * u
    val p123 = p12 * v + p23 * u
    val mid = (p012 * v + p123 * u).rounded()
    val safeMid = if (mid == a || mid == b) p012 * v + p123 * u else mid
    return Segment(a, safeMid, p01.rounded(), p012.rounded()) to
        Segment(safeMid, b, p123.rounded(), p23.rounded())
}

/** Converts a straight segment into a cubic with handles at 1/3 and 2/3. */
fun Segment.toCubic(): Segment {
    if (isCubic) return this
    val c1 = (a + (b - a) * (1.0 / 3.0)).rounded()
    val c2 = (a + (b - a) * (2.0 / 3.0)).rounded()
    return Segment(a, b, c1, c2)
}

/** Converts a cubic segment into a straight line segment. */
fun Segment.toLine(): Segment = if (!isCubic) this else Segment(a, b)

/** Finds the approximate closest parameter t in [0, 1] and Euclidean distance to [p]. */
fun Segment.closestPoint(p: Vec, samples: Int = 24): Pair<Double, Double> {
    if (!isCubic) {
        val ab = b - a
        val lenSq = ab.dot(ab)
        if (lenSq <= 1e-12) return 0.0 to (p - a).length()
        val t = ((p - a).dot(ab) / lenSq).coerceIn(0.0, 1.0)
        return t to (p - (a + ab * t)).length()
    }
    var bestT = 0.0
    var bestDist = (p - a).length()
    for (i in 1..samples) {
        val t = i.toDouble() / samples
        val d = (p - at(t)).length()
        if (d < bestDist) {
            bestDist = d
            bestT = t
        }
    }
    // Refine locally with golden-section-like narrowing.
    var step = 1.0 / samples
    repeat(10) {
        val tLo = (bestT - step).coerceIn(0.0, 1.0)
        val tHi = (bestT + step).coerceIn(0.0, 1.0)
        val dLo = (p - at(tLo)).length()
        val dHi = (p - at(tHi)).length()
        if (dLo < bestDist) { bestDist = dLo; bestT = tLo }
        else if (dHi < bestDist) { bestDist = dHi; bestT = tHi }
        step *= 0.5
    }
    return bestT to bestDist
}

// ---- Ring conversion & basic geometry ----

/** Returns segment representation for both fitted Bézier rings and polygonal Reference rings. */
fun Ring.toSegments(): List<Segment> {
    if (segments.isNotEmpty()) return segments
    val n = nodes.size
    if (n < 3) return emptyList()
    return buildList(n) {
        for (i in 0 until n) {
            val a = Vec(nodes[i].x.toDouble(), nodes[i].y.toDouble())
            val b = Vec(nodes[(i + 1) % n].x.toDouble(), nodes[(i + 1) % n].y.toDouble())
            if (a != b) add(Segment(a, b))
        }
    }
}

/**
 * Builds a [Ring] from edited [segments], computing valid integer summary [Ring.nodes]
 * clamped within [size] so schema v1 serialization and export remain fully compatible.
 */
fun ringFromSegments(segments: List<Segment>, parent: Int?, hole: Boolean, size: RasterSize): Ring {
    require(segments.size >= 3) { "A closed contour needs at least 3 segments" }
    val w = size.width
    val h = size.height
    val clampedNodes = segments.map { s ->
        Point(s.a.x.roundToInt().coerceIn(0, w), s.a.y.roundToInt().coerceIn(0, h))
    }
    return Ring(clampedNodes, parent, hole, segments.toList())
}

/** Builds a [Ring] from exact integer polygon [nodes] (Reference mode). */
fun ringFromPoints(nodes: List<Point>, parent: Int?, hole: Boolean): Ring {
    require(nodes.size >= 3) { "A closed contour needs at least 3 vertices" }
    return Ring(nodes.toList(), parent, hole, emptyList())
}

fun Ring.samplePoints(flatness: Double = 0.25): List<Vec> {
    val tol = flatness.coerceIn(0.001, 1.0)
    return flatten(tol)
}

fun Ring.ringBounds(flatness: Double = 0.25): Bounds {
    val pts = if (segments.isEmpty()) nodes.map { Vec(it.x.toDouble(), it.y.toDouble()) }
    else samplePoints(flatness)
    return Bounds.of(pts)
}

fun Ring.ringSignedArea(flatness: Double = 0.25): Double {
    val pts = if (segments.isEmpty()) nodes.map { Vec(it.x.toDouble(), it.y.toDouble()) }
    else samplePoints(flatness)
    return if (pts.size < 3) 0.0 else signedArea(pts)
}

fun Ring.ringArea(flatness: Double = 0.25): Double = abs(ringSignedArea(flatness))

fun Ring.reversed(): Ring {
    val segs = if (segments.isEmpty()) emptyList() else segments.asReversed().map { it.reversed() }
    val pts = if (nodes.isEmpty()) emptyList() else nodes.asReversed()
    return Ring(pts, parent, hole, segs)
}

fun Ring.withOrientation(shouldBeHole: Boolean, flatness: Double = 0.25): Ring {
    val area = ringSignedArea(flatness)
    val isNeg = area < 0.0
    return if (isNeg == shouldBeHole) {
        if (hole == shouldBeHole) this else Ring(nodes, parent, shouldBeHole, segments)
    } else {
        val r = reversed()
        Ring(r.nodes, parent, shouldBeHole, r.segments)
    }
}

fun Ring.withParent(newParent: Int?, newHole: Boolean = hole): Ring =
    Ring(nodes, newParent, newHole, segments)

/** Point-in-polygon ray casting test on sampled ring contour. */
fun pointInPolygon(p: Vec, polygon: List<Vec>): Boolean {
    val n = polygon.size
    if (n < 3) return false
    var inside = false
    var j = n - 1
    for (i in 0 until n) {
        val pi = polygon[i]
        val pj = polygon[j]
        val intersects = ((pi.y > p.y) != (pj.y > p.y)) &&
            (p.x < (pj.x - pi.x) * (p.y - pi.y) / (pj.y - pi.y) + pi.x)
        if (intersects) inside = !inside
        j = i
    }
    return inside
}

fun Ring.containsPoint(p: Vec, flatness: Double = 0.25): Boolean =
    pointInPolygon(p, samplePoints(flatness))

/** True if point [p] is inside the filled area of [rings] under the even-odd rule. */
fun ringsContainPointEvenOdd(rings: List<Ring>, p: Vec, flatness: Double = 0.25): Boolean {
    var count = 0
    for (ring in rings) if (ring.containsPoint(p, flatness)) count++
    return (count % 2) == 1
}

// ---- Shape grouping & hierarchy ----

/** Returns indices of all holes/descendants belonging to the exterior ring at [rootIndex]. */
fun shapeDescendants(rings: List<Ring>, rootIndex: Int): List<Int> {
    if (rootIndex !in rings.indices) return emptyList()
    val result = mutableListOf(rootIndex)
    val children = HashMap<Int, MutableList<Int>>()
    rings.forEachIndexed { idx, r ->
        val p = r.parent
        if (p != null && p in rings.indices) children.getOrPut(p) { mutableListOf() }.add(idx)
    }
    var head = 0
    while (head < result.size) {
        val cur = result[head++]
        val next = children[cur] ?: continue
        for (c in next) {
            if (c !in result && rings[c].hole) result.add(c)
        }
    }
    return result
}

/** Lists all connected exterior shapes in [rings] with their attached holes, bounds, and net area. */
fun shapesOf(rings: List<Ring>, flatness: Double = 0.25): List<ShapeGroup> {
    val result = mutableListOf<ShapeGroup>()
    for (i in rings.indices) {
        if (rings[i].hole) continue
        val group = shapeDescendants(rings, i)
        val b = Bounds.unionAll(group.map { rings[it].ringBounds(flatness) }) ?: Bounds(0.0, 0.0, 0.0, 0.0)
        val netArea = group.sumOf { idx ->
            val a = rings[idx].ringArea(flatness)
            if (rings[idx].hole) -a else a
        }.coerceAtLeast(0.0)
        result.add(ShapeGroup(i, group, b, netArea, group.size - 1))
    }
    return result
}

/**
 * Rebuilds valid `parent` / `hole` relationships and winding orientations for a list of rings
 * using spatial containment. Depth 0, 2, 4... are exterior contours; depth 1, 3, 5... are holes.
 */
fun rebuildHierarchy(rings: List<Ring>, flatness: Double = 0.25): List<Ring> {
    if (rings.isEmpty()) return emptyList()
    val polys = rings.map { it.samplePoints(flatness) }
    val areas = polys.map { if (it.size < 3) 0.0 else abs(signedArea(it)) }
    val bounds = polys.map { Bounds.of(it) }

    val parents = IntArray(rings.size) { -1 }
    val depths = IntArray(rings.size)

    // Process largest to smallest so every ring's enclosing containers are known.
    val order = rings.indices.sortedByDescending { areas[it] }
    for (pos in order.indices) {
        val i = order[pos]
        if (polys[i].size < 3) continue
        val sample = polys[i].first()
        var bestParent = -1
        var bestArea = Double.POSITIVE_INFINITY
        for (prevPos in 0 until pos) {
            val j = order[prevPos]
            if (areas[j] <= areas[i] || !bounds[j].contains(sample)) continue
            if (pointInPolygon(sample, polys[j]) && areas[j] < bestArea) {
                bestArea = areas[j]
                bestParent = j
            }
        }
        parents[i] = bestParent
        depths[i] = if (bestParent >= 0) depths[bestParent] + 1 else 0
    }

    return rings.mapIndexed { i, ring ->
        val isHole = (depths[i] % 2) == 1
        val parent = parents[i].takeIf { it >= 0 }
        val oriented = ring.withOrientation(isHole, flatness)
        Ring(oriented.nodes, parent, isHole, oriented.segments)
    }
}

// ---- Transformations ----

fun Ring.transform(size: RasterSize, fn: (Vec) -> Vec): Ring {
    val segs = toSegments().map { s ->
        val a = fn(s.a).rounded()
        val b = fn(s.b).rounded()
        if (s.c1 == null || s.c2 == null) Segment(a, if (b == a) fn(s.b) else b)
        else {
            val c1 = fn(s.c1).rounded()
            val c2 = fn(s.c2).rounded()
            Segment(a, if (b == a) fn(s.b) else b, c1, c2)
        }
    }
    return ringFromSegments(segs, parent, hole, size)
}

fun Ring.translated(dx: Double, dy: Double, size: RasterSize): Ring =
    if (segments.isEmpty() && dx == dx.roundToInt().toDouble() && dy == dy.roundToInt().toDouble()) {
        val ix = dx.roundToInt()
        val iy = dy.roundToInt()
        val moved = nodes.map { Point(it.x + ix, it.y + iy) }
        if (moved.all { it.x in 0..size.width && it.y in 0..size.height }) Ring(moved, parent, hole, emptyList())
        else transform(size) { Vec(it.x + dx, it.y + dy) }
    } else {
        transform(size) { Vec(it.x + dx, it.y + dy) }
    }

fun Ring.scaled(sx: Double, sy: Double, pivotX: Double, pivotY: Double, size: RasterSize): Ring =
    transform(size) { Vec(pivotX + (it.x - pivotX) * sx, pivotY + (it.y - pivotY) * sy) }

// ---- Hit testing ----

/** Returns the smallest-area shape root index containing [p] (or within [edgeTolerance] of its contour). */
fun hitTestShape(rings: List<Ring>, p: Vec, edgeTolerance: Double = 2.0, flatness: Double = 0.25): Int? {
    val shapes = shapesOf(rings, flatness)
    var bestRoot: Int? = null
    var bestArea = Double.POSITIVE_INFINITY
    for (shape in shapes) {
        if (!shape.bounds.contains(p, edgeTolerance)) continue
        var insideCount = 0
        for (ri in shape.ringIndices) {
            if (rings[ri].containsPoint(p, flatness)) insideCount++
        }
        val inside = (insideCount % 2) == 1
        if (inside && shape.area < bestArea) {
            bestArea = shape.area
            bestRoot = shape.rootIndex
        }
    }
    if (bestRoot != null) return bestRoot
    // Fallback to nearest edge stroke within tolerance.
    var bestDist = edgeTolerance
    for (shape in shapes) {
        if (!shape.bounds.contains(p, edgeTolerance)) continue
        for (ri in shape.ringIndices) {
            val segs = rings[ri].toSegments()
            for (s in segs) {
                val (_, d) = s.closestPoint(p, samples = 12)
                if (d <= bestDist) {
                    bestDist = d
                    bestRoot = shape.rootIndex
                }
            }
        }
    }
    return bestRoot
}

/** Returns the smallest hole ring index strictly containing [p], if any. */
fun hitTestHole(rings: List<Ring>, p: Vec, flatness: Double = 0.25): Int? {
    var bestIdx: Int? = null
    var bestArea = Double.POSITIVE_INFINITY
    for (i in rings.indices) {
        val r = rings[i]
        if (!r.hole) continue
        if (!r.ringBounds(flatness).contains(p)) continue
        if (r.containsPoint(p, flatness)) {
            val a = r.ringArea(flatness)
            if (a < bestArea) {
                bestArea = a
                bestIdx = i
            }
        }
    }
    return bestIdx
}

/** Hit tests anchor points across [ringIndices] within [tolerance] image pixels. */
fun hitTestAnchor(rings: List<Ring>, ringIndices: Set<Int>, p: Vec, tolerance: Double): AnchorRef? {
    var best: AnchorRef? = null
    var bestDist = tolerance
    for (ri in ringIndices) {
        if (ri !in rings.indices) continue
        val segs = rings[ri].toSegments()
        for (si in segs.indices) {
            val d = (segs[si].a - p).length()
            if (d <= bestDist) {
                bestDist = d
                best = AnchorRef(ri, si)
            }
        }
    }
    return best
}

/** Hit tests outgoing/incoming control handles of [anchor] within [tolerance] image pixels. */
fun hitTestHandle(rings: List<Ring>, anchor: AnchorRef, p: Vec, tolerance: Double): HandleHit? {
    if (anchor.ringIndex !in rings.indices) return null
    val segs = rings[anchor.ringIndex].toSegments()
    val n = segs.size
    if (anchor.anchorIndex !in 0 until n) return null
    val prev = segs[(anchor.anchorIndex - 1 + n) % n]
    val next = segs[anchor.anchorIndex]
    var best: HandleHit? = null
    var bestDist = tolerance
    next.c1?.let { h ->
        val d = (h - p).length()
        if (d <= bestDist) { bestDist = d; best = HandleHit(anchor, outgoing = true) }
    }
    prev.c2?.let { h ->
        val d = (h - p).length()
        if (d <= bestDist) { bestDist = d; best = HandleHit(anchor, outgoing = false) }
    }
    return best
}

/** Hit tests segments across [ringIndices] within [tolerance] image pixels. */
fun hitTestSegment(rings: List<Ring>, ringIndices: Set<Int>, p: Vec, tolerance: Double): SegmentHit? {
    var best: SegmentHit? = null
    var bestDist = tolerance
    for (ri in ringIndices) {
        if (ri !in rings.indices) continue
        val segs = rings[ri].toSegments()
        for (si in segs.indices) {
            val s = segs[si]
            val (t, d) = s.closestPoint(p, samples = 20)
            if (d <= bestDist) {
                bestDist = d
                best = SegmentHit(ri, si, t, s.at(t), d)
            }
        }
    }
    return best
}

// ---- Node and curve editing ----

/** Inserts an anchor on segment [segmentIndex] at parameter [t] using exact de Casteljau subdivision. */
fun insertAnchorOnSegment(ring: Ring, segmentIndex: Int, t: Double, size: RasterSize): Ring {
    val segs = ring.toSegments().toMutableList()
    require(segmentIndex in segs.indices) { "Invalid segment index" }
    val (left, right) = segs[segmentIndex].splitAt(t)
    segs[segmentIndex] = left
    segs.add(segmentIndex + 1, right)
    return ringFromSegments(segs, ring.parent, ring.hole, size)
}

/**
 * Deletes anchor [anchorIndex] from [ring], joining the preceding and following anchors.
 * If either removed segment was cubic, constructs a smooth Hermite-like cubic approximation
 * so the surrounding curve is preserved as closely as possible.
 */
fun deleteAnchorAt(ring: Ring, anchorIndex: Int, size: RasterSize): Ring {
    val segs = ring.toSegments()
    val n = segs.size
    require(n > 3) { "Cannot delete anchor: a closed contour needs at least 3 anchors" }
    require(anchorIndex in 0 until n) { "Invalid anchor index" }
    val prevIdx = (anchorIndex - 1 + n) % n
    val nextIdx = anchorIndex
    val prevSeg = segs[prevIdx]
    val nextSeg = segs[nextIdx]
    val a = prevSeg.a
    val b = nextSeg.b
    require(a != b) { "Deleting this anchor would create a zero-length segment" }
    val merged = if (!prevSeg.isCubic && !nextSeg.isCubic) {
        Segment(a, b)
    } else {
        val tOut = if (prevSeg.c1 != null) (prevSeg.c1 - a) else (prevSeg.b - a) * (1.0 / 3.0)
        val tIn = if (nextSeg.c2 != null) (nextSeg.c2 - b) else (nextSeg.a - b) * (1.0 / 3.0)
        val chordLen = (b - a).length()
        val outLen = hypot(tOut.x, tOut.y).coerceAtMost(chordLen * 0.65)
        val inLen = hypot(tIn.x, tIn.y).coerceAtMost(chordLen * 0.65)
        val c1 = (a + tOut.unit() * outLen).rounded()
        val c2 = (b + tIn.unit() * inLen).rounded()
        Segment(a, b, c1, c2)
    }
    val out = buildList(n - 1) {
        for (i in 0 until n) {
            when (i) {
                prevIdx -> add(merged)
                nextIdx -> Unit
                else -> add(segs[i])
            }
        }
    }
    return ringFromSegments(out, ring.parent, ring.hole, size)
}

/** Moves the selected [anchorIndices] of [ring] by ([dx], [dy]), carrying each anchor's attached handles. */
fun moveRingAnchors(ring: Ring, anchorIndices: Set<Int>, dx: Double, dy: Double, size: RasterSize): Ring {
    if (anchorIndices.isEmpty() || (dx == 0.0 && dy == 0.0)) return ring
    val delta = Vec(dx, dy)
    val segs = ring.toSegments()
    val n = segs.size
    val out = segs.mapIndexed { i, s ->
        val moveA = i in anchorIndices
        val moveB = ((i + 1) % n) in anchorIndices
        if (!moveA && !moveB) s else {
            val na = if (moveA) (s.a + delta).rounded() else s.a
            val nb = if (moveB) (s.b + delta).rounded() else s.b
            val nc1 = s.c1?.let { if (moveA) (it + delta).rounded() else it }
            val nc2 = s.c2?.let { if (moveB) (it + delta).rounded() else it }
            require(na != nb) { "Moving anchors would collapse a segment" }
            Segment(na, nb, nc1, nc2)
        }
    }
    return ringFromSegments(out, ring.parent, ring.hole, size)
}

/** Detects whether [anchorIndex] currently has collinear opposing handles (smooth) or not (corner). */
fun detectAnchorMode(ring: Ring, anchorIndex: Int): AnchorMode {
    val segs = ring.toSegments()
    val n = segs.size
    if (anchorIndex !in 0 until n) return AnchorMode.CORNER
    val prev = segs[(anchorIndex - 1 + n) % n]
    val next = segs[anchorIndex]
    val cIn = prev.c2 ?: return AnchorMode.CORNER
    val cOut = next.c1 ?: return AnchorMode.CORNER
    val vIn = cIn - prev.b
    val vOut = cOut - next.a
    if (vIn.length() < 1e-4 || vOut.length() < 1e-4) return AnchorMode.CORNER
    return if (vIn.unit().dot(vOut.unit()) < -0.985) AnchorMode.SMOOTH else AnchorMode.CORNER
}

/**
 * Moves the outgoing (`c1` of segment `anchorIndex`) or incoming (`c2` of previous segment)
 * Bézier handle of [anchorIndex] to [target]. In [AnchorMode.SMOOTH], mirrors the opposite
 * handle direction while keeping its length.
 */
fun moveAnchorHandle(
    ring: Ring,
    anchorIndex: Int,
    outgoing: Boolean,
    target: Vec,
    mode: AnchorMode,
    size: RasterSize
): Ring {
    val segs = ring.toSegments().toMutableList()
    val n = segs.size
    require(anchorIndex in 0 until n) { "Invalid anchor index" }
    val prevIdx = (anchorIndex - 1 + n) % n
    val nextIdx = anchorIndex
    val anchor = segs[nextIdx].a
    val clamped = target.rounded()

    if (outgoing) {
        val next = segs[nextIdx]
        val c2 = next.c2 ?: (next.a + (next.b - next.a) * (2.0 / 3.0)).rounded()
        segs[nextIdx] = Segment(next.a, next.b, clamped, c2)
        if (mode == AnchorMode.SMOOTH) {
            val prev = segs[prevIdx]
            val dir = (anchor - clamped)
            if (dir.length() > 1e-4) {
                val oldLen = prev.c2?.let { (it - anchor).length() } ?: ((prev.b - prev.a).length() / 3.0)
                val opp = (anchor + dir.unit() * oldLen).rounded()
                val c1 = prev.c1 ?: (prev.a + (prev.b - prev.a) * (1.0 / 3.0)).rounded()
                segs[prevIdx] = Segment(prev.a, prev.b, c1, opp)
            }
        }
    } else {
        val prev = segs[prevIdx]
        val c1 = prev.c1 ?: (prev.a + (prev.b - prev.a) * (1.0 / 3.0)).rounded()
        segs[prevIdx] = Segment(prev.a, prev.b, c1, clamped)
        if (mode == AnchorMode.SMOOTH) {
            val next = segs[nextIdx]
            val dir = (anchor - clamped)
            if (dir.length() > 1e-4) {
                val oldLen = next.c1?.let { (it - anchor).length() } ?: ((next.b - next.a).length() / 3.0)
                val opp = (anchor + dir.unit() * oldLen).rounded()
                val c2 = next.c2 ?: (next.a + (next.b - next.a) * (2.0 / 3.0)).rounded()
                segs[nextIdx] = Segment(next.a, next.b, opp, c2)
            }
        }
    }
    return ringFromSegments(segs, ring.parent, ring.hole, size)
}

/** Converts segment [segmentIndex] to a cubic curve ([toCurve] = true) or straight line ([toCurve] = false). */
fun setSegmentCurve(ring: Ring, segmentIndex: Int, toCurve: Boolean, size: RasterSize): Ring {
    val segs = ring.toSegments().toMutableList()
    require(segmentIndex in segs.indices) { "Invalid segment index" }
    segs[segmentIndex] = if (toCurve) segs[segmentIndex].toCubic() else segs[segmentIndex].toLine()
    return ringFromSegments(segs, ring.parent, ring.hole, size)
}

/** Converts an anchor between [AnchorMode.SMOOTH] (collinear handles) and [AnchorMode.CORNER] (sharp). */
fun setAnchorMode(ring: Ring, anchorIndex: Int, mode: AnchorMode, size: RasterSize): Ring {
    val segs = ring.toSegments().toMutableList()
    val n = segs.size
    require(anchorIndex in 0 until n) { "Invalid anchor index" }
    val prevIdx = (anchorIndex - 1 + n) % n
    val nextIdx = anchorIndex
    val prev = segs[prevIdx]
    val next = segs[nextIdx]
    val p = next.a
    when (mode) {
        AnchorMode.SMOOTH -> {
            val inVec = prev.c2?.let { p - it } ?: (p - prev.a)
            val outVec = next.c1?.let { it - p } ?: (next.b - p)
            val tangent = (inVec.unit() + outVec.unit()).let {
                if (it.length() < 1e-4) (next.b - prev.a) else it
            }.unit()
            val lenIn = (prev.c2?.let { (it - p).length() } ?: ((prev.b - prev.a).length() / 3.0)).coerceAtLeast(0.5)
            val lenOut = (next.c1?.let { (it - p).length() } ?: ((next.b - next.a).length() / 3.0)).coerceAtLeast(0.5)
            val newPrevC1 = prev.c1 ?: (prev.a + (prev.b - prev.a) * (1.0 / 3.0)).rounded()
            val newNextC2 = next.c2 ?: (next.a + (next.b - next.a) * (2.0 / 3.0)).rounded()
            segs[prevIdx] = Segment(prev.a, prev.b, newPrevC1, (p - tangent * lenIn).rounded())
            segs[nextIdx] = Segment(next.a, next.b, (p + tangent * lenOut).rounded(), newNextC2)
        }
        AnchorMode.CORNER -> {
            segs[prevIdx] = prev.toLine()
            segs[nextIdx] = next.toLine()
        }
    }
    return ringFromSegments(segs, ring.parent, ring.hole, size)
}
