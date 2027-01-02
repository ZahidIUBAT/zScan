package com.zahid.scan

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Per-page editor, Genius-Scan style: the raw capture with draggable crop
 * corners, a live warped preview, page rotation/reordering, filter and tone
 * (brightness/contrast/details) controls. Nothing is written until **Done** —
 * the full-resolution re-render then happens once via [ScanSession].
 */
@Composable
fun PageEditorScreen(
    session: ScanSession,
    pageId: String,
    onClose: () -> Unit,
    onDeleted: () -> Unit
) {
    val page = session.pageById(pageId)
    if (page == null) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("This page no longer exists.")
                Spacer(Modifier.height(12.dp))
                Button(onClick = onClose) { Text("Back") }
            }
        }
        return
    }

    val scope = rememberCoroutineScope()

    var quad by remember(pageId) { mutableStateOf(page.edits.quad ?: QuadNorm.full()) }
    val currentQuad by rememberUpdatedState(quad)
    var turns by remember(pageId) { mutableStateOf(page.edits.quarterTurns) }
    var filter by remember(pageId) { mutableStateOf(page.edits.filter) }
    var brightness by remember(pageId) { mutableStateOf(page.edits.brightness) }
    var contrast by remember(pageId) { mutableStateOf(page.edits.contrast) }
    var details by remember(pageId) { mutableStateOf(page.edits.details) }
    var applying by remember { mutableStateOf(false) }

    // Bitmaps produced for display/preview; recycled together on dispose so a
    // recycled bitmap is never handed to Compose mid-frame.
    val bitmapPool = remember { mutableStateListOf<Bitmap>() }
    DisposableEffect(pageId) {
        onDispose { bitmapPool.forEach { runCatching { it.recycle() } } }
    }

    var rawBitmap by remember(pageId) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(pageId, turns, page.rawFile) {
        val bmp = withContext(Dispatchers.Default) {
            val raw = ImageEnhancer.loadScaled(page.rawFile, 1400)
            raw?.let { ImageEnhancer.rotateBitmap(it, turns) }
        }
        if (bmp != null) bitmapPool.add(bmp)
        rawBitmap = bmp
    }

    fun currentPreviewEdits() = PageEdits(
        quad = quad,
        quarterTurns = 0, // display bitmap is already rotated by `turns`
        filter = filter,
        brightness = brightness,
        contrast = contrast,
        details = details
    )

    var previewBitmap by remember(pageId) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(quad, filter, brightness, contrast, details, rawBitmap) {
        val source = rawBitmap ?: return@LaunchedEffect
        delay(120)
        val bmp = withContext(Dispatchers.Default) {
            runCatching { ImageEnhancer.render(source, currentPreviewEdits()) }.getOrNull()
        }
        if (bmp != null) {
            bitmapPool.add(bmp)
            previewBitmap = bmp
        }
    }

    var containerW by remember { mutableStateOf(1f) }
    var containerH by remember { mutableStateOf(1f) }

    fun withCorner(index: Int, pt: Pt): QuadNorm {
        val q = currentQuad
        return when (index) {
            0 -> q.copy(tl = pt.clamped())
            1 -> q.copy(tr = pt.clamped())
            2 -> q.copy(br = pt.clamped())
            else -> q.copy(bl = pt.clamped())
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onClose, shape = RoundedCornerShape(12.dp)) { Text("‹ Back") }
            Spacer(Modifier.weight(1f))
            Text("Edit page", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.size(64.dp))
        }
        Spacer(Modifier.height(8.dp))

        // ------------------------------ canvas with crop corners
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .onSizeChanged { containerW = it.width.coerceAtLeast(1).toFloat(); containerH = it.height.coerceAtLeast(1).toFloat() }
        ) {
            val bmp = rawBitmap
            if (bmp == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Raw capture",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )

                val imgAspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
                val boxAspect = containerW / containerH
                val fitScale = if (imgAspect > boxAspect) containerW / bmp.width else containerH / bmp.height
                val drawnW = bmp.width * fitScale
                val drawnH = bmp.height * fitScale
                val ox = (containerW - drawnW) / 2f
                val oy = (containerH - drawnH) / 2f
                fun map(pt: Pt) = Offset(ox + pt.x * drawnW, oy + pt.y * drawnH)

                Canvas(Modifier.fillMaxSize()) {
                    val pts = quad.corners().map { map(it) }
                    val outer = Path().apply { addRect(Rect(0f, 0f, size.width, size.height)) }
                    val inner = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        pts.drop(1).forEach { lineTo(it.x, it.y) }
                        close()
                    }
                    val dimmed = Path()
                    dimmed.op(outer, inner, PathOperation.Difference)
                    drawPath(dimmed, Color.Black.copy(alpha = 0.45f))
                    drawPath(inner, Color(0xFF4FC3F7), style = Stroke(width = 3.dp.toPx()))
                }

                // Draggable corner handles (44dp touch targets)
                quad.corners().forEachIndexed { index, pt ->
                    val center = map(pt)
                    Box(
                        Modifier
                            .offset {
                                IntOffset(
                                    (center.x - 22.dp.toPx()).roundToInt(),
                                    (center.y - 22.dp.toPx()).roundToInt()
                                )
                            }
                            .size(44.dp)
                            .pointerInput(index, drawnW.roundToInt(), drawnH.roundToInt()) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    val c = quad.corners()[index]
                                    val updated = Pt(
                                        c.x + dragAmount.x / drawnW,
                                        c.y + dragAmount.y / drawnH
                                    )
                                    quad = withCorner(index, updated)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .border(3.dp, Color(0xFF4FC3F7), CircleShape)
                        )
                    }
                }

                // Live warped preview, bottom-left
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .size(width = 104.dp, height = 136.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    val preview = previewBitmap
                    if (preview != null) {
                        Image(
                            bitmap = preview.asImageBitmap(),
                            contentDescription = "Cropped preview",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        CircularProgressIndicator(Modifier.size(20.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // ------------------------------ page actions
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { quad = page.edits.quad ?: QuadNorm.full() },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) { Text("Reset crop", fontSize = 13.sp) }
            OutlinedButton(
                onClick = {
                    turns = (turns + 1) % 4
                    quad = quad.rotatedQuarterCw()
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) { Text("⟳ Rotate", fontSize = 13.sp) }
            OutlinedButton(
                onClick = {
                    val idx = session.pages.indexOfFirst { it.id == pageId }
                    if (idx > 0) session.move(idx, idx - 1)
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) { Text("◀ Order", fontSize = 13.sp) }
            OutlinedButton(
                onClick = {
                    val idx = session.pages.indexOfFirst { it.id == pageId }
                    if (idx in 0 until session.pages.size - 1) session.move(idx, idx + 1)
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) { Text("Order ▶", fontSize = 13.sp) }
            OutlinedButton(
                onClick = {
                    session.remove(session.pageById(pageId) ?: page)
                    onDeleted()
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF8A80))
            ) { Text("Delete", fontSize = 13.sp) }
        }

        Spacer(Modifier.height(10.dp))

        // ------------------------------ filter
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            EnhanceMode.entries.forEach { mode ->
                val selected = mode == filter
                OutlinedButton(
                    onClick = { filter = mode },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        containerColor = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        else Color.Transparent
                    )
                ) {
                    Text(
                        when (mode) {
                            EnhanceMode.ORIGINAL -> "Original"
                            EnhanceMode.ENHANCED -> "Enhance"
                            EnhanceMode.BLACK_AND_WHITE -> "B&W"
                            EnhanceMode.GRAYSCALE -> "Gray"
                        },
                        fontSize = 12.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // ------------------------------ tone sliders
        ToneSlider("Brightness", brightness.toFloat(), -60f, 60f, { brightness = it.roundToInt() }) {
            Text("${it.roundToInt()}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ToneSlider("Contrast", contrast, 0.6f, 1.5f, { contrast = it }) {
            Text(String.format("%.2f", it), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ToneSlider("Details", details.toFloat(), 0f, 100f, { details = it.roundToInt() }) {
            Text("${it.roundToInt()}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                if (applying) return@Button
                applying = true
                scope.launch {
                    session.updateEdits(
                        pageId,
                        PageEdits(
                            quad = quad,
                            quarterTurns = turns,
                            filter = filter,
                            brightness = brightness,
                            contrast = contrast,
                            details = details
                        )
                    )
                    applying = false
                    onClose()
                }
            },
            enabled = !applying && rawBitmap != null,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            if (applying) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(8.dp))
                Text("Applying…")
            } else {
                Text("Done")
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ToneSlider(
    label: String,
    value: Float,
    min: Float,
    max: Float,
    onChange: (Float) -> Unit,
    valueText: @Composable (Float) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, fontSize = 13.sp, modifier = Modifier.size(width = 84.dp, height = 16.dp))
        Slider(
            value = value.coerceIn(min, max),
            onValueChange = onChange,
            valueRange = min..max,
            modifier = Modifier.weight(1f)
        )
        Box(Modifier.size(width = 44.dp, height = 16.dp), contentAlignment = Alignment.CenterEnd) {
            valueText(value)
        }
    }
}
