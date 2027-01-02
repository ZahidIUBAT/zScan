package com.zahid.scan

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

/** One page size option for the generated PDF (PostScript points: 1/72 inch). */
enum class PdfPageSize(val label: String, val widthPt: Int, val heightPt: Int) {
    A4("A4", 595, 842),
    LETTER("Letter", 612, 792)
}

object PdfCreator {

    private const val TAG = "zScan/PdfCreator"
    private const val MAX_OCR_WORDS_PER_PAGE = 2000

    /**
     * Builds a multi-page PDF from the given page images and publishes it to
     * Downloads/zScan on Android 10+, or to app-specific Documents on older versions.
     * Returns the Uri of the finished PDF, or null on failure.
     *
     * With [ocr] enabled, each page is also run through [OcrEngine] and its
     * words are drawn as an (effectively invisible) text layer over the page
     * image, making the PDF searchable/selectable. OCR is best-effort: a page
     * whose recognition fails simply gets no text layer. Must be called from a
     * background thread — recognition takes seconds per page.
     */
    fun create(
        context: Context,
        pageFiles: List<File>,
        pageSize: PdfPageSize = PdfPageSize.A4,
        quality: Int = 85,
        ocr: Boolean = false,
        docTitle: String? = null,
        pdfA: Boolean = false
    ): Uri? {
        if (pageFiles.isEmpty()) return null
        val document = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.color = Color.WHITE

        try {
            pageFiles.forEachIndexed { index, file ->
                val bitmap = ImageEnhancer.loadScaled(file, 2200) ?: return@forEachIndexed
                val pageInfo = PdfDocument.PageInfo.Builder(pageSize.widthPt, pageSize.heightPt, index + 1).create()
                val page = document.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                val margin = 0f
                val availableW = pageSize.widthPt - 2 * margin
                val availableH = pageSize.heightPt - 2 * margin
                val scale = min(availableW / bitmap.width, availableH / bitmap.height)
                val drawW = bitmap.width * scale
                val drawH = bitmap.height * scale
                val left = (pageSize.widthPt - drawW) / 2f
                val top = (pageSize.heightPt - drawH) / 2f
                canvas.drawBitmap(
                    bitmap,
                    null,
                    android.graphics.RectF(left, top, left + drawW, top + drawH),
                    paint
                )
                if (ocr) {
                    val words = OcrEngine.recognize(context, bitmap)
                    drawTextLayer(canvas, words, left, top, scale)
                }
                document.finishPage(page)
                bitmap.recycle()
            }

            val safeTitle = docTitle?.replace(Regex("[^A-Za-z0-9 _-]"), "")?.trim()?.take(40)?.replace(' ', '_')
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val name = if (!safeTitle.isNullOrBlank()) "zScan_${safeTitle}_$stamp.pdf" else "zScan_$stamp.pdf"
            if (pdfA) {
                // Buffer the document, upgrade it to PDF/A-1b with an appended
                // incremental update (XMP + Info + sRGB OutputIntent), then
                // publish. If the upgrade fails for any reason, fall back to
                // the plain PDF bytes — a valid PDF beats no PDF.
                val baos = ByteArrayOutputStream()
                document.writeTo(baos)
                val plainBytes = baos.toByteArray()
                val upgraded = runCatching {
                    PdfAWriter.upgrade(
                        plainBytes,
                        docTitle ?: "zScan document",
                        System.currentTimeMillis(),
                        PdfAWriter.SRGB_ICC_PROFILE
                    )
                }.onFailure { Log.w(TAG, "PDF/A upgrade failed; writing plain PDF", it) }.getOrNull()
                    ?: plainBytes
                return writePdf(context, name) { it.write(upgraded) }
            }
            return writePdf(context, name) { document.writeTo(it) }
        } catch (t: Throwable) {
            return null
        } finally {
            document.close()
        }
    }

    /**
     * Draws recognized words over the page image at their OCR positions, in
     * near-transparent white (alpha 1): invisible to the eye, but emitted by
     * PdfDocument as real text, so the PDF stays searchable and copyable.
     * [originX]/[originY]/[scale] map bitmap pixels to PDF points — the same
     * transform used to draw the bitmap.
     */
    private fun drawTextLayer(
        canvas: Canvas,
        words: List<OcrEngine.Word>,
        originX: Float,
        originY: Float,
        scale: Float
    ) {
        if (words.isEmpty()) return
        val textPaint = Paint().apply {
            color = Color.WHITE
            alpha = 1 // effectively invisible, still emitted as PDF text
            typeface = Typeface.DEFAULT
            isAntiAlias = false
        }
        for (word in words.take(MAX_OCR_WORDS_PER_PAGE)) {
            val heightPt = (word.bottom - word.top) * scale
            if (heightPt < 2f) continue
            textPaint.textSize = heightPt * 0.92f
            val x = originX + word.left * scale
            val baseline = originY + word.bottom * scale
            runCatching { canvas.drawText(word.text, x, baseline, textPaint) }
        }
    }

    private fun writePdf(context: Context, name: String, writer: (OutputStream) -> Unit): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/zScan")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use(writer) ?: return null
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        }
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir, "zScan")
        dir.mkdirs()
        val file = File(dir, name)
        file.outputStream().use(writer)
        return Uri.fromFile(file)
    }

    /**
     * Copies rendered page JPEGs into Pictures/zScan (MediaStore on API 29+,
     * app-specific external Pictures below that). Returns how many were saved.
     */
    fun exportJpgs(context: Context, pageFiles: List<File>, docTitle: String? = null): Int {
        if (pageFiles.isEmpty()) return 0
        val safeTitle = docTitle?.replace(Regex("[^A-Za-z0-9 _-]"), "")?.trim()?.take(40)?.replace(' ', '_')
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val prefix = if (!safeTitle.isNullOrBlank()) "zScan_${safeTitle}_$stamp" else "zScan_$stamp"
        var saved = 0
        pageFiles.forEachIndexed { index, file ->
            if (!file.isFile) return@forEachIndexed
            val name = "${prefix}_p${index + 1}.jpg"
            val ok = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/zScan")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: return@runCatching false
                    val written = resolver.openOutputStream(uri)?.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    } ?: 0
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    written > 0
                } else {
                    val dir = File(
                        context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
                        "zScan"
                    )
                    dir.mkdirs()
                    file.copyTo(File(dir, name), overwrite = true)
                    true
                }
            }.getOrDefault(false)
            if (ok) saved++
        }
        return saved
    }

    /** Convenience for reading a page back into a bitmap for previews/thumbnails. */
    fun previewBitmap(file: File, maxDimension: Int = 600): Bitmap? =
        ImageEnhancer.loadScaled(file, maxDimension)
}
