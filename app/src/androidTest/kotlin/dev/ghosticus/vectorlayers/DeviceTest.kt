package dev.ghosticus.vectorlayers

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.ghosticus.vectorlayers.core.Converter
import dev.ghosticus.vectorlayers.core.Dxf
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.Svg
import dev.ghosticus.vectorlayers.core.project.EditHistory
import dev.ghosticus.vectorlayers.core.project.ExportRequest
import dev.ghosticus.vectorlayers.core.project.ExportScope
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.ProjectExport
import dev.ghosticus.vectorlayers.core.project.ProjectStore
import dev.ghosticus.vectorlayers.core.project.SourceImage
import dev.ghosticus.vectorlayers.core.project.VectorFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/** Runs on a device or emulator: Android decoding, storage and conversion on the real runtime. */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun encode(format: Bitmap.CompressFormat, transparent: Boolean): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        for (y in 0 until 48) for (x in 0 until 64) {
            val inside = (x - 32) * (x - 32) + (y - 24) * (y - 24) < 18 * 18
            bitmap.setPixel(x, y, when {
                inside && x < 32 -> Color.rgb(200, 40, 40)
                inside -> Color.rgb(30, 30, 30)
                transparent -> Color.TRANSPARENT
                else -> Color.WHITE
            })
        }
        return ByteArrayOutputStream().use { bitmap.compress(format, 100, it); it.toByteArray() }
    }

    @Test fun decodesPngJpegAndWebp() {
        @Suppress("DEPRECATION")
        val webp = if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP
        val cases = listOf(
            Triple(Bitmap.CompressFormat.PNG, "image/png", true),
            Triple(Bitmap.CompressFormat.JPEG, "image/jpeg", false),
            Triple(webp, "image/webp", true)
        )
        for ((format, mime, transparent) in cases) {
            val raster = AndroidRasterDecoder.decode(encode(format, transparent))
            assertEquals(mime, raster.metadata.mime)
            assertEquals(64, raster.metadata.size.width)
            assertEquals(48, raster.metadata.size.height)
            assertEquals(transparent, raster.hasTransparency)
            for (mode in LayerMode.entries) {
                val snapshot = Converter().convert(raster, Preset.BALANCED.settings().copy(layerMode = mode)).original
                assertTrue("$mime $mode", snapshot.layers.isNotEmpty())
                if (mode != LayerMode.SEPARATED) assertEquals(0, snapshot.backing!!.rings.count { it.hole })
                assertTrue(Svg.render(snapshot).startsWith("<svg"))
                assertTrue(Dxf.render(snapshot).endsWith("EOF\r\n"))
            }
        }
    }

    @Test fun rejectsDamagedUnsupportedAndOversizedInput() {
        val png = encode(Bitmap.CompressFormat.PNG, false)
        for (bad in listOf(png.copyOf(png.size / 3), "GIF89a not really".toByteArray(), ByteArray(0))) {
            try {
                AndroidRasterDecoder.decode(bad)
                fail("accepted damaged input of ${bad.size} bytes")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
        val huge = Bitmap.createBitmap(2100, 2100, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().use { huge.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }
        try {
            AndroidRasterDecoder.decode(bytes)
            fail("accepted a 4.4 MP image")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("exceeds"))
        }
        assertEquals(2100, AndroidRasterDecoder.bounds(bytes)!!.width)
    }

    @Test fun projectsPersistInAppStorage() {
        val root = File(context.cacheDir, "device-test-projects").toPath()
        root.toFile().deleteRecursively()
        val store = ProjectStore(root)
        val bytes = encode(Bitmap.CompressFormat.PNG, true)
        val raster = AndroidRasterDecoder.decode(bytes)
        val snapshot = Converter().convert(raster, Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED)).original
        val source = SourceImage("source.png", "test.png", "image/png", 64, 48, bytes.size.toLong(), ProjectStore.sha256(bytes), true)
        val created = store.create("Device test", source, bytes, snapshot)
        val history = EditHistory(created.state)
        history.apply(LayerEdit.Recolor(created.state.layers.last().id, 0x00ff00))
        store.save(created.copy(state = history.current))
        val reopened = ProjectStore(root).load(created.id)
        assertFalse(reopened.recoveredFromBackup)
        assertEquals(0x00ff00, reopened.project.state.layers.last().rgb)
        val svg = ProjectExport.render(reopened.project, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED, width = 100.0))
        assertTrue(svg.single().text.contains("#00ff00"))
        root.toFile().deleteRecursively()
    }

    /**
     * Measures the private reference illustrations when they have been copied into the app's
     * files/reference-inputs (see SETUP.md) or Android/data/<package>/files/reference-inputs.
     * Skipped otherwise, so the suite also runs on machines without the private artwork.
     */
    @Test fun referenceBenchmark() {
        val dirs = listOfNotNull(File(context.filesDir, "reference-inputs"), context.getExternalFilesDir(null)?.let { File(it, "reference-inputs") })
        val inputs = dirs.asSequence()
            .mapNotNull { dir -> dir.listFiles { f -> f.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp") }?.sortedBy { it.name } }
            .firstOrNull { it.isNotEmpty() }
        if (inputs == null) {
            Log.i(TAG, "benchmark skipped: no inputs in $dirs")
            return
        }
        val report = StringBuilder("image,preset,mode,layers,baseComponents,baseHoles,decodeMs,convertMs,svgMs,dxfMs,javaPeakMB,nativePeakMB\n")
        val runtime = Runtime.getRuntime()
        for (file in inputs) {
            val bytes = file.readBytes()
            var t = SystemClock.elapsedRealtimeNanos()
            val raster = AndroidRasterDecoder.decode(bytes)
            val decodeMs = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
            for (preset in listOf(Preset.BALANCED, Preset.CLEAN, Preset.DETAILED, Preset.REFERENCE)) for (mode in LayerMode.entries) {
                // Warm once so the measured run reflects steady state, as in the app after first use.
                Converter().convert(raster, preset.settings().copy(layerMode = mode))
                System.gc()
                SystemClock.sleep(50)
                var peakJava = runtime.totalMemory() - runtime.freeMemory()
                var peakNative = Debug.getNativeHeapAllocatedSize()
                val running = java.util.concurrent.atomic.AtomicBoolean(true)
                val sampler = Thread {
                    while (running.get()) {
                        peakJava = maxOf(peakJava, runtime.totalMemory() - runtime.freeMemory())
                        peakNative = maxOf(peakNative, Debug.getNativeHeapAllocatedSize())
                        Thread.sleep(5)
                    }
                }.also { it.start() }
                t = SystemClock.elapsedRealtimeNanos()
                val snapshot = Converter().convert(raster, preset.settings().copy(layerMode = mode)).original
                val convertMs = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
                running.set(false)
                sampler.join()
                t = SystemClock.elapsedRealtimeNanos()
                Svg.render(snapshot)
                val svgMs = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
                t = SystemClock.elapsedRealtimeNanos()
                Dxf.render(snapshot)
                val dxfMs = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
                val base = snapshot.backing
                if (mode != LayerMode.SEPARATED) {
                    assertNotNull(base)
                    assertEquals(0, base!!.rings.count { it.hole })
                }
                val row = String.format(Locale.ROOT, "%s,%s,%s,%d,%s,%s,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f", file.name, preset, mode,
                    snapshot.layers.size, base?.components ?: "", base?.rings?.count { it.hole } ?: "", decodeMs, convertMs, svgMs, dxfMs,
                    peakJava / 1e6, peakNative / 1e6)
                report.appendLine(row)
                Log.i(TAG, "benchmark $row")
            }
        }
        File(context.filesDir, "benchmark.csv").writeText(report.toString())
        Log.i(TAG, "benchmark maxMemory=${runtime.maxMemory() / 1e6}MB")
    }

    companion object { const val TAG = "ImgToSvgTest" }
}
