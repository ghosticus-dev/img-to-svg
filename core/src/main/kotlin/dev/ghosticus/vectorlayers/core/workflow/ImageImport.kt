package dev.ghosticus.vectorlayers.core.workflow

import dev.ghosticus.vectorlayers.core.EncodedImage
import dev.ghosticus.vectorlayers.core.Metadata
import dev.ghosticus.vectorlayers.core.Raster
import dev.ghosticus.vectorlayers.core.RasterDecoder
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.ProjectStore
import dev.ghosticus.vectorlayers.core.project.SourceImage
import java.util.Locale

/** An import that cannot proceed; [message] is written for people. */
class ImportException(message: String) : Exception(message)

/**
 * A validated, decoded image ready for conversion. [bytes] are the original file,
 * stored unchanged in the project; [displayName] never contains a directory.
 */
class ImportedSource(val bytes: ByteArray, val raster: Raster, displayName: String) {
    val displayName: String = SourceImage.cleanDisplayName(displayName)
    val mime get() = raster.metadata.mime
    val width get() = raster.metadata.size.width
    val height get() = raster.metadata.size.height
    val hasTransparency: Boolean by lazy { raster.hasTransparency }
    val sha256: String by lazy { ProjectStore.sha256(bytes) }
    val formatLabel get() = ImageImport.formatLabel(mime)
    /** Suggested project name: the file name without its extension. */
    val suggestedName get() = displayName.substringBeforeLast('.').trim().take(Project.MAX_NAME).ifBlank { "Untitled" }

    fun pixel(x: Int, y: Int) = raster[y * width + x]

    fun toSourceImage() = SourceImage(ProjectStore.sourceFileName(mime), displayName, mime, width, height,
        bytes.size.toLong(), sha256, hasTransparency)
}

/**
 * Platform-neutral import rules: size limits, supported formats, file integrity and
 * plain-language errors. Each platform supplies the bytes (from a picker, a file
 * dialog or drag and drop) and a [RasterDecoder]; everything else is shared.
 */
object ImageImport {
    const val MAX_BYTES = 32 * 1024 * 1024
    val MIME_TYPES = listOf("image/png", "image/jpeg", "image/webp")
    val EXTENSIONS = listOf("png", "jpg", "jpeg", "webp")

    fun formatLabel(mime: String) = when (mime) {
        "image/png" -> "PNG"
        "image/jpeg" -> "JPEG"
        "image/webp" -> "WebP"
        else -> mime
    }

    /** Identifies PNG, JPEG and WebP by their signatures, regardless of file name. */
    fun sniffMime(bytes: ByteArray): String? = when {
        bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte() -> "image/png"
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() -> "image/jpeg"
        bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> null
    }

    /** Rejects a file by its reported size or type before it is read, when the platform knows them. */
    fun checkDeclared(byteSize: Long?, mime: String?) {
        if (byteSize != null && byteSize > MAX_BYTES) throw ImportException("This file is ${megabytes(byteSize)}. The limit is 32 MB.")
        if (mime != null && mime.startsWith("image/") && mime !in MIME_TYPES)
            throw ImportException("${mime.removePrefix("image/").uppercase(Locale.ROOT)} images are not supported. Choose a PNG, JPEG or WebP image.")
    }

    /** Validates and decodes [bytes]. Throws [ImportException] with a message suitable for display. */
    fun decode(bytes: ByteArray, displayName: String, decoder: RasterDecoder): ImportedSource {
        if (bytes.isEmpty()) throw ImportException("The file is empty.")
        if (bytes.size > MAX_BYTES) throw ImportException("This file is larger than the 32 MB limit.")
        val mime = sniffMime(bytes)
            ?: throw ImportException("This file is not a supported image, or it is damaged. Choose a PNG, JPEG or WebP image.")
        if (!EncodedImage.isComplete(bytes, mime)) throw ImportException(DAMAGED)
        val raster = try {
            decoder.decode(bytes)
        } catch (e: OutOfMemoryError) {
            throw ImportException("Not enough memory to open this image.")
        } catch (e: IllegalArgumentException) {
            throw ImportException(describe(e.message, bytes, decoder))
        }
        return ImportedSource(bytes, raster, displayName)
    }

    private const val DAMAGED = "The image appears to be damaged and could not be decoded."

    private fun describe(message: String?, bytes: ByteArray, decoder: RasterDecoder): String = when {
        message == null -> "The image could not be read."
        message.contains("exceeds") -> {
            val size = decoder.bounds(bytes)
            if (size == null) "The image is too large." else {
                val mp = size.width.toLong() * size.height / 1_000_000.0
                "The image is ${size.width} × ${size.height} px (${"%.1f".format(Locale.ROOT, mp)} MP). " +
                    "The limit is ${"%.1f".format(Locale.ROOT, Metadata.MAX_PIXELS / 1_000_000.0)} MP and ${Metadata.MAX_SIDE} px per side."
            }
        }
        message.contains("Unsupported") -> "This file is not a supported image, or it is damaged. Choose a PNG, JPEG or WebP image."
        message.contains("decode failed") -> DAMAGED
        message.contains("32 MiB") -> "This file is larger than the 32 MB limit."
        else -> "The image could not be read."
    }

    private fun megabytes(bytes: Long) = "%.1f MB".format(Locale.ROOT, bytes / 1_048_576.0)
}
