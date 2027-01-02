package com.zahid.scan

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * One freehand ink stroke (annotation or signature), in normalized coordinates
 * of the *rendered* page image. [widthFrac] is relative to the page's smaller
 * dimension, so strokes keep their weight at any render resolution.
 */
data class InkStroke(
    val points: List<Pt>,
    val colorArgb: Int,
    val widthFrac: Float = 0.005f
)

/**
 * Non-destructive page edits, Genius-Scan style: the raw capture is kept, and
 * everything the user sees (crop quad, rotation, filter, tone, ink) is
 * re-rendered from it on change. [brightness] is in [-60, 60], [contrast] a
 * scale factor around 1.0, [details] an unsharp-mask amount in [0, 100].
 */
data class PageEdits(
    var quad: QuadNorm? = null,
    var quarterTurns: Int = 0,
    var filter: EnhanceMode = EnhanceMode.ENHANCED,
    var brightness: Int = 0,
    var contrast: Float = 1f,
    var details: Int = 35,
    var strokes: List<InkStroke> = emptyList()
)

/** One scanned page: a raw source plus its current edits and rendered output. */
data class ScanPage(
    val id: String,
    val rawFile: File,
    val renderedFile: File,
    var edits: PageEdits,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Holds the pages of one document and persists them (files + an index.json of
 * edits) in `filesDir/docs/<docId>/pages`, so a session survives process death
 * and config changes. Rendering is serialized through a mutex: page images are
 * big and OpenCV already uses every core.
 */
class ScanSession(private val context: Context, val docId: String) {

    /** Legacy single-document constructor (filesDir/pages era). */
    constructor(context: Context) : this(context, DEFAULT_DOC_ID)

    val pages = mutableStateListOf<ScanPage>()

    private val renderMutex = Mutex()

    private val dir: File
        get() = File(context.filesDir, "docs/$docId/pages").apply { if (!exists()) mkdirs() }

    private val indexFile: File
        get() = File(dir, "index.json")

    init {
        loadIndex()
    }

    // ------------------------------------------------------------------ files

    fun newRawFile(): File = File(dir, "page_${UUID.randomUUID()}_raw.jpg")

    private fun renderedFileFor(id: String): File = File(dir, "page_$id.jpg")
    private fun rawFileFor(id: String): File = File(dir, "page_${id}_raw.jpg")

    fun pageById(id: String): ScanPage? = pages.firstOrNull { it.id == id }

    // ------------------------------------------------------------------ intake

    /**
     * Registers an already-saved raw capture as a new page. The caller renders
     * it (see [renderPage]) — passing its decoded bitmap avoids a re-decode.
     */
    fun registerCapture(rawFile: File, quad: QuadNorm?, filter: EnhanceMode): ScanPage {
        val id = rawFile.name.removePrefix("page_").removeSuffix("_raw.jpg")
            .ifBlank { UUID.randomUUID().toString() }
        val page = ScanPage(
            id = id,
            rawFile = rawFile,
            renderedFile = renderedFileFor(id),
            edits = PageEdits(quad = quad, filter = filter)
        )
        pages.add(page)
        persist()
        return page
    }

    /** Imports an image URI as a new page: copies it raw, auto-detects, renders. */
    suspend fun importPage(uri: Uri, filter: EnhanceMode = EnhanceMode.ENHANCED): ScanPage? {
        val rawFile = withContext(Dispatchers.IO) {
            runCatching {
                dir.mkdirs()
                val target = newRawFile()
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                target
            }.getOrNull()
        } ?: return null

        val bitmap = withContext(Dispatchers.Default) {
            ImageEnhancer.loadScaled(rawFile, RENDER_MAX_DIM)
        }
        val quad = bitmap?.let { withContext(Dispatchers.Default) { ImageEnhancer.detectQuad(it) } }
        val page = registerCapture(rawFile, quad, filter)
        renderPage(page, bitmap)
        bitmap?.recycle()
        return page
    }

    // ------------------------------------------------------------------ render

    /**
     * Renders [page] at full quality from its raw source + edits and replaces
     * its rendered JPEG. When [sourceBitmap] is supplied the caller keeps
     * ownership (it is not recycled here); otherwise the raw file is decoded
     * (EXIF-fixed, downscaled) and recycled internally.
     */
    suspend fun renderPage(page: ScanPage, sourceBitmap: Bitmap? = null) {
        renderMutex.withLock {
            val owned = sourceBitmap == null
            val source = sourceBitmap
                ?: withContext(Dispatchers.Default) { ImageEnhancer.loadScaled(page.rawFile, RENDER_MAX_DIM) }
                ?: return
            try {
                val rendered = withContext(Dispatchers.Default) {
                    ImageEnhancer.render(source, page.edits)
                }
                withContext(Dispatchers.IO) {
                    dir.mkdirs()
                    val tmp = File(dir, page.renderedFile.name + ".tmp")
                    tmp.outputStream().use { out ->
                        rendered.compress(Bitmap.CompressFormat.JPEG, RENDER_JPEG_QUALITY, out)
                    }
                    rendered.recycle()
                    if (!tmp.renameTo(page.renderedFile)) {
                        tmp.copyTo(page.renderedFile, overwrite = true)
                        tmp.delete()
                    }
                }
                persist()
            } finally {
                if (owned) source.recycle()
            }
        }
    }

    /** Applies [edits] to a page and re-renders it at full quality. */
    suspend fun updateEdits(pageId: String, edits: PageEdits) {
        val index = pages.indexOfFirst { it.id == pageId }
        if (index < 0) return
        val updated = pages[index].copy(edits = edits)
        pages[index] = updated
        renderPage(updated)
    }

    // ------------------------------------------------------------------ manage

    fun remove(page: ScanPage) {
        pages.remove(page)
        runCatching { page.rawFile.delete() }
        runCatching { page.renderedFile.delete() }
        persist()
    }

    fun move(from: Int, to: Int) {
        if (from !in pages.indices || to !in pages.indices) return
        val item = pages.removeAt(from)
        pages.add(to, item)
        persist()
    }

    fun clear() {
        pages.forEach { page ->
            runCatching { page.rawFile.delete() }
            runCatching { page.renderedFile.delete() }
        }
        pages.clear()
        persist()
    }

    /** Deletes every file of this document (used when the document is deleted). */
    fun deleteAllFiles() {
        clear()
        runCatching { File(context.filesDir, "docs/$docId").deleteRecursively() }
    }

    // ------------------------------------------------------------------ index

    private fun persist() = runCatching {
        dir.mkdirs()
        val arr = JSONArray()
        for (page in pages) {
            val obj = JSONObject()
            obj.put("id", page.id)
            obj.put("createdAt", page.createdAt)
            obj.put("filter", page.edits.filter.name)
            obj.put("turns", page.edits.quarterTurns)
            obj.put("brightness", page.edits.brightness)
            obj.put("contrast", page.edits.contrast.toDouble())
            obj.put("details", page.edits.details)
            val quad = page.edits.quad
            if (quad != null) obj.put("quad", JSONArray(quad.toFloatArray().map { it.toDouble() }))
            val strokesArr = JSONArray()
            for (stroke in page.edits.strokes) {
                val sObj = JSONObject()
                sObj.put("c", stroke.colorArgb)
                sObj.put("w", stroke.widthFrac.toDouble())
                sObj.put("p", JSONArray(stroke.points.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }))
                strokesArr.put(sObj)
            }
            obj.put("strokes", strokesArr)
            arr.put(obj)
        }
        val tmp = File(dir, "index.json.tmp")
        tmp.writeText(JSONObject().put("pages", arr).toString())
        if (!tmp.renameTo(indexFile)) {
            tmp.copyTo(indexFile, overwrite = true)
            tmp.delete()
        }
    }

    private fun loadIndex() = runCatching {
        val file = indexFile
        if (!file.isFile) return@runCatching
        val root = JSONObject(file.readText())
        val arr = root.optJSONArray("pages") ?: return@runCatching
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            if (id.isBlank()) continue
            val raw = rawFileFor(id)
            val rendered = renderedFileFor(id)
            if (!raw.isFile) continue
            if (!rendered.isFile) continue
            val quadValues = obj.optJSONArray("quad")
            val quad = if (quadValues != null && quadValues.length() >= 8) {
                QuadNorm.fromFloatArray(FloatArray(8) { quadValues.optDouble(it).toFloat() })
            } else {
                null
            }
            val filter = runCatching {
                EnhanceMode.valueOf(obj.optString("filter", EnhanceMode.ENHANCED.name))
            }.getOrDefault(EnhanceMode.ENHANCED)
            val strokes = mutableListOf<InkStroke>()
            val strokesArr = obj.optJSONArray("strokes")
            if (strokesArr != null) {
                for (s in 0 until strokesArr.length()) {
                    val sObj = strokesArr.optJSONObject(s) ?: continue
                    val ptsArr = sObj.optJSONArray("p") ?: continue
                    val pts = mutableListOf<Pt>()
                    var pi = 0
                    while (pi + 1 < ptsArr.length()) {
                        pts.add(Pt(ptsArr.optDouble(pi).toFloat(), ptsArr.optDouble(pi + 1).toFloat()))
                        pi += 2
                    }
                    if (pts.isNotEmpty()) {
                        strokes.add(
                            InkStroke(
                                points = pts,
                                colorArgb = sObj.optInt("c", 0xFF111111.toInt()),
                                widthFrac = sObj.optDouble("w", 0.005).toFloat()
                            )
                        )
                    }
                }
            }
            val edits = PageEdits(
                quad = quad,
                quarterTurns = obj.optInt("turns", 0),
                filter = filter,
                brightness = obj.optInt("brightness", 0),
                contrast = obj.optDouble("contrast", 1.0).toFloat(),
                details = obj.optInt("details", 35),
                strokes = strokes
            )
            pages.add(
                ScanPage(
                    id = id,
                    rawFile = raw,
                    renderedFile = rendered,
                    edits = edits,
                    createdAt = obj.optLong("createdAt", 0L)
                )
            )
        }
    }

    companion object {
        const val DEFAULT_DOC_ID = "default"

        /** Longest side of a rendered page in pixels — above this, extra
         *  resolution costs memory/time without visible print gain on A4. */
        const val RENDER_MAX_DIM = 3000
        const val RENDER_JPEG_QUALITY = 95
    }
}
