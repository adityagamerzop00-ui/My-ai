package com.localagent.exec

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import com.localagent.intent.Step
import kotlinx.coroutines.withContext

/** Result of running one step's side effect (verification is separate). */
sealed interface AdapterResult {
    object Done : AdapterResult
    data class Failed(val reason: String, val retryable: Boolean = true) : AdapterResult
    data class NeedsUser(val say: String) : AdapterResult        // blocked on the user (permission, service off): task fails
    data class Handoff(val say: String) : AdapterResult          // our part is done, the user finishes it (settings panel)
}

/** One adapter per Step.Kind. Each one switches to its own dispatcher; callers never block. */
interface StepAdapter { suspend fun run(step: Step): AdapterResult }

/** System intents: deterministic and fast, the preferred path. Runs on the device thread. */
class IntentAdapter(private val ctx: Context) : StepAdapter {
    override suspend fun run(step: Step): AdapterResult = withContext(AgentDispatchers.device) {
        val p = step.payload
        val action = p["action"] as String
        val intent = if (action == "launch") {
            ctx.packageManager.getLaunchIntentForPackage(p["package"] as String)
                ?: return@withContext AdapterResult.Failed("app not installed", retryable = false)
        } else Intent(action).apply {
            (p["uri"] as? String)?.let { data = Uri.parse(it) }
            (p["package"] as? String)?.let { setPackage(it) }
            when (action) {
                AlarmClock.ACTION_SET_ALARM -> {
                    putExtra(AlarmClock.EXTRA_HOUR, p["hour"] as Int); putExtra(AlarmClock.EXTRA_MINUTES, p["minutes"] as Int)
                    (p["message"] as? String)?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                }
                AlarmClock.ACTION_SET_TIMER -> {
                    putExtra(AlarmClock.EXTRA_LENGTH, p["length"] as Int)
                    (p["message"] as? String)?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                }
                "android.media.action.MEDIA_PLAY_FROM_SEARCH" -> {
                    putExtra(android.app.SearchManager.QUERY, p["query"] as String)
                    putExtra("android.intent.extra.focus", "vnd.android.cursor.item/*")
                }
                Intent.ACTION_SENDTO -> (p["sms_body"] as? String)?.let { putExtra("sms_body", it) }
            }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(intent); AdapterResult.Done }
        catch (e: ActivityNotFoundException) { AdapterResult.Failed("no app handles $action", retryable = false) }
        catch (e: SecurityException) { AdapterResult.NeedsUser("I need permission for that. Check the app's permissions.") }
    }
}

/**
 * Drives the UI through the accessibility service on the dedicated ui thread.
 * Payload ops: click {text|contentDesc|viewId}, set_text {viewId|hint, value}, scroll {direction}, global {back|home|recents}.
 */
class AccessibilityAdapter(private val waitForNodeMs: Long = 3000) : StepAdapter {
    override suspend fun run(step: Step): AdapterResult = withContext(AgentDispatchers.ui) {
        val svc = AgentAccessibilityService.instance ?: return@withContext AdapterResult.NeedsUser("Turn on the assistant's accessibility service in Settings.")
        val p = step.payload
        when (p["op"]) {
            "global" -> {
                val g = when (p["action"]) { "back" -> AccessibilityService.GLOBAL_ACTION_BACK; "home" -> AccessibilityService.GLOBAL_ACTION_HOME
                                             "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS; "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS; else -> return@withContext AdapterResult.Failed("bad global", false) }
                if (svc.performGlobalAction(g)) AdapterResult.Done else AdapterResult.Failed("global action refused")
            }
            "click" -> {
                val node = NodeFinder.await(svc, p, waitForNodeMs) ?: return@withContext AdapterResult.Failed("target not found")
                if (NodeFinder.clickableAncestor(node)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) AdapterResult.Done
                else AdapterResult.Failed("click refused")
            }
            "set_text" -> {
                val node = NodeFinder.await(svc, p, waitForNodeMs) ?: return@withContext AdapterResult.Failed("field not found")
                val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, p["value"] as String) }
                if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) AdapterResult.Done else AdapterResult.Failed("set text refused")
            }
            "scroll" -> {
                val scrollable = NodeFinder.firstScrollable(svc.root()) ?: return@withContext AdapterResult.Failed("nothing to scroll")
                val a = if (p["direction"] == "up") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                if (scrollable.performAction(a)) AdapterResult.Done else AdapterResult.Failed("scroll refused")
            }
            else -> AdapterResult.Failed("unknown op ${p["op"]}", retryable = false)
        }
    }
}

/** Device controls the app does itself (no UI): torch, settings panels, and hooks into other modules. */
class InternalAdapter(
    private val ctx: Context,
    private val research: suspend (String) -> String,          // Module E
    private val runHabit: suspend (Long) -> Boolean,
    private val speakResult: (String) -> Unit = {}
) : StepAdapter {
    override suspend fun run(step: Step): AdapterResult = withContext(AgentDispatchers.device) {
        val p = step.payload
        when (p["op"]) {
            "toggle" -> toggle(p["setting"] as String, p["on"] as Boolean)
            "research" -> { speakResult(research(p["query"] as String)); AdapterResult.Done }
            "run_habit" -> if (runHabit(p["id"] as Long)) AdapterResult.Done else AdapterResult.Failed("routine failed")
            "schedule" -> {
                val at = p["at"] as Long; val cmd = p["command"] as String; val label = p["label"] as String
                ScheduleStore.schedule(ctx, at, cmd, label)
                val whenStr = java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.US).format(java.util.Date(at))
                speakResult("Scheduled for $whenStr: $cmd")
                AdapterResult.Done
            }
            "cancel_schedule" -> {
                val n = ScheduleStore.cancel(ctx, p["label"] as String)
                speakResult(if (n == 0) "No matching scheduled task." else if (n == 1) "Cancelled that scheduled task." else "Cancelled $n scheduled tasks.")
                AdapterResult.Done
            }
            else -> AdapterResult.Failed("unknown op", retryable = false)
        }
    }

    private fun toggle(setting: String, on: Boolean): AdapterResult = when (setting) {
        "FLASHLIGHT" -> {
            val cm = ctx.getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            if (id == null) AdapterResult.Failed("no flash", false) else { cm.setTorchMode(id, on); AdapterResult.Done }
        }
        // Android 10+ blocks apps from flipping these directly: open the system panel and let the user tap.
        "WIFI" -> panel(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS)
        "BLUETOOTH" -> panel(Settings.ACTION_BLUETOOTH_SETTINGS)
        "AIRPLANE" -> panel(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
        "DND" -> panel(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)
        else -> AdapterResult.Failed("unsupported setting", false)
    }

    private fun panel(action: String): AdapterResult {
        ctx.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return AdapterResult.Handoff("I've opened the setting for you.")
    }
}
