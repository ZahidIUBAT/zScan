package com.zahid.scan

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A named document: a titled collection of scanned pages. */
data class DocumentInfo(
    val id: String,
    var title: String,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Registry of documents (`filesDir/documents.json`), each backed by its own
 * [ScanSession] under `filesDir/docs/<id>/`. Migrates the pre-multi-document
 * layout (`filesDir/pages`) into a "default" document on first run.
 */
class DocumentsStore(private val context: Context) {

    val documents = mutableStateListOf<DocumentInfo>()

    /** Currently open document; Compose state so the UI follows switches. */
    var currentId by mutableStateOf(ScanSession.DEFAULT_DOC_ID)
        private set

    private val sessions = mutableMapOf<String, ScanSession>()

    private val registryFile: File
        get() = File(context.filesDir, "documents.json")

    init {
        migrateLegacyIfNeeded()
        load()
        if (documents.isEmpty()) {
            val first = DocumentInfo(
                id = ScanSession.DEFAULT_DOC_ID,
                title = "Untitled scan",
                createdAt = System.currentTimeMillis()
            )
            documents.add(first)
            currentId = first.id
            persist()
        }
    }

    fun currentDocument(): DocumentInfo =
        documents.firstOrNull { it.id == currentId } ?: documents.first()

    fun sessionFor(id: String): ScanSession =
        sessions.getOrPut(id) { ScanSession(context, id) }

    fun currentSession(): ScanSession = sessionFor(currentId)

    fun pageCount(id: String): Int = sessionFor(id).pages.size

    /** Creates a document and opens it. */
    fun create(title: String = "Untitled scan"): DocumentInfo {
        val doc = DocumentInfo(id = UUID.randomUUID().toString(), title = title.ifBlank { "Untitled scan" })
        documents.add(0, doc)
        currentId = doc.id
        persist()
        return doc
    }

    fun open(id: String) {
        if (documents.any { it.id == id }) {
            currentId = id
            persist()
        }
    }

    fun rename(id: String, newTitle: String) {
        val index = documents.indexOfFirst { it.id == id }
        if (index < 0) return
        val title = newTitle.trim().ifBlank { "Untitled scan" }
        documents[index] = documents[index].copy(title = title)
        persist()
    }

    fun delete(id: String) {
        sessions.remove(id)?.deleteAllFiles()
            ?: runCatching { File(context.filesDir, "docs/$id").deleteRecursively() }
        documents.removeAll { it.id == id }
        if (documents.isEmpty()) {
            documents.add(
                DocumentInfo(
                    id = ScanSession.DEFAULT_DOC_ID,
                    title = "Untitled scan",
                    createdAt = System.currentTimeMillis()
                )
            )
        }
        if (currentId == id || documents.none { it.id == currentId }) {
            currentId = documents.first().id
        }
        persist()
    }

    // ------------------------------------------------------------------ storage

    private fun persist() = runCatching {
        val arr = JSONArray()
        for (doc in documents) {
            val obj = JSONObject()
            obj.put("id", doc.id)
            obj.put("title", doc.title)
            obj.put("createdAt", doc.createdAt)
            arr.put(obj)
        }
        val root = JSONObject()
        root.put("current", currentId)
        root.put("documents", arr)
        val tmp = File(context.filesDir, "documents.json.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(registryFile)) {
            tmp.copyTo(registryFile, overwrite = true)
            tmp.delete()
        }
    }

    private fun load() = runCatching {
        val file = registryFile
        if (!file.isFile) return@runCatching
        val root = JSONObject(file.readText())
        val arr = root.optJSONArray("documents") ?: return@runCatching
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            if (id.isBlank()) continue
            documents.add(
                DocumentInfo(
                    id = id,
                    title = obj.optString("title", "Untitled scan"),
                    createdAt = obj.optLong("createdAt", 0L)
                )
            )
        }
        val current = root.optString("current")
        if (documents.any { it.id == current }) currentId = current
    }

    /**
     * One-time move of the pre-0.3 layout (`filesDir/pages`) into
     * `docs/default/pages`, so existing scans survive the upgrade.
     */
    private fun migrateLegacyIfNeeded() {
        val legacyDir = File(context.filesDir, "pages")
        val legacyIndex = File(legacyDir, "index.json")
        val targetPages = File(context.filesDir, "docs/${ScanSession.DEFAULT_DOC_ID}/pages")
        if (!legacyIndex.isFile || File(targetPages, "index.json").isFile) return
        targetPages.parentFile?.mkdirs()
        val moved = runCatching { legacyDir.renameTo(targetPages) }.getOrDefault(false)
        if (!moved) {
            runCatching {
                legacyDir.copyRecursively(targetPages, overwrite = true)
                legacyDir.deleteRecursively()
            }
        }
    }
}
