package dev.ghosticus.vectorlayers.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.edit.AnchorMode
import dev.ghosticus.vectorlayers.core.edit.AnchorRef
import dev.ghosticus.vectorlayers.core.edit.BooleanOps
import dev.ghosticus.vectorlayers.core.edit.Bounds
import dev.ghosticus.vectorlayers.core.edit.HandleHit
import dev.ghosticus.vectorlayers.core.edit.detectAnchorMode
import dev.ghosticus.vectorlayers.core.edit.hitTestAnchor
import dev.ghosticus.vectorlayers.core.edit.hitTestHandle
import dev.ghosticus.vectorlayers.core.edit.hitTestHole
import dev.ghosticus.vectorlayers.core.edit.hitTestSegment
import dev.ghosticus.vectorlayers.core.edit.hitTestShape
import dev.ghosticus.vectorlayers.core.edit.moveAnchorHandle
import dev.ghosticus.vectorlayers.core.edit.moveRingAnchors
import dev.ghosticus.vectorlayers.core.edit.ringBounds
import dev.ghosticus.vectorlayers.core.edit.shapeDescendants
import dev.ghosticus.vectorlayers.core.edit.toSegments
import dev.ghosticus.vectorlayers.core.edit.translated
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditState
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.data.PathCache
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pan and pinch-zoom view of the project. Renders the same Bézier geometry
 * the exporters write, in paint order, over a checkerboard for transparency.
 */
@Composable
fun VectorCanvas(
    project: Project,
    source: ImageBitmap?,
    paths: PathCache,
    mode: ViewMode,
    selectedId: String?,
    compare: Float,
    onCompare: (Float) -> Unit,
    modifier: Modifier = Modifier,
    vm: AppViewModel? = null
) {
    val w = project.source.width.toFloat()
    val h = project.source.height.toFloat()
    var view by remember { mutableStateOf(IntSize.Zero) }
    var scale by rememberSaveable(project.id) { mutableFloatStateOf(0f) }
    var ox by rememberSaveable(project.id) { mutableFloatStateOf(0f) }
    var oy by rememberSaveable(project.id) { mutableFloatStateOf(0f) }
    // While the drawing is fitted, a resize (rotation, compare slider, panel) re-fits it
    // instead of leaving it at a stale zoom; once the user zooms or pans, their view is kept.
    var fitted by rememberSaveable(project.id) { mutableStateOf(true) }
    fun fitScale() = if (view.width == 0) 1f else min(view.width * 0.92f / w, view.height * 0.92f / h)
    fun fit() {
        val s = fitScale()
        scale = s
        ox = (view.width - w * s) / 2
        oy = (view.height - h * s) / 2
        fitted = true
    }
    val ink = MaterialTheme.colorScheme.onSurface
    val accent = MaterialTheme.colorScheme.primary
    val backdrop = MaterialTheme.colorScheme.surfaceContainer
    Column(modifier) {
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged {
            val old = view
            view = it
            if (old == IntSize.Zero || scale == 0f || fitted) fit() else {
                ox += (it.width - old.width) / 2f
                oy += (it.height - old.height) / 2f
            }
        }) {
            Canvas(Modifier.fillMaxSize()
                .semantics { contentDescription = "${mode.label} view of ${project.name}" }
                .pointerInput(project.id) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val fit = fitScale()
                        val next = (scale * zoom).coerceIn(fit * 0.5f, max(fit * 40f, 24f))
                        val k = next / scale
                        ox = (ox - centroid.x) * k + centroid.x + pan.x
                        oy = (oy - centroid.y) * k + centroid.y + pan.y
                        scale = next
                        fitted = false
                    }
                }
                .pointerInput(project.id, vm?.editTool, selectedId) {
                    detectTapGestures(
                        onTap = { p ->
                            val v = vm ?: return@detectTapGestures
                            if (v.editTool == EditTool.INSPECT || scale <= 0f) return@detectTapGestures
                            val imgPt = Vec(((p.x - ox) / scale).toDouble(), ((p.y - oy) / scale).toDouble())
                            val layer = selectedId?.let { project.state.layer(it) } ?: return@detectTapGestures
                            val tol = 22.0 / scale
                            when (v.editTool) {
                                EditTool.SHAPE -> {
                                    val holeHit = hitTestHole(layer.rings, imgPt)
                                    val shapeHit = hitTestShape(layer.rings, imgPt, tol)
                                    when {
                                        holeHit != null && !v.selectSeveral -> v.selectHole(holeHit)
                                        shapeHit != null -> v.selectShape(shapeHit, additive = v.selectSeveral)
                                        else -> v.clearSelection()
                                    }
                                }
                                EditTool.NODE -> {
                                    val visibleRings = v.visibleRingIndicesForNodeEdit()
                                    val anchorHit = hitTestAnchor(layer.rings, visibleRings, imgPt, tol)
                                    if (anchorHit != null) {
                                        v.selectAnchor(anchorHit, additive = false)
                                    } else {
                                        val segHit = hitTestSegment(layer.rings, visibleRings, imgPt, tol)
                                        if (segHit != null) {
                                            v.selectedSegment = segHit.ringIndex to segHit.segmentIndex
                                            v.selectedAnchors = emptySet()
                                        } else {
                                            val shapeHit = hitTestShape(layer.rings, imgPt, tol)
                                            if (shapeHit != null) v.selectShape(shapeHit, additive = false)
                                        }
                                    }
                                }
                                EditTool.INSPECT -> Unit
                            }
                        },
                        onDoubleTap = { p ->
                            val fit = fitScale()
                            if (scale > fit * 1.5f) fit() else {
                                val next = fit * 3f
                                val k = next / scale
                                ox = (ox - p.x) * k + p.x
                                oy = (oy - p.y) * k + p.y
                                scale = next
                                fitted = false
                            }
                        }
                    )
                }
            ) {
                drawRect(backdrop)
                if (scale <= 0f) return@Canvas
                val activeState = vm?.currentDisplayState ?: project.state
                withTransform({
                    translate(ox, oy)
                    scale(scale, scale, pivot = Offset.Zero)
                }) {
                    // Visible part of the image, in image coordinates.
                    val left = max(0f, -ox / scale)
                    val top = max(0f, -oy / scale)
                    val right = min(w, (size.width - ox) / scale)
                    val bottom = min(h, (size.height - oy) / scale)
                    if (right > left && bottom > top) checker(left, top, right, bottom, 10.dp.toPx() / scale)
                    fun fill(layer: EditableLayer, alpha: Float = 1f) =
                        drawPath(paths.get(layer.rings).asComposePath(), layer.rgb.toColor().copy(alpha = alpha))
                    fun vectors() = activeState.layers.forEach { if (it.visible) fill(it) }
                    fun original() = source?.let {
                        drawImage(it, IntOffset.Zero, IntSize(it.width, it.height), IntOffset.Zero, IntSize(w.toInt(), h.toInt()),
                            filterQuality = if (scale >= 2f) FilterQuality.None else FilterQuality.Low)
                    }
                    when (mode) {
                        ViewMode.VECTOR -> vectors()
                        ViewMode.ORIGINAL -> original()
                        ViewMode.COMPARE -> {
                            val split = w * compare
                            clipRect(0f, 0f, split, h) { original() }
                            clipRect(split, 0f, w, h) { vectors() }
                            drawLine(accent, Offset(split, 0f), Offset(split, h), strokeWidth = 2.dp.toPx() / scale)
                        }
                        ViewMode.LAYER -> {
                            activeState.layers.forEach { if (it.id != selectedId && it.visible) fill(it, 0.12f) }
                            activeState.layer(selectedId ?: "")?.let { fill(it) }
                        }
                        ViewMode.OUTLINES -> {
                            val stroke = Stroke(width = 1.2.dp.toPx() / scale)
                            activeState.layers.forEach { layer ->
                                if (layer.visible && layer.id != selectedId)
                                    drawPath(paths.get(layer.rings).asComposePath(), ink.copy(alpha = 0.75f), style = stroke)
                            }
                            activeState.layer(selectedId ?: "")?.let {
                                drawPath(paths.get(it.rings).asComposePath(), accent, style = Stroke(width = 2.4.dp.toPx() / scale))
                            }
                        }
                    }
                    // Touch-friendly editing overlay when Shape or Node tool is active.
                    if (vm != null && selectedId != null) {
                        val inv = 1f / scale
                        val layer = activeState.layer(selectedId)
                        if (layer != null) {
                            if (vm.previewFragments) {
                                val frags = BooleanOps.findSmallFragments(layer.rings, vm.fragmentThresholdPx2)
                                val amber = Color(0xFFFF9800)
                                for (frag in frags) {
                                    val b = frag.bounds
                                    drawRect(
                                        amber.copy(alpha = 0.28f),
                                        Offset(b.minX.toFloat() - 2f * inv, b.minY.toFloat() - 2f * inv),
                                        Size(b.width.toFloat() + 4f * inv, b.height.toFloat() + 4f * inv)
                                    )
                                }
                            }
                            if (vm.editTool != EditTool.INSPECT) {
                                vm.selectedHole?.let { hi ->
                                    layer.rings.getOrNull(hi)?.let { hole ->
                                        drawPath(paths.get(listOf(hole)).asComposePath(), Color(0xFFE91E63), style = Stroke(width = 2.5.dp.toPx() * inv))
                                    }
                                }
                                if (vm.selectedShapes.isNotEmpty()) {
                                    val allIdx = vm.selectedShapes.flatMap { shapeDescendants(layer.rings, it) }.toSet()
                                    val selectedRings = allIdx.mapNotNull { layer.rings.getOrNull(it) }
                                    drawPath(paths.get(selectedRings).asComposePath(), accent, style = Stroke(width = 2.2.dp.toPx() * inv))
                                    if (vm.editTool == EditTool.SHAPE) {
                                        Bounds.unionAll(selectedRings.map { it.ringBounds() })?.let { b ->
                                            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx() * inv, 4.dp.toPx() * inv))
                                            drawRect(
                                                accent,
                                                Offset(b.minX.toFloat(), b.minY.toFloat()),
                                                Size(b.width.toFloat(), b.height.toFloat()),
                                                style = Stroke(width = 1.6.dp.toPx() * inv, pathEffect = dash)
                                            )
                                        }
                                    }
                                }
                                if (vm.editTool == EditTool.NODE) {
                                    for (ri in vm.visibleRingIndicesForNodeEdit()) {
                                        val ring = layer.rings.getOrNull(ri) ?: continue
                                        val segs = ring.toSegments()
                                        vm.selectedSegment?.let { (sr, ss) ->
                                            if (sr == ri && ss in segs.indices) {
                                                val s = segs[ss]
                                                val c1 = s.c1
                                                val c2 = s.c2
                                                val segPath = androidx.compose.ui.graphics.Path().apply {
                                                    moveTo(s.a.x.toFloat(), s.a.y.toFloat())
                                                    if (c1 != null && c2 != null) {
                                                        cubicTo(c1.x.toFloat(), c1.y.toFloat(), c2.x.toFloat(), c2.y.toFloat(), s.b.x.toFloat(), s.b.y.toFloat())
                                                    } else lineTo(s.b.x.toFloat(), s.b.y.toFloat())
                                                }
                                                drawPath(segPath, Color(0xFFFF5722), style = Stroke(width = 3.2.dp.toPx() * inv))
                                            }
                                        }
                                        for (ai in segs.indices) {
                                            val ref = AnchorRef(ri, ai)
                                            val isSelected = ref in vm.selectedAnchors
                                            val anchor = Offset(segs[ai].a.x.toFloat(), segs[ai].a.y.toFloat())
                                            val r = (if (isSelected) 7.dp.toPx() else 5.dp.toPx()) * inv
                                            drawCircle(if (isSelected) accent else Color.White, radius = r, center = anchor)
                                            drawCircle(accent, radius = r, center = anchor, style = Stroke(width = 1.6.dp.toPx() * inv))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 2.dp, shadowElevation = 2.dp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${(scale / max(fitScale(), 1e-6f) * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 12.dp))
                    IconButton(onClick = { fit() }) { Icon(AppIcons.Fit, contentDescription = "Fit to view") }
                }
            }
        }
        if (mode == ViewMode.COMPARE) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Original", style = MaterialTheme.typography.labelMedium)
            Slider(value = compare, onValueChange = onCompare, modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
                .semantics { contentDescription = "Comparison divider" })
            Text("Vector", style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Checkerboard over the visible image area, with cells of a constant on-screen size. */
private fun DrawScope.checker(left: Float, top: Float, right: Float, bottom: Float, cell: Float) {
    drawRect(Color(0xFFF7F7F7), Offset(left, top), Size(right - left, bottom - top))
    val dark = Color(0xFFE2E2E2)
    var j = floor(top / cell).toInt()
    while (j * cell < bottom) {
        var i = floor(left / cell).toInt()
        if ((i + j) % 2 != 0) i++
        while (i * cell < right) {
            val x = max(left, i * cell)
            val y = max(top, j * cell)
            val x2 = min(right, (i + 1) * cell)
            val y2 = min(bottom, (j + 1) * cell)
            if (x2 > x && y2 > y) drawRect(dark, Offset(x, y), Size(x2 - x, y2 - y))
            i += 2
        }
        j++
    }
}
