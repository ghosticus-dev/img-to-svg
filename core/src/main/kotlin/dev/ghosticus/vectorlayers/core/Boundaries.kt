package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import kotlin.math.*

private class Chain(val grid: List<Vec>, private val error: Double, private val closed: Boolean, samples: EdgeSamples, circle: List<Segment>?) {
    var curves = circle ?: fitChain(grid,error,closed,samples::shift)
    private var level = 0

    // A conflict first retries a tight fit without coverage offsets, which stays
    // within half a pixel of the grid. Only a second conflict restores the staircase.
    fun retreat() {
        if (level++ == 0) curves = fitChain(grid,min(error*.5,.4),closed) { _,_ -> Vec(0.0,0.0) }
        else restore()
    }

    fun restore() {
        level = 2
        curves = buildList {
            var from = grid.first()
            for (i in 1..grid.lastIndex) {
                if (i == grid.lastIndex || grid[i]-grid[i-1] != grid[i+1]-grid[i]) {
                    add(Segment(from,grid[i]))
                    from = grid[i]
                }
            }
        }
    }
}

private class Use(val chain: Chain, val reverse: Boolean) {
    fun segments() = if (reverse) chain.curves.asReversed().map { it.reversed() } else chain.curves
}

private fun unitGrid(ring: Ring) = buildList {
    var p = ring.nodes.last()
    for (q in ring.nodes) {
        val dx = q.x.compareTo(p.x)
        val dy = q.y.compareTo(p.y)
        require(dx == 0 || dy == 0)
        while (p != q) {
            add(p.vec())
            p = Point(p.x+dx,p.y+dy)
        }
    }
}

// A vertex where more than two edges meet must be fixed for every incident ink.
internal fun fitLayers(layers: List<Layer>, size: RasterSize, labels: ByteArray, error: Double, samples: EdgeSamples): List<Layer> {
    val (w,h) = size
    fun label(x: Int, y: Int) = if (x in 0 until w && y in 0 until h) labels[y*w+x].toInt() else 0
    fun junction(p: Vec): Boolean {
        val x = p.x.toInt()
        val y = p.y.toInt()
        val a = label(x-1,y-1)
        val b = label(x,y-1)
        val c = label(x,y)
        val d = label(x-1,y)
        return (a != b).toIntFlag() + (b != c).toIntFlag() +
            (c != d).toIntFlag() + (d != a).toIntFlag() > 2
    }
    fun key(p: Vec) = p.y.toInt()*(w+1)+p.x.toInt()
    val chains = linkedMapOf<List<Vec>,Chain>()
    val paths = linkedMapOf<Ring,List<Use>>()
    for (layer in layers) for (ring in layer.rings) {
        val grid = unitGrid(ring)
        val cuts = grid.indices.filter {
            val p = grid[it]
            val before = grid[(it+grid.size-1)%grid.size]
            val after = grid[(it+1)%grid.size]
            junction(p) || ((p.x == 0.0 || p.y == 0.0 || p.x == w.toDouble() || p.y == h.toDouble()) &&
                p-before != after-p)
        }
        val starts = cuts.ifEmpty { listOf(grid.indices.minBy { key(grid[it]) }) }
        paths[ring] = starts.flatMapIndexed { i, start ->
            val end = starts.getOrNull(i+1) ?: starts.first()+grid.size
            val part = (start..end).map { grid[it%grid.size] }
            val reverse = if (part.first() == part.last()) key(part[1]) > key(part[part.lastIndex-1])
                else key(part.first()) > key(part.last())
            val canonical = if (reverse) part.asReversed() else part
            // Limit the scope of a rollback on long silhouettes. Canonical
            // direction gives adjacent inks exactly the same subdivision.
            val circle = if (cuts.isEmpty() && canonical.size in 25..32769) {
                val crossings = canonical.zipWithNext { a,b -> (a+b)*.5 + samples.shift(a,b) }
                circularFit(crossings + crossings.first(),true,error)
            } else null
            val straight = (canonical.last()-canonical.first()).length() == canonical.lastIndex.toDouble()
            val count = if (circle != null || straight) 1 else 1 + canonical.lastIndex / 160
            val pieces = (0 until count).map { k ->
                val piece = canonical.subList(k*canonical.lastIndex/count,
                    (k+1)*canonical.lastIndex/count+1)
                Use(chains.getOrPut(piece) { Chain(piece,error,cuts.isEmpty() && count == 1,samples,circle) }, reverse)
            }
            if (reverse) pieces.asReversed() else pieces
        }
    }

    // Check each unique boundary once. On conflict roll back only implicated
    // chains, including their reversed uses. Never publish a partially repaired mesh.
    repeat(7) { pass ->
        val bad = mutableSetOf<Chain>()
        val index = EdgeIndex<Chain>()
        for (chain in chains.values) {
            if (chain.curves.isEmpty()) bad.add(chain)
            for (s in chain.curves) {
                val points = mutableListOf(s.a)
                s.appendEnds(points,0.015)
                for (i in 1 until points.size) {
                    val b = points[i]
                    if (b.x !in 0.0..w.toDouble() || b.y !in 0.0..h.toDouble()) bad.add(chain)
                    index.add(points[i-1],b,chain,bad)
                }
            }
        }
        val output = layers.map { layer ->
            val rings = layer.rings.map { ring ->
                val uses = paths.getValue(ring)
                val segments = uses.flatMap { it.segments() }
                val candidate = Ring(ring.nodes,ring.parent,ring.hole,frozen(segments))
                val points = candidate.flatten(0.015)
                val area = signedArea(points)
                val original = signedArea(ring.nodes.map { it.vec() })
                if (segments.size < 3 || area/original !in 0.75..1.25 ||
                    points.distinct().size != points.size ||
                    segments.indices.any { segments[it].b != segments[(it+1)%segments.size].a }) {
                    uses.forEach { bad.add(it.chain) }
                }
                candidate
            }
            layer.withRings(frozen(rings))
        }
        if (bad.isEmpty()) return output
        if (pass == 5) chains.values.forEach { it.restore() } else bad.forEach { it.retreat() }
    }
    error("Unable to validate shared geometry")
}

private fun Boolean.toIntFlag() = if (this) 1 else 0

internal fun signedArea(points: List<Vec>): Double = points.indices.sumOf {
    points[it].cross(points[(it+1)%points.size])
} * 0.5

private class EdgeIndex<T> {
    private class Edge<T>(val a: Vec, val b: Vec, val chain: T)
    private val cells = HashMap<Int,MutableList<Edge<T>>>()

    fun add(a: Vec, b: Vec, chain: T, bad: MutableSet<T>) {
        val edge = Edge(a,b,chain)
        for (y in floor(min(a.y,b.y)/8).toInt()..floor(max(a.y,b.y)/8).toInt()) {
            for (x in floor(min(a.x,b.x)/8).toInt()..floor(max(a.x,b.x)/8).toInt()) {
                val cell = cells.getOrPut(y*4096+x) { mutableListOf() }
                for (e in cell) if (conflict(a,b,e.a,e.b)) {
                    bad.add(chain)
                    bad.add(e.chain)
                }
                cell.add(edge)
            }
        }
    }
}

// Validate all colors even for a single selection. Two independent exports
// then use the same tolerance on both sides of a narrow shared boundary.
// A stacked backing is a separate sheet whose exterior coincides with the
// color layers, so each fabrication group is validated on its own.
// Layers may overlap each other after editing, and so may independent shapes in one layer. Then each
// layer, and finally each exterior with its holes, only has to be free of conflicts on its own.
internal enum class CadScope { ALL, LAYER, SHAPE }

internal fun Snapshot.cadPaths(requested: Double, scope: CadScope = CadScope.ALL, allowFallback: Boolean = true): Map<Ring,List<Vec>> {
    val rings = layers.flatMap { it.rings }
    if (settings.preset == Preset.REFERENCE) return rings.associateWith { it.flatten(requested) }
    val groups = when (scope) {
        CadScope.ALL -> layers.groupBy { it.kind }.values.map { group -> group.flatMap { it.rings } }
        CadScope.LAYER -> layers.map { it.rings }
        CadScope.SHAPE -> layers.flatMap { layer ->
            layer.rings.withIndex().groupBy { (i,ring) -> if (ring.hole) ring.parent ?: i else i }
                .values.map { shape -> shape.map { it.value } }
        }
    }
    var tolerance = requested
    while (true) {
        val paths = rings.associateWith { ring ->
            ring.flatten(tolerance).map { Vec(round(it.x*1e5)/1e5, round(it.y*1e5)/1e5) }
        }
        val bad = mutableSetOf<Ring>()
        for (group in groups) validateGroup(group, paths, bad)
        if (bad.isEmpty()) return paths
        if (tolerance <= 0.001) {
            require(allowFallback && scope != CadScope.SHAPE) {
                if (allowFallback) "Unsafe DXF flattening"
                else "Single-pass toolpaths need shapes that do not overlap. Union them, or use layered DXF"
            }
            return cadPaths(requested, CadScope.entries[scope.ordinal+1])
        }
        tolerance = max(0.001,tolerance*0.5)
    }
}

private fun validateGroup(group: List<Ring>, paths: Map<Ring,List<Vec>>, bad: MutableSet<Ring>) {
        val index = EdgeIndex<Ring>()
        val seen = hashSetOf<Pair<Vec,Vec>>()
        for (ring in group) {
            val points = paths.getValue(ring)
            val area = signedArea(points)
            if (area == 0.0 || (area < 0) != ring.hole || points.distinct().size != points.size)
                bad.add(ring)
            for (i in points.indices) {
                val a = points[i]
                val b = points[(i+1)%points.size]
                if (b to a !in seen) {
                    if (!seen.add(a to b)) bad.add(ring)
                    index.add(a,b,ring,bad)
                }
            }
        }
}

internal fun conflict(a: Vec,b: Vec,c: Vec,d: Vec): Boolean {
    if (max(a.x,b.x) < min(c.x,d.x) || max(c.x,d.x) < min(a.x,b.x) ||
        max(a.y,b.y) < min(c.y,d.y) || max(c.y,d.y) < min(a.y,b.y)) return false
    val ab = b-a
    val cd = d-c
    if (a == c || b == d) return abs(ab.cross(cd)) < 1e-10 && ab.dot(cd) > 0
    if (a == d || b == c) return abs(ab.cross(cd)) < 1e-10 && ab.dot(cd) < 0
    return ab.cross(c-a)*ab.cross(d-a) <= 0 && cd.cross(a-c)*cd.cross(b-c) <= 0
}
