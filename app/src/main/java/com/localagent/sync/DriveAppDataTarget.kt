package com.localagent.sync

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import com.localagent.log.FridayLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * EXPERIMENTAL Google Drive target: uploads to the hidden appDataFolder through the Drive v3 REST API with
 * OkHttp. The OAuth token comes from the phone's Google account via AccountManager (scope drive.appdata),
 * so no Play Services library is bundled. Google only issues that token to an app whose package name and
 * signing certificate are registered as an OAuth client in a Google Cloud project; the CI build is signed
 * with a throwaway debug key, so this works only after the user registers their own signing key.
 */
class DriveAppDataTarget(private val ctx: Context, private val accountName: String) : BackupTarget {
    override val name = "Google Drive (app data)"
    private val client = OkHttpClient.Builder().callTimeout(120, TimeUnit.SECONDS).build()

    private fun token(): String? = runCatching {
        AccountManager.get(ctx).blockingGetAuthToken(Account(accountName, "com.google"), SCOPE, true)
    }.onFailure { FridayLog.w("SYNC", "drive token failed: ${it.javaClass.simpleName}") }.getOrNull()

    private fun invalidate(t: String) = AccountManager.get(ctx).invalidateAuthToken("com.google", t)

    override suspend fun upload(fileName: String, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        repeat(2) {
            val t = token() ?: return@withContext false
            val meta = JSONObject().put("name", fileName).put("parents", org.json.JSONArray().put("appDataFolder")).toString()
            val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
                .addPart(meta.toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .addPart(bytes.toRequestBody("application/octet-stream".toMediaType())).build()
            val req = Request.Builder().url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
                .header("Authorization", "Bearer $t").post(body).build()
            client.newCall(req).execute().use { r ->
                FridayLog.i("SYNC", "drive upload HTTP ${r.code}")
                if (r.isSuccessful) return@withContext true
                if (r.code == 401) invalidate(t) else return@withContext false
            }
        }
        false
    }

    override suspend fun latest(): ByteArray? = withContext(Dispatchers.IO) {
        val t = token() ?: return@withContext null
        val list = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&orderBy=createdTime%20desc&pageSize=1&fields=files(id,name)")
            .header("Authorization", "Bearer $t").build()
        val id = client.newCall(list).execute().use { r ->
            if (!r.isSuccessful) { FridayLog.w("SYNC", "drive list HTTP ${r.code}"); return@withContext null }
            JSONObject(r.body?.string() ?: "{}").optJSONArray("files")?.optJSONObject(0)?.optString("id")
        } ?: return@withContext null
        client.newCall(Request.Builder().url("https://www.googleapis.com/drive/v3/files/$id?alt=media")
            .header("Authorization", "Bearer $t").build()).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
    }

    companion object { const val SCOPE = "oauth2:https://www.googleapis.com/auth/drive.appdata" }
}
