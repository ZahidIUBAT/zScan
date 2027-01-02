package com.zahid.scan

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/**
 * Offline OCR via Tesseract4Android (OpenMP build — uses all cores of the
 * 7s Gen 2 with a single instance). Language data (`eng` + `ben` LSTM traineddata
 * from tesseract-ocr/tessdata_fast) is bundled in assets and copied to app
 * private storage on first use, as Tesseract needs a real filesystem path.
 * Both languages are always initialized together (`eng+ben`) so mixed
 * English/Bengali documents recognize correctly.
 *
 * `TessBaseAPI` is **not thread-safe**: every call is serialized on [lock],
 * and recognition runs on the caller's background thread. Any failure (no
 * native lib, bad data, …) degrades to "no words" — PDF creation must never
 * fail because OCR did.
 */
object OcrEngine {

    private const val TAG = "zScan/OcrEngine"
    private val LANGUAGES = listOf("eng", "ben")
    private const val MIN_CONFIDENCE = 40f

    /** Sanity floor per language file size; below this a copy was interrupted. */
    private fun minExpectedSize(language: String): Long =
        if (language == "eng") 4_000_000L else 500_000L

    /** One recognized word with its bounding box in bitmap pixels. */
    data class Word(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val confidence: Float
    )

    private val lock = Any()
    private var api: TessBaseAPI? = null

    /**
     * Recognizes [bitmap] and returns words (trees of the page, in bitmap
     * pixel coordinates) confident enough to embed as a PDF text layer.
     * Empty list on any failure.
     */
    fun recognize(context: Context, bitmap: Bitmap): List<Word> = synchronized(lock) {
        val tess = ensureInitialized(context) ?: return emptyList()
        runCatching {
            tess.setImage(bitmap)
            // Runs the recognition; required before the result iterator works.
            tess.getUTF8Text()
            val iterator = tess.resultIterator
            val words = ArrayList<Word>()
            try {
                iterator.begin()
                do {
                    val text = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)?.trim()
                    val rect = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    val confidence = iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    if (!text.isNullOrEmpty() && rect != null && confidence >= MIN_CONFIDENCE) {
                        words.add(
                            Word(
                                text = text,
                                left = rect.left,
                                top = rect.top,
                                right = rect.right,
                                bottom = rect.bottom,
                                confidence = confidence
                            )
                        )
                    }
                } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
            } finally {
                iterator.delete()
            }
            words
        }.getOrElse {
            Log.w(TAG, "OCR failed, continuing without text layer: ${it.message}")
            emptyList()
        }
    }

    private fun ensureInitialized(context: Context): TessBaseAPI? {
        api?.let { return it }
        return runCatching {
            val dataDir = File(context.filesDir, "tesseract")
            val tessdataDir = File(dataDir, "tessdata").apply { mkdirs() }
            for (language in LANGUAGES) {
                val dataFile = File(tessdataDir, "$language.traineddata")
                if (!dataFile.isFile || dataFile.length() < minExpectedSize(language)) {
                    context.assets.open("tessdata/$language.traineddata").use { input ->
                        dataFile.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
            val tess = TessBaseAPI()
            if (!tess.init(dataDir.absolutePath, LANGUAGES.joinToString("+"))) {
                Log.w(TAG, "TessBaseAPI init failed (data path or language file)")
                tess.recycle()
                return@runCatching null
            }
            api = tess
            tess
        }.getOrElse {
            Log.w(TAG, "OCR unavailable: ${it.message}")
            null
        }
    }
}
