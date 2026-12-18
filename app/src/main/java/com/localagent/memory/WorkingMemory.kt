package com.localagent.memory

/** Short-term buffer of the last turns (in RAM only). Consolidation turns it into episodic memories. */
class WorkingMemory(private val capacity: Int = 12) {
    data class Turn(val heard: String, val reply: String?, val at: Long, val lang: String)

    private val turns = ArrayDeque<Turn>()

    @Synchronized fun add(t: Turn) {
        turns.addLast(t)
        while (turns.size > capacity) turns.removeFirst()
    }

    @Synchronized fun recent(n: Int = capacity): List<Turn> = turns.toList().takeLast(n)
    @Synchronized fun clear() = turns.clear()
}
