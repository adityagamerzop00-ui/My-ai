package com.localagent.universal

/** Versioned boundary for a capability. Inputs/outputs are deliberately JSON-like scalar maps
 * so skills can be isolated and persisted without coupling the engine to a provider/runtime. */
data class SkillContract(
    val id: String,
    val version: Int,
    val displayName: String,
    val supportedIntents: Set<String>,
    val inputFields: Set<String>,
    val outputFields: Set<String>,
    val dependencies: Set<String> = emptySet(),
    val permissions: Set<String> = emptySet(),
    val models: Set<String> = setOf("deterministic"),
    val backends: Set<String> = setOf("local"),
    val offline: Boolean = true,
    val requiresNetwork: Boolean = false,
    val timeoutMillis: Long = 60_000,
    val maxRetries: Int = 3,
    val featureFlag: String
) {
    init {
        require(id.matches(Regex("[a-z][a-z0-9_]{2,63}")))
        require(version > 0 && timeoutMillis > 0 && maxRetries in 0..3)
        require(!requiresNetwork || !offline)
        require(inputFields.none(String::isBlank) && outputFields.none(String::isBlank))
    }
}

interface UniversalSkill {
    val contract: SkillContract
    suspend fun execute(input: Map<String, String>, workspace: java.io.File): Map<String, String>
}

class SkillRegistry {
    private val skills = linkedMapOf<String, UniversalSkill>()
    @Synchronized fun register(skill: UniversalSkill) {
        require(skill.contract.id !in skills) { "duplicate skill ${skill.contract.id}" }
        skills[skill.contract.id] = skill
    }
    @Synchronized fun find(id: String): UniversalSkill? = skills[id]
    @Synchronized fun forIntent(intent: String): List<UniversalSkill> = skills.values.filter { intent in it.contract.supportedIntents }
    @Synchronized fun all(): List<SkillContract> = skills.values.map { it.contract }
}
