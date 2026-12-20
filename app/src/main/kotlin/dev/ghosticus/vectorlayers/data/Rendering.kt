package dev.ghosticus.vectorlayers.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.project.Project
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap

/**
 * Converts project geometry into platform paths. Fitted rings use their cubic
 * Bézier segments; Reference rings use their grid polygons. This is the same
 * geometry the SVG writer emits.
 */
object Geometry {
    fun path(rings: List<Ring>): Path = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        for (ring in rings) {
            if (ring.segments.isEmpty()) {
                ring.nodes.forEachIndexed { i, p -> if (i == 0) moveTo(p.x.toFloat(), p.y.toFloat()) else lineTo(p.x.toFloat(), p.y.toFloat()) }
            } else {
                val start = ring.segments.first().a
                moveTo(start.x.toFloat(), start.y.toFloat())
                for (s in ring.segments) {
                    val c1 = s.c1
                    val c2 = s.c2
                    if (c1 == null || c2 == null) lineTo(s.b.x.toFloat(), s.b.y.toFloat())
                    else cubicTo(c1.x.toFloat(), c1.y.toFloat(), c2.x.toFloat(), c2.y.toFloat(), s.b.x.toFloat(), s.b.y.toFloat())
                }
            }
            close()
        }
    }
}

/** Caches one path per geometry list; recoloring or renaming reuses the cached path. */
class PathCache {
    private val cache = IdentityHashMap<List<Ring>, Path>()

    @Synchronized
    fun get(rings: List<Ring>): Path = cache.getOrPut(rings) { Geometry.path(rings) }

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
