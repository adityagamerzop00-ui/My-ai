package com.localagent.data.db

import android.content.Context
import com.localagent.log.FridayLog
import com.localagent.security.KeystoreKeys
import com.localagent.security.SecuritySettings
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.security.SecureRandom

/**
 * SQLCipher for the Room database.
 *
 * The passphrase is 32 random bytes (hex), generated once and stored only wrapped by the hardware-backed
 * Keystore AES-GCM key (files/db.key). On the first run after upgrading, an existing plaintext agent.db is
 * exported into an encrypted copy with sqlcipher_export(), verified, and swapped in; the plaintext file is
 * deleted only after the encrypted copy opens and has the same tables. If anything fails, Friday keeps using
 * the plaintext database (status "fallback", shown in Settings) instead of risking the user's data.
 */
object DbCrypto {
    private const val KEY_FILE = "db.key"

    /** The open-helper factory for Room, or null to stay on plaintext (fallback). */
    fun factory(ctx: Context, dbName: String): SupportOpenHelperFactory? {
        val sec = SecuritySettings.get(ctx)
        return try {
            System.loadLibrary("sqlcipher")
            val pass = passphrase(ctx)
            val db = ctx.getDatabasePath(dbName)
            if (sec.dbEncryption != "on" && db.exists() && !isEncrypted(db)) migrate(db, pass)
            sec.dbEncryption = "on"
            FridayLog.i("SEC", "database encrypted (SQLCipher)")
            SupportOpenHelperFactory(pass.toByteArray(Charsets.UTF_8))
        } catch (e: Throwable) {
            FridayLog.e("SEC", "database encryption unavailable, using plaintext fallback", e)
            sec.dbEncryption = "fallback"
            null
        }
    }

    private fun passphrase(ctx: Context): String {
        val f = File(ctx.filesDir, KEY_FILE)
        if (f.exists()) return String(KeystoreKeys.unwrap(f.readBytes()), Charsets.UTF_8)
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val hex = raw.joinToString("") { "%02x".format(it) }
        val tmp = File(ctx.filesDir, "$KEY_FILE.tmp")
        tmp.writeBytes(KeystoreKeys.wrap(hex.toByteArray(Charsets.UTF_8)))
        check(tmp.renameTo(f)) { "could not store db key" }
        return hex
    }

    /** A plaintext SQLite file starts with "SQLite format 3\u0000"; an encrypted one is random bytes. */
    fun isEncrypted(db: File): Boolean {
        if (!db.exists() || db.length() < 16) return false
        val head = ByteArray(16); db.inputStream().use { it.read(head) }
        return String(head, Charsets.US_ASCII) != "SQLite format 3\u0000"
    }

    private fun migrate(plain: File, pass: String) {
        val t0 = System.currentTimeMillis()
        val enc = File(plain.parentFile, plain.name + ".enc")
        enc.delete()
        val src = SQLiteDatabase.openDatabase(plain.absolutePath, "", null, SQLiteDatabase.OPEN_READWRITE, null, null)
        val version: Int
        val tables: Long
        try {
            src.rawQuery("PRAGMA wal_checkpoint(FULL)", null).close()
            version = src.version
            tables = src.compileStatement("SELECT count(*) FROM sqlite_master WHERE type='table'").simpleQueryForLong()
            src.execSQL("ATTACH DATABASE '${enc.absolutePath.replace("'", "''")}' AS encrypted KEY '$pass'")
            src.rawQuery("SELECT sqlcipher_export('encrypted')", null).use { it.moveToFirst() }
            src.execSQL("PRAGMA encrypted.user_version = $version")
            src.execSQL("DETACH DATABASE encrypted")
        } finally { src.close() }

        // Verify before touching the original.
        val check = SQLiteDatabase.openDatabase(enc.absolutePath, pass, null, SQLiteDatabase.OPEN_READONLY, null, null)
        try {
            val n = check.compileStatement("SELECT count(*) FROM sqlite_master WHERE type='table'").simpleQueryForLong()
            check(n == tables && check.version == version) { "encrypted copy mismatch ($n/$tables tables, v${check.version}/$version)" }
        } finally { check.close() }

        val backup = File(plain.parentFile, plain.name + ".plain-bak")
        check(plain.renameTo(backup)) { "could not move plaintext db aside" }
        if (!enc.renameTo(plain)) { backup.renameTo(plain); error("could not swap in encrypted db") }
        listOf("-wal", "-shm", "-journal").forEach { File(plain.path + it).delete(); File(backup.path + it).delete() }
        backup.delete()
        FridayLog.i("SEC", "migrated plaintext database to SQLCipher ($tables tables, v$version) in ${System.currentTimeMillis() - t0} ms")
    }
}
