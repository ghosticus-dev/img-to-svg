package dev.ghosticus.vectorlayers.desktop

import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.project.EditResult
import dev.ghosticus.vectorlayers.core.project.ExportScope
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.ProjectPackage
import dev.ghosticus.vectorlayers.core.project.VectorFormat
import dev.ghosticus.vectorlayers.core.workflow.BackgroundChoice
import dev.ghosticus.vectorlayers.desktop.platform.DesktopDialogs
import dev.ghosticus.vectorlayers.desktop.platform.DesktopEnvironment
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.*

/** Answers file dialogs the way a person would, and records what was asked. */
class FakeDialogs(private val root: Path) : DesktopDialogs {
    var image: Path? = null
    var project: Path? = null
    var cancel = false
    val asked = mutableListOf<String>()
    override fun openImage(startDir: Path?) = image.also { asked += "openImage" }
    override fun openProject(startDir: Path?) = project.also { asked += "openProject" }
    override fun saveFile(startDir: Path?, suggestedName: String, extension: String): Path? {
        asked += "saveFile:$suggestedName"
        return if (cancel) null else root.resolve(suggestedName)
    }
    override fun saveFolder(startDir: Path?, suggestedName: String): Path? {
        asked += "saveFolder:$suggestedName"
        return if (cancel) null else root.resolve(suggestedName)
    }
}

/** The desktop workflow end to end, headless: import, convert, edit, save, reopen, export and transfer. */
class AppStateTest {
    private val dirs = mutableListOf<Path>()
    private fun tempDir(prefix: String = "img2svg-desktop"): Path = Files.createTempDirectory(prefix).also { dirs.add(it) }

    @AfterTest fun cleanup() {
        for (d in dirs) Files.walk(d).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
    }

    private fun fixture(name: String, dir: Path): Path {
        val target = dir.resolve(name)
        javaClass.getResourceAsStream("/fixtures/$name")!!.use { Files.copy(it, target) }
        return target
    }

    private fun await(job: Job?) = runBlocking { withTimeout(60_000) { job?.join() } }
    private fun flush(state: AppState) = runBlocking { state.flushSave() }

    private fun newState(data: Path, dialogs: DesktopDialogs) = AppState(DesktopEnvironment(data), dialogs, saveDelayMs = 10)

    @Test fun importConvertEditSaveAndReopen() {
        val data = tempDir()
        val files = tempDir()
        val dialogs = FakeDialogs(files)
        val state = newState(data, dialogs)
        await(state.refreshLibrary())
        assertEquals(0, state.library!!.projects.size)

        // Native import (here a WebP) shows the settings with the suggested name.
        dialogs.image = fixture("badge-lossless.webp", files)
        await(state.openImageDialog())
        val staged = assertNotNull(state.staged)
        assertEquals("badge-lossless", state.options.name)
        assertEquals("WebP", staged.source.formatLabel)
        assertEquals(Screen.WORKSPACE, state.screen)

        // The eyedropper samples the image; then back to the automatic background.
        state.pickBackground(60, 45)
        assertEquals(BackgroundChoice.MANUAL, state.options.background)
        state.options = state.options.copy(background = BackgroundChoice.AUTO, name = "Badge")
        await(state.convert())
        val project = assertNotNull(state.project)
        assertNull(state.staged)
        assertEquals("Badge", project.name)
        assertEquals(LayerMode.STACKED, project.original.settings.layerMode)
        val base = assertNotNull(project.state.backing)
        assertEquals(0, project.state.layers.indexOf(base), "base stays at the bottom")
        assertEquals(1, base.rings.count { !it.hole })
        assertEquals(0, base.rings.count { it.hole })
        assertNotNull(state.lastConversion)
        assertNotNull(state.store.thumbnail(project.id))

        // Layer edits through the same calls the panel, menus and keys use.
        // The ring matches the automatic base color, so it starts hidden; edit the top visible color.
        assertTrue(project.state.layers.any { !it.isBacking && !it.visible && it.rgb == base.rgb })
        val top = project.state.layers.last { it.visible && !it.isBacking }
        val index = project.state.layers.indexOf(top)
        state.selectedLayerId = top.id
        assertEquals(EditResult.Applied, state.edit(LayerEdit.Rename(top.id, "Blue half")))
        assertEquals(EditResult.Applied, state.edit(LayerEdit.Recolor(top.id, 0x2266aa)))
        state.toggleVisible()
        assertFalse(state.project!!.state.layer(top.id)!!.visible)
        state.toggleVisible()
        state.moveLayer(-1)
        assertEquals(index - 1, state.project!!.state.layers.indexOfFirst { it.id == top.id })
        state.toggleLocked()
        assertTrue(state.edit(LayerEdit.Recolor(top.id, 0)) is EditResult.Rejected, "locked layers refuse edits")
        state.toggleLocked()
        state.selectedLayerId = base.id
        state.moveLayer(1)
        assertEquals(0, state.project!!.state.layers.indexOfFirst { it.isBacking }, "the base cannot leave the bottom")
        val other = state.project!!.state.layers[1]
        state.deleteLayer(other.id)
        assertNull(state.project!!.state.layer(other.id))
        state.undo()
        assertNotNull(state.project!!.state.layer(other.id))
        state.redo()
        assertNull(state.project!!.state.layer(other.id))
        state.undo()
        state.renameOpenProject("Badge for the shop")
        flush(state)
        assertEquals(SaveStatus.SAVED, state.saveStatus)

        // A fresh app instance on the same data folder sees every change.
        kotlinx.coroutines.runBlocking { state.shutdown() }
        val again = newState(data, FakeDialogs(files))
        await(again.refreshLibrary())
        val summary = again.library!!.projects.single()
        assertEquals("Badge for the shop", summary.name)
        assertEquals(summary.id, again.lastOpenedId)
        await(again.openProject(summary.id))
        val reopened = assertNotNull(again.project)
        val layer = reopened.state.layer(top.id)!!
        assertEquals("Blue half" to 0x2266aa, layer.name to layer.rgb)
        assertNotNull(reopened.state.layer(other.id))
        assertNotNull(again.sourceImage)
        kotlinx.coroutines.runBlocking { again.shutdown() }
    }

    @Test fun exportsSvgDxfSingleLayerAndFolders() {
        val data = tempDir()
        val files = tempDir()
        val dialogs = FakeDialogs(files)
        val state = newState(data, dialogs)
        assertNotNull(state.importImage(fixture("badge.png", files))).let(::await)
        await(state.convert())
        val p = state.project!!
        val visible = p.state.layers.count { it.visible }

        await(state.export())
        val svg = files.resolve("badge.svg")
        assertTrue(Files.exists(svg))
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(svg.toFile())
        assertEquals("150mm", doc.documentElement.getAttribute("width"))
        assertTrue("class=\"backing\"" in Files.readString(svg))

        state.updateExport(p.export.copy(format = VectorFormat.DXF, scope = ExportScope.EACH_VISIBLE_LAYER, width = 6.0,
            unit = dev.ghosticus.vectorlayers.core.project.LengthUnit.INCH))
        await(state.export())
        val folder = files.resolve("badge-dxf-layers")
        val dxfs = Files.list(folder).use { s -> s.map { it.fileName.toString() }.sorted().toList() }
        assertEquals(visible, dxfs.size)
        assertTrue(dxfs.first().endsWith("-base.dxf"), dxfs.first())
        for (name in dxfs) {
            val text = Files.readString(folder.resolve(name))
            assertTrue(text.endsWith("EOF\r\n") && "\$INSUNITS\r\n70\r\n1\r\n" in text, name)
        }
        // Exporting again never overwrites the earlier folder.
        await(state.export())
        assertTrue(Files.isDirectory(files.resolve("badge-dxf-layers (2)")))

        // Individual-layer export uses the current format and size.
        val layer = p.state.layers.last()
        await(state.export(layer.id))
        assertTrue(dialogs.asked.last().startsWith("saveFile:badge-"), dialogs.asked.last())
        assertTrue(Files.readString(files.resolve(dialogs.asked.last().removePrefix("saveFile:"))).contains("EOF"))

        // Canceling the dialog writes nothing.
        dialogs.cancel = true
        val before = Files.list(files).use { it.count() }
        await(state.export())
        assertEquals(before, Files.list(files).use { it.count() })
        assertEquals("Export canceled. Nothing was written.", state.lastNotice?.text)
        kotlinx.coroutines.runBlocking { state.shutdown() }
    }

    @Test fun projectsMoveThroughPackagesFoldersAndDrops() {
        val files = tempDir()
        val first = newState(tempDir(), FakeDialogs(files))
        await(first.importImage(fixture("badge.jpg", files)))
        await(first.convert())
        val p = first.project!!
        first.edit(LayerEdit.Rename(p.state.layers.last().id, "Moved layer"))
        flush(first)
        await(first.exportProjectPackage(p.id))
        val pkg = files.resolve("badge.${ProjectPackage.EXTENSION}")
        assertTrue(Files.exists(pkg))
        await(first.exportProjectFolder(p.id))
        val folder = files.resolve("badge-project")
        assertTrue(Files.isRegularFile(folder.resolve("project.json")))
        kotlinx.coroutines.runBlocking { first.shutdown() }

        // Package into a second library, by dialog.
        val dialogs = FakeDialogs(files).apply { project = pkg }
        val second = newState(tempDir(), dialogs)
        await(second.importProjectDialog())
        assertEquals(p.id, second.project?.id)
        assertEquals("Moved layer", second.project!!.state.layers.last().name)
        // The same project again (a folder this time, dropped on the window) becomes a copy.
        second.handleDrop(listOf(folder))
        runBlocking { withTimeout(30_000) { while (second.library?.projects?.size != 2) kotlinx.coroutines.delay(20) } }
        assertTrue(second.lastNotice!!.text.contains("as a copy"), second.lastNotice!!.text)
        kotlinx.coroutines.runBlocking { second.shutdown() }

        // A damaged package is refused and nothing is added.
        val broken = files.resolve("broken.imgsvg")
        Files.write(broken, Files.readAllBytes(pkg).copyOf(200))
        val third = newState(tempDir(), FakeDialogs(files))
        third.handleDrop(listOf(broken))
        runBlocking { withTimeout(30_000) { while (third.lastNotice == null) kotlinx.coroutines.delay(20) } }
        assertTrue(third.lastNotice!!.text.startsWith("This project could not be imported"), third.lastNotice!!.text)
        await(third.refreshLibrary())
        assertEquals(0, third.library!!.projects.size)
        kotlinx.coroutines.runBlocking { third.shutdown() }
    }

    @Test fun importProblemsAreExplained() {
        val files = tempDir()
        val state = newState(tempDir(), FakeDialogs(files))
        val gif = files.resolve("anim.gif").also { Files.write(it, "GIF89a".toByteArray() + ByteArray(32)) }
        await(state.importImage(gif))
        assertEquals("GIF images are not supported. Choose a PNG, JPEG or WebP image.", state.importError)
        val bytes = javaClass.getResourceAsStream("/fixtures/badge-lossy.webp")!!.readBytes()
        val cut = files.resolve("cut.webp").also { Files.write(it, bytes.copyOf(bytes.size / 2)) }
        await(state.importImage(cut))
        assertEquals("The image appears to be damaged and could not be decoded.", state.importError)
        await(state.importImage(files.resolve("missing.png")))
        assertEquals("The file is no longer available.", state.importError)
        assertNull(state.staged)
        kotlinx.coroutines.runBlocking { state.shutdown() }
    }

    @Test fun conversionCanBeCanceledAndReconvertedWithoutTouchingTheOriginal() {
        val files = tempDir()
        val state = newState(tempDir(), FakeDialogs(files))
        await(state.importImage(fixture("badge.png", files)))
        val job = state.convert()
        state.cancelConversion()
        await(job)
        await(state.refreshLibrary())
        assertTrue(state.library!!.projects.size <= 1, "a canceled conversion leaves at most the completed project")

        if (state.project == null) await(state.convert())
        val original = state.project!!
        await(state.regenerate())
        assertEquals(original.id, state.regenerating?.id)
        assertEquals(original.original.settings.preset, state.options.preset)
        state.options = state.options.copy(layerMode = LayerMode.OUTLINE)
        await(state.convert())
        val outline = state.project!!
        assertNotEquals(original.id, outline.id)
        assertEquals(1, outline.state.layers.size)
        assertTrue(outline.state.layers.single().isBacking)
        assertEquals(original.state.layers.size, state.store.load(original.id).project.state.layers.size)
        kotlinx.coroutines.runBlocking { state.shutdown() }
    }
}
