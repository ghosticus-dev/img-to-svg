package dev.ghosticus.vectorlayers.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import dev.ghosticus.vectorlayers.core.PixelRect
import dev.ghosticus.vectorlayers.core.detectBackground
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.workflow.BackgroundChoice
import dev.ghosticus.vectorlayers.desktop.platform.Images
import dev.ghosticus.vectorlayers.desktop.ui.CanvasDragger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Cursor
import kotlin.math.abs
import kotlin.math.roundToInt

/** The pixels a conversion would remove: their color, their share of the converted area and an overlay. */
class BackgroundPreview(val rgb: Int?, val percent: Double, val overlay: ImageBitmap?)

/** Choosing what to convert, before converting: a rectangular area and a look at the detected background. */
class SourceTools(private val app: AppState, private val compute: CoroutineDispatcher) : CanvasDragger {
    /** While on, dragging on the image draws or adjusts the area. */
    var choosingArea by mutableStateOf(false)
        private set
    var showBackground by mutableStateOf(true)
    var background by mutableStateOf<BackgroundPreview?>(null)
        private set

    private val size: RasterSize? get() = app.staged?.source?.let { RasterSize(it.width, it.height) }

    fun chooseArea(on: Boolean) {
        choosingArea = on
        if (!on) setArea(null)
    }

    fun setArea(rect: PixelRect?) {
        if (app.converting) return
        app.options = app.options.copy(region = rect)
    }

    internal fun reset() {
        choosingArea = app.options.region != null
        background = null
    }

    /** Runs the same detection as the conversion, for the current settings. */
    suspend fun computeBackground(wait: Long = 80) {
        val image = app.staged ?: return
        val options = app.options
        if (!showBackground || options.background == BackgroundChoice.PRESERVE) { background = null; return }
        delay(wait)
        val found = withContext(compute) {
            runCatching {
                val detected = detectBackground(image.source.raster, options.toSettings())
                val area = options.region?.let { it.width.toLong() * it.height } ?: (image.source.width.toLong() * image.source.height)
                val count = detected.mask.cardinality()
                BackgroundPreview(detected.rgb, 100.0 * count / area,
                    if (count == 0) null else Images.tint(detected.mask, image.source.width, image.source.height, 0xe91e8c))
            }.getOrNull()
        }
        // The settings may have moved on meanwhile; the newer request shows its own result.
        if (app.staged === image && app.options.toSettings() == options.toSettings()) background = found
    }

    // ---- Dragging the area
    private var from: PixelRect? = null
    private var start = Offset.Zero
    private var edges = 0

    /** Which sides of the area a point grabs: 1 left, 2 right, 4 top, 8 bottom; 16 inside; 0 outside. */
    private fun grab(p: Offset, tolerance: Float): Int {
        val r = app.options.region ?: return 0
        val right = r.x + r.width
        val bottom = r.y + r.height
        if (p.x < r.x - tolerance || p.x > right + tolerance || p.y < r.y - tolerance || p.y > bottom + tolerance) return 0
        var hit = 0
        if (abs(p.x - r.x) <= tolerance) hit = hit or 1 else if (abs(p.x - right) <= tolerance) hit = hit or 2
        if (abs(p.y - r.y) <= tolerance) hit = hit or 4 else if (abs(p.y - bottom) <= tolerance) hit = hit or 8
        return if (hit == 0) 16 else hit
    }

    override fun press(p: Offset, tolerance: Float): Boolean {
        if (!choosingArea || app.converting) return false
        edges = grab(p, tolerance)
        from = app.options.region.takeIf { edges != 0 }
        start = p
        return true
    }

    override fun drag(p: Offset) {
        val size = size ?: return
        val r = from
        val dx = p.x - start.x
        val dy = p.y - start.y
        setArea(when {
            r == null -> PixelRect.between(start.x.toDouble(), start.y.toDouble(), p.x.toDouble(), p.y.toDouble(), size)
            edges == 16 -> PixelRect((r.x + dx).roundToInt().coerceIn(0, size.width - r.width), (r.y + dy).roundToInt().coerceIn(0, size.height - r.height), r.width, r.height)
            else -> PixelRect.between(
                (r.x + if (edges and 1 != 0) dx.roundToInt() else 0).toDouble(), (r.y + if (edges and 4 != 0) dy.roundToInt() else 0).toDouble(),
                (r.x + r.width + if (edges and 2 != 0) dx.roundToInt() else 0).toDouble(), (r.y + r.height + if (edges and 8 != 0) dy.roundToInt() else 0).toDouble(), size)
                ?: return
        })
    }

    override fun release() { from = null }

    override fun cursor(p: Offset, tolerance: Float): Int? = if (!choosingArea) null else when (grab(p, tolerance)) {
        0 -> Cursor.CROSSHAIR_CURSOR
        1 -> Cursor.W_RESIZE_CURSOR
        2 -> Cursor.E_RESIZE_CURSOR
        4 -> Cursor.N_RESIZE_CURSOR
        8 -> Cursor.S_RESIZE_CURSOR
        5 -> Cursor.NW_RESIZE_CURSOR
        6 -> Cursor.NE_RESIZE_CURSOR
        9 -> Cursor.SW_RESIZE_CURSOR
        10 -> Cursor.SE_RESIZE_CURSOR
        else -> Cursor.MOVE_CURSOR
    }
}
