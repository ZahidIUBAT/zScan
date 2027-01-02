package com.zahid.scan

import kotlin.math.abs

/**
 * A point in normalized image coordinates: (0, 0) is the top-left corner of the
 * image, (1, 1) the bottom-right. Resolution-independent, so a quad detected on
 * a 640px analysis frame, a 3000px capture and in the crop editor all mean the
 * same thing. Pure Kotlin (no Android/OpenCV types) so it is unit-testable.
 */
data class Pt(val x: Float, val y: Float) {
    operator fun times(scalar: Float): Pt = Pt(x * scalar, y * scalar)
    operator fun minus(other: Pt): Pt = Pt(x - other.x, y - other.y)
    operator fun plus(other: Pt): Pt = Pt(x + other.x, y + other.y)
    fun clamped(margin: Float = 0f): Pt = Pt(x.coerceIn(margin, 1f - margin), y.coerceIn(margin, 1f - margin))
}

/**
 * The four corners of a document quad, in reading order:
 * [tl] top-left, [tr] top-right, [br] bottom-right, [bl] bottom-left.
 */
data class QuadNorm(val tl: Pt, val tr: Pt, val br: Pt, val bl: Pt) {

    fun corners(): List<Pt> = listOf(tl, tr, br, bl)

    /** Shoelace area of the quad, as a fraction of the full image (0..1). */
    fun areaRatio(): Float {
        val p = corners()
        var sum = 0f
        for (i in p.indices) {
            val a = p[i]
            val b = p[(i + 1) % p.size]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2f
    }

    /** Width/height of the quad in normalized space (rough, pre-warp). */
    fun aspectRatio(): Float {
        val w = (dist(tl, tr) + dist(bl, br)) / 2f
        val h = (dist(tl, bl) + dist(tr, br)) / 2f
        return if (h <= 0f) 0f else w / h
    }

    /** Average distance between corresponding corners of two quads (0 = identical). */
    fun avgCornerDistance(other: QuadNorm): Float =
        (dist(tl, other.tl) + dist(tr, other.tr) + dist(br, other.br) + dist(bl, other.bl)) / 4f

    /** Linear interpolation towards [other]; used to smooth live detections. */
    fun lerp(other: QuadNorm, t: Float): QuadNorm = QuadNorm(
        tl = tl + (other.tl - tl) * t,
        tr = tr + (other.tr - tr) * t,
        br = br + (other.br - br) * t,
        bl = bl + (other.bl - bl) * t
    )

    fun clamped(margin: Float = 0f): QuadNorm = QuadNorm(
        tl.clamped(margin), tr.clamped(margin), br.clamped(margin), bl.clamped(margin)
    )

    /**
     * This quad after the image is rotated one quarter-turn clockwise. Point
     * transform in normalized coords is (x, y) -> (1 - y, x); corners are then
     * re-labelled, so the result is still in reading order for the rotated image.
     */
    fun rotatedQuarterCw(): QuadNorm =
        orderCorners(corners().map { Pt(1f - it.y, it.x) })

    fun toFloatArray(): FloatArray = floatArrayOf(tl.x, tl.y, tr.x, tr.y, br.x, br.y, bl.x, bl.y)

    companion object {

        /** The whole frame — "no crop". */
        fun full(): QuadNorm = QuadNorm(Pt(0f, 0f), Pt(1f, 0f), Pt(1f, 1f), Pt(0f, 1f))

        fun fromFloatArray(values: FloatArray): QuadNorm? {
            if (values.size < 8) return null
            return QuadNorm(
                Pt(values[0], values[1]), Pt(values[2], values[3]),
                Pt(values[4], values[5]), Pt(values[6], values[7])
            )
        }

        /** Orders 4 arbitrary points into reading order (TL, TR, BR, BL). */
        fun orderCorners(points: List<Pt>): QuadNorm {
            require(points.size == 4) { "need exactly 4 points, got ${points.size}" }
            val bySum = points.sortedBy { it.x + it.y }
            val byDiff = points.sortedBy { it.x - it.y }
            // smallest sum = TL, largest sum = BR, largest diff (x-y) = TR, smallest = BL
            return QuadNorm(
                tl = bySum.first(),
                tr = byDiff.last(),
                br = bySum.last(),
                bl = byDiff.first()
            )
        }

        private fun dist(a: Pt, b: Pt): Float {
            val dx = a.x - b.x
            val dy = a.y - b.y
            return kotlin.math.sqrt(dx * dx + dy * dy)
        }
    }
}
