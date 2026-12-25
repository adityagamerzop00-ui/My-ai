package com.localagent.memory

import com.localagent.data.kb.HabitStat
import com.localagent.security.TrustTiers
import com.localagent.data.kb.HabitStatDao
import java.util.Calendar

/**
 * Counts what the user does by hour of day and suggests the usual thing at the usual time
 * ("You usually open Spotify around now"). Suggestions only; nothing runs on its own.
 */
class HabitScheduler(private val dao: HabitStatDao, private val hlc: Hlc) {
    data class Suggestion(val actionKey: String, val label: String, val count: Int, val share: Float)

    suspend fun record(actionKey: String, label: String, at: Long = System.currentTimeMillis()) {
        val hour = hourOf(at)
        val cur = dao.get(actionKey, hour)
        dao.upsert(HabitStat(actionKey, hour, (cur?.count ?: 0) + 1, label, hlc.nowString()))
    }

    /** Total successful runs ever recorded for [key] (all hours). */
    suspend fun totalFor(key: String): Int = dao.total(key) ?: 0

    /** Trust tiers (0.6.0): this exact action has proven itself at least [min] times. */
    suspend fun trusted(key: String, min: Int = TrustTiers.MIN_SUCCESSES): Boolean = totalFor(key) >= min

    suspend fun suggest(at: Long = System.currentTimeMillis(), limit: Int = 2): List<Suggestion> {
        val hour = hourOf(at)
        val top = dao.topAt(hour, 10)
        val totals = top.associate { it.actionKey to (dao.total(it.actionKey) ?: it.count) }
        return pick(top, totals).take(limit)
    }

    companion object {
        fun hourOf(at: Long): Int = Calendar.getInstance().apply { timeInMillis = at }.get(Calendar.HOUR_OF_DAY)

        /** Habits done at least [minCount] times in this hour, where this hour holds at least [minShare] of all its uses. */
        fun pick(atHour: List<HabitStat>, totals: Map<String, Int>, minCount: Int = 3, minShare: Float = 0.4f): List<Suggestion> =
            atHour.filter { it.count >= minCount }
                .map { Suggestion(it.actionKey, it.label, it.count, it.count.toFloat() / maxOf(1, totals[it.actionKey] ?: it.count)) }
                .filter { it.share >= minShare }
                .sortedWith(compareByDescending<Suggestion> { it.count }.thenByDescending { it.share })
    }
}
