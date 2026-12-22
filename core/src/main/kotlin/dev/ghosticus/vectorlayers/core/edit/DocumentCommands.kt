package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.LayerKind
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditState
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.ProjectCodec

/** One shape anywhere in the document: [root] is the index of its exterior contour in the layer. */
data class ShapeRef(val layerId: String, val root: Int)

/** Which shapes a drawn region selects. ENCLOSED never picks a shape that only passes through. */
enum class RegionMode { ENCLOSED, INTERSECTING }

/**
 * Commands that work on shapes from several layers, and on layers themselves. Each one returns a
 * single validated edit, so one undo reverts the whole step.
 */
object DocumentCommands {
    private fun rejected(reason: String) = GeometryCommandResult.Rejected(reason)

    /** Selected shapes that still exist, by layer. */
    fun grouped(state: EditState, refs: Set<ShapeRef>): Map<String, Set<Int>> =
        refs.filter { ref -> state.layer(ref.layerId)?.rings?.getOrNull(ref.root)?.hole == false }
            .groupBy({ it.layerId }, { it.root }).mapValues { it.value.toSet() }

    fun shapesIn(layer: EditableLayer): Set<ShapeRef> =
        layer.rings.indices.filter { !layer.rings[it].hole }.mapTo(LinkedHashSet()) { ShapeRef(layer.id, it) }

    internal fun finish(
        before: EditState, layers: List<EditableLayer>, size: RasterSize, mode: LayerMode, selection: Set<ShapeRef>? = null
    ): GeometryCommandResult {
        val next = EditState(layers)
        for (layer in layers) {
            if (before.layer(layer.id)?.rings === layer.rings) continue
            val report = GeometryValidator.validateLayer(layer, size)
            if (!report.isValid) return GeometryCommandResult.Rejected(report.errors.first().message, report.errors)
        }
        val warnings = if (mode == LayerMode.STACKED && next.backing != null)
            GeometryValidator.checkOverlaysWithinBacking(next, size) else emptyList()
        return GeometryCommandResult.Ready(LayerEdit.Replace(next), warnings, selection)
    }

    private fun edit(
        state: EditState, refs: Set<ShapeRef>, size: RasterSize, mode: LayerMode, keepSelection: Boolean,
        change: (EditableLayer, Set<Int>) -> List<Ring>
    ): GeometryCommandResult {
        val byLayer = grouped(state, refs)
        if (byLayer.isEmpty()) return rejected("No shapes selected.")
        state.layers.firstOrNull { it.id in byLayer && it.locked }?.let { return rejected("“${it.name}” is locked.") }
        return try {
            val layers = state.layers.map { layer -> byLayer[layer.id]?.let { layer.copy(rings = change(layer, it)) } ?: layer }
            finish(state, layers, size, mode, if (keepSelection) refs else emptySet())
        } catch (e: IllegalArgumentException) { rejected(e.message ?: "The shapes cannot be changed this way.") }
    }

    /** Deletes whole shapes with their holes. Nodes are never touched. */
    fun deleteShapes(state: EditState, refs: Set<ShapeRef>, size: RasterSize, mode: LayerMode = LayerMode.STACKED) =
        edit(state, refs, size, mode, keepSelection = false) { layer, roots -> BooleanOps.removeShapes(layer.rings, roots) }

    fun translateShapes(state: EditState, refs: Set<ShapeRef>, dx: Double, dy: Double, size: RasterSize, mode: LayerMode = LayerMode.STACKED) =
        edit(state, refs, size, mode, keepSelection = true) { layer, roots ->
            val moving = roots.flatMapTo(HashSet()) { shapeDescendants(layer.rings, it) }
            detachIslands(layer.rings.mapIndexed { i, r -> if (i in moving) r.translated(dx, dy, size) else r })
        }

    /** The document with [change] applied to every contour of the shapes, unchecked: for previewing a drag. */
    fun transformed(state: EditState, refs: Set<ShapeRef>, change: (Ring) -> Ring): EditState {
        val byLayer = grouped(state, refs)
        return EditState(state.layers.map { layer ->
            val roots = byLayer[layer.id] ?: return@map layer
            val moving = roots.flatMapTo(HashSet()) { shapeDescendants(layer.rings, it) }
            layer.copy(rings = layer.rings.mapIndexed { i, r -> if (i in moving) change(r) else r })
        })
    }

    /** Scales all selected shapes about [origin], or the center of their combined bounds. */
    fun scaleShapes(
        state: EditState, refs: Set<ShapeRef>, sx: Double, sy: Double, size: RasterSize, mode: LayerMode = LayerMode.STACKED, origin: Vec? = null
    ): GeometryCommandResult {
        if (!sx.isFinite() || !sy.isFinite() || sx < 0.01 || sy < 0.01) return rejected("Scale must be at least 1%.")
        val bounds = boundsOf(state, refs) ?: return rejected("No shapes selected.")
        return edit(state, refs, size, mode, keepSelection = true) { layer, roots ->
            val scaling = roots.flatMapTo(HashSet()) { shapeDescendants(layer.rings, it) }
            detachIslands(layer.rings.mapIndexed { i, r ->
                if (i in scaling) r.scaled(sx, sy, origin?.x ?: bounds.centerX, origin?.y ?: bounds.centerY, size) else r
            })
        }
    }

    fun boundsOf(state: EditState, refs: Set<ShapeRef>): Bounds? = Bounds.unionAll(grouped(state, refs).flatMap { (id, roots) ->
        roots.map { state.layer(id)!!.rings[it].ringBounds() }
    })

    /**
     * An island inside a hole keeps a link to that hole. Once either has moved apart, the island is
     * an independent shape.
     */
    fun detachIslands(rings: List<Ring>): List<Ring> = rings.map { ring ->
        val parent = ring.parent
        if (ring.hole || parent == null || parent !in rings.indices) return@map ring
        val hole = rings[parent].samplePoints()
        val inside = ring.samplePoints().all { p -> pointInPolygon(p, hole) || rings[parent].toSegments().any { it.closestPoint(p, 8).second < .05 } }
        if (inside) ring else ring.withParent(null, false)
    }

    /**
     * Moves shapes from any number of layers to [targetId], above what is already there. Geometry and
     * position are untouched; shapes take the target's color, because color belongs to a layer. An
     * empty target takes the color of the shapes instead when they all share one.
     */
    fun moveToLayer(state: EditState, refs: Set<ShapeRef>, targetId: String, size: RasterSize, mode: LayerMode = LayerMode.STACKED): GeometryCommandResult {
        val target = state.layer(targetId) ?: return rejected("Layer no longer exists.")
        if (target.isBacking) return rejected("Cannot move shapes into the base silhouette. Use Regenerate Base to update the backing.")
        if (target.locked) return rejected("“${target.name}” is locked.")
        val byLayer = grouped(state, refs) - targetId
        if (byLayer.isEmpty()) return rejected("Select shapes from another layer first.")
        val sources = state.layers.filter { it.id in byLayer }
        sources.firstOrNull { it.locked }?.let { return rejected("“${it.name}” is locked.") }
        if (sources.any { it.isBacking }) return rejected("The base silhouette cannot be split between layers.")
        val rings = target.rings.toMutableList()
        val moved = LinkedHashSet<ShapeRef>()
        for (source in sources) appendShapes(rings, source.rings, byLayer.getValue(source.id).sorted()) { moved += ShapeRef(targetId, it) }
        val color = sources.map { it.rgb }.distinct().singleOrNull()?.takeIf { target.rings.isEmpty() } ?: target.rgb
        val layers = state.layers.map { layer ->
            when {
                layer.id == targetId -> layer.copy(rings = rings, rgb = color)
                layer.id in byLayer -> layer.copy(rings = BooleanOps.removeShapes(layer.rings, byLayer.getValue(layer.id)))
                else -> layer
            }
        }
        return finish(state, layers, size, mode, moved)
    }

    /** Copies shapes with their holes onto the end of [into], keeping holes attached to their exterior. */
    private fun appendShapes(into: MutableList<Ring>, from: List<Ring>, roots: List<Int>, added: (Int) -> Unit) {
        for (root in roots) {
            val at = into.size
            added(at)
            into += from[root].withParent(null, false)
            for (hole in shapeDescendants(from, root)) if (hole != root) into += from[hole].withParent(at, true)
        }
    }

    // ---- Layers

    /** An unused id that a saved project accepts. */
    private fun newId(state: EditState, reserved: Set<String>): String {
        val used = state.layers.mapTo(HashSet(reserved)) { it.id }
        return generateSequence(1) { it + 1 }.map { "layer_$it" }.first { it !in used }
    }

    fun uniqueName(state: EditState, base: String): String {
        val used = state.layers.mapTo(HashSet()) { it.name.lowercase() }
        return if (base.lowercase() !in used) base else generateSequence(2) { it + 1 }.map { "$base $it" }.first { it.lowercase() !in used }
    }

    /**
     * Adds an empty, visible, unlocked layer directly above [aboveId], or on top. [reserved] holds the
     * ids of the original conversion, which a later reset brings back.
     */
    fun addLayer(state: EditState, name: String?, rgb: Int, aboveId: String? = null, reserved: Set<String> = emptySet()): LayerResult {
        if (state.layers.size >= ProjectCodec.MAX_LAYERS) return LayerResult.Rejected("A project can hold ${ProjectCodec.MAX_LAYERS} layers.")
        val clean = try { Project.cleanName(name?.ifBlank { null } ?: uniqueName(state, "New layer")) }
            catch (e: IllegalArgumentException) { return LayerResult.Rejected(e.message ?: "Invalid name") }
        val layer = EditableLayer(newId(state, reserved), null, LayerKind.COLOR, clean, rgb and 0xffffff, visible = true, locked = false, rings = emptyList())
        val at = state.layers.indexOfFirst { it.id == aboveId }.let { if (it < 0) state.layers.size else it + 1 }
        return LayerResult.Ready(LayerEdit.Replace(EditState(state.layers.toMutableList().also { it.add(at, layer) })), layer.id)
    }

    /**
     * Combines color layers into the topmost of them. Every shape stays an independent, editable shape
     * in the same paint order, without boolean operations. One layer has one color: [rgb], or the color
     * of the topmost layer.
     */
    fun mergeLayers(state: EditState, ids: Set<String>, name: String? = null, rgb: Int? = null): LayerResult {
        val merging = state.layers.filter { it.id in ids }
        if (merging.size < 2) return LayerResult.Rejected("Select at least two layers to merge.")
        if (merging.any { it.isBacking }) return LayerResult.Rejected("The base silhouette cannot be merged. Use Regenerate Base to update it.")
        merging.firstOrNull { it.locked }?.let { return LayerResult.Rejected("“${it.name}” is locked.") }
        val top = merging.last()
        val rings = ArrayList<Ring>()
        for (layer in merging) {
            val offset = rings.size
            layer.rings.mapTo(rings) { r -> r.withParent(r.parent?.plus(offset)) }
        }
        val clean = try { Project.cleanName(name?.ifBlank { null } ?: top.name) }
            catch (e: IllegalArgumentException) { return LayerResult.Rejected(e.message ?: "Invalid name") }
        val merged = top.copy(name = clean, rgb = rgb ?: top.rgb, visible = merging.any { it.visible }, rings = rings)
        return LayerResult.Ready(LayerEdit.Replace(EditState(state.layers.mapNotNull {
            if (it.id == top.id) merged else if (it.id in ids) null else it
        })), top.id)
    }

    fun deleteLayers(state: EditState, ids: Set<String>): LayerResult {
        val doomed = state.layers.filter { it.id in ids }
        if (doomed.isEmpty()) return LayerResult.Rejected("Layer no longer exists.")
        doomed.firstOrNull { it.locked }?.let { return LayerResult.Rejected("“${it.name}” is locked.") }
        return LayerResult.Ready(LayerEdit.Replace(EditState(state.layers.filter { it.id !in ids })), null)
    }

    // ---- Selection

    /** Topmost shape under [p] on a visible layer. [prefer] wins when it also has a shape there. */
    fun hitTest(state: EditState, p: Vec, tolerance: Double, prefer: String? = null, includeBacking: Boolean = false): ShapeRef? {
        fun hit(layer: EditableLayer, edge: Double) = hitTestShape(layer.rings, p, edge)?.let { ShapeRef(layer.id, it) }
        val layers = state.layers.asReversed().filter { it.visible && (!it.isBacking || includeBacking || it.id == prefer) }
        layers.firstOrNull { it.id == prefer }?.let { hit(it, 0.0) }?.let { return it }
        // A shape that covers the point beats an outline that is merely close to it.
        return layers.firstNotNullOfOrNull { hit(it, 0.0) } ?: layers.firstNotNullOfOrNull { hit(it, tolerance) }
    }

    /**
     * Shapes inside the closed [region] on visible, unlocked layers, or only on [layerIds]. The base
     * silhouette is included only when named.
     */
    fun shapesInRegion(state: EditState, region: List<Vec>, mode: RegionMode, layerIds: Set<String>? = null): Set<ShapeRef> {
        val outline = region.filterIndexed { i, p -> i == 0 || p != region[i - 1] }
        if (outline.size < 3) return emptySet()
        val area = Bounds.of(outline)
        val found = LinkedHashSet<ShapeRef>()
        for (layer in state.layers) {
            if (!layer.visible || layer.locked || (if (layerIds == null) layer.isBacking else layer.id !in layerIds)) continue
            layer.rings.forEachIndexed { i, ring ->
                if (ring.hole) return@forEachIndexed
                val points = ring.samplePoints()
                val bounds = Bounds.of(points)
                if (!area.intersects(bounds)) return@forEachIndexed
                val crosses = crosses(points, outline)
                val enclosed = !crosses && pointInPolygon(points.first(), outline)
                val hit = enclosed || mode == RegionMode.INTERSECTING && (crosses || run {
                    // The region lies wholly inside the shape: count it only on filled area.
                    val shape = shapeDescendants(layer.rings, i).map { layer.rings[it] }
                    ringsContainPointEvenOdd(shape, outline.first())
                })
                if (hit) found += ShapeRef(layer.id, i)
            }
        }
        return found
    }

    private fun crosses(a: List<Vec>, b: List<Vec>): Boolean {
        for (i in a.indices) {
            val p = a[i]
            val q = a[(i + 1) % a.size]
            for (j in b.indices) {
                val r = b[j]
                val s = b[(j + 1) % b.size]
                if (maxOf(p.x, q.x) < minOf(r.x, s.x) || maxOf(r.x, s.x) < minOf(p.x, q.x) ||
                    maxOf(p.y, q.y) < minOf(r.y, s.y) || maxOf(r.y, s.y) < minOf(p.y, q.y)) continue
                val pq = q - p
                val rs = s - r
                if (pq.cross(r - p) * pq.cross(s - p) <= 0 && rs.cross(p - r) * rs.cross(q - r) <= 0) return true
            }
        }
        return false
    }
}

/** A layer-level edit, with the layer to select afterwards. */
sealed interface LayerResult {
    data class Ready(val edit: LayerEdit, val layerId: String?) : LayerResult
    data class Rejected(val reason: String) : LayerResult
}
