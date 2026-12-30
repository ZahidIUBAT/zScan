package com.zahid.scan

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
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

    /**
     * Builds a multi-page PDF from the given page images and publishes it to
     * Downloads/zScan on Android 10+, or to app-specific Documents on older versions.
     * Returns the Uri of the finished PDF, or null on failure.
     */
    fun create(
        context: Context,
        pageFiles: List<File>,
        pageSize: PdfPageSize = PdfPageSize.A4,
        quality: Int = 85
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
                document.finishPage(page)
                bitmap.recycle()
            }

            val name = "zScan_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".pdf"
            return writePdf(context, document, name)
        } catch (t: Throwable) {
            return null
        } finally {
            document.close()
        }
    }

    private fun writePdf(context: Context, document: PdfDocument, name: String): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/zScan")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { document.writeTo(it) } ?: return null
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        }
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir, "zScan")
        dir.mkdirs()
        val file = File(dir, name)
        file.outputStream().use { document.writeTo(it) }
        return Uri.fromFile(file)
    }

    /** Convenience for reading a page back into a bitmap for previews/thumbnails. */
    fun previewBitmap(file: File, maxDimension: Int = 600): Bitmap? =
        ImageEnhancer.loadScaled(file, maxDimension)
}
