package dev.ghosticus.vectorlayers.desktop.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.ghosticus.vectorlayers.core.Metadata
import dev.ghosticus.vectorlayers.core.PathGeometry
import dev.ghosticus.vectorlayers.core.PathSink
import dev.ghosticus.vectorlayers.core.Raster
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.Project
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PathFillMode
import org.jetbrains.skia.Surface
import java.util.IdentityHashMap
import org.jetbrains.skia.Path as SkiaPath

/** Desktop adapters for [PathGeometry]: the geometry the SVG writer emits, as non-zero Compose or Skia paths. */
object Geometry {
    fun composePath(rings: List<Ring>): Path = Path().apply {
        fillType = PathFillType.NonZero
        PathGeometry.emit(rings, object : PathSink {
            override fun moveTo(x: Double, y: Double) = this@apply.moveTo(x.toFloat(), y.toFloat())
            override fun lineTo(x: Double, y: Double) = this@apply.lineTo(x.toFloat(), y.toFloat())
            override fun cubicTo(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double) =
                this@apply.cubicTo(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), x.toFloat(), y.toFloat())
            override fun close() = this@apply.close()
        })
    }

    fun skiaPath(rings: List<Ring>): SkiaPath = SkiaPath().apply {
        fillMode = PathFillMode.WINDING
        PathGeometry.emit(rings, object : PathSink {
            override fun moveTo(x: Double, y: Double) { this@apply.moveTo(x.toFloat(), y.toFloat()) }
            override fun lineTo(x: Double, y: Double) { this@apply.lineTo(x.toFloat(), y.toFloat()) }
            override fun cubicTo(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double) {
                this@apply.cubicTo(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), x.toFloat(), y.toFloat())
            }
            override fun close() { this@apply.closePath() }
        })
    }
}

/** One Compose path per geometry list; recoloring, renaming or hiding a layer reuses its path. */
class PathCache {
    private val cache = IdentityHashMap<List<Ring>, Path>()

    @Synchronized
    fun get(rings: List<Ring>): Path {
        // Previews create new geometry for every frame; do not keep it all.
        if (cache.size > LIMIT) cache.clear()
        return cache.getOrPut(rings) { Geometry.composePath(rings) }
    }

    @Synchronized
    fun clear() = cache.clear()

    private companion object { const val LIMIT = 400 }
}

object Images {
    /** Marks the pixels of [mask] with a translucent striped tint, at up to [maxSide] pixels per side. */
    fun tint(mask: java.util.BitSet, w: Int, h: Int, rgb: Int, maxSide: Int = 1600): ImageBitmap {
        val step = maxOf(1, (maxOf(w, h) + maxSide - 1) / maxSide)
        val tw = (w + step - 1) / step
        val th = (h + step - 1) / step
        val pixels = IntArray(tw * th) { i ->
            val x = i % tw
            val y = i / tw
            if (mask[y * step * w + x * step]) (if ((x + y) / 6 % 2 == 0) 0xa0 else 0x60) shl 24 or rgb else 0
        }
        return preview(Raster(Metadata(RasterSize(tw, th)), pixels))
    }

    /** A displayable image of decoded pixels (unpremultiplied ARGB). */
    fun preview(raster: Raster): ImageBitmap {
        val w = raster.metadata.size.width
        val h = raster.metadata.size.height
        val pixels = IntArray(w * h) { raster[it] }
        val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
        val bitmap = Bitmap()
        bitmap.allocPixels(info)
        bitmap.installPixels(info, SkiaRasterDecoder.bgra(pixels), info.minRowBytes)
        bitmap.setImmutable()
        return bitmap.asComposeImageBitmap()
    }

    /** Decodes a PNG (such as a stored thumbnail) for display, or null if it is unreadable. */
    fun decode(bytes: ByteArray): ImageBitmap? = try {
        Image.makeFromEncoded(bytes).toComposeImageBitmap()
    } catch (e: Exception) {
        null
    }

    /** Encodes ARGB pixels as PNG. */
    fun png(width: Int, height: Int, argb: IntArray): ByteArray {
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
        return Image.makeRaster(info, SkiaRasterDecoder.bgra(argb), info.minRowBytes).use {
            it.encodeToData(EncodedImageFormat.PNG)!!.bytes
        }
    }

    /** Encodes ARGB pixels in [format] at [quality]; used to build decoder checks. */
    fun encode(width: Int, height: Int, argb: IntArray, format: EncodedImageFormat, quality: Int): ByteArray {
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
        return Image.makeRaster(info, SkiaRasterDecoder.bgra(argb), info.minRowBytes).use {
            requireNotNull(it.encodeToData(format, quality)) { "Skia cannot encode $format" }.bytes
        }
    }
}

object Thumbnails {
    /** Renders the visible layers, fitted to a square, as PNG bytes. Works without a display. */
    fun render(project: Project, size: Int = 360): ByteArray {
        val w = project.source.width.toFloat()
        val h = project.source.height.toFloat()
        Surface.makeRasterN32Premul(size, size).use { surface ->
            val canvas = surface.canvas
            val scale = size * 0.9f / maxOf(w, h)
            canvas.translate((size - w * scale) / 2, (size - h * scale) / 2)
            canvas.scale(scale, scale)
            Paint().use { paint ->
                paint.isAntiAlias = true
                for (layer in project.state.layers) if (layer.visible) {
                    paint.color = (0xff000000.toInt() or layer.rgb)
                    Geometry.skiaPath(layer.rings).use { canvas.drawPath(it, paint) }
                }
            }
            return surface.makeImageSnapshot().use { it.encodeToData(EncodedImageFormat.PNG)!!.bytes }
        }
    }
}

private inline fun <T : org.jetbrains.skia.impl.Managed, R> T.use(block: (T) -> R): R = try { block(this) } finally { close() }
