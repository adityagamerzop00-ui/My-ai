package com.localagent.intent

import org.junit.Assert.assertTrue
import org.junit.Test

class GrammarBuilderTest {
    @Test fun everyToolHasARule() {
        val g = GrammarBuilder.build()
        Tools.ALL.forEach { assertTrue(it.name, g.contains("t-" + it.name.replace('_', '-') + " ::=")) }
    }
    @Test fun enumsAreClosed() { assertTrue(GrammarBuilder.build().contains("\"\\\"flashlight\\\"\"")) }
}
