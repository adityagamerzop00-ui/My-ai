package com.localagent.intent

import android.content.Intent
import android.content.pm.PackageManager

/** Turns spoken names into real device identifiers. Nothing reaches the planner unresolved. */
interface AppResolver { fun resolve(spoken: String): Pair<String, String>? }          // (package, label)
interface ContactResolver { fun resolve(spoken: String): List<Pair<String, String>> }  // (name, number), best first
interface HabitResolver { suspend fun resolve(spoken: String): Pair<Long, String>? }

/** Indexes launchable apps once; re-index on PACKAGE_ADDED/REMOVED. */
class PackageAppResolver(private val pm: PackageManager, private val similarity: (String, String) -> Float) : AppResolver {
    @Volatile private var index: List<Pair<String, String>> = emptyList()   // (lowercase label, package)

    fun reindex() {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        index = pm.queryIntentActivities(launcher, 0).map {
            it.loadLabel(pm).toString().lowercase() to it.activityInfo.packageName
        }.distinctBy { it.second }
    }

    /** Labels for Module B's hotwords and re-ranker context. */
    fun labels(): List<String> = index.map { it.first }

    override fun resolve(spoken: String): Pair<String, String>? {
        if (index.isEmpty()) reindex()
        val s = spoken.lowercase().removeSuffix(" app").trim()
        index.firstOrNull { it.first == s }?.let { return it.second to it.first }
        return index.map { it to similarity(s, it.first) }
            .filter { it.second >= 0.75f }.maxByOrNull { it.second }
            ?.let { it.first.second to it.first.first }
    }
}
