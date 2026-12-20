package com.localagent.providers

/**
 * 0.6.1: when may a question go to the cloud (Gemini)? Only when the on-device 1.5B said it doesn't know, cloud is
 * turned on in Settings, a "gemini" key is in the vault and the egress policy lets the question out. Pure, unit-tested.
 */
object CloudGate {
    enum class Decision { LOCAL, OFF, NO_KEY, BLOCKED, ASK, SEND }

    /** [blockReason] is the egress policy's verdict on the question (null = allowed). */
    fun decide(localDontKnow: Boolean, cloudEnabled: Boolean, hasKey: Boolean, askFirst: Boolean, blockReason: String?): Decision = when {
        !localDontKnow -> Decision.LOCAL
        !cloudEnabled -> Decision.OFF
        !hasKey -> Decision.NO_KEY
        blockReason != null -> Decision.BLOCKED
        askFirst -> Decision.ASK
        else -> Decision.SEND
    }
}

/** Does the 1.5B's reply say it doesn't know? (English, Hinglish, Hindi.) */
object DontKnow {
    private val PATTERNS = Regex(
        "(?i)\\b(i\\s+(?:really\\s+)?(?:do\\s*n['o]?t|dont|don't)\\s+know|i'?m\\s+not\\s+sure|i\\s+am\\s+not\\s+sure|not\\s+sure\\s+about|" +
        "i\\s+(?:do\\s*n'?t|don't|dont)\\s+have\\s+(?:that|this|any|enough)\\s+(?:information|info|data|details)|" +
        "i\\s+(?:can'?t|cannot|couldn'?t)\\s+(?:find|answer|say|tell)|no\\s+idea|i\\s+have\\s+no\\s+(?:idea|information)|" +
        "pata\\s+nahi|pata\\s+nahin|nahi\\s+pata|nahin\\s+pata|maloom\\s+nahi|malum\\s+nahi|nahi\\s+maloom)\\b" +
        "|पता\\s*नहीं|नहीं\\s*पता|मालूम\\s*नहीं|नहीं\\s*मालूम|जानकारी\\s*नहीं")

    fun matches(reply: String?): Boolean = reply != null && PATTERNS.containsMatchIn(reply.replace('’', '\''))
}
