package com.zahid.scan

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ZScanTheme { ZScanApp() }
        }
    }
}

/** Activity that receives shared images from other apps ("Scan with zScan" / SEND,SEND_MULTIPLE). */
class ShareTargetActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val uris: List<Uri> = extractStreams(intent)
        setContent {
            ZScanTheme { ZScanApp(startWithUris = uris) }
        }
    }
}

@Suppress("DEPRECATION")
private fun extractStreams(intent: Intent?): List<Uri> {
    if (intent == null) return emptyList()
    return when (intent.action) {
        Intent.ACTION_SEND ->
            listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        Intent.ACTION_SEND_MULTIPLE -> {
            @Suppress("UNCHECKED_CAST")
            val list: ArrayList<Uri>? = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            list?.toList().orEmpty()
        }
        else -> emptyList()
    }
}

@Composable
fun ZScanTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF4FC3F7),
            onPrimary = Color(0xFF04121C),
            secondary = Color(0xFF9AD9F5),
            background = Color(0xFF0F1720),
            onBackground = Color(0xFFE6EDF3),
            surface = Color(0xFF16212C),
            onSurface = Color(0xFFE6EDF3),
            surfaceVariant = Color(0xFF1E2C39),
            onSurfaceVariant = Color(0xFFB8C7D3)
        ),
        content = content
    )
}
