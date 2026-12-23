package com.localagent.voice

/** Language of a reply, used to pick its voice and phrasing. Devanagari Hindi gets the Hindi voice;
 *  English and Roman Hindi (Hinglish) share the English voice, which reads Latin script correctly. */
enum class SpeechLanguage { ENGLISH, HINDI, HINGLISH;

    companion object {
        /**
         * HINDI when at least 30% of the letters are Devanagari (U+0900..U+097F).
         * HINGLISH when the text is Roman Hindi (Hinglish): Latin script, but the words are Hindi
         * ("capcut mein video edit karo"). At least two marker words, or one marker in a short command.
         * Everything else is ENGLISH.
         */
        fun of(text: String): SpeechLanguage {
            var letters = 0; var devanagari = 0
            for (c in text) {
                val isDevanagariLetter = c in '\u0900'..'\u0963' || c in '\u0971'..'\u097F'  // skips danda and digits
                if (isDevanagariLetter) { devanagari++; letters++ } else if (Character.isLetter(c)) letters++
            }
            if (letters > 0 && devanagari * 10 >= letters * 3) return HINDI
            val tokens = text.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
            val hits = tokens.count { it in HINGLISH_MARKERS }
            return if (hits >= 2 || (hits == 1 && tokens.size <= 4)) HINGLISH else ENGLISH
        }

        /** Roman-Hindi words that don't occur in ordinary English commands. */
        private val HINGLISH_MARKERS = setOf(
            "karo", "kar", "kholo", "khol", "khul", "badhao", "ghatao", "chalao", "lagao", "jodo",
            "hatao", "bhejo", "dikhao", "sunao", "mat", "nahi", "nahin", "haan", "aage", "pehle",
            "mera", "meri", "mujhe",
            "tera", "teri", "hai", "hain", "kya", "kaise", "kyun", "kab", "aur", "mein", "mei",
            "ko", "ka", "ki", "ke", "se", "par", "tak", "abhi", "phir", "wapas", "peeche", "neeche",
            "upar", "andar", "bahar", "wala", "wali", "bahut", "bohot", "zara", "thoda", "jaldi",
            "theek", "samajh", "batao", "bulao", "rok", "bandh", "chahiye", "hoga", "hogi", "gaya",
            "gayi", "raha", "rahi", "rahe", "karna", "hona", "jayega", "aayega", "dekho", "suno"
        )
    }
}
