package com.localagent.routing

import kotlin.random.Random

/**
 * 0.6.1: the short line the Qwen 0.5B "head" speaks right away (the `say` field of its JSON), with rotating
 * fallback templates per language when the model's line is empty, trivial ("okay"), repeated or unsafe.
 * Pure Kotlin, unit-tested.
 */
enum class SayLang {
    EN, HI, HINGLISH;

    companion object {
        private val HINGLISH_WORDS = setOf(
            "karo", "kar", "kardo", "do", "hai", "hain", "kya", "kaise", "kaisa", "kaisi", "kyun", "kab", "kahan", "kaun",
            "mujhe", "mera", "meri", "mere", "tum", "aap", "bhai", "yaar", "nahi", "nahin", "haan", "acha", "accha", "theek",
            "bolo", "batao", "chalao", "lagao", "bhejo", "kholo", "band", "badhao", "ghatao", "ruko", "chalo", "ko", "ka",
            "ki", "ke", "se", "mein", "par", "wala", "wali", "abhi", "kal", "aaj", "sunao", "dikhao", "hoon", "ho", "tha")

        /** HI for Devanagari, HINGLISH for romanised Hindi (two or more Hindi function words, or one in a short command), else EN. */
        fun of(text: String): SayLang {
            if (com.localagent.voice.SpeechLanguage.of(text) == com.localagent.voice.SpeechLanguage.HINDI) return HI
            val words = text.lowercase().split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) return EN
            val hits = words.count { it in HINGLISH_WORDS }
            return if (hits >= 2 || (hits == 1 && words.size <= 3 && words.any { it in STRONG })) HINGLISH else EN
        }

        private val STRONG = setOf("karo", "kardo", "kya", "kaise", "batao", "bolo", "chalao", "lagao", "bhejo", "kholo", "badhao",
            "ghatao", "ruko", "sunao", "dikhao", "nahi", "haan", "yaar", "bhai")
    }
}

enum class SayKind { DONE, WORKING, CHAT, CANCELLED, SWITCHING, CLOUD_NO_KEY, CLOUD_ASK, CLOUD_BLOCKED }

object SayTemplates {
    val ALL: Map<SayKind, Map<SayLang, List<String>>> = mapOf(
        SayKind.DONE to mapOf(
            SayLang.EN to listOf("Done.", "All set.", "There you go.", "Sorted.", "Got it, done."),
            SayLang.HINGLISH to listOf("Ho gaya.", "Kar diya.", "Lo, ho gaya.", "Ban gaya kaam.", "Done, ho gaya."),
            SayLang.HI to listOf("हो गया।", "कर दिया।", "लीजिए, हो गया।", "बस, हो गया।")),
        SayKind.WORKING to mapOf(
            SayLang.EN to listOf("Let me think about that.", "One moment, checking.", "Give me a second.", "Working on it.", "Let me look into that."),
            SayLang.HINGLISH to listOf("Ek second, dekhti hoon.", "Ruko, sochti hoon.", "Haan, check karti hoon.", "Bas ek minute.", "Dekhti hoon, ek pal."),
            SayLang.HI to listOf("एक सेकंड, देखती हूँ।", "रुकिए, सोचती हूँ।", "अभी बताती हूँ।", "बस एक पल।")),
        SayKind.CHAT to mapOf(
            SayLang.EN to listOf("Hey! What can I do for you?", "I'm here. What's up?", "Always happy to help.", "Hi there! Tell me what you need."),
            SayLang.HINGLISH to listOf("Haan bolo, kya karna hai?", "Main yahin hoon, batao.", "Bilkul, bolo.", "Hello! Kya madad karun?"),
            SayLang.HI to listOf("जी, बताइए क्या करना है?", "मैं यहीं हूँ, बोलिए।", "नमस्ते! क्या मदद करूँ?")),
        SayKind.CANCELLED to mapOf(
            SayLang.EN to listOf("Okay, stopped.", "Alright, dropped it.", "Cancelled.", "Sure, I've stopped."),
            SayLang.HINGLISH to listOf("Theek hai, ruk gayi.", "Chalo, cancel kar diya.", "Okay, chhod diya."),
            SayLang.HI to listOf("ठीक है, रोक दिया।", "ठीक है, छोड़ दिया।", "रुक गई।")),
        SayKind.SWITCHING to mapOf(
            SayLang.EN to listOf("Okay, switching to that.", "Sure, doing this one instead."),
            SayLang.HINGLISH to listOf("Theek hai, ab yeh dekhti hoon.", "Okay, pehle yeh karti hoon."),
            SayLang.HI to listOf("ठीक है, अब यह देखती हूँ।", "अच्छा, पहले यह करती हूँ।")),
        SayKind.CLOUD_NO_KEY to mapOf(
            SayLang.EN to listOf("Sorry, I can't look that up right now."),
            SayLang.HINGLISH to listOf("Sorry, yeh abhi main dekh nahi sakti."),
            SayLang.HI to listOf("माफ़ कीजिए, यह मैं अभी नहीं देख सकती।")),
        SayKind.CLOUD_ASK to mapOf(
            SayLang.EN to listOf("I don't know that offline. Should I ask Gemini online?"),
            SayLang.HINGLISH to listOf("Yeh mujhe offline nahi pata. Gemini se online poochhun?"),
            SayLang.HI to listOf("यह मुझे ऑफ़लाइन नहीं पता। Gemini से ऑनलाइन पूछूँ?")),
        SayKind.CLOUD_BLOCKED to mapOf(
            SayLang.EN to listOf("I won't send that online, it looks private."),
            SayLang.HINGLISH to listOf("Yeh private lagta hai, main online nahi bhejungi."),
            SayLang.HI to listOf("यह निजी लगता है, मैं इसे ऑनलाइन नहीं भेजूँगी।")),
    )

    fun list(kind: SayKind, lang: SayLang): List<String> = ALL.getValue(kind).getValue(lang)
}

/** Rotates through the templates so Friday never says the same line twice in a row. Thread-safe. */
class SayPicker(private val rnd: Random = Random.Default) {
    private val next = HashMap<Pair<SayKind, SayLang>, Int>()
    @Volatile var last: String? = null
        private set

    @Synchronized fun pick(kind: SayKind, lang: SayLang): String {
        val l = SayTemplates.list(kind, lang)
        val key = kind to lang
        var i = next[key] ?: rnd.nextInt(l.size)
        if (l.size > 1 && l[i % l.size] == last) i++
        val s = l[i % l.size]
        next[key] = (i + 1) % l.size
        last = s
        return s
    }

    /** Remember a line the model spoke, so the next template doesn't echo it. */
    @Synchronized fun spoke(s: String) { last = s }
}

object HeadSay {
    const val MAX_WORDS = 12
    const val MAX_CHARS = 80

    private val TRIVIAL = setOf("ok", "okay", "okey", "k", "done", "sure", "yes", "yeah", "hmm", "hm", "ji", "haan", "han", "ha",
        "acha", "accha", "achha", "theek hai", "thik hai", "ठीक है", "हाँ", "हां", "जी", "अच्छा", "ok done", "okay done")

    /** A spoken "tap"/"touch" is only right when the user asked for a screen tap. */
    private val TOUCH = Regex("(?i)\\b(tap|taps|tapped|tapping|touch|touches|touched|touching|click|clicks|clicked|clicking|dabao|dabaiye|daba)\\b|टैप|टच|क्लिक|दबा")

    fun mentionsTouch(s: String): Boolean = TOUCH.containsMatchIn(s)

    /**
     * Cleans the model's `say`: one line, no markup, at most [MAX_WORDS] words / [MAX_CHARS] characters (cut at a word).
     * Returns null when nothing usable is left: empty, trivial, markup or prompt leakage, or "tap/touch" for a non-UI action.
     */
    fun clean(raw: String?, action: String): String? {
        var s = raw?.replace(Regex("[\\r\\n\\t]+"), " ")?.replace(Regex("\\s+"), " ")?.trim() ?: return null
        if (s.isEmpty()) return null
        if (Regex("(?i)untrusted|</?\\w+>|[{}\\[\\]]|https?://|\\bjson\\b|im_start|im_end").containsMatchIn(s)) return null
        s = s.replace("\"", "").replace("`", "").trim()
        val words = s.split(' ').filter { it.isNotEmpty() }
        if (words.size > MAX_WORDS) s = words.take(MAX_WORDS).joinToString(" ")
        if (s.length > MAX_CHARS) {
            val cut = s.take(MAX_CHARS)
            s = cut.substringBeforeLast(' ', cut).trimEnd(',', ';', ':', '-', ' ')
        }
        val bare = s.lowercase().trim().trim('.', '!', '?', ',', '।', ' ')
        if (bare.isEmpty() || bare in TRIVIAL) return null
        if (action != "ui_action" && mentionsTouch(s)) return null
        return s
    }

    /** The line to speak now: the model's cleaned `say` unless it repeats the last line, else a rotating template. */
    fun choose(modelSay: String?, action: String, userText: String, picker: SayPicker, fallback: SayKind): String {
        val c = clean(modelSay, action)
        if (c != null && !c.equals(picker.last, ignoreCase = true)) { picker.spoke(c); return c }
        return picker.pick(fallback, SayLang.of(userText))
    }
}
