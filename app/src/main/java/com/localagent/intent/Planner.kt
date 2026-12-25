package com.localagent.intent

/**
 * Action -> ordered steps for Module D. Each step says what to do and what the screen should show after,
 * so the verification loop knows what "worked" means. Prefer system intents (deterministic, no UI driving);
 * fall back to accessibility steps only where no intent exists.
 */
data class Step(val kind: Kind, val payload: Map<String, Any?>, val expect: Expectation?) {
    enum class Kind { INTENT, ACCESSIBILITY, SPEAK, INTERNAL }
}
data class Expectation(val packageName: String? = null, val textVisible: String? = null, val timeoutMs: Long = 4000)

object Planner {
    fun plan(a: Action): List<Step> = when (a) {
        is Action.OpenApp -> listOf(intent("launch", "package" to a.packageName, expect = Expectation(a.packageName)))
        is Action.SearchMedia -> listOf(intent("android.media.action.MEDIA_PLAY_FROM_SEARCH",
            "query" to a.query, "package" to a.packageName, "focus" to a.mediaType.name,
            expect = Expectation(a.packageName)))
        is Action.Call -> listOf(intent("android.intent.action.CALL", "uri" to "tel:${a.number}",
            expect = Expectation(textVisible = a.contactName, timeoutMs = 6000)))
        is Action.SendMessage ->
            if (a.packageName == "com.whatsapp") listOf(
                intent("android.intent.action.VIEW", "uri" to "https://wa.me/${a.number.filter(Char::isDigit)}?text=${java.net.URLEncoder.encode(a.text, "UTF-8")}",
                    expect = Expectation("com.whatsapp", textVisible = a.text.take(20))),
                Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "click", "contentDesc" to "Send"), Expectation("com.whatsapp")))
            else listOf(intent("android.intent.action.SENDTO", "uri" to "smsto:${a.number}", "sms_body" to a.text,
                    expect = Expectation(textVisible = a.text.take(20))),
                Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "click", "contentDesc" to "Send"), null))
        is Action.SetAlarm -> listOf(intent("android.intent.action.SET_ALARM",
            "hour" to a.hour, "minutes" to a.minute, "message" to a.label, "skip_ui" to true, expect = null))
        is Action.SetTimer -> listOf(intent("android.intent.action.SET_TIMER",
            "length" to a.seconds, "message" to a.label, "skip_ui" to true, expect = null))
        is Action.ToggleSetting -> listOf(Step(Step.Kind.INTERNAL, mapOf("op" to "toggle", "setting" to a.setting.name, "on" to a.on), null))
        // Physical touches in the foreground app: optionally launch the target app (AppCatalog package,
        // verified foreground) then touch. No script or media-library shortcut is ever substituted.
        is Action.UiAction -> {
            val steps = mutableListOf<Step>()
            a.appPackage?.let { steps += intent("launch", "package" to it, expect = Expectation(it)) }
            when (a.command) {
                "tap" -> steps += Step(Step.Kind.ACCESSIBILITY,
                    mapOf("op" to "click", "text" to a.target),
                    a.appPackage?.let { Expectation(it) })
                "scroll_down" -> steps += Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "scroll", "direction" to "down"), null)
                "scroll_up" -> steps += Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "scroll", "direction" to "up"), null)
                "back" -> steps += Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "global", "action" to "back"), null)
                "home" -> steps += Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "global", "action" to "home"), null)
                "recents" -> steps += Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "global", "action" to "recents"), null)
                "notifications" -> steps += Step(Step.Kind.ACCESSIBILITY, mapOf("op" to "global", "action" to "notifications"), null)
                else -> Unit
            }
            steps
        }
        is Action.Navigate -> listOf(intent("android.intent.action.VIEW",
            "uri" to "google.navigation:q=${java.net.URLEncoder.encode(a.destination, "UTF-8")}&mode=${modeCode(a.mode)}",
            expect = Expectation("com.google.android.apps.maps")))
        is Action.WebSearch -> listOf(Step(Step.Kind.INTERNAL, mapOf("op" to "research", "query" to a.query), null))
        is Action.RunHabit -> listOf(Step(Step.Kind.INTERNAL, mapOf("op" to "run_habit", "id" to a.habitId), null))
        is Action.OpenLink -> listOf(intent("android.intent.action.VIEW", "uri" to a.url, expect = null))
        is Action.ScheduleTask -> listOf(Step(Step.Kind.INTERNAL,
            mapOf("op" to "schedule", "at" to a.atMillis, "command" to a.command, "label" to a.label), null))
        is Action.CancelSchedule -> listOf(Step(Step.Kind.INTERNAL,
            mapOf("op" to "cancel_schedule", "label" to a.label), null))
        is Action.Reply, is Action.Clarify, is Action.Unsupported, is Action.RunSkill -> emptyList()
    }

    private fun intent(action: String, vararg extras: Pair<String, Any?>, expect: Expectation?) =
        Step(Step.Kind.INTENT, mapOf("action" to action) + extras.toMap(), expect)

    private fun modeCode(m: TravelMode) = when (m) { TravelMode.DRIVE -> "d"; TravelMode.WALK -> "w"; TravelMode.BIKE -> "b"; TravelMode.TRANSIT -> "r" }
}
