package com.localagent.intent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCatalogTest {
    @Test fun timerAndClockMapToDeskClock() {
        assertEquals("com.google.android.deskclock", AppCatalog.lookup("timer")!!.packages.first())
        assertEquals("com.google.android.deskclock", AppCatalog.lookup("Clock app")!!.packages.first())
    }
    @Test fun youtubeAndPackageLookup() {
        assertEquals("youtube", AppCatalog.lookup("YouTube")!!.key)
        assertEquals("youtube", AppCatalog.lookup("com.google.android.youtube")!!.key)
    }
    @Test fun keysAndAliasesAreUnique() {
        val phrases = AppCatalog.ALL.flatMap { it.aliases + it.key }.map(AppCatalog::norm)
        assertEquals(phrases.size, phrases.toSet().size)
    }
    @Test fun promptMapIsValidAndComplete() {
        val json = AppCatalog.promptJson()
        assertTrue(json.startsWith("{") && json.endsWith("}"))
        AppCatalog.PROMPT_KEYS.forEach { assertTrue(it, json.contains("\"$it\":")) }
    }
    @Test fun promptContainsMap() { assertTrue(PromptBuilder().build(PromptBuilder.Ctx(listOf("open youtube"))).contains("com.google.android.youtube")) }
}
