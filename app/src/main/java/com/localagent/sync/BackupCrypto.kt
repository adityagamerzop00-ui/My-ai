package com.localagent.sync

import com.localagent.security.AesGcm
import com.localagent.security.KeystoreCipher
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Backup file format: "FRDB" | version 1 | mode | (salt 16, passphrase mode only) | sealed(gzip(json)).
 * mode 1 = Android Keystore key (module 1): opens only on this phone and this app install.
 * mode 2 = passphrase (PBKDF2-HMAC-SHA256 -> AES-256-GCM): portable to a new phone or a reinstall.
 * The header is authenticated as AAD, so it can't be swapped.
 */
object BackupCrypto {
    private val MAGIC = "FRDB".toByteArray()
    private const val VERSION: Byte = 1
    const val MODE_KEYSTORE: Byte = 1
    const val MODE_PASSPHRASE: Byte = 2

    fun seal(plain: ByteArray, passphrase: CharArray?, keystore: (ByteArray, ByteArray) -> ByteArray = { p, a -> KeystoreCipher.encrypt(p, a) }): ByteArray {
        val z = gzip(plain)
        return if (passphrase == null || passphrase.isEmpty()) {
            val header = MAGIC + byteArrayOf(VERSION, MODE_KEYSTORE)
            header + keystore(z, header)
        } else {
            val salt = AesGcm.random(AesGcm.SALT_BYTES)
            val header = MAGIC + byteArrayOf(VERSION, MODE_PASSPHRASE) + salt
            header + AesGcm.encrypt(AesGcm.deriveKey(passphrase, salt), z, header)
        }
    }

    fun mode(sealed: ByteArray): Byte? =
        if (sealed.size > 6 && sealed.copyOfRange(0, 4).contentEquals(MAGIC) && sealed[4] == VERSION) sealed[5] else null

    fun open(sealed: ByteArray, passphrase: CharArray?, keystore: (ByteArray, ByteArray) -> ByteArray = { c, a -> KeystoreCipher.decrypt(c, a) }): ByteArray {
        val m = mode(sealed) ?: throw IllegalArgumentException("not a Friday backup")
        val z = when (m) {
            MODE_KEYSTORE -> { val header = sealed.copyOfRange(0, 6); keystore(sealed.copyOfRange(6, sealed.size), header) }
            MODE_PASSPHRASE -> {
                require(passphrase != null && passphrase.isNotEmpty()) { "this backup needs its passphrase" }
                val header = sealed.copyOfRange(0, 6 + AesGcm.SALT_BYTES)
                val salt = header.copyOfRange(6, header.size)
                AesGcm.decrypt(AesGcm.deriveKey(passphrase, salt), sealed.copyOfRange(header.size, sealed.size), header)
            }
            else -> throw IllegalArgumentException("unknown backup mode $m")
        }
        return gunzip(z)
    }

    private fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    private fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }
}
