package dev.ghosticus.vectorlayers.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RasterSizeTest {
    @Test fun calculatesPixelCount() {
        assertEquals(307200L, RasterSize(640, 480).pixelCount)
    }

    @Test fun pixelCountDoesNotOverflowInt() {
        assertEquals(2_500_000_000L, RasterSize(50_000, 50_000).pixelCount)
    }

    @Test fun rejectsInvalidDimensions() {
        assertFailsWith<IllegalArgumentException> { RasterSize(0, 100) }
        assertFailsWith<IllegalArgumentException> { RasterSize(100, -1) }
    }
}
