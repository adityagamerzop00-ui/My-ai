package com.localagent.voice

/** Friday's fixed spoken lines in English, Hindi and Hinglish (Roman Hindi), so a turn is answered
 *  in the language/script the user spoke. Hinglish lines are Latin script (English voice). */
object Phrases {
    fun yes(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "हाँ?"
        SpeechLanguage.HINGLISH -> "Haan?"
        else -> "Yes?"
    }
    fun cancelled(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "ठीक है, रद्द कर दिया।"
        SpeechLanguage.HINGLISH -> "Theek hai, cancel kar diya."
        else -> "Okay, cancelled."
    }
    fun tooSlow(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "माफ़ कीजिए, देर हो गई। फिर से बोलिए?"
        SpeechLanguage.HINGLISH -> "Sorry, der ho gayi. Phir se bolo?"
        else -> "Sorry, that took too long. Say it again?"
    }
    fun didntGet(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "माफ़ कीजिए, समझ नहीं आया।"
        SpeechLanguage.HINGLISH -> "Sorry, samajh nahi aaya."
        else -> "Sorry, I didn't get that."
    }
    fun oneMoment(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "एक पल…"
        SpeechLanguage.HINGLISH -> "Ek pal…"
        else -> "One moment…"
    }
    fun hintTeach(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "अगर आप करके दिखाएँ तो मैं सीख लूँगा — 'start teaching' बोलिए, एक बार करके दिखाइए, फिर 'save skill as' और एक नाम बोलिए।"
        SpeechLanguage.HINGLISH -> "Agar aap karke dikhao to main seekh lunga — 'start teaching' bolo, ek baar karke dikhao, phir 'save skill as' aur ek naam bolo."
        else -> "If you show me how, I can learn it — say 'start teaching', do it once, then say 'save skill as' and a name."
    }
    fun cantYet(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "यह मैं अभी नहीं कर सकती।"
        SpeechLanguage.HINGLISH -> "Yeh main abhi nahi kar sakti."
        else -> "I can't do that yet."
    }
    fun failed(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "यह नहीं हो पाया।"
        SpeechLanguage.HINGLISH -> "Yeh nahi ho paya."
        else -> "That didn't work."
    }
    fun goAhead(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "आगे बढ़ूँ?"
        SpeechLanguage.HINGLISH -> "Aage badhun?"
        else -> "Should I go ahead?"
    }
    fun call(l: SpeechLanguage, name: String) = when (l) {
        SpeechLanguage.HINDI -> "$name को कॉल करूँ?"
        SpeechLanguage.HINGLISH -> "$name ko call karun?"
        else -> "Call $name?"
    }
    fun send(l: SpeechLanguage, name: String, text: String) = when (l) {
        SpeechLanguage.HINDI -> "$name को भेजूँ: \"$text\"?"
        SpeechLanguage.HINGLISH -> "$name ko bhejun: \"$text\"?"
        else -> "Send $name: \"$text\"?"
    }
    fun alarm(l: SpeechLanguage, h: Int, m: Int) = when (l) {
        SpeechLanguage.HINDI -> "%d:%02d का अलार्म लगा दिया।".format(h, m)
        SpeechLanguage.HINGLISH -> "Alarm %d:%02d laga diya.".format(h, m)
        else -> "Alarm set for %d:%02d.".format(h, m)
    }
    fun timer(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "टाइमर शुरू हो गया।"
        SpeechLanguage.HINGLISH -> "Timer shuru ho gaya."
        else -> "Timer started."
    }
    fun sent(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "भेज दिया।"
        SpeechLanguage.HINGLISH -> "Bhej diya."
        else -> "Sent."
    }
    fun toggled(l: SpeechLanguage, setting: String, on: Boolean): String {
        val state = if (on) "on" else "off"
        return when (l) {
            SpeechLanguage.HINDI -> {
                val name = when (setting) {
                    "WIFI" -> "वाई-फ़ाई"; "BLUETOOTH" -> "ब्लूटूथ"; "FLASHLIGHT" -> "टॉर्च"; "DND" -> "डू नॉट डिस्टर्ब"
                    "AIRPLANE" -> "एयरप्लेन मोड"; "BRIGHTNESS_MAX" -> "पूरी ब्राइटनेस"; "BRIGHTNESS_MIN" -> "कम ब्राइटनेस"; else -> setting.lowercase()
                }
                "$name ${if (on) "चालू" else "बंद"}।"
            }
            SpeechLanguage.HINGLISH -> "${setting.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }} ${if (on) "chalu" else "band"} kar diya."
            else -> "${setting.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }} $state."
        }
    }
    fun challenge(l: SpeechLanguage, phrase: String) = when (l) {
        SpeechLanguage.HINDI -> "पुष्टि के लिए बोलिए: $phrase"
        SpeechLanguage.HINGLISH -> "Confirm karne ke liye bolo: $phrase"
        else -> "To confirm, say: $phrase."
    }
    fun voiceMismatch(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "आवाज़ मेल नहीं खाई, इसलिए मैं यह नहीं करूँगी।"
        SpeechLanguage.HINGLISH -> "Aawaz match nahi hui, isliye main yeh nahi karungi."
        else -> "Your voice didn't match, so I won't do that."
    }
    fun tapToConfirm(l: SpeechLanguage) = when (l) {
        SpeechLanguage.HINDI -> "मेरी नोटिफ़िकेशन पर कन्फ़र्म दबाइए।"
        SpeechLanguage.HINGLISH -> "Meri notification par Confirm dabao."
        else -> "I can't check your voice in this mode. Tap Confirm on my notification."
    }
    /** Lines the executor returns in English, spoken in Hindi/Hinglish on a Hindi/Hinglish turn. */
    fun localize(l: SpeechLanguage, line: String): String = when (l) {
        SpeechLanguage.HINDI -> when (line) {
            "Something went wrong." -> "कुछ गड़बड़ हो गई।"
            "That didn't work after a few tries." -> "कुछ कोशिशों के बाद भी नहीं हो पाया।"
            else -> line
        }
        SpeechLanguage.HINGLISH -> when (line) {
            "Something went wrong." -> "Kuch gadbad ho gayi."
            "That didn't work after a few tries." -> "Kuch koshishon ke baad bhi nahi ho paya."
            else -> line
        }
        else -> line
    }
}
