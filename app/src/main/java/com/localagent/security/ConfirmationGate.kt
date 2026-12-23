package com.localagent.security

import com.localagent.intent.Action
import kotlin.random.Random

/**
 * Decides how much confirmation an action needs before the executor may run it.
 *
 *  NONE      safe actions (open an app, set a timer, answer a question)
 *  CONFIRM   plain yes/no (navigation to a new place, toggles that cut connectivity)
 *  SENSITIVE destructive or costly: delete, uninstall, send a message, call, pay, clear data, reset.
 *            Needs the spoken challenge phrase (liveness: a fresh random phrase each time, so a recording
 *            of an earlier "yes" can't confirm) or a tap, plus a voice match when a voiceprint is enrolled.
 */
object ConfirmationGate {
    enum class Level { NONE, CONFIRM, SENSITIVE }

    private val SENSITIVE_WORDS = Regex(
        "(?i)\\b(delete|erase|wipe|remove all|uninstall|factory reset|reset (?:phone|device|settings)|clear (?:data|storage|cache|history|all)|" +
        "format|pay|payment|send money|transfer|upi|purchase|buy|order|checkout|subscribe|unsubscribe|" +
        "mita do|delete karo|hata do|paise bhejo|payment karo|bhugtan)\\b")
    private val CONFIRM_WORDS = Regex("(?i)\\b(turn off (?:wifi|bluetooth|mobile data)|airplane mode|log ?out|sign ?out|cancel)\\b")

    /** Classify a typed action; [transcript] catches sensitive intents inside generic actions (skills, UI macros). */
    fun classify(action: Action, transcript: String = ""): Level = when (action) {
        is Action.Call, is Action.SendMessage -> Level.SENSITIVE
        is Action.Reply, is Action.Clarify, is Action.Unsupported -> Level.NONE
        is Action.ToggleSetting -> if (!action.on && action.setting.name in setOf("WIFI", "BLUETOOTH")) Level.CONFIRM
                                   else if (action.setting.name == "AIRPLANE" && action.on) Level.CONFIRM else Level.NONE
        // Generic actions whose effect depends on what they wrap (routines; skills and UI macros later) are judged by their words.
        is Action.RunHabit -> maxOf(classifyText(transcript), classifyText(action.name))
        // A tap is judged by what it taps: Delete/Send/Post... labels need a yes (mirrors ConfirmPrompt's list, +share).
        is Action.UiAction -> {
            val byText = maxOf(classifyText(transcript), classifyText(action.target ?: ""), classifyText(action.command))
            if (byText != Level.NONE) byText
            else if (TAP_GATED.containsMatchIn(action.target ?: "")) Level.CONFIRM else Level.NONE
        }
        else -> Level.NONE
    }

    private val TAP_GATED = Regex("(?i)\\b(send|post|publish|share|forward|delete|remove|erase|wipe|clear|uninstall|cancel|pay|transfer|reset|format|block|report)\\b" +
        "|हटाओ|डिलीट|मिटा|भेज|शेयर|कैंसल|रद्द")

    fun classifyText(text: String): Level = when {
        SENSITIVE_WORDS.containsMatchIn(text) -> Level.SENSITIVE
        CONFIRM_WORDS.containsMatchIn(text) -> Level.CONFIRM
        else -> Level.NONE
    }

    /** A fresh liveness challenge, e.g. "orange 42". Spoken digits or number words both count. */
    data class Challenge(val word: String, val number: Int) {
        val phrase get() = "$word $number"
        fun matches(transcript: String): Boolean {
            val t = transcript.lowercase()
            if (!Regex("\\b${Regex.escape(word)}\\b").containsMatchIn(t) && !t.contains(HINDI[word] ?: "\u0000")) return false
            val digits = Regex("\\d+").findAll(t).map { it.value.toInt() }.toList()
            return number in digits || numberWords(number).let { w -> t.contains(w) }
        }
    }

    private val WORDS = listOf("orange", "river", "tiger", "pencil", "rocket", "silver", "mango", "window", "garden", "planet", "copper", "lemon")
    private val HINDI = mapOf("orange" to "ऑरेंज", "river" to "रिवर", "tiger" to "टाइगर", "pencil" to "पेंसिल", "rocket" to "रॉकेट",
        "silver" to "सिल्वर", "mango" to "मैंगो", "window" to "विंडो", "garden" to "गार्डन", "planet" to "प्लैनेट", "copper" to "कॉपर", "lemon" to "लेमन")

    fun newChallenge(rnd: Random = Random.Default) = Challenge(WORDS[rnd.nextInt(WORDS.size)], rnd.nextInt(21, 99))

    private val ONES = listOf("", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    fun numberWords(n: Int): String = if (n in 21..99) (TENS[n / 10] + if (n % 10 != 0) " " + ONES[n % 10] else "").trim() else n.toString()
}
