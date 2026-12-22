package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.util.BitSet
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.*

class TestPhaseIVEngine {
    private val white = -1
    private val ink = 0xff192849.toInt()
    private val red = 0xffc8322d.toInt()
    private val fitted = listOf(Preset.CLEAN, Preset.BALANCED, Preset.DETAILED)

    private fun raster(w: Int, h: Int = w, pixel: (Int, Int) -> Int) =
        Raster(Metadata(RasterSize(w, h)), IntArray(w*h) { pixel(it % w, it / w) })
    private fun convert(image: Raster, settings: Settings) = Converter().convert(image, settings).original

    @Test fun cornerTouchingBlocksDoNotGainABridge() {
        val image = raster(6) { x, y -> if (x in 1..2 && y in 1..2 || x in 3..4 && y in 3..4) ink else white }
        val labels = IntArray(36) { if (image[it] == ink) 0 else -1 }
        val original = labels.copyOf()
        bridgeHairlines(labels, 6, listOf(ink and 0xffffff), image, 0xffffff)
        assertContentEquals(original, labels)
    }

    @Test fun antialiasedDiagonalsRemainFiveIndependentStrokes() {
        val image = corpus.single { it.name == "thin-lines" }.raster()
        for (preset in fitted) {
            val strokes = convert(image, preset.settings()).layers.single { it.rgb == 0xb3261e }
            assertEquals(5, strokes.rings.count { !it.hole }, preset.name)
        }
    }

    @Test fun compressedIrisSurvivesBesideDarkAndWhiteFills() {
        val image = corpus.single { it.name == "jpeg-q35" }.raster()
        for (preset in fitted) {
            val layers = convert(image, preset.settings()).layers
            // Compression shifts the strongest color to opposite sides of the two irises.
            val green = layers.filter { rgbDistance(it.rgb, 0x3a6b35) < 1600 }
            for (left in listOf(86, 154)) {
                val area = (98 until 118).sumOf { y ->
                    (left until left+16).count { x -> green.any { it.mask[y*256+x] } }
                }
                assertTrue(area >= 24, "$preset iris at $left retained $area pixels")
            }
        }
    }

    // ---- Minimum Feature Size

    /** Area and top-left corner of isolated blocks, spaced so that nothing touches. */
    private val blocks = listOf(1 to 1, 2 to 1, 2 to 2, 3 to 2, 3 to 3, 4 to 4, 5 to 5, 8 to 8)
        .mapIndexed { i, (w, h) -> intArrayOf(8+(i%4)*24, 8+(i/4)*24, w, h) }
    private fun inBlock(x: Int, y: Int) = blocks.any { (bx, by, w, h) -> x in bx until bx+w && y in by until by+h }

    @Test fun thresholdKeepsExactlyTheRegionsAtOrAboveIt() {
        for (inside in listOf(false, true)) {
            // On background, then enclosed by artwork of another color.
            val image = raster(112, 80) { x, y ->
                if (inBlock(x, y)) red else if (inside && x in 2..109 && y in 2..77) ink else white
            }
            for (preset in fitted) for (minimum in listOf(1, 2, 3, 4, 5, 7, 10, 17, 26, 64, 65)) {
                val label = "$preset min=$minimum inside=$inside"
                val result = convert(image, preset.settings().copy(minPixels = minimum, layerMode = LayerMode.STACKED))
                val expected = blocks.count { it[2]*it[3] >= minimum }
                assertEquals(expected, result.layers.firstOrNull { it.rgb == red and 0xffffff && it.kind == LayerKind.COLOR }?.components ?: 0, label)
                val backing = result.backing
                assertEquals(if (inside) 1 else expected, backing?.components ?: 0, "backing $label")
                if (inside) {
                    // Removed blocks are filled by their surroundings: no hole, no transparency.
                    val base = result.layers.single { it.rgb == ink and 0xffffff && it.kind == LayerKind.COLOR }
                    assertEquals(expected, base.rings.count { it.hole }, label)
                    for (y in 2..77) for (x in 2..109) assertTrue(result.layers.any { it.kind == LayerKind.COLOR && it.mask[y*112+x] }, label)
                }
            }
        }
    }

    @Test fun smallEnclosedGapsFollowTheSameThreshold() {
        val image = raster(60) { x, y -> if (x in 20..22 && y in 20..22 || x !in 5..54 || y !in 5..54) 0 else ink }
        fun holes(minimum: Int) = convert(image, Preset.BALANCED.settings().copy(minPixels = minimum)).layers.single().rings.count { it.hole }
        assertEquals(1, holes(1)); assertEquals(1, holes(9)); assertEquals(0, holes(10))
    }

    @Test fun fragmentsThatFormOneFeatureAreMergedNotLost() {
        // A 6 x 1 strip split between two shades that are each below the threshold.
        val labels = IntArray(100) { if (it / 10 == 5 && it % 10 in 2..7) (if (it % 10 < 5) 0 else 1) else -1 }
        enforceMinimum(labels, 10, IntArray(100), listOf(0x101010, 0x181818), 4)
        assertTrue(labels.all { it == -1 }, "each three-pixel piece touches background most")
        val filled = IntArray(100) { if (it % 10 in 4..5 && it / 10 in 4..5) it % 2 else 2 }
        enforceMinimum(filled, 10, IntArray(100), listOf(0x101010, 0x181818, 0xffffff), 3)
        assertTrue(filled.all { it == 2 })
    }

    @Test fun thresholdPassesAreIndependentOfPriorConversions() {
        val image = raster(112, 80) { x, y -> if (inBlock(x, y)) red else white }
        val engine = Converter()
        val settings = Preset.BALANCED.settings()
        engine.convert(image, settings.copy(minPixels = 64))
        assertEquals(8, engine.convert(image, settings.copy(minPixels = 1)).original.layers.single().components)
    }

    // ---- Background detection

    private fun disk(x: Int, y: Int, r: Double, cx: Double = 60.0, cy: Double = 60.0) = hypot(x-cx, y-cy) < r

    @Test fun solidBackgroundsOfAnyColorAreRemovedButEnclosedOnesStay() {
        for (back in listOf(0xffffff, 0x000000, 0x1b2a55, 0x35a06b)) {
            val image = raster(120) { x, y ->
                val hole = disk(x, y, 12.0)
                if (disk(x, y, 40.0) && !hole) 0xffe8a030.toInt() else -0x1000000 or back
            }
            for (preset in Preset.entries) {
                val found = detectBackground(image, preset.settings())
                assertEquals(back, found.rgb)
                assertTrue(found.mask[0]); assertFalse(found.mask[60*120+60], "enclosed detail must stay")
                val result = convert(image, preset.settings())
                assertTrue(result.layers.any { it.rgb == back && it.mask[60*120+60] })
                assertTrue(result.layers.none { it.mask[0] })
            }
        }
    }

    @Test fun preserveAndTransparentRemoveNothingByColor() {
        val image = raster(40) { x, y -> if (x in 10..29 && y in 10..29) ink else 0 }
        for (preset in Preset.entries) assertTrue(detectBackground(image, preset.settings()).mask.isEmpty)
        val opaque = raster(40) { x, y -> if (x in 10..29 && y in 10..29) ink else white }
        val kept = Preset.BALANCED.settings().copy(background = Background.PRESERVE)
        assertNull(detectBackground(opaque, kept).rgb)
        assertTrue(convert(opaque, kept).layers.any { it.rgb == 0xffffff && it.mask[0] })
    }

    @Test fun unevenAndNoisyBackgroundIsRemovedCompletely() {
        val random = kotlin.random.Random(4)
        val image = raster(160) { x, y ->
            if (disk(x, y, 45.0, 80.0, 80.0)) red else {
                val shade = 150 + x/3 + y/8 + random.nextInt(-3, 4)
                -0x1000000 or (shade shl 16) or (shade shl 8) or shade
            }
        }
        for (preset in fitted) {
            val found = detectBackground(image, preset.settings())
            assertNotNull(found.rgb)
            val missed = (0 until 160*160).count { !found.mask[it] && !disk(it%160, it/160, 47.0, 80.0, 80.0) }
            assertEquals(0, missed, "$preset")
            assertEquals(1, convert(image, preset.settings()).layers.size, "$preset")
        }
    }

    @Test fun artworkCloseToTheBackgroundIsProtectedUntilToleranceIsRaised() {
        val back = 0xffd9d2c4.toInt()
        val pale = 0xfff0e9dc.toInt()
        val image = raster(120) { x, y -> if (disk(x, y, 20.0)) ink else if (disk(x, y, 45.0)) pale else back }
        val auto = Preset.BALANCED.settings()
        val found = detectBackground(image, auto)
        assertTrue(found.tolerance < auto.backgroundTolerance)
        assertTrue(found.mask[0]); assertFalse(found.mask[60*120+20])
        val wide = detectBackground(image, auto.copy(backgroundTolerance = 14.0))
        assertTrue(wide.mask[60*120+20], "an explicit high tolerance is honored")
    }

    @Test fun manualColorAndToleranceAreHonored() {
        val image = raster(60) { x, y -> if (x < 30) 0xff408040.toInt() else if (y < 30) 0xff468646.toInt() else ink }
        fun removed(tolerance: Double) = detectBackground(image, Preset.BALANCED.settings().copy(
            background = Background.MANUAL, manualRgb = 0x408040, backgroundTolerance = tolerance)).mask.cardinality()
        assertEquals(1800, removed(0.0)); assertEquals(2700, removed(10.0))
    }

    @Test fun noDominantBorderMeansNoRemoval() {
        val image = raster(80) { x, y -> if ((x/20+y/20)%2 == 0) ink else red }
        assertNull(detectBackground(image, Preset.BALANCED.settings()).rgb)
    }

    @Test fun previewMatchesConversion() {
        val image = raster(120) { x, y -> if (disk(x, y, 40.0)) red else 0xfff4f4f4.toInt() }
        for (preset in Preset.entries) {
            val settings = preset.settings()
            val mask = detectBackground(image, settings).mask
            val covered = BitSet().apply { convert(image, settings).layers.forEach { or(it.mask.editableCopy()) } }
            assertFalse(covered.intersects(mask))
            assertEquals(120*120, covered.cardinality()+mask.cardinality())
        }
    }

    // ---- Thin strokes and small colors

    @Test fun diagonalHairlineIsOneShape() {
        val image = raster(80) { x, y -> if (x == y && x in 10..69) ink else white }
        for (preset in fitted) {
            val layer = convert(image, preset.settings()).layers.single()
            assertEquals(1, layer.components, "$preset")
            assertTrue((10..69).all { layer.mask[it*80+it] })
        }
        // Checkerboard corners are not a line and must keep their partition.
        val labels = IntArray(16) { if ((it%4+it/4)%2 == 0) 0 else 1 }
        val before = labels.copyOf()
        bridgeHairlines(labels, 4, listOf(0, 0xffffff), raster(4) { x, y -> if ((x+y)%2 == 0) -0x1000000 else white })
        assertContentEquals(before, labels)
    }

    @Test fun antialiasedThinLineStaysConnectedAndKeepsItsColor() {
        // A 1.4 px line sampled by coverage has no fully covered pixel on most of its length.
        val image = raster(120) { x, y ->
            val d = abs((x-60)*.5+(y-60)*-.866)
            val cover = (1.2-d).coerceIn(0.0, 1.0)*if (x in 15..105) 1 else 0
            fun mix(a: Int, b: Int) = (a+(b-a)*cover).toInt()
            -0x1000000 or (mix(255, 200) shl 16) or (mix(255, 50) shl 8) or mix(255, 45)
        }
        for (preset in fitted) {
            val layers = convert(image, preset.settings()).layers
            val main = layers.maxBy { it.mask.pixels }
            assertTrue(rgbDistance(main.rgb, 0xc8322d) < 3000, "$preset ${main.rgb.toString(16)}")
            assertTrue(layers.sumOf { it.components } <= 2, "$preset ${layers.map { it.components }}")
        }
    }
}
