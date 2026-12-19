package com.localagent.memory

/**
 * Hybrid logical clock: wall-clock milliseconds + a logical counter + a node id. Encoded as a fixed-width string
 * ("0001734500000000-00000-ab12cd34") so plain string comparison orders events, which is what sync's
 * last-writer-wins merge and SQL range queries rely on.
 */
data class HlcStamp(val millis: Long, val counter: Int, val node: String) : Comparable<HlcStamp> {
    override fun compareTo(other: HlcStamp): Int =
        compareValuesBy(this, other, { it.millis }, { it.counter }, { it.node })

    fun encode(): String = "%016d-%05d-%s".format(millis, counter, node)

    companion object {
        fun decode(s: String): HlcStamp? {
            val p = s.split('-', limit = 3)
            if (p.size != 3) return null
            return HlcStamp(p[0].toLongOrNull() ?: return null, p[1].toIntOrNull() ?: return null, p[2])
        }
        val ZERO = HlcStamp(0, 0, "0")
    }
}

class Hlc(val node: String, private val wall: () -> Long = System::currentTimeMillis) {
    private var last = HlcStamp(0, 0, node)

    /** Stamp for a local event. */
    @Synchronized fun now(): HlcStamp {
        val pt = wall()
        last = if (pt > last.millis) HlcStamp(pt, 0, node) else HlcStamp(last.millis, last.counter + 1, node)
        return last
    }

    fun nowString() = now().encode()

    /** Merge a stamp received from elsewhere (restore / sync), so later local stamps sort after it. */
    @Synchronized fun receive(remote: HlcStamp): HlcStamp {
        val pt = wall()
        val m = maxOf(pt, last.millis, remote.millis)
        val c = when {
            m == last.millis && m == remote.millis -> maxOf(last.counter, remote.counter) + 1
            m == last.millis -> last.counter + 1
            m == remote.millis -> remote.counter + 1
            else -> 0
        }
        last = HlcStamp(m, c, node)
        return last
    }

    companion object {
        /** Last-writer-wins: true when [incoming] should replace [local]. Ties keep local. */
        fun incomingWins(local: String?, incoming: String): Boolean = local == null || incoming > local
    }
}
