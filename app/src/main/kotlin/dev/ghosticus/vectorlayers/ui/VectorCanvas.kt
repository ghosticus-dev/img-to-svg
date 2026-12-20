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
    modifier: Modifier = Modifier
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
                .pointerInput(project.id) {
                    detectTapGestures(onDoubleTap = { p ->
                        val fit = fitScale()
                        if (scale > fit * 1.5f) fit() else {
                            val next = fit * 3f
                            val k = next / scale
                            ox = (ox - p.x) * k + p.x
                            oy = (oy - p.y) * k + p.y
                            scale = next
                            fitted = false
                        }
                    })
                }
            ) {
                drawRect(backdrop)
                if (scale <= 0f) return@Canvas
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
                    fun vectors() = project.state.layers.forEach { if (it.visible) fill(it) }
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
                            project.state.layers.forEach { if (it.id != selectedId && it.visible) fill(it, 0.12f) }
                            project.state.layer(selectedId ?: "")?.let { fill(it) }
                        }
                        ViewMode.OUTLINES -> {
                            val stroke = Stroke(width = 1.2.dp.toPx() / scale)
                            project.state.layers.forEach { layer ->
                                if (layer.visible && layer.id != selectedId)
                                    drawPath(paths.get(layer.rings).asComposePath(), ink.copy(alpha = 0.75f), style = stroke)
                            }
                            project.state.layer(selectedId ?: "")?.let {
                                drawPath(paths.get(it.rings).asComposePath(), accent, style = Stroke(width = 2.4.dp.toPx() / scale))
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
