package com.localagent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.ScreenshotHardwareBuffer
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.view.Display
import com.localagent.exec.AgentAccessibilityService
import com.localagent.exec.AgentDispatchers
import com.localagent.log.FridayLog
import com.localagent.routing.VisionSteps
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Friday's eyes. Two views of the foreground screen:
 *  - [dump]: the accessibility element list (labels, flags, tap points) — works on every Android
 *    version, no pixels leave the phone when only the dump is used in a prompt;
 *  - [screenshotBase64]: a real photo of the screen (API 30+, scaled to 800px wide) for the vision
 *    model, only captured when the Gemini-vision feature is on and a task actually needs it.
 * Call [dump] from AgentDispatchers.ui (it walks the live tree, like UiDriver).
 */
object ScreenEyes {
    /** Screenshot callbacks (and the PNG encode that follows) run here, off the UI thread. */
    private val shotExec = Executors.newSingleThreadExecutor { r -> Thread(r, "friday-shot").apply { isDaemon = true } }

    fun dump(svc: AgentAccessibilityService): VisionSteps.ScreenDump? {
        val root = svc.root() ?: return null
        val (_, pairs) = UiDriver.snapshot(root) ?: return null
        val dm = svc.resources.displayMetrics
        return VisionSteps.formatDump(
            pkg = root.packageName?.toString().orEmpty(),
            nodes = pairs.map { it.first },
            width = dm.widthPixels, height = dm.heightPixels)
    }

    /** PNG + Base64 (no wrapping) of the current screen, or null below API 30 / on any failure. */
    suspend fun screenshotBase64(svc: AgentAccessibilityService): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        return withContext(AgentDispatchers.ui) {
            suspendCancellableCoroutine { cont ->
                runCatching {
                    svc.takeScreenshot(Display.DEFAULT_DISPLAY, shotExec, object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(info: ScreenshotHardwareBuffer) {
                            val encoded = runCatching { encodePng(info) }.getOrNull()
                            if (encoded == null) FridayLog.w("VISION", "screenshot encode failed")
                            if (cont.isActive) cont.resume(encoded)
                        }
                        override fun onFailure(errorCode: Int) {
                            FridayLog.w("VISION", "screenshot failed code=$errorCode")
                            if (cont.isActive) cont.resume(null)
                        }
                    })
                }.onFailure {
                    FridayLog.w("VISION", "takeScreenshot threw: ${it.message}")
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun encodePng(info: ScreenshotHardwareBuffer): String? {
        val bmp = Bitmap.wrapHardwareBuffer(info.hardwareBuffer, info.colorSpace) ?: return null
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
        bmp.recycle()
        info.hardwareBuffer.close()
        if (copy == null) return null
        val scaled = if (copy.width > 800) {
            val nh = (copy.height.toFloat() * 800f / copy.width).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(copy, 800, nh, true).also { if (it !== copy) copy.recycle() }
        } else copy
        val out = ByteArrayOutputStream()
        val ok = scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
        scaled.recycle()
        if (!ok) return null
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
