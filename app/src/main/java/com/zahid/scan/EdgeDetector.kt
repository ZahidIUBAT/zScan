package com.zahid.scan

import android.graphics.Bitmap
import android.util.Log
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs

/**
 * Document-quadrilateral detection, shared by the live viewfinder (small gray
 * analysis frames) and the still-capture path (downscaled photo). The algorithm
 * is the classic contour pipeline, hardened with several fallbacks:
 *
 *  1. CLAHE-normalized grayscale -> Canny edges -> dilate
 *  2. external contours, largest first; for each, sweep polygon-approximation
 *     tolerances until a convex 4-point quad appears, then score it
 *  3. fallback: convex hull of the largest contour, then an Otsu-threshold pass
 *  4. surviving corners are refined to sub-pixel accuracy (cornerSubPix)
 *
 * Results are normalized quads (see [QuadNorm]); callers convert to pixels of
 * whatever bitmap they warp. All Mats created here are released before return.
 */
object EdgeDetector {

    private const val TAG = "zScan/EdgeDetector"

    /** Minimum fraction of the frame a candidate quad must cover. */
    private const val MIN_AREA_RATIO = 0.10f

    /** Detection works best near ~1 MP; larger inputs are downscaled first. */
    private const val DETECT_MAX_DIM = 1400

    /**
     * Detects the document quad in a bitmap (any size/format OpenCV reads).
     * The bitmap is downscaled to at most [DETECT_MAX_DIM] px per side for
     * detection speed; the returned quad is resolution-independent.
     */
    fun detectInBitmap(bitmap: Bitmap): QuadNorm? {
        if (!ImageEnhancer.isOpenCvReady()) return null
        return runCatching {
            val src = Mat()
            org.opencv.android.Utils.bitmapToMat(bitmap, src)
            val gray = Mat()
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
            src.release()
            val scale = DETECT_MAX_DIM.toFloat() / maxOf(gray.cols(), gray.rows()).coerceAtLeast(1)
            val working = if (scale < 1f) {
                val resized = Mat()
                Imgproc.resize(gray, resized, Size(gray.cols() * scale.toDouble(), gray.rows() * scale.toDouble()))
                gray.release()
                resized
            } else {
                gray
            }
            val quad = detectInGray(working)
            working.release()
            quad
        }.getOrElse {
            Log.w(TAG, "detectInBitmap failed: ${it.message}")
            null
        }
    }

    /**
     * Detects the document quad in a single-channel 8-bit grayscale Mat.
     * Takes ownership of nothing: the caller keeps/releases [gray] itself.
     * Returns null when no plausible paper quad is found.
     */
    fun detectInGray(gray: Mat): QuadNorm? {
        if (!ImageEnhancer.isOpenCvReady()) return null
        if (gray.empty() || gray.type() != CvType.CV_8UC1) return null
        return runCatching {
            val frameArea = (gray.cols().toDouble() * gray.rows().toDouble()).coerceAtLeast(1.0)

            val blurred = Mat()
            Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)
            val eq = Mat()
            Imgproc.createCLAHE(2.0, Size(8.0, 8.0)).apply(blurred, eq)

            var best: Pair<QuadNorm, Double>? = null

            // Pass 1: Canny edges.
            val edges = Mat()
            Imgproc.Canny(eq, edges, 50.0, 150.0)
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
            Imgproc.dilate(edges, edges, kernel)
            best = bestQuadFromContours(edges, frameArea, gray.cols(), gray.rows(), best)
            edges.release()

            // Pass 2 (fallback): Otsu threshold — paper is usually the bright region.
            if (best == null) {
                val thresh = Mat()
                Imgproc.threshold(eq, thresh, 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)
                best = bestQuadFromContours(thresh, frameArea, gray.cols(), gray.rows(), best)
                thresh.release()
            }

            // Sub-pixel refinement of the winning corners on the equalized gray.
            val result = best?.let { (quad, _) ->
                refineCorners(eq, quad, gray.cols(), gray.rows()) ?: quad
            }
            blurred.release()
            eq.release()
            result
        }.getOrElse {
            Log.w(TAG, "detectInGray failed: ${it.message}")
            null
        }
    }

    /** Scans contours in [source] (an edge or binary image) for the best-scoring quad. */
    private fun bestQuadFromContours(
        source: Mat,
        frameArea: Double,
        cols: Int,
        rows: Int,
        currentBest: Pair<QuadNorm, Double>?
    ): Pair<QuadNorm, Double>? {
        var best = currentBest
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(source, contours, Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        try {
            val byArea = contours.sortedByDescending { Imgproc.contourArea(it) }.take(10)
            for (contour in byArea) {
                val contourArea = Imgproc.contourArea(contour)
                if (contourArea < frameArea * MIN_AREA_RATIO) continue

                val contour2f = MatOfPoint2f(*contour.toArray())
                val peri = Imgproc.arcLength(contour2f, true)

                // Sweep approximation tolerance: tight epsilons keep real corners,
                // loose ones simplify noisy contours into quads.
                var candidate: List<Point>? = null
                for (epsFactor in doubleArrayOf(0.01, 0.015, 0.02, 0.025, 0.03, 0.04)) {
                    val approx = MatOfPoint2f()
                    Imgproc.approxPolyDP(contour2f, approx, epsFactor * peri, true)
                    val pts = approx.toArray()
                    approx.release()
                    if (pts.size == 4 && Imgproc.isContourConvex(MatOfPoint(*pts))) {
                        candidate = pts.toList()
                        break
                    }
                }
                if (candidate == null) {
                    // Convex-hull fallback for this contour.
                    val hull = MatOfInt()
                    Imgproc.convexHull(contour, hull)
                    val hullIdx = hull.toArray()
                    if (hullIdx.size >= 4) {
                        val pts = contour.toArray()
                        val hullPts = hullIdx.map { pts[it] }.toTypedArray()
                        val hullMat = MatOfPoint2f(*hullPts)
                        val approx = MatOfPoint2f()
                        Imgproc.approxPolyDP(hullMat, approx, 0.02 * Imgproc.arcLength(hullMat, true), true)
                        val approxPts = approx.toArray()
                        approx.release(); hullMat.release()
                        if (approxPts.size == 4 && Imgproc.isContourConvex(MatOfPoint(*approxPts))) {
                            candidate = approxPts.toList()
                        }
                    }
                    hull.release()
                }
                contour2f.release()
                if (candidate == null) continue

                val quad = toNormalizedQuad(candidate, cols, rows) ?: continue
                // Score: covered area, discounted by how un-paper-like the aspect is.
                // (A4/Letter are portrait ~0.71 or landscape ~1.41; allow generous range.)
                val aspect = quad.aspectRatio()
                val aspectPenalty = when {
                    aspect in 0.45f..2.2f -> 1.0
                    aspect in 0.3f..3.3f -> 0.8
                    else -> 0.5
                }
                val score = quad.areaRatio() * aspectPenalty
                if (best == null || score > best.second) {
                    best = quad to score.toDouble()
                }
            }
        } finally {
            contours.forEach { it.release() }
        }
        return best
    }

    /** Converts pixel corners to a normalized quad, or null if implausible. */
    private fun toNormalizedQuad(points: List<Point>, cols: Int, rows: Int): QuadNorm? {
        if (points.size != 4 || cols <= 0 || rows <= 0) return null
        val norm = points.map { Pt((it.x / cols).toFloat(), (it.y / rows).toFloat()) }
        val quad = QuadNorm.orderCorners(norm)
        if (quad.areaRatio() < MIN_AREA_RATIO) return null
        // Each side must span a reasonable part of the frame.
        val p = quad.corners()
        for (i in p.indices) {
            val a = p[i]; val b = p[(i + 1) % p.size]
            val len = kotlin.math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())
            if (len < 0.08) return null
        }
        if (abs(quad.aspectRatio()) < 0.15f) return null
        return quad.clamped()
    }

    /** Refines corners to sub-pixel positions; returns null (keep original) on any problem. */
    private fun refineCorners(gray: Mat, quad: QuadNorm, cols: Int, rows: Int): QuadNorm? = runCatching {
        val corners = MatOfPoint2f(
            Point(quad.tl.x * cols.toDouble(), quad.tl.y * rows.toDouble()),
            Point(quad.tr.x * cols.toDouble(), quad.tr.y * rows.toDouble()),
            Point(quad.br.x * cols.toDouble(), quad.br.y * rows.toDouble()),
            Point(quad.bl.x * cols.toDouble(), quad.bl.y * rows.toDouble())
        )
        val criteria = org.opencv.core.TermCriteria(
            org.opencv.core.TermCriteria.COUNT or org.opencv.core.TermCriteria.EPS, 30, 0.01
        )
        Imgproc.cornerSubPix(gray, corners, Size(10.0, 10.0), Size(-1.0, -1.0), criteria)
        val refined = corners.toArray().map { Pt((it.x / cols).toFloat(), (it.y / rows).toFloat()) }
        corners.release()
        if (refined.size == 4) QuadNorm.orderCorners(refined).clamped() else null
    }.getOrNull()
}
