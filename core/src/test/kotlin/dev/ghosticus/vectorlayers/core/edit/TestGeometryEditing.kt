package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.*
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.*
import dev.ghosticus.vectorlayers.core.workflow.ProjectSession
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.*

class TestGeometryEditing {
    private val size = RasterSize(100, 100)

    private fun rectRing(x0: Double, y0: Double, x1: Double, y1: Double, parent: Int? = null, hole: Boolean = false): Ring {
        val segs = listOf(
            Segment(Vec(x0, y0), Vec(x1, y0)),
            Segment(Vec(x1, y0), Vec(x1, y1)),
            Segment(Vec(x1, y1), Vec(x0, y1)),
            Segment(Vec(x0, y1), Vec(x0, y0))
        )
        return ringFromSegments(segs, parent, hole, size).withOrientation(hole)
    }

    private fun refRectRing(x0: Int, y0: Int, x1: Int, y1: Int, parent: Int? = null, hole: Boolean = false): Ring =
        ringFromPoints(listOf(Point(x0, y0), Point(x1, y0), Point(x1, y1), Point(x0, y1)), parent, hole)

    private fun circleRing(cx: Double, cy: Double, r: Double, steps: Int = 8, parent: Int? = null, hole: Boolean = false): Ring {
        val k = 4.0 / 3.0 * kotlin.math.tan(kotlin.math.PI / (2.0 * steps))
        val segs = List(steps) { i ->
            val a0 = 2.0 * kotlin.math.PI * i / steps
            val a1 = 2.0 * kotlin.math.PI * (i + 1) / steps
            val p0 = Vec(cx + r * cos(a0), cy + r * sin(a0))
            val p1 = Vec(cx + r * cos(a1), cy + r * sin(a1))
            val c1 = Vec(p0.x - k * r * sin(a0), p0.y + k * r * cos(a0))
            val c2 = Vec(p1.x + k * r * sin(a1), p1.y - k * r * cos(a1))
            Segment(p0.rounded(), p1.rounded(), c1.rounded(), c2.rounded())
        }
        return ringFromSegments(segs, parent, hole, size).withOrientation(hole)
    }

    private fun stateOf(vararg layers: EditableLayer) = EditState(layers.toList())

    private fun colorLayer(id: String, name: String, rgb: Int, rings: List<Ring>, locked: Boolean = false) =
        EditableLayer(id, id, LayerKind.COLOR, name, rgb, true, locked, rings)

    private fun backingLayer(rings: List<Ring>, locked: Boolean = true) =
        EditableLayer(BACKING_ID, BACKING_ID, LayerKind.BACKING, "Base silhouette", 0x222222, true, locked, rings)

    @Test fun bezierSubdivisionPreservesCurve() {
        val seg = Segment(Vec(10.0, 50.0), Vec(90.0, 50.0), Vec(20.0, 10.0), Vec(80.0, 90.0))
        val (left, right) = seg.splitAt(0.37)
        assertEquals(seg.a, left.a)
        assertEquals(seg.b, right.b)
        assertEquals(left.b, right.a)
        for (i in 0..20) {
            val u = i / 20.0
            val pL = left.at(u)
            val expectedL = seg.at(u * 0.37)
            assertTrue((pL - expectedL).length() < 0.01, "Left mismatch at u=$u: $pL vs $expectedL")
            val pR = right.at(u)
            val expectedR = seg.at(0.37 + u * 0.63)
            assertTrue((pR - expectedR).length() < 0.01, "Right mismatch at u=$u: $pR vs $expectedR")
        }
    }

    @Test fun shapeTranslateAndResizePreserveHolesAndHierarchy() {
        val outer = rectRing(10.0, 10.0, 50.0, 50.0)
        val hole = rectRing(20.0, 20.0, 40.0, 40.0, parent = 0, hole = true)
        val layer = colorLayer("c1", "Red", 0xcc0000, listOf(outer, hole))
        val state = stateOf(layer)

        val moved = GeometryCommands.translateShapes(state, "c1", setOf(0), 15.0, 10.0, size, LayerMode.SEPARATED)
        assertTrue(moved is GeometryCommandResult.Ready)
        val movedRings = (moved.edit as LayerEdit.ReplaceRings).rings
        assertEquals(2, movedRings.size)
        assertFalse(movedRings[0].hole)
        assertTrue(movedRings[1].hole)
        assertEquals(0, movedRings[1].parent)
        val bOuter = movedRings[0].ringBounds()
        val bHole = movedRings[1].ringBounds()
        assertEquals(25.0, bOuter.minX, 0.01)
        assertEquals(35.0, bHole.minX, 0.01)

        val resized = GeometryCommands.resizeShapes(
            EditState(listOf(layer.copy(rings = movedRings))),
            "c1", setOf(0), 0.5, 0.5, size, LayerMode.SEPARATED
        )
        assertTrue(resized is GeometryCommandResult.Ready)
        val resizedRings = (resized.edit as LayerEdit.ReplaceRings).rings
        assertEquals(20.0, resizedRings[0].ringBounds().width, 0.05)
        assertEquals(10.0, resizedRings[1].ringBounds().width, 0.05)
        assertTrue(GeometryValidator.validateLayer(layer.copy(rings = resizedRings), size).isValid)
    }

    @Test fun moveShapeBetweenLayersAndDeleteShape() {
        val s1 = rectRing(10.0, 10.0, 30.0, 30.0)
        val h1 = rectRing(15.0, 15.0, 25.0, 25.0, parent = 0, hole = true)
        val s2 = rectRing(50.0, 50.0, 80.0, 80.0)
        val l1 = colorLayer("c1", "Red", 0xff0000, listOf(s1, h1, s2))
        val l2 = colorLayer("c2", "Blue", 0x0000ff, listOf(rectRing(60.0, 10.0, 80.0, 30.0)))
        val state = stateOf(l1, l2)

        val moved = GeometryCommands.moveShapesToLayer(state, "c1", "c2", setOf(0), size, LayerMode.SEPARATED)
        assertTrue(moved is GeometryCommandResult.Ready)
        val next = (moved.edit as LayerEdit.Replace).state
        assertEquals(1, next.layer("c1")!!.rings.size)
        assertEquals(3, next.layer("c2")!!.rings.size)
        assertTrue(next.layer("c2")!!.rings[2].hole)
        assertEquals(1, next.layer("c2")!!.rings[2].parent)

        val deleted = GeometryCommands.deleteShapes(next, "c2", setOf(1), size, LayerMode.SEPARATED)
        assertTrue(deleted is GeometryCommandResult.Ready)
        assertEquals(1, (deleted.edit as LayerEdit.ReplaceRings).rings.size)
    }

    @Test fun nodeEditingInsertMoveDeleteHandlesAndModeConversion() {
        val ring = rectRing(20.0, 20.0, 60.0, 60.0)
        val layer = colorLayer("c1", "Square", 0x11aa44, listOf(ring))
        val state = stateOf(layer)

        // Insert anchor
        val inserted = GeometryCommands.insertAnchor(state, "c1", 0, 0, 0.5, size, LayerMode.SEPARATED)
        assertTrue(inserted is GeometryCommandResult.Ready)
        val r5 = (inserted.edit as LayerEdit.ReplaceRings).rings
        assertEquals(5, r5[0].anchorCount)

        // Convert segment to curve & move handle in SMOOTH mode
        val curved = GeometryCommands.convertSegment(stateOf(layer.copy(rings = r5)), "c1", 0, 0, true, size, LayerMode.SEPARATED)
        assertTrue(curved is GeometryCommandResult.Ready)
        val rc = (curved.edit as LayerEdit.ReplaceRings).rings
        assertTrue(rc[0].segments[0].isCubic)

        val smooth = GeometryCommands.convertAnchorMode(stateOf(layer.copy(rings = rc)), "c1", AnchorRef(0, 1), AnchorMode.SMOOTH, size, LayerMode.SEPARATED)
        assertTrue(smooth is GeometryCommandResult.Ready)
        val rs = (smooth.edit as LayerEdit.ReplaceRings).rings
        assertEquals(AnchorMode.SMOOTH, detectAnchorMode(rs[0], 1))

        val handleMoved = GeometryCommands.moveHandle(
            stateOf(layer.copy(rings = rs)), "c1", HandleHit(AnchorRef(0, 1), outgoing = true),
            Vec(50.0, 10.0), AnchorMode.SMOOTH, size, LayerMode.SEPARATED
        )
        assertTrue(handleMoved is GeometryCommandResult.Ready)
        val rh = (handleMoved.edit as LayerEdit.ReplaceRings).rings
        assertEquals(AnchorMode.SMOOTH, detectAnchorMode(rh[0], 1))

        // Delete anchor (5 -> 4)
        val deleted = GeometryCommands.deleteAnchor(stateOf(layer.copy(rings = rh)), "c1", AnchorRef(0, 1), size, LayerMode.SEPARATED)
        assertTrue(deleted is GeometryCommandResult.Ready)
        assertEquals(4, (deleted.edit as LayerEdit.ReplaceRings).rings[0].anchorCount)

        // Deleting below 3 anchors must be rejected
        val r3 = ringFromSegments(
            listOf(Segment(Vec(10.0, 10.0), Vec(40.0, 10.0)), Segment(Vec(40.0, 10.0), Vec(25.0, 40.0)), Segment(Vec(25.0, 40.0), Vec(10.0, 10.0))),
            null, false, size
        )
        val badDel = GeometryCommands.deleteAnchor(stateOf(colorLayer("c1", "Tri", 0, listOf(r3))), "c1", AnchorRef(0, 0), size)
        assertTrue(badDel is GeometryCommandResult.Rejected)
    }

    @Test fun referencePolygonalGeometrySupportsEditing() {
        val ref = refRectRing(10, 10, 40, 40)
        assertTrue(ref.segments.isEmpty())
        val layer = colorLayer("c1", "Ref", 0x333333, listOf(ref))
        val moved = GeometryCommands.translateShapes(stateOf(layer), "c1", setOf(0), 5.0, 5.0, size, LayerMode.SEPARATED)
        assertTrue(moved is GeometryCommandResult.Ready)
        val mr = (moved.edit as LayerEdit.ReplaceRings).rings[0]
        assertTrue(mr.segments.isEmpty())
        assertEquals(Point(15, 15), mr.nodes[0])

        val curved = GeometryCommands.convertSegment(stateOf(layer), "c1", 0, 0, true, size, LayerMode.SEPARATED)
        assertTrue(curved is GeometryCommandResult.Ready)
        val cr = (curved.edit as LayerEdit.ReplaceRings).rings[0]
        assertTrue(cr.segments.isNotEmpty())
        assertTrue(cr.segments[0].isCubic)
    }

    @Test fun booleanUnionAndSubtractPreserveUnaffectedCurves() {
        val a = rectRing(10.0, 10.0, 40.0, 40.0)
        val b = rectRing(25.0, 20.0, 55.0, 50.0)
        val untouched = circleRing(80.0, 80.0, 10.0, steps = 8)
        val rings = listOf(a, b, untouched)

        val unioned = BooleanOps.unionShapes(rings, setOf(0, 1), size)
        assertEquals(2, unioned.size) // untouched circle + 1 merged polygon
        assertTrue(unioned[0].segments.all { it.isCubic }, "Unaffected circle must preserve its cubic segments")
        val unionArea = unioned[1].ringArea()
        // 30*30 + 30*30 - 15*20 = 900 + 900 - 300 = 1500
        assertEquals(1500.0, unionArea, 2.0)

        val subtracted = BooleanOps.subtractShapes(rings, 0, setOf(1), size)
        assertEquals(2, subtracted.size)
        assertTrue(subtracted[0].segments.all { it.isCubic }, "Unaffected circle must preserve its cubic segments")
        // 900 - 300 = 600
        assertEquals(600.0, subtracted[1].ringArea(), 2.0)
    }

    @Test fun fillHoleAndSmallFragmentCleanup() {
        val outer = rectRing(10.0, 10.0, 60.0, 60.0)
        val hole = rectRing(25.0, 25.0, 45.0, 45.0, parent = 0, hole = true)
        val speck = rectRing(80.0, 80.0, 83.0, 83.0) // area 9 px^2
        val layer = colorLayer("c1", "Art", 0xaa3311, listOf(outer, hole, speck))
        val state = stateOf(layer)

        val filled = GeometryCommands.fillHole(state, "c1", 1, size, LayerMode.SEPARATED)
        assertTrue(filled is GeometryCommandResult.Ready)
        assertEquals(2, (filled.edit as LayerEdit.ReplaceRings).rings.size)

        val frags = BooleanOps.findSmallFragments(layer.rings, 15.0)
        assertEquals(1, frags.size)
        assertEquals(2, frags[0].rootIndex)

        val cleaned = GeometryCommands.removeSmallFragments(state, "c1", 15.0, size, LayerMode.SEPARATED)
        assertTrue(cleaned is GeometryCommandResult.Ready)
        assertEquals(2, (cleaned.edit as LayerEdit.ReplaceRings).rings.size)
    }

    @Test fun backingProtectionDefaultLockAndRegeneration() {
        val backing = backingLayer(listOf(rectRing(10.0, 10.0, 50.0, 50.0)), locked = true)
        val art = colorLayer("c1", "Red", 0xff0000, listOf(
            rectRing(10.0, 10.0, 70.0, 50.0), // extends past backing
            rectRing(20.0, 20.0, 30.0, 30.0, parent = 0, hole = true), // hole must NOT appear in backing
            rectRing(80.0, 20.0, 90.0, 30.0) // disconnected component MUST be preserved
        ))
        val state = stateOf(backing, art)

        // Locked backing refuses edit
        assertTrue(GeometryCommands.regenerateBacking(state, size) is GeometryCommandResult.Rejected)

        // Warning emitted when overlay extends beyond backing
        val warnings = GeometryValidator.checkOverlaysWithinBacking(state, size)
        assertTrue(warnings.any { it.code == IssueCode.OVERLAY_EXCEEDS_BACKING })

        // Unlocked backing regenerates exterior-only solid components with zero holes
        val unlockedState = state.apply(LayerEdit.SetLocked(BACKING_ID, false))
        val regen = GeometryCommands.regenerateBacking(unlockedState, size)
        assertTrue(regen is GeometryCommandResult.Ready)
        val newBase = (regen.edit as LayerEdit.ReplaceRings).rings
        assertEquals(2, newBase.size)
        assertTrue(newBase.none { it.hole })
    }

    @Test fun newProjectLocksBackingByDefault() {
        val pixels = IntArray(40 * 40) { i ->
            val x = i % 40; val y = i / 40
            if (x in 10..29 && y in 10..29) 0xffff0000.toInt() else 0
        }
        val conv = Converter().convert(
            Raster(Metadata(RasterSize(40, 40), "image/png"), pixels),
            Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED)
        ).original
        val initial = EditState.initial(conv)
        assertTrue(initial.backing!!.locked)
        assertTrue(initial.layers.filter { !it.isBacking }.all { !it.locked })
    }

    @Test fun validatorRejectsInvalidGeometry() {
        // Self-intersecting bowtie
        val bowtie = ringFromSegments(listOf(
            Segment(Vec(10.0, 10.0), Vec(40.0, 40.0)),
            Segment(Vec(40.0, 40.0), Vec(40.0, 10.0)),
            Segment(Vec(40.0, 10.0), Vec(10.0, 40.0)),
            Segment(Vec(10.0, 40.0), Vec(10.0, 10.0))
        ), null, false, size)
        assertTrue(GeometryValidator.validateRings("c1", "Bowtie", listOf(bowtie), size).any { it.severity == IssueSeverity.ERROR })

        // Open contour
        val open = Ring(listOf(Point(10, 10), Point(40, 10), Point(40, 40)), null, false, listOf(
            Segment(Vec(10.0, 10.0), Vec(40.0, 10.0)),
            Segment(Vec(40.0, 10.0), Vec(40.0, 40.0)),
            Segment(Vec(39.0, 40.0), Vec(10.0, 10.0))
        ))
        val openIssues = GeometryValidator.validateRings("c1", "Open", listOf(open), size)
        assertTrue(openIssues.any { it.code == IssueCode.DISCONTINUOUS_SEGMENT || it.code == IssueCode.OPEN_CONTOUR })

        // Zero-area degenerate contour
        val degen = ringFromSegments(listOf(
            Segment(Vec(10.0, 10.0), Vec(20.0, 10.0)),
            Segment(Vec(20.0, 10.0), Vec(30.0, 10.0)),
            Segment(Vec(30.0, 10.0), Vec(10.0, 10.0))
        ), null, false, size)
        assertTrue(GeometryValidator.validateRings("c1", "Flat", listOf(degen), size).any { it.code == IssueCode.DEGENERATE_CONTOUR })

        // Hole outside its parent
        val outer = rectRing(10.0, 10.0, 30.0, 30.0)
        val outsideHole = rectRing(60.0, 60.0, 80.0, 80.0, parent = 0, hole = true)
        assertTrue(
            GeometryValidator.validateRings("c1", "BadHole", listOf(outer, outsideHole), size)
                .any { it.code == IssueCode.INVALID_HOLE_CONTAINMENT }
        )

        // Out of bounds
        val oob = ringFromSegments(listOf(
            Segment(Vec(500.0, 10.0), Vec(520.0, 10.0)),
            Segment(Vec(520.0, 10.0), Vec(520.0, 30.0)),
            Segment(Vec(520.0, 30.0), Vec(500.0, 10.0))
        ), null, false, size)
        assertTrue(GeometryValidator.validateRings("c1", "OOB", listOf(oob), size).any { it.code == IssueCode.OUT_OF_BOUNDS })
    }

    @Test fun linkedSharedBoundaryMoveInSeparatedMode() {
        val left = colorLayer("c1", "Left", 0xff0000, listOf(rectRing(10.0, 10.0, 50.0, 50.0)))
        val right = colorLayer("c2", "Right", 0x0000ff, listOf(rectRing(50.0, 10.0, 90.0, 50.0)))
        val state = stateOf(left, right)
        // Move shared top-right corner of Left (50, 10) right by 5px.
        val res = GeometryCommands.moveAnchors(
            state, "c1", setOf(AnchorRef(0, 1)), 5.0, 0.0, size,
            layerMode = LayerMode.SEPARATED, linkSharedBoundaries = true
        )
        assertTrue(res is GeometryCommandResult.Ready)
        val next = (res.edit as LayerEdit.Replace).state
        assertEquals(Vec(55.0, 10.0), next.layer("c1")!!.rings[0].segments[1].a)
        assertEquals(Vec(55.0, 10.0), next.layer("c2")!!.rings[0].segments[0].a)
    }

    @Test fun editedProjectRoundTripsAndExportsValidSvgAndDxf() {
        val pixels = IntArray(60 * 60) { i ->
            val x = i % 60; val y = i / 60
            if (x in 10..49 && y in 10..49) {
                if (x in 20..39 && y in 20..39) 0xff0000ff.toInt() else 0xffff0000.toInt()
            } else 0
        }
        val raster = Raster(Metadata(RasterSize(60, 60), "image/png"), pixels)
        val conv = Converter().convert(raster, Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED)).original
        val dir = Files.createTempDirectory("img2svg-edit-test")
        try {
            val store = ProjectStore(dir)
            val dummyBytes = byteArrayOf(1, 2, 3, 4)
            val src = SourceImage("source.png", "test.png", "image/png", 60, 60, 4L, ProjectStore.sha256(dummyBytes), true)
            val created = store.create("EditTest", src, dummyBytes, conv)
            val session = ProjectSession(created)
            val target = session.project.state.layers.first { !it.isBacking }
            val cmd = GeometryCommands.translateShapes(session.project.state, target.id, setOf(0), 2.0, -2.0, raster.metadata.size)
            assertTrue(cmd is GeometryCommandResult.Ready)
            assertEquals(EditResult.Applied, session.apply(cmd.edit))
            val saved = store.save(session.project)

            val loaded = store.load(saved.id).project
            val svg = ProjectExport.render(loaded, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED, width = 100.0))
            assertTrue(svg.single().text.contains("<path"))
            assertTrue(svg.single().text.contains("Z\""))
            val dxf = ProjectExport.render(loaded, ExportRequest(VectorFormat.DXF, ExportScope.VISIBLE_COMBINED, width = 100.0))
            assertTrue(dxf.single().text.contains("LWPOLYLINE"))

            // Undo restores exact prior geometry
            assertTrue(session.undo())
            assertEquals(created.state.layer(target.id)!!.rings.first().ringBounds().minX,
                session.project.state.layer(target.id)!!.rings.first().ringBounds().minX, 1e-4)
        } finally {
            Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
        }
    }
}
