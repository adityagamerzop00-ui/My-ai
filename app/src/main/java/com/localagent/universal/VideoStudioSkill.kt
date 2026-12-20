package com.localagent.universal

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** First registered skill. Creates an editable, deterministic story project; media rendering is intentionally
 * reported as unavailable until a verified renderer adapter is supplied. */
class VideoStudioSkill(private val creativeGeneration: CreativeGeneration? = null) : UniversalSkill {
    override val contract = SkillContract(
        id = "autonomous_video_studio", version = 1, displayName = "Friday Video Studio",
        supportedIntents = setOf("create_video", "video_story"),
        inputFields = setOf("command"), outputFields = setOf("project_id", "project_path", "status"),
        models = setOf("Qwen 0.5B", "Gemini Flash", "deterministic"),
        backends = setOf("project_only"), offline = true, featureFlag = "autonomous_video_studio"
    )

    override suspend fun execute(input: Map<String, String>, workspace: File): Map<String, String> {
        val command = input.getValue("command").trim()
        require(command.isNotEmpty()) { "empty video request" }
        val id = "video-${CheckpointStore.hash(command).take(12)}"
        val project = File(workspace, id)
        require(project.canonicalPath.startsWith(workspace.canonicalPath + File.separator))
        project.mkdirs()
        val language = if (Regex("[\\u0900-\\u097F]").containsMatchIn(command) || command.contains("hindi", true)) "hi" else "en"
        val duration = inferDuration(command)
        val fixture = JSONObject().put("title", if (language == "hi") "एक नई पशु कहानी" else "An Original Animal Story")
            .put("concept", "Original animal friendship story")
            .put("characters", JSONArray().put(JSONObject().put("id", "fox-01").put("name", "Milo").put("species", "fox").put("description", "A curious orange fox").put("personality", "kind")))
            .put("scenes", JSONArray().put(scene("scene-01", "Beginning", 0, duration / 3, "A curious fox discovers a glowing path.").put("startSeconds", 0).put("endSeconds", duration / 3))
                .put(scene("scene-02", "Middle", duration / 3, duration * 2 / 3, "The fox meets friends and solves a small problem together.").put("startSeconds", duration / 3).put("endSeconds", duration * 2 / 3))
                .put(scene("scene-03", "Ending", duration * 2 / 3, duration, "The friends return home beneath a warm sunset.").put("startSeconds", duration * 2 / 3).put("endSeconds", duration)))
        val generated = creativeGeneration?.let { runCatching { it.generate(command, duration, language) }.getOrNull() }
        val story = generated ?: fixture
        val title = story.optString("title", fixture.getString("title"))
        val storyScenes = story.optJSONArray("scenes") ?: fixture.getJSONArray("scenes")
        for (i in 0 until storyScenes.length()) {
            val scene = storyScenes.getJSONObject(i)
            if (!scene.has("start")) scene.put("start", scene.optInt("startSeconds", 0))
            if (!scene.has("end")) scene.put("end", scene.optInt("endSeconds", 0))
        }
        val root = JSONObject().put("schemaVersion", 1).put("projectId", id).put("title", title)
            .put("sourceCommand", command.take(1000)).put("language", language).put("durationSeconds", duration)
            .put("quality", "medium-lite").put("resolution", "1280x720").put("width", 1280).put("height", 720).put("fps", 24)
            .put("style", "original_low_poly_3d").put("creativeSource", if (generated != null) "configured_gemini" else "deterministic_fixture")
            .put("status", "PLANNED_RENDERER_UNVERIFIED").put("scenes", storyScenes)
        atomicWrite(File(project, "project.json"), root.toString(2))
        atomicWrite(File(project, "story.json"), story.toString(2))
        atomicWrite(File(project, "creative_brief.json"), JSONObject().put("title", title).put("concept", story.optString("concept")).put("style", "original_low_poly_3d").put("requiresCreativeModel", generated == null).toString(2))
        val chars = story.optJSONArray("characters") ?: fixture.getJSONArray("characters")
        for (i in 0 until chars.length()) chars.getJSONObject(i).put("identityLocked", true)
        atomicWrite(File(project, "character_bible.json"), JSONObject().put("characters", chars).toString(2))
        atomicWrite(File(project, "license_report.json"), JSONObject().put("status", "READY_FOR_REVIEW").put("note", "No rendered media assets included; review applies to project-owned content only.").toString(2))
        File(project, "assets/characters").mkdirs(); File(project, "scenes").mkdirs(); File(project, "exports").mkdirs()
        return mapOf("project_id" to id, "project_path" to project.absolutePath, "status" to "PLANNED_RENDERER_UNVERIFIED")
    }

    private fun inferDuration(command: String): Int {
        val range = Regex("(\\d{1,2})\\s*(?:-|to|se)\\s*(\\d{1,2})\\s*(?:minutes?|मिनट)", RegexOption.IGNORE_CASE).find(command)
        if (range != null) {
            val a = range.groupValues[1].toInt(); val b = range.groupValues[2].toInt()
            return (((a + b) / 2.0) * 60).toInt().coerceIn(180, 300)
        }
        val single = Regex("(\\d{1,3})\\s*(?:minutes?|मिनट)", RegexOption.IGNORE_CASE).find(command)
            ?.groupValues?.get(1)?.toIntOrNull()?.times(60)
        return single?.coerceIn(180, 300) ?: 240
    }

    private fun scene(id: String, name: String, start: Int, end: Int, summary: String) = JSONObject()
        .put("id", id).put("name", name).put("startSeconds", start).put("endSeconds", end)
        .put("summary", summary).put("shots", JSONArray().put(JSONObject().put("type", "wide").put("camera", "static")))
    private fun atomicWrite(file: File, content: String) {
        file.parentFile?.mkdirs(); val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(content); if (!tmp.renameTo(file)) { tmp.copyTo(file, true); tmp.delete() }
    }
}

/** Stable set of nodes documenting the staged video pipeline without pretending unavailable tools ran. */
object VideoProductionPlan {
    fun create() = ExecutionPlan(skillId = "autonomous_video_studio", nodes = listOf(
        TaskNode("intent", emptyList()), TaskNode("device_profile", emptyList()),
        TaskNode("budget", listOf("intent", "device_profile")), TaskNode("creative_brief", listOf("intent", "budget")),
        TaskNode("story", listOf("creative_brief")), TaskNode("script", listOf("story")),
        TaskNode("characters", listOf("script")), TaskNode("environments", listOf("script")),
        TaskNode("scenes", listOf("characters", "environments")), TaskNode("shots", listOf("scenes")),
        TaskNode("assets", listOf("characters", "environments")), TaskNode("timeline", listOf("shots")),
        TaskNode("animation", listOf("timeline", "assets")), TaskNode("render_validate", listOf("animation")),
        TaskNode("render", listOf("render_validate")), TaskNode("composite", listOf("render")),
        TaskNode("audio", listOf("script", "timeline")), TaskNode("encode", listOf("composite", "audio")),
        TaskNode("quality", listOf("encode")), TaskNode("export", listOf("quality")), TaskNode("archive", listOf("export"))
    ))
}
