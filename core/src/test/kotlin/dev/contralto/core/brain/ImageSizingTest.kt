package dev.contralto.core.brain

import dev.contralto.core.brain.ImageSizing.Mode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ImageSizingTest {
    private fun short(w: Int, h: Int, long: Int) = (minOf(w, h) * long.toDouble() / maxOf(w, h)).toInt()

    @Test fun unfoldedIsUnchanged() {
        assertEquals(512, ImageSizing.longEdge(1856, 2160, 512, Mode.AREA))
        assertEquals(768, ImageSizing.longEdge(1856, 2160, 768, Mode.AREA))
        assertEquals(512, ImageSizing.longEdge(968, 2376, 512, Mode.EDGE))
    }

    @Test fun narrowScreensGetTheSamePixels() {
        val long = ImageSizing.longEdge(968, 2376, 512, Mode.AREA)
        assertTrue(long in 740..750, "$long")
        val px = long.toDouble() * short(968, 2376, long)
        assertTrue(px in 215_000.0..230_000.0, "$px")
        assertTrue(short(968, 2376, long) >= 300)
    }

    @Test fun neverUpscales() {
        assertEquals(400, ImageSizing.longEdge(300, 400, 512, Mode.AREA))
    }
}
