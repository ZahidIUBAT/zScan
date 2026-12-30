package com.zahid.scan

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * CameraX capture screen. Each shot is saved, perspective-corrected / enhanced by
 * [ImageEnhancer] and handed back as a finished page JPEG.
 */
@Composable
fun CameraScanScreen(
    enhanceMode: EnhanceMode,
    onModeChange: (EnhanceMode) -> Unit,
    onCaptured: (File) -> Unit,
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

    LaunchedEffect(Unit) {
        val provider = ProcessCameraProvider.getInstance(context)
        runCatching {
            val cameraProvider = withContext(Dispatchers.Main) { provider.get() }
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                imageCapture
            )
        }.onFailure { bindingError = it.message ?: "Could not start camera" }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                ProcessCameraProvider.getInstance(context).get().unbindAll()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        // Simple framing guide
        Box(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 90.dp)
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
            )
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
                    val selected = mode == enhanceMode
                    OutlinedButton(
                        onClick = { onModeChange(mode) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                            contentColor = if (selected) MaterialTheme.colorScheme.primary else Color.White
                        )
                    ) {
                        Text(
                            when (mode) {
                                EnhanceMode.ORIGINAL -> "Original"
                                EnhanceMode.ENHANCED -> "Enhance"
                                EnhanceMode.BLACK_AND_WHITE -> "B&W"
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

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                OutlinedButton(onClick = onClose, shape = CircleShape) { Text("✕") }

                Button(
                    onClick = { busy = true; capturePage(context, imageCapture, enhanceMode, scope) { file ->
                        busy = false
                        if (file != null) onCaptured(file)
                    } },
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
                "Fill the frame with the page — it is straightened and enhanced automatically.",
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (ImageEnhancer.isOpenCvReady()) "OpenCV engine ready"
                else "OpenCV unavailable — basic enhancement only",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private fun capturePage(
    context: Context,
    imageCapture: ImageCapture,
    mode: EnhanceMode,
    scope: kotlinx.coroutines.CoroutineScope,
    onDone: (File?) -> Unit
) {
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
                            val bitmap = ImageEnhancer.loadScaled(raw, 2600) ?: return@runCatching null
                            val processed: Bitmap = ImageEnhancer.process(bitmap, mode)
                            val session = ScanSession(context)
                            val target = session.newPageFile()
                            target.outputStream().use { out ->
                                processed.compress(Bitmap.CompressFormat.JPEG, 92, out)
                            }
                            processed.recycle()
                            if (bitmap !== processed) bitmap.recycle()
                            target
                        }.getOrNull().also { runCatching { raw.delete() } }
                    }
                    onDone(page)
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runCatching { raw.delete() }
                onDone(null)
            }
        }
    )
}
