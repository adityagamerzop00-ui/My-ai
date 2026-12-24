package com.localagent.intent

import org.json.JSONObject

/**
 * Raw tool call (from rules or LLM) -> typed, resolved Action. Every failure becomes a Clarify or
 * Unsupported action instead of an exception, so the voice loop always has something to say.
 */
class Validator(
    private val apps: AppResolver,
    private val contacts: ContactResolver,
    private val habits: HabitResolver,
    private val prefs: suspend (String) -> String? = { null }
) {
    data class Raw(val pick: Int, val tool: String, val args: Map<String, Any?>)

    fun parse(json: String): Raw? = runCatching {
        val o = JSONObject(json)
        val a = o.getJSONObject("args")
        Raw(o.optInt("pick", 0), o.getString("tool"), a.keys().asSequence().associateWith { a.get(it) })
    }.getOrNull()

    suspend fun toAction(r: Raw): Action {
        val spec = Tools.byName[r.tool] ?: return Action.Unsupported("unknown tool ${r.tool}")
        spec.params.filter { it.required }.firstOrNull { r.args[it.name]?.toString().isNullOrBlank() }?.let {
            return Action.Clarify(missingQuestion(r.tool, it.name), r.tool)
        }
        fun s(k: String) = r.args[k]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        fun i(k: String) = (r.args[k] as? Number)?.toInt() ?: s(k)?.toIntOrNull()
        fun inRange(k: String): Int? {
            val t = spec.params.first { it.name == k }.type as ParamType.IntRange
            return i(k)?.takeIf { it in t.min..t.max }
        }

        return when (r.tool) {
            "open_app" -> apps.resolve(s("app")!!)?.let { Action.OpenApp(it.first, it.second) }
                ?: Action.Clarify("I couldn't find an app called ${s("app")}. Which app?", r.tool)
            "search_media" -> {
                val app = (s("app") ?: prefs("music_app"))?.let { apps.resolve(it)?.first }
                Action.SearchMedia(s("query")!!, enumOr(s("type"), MediaType.ANY), app)
            }
            "call" -> contact(s("contact")!!, r.tool) { n, num -> Action.Call(n, num) }
            "send_message" -> {
                val app = (s("app") ?: prefs("message_app"))?.let { apps.resolve(it)?.first }
                contact(s("contact")!!, r.tool) { n, num -> Action.SendMessage(n, num, s("text")!!, app) }
            }
            "set_alarm" -> {
                val h = inRange("hour"); val m = inRange("minute")
                if (h == null || m == null) Action.Clarify("What time should the alarm be?", r.tool)
                else Action.SetAlarm(h, m, s("label"))
            }
            "set_timer" -> inRange("seconds")?.let { Action.SetTimer(it, s("label")) }
                ?: Action.Clarify("How long should the timer be?", r.tool)
            "toggle_setting" -> {
                val st = enumOrNull<Setting>(s("setting")) ?: return Action.Unsupported("unknown setting")
                Action.ToggleSetting(st, r.args["on"] == true || s("on") == "true")
            }
            "ui_action" -> {
                val cmd = s("command")!!.lowercase().replace(' ', '_')
                if (cmd !in UI_COMMANDS) Action.Unsupported("ui command $cmd")
                else {
                    val target = s("text")?.takeIf { cmd == "tap" }
                    if (cmd == "tap" && target == null) Action.Clarify("What should I tap?", r.tool)
                    else {
                        val appArg = s("app")
                        val resolved = appArg?.let { apps.resolve(it) }
                        if (appArg != null && resolved == null) Action.Clarify("I couldn't find an app called $appArg. Which app?", r.tool)
                        else Action.UiAction(cmd, target, resolved?.first)
                    }
                }
            }
            "open_link" -> {
                val u = s("url")?.trim()?.trimEnd('.', ',', '!', '?')
                if (u.isNullOrEmpty()) Action.Clarify("Which link should I open?", r.tool)
                else {
                    val full = if (u.contains("://")) u else "https://$u"
                    if (full.substringAfter("://").contains('.')) Action.OpenLink(full)
                    else Action.Clarify("That doesn't look like a link I can open.", r.tool)
                }
            }
            "schedule_task" -> {
                val atSec = inRange("at")
                val cmd = s("command")?.takeIf { it.isNotBlank() }
                if (atSec == null || cmd == null) Action.Clarify("What should I run, and when?", r.tool)
                else {
                    val at = atSec * 1000L
                    if (at <= System.currentTimeMillis()) Action.Clarify("That time is already past. When should I run it?", r.tool)
                    else Action.ScheduleTask(cmd, at, s("label")?.takeIf { it.isNotBlank() } ?: cmd.take(24))
                }
            }
            "cancel_schedule" -> Action.CancelSchedule(s("label") ?: "")
            "navigate" -> Action.Navigate(s("destination")!!, enumOr(s("mode"), TravelMode.DRIVE))
            "web_search" -> Action.WebSearch(s("query")!!)
            "run_routine" -> habits.resolve(s("name")!!)?.let { Action.RunHabit(it.first, it.second) }
                ?: Action.Clarify("I don't have a routine called ${s("name")}. Which one?", r.tool)
            "reply" -> Action.Reply(s("text")!!)
            "clarify" -> Action.Clarify(s("question")!!, null)
            else -> Action.Unsupported(r.tool)
        }
    }

    private inline fun contact(spoken: String, tool: String, make: (String, String) -> Action): Action {
        val hits = contacts.resolve(spoken)
        return when {
            hits.isEmpty() -> Action.Clarify("I can't find $spoken in your contacts. Who do you mean?", tool)
            // Two different people match the spoken name equally well (e.g. "Rahul" -> Rahul S, Rahul K): ask.
            hits.size > 1 && hits.take(2).all { it.first.lowercase().startsWith(spoken.lowercase()) } ->
                Action.Clarify("Do you mean ${hits[0].first} or ${hits[1].first}?", tool)
            else -> make(hits[0].first, hits[0].second)
        }
    }

    private inline fun <reified E : Enum<E>> enumOrNull(v: String?): E? =
        v?.let { runCatching { enumValueOf<E>(it.uppercase()) }.getOrNull() }
    private inline fun <reified E : Enum<E>> enumOr(v: String?, d: E): E = enumOrNull<E>(v) ?: d

    private fun missingQuestion(tool: String, param: String) = when ("$tool.$param") {
        "send_message.contact", "call.contact" -> "Who should I contact?"
        "send_message.text" -> "What should the message say?"
        "set_timer.seconds" -> "How long should the timer be?"
        "navigate.destination" -> "Where to?"
        else -> "What $param do you want?"
    }

    companion object {
        /** Commands the ui_action tool (and Action.UiAction) accepts; one source for validator + planner. */
        val UI_COMMANDS = setOf("tap", "scroll_down", "scroll_up", "back", "home", "recents", "notifications")
    }
}
