package com.localagent.universal

/** Built-in skill catalog is the only composition point; adding a skill does not require changing routing. */
object SkillCatalog {
    fun create(creativeGeneration: CreativeGeneration? = null): SkillRegistry = SkillRegistry().apply {
        register(VideoStudioSkill(creativeGeneration))
    }
}
