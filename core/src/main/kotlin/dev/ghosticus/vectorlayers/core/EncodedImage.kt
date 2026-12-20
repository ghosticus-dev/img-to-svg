package dev.ghosticus.vectorlayers.core

import java.util.zip.CRC32

/**
 * Structural completeness checks for encoded PNG, JPEG and WebP files.
 *
 * Some platform decoders (Android's BitmapFactory among them) quietly decode a truncated file
 * and fill the missing rows with transparent pixels. Converting such a file would produce a
 * plausible but wrong result, so imports are checked for a complete container first.
 * These checks are deliberately structural: they do not replace the decoder.
 */
object EncodedImage {
    fun isComplete(bytes: ByteArray, mime: String): Boolean = when (mime) {
        "image/png" -> pngComplete(bytes)
        "image/jpeg" -> jpegComplete(bytes)
        "image/webp" -> webpComplete(bytes)
        else -> false
    }

    private val PNG_SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    /** Walks every chunk up to IEND, checking lengths and the CRC of critical chunks. */
    private fun pngComplete(b: ByteArray): Boolean {
        if (b.size < PNG_SIGNATURE.size || !PNG_SIGNATURE.indices.all { b[it] == PNG_SIGNATURE[it] }) return false
        var p = PNG_SIGNATURE.size
        while (p + 12 <= b.size) {
            val length = int32(b, p)
            if (length < 0 || length > b.size - p - 12) return false
            val typeAt = p + 4
            val critical = b[typeAt].toInt() and 0x20 == 0
            if (critical) {
                val crc = CRC32().apply { update(b, typeAt, 4 + length) }.value
                if (crc != int32(b, typeAt + 4 + length).toLong() and 0xFFFFFFFFL) return false
            }
            if (b[typeAt] == 'I'.code.toByte() && b[typeAt + 1] == 'E'.code.toByte() &&
                b[typeAt + 2] == 'N'.code.toByte() && b[typeAt + 3] == 'D'.code.toByte()) return true
            p += 12 + length
        }
        return false
    }

    /**
     * Walks the marker segments to the first start-of-scan, then requires an end-of-image marker
     * in the entropy-coded data that follows. Walking the segments (instead of searching the whole
     * file) keeps an embedded EXIF thumbnail's own end marker from hiding a truncated main image.
     */
    private fun jpegComplete(b: ByteArray): Boolean {
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return false
        var p = 2
        while (true) {
            if (p >= b.size || b[p] != 0xFF.toByte()) return false
            while (p < b.size && b[p] == 0xFF.toByte()) p++
            if (p >= b.size) return false
            val marker = b[p].toInt() and 0xFF
            p++
            when (marker) {
                0xD9 -> return false // End of image before any scan.
                0x01, in 0xD0..0xD7 -> continue // Standalone markers without a length.
            }
            if (p + 2 > b.size) return false
            val length = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)
            if (length < 2 || p + length > b.size) return false
            p += length
            if (marker == 0xDA) break
        }
        // Inside entropy-coded data 0xFF is always stuffed (FF 00) or a restart/scan marker, so
        // FF D9 can only be the end-of-image marker.
        for (i in p until b.size - 1) if (b[i] == 0xFF.toByte() && b[i + 1] == 0xD9.toByte()) return true
        return false
    }

    /** The RIFF header states the container length; a shorter file was cut off. */
    private fun webpComplete(b: ByteArray): Boolean {
        if (b.size < 12 || String(b, 0, 4, Charsets.US_ASCII) != "RIFF" || String(b, 8, 4, Charsets.US_ASCII) != "WEBP") return false
        val riffSize = (b[4].toLong() and 0xFF) or ((b[5].toLong() and 0xFF) shl 8) or
            ((b[6].toLong() and 0xFF) shl 16) or ((b[7].toLong() and 0xFF) shl 24)
        return riffSize >= 4 && b.size.toLong() >= riffSize + 8
    }

    private fun int32(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
}
