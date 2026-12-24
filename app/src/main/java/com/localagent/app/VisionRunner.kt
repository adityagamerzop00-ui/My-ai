package com.localagent.app

import android.accessibilityservice.AccessibilityService
import com.localagent.accessibility.ScreenEyes
import com.localagent.accessibility.Selector
import com.localagent.accessibility.UiDriver
import com.localagent.exec.AgentAccessibilityService
import com.localagent.exec.AgentDispatchers
import com.localagent.intent.AppCatalog
import com.localagent.intent.FastResult
import com.localagent.intent.LlmEngine
import com.localagent.log.FridayLog
import com.localagent.providers.ProviderRegistry
import com.localagent.routing.NegationGuard
import com.localagent.routing.RouterLog
import com.localagent.routing.RouterTrace
import com.localagent.routing.VisionStage
import com.localagent.routing.VisionSteps
import com.localagent.security.ConfirmationGate
import com.localagent.security.ConfirmPrompt
import com.localagent.security.PiiRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The eyes-plus-Gemini loop (0.5.4, opt-in): look at the screen, ask the configured cloud model
 * (Gemini with the user's vault API key) for the next touch, tap it locally, look again.
 * Returns null — silently falling through to the normal chain — whenever it is off, unconfigured,
 * the command is not a touch task, the screen service is unavailable, or the provider fails.
 * Touches are physical (UiDriver); destructive labels and sensitive typing still ask first.
 */
class VisionRunner(
    private val providers: ProviderRegistry,
    private val enabled: () -> Boolean,
    private val maxSteps: Int = 5,
    /** 0.6.0 local eyes: when no cloud provider is usable, the on-phone 1.5B picks the taps
     *  from the screen dump instead (offline, no API key; slower and less sharp than Gemini). */
    private val localLlm: LlmEngine? = null
) : VisionStage {

    private sealed interface Outcome {
        data class Continued(val history: String) : Outcome
        data class Terminal(val reply: String?) : Outcome
    }

    override suspend fun run(task: String, trace: RouterTrace?): FastResult? {
        if (!enabled()) return null
        // Deterministic negation guard first: a negated command never reaches the cloud planner.
        if (NegationGuard.isNegated(task)) { FridayLog.i("VISION", "negated command -> local chain"); return null }
        // 0.6.1: the eyes are the general think-and-do fallback — every command the deterministic
        // layers could not handle reaches this stage. Only a clear pure information question
        // (no action, no on-screen reference) skips vision for the 1.5B chat/web-search path.
        if (VisionSteps.looksLikePureQuestion(task) && !VisionSteps.looksLikeTouchTask(task) && !inEditorApp()) return null
        val useLocal = providers.usable().isEmpty()
        if (useLocal && localLlm == null) {
            FridayLog.i("VISION", "no usable cloud provider and no local model (save a gemini_key or load the 1.5B) -> local chain")
            return null
        }
        val planModel = if (useLocal) RouterLog.Model.QWEN_15B else RouterLog.Model.GEMINI
        val planRoute = if (useLocal) "local" else "cloud_gemini"
        val svc = AgentAccessibilityService.instance ?: run {
            FridayLog.i("VISION", "screen control off -> local chain"); return null
        }
        val safeTask = PiiRedactor.redact(task)
        val history = mutableListOf<String>()
        var tappedAny = false   // a fail before the first executed step falls through to the 1.5B path
        var lastHash = 0; var unchanged = 0
        try {
            for (stepNo in 1..maxSteps) {
                val dump = withContext(AgentDispatchers.ui) { ScreenEyes.dump(svc) } ?: return null
                val hash = dump.text.hashCode()
                if (hash == lastHash) { if (++unchanged >= 2) return terminal(trace, "fail", "The screen isn't changing, so I stopped instead of tapping blindly.", planModel, planRoute) }
                else unchanged = 0
                lastHash = hash
                val image = if (useLocal) null else runCatching { ScreenEyes.screenshotBase64(svc) }.getOrNull()
                val prompt = VisionSteps.buildPrompt(safeTask, PiiRedactor.redact(dump.text), history, image != null)
                FridayLog.i("VISION", "step $stepNo ask (${if (useLocal) "local 1.5B, dump only" else if (image != null) "photo+dump" else "dump only"}, ${dump.pkg})")
                val raw = if (useLocal) {
                    withTimeoutOrNull(20_000) { localLlm!!.complete(VisionSteps.SYSTEM + "\n\n" + prompt, "", 256) }
                        ?.takeIf { it.isNotBlank() }
                        ?: run { FridayLog.w("VISION", "local model gave nothing -> local chain"); return null }
                } else providers.complete(prompt, VisionSteps.SYSTEM, imageBase64 = image)
                    .getOrElse { FridayLog.w("VISION", "provider failed: ${it.message}"); return null }.second
                val step = VisionSteps.parseStep(raw) ?: run {
                    FridayLog.w("VISION", "undecodable step: ${raw.take(160)}")
                    if (stepNo == 1 && !tappedAny) return null   // nothing done yet: let the 1.5B tools/chat try
                    return terminal(trace, "fail", "I looked at the screen but couldn't decide the next tap.", planModel, planRoute)
                }
                FridayLog.i("VISION", "step $stepNo -> ${step.action} label=${step.label} at=${step.x},${step.y}")
                trace?.apply { model = planModel; route = planRoute; action = step.action; reason("vision") }
                when (step.action) {
                    "done", "reply" -> return FastResult.Reply(step.say ?: "Done.")
                    "fail" -> if (!tappedAny) return null   // model's verdict before touching anything: escalate to the 1.5B path
                              else return FastResult.Reply(step.say ?: "I couldn't work that out from the screen.")
                }
                when (val out = execute(svc, step, dump)) {
                    is Outcome.Continued -> { tappedAny = true; history += out.history; delay(900) }
                    is Outcome.Terminal -> {
                        if (trace != null && out.reply?.contains("Should I") == true) trace.needsConfirm()
                        return FastResult.Reply(out.reply)
                    }
                }
            }
        } catch (e: CancellationException) { throw e } catch (t: Throwable) {
            FridayLog.e("VISION", "runner failed", t); return null
        }
        return terminal(trace, "fail", "I looked at the screen several times but couldn't finish that. Say it again and I'll keep trying from here.", planModel, planRoute)
    }

    private fun terminal(trace: RouterTrace?, action: String, say: String,
                         model: String = RouterLog.Model.GEMINI, route: String = "cloud_gemini"): FastResult {
        trace?.apply { this.model = model; this.route = route; this.action = action; reason("vision") }
        return FastResult.Reply(say)
    }

    /** Packages of the editor apps the vision planner is most useful in (already-open = task implied). */
    private fun inEditorApp(): Boolean {
        val fg = AgentAccessibilityService.foreground.value
        if (fg.isEmpty()) return false
        return EDITOR_KEYS.any { k -> AppCatalog.ALL.firstOrNull { it.key == k }?.packages?.contains(fg) == true }
    }

    private suspend fun execute(svc: AgentAccessibilityService, step: VisionSteps.Step, dump: VisionSteps.ScreenDump): Outcome =
        withContext(AgentDispatchers.ui) {
            when (step.action) {
                "back" -> Outcome.Continued(if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) "back" else "back (refused)")
                "home" -> Outcome.Continued(if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) "home" else "home (refused)")
                "scroll" -> {
                    // UiDriver.swipe(up=true) moves the finger up = content scrolls down.
                    val up = step.direction != "up"
                    Outcome.Continued(if (UiDriver.swipe(svc, up = up)) "scroll ${step.direction ?: "down"}" else "scroll refused")
                }
                "type" -> typeStep(svc, step)
                "tap" -> tapStep(svc, step, dump)
                else -> Outcome.Terminal("I couldn't do that step.")
            }
        }

    private suspend fun tapStep(svc: AgentAccessibilityService, step: VisionSteps.Step, dump: VisionSteps.ScreenDump): Outcome {
        val label = step.label
        val node = label?.let {
            svc.rootInActiveWindow?.findAccessibilityNodeInfosByText(it)?.firstOrNull { n -> n.isVisibleToUser }
                ?: UiDriver.find(svc, Selector(text = it, desc = it))
        }
        if (node != null && label != null) {
            val kind = ConfirmPrompt.classifyLabel(label)
            if (kind != null) {
                ConfirmPrompt.ask(kind, "Tap \"$label\"") { if (UiDriver.tap(svc, node)) "Done." else "That didn't work." }
                return Outcome.Terminal("Should I tap \"$label\"?")
            }
            return if (UiDriver.tap(svc, node)) Outcome.Continued("tapped \"$label\"")
            else Outcome.Terminal("I tried to tap \"$label\" but it didn't work.")
        }
        val x = step.x; val y = step.y
        if (x != null && y != null) {
            val dm = svc.resources.displayMetrics
            val px = x / 1000f * dump.width; val py = y / 1000f * dump.height
            return if (UiDriver.tapAt(svc, px, py)) Outcome.Continued("tapped at ($x,$y)")
            else Outcome.Terminal("That tap (${x},${y}) didn't work.")
        }
        return Outcome.Terminal(if (label != null) "I can't see \"$label\" on the screen." else "I couldn't tell what to tap next.")
    }

    private suspend fun typeStep(svc: AgentAccessibilityService, step: VisionSteps.Step): Outcome {
        val text = step.text ?: return Outcome.Terminal("I have nothing to type.")
        if (ConfirmationGate.classifyText(text) == ConfirmationGate.Level.SENSITIVE) {
            val shown = text.take(40)
            ConfirmPrompt.ask(ConfirmPrompt.Kind.OTHER, "Type \"$shown\"") {
                val field = editableField(svc) ?: return@ask "I couldn't find a text field."
                if (UiDriver.type(field, text)) "Typed." else "That didn't work."
            }
            return Outcome.Terminal("Should I type \"$shown\"?")
        }
        val field = editableField(svc) ?: return Outcome.Terminal("I can't find a text field to type into.")
        return if (UiDriver.type(field, text)) Outcome.Continued("typed \"$text\"")
        else Outcome.Terminal("Typing didn't work.")
    }

    private fun editableField(svc: AgentAccessibilityService) =
        UiDriver.snapshot(svc.root())?.second?.firstOrNull { it.first.editable }?.second

    private companion object {
        val EDITOR_KEYS = setOf("capcut", "inshot", "kinemaster", "canva")
    }
}
