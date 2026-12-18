package com.localagent.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import com.localagent.log.FridayLog
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed keys in the Android Keystore. Key material never leaves secure hardware:
 * StrongBox (a separate secure chip) when the phone has one, otherwise the TEE.
 *
 *  - [AES_ALIAS]: AES-256-GCM, wraps the database passphrase and other small secrets.
 *  - [HMAC_ALIAS]: HMAC-SHA256, signs skill manifests (Module 7).
 */
object KeystoreKeys {
    const val AES_ALIAS = "friday.aes.v1"
    const val HMAC_ALIAS = "friday.hmac.v1"
    private const val PROVIDER = "AndroidKeyStore"
    private const val GCM_TAG_BITS = 128

    enum class Backing { STRONGBOX, TEE, SOFTWARE, UNKNOWN }

    private val ks: KeyStore get() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    @Synchronized fun aesKey(): SecretKey = (ks.getKey(AES_ALIAS, null) as? SecretKey) ?: generate(AES_ALIAS, aes = true)
    @Synchronized fun hmacKey(): SecretKey = (ks.getKey(HMAC_ALIAS, null) as? SecretKey) ?: generate(HMAC_ALIAS, aes = false)

    private fun spec(alias: String, aes: Boolean, strongBox: Boolean): KeyGenParameterSpec {
        val b = if (aes) KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
        else KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
        if (strongBox && Build.VERSION.SDK_INT >= 28) b.setIsStrongBoxBacked(true)
        return b.build()
    }

    private fun generate(alias: String, aes: Boolean): SecretKey {
        val algo = if (aes) KeyProperties.KEY_ALGORITHM_AES else KeyProperties.KEY_ALGORITHM_HMAC_SHA256
        // StrongBox first (API 28+); phones without it throw StrongBoxUnavailableException -> TEE.
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                return KeyGenerator.getInstance(algo, PROVIDER).apply { init(spec(alias, aes, strongBox = true)) }.generateKey()
                    .also { FridayLog.i("SEC", "$alias generated in StrongBox") }
            } catch (e: StrongBoxUnavailableException) {
                FridayLog.i("SEC", "no StrongBox, $alias falls back to TEE")
            } catch (e: Exception) {
                FridayLog.w("SEC", "StrongBox keygen failed for $alias (${e.javaClass.simpleName}), falling back to TEE")
            }
        }
        return KeyGenerator.getInstance(algo, PROVIDER).apply { init(spec(alias, aes, strongBox = false)) }.generateKey()
            .also { FridayLog.i("SEC", "$alias generated in TEE") }
    }

    /** Where the AES key really lives, for the Settings screen. */
    fun backing(): Backing = runCatching {
        val key = aesKey()
        val info = SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        when {
            Build.VERSION.SDK_INT >= 31 -> when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> Backing.STRONGBOX
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> Backing.TEE
                KeyProperties.SECURITY_LEVEL_SOFTWARE -> Backing.SOFTWARE
                else -> Backing.UNKNOWN
            }
            @Suppress("DEPRECATION") info.isInsideSecureHardware -> Backing.TEE
            else -> Backing.SOFTWARE
        }
    }.getOrDefault(Backing.UNKNOWN)

    /** AES-GCM with the Keystore key. Output: 12-byte IV || ciphertext+tag. */
    fun wrap(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aesKey()) }
        return c.iv + c.doFinal(plain)
    }

    fun unwrap(blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, aesKey(), GCMParameterSpec(GCM_TAG_BITS, blob, 0, 12))
        return c.doFinal(blob, 12, blob.size - 12)
    }

    fun hmac(data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").apply { init(hmacKey()) }.doFinal(data)
}
