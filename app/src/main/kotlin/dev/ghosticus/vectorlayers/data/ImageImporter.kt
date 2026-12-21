package dev.ghosticus.vectorlayers.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import dev.ghosticus.vectorlayers.AndroidRasterDecoder
import dev.ghosticus.vectorlayers.core.workflow.ImageImport
import dev.ghosticus.vectorlayers.core.workflow.ImportException
import dev.ghosticus.vectorlayers.core.workflow.ImportedSource
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException

/** A validated import plus an Android bitmap for the settings preview and eyedropper. */
class ImportedImage(val source: ImportedSource, val preview: Bitmap) {
    val bytes get() = source.bytes
    val displayName get() = source.displayName
    val width get() = source.width
    val height get() = source.height
    val formatLabel get() = source.formatLabel
    val hasTransparency get() = source.hasTransparency
}

/**
 * Android adapter for importing: reads a document from the Storage Access Framework and
 * builds the preview bitmap. Validation, limits and error messages live in [ImageImport].
 */
object ImageImporter {
    val MIME_TYPES = ImageImport.MIME_TYPES.toTypedArray()

    /** Reads a document chosen through the system picker. Call off the main thread. */
    fun read(resolver: ContentResolver, uri: Uri): ImportedImage {
        var name = "image"
        var declaredSize: Long? = null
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
        ImageImport.checkDeclared(declaredSize, resolver.getType(uri))
        val bytes = try {
            resolver.openInputStream(uri)?.use { input ->
                val expected = declaredSize?.takeIf { it in 1..ImageImport.MAX_BYTES.toLong() }?.toInt() ?: (1 shl 16)
                val out = ByteArrayOutputStream(expected)
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > ImageImport.MAX_BYTES) throw ImportException("This file is larger than the 32 MB limit.")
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
        return fromBytes(bytes, name)
    }

    /** Validates and decodes bytes already in hand, such as a project's stored source. */
    fun fromBytes(bytes: ByteArray, displayName: String): ImportedImage {
        val source = ImageImport.decode(bytes, displayName, AndroidRasterDecoder)
        val pixels = IntArray(source.width * source.height) { source.raster[it] }
        return try {
            ImportedImage(source, Bitmap.createBitmap(pixels, source.width, source.height, Bitmap.Config.ARGB_8888))
        } catch (e: OutOfMemoryError) {
            throw ImportException("Not enough memory to open this image.")
        }
    }
}
