package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.PathGeometry
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.Segment
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** One anchor anywhere in the document. */
data class NodeRef(val layerId: String, val anchor: AnchorRef)

sealed interface PathTool {
    /** Refits runs of curves with fewer nodes, staying within [tolerance] source pixels. */
    data class Simplify(val tolerance: Double) : PathTool {
        init { require(tolerance in MIN..MAX) { "Simplify strength must be between $MIN and $MAX px" } }
        companion object { const val MIN = 0.05; const val MAX = 5.0 }
    }
    /** Evens out bumps and tangent breaks without changing the number of nodes. */
    data class Smooth(val strength: Double, val keepCorners: Boolean = true) : PathTool {
        init { require(strength in 0.0..1.0) { "Smoothing strength must be between 0 and 100%" } }
    }
    /** Replaces corners with arcs of up to [radius] source pixels. Null [nodes] means every corner. */
    data class Round(val radius: Double, val nodes: Set<NodeRef>? = null) : PathTool {
        init { require(radius in MIN..MAX) { "Corner radius must be between $MIN and $MAX px" } }
        companion object { const val MIN = 0.25; const val MAX = 200.0 }
    }
}

/**
 * The outcome of a path tool, for previewing and for applying. Contours that could not be changed
 * at full strength without becoming invalid were changed less, or kept; [limited] counts them.
 */
data class PathToolResult(
    val state: EditState, val nodesBefore: Int, val nodesAfter: Int, val changedContours: Int, val limited: Int
)

/**
 * Simplify, smooth and round, working directly on fitted lines and cubic Béziers.
 *
 * Contours are cut into chains wherever the set of contours that share an edge changes. A chain is
 * processed once, in a canonical direction, so both sides of a shared boundary receive identical
 * curves and no gap or sliver opens between neighbors.
 */
object PathTools {
    private const val LEVELS = 4

    private data class Use(val layer: Int, val ring: Int)

    /** Node and contour counts of a selection, including holes. */
    fun nodeCount(state: EditState, refs: Set<ShapeRef>): Int = DocumentCommands.grouped(state, refs).entries.sumOf { (id, roots) ->
        val rings = state.layer(id)!!.rings
        roots.sumOf { root -> shapeDescendants(rings, root).sumOf { rings[it].anchorCount } }
    }

    fun apply(
        state: EditState, refs: Set<ShapeRef>, tool: PathTool, size: RasterSize, mode: LayerMode = LayerMode.STACKED, joined: Boolean = true
    ): GeometryCommandResult {
        val result = try { run(state, refs, tool, size, joined) } catch (e: IllegalArgumentException) {
            return GeometryCommandResult.Rejected(e.message ?: "The selection cannot be changed this way.")
        }
        if (result.changedContours == 0) return GeometryCommandResult.Rejected(when (tool) {
            is PathTool.Simplify -> "No nodes can be removed at this strength."
            is PathTool.Smooth -> "Nothing needs smoothing at this strength."
            is PathTool.Round -> "No corners to round. Corners where three colors meet stay sharp while edges are kept joined."
        })
        return DocumentCommands.finish(state, result.state.layers, size, mode)
    }

    /**
     * Computes [tool] for [refs] without committing anything. With [joined], neighbors on unlocked
     * layers follow along shared edges, and edges shared with a locked color layer stay as they are.
     */
    fun run(state: EditState, refs: Set<ShapeRef>, tool: PathTool, size: RasterSize, joined: Boolean = true): PathToolResult {
        val selected = DocumentCommands.grouped(state, refs)
        require(selected.isNotEmpty()) { "No shapes selected." }
        state.layers.firstOrNull { it.id in selected && it.locked }?.let { throw IllegalArgumentException("“${it.name}” is locked.") }
        val segments = state.layers.map { layer -> layer.rings.map { it.toSegments() } }
        val scope = HashSet<Use>()
        state.layers.forEachIndexed { l, layer ->
            selected[layer.id]?.forEach { root -> shapeDescendants(layer.rings, root).forEach { scope += Use(l, it) } }
        }
        val uses = HashMap<Segment, MutableSet<Use>>()
        segments.forEachIndexed { l, rings -> rings.forEachIndexed { r, ring -> ring.forEach { uses.getOrPut(it.canonical()) { sortedSetOf(compareBy(Use::layer, Use::ring)) } += Use(l, r) } } }

        val nodes = (tool as? PathTool.Round)?.nodes?.mapNotNullTo(HashSet()) { ref ->
            state.layer(ref.layerId)?.rings?.getOrNull(ref.anchor.ringIndex)?.toSegments()?.getOrNull(ref.anchor.anchorIndex)?.a
        }
        val touched = LinkedHashSet(scope)
        if (joined) for (use in scope) for (s in segments[use.layer][use.ring])
            uses.getValue(s.canonical()).filterTo(touched) { !state.layers[it.layer].locked }

        // How far each chain had to back off, keyed by the chain in its canonical direction.
        val levels = HashMap<List<Segment>, Int>()
        val results = HashMap<Pair<List<Segment>, Int>, List<Segment>>()
        val chainsOf = touched.associateWith { chains(segments[it.layer][it.ring], uses) }
        fun active(chain: Chain): Boolean {
            val sharing = uses.getValue(chain.segments.first().canonical())
            return sharing.any { it in scope } && (!joined || sharing.none { it !in scope && state.layers[it.layer].let { l -> l.locked && !l.isBacking } })
        }
        fun process(chain: Chain): List<Segment> {
            if (!active(chain)) return chain.segments
            val key = chain.canonical
            val level = levels[key] ?: 0
            if (level >= LEVELS) return chain.segments
            val done = results.getOrPut(key to level) {
                val scale = when (level) { 0 -> 1.0; 1 -> .5; 2 -> .25; else -> .1 }
                when (tool) {
                    is PathTool.Simplify -> simplify(key, chain.closed, tool.tolerance * scale)
                    is PathTool.Smooth -> smooth(key, chain.closed, tool.strength * scale, tool.keepCorners)
                    is PathTool.Round -> round(key, chain.closed, tool.radius * scale, nodes)
                }
            }
            if (done == key) return chain.segments
            return if (chain.reversed) done.asReversed().map { it.reversed() } else done
        }

        var layers = state.layers
        val limited = HashSet<Use>()
        // Every pass moves at least one chain toward its original geometry, so this ends.
        for (pass in 0 until 24) {
            layers = state.layers.mapIndexed { l, layer ->
                if (touched.none { it.layer == l }) layer else layer.copy(rings = layer.rings.mapIndexed { r, ring ->
                    val parts = chainsOf[Use(l, r)] ?: return@mapIndexed ring
                    val done = parts.map(::process)
                    val same = parts.indices.all { done[it] === parts[it].segments }
                    // Start where the contour started, so an untouched part keeps its node numbers.
                    var next = if (same) ring.toSegments() else done.flatten()
                    if (tool is PathTool.Round) next = roundJoints(ring.toSegments(), next, parts, tool, nodes, joined)
                    if (same && next == ring.toSegments()) ring else ringFromSegments(atLeastThree(next), ring.parent, ring.hole, size)
                })
            }
            val bad = HashSet<Use>()
            val keys = HashSet<List<Segment>>()
            layers.forEachIndexed { l, layer ->
                if (layer === state.layers[l] || layer.rings == state.layers[l].rings) return@forEachIndexed
                for (issue in GeometryValidator.validateLayer(layer, size).errors) {
                    val at = issue.ringIndex ?: continue
                    val root = if (layer.rings[at].hole) layer.rings[at].parent ?: at else at
                    // A crossing involves an exterior and its holes; back all of them off together.
                    val family = (shapeDescendants(layer.rings, root) + at).map { Use(l, it) }.filter { it in touched }
                    val chains = family.flatMap { use -> chainsOf.getValue(use).filter(::active) }
                        .filter { (levels[it.canonical] ?: 0) < LEVELS }
                    val place = issue.location
                    val near = if (place == null || pass >= 14) chains else chains.filter { chain ->
                        process(chain).any { it.box(1.5).contains(place) && it.closestPoint(place).second < 1.5 }
                    }
                    bad += family
                    near.ifEmpty { chains }.mapTo(keys) { it.canonical }
                }
            }
            if (keys.isEmpty()) break
            limited += bad.filter { use -> chainsOf.getValue(use).any { it.canonical in keys } }
            val step = if (pass >= 16) LEVELS else 1
            for (key in keys) levels[key] = (levels[key] ?: 0) + step
            if (pass == 23) return PathToolResult(state, nodeCount(state, refs), nodeCount(state, refs), 0, limited.size)
        }
        val next = EditState(layers)
        val changed = touched.count { layers[it.layer].rings[it.ring] !== state.layers[it.layer].rings[it.ring] }
        return PathToolResult(if (changed == 0) state else next, nodeCount(state, refs), nodeCount(next, refs), changed, limited.size)
    }

    private fun Segment.box(margin: Double): Bounds = Bounds.of(listOfNotNull(a, b, c1, c2)).let {
        Bounds(it.minX - margin, it.minY - margin, it.maxX + margin, it.maxY + margin)
    }

    // ---- Chains

    private fun Segment.canonical() = if (before(a, b) || a == b && before(c1 ?: a, c2 ?: b)) this else reversed()
    private fun before(a: Vec, b: Vec) = a.x < b.x || a.x == b.x && a.y < b.y

    private class Chain(val segments: List<Segment>, val closed: Boolean) {
        val reversed: Boolean
        val canonical: List<Segment>
        init {
            if (closed) {
                reversed = PathGeometry.windingArea(Ring(emptyList(), null, false, segments)) < 0
                val turned = if (reversed) segments.asReversed().map { it.reversed() } else segments
                val start = turned.indices.reduce { best, i -> if (before(turned[i].a, turned[best].a)) i else best }
                canonical = turned.drop(start) + turned.take(start)
            } else {
                val a = segments.first()
                val b = segments.last()
                reversed = if (a.a != b.b) before(b.b, a.a) else before(b.a, a.b)
                canonical = if (reversed) segments.asReversed().map { it.reversed() } else segments
            }
        }
    }

    private fun chains(ring: List<Segment>, uses: Map<Segment, Set<Use>>): List<Chain> {
        val sharing = ring.map { uses.getValue(it.canonical()) }
        val starts = ring.indices.filter { sharing[it] != sharing[(it + ring.size - 1) % ring.size] }
        if (starts.isEmpty()) return listOf(Chain(ring, true))
        return starts.mapIndexed { k, from ->
            val to = starts[(k + 1) % starts.size]
            val count = (to - from + ring.size) % ring.size
            Chain(List(if (count == 0) ring.size else count) { ring[(from + it) % ring.size] }, false)
        }
    }

    /** Subdivides without changing the outline until the contour has the three segments a ring needs. */
    private fun atLeastThree(segments: List<Segment>): List<Segment> {
        val out = segments.toMutableList()
        while (out.size < 3) {
            val i = out.indices.maxBy { out[it].arcLength() }
            val (a, b) = out[i].splitAt(.5)
            out[i] = a
            out.add(i + 1, b)
        }
        return out
    }

    // ---- Shared geometry helpers

    private fun Segment.startTangent(): Vec = listOf(c1, c2, b).firstOrNull { it != null && (it - a).length() > 1e-6 }?.let { (it - a).unit() } ?: Vec(1.0, 0.0)
    private fun Segment.endTangent(): Vec = listOf(c2, c1, a).firstOrNull { it != null && (b - it).length() > 1e-6 }?.let { (b - it).unit() } ?: Vec(1.0, 0.0)

    private fun Segment.arcLength(): Double {
        if (!isCubic) return (b - a).length()
        var sum = 0.0
        var last = a
        for (i in 1..16) { val p = at(i / 16.0); sum += (p - last).length(); last = p }
        return sum
    }

    private fun turn(a: Vec, b: Vec) = acos(a.dot(b).coerceIn(-1.0, 1.0))

    /** Arc length positions with their points, dense enough to measure deviation from. */
    private class Samples(segments: List<Segment>, step: Double) {
        val points = ArrayList<Vec>()
        val lengths = ArrayList<Double>()
        /** Index of each anchor in [points]. */
        val anchors = IntArray(segments.size + 1)
        init {
            points += segments.first().a
            lengths += 0.0
            segments.forEachIndexed { k, s ->
                val n = if (s.isCubic) (s.arcLength() / step).toInt().coerceIn(6, 64) else ((s.b - s.a).length() / max(step, 1.0)).toInt().coerceIn(1, 64)
                for (i in 1..n) {
                    val p = if (i == n) s.b else s.at(i.toDouble() / n)
                    lengths += lengths.last() + (p - points.last()).length()
                    points += p
                }
                anchors[k + 1] = points.lastIndex
            }
        }
        fun at(length: Double): Vec {
            val x = length.coerceIn(0.0, lengths.last())
            var i = lengths.binarySearch(x)
            if (i >= 0) return points[i]
            i = -i - 1
            val t = (x - lengths[i - 1]) / (lengths[i] - lengths[i - 1]).coerceAtLeast(1e-12)
            return points[i - 1] * (1 - t) + points[i] * t
        }
    }

    /**
     * Anchors that read as corners at the scale of [reach]: the direction breaks at the anchor and the
     * outline also turns over the surrounding distance. A one-pixel staircase is not a row of corners.
     */
    private fun corners(chain: List<Segment>, closed: Boolean, samples: Samples, reach: Double): BooleanArray {
        val n = chain.size
        val total = samples.lengths.last()
        return BooleanArray(n + 1) { i ->
            if (!closed && (i == 0 || i == n)) return@BooleanArray true
            if (turn(chain[(i + n - 1) % n].endTangent(), chain[i % n].startTangent()) < 20 * PI / 180) return@BooleanArray false
            val here = samples.lengths[samples.anchors[i]]
            fun along(d: Double) = samples.at(if (closed) (here + d + total) % total else here + d)
            val span = min(reach, total / 6)
            val p = samples.points[samples.anchors[i]]
            turn((p - along(-span)).unit(), (along(span) - p).unit()) > 35 * PI / 180
        }
    }

    // ---- Simplify

    private fun simplify(chain: List<Segment>, closed: Boolean, tolerance: Double): List<Segment> {
        val n = chain.size
        if (n < 2) return chain
        val samples = Samples(chain, min(1.0, tolerance * 2).coerceAtLeast(.25))
        val corner = corners(chain, closed, samples, max(3.0, tolerance * 3))
        // One tangent per smooth anchor, so the curves on either side of a kept node join smoothly.
        val tangent = Array(n + 1) { i ->
            if (!closed && (i == 0 || i == n)) Vec(0.0, 0.0) else {
                val direct = (chain[(i + n - 1) % n].endTangent() + chain[i % n].startTangent())
                val total = samples.lengths.last()
                val here = samples.lengths[samples.anchors[i]]
                val span = min(max(1.5, tolerance * 2), total / 8)
                fun along(d: Double) = samples.at(if (closed) (here + d + total) % total else here + d)
                val wide = along(span) - along(-span)
                val broken = turn(chain[(i + n - 1) % n].endTangent(), chain[i % n].startTangent()) > .2
                if (broken || direct.length() < 1e-6) wide.unit() else direct.unit()
            }
        }
        fun out(i: Int) = if (corner[i]) oneSided(samples, samples.anchors[i], 1, tolerance) else tangent[i]
        fun into(i: Int) = if (corner[i]) oneSided(samples, samples.anchors[i], -1, tolerance) else tangent[i]
        val limit = if (closed) samples.lengths.last() / 3 + 1e-6 else Double.MAX_VALUE
        fun fit(i: Int, j: Int): Segment? {
            if (j == i + 1) return chain[i]
            val from = samples.anchors[i]
            val to = samples.anchors[j]
            val length = samples.lengths[to] - samples.lengths[from]
            if (length > limit) return null
            val a = samples.points[from]
            val b = samples.points[to]
            if (a == b) return null
            val straight = (from..to).maxOf { distanceToChord(samples.points[it], a, b) }
            if (straight <= min(tolerance, .12)) return Segment(a, b)
            // Straight sides of polygons stay lines; everything else becomes a curve.
            if (straight <= tolerance && (i until j).all { !chain[it].isCubic } && (corner[i] || corner[j])) return Segment(a, b)
            return fitCubic(samples, from, to, out(i), into(j), tolerance)
        }
        val result = ArrayList<Segment>()
        var i = 0
        while (i < n) {
            var stop = i + 1
            while (stop < n && !corner[stop]) stop++
            // Grow quickly, then settle on the longest run that a single segment still covers.
            var good = i + 1
            var best = chain[i]
            var step = 1
            var bad = stop + 1
            while (good < stop && step > 0) {
                val j = min(good + step, bad - 1)
                if (j <= good) break
                val s = fit(i, j)
                if (s != null) { good = j; best = s; step *= 2 } else { bad = j; step = (bad - good) / 2 }
            }
            result += best
            i = good
        }
        return if (result.size < n) result else chain
    }

    private fun oneSided(samples: Samples, at: Int, direction: Int, tolerance: Double): Vec {
        val here = samples.lengths[at]
        val far = samples.at(here + direction * max(.75, tolerance))
        val d = if (direction > 0) far - samples.points[at] else samples.points[at] - far
        return d.unit()
    }

    private fun distanceToChord(p: Vec, a: Vec, b: Vec): Double {
        val ab = b - a
        val t = ((p - a).dot(ab) / ab.dot(ab)).coerceIn(0.0, 1.0)
        return (p - (a + ab * t)).length()
    }

    /** Least-squares cubic with fixed ends and end tangents, or null when it strays past [tolerance]. */
    private fun fitCubic(samples: Samples, from: Int, to: Int, start: Vec, end: Vec, tolerance: Double): Segment? {
        val a = samples.points[from]
        val b = samples.points[to]
        val length = samples.lengths[to] - samples.lengths[from]
        val chord = (b - a).length()
        if (chord < length * .4) return null
        val stride = max(1, (to - from) / 96)
        val picks = (from..to step stride).toList().let { if (it.last() == to) it else it + to }
        val u = DoubleArray(picks.size) { (samples.lengths[picks[it]] - samples.lengths[from]) / length }
        var best: Segment? = null
        repeat(4) {
            var c00 = 0.0; var c01 = 0.0; var c11 = 0.0; var x0 = 0.0; var x1 = 0.0
            for (k in picks.indices) {
                val t = u[k]
                val v = 1 - t
                val b1 = 3 * t * v * v
                val b2 = 3 * t * t * v
                val rest = samples.points[picks[k]] - a * (v * v * v + b1) - b * (t * t * t + b2)
                c00 += b1 * b1
                c01 -= b1 * b2 * start.dot(end)
                c11 += b2 * b2
                x0 += rest.dot(start) * b1
                x1 -= rest.dot(end) * b2
            }
            val det = c00 * c11 - c01 * c01
            var h0 = if (abs(det) < 1e-12) length / 3 else (x0 * c11 - x1 * c01) / det
            var h1 = if (abs(det) < 1e-12) length / 3 else (x1 * c00 - x0 * c01) / det
            if (h0 < length * .05 || h0 > length * 1.2) h0 = length / 3
            if (h1 < length * .05 || h1 > length * 1.2) h1 = length / 3
            val s = Segment(a, b, (a + start * h0).rounded(), (b - end * h1).rounded())
            var worst = 0.0
            for (k in picks.indices) {
                val p = samples.points[picks[k]]
                // One Newton step toward the closest parameter.
                val t = u[k]
                val q = s.at(t)
                val d1 = derivative(s, t)
                val improved = (t + (p - q).dot(d1) / max(d1.dot(d1), 1e-9)).coerceIn(0.0, 1.0)
                if ((p - s.at(improved)).length() < (p - q).length()) u[k] = improved
                worst = max(worst, min((p - q).length(), (p - s.at(u[k])).length()))
            }
            if (worst <= tolerance) { best = s; return best }
            if (worst > tolerance * 6) return null
        }
        return best
    }

    private fun derivative(s: Segment, t: Double): Vec {
        val c1 = s.c1 ?: return s.b - s.a
        val c2 = s.c2 ?: return s.b - s.a
        val v = 1 - t
        return (c1 - s.a) * (3 * v * v) + (c2 - c1) * (6 * v * t) + (s.b - c2) * (3 * t * t)
    }

    // ---- Smooth

    private fun smooth(chain: List<Segment>, closed: Boolean, strength: Double, keepCorners: Boolean): List<Segment> {
        val n = chain.size
        if (strength <= 0 || n < 2) return chain
        val samples = Samples(chain, .5)
        val corner = if (keepCorners) corners(chain, closed, samples, 3.0) else BooleanArray(n + 1) { !closed && (it == 0 || it == n) }
        val straight = BooleanArray(n) { !chain[it].isCubic && (chain[it].b - chain[it].a).length() > 8 }
        // Long straight sides are drawn on purpose: their ends stay put and set the direction.
        fun fixed(i: Int) = corner[i] || (closed || i in 1 until n) && (straight[(i + n - 1) % n] || straight[i % n])
        val window = 4 + 10 * strength
        val cap = .2 + 1.3 * strength
        val original = List(n + 1) { if (it == n) chain[n - 1].b else chain[it].a }
        val points = original.toTypedArray()
        val pull = DoubleArray(n + 1) { i ->
            if (fixed(i)) 0.0 else {
                // Sparse anchors on a long, clean curve define it. Only crowded ones carry noise.
                val gap = max(chain[(i + n - 1) % n].arcLength(), chain[i % n].arcLength())
                (1 - (gap / window - .5).coerceIn(0.0, 1.0))
            }
        }
        // Alternate shrinking and growing (Taubin), so bumps fade and the overall size stays.
        repeat(2 + (8 * strength).toInt()) {
            for (factor in doubleArrayOf(.5, -.52)) {
                val before = points.copyOf()
                for (i in 0..n) {
                    if (pull[i] == 0.0 || i == n && closed) continue
                    val prev = if (i == 0) before[n - 1] else before[i - 1]
                    val next = if (i == n) before[1] else before[i + 1]
                    val a = 1 / max(.05, (before[i] - prev).length())
                    val b = 1 / max(.05, (next - before[i]).length())
                    val step = ((prev * a + next * b) * (1 / (a + b)) - before[i]) * (factor * pull[i])
                    val offset = before[i] + step - original[i]
                    points[i] = original[i] + if (offset.length() > cap) offset.unit() * cap else offset
                }
                if (closed) points[n] = points[0]
            }
        }
        for (i in 0..n) points[i] = points[i].rounded()
        if (closed) points[n] = points[0]
        for (i in 0 until n) if (points[i] == points[i + 1]) return chain

        val direction = Array(n + 1) { i ->
            if (corner[i]) null else {
                val before = chain[(i + n - 1) % n]
                val after = chain[i % n]
                val joint = turn(before.endTangent(), after.startTangent())
                when {
                    straight[(i + n - 1) % n] && straight[i % n] -> null
                    straight[(i + n - 1) % n] -> before.endTangent()
                    straight[i % n] -> after.startTangent()
                    else -> {
                        val prev = if (i == 0) points[n - 1] else points[i - 1]
                        val next = if (i == n) points[1] else points[i + 1]
                        val p = points[i]
                        val a = max(.05, (p - prev).length())
                        val b = max(.05, (next - p).length())
                        // The tangent of a circle through three neighbors.
                        val round = ((p - prev) * (b / a) + (next - p) * (a / b)).unit()
                        val own = (before.endTangent() + after.startTangent()).let { if (it.length() < 1e-6) round else it.unit() }
                        val blend = if (joint < .05) strength * pull[i] else max(strength, .5)
                        val wanted = (own * (1 - blend) + round * blend).unit()
                        // Turning a long handle would carry the outline away. Leave such a joint as drawn.
                        val swing = max(turn(before.endTangent(), wanted) * (before.c2?.let { (it - before.b).length() } ?: ((before.b - before.a).length() / 3)),
                            turn(after.startTangent(), wanted) * (after.c1?.let { (it - after.a).length() } ?: ((after.b - after.a).length() / 3)))
                        if (swing > 2 * cap) null else wanted
                    }
                }
            }
        }
        if (closed) direction[n] = direction[0]
        return List(n) { i ->
            val s = chain[i]
            val a = points[i]
            val b = points[i + 1]
            val d0 = direction[i]
            val d1 = direction[i + 1]
            if (straight[i] || !s.isCubic && d0 == null && d1 == null) return@List if (a == s.a && b == s.b) s else Segment(a, b)
            val ratio = (b - a).length() / (s.b - s.a).length()
            fun handle(length: Double?) = (length?.times(ratio) ?: ((b - a).length() / 3)).coerceIn((b - a).length() * .15, (b - a).length() * .9)
            val c1 = if (d0 != null) a + d0 * handle(s.c1?.let { (it - s.a).length() }) else a + ((s.c1 ?: (s.a + (s.b - s.a) * (1.0 / 3))) - s.a) * ratio
            val c2 = if (d1 != null) b - d1 * handle(s.c2?.let { (it - s.b).length() }) else b + ((s.c2 ?: (s.b + (s.a - s.b) * (1.0 / 3))) - s.b) * ratio
            val next = Segment(a, b, c1.rounded(), c2.rounded())
            val same = s.isCubic && a == s.a && b == s.b && (next.c1!! - s.c1!!).length() < .02 && (next.c2!! - s.c2!!).length() < .02
            if (same) s else next
        }
    }

    // ---- Round

    /** Turn at an anchor that counts as a corner when rounding. */
    private const val CORNER = 22 * PI / 180
    private const val MIN_CUT = .2

    /** Corner anchors of one contour, for the interface to offer. */
    fun cornerAnchors(ring: Ring): List<Int> {
        val segs = ring.toSegments()
        return segs.indices.filter { turn(segs[(it + segs.size - 1) % segs.size].endTangent(), segs[it].startTangent()) > CORNER }
    }

    private fun round(chain: List<Segment>, closed: Boolean, radius: Double, nodes: Set<Vec>?): List<Segment> {
        val n = chain.size
        // Without a choice of nodes, skip the slight breaks that every traced curve has.
        val clear = if (nodes == null) corners(chain, closed, Samples(chain, .5), 3.0) else null
        val wanted = BooleanArray(n + 1) { i ->
            (closed || i in 1 until n) && (clear?.get(i) ?: ((if (i == n) chain[n - 1].b else chain[i].a) in nodes!!))
        }
        return roundCorners(chain, closed, radius, wanted)
    }

    /**
     * Rounds junctions between chains. Where only this contour and at most one neighbor meet, both have
     * the corner in common and stay joined; where three or more colors meet, rounding one would open a
     * gap, so the corner is only rounded when it was picked by hand or neighbors need not follow.
     */
    private fun roundJoints(before: List<Segment>, after: List<Segment>, parts: List<Chain>, tool: PathTool.Round, nodes: Set<Vec>?, joined: Boolean): List<Segment> {
        if (parts.size < 2 || joined && nodes == null) return after
        val joints = parts.mapTo(HashSet()) { it.segments.first().a }
        val wanted = BooleanArray(after.size + 1) { i -> after[i % after.size].a.let { it in joints && (nodes == null || it in nodes) } }
        return if (wanted.none { it }) after else roundCorners(after, true, tool.radius, wanted)
    }

    private fun roundCorners(chain: List<Segment>, closed: Boolean, radius: Double, wanted: BooleanArray): List<Segment> {
        val n = chain.size
        val length = DoubleArray(n) { chain[it].arcLength() }
        val cut = DoubleArray(n + 1)
        for (i in 0..n) {
            if (!wanted[i] || i == n && closed) continue
            val before = (i + n - 1) % n
            val after = i % n
            val angle = turn(chain[before].endTangent(), chain[after].startTangent())
            if (angle < CORNER || angle > PI * .98) continue
            // Leave a little of each side, so neighboring corners never meet.
            val room = min(length[before], length[after]) * .45
            val d = min(radius * tan(angle / 2), room)
            if (d >= MIN_CUT) cut[i] = d
        }
        if (closed) cut[n] = cut[0]
        if (cut.all { it == 0.0 }) return chain
        val trimmed = List(n) { i -> trim(chain[i], cut[i], cut[i + 1]) }
        val out = ArrayList<Segment>()
        for (i in 0 until n) {
            out += trimmed[i]
            if (cut[i + 1] == 0.0) continue
            val a = trimmed[i]
            val b = trimmed[(i + 1) % n]
            val from = a.endTangent()
            val to = b.startTangent()
            val angle = turn(from, to)
            val chord = (b.a - a.b).length()
            if (chord < 1e-3) continue
            val r = chord / (2 * kotlin.math.sin(angle / 2)).coerceAtLeast(1e-3)
            val h = min(4.0 / 3 * tan(angle / 4) * r, chord * .9)
            out += Segment(a.b, b.a, (a.b + from * h).rounded(), (b.a - to * h).rounded())
        }
        return out
    }

    private fun trim(s: Segment, start: Double, end: Double): Segment {
        if (start == 0.0 && end == 0.0) return s
        if (!s.isCubic) {
            val d = (s.b - s.a).unit()
            return Segment(if (start == 0.0) s.a else (s.a + d * start).rounded(), if (end == 0.0) s.b else (s.b - d * end).rounded())
        }
        var part = s
        if (end > 0) part = part.splitAt(parameterAt(part.reversed(), end).let { 1 - it }).first
        if (start > 0) part = part.splitAt(parameterAt(part, start)).second
        return part
    }

    private fun parameterAt(s: Segment, distance: Double): Double {
        var sum = 0.0
        var last = s.a
        val n = 128
        for (i in 1..n) {
            val p = s.at(i.toDouble() / n)
            val d = (p - last).length()
            if (sum + d >= distance) return (i - 1 + (distance - sum) / max(d, 1e-9)) / n
            sum += d
            last = p
        }
        return 1.0
    }
}
