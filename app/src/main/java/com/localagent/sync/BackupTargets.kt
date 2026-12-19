package com.localagent.sync

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.localagent.log.FridayLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Where an encrypted backup goes. */
interface BackupTarget {
    val name: String
    suspend fun upload(fileName: String, bytes: ByteArray): Boolean
    /** The newest backup this target holds, if it can read one back. */
    suspend fun latest(): ByteArray? = null
}

/**
 * Local backups: Downloads/Friday_Backups (MediaStore on Android 10+, so no storage permission is needed),
 * plus the newest five in app-private storage for one-tap restore. Android 8-9 without storage permission
 * falls back to the app's own external folder (Android/data/com.localagent/files/Friday_Backups).
 */
class LocalBackupTarget(private val ctx: Context) : BackupTarget {
    override val name = "Downloads/Friday_Backups"
    private val privateDir get() = File(ctx.filesDir, "backups").apply { mkdirs() }

    override suspend fun upload(fileName: String, bytes: ByteArray): Boolean {
        File(privateDir, fileName).writeBytes(bytes)
        privateDir.listFiles()?.sortedByDescending { it.name }?.drop(5)?.forEach { it.delete() }
        return runCatching { writePublic(fileName, bytes) }.onFailure { FridayLog.e("SYNC", "public backup copy failed", it) }.getOrDefault(false)
    }

    override suspend fun latest(): ByteArray? = privateDir.listFiles()?.filter { it.name.endsWith(EXT) }?.maxByOrNull { it.name }?.readBytes()

    private fun writePublic(fileName: String, bytes: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Friday_Backups")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
            FridayLog.i("SYNC", "backup written to Download/Friday_Backups/$fileName")
            return true
        }
        @Suppress("DEPRECATION")
        val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Friday_Backups")
        val dir = if (ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            pub else File(ctx.getExternalFilesDir(null), "Friday_Backups")
        dir.mkdirs()
        File(dir, fileName).writeBytes(bytes)
        FridayLog.i("SYNC", "backup written to ${dir.absolutePath}/$fileName")
        return true
    }

    companion object {
        const val EXT = ".fbk"
        fun newName(): String = "friday-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + EXT
    }
}
