package com.localagent.routing

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.localagent.accessibility.Selector
import com.localagent.accessibility.UiDriver
import com.localagent.exec.AgentAccessibilityService
import com.localagent.exec.AgentDispatchers
import com.localagent.log.FridayLog
import com.localagent.skills.SkillStep
import com.localagent.skills.SkillStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * When a system intent can't do a step (no handler, app ignores MEDIA_PLAY_FROM_SEARCH, ...), try in order:
 *   1. system API (the original intent, already tried by the caller)
 *   2. deep link (known per-app URL templates)
 *   3. cached macro (a learned skill whose recorded steps open the same app)
 *   4. accessibility touch (open the app, find its search field, type the query)
 */
class FallbackChain(
    private val ctx: Context,
    private val skills: () -> SkillStore?,
    private val runSkillSteps: suspend (List<SkillStep>, Map<String, String>) -> Boolean
) {
    enum class Stage { SYSTEM_API, DEEP_LINK, CACHED_MACRO, ACCESSIBILITY }

    /** A search-in-app goal: the common case where intents fail. */
    data class Goal(val packageName: String?, val query: String)

    suspend fun search(goal: Goal): Stage? {
        deepLink(goal)?.let { uri ->
            if (start(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply { goal.packageName?.let { setPackage(it) } })) {
                FridayLog.i("ROUTE", "fallback: deep link $uri"); return Stage.DEEP_LINK
            }
        }
        val pkg = goal.packageName
        if (pkg != null) {
            val macro = skills()?.all?.firstOrNull { s ->
                s.steps.firstOrNull().let { it is SkillStep.Raw && it.step.payload["package"] == pkg } &&
                    s.slots.any { it.name == "query" }
            }
            if (macro != null) {
                FridayLog.i("ROUTE", "fallback: cached macro ${macro.id}")
                if (runSkillSteps(macro.steps, mapOf("query" to goal.query))) return Stage.CACHED_MACRO
            }
            if (touchSearch(pkg, goal.query)) { FridayLog.i("ROUTE", "fallback: accessibility search in $pkg"); return Stage.ACCESSIBILITY }
        }
        FridayLog.w("ROUTE", "fallback chain exhausted for $goal")
        return null
    }

    private fun deepLink(g: Goal): String? {
        val q = Uri.encode(g.query)
        return when (g.packageName) {
            "com.google.android.youtube" -> "https://www.youtube.com/results?search_query=$q"
            "com.google.android.apps.youtube.music" -> "https://music.youtube.com/search?q=$q"
            "com.spotify.music" -> "spotify:search:$q"
            "com.google.android.apps.maps" -> "geo:0,0?q=$q"
            "com.android.chrome" -> "https://www.google.com/search?q=$q"
            "com.android.vending" -> "market://search?q=$q"
            "com.jio.media.jiobeats" -> "https://www.jiosaavn.com/search/$q"
            "com.amazon.mShop.android.shopping", "in.amazon.mShop.android.shopping" -> "https://www.amazon.in/s?k=$q"
            "com.flipkart.android" -> "https://www.flipkart.com/search?q=$q"
            else -> null
        }
    }

    private suspend fun start(i: Intent): Boolean = withContext(AgentDispatchers.device) {
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }
        catch (e: ActivityNotFoundException) { false }
        catch (e: SecurityException) { false }
    }

    private suspend fun touchSearch(pkg: String, query: String): Boolean {
        val svc = AgentAccessibilityService.instance ?: return false
        val launch = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        if (!start(launch)) return false
        delay(1500)
        return withContext(AgentDispatchers.ui) {
            val search = UiDriver.find(svc, Selector(desc = "Search")) ?: UiDriver.find(svc, Selector(text = "Search")) ?: return@withContext false
            UiDriver.tap(svc, search)
            delay(600)
            val field = UiDriver.snapshot(svc.root())?.second?.firstOrNull { it.first.editable }?.second ?: return@withContext false
            UiDriver.type(field, query)
        }
    }
}
