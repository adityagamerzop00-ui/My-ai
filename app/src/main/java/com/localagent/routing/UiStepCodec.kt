package com.localagent.routing

import org.json.JSONArray
import org.json.JSONObject

/**
 * [UiStep] list <-> JSON, for the task journal: when a touch sequence stops part-way (missing
 * label, refused tap, app hiccup), the remaining steps are persisted so "continue / aage badhao"
 * resumes exactly there. Decoding is forgiving — unknown entries are skipped, never fatal.
 */
object UiStepCodec {
    fun encode(steps: List<UiStep>): String {
        val arr = JSONArray()
        for (s in steps) arr.put(when (s) {
            is UiStep.OpenApp -> JSONObject().put("t", "open").put("v", s.spoken)
            is UiStep.Tap -> JSONObject().put("t", "tap").put("v", s.label)
            UiStep.ScrollDown -> JSONObject().put("t", "scroll_down")
            UiStep.ScrollUp -> JSONObject().put("t", "scroll_up")
            UiStep.Back -> JSONObject().put("t", "back")
            UiStep.Home -> JSONObject().put("t", "home")
            UiStep.Recents -> JSONObject().put("t", "recents")
            UiStep.Notifications -> JSONObject().put("t", "notifications")
        })
        return arr.toString()
    }

    fun decode(json: String?): List<UiStep> {
        if (json.isNullOrBlank()) return emptyList()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<UiStep>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            when (o.optString("t")) {
                "open" -> o.optString("v").takeIf { it.isNotEmpty() }?.let { out += UiStep.OpenApp(it) }
                "tap" -> o.optString("v").takeIf { it.isNotEmpty() }?.let { out += UiStep.Tap(it) }
                "scroll_down" -> out += UiStep.ScrollDown
                "scroll_up" -> out += UiStep.ScrollUp
                "back" -> out += UiStep.Back
                "home" -> out += UiStep.Home
                "recents" -> out += UiStep.Recents
                "notifications" -> out += UiStep.Notifications
            }
        }
        return out
    }
}
