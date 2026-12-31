package com.zahid.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot
import kotlin.math.max

/** Output look of a scanned page. */
enum class EnhanceMode { ORIGINAL, ENHANCED, BLACK_AND_WHITE }

/**
 * On-device image processing for scanned pages:
 *  - finds the document quad (Canny + contours + polygon approximation)
 *  - perspective-corrects it (warpPerspective)
 *  - applies enhancement / B&W thresholding
 *
 * Everything degrades gracefully: if OpenCV cannot load or no document is found,
 * the original (optionally contrast-boosted) bitmap is returned.
 */
object ImageEnhancer {

    private const val TAG = "zScan/ImageEnhancer"
    private var openCvReady: Boolean? = null

    fun isOpenCvReady(): Boolean {
        openCvReady?.let { return it }
        val ok = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
        if (!ok) Log.w(TAG, "OpenCV failed to load; falling back to plain bitmap processing")
        openCvReady = ok
        return ok
    }

    private fun dist(a: Point, b: Point): Double =
        hypot(a.x - b.x, a.y - b.y)

    fun loadScaled(file: java.io.File, maxDimension: Int = 2400): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxDimension) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }.getOrNull()
    }

    fun process(bitmap: Bitmap, mode: EnhanceMode): Bitmap {
        if (!isOpenCvReady()) return simpleContrast(bitmap, mode)
        return runCatching { processWithOpenCv(bitmap, mode) }
            .getOrElse {
                Log.w(TAG, "OpenCV processing failed: ${it.message}")
                simpleContrast(bitmap, mode)
            }
    }

    private fun processWithOpenCv(bitmap: Bitmap, mode: EnhanceMode): Bitmap {
        val src = Mat()
        Utils.bitmapToMat(bitmap, src)

        val gray = Mat()
        Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)

        val blurred = Mat()
        Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)

        val edges = Mat()
        Imgproc.Canny(blurred, edges, 75.0, 200.0)
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        Imgproc.dilate(edges, edges, kernel)

        val quad = findLargestQuad(edges)

        val warped = if (quad != null) warp(src, quad) else src.clone()
        gray.release(); blurred.release(); edges.release()

        val output = when (mode) {
            EnhanceMode.ORIGINAL -> warped
            EnhanceMode.ENHANCED -> enhance(warped, binarize = false)
            EnhanceMode.BLACK_AND_WHITE -> enhance(warped, binarize = true)
        }

        val outBitmap = Bitmap.createBitmap(output.cols(), output.rows(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(output, outBitmap)
        src.release(); warped.release(); if (output !== warped) output.release()
        return outBitmap
    }

    /** Returns the 4 corners of the largest plausible document quad, in reading order. */
    private fun findLargestQuad(edges: Mat): List<Point>? {
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(
            edges, contours, Mat(),
            Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE
        )
        val imageArea = edges.rows().toDouble() * edges.cols().toDouble()
        var best: List<Point>? = null
        var bestArea = imageArea * 0.15 // ignore anything under 15% of the frame

        for (contour in contours) {
            val area = Imgproc.contourArea(contour)
            if (area <= bestArea) continue
            val curve = MatOfPoint2f(*contour.toArray())
            val approx = MatOfPoint2f()
            val peri = Imgproc.arcLength(curve, true)
            Imgproc.approxPolyDP(curve, approx, 0.02 * peri, true)
            val pts = approx.toArray()
            if (pts.size == 4 && Imgproc.isContourConvex(MatOfPoint(*pts))) {
                best = orderCorners(pts.toList())
                bestArea = area
            }
            curve.release(); approx.release()
        }
        contours.forEach { it.release() }
        return best
    }

    private fun orderCorners(pts: List<Point>): List<Point> {
        val sum = pts.sortedBy { it.x + it.y }
        val diff = pts.sortedBy { it.x - it.y }
        // topLeft, topRight, bottomRight, bottomLeft
        return listOf(sum.first(), diff.last(), sum.last(), diff.first())
    }

    private fun warp(src: Mat, quad: List<Point>): Mat {
        val topLeft = quad[0]; val topRight = quad[1]
        val bottomRight = quad[2]; val bottomLeft = quad[3]
        val width = max(dist(topLeft, topRight), dist(bottomLeft, bottomRight)).toInt()
        val height = max(dist(topLeft, bottomLeft), dist(topRight, bottomRight)).toInt()
        if (width < 50 || height < 50) return src.clone()

        val srcPts = MatOfPoint2f(topLeft, topRight, bottomRight, bottomLeft)
        val dstPts = MatOfPoint2f(
            Point(0.0, 0.0),
            Point(width - 1.0, 0.0),
            Point(width - 1.0, height - 1.0),
            Point(0.0, height - 1.0)
        )
        val transform = Imgproc.getPerspectiveTransform(srcPts, dstPts)
        val out = Mat()
        Imgproc.warpPerspective(src, out, transform, Size(width.toDouble(), height.toDouble()))
        srcPts.release(); dstPts.release(); transform.release()
        return out
    }

    /** Light contrast/shadow cleanup; optional adaptive binarization for crisp text. */
    private fun enhance(input: Mat, binarize: Boolean): Mat {
        val out = Mat()
        if (binarize) {
            Imgproc.cvtColor(input, out, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.adaptiveThreshold(
                out, out, 255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                25, 12.0
            )
            return out
        }
        Imgproc.cvtColor(input, out, Imgproc.COLOR_RGBA2RGB)
        // Local contrast stretching via CLAHE on the luminance channel.
        val lab = Mat()
        Imgproc.cvtColor(out, lab, Imgproc.COLOR_RGB2Lab)
        val channels = ArrayList<Mat>()
        Core.split(lab, channels)
        val clahe = Imgproc.createCLAHE(2.0, Size(8.0, 8.0))
        val l = Mat()
        clahe.apply(channels[0], l)
        channels[0].release()
        Core.merge(listOf(l, channels[1], channels[2]), lab)
        Imgproc.cvtColor(lab, out, Imgproc.COLOR_Lab2RGB)
        l.release(); lab.release()
        return out
    }

    /** No-OpenCV fallback: mild grayscale + contrast so text is still readable. */
    private fun simpleContrast(bitmap: Bitmap, mode: EnhanceMode): Bitmap {
        if (mode == EnhanceMode.ORIGINAL) return bitmap
        val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val matrix = ColorMatrix()
        if (mode == EnhanceMode.BLACK_AND_WHITE) {
            matrix.setSaturation(0f)
            val contrast = 1.6f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        } else {
            val contrast = 1.25f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            matrix.set(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        return out
    }
}
