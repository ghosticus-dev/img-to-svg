package dev.ghosticus.vectorlayers.core.workflow

import dev.ghosticus.vectorlayers.core.*
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.*
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.test.*

/**
 * Exercises the shared workflow the way a desktop front end would: a JDK decoder instead of
 * Android's, a desktop-style file path, a store under a different root. Nothing here touches
 * Android, which is what lets a future Compose Desktop module reuse the engine unchanged.
 */
class TestWorkflow {
    /** A desktop-style decoder adapter built on the JDK's ImageIO (PNG and JPEG only). */
    private object JdkDecoder : RasterDecoder {
        override fun decode(bytes: ByteArray): Raster {
            val mime = ImageImport.sniffMime(bytes) ?: throw IllegalArgumentException("Unsupported or corrupt image")
            val image = ImageIO.read(ByteArrayInputStream(bytes)) ?: throw IllegalArgumentException("Image decode failed")
            val size = RasterSize(image.width, image.height)
            val metadata = Metadata(size, mime)
            return Raster(metadata, image.getRGB(0, 0, size.width, size.height, null, 0, size.width))
        }

        override fun bounds(bytes: ByteArray): RasterSize? =
            ImageIO.read(ByteArrayInputStream(bytes))?.let { RasterSize(it.width, it.height) }
    }

    private val dirs = mutableListOf<Path>()
    private fun tempDir(): Path = Files.createTempDirectory("img2svg-workflow").also { dirs.add(it) }

    @AfterTest fun cleanup() {
        for (dir in dirs) Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
    }

    private val png: ByteArray = ByteArrayOutputStream().also { out ->
        val image = BufferedImage(80, 60, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 60) for (x in 0 until 80) {
            val r = hypot((x - 39.5) / 1.3, y - 29.5)
            image.setRGB(x, y, when {
                r >= 26 -> 0
                r >= 22 -> 0xff201a18.toInt()
                r < 6 -> 0xffcc2a2a.toInt()
                else -> 0xfff0b830.toInt()
            })
        }
        ImageIO.write(image, "png", out)
    }.toByteArray()

    private fun copyTree(from: Path, to: Path) {
        Files.walk(from).use { paths ->
            paths.forEach { p ->
                val target = to.resolve(from.relativize(p).toString())
                if (Files.isDirectory(p)) Files.createDirectories(target) else Files.copy(p, target)
            }
        }
    }

    @Test fun desktopStyleWorkflowEndToEnd() {
        val imported = ImageImport.decode(png, "C:\\Users\\someone\\Pictures\\Badge.png", JdkDecoder)
        assertEquals("Badge.png", imported.displayName)
        assertEquals("Badge", imported.suggestedName)
        assertTrue(imported.hasTransparency)

        val options = ConversionOptions(name = imported.suggestedName)
        assertEquals(LayerMode.STACKED, options.toSettings().layerMode)
        val progress = mutableListOf<ConversionProgress>()
        val result = Converter().convert(imported.raster, options.toSettings()) { stage, f -> progress += ConversionProgress.of(stage, f) }
        assertTrue(progress.isNotEmpty() && progress.all { it.fraction in 0f..1f })

        val store = ProjectStore(tempDir())
        val created = store.create(options.name, imported.toSourceImage(), imported.bytes, result.original)
        val session = ProjectSession(created)
        assertFalse(session.isDirty)
        val top = session.project.state.layers.last()
        assertEquals(EditResult.Applied, session.apply(LayerEdit.Recolor(top.id, 0x2f5fd0)))
        session.rename("Badge for the shop")
        assertTrue(session.isDirty)
        val ticket = assertNotNull(session.saveTicket())
        session.saved(ticket, store.save(ticket.project))
        assertFalse(session.isDirty)

        val plan = ExportPlan.of(session.project, null)
        assertTrue(plan.single)
        assertEquals("badge-for-the-shop.svg", plan.files.single().name)
        assertTrue("#2f5fd0" in plan.files.single().text)
    }

    @Test fun projectFolderIsPortableBetweenStorageRoots() {
        val imported = ImageImport.decode(png, "/storage/emulated/0/Download/badge.png", JdkDecoder)
        val result = Converter().convert(imported.raster, ConversionOptions().toSettings())
        val first = ProjectStore(tempDir())
        val created = first.create("Badge", imported.toSourceImage(), imported.bytes, result.original)
        val session = ProjectSession(created)
        session.apply(LayerEdit.SetVisible(created.state.layers.last().id, false))
        first.save(session.project)

        // Nothing in the stored files refers to where or on which platform they were written.
        val folder = first.root.resolve(created.id)
        for (name in listOf("project.json", "original.json")) {
            val text = String(Files.readAllBytes(folder.resolve(name)), Charsets.UTF_8)
            assertFalse(first.root.toString() in text, "$name contains the storage root")
            assertFalse('\\' in text, "$name contains a backslash")
            for (marker in listOf("/storage/", "content://", "file:", "C:", "android")) assertFalse(marker in text, "$name contains $marker")
        }

        // Copy the folder elsewhere, as moving a project between an Android device and a desktop would.
        val second = ProjectStore(tempDir())
        copyTree(folder, second.root.resolve(created.id))
        val moved = second.load(created.id)
        assertFalse(moved.recoveredFromBackup)
        val saved = first.load(created.id).project
        assertContentEquals(ProjectCodec.encodeProject(saved), ProjectCodec.encodeProject(moved.project), "identical after the move")
        assertFalse(moved.project.state.layers.last().visible)
        assertEquals("badge.png", moved.project.source.displayName)
        assertContentEquals(png, second.readSource(created.id))
        assertEquals(1, second.list().projects.size)
    }

    @Test fun storedDisplayNamesNeverKeepDirectories() {
        assertEquals("art.png", SourceImage.cleanDisplayName("C:\\Users\\a\\art.png"))
        assertEquals("art.png", SourceImage.cleanDisplayName("/home/a/art.png"))
        assertEquals("image", SourceImage.cleanDisplayName("/home/a/"))

        // A file written by a client that stored a path still loads, with the path removed.
        val imported = ImageImport.decode(png, "badge.png", JdkDecoder)
        val store = ProjectStore(tempDir())
        val created = store.create("Badge", imported.toSourceImage().copy(displayName = "D:\\art\\badge.png"), png,
            Converter().convert(imported.raster, ConversionOptions().toSettings()).original)
        assertEquals("badge.png", created.source.displayName)
        val state = store.root.resolve(created.id).resolve("project.json")
        val text = String(Files.readAllBytes(state), Charsets.UTF_8).replace("\"badge.png\"", "\"/sdcard/badge.png\"")
        Files.write(state, text.toByteArray(Charsets.UTF_8))
        assertEquals("badge.png", store.load(created.id).project.source.displayName)
    }

    @Test fun importRulesAndMessagesAreShared() {
        fun message(bytes: ByteArray, decoder: RasterDecoder = JdkDecoder) =
            assertFailsWith<ImportException> { ImageImport.decode(bytes, "x", decoder) }.message!!
        assertEquals("The file is empty.", message(ByteArray(0)))
        assertTrue("not a supported image" in message("GIF89a not really".toByteArray()))
        assertTrue("damaged" in message(png.copyOf(png.size / 2)))
        val tooLarge = object : RasterDecoder {
            override fun decode(bytes: ByteArray): Raster = throw IllegalArgumentException("Image exceeds the 4 MiPixel or 16384 pixel side limit")
            override fun bounds(bytes: ByteArray) = RasterSize(5000, 5000)
        }
        assertEquals("The image is 5000 × 5000 px (25.0 MP). The limit is 4.2 MP and 16384 px per side.", message(png, tooLarge))
        assertFailsWith<ImportException> { ImageImport.checkDeclared(40L * 1024 * 1024, "image/png") }
        assertTrue("GIF" in assertFailsWith<ImportException> { ImageImport.checkDeclared(null, "image/gif") }.message!!)
        ImageImport.checkDeclared(1024, "image/webp")
        ImageImport.checkDeclared(null, "application/octet-stream")
        assertEquals("image/png", ImageImport.sniffMime(png))
    }

    @Test fun conversionOptionsRoundTripThroughSettings() {
        for (preset in Preset.entries) for (mode in LayerMode.entries) for (background in BackgroundChoice.entries) {
            val options = ConversionOptions(name = "n").withPreset(preset)
                .copy(layerMode = mode, background = background, manualRgb = 0x123456, autoBacking = false, backingRgb = 0x2f5fd0)
            assertEquals(options, ConversionOptions.from(options.toSettings(), "n"), "$preset $mode $background")
        }
        val custom = ConversionOptions().copy(curveTolerance = 1.5, maxColors = 12, minPixels = 9, alphaThreshold = 64)
        assertEquals(custom, ConversionOptions.from(custom.toSettings(), ""))
        val defaults = ConversionOptions().toSettings()
        assertEquals(Preset.BALANCED, defaults.preset)
        assertEquals(Background.AUTO, defaults.background)
        assertNull(defaults.backingRgb)
    }

    @Test fun sessionKeepsEditsMadeDuringASavePending() {
        val imported = ImageImport.decode(png, "badge.png", JdkDecoder)
        val store = ProjectStore(tempDir())
        val created = store.create("Badge", imported.toSourceImage(), png,
            Converter().convert(imported.raster, ConversionOptions().toSettings()).original)
        val session = ProjectSession(created)
        val layer = created.state.layers.last().id
        session.apply(LayerEdit.Rename(layer, "Ring"))
        val ticket = assertNotNull(session.saveTicket())
        session.apply(LayerEdit.Recolor(layer, 0x00aa00))   // arrives while the save is in flight
        session.saved(ticket, store.save(ticket.project))
        assertTrue(session.isDirty, "the later edit is not on disk yet")
        assertEquals(1, session.project.revision)
        val second = assertNotNull(session.saveTicket())
        session.saved(second, store.save(second.project))
        assertFalse(session.isDirty)
        assertEquals(0x00aa00, store.load(created.id).project.state.layer(layer)!!.rgb)

        assertTrue(session.undo())
        assertEquals("Ring", session.project.state.layer(layer)!!.name)
        assertTrue(session.redo())
        assertEquals(EditResult.Applied, session.resetToOriginal())
        assertEquals(created.resetState(), session.project.state)
        assertFailsWith<IllegalArgumentException> { session.rename("   ") }
        assertTrue(session.updateExport(ExportPrefs(format = VectorFormat.DXF)))
        assertFalse(session.updateExport(ExportPrefs(format = VectorFormat.DXF)))
    }

    @Test fun pathGeometryMatchesRingStructure() {
        val imported = ImageImport.decode(png, "badge.png", JdkDecoder)
        for (preset in listOf(Preset.BALANCED, Preset.REFERENCE)) {
            val snapshot = Converter().convert(imported.raster, ConversionOptions().withPreset(preset).toSettings()).original
            for (layer in snapshot.layers) {
                var moves = 0; var closes = 0; var cubics = 0; var lines = 0
                PathGeometry.emit(layer.rings, object : PathSink {
                    override fun moveTo(x: Double, y: Double) { moves++ }
                    override fun lineTo(x: Double, y: Double) { lines++ }
                    override fun cubicTo(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double) { cubics++ }
                    override fun close() { closes++ }
                })
                assertEquals(layer.rings.size, moves)
                assertEquals(layer.rings.size, closes)
                if (preset == Preset.REFERENCE) assertEquals(0, cubics)
                else assertEquals(layer.rings.sumOf { r -> r.segments.count { it.c1 != null } }, cubics)
            }
        }
    }
}
