package dev.ghosticus.vectorlayers.core.project

import dev.ghosticus.vectorlayers.core.Converter
import dev.ghosticus.vectorlayers.core.Metadata
import dev.ghosticus.vectorlayers.core.Raster
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.workflow.ConversionOptions
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.test.*

/** The portable package and folder import used to move projects between libraries and platforms. */
class TestProjectPackage {
    private val dirs = mutableListOf<Path>()
    private fun tempDir(): Path = Files.createTempDirectory("img2svg-package").also { dirs.add(it) }

    @AfterTest fun cleanup() {
        for (dir in dirs) Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
    }

    private val pixels = IntArray(48 * 40) { i ->
        val x = i % 48; val y = i / 48
        val r = hypot(x - 23.5, y - 19.5)
        when { r >= 17 -> 0; r >= 13 -> 0xff1c1b19.toInt(); x < 24 -> 0xffcc3322.toInt(); else -> 0xff2f5fd0.toInt() }
    }
    private val png = ByteArrayOutputStream().also { out ->
        val image = BufferedImage(48, 40, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, 48, 40, pixels, 0, 48)
        ImageIO.write(image, "png", out)
    }.toByteArray()

    private fun project(store: ProjectStore): Project {
        val raster = Raster(Metadata(RasterSize(48, 40), "image/png"), pixels)
        val snapshot = Converter().convert(raster, ConversionOptions().toSettings()).original
        val source = SourceImage("source.png", "badge.png", "image/png", 48, 40, png.size.toLong(), ProjectStore.sha256(png), true)
        val created = store.create("Badge", source, png, snapshot)
        val edited = created.copy(state = created.state.apply(LayerEdit.Recolor(created.state.layers.last().id, 0x00aa55)))
        store.writeThumbnail(created.id, png)
        return store.save(edited)
    }

    /** Rings have identity equality, so states are compared by their content. */
    private fun shape(state: EditState) = state.layers.map { l ->
        listOf(l.id, l.kind, l.name, l.rgb, l.visible, l.locked, l.rings.map { listOf(it.hole, it.parent, it.nodes, it.segments) })
    }

    private fun packageOf(store: ProjectStore, id: String) = ByteArrayOutputStream().also { ProjectPackage.write(store, id, it) }.toByteArray()

    private fun rewrite(pkg: ByteArray, change: (String, ByteArray) -> Pair<String, ByteArray>?): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            ZipInputStream(ByteArrayInputStream(pkg)).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val (name, bytes) = change(entry.name, input.readBytes()) ?: continue
                    zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                }
            }
        }
        return out.toByteArray()
    }

    @Test fun packageRoundTripsAProjectWithItsEdits() {
        val from = ProjectStore(tempDir())
        val original = project(from)
        val pkg = packageOf(from, original.id)
        assertContentEquals(pkg, packageOf(from, original.id), "packages are reproducible")

        val to = ProjectStore(tempDir())
        val imported = ProjectPackage.read(to, ByteArrayInputStream(pkg))
        assertFalse(imported.newId)
        assertEquals(original.id, imported.project.id)
        assertEquals(shape(original.state), shape(imported.project.state))
        assertEquals(0x00aa55, imported.project.state.layers.last().rgb)
        assertContentEquals(png, to.readSource(original.id))
        assertNotNull(to.thumbnail(original.id))
        assertContentEquals(ProjectCodec.encodeProject(from.load(original.id).project),
            ProjectCodec.encodeProject(to.load(original.id).project))
        // Nothing platform-specific travels in a package.
        val text = ZipInputStream(ByteArrayInputStream(pkg)).use { z ->
            generateSequence { z.nextEntry }.filter { it.name.endsWith(".json") }.joinToString("") { z.readBytes().toString(Charsets.UTF_8) }
        }
        for (marker in listOf(from.root.toString(), "\\", "C:", "file:", "content://")) assertFalse(marker in text, marker)
    }

    @Test fun importingIntoALibraryThatHasTheProjectKeepsBoth() {
        val store = ProjectStore(tempDir())
        val original = project(store)
        val copy = ProjectPackage.read(store, ByteArrayInputStream(packageOf(store, original.id)))
        assertTrue(copy.newId)
        assertNotEquals(original.id, copy.project.id)
        assertEquals(shape(original.state), shape(copy.project.state))
        assertEquals(2, store.list().projects.size)
        assertEquals(shape(original.state), shape(store.load(original.id).project.state), "the existing project is untouched")
    }

    @Test fun damagedOrForeignPackagesAreRefused() {
        val from = ProjectStore(tempDir())
        val p = project(from)
        val pkg = packageOf(from, p.id)
        fun refused(bytes: ByteArray): String {
            val to = ProjectStore(tempDir())
            val message = assertFailsWith<ProjectFormatException> { ProjectPackage.read(to, ByteArrayInputStream(bytes)) }.message!!
            assertTrue(to.list().projects.isEmpty(), "nothing was added for: $message")
            return message
        }
        assertTrue("checksum" in refused(rewrite(pkg) { n, b ->
            n to if (n == "project/source.png") b.copyOf().also { it[40] = (it[40] + 1).toByte() } else b }))
        assertTrue("Unexpected" in refused(rewrite(pkg) { n, b -> (if (n == "project/thumbnail.png") "../../evil.png" else n) to b }))
        assertTrue("manifest" in refused(rewrite(pkg) { n, b -> if (n == "manifest.json") null else n to b }))
        assertTrue("newer version" in refused(rewrite(pkg) { n, b ->
            n to if (n == "manifest.json") b.toString(Charsets.UTF_8).replace("\"schemaVersion\": 1", "\"schemaVersion\": 9").toByteArray() else b }))
        assertTrue("do not match" in refused(rewrite(pkg) { n, b -> if (n == "project/thumbnail.png") null else n to b }))
        refused("PK\u0003\u0004 truncated".toByteArray())
        refused("not a zip at all".toByteArray())
    }

    @Test fun projectFoldersCopiedFromAnotherDeviceImport() {
        val from = ProjectStore(tempDir())
        val p = project(from)
        val folder = from.root.resolve(p.id)
        Files.write(folder.resolve("project.json.tmp"), byteArrayOf(1, 2, 3))   // leftovers are ignored
        val to = ProjectStore(tempDir())
        val imported = ProjectPackage.importFolder(to, folder)
        assertEquals(p.id, imported.project.id)
        assertEquals(shape(from.load(p.id).project.state), shape(imported.project.state))
        val names = Files.list(to.root.resolve(p.id)).use { s -> s.map { it.fileName.toString() }.toList() }.toSet()
        assertEquals(setOf("source.png", "original.json", "project.json", "thumbnail.png"), names)

        // Exporting a folder writes the same files, ready to copy to another device.
        val exported = tempDir().resolve("Badge project")
        ProjectPackage.writeFolder(from, p.id, exported)
        assertEquals(p.id, ProjectPackage.importFolder(ProjectStore(tempDir()), exported).project.id)
        assertFailsWith<ProjectFormatException> { ProjectPackage.writeFolder(from, p.id, exported) }

        // A folder whose source no longer matches is refused.
        val bad = tempDir().resolve("bad")
        ProjectPackage.writeFolder(from, p.id, bad)
        Files.write(bad.resolve("source.png"), png.copyOf(png.size - 1))
        assertFailsWith<ProjectFormatException> { ProjectPackage.importFolder(ProjectStore(tempDir()), bad) }
        assertFailsWith<ProjectFormatException> { ProjectPackage.importFolder(ProjectStore(tempDir()), tempDir()) }
    }
}
