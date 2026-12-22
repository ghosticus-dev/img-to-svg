package dev.ghosticus.vectorlayers.desktop

import dev.ghosticus.vectorlayers.core.Converter
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.PixelRect
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.Raster
import dev.ghosticus.vectorlayers.core.edit.DocumentCommands
import dev.ghosticus.vectorlayers.core.edit.GeometryCommandResult
import dev.ghosticus.vectorlayers.core.edit.GeometryValidator
import dev.ghosticus.vectorlayers.core.edit.LayerResult
import dev.ghosticus.vectorlayers.core.edit.PathTool
import dev.ghosticus.vectorlayers.core.edit.PathTools
import dev.ghosticus.vectorlayers.core.edit.ringBounds
import dev.ghosticus.vectorlayers.core.project.EditState
import dev.ghosticus.vectorlayers.core.project.ExportPlan
import dev.ghosticus.vectorlayers.core.project.ExportPrefs
import dev.ghosticus.vectorlayers.core.project.ExportScope
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.ProjectPackage
import dev.ghosticus.vectorlayers.core.project.ProjectStore
import dev.ghosticus.vectorlayers.core.project.VectorFormat
import dev.ghosticus.vectorlayers.core.project.apply
import dev.ghosticus.vectorlayers.core.workflow.ConversionOptions
import dev.ghosticus.vectorlayers.core.workflow.ImageImport
import dev.ghosticus.vectorlayers.core.workflow.ImportException
import dev.ghosticus.vectorlayers.desktop.platform.DesktopFiles
import dev.ghosticus.vectorlayers.desktop.platform.Images
import dev.ghosticus.vectorlayers.desktop.platform.SkiaRasterDecoder
import dev.ghosticus.vectorlayers.desktop.platform.Thumbnails
import org.jetbrains.skia.EncodedImageFormat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A headless check of the installed application: it exercises the bundled runtime, Skia's
 * PNG/JPEG/WebP decoders, conversion in every layer mode, project storage, packages and export,
 * and optionally measures conversion time and heap use for the images given. It writes
 * `self-check.txt` (and `performance.csv` when images are given) to the report folder and returns
 * a process exit code: 0 when every check passed.
 */
object SelfCheck {
    private class Check(val name: String, val ok: Boolean, val detail: String, val millis: Long)

    private val checks = mutableListOf<Check>()

    private inline fun check(name: String, block: () -> String) {
        val started = System.nanoTime()
        val (ok, detail) = try { true to block() } catch (e: Throwable) { false to "${e.javaClass.simpleName}: ${e.message}" }
        checks += Check(name, ok, detail, (System.nanoTime() - started) / 1_000_000)
    }

    private fun require(condition: Boolean, message: () -> String) { if (!condition) throw IllegalStateException(message()) }

    /** A 96 × 72 test drawing: transparent surround, dark ring, two colored halves and a soft half-transparent band. */
    private fun testPixels(opaque: Boolean): IntArray = IntArray(96 * 72) { i ->
        val x = i % 96; val y = i / 96
        val r = hypot(x - 47.5, (y - 35.5) * 1.2)
        when {
            r >= 34 -> if (opaque) 0xffffffff.toInt() else 0x00000000
            r >= 31 && !opaque -> 0x80207040.toInt()
            r >= 26 -> 0xff1c1b19.toInt()
            x < 48 -> 0xffcc3322.toInt()
            else -> 0xff2f5fd0.toInt()
        }
    }

    fun run(reportDir: Path, images: List<Path>, dataDir: String?): Int {
        Files.createDirectories(reportDir)
        val work = Files.createTempDirectory("img-to-svg-self-check")
        val report = StringBuilder()
        report.appendLine("Img-to-SVG self-check ${System.getProperty("jpackage.app-version") ?: "(development build)"}")
        report.appendLine("Time: ${Instant.now()}")
        report.appendLine("java.home: ${System.getProperty("java.home")}")
        report.appendLine("java.version: ${System.getProperty("java.vendor")} ${System.getProperty("java.version")} (${System.getProperty("java.vm.name")})")
        report.appendLine("os: ${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}")
        report.appendLine("app path: ${System.getProperty("jpackage.app-path") ?: "(not packaged)"}")
        report.appendLine("JAVA_HOME environment variable: ${System.getenv("JAVA_HOME") ?: "(not set)"}")
        report.appendLine("max heap: ${Runtime.getRuntime().maxMemory() / 1_000_000} MB, processors: ${Runtime.getRuntime().availableProcessors()}")
        report.appendLine()

        try {
            check("Bundled runtime") {
                val appPath = System.getProperty("jpackage.app-path")
                val home = Path.of(System.getProperty("java.home")).toAbsolutePath().normalize()
                if (appPath != null) {
                    val appDir = Path.of(appPath).toAbsolutePath().parent
                    val root = if (appDir.fileName.toString() == "MacOS") appDir.parent else appDir
                    require(home.startsWith(root.resolve("runtime"))) { "java.home $home is outside the application folder $appDir" }
                    "runtime inside the application folder: $home"
                } else "not packaged; running on $home"
            }
            selfChecks(work)
            if (images.isNotEmpty()) performance(reportDir, images)
        } finally {
            runCatching { DesktopFiles.deleteTree(work) }
        }

        val failed = checks.count { !it.ok }
        for (c in checks) report.appendLine(String.format(Locale.ROOT, "[%s] %-44s %6d ms  %s", if (c.ok) "PASS" else "FAIL", c.name, c.millis, c.detail))
        report.appendLine()
        report.appendLine(if (failed == 0) "RESULT: PASSED (${checks.size} checks)" else "RESULT: FAILED ($failed of ${checks.size} checks)")
        Files.writeString(reportDir.resolve("self-check.txt"), report.toString())
        print(report)
        return if (failed == 0) 0 else 1
    }

    private fun selfChecks(work: Path) {
        val transparent = testPixels(opaque = false)
        val opaque = testPixels(opaque = true)
        val png = Images.png(96, 72, transparent)
        val jpeg = Images.encode(96, 72, opaque, EncodedImageFormat.JPEG, 95)
        val webpLossless = Images.encode(96, 72, transparent, EncodedImageFormat.WEBP, 100)
        val webpLossy = Images.encode(96, 72, transparent, EncodedImageFormat.WEBP, 80)

        fun decode(bytes: ByteArray, name: String) = ImageImport.decode(bytes, name, SkiaRasterDecoder)
        /**
         * Lossy encoders (JPEG, lossy WebP) smear color across hard edges, which says nothing about the
         * decoder. Color is therefore compared in flat areas (pixels at least 3 px from any change),
         * while transparency is compared everywhere: no pixel may change between kept and removed.
         */
        class Error(val max: Int, val mean: Double, val alphaFlips: Int)
        fun error(raster: Raster, expected: IntArray): Error {
            var worst = 0; var sum = 0L; var n = 0; var flips = 0
            fun flat(x: Int, y: Int): Boolean {
                val c = expected[y * 96 + x]
                for (dy in -3..3) for (dx in -3..3) {
                    val xx = x + dx; val yy = y + dy
                    if (xx !in 0 until 96 || yy !in 0 until 72 || expected[yy * 96 + xx] != c) return false
                }
                return true
            }
            for (i in expected.indices) {
                val a = raster[i]; val e = expected[i]
                if ((a ushr 24 >= 128) != (e ushr 24 >= 128)) flips++
                if (e ushr 24 < 128 || !flat(i % 96, i / 96)) continue
                for (sh in listOf(0, 8, 16)) {
                    val d = abs((a shr sh and 255) - (e shr sh and 255))
                    worst = maxOf(worst, d); sum += d; n++
                }
            }
            return Error(worst, sum.toDouble() / maxOf(1, n), flips)
        }
        fun Error.text() = String.format(Locale.ROOT, "flat-area color error mean %.2f max %d, %d alpha changes", mean, max, alphaFlips)

        check("PNG decoding (exact pixels, alpha)") {
            val s = decode(png, "test.png")
            require(s.mime == "image/png" && s.width == 96 && s.height == 72 && s.hasTransparency) { "metadata ${s.mime} ${s.width}x${s.height}" }
            require((0 until 96 * 72).all { s.raster[it] == transparent[it] }) { "pixels differ" }
            "96×72, transparency kept, identical pixels"
        }
        check("JPEG decoding") {
            val s = decode(jpeg, "test.jpg")
            require(s.mime == "image/jpeg" && !s.hasTransparency) { "metadata" }
            val err = error(s.raster, opaque)
            require(err.mean < 3.0 && err.max <= 16 && err.alphaFlips == 0) { err.text() }
            "opaque, ${err.text()} at quality 95"
        }
        for ((label, bytes) in listOf("quality 100" to webpLossless, "quality 80" to webpLossy)) check("WebP decoding with alpha, $label") {
            require(ImageImport.sniffMime(bytes) == "image/webp") { "encoder did not produce WebP" }
            val s = decode(bytes, "test.webp")
            require(s.mime == "image/webp" && s.hasTransparency) { "metadata" }
            val err = error(s.raster, transparent)
            require(err.mean < 3.0 && err.max <= 24 && err.alphaFlips == 0) { err.text() }
            "transparency kept, ${err.text()} (${bytes.size} bytes)"
        }
        check("Damaged and unsupported files refused") {
            val truncated = runCatching { decode(png.copyOf(png.size / 2), "cut.png") }.exceptionOrNull()
            require(truncated is ImportException && "damaged" in truncated.message!!) { "truncated PNG: $truncated" }
            val webpCut = runCatching { decode(webpLossy.copyOf(webpLossy.size - 10), "cut.webp") }.exceptionOrNull()
            require(webpCut is ImportException) { "truncated WebP: $webpCut" }
            val gif = runCatching { decode("GIF89a not really".toByteArray(), "x.gif") }.exceptionOrNull()
            require(gif is ImportException && "not a supported image" in gif.message!!) { "GIF: $gif" }
            "truncated PNG and WebP, and a GIF, rejected with the shared messages"
        }

        val sources = listOf("PNG" to png, "JPEG" to jpeg, "WebP" to webpLossless)
        for ((label, bytes) in sources) check("Convert $label in all three layer modes") {
            val s = decode(bytes, "test")
            LayerMode.entries.joinToString("; ") { mode ->
                val snapshot = Converter().convert(s.raster, ConversionOptions().copy(layerMode = mode).toSettings()).original
                require(snapshot.layers.isNotEmpty()) { "$mode produced no layers" }
                if (mode != LayerMode.SEPARATED) {
                    val base = snapshot.backing ?: error("$mode has no base")
                    require(base.rings.none { it.hole } && base.rings.count { !it.hole } == 1) { "$mode base has holes or parts" }
                }
                "${mode.name.lowercase()} ${snapshot.layers.size} layers"
            }
        }

        check("Area conversion, layers and path tools") {
            val s = decode(png, "badge.png")
            val area = PixelRect(10, 5, 60, 60)
            val part = Converter().convert(s.raster, ConversionOptions(region = area).toSettings()).original
            require(part.metadata.size.width == 96) { "the canvas changed size" }
            require(part.layers.all { l -> l.rings.all { r -> r.ringBounds().let { it.minX >= 9.9 && it.maxX <= 70.1 && it.maxY <= 65.1 } } }) { "geometry outside the area" }
            val whole = Converter().convert(s.raster, ConversionOptions().toSettings()).original
            val size = whole.metadata.size
            var state = EditState.initial(whole)
            val colors = state.layers.filter { !it.isBacking }
            val moved = DocumentCommands.moveToLayer(state, DocumentCommands.shapesIn(colors.first()), colors.last().id, size)
            state = state.apply((moved as? GeometryCommandResult.Ready ?: error("shapes could not be moved")).edit)
            require(state.layer(colors.first().id)!!.rings.isEmpty()) { "the shapes were not moved" }
            val merged = DocumentCommands.mergeLayers(state, colors.map { it.id }.toSet())
            state = state.apply((merged as? LayerResult.Ready ?: error("layers could not be merged")).edit)
            val refs = state.layers.filter { !it.isBacking }.flatMap { DocumentCommands.shapesIn(it) }.toSet()
            val simple = PathTools.run(state, refs, PathTool.Simplify(1.0), size)
            val round = PathTools.run(simple.state, refs, PathTool.Round(2.0), size, joined = false)
            require(GeometryValidator.validateState(round.state, size).isValid) { "invalid geometry" }
            "${simple.nodesBefore} → ${simple.nodesAfter} nodes"
        }

        check("Project save, edit, reopen, package and export") {
            val store = ProjectStore(work.resolve("library"))
            val s = decode(png, "C:\\Users\\someone\\badge.png")
            val result = Converter().convert(s.raster, ConversionOptions().toSettings())
            var project = store.create("Self-check badge", s.toSourceImage(), s.bytes, result.original)
            val top = project.state.layers.last().id
            var state = project.state
            for (edit in listOf(LayerEdit.Recolor(top, 0x00aa55), LayerEdit.Rename(top, "Ring"), LayerEdit.SetVisible(top, false),
                LayerEdit.SetVisible(top, true), LayerEdit.Move(top, -1), LayerEdit.SetLocked(top, true))) state = state.apply(edit)
            project = store.save(project.copy(state = state, export = ExportPrefs(width = 120.0)))
            store.writeThumbnail(project.id, Thumbnails.render(project))
            val reopened = ProjectStore(work.resolve("library")).load(project.id).project
            require(reopened.state.layer(top)!!.let { it.name == "Ring" && it.rgb == 0x00aa55 && it.locked }) { "edits lost on reopen" }
            require(reopened.source.displayName == "badge.png") { "display name kept a path" }
            val pkg = ByteArrayOutputStream().also { ProjectPackage.write(store, project.id, it) }.toByteArray()
            val imported = ProjectPackage.read(ProjectStore(work.resolve("other")), ByteArrayInputStream(pkg)).project
            require(imported.state.layer(top)!!.name == "Ring") { "package lost edits" }
            val outputs = mutableListOf<String>()
            for (format in VectorFormat.entries) for (scope in listOf(ExportScope.VISIBLE_COMBINED, ExportScope.EACH_VISIBLE_LAYER, ExportScope.BACKING_ONLY)) {
                val plan = ExportPlan.of(reopened.copy(export = reopened.export.copy(format = format, scope = scope)), null)
                for (file in plan.files) {
                    if (format == VectorFormat.SVG) DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(file.text.toByteArray()))
                    else require(file.text.endsWith("EOF\r\n")) { "${file.name} is incomplete" }
                }
                val folder = work.resolve("export")
                if (plan.single) DesktopFiles.writeSingle(Files.createDirectories(folder).resolve(plan.files.single().name), plan.files.single())
                else DesktopFiles.writeFolder(folder.resolve(plan.folderName!!), plan.files)
                outputs += "${format.name} ${scope.name.lowercase()} ×${plan.files.size}"
            }
            val svg = ExportPlan.of(reopened, null).files.single().text
            require("width=\"120mm\"" in svg && "class=\"backing\"" in svg && "#00aa55" in svg) { "SVG lacks size, backing group or edited color" }
            "edits survive reopening and a package round trip; ${outputs.joinToString()}"
        }
    }

    /** Converts each image with every preset and layer mode, recording time and peak heap. */
    private fun performance(reportDir: Path, images: List<Path>) {
        val csv = StringBuilder("image,width,height,format,preset,mode,layers,anchors,decode_ms,convert_ms,heap_peak_mb\n")
        val outputs = reportDir.resolve("outputs")
        for (path in images) check("Reference ${path.fileName}") {
            val started = System.nanoTime()
            val source = ImageImport.decode(DesktopFiles.readImage(path), path.fileName.toString(), SkiaRasterDecoder)
            val decodeMs = (System.nanoTime() - started) / 1_000_000
            val stem = source.suggestedName
            val results = mutableListOf<String>()
            for (preset in Preset.entries) for (mode in LayerMode.entries) {
                System.gc()
                val sampler = HeapSampler().also { it.start() }
                val t0 = System.nanoTime()
                val snapshot = Converter().convert(source.raster, ConversionOptions().withPreset(preset).copy(layerMode = mode).toSettings()).original
                val ms = (System.nanoTime() - t0) / 1_000_000
                sampler.finish()
                if (mode != LayerMode.SEPARATED) {
                    val base = snapshot.backing ?: error("no base")
                    require(base.rings.none { it.hole }) { "$preset $mode base has holes" }
                }
                val anchors = snapshot.layers.sumOf { l -> l.rings.sumOf { it.anchorCount } }
                csv.append(String.format(Locale.ROOT, "%s,%d,%d,%s,%s,%s,%d,%d,%d,%d,%.1f\n", path.fileName, source.width, source.height,
                    source.formatLabel, preset, mode, snapshot.layers.size, anchors, decodeMs, ms, sampler.peakMb))
                if (preset == Preset.BALANCED && mode == LayerMode.STACKED) {
                    results += "Balanced/Stacked ${ms} ms, ${snapshot.layers.size} layers, base ${snapshot.backing!!.rings.count { !it.hole }} part"
                    val store = ProjectStore(Files.createTempDirectory("self-check-ref"))
                    try {
                        val project = store.create(stem, source.toSourceImage(), source.bytes, snapshot)
                        for (format in VectorFormat.entries) {
                            val plan = ExportPlan.of(project.copy(export = ExportPrefs(format = format, scope = ExportScope.VISIBLE_COMBINED)), null)
                            DesktopFiles.writeSingle(Files.createDirectories(outputs.resolve(stem)).resolve(plan.files.single().name), plan.files.single())
                        }
                    } finally {
                        DesktopFiles.deleteTree(store.root)
                    }
                }
            }
            "${source.width}×${source.height} ${source.formatLabel}, decode $decodeMs ms; ${results.joinToString()}"
        }
        Files.writeString(reportDir.resolve("performance.csv"), csv.toString())
    }

    private class HeapSampler : Thread("self-check-heap") {
        init { isDaemon = true }
        @Volatile private var running = true
        private val runtime = Runtime.getRuntime()
        @Volatile var peakMb = (runtime.totalMemory() - runtime.freeMemory()) / 1e6
        override fun run() {
            while (running) {
                peakMb = maxOf(peakMb, (runtime.totalMemory() - runtime.freeMemory()) / 1e6)
                try { sleep(2) } catch (e: InterruptedException) { return }
            }
        }
        fun finish() { running = false; join(100) }
    }
}
