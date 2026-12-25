package com.localagent.security

import com.localagent.intent.Action

/**
 * Trust tiers (0.6.0): autonomy with training wheels. A CONFIRM-level action the user has already
 * approved and successfully run at least [MIN_SUCCESSES] times is waived at the confirmation gate —
 * Friday just does it (and logs "trusted_habit" on the ROUTER line). SENSITIVE actions (call, send,
 * pay, delete…) are **never** waived, no matter how often they succeeded; they always need the
 * challenge/voice/tap confirmation. Habits are counted by [keyFor] in the habit store.
 */
object TrustTiers {
    const val MIN_SUCCESSES = 5

    /** Stable per-action habit key: same setting/tap/habit shares one counter. */
    fun keyFor(action: Action): String = when (action) {
        is Action.ToggleSetting -> "toggle:${action.setting.name}:${if (action.on) "on" else "off"}"
        is Action.UiAction -> "ui:${(action.target ?: action.command).trim().lowercase()}"
        is Action.RunHabit -> "habit:${action.name.trim().lowercase()}"
        else -> action::class.simpleName ?: "action"
    }

    /** The whole trust rule, pure: only CONFIRM, only after enough proven successes. */
    fun waive(level: ConfirmationGate.Level, successes: Int): Boolean =
        level == ConfirmationGate.Level.CONFIRM && successes >= MIN_SUCCESSES
}
