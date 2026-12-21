package dev.ghosticus.vectorlayers.core.project

import dev.ghosticus.vectorlayers.core.*
import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.hypot
import kotlin.test.*

class TestProject {
    private val dirs = mutableListOf<Path>()
    private var now = 1_700_000_000_000L
    private fun store(): ProjectStore {
        val dir = Files.createTempDirectory("img2svg-projects")
        dirs.add(dir)
        return ProjectStore(dir) { now++ }
    }

    @AfterTest fun cleanup() {
        for (dir in dirs) Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
    }

    // A badge: dark outline, gold fill, red center dot, on white. Encoded as a real PNG.
    private val pixels = IntArray(80 * 60) { i ->
        val x = i % 80
        val y = i / 80
        val r = hypot((x - 39.5) / 1.3, y - 29.5)
        when {
            r >= 26 -> -1
            r >= 22 -> 0xff201a18.toInt()
            r < 6 -> 0xffcc2a2a.toInt()
            else -> 0xfff0b830.toInt()
        }
    }
    private val png: ByteArray = ByteArrayOutputStream().also { out ->
        val image = java.awt.image.BufferedImage(80, 60, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, 80, 60, pixels, 0, 80)
        ImageIO.write(image, "png", out)
    }.toByteArray()

    private fun convert(mode: LayerMode = LayerMode.STACKED, preset: Preset = Preset.BALANCED) =
        Converter().convert(Raster(Metadata(RasterSize(80, 60), "image/png"), pixels),
            preset.settings().copy(layerMode = mode)).original

    private fun source() = SourceImage("source.png", "badge.png", "image/png", 80, 60, png.size.toLong(),
        ProjectStore.sha256(png), false)

    private fun create(store: ProjectStore, mode: LayerMode = LayerMode.STACKED, preset: Preset = Preset.BALANCED) =
        store.create("Badge", source(), png, convert(mode, preset))

    private fun sameGeometry(a: List<Ring>, b: List<Ring>) {
        assertEquals(a.size, b.size)
        a.zip(b).forEach { (x, y) ->
            assertEquals(x.nodes, y.nodes)
            assertEquals(x.segments, y.segments)
            assertEquals(x.parent, y.parent)
            assertEquals(x.hole, y.hole)
        }
    }

    @Test fun projectRoundTripsThroughTheStore() {
        for (preset in listOf(Preset.BALANCED, Preset.REFERENCE)) {
            val store = store()
            val created = create(store, preset = preset)
            val loaded = store.load(created.id)
            assertFalse(loaded.recoveredFromBackup)
            val p = loaded.project
            assertEquals(created.id, p.id)
            assertEquals("Badge", p.name)
            assertEquals(created.source, p.source)
            assertEquals(created.export, p.export)
            assertEquals(created.original.settings, p.original.settings)
            assertEquals(created.original.backgroundRgb, p.original.backgroundRgb)
            assertEquals(created.state.layers.map { it.copy(rings = emptyList()) }, p.state.layers.map { it.copy(rings = emptyList()) })
            created.state.layers.zip(p.state.layers).forEach { (a, b) -> sameGeometry(a.rings, b.rings) }
            created.original.layers.zip(p.original.layers).forEach { (a, b) ->
                assertEquals(a.id, b.id)
                assertEquals(a.kind, b.kind)
                assertEquals(a.mask.editableCopy(), b.mask.editableCopy())
                sameGeometry(a.rings, b.rings)
            }
            for (writer in listOf(Svg, Dxf)) assertEquals(writer.render(created.original), writer.render(p.original))
            assertContentEquals(png, store.readSource(created.id))
        }
    }

    @Test fun initialStateMarksTheBackingAndHidesSameColorOverlay() {
        val state = EditState.initial(convert())
        assertTrue(state.layers.first().isBacking)
        assertEquals("Base silhouette", state.layers.first().name)
        val hidden = state.layers.filter { !it.visible }
        assertEquals(listOf(0x201a18), hidden.map { it.rgb })
        assertFalse(hidden.single().isBacking)
        assertTrue(state.layers.map { it.name }.toSet().size == state.layers.size)
    }

    @Test fun rejectsUnsupportedVersionsAndInvalidDocuments() {
        val store = store()
        val p = create(store)
        val dir = store.root.resolve(p.id)
        val good = Files.readString(dir.resolve(ProjectStore.STATE))
        fun damaged(text: String): String {
            Files.writeString(dir.resolve(ProjectStore.STATE), text)
            Files.deleteIfExists(dir.resolve(ProjectStore.BACKUP))
            return assertFailsWith<ProjectFormatException> { store.load(p.id) }.message!!
        }
        assertTrue(damaged(good.replace("\"schemaVersion\":1", "\"schemaVersion\":2")).contains("schema version 2"))
        assertTrue(damaged(good.replace("\"schemaVersion\":1", "\"schemaVersion\":0")).contains("Invalid schema"))
        assertTrue(damaged(good.replace(Project.FORMAT, "something-else")).contains("Not an Img-to-SVG"))
        damaged(good.replace("\"kind\":\"BACKING\"", "\"kind\":\"MYSTERY\""))
        damaged(good.replace("\"color\":\"#", "\"color\":\"#zz"))
        damaged(good.substring(0, good.length / 2))
        damaged("""{"format":"${Project.FORMAT}","schemaVersion":1}""")
        damaged(good.replace("\"nodes\":[", "\"nodes\":[9999,9999,"))
        // A curve path that does not close.
        damaged(Regex("\"path\":\\[\\[([0-9.]+),").replaceFirst(good, "\"path\":[[0.25,"))
        // The id inside must match the folder.
        damaged(good.replace(p.id, "00000000-0000-0000-0000-000000000000"))
        Files.writeString(dir.resolve(ProjectStore.STATE), good)
        assertEquals(p.id, store.load(p.id).project.id)
        // Original conversion is validated too.
        val original = Files.readString(dir.resolve(ProjectStore.ORIGINAL))
        Files.writeString(dir.resolve(ProjectStore.ORIGINAL), original.replace("\"pixels\":", "\"pixels\":1"))
        assertFailsWith<ProjectFormatException> { store.load(p.id) }
        Files.writeString(dir.resolve(ProjectStore.ORIGINAL), original.replace("\"schemaVersion\":1", "\"schemaVersion\":7"))
        assertTrue(assertFailsWith<ProjectFormatException> { store.load(p.id) }.message!!.contains("Update the app"))
        Files.delete(dir.resolve(ProjectStore.ORIGINAL))
        assertFailsWith<ProjectFormatException> { store.load(p.id) }
    }

    @Test fun editsSaveWithoutTouchingTheOriginal() {
        val store = store()
        val p = create(store)
        val dir = store.root.resolve(p.id)
        val originalBytes = Files.readAllBytes(dir.resolve(ProjectStore.ORIGINAL))
        val history = EditHistory(p.state)
        val color = p.state.layers[1]
        assertEquals(EditResult.Applied, history.apply(LayerEdit.Recolor(color.id, 0x00aa55)))
        assertEquals(EditResult.Applied, history.apply(LayerEdit.Rename(color.id, "  Grass   green ")))
        assertEquals(EditResult.Applied, history.apply(LayerEdit.SetVisible(p.state.layers.last().id, false)))
        var saved = store.save(p.copy(state = history.current))
        assertEquals(1, saved.revision)
        assertTrue(saved.modifiedAt > p.modifiedAt)
        val reopened = store.load(p.id).project
        assertEquals("Grass green", reopened.state.layer(color.id)!!.name)
        assertEquals(0x00aa55, reopened.state.layer(color.id)!!.rgb)
        assertFalse(reopened.state.layers.last().visible)
        assertContentEquals(originalBytes, Files.readAllBytes(dir.resolve(ProjectStore.ORIGINAL)))
        // Reset restores the first conversion as a new, undoable edit.
        val resetHistory = EditHistory(reopened.state)
        assertEquals(EditResult.Applied, resetHistory.apply(LayerEdit.Replace(reopened.resetState())))
        assertEquals(EditState.initial(p.original).layers.map { it.copy(rings = emptyList()) },
            resetHistory.current.layers.map { it.copy(rings = emptyList()) })
        assertTrue(resetHistory.undo())
        assertEquals("Grass green", resetHistory.current.layer(color.id)!!.name)
        saved = store.save(reopened.copy(state = resetHistory.current))
        assertEquals(2, saved.revision)
        assertContentEquals(originalBytes, Files.readAllBytes(dir.resolve(ProjectStore.ORIGINAL)))
    }

    @Test fun interruptedSavesKeepTheLastGoodState() {
        val store = store()
        val p = create(store)
        val renamed = store.save(p.copy(name = "First save"))
        for (phase in listOf("written", "backup")) {
            store.interruptAfter = { if (it == phase) throw java.io.IOException("power lost at $phase") }
            assertFailsWith<java.io.IOException> { store.save(renamed.copy(name = "Never saved")) }
            store.interruptAfter = null
            assertEquals("First save", store.load(p.id).project.name)
        }
        assertTrue(Files.exists(store.root.resolve(p.id).resolve("${ProjectStore.STATE}.tmp")))
        assertTrue(store.recover() >= 1)
        assertFalse(Files.exists(store.root.resolve(p.id).resolve("${ProjectStore.STATE}.tmp")))
        assertEquals("First save", store.load(p.id).project.name)
    }

    @Test fun damagedStateRecoversFromBackup() {
        val store = store()
        val p = create(store)
        val first = store.save(p.copy(name = "One"))
        store.save(first.copy(name = "Two"))
        val state = store.root.resolve(p.id).resolve(ProjectStore.STATE)
        Files.write(state, Files.readAllBytes(state).copyOf(40))
        val loaded = store.load(p.id)
        assertTrue(loaded.recoveredFromBackup)
        assertEquals("One", loaded.project.name)
        // Saving again repairs the primary file.
        store.save(loaded.project)
        assertFalse(store.load(p.id).recoveredFromBackup)
    }

    @Test fun interruptedCreateLeavesNoPartialProject() {
        val store = store()
        store.interruptAfter = { if (it == "create") throw java.io.IOException("killed") }
        assertFailsWith<java.io.IOException> { create(store) }
        store.interruptAfter = null
        assertTrue(store.list().projects.isEmpty())
        assertTrue(store.list().damaged.isEmpty())
        // Corrupted source bytes are refused before anything is written.
        assertFailsWith<IllegalArgumentException> {
            store.create("Bad", source(), png.copyOf(png.size - 1), convert())
        }
    }

    @Test fun libraryListsRenamesDuplicatesAndDeletes() {
        val store = store()
        val a = create(store)
        val b = create(store, LayerMode.SEPARATED)
        store.writeThumbnail(a.id, png)
        assertEquals(listOf(b.id, a.id), store.list().projects.map { it.id })
        store.rename(a.id, "Renamed badge")
        assertEquals("Renamed badge", store.list().projects.first().name)
        val copy = store.duplicate(a.id)
        assertEquals("Copy of Renamed badge", copy.name)
        assertNotEquals(a.id, copy.id)
        assertNotNull(store.thumbnail(copy.id))
        val copied = store.load(copy.id).project
        assertEquals(Svg.render(store.load(a.id).project.original), Svg.render(copied.original))
        // Editing the copy leaves the source project alone.
        store.save(copied.copy(state = copied.state.apply(LayerEdit.Delete(copied.state.layers.last().id))))
        assertEquals(a.state.layers.size, store.load(a.id).project.state.layers.size)
        store.delete(b.id)
        assertEquals(setOf(a.id, copy.id), store.list().projects.map { it.id }.toSet())
        // A damaged folder is listed separately so it can be removed.
        Files.writeString(store.root.resolve(copy.id).resolve(ProjectStore.STATE), "{}")
        Files.deleteIfExists(store.root.resolve(copy.id).resolve(ProjectStore.BACKUP))
        assertEquals(listOf(copy.id), store.list().damaged.map { it.id })
        store.delete(copy.id)
        assertTrue(store.list().damaged.isEmpty())
        assertFailsWith<IllegalArgumentException> { store.load("../escape") }
    }

    @Test fun damagedSourceIsDetected() {
        val store = store()
        val p = create(store)
        val file = store.root.resolve(p.id).resolve("source.png")
        Files.write(file, Files.readAllBytes(file).also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        assertFailsWith<ProjectFormatException> { store.readSource(p.id) }
    }

    @Test fun layerVisibilityOrderColorAndDeletion() {
        var state = EditState.initial(convert())
        val base = state.layers.first()
        val top = state.layers.last()
        val middle = state.layers[1]
        state = state.apply(LayerEdit.SetVisible(base.id, false))
        assertFalse(state.layers.first().visible)
        state = state.apply(LayerEdit.Move(top.id, -10))
        assertEquals(top.id, state.layers[1].id, "colors cannot move beneath the base")
        assertTrue(state.layers.first().isBacking)
        assertFailsWith<EditRejected> { state.apply(LayerEdit.Move(base.id, 1)) }
        state = state.apply(LayerEdit.Recolor(middle.id, 0x123456))
        assertEquals(0x123456, state.layer(middle.id)!!.rgb)
        assertFailsWith<EditRejected> { state.apply(LayerEdit.Recolor(middle.id, 0x1000000)) }
        assertFailsWith<EditRejected> { state.apply(LayerEdit.Rename(middle.id, "   ")) }
        state = state.apply(LayerEdit.SetLocked(middle.id, true))
        for (edit in listOf(LayerEdit.Rename(middle.id, "x"), LayerEdit.Recolor(middle.id, 0), LayerEdit.Delete(middle.id),
            LayerEdit.Move(middle.id, 1))) assertFailsWith<EditRejected> { state.apply(edit) }
        state = state.apply(LayerEdit.SetVisible(middle.id, false))
        state = state.apply(LayerEdit.SetLocked(middle.id, false)).apply(LayerEdit.Delete(middle.id))
        assertNull(state.layer(middle.id))
        assertFailsWith<EditRejected> { state.apply(LayerEdit.Delete(middle.id)) }
    }

    @Test fun undoAndRedo() {
        val initial = EditState.initial(convert())
        val id = initial.layers[1].id
        val history = EditHistory(initial, limit = 3)
        assertFalse(history.canUndo)
        history.apply(LayerEdit.Rename(id, "A"))
        history.apply(LayerEdit.Rename(id, "B"))
        assertEquals(EditResult.Unchanged, history.apply(LayerEdit.Rename(id, "B")))
        assertTrue(history.apply(LayerEdit.Rename("missing", "C")) is EditResult.Rejected)
        assertTrue(history.undo())
        assertEquals("A", history.current.layer(id)!!.name)
        assertTrue(history.redo())
        assertEquals("B", history.current.layer(id)!!.name)
        assertTrue(history.undo())
        history.apply(LayerEdit.Rename(id, "D"))
        assertFalse(history.canRedo, "a new edit clears redo")
        repeat(5) { history.apply(LayerEdit.Rename(id, "N$it")) }
        var steps = 0
        while (history.undo()) steps++
        assertEquals(3, steps, "history is bounded")
    }

    private fun Project.edited(): Project {
        var s = state
        val colors = s.layers.filter { !it.isBacking && it.visible }
        s = s.apply(LayerEdit.Recolor(colors[0].id, 0x00ff00))
        s = s.apply(LayerEdit.Rename(colors[0].id, "Leaf & Stem"))
        s = s.apply(LayerEdit.SetVisible(colors[1].id, false))
        return copy(state = s)
    }

    @Test fun exportsReflectTheEditedState() {
        val store = store()
        val p = store.save(create(store).edited())
        val reopened = store.load(p.id).project
        val svg = ProjectExport.render(reopened, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED)).single()
        assertEquals("badge.svg", svg.name)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(svg.text.byteInputStream())
        val groups = doc.getElementsByTagName("g")
        val visible = reopened.state.layers.filter { it.visible }
        assertEquals(visible.size, groups.length)
        assertEquals("Base_silhouette", (groups.item(0) as org.w3c.dom.Element).getAttribute("id"))
        assertTrue(svg.text.contains("""<g id="Leaf_Stem" fill="#00ff00"><title>Leaf &amp; Stem</title>"""))
        val exportIds = ProjectExport.exportIds(reopened.state)
        val hidden = reopened.state.layers.filter { !it.visible }
        assertEquals(2, hidden.size)
        hidden.forEach { assertFalse(svg.text.contains("id=\"${exportIds.getValue(it.id)}\"")) }
        // The stored original is unaffected by edits.
        assertFalse(Svg.render(reopened.original).contains("#00ff00"))

        val dxf = ProjectExport.render(reopened, ExportRequest(VectorFormat.DXF, ExportScope.VISIBLE_COMBINED)).single()
        assertTrue(dxf.text.contains("2\r\nLeaf_Stem\r\n") && dxf.text.contains("420\r\n${0x00ff00}\r\n"))
        val each = ProjectExport.render(reopened, ExportRequest(VectorFormat.DXF, ExportScope.EACH_VISIBLE_LAYER))
        assertEquals(visible.size, each.size)
        assertEquals(each.size, each.map { it.name }.toSet().size)
        assertTrue(each.first().name.endsWith("01-base.dxf"))
        val base = ProjectExport.render(reopened, ExportRequest(VectorFormat.SVG, ExportScope.BACKING_ONLY)).single()
        assertEquals("badge-base.svg", base.name)
        assertEquals(1, Regex("<g ").findAll(base.text).count())
        val selected = ProjectExport.render(reopened, ExportRequest(VectorFormat.SVG, ExportScope.SELECTED_LAYER,
            selectedLayerId = reopened.state.layers.last().id)).single()
        assertEquals(1, Regex("<g ").findAll(selected.text).count())
        assertFailsWith<ExportException> {
            ProjectExport.render(reopened, ExportRequest(VectorFormat.DXF, ExportScope.VISIBLE_COMBINED, singlePass = true))
        }
        assertFailsWith<ExportException> { ProjectExport.render(reopened, ExportRequest(VectorFormat.SVG, ExportScope.SELECTED_LAYER)) }
        val unlocked = reopened.state.apply(LayerEdit.SetLocked(reopened.state.backing!!.id, false))
        val noBase = reopened.copy(state = unlocked.apply(LayerEdit.Delete(reopened.state.backing!!.id)))
        assertFailsWith<ExportException> { ProjectExport.render(noBase, ExportRequest(VectorFormat.SVG, ExportScope.BACKING_ONLY)) }
        val allHidden = noBase.copy(state = EditState(noBase.state.layers.map { it.copy(visible = false) }))
        assertFailsWith<ExportException> { ProjectExport.render(allHidden, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED)) }
        // Single-pass remains available for one-sheet color selections.
        val colorsOnly = noBase.copy(state = EditState(noBase.state.layers.map { it.copy(visible = true) }))
        assertTrue(ProjectExport.render(colorsOnly, ExportRequest(VectorFormat.DXF, ExportScope.VISIBLE_COMBINED, singlePass = true))
            .single().text.contains("LWPOLYLINE"))
    }

    @Test fun physicalDimensionsAreExact() {
        val p = create(store())
        fun svgSize(unit: LengthUnit, width: Double): Pair<String, String> {
            val text = ProjectExport.render(p, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED, unit, width)).single().text
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(text.byteInputStream()).documentElement
            assertEquals("0 0 80 60", root.getAttribute("viewBox"))
            return root.getAttribute("width") to root.getAttribute("height")
        }
        assertEquals("120mm" to "90mm", svgSize(LengthUnit.MILLIMETER, 120.0))
        assertEquals("4in" to "3in", svgSize(LengthUnit.INCH, 4.0))
        assertEquals(90.0, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED, width = 120.0).physicalHeight(p.source))

        // On a full-canvas project the base spans exactly the image, so DXF extents equal the requested size.
        val canvas = Converter().convert(Raster(Metadata(RasterSize(80, 60), "image/png"), pixels),
            Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED, background = Background.CANVAS)).original
        val full = store().create("Canvas", source(), png, canvas)
        fun dxfExtent(unit: LengthUnit, width: Double): Triple<Double, Double, String> {
            val text = ProjectExport.render(full, ExportRequest(VectorFormat.DXF, ExportScope.BACKING_ONLY, unit, width)).single().text
            val pairs = text.trim().lines().chunked(2).map { it[0] to it[1] }
            val xs = pairs.filter { it.first == "10" }.map { it.second.toDouble() }
            val ys = pairs.filter { it.first == "20" }.map { it.second.toDouble() }
            val units = pairs[pairs.indexOf("9" to "\$INSUNITS") + 1].second
            return Triple(xs.max() - xs.min(), ys.max() - ys.min(), units)
        }
        val (mmX, mmY, mmUnits) = dxfExtent(LengthUnit.MILLIMETER, 200.0)
        assertEquals(200.0, mmX, 1e-9)
        assertEquals(150.0, mmY, 1e-9)
        assertEquals("4", mmUnits)
        val (inX, inY, inUnits) = dxfExtent(LengthUnit.INCH, 8.0)
        assertEquals(8.0, inX, 1e-9)
        assertEquals(6.0, inY, 1e-9)
        assertEquals("1", inUnits)
        assertFailsWith<IllegalArgumentException> { ExportPrefs(width = -1.0) }
        assertFailsWith<IllegalArgumentException> { ExportOptions(widthMm = 1.0, widthIn = 1.0) }
    }

    @Test fun exportIdsAreUniqueAndSafe() {
        val state = EditState.initial(convert())
        val unlocked = state.backing?.let { state.apply(LayerEdit.SetLocked(it.id, false)) } ?: state
        val renamed = unlocked.layers.fold(unlocked) { s, l -> s.apply(LayerEdit.Rename(l.id, "1 <Same>")) }
        val ids = ProjectExport.exportIds(renamed).values
        assertEquals(ids.size, ids.map { it.lowercase() }.toSet().size)
        assertTrue(ids.all { Regex("^[A-Za-z][A-Za-z0-9_]*$").matches(it) })
        assertEquals("img-to-svg", ProjectExport.fileStem("???"))
        assertEquals("my-bull-v2", ProjectExport.fileStem("My Bull (v2)"))
    }
}
