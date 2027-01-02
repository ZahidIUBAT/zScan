package com.zahid.scan

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class Screen { HOME, CAMERA, DOCUMENTS }

@Composable
fun ZScanApp(startWithUris: List<Uri> = emptyList()) {
    val context = LocalContext.current
    val store = remember { DocumentsStore(context) }
    val session = store.currentSession()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var screen by remember { mutableStateOf(Screen.HOME) }
    var editingPageId by remember { mutableStateOf<String?>(null) }
    var processing by remember { mutableStateOf(false) }
    var pageSize by remember { mutableStateOf(PdfPageSize.A4) }
    var enhanceMode by remember { mutableStateOf(EnhanceMode.ENHANCED) }
    var ocrEnabled by remember { mutableStateOf(true) }
    var pdfAEnabled by remember { mutableStateOf(false) }

    suspend fun importUris(uris: List<Uri>) {
        var added = 0
        for (uri in uris) {
            if (session.importPage(uri, enhanceMode) != null) added++
        }
        snackbar.showSnackbar("Imported $added page(s)")
    }

    // Pages arriving through the share sheet.
    LaunchedEffect(startWithUris) {
        if (startWithUris.isEmpty()) return@LaunchedEffect
        processing = true
        importUris(startWithUris)
        processing = false
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            processing = true
            importUris(uris)
            processing = false
        }
    }

    val xiaomiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val data = result.data
        val uri = data?.data
            ?: @Suppress("DEPRECATION") (data?.extras?.get("data") as? Bitmap)?.let { bmp ->
                writeTempBitmap(context, bmp)
            }
        if (uri != null) {
            scope.launch {
                processing = true
                val page = session.importPage(uri, enhanceMode)
                processing = false
                if (page != null) snackbar.showSnackbar("Added 1 page from Xiaomi camera")
                else snackbar.showSnackbar("Could not read the captured image")
            }
        } else {
            scope.launch { snackbar.showSnackbar("Xiaomi camera returned no image") }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val editingId = editingPageId
            when {
                editingId != null -> PageEditorScreen(
                    session = session,
                    pageId = editingId,
                    onClose = { editingPageId = null },
                    onDeleted = {
                        editingPageId = null
                        scope.launch { snackbar.showSnackbar("Page deleted") }
                    }
                )

                screen == Screen.DOCUMENTS -> DocumentsScreen(
                    store = store,
                    onOpenDocument = { screen = Screen.HOME },
                    onBack = { screen = Screen.HOME }
                )

                screen == Screen.CAMERA -> CameraScanScreen(
                    session = session,
                    enhanceMode = enhanceMode,
                    onModeChange = { enhanceMode = it },
                    pageCount = session.pages.size,
                    onCaptured = { page ->
                        val n = session.pages.indexOfFirst { it.id == page.id } + 1
                        scope.launch { snackbar.showSnackbar("Page $n captured") }
                    },
                    onClose = { screen = Screen.HOME }
                )

                else -> HomeScreen(
                    pages = session.pages,
                    docTitle = store.currentDocument().title,
                    onOpenDocuments = { screen = Screen.DOCUMENTS },
                    processing = processing,
                    pageSize = pageSize,
                    onPageSizeChange = { pageSize = it },
                    ocrEnabled = ocrEnabled,
                    onOcrChange = { ocrEnabled = it },
                    pdfAEnabled = pdfAEnabled,
                    onPdfAChange = { pdfAEnabled = it },
                    onScan = { screen = Screen.CAMERA },
                    onImport = { importLauncher.launch("image/*") },
                    onXiaomi = {
                        val activity = context.findActivity()
                        if (activity == null) {
                            scope.launch { snackbar.showSnackbar("Cannot launch camera from here") }
                        } else {
                            val launched = XiaomiScanner.launch(activity, xiaomiLauncher, null)
                            if (!launched) {
                                scope.launch {
                                    snackbar.showSnackbar(
                                        "HyperOS document mode is not exposed to apps. " +
                                            "Scan with camera instead."
                                    )
                                }
                            }
                        }
                    },
                    onOpenPage = { editingPageId = it.id },
                    onDelete = { session.remove(it) },
                    onClearAll = {
                        session.clear()
                        scope.launch { snackbar.showSnackbar("All pages cleared") }
                    },
                    onCreatePdf = {
                        scope.launch {
                            processing = true
                            val files = session.pages.map { it.renderedFile }
                            val uri = withContext(Dispatchers.IO) {
                                PdfCreator.create(
                                    context, files, pageSize,
                                    ocr = ocrEnabled,
                                    pdfA = pdfAEnabled,
                                    docTitle = store.currentDocument().title
                                )
                            }
                            processing = false
                            if (uri == null) {
                                snackbar.showSnackbar("PDF creation failed")
                            } else {
                                snackbar.showSnackbar(
                                    if (pdfAEnabled) "PDF/A-1b saved to Downloads/zScan"
                                    else if (ocrEnabled) "Searchable PDF saved to Downloads/zScan"
                                    else "PDF saved to Downloads/zScan"
                                )
                                sharePdf(context, uri)
                            }
                        }
                    },
                    onExportJpg = {
                        scope.launch {
                            processing = true
                            val files = session.pages.map { it.renderedFile }
                            val saved = withContext(Dispatchers.IO) {
                                PdfCreator.exportJpgs(context, files, store.currentDocument().title)
                            }
                            processing = false
                            snackbar.showSnackbar(
                                if (saved > 0) "Saved $saved JPG(s) to Pictures/zScan"
                                else "JPG export failed"
                            )
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(
    pages: List<ScanPage>,
    docTitle: String,
    onOpenDocuments: () -> Unit,
    processing: Boolean,
    pageSize: PdfPageSize,
    onPageSizeChange: (PdfPageSize) -> Unit,
    ocrEnabled: Boolean,
    onOcrChange: (Boolean) -> Unit,
    pdfAEnabled: Boolean,
    onPdfAChange: (Boolean) -> Unit,
    onScan: () -> Unit,
    onImport: () -> Unit,
    onXiaomi: () -> Unit,
    onOpenPage: (ScanPage) -> Unit,
    onDelete: (ScanPage) -> Unit,
    onClearAll: () -> Unit,
    onCreatePdf: () -> Unit,
    onExportJpg: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(24.dp))
        Text("zScan", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
        Text(
            "Documents to PDF, on device",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onOpenDocuments,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text("📁 $docTitle  ›  Documents", fontSize = 14.sp)
        }
        Spacer(Modifier.height(20.dp))

        Button(
            onClick = onScan,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp)
        ) { Text("Scan with camera") }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onImport, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                Text("Import", fontSize = 14.sp)
            }
            OutlinedButton(onClick = onXiaomi, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                Text("Xiaomi mode", fontSize = 14.sp)
            }
        }

        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Pages (${pages.size})", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.weight(1f))
            if (pages.isNotEmpty()) {
                OutlinedButton(
                    onClick = onClearAll,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF8A80))
                ) { Text("Clear all", fontSize = 12.sp) }
                Spacer(Modifier.size(8.dp))
            }
            if (processing) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
        Spacer(Modifier.height(10.dp))

        if (pages.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    "No pages yet.\nScan a document or import an image to begin.\nTap a page to crop, rotate and adjust it.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(pages, key = { it.id }) { page ->
                    PageThumbnail(
                        file = page.renderedFile,
                        onClick = { onOpenPage(page) },
                        onDelete = { onDelete(page) }
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PdfPageSize.entries.forEach { size ->
                val selected = size == pageSize
                OutlinedButton(
                    onClick = { onPageSizeChange(size) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                ) { Text(if (selected) "● ${size.label}" else size.label, fontSize = 13.sp) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Searchable PDF (OCR)", fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            Switch(checked = ocrEnabled, onCheckedChange = onOcrChange)
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("PDF/A-1b archival", fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            Switch(checked = pdfAEnabled, onCheckedChange = onPdfAChange)
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = onCreatePdf,
            enabled = pages.isNotEmpty() && !processing,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text(
                when {
                    processing && ocrEnabled -> "Working… (OCR takes a few seconds/page)"
                    processing -> "Working…"
                    else -> "Create PDF"
                }
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = onExportJpg,
            enabled = pages.isNotEmpty() && !processing,
            modifier = Modifier.fillMaxWidth().height(44.dp),
            shape = RoundedCornerShape(14.dp)
        ) { Text("Save pages as JPG") }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun PageThumbnail(file: File, onClick: () -> Unit, onDelete: () -> Unit) {
    val bitmap by produceState<Bitmap?>(initialValue = null, file.absolutePath, file.lastModified()) {
        value = withContext(Dispatchers.IO) { PdfCreator.previewBitmap(file, 400) }
    }
    Box(
        Modifier
            .aspectRatio(0.72f)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable { onClick() }
    ) {
        bitmap?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = "Scanned page — tap to edit",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
        OutlinedButton(
            onClick = onDelete,
            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(30.dp),
            shape = RoundedCornerShape(15.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
        ) { Text("✕", fontSize = 12.sp) }
    }
}

private fun sharePdf(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Share PDF").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun writeTempBitmap(context: Context, bitmap: Bitmap): Uri? = runCatching {
    val file = File(context.cacheDir, "xiaomi_${System.currentTimeMillis()}.jpg")
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    Uri.fromFile(file)
}.getOrNull()

internal fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
