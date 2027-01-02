package com.zahid.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-geometry tests for the normalized quad used by detection + crop editor. */
class QuadGeometryTest {

    private val square = QuadNorm(Pt(0.1f, 0.1f), Pt(0.9f, 0.1f), Pt(0.9f, 0.9f), Pt(0.1f, 0.9f))

    @Test
    fun `orderCorners labels arbitrary points in reading order`() {
        val shuffled = listOf(Pt(0.9f, 0.9f), Pt(0.1f, 0.9f), Pt(0.9f, 0.1f), Pt(0.1f, 0.1f))
        assertEquals(square, QuadNorm.orderCorners(shuffled))
    }

    @Test
    fun `areaRatio of a known quad`() {
        // 0.8 x 0.8 of the frame
        assertEquals(0.64f, square.areaRatio(), 0.001f)
        assertEquals(1f, QuadNorm.full().areaRatio(), 0.001f)
    }

    @Test
    fun `aspectRatio of portrait A4-like quad`() {
        val a4 = QuadNorm(Pt(0.2f, 0.1f), Pt(0.8f, 0.1f), Pt(0.8f, 0.9f), Pt(0.2f, 0.9f))
        // width 0.6 (of image width), height 0.8 (of image height) -> 0.75 in normalized space
        assertEquals(0.75f, a4.aspectRatio(), 0.001f)
    }

    @Test
    fun `four quarter-turns return the original quad`() {
        var q = QuadNorm(Pt(0.12f, 0.08f), Pt(0.85f, 0.2f), Pt(0.78f, 0.88f), Pt(0.18f, 0.72f))
        val original = q
        repeat(4) { q = q.rotatedQuarterCw() }
        // (x,y) -> (1-y,x) repeated is the identity up to float rounding.
        assertQuadEquals(original, q)
    }

    @Test
    fun `one quarter-turn maps corners to the rotated frame`() {
        val rotated = square.rotatedQuarterCw()
        // Rotating the 0.1..0.9 square CW keeps the same square (symmetric case):
        assertQuadEquals(square, rotated)
        // And a full-frame quad stays full-frame.
        assertEquals(QuadNorm.full(), QuadNorm.full().rotatedQuarterCw())
    }

    @Test
    fun `lerp moves halfway and clamped respects margins`() {
        val target = QuadNorm.full()
        val half = square.lerp(target, 0.5f)
        assertEquals(0.05f, half.tl.x, 0.001f)
        assertEquals(0.05f, half.tl.y, 0.001f)
        val clamped = half.clamped(0.1f)
        assertTrue(clamped.tl.x >= 0.1f && clamped.tl.y >= 0.1f)
        assertTrue(clamped.br.x <= 0.9f && clamped.br.y <= 0.9f)
    }

    @Test
    fun `avgCornerDistance is zero for identical quads and positive after a shift`() {
        assertEquals(0f, square.avgCornerDistance(square), 0.001f)
        val shifted = square.copy(tl = Pt(0.2f, 0.1f), tr = Pt(1.0f, 0.1f), br = Pt(1.0f, 0.9f), bl = Pt(0.2f, 0.9f))
        assertTrue(shifted.avgCornerDistance(square) > 0.09f)
    }

    @Test
    fun `float array round trip`() {
        val values = square.toFloatArray()
        assertEquals(square, QuadNorm.fromFloatArray(values))
        assertEquals(null, QuadNorm.fromFloatArray(floatArrayOf(1f, 2f)))
    }

    private fun assertQuadEquals(expected: QuadNorm, actual: QuadNorm) {
        assertTrue(
            "avg corner distance ${expected.avgCornerDistance(actual)} exceeds tolerance",
            expected.avgCornerDistance(actual) < 0.001f
        )
    }
}
