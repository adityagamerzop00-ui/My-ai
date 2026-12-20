package com.localagent.intent

/**
 * 0.6.1: what to do with the next utterance while a confirmation is open. Pure, unit-tested.
 *
 * The "tap for every command" bug: with a voiceprint enrolled and Google STT (no audio), a call/message waited for a
 * tap on the notification. Every later utterance that was not a plain "no" re-armed the wait and answered
 * "Tap Confirm on my notification", and the wait never expired. Now a new command drops the stale confirmation
 * and is routed normally, a spoken "yes" re-asks for the tap only while it is fresh, and the wait expires after
 * [TTL_MS].
 */
object PendingConfirm {
    const val TTL_MS = 60_000L

    enum class Next { RUN, CANCEL, ASK_TAP_AGAIN, NEW_COMMAND, EXPIRED }

    /**
     * [answer] is the yes/no reading of what the user said (null = neither, i.e. a new command), [ageMs] how old the
     * confirmation is, [waitingForTap] true when only a tap on the notification can confirm it (voice factor missing).
     */
    fun onAnswer(answer: Boolean?, ageMs: Long, waitingForTap: Boolean): Next = when {
        ageMs > TTL_MS -> Next.EXPIRED
        answer == false -> Next.CANCEL
        answer == null -> Next.NEW_COMMAND
        waitingForTap -> Next.ASK_TAP_AGAIN
        else -> Next.RUN
    }
}
