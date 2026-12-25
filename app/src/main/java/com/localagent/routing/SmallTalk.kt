package com.localagent.routing

import com.localagent.voice.SpeechLanguage

/**
 * Instant local small-talk (0.6.2): greetings, how-are-you, thanks, bye, name questions and a
 * standalone "ok" in English, Hindi (Devanagari) and Hinglish. Whole-utterance matches only, so
 * "hello play music" and "thank you, open WhatsApp" still route normally. No model is touched:
 * the reply is immediate even while the 0.5B parser / 1.5B are still cold-loading.
 */
object SmallTalk {

    fun replyFor(text: String, lang: SpeechLanguage): String? {
        val key = normalize(text) ?: return null
        val intent = INTENTS[key] ?: return null
        val byLang = REPLIES.getValue(intent)
        val variants = byLang[lang] ?: byLang.getValue(SpeechLanguage.ENGLISH)
        return variants[key.hashCode().mod(variants.size)]
    }

    /** Lowercase, punctuation-trimmed tokens; a wake name ("friday"/"jarvis") around the phrase is dropped. */
    private fun normalize(text: String): String? {
        val tokens = text.lowercase().split(Regex("\\s+"))
            .map { it.trim('.', ',', '!', '?', '।', ':', ';') }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val t = tokens.toMutableList()
        if (t.size >= 3 && t[0] in WAKE_PREFIX && t[1] in NAMES) { t.removeAt(0); t.removeAt(0) }  // "hey friday hello"
        else if (t.size >= 2 && t[0] in NAMES) t.removeAt(0)                                        // "jarvis hello"
        if (t.size >= 2 && t.last() in NAMES) t.removeAt(t.lastIndex)                               // "hello friday"
        return t.joinToString(" ").takeIf { it.isNotEmpty() }
    }

    private enum class Intent { GREET, HOW_ARE_YOU, THANKS, BYE, NAME, OK, SORRY }

    private val NAMES = setOf("friday", "jarvis")
    private val WAKE_PREFIX = setOf("hey", "ok", "okay", "hi", "hello")

    private val INTENTS: Map<String, Intent> = buildMap {
        fun on(i: Intent, vararg keys: String) { keys.forEach { put(it, i) } }
        on(Intent.GREET,
            "hello", "hi", "hii", "hiii", "hey", "hai", "namaste", "namaskar", "namaste ji", "namaskar ji",
            "hello ji", "hi ji", "good morning", "good afternoon", "good evening", "good night",
            "हेलो", "हैलो", "हाय", "नमस्ते", "नमस्कार", "नमस्ते जी", "हेलो जी", "सुप्रभात", "शुभ प्रभात")
        on(Intent.HOW_ARE_YOU,
            "how are you", "how r you", "kaise ho", "kaise hain", "kaise ho tum", "tum kaise ho",
            "aap kaise hain", "kya haal hai", "kya haal", "aur batao", "aur sunao",
            "कैसे हो", "आप कैसे हैं", "क्या हाल है", "और बताओ", "और सुनाओ")
        on(Intent.THANKS,
            "thanks", "thank you", "thank you so much", "thankyou", "thx", "dhanyavaad", "dhanyavad",
            "bahut dhanyavaad", "shukriya", "शुक्रिया", "धन्यवाद", "बहुत धन्यवाद")
        on(Intent.BYE,
            "bye", "bye bye", "goodbye", "good bye", "alvida", "see you", "see you later", "see you soon",
            "phir milte hain", "chal phir milte hain", "अलविदा", "फिर मिलते हैं")
        on(Intent.NAME,
            "what is your name", "whats your name", "what's your name", "your name", "who are you",
            "tumhara naam kya hai", "tumhara naam", "tera naam kya hai", "tum kaun ho", "tum kaun",
            "aap kaun hain", "aapka naam kya hai",
            "तुम्हारा नाम क्या है", "तुम कौन हो", "आपका नाम क्या है", "आप कौन हैं")
        on(Intent.OK,
            "ok", "okay", "ok ji", "okay ji", "achha", "acha", "theek hai",
            "ठीक है", "अच्छा")
        on(Intent.SORRY,
            "sorry", "maaf karna", "माफ़ करना", "माफ करो")
    }

    private val REPLIES: Map<Intent, Map<SpeechLanguage, List<String>>> = mapOf(
        Intent.GREET to mapOf(
            SpeechLanguage.ENGLISH to listOf("Hello! How can I help?", "Hi there! What can I do for you?"),
            SpeechLanguage.HINGLISH to listOf("Hello! Kaise ho? Batao, kya karun?", "Hi! Bolo, kya help chahiye?"),
            SpeechLanguage.HINDI to listOf("नमस्ते! मैं आपकी क्या मदद कर सकता हूँ?", "हेलो! बोलिए, क्या करूँ?")),
        Intent.HOW_ARE_YOU to mapOf(
            SpeechLanguage.ENGLISH to listOf("I'm doing great, thanks for asking! How can I help?", "All good here. Tell me, what should I do?"),
            SpeechLanguage.HINGLISH to listOf("Main badhiya hoon, tum batao — kya karun?", "Sab theek hai! Bolo, kya help chahiye?"),
            SpeechLanguage.HINDI to listOf("मैं ठीक हूँ, धन्यवाद! आप बताइए, क्या करूँ?", "सब बढ़िया है। बोलिए, क्या मदद करूँ?")),
        Intent.THANKS to mapOf(
            SpeechLanguage.ENGLISH to listOf("You're welcome!", "Anytime! Glad to help."),
            SpeechLanguage.HINGLISH to listOf("You're welcome! Kuch aur chahiye?", "Koi baat nahi, madad karke khushi hoti hai."),
            SpeechLanguage.HINDI to listOf("आपका स्वागत है!", "कोई बात नहीं, खुशी हुई मदद करके।")),
        Intent.BYE to mapOf(
            SpeechLanguage.ENGLISH to listOf("Bye! See you soon.", "Goodbye! I'll be here when you need me."),
            SpeechLanguage.HINGLISH to listOf("Bye! Phir milte hain.", "Alvida! Kuch chahiye ho to bula lena."),
            SpeechLanguage.HINDI to listOf("अलविदा! फिर मिलते हैं।", "बाय! जब ज़रूरत हो बुला लीजिएगा।")),
        Intent.NAME to mapOf(
            SpeechLanguage.ENGLISH to listOf("I'm Friday, your on-device assistant.", "My name is Friday. I live right here on your phone."),
            SpeechLanguage.HINGLISH to listOf("Main Friday hoon — tumhara apna on-phone assistant.", "Mera naam Friday hai. Main tumhare phone mein hi rehta hoon."),
            SpeechLanguage.HINDI to listOf("मेरा नाम Friday है — मैं आपके फोन पर ही रहने वाला असिस्टेंट हूँ।", "मैं Friday हूँ, आपकी मदद के लिए यहीं हूँ।")),
        Intent.OK to mapOf(
            SpeechLanguage.ENGLISH to listOf("Okay!", "Got it!"),
            SpeechLanguage.HINGLISH to listOf("Theek hai!", "Done!"),
            SpeechLanguage.HINDI to listOf("ठीक है!", "बिल्कुल!")),
        Intent.SORRY to mapOf(
            SpeechLanguage.ENGLISH to listOf("No problem at all.", "Don't worry about it."),
            SpeechLanguage.HINGLISH to listOf("Koi baat nahi!", "Arre, koi tension nahi."),
            SpeechLanguage.HINDI to listOf("कोई बात नहीं!", "चिंता मत कीजिए।"))
    )
}
