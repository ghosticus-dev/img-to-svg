package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.*
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.*
import dev.ghosticus.vectorlayers.core.workflow.ProjectSession
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.*

class TestGeometryHardening {
    private val size = RasterSize(120, 120)

    private fun rectRing(x0: Double, y0: Double, x1: Double, y1: Double, parent: Int? = null, hole: Boolean = false): Ring {
        val segs = listOf(
            Segment(Vec(x0, y0), Vec(x1, y0)),
            Segment(Vec(x1, y0), Vec(x1, y1)),
            Segment(Vec(x1, y1), Vec(x0, y1)),
            Segment(Vec(x0, y1), Vec(x0, y0))
        )
        return ringFromSegments(segs, parent, hole, size).withOrientation(hole)
    }

    private fun colorLayer(id: String, name: String, rgb: Int, rings: List<Ring>, locked: Boolean = false) =
        EditableLayer(id, id, LayerKind.COLOR, name, rgb, true, locked, rings)

    private fun backingLayer(rings: List<Ring>, locked: Boolean = false) =
        EditableLayer(BACKING_ID, BACKING_ID, LayerKind.BACKING, "Base silhouette", 0x222222, true, locked, rings)

    @Test fun rejectsPartiallyDisplacedHoleAndHoleCrossingBoundary() {
        val outer = rectRing(10.0, 10.0, 60.0, 60.0)
        // First vertex (30, 30) is INSIDE outer, but right side (80, 30)-(80, 45) extends OUTSIDE outer.
        val partialHole = rectRing(30.0, 30.0, 80.0, 45.0, parent = 0, hole = true)
        val issues = GeometryValidator.validateRings("c1", "PartialHole", listOf(outer, partialHole), size)
        assertTrue(
            issues.any { it.code == IssueCode.INVALID_HOLE_CONTAINMENT },
            "Expected INVALID_HOLE_CONTAINMENT for partially displaced hole, got: $issues"
        )
    }

    @Test fun rejectsSelfTouchingAndOverlappingSegments() {
        // Pinch contour: vertex 2 (30, 30) lies on opposite edge (50, 30)->(10, 30)
        val selfTouch = ringFromSegments(listOf(
            Segment(Vec(10.0, 10.0), Vec(50.0, 10.0)),
            Segment(Vec(50.0, 10.0), Vec(30.0, 30.0)),
            Segment(Vec(30.0, 30.0), Vec(50.0, 30.0)),
            Segment(Vec(50.0, 30.0), Vec(10.0, 30.0)),
            Segment(Vec(10.0, 30.0), Vec(10.0, 10.0))
        ), null, false, size)
        val touchIssues = GeometryValidator.validateRings("c1", "Pinch", listOf(selfTouch), size)
        assertTrue(
            touchIssues.any { it.code == IssueCode.SELF_TOUCHING || it.code == IssueCode.SELF_INTERSECTION },
            "Expected SELF_TOUCHING or SELF_INTERSECTION, got: $touchIssues"
        )

        // Two distinct overlapping contours in the same layer
        val r1 = rectRing(10.0, 10.0, 50.0, 50.0)
        val r2 = rectRing(30.0, 20.0, 70.0, 60.0)
        val crossIssues = GeometryValidator.validateRings("c1", "Overlap", listOf(r1, r2), size)
        assertTrue(
            crossIssues.any { it.code == IssueCode.CONTOUR_INTERSECTION },
            "Expected CONTOUR_INTERSECTION for overlapping contours in same layer, got: $crossIssues"
        )

        // One exterior contour nested inside another without parent relationship
        val big = rectRing(10.0, 10.0, 90.0, 90.0)
        val inner = rectRing(30.0, 30.0, 50.0, 50.0)
        val siblingOverlap = GeometryValidator.validateRings("c1", "NestedOverlap", listOf(big, inner), size)
        assertTrue(
            siblingOverlap.any { it.code == IssueCode.CONTOUR_INTERSECTION },
            "Expected CONTOUR_INTERSECTION for overlapping sibling exteriors, got: $siblingOverlap"
        )
    }

    @Test fun rejectsInvalidNestedContourHierarchy() {
        val outer = rectRing(10.0, 10.0, 90.0, 90.0)
        val hole1 = rectRing(20.0, 20.0, 80.0, 80.0, parent = 0, hole = true)
        // Invalid: hole2 claims hole1 as parent while also marked hole = true
        val hole2 = rectRing(30.0, 30.0, 70.0, 70.0, parent = 1, hole = true)
        val issues = GeometryValidator.validateRings("c1", "BadNest", listOf(outer, hole1, hole2), size)
        assertTrue(issues.any { it.code == IssueCode.BROKEN_HIERARCHY }, "Expected BROKEN_HIERARCHY, got: $issues")
    }

    @Test fun enforcesExteriorOnlyBackingIntegrity() {
        val baseRing = rectRing(10.0, 10.0, 80.0, 80.0)
        val innerClip = rectRing(30.0, 30.0, 50.0, 50.0)
        val backing = backingLayer(listOf(baseRing, innerClip), locked = false)
        val overlay = colorLayer("c1", "Red", 0xff0000, listOf(rectRing(20.0, 20.0, 40.0, 40.0)))
        val state = EditState(listOf(backing, overlay))

        // 1. Subtracting an interior shape from the backing would create a hole -> MUST reject
        val sub = GeometryCommands.subtractSelectedShapes(state, BACKING_ID, 0, setOf(1), size, LayerMode.STACKED)
        assertTrue(sub is GeometryCommandResult.Rejected, "Backing subtraction creating a hole must be rejected")

        // 2. Moving an overlay shape into the backing layer -> MUST reject
        val moveIn = GeometryCommands.moveShapesToLayer(state, "c1", BACKING_ID, setOf(0), size, LayerMode.STACKED)
        assertTrue(moveIn is GeometryCommandResult.Rejected, "Moving shapes into backing layer must be rejected")

        // 3. Direct validation rejects backing with a hole or overlapping exterior components
        val holeInBase = rectRing(25.0, 25.0, 45.0, 45.0, parent = 0, hole = true)
        val badBackingReport = GeometryValidator.validateLayer(backingLayer(listOf(baseRing, holeInBase)), size)
        assertTrue(badBackingReport.errors.any { it.code == IssueCode.INVALID_BACKING })

        val overlapBacking = backingLayer(listOf(rectRing(10.0, 10.0, 50.0, 50.0), rectRing(30.0, 30.0, 70.0, 70.0)))
        assertTrue(GeometryValidator.validateLayer(overlapBacking, size).errors.any { it.code == IssueCode.INVALID_BACKING })

        // 4. Valid disconnected exterior components are preserved on regeneration
        val artModified = colorLayer("c1", "Red", 0xff0000, listOf(
            rectRing(10.0, 10.0, 40.0, 40.0),
            rectRing(20.0, 20.0, 30.0, 30.0, parent = 0, hole = true),
            rectRing(70.0, 70.0, 100.0, 100.0)
        ))
        val regen = GeometryCommands.regenerateBacking(EditState(listOf(backingLayer(listOf(baseRing), locked = false), artModified)), size)
        assertTrue(regen is GeometryCommandResult.Ready)
        val regenRings = (regen.edit as LayerEdit.ReplaceRings).rings
        assertEquals(2, regenRings.size)
        assertTrue(regenRings.none { it.hole || it.parent != null })
        assertTrue(GeometryValidator.validateLayer(backingLayer(regenRings), size).isValid)
    }

    @Test fun preExportValidationBlocksInvalidSvgAndDxfAcrossScopes() {
        val pixels = IntArray(60 * 60) { i ->
            val x = i % 60; val y = i / 60
            if (x in 10..49 && y in 10..49) 0xffff0000.toInt() else 0
        }
        val raster = Raster(Metadata(RasterSize(60, 60), "image/png"), pixels)
        val conv = Converter().convert(raster, Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED)).original
        val dummyBytes = byteArrayOf(1, 2, 3)
        val src = SourceImage("source.png", "bad.png", "image/png", 60, 60, 3L, ProjectStore.sha256(dummyBytes), true)
        val baseProject = Project("00000000-0000-0000-0000-000000000001", "Bad", 1L, 1L, 0L, src, conv, EditState.initial(conv), ExportPrefs())

        // Inject a self-intersecting bowtie into a visible color layer
        val bowtie = ringFromSegments(listOf(
            Segment(Vec(10.0, 10.0), Vec(40.0, 40.0)),
            Segment(Vec(40.0, 40.0), Vec(40.0, 10.0)),
            Segment(Vec(40.0, 10.0), Vec(10.0, 40.0)),
            Segment(Vec(10.0, 40.0), Vec(10.0, 10.0))
        ), null, false, RasterSize(60, 60))
        val colorId = baseProject.state.layers.first { !it.isBacking }.id
        val corrupted = baseProject.copy(
            state = EditState(baseProject.state.layers.map {
                if (it.id == colorId) it.copy(visible = true, rings = listOf(bowtie)) else it
            })
        )

        for (fmt in listOf(VectorFormat.SVG, VectorFormat.DXF)) {
            assertFailsWith<ExportException> {
                ProjectExport.render(corrupted, ExportRequest(fmt, ExportScope.VISIBLE_COMBINED))
            }
            assertFailsWith<ExportException> {
                ProjectExport.render(corrupted, ExportRequest(fmt, ExportScope.EACH_VISIBLE_LAYER))
            }
            assertFailsWith<ExportException> {
                ProjectExport.render(corrupted, ExportRequest(fmt, ExportScope.SELECTED_LAYER, selectedLayerId = colorId))
            }
        }
        // ExportPlan also enforces validation
        assertFailsWith<ExportException> {
            ExportPlan.of(corrupted, colorId)
        }
        // Valid backing-only export still succeeds when only the color layer is corrupted
        val backingSvg = ProjectExport.render(corrupted, ExportRequest(VectorFormat.SVG, ExportScope.BACKING_ONLY))
        assertEquals(1, backingSvg.size)
    }

    @Test fun sharedBoundaryEditingHandlesLockedAdjacentLayersAndDriftWarnings() {
        val left = colorLayer("c1", "Left", 0xff0000, listOf(rectRing(10.0, 10.0, 50.0, 50.0)))
        val rightLocked = colorLayer("c2", "Right", 0x0000ff, listOf(rectRing(50.0, 10.0, 90.0, 50.0)), locked = true)
        val stateLocked = EditState(listOf(left, rightLocked))

        // Linked edit with locked adjacent layer MUST be rejected rather than silently creating a gap
        val rejected = GeometryCommands.moveAnchors(
            stateLocked, "c1", setOf(AnchorRef(0, 1)), 5.0, 0.0, size,
            layerMode = LayerMode.SEPARATED, linkSharedBoundaries = true
        )
        assertTrue(rejected is GeometryCommandResult.Rejected)
        assertTrue(rejected.reason.contains("locked", ignoreCase = true))

        // Intentional independent edit (linkSharedBoundaries = false) succeeds and emits a drift warning
        val independent = GeometryCommands.moveAnchors(
            stateLocked, "c1", setOf(AnchorRef(0, 1)), 5.0, 0.0, size,
            layerMode = LayerMode.SEPARATED, linkSharedBoundaries = false
        )
        assertTrue(independent is GeometryCommandResult.Ready)
        assertTrue(independent.warnings.any { it.code == IssueCode.SHARED_BOUNDARY_GAP })

        // Unlocked linked edit moves both layers together with zero drift warnings
        val stateUnlocked = EditState(listOf(left, rightLocked.copy(locked = false)))
        val linked = GeometryCommands.moveAnchors(
            stateUnlocked, "c1", setOf(AnchorRef(0, 1)), 5.0, 0.0, size,
            layerMode = LayerMode.SEPARATED, linkSharedBoundaries = true
        )
        assertTrue(linked is GeometryCommandResult.Ready)
        assertTrue(linked.warnings.isEmpty())
    }

    @Test fun undoRedoAndPersistencePreserveGeometryModifications() {
        val pixels = IntArray(64 * 64) { i ->
            val x = i % 64; val y = i / 64
            if (x in 8..55 && y in 8..55) {
                if (x in 22..41 && y in 22..41) 0xff00aa44.toInt() else 0xffcc2222.toInt()
            } else 0
        }
        val raster = Raster(Metadata(RasterSize(64, 64), "image/png"), pixels)
        val conv = Converter().convert(raster, Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED)).original
        val dir = Files.createTempDirectory("img2svg-hardening-persist")
        try {
            val store = ProjectStore(dir)
            val bytes = byteArrayOf(9, 8, 7, 6)
            val src = SourceImage("source.png", "p.png", "image/png", 64, 64, 4L, ProjectStore.sha256(bytes), true)
            val created = store.create("Persist", src, bytes, conv)
            val session = ProjectSession(created)
            val layer = session.project.state.layers.first { !it.isBacking }

            val cmd1 = GeometryCommands.insertAnchor(session.project.state, layer.id, 0, 0, 0.5, raster.metadata.size)
            assertTrue(cmd1 is GeometryCommandResult.Ready)
            assertEquals(EditResult.Applied, session.apply(cmd1.edit))
            val nodesAfterInsert = session.project.state.layer(layer.id)!!.rings[0].anchorCount
            assertEquals(created.state.layer(layer.id)!!.rings[0].anchorCount + 1, nodesAfterInsert)

            val saved = store.save(session.project)
            val reloaded = store.load(saved.id).project
            assertEquals(nodesAfterInsert, reloaded.state.layer(layer.id)!!.rings[0].anchorCount)
            assertTrue(reloaded.state.backing!!.locked)

            assertTrue(session.undo())
            assertEquals(created.state.layer(layer.id)!!.rings[0].anchorCount, session.project.state.layer(layer.id)!!.rings[0].anchorCount)
            assertTrue(session.redo())
            assertEquals(nodesAfterInsert, session.project.state.layer(layer.id)!!.rings[0].anchorCount)
        } finally {
            Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
        }
    }

    @Test fun referenceFixturesValidateAndEditCleanly() {
        val refDir = listOf(File("fixtures/reference-inputs"), File("../fixtures/reference-inputs")).firstOrNull { it.isDirectory }
            ?: return
        val inputs = listOf("dog.png", "bull.png", "panda.png").map { File(refDir, it) }.filter { it.isFile }
        if (inputs.isEmpty()) return

        for (file in inputs) {
            val img = ImageIO.read(file)
            val w = img.width
            val h = img.height
            val pixels = IntArray(w * h)
            img.getRGB(0, 0, w, h, pixels, 0, w)
            val raster = Raster(Metadata(RasterSize(w, h), "image/png"), pixels)

            // Validate unedited Balanced/Stacked conversion has zero errors
            val conv = Converter().convert(raster, Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED)).original
            val initial = EditState.initial(conv)
            val report = GeometryValidator.validateState(initial, raster.metadata.size, LayerMode.STACKED, checkBackingContainment = false)
            assertTrue(report.isValid, "${file.name} unedited Balanced/Stacked failed validation: ${report.errors}")

            // Programmatic edit: translate a shape on the first visible color layer, export SVG & DXF, then undo
            val srcBytes = file.readBytes()
            val src = SourceImage("source.png", file.name, "image/png", w, h, srcBytes.size.toLong(), ProjectStore.sha256(srcBytes), raster.hasTransparency)
            val project = Project("00000000-0000-0000-0000-000000000002", file.nameWithoutExtension, 1L, 1L, 0L, src, conv, initial, ExportPrefs())
            val session = ProjectSession(project)
            val target = session.project.state.layers.first { !it.isBacking && it.visible && it.rings.isNotEmpty() }
            val firstRoot = target.rings.indexOfFirst { !it.hole }
            assertTrue(firstRoot >= 0)

            val moveCmd = GeometryCommands.translateShapes(session.project.state, target.id, setOf(firstRoot), 1.5, -1.5, raster.metadata.size, LayerMode.STACKED)
            assertTrue(moveCmd is GeometryCommandResult.Ready, "${file.name} move failed: $moveCmd")
            assertEquals(EditResult.Applied, session.apply(moveCmd.edit))

            val svg = ProjectExport.render(session.project, ExportRequest(VectorFormat.SVG, ExportScope.VISIBLE_COMBINED, width = 150.0))
            assertTrue(svg.single().text.contains("<path"))
            val dxf = ProjectExport.render(session.project, ExportRequest(VectorFormat.DXF, ExportScope.VISIBLE_COMBINED, width = 150.0))
            assertTrue(dxf.single().text.contains("LWPOLYLINE"))

            // Bull / Panda fragment cleanup check if fragments exist
            val frags = BooleanOps.findSmallFragments(session.project.state.layer(target.id)!!.rings, 25.0)
            if (frags.isNotEmpty() && frags.size < shapesOf(session.project.state.layer(target.id)!!.rings).size) {
                val clean = GeometryCommands.removeSmallFragments(session.project.state, target.id, 25.0, raster.metadata.size, LayerMode.STACKED)
                assertTrue(clean is GeometryCommandResult.Ready)
            }

            assertTrue(session.undo())
        }
    }
}
