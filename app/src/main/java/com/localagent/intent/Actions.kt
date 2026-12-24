package com.localagent.intent

/**
 * The only things the agent can do. The LLM never emits shell commands or raw UI taps:
 * it picks one of these, the validator checks it, and the planner turns it into steps.
 */
sealed interface Action {
    val risk: Risk

    data class OpenApp(val packageName: String, val label: String) : Action { override val risk = Risk.SAFE }
    data class SearchMedia(val query: String, val mediaType: MediaType, val packageName: String?) : Action { override val risk = Risk.SAFE }
    data class Call(val contactName: String, val number: String) : Action { override val risk = Risk.CONFIRM }
    data class SendMessage(val contactName: String, val number: String, val text: String, val packageName: String?) : Action { override val risk = Risk.CONFIRM }
    data class SetAlarm(val hour: Int, val minute: Int, val label: String?) : Action { override val risk = Risk.SAFE }
    data class SetTimer(val seconds: Int, val label: String?) : Action { override val risk = Risk.SAFE }
    data class ToggleSetting(val setting: Setting, val on: Boolean) : Action { override val risk = Risk.SAFE }
    data class Navigate(val destination: String, val mode: TravelMode) : Action { override val risk = Risk.SAFE }
    /**
     * Physical-touch UI action in the foreground app (tap a label, scroll, back/home...), optionally
     * opening [appPackage] (resolved via AppCatalog) first. This is the only way in-app work such as
     * video editing (CapCut & friends) is done: real touches in the real app, never a script.
     * [command] is one of tap/scroll_down/scroll_up/back/home/recents/notifications; [target] is the tap label.
     */
    data class UiAction(val command: String, val target: String? = null, val appPackage: String? = null) : Action { override val risk = Risk.SAFE }
    /** Run [command] (a voice command) at [atMillis] via WorkManager -> AgentService (0.6.0 scheduler). */
    data class ScheduleTask(val command: String, val atMillis: Long, val label: String) : Action { override val risk = Risk.SAFE }
    /** Cancel scheduled task(s) matching [label] (empty label = all). */
    data class CancelSchedule(val label: String) : Action { override val risk = Risk.SAFE }
    /** Open [url] (Instagram reel/post, YouTube video, any link) in its app or browser (0.6.1). */
    data class OpenLink(val url: String) : Action { override val risk = Risk.SAFE }
    data class WebSearch(val query: String) : Action { override val risk = Risk.SAFE }      // goes through Module E
    data class RunHabit(val habitId: Long, val name: String) : Action { override val risk = Risk.SAFE }
    /** A learned skill run (stage-1 router); its steps are planned by the skill executor, not the Planner. */
    data class RunSkill(val skillId: String, val name: String) : Action { override val risk = Risk.SAFE }
    data class Reply(val text: String) : Action { override val risk = Risk.SAFE }          // answer, no device action
    data class Clarify(val question: String, val pendingTool: String?) : Action { override val risk = Risk.SAFE }
    data class Unsupported(val reason: String) : Action { override val risk = Risk.SAFE }
}

enum class Risk { SAFE, CONFIRM }
enum class MediaType { MUSIC, VIDEO, PODCAST, ANY }
enum class Setting { WIFI, BLUETOOTH, FLASHLIGHT, DND, AIRPLANE, BRIGHTNESS_MAX, BRIGHTNESS_MIN }
enum class TravelMode { DRIVE, WALK, TRANSIT, BIKE }

/** What the router hands back: the action, which transcript it used, and where it came from. */
data class Decision(val action: Action, val transcript: String, val source: Source, val latencyMs: Long) {
    enum class Source { RULE, LLM, CONFIRMATION }
}
