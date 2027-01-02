package com.zahid.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Output look of a scanned page. */
enum class EnhanceMode { ORIGINAL, ENHANCED, BLACK_AND_WHITE, GRAYSCALE }

/**
 * On-device image processing for scanned pages.
 *
 * Quality pipeline (OpenCV path):
 *  1. perspective-warp the detected/edited quad ([render])
 *  2. brightness/contrast tone + unsharp-mask "details"
 *  3. per-filter finishing:
 *     - ORIGINAL: tone only, pixels otherwise untouched
 *     - ENHANCED: illumination flattening (morphological closing + divide, the
 *       classic shadow/highlight normalisation) on the Lab L channel, then
 *       CLAHE — evens out uneven lighting without touching colours much
 *     - GRAYSCALE: flattened + CLAHE luminance
 *     - BLACK_AND_WHITE: flattened luminance + adaptive Gaussian threshold
 *
 * Everything degrades gracefully: if OpenCV cannot load, [simpleContrast]
 * (ColorMatrix) is used instead and warp/detect are skipped.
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

    // ------------------------------------------------------------------ decode

    /**
     * Decodes [file] downscaled so the longest side is <= [maxDimension], with
     * EXIF orientation applied. (CameraX writes orientation into EXIF rather
     * than rotating pixels, and BitmapFactory ignores it — without this step
     * portrait scans come out sideways.)
     */
    fun loadScaled(file: java.io.File, maxDimension: Int = 2400): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxDimension) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }.getOrNull()
            ?: return null
        return applyExifOrientation(decoded, file)
    }

    private fun applyExifOrientation(bitmap: Bitmap, file: java.io.File): Bitmap {
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            else -> return bitmap
        }
        return runCatching {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        }.getOrDefault(bitmap)
    }

    /** Rotates [source] by [quarterTurns] * 90° clockwise. Returns [source] itself for 0. */
    fun rotateBitmap(source: Bitmap, quarterTurns: Int): Bitmap {
        val turns = ((quarterTurns % 4) + 4) % 4
        if (turns == 0) return source
        val matrix = Matrix().apply { postRotate(turns * 90f) }
        return runCatching {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }.getOrDefault(source)
    }

    // ------------------------------------------------------------------ detect

    /** Detects the document quad in [bitmap] (normalized coords), or null. */
    fun detectQuad(bitmap: Bitmap): QuadNorm? = EdgeDetector.detectInBitmap(bitmap)

    // ------------------------------------------------------------------ render

    /**
     * Renders a finished page from [source] (the raw, unwarped capture) and the
     * page [edits]: quarter-turn rotation, quad warp, tone, filter. Does not
     * recycle [source]; intermediate bitmaps are recycled internally.
     */
    fun render(source: Bitmap, edits: PageEdits): Bitmap {
        val rotated = rotateBitmap(source, edits.quarterTurns)
        val quad = edits.quad
        val warped: Bitmap = if (quad != null && isOpenCvReady()) {
            warpBitmap(rotated, quad)
        } else {
            rotated
        }
        var result = enhance(warped, edits)
        if (edits.strokes.isNotEmpty()) {
            val drawn = drawStrokes(result, edits.strokes)
            if (drawn !== result) result.recycle()
            result = drawn
        }
        if (warped !== rotated) warped.recycle()
        if (rotated !== source) rotated.recycle()
        return result
    }

    /**
     * Burns ink [strokes] (normalized to the rendered page) into a copy of
     * [source]. Signature = a black stroke; annotations = coloured ones.
     */
    private fun drawStrokes(source: Bitmap, strokes: List<InkStroke>): Bitmap {
        val out = if (source.isMutable) source else source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val minDim = min(out.width, out.height).coerceAtLeast(1).toFloat()
        for (stroke in strokes) {
            if (stroke.points.isEmpty()) continue
            paint.color = stroke.colorArgb
            paint.strokeWidth = (stroke.widthFrac * minDim).coerceAtLeast(1f)
            val path = android.graphics.Path()
            stroke.points.forEachIndexed { i, pt ->
                val x = pt.x * out.width
                val y = pt.y * out.height
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (stroke.points.size == 1) {
                val p = stroke.points[0]
                canvas.drawCircle(p.x * out.width, p.y * out.height, paint.strokeWidth / 2f, paint)
            } else {
                canvas.drawPath(path, paint)
            }
        }
        return out
    }

    /** Legacy one-shot path: detect + warp + enhance with defaults. */
    fun process(bitmap: Bitmap, mode: EnhanceMode): Bitmap =
        render(bitmap, PageEdits(quad = detectQuad(bitmap), filter = mode))

    /** Perspective-warps [source] to fill the frame from [quad]. Falls back to [source] on failure. */
    fun warpBitmap(source: Bitmap, quad: QuadNorm): Bitmap {
        if (!isOpenCvReady()) return source
        return runCatching {
            val src = Mat()
            Utils.bitmapToMat(source, src)

            val tl = Point(quad.tl.x * source.width.toDouble(), quad.tl.y * source.height.toDouble())
            val tr = Point(quad.tr.x * source.width.toDouble(), quad.tr.y * source.height.toDouble())
            val br = Point(quad.br.x * source.width.toDouble(), quad.br.y * source.height.toDouble())
            val bl = Point(quad.bl.x * source.width.toDouble(), quad.bl.y * source.height.toDouble())

            fun d(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
            val width = max(d(tl, tr), d(bl, br)).roundToInt()
            val height = max(d(tl, bl), d(tr, br)).roundToInt()
            if (width < 50 || height < 50) {
                src.release()
                return source
            }

            val srcPts = MatOfPoint2f(tl, tr, br, bl)
            val dstPts = MatOfPoint2f(
                Point(0.0, 0.0),
                Point(width - 1.0, 0.0),
                Point(width - 1.0, height - 1.0),
                Point(0.0, height - 1.0)
            )
            val transform = Imgproc.getPerspectiveTransform(srcPts, dstPts)
            val out = Mat()
            Imgproc.warpPerspective(src, out, transform, Size(width.toDouble(), height.toDouble()))
            srcPts.release(); dstPts.release(); transform.release(); src.release()

            val result = Bitmap.createBitmap(out.cols(), out.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(out, result)
            out.release()
            result
        }.getOrElse {
            Log.w(TAG, "warp failed: ${it.message}")
            source
        }
    }

    // ------------------------------------------------------------------ enhance

    fun enhance(bitmap: Bitmap, edits: PageEdits): Bitmap {
        if (!isOpenCvReady()) return simpleContrast(bitmap, edits)
        return runCatching { enhanceWithOpenCv(bitmap, edits) }
            .getOrElse {
                Log.w(TAG, "OpenCV enhance failed: ${it.message}")
                simpleContrast(bitmap, edits)
            }
    }

    private fun enhanceWithOpenCv(bitmap: Bitmap, edits: PageEdits): Bitmap {
        val src = Mat()
        Utils.bitmapToMat(bitmap, src) // RGBA

        // --- tone: brightness/contrast -------------------------------------
        val toned = Mat()
        if (edits.contrast != 1f || edits.brightness != 0) {
            Core.convertScaleAbs(src, toned, edits.contrast.toDouble(), edits.brightness.toDouble())
        } else {
            src.copyTo(toned)
        }
        src.release()

        // --- details: unsharp mask ------------------------------------------
        val sharpened = if (edits.details > 0) {
            val amount = (edits.details.coerceIn(0, 100) / 100.0) * 1.2
            val blurred = Mat()
            Imgproc.GaussianBlur(toned, blurred, Size(0.0, 0.0), 3.0)
            val sharp = Mat()
            Core.addWeighted(toned, 1.0 + amount, blurred, -amount, 0.0, sharp)
            blurred.release(); toned.release()
            sharp
        } else {
            toned
        }

        // --- per-filter finishing -------------------------------------------
        val out: Mat = when (edits.filter) {
            EnhanceMode.ORIGINAL -> sharpened
            EnhanceMode.ENHANCED -> flattenLab(sharpened)
            EnhanceMode.GRAYSCALE -> {
                val gray = Mat()
                Imgproc.cvtColor(sharpened, gray, Imgproc.COLOR_RGBA2GRAY)
                sharpened.release()
                val flat = flattenIllumination(gray)
                gray.release()
                val clahe = Mat()
                Imgproc.createCLAHE(1.5, Size(8.0, 8.0)).apply(flat, clahe)
                flat.release()
                clahe
            }
            EnhanceMode.BLACK_AND_WHITE -> {
                val gray = Mat()
                Imgproc.cvtColor(sharpened, gray, Imgproc.COLOR_RGBA2GRAY)
                sharpened.release()
                val flat = flattenIllumination(gray)
                gray.release()
                val outMat = Mat()
                val minDim = min(flat.cols(), flat.rows())
                var block = (minDim / 45).coerceIn(21, 81)
                if (block % 2 == 0) block += 1
                Imgproc.adaptiveThreshold(
                    flat, outMat, 255.0,
                    Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                    Imgproc.THRESH_BINARY,
                    block, 10.0
                )
                flat.release()
                outMat
            }
        }

        val outBitmap = Bitmap.createBitmap(out.cols(), out.rows(), Bitmap.Config.ARGB_8888)
        if (out.type() == CvType.CV_8UC4) {
            Utils.matToBitmap(out, outBitmap)
        } else if (out.type() == CvType.CV_8UC1) {
            Utils.matToBitmap(out, outBitmap)
        } else {
            val rgba = Mat()
            Imgproc.cvtColor(out, rgba, Imgproc.COLOR_RGB2RGBA)
            Utils.matToBitmap(rgba, outBitmap)
            rgba.release()
        }
        out.release()
        return outBitmap
    }

    /**
     * Illumination flattening on the Lab L channel, then CLAHE. Dividing L by a
     * heavily-blurred, morphologically-closed copy of itself removes shadows
     * and vignetting while keeping local text contrast.
     */
    private fun flattenLab(rgba: Mat): Mat {
        val rgb = Mat()
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        rgba.release()
        val lab = Mat()
        Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
        rgb.release()
        val channels = ArrayList<Mat>()
        Core.split(lab, channels)
        val flat = flattenIllumination(channels[0])
        val clahe = Mat()
        Imgproc.createCLAHE(2.0, Size(8.0, 8.0)).apply(flat, clahe)
        flat.release()
        Core.merge(listOf(clahe, channels[1], channels[2]), lab)
        clahe.release()
        channels.forEach { it.release() }
        val outRgb = Mat()
        Imgproc.cvtColor(lab, outRgb, Imgproc.COLOR_Lab2RGB)
        lab.release()
        return outRgb
    }

    /**
     * Divides a single-channel image by its estimated background illumination
     * (large-kernel morphological closing, then blur). Returns a new Mat.
     */
    private fun flattenIllumination(gray: Mat): Mat {
        val minDim = min(gray.cols(), gray.rows()).coerceAtLeast(32)
        var k = (minDim / 10).coerceIn(15, 151)
        if (k % 2 == 0) k += 1
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(k.toDouble(), k.toDouble()))
        val closed = Mat()
        Imgproc.morphologyEx(gray, closed, Imgproc.MORPH_CLOSE, kernel)
        val bg = Mat()
        Imgproc.GaussianBlur(closed, bg, Size(0.0, 0.0), k / 3.0)
        closed.release()
        val out = Mat()
        Core.divide(gray, bg, out, 255.0)
        bg.release()
        return out
    }

    /** No-OpenCV fallback: saturation/contrast/brightness via ColorMatrix. */
    private fun simpleContrast(bitmap: Bitmap, edits: PageEdits): Bitmap {
        val needsTone = edits.brightness != 0 || edits.contrast != 1f
        if (edits.filter == EnhanceMode.ORIGINAL && !needsTone) return bitmap
        val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val matrix = ColorMatrix()
        if (edits.filter == EnhanceMode.BLACK_AND_WHITE || edits.filter == EnhanceMode.GRAYSCALE) {
            matrix.setSaturation(0f)
        }
        val modeContrast = when (edits.filter) {
            EnhanceMode.BLACK_AND_WHITE -> 1.5f
            EnhanceMode.ENHANCED -> 1.15f
            else -> 1f
        }
        val contrast = edits.contrast * modeContrast
        val translate = (-0.5f * contrast + 0.5f) * 255f + edits.brightness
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
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        return out
    }
}
