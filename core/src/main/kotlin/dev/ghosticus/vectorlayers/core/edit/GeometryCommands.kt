package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditState
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import kotlin.math.abs

/**
 * Result of computing a geometry edit command: either a validated [LayerEdit] (with optional
 * non-blocking warnings such as overlay extending past backing) or a rejection with a readable reason.
 */
sealed interface GeometryCommandResult {
    data class Ready(val edit: LayerEdit, val warnings: List<ValidationIssue> = emptyList()) : GeometryCommandResult
    data class Rejected(val reason: String, val issues: List<ValidationIssue> = emptyList()) : GeometryCommandResult
}

/**
 * High-level, deterministic, platform-independent geometry editing commands shared by Windows and Android.
 * Every command validates its output before returning [GeometryCommandResult.Ready].
 */
object GeometryCommands {

    private fun checkUnlocked(state: EditState, layerId: String): String? {
        val layer = state.layer(layerId) ?: return "Layer no longer exists."
        if (layer.locked) return "“${layer.name}” is locked."
        return null
    }

    private fun finalizeSingleLayer(
        state: EditState,
        layerId: String,
        newRings: List<Ring>,
        size: RasterSize,
        layerMode: LayerMode
    ): GeometryCommandResult {
        val layer = state.layer(layerId) ?: return GeometryCommandResult.Rejected("Layer no longer exists.")
        val updatedLayer = layer.copy(rings = newRings)
        val report = GeometryValidator.validateLayer(updatedLayer, size)
        if (!report.isValid) {
            return GeometryCommandResult.Rejected(report.errors.first().message, report.errors)
        }
        val nextState = EditState(state.layers.map { if (it.id == layerId) updatedLayer else it })
        val warnings = mutableListOf<ValidationIssue>()
        if (layerMode == LayerMode.STACKED && state.backing != null) {
            warnings.addAll(GeometryValidator.checkOverlaysWithinBacking(nextState, size))
        } else if (layerMode == LayerMode.SEPARATED) {
            warnings.addAll(GeometryValidator.checkSharedBoundaryDrift(state, nextState, layerId))
        }
        return GeometryCommandResult.Ready(LayerEdit.ReplaceRings(layerId, newRings), warnings)
    }

    /** Translates selected shapes (exterior + associated holes) by ([dx], [dy]). */
    fun translateShapes(
        state: EditState,
        layerId: String,
        shapeRoots: Set<Int>,
        dx: Double,
        dy: Double,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        val layer = state.layer(layerId)!!
        if (shapeRoots.isEmpty()) return GeometryCommandResult.Rejected("No shape selected.")
        if (dx == 0.0 && dy == 0.0) return GeometryCommandResult.Ready(LayerEdit.ReplaceRings(layerId, layer.rings))
        val affected = shapeRoots.flatMap { shapeDescendants(layer.rings, it) }.toSet()
        return try {
            val next = layer.rings.mapIndexed { i, r -> if (i in affected) r.translated(dx, dy, size) else r }
            finalizeSingleLayer(state, layerId, next, size, layerMode)
        } catch (e: IllegalArgumentException) {
            GeometryCommandResult.Rejected(e.message ?: "Move failed.")
        }
    }

    /** Resizes selected shapes around their combined bounding box pivot. */
    fun resizeShapes(
        state: EditState,
        layerId: String,
        shapeRoots: Set<Int>,
        scaleX: Double,
        scaleY: Double,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED,
        pivot: Vec? = null
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        if (!scaleX.isFinite() || !scaleY.isFinite() || abs(scaleX) < 0.01 || abs(scaleY) < 0.01) {
            return GeometryCommandResult.Rejected("Scale must be at least 1%.")
        }
        val layer = state.layer(layerId)!!
        val affected = shapeRoots.flatMap { shapeDescendants(layer.rings, it) }.toSet()
        if (affected.isEmpty()) return GeometryCommandResult.Rejected("No shape selected.")
        val combinedBounds = Bounds.unionAll(affected.map { layer.rings[it].ringBounds() })
            ?: return GeometryCommandResult.Rejected("No geometry selected.")
        val px = pivot?.x ?: combinedBounds.centerX
        val py = pivot?.y ?: combinedBounds.centerY
        return try {
            val next = layer.rings.mapIndexed { i, r -> if (i in affected) r.scaled(scaleX, scaleY, px, py, size) else r }
            finalizeSingleLayer(state, layerId, next, size, layerMode)
        } catch (e: IllegalArgumentException) {
            GeometryCommandResult.Rejected(e.message ?: "Resize failed.")
        }
    }

    /** Deletes selected shapes and their attached holes from [layerId]. */
    fun deleteShapes(
        state: EditState,
        layerId: String,
        shapeRoots: Set<Int>,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        val layer = state.layer(layerId)!!
        val next = BooleanOps.removeShapes(layer.rings, shapeRoots)
        if (next.size == layer.rings.size) return GeometryCommandResult.Rejected("No shapes were deleted.")
        return finalizeSingleLayer(state, layerId, next, size, layerMode)
    }

    /** Moves selected shapes (and their holes) from [fromLayerId] to [toLayerId] in one atomic undoable step. */
    fun moveShapesToLayer(
        state: EditState,
        fromLayerId: String,
        toLayerId: String,
        shapeRoots: Set<Int>,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        if (fromLayerId == toLayerId) return GeometryCommandResult.Rejected("Choose a different target layer.")
        checkUnlocked(state, fromLayerId)?.let { return GeometryCommandResult.Rejected(it) }
        checkUnlocked(state, toLayerId)?.let { return GeometryCommandResult.Rejected(it) }
        val from = state.layer(fromLayerId)!!
        val to = state.layer(toLayerId)!!
        if (to.isBacking) {
            return GeometryCommandResult.Rejected("Cannot move shapes into the base silhouette. Use Regenerate Base to update the backing.")
        }
        val validRoots = shapeRoots.filter { it in from.rings.indices && !from.rings[it].hole }
        if (validRoots.isEmpty()) return GeometryCommandResult.Rejected("No shapes selected.")

        val moveIndices = validRoots.flatMap { shapeDescendants(from.rings, it) }.toSet()
        val movedRaw = moveIndices.sorted().map { from.rings[it] }
        val remaining = BooleanOps.removeShapes(from.rings, validRoots.toSet())

        // Remap parent indices inside the moved group appended after to.rings.
        val indexMap = HashMap<Int, Int>()
        val baseOffset = to.rings.size
        moveIndices.sorted().forEachIndexed { pos, oldIdx -> indexMap[oldIdx] = baseOffset + pos }
        val movedAppended = movedRaw.map { r ->
            val newParent = r.parent?.let { indexMap[it] }
            val newHole = if (r.hole && newParent == null) false else r.hole
            Ring(r.nodes, newParent, newHole, r.segments)
        }
        val combinedTarget = to.rings + movedAppended

        val nextFrom = from.copy(rings = remaining)
        val nextTo = to.copy(rings = combinedTarget)
        val fromReport = GeometryValidator.validateLayer(nextFrom, size)
        if (!fromReport.isValid) return GeometryCommandResult.Rejected(fromReport.errors.first().message, fromReport.errors)
        val toReport = GeometryValidator.validateLayer(nextTo, size)
        if (!toReport.isValid) return GeometryCommandResult.Rejected(toReport.errors.first().message, toReport.errors)

        val nextState = EditState(state.layers.map {
            when (it.id) {
                fromLayerId -> nextFrom
                toLayerId -> nextTo
                else -> it
            }
        })
        val warnings = if (layerMode == LayerMode.STACKED && nextState.backing != null) {
            GeometryValidator.checkOverlaysWithinBacking(nextState, size)
        } else emptyList()
        return GeometryCommandResult.Ready(LayerEdit.Replace(nextState), warnings)
    }

    /** Fills (removes) an individual internal hole ring. */
    fun fillHole(
        state: EditState,
        layerId: String,
        holeRingIndex: Int,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        val layer = state.layer(layerId)!!
        if (holeRingIndex !in layer.rings.indices || !layer.rings[holeRingIndex].hole) {
            return GeometryCommandResult.Rejected("Selected contour is not a hole.")
        }
        val next = BooleanOps.fillHole(layer.rings, holeRingIndex)
        return finalizeSingleLayer(state, layerId, next, size, layerMode)
    }

    /** Removes isolated fragments with area <= [maxAreaPx2]. */
    fun removeSmallFragments(
        state: EditState,
        layerId: String,
        maxAreaPx2: Double,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        val layer = state.layer(layerId)!!
        val frags = BooleanOps.findSmallFragments(layer.rings, maxAreaPx2).map { it.rootIndex }.toSet()
        if (frags.isEmpty()) return GeometryCommandResult.Rejected("No fragments smaller than ${maxAreaPx2.toInt()} px².")
        val next = BooleanOps.removeShapes(layer.rings, frags)
        return finalizeSingleLayer(state, layerId, next, size, layerMode)
    }

    /** Unions the selected shapes in [layerId]. Unaffected rings keep their exact Bézier geometry. */
    fun unionSelectedShapes(
        state: EditState,
        layerId: String,
        shapeRoots: Set<Int>,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        if (shapeRoots.size < 2) return GeometryCommandResult.Rejected("Select at least 2 shapes to union.")
        val layer = state.layer(layerId)!!
        val next = BooleanOps.unionShapes(layer.rings, shapeRoots, size)
        if (layer.isBacking && next.any { it.hole || it.parent != null }) {
            return GeometryCommandResult.Rejected("Unioning these contours on the base silhouette would enclose an internal hole.")
        }
        return finalizeSingleLayer(state, layerId, next, size, layerMode)
    }

    /** Subtracts [clipRoots] from [subjectRoot] in [layerId]. Unaffected rings keep their exact Bézier geometry. */
    fun subtractSelectedShapes(
        state: EditState,
        layerId: String,
        subjectRoot: Int,
        clipRoots: Set<Int>,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        if (clipRoots.isEmpty()) return GeometryCommandResult.Rejected("Select a shape to subtract.")
        val layer = state.layer(layerId)!!
        val next = BooleanOps.subtractShapes(layer.rings, subjectRoot, clipRoots, size)
        if (layer.isBacking && next.any { it.hole || it.parent != null }) {
            return GeometryCommandResult.Rejected("Subtracting on the base silhouette cannot create internal holes or nested contours.")
        }
        return finalizeSingleLayer(state, layerId, next, size, layerMode)
    }

    /** Explicitly regenerates the backing silhouette from current non-backing layers. */
    fun regenerateBacking(
        state: EditState,
        size: RasterSize
    ): GeometryCommandResult {
        val backing = state.backing ?: return GeometryCommandResult.Rejected("This project has no base silhouette layer.")
        if (backing.locked) return GeometryCommandResult.Rejected("Unlock the base silhouette before regenerating it.")
        val newRings = BooleanOps.regenerateBacking(state.layers, size)
        if (newRings.isEmpty()) return GeometryCommandResult.Rejected("No artwork remains to build a base silhouette.")
        return finalizeSingleLayer(state, backing.id, newRings, size, LayerMode.STACKED)
    }

    // ---- Node & curve commands ----

    fun moveAnchors(
        state: EditState,
        layerId: String,
        anchors: Set<AnchorRef>,
        dx: Double,
        dy: Double,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED,
        linkSharedBoundaries: Boolean = false
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        if (anchors.isEmpty()) return GeometryCommandResult.Rejected("No anchors selected.")
        val layer = state.layer(layerId)!!
        return try {
            if (linkSharedBoundaries && layerMode == LayerMode.SEPARATED) {
                moveAnchorsLinked(state, layerId, anchors, dx, dy, size)
            } else {
                val byRing = anchors.groupBy({ it.ringIndex }, { it.anchorIndex })
                val next = layer.rings.mapIndexed { i, r ->
                    val indices = byRing[i]?.toSet()
                    if (indices.isNullOrEmpty()) r else moveRingAnchors(r, indices, dx, dy, size)
                }
                finalizeSingleLayer(state, layerId, next, size, layerMode)
            }
        } catch (e: IllegalArgumentException) {
            GeometryCommandResult.Rejected(e.message ?: "Cannot move anchors.")
        }
    }

    private fun moveAnchorsLinked(
        state: EditState,
        layerId: String,
        anchors: Set<AnchorRef>,
        dx: Double,
        dy: Double,
        size: RasterSize
    ): GeometryCommandResult {
        val sourceLayer = state.layer(layerId)!!
        val targetCoords = anchors.mapNotNull { ref ->
            sourceLayer.rings.getOrNull(ref.ringIndex)?.toSegments()?.getOrNull(ref.anchorIndex)?.a
        }
        val tol = GeometryValidator.SHARED_BOUNDARY_TOLERANCE
        // Reject rather than silently breaking a shared boundary when an adjacent layer is locked.
        for (layer in state.layers) {
            if (layer.id == layerId || !layer.locked) continue
            val sharesAnchor = layer.rings.any { ring ->
                ring.toSegments().any { seg -> targetCoords.any { (seg.a - it).length() <= tol } }
            }
            if (sharesAnchor) {
                return GeometryCommandResult.Rejected(
                    "Cannot move linked boundary: adjacent layer “${layer.name}” is locked. Unlock it or disable Link boundaries for an independent edit."
                )
            }
        }
        val updatedLayers = state.layers.map { layer ->
            val matchedByRing = HashMap<Int, MutableSet<Int>>()
            layer.rings.forEachIndexed { ri, ring ->
                ring.toSegments().forEachIndexed { ai, seg ->
                    val isDirect = layer.id == layerId && AnchorRef(ri, ai) in anchors
                    val isLinked = targetCoords.any { (seg.a - it).length() <= tol }
                    if (isDirect || isLinked) matchedByRing.getOrPut(ri) { mutableSetOf() }.add(ai)
                }
            }
            if (matchedByRing.isEmpty()) layer else {
                val nextRings = layer.rings.mapIndexed { ri, r ->
                    val idxs = matchedByRing[ri]
                    if (idxs.isNullOrEmpty()) r else moveRingAnchors(r, idxs, dx, dy, size)
                }
                layer.copy(rings = nextRings)
            }
        }
        val nextState = EditState(updatedLayers)
        val report = GeometryValidator.validateState(nextState, size, LayerMode.SEPARATED, checkBackingContainment = false)
        if (!report.isValid) return GeometryCommandResult.Rejected(report.errors.first().message, report.errors)
        return GeometryCommandResult.Ready(LayerEdit.Replace(nextState))
    }

    fun insertAnchor(
        state: EditState,
        layerId: String,
        ringIndex: Int,
        segmentIndex: Int,
        t: Double,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        val layer = state.layer(layerId)!!
        val ring = layer.rings.getOrNull(ringIndex) ?: return GeometryCommandResult.Rejected("Contour no longer exists.")
        return try {
            val next = layer.rings.toMutableList().also { it[ringIndex] = insertAnchorOnSegment(ring, segmentIndex, t, size) }
            finalizeSingleLayer(state, layerId, next, size, layerMode)
        } catch (e: IllegalArgumentException) {
            GeometryCommandResult.Rejected(e.message ?: "Cannot insert anchor.")
        }
    }

    fun deleteAnchor(
        state: EditState,
        layerId: String,
        anchor: AnchorRef,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        val layer = state.layer(layerId)!!
        val ring = layer.rings.getOrNull(anchor.ringIndex) ?: return GeometryCommandResult.Rejected("Contour no longer exists.")
        return try {
            val next = layer.rings.toMutableList().also { it[anchor.ringIndex] = deleteAnchorAt(ring, anchor.anchorIndex, size) }
            finalizeSingleLayer(state, layerId, next, size, layerMode)
        } catch (e: IllegalArgumentException) {
            GeometryCommandResult.Rejected(e.message ?: "Cannot delete anchor.")
        }
    }

    fun moveHandle(
        state: EditState,
        layerId: String,
        hit: HandleHit,
        target: Vec,
        mode: AnchorMode,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        val layer = state.layer(layerId)!!
        val ring = layer.rings.getOrNull(hit.anchor.ringIndex) ?: return GeometryCommandResult.Rejected("Contour no longer exists.")
        return try {
            val next = layer.rings.toMutableList().also {
                it[hit.anchor.ringIndex] = moveAnchorHandle(ring, hit.anchor.anchorIndex, hit.outgoing, target, mode, size)
            }
            finalizeSingleLayer(state, layerId, next, size, layerMode)
        } catch (e: IllegalArgumentException) {
            GeometryCommandResult.Rejected(e.message ?: "Cannot move handle.")
        }
    }

    fun convertSegment(
        state: EditState,
        layerId: String,
        ringIndex: Int,
        segmentIndex: Int,
        toCurve: Boolean,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        val layer = state.layer(layerId)!!
        val ring = layer.rings.getOrNull(ringIndex) ?: return GeometryCommandResult.Rejected("Contour no longer exists.")
        return try {
            val next = layer.rings.toMutableList().also { it[ringIndex] = setSegmentCurve(ring, segmentIndex, toCurve, size) }
            finalizeSingleLayer(state, layerId, next, size, layerMode)
        } catch (e: IllegalArgumentException) {
            GeometryCommandResult.Rejected(e.message ?: "Cannot convert segment.")
        }
    }

    fun convertAnchorMode(
        state: EditState,
        layerId: String,
        anchor: AnchorRef,
        mode: AnchorMode,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED
    ): GeometryCommandResult {
        checkUnlocked(state, layerId)?.let { return GeometryCommandResult.Rejected(it) }
        val layer = state.layer(layerId)!!
        val ring = layer.rings.getOrNull(anchor.ringIndex) ?: return GeometryCommandResult.Rejected("Contour no longer exists.")
        return try {
            val next = layer.rings.toMutableList().also { it[anchor.ringIndex] = setAnchorMode(ring, anchor.anchorIndex, mode, size) }
            finalizeSingleLayer(state, layerId, next, size, layerMode)
        } catch (e: IllegalArgumentException) {
            GeometryCommandResult.Rejected(e.message ?: "Cannot update anchor mode.")
        }
    }
}
