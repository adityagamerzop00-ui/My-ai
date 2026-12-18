package com.localagent.providers

/**
 * Per-provider breaker: CLOSED -> (failureThreshold failures in a row) -> OPEN for openMs -> HALF_OPEN (one trial)
 * -> CLOSED on success or back to OPEN on failure.
 */
class CircuitBreaker(
    private val failureThreshold: Int = 3,
    private val openMs: Long = 30_000,
    private val clock: () -> Long = System::currentTimeMillis
) {
    enum class State { CLOSED, OPEN, HALF_OPEN }

    private var failures = 0
    private var openedAt = 0L
    private var trialInFlight = false
    @Volatile var state = State.CLOSED; private set

    @Synchronized fun allow(): Boolean = when (state) {
        State.CLOSED -> true
        State.OPEN -> if (clock() - openedAt >= openMs) { state = State.HALF_OPEN; trialInFlight = true; true } else false
        State.HALF_OPEN -> if (trialInFlight) false else { trialInFlight = true; true }
    }

    @Synchronized fun onSuccess() { failures = 0; trialInFlight = false; state = State.CLOSED }

    @Synchronized fun onFailure() {
        trialInFlight = false
        if (state == State.HALF_OPEN) { trip(); return }
        if (++failures >= failureThreshold) trip()
    }

    private fun trip() { state = State.OPEN; openedAt = clock(); failures = 0 }
}
