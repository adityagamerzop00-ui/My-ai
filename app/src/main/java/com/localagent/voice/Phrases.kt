package com.localagent.voice

/** Friday's fixed spoken lines in English and Hindi, so a Hindi turn is answered in Hindi. */
object Phrases {
    fun yes(l: SpeechLanguage) = if (l == SpeechLanguage.HINDI) "हाँ?" else "Yes?"
    fun cancelled(l: SpeechLanguage) = if (l == SpeechLanguage.HINDI) "ठीक है, रद्द कर दिया।" else "Okay, cancelled."
    fun tooSlow(l: SpeechLanguage) = if (l == SpeechLanguage.HINDI) "माफ़ कीजिए, देर हो गई। फिर से बोलिए?" else "Sorry, that took too long. Say it again?"
    fun didntGet(l: SpeechLanguage) = if (l == SpeechLanguage.HINDI) "माफ़ कीजिए, समझ नहीं आया।" else "Sorry, I didn't get that."
    fun cantYet(l: SpeechLanguage) = if (l == SpeechLanguage.HINDI) "यह मैं अभी नहीं कर सकती।" else "I can't do that yet."
    fun failed(l: SpeechLanguage) = if (l == SpeechLanguage.HINDI) "यह नहीं हो पाया।" else "That didn't work."
    fun goAhead(l: SpeechLanguage) = if (l == SpeechLanguage.HINDI) "आगे बढ़ूँ?" else "Should I go ahead?"
    fun call(l: SpeechLanguage, name: String) = if (l == SpeechLanguage.HINDI) "$name को कॉल करूँ?" else "Call $name?"
    fun send(l: SpeechLanguage, name: String, text: String) =
        if (l == SpeechLanguage.HINDI) "$name को भेजूँ: \"$text\"?" else "Send $name: \"$text\"?"
    fun alarm(l: SpeechLanguage, h: Int, m: Int) =
        if (l == SpeechLanguage.HINDI) "%d:%02d का अलार्म लगा दिया।".format(h, m) else "Alarm set for %d:%02d.".format(h, m)
    fun timer(l: SpeechLanguage) = if (l == SpeechLanguage.HINDI) "टाइमर शुरू हो गया।" else "Timer started."
    fun sent(l: SpeechLanguage) = if (l == SpeechLanguage.HINDI) "भेज दिया।" else "Sent."
    fun toggled(l: SpeechLanguage, setting: String, on: Boolean): String {
        if (l != SpeechLanguage.HINDI) return "${setting.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }} ${if (on) "on" else "off"}."
        val name = when (setting) {
            "WIFI" -> "वाई-फ़ाई"; "BLUETOOTH" -> "ब्लूटूथ"; "FLASHLIGHT" -> "टॉर्च"; "DND" -> "डू नॉट डिस्टर्ब"
            "AIRPLANE" -> "एयरप्लेन मोड"; "BRIGHTNESS_MAX" -> "पूरी ब्राइटनेस"; "BRIGHTNESS_MIN" -> "कम ब्राइटनेस"; else -> setting.lowercase()
        }
        return "$name ${if (on) "चालू" else "बंद"}।"
    }
    fun challenge(l: SpeechLanguage, phrase: String) =
        if (l == SpeechLanguage.HINDI) "पुष्टि के लिए बोलिए: $phrase" else "To confirm, say: $phrase."
    fun voiceMismatch(l: SpeechLanguage) =
        if (l == SpeechLanguage.HINDI) "आवाज़ मेल नहीं खाई, इसलिए मैं यह नहीं करूँगी।" else "Your voice didn't match, so I won't do that."
    fun tapToConfirm(l: SpeechLanguage) =
        if (l == SpeechLanguage.HINDI) "मेरी नोटिफ़िकेशन पर कन्फ़र्म दबाइए।" else "I can't check your voice in this mode. Tap Confirm on my notification."
    /** Lines the executor returns in English, spoken in Hindi on a Hindi turn. */
    fun localize(l: SpeechLanguage, line: String): String = if (l != SpeechLanguage.HINDI) line else when (line) {
        "Something went wrong." -> "कुछ गड़बड़ हो गई।"
        "That didn't work after a few tries." -> "कुछ कोशिशों के बाद भी नहीं हो पाया।"
        else -> line
    }
}
