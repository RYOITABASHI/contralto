package dev.contralto.core.rules

/**
 * A picture as the mean brightness (0-255) of [SIDE] x [SIDE] fields, to see that a drawn thing (a game, a canvas, a web
 * page) moved when no text or button did. A clock or a blinking cursor is too small to count.
 */
object Look {
    const val SIDE = 24
    private const val DIFF = 14
    /** The status bar. */
    private const val SKIP_ROWS = 1

    /** [pixel] gives the ARGB of a point of a [w] x [h] picture. Null when it is too small. */
    fun of(w: Int, h: Int, pixel: (Int, Int) -> Int): List<Int>? {
        if (w < SIDE * SAMPLES || h < SIDE * SAMPLES) return null
        return List(SIDE * SIDE) { i ->
            var sum = 0
            for (sy in 0 until SAMPLES) for (sx in 0 until SAMPLES) {
                val x = ((i % SIDE) * SAMPLES + sx) * w / (SIDE * SAMPLES)
                val y = ((i / SIDE) * SAMPLES + sy) * h / (SIDE * SAMPLES)
                val c = pixel(x, y)
                sum += ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10
            }
            sum / (SAMPLES * SAMPLES)
        }
    }

    /** Unknown counts as the same: then only the nodes decide, as before. */
    fun same(a: List<Int>?, b: List<Int>?): Boolean {
        if (a == null || b == null || a.size != b.size) return true
        return (SKIP_ROWS * SIDE until a.size).none { kotlin.math.abs(a[it] - b[it]) > DIFF }
    }

    private const val SAMPLES = 6
}
