package com.zahid.scan

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * CameraX capture screen with a live document-detection overlay.
 *
 * A low-resolution (640px) ImageAnalysis stream feeds [EdgeDetector] at ~8 fps
 * on a single background thread; the smoothed quad is drawn over the preview
 * (mapped through the FILL_CENTER crop). With auto-capture on, a quad that
 * stays put for ~0.7 s fires the shutter by itself — the stock-camera/Genius
 * Scan behaviour. Each capture is EXIF-fixed, auto-cropped and enhanced before
 * it becomes a page (see [ScanSession]).
 */
@Composable
fun CameraScanScreen(
    session: ScanSession,
    enhanceMode: EnhanceMode,
    onModeChange: (EnhanceMode) -> Unit,
    pageCount: Int,
    onCaptured: (ScanPage) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    if (!hasPermission) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "Camera permission is required to scan documents.",
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                Text("Grant permission")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onClose) { Text("Back") }
        }
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val currentMode by rememberUpdatedState(enhanceMode)

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .build()
    }

    var bindingError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var gridOn by remember { mutableStateOf(true) }
    var autoCaptureOn by remember { mutableStateOf(true) }
    var detectedQuad by remember { mutableStateOf<QuadNorm?>(null) }
    var frameWidth by remember { mutableStateOf(480f) }
    var frameHeight by remember { mutableStateOf(640f) }
    var captureFlash by remember { mutableStateOf(false) }
    var captureError by remember { mutableStateOf<String?>(null) }

    fun capturePhoto() {
        if (busy) return
        busy = true
        val raw = File(context.cacheDir, "raw_${System.currentTimeMillis()}.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(raw).build()
        imageCapture.takePicture(
            options,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    scope.launch {
                        val page = withContext(Dispatchers.Default) {
                            runCatching {
                                val bitmap = ImageEnhancer.loadScaled(raw, ScanSession.RENDER_MAX_DIM)
                                    ?: return@runCatching null
                                // Persist the EXIF-fixed raw capture first: every
                                // later edit (crop/filter/tone) renders from this.
                                val rawFile = session.newRawFile().also { target ->
                                    target.outputStream().use { out ->
                                        bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                                    }
                                }
                                val quad = ImageEnhancer.detectQuad(bitmap)
                                val scanned = session.registerCapture(rawFile, quad, currentMode)
                                session.renderPage(scanned, bitmap)
                                bitmap.recycle()
                                scanned
                            }.getOrElse { it.printStackTrace(); null }
                                .also { runCatching { raw.delete() } }
                        }
                        busy = false
                        if (page != null) {
                            captureFlash = true
                            onCaptured(page)
                            launch { delay(160); captureFlash = false }
                        } else {
                            captureError = "Could not process that capture — try again"
                            launch { delay(2500); captureError = null }
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runCatching { raw.delete() }
                    busy = false
                    captureError = "Capture failed — try again"
                    scope.launch { delay(2500); captureError = null }
                }
            }
        )
    }

    // Auto-capture requests arrive on the analysis thread; hop to Main, then
    // honour the current toggle/busy state at fire time.
    val autoCaptureRequest by rememberUpdatedState {
        if (autoCaptureOn && !busy) capturePhoto()
    }

    LaunchedEffect(torchOn, cameraControl) {
        runCatching { cameraControl?.enableTorch(torchOn) }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val liveDetector = remember {
        LiveQuadDetector(
            onQuad = { quad, fw, fh ->
                frameWidth = fw.toFloat()
                frameHeight = fh.toFloat()
                val prev = detectedQuad
                detectedQuad = when {
                    quad == null -> null
                    prev == null -> quad
                    prev.avgCornerDistance(quad) > 0.25f -> quad
                    else -> prev.lerp(quad, 0.45f)
                }
            },
            onStable = {
                scope.launch(Dispatchers.Main) { autoCaptureRequest() }
            }
        )
    }

    LaunchedEffect(Unit) {
        val provider = ProcessCameraProvider.getInstance(context)
        runCatching {
            val cameraProvider = withContext(Dispatchers.Main) { provider.get() }
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setTargetResolution(android.util.Size(640, 480))
                .build()
                .also { it.setAnalyzer(analysisExecutor, liveDetector) }

            cameraProvider.unbindAll()
            val control = cameraProvider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                imageCapture,
                analysis
            )
            cameraControl = control.cameraControl
        }.onFailure { bindingError = it.message ?: "Could not start camera" }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                ProcessCameraProvider.getInstance(context).get().unbindAll()
            }
            analysisExecutor.shutdown()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        // Detection overlay + optional rule-of-thirds grid. Coordinates are
        // mapped from the (rotated) analysis frame through the same
        // FILL_CENTER scale/crop PreviewView applies.
        Canvas(Modifier.fillMaxSize()) {
            val scale = max(size.width / frameWidth, size.height / frameHeight)
            val drawnW = frameWidth * scale
            val drawnH = frameHeight * scale
            val ox = (size.width - drawnW) / 2f
            val oy = (size.height - drawnH) / 2f
            fun map(pt: Pt) = Offset(ox + pt.x * drawnW, oy + pt.y * drawnH)

            if (gridOn) {
                val gridColor = Color.White.copy(alpha = 0.28f)
                for (f in listOf(1f / 3f, 2f / 3f)) {
                    drawLine(gridColor, Offset(size.width * f, 0f), Offset(size.width * f, size.height), 1.5f)
                    drawLine(gridColor, Offset(0f, size.height * f), Offset(size.width, size.height * f), 1.5f)
                }
            }

            detectedQuad?.let { quad ->
                val pts = quad.corners().map { map(it) }
                val path = Path().apply {
                    moveTo(pts[0].x, pts[0].y)
                    pts.drop(1).forEach { lineTo(it.x, it.y) }
                    close()
                }
                drawPath(path, Color(0xFF4FC3F7).copy(alpha = 0.10f))
                drawPath(path, Color(0xFF4FC3F7), style = Stroke(width = 3.dp.toPx()))
                pts.forEach { p ->
                    drawCircle(Color.White, radius = 5.dp.toPx(), center = p)
                    drawCircle(Color(0xFF4FC3F7), radius = 5.dp.toPx(), center = p, style = Stroke(width = 2.dp.toPx()))
                }
            }
        }

        if (captureFlash) {
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.75f)))
        }

        // Top bar: close + toggles
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = onClose, shape = CircleShape) { Text("✕") }
            Spacer(Modifier.weight(1f))
            ToggleChip("Torch", torchOn) { torchOn = it }
            Spacer(Modifier.size(8.dp))
            ToggleChip("Grid", gridOn) { gridOn = it }
            Spacer(Modifier.size(8.dp))
            ToggleChip("Auto", autoCaptureOn) { autoCaptureOn = it }
        }

        Column(
            Modifier.fillMaxSize().padding(18.dp),
            verticalArrangement = Arrangement.Bottom
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EnhanceMode.entries.forEach { mode ->
                    val selected = mode == currentMode
                    OutlinedButton(
                        onClick = { onModeChange(mode) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                            containerColor = if (selected) Color.White.copy(alpha = 0.12f) else Color.Transparent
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
            Spacer(Modifier.height(14.dp))

            bindingError?.let {
                Text(it, color = Color.Red, fontSize = 13.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
            }
            captureError?.let {
                Text(it, color = Color(0xFFFFAB91), fontSize = 13.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (pageCount > 0) {
                    OutlinedButton(onClick = onClose, shape = RoundedCornerShape(12.dp)) {
                        Text("Done ($pageCount)")
                    }
                } else {
                    Spacer(Modifier.size(48.dp))
                }

                Button(
                    onClick = { capturePhoto() },
                    enabled = !busy,
                    shape = CircleShape,
                    modifier = Modifier.size(72.dp)
                ) {
                    if (busy) CircularProgressIndicator(
                        Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    ) else Text("●", fontSize = 24.sp)
                }

                Spacer(Modifier.size(48.dp))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                when {
                    busy -> "Processing page…"
                    detectedQuad != null && autoCaptureOn -> "Document locked — hold steady…"
                    detectedQuad != null -> "Document detected — tap the shutter"
                    autoCaptureOn -> "Point at a document — it captures itself when aligned"
                    else -> "Fill the frame with the page, then tap the shutter"
                },
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 12.sp,
                fontWeight = if (detectedQuad != null) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (ImageEnhancer.isOpenCvReady()) "OpenCV engine ready"
                else "OpenCV unavailable — basic enhancement only",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ToggleChip(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    OutlinedButton(
        onClick = { onChange(!on) },
        shape = RoundedCornerShape(10.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = if (on) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.75f),
            containerColor = if (on) Color.White.copy(alpha = 0.14f) else Color.Transparent
        )
    ) {
        Text(if (on) "● $label" else label, fontSize = 12.sp)
    }
}

/**
 * Runs on the single analysis thread. Converts each frame's Y plane to a gray
 * Mat, rotates it upright, detects the document quad, and reports stability:
 * a quad that barely moves for ~0.7 s (and covers enough of the frame) fires
 * [onStable] once, with a cooldown so one document is not captured repeatedly.
 */
private class LiveQuadDetector(
    private val onQuad: (QuadNorm?, Int, Int) -> Unit,
    private val onStable: () -> Unit
) : ImageAnalysis.Analyzer {

    private var lastProcessMs = 0L
    private var lastQuad: QuadNorm? = null
    private var stableSinceMs = 0L
    private var lastFiredMs = 0L

    override fun analyze(image: androidx.camera.core.ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastProcessMs < 120L) return
            lastProcessMs = now
            if (!ImageEnhancer.isOpenCvReady()) return

            val gray = yPlaneToMat(image) ?: return
            val rotated = rotateMat(gray, image.imageInfo.rotationDegrees)
            val quad = runCatching { EdgeDetector.detectInGray(rotated) }.getOrNull()
            onQuad(quad, rotated.cols(), rotated.rows())

            if (quad != null) {
                val prev = lastQuad
                if (prev == null || prev.avgCornerDistance(quad) > 0.03f) {
                    stableSinceMs = now
                }
                lastQuad = quad
                if (quad.areaRatio() >= 0.20f &&
                    now - stableSinceMs >= 700L &&
                    now - lastFiredMs >= 1800L
                ) {
                    lastFiredMs = now
                    stableSinceMs = now
                    onStable()
                }
            } else {
                lastQuad = null
                stableSinceMs = 0L
            }

            rotated.release()
            if (rotated !== gray) gray.release()
        } catch (_: Exception) {
            // Analysis must never take the camera down; next frame retries.
        } finally {
            image.close()
        }
    }

    /** Copies the Y (luma) plane into a grayscale Mat, honouring row padding. */
    private fun yPlaneToMat(image: androidx.camera.core.ImageProxy): Mat? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null
        val buffer = plane.buffer.duplicate()
        val bytes = ByteArray(width * height)
        val rowStride = plane.rowStride
        if (rowStride == width) {
            buffer.rewind()
            buffer.get(bytes)
        } else {
            val row = ByteArray(width)
            for (y in 0 until height) {
                buffer.position(y * rowStride)
                buffer.get(row)
                System.arraycopy(row, 0, bytes, y * width, width)
            }
        }
        val mat = Mat(height, width, CvType.CV_8UC1)
        mat.put(0, 0, bytes)
        return mat
    }

    private fun rotateMat(mat: Mat, degrees: Int): Mat {
        val out = Mat()
        when (((degrees % 360) + 360) % 360) {
            90 -> Core.rotate(mat, out, Core.ROTATE_90_CLOCKWISE)
            180 -> Core.rotate(mat, out, Core.ROTATE_180)
            270 -> Core.rotate(mat, out, Core.ROTATE_270_COUNTERCLOCKWISE)
            else -> mat.copyTo(out)
        }
        return out
    }
}
