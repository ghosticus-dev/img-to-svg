package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.*
import kotlin.test.*

class TestAdaptive {
    @Test fun degradedBadgeKeepsLetteringAndDetachedAccent() {
        val target = render(artwork(64,false),64)
        val jpeg = ByteArrayOutputStream().apply { ImageIO.write(target,"jpg",this) }
        val inputs = listOf(ImageIO.read(jpeg.toByteArray().inputStream()),render(render(target,42),64))
        inputs.forEachIndexed { index, input ->
            val raster = Raster(Metadata(RasterSize(64,64),if (index == 0) "image/jpeg" else "image/png"),
                input.getRGB(0,0,64,64,null,0,64))
            val snapshot = Converter().convert(raster,Preset.BALANCED.settings().copy(minPixels = 1)).original
            val rings = snapshot.layers.flatMap { it.rings }
            assertTrue(rings.count { !it.hole } in 10..14)
            assertEquals(1,rings.count { it.hole })
            fun covered(x: Int, y: Int) = snapshot.layers.any { it.mask[y*64+x] }
            assertTrue((54..57).any { covered(it,9) })
            assertTrue((52..54).any { covered(it,51) })
            assertTrue((52..54).any { covered(it,56) })
            assertTrue((6..40).all { x -> (54..56).any { covered(x,it) } })
        }
    }

    @Test fun distinguishesBlockSeamsFromScatteredNoise() {
        fun sample(pixel: (Int) -> Int) = profile(Raster(Metadata(RasterSize(64,64)),
            IntArray(4096) { -0x1000000 or pixel(it) }))
        assertEquals(RasterProfile(true,false,false),sample { 0 })
        assertTrue(sample { (it/8%2)*10 }.compressed)
        assertTrue(sample { (it%2)*6 }.noisy)
    }

    @Test fun sharedCircleUsesFourReversibleCubics() {
        val pixels = IntArray(128*128) {
            if (hypot(it%128-63.5,it/128-63.5) < 45) -1 else -0x1000000
        }
        val snapshot = Converter().convert(Raster(Metadata(RasterSize(128,128)),pixels),
            Preset.BALANCED.settings().copy(background = Background.PRESERVE)).original
        val rings = snapshot.layers.flatMap { it.rings }
        val hole = rings.single { it.hole }
        assertEquals(4,hole.anchorCount)
        val disk = rings.single { !it.hole && it.segments.first().c1 != null }
        assertTrue(hole.segments.all { it.reversed() in disk.segments })
        assertTrue(Dxf.render(snapshot,ExportOptions(singlePass = true)).contains("LWPOLYLINE"))
    }

    @Test fun coverageReversesWithTheCrack() {
        val edge = EdgeSamples(Raster(Metadata(RasterSize(2,1)),intArrayOf(-0x1000000,0x40000000)),
            byteArrayOf(1,0),listOf(0),null)
        val a = Vec(1.0,0.0)
        val b = Vec(1.0,1.0)
        assertEquals(64.0/255,edge.shift(a,b).x,1e-6)
        assertEquals(edge.shift(a,b),edge.shift(b,a))
    }

    @Test fun arcAndCircleHaveBoundedRadialError() {
        val points = (0..128).map { Vec(cos(it*PI/64),sin(it*PI/64))*22.0 }
        for (closed in listOf(true,false)) {
            val sample = if (closed) points else points.take(33)
            val segments = assertNotNull(circularFit(sample,closed,.8))
            assertEquals(if (closed) 4 else 1,segments.size)
            for (s in segments) for (i in 0..100) assertTrue(abs(s.at(i/100.0).length()-22) < .01)
        }
        assertNull(circularFit(points.map { Vec(it.x*1.2,it.y) },true,.8))
    }

    @Test fun cleanupRespectsTheSourceAndMinimumArea() {
        val pixels = IntArray(400) { 0xff101010.toInt() }
        val patch = (8..10).flatMap { y -> (8..10).map { x -> 20*y+x } }
        for (i in patch) pixels[i] = 0xff282828.toInt()
        val image = Raster(Metadata(RasterSize(20,20)),pixels)
        fun retained(minimum: Int): Int {
            val labels = IntArray(400)
            for (i in patch) labels[i] = 1
            refine(labels,20,IntArray(400),listOf(0x101010,0x484848),
                Preset.BALANCED.settings().copy(minPixels = minimum),image,profile(image),null)
            return labels.count { it == 1 }
        }
        assertEquals(9,retained(2))
        assertEquals(0,retained(10))
    }

    @Test fun thinLetterDotAndCounterSurviveAtEveryScale() {
        for (n in listOf(64,128,256,512,1024)) {
            val data = IntArray(n*n)
            for (x in 5..15) for (y in 5..20) {
                if (x == 5 || x == 15 || y == 5 || y == 20) data[y*n+x] = -1
            }
            data[7*n+22] = 0xffff3300.toInt()
            for (y in 10..20) data[y*n+22] = 0xffff3300.toInt()
            val raster = Raster(Metadata(RasterSize(n,n)),data)
            val result = Converter().convert(raster,Preset.CLEAN.settings().copy(minPixels = 1)).original
            assertEquals(2,result.layers.size)
            assertEquals(1,result.layers.sumOf { layer -> layer.rings.count { it.hole } })
            assertEquals(2,result.layers.single { it.rgb == 0xff3300 }.components)
            // Before Phase IV the threshold spared isolated artwork. It now applies to every region.
            val filtered = Converter().convert(raster,Preset.CLEAN.settings().copy(minPixels = 12)).original
            assertTrue(filtered.layers.none { it.rgb == 0xff3300 })
        }
    }
}
