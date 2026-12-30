package com.zahid.scan

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import java.io.File
import java.util.UUID

/**
 * Holds the pages of the document currently being built.
 * Pages are stored as JPEG files in the app's private cache so they survive config changes.
 */
class ScanSession(private val context: Context) {

    val pages = mutableStateListOf<File>()

    private val dir: File
        get() = File(context.filesDir, "pages").apply { if (!exists()) mkdirs() }

    fun newPageFile(): File = File(dir, "page_${UUID.randomUUID()}.jpg")

    fun addPage(file: File) {
        pages.add(file)
    }

    fun addPages(files: List<File>) {
        pages.addAll(files)
    }

    fun remove(page: File) {
        pages.remove(page)
        runCatching { page.delete() }
    }

    fun move(from: Int, to: Int) {
        if (from !in pages.indices || to !in pages.indices) return
        val item = pages.removeAt(from)
        pages.add(to, item)
    }

    fun clear() {
        pages.forEach { runCatching { it.delete() } }
        pages.clear()
    }

    fun importUri(uri: Uri): File? = runCatching {
        val target = newPageFile()
        context.contentResolver.openInputStream(uri)!!.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        target
    }.getOrNull()
}
