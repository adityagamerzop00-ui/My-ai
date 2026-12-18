package com.localagent.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.localagent.log.FridayLog

/**
 * Secrets (API keys, tokens, the voiceprint, the backup passphrase) in EncryptedSharedPreferences:
 * keys and values are encrypted with AES-256 under a Keystore master key. Values are never logged.
 */
class SecretVault private constructor(ctx: Context) {
    private val prefs: SharedPreferences = runCatching { open(ctx) }.getOrElse {
        // A restored/corrupted keyset can't be opened: start a fresh vault rather than crash the app.
        FridayLog.e("SEC", "vault could not be opened, resetting it", it)
        ctx.deleteSharedPreferences(FILE)
        open(ctx)
    }

    private fun open(ctx: Context): SharedPreferences {
        val master = MasterKey.Builder(ctx.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(ctx.applicationContext, FILE, master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }

    fun put(name: String, value: String) { prefs.edit().putString(name, value).apply(); FridayLog.i("SEC", "vault: saved \"$name\"") }
    fun get(name: String): String? = prefs.getString(name, null)
    fun has(name: String) = prefs.contains(name)
    fun remove(name: String) { prefs.edit().remove(name).apply(); FridayLog.i("SEC", "vault: removed \"$name\"") }
    /** Secret names only, never values. Internal entries (voiceprint etc.) start with "_". */
    fun names(): List<String> = prefs.all.keys.filter { !it.startsWith("_") }.sorted()

    companion object {
        private const val FILE = "friday_vault"
        @Volatile private var instance: SecretVault? = null
        fun get(ctx: Context): SecretVault = instance ?: synchronized(this) { instance ?: SecretVault(ctx).also { instance = it } }
        /** Set when the vault is open, for code that has no Context (template resolution). */
        val current: SecretVault? get() = instance
    }
}
