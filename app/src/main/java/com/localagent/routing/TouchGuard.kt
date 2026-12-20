package com.localagent.routing

/**
 * 0.6.1: a screen tap only happens when the user's own words ask for one. The 0.5B sometimes labels ordinary
 * commands as ui_action/tap; without this check the dispatcher tapped whatever node matched the label.
 * Pure, unit-tested.
 */
object TouchGuard {
    enum class UiOp { BACK, HOME, RECENTS, NOTIFICATIONS, SCROLL_DOWN, SCROLL_UP, TAP, NONE }

    private val TAP_WORDS = Regex("(?i)\\b(tap|touch|click|press|dabao|dabaao|daba do|dabaiye|dabana|select)\\b|टैप|टच|क्लिक|दबा")

    fun userAskedToTap(userText: String): Boolean = TAP_WORDS.containsMatchIn(userText)

    /** Maps a ui_action command onto one screen operation, or NONE. TAP needs a target and the user's own tap words. */
    fun resolve(cmd: String?, target: String?, userText: String): UiOp {
        val c = cmd?.trim()?.lowercase()?.replace(' ', '_') ?: return UiOp.NONE
        return when {
            c == "back" || c == "go_back" -> UiOp.BACK
            c == "home" || c == "go_home" -> UiOp.HOME
            "recent" in c -> UiOp.RECENTS
            "notification" in c -> UiOp.NOTIFICATIONS
            "scroll_down" in c || "swipe_up" in c -> UiOp.SCROLL_DOWN
            "scroll_up" in c || "swipe_down" in c -> UiOp.SCROLL_UP
            ("tap" in c || "click" in c || "press" in c || "touch" in c) ->
                if (!target.isNullOrBlank() && userAskedToTap(userText)) UiOp.TAP else UiOp.NONE
            else -> UiOp.NONE
        }
    }
}
