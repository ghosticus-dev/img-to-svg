package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import kotlin.math.*
import kotlin.test.*

class TestQuality {
    private val ink = 0xff171521.toInt()
    private val gold = 0xfff5bf32.toInt()

    private fun trace(preset: Preset, minimum: Int = 2, sample: (Int,Int) -> Int): Snapshot {
        val data = IntArray(128*128) { sample(it%128,it/128) }
        val raster = Raster(Metadata(RasterSize(128,128)),data)
        val settings = preset.settings().copy(background = Background.PRESERVE, minPixels = minimum)
        val result = Converter().convert(raster,settings).original
        for (layer in result.layers) for (ring in layer.rings) {
            val path = ring.flatten(0.01)
            assertTrue(path.size >= 3 && path.size == path.distinct().size)
            assertEquals(ring.hole,signedArea(path) < 0)
            for (i in path.indices) for (j in i+1 until path.size) {
                assertFalse(conflict(path[i],path[(i+1)%path.size],path[j],path[(j+1)%path.size]))
            }
        }
        return result
    }

    private fun disk(preset: Preset) = trace(preset) { x,y ->
        if (hypot(x-63.5,y-63.5) < 53) ink else 0
    }

    @Test fun referenceMatchesLegacy() {
        assertEquals(Settings(),Preset.REFERENCE.settings())
        val snapshot = disk(Preset.REFERENCE)
        assertEquals(0,coverage(snapshot))
        assertTrue(snapshot.layers.single().rings.single().segments.isEmpty())
        assertFalse(Svg.render(snapshot).contains("C1"))
    }

    @Test fun fittedDiskPreservesCoverageAndReducesNodes() {
        val reference = disk(Preset.REFERENCE).layers.single().rings.single().anchorCount
        for (preset in listOf(Preset.BALANCED,Preset.CLEAN,Preset.DETAILED)) {
            val output = disk(preset)
            val layer = output.layers.single()
            val ring = layer.rings.single()
            assertTrue(ring.segments.any { it.c1 != null })
            assertTrue(ring.anchorCount < reference*0.60)
            val path = layer.bezierPath()
            val changed = (0 until 128*128).count {
                layer.mask[it] != path.contains(it%128+0.5,it/128+0.5)
            }
            // A 1.12 px annulus on a disk of radius 53 consumes ~4.3%.
            assertTrue(changed < layer.mask.pixels*0.025)
            assertEquals(Svg.render(output),Svg.render(disk(preset)))
        }
    }

    @Test fun sharedEdgesReverseAndSelectionKeepsBothSides() {
        val output = trace(Preset.BALANCED) { x,y ->
            if (x < 60+18*sin(y/16.0)) ink else gold
        }
        val (a,b) = output.layers
        val shared = a.rings.single().segments.filter { it.a.x in 30.0..90.0 && it.b.x in 30.0..90.0 }
        assertTrue(shared.any { it.c1 != null })
        assertTrue(shared.all { it.reversed() in b.rings.single().segments })
        val full = Dxf.render(output)
        val tool = Dxf.render(output,ExportOptions(singlePass = true))
        fun vertices(text: String) = text.lines().chunked(2).count { it.first() == "10" }
        assertTrue(vertices(tool) < vertices(full))
        for (layer in output.layers) {
            val options = ExportOptions(ids = setOf(layer.id))
            assertEquals(Dxf.render(output,options),Dxf.render(output,options.copy(singlePass = true)))
            assertTrue(Svg.render(output,options).contains("C"))
        }
    }

    @Test fun cornersNestedHolesAndThinBands() {
        for (preset in Preset.entries) {
            val shape = trace(preset) { x,y ->
                when (minOf(x,y,127-x,127-y)) {
                    4, 12, in 30..35 -> ink
                    else -> 0
                }
            }.layers.single()
            assertEquals(3,shape.components)
            assertEquals(3,shape.rings.count { it.hole })
            assertTrue(shape.rings.first().flatten(.05).contains(Vec(4.0,4.0)))
            assertTrue(shape.rings.all { it.segments.none { s -> s.c1 != null } })
        }
    }

    @Test fun keepsGlintAndRemovesLowContrastSpeck() {
        for (preset in listOf(Preset.CLEAN,Preset.BALANCED,Preset.DETAILED)) {
            fun output(minimum: Int) = trace(preset, minimum) { x,y ->
                when {
                    x == 18 && y == 18 -> -1
                    x in 82..99 && y in 82..99 -> 0xff2d292e.toInt()
                    x == 26 && y == 26 -> 0xff2d292e.toInt()
                    else -> ink
                }
            }
            // Minimum Feature Size 1 keeps a one-pixel glint; the default of 2 removes it (Phase IV).
            assertTrue(output(1).layers.single { it.rgb == 0xffffff }.mask[18*128+18])
            assertTrue(output(1).layers.single { it.rgb == ink and 0xffffff }.mask[26*128+26])
            assertTrue(output(2).layers.none { it.rgb == 0xffffff })
        }
    }

    @Test fun dxfToleranceIsBoundedAndScaleIndependent() {
        val output = disk(Preset.BALANCED)
        val ring = output.layers.single().rings.single()
        assertTrue(ring.flatten(0.01).size > ring.flatten(0.5).size)
        val options = ExportOptions(widthMm = 64.0,flatnessPx = 0.01)
        val dxf = Dxf.render(output,options)
        assertTrue(dxf.contains("90\r\n${ring.flatten(.01).size}\r\n70\r\n1"))
        assertFailsWith<IllegalArgumentException> { ExportOptions(flatnessPx = 0.0) }
        assertFailsWith<IllegalArgumentException> { ExportOptions(flatnessPx = Double.NaN) }
    }

    @Test fun curvesPreserveNestedAndDisconnectedRegions() {
        val output = trace(Preset.BALANCED) { x,y ->
            val r = hypot(x-64.0,y-64.0)
            if (r in 41.0..44.0 || r in 21.0..34.0 || r < 9 || x in 3..8 && y in 3..8) ink else 0
        }
        val rings = output.layers.single().rings
        assertEquals(6,rings.size)
        assertEquals(2,rings.count { it.hole })
        assertEquals(2,rings.count { it.parent == null })
        for (r in rings) {
            val p = r.parent ?: continue
            val parent = rings[p]
            val path = java.awt.geom.Path2D.Double()
            parent.flatten(0.01).forEachIndexed { index,v ->
                if (index == 0) path.moveTo(v.x,v.y) else path.lineTo(v.x,v.y)
            }
            path.closePath()
            assertTrue(r.flatten(0.01).all { path.contains(it.x,it.y) })
        }
    }

    @Test fun repeatedJunctionsAndDiagonalContacts() {
        val random = kotlin.random.Random(714)
        repeat(8) {
            val sample = IntArray(20*20) { listOf(ink,gold,-1)[random.nextInt(3)] }
            val output = trace(Preset.CLEAN) { x,y ->
                if (x < 20 && y < 20) sample[y*20+x] else 0
            }
            assertTrue(output.layers.size >= 2)
            assertTrue(Dxf.render(output,ExportOptions(flatnessPx = 0.5)).contains("LWPOLYLINE"))
        }
    }
}
