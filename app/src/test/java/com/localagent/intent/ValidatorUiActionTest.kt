package com.localagent.intent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ui_action through the standard path: ToolSpec -> Validator -> Action.UiAction (AppCatalog resolution). */
class ValidatorUiActionTest {
    private val apps = object : AppResolver {
        override fun resolve(spoken: String): Pair<String, String>? =
            AppCatalog.lookup(spoken)?.let { it.packages.first() to it.key }
    }
    private val contacts = object : ContactResolver {
        override fun resolve(spoken: String): List<Pair<String, String>> = emptyList()
    }
    private val habits = object : HabitResolver {
        override suspend fun resolve(spoken: String): Pair<Long, String>? = null
    }
    private val v = Validator(apps, contacts, habits)

    private fun act(tool: String, args: Map<String, Any?>): Action =
        runBlocking { v.toAction(Validator.Raw(0, tool, args)) }

    @Test fun tapInCapCutResolvesPackage() {
        assertEquals(
            Action.UiAction("tap", "Text", "com.lemon.lvoverseas"),
            act("ui_action", mapOf("command" to "tap", "text" to "Text", "app" to "CapCut")))
    }

    @Test fun tapWithoutAppStaysInForegroundApp() {
        assertEquals(Action.UiAction("tap", "Export", null),
            act("ui_action", mapOf("command" to "tap", "text" to "Export")))
    }

    @Test fun scrollCommandIsNormalised() {
        assertEquals(Action.UiAction("scroll_down", null, null),
            act("ui_action", mapOf("command" to "Scroll Down")))
    }

    @Test fun unknownAppAndMissingLabelClarify() {
        assertTrue(act("ui_action", mapOf("command" to "tap", "text" to "Text", "app" to "NoSuchAppZz")) is Action.Clarify)
        assertTrue(act("ui_action", mapOf("command" to "tap")) is Action.Clarify)
    }

    @Test fun unknownCommandIsUnsupported() {
        assertTrue(act("ui_action", mapOf("command" to "explode")) is Action.Unsupported)
    }
}
