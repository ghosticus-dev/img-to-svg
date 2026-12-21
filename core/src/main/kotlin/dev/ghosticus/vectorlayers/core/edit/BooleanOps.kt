package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.Segment
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.signedArea
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Deterministic pure-Kotlin planar boolean operations on closed contours.
 *
 * Curves are polygonized only for the rings participating in the boolean operation using a
 * bounded tolerance ([DEFAULT_FLATNESS] = 0.25 px). Unaffected rings in the same layer are
 * returned verbatim with their original Bézier segments preserved.
 */
object BooleanOps {
    /** Default curve flattening tolerance in source pixels for boolean operations. */
    const val DEFAULT_FLATNESS = 0.25
    private const val SNAP = 1000.0
    private const val EPS = 1e-7

    private data class DirEdge(val a: Vec, val b: Vec)

    private fun snap(v: Double) = round(v * SNAP) / SNAP
    private fun snap(p: Vec) = Vec(snap(p.x), snap(p.y))

    private fun normalizePolygon(ring: Ring, flatness: Double): List<Vec> {
        val raw = ring.samplePoints(flatness).map(::snap)
        val out = ArrayList<Vec>(raw.size)
        for (p in raw) {
            if (out.isEmpty() || out.last() != p) out.add(p)
        }
        while (out.size > 1 && out.last() == out.first()) out.removeAt(out.lastIndex)
        return out
    }

    /** Removes selected shapes (and their descendant holes), compacting parent indices cleanly. */
    fun removeShapes(rings: List<Ring>, rootIndices: Set<Int>): List<Ring> {
        if (rootIndices.isEmpty()) return rings
        val drop = HashSet<Int>()
        for (root in rootIndices) {
            if (root in rings.indices && !rings[root].hole) drop.addAll(shapeDescendants(rings, root))
        }
        if (drop.isEmpty()) return rings
        return compactIndices(rings, drop)
    }

    /** Fills (removes) a single hole ring, compacting parent indices cleanly. */
    fun fillHole(rings: List<Ring>, holeRingIndex: Int): List<Ring> {
        if (holeRingIndex !in rings.indices || !rings[holeRingIndex].hole) return rings
        val drop = hashSetOf(holeRingIndex)
        // Also remove any islands nested strictly inside this hole so the hole is truly filled.
        val children = HashMap<Int, MutableList<Int>>()
        rings.forEachIndexed { idx, r ->
            val p = r.parent
            if (p != null && p in rings.indices) children.getOrPut(p) { mutableListOf() }.add(idx)
        }
        val queue = ArrayDeque<Int>()
        queue.add(holeRingIndex)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (c in children[cur] ?: emptyList()) {
                if (drop.add(c)) queue.add(c)
            }
        }
        return compactIndices(rings, drop)
    }

    /** Identifies isolated exterior shapes whose net area is <= [maxAreaPx2]. */
    fun findSmallFragments(rings: List<Ring>, maxAreaPx2: Double, flatness: Double = DEFAULT_FLATNESS): List<ShapeGroup> =
        shapesOf(rings, flatness).filter { it.area <= maxAreaPx2 }

    /** Unions all shapes in [selectedRoots], leaving every other ring in [rings] untouched. */
    fun unionShapes(
        rings: List<Ring>,
        selectedRoots: Set<Int>,
        size: RasterSize,
        flatness: Double = DEFAULT_FLATNESS
    ): List<Ring> {
        val validRoots = selectedRoots.filter { it in rings.indices && !rings[it].hole }.toSet()
        if (validRoots.size < 2) return rings
        val affected = HashSet<Int>()
        val selectedRings = mutableListOf<Ring>()
        for (root in validRoots) {
            val group = shapeDescendants(rings, root)
            affected.addAll(group)
            group.forEach { selectedRings.add(rings[it]) }
        }
        val kept = compactIndices(rings, affected)
        val merged = unionAllShapes(selectedRings, size, flatness)
        return kept + shiftParents(merged, kept.size)
    }

    /** Subtracts [clipRoots] from [subjectRoot], leaving every other ring in [rings] untouched. */
    fun subtractShapes(
        rings: List<Ring>,
        subjectRoot: Int,
        clipRoots: Set<Int>,
        size: RasterSize,
        flatness: Double = DEFAULT_FLATNESS
    ): List<Ring> {
        if (subjectRoot !in rings.indices || rings[subjectRoot].hole) return rings
        val validClips = clipRoots.filter { it in rings.indices && !rings[it].hole && it != subjectRoot }.toSet()
        if (validClips.isEmpty()) return rings
        val subjectIndices = shapeDescendants(rings, subjectRoot)
        val clipIndices = validClips.flatMap { shapeDescendants(rings, it) }.toSet()
        val affected = subjectIndices.toSet() + clipIndices
        val kept = compactIndices(rings, affected)
        val result = booleanOp(
            subjectIndices.map { rings[it] },
            clipIndices.map { rings[it] },
            size,
            flatness
        ) { inA, inB -> inA && !inB }
        return kept + shiftParents(result, kept.size)
    }

    /** Computes the boolean union of two ring collections. */
    fun union(a: List<Ring>, b: List<Ring>, size: RasterSize, flatness: Double = DEFAULT_FLATNESS): List<Ring> =
        booleanOp(a, b, size, flatness) { inA, inB -> inA || inB }

    /** Computes the boolean difference (a - b) of two ring collections. */
    fun subtract(a: List<Ring>, b: List<Ring>, size: RasterSize, flatness: Double = DEFAULT_FLATNESS): List<Ring> =
        booleanOp(a, b, size, flatness) { inA, inB -> inA && !inB }

    /**
     * Regenerates a solid, exterior-only backing silhouette from the current non-backing layers.
     * Internal holes and color details are discarded; disconnected exterior components are preserved.
     */
    fun regenerateBacking(
        layers: List<EditableLayer>,
        size: RasterSize,
        flatness: Double = DEFAULT_FLATNESS
    ): List<Ring> {
        val artworkRings = layers.filter { !it.isBacking && it.rings.isNotEmpty() }.flatMap { it.rings }
        if (artworkRings.isEmpty()) return emptyList()
        // Keep only exterior rings (discard holes) before unioning so enclosed gaps stay filled.
        val exteriors = artworkRings.filter { !it.hole }
        if (exteriors.isEmpty()) return emptyList()
        val merged = unionAllShapes(exteriors, size, flatness)
        // Ensure strictly exterior-only output (no holes).
        return merged.filter { !it.hole }.map { r ->
            val oriented = r.withOrientation(shouldBeHole = false, flatness = flatness)
            oriented.withParent(null, false)
        }
    }

    /** Unions all connected shapes in [rings] using per-shape union semantics (not even-odd across shapes). */
    private fun unionAllShapes(rings: List<Ring>, size: RasterSize, flatness: Double): List<Ring> {
        val groups = shapesOf(rings, flatness)
        if (groups.size <= 1) return rings
        var acc = groups[0].ringIndices.map { rings[it] }
        for (i in 1 until groups.size) {
            val next = groups[i].ringIndices.map { rings[it] }
            acc = booleanOp(acc, next, size, flatness) { inA, inB -> inA || inB }
        }
        return acc
    }

    // ---- Planar arrangement boolean core ----

    private fun booleanOp(
        aRings: List<Ring>,
        bRings: List<Ring>,
        size: RasterSize,
        flatness: Double,
        predicate: (Boolean, Boolean) -> Boolean
    ): List<Ring> {
        val polysA = aRings.map { normalizePolygon(it, flatness) }.filter { it.size >= 3 }
        val polysB = bRings.map { normalizePolygon(it, flatness) }.filter { it.size >= 3 }
        if (polysA.isEmpty() && polysB.isEmpty()) return emptyList()

        val boundsA = polysA.map { Bounds.of(it) }
        val boundsB = polysB.map { Bounds.of(it) }

        val rawEdges = ArrayList<DirEdge>()
        for (poly in polysA) for (i in poly.indices) {
            val u = poly[i]
            val v = poly[(i + 1) % poly.size]
            if (u != v) rawEdges.add(DirEdge(u, v))
        }
        for (poly in polysB) for (i in poly.indices) {
            val u = poly[i]
            val v = poly[(i + 1) % poly.size]
            if (u != v) rawEdges.add(DirEdge(u, v))
        }
        if (rawEdges.isEmpty()) return emptyList()

        // Spatial grid for fast intersection lookup.
        val cellSize = max(8.0, max(size.width, size.height) / 64.0)
        val grid = HashMap<Long, MutableList<Int>>()
        fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)
        val edgeBounds = Array(rawEdges.size) { i ->
            val e = rawEdges[i]
            Bounds(min(e.a.x, e.b.x), min(e.a.y, e.b.y), max(e.a.x, e.b.x), max(e.a.y, e.b.y))
        }
        for (i in rawEdges.indices) {
            val b = edgeBounds[i]
            val x0 = floor(b.minX / cellSize).toInt()
            val x1 = floor(b.maxX / cellSize).toInt()
            val y0 = floor(b.minY / cellSize).toInt()
            val y1 = floor(b.maxY / cellSize).toInt()
            for (cy in y0..y1) for (cx in x0..x1) {
                grid.getOrPut(cellKey(cx, cy)) { mutableListOf() }.add(i)
            }
        }

        val splits = Array(rawEdges.size) { mutableListOf(0.0, 1.0) }
        val testedPairs = HashSet<Long>()
        for (bucket in grid.values) {
            if (bucket.size < 2) continue
            for (bi in bucket.indices) {
                val i = bucket[bi]
                val ei = rawEdges[i]
                val bI = edgeBounds[i]
                for (bj in bi + 1 until bucket.size) {
                    val j = bucket[bj]
                    val lo = min(i, j)
                    val hi = max(i, j)
                    val pairKey = (lo.toLong() shl 32) or hi.toLong()
                    if (!testedPairs.add(pairKey)) continue
                    if (!bI.intersects(edgeBounds[j], 1e-4)) continue
                    addIntersections(ei, rawEdges[j], splits[i], splits[j])
                }
            }
        }

        // Deduplicate undirected split segments.
        val uniqueSegs = LinkedHashSet<Pair<Vec, Vec>>()
        for (i in rawEdges.indices) {
            val e = rawEdges[i]
            val ts = splits[i].sorted()
            var prevPt = e.a
            for (k in 1 until ts.size) {
                val t = ts[k]
                if (t - ts[k - 1] < EPS) continue
                val nextPt = if (k == ts.lastIndex) e.b else snap(e.a + (e.b - e.a) * t)
                if (nextPt == prevPt) continue
                val key = if (prevPt.x < nextPt.x || (prevPt.x == nextPt.x && prevPt.y < nextPt.y)) {
                    prevPt to nextPt
                } else {
                    nextPt to prevPt
                }
                uniqueSegs.add(key)
                prevPt = nextPt
            }
        }

        fun insideEvenOdd(p: Vec, polys: List<List<Vec>>, bounds: List<Bounds>): Boolean {
            var count = 0
            for (k in polys.indices) {
                if (bounds[k].contains(p) && pointInPolygon(p, polys[k])) count++
            }
            return (count % 2) == 1
        }

        val keptEdges = ArrayList<DirEdge>()
        for ((u, v) in uniqueSegs) {
            val d = v - u
            val len = d.length()
            if (len < 1e-4) continue
            val mid = (u + v) * 0.5
            // Left normal in standard coordinates.
            val n = Vec(-d.y / len, d.x / len)
            val eps = min(0.005, len * 0.1).coerceAtLeast(1e-4)
            val leftPt = mid + n * eps
            val rightPt = mid - n * eps
            val leftIn = predicate(insideEvenOdd(leftPt, polysA, boundsA), insideEvenOdd(leftPt, polysB, boundsB))
            val rightIn = predicate(insideEvenOdd(rightPt, polysA, boundsA), insideEvenOdd(rightPt, polysB, boundsB))
            when {
                leftIn && !rightIn -> keptEdges.add(DirEdge(u, v))
                rightIn && !leftIn -> keptEdges.add(DirEdge(v, u))
            }
        }

        val loops = stitchCycles(keptEdges)
        val rawResult = loops.mapNotNull { pts ->
            if (pts.size < 3 || abs(signedArea(pts)) < 1e-3) null
            else {
                val segs = buildList(pts.size) {
                    for (i in pts.indices) {
                        val a = pts[i]
                        val b = pts[(i + 1) % pts.size]
                        if (a != b) add(Segment(a, b))
                    }
                }
                if (segs.size < 3) null else ringFromSegments(segs, null, false, size)
            }
        }
        return rebuildHierarchy(rawResult, flatness)
    }

    private fun addIntersections(e1: DirEdge, e2: DirEdge, t1Out: MutableList<Double>, t2Out: MutableList<Double>) {
        val r = e1.b - e1.a
        val s = e2.b - e2.a
        val denom = r.cross(s)
        val qmp = e2.a - e1.a
        if (abs(denom) > EPS) {
            val t = qmp.cross(s) / denom
            val u = qmp.cross(r) / denom
            if (t > -EPS && t < 1.0 + EPS && u > -EPS && u < 1.0 + EPS) {
                if (t > EPS && t < 1.0 - EPS) t1Out.add(t)
                if (u > EPS && u < 1.0 - EPS) t2Out.add(u)
            }
        } else {
            // Parallel — check collinearity.
            val rLenSq = r.dot(r)
            val sLenSq = s.dot(s)
            if (rLenSq < EPS || sLenSq < EPS) return
            val dist = abs(qmp.cross(r)) / kotlin.math.sqrt(rLenSq)
            if (dist > 1e-4) return
            val ta = qmp.dot(r) / rLenSq
            val tb = (e2.b - e1.a).dot(r) / rLenSq
            if (ta > EPS && ta < 1.0 - EPS) t1Out.add(ta)
            if (tb > EPS && tb < 1.0 - EPS) t1Out.add(tb)
            val ua = (e1.a - e2.a).dot(s) / sLenSq
            val ub = (e1.b - e2.a).dot(s) / sLenSq
            if (ua > EPS && ua < 1.0 - EPS) t2Out.add(ua)
            if (ub > EPS && ub < 1.0 - EPS) t2Out.add(ub)
        }
    }

    private fun stitchCycles(edges: List<DirEdge>): List<List<Vec>> {
        if (edges.isEmpty()) return emptyList()
        val outgoing = HashMap<Vec, MutableList<Int>>()
        edges.forEachIndexed { idx, e -> outgoing.getOrPut(e.a) { mutableListOf() }.add(idx) }
        val used = BooleanArray(edges.size)
        val cycles = mutableListOf<List<Vec>>()

        for (startIdx in edges.indices) {
            if (used[startIdx]) continue
            val cycle = mutableListOf<Vec>()
            var curIdx = startIdx
            var guard = 0
            while (!used[curIdx] && guard++ <= edges.size) {
                used[curIdx] = true
                val e = edges[curIdx]
                cycle.add(e.a)
                val nextPt = e.b
                if (nextPt == cycle.first()) break
                val candidates = outgoing[nextPt]?.filter { !used[it] }.orEmpty()
                if (candidates.isEmpty()) break
                curIdx = if (candidates.size == 1) {
                    candidates.first()
                } else {
                    val backDir = e.a - nextPt
                    val baseAngle = atan2(backDir.y, backDir.x)
                    // Choose the next edge with the smallest positive CCW turn to keep left interiors disjoint.
                    candidates.minBy { candIdx ->
                        val outDir = edges[candIdx].b - nextPt
                        var angle = atan2(outDir.y, outDir.x) - baseAngle
                        while (angle <= 0.0) angle += 2.0 * PI
                        angle
                    }
                }
            }
            if (cycle.size >= 3) cycles.add(simplifyCollinear(cycle))
        }
        return cycles
    }

    private fun simplifyCollinear(pts: List<Vec>): List<Vec> {
        if (pts.size <= 3) return pts
        val out = ArrayList<Vec>(pts.size)
        val n = pts.size
        for (i in 0 until n) {
            val prev = pts[(i - 1 + n) % n]
            val cur = pts[i]
            val next = pts[(i + 1) % n]
            val d1 = cur - prev
            val d2 = next - cur
            val cross = abs(d1.cross(d2))
            if (cross > 1e-6 || d1.dot(d2) <= 0.0) out.add(cur)
        }
        return if (out.size >= 3) out else pts
    }

    private fun compactIndices(rings: List<Ring>, drop: Set<Int>): List<Ring> {
        val mapping = IntArray(rings.size) { -1 }
        var next = 0
        for (i in rings.indices) if (i !in drop) mapping[i] = next++
        return buildList(next) {
            for (i in rings.indices) {
                if (i in drop) continue
                val r = rings[i]
                val newParent = r.parent?.let { if (it in mapping.indices && mapping[it] >= 0) mapping[it] else null }
                val newHole = if (r.hole && newParent == null) false else r.hole
                add(Ring(r.nodes, newParent, newHole, r.segments))
            }
        }
    }

    private fun shiftParents(rings: List<Ring>, offset: Int): List<Ring> =
        if (offset == 0) rings else rings.map { r ->
            Ring(r.nodes, r.parent?.let { it + offset }, r.hole, r.segments)
        }
}
