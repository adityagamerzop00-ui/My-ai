package com.localagent.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.localagent.log.FridayLog

/**
 * API keys, tokens and other small secrets, encrypted at rest with EncryptedSharedPreferences
 * (AES-256-SIV keys, AES-256-GCM values) under a Keystore master key (StrongBox when available).
 * Values are read only at the moment they are needed (e.g. injected into a request header at dispatch)
 * and are never logged.
 */
class SecretVault private constructor(ctx: Context) {
    private val prefs: SharedPreferences = open(ctx.applicationContext)

    fun put(name: String, value: String) { prefs.edit().putString(KEY_PREFIX + name, value).apply() }
    fun get(name: String): String? = prefs.getString(KEY_PREFIX + name, null)
    fun remove(name: String) { prefs.edit().remove(KEY_PREFIX + name).apply() }
    fun names(): List<String> = prefs.all.keys.filter { it.startsWith(KEY_PREFIX) }.map { it.removePrefix(KEY_PREFIX) }.sorted()
    fun has(name: String) = prefs.contains(KEY_PREFIX + name)

    /** Binary values (voiceprint, sync keys) as Base64. */
    fun putBytes(name: String, v: ByteArray) = put(name, android.util.Base64.encodeToString(v, android.util.Base64.NO_WRAP))
    fun getBytes(name: String): ByteArray? = get(name)?.let { runCatching { android.util.Base64.decode(it, android.util.Base64.NO_WRAP) }.getOrNull() }

    companion object {
        private const val FILE = "friday_vault"
        private const val KEY_PREFIX = "s."
        @Volatile private var instance: SecretVault? = null
        fun get(ctx: Context): SecretVault = instance ?: synchronized(this) { instance ?: SecretVault(ctx).also { instance = it } }

        private fun open(ctx: Context): SharedPreferences {
            fun build(): SharedPreferences {
                val master = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).setRequestStrongBoxBacked(true).build()
                return EncryptedSharedPreferences.create(ctx, FILE, master,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
            }
            return try { build() } catch (e: Exception) {
                // A Keystore reset (e.g. after a lock-screen change on some OEMs) makes the old file unreadable.
                FridayLog.e("SEC", "vault unreadable, resetting it", e)
                ctx.deleteSharedPreferences(FILE)
                build()
            }
        }
    }
}
