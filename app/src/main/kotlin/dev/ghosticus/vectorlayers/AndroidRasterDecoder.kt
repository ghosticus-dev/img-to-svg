package dev.ghosticus.vectorlayers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import dev.ghosticus.vectorlayers.core.EncodedImage
import dev.ghosticus.vectorlayers.core.Metadata
import dev.ghosticus.vectorlayers.core.Raster
import dev.ghosticus.vectorlayers.core.RasterDecoder
import dev.ghosticus.vectorlayers.core.model.RasterSize

object AndroidRasterDecoder : RasterDecoder {
    override fun decode(bytes: ByteArray): Raster {
        require(bytes.size in 1..32 * 1024 * 1024) { "Empty image or encoded input over 32 MiB" }
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val mime = options.outMimeType
        require(mime in setOf("image/jpeg", "image/png", "image/webp")) { "Unsupported or corrupt image" }
        // BitmapFactory fills missing rows of a truncated file with transparency instead of failing.
        require(EncodedImage.isComplete(bytes, mime!!)) { "Image decode failed: the file is incomplete" }
        val size = RasterSize(options.outWidth, options.outHeight)
        val metadata = Metadata(size, mime)
        options.inJustDecodeBounds = false
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)) {
            "Image decode failed"
        }
        try {
            require(bitmap.width == size.width && bitmap.height == size.height)
            val pixels = IntArray(size.pixelCount.toInt())
            bitmap.getPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
            return Raster(metadata, pixels)
        } finally {
            bitmap.recycle()
        }
    }

    /** Encoded dimensions without decoding pixels, or null if unreadable. */
    override fun bounds(bytes: ByteArray): RasterSize? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return if (options.outWidth > 0 && options.outHeight > 0) RasterSize(options.outWidth, options.outHeight) else null
    }
}
