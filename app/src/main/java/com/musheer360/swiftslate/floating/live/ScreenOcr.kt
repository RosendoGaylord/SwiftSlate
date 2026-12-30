package com.musheer360.swiftslate.floating.live

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Display
import androidx.annotation.RequiresApi
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Bundled on-device English, Bengali and Hindi Tesseract OCR. No screenshot is written to disk or uploaded. */
internal class ScreenOcr(private val service: AccessibilityService) {
    suspend fun read(screen: ChatScreen): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            LiveReplyDiagnostics.info("OCR", "skipped reason=apiBelow30 sdk=${Build.VERSION.SDK_INT}")
            return ""
        }
        val started = SystemClock.elapsedRealtime()
        val screenshot = capture(screen.target.windowId) ?: return ""
        try {
            return withContext(Dispatchers.Default) {
                val region = Rect(screen.body)
                // Android 14+ captures the target window; older APIs capture the default display.
                if (Build.VERSION.SDK_INT >= 34) region.offset(-screen.windowBounds.left, -screen.windowBounds.top)
                if (!region.intersect(0, 0, screenshot.width, screenshot.height) || region.isEmpty) {
                    LiveReplyDiagnostics.warn(
                        "OCR",
                        "emptyCrop shot=${screenshot.width}x${screenshot.height} body=${screen.body.toShortString()}"
                    )
                    return@withContext ""
                }
                val cropped = Bitmap.createBitmap(screenshot, region.left, region.top, region.width(), region.height())
                try {
                    val path = models()
                    val tess = TessBaseAPI()
                    try {
                        if (!tess.init(path.absolutePath, "eng+ben+hin")) {
                            LiveReplyDiagnostics.warn("OCR", "tessInitFailed")
                            return@withContext ""
                        }
                        tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)
                        tess.setImage(cropped)
                        val text = tess.getUTF8Text().orEmpty().take(4000)
                        val ms = SystemClock.elapsedRealtime() - started
                        LiveReplyDiagnostics.info("OCR", "ok=true chars=${text.length} ms=$ms crop=${region.width()}x${region.height()}")
                        text
                    } finally { tess.recycle() }
                } catch (e: Exception) {
                    LiveReplyDiagnostics.warn("OCR", "error=${e.javaClass.simpleName}")
                    ""
                } finally {
                    if (cropped !== screenshot) cropped.recycle()
                }
            }
        } finally { screenshot.recycle() }
    }

    private fun models(): File = synchronized(modelLock) {
        val parent = File(service.filesDir, "ocr-88169441")
        val folder = File(parent, "tessdata")
        check(folder.isDirectory || folder.mkdirs())
        for ((language, size) in modelSizes) {
            val name = language + ".traineddata"
            val dest = File(folder, name)
            if (!dest.isFile || dest.length() != size) {
                val temp = File(folder, name + ".tmp")
                service.assets.open("tessdata/" + name).use { input ->
                    temp.outputStream().use { output -> input.copyTo(output) }
                }
                check(temp.length() == size)
                if (dest.exists()) check(dest.delete())
                check(temp.renameTo(dest))
            }
        }
        parent
    }

    private companion object {
        val modelLock = Any()
        val modelSizes = mapOf("eng" to 4113088L, "ben" to 855841L, "hin" to 1122751L)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun capture(windowId: Int): Bitmap? =
        suspendCancellableCoroutine { continuation ->
            val callback = object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    val bitmap = try {
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        try { hardware?.copy(Bitmap.Config.ARGB_8888, false) }
                        finally { hardware?.recycle() }
                    } catch (e: Exception) {
                        LiveReplyDiagnostics.warn("OCR", "bitmapCopyError=${e.javaClass.simpleName}")
                        null
                    } finally { buffer.close() }
                    if (continuation.isActive) {
                        continuation.resume(bitmap) { _, value, _ -> value?.recycle() }
                    } else bitmap?.recycle()
                }
                override fun onFailure(errorCode: Int) {
                    LiveReplyDiagnostics.warn("OCR", "captureFailed code=$errorCode win=$windowId sdk=${Build.VERSION.SDK_INT}")
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    service.takeScreenshotOfWindow(windowId, service.mainExecutor, callback)
                } else {
                    service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback)
                }
            } catch (e: Exception) {
                LiveReplyDiagnostics.warn("OCR", "captureThrow=${e.javaClass.simpleName}")
                if (continuation.isActive) continuation.resume(null)
            }
        }
}
