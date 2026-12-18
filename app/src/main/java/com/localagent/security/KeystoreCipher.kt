package com.localagent.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM with a non-exportable key in the Android Keystore. Output: [version=1][iv 12][ciphertext+tag].
 * The key never leaves the secure hardware (where the phone has it), so data sealed here can only be opened
 * by this app install on this phone.
 */
object KeystoreCipher {
    private const val ALIAS = "friday_master_aes_v1"
    private const val VERSION: Byte = 1

    @Synchronized
    fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build())
        return gen.generateKey()
    }

    fun encrypt(plain: ByteArray, aad: ByteArray? = null): ByteArray {
        val c = Cipher.getInstance(AesGcm.TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())                    // the keystore picks a random IV
        aad?.let { c.updateAAD(it) }
        val ct = c.doFinal(plain)
        val iv = c.iv
        require(iv.size == AesGcm.IV_BYTES) { "unexpected IV size ${iv.size}" }
        return byteArrayOf(VERSION) + iv + ct
    }

    fun decrypt(sealed: ByteArray, aad: ByteArray? = null): ByteArray {
        require(sealed.size > 1 + AesGcm.IV_BYTES && sealed[0] == VERSION) { "not a Friday keystore blob" }
        val iv = sealed.copyOfRange(1, 1 + AesGcm.IV_BYTES)
        val c = Cipher.getInstance(AesGcm.TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(AesGcm.TAG_BITS, iv))
        aad?.let { c.updateAAD(it) }
        return c.doFinal(sealed, 1 + AesGcm.IV_BYTES, sealed.size - 1 - AesGcm.IV_BYTES)
    }
}
