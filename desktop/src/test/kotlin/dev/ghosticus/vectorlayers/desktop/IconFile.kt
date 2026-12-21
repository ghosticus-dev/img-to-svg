package dev.ghosticus.vectorlayers.desktop

import dev.ghosticus.vectorlayers.desktop.ui.Logo
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Path as SkPath
import org.jetbrains.skia.Surface
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path

/**
 * Writes the desktop application icon from the same logo paths the app window uses, so the
 * icon is built rather than stored as a binary. The .ico holds PNG images (Windows Vista+).
 *
 * Run by the desktop build's `desktopIcon` task: `IconFile <output.ico>`.
 */
object IconFile {
    val SIZES = intArrayOf(16, 20, 24, 32, 40, 48, 64, 128, 256)

    fun png(size: Int): ByteArray {
        val surface = Surface.makeRasterN32Premul(size, size)
        val canvas = surface.canvas
        canvas.clear(Color.TRANSPARENT)
        canvas.scale(size / 108f, size / 108f)
        // At the smallest sizes the rounded square fills the frame so the mark stays legible.
        if (size <= 24) canvas.scale(108f / 96f, 108f / 96f).translate(-6f, -6f)
        for ((argb, d) in Logo.layers) {
            val path = SkPath.makeFromSVGString(d)
            canvas.drawPath(path, Paint().apply { color = argb; isAntiAlias = true })
        }
        return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    fun ico(): ByteArray {
        val images = SIZES.map { it to png(it) }
        val header = ByteBuffer.allocate(6 + 16 * images.size).order(ByteOrder.LITTLE_ENDIAN)
        header.putShort(0).putShort(1).putShort(images.size.toShort())
        var offset = 6 + 16 * images.size
        for ((size, data) in images) {
            val b = if (size >= 256) 0 else size
            header.put(b.toByte()).put(b.toByte()).put(0).put(0)
            header.putShort(1).putShort(32).putInt(data.size).putInt(offset)
            offset += data.size
        }
        return ByteArrayOutputStream().apply {
            write(header.array())
            images.forEach { write(it.second) }
        }.toByteArray()
    }

    // ICNS image chunks contain PNG data and big-endian lengths including the chunk header.
    fun icns(): ByteArray {
        val images = mapOf("icp4" to 16, "icp5" to 32, "icp6" to 64, "ic07" to 128,
            "ic08" to 256, "ic09" to 512, "ic10" to 1024).mapValues { png(it.value) }
        return ByteBuffer.allocate(8 + images.values.sumOf { 8 + it.size }).apply {
            put("icns".toByteArray()).putInt(capacity())
            images.forEach { (type, data) -> put(type.toByteArray()).putInt(8 + data.size).put(data) }
        }.array()
    }

    @JvmStatic fun main(args: Array<String>) {
        val out = Path.of(args.single())
        Files.createDirectories(out.toAbsolutePath().parent)
        Files.write(out, if (out.toString().endsWith(".icns")) icns() else ico())
    }
}
