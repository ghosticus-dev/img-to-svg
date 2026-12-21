package dev.ghosticus.vectorlayers.desktop

import dev.ghosticus.vectorlayers.core.Raster
import dev.ghosticus.vectorlayers.core.workflow.ImageImport
import dev.ghosticus.vectorlayers.core.workflow.ImportException
import dev.ghosticus.vectorlayers.desktop.platform.Images
import dev.ghosticus.vectorlayers.desktop.platform.SkiaRasterDecoder
import org.jetbrains.skia.EncodedImageFormat
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.*

/**
 * The desktop decoder against files written by independent encoders (Pillow's libwebp 1.6.0 and
 * libjpeg, see scripts/make-desktop-fixtures.py) and against independent decoders (JDK ImageIO for
 * PNG and JPEG, libwebp's own output for lossy WebP). Nothing here trusts a file extension.
 */
class DecoderTest {
    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fixtures/$name")) { "missing fixture $name" }.use { it.readBytes() }

    /** Reference pixels from the JDK's own PNG decoder. */
    private fun imageIo(bytes: ByteArray): IntArray {
        val image = ImageIO.read(ByteArrayInputStream(bytes))
        return image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
    }

    private fun decode(name: String) = ImageImport.decode(fixture(name), name, SkiaRasterDecoder)

    private fun Raster.pixels() = IntArray(metadata.size.pixelCount.toInt()) { this[it] }

    /** Largest per-channel difference over pixels that are at least half opaque in [b], and alpha agreement. */
    private fun compare(a: IntArray, b: IntArray): Pair<Int, Int> {
        var worst = 0
        var alphaWorst = 0
        for (i in a.indices) {
            alphaWorst = maxOf(alphaWorst, abs((a[i] ushr 24) - (b[i] ushr 24)))
            if (b[i] ushr 24 < 128) continue
            for (s in listOf(0, 8, 16)) worst = maxOf(worst, abs((a[i] shr s and 255) - (b[i] shr s and 255)))
        }
        return worst to alphaWorst
    }

    @Test fun pngMatchesTheJdkDecoderExactly() {
        val s = decode("badge.png")
        assertEquals("image/png", s.mime)
        assertEquals(120 to 90, s.width to s.height)
        assertTrue(s.hasTransparency)
        assertContentEquals(imageIo(fixture("badge.png")), s.raster.pixels())
    }

    @Test fun losslessWebpDecodesToTheExactPngPixelsIncludingAlpha() {
        val webp = fixture("badge-lossless.webp")
        assertEquals("image/webp", ImageImport.sniffMime(webp), "really a WebP file")
        assertEquals("VP8L", String(webp, 12, 4, Charsets.US_ASCII), "lossless bitstream")
        val s = decode("badge-lossless.webp")
        assertEquals("image/webp", s.mime)
        assertTrue(s.hasTransparency)
        assertContentEquals(imageIo(fixture("badge.png")), s.raster.pixels())
        // Half-transparent pixels keep their exact color: the decoder returns unpremultiplied pixels.
        assertEquals(0x80207040.toInt(), s.pixel(60, 45 - 34))
    }

    @Test fun lossyWebpWithAlphaMatchesLibwebp() {
        val webp = fixture("badge-lossy.webp")
        assertTrue(String(webp, 12, 4, Charsets.US_ASCII) in setOf("VP8X", "VP8 "), "lossy container")
        val s = decode("badge-lossy.webp")
        assertTrue(s.hasTransparency)
        val (color, alpha) = compare(s.raster.pixels(), imageIo(fixture("badge-lossy.libwebp.png")))
        assertTrue(color <= 2, "color differs from libwebp's decode by $color")
        assertEquals(0, alpha, "alpha differs from libwebp's decode")
    }

    @Test fun opaqueLossyWebpMatchesLibwebp() {
        val s = decode("badge-opaque-lossy.webp")
        assertFalse(s.hasTransparency)
        val (color, _) = compare(s.raster.pixels(), imageIo(fixture("badge-opaque-lossy.libwebp.png")))
        assertTrue(color <= 2, "color differs from libwebp's decode by $color")
    }

    @Test fun animatedWebpUsesTheFirstFrame() {
        val s = decode("badge-animated.webp")
        assertEquals("image/webp", s.mime)
        assertContentEquals(imageIo(fixture("badge.png")), s.raster.pixels())
    }

    @Test fun jpegMatchesLibjpegAndTheJdkDecoder() {
        val s = decode("badge.jpg")
        assertEquals("image/jpeg", s.mime)
        assertFalse(s.hasTransparency)
        val (libjpeg, _) = compare(s.raster.pixels(), imageIo(fixture("badge.jpg.libjpeg.png")))
        val (jdk, _) = compare(s.raster.pixels(), imageIo(fixture("badge.jpg")))
        assertTrue(libjpeg <= 2, "differs from libjpeg by $libjpeg")
        assertTrue(jdk <= 4, "differs from ImageIO by $jdk")
    }

    @Test fun damagedAndUnsupportedFilesGetTheSharedMessages() {
        for (name in listOf("badge.png", "badge.jpg", "badge-lossy.webp", "badge-lossless.webp")) {
            val bytes = fixture(name)
            val e = assertFailsWith<ImportException>(name) { ImageImport.decode(bytes.copyOf(bytes.size * 2 / 3), name, SkiaRasterDecoder) }
            assertEquals("The image appears to be damaged and could not be decoded.", e.message)
        }
        assertEquals("The file is empty.", assertFailsWith<ImportException> { ImageImport.decode(ByteArray(0), "x", SkiaRasterDecoder) }.message)
        val gif = "GIF89a".toByteArray() + ByteArray(64)
        assertTrue("not a supported image" in assertFailsWith<ImportException> { ImageImport.decode(gif, "x.gif", SkiaRasterDecoder) }.message!!)
        // A WebP whose header claims it is complete but whose bitstream is garbage.
        val webp = fixture("badge-lossy.webp").copyOf()
        for (i in 40 until webp.size) webp[i] = 0x55
        assertFailsWith<ImportException> { ImageImport.decode(webp, "x.webp", SkiaRasterDecoder) }
    }

    @Test fun oversizedImagesAreRefusedWithTheAndroidMessage() {
        val big = Images.encode(5000, 5000, IntArray(5000 * 5000) { 0xff336699.toInt() }, EncodedImageFormat.PNG, 100)
        assertEquals(5000, SkiaRasterDecoder.bounds(big)!!.width)
        val e = assertFailsWith<ImportException> { ImageImport.decode(big, "big.png", SkiaRasterDecoder) }
        assertEquals("The image is 5000 × 5000 px (25.0 MP). The limit is 4.2 MP and 16384 px per side.", e.message)
        val tall = Images.encode(1, 16385, IntArray(16385) { -1 }, EncodedImageFormat.PNG, 100)
        assertTrue("16384 px per side" in assertFailsWith<ImportException> { ImageImport.decode(tall, "tall.png", SkiaRasterDecoder) }.message!!)
    }

    @Test fun signatureDecidesTheFormatNotTheName() {
        val s = ImageImport.decode(fixture("badge-lossless.webp"), "looks-like.png", SkiaRasterDecoder)
        assertEquals("image/webp", s.mime)
        assertEquals("WebP", s.formatLabel)
    }
}
