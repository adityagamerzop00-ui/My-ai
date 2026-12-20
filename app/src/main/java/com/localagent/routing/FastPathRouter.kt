package com.localagent.routing

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.localagent.data.kb.Embedder
import com.localagent.data.kb.MemoryKind
import com.localagent.data.kb.VectorMath
import com.localagent.intent.AppCatalog
import com.localagent.intent.FastPath
import com.localagent.intent.FastResult
import com.localagent.log.FridayLog
import com.localagent.memory.MemoryStore
import com.localagent.security.ConfirmPrompt
import com.localagent.skills.Skill
import com.localagent.skills.SkillExecutor
import com.localagent.skills.SkillStore
import com.localagent.skills.TeachMode
import com.localagent.skills.TriggerMatcher
import com.localagent.voice.SpeechLanguage
import com.localagent.workflow.WorkflowEngine

/**
 * Stage 1 router: deterministic commands (teach mode, memory, delete/uninstall with target resolution,
 * workflows), learned-skill triggers (template match, then embedding similarity) and bare app names.
 * Anything it doesn't claim goes to stage 2, the on-device LLM.
 */
class FastPathRouter(
    private val ctx: Context,
    private val skills: SkillStore,
    private val skillExec: SkillExecutor,
    private val memory: () -> MemoryStore?,
    private val workflows: WorkflowEngine,
    private val embedder: Embedder,
    private val installedApps: () -> List<Pair<String, String>>,       // (label, package)
    private val hlc: () -> String,
    private val enabled: () -> Boolean,
    private val skillThreshold: Float = 0.80f,
    private val videoStudio: (suspend (String) -> String?)? = null
) : FastPath {

    private data class Cmd(val re: Regex, val run: suspend (MatchResult, String) -> FastResult?)

    private val commands: List<Cmd> = listOf(
        Cmd(Regex("^(?:start )?(?:teach(?:ing)?(?: mode)?|learn this|watch me|sikho|seekho)$")) { _, _ ->
            TeachMode.start()
            FastResult.Reply("Teach mode is on. Do the task, then say: save skill as, and a name.")
        },
        Cmd(Regex("^(?:save|stop teaching and save|stop teaching,? save)(?: this| the)? skill (?:as|called|named) (.+)$|^stop teaching,? call it (.+)$")) { m, _ ->
            val name = m.groupValues.drop(1).firstOrNull { it.isNotBlank() }.orEmpty()
            if (!TeachMode.active.value) return@Cmd FastResult.Reply("Teach mode isn't on. Say: start teaching.")
            val skill = TeachMode.finish(name, hlc()) ?: return@Cmd FastResult.Reply("I didn't record any steps, so there's nothing to save.")
            skills.save(skill)
            FastResult.Reply("Saved. Say \"${skill.name}\" to run it.")
        },
        Cmd(Regex("^(?:cancel|stop) teaching$")) { _, _ -> TeachMode.cancel(); FastResult.Reply("Okay, stopped teaching. Nothing saved.") },

        Cmd(Regex("^(?:remember|yaad rakho|note)(?: that)? (.{3,})$")) { m, _ ->
            val mem = memory() ?: return@Cmd FastResult.Reply("Memory is turned off in Settings.")
            mem.remember(m.groupValues[1], MemoryKind.SEMANTIC, source = "voice", importance = 0.8f)
            FastResult.Reply("Got it, I'll remember that.")
        },
        Cmd(Regex("^(?:what do you (?:remember|know) about|what did i tell you about|recall) (.+)$")) { m, _ ->
            val mem = memory() ?: return@Cmd FastResult.Reply("Memory is turned off in Settings.")
            val hits = mem.recall(m.groupValues[1], k = 3, kind = MemoryKind.SEMANTIC)
            FastResult.Reply(if (hits.isEmpty()) "I don't have anything saved about ${m.groupValues[1]}." else hits.joinToString(". ") { it.text })
        },
        Cmd(Regex("^(?:forget|delete memory|remove memory)(?: about| that)? (.+)$")) { m, _ ->
            val mem = memory() ?: return@Cmd FastResult.Reply("Memory is turned off in Settings.")
            val cands = mem.live().filter { it.kind == MemoryKind.SEMANTIC.name }.map { TargetResolver.Candidate(it.uid, it.text) }
            resolveThen(m.groupValues[1], cands, "memory") { c ->
                ConfirmPrompt.ask(ConfirmPrompt.Kind.DELETE, "Forget \"${c.label}\"") { mem.forget(c.id); "Forgotten." }
                "Forget \"${c.label.take(80)}\"?"
            }
        },
        Cmd(Regex("^(?:delete|remove) (?:the |my )?skill (.+)$")) { m, _ ->
            val cands = skills.all.filter { it.source == "learned" }.map { TargetResolver.Candidate(it.id, it.name) }
            resolveThen(m.groupValues[1], cands, "skill") { c ->
                ConfirmPrompt.ask(ConfirmPrompt.Kind.DELETE, "Delete skill ${c.label}") { if (skills.delete(c.id)) "Deleted." else "I couldn't delete it." }
                "Delete the skill ${c.label}?"
            }
        },
        Cmd(Regex("^(?:uninstall|remove the app|delete the app) (.+)$")) { m, _ ->
            val apps = installedApps().filter { it.second != ctx.packageName }
            val cands = apps.map { TargetResolver.Candidate(it.second, it.first) }
            resolveThen(m.groupValues[1], cands, "app") { c ->
                ConfirmPrompt.ask(ConfirmPrompt.Kind.UNINSTALL, "Uninstall ${c.label}") {
                    runCatching {
                        ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${c.id}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        "I've opened the uninstall screen for ${c.label}."
                    }.getOrElse { "I couldn't open the uninstall screen." }
                }
                "Uninstall ${c.label}?"
            }
        },
        Cmd(Regex("^(?:run|start) (?:the )?(?:workflow|routine) (.+)$")) { m, _ ->
            val cands = workflows.store.all.map { TargetResolver.Candidate(it.id, it.name) }
            if (cands.isEmpty()) return@Cmd null                         // let the existing routine handling try
            resolveThen(m.groupValues[1], cands, "workflow") { c -> if (workflows.start(c.id)) "Starting ${c.label}." else "I couldn't start ${c.label}." }
        },
        Cmd(Regex("^(?:stop|cancel) (?:the )?workflow$")) { _, _ ->
            val ex = workflows.anyRunning() ?: return@Cmd FastResult.Reply("No workflow is running.")
            ConfirmPrompt.ask(ConfirmPrompt.Kind.CANCEL, "Cancel workflow ${ex.workflowId}") { workflows.cancel(ex.workflowId); "Workflow cancelled." }
            FastResult.Reply("Cancel the running workflow?")
        },
        Cmd(Regex("^skip (?:step |the step )?(.+)$")) { m, _ ->
            val ex = workflows.anyRunning() ?: return@Cmd null
            val ids = ex.snapshot().keys.map { TargetResolver.Candidate(it, it.replace('-', ' ').replace('_', ' ')) }
            resolveThen(m.groupValues[1], ids, "step") { c -> if (ex.skip(c.id)) "Skipped ${c.label}." else "That step already ran." }
        },
    )

    override suspend fun route(text: String, lang: SpeechLanguage): FastResult? {
        if (!enabled()) return null
        val t = TriggerMatcher.normalize(text).replace(Regex("^(?:please|hey|ok|okay)\\s+"), "")
        if (t.isEmpty()) return null
        val videoRequest = Regex("^(?:friday[, ]+)?(?=.*(?:bana|banao|make|create|generate|produce|story|render|test)).*(?:video|animation|animated|3d).*$", RegexOption.IGNORE_CASE)
        if (videoRequest.matches(t) && videoStudio != null) {
            FridayLog.i("ROUTE", "stage1 video studio request")
            return FastResult.Reply(videoStudio.invoke(text))
        }
        for (c in commands) c.re.matchEntire(t)?.let { m ->
            FridayLog.i("ROUTE", "stage1 command /${c.re.pattern.take(32)}…/ on \"$t\"")
            c.run(m, t)?.let { return it }
        }
        // Learned / bundled skills: template triggers first, then embedding similarity.
        for (s in skills.all) for (trig in s.triggers) TriggerMatcher.match(trig, t)?.let { slots ->
            FridayLog.i("ROUTE", "stage1 skill ${s.id} via trigger \"$trig\" slots=$slots")
            return runSkill(s, slots, text)
        }
        val q = embedder.embed(t)
        val best = skills.all.filter { s -> s.slots.none { it.required && it.default == null } }
            .flatMap { s -> s.triggers.filter { !it.contains('{') }.map { s to VectorMath.cosine(q, embedder.embed(it)) } }
            .maxByOrNull { it.second }
        if (best != null && best.second >= skillThreshold) {
            FridayLog.i("ROUTE", "stage1 skill ${best.first.id} via embedding (cos=${"%.2f".format(best.second)})")
            return runSkill(best.first, emptyMap(), text)
        }
        // A bare app name ("youtube", "whatsapp kholo" is handled by rules) opens the app.
        if (t.split(' ').size <= 3) AppCatalog.lookup(t)?.let { app ->
            FridayLog.i("ROUTE", "stage1 app name \"$t\" -> ${app.key}")
            return FastResult.Tool("open_app", mapOf("app" to t), "app name")
        }
        return null
    }

    private suspend fun runSkill(s: Skill, slots: Map<String, String>, transcript: String): FastResult {
        val kind = skillExec.needsApproval(s)
        if (kind != null) {
            ConfirmPrompt.ask(kind, "Run ${s.name}") { render(skillExec.run(s, slots, transcript, approved = true)) }
            return FastResult.Reply("${s.name} will ${kind.name.lowercase()} something. Should I go ahead?")
        }
        return FastResult.Reply(render(skillExec.run(s, slots, transcript, approved = false)))
    }

    private fun render(r: SkillExecutor.Result): String? = when (r) {
        is SkillExecutor.Result.Done -> r.say ?: "Done."
        is SkillExecutor.Result.Failed -> r.say
    }

    private suspend fun resolveThen(spoken: String, cands: List<TargetResolver.Candidate>, what: String,
                                    onOne: suspend (TargetResolver.Candidate) -> String?): FastResult =
        when (val r = TargetResolver.resolve(spoken, cands)) {
            is TargetResolver.Resolution.One -> { FridayLog.i("ROUTE", "target $what \"$spoken\" -> ${r.c.id} (${"%.2f".format(r.score)})"); FastResult.Reply(onOne(r.c)) }
            is TargetResolver.Resolution.Ambiguous -> { FridayLog.i("ROUTE", "target $what \"$spoken\" ambiguous: ${r.options.map { it.label }}"); FastResult.Reply(r.question) }
            TargetResolver.Resolution.None -> FastResult.Reply("I couldn't find a $what called $spoken.")
        }
}
