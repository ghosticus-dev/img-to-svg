package dev.ghosticus.vectorlayers.core

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*

class TestEncodedImage {
    private fun encode(format: String): ByteArray {
        val image = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 48) for (x in 0 until 64) image.setRGB(x, y, (x * 4 shl 16) or (y * 5 shl 8) or ((x + y) and 0xFF))
        return ByteArrayOutputStream().also { assertTrue(ImageIO.write(image, format, it)) }.toByteArray()
    }

    @Test fun completePngAndJpegPass() {
        assertTrue(EncodedImage.isComplete(encode("png"), "image/png"))
        assertTrue(EncodedImage.isComplete(encode("jpg"), "image/jpeg"))
    }

    @Test fun truncatedPngAndJpegFail() {
        for ((format, mime) in listOf("png" to "image/png", "jpg" to "image/jpeg")) {
            val bytes = encode(format)
            for (keep in listOf(bytes.size / 3, bytes.size / 2, bytes.size - 3, bytes.size - 1))
                assertFalse(EncodedImage.isComplete(bytes.copyOf(keep), mime), "$format cut to $keep of ${bytes.size}")
        }
    }

    @Test fun corruptedPngDataFails() {
        val bytes = encode("png")
        val idat = String(bytes, Charsets.ISO_8859_1).indexOf("IDAT")
        bytes[idat + 10] = (bytes[idat + 10].toInt() xor 0x5A).toByte()
        assertFalse(EncodedImage.isComplete(bytes, "image/png"))
    }

    @Test fun embeddedThumbnailDoesNotHideTruncatedJpeg() {
        val main = encode("jpg")
        val thumbnail = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
        val payload = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + thumbnail
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload
        val withExif = main.copyOfRange(0, 2) + app1 + main.copyOfRange(2, main.size)
        assertTrue(EncodedImage.isComplete(withExif, "image/jpeg"))
        assertFalse(EncodedImage.isComplete(withExif.copyOf(withExif.size - 2), "image/jpeg"))
    }

    @Test fun webpUsesTheRiffLength() {
        val body = "WEBPVP8L".toByteArray(Charsets.US_ASCII) + ByteArray(20)
        val size = body.size
        val webp = "RIFF".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), (size shr 24).toByte()) + body
        assertTrue(EncodedImage.isComplete(webp, "image/webp"))
        assertFalse(EncodedImage.isComplete(webp.copyOf(webp.size - 1), "image/webp"))
    }

    @Test fun wrongOrUnknownFormatFails() {
        assertFalse(EncodedImage.isComplete(encode("png"), "image/jpeg"))
        assertFalse(EncodedImage.isComplete(encode("jpg"), "image/png"))
        assertFalse(EncodedImage.isComplete(ByteArray(0), "image/png"))
        assertFalse(EncodedImage.isComplete(encode("png"), "image/gif"))
    }

    @Test fun referenceArtworkIsComplete() {
        val dir = java.io.File("../fixtures/reference-inputs")
        val refs = dir.listFiles { f -> f.extension == "png" }.orEmpty()
        for (file in refs) assertTrue(EncodedImage.isComplete(file.readBytes(), "image/png"), file.name)
    }
}
