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
    @Test fun capCutAliasesAndPackage() {
        assertEquals("capcut", AppCatalog.lookup("CapCut")!!.key)
        assertEquals("com.lemon.lvoverseas", AppCatalog.lookup("CapCut")!!.packages.first())
        assertEquals("capcut", AppCatalog.lookup("cap cut")!!.key)
        assertEquals("capcut", AppCatalog.lookup("com.lemon.lvoverseas")!!.key)
        assertEquals("capcut", AppCatalog.lookup("कैपकट")!!.key)
        assertEquals("capcut", AppCatalog.lookup("कैप कट")!!.key)
    }
    @Test fun capCutFuzzySttMishearings() {
        assertEquals("capcut", AppCatalog.lookup("cup cut")!!.key)
        assertEquals("capcut", AppCatalog.lookup("capcutt")!!.key)
        assertEquals(null, AppCatalog.lookup("cap"))
    }
    @Test fun videoEditorsInPromptMap() {
        val json = AppCatalog.promptJson()
        assertTrue(json.contains("\"capcut\":\"com.lemon.lvoverseas\""))
        assertTrue(json.contains("\"inshot\":\"com.camerasideas.instashot\""))
        assertEquals("inshot", AppCatalog.lookup("in shot")!!.key)
        assertEquals("kinemaster", AppCatalog.lookup("kinemaster")!!.key)
    }
}
