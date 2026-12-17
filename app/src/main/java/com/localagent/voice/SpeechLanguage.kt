package com.localagent.voice

/** Language of a reply, used to pick its native Piper voice. Each language always uses the same voice. */
enum class SpeechLanguage { ENGLISH, HINDI;

    companion object {
        /**
         * HINDI when at least 30% of the letters are Devanagari (U+0900..U+097F), else ENGLISH.
         * Romanised Hindi ("kal milte hain") stays on the English voice, which reads Latin script correctly.
         */
        fun of(text: String): SpeechLanguage {
            var letters = 0; var devanagari = 0
            for (c in text) {
                val isDevanagariLetter = c in '\u0900'..'\u0963' || c in '\u0971'..'\u097F'  // skips danda and digits
                if (isDevanagariLetter) { devanagari++; letters++ } else if (Character.isLetter(c)) letters++
            }
            return if (letters > 0 && devanagari * 10 >= letters * 3) HINDI else ENGLISH
        }
    }
}
