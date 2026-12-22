package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.*
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.*
import dev.ghosticus.vectorlayers.core.workflow.ConversionOptions
import dev.ghosticus.vectorlayers.core.workflow.ProjectSession
import java.awt.geom.Path2D
import java.nio.file.Files
import kotlin.math.*
import kotlin.test.*

class TestPhaseIVEditing {
    private val size = RasterSize(200, 200)

    private fun poly(vararg xy: Int, parent: Int? = null, hole: Boolean = false): Ring {
        val points = xy.toList().chunked(2) { (x, y) -> Vec(x.toDouble(), y.toDouble()) }
        val ring = ringFromSegments(points.indices.map { Segment(points[it], points[(it + 1) % points.size]) }, parent, hole, size)
        return ring.withOrientation(hole)
    }
    private fun rect(x0: Int, y0: Int, x1: Int, y1: Int, parent: Int? = null, hole: Boolean = false) =
        poly(x0, y0, x1, y0, x1, y1, x0, y1, parent = parent, hole = hole)

    private fun layer(id: String, rgb: Int, vararg rings: Ring, locked: Boolean = false, visible: Boolean = true, kind: LayerKind = LayerKind.COLOR) =
        EditableLayer(id, null, kind, id, rgb, visible, locked, rings.toList())
    private fun state(vararg layers: EditableLayer) = EditState(layers.toList())
    private fun refs(vararg r: Pair<String, Int>) = r.mapTo(LinkedHashSet()) { ShapeRef(it.first, it.second) }

    private fun GeometryCommandResult.ready() = assertIs<GeometryCommandResult.Ready>(this, (this as? GeometryCommandResult.Rejected)?.reason)
    private fun EditState.after(result: GeometryCommandResult) = apply(result.ready().edit)
    private fun LayerResult.ready() = assertIs<LayerResult.Ready>(this, (this as? LayerResult.Rejected)?.reason)

    private fun valid(state: EditState) = assertEquals(emptyList(), GeometryValidator.validateState(state, size, LayerMode.SEPARATED).errors)

    private fun path(rings: List<Ring>) = Path2D.Double(Path2D.WIND_NON_ZERO).also { p ->
        PathGeometry.emit(rings, object : PathSink {
            override fun moveTo(x: Double, y: Double) = p.moveTo(x, y)
            override fun lineTo(x: Double, y: Double) = p.lineTo(x, y)
            override fun cubicTo(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double) = p.curveTo(x1, y1, x2, y2, x, y)
            override fun close() = p.closePath()
        })
    }

    /** Three colors that share every inner edge, with an island inside a hole. */
    private val badge = IntArray(120 * 120) {
        val x = it % 120; val y = it / 120; val r = hypot(x - 59.5, y - 59.5)
        when {
            r > 50 -> 0
            r < 12 -> 0xff2f5fd0.toInt()
            r < 26 -> 0xfff7efe0.toInt()
            x < 60 -> 0xffb3261e.toInt()
            else -> 0xffe8b23a.toInt()
        }
    }
    private fun converted(mode: LayerMode = LayerMode.STACKED) = Converter().convert(
        Raster(Metadata(RasterSize(120, 120), "image/png"), badge), Preset.BALANCED.settings().copy(layerMode = mode)).original

    private fun withStore(snapshot: Snapshot, block: (ProjectStore, ProjectSession) -> Unit) {
        val dir = Files.createTempDirectory("phase-iv-edit")
        try {
            val store = ProjectStore(dir)
            val bytes = byteArrayOf(1, 2, 3)
            val (w, h) = snapshot.metadata.size
            val source = SourceImage("source.png", "a.png", "image/png", w, h, 3L, ProjectStore.sha256(bytes), true)
            block(store, ProjectSession(store.create("Edit", source, bytes, snapshot)))
        } finally {
            Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
        }
    }

    // ---- Move to layer

    @Test fun tracedNeighborsMoveBetweenLayersAndSurviveUndoSaveAndExport() = withStore(converted()) { store, session ->
        val start = session.project.state
        val size = session.project.original.metadata.size
        val (red, gold) = listOf(0xb3261e, 0xe8b23a).map { rgb -> start.layers.single { it.rgb == rgb && !it.isBacking } }
        val moved = DocumentCommands.moveToLayer(start, DocumentCommands.shapesIn(red), gold.id, size).ready()
        assertEquals(EditResult.Applied, session.apply(moved.edit))
        val next = session.project.state
        assertTrue(next.layer(red.id)!!.rings.isEmpty())
        val target = next.layer(gold.id)!!
        assertEquals(gold.rings.size + red.rings.size, target.rings.size)
        // Exact geometry, in place, painted above what was there.
        assertEquals(red.rings.map { it.toSegments() }, target.rings.drop(gold.rings.size).map { it.toSegments() })
        assertEquals(setOf(ShapeRef(gold.id, gold.rings.size)), moved.selection)

        assertTrue(session.undo()); assertEquals(start, session.project.state)
        assertTrue(session.redo()); assertEquals(next, session.project.state)

        store.save(session.project)
        val loaded = store.load(session.id).project
        assertEquals(next.layers.map { l -> Triple(l.id, l.rgb, l.rings.map { it.toSegments() }) },
            loaded.state.layers.map { l -> Triple(l.id, l.rgb, l.rings.map { it.toSegments() }) })
        for (format in VectorFormat.entries) {
            val text = ProjectExport.render(loaded, ExportRequest(format, ExportScope.VISIBLE_COMBINED)).single().text
            if (format == VectorFormat.SVG) assertEquals(next.layers.count { it.visible && it.rings.isNotEmpty() }, Regex("<g ").findAll(text).count())
            if (format == VectorFormat.DXF) assertEquals(next.layers.filter { it.visible }.sumOf { it.rings.size }, Regex("LWPOLYLINE").findAll(text).count())
        }
    }

    @Test fun shapesFromSeveralLayersMoveInOneStepAndHolesStayAttached() {
        val s = state(layer("a", 1, rect(10, 10, 60, 60), rect(20, 20, 40, 40, 0, true), rect(100, 10, 110, 20)),
            layer("b", 2, rect(60, 10, 90, 60)), layer("c", 3, rect(0, 100, 50, 150)))
        val result = DocumentCommands.moveToLayer(s, refs("a" to 0, "b" to 0), "c", size)
        val next = s.after(result)
        valid(next)
        assertEquals(1, next.layer("a")!!.rings.size); assertEquals(0, next.layer("b")!!.rings.size)
        val c = next.layer("c")!!
        assertEquals(listOf(null, null, 1, null), c.rings.map { it.parent })
        assertEquals(listOf(false, false, true, false), c.rings.map { it.hole })
        assertEquals(refs("c" to 1, "c" to 3), result.ready().selection)
        assertEquals(3, c.rgb)
    }

    @Test fun emptyTargetKeepsTheAppearanceOfASingleColor() {
        val s = state(layer("a", 0x112233, rect(10, 10, 60, 60)), layer("b", 0x445566, rect(60, 10, 90, 60)), layer("new", 0xffffff))
        assertEquals(0x112233, s.after(DocumentCommands.moveToLayer(s, refs("a" to 0), "new", size)).layer("new")!!.rgb)
        assertEquals(0xffffff, s.after(DocumentCommands.moveToLayer(s, refs("a" to 0, "b" to 0), "new", size)).layer("new")!!.rgb)
    }

    @Test fun moveIsRefusedForLockedAndBaseLayers() {
        val s = state(layer("base", 0, rect(0, 0, 100, 100), kind = LayerKind.BACKING), layer("a", 1, rect(10, 10, 60, 60)),
            layer("locked", 2, rect(0, 100, 50, 150), locked = true))
        assertIs<GeometryCommandResult.Rejected>(DocumentCommands.moveToLayer(s, refs("a" to 0), "base", size))
        assertIs<GeometryCommandResult.Rejected>(DocumentCommands.moveToLayer(s, refs("a" to 0), "locked", size))
        assertIs<GeometryCommandResult.Rejected>(DocumentCommands.moveToLayer(s, refs("locked" to 0), "a", size))
        assertIs<GeometryCommandResult.Rejected>(DocumentCommands.moveToLayer(s, refs("base" to 0), "a", size))
        assertIs<GeometryCommandResult.Rejected>(DocumentCommands.moveToLayer(s, refs("a" to 0), "a", size))
        assertIs<GeometryCommandResult.Rejected>(DocumentCommands.moveToLayer(s, emptySet(), "a", size))
    }

    // ---- Overlap

    @Test fun overlappingShapesFillAsTheirUnionEverywhere() = withStore(converted(LayerMode.SEPARATED)) { _, session ->
        val rings = listOf(rect(10, 10, 60, 60), rect(20, 20, 50, 50, 0, true), rect(40, 40, 90, 90), rect(41, 41, 89, 89))
        val shape = path(rings)
        assertTrue(shape.contains(45.0, 45.0)); assertTrue(shape.contains(55.0, 55.0)); assertTrue(shape.contains(80.0, 80.0))
        assertFalse(shape.contains(30.0, 30.0))
        assertTrue(GeometryValidator.hasOverlappingShapes(rings, size))
        assertTrue(GeometryValidator.validateRings("a", "a", rings, size).all { it.severity == IssueSeverity.WARNING })

        val layers = listOf(EditableLayer("a", null, LayerKind.COLOR, "a", 5, true, false, rings))
        session.apply(LayerEdit.Replace(EditState(layers)))
        val svg = ProjectExport.render(session.project, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED)).single().text
        assertTrue("nonzero" in svg)
        val dxf = ProjectExport.render(session.project, ExportRequest(VectorFormat.DXF, ExportScope.VISIBLE_COMBINED)).single().text
        assertEquals(4, Regex("LWPOLYLINE").findAll(dxf).count())
    }

    @Test fun touchingShapesAreNotOverlapAndIslandsInHolesAreNotEither() {
        val rings = listOf(rect(10, 10, 60, 60), rect(20, 20, 50, 50, 0, true), rect(60, 10, 90, 60), rect(25, 25, 45, 45))
        assertFalse(GeometryValidator.hasOverlappingShapes(rings, size))
        assertTrue(GeometryValidator.validateRings("a", "a", rings, size).isEmpty())
        assertTrue(GeometryValidator.hasOverlappingShapes(listOf(rings[0], rings[0]), size), "identical shapes")
        // One contour may still not cross itself, its own hole, or another base component.
        assertTrue(GeometryValidator.validateRings("a", "a", listOf(rect(10, 10, 60, 60), rect(20, 20, 80, 50, 0, true)), size).any { it.severity == IssueSeverity.ERROR })
        assertTrue(GeometryValidator.validateRings("a", "a", listOf(rect(10, 10, 60, 60), rect(20, 20, 80, 50)), size, isBacking = true).any { it.severity == IssueSeverity.ERROR })
    }

    @Test fun conversionsKeepTheirEvenOddMarkup() {
        for (preset in Preset.entries) {
            val svg = Svg.render(Converter().convert(Raster(Metadata(RasterSize(120, 120)), badge), preset.settings()).original)
            assertFalse("nonzero" in svg)
        }
    }

    @Test fun anIslandMovedOutOfItsHoleBecomesIndependent() {
        val s = state(layer("a", 1, rect(10, 10, 90, 90), rect(20, 20, 80, 80, 0, true), rect(30, 30, 40, 40, 1)))
        val next = s.after(DocumentCommands.translateShapes(s, refs("a" to 2), 100.0, 0.0, size))
        valid(next)
        assertNull(next.layer("a")!!.rings[2].parent)
        val stays = s.after(DocumentCommands.translateShapes(s, refs("a" to 2), 5.0, 0.0, size))
        assertEquals(1, stays.layer("a")!!.rings[2].parent)
    }

    // ---- Layers

    @Test fun layersAreAddedNamedFilledReorderedAndPersisted() = withStore(converted()) { store, session ->
        val reserved = session.project.original.layers.map { it.id }.toSet()
        val start = session.project.state
        val below = start.layers[1].id
        val added = DocumentCommands.addLayer(start, "Highlights", 0x123456, below, reserved).ready()
        session.apply(added.edit)
        val id = added.layerId!!
        assertEquals(2, session.project.state.layers.indexOfFirst { it.id == id })
        assertTrue(id !in reserved)
        session.apply(LayerEdit.Rename(id, "Shine")); session.apply(LayerEdit.Move(id, 1))
        assertEquals(3, session.project.state.layers.indexOfFirst { it.id == id })

        // An empty layer is saved, and skipped by exports that have something else to write.
        store.save(session.project)
        val reopened = store.load(session.id).project
        assertEquals("Shine", reopened.state.layer(id)!!.name)
        assertNull(reopened.state.layer(id)!!.sourceId)
        val svg = ProjectExport.render(reopened, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED)).single().text
        assertFalse("Shine" in svg)
        assertTrue(ProjectExport.render(reopened, ExportRequest(VectorFormat.SVG, ExportScope.EACH_VISIBLE_LAYER)).none { "shine" in it.name })
        assertFailsWith<ExportException> { ProjectExport.render(reopened, ExportRequest(VectorFormat.SVG, ExportScope.SELECTED_LAYER, selectedLayerId = id)) }

        val state = session.project.state
        val source = state.layers.last { !it.isBacking && it.rings.isNotEmpty() }
        session.apply(DocumentCommands.moveToLayer(state, DocumentCommands.shapesIn(source), id, session.project.original.metadata.size).ready().edit)
        assertTrue("Shine" in ProjectExport.render(session.project, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED)).single().text)
        assertEquals(EditResult.Applied, session.apply(DocumentCommands.deleteLayers(session.project.state, setOf(source.id)).ready().edit))
        repeat(5) { session.undo() }
        assertEquals(start, session.project.state)
        assertEquals("New layer 2", DocumentCommands.uniqueName(state(layer("x", 1).copy(name = "new layer")), "New layer"))
        assertIs<LayerResult.Rejected>(DocumentCommands.addLayer(state, "n".repeat(200), 0))
        val full = EditState(List(ProjectCodec.MAX_LAYERS) { layer("l$it", 1) })
        assertIs<LayerResult.Rejected>(DocumentCommands.addLayer(full, "one more", 0))
    }

    @Test fun mergeKeepsEveryShapeHoleAndPaintOrder() {
        val a = layer("a", 1, rect(10, 10, 60, 60), rect(20, 20, 50, 50, 0, true))
        val c = layer("c", 3, rect(60, 10, 90, 60), rect(100, 100, 150, 150), rect(110, 110, 120, 120, 1, true))
        val s = state(a, layer("b", 2, rect(0, 100, 50, 150)), c)
        val merged = DocumentCommands.mergeLayers(s, setOf("a", "c"), "Both").ready()
        val next = s.apply(merged.edit)
        assertEquals(listOf("b", "c"), next.layers.map { it.id })
        val rings = next.layer("c")!!.rings
        assertEquals((a.rings + c.rings).map { it.toSegments() }, rings.map { it.toSegments() })
        assertEquals(listOf(null, 0, null, null, 3), rings.map { it.parent })
        assertEquals(3, next.layer("c")!!.rgb); assertEquals("Both", next.layer("c")!!.name)
        assertEquals(1, s.apply(DocumentCommands.mergeLayers(s, setOf("a", "c"), rgb = 1).ready().edit).layer("c")!!.rgb)
        valid(next)
        val history = EditHistory(s); history.apply(merged.edit); assertTrue(history.undo()); assertEquals(s, history.current)
        assertIs<LayerResult.Rejected>(DocumentCommands.mergeLayers(s, setOf("a")))
        assertIs<LayerResult.Rejected>(DocumentCommands.mergeLayers(state(a.copy(locked = true), c), setOf("a", "c")))
        assertIs<LayerResult.Rejected>(DocumentCommands.mergeLayers(state(a.copy(kind = LayerKind.BACKING), c), setOf("a", "c")))
    }

    @Test fun mergingAllColorsOfAConversionStaysValidAndExports() = withStore(converted()) { store, session ->
        val state = session.project.state
        val merged = DocumentCommands.mergeLayers(state, state.layers.filter { !it.isBacking }.map { it.id }.toSet()).ready()
        session.apply(merged.edit)
        assertTrue(GeometryValidator.validateState(session.project.state, session.project.original.metadata.size).isValid)
        store.save(session.project)
        val project = store.load(session.id).project
        assertEquals(state.layers.filter { !it.isBacking }.sumOf { it.rings.size }, project.state.layers.last().rings.size)
        for (format in VectorFormat.entries) ProjectExport.render(project, ExportRequest(format, ExportScope.VISIBLE_COMBINED))
    }

    // ---- Selection and batch edits

    @Test fun regionSelectionDistinguishesEnclosedFromIntersecting() {
        val s = state(layer("back", 0, rect(0, 0, 200, 200), kind = LayerKind.BACKING), layer("big", 1, rect(0, 80, 200, 120)),
            layer("dots", 2, rect(90, 70, 96, 76), rect(100, 130, 106, 136), rect(150, 10, 160, 20)),
            layer("hidden", 3, rect(92, 90, 94, 92), visible = false), layer("locked", 4, rect(92, 95, 94, 97), locked = true),
            layer("ring", 5, rect(60, 40, 190, 180), rect(70, 50, 180, 170, 0, true)))
        val box = listOf(Vec(80.0, 60.0), Vec(120.0, 60.0), Vec(120.0, 140.0), Vec(80.0, 140.0))
        assertEquals(refs("dots" to 0, "dots" to 1), DocumentCommands.shapesInRegion(s, box, RegionMode.ENCLOSED))
        // The bar crosses; the ring only surrounds the region with its hole.
        assertEquals(refs("big" to 0, "dots" to 0, "dots" to 1), DocumentCommands.shapesInRegion(s, box, RegionMode.INTERSECTING))
        assertEquals(refs("dots" to 0, "dots" to 1), DocumentCommands.shapesInRegion(s, box, RegionMode.INTERSECTING, setOf("dots")))
        val inside = listOf(Vec(20.0, 90.0), Vec(30.0, 90.0), Vec(30.0, 100.0), Vec(20.0, 100.0))
        assertEquals(emptySet(), DocumentCommands.shapesInRegion(s, inside, RegionMode.ENCLOSED))
        assertEquals(refs("big" to 0), DocumentCommands.shapesInRegion(s, inside, RegionMode.INTERSECTING))
        // A U-shaped lasso goes around the first dot.
        val lasso = listOf(80, 60, 88, 60, 88, 125, 98, 125, 98, 60, 115, 60, 115, 140, 80, 140).chunked(2) { (x, y) -> Vec(x + 0.0, y + 0.0) }
        assertEquals(refs("dots" to 1), DocumentCommands.shapesInRegion(s, lasso, RegionMode.ENCLOSED))
    }

    @Test fun batchDeleteMoveAndScaleSpanLayersInOneUndoStep() {
        val s = state(layer("a", 1, rect(10, 10, 60, 60), rect(20, 20, 50, 50, 0, true), rect(100, 10, 120, 30)), layer("b", 2, rect(60, 10, 90, 60)))
        val history = EditHistory(s)
        val gone = DocumentCommands.deleteShapes(s, refs("a" to 0, "b" to 0, "b" to 9, "zzz" to 0), size).ready()
        assertEquals(emptySet(), gone.selection)
        history.apply(gone.edit)
        assertEquals(listOf(1, 0), history.current.layers.map { it.rings.size })
        assertTrue(history.undo()); assertEquals(s, history.current)
        val moved = s.after(DocumentCommands.translateShapes(s, refs("a" to 0, "b" to 0), 5.0, 7.0, size))
        assertEquals(Bounds(15.0, 17.0, 95.0, 67.0), DocumentCommands.boundsOf(moved, refs("a" to 0, "b" to 0)))
        val scaled = s.after(DocumentCommands.scaleShapes(s, refs("a" to 0, "b" to 0), .5, .5, size))
        assertEquals(40.0, DocumentCommands.boundsOf(scaled, refs("a" to 0, "b" to 0))!!.width, 1e-6)
        val locked = state(s.layers[0].copy(locked = true), s.layers[1])
        assertIs<GeometryCommandResult.Rejected>(DocumentCommands.deleteShapes(locked, refs("a" to 0, "b" to 0), size))
        assertIs<GeometryCommandResult.Rejected>(DocumentCommands.deleteShapes(s, emptySet(), size))
    }

    @Test fun hitTestFindsTheTopmostVisibleShape() {
        val s = state(layer("base", 0, rect(0, 0, 200, 200), kind = LayerKind.BACKING), layer("a", 1, rect(10, 10, 60, 60)),
            layer("b", 2, rect(40, 40, 90, 90)), layer("h", 3, rect(0, 0, 100, 100), visible = false))
        assertEquals(ShapeRef("b", 0), DocumentCommands.hitTest(s, Vec(50.0, 50.0), 2.0))
        assertEquals(ShapeRef("a", 0), DocumentCommands.hitTest(s, Vec(50.0, 50.0), 2.0, prefer = "a"))
        assertEquals(ShapeRef("a", 0), DocumentCommands.hitTest(s, Vec(9.0, 20.0), 2.0))
        assertNull(DocumentCommands.hitTest(s, Vec(150.0, 150.0), 2.0))
        assertEquals("base", DocumentCommands.hitTest(s, Vec(150.0, 150.0), 2.0, includeBacking = true)?.layerId)
    }

    // ---- Path tools

    private fun circle(cx: Double, cy: Double, r: Double, steps: Int, wobble: Double = 0.0, parent: Int? = null, hole: Boolean = false): Ring {
        val points = List(steps) { val a = 2 * PI * it / steps; val q = r + if (it % 2 == 0) wobble else -wobble; Vec(cx + q * cos(a), cy + q * sin(a)).rounded() }
        return ringFromSegments(points.indices.map { Segment(points[it], points[(it + 1) % steps]) }, parent, hole, size).withOrientation(hole)
    }
    private fun deviation(a: Ring, b: Ring) = a.samplePoints(.05).maxOf { p -> b.toSegments().minOf { it.closestPoint(p, 48).second } }
    private fun EditState.tool(tool: PathTool, joined: Boolean = true, pick: Set<ShapeRef> = layers.filter { !it.locked }.flatMap { DocumentCommands.shapesIn(it) }.toSet()) =
        PathTools.run(this, pick, tool, size, joined)

    @Test fun simplifyReducesNodesWithinToleranceAndKeepsHoles() {
        val s = state(layer("a", 1, circle(100.0, 100.0, 80.0, 120), circle(100.0, 100.0, 40.0, 80, parent = 0, hole = true)))
        var last = Int.MAX_VALUE
        for (tolerance in listOf(.1, .5, 1.0, 3.0)) {
            val result = s.tool(PathTool.Simplify(tolerance))
            valid(result.state)
            assertEquals(200, result.nodesBefore)
            assertTrue(result.nodesAfter in 6..minOf(last, 40), "$tolerance: ${result.nodesAfter}")
            last = result.nodesAfter
            val rings = result.state.layers[0].rings
            assertEquals(listOf(null, 0), rings.map { it.parent }); assertTrue(rings[1].hole)
            rings.forEachIndexed { i, ring -> assertTrue(deviation(ring, s.layers[0].rings[i]) <= tolerance + .1) }
        }
    }

    @Test fun simplifyKeepsCornersExactlyAndStraightSidesStraight() {
        // A star-like outline with redundant nodes along each side.
        val corners = listOf(Vec(100.0, 10.0), Vec(125.0, 75.0), Vec(190.0, 80.0), Vec(140.0, 125.0), Vec(160.0, 190.0), Vec(100.0, 150.0), Vec(40.0, 190.0), Vec(60.0, 125.0), Vec(10.0, 80.0), Vec(75.0, 75.0))
        val points = corners.indices.flatMap { i -> val a = corners[i]; val b = corners[(i + 1) % corners.size]; (0 until 8).map { (a + (b - a) * (it / 8.0)).rounded() } }
        val ring = ringFromSegments(points.indices.map { Segment(points[it], points[(it + 1) % points.size]) }, null, false, size)
        val result = state(layer("a", 1, ring)).tool(PathTool.Simplify(1.0))
        assertEquals(10, result.nodesAfter)
        val out = result.state.layers[0].rings[0].toSegments()
        assertEquals(corners.toSet(), out.map { it.a }.toSet()); assertTrue(out.none { it.isCubic })
    }

    @Test fun everyToolKeepsSharedEdgesJoined() {
        val snapshot = converted()
        val s = EditState(EditState.initial(snapshot).layers.map { it.copy(locked = false) })
        fun shared(state: EditState): Int {
            val all = state.layers.flatMap { l -> l.rings.flatMap { it.toSegments() } }.toSet()
            return all.count { it.reversed() in all }
        }
        val size = snapshot.metadata.size
        val picks = listOf(s.layers.flatMap { DocumentCommands.shapesIn(it) }.toSet(), DocumentCommands.shapesIn(s.layers.last()))
        for (tool in listOf(PathTool.Simplify(1.0), PathTool.Smooth(1.0), PathTool.Round(4.0))) for (pick in picks) {
            val result = PathTools.run(s, pick, tool, size)
            assertTrue(GeometryValidator.validateState(result.state, size).isValid)
            // Every inner edge still has an exact counterpart on the neighbor.
            val color = result.state.layers.filter { !it.isBacking }
            val covered = color.map { path(it.rings) }
            var bare = 0
            for (y in 15..105) for (x in 15..105) if (hypot(x - 59.5, y - 59.5) < 44 && covered.none { it.contains(x + .37, y + .41) }) bare++
            assertEquals(0, bare, "$tool")
            assertTrue(shared(result.state) > 0)
        }
    }

    @Test fun lockedNeighborsFreezeTheSharedEdgeAndIndependentEditsDoNot() {
        val left = poly(10, 10, 50, 10, 52, 30, 48, 50, 52, 70, 50, 90, 10, 90)
        val right = poly(90, 10, 90, 90, 50, 90, 52, 70, 48, 50, 52, 30, 50, 10)
        val s = state(layer("l", 1, left), layer("r", 2, right, locked = true))
        val pick = refs("l" to 0)
        assertEquals(0, PathTools.run(s, pick, PathTool.Simplify(4.0), size).changedContours)
        assertTrue(PathTools.run(s, pick, PathTool.Simplify(4.0), size, joined = false).nodesAfter < 7)
        val open = state(s.layers[0], s.layers[1].copy(locked = false))
        val both = PathTools.run(open, pick, PathTool.Simplify(4.0), size).state
        val seam = both.layers[0].rings[0].toSegments().toSet()
        assertTrue(both.layers[1].rings[0].toSegments().count { it.reversed() in seam } >= 1)
        assertTrue(both.layers[1].rings[0].anchorCount < 7)
        val rejected = PathTools.apply(s, refs("r" to 0), PathTool.Simplify(1.0), size)
        assertTrue("locked" in assertIs<GeometryCommandResult.Rejected>(rejected).reason)
    }

    @Test fun smoothingRemovesBumpsWithoutChangingNodesOrShape() {
        val rough = state(layer("a", 1, circle(100.0, 100.0, 60.0, 90, wobble = .5)))
        val result = rough.tool(PathTool.Smooth(1.0))
        assertEquals(result.nodesBefore, result.nodesAfter); valid(result.state)
        fun wobble(state: EditState) = state.layers[0].rings[0].samplePoints(.05).map { hypot(it.x - 100, it.y - 100) }.let { r -> r.maxOf { abs(it - r.average()) } to r.average() }
        val (before, r0) = wobble(rough); val (after, r1) = wobble(result.state)
        assertTrue(after < before * .4, "$before > $after"); assertEquals(r0, r1, .3)
        val mild = rough.tool(PathTool.Smooth(.3))
        assertTrue(wobble(mild.state).first in after..before)

        val square = state(layer("a", 1, rect(20, 20, 120, 120)))
        assertEquals(0, square.tool(PathTool.Smooth(1.0)).changedContours, "corners are kept")
        val clean = Converter().convert(Raster(Metadata(RasterSize(128, 128)), IntArray(128 * 128) { if (hypot(it % 128 - 63.5, it / 128 - 63.5) < 45) -0x1000000 else 0 }), Preset.BALANCED.settings()).original
        val disk = EditState.initial(clean)
        val smoothed = PathTools.run(disk, DocumentCommands.shapesIn(disk.layers[0]), PathTool.Smooth(1.0), RasterSize(128, 128)).state
        assertTrue(deviation(smoothed.layers[0].rings[0], disk.layers[0].rings[0]) < .1, "a clean circle stays as it is")
    }

    @Test fun roundingIsExactWhereItFitsAndRestrainedWhereItDoesNot() {
        val s = state(layer("a", 1, rect(20, 20, 120, 120), rect(50, 50, 90, 90, 0, true)))
        val all = s.tool(PathTool.Round(10.0))
        valid(all.state)
        val (outer, hole) = all.state.layers[0].rings
        assertEquals(10000 - (4 - PI) * 100, outer.ringArea(.01), 1.5)
        assertEquals(1600 - (4 - PI) * 100, hole.ringArea(.01), 1.5)
        assertEquals(8, outer.anchorCount); assertTrue(hole.hole && hole.parent == 0)

        val one = s.tool(PathTool.Round(10.0, setOf(NodeRef("a", AnchorRef(0, 1)))))
        assertEquals(5, one.state.layers[0].rings[0].anchorCount); assertEquals(4, one.state.layers[0].rings[1].anchorCount)

        // A bar four pixels thick cannot take a 50 px radius.
        val bar = state(layer("a", 1, rect(20, 20, 120, 24))).tool(PathTool.Round(50.0))
        valid(bar.state)
        assertTrue(deviation(bar.state.layers[0].rings[0], rect(20, 20, 120, 24)) < 1.0)
        val wall = state(layer("a", 1, rect(20, 20, 120, 120), rect(22, 22, 118, 118, 0, true))).tool(PathTool.Round(40.0))
        valid(wall.state)
        val again = all.state.tool(PathTool.Round(10.0))
        assertEquals(0, again.changedContours, "a rounded corner is not a corner")
    }

    @Test fun pathToolsAreOneUndoableEditThatPersists() = withStore(converted()) { store, session ->
        val start = session.project.state
        val pick = start.layers.filter { !it.locked }.flatMap { DocumentCommands.shapesIn(it) }.toSet()
        for (tool in listOf(PathTool.Smooth(.6), PathTool.Simplify(1.0), PathTool.Round(3.0))) {
            // All corners of this badge are three-color junctions, which only round independently.
            val result = PathTools.apply(session.project.state, pick, tool, session.project.original.metadata.size, joined = tool !is PathTool.Round).ready()
            assertEquals(EditResult.Applied, session.apply(result.edit))
        }
        val edited = session.project.state
        store.save(session.project)
        val loaded = store.load(session.id).project
        assertEquals(edited.layers.map { l -> l.rings.map { it.toSegments() } }, loaded.state.layers.map { l -> l.rings.map { it.toSegments() } })
        for (format in VectorFormat.entries) ProjectExport.render(loaded, ExportRequest(format, ExportScope.VISIBLE_COMBINED))
        repeat(3) { assertTrue(session.undo()) }; assertEquals(start, session.project.state)
        repeat(3) { assertTrue(session.redo()) }; assertEquals(edited, session.project.state)
    }

    @Test fun referencePolygonsCanBeSimplifiedAndUntouchedOnesKeepTheirForm() {
        val snapshot = Converter().convert(Raster(Metadata(RasterSize(120, 120)), badge), Preset.REFERENCE.settings()).original
        val s = EditState.initial(snapshot)
        val pick = DocumentCommands.shapesIn(s.layers.first())
        val result = PathTools.run(s, pick, PathTool.Simplify(1.0), snapshot.metadata.size, joined = false)
        assertTrue(result.nodesAfter * 3 < result.nodesBefore, "${result.nodesBefore} > ${result.nodesAfter}")
        assertTrue(GeometryValidator.validateState(result.state, snapshot.metadata.size, LayerMode.SEPARATED).isValid)
        s.layers.drop(1).forEachIndexed { i, l -> assertSame(l, result.state.layers[i + 1]) }
    }

    // ---- Region conversion

    @Test fun regionConvertsLikeACropAndStaysInPlace() {
        val image = Raster(Metadata(RasterSize(200, 160)), IntArray(200 * 160) {
            val x = it % 200; val y = it / 200
            when {
                hypot(x - 60.0, y - 70.0) < 30 -> 0xffb3261e.toInt()
                x in 100..101 && y in 60..61 -> 0xff2f5fd0.toInt()
                x > 140 -> 0xff202020.toInt()
                else -> 0xffe8e0d0.toInt()
            }
        })
        val region = PixelRect(20, 30, 100, 90)
        for (preset in Preset.entries) for (mode in LayerMode.entries) {
            val settings = preset.settings().copy(region = region, layerMode = mode)
            val whole = Converter().convert(image, settings).original
            val crop = Converter().convert(image.cropped(region), settings.copy(region = null)).original
            assertEquals(RasterSize(200, 160), whole.metadata.size)
            assertEquals(crop.layers.map { it.rgb to it.mask.pixels }, whole.layers.map { it.rgb to it.mask.pixels })
            whole.layers.zip(crop.layers) { a, b -> a.rings.zip(b.rings) { p, q ->
                p.flatten(.1).zip(q.flatten(.1)) { u, v -> assertEquals(0.0, (u - v - Vec(20.0, 30.0)).length(), .01) }
            } }
            assertTrue(whole.layers.all { l -> (0 until 200 * 160).none { l.mask[it] && (it % 200 !in 20 until 120 || it / 200 !in 30 until 120) } })
            assertEquals(0xe8e0d0, whole.backgroundRgb)
            val found = detectBackground(image, settings)
            assertEquals(0xe8e0d0, found.rgb); assertTrue(found.mask[30 * 200 + 20]); assertFalse(found.mask[0])
        }
        // The minimum feature size applies inside the region too: the blue speck has four pixels.
        fun blue(minimum: Int) = Converter().convert(image, Preset.BALANCED.settings().copy(region = region, minPixels = minimum)).original.layers.any { it.rgb == 0x2f5fd0 }
        assertTrue(blue(4)); assertFalse(blue(5))
        assertFailsWith<IllegalArgumentException> { Converter().convert(image, Settings(region = PixelRect(150, 0, 60, 60))) }
        assertNull(PixelRect.between(5.0, 5.0, 6.0, 90.0, RasterSize(200, 160)))
        assertEquals(PixelRect(0, 10, 50, 150), PixelRect.between(50.0, 300.0, -4.0, 10.0, RasterSize(200, 160)))
    }

    @Test fun regionAndCornerRadiusSurviveSavingAndReconversion() {
        val options = ConversionOptions(region = PixelRect(10, 10, 100, 100), cornerRadius = 3.0)
        assertEquals(options, ConversionOptions.from(options.toSettings(), ""))
        assertNull(ConversionOptions().toSettings().cornerRadius)
        val snapshot = Converter().convert(Raster(Metadata(RasterSize(120, 120), "image/png"), badge), options.toSettings()).original
        withStore(snapshot) { store, session ->
            assertEquals(options.toSettings(), store.load(session.id).project.original.settings)
        }
        withStore(converted()) { store, session ->
            assertNull(store.load(session.id).project.original.settings.region)
        }
    }

    @Test fun cornerRadiusRoundsDuringConversion() {
        val square = Raster(Metadata(RasterSize(80, 80)), IntArray(6400) { if (it % 80 in 10..69 && it / 80 in 10..69) -0x1000000 else 0 })
        fun rings(settings: Settings) = Converter().convert(square, settings).original.layers.single().rings.single()
        val sharp = rings(Preset.BALANCED.settings()); val soft = rings(Preset.BALANCED.settings().copy(cornerRadius = 8.0))
        assertEquals(3600.0, sharp.ringArea(.01), 1.0); assertEquals(3600 - (4 - PI) * 64, soft.ringArea(.01), 2.0)
        val reference = Preset.REFERENCE.settings()
        assertEquals(rings(reference).nodes, rings(reference.copy(cornerRadius = 8.0)).nodes)
    }
}
