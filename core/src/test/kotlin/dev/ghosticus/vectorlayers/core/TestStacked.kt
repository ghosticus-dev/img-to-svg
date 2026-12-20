package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import kotlin.math.hypot
import kotlin.test.*

class TestStacked {
    private val outline = 0xff1b1714.toInt()
    private val tan = 0xffc9a27a.toInt()
    private val blue = 0xff2f5fd0.toInt()
    private val red = 0xffd23a2a.toInt()
    private val white = -1
    private val clear = 0

    private fun raster(size: Int, sample: (Int, Int) -> Int) =
        Raster(Metadata(RasterSize(size, size)), IntArray(size * size) { sample(it % size, it / size) })

    private fun convert(image: Raster, preset: Preset, mode: LayerMode, change: (Settings) -> Settings = { it }) =
        Converter().convert(image, change(preset.settings().copy(layerMode = mode))).original

    // A face: outline ring, tan fill, two eyes, a mouth stroke and an
    // enclosed transparent window, on a white background.
    private val face = raster(96) { x, y ->
        val r = hypot(x - 47.5, y - 47.5)
        when {
            r >= 38 -> white
            r >= 34 -> outline
            hypot(x - 36.0, y - 38.0) < 5 || hypot(x - 59.0, y - 38.0) < 5 -> blue
            y in 60..62 && x in 34..61 -> red
            x in 44..51 && y in 46..52 -> clear
            else -> tan
        }
    }

    private fun Layer.contains(x: Double, y: Double) = bezierPath().contains(x, y)

    @Test fun backingIsFilledExteriorWithoutInteriorDetail() {
        for (preset in Preset.entries) {
            val stacked = convert(face, preset, LayerMode.STACKED)
            val base = assertNotNull(stacked.backing)
            assertSame(base, stacked.layers.first(), "backing must be painted first")
            assertEquals(1, base.components)
            assertTrue(base.rings.none { it.hole }, "no internal holes in $preset")
            assertEquals(1, base.rings.size)
            // Eyes, mouth, shading boundaries and the transparent window are all inside the base.
            for ((x, y) in listOf(36 to 38, 59 to 38, 47 to 61, 47 to 49, 47 to 47))
                assertTrue(base.mask[y * 96 + x] && base.contains(x + 0.5, y + 0.5), "$preset at $x,$y")
            assertFalse(base.mask[2 * 96 + 2])
            assertFalse(base.contains(2.5, 2.5))
            val art = stacked.layers.filter { !it.isBacking }.sumOf { it.mask.pixels }
            assertTrue(base.mask.pixels > art, "the enclosed transparent window is filled")
        }
    }

    @Test fun backingFollowsConcaveAndDisconnectedOutlines() {
        // A thick "C" whose pocket opens to the right, plus a separate square.
        val image = raster(96) { x, y ->
            val r = hypot(x - 40.0, y - 48.0)
            when {
                r in 14.0..30.0 && !(x > 40 && y in 40..56) -> outline
                x in 80..90 && y in 10..20 -> tan
                else -> white
            }
        }
        for (preset in listOf(Preset.BALANCED, Preset.REFERENCE)) {
            val base = assertNotNull(convert(image, preset, LayerMode.STACKED).backing)
            assertEquals(2, base.components)
            assertTrue(base.rings.none { it.hole })
            // The pocket reaches the exterior through the opening, so it stays open.
            assertFalse(base.mask[48 * 96 + 40])
            assertFalse(base.contains(40.5, 48.5))
            assertFalse(base.contains(60.5, 48.5))
            assertTrue(base.contains(85.5, 15.5))
            assertTrue(base.contains(40.5, 25.5))
        }
    }

    @Test fun referenceBackingCoversExactPixelCenters() {
        val stacked = convert(face, Preset.REFERENCE, LayerMode.STACKED)
        assertEquals(0, coverage(stacked))
    }

    @Test fun stackedColorLayersMatchSeparatedGeometry() {
        for (preset in Preset.entries) {
            val separated = convert(face, preset, LayerMode.SEPARATED)
            val stacked = convert(face, preset, LayerMode.STACKED)
            val colors = stacked.layers.filter { !it.isBacking }
            assertEquals(separated.layers.map { it.id }, colors.map { it.id })
            assertEquals(Svg.render(separated), Svg.render(stacked, ExportOptions(ids = colors.map { it.id }.toSet())))
            // The backing reuses the color layers' fitted exterior boundary.
            if (preset != Preset.REFERENCE) {
                val outer = colors.single { it.rgb == outline and 0xffffff }.rings.first { !it.hole }
                assertEquals(outer.segments.toSet(), stacked.backing!!.rings.single().segments.toSet())
            }
        }
    }

    @Test fun separatedReferenceKeepsLegacyDefaults() {
        assertEquals(LayerMode.SEPARATED, Settings().layerMode)
        assertEquals(Settings(), Preset.REFERENCE.settings())
        val legacy = Converter().convert(face, Settings()).original
        assertNull(legacy.backing)
        assertEquals(Svg.render(legacy), Svg.render(convert(face, Preset.REFERENCE, LayerMode.SEPARATED)))
        assertEquals(Dxf.render(legacy), Dxf.render(convert(face, Preset.REFERENCE, LayerMode.SEPARATED)))
    }

    @Test fun outlineOnlyExportsTheBackingAlone() {
        for (preset in listOf(Preset.BALANCED, Preset.REFERENCE)) {
            val outlineOnly = convert(face, preset, LayerMode.OUTLINE)
            val stacked = convert(face, preset, LayerMode.STACKED)
            assertEquals(listOf(BACKING_ID), outlineOnly.layers.map { it.id })
            assertEquals(Svg.render(outlineOnly), Svg.render(stacked, ExportOptions(ids = setOf(BACKING_ID))))
            val dxf = Dxf.render(outlineOnly)
            assertEquals(1, dxf.split("LWPOLYLINE").size - 1)
            assertTrue(dxf.contains("8\r\nbacking\r\n"))
        }
    }

    @Test fun backingColorDefaultsToTheExteriorInkAndCanBeSet() {
        val auto = convert(face, Preset.BALANCED, LayerMode.STACKED)
        assertEquals(outline and 0xffffff, auto.backing!!.rgb)
        val same = auto.layers.filter { auto.matchesBacking(it) }
        assertEquals(listOf(outline and 0xffffff), same.map { it.rgb })
        val custom = convert(face, Preset.BALANCED, LayerMode.STACKED) { it.copy(backingRgb = 0x3355aa) }
        assertEquals(0x3355aa, custom.backing!!.rgb)
        assertTrue(custom.layers.none { custom.matchesBacking(it) })
        assertTrue(Svg.render(custom).contains("""<g id="backing" class="backing" fill="#3355aa">"""))
    }

    @Test fun stackedDxfKeepsIndependentClosedContours() {
        val stacked = convert(face, Preset.BALANCED, LayerMode.STACKED)
        val dxf = Dxf.render(stacked)
        val entities = dxf.split("LWPOLYLINE").drop(1)
        assertEquals(stacked.layers.sumOf { it.rings.size }, entities.size)
        assertTrue(entities.all { it.contains("70\r\n1\r\n") })
        // Single-pass merging would leave the backing without its shared exterior.
        assertFailsWith<IllegalArgumentException> { Dxf.render(stacked, ExportOptions(singlePass = true)) }
        val colors = stacked.layers.filter { !it.isBacking }.map { it.id }.toSet()
        assertTrue(Dxf.render(stacked, ExportOptions(ids = colors, singlePass = true)).contains("LWPOLYLINE"))
    }

    @Test fun canvasBackgroundKeepsTheWholeImage() {
        val image = raster(32) { x, y -> if (x in 8..23 && y in 8..23) blue else clear }
        val kept = convert(image, Preset.BALANCED, LayerMode.STACKED) { it.copy(background = Background.CANVAS, manualRgb = 0xffffff) }
        assertEquals(32 * 32, kept.backing!!.mask.pixels)
        assertEquals(setOf(0xffffff, blue and 0xffffff), kept.layers.filter { !it.isBacking }.map { it.rgb }.toSet())
        val transparent = convert(image, Preset.BALANCED, LayerMode.STACKED) { it.copy(background = Background.PRESERVE) }
        assertEquals(16 * 16, transparent.backing!!.mask.pixels)
    }

    @Test fun artworkTouchingTheBorderStaysOpenToTheExterior() {
        // A "U" touching the bottom edge: its inside reaches the border, so it is exterior.
        val image = raster(40) { x, y ->
            if ((x in 6..12 || x in 28..34) && y >= 10 || x in 6..34 && y in 10..16) outline else white
        }
        val base = convert(image, Preset.BALANCED, LayerMode.STACKED).backing!!
        assertFalse(base.mask[30 * 40 + 20])
        assertEquals(1, base.components)
        assertTrue(base.rings.none { it.hole })
    }

    @Test fun progressReportsStagesAndCanCancel() {
        val stages = mutableListOf<Stage>()
        Converter().convert(face, Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED)) { stage, _ -> stages += stage }
        assertEquals(listOf(Stage.SEGMENTING, Stage.TRACING, Stage.SILHOUETTE, Stage.FITTING), stages.distinct())
        assertFailsWith<java.util.concurrent.CancellationException> {
            Converter().convert(face, Preset.BALANCED.settings()) { stage, _ ->
                if (stage == Stage.TRACING) throw java.util.concurrent.CancellationException()
            }
        }
    }
}
