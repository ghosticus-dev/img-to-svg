package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.io.*
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.*

class TestEngine {
    private val black = 0xff000000.toInt()
    private val red = 0xffff0000.toInt()
    private val keep = Settings(background = Background.PRESERVE, minPixels = 1)
    private fun convert(w: Int, h: Int, settings: Settings = keep, sample: (Int,Int) -> Int): Snapshot {
        val input = Raster(Metadata(RasterSize(w,h)),IntArray(w*h) { sample(it%w,it/w) })
        val result = Converter().convert(input,settings).original
        assertEquals(0,coverage(result))
        return result
    }

    @Test fun inputAndMaskAreIndependent() {
        val data = intArrayOf(red)
        val image = Raster(Metadata(RasterSize(1,1)),data)
        data[0] = black
        val layer = Converter().convert(image,keep).original.layers.single()
        assertEquals("ink_ff0000",layer.id)
        layer.mask.editableCopy().clear()
        assertTrue(layer.mask[0])
        assertEquals(4,layer.rings.single().nodes.size)
    }

    @Test fun invalidSizeSettingsAndEmptyExport() {
        assertFailsWith<IllegalArgumentException> { Metadata(RasterSize(5000,5000)) }
        assertFailsWith<IllegalArgumentException> { Raster(Metadata(RasterSize(2,1)),intArrayOf(0)) }
        assertFailsWith<IllegalArgumentException> { Settings(maxColors = 0) }
        assertFailsWith<IllegalArgumentException> { Settings(simplify = Double.NaN) }
        assertFailsWith<IllegalArgumentException> { ExportOptions(widthMm = -1.0) }
        val empty = convert(5,4,Settings()) { _,_ -> -1 }
        assertTrue(empty.layers.isEmpty())
        for (writer in listOf(Svg,Dxf)) assertFailsWith<IllegalArgumentException> { writer.render(empty) }
    }

    @Test fun alphaIsIndependentOfColor() {
        val result = convert(4,1) { x,_ -> intArrayOf(0,0x7fffffff,0x80ffffff.toInt(),-1)[x] }
        assertEquals(2,result.layers.single().mask.pixels)
        assertTrue(result.layers.single().mask[2])
    }

    @Test fun exteriorOnlyAndBorderContact() {
        val result = convert(15,15,Settings()) { x,y ->
            if (x in 5..7 && y in 5..7) -1
            else if (x <= 11 && y in 3..10) black else -1
        }
        assertEquals(9,result.layers.single { it.rgb == 0xffffff }.mask.pixels)
        val ink = result.layers.single { it.rgb == 0 }
        assertTrue(ink.mask[60])
        assertEquals(1,ink.rings.count { it.hole })
    }

    @Test fun manualTolerance() {
        fun run(t: Double) = convert(8,3,keep.copy(background = Background.MANUAL,backgroundTolerance = t)) { x,_ ->
            if (x < 3) 0xfff8f8f8.toInt() else black
        }
        assertEquals(24,run(0.0).layers.sumOf { it.mask.pixels })
        assertEquals(15,run(5.0).layers.single().mask.pixels)
    }

    @Test fun nestedHolesAndWinding() {
        val layer = convert(17,17) { x,y ->
            if (minOf(x,y,16-x,16-y)%4 < 2) black else 0
        }.layers.single()
        assertEquals(3,layer.components)
        val ordered = layer.rings.sortedBy { ring -> ring.nodes.minOf { it.y } }
        ordered.forEachIndexed { index, ring ->
            assertEquals(ordered.getOrNull(index-1),ring.parent?.let { layer.rings[it] })
            assertEquals(index%2 == 1,ring.hole)
            val area = (ring.nodes + ring.nodes.first()).zipWithNext().sumOf { (a,b) -> a.x*b.y-a.y*b.x }
            assertEquals(ring.hole,area < 0)
        }
    }

    @Test fun diagonalContactsAndPinches() {
        val layer = convert(3,3) { x,y -> if (x == y) black else 0 }.layers.single()
        assertEquals(3,layer.components)
        val pinched = convert(3,3) { x,y -> if (x == y && x < 2) 0 else red }.layers.single()
        assertEquals(2,pinched.rings.size)
        for (ring in pinched.rings) assertEquals(ring.nodes.size,ring.nodes.distinct().size)
    }

    @Test fun tinyIslandIsOptional() {
        fun run(n: Int) = convert(9,9,keep.copy(minPixels = n)) { x,y ->
            if (x == 4 && y == 4) red else black
        }
        assertEquals(2,run(1).layers.size)
        assertEquals(81,run(2).layers.single().mask.pixels)
    }

    @Test fun paletteAndDiagonalTradeoffs() {
        fun run(settings: Settings) = convert(32,32,settings) { x,y ->
            if (x < y) red else 0xffed1010.toInt()
        }
        val exact = run(keep.copy(colorTolerance = 0.0,simplify = 0.0))
        val simple = run(keep.copy(colorTolerance = 0.0))
        assertEquals(2,exact.layers.size)
        assertTrue(simple.layers.sumOf { it.rings.single().nodes.size } <
            exact.layers.sumOf { it.rings.single().nodes.size })
        assertEquals(1,run(keep.copy(colorTolerance = 10.0)).layers.size)
        assertEquals(1,run(keep.copy(maxColors = 1)).layers.size)
    }

    @Test fun antialiasedEdgeAndNoisyFill() {
        val result = convert(100,100) { x,y ->
            when {
                x < y -> black or (x%6)
                x == y -> 0xff888888.toInt()
                else -> -1
            }
        }
        assertEquals(2,result.layers.size)
        assertEquals(10000,result.layers.sumOf { it.mask.pixels })
    }

    @Test fun randomSharedBoundariesRemainAligned() {
        val random = kotlin.random.Random(731)
        repeat(60) {
            val samples = IntArray(144) { if (random.nextBoolean()) red else black }
            val result = convert(12,12,keep) { x,y -> samples[y*12+x] }
            assertEquals(144,result.layers.sumOf { it.mask.pixels })
            val a = result.layers[0].path()
            val b = result.layers[1].path()
            // Quarter-pixel samples catch inconsistent simplification across adjacent colors.
            for (y in 0 until 24) for (x in 0 until 24) {
                val px = (x+0.5)/2
                val py = (y+0.5)/2
                assertNotEquals(a.contains(px,py),b.contains(px,py))
            }
        }
    }

    private fun scene() = convert(8,4) { x,y ->
        when {
            x < 2 && y < 2 -> red
            x >= 5 -> black
            else -> 0
        }
    }

    @Test fun stableSnapshotRoundTrip() {
        val original = scene()
        val buffer = ByteArrayOutputStream()
        ObjectOutputStream(buffer).use { it.writeObject(original) }
        val restored = ObjectInputStream(buffer.toByteArray().inputStream()).use { it.readObject() as Snapshot }
        assertEquals(original.settings,restored.settings)
        for (writer in listOf(Svg,Dxf)) {
            assertEquals(writer.render(original),writer.render(restored))
            assertEquals(writer.render(original),writer.render(scene()))
            assertFailsWith<IllegalArgumentException> { writer.render(original,ExportOptions(setOf("missing"))) }
        }
    }

    @Test fun svgGroupsAndScale() {
        val xml = Svg.render(scene(),ExportOptions(setOf("ink_ff0000"),40.0))
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        val root = doc.documentElement
        assertEquals("0 0 8 4",root.getAttribute("viewBox"))
        assertEquals("20mm",root.getAttribute("height"))
        assertEquals(1,doc.getElementsByTagName("g").length)
        assertTrue(xml.contains("fill=\"#ff0000\""))
        assertTrue(xml.contains("fill-rule=\"evenodd\""))
        assertTrue(xml.contains("M0 0L2 0L2 2L0 2Z"))
        assertFalse(xml.contains("<image"))
    }

    @Test fun dxfUnitsOrientationAndHoles() {
        val result = Dxf.render(scene(),ExportOptions(setOf("ink_ff0000"),40.0))
        val pairs = result.trim().lines().chunked(2).map { it[0] to it[1] }
        assertTrue(("1" to "AC1018") in pairs)
        assertEquals("70" to "4",pairs[pairs.indexOf("9" to "\$INSUNITS")+1])
        assertTrue(("420" to "16711680") in pairs)
        assertFalse(result.contains("ink_000000"))
        val entity = pairs.drop(pairs.indexOf("0" to "LWPOLYLINE"))
        assertTrue(("8" to "ink_ff0000") in entity)
        assertTrue(("90" to "4") in entity && ("70" to "1") in entity)
        assertEquals(listOf("20","20","10","10"),entity.filter { it.first == "20" }.map { it.second })
        assertEquals("0" to "EOF",entity.last())
        val donut = convert(7,7) { x,y -> if (x in 2..4 && y in 2..4) 0 else red }
        val contours = Dxf.render(donut).split("LWPOLYLINE").drop(1)
        assertEquals(2,contours.size)
        assertTrue(contours.all { it.contains("70\r\n1\r\n") && it.contains("8\r\nink_ff0000") })
    }

    @Test fun neverOverwrite() {
        val file = Files.createTempFile("test",".svg")
        try {
            assertFailsWith<FileAlreadyExistsException> { Svg.writeNew(file,scene()) }
            assertEquals(0L,Files.size(file))
        } finally { Files.delete(file) }
    }
}
