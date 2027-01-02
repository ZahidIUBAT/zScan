package com.zahid.scan

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.activity.result.ActivityResultLauncher

/**
 * Experimental bridge to the Xiaomi / HyperOS Camera app's built-in document mode.
 *
 * IMPORTANT: Xiaomi does not publish an API for Camera -> More -> Documents. Everything here
 * is best-effort intent probing over components that may or may not exist on a given HyperOS
 * build. Nothing in this file is required for the app to work: if every probe fails we simply
 * report "not available" and the user scans with our own CameraX engine instead.
 *
 * What we try, in order:
 *  1. The stock document-scan activity inside com.miui.camera / com.android.camera, if present.
 *  2. A generic ACTION_IMAGE_CAPTURE with the Xiaomi camera package targeted, which at least
 *     opens the stock camera that has the Documents mode in its "More" menu.
 *  3. A generic scan intent (ACTION_VIEW with a scanner-ish mime) as a last resort.
 */
object XiaomiScanner {

    private const val TAG = "zScan/XiaomiScanner"

    private val cameraPackages = listOf(
        "com.miui.camera",
        "com.android.camera",
        "com.miui.camera2"
    )

    /** Candidate components known/attempted for the document-scan screen, most to least likely. */
    private val documentComponents = listOf(
        ComponentName("com.miui.camera", "com.miui.camera.DocumentScanActivity"),
        ComponentName("com.miui.camera", "com.miui.camera.scanner.DocumentScanActivity"),
        ComponentName("com.miui.camera", "com.miui.camera.ScanActivity"),
        ComponentName("com.miui.camera", "com.miui.camera.document.DocumentActivity"),
        ComponentName("com.android.camera", "com.android.camera.DocumentScanActivity")
    )

    private val documentActions = listOf(
        "miui.intent.action.DOCUMENT_SCAN",
        "miui.intent.action.SCAN_DOCUMENT",
        "com.miui.camera.action.DOCUMENT_SCAN",
        "android.media.action.DOCUMENT_SCAN"
    )

    data class Availability(val possible: Boolean, val detail: String)

    /** Cheap capability probe so the UI can grey out the button. */
    fun check(context: Context): Availability {
        val pm = context.packageManager
        val installed = cameraPackages.filter {
            runCatching { pm.getPackageInfo(it, 0) }.isSuccess
        }
        if (installed.isEmpty()) return Availability(false, "No Xiaomi camera package found")

        documentComponents.forEach { component ->
            val resolved = runCatching {
                pm.getActivityInfo(component, 0)
            }.isSuccess
            if (resolved) return Availability(true, "Found ${component.className}")
        }
        documentActions.forEach { action ->
            val intent = Intent(action)
            val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
            if (resolved.isNotEmpty()) return Availability(true, "Handles $action")
        }
        // Camera exists but no document entry point: Photos mode can still be opened.
        return Availability(true, "Only stock camera capture available (${installed.first()})")
    }

    /**
     * Tries to launch Xiaomi document mode. Returns true if an intent was launched.
     * [onFallbackCaptureFile] supplies the target file for the plain capture fallback.
     */
    fun launch(
        activity: Activity,
        launcher: ActivityResultLauncher<Intent>,
        fallbackCaptureUri: Uri?
    ): Boolean {
        val pm = activity.packageManager

        // 1. Explicit document-scan components.
        documentComponents.forEach { component ->
            if (runCatching { pm.getActivityInfo(component, 0) }.isSuccess) {
                val intent = Intent().apply {
                    setComponent(component)
                    putExtra("scan_mode", "document")
                    putExtra("document_mode", true)
                }
                return tryLaunch(activity, launcher, intent)
            }
        }

        // 2. Implicit document-scan actions, restricted to the Xiaomi camera packages.
        documentActions.forEach { action ->
            val intent = Intent(action)
            val candidates = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
            if (candidates.isNotEmpty()) {
                val pkg = cameraPackages.firstOrNull { p -> candidates.any { it.activityInfo.packageName == p } }
                if (pkg != null) intent.setPackage(pkg)
                return tryLaunch(activity, launcher, intent)
            }
        }

        // 3. Plain capture through the stock camera (user then picks "Documents" in More menu).
        if (fallbackCaptureUri != null) {
            cameraPackages.forEach { pkg ->
                if (runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess) {
                    val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                        setPackage(pkg)
                        putExtra(MediaStore.EXTRA_OUTPUT, fallbackCaptureUri)
                        addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    }
                    if (tryLaunch(activity, launcher, intent)) return true
                }
            }
        }
        return false
    }

    private fun tryLaunch(
        activity: Activity,
        launcher: ActivityResultLauncher<Intent>,
        intent: Intent
    ): Boolean = try {
        launcher.launch(intent)
        true
    } catch (e: ActivityNotFoundException) {
        Log.d(TAG, "Not handled: ${intent.action ?: intent.component} (${e.message})")
        false
    } catch (t: Throwable) {
        Log.w(TAG, "Launch failed: ${t.message}")
        false
    }

    /** Direct the user to the stock camera app if a custom intent cannot be constructed. */
    fun openStockCamera(context: Context): Boolean {
        val launch = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        return runCatching {
            context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }
}
