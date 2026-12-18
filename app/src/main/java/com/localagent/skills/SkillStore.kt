package com.localagent.skills

import com.localagent.data.kb.ManifestStore
import com.localagent.log.FridayLog
import java.io.File

/** Bundled (assets/manifests/skills.json) and learned (files/skills/<id>.json) skills. Reloaded live on file changes. */
class SkillStore(private val manifests: ManifestStore) {
    @Volatile var all: List<Skill> = emptyList(); private set

    fun reload(): List<Skill> {
        all = manifests.load(KIND).mapNotNull { o ->
            SkillCodec.decode(o) ?: run { FridayLog.w("SKILL", "skipped invalid skill manifest ${o.optString("id")}"); null }
        }
        FridayLog.i("SKILL", "loaded ${all.size} skill(s)")
        return all
    }

    fun byId(id: String) = all.firstOrNull { it.id == id }

    fun save(skill: Skill) {
        manifests.write("$KIND/${skill.id}.json", SkillCodec.encode(skill).toString(2))
        reload()
    }

    /** Deletes a learned skill file. Bundled skills can't be deleted. */
    fun delete(id: String): Boolean {
        val f = File(manifests.dir(KIND), "$id.json")
        val ok = f.isFile && f.delete()
        if (ok) reload()
        return ok
    }

    companion object { const val KIND = "skills" }
}
