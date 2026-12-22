package dev.ghosticus.vectorlayers.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import dev.ghosticus.vectorlayers.core.PathGeometry
import dev.ghosticus.vectorlayers.core.PathSink
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.project.Project
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap

/** Android adapter for [PathGeometry]: the same geometry the SVG writer emits, as a non-zero android Path. */
object Geometry {
    fun path(rings: List<Ring>): Path = Path().apply {
        fillType = Path.FillType.WINDING
        PathGeometry.emit(rings, object : PathSink {
            override fun moveTo(x: Double, y: Double) = this@apply.moveTo(x.toFloat(), y.toFloat())
            override fun lineTo(x: Double, y: Double) = this@apply.lineTo(x.toFloat(), y.toFloat())
            override fun cubicTo(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double) =
                this@apply.cubicTo(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), x.toFloat(), y.toFloat())
            override fun close() = this@apply.close()
        })
    }
}

/** Caches one path per geometry list; recoloring or renaming reuses the cached path. */
class PathCache {
    private val cache = IdentityHashMap<List<Ring>, Path>()

    @Synchronized
    fun get(rings: List<Ring>): Path {
        // Previews create new geometry for every frame; do not keep it all.
        if (cache.size > 400) cache.clear()
        return cache.getOrPut(rings) { Geometry.path(rings) }
    }

    @Synchronized
    fun clear() = cache.clear()
}

object Thumbnails {
    /** Renders visible layers, fitted to a square, as PNG bytes. */
    fun render(project: Project, cache: PathCache, size: Int = 360): ByteArray {
        val w = project.source.width.toFloat()
        val h = project.source.height.toFloat()
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val scale = size * 0.9f / maxOf(w, h)
        canvas.translate((size - w * scale) / 2, (size - h * scale) / 2)
        canvas.scale(scale, scale)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        for (layer in project.state.layers) if (layer.visible) {
            paint.color = 0xff000000.toInt() or layer.rgb
            canvas.drawPath(cache.get(layer.rings), paint)
        }
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }
}
