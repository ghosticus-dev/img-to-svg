package dev.ghosticus.vectorlayers.desktop.platform

import dev.ghosticus.vectorlayers.core.EncodedImage
import dev.ghosticus.vectorlayers.core.Metadata
import dev.ghosticus.vectorlayers.core.Raster
import dev.ghosticus.vectorlayers.core.RasterDecoder
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.workflow.ImageImport
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.ImageInfo

/**
 * Desktop [RasterDecoder] built on Skia's codecs, which ship inside the Compose Desktop runtime
 * (Skiko): libpng for PNG, libjpeg-turbo for JPEG and libwebp for WebP (lossy, lossless and alpha).
 * Android's BitmapFactory uses the same Skia codec layer, so both platforms decode alike.
 *
 * Behaviour matches the Android adapter: the format is identified by its signature, truncated
 * files are refused before decoding, pixels are converted to sRGB (an embedded ICC profile is
 * honored), EXIF orientation is ignored as BitmapFactory ignores it, and the 4.2 MP / 16,384 px
 * limits apply. Pixels are returned unpremultiplied, so transparent edges keep their color.
 */
object SkiaRasterDecoder : RasterDecoder {
    override fun decode(bytes: ByteArray): Raster {
        require(bytes.size in 1..ImageImport.MAX_BYTES) { "Empty image or encoded input over 32 MiB" }
        val mime = ImageImport.sniffMime(bytes) ?: throw IllegalArgumentException("Unsupported or corrupt image")
        require(EncodedImage.isComplete(bytes, mime)) { "Image decode failed: the file is incomplete" }
        val codec = open(bytes)
        try {
            require(formatOf(codec.encodedImageFormat) == mime) { "Unsupported or corrupt image" }
            val size = RasterSize(codec.width, codec.height)
            require(size.width > 0 && size.height > 0) { "Image decode failed" }
            val metadata = Metadata(size, mime) // Enforces the shared pixel and side limits.
            val info = ImageInfo(size.width, size.height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
            val bitmap = Bitmap()
            try {
                require(bitmap.allocPixels(info)) { "Image decode failed: out of memory" }
                try {
                    codec.readPixels(bitmap)
                } catch (e: RuntimeException) {
                    throw IllegalArgumentException("Image decode failed: ${e.message}", e)
                }
                val bgra = bitmap.readPixels(info, info.minRowBytes, 0, 0) ?: throw IllegalArgumentException("Image decode failed")
                return Raster(metadata, argb(bgra, size.pixelCount.toInt()))
            } finally {
                bitmap.close()
            }
        } finally {
            codec.close()
        }
    }

    override fun bounds(bytes: ByteArray): RasterSize? = try {
        open(bytes).use { RasterSize(it.width, it.height) }
    } catch (e: Exception) {
        null
    }

    private fun open(bytes: ByteArray): Codec = try {
        Codec.makeFromData(Data.makeFromBytes(bytes))
    } catch (e: Exception) {
        throw IllegalArgumentException("Unsupported or corrupt image", e)
    }

    private fun formatOf(format: EncodedImageFormat) = when (format) {
        EncodedImageFormat.PNG -> "image/png"
        EncodedImageFormat.JPEG -> "image/jpeg"
        EncodedImageFormat.WEBP -> "image/webp"
        else -> null
    }

    /** BGRA bytes in memory order to the engine's 0xAARRGGBB ints. */
    internal fun argb(bgra: ByteArray, count: Int): IntArray {
        val out = IntArray(count)
        var p = 0
        for (i in 0 until count) {
            val b = bgra[p].toInt() and 255
            val g = bgra[p + 1].toInt() and 255
            val r = bgra[p + 2].toInt() and 255
            val a = bgra[p + 3].toInt() and 255
            out[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            p += 4
        }
        return out
    }

    /** The engine's ARGB ints as BGRA bytes, for building previews and test images. */
    internal fun bgra(argb: IntArray): ByteArray {
        val out = ByteArray(argb.size * 4)
        var p = 0
        for (c in argb) {
            out[p] = c.toByte()
            out[p + 1] = (c shr 8).toByte()
            out[p + 2] = (c shr 16).toByte()
            out[p + 3] = (c ushr 24).toByte()
            p += 4
        }
        return out
    }
}

private inline fun <T> Codec.use(block: (Codec) -> T): T = try { block(this) } finally { close() }
