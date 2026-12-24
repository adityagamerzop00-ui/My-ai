package com.localagent.intent

/** Typed argument definitions. One registry drives the prompt, the grammar and the parser, so they never drift apart. */
sealed interface ParamType {
    object Str : ParamType
    data class IntRange(val min: Int, val max: Int) : ParamType
    object Bool : ParamType
    data class Enum(val values: List<String>) : ParamType
}

data class Param(val name: String, val type: ParamType, val required: Boolean = true, val hint: String = "")

data class ToolSpec(val name: String, val description: String, val params: List<Param>, val example: String)

object Tools {
    val ALL: List<ToolSpec> = listOf(
        ToolSpec("open_app", "Open an app; use its package from the App map when listed, else its name", listOf(Param("app", ParamType.Str, hint = "package or app name")),
            """{"tool":"open_app","args":{"app":"com.google.android.youtube"}}"""),
        ToolSpec("search_media", "Play or search songs, videos, podcasts", listOf(
            Param("query", ParamType.Str),
            Param("type", ParamType.Enum(MediaType.values().map { it.name.lowercase() })),
            Param("app", ParamType.Str, required = false)),
            """{"tool":"search_media","args":{"query":"lofi beats","type":"music","app":"youtube music"}}"""),
        ToolSpec("call", "Phone call a contact", listOf(Param("contact", ParamType.Str)),
            """{"tool":"call","args":{"contact":"mom"}}"""),
        ToolSpec("send_message", "Send a text/WhatsApp message", listOf(
            Param("contact", ParamType.Str), Param("text", ParamType.Str), Param("app", ParamType.Str, required = false)),
            """{"tool":"send_message","args":{"contact":"rahul","text":"running late","app":"whatsapp"}}"""),
        ToolSpec("set_alarm", "Set an alarm at a clock time (24h)", listOf(
            Param("hour", ParamType.IntRange(0, 23)), Param("minute", ParamType.IntRange(0, 59)), Param("label", ParamType.Str, required = false)),
            """{"tool":"set_alarm","args":{"hour":6,"minute":30}}"""),
        ToolSpec("set_timer", "Start a countdown timer", listOf(
            Param("seconds", ParamType.IntRange(1, 86_400)), Param("label", ParamType.Str, required = false)),
            """{"tool":"set_timer","args":{"seconds":300}}"""),
        ToolSpec("toggle_setting", "Turn a phone setting on or off", listOf(
            Param("setting", ParamType.Enum(Setting.values().map { it.name.lowercase() })), Param("on", ParamType.Bool)),
            """{"tool":"toggle_setting","args":{"setting":"flashlight","on":true}}"""),
        ToolSpec("ui_action", "Physical touch in the foreground app: tap a label, scroll, back/home/recents/notifications. Use for in-app steps (e.g. CapCut editing: open the editor, tap New project/Text/Export). Never for opening an app from scratch (use open_app)", listOf(
            Param("command", ParamType.Enum(listOf("tap", "scroll_down", "scroll_up", "back", "home", "recents", "notifications"))),
            Param("text", ParamType.Str, required = false, hint = "on-screen label to tap"),
            Param("app", ParamType.Str, required = false, hint = "app to open first, name or package")),
            """{"tool":"ui_action","args":{"command":"tap","text":"Text","app":"capcut"}}"""),
        ToolSpec("open_link", "Open a web link in its app or browser (an Instagram reel/post opens in Instagram, a YouTube video in YouTube)", listOf(Param("url", ParamType.Str)),
            """{"tool":"open_link","args":{"url":"https://www.instagram.com/reel/ABC123/"}}"""),
        ToolSpec("schedule_task", "Run a voice command later at a future time. args: command = the command to run then, at = Unix epoch SECONDS, label = short name", listOf(
            Param("command", ParamType.Str),
            Param("at", ParamType.IntRange(0, 2147483647)),
            Param("label", ParamType.Str, required = false)),
            """{"tool":"schedule_task","args":{"command":"open whatsapp","at":1766500000,"label":"whatsapp"}}"""),
        ToolSpec("cancel_schedule", "Cancel scheduled task(s) by label (empty cancels all)", listOf(Param("label", ParamType.Str, required = false)),
            """{"tool":"cancel_schedule","args":{"label":"whatsapp"}}"""),
        ToolSpec("navigate", "Directions to a place", listOf(
            Param("destination", ParamType.Str), Param("mode", ParamType.Enum(TravelMode.values().map { it.name.lowercase() }), required = false)),
            """{"tool":"navigate","args":{"destination":"railway station","mode":"drive"}}"""),
        ToolSpec("web_search", "Look up public information online", listOf(Param("query", ParamType.Str)),
            """{"tool":"web_search","args":{"query":"weather tomorrow"}}"""),
        ToolSpec("run_routine", "Run one of the user's saved routines", listOf(Param("name", ParamType.Str)),
            """{"tool":"run_routine","args":{"name":"morning"}}"""),
        ToolSpec("reply", "Talk to the user conversationally when the request needs no device action", listOf(Param("text", ParamType.Str)),
            """{"tool":"reply","args":{"text":"It's 4:30."}}"""),
        ToolSpec("clarify", "Ask one short question when a required detail is missing", listOf(Param("question", ParamType.Str)),
            """{"tool":"clarify","args":{"question":"Who should I message?"}}"""),
    )
    val byName = ALL.associateBy { it.name }
}
