package com.localagent.intent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone

/** Contacts from the phone book. Returns nothing (and the agent asks) when READ_CONTACTS isn't granted. */
class AndroidContactResolver(private val ctx: Context) : ContactResolver {
    private fun granted() = ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    override fun resolve(spoken: String): List<Pair<String, String>> {
        if (!granted()) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        ctx.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER),
            "${Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$spoken%"), "${Phone.TIMES_CONTACTED} DESC")?.use { c ->
            while (c.moveToNext() && out.size < 5) out += c.getString(0) to c.getString(1)
        }
        // Exact name first, then names that start with what was said.
        return out.distinctBy { it.first }.sortedWith(compareBy(
            { !it.first.equals(spoken, true) }, { !it.first.startsWith(spoken, true) }))
    }

    /** All contact names (for ASR hotwords, the re-ranker and the PII scrubber). */
    fun names(limit: Int = 500): List<String> {
        if (!granted()) return emptyList()
        val out = LinkedHashSet<String>()
        ctx.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext() && out.size < limit) c.getString(0)?.let { out += it.lowercase() }
        }
        return out.toList()
    }
}
