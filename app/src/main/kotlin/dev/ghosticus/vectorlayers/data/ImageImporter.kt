package dev.ghosticus.vectorlayers.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import dev.ghosticus.vectorlayers.AndroidRasterDecoder
import dev.ghosticus.vectorlayers.core.Metadata
import dev.ghosticus.vectorlayers.core.Raster
import dev.ghosticus.vectorlayers.core.project.ProjectStore
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

/** A decoded image ready for conversion. [bytes] are kept unchanged for the project. */
class ImportedImage(
    val bytes: ByteArray,
    val raster: Raster,
    val displayName: String,
    val mime: String,
    val preview: Bitmap,
    val hasTransparency: Boolean
) {
    val width get() = raster.metadata.size.width
    val height get() = raster.metadata.size.height
    val sha256: String by lazy { ProjectStore.sha256(bytes) }
    val formatLabel get() = when (mime) {
        "image/png" -> "PNG"
        "image/jpeg" -> "JPEG"
        "image/webp" -> "WebP"
        else -> mime
    }

    fun pixel(x: Int, y: Int) = raster[y * width + x]
}

class ImportException(message: String) : Exception(message)

object ImageImporter {
    const val MAX_BYTES = 32 * 1024 * 1024
    val MIME_TYPES = arrayOf("image/png", "image/jpeg", "image/webp")

    /** Reads a document chosen through the system picker. Call off the main thread. */
    fun read(resolver: ContentResolver, uri: Uri): ImportedImage {
        var name = "image"
        var declaredSize = -1L
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let { name = c.getString(it) }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { declaredSize = c.getLong(it) }
                }
            }
        } catch (e: RuntimeException) {
            // Some providers do not answer metadata queries; the stream is still checked below.
        }
        if (declaredSize > MAX_BYTES) throw ImportException("This file is ${megabytes(declaredSize)}. The limit is 32 MB.")
        val type = resolver.getType(uri)
        if (type != null && type.startsWith("image/") && type !in MIME_TYPES)
            throw ImportException("${type.removePrefix("image/").uppercase(Locale.ROOT)} images are not supported. Choose a PNG, JPEG or WebP image.")
        val bytes = try {
            resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream(if (declaredSize in 1..MAX_BYTES) declaredSize.toInt() else 1 shl 16)
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_BYTES) throw ImportException("This file is larger than the 32 MB limit.")
                }
                out.toByteArray()
            } ?: throw ImportException("The file could not be opened.")
        } catch (e: FileNotFoundException) {
            throw ImportException("The file is no longer available.")
        } catch (e: SecurityException) {
            throw ImportException("Permission to read this file was denied.")
        } catch (e: IOException) {
            throw ImportException("The file could not be read.")
        }
        if (bytes.isEmpty()) throw ImportException("The file is empty.")
        val raster = try {
            AndroidRasterDecoder.decode(bytes)
        } catch (e: OutOfMemoryError) {
            throw ImportException("Not enough memory to open this image.")
        } catch (e: IllegalArgumentException) {
            throw ImportException(describe(e.message, bytes))
        }
        val size = raster.metadata.size
        val pixels = IntArray(size.pixelCount.toInt()) { raster[it] }
        val preview = Bitmap.createBitmap(pixels, size.width, size.height, Bitmap.Config.ARGB_8888)
        return ImportedImage(bytes, raster, name, raster.metadata.mime, preview, raster.hasTransparency)
    }

    private fun describe(message: String?, bytes: ByteArray): String = when {
        message == null -> "The image could not be read."
        message.contains("exceeds") -> {
            val size = AndroidRasterDecoder.bounds(bytes)
            if (size == null) "The image is too large." else {
                val mp = size.width.toLong() * size.height / 1_000_000.0
                "The image is ${size.width} × ${size.height} px (${"%.1f".format(Locale.ROOT, mp)} MP). " +
                    "The limit is ${"%.1f".format(Locale.ROOT, Metadata.MAX_PIXELS / 1_000_000.0)} MP and ${Metadata.MAX_SIDE} px per side."
            }
        }
        message.contains("Unsupported") -> "This file is not a supported image, or it is damaged. Choose a PNG, JPEG or WebP image."
        message.contains("decode failed") -> "The image appears to be damaged and could not be decoded."
        message.contains("32 MiB") -> "This file is larger than the 32 MB limit."
        else -> "The image could not be read."
    }

    private fun megabytes(bytes: Long) = "%.1f MB".format(Locale.ROOT, bytes / 1_048_576.0)
}
