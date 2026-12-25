package com.localagent.intent

/**
 * Known apps: spoken phrases -> official Android package names.
 * One table drives the LLM prompt's package map and the AppResolver, so they never drift apart.
 * [packages] lists candidates best first (stock Google app, then common OEM / regional variants);
 * the resolver picks the first one that is installed.
 */
data class KnownApp(val key: String, val packages: List<String>, val aliases: List<String> = emptyList())

object AppCatalog {
    val ALL: List<KnownApp> = listOf(
        // Clock, timer, alarm
        KnownApp("clock", listOf("com.google.android.deskclock", "com.sec.android.app.clockpackage", "com.android.deskclock",
            "com.oneplus.deskclock", "com.coloros.alarmclock", "com.vivo.alarmclock", "com.motorola.timeweatherwidget"),
            listOf("timer", "alarm", "stopwatch", "ghadi", "घड़ी", "alarm clock", "deskclock")),
        // Google
        KnownApp("youtube", listOf("com.google.android.youtube"), listOf("yt", "you tube", "यूट्यूब")),
        KnownApp("youtube music", listOf("com.google.android.apps.youtube.music"), listOf("yt music")),
        KnownApp("chrome", listOf("com.android.chrome"), listOf("browser", "google chrome", "क्रोम")),
        KnownApp("google", listOf("com.google.android.googlequicksearchbox"), listOf("google search")),
        KnownApp("gmail", listOf("com.google.android.gm"), listOf("mail", "email", "जीमेल")),
        KnownApp("maps", listOf("com.google.android.apps.maps"), listOf("google maps", "map", "नक्शा")),
        KnownApp("play store", listOf("com.android.vending"), listOf("playstore", "google play", "store")),
        KnownApp("photos", listOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery",
            "com.coloros.gallery3d", "com.android.gallery3d"), listOf("gallery", "google photos", "pictures", "गैलरी")),
        KnownApp("camera", listOf("com.google.android.GoogleCamera", "com.sec.android.app.camera", "com.android.camera",
            "com.oplus.camera", "com.android.camera2"), listOf("cam", "कैमरा")),
        KnownApp("phone", listOf("com.google.android.dialer", "com.samsung.android.dialer", "com.android.dialer"),
            listOf("dialer", "call app", "फोन")),
        KnownApp("contacts", listOf("com.google.android.contacts", "com.samsung.android.app.contacts", "com.android.contacts"),
            listOf("contact list")),
        KnownApp("messages", listOf("com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms"),
            listOf("sms", "text messages", "messaging")),
        KnownApp("calendar", listOf("com.google.android.calendar", "com.samsung.android.calendar", "com.android.calendar"),
            listOf("google calendar")),
        KnownApp("calculator", listOf("com.google.android.calculator", "com.sec.android.app.popupcalculator",
            "com.miui.calculator", "com.android.calculator2"), listOf("calc")),
        KnownApp("files", listOf("com.google.android.apps.nbu.files", "com.sec.android.app.myfiles",
            "com.android.documentsui", "com.mi.android.globalFileexplorer"), listOf("file manager", "my files")),
        KnownApp("settings", listOf("com.android.settings"), listOf("setting", "सेटिंग")),
        KnownApp("drive", listOf("com.google.android.apps.docs"), listOf("google drive")),
        KnownApp("docs", listOf("com.google.android.apps.docs.editors.docs"), listOf("google docs")),
        KnownApp("sheets", listOf("com.google.android.apps.docs.editors.sheets"), listOf("google sheets")),
        KnownApp("keep", listOf("com.google.android.keep"), listOf("google keep", "notes")),
        KnownApp("google pay", listOf("com.google.android.apps.nbu.paisa.user"), listOf("gpay", "g pay", "tez")),
        KnownApp("meet", listOf("com.google.android.apps.tachyon", "com.google.android.apps.meetings"), listOf("google meet", "duo")),
        KnownApp("translate", listOf("com.google.android.apps.translate"), listOf("google translate")),
        KnownApp("gemini", listOf("com.google.android.apps.bard"), listOf("bard")),
        KnownApp("lens", listOf("com.google.ar.lens"), listOf("google lens")),
        KnownApp("fit", listOf("com.google.android.apps.fitness"), listOf("google fit")),
        KnownApp("news", listOf("com.google.android.apps.magazines"), listOf("google news")),
        KnownApp("recorder", listOf("com.google.android.apps.recorder", "com.sec.android.app.voicenote", "com.android.soundrecorder"),
            listOf("voice recorder", "sound recorder")),
        // Social and chat
        KnownApp("whatsapp", listOf("com.whatsapp"), listOf("whats app", "watsapp", "व्हाट्सएप")),
        KnownApp("whatsapp business", listOf("com.whatsapp.w4b"), listOf("wa business")),
        KnownApp("instagram", listOf("com.instagram.android"), listOf("insta", "ig", "इंस्टाग्राम")),
        KnownApp("facebook", listOf("com.facebook.katana"), listOf("fb")),
        KnownApp("messenger", listOf("com.facebook.orca"), listOf("facebook messenger")),
        KnownApp("telegram", listOf("org.telegram.messenger"), listOf("tg")),
        KnownApp("snapchat", listOf("com.snapchat.android"), listOf("snap")),
        KnownApp("x", listOf("com.twitter.android"), listOf("twitter")),
        KnownApp("threads", listOf("com.instagram.barcelona")),
        KnownApp("linkedin", listOf("com.linkedin.android")),
        KnownApp("reddit", listOf("com.reddit.frontpage")),
        KnownApp("discord", listOf("com.discord")),
        KnownApp("pinterest", listOf("com.pinterest")),
        KnownApp("sharechat", listOf("in.mohalla.sharechat")),
        KnownApp("moj", listOf("in.mohalla.video")),
        KnownApp("josh", listOf("com.eterno.shortvideos")),
        KnownApp("truecaller", listOf("com.truecaller")),
        KnownApp("signal", listOf("org.thoughtcrime.securesms")),
        KnownApp("zoom", listOf("us.zoom.videomeetings")),
        KnownApp("teams", listOf("com.microsoft.teams"), listOf("microsoft teams")),
        // Music and video
        KnownApp("spotify", listOf("com.spotify.music")),
        KnownApp("jiosaavn", listOf("com.jio.media.jiobeats"), listOf("saavn", "jio saavn")),
        KnownApp("gaana", listOf("com.gaana")),
        KnownApp("wynk", listOf("com.bsbportal.music"), listOf("wynk music")),
        KnownApp("amazon music", listOf("com.amazon.mp3")),
        KnownApp("netflix", listOf("com.netflix.mediaclient")),
        KnownApp("prime video", listOf("com.amazon.avod.thirdpartyclient"), listOf("amazon prime", "prime")),
        KnownApp("jiohotstar", listOf("in.startv.hotstar"), listOf("hotstar", "jio hotstar", "disney hotstar", "jiocinema", "jio cinema")),
        KnownApp("sonyliv", listOf("com.sonyliv"), listOf("sony liv")),
        KnownApp("zee5", listOf("com.graymatrix.did"), listOf("zee 5")),
        KnownApp("mx player", listOf("com.mxtech.videoplayer.ad")),
        KnownApp("vlc", listOf("org.videolan.vlc")),
        KnownApp("twitch", listOf("tv.twitch.android.app")),
        KnownApp("pocket fm", listOf("com.radio.pocketfm")),
        // Shopping, food, travel
        KnownApp("amazon", listOf("in.amazon.mShop.android.shopping", "com.amazon.mShop.android.shopping"), listOf("amazon shopping")),
        KnownApp("flipkart", listOf("com.flipkart.android")),
        KnownApp("meesho", listOf("com.meesho.supply")),
        KnownApp("myntra", listOf("com.myntra.android")),
        KnownApp("ajio", listOf("com.ril.ajio")),
        KnownApp("zomato", listOf("com.application.zomato")),
        KnownApp("swiggy", listOf("in.swiggy.android")),
        KnownApp("blinkit", listOf("com.grofers.customerapp"), listOf("grofers")),
        KnownApp("zepto", listOf("com.zeptoconsumerapp")),
        KnownApp("bigbasket", listOf("com.bigbasket.mobileapp"), listOf("big basket")),
        KnownApp("jiomart", listOf("com.jpl.jiomart")),
        KnownApp("uber", listOf("com.ubercab")),
        KnownApp("ola", listOf("com.olacabs.customer")),
        KnownApp("rapido", listOf("com.rapido.passenger")),
        KnownApp("irctc", listOf("cris.org.in.prs.ima"), listOf("train ticket", "rail connect")),
        KnownApp("makemytrip", listOf("com.makemytrip"), listOf("mmt")),
        KnownApp("redbus", listOf("in.redbus.android")),
        // Payments and banking
        KnownApp("phonepe", listOf("com.phonepe.app"), listOf("phone pe")),
        KnownApp("paytm", listOf("net.one97.paytm")),
        KnownApp("bhim", listOf("in.org.npci.upiapp"), listOf("bhim upi")),
        KnownApp("cred", listOf("com.dreamplug.androidapp")),
        KnownApp("sbi yono", listOf("com.sbi.lotusintouch"), listOf("yono", "sbi")),
        // Utilities and work
        KnownApp("jio", listOf("com.jio.myjio"), listOf("myjio", "my jio")),
        KnownApp("airtel", listOf("com.myairtelapp"), listOf("airtel thanks")),
        KnownApp("digilocker", listOf("com.digilocker.android")),
        KnownApp("umang", listOf("in.gov.umang.negd.g2c")),
        KnownApp("aarogya setu", listOf("nic.goi.aarogyasetu")),
        KnownApp("chatgpt", listOf("com.openai.chatgpt"), listOf("chat gpt")),
        KnownApp("outlook", listOf("com.microsoft.office.outlook")),
        KnownApp("word", listOf("com.microsoft.office.word"), listOf("microsoft word")),
        KnownApp("excel", listOf("com.microsoft.office.excel")),
        KnownApp("adobe acrobat", listOf("com.adobe.reader"), listOf("pdf reader", "acrobat")),
        KnownApp("canva", listOf("com.canva.editor")),
        // Video editors: spoken names (incl. STT splits and Devanagari) -> editor package. Editing runs
        // as physical touches inside the foreground editor app (ui_action), never as a script.
        KnownApp("capcut", listOf("com.lemon.lvoverseas"),
            listOf("cap cut", "cap-cut", "capcut editor", "कैपकट", "कैप कट")),
        KnownApp("inshot", listOf("com.camerasideas.instashot"), listOf("in shot", "इंस्टाशॉट")),
        KnownApp("kinemaster", listOf("com.nexstreaming.app.kinemasterfree"), listOf("kine master", "kinemaster pro")),
        KnownApp("github", listOf("com.github.android")),
        KnownApp("duolingo", listOf("com.duolingo")),
        KnownApp("pw", listOf("xyz.penpencil.physicswala"), listOf("physics wallah")),
        // Games
        KnownApp("bgmi", listOf("com.pubg.imobile"), listOf("battlegrounds", "pubg")),
        KnownApp("free fire", listOf("com.dts.freefireth", "com.dts.freefiremax"), listOf("free fire max", "ff")),
        KnownApp("clash of clans", listOf("com.supercell.clashofclans"), listOf("coc")),
        KnownApp("ludo king", listOf("com.ludo.king"), listOf("ludo")),
        KnownApp("minecraft", listOf("com.mojang.minecraftpe")),
    )

    private val byPhrase: Map<String, KnownApp> = buildMap {
        ALL.forEach { a -> (a.aliases + a.key).forEach { putIfAbsent(norm(it), a) } }
    }

    fun norm(s: String): String = s.lowercase().trim().removeSuffix(" app").removePrefix("the ").trim()

    /** Catalog entry for a spoken phrase, an exact key/alias, or a package name. */
    fun lookup(spoken: String): KnownApp? {
        val s = norm(spoken)
        byPhrase[s]?.let { return it }
        ALL.firstOrNull { s in it.packages }?.let { return it }
        // Fuzzy fallback for STT mishearings ("cup cut" / "capcutt" for CapCut): one edit away from a
        // known phrase (spaces ignored), on names of 6+ letters only, so short names never fuzzy-match.
        val flat = s.replace(" ", "")
        if (flat.length < 6) return null
        var best: Pair<KnownApp, Float>? = null
        for (a in ALL) for (phrase in a.aliases + a.key) {
            val p = norm(phrase).replace(" ", "")
            if (p.length < 6) continue
            val r = ratio(flat, p)
            if (r >= 0.83f && (best == null || r > best.second)) best = a to r
        }
        return best?.first
    }

    private fun ratio(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) {
                val t = dp[j]; dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t
            }
        }
        return 1f - dp[b.length].toFloat() / maxOf(a.length, b.length)
    }

    /**
     * Compact JSON for the system prompt: phrase -> primary package, for the most-used apps only so the
     * cached prompt stays small (~600 tokens). The resolver still knows every alias and OEM variant.
     */
    fun promptJson(): String = ALL.filter { it.key in PROMPT_KEYS }
        .joinToString(",", "{", "}") { "\"${it.key}\":\"${it.packages.first()}\"" }

    /** The most-used apps, listed in the prompt. Every other entry still resolves in code. */
    val PROMPT_KEYS = setOf(
        "clock", "youtube", "youtube music", "chrome", "google", "gmail", "maps", "play store", "photos", "camera",
        "phone", "contacts", "messages", "calendar", "calculator", "files", "settings", "drive", "keep", "google pay",
        "whatsapp", "instagram", "facebook", "telegram", "snapchat", "x", "spotify", "jiosaavn", "netflix",
        "prime video", "jiohotstar", "amazon", "flipkart", "zomato", "swiggy", "blinkit", "uber", "ola",
        "phonepe", "paytm", "chatgpt", "bgmi", "free fire", "capcut", "inshot", "kinemaster"
    )
}
