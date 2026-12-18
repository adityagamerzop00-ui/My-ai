package com.localagent.security

import android.content.Context
import android.content.SharedPreferences

/** Security switches (not secret themselves). The LAN allowlist and opt-in feed [SsrfGuard]. */
class SecuritySettings private constructor(ctx: Context) {
    private val p: SharedPreferences = ctx.applicationContext.getSharedPreferences("friday_security", Context.MODE_PRIVATE)

    var lanOptIn: Boolean
        get() = p.getBoolean("lan_opt_in", false)
        set(v) { p.edit().putBoolean("lan_opt_in", v).apply(); apply() }

    /** Host names or IPs the user allowed on the local network (e.g. "mypc.local", "192.168.1.20"). */
    var lanHosts: Set<String>
        get() = p.getStringSet("lan_hosts", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("lan_hosts", v.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()).apply(); apply() }

    /** Ask for a voice match on sensitive actions once a voiceprint is enrolled. */
    var voiceMatchRequired: Boolean
        get() = p.getBoolean("voice_match", true)
        set(v) { p.edit().putBoolean("voice_match", v).apply() }

    var dbEncryption: String
        get() = p.getString("db_encryption", "unknown")!!
        set(v) { p.edit().putString("db_encryption", v).apply() }

    /** Push the LAN policy into the process-wide guard. */
    fun apply() { SsrfGuard.policy = SsrfGuard.Policy(lanOptIn, lanHosts) }

    companion object {
        @Volatile private var instance: SecuritySettings? = null
        fun get(ctx: Context): SecuritySettings = instance ?: synchronized(this) {
            instance ?: SecuritySettings(ctx).also { instance = it; it.apply() }
        }
    }
}
