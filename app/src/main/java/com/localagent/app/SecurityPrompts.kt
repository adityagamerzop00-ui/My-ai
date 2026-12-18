package com.localagent.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.localagent.R
import com.localagent.log.FridayLog

/**
 * Tap-to-confirm for sensitive actions: a notification with Confirm / Cancel buttons. Used when a voice match
 * is required but the active speech engine can't hand Friday the audio (Google STT mode), or when the user
 * prefers tapping. The pending callback lives only in memory and expires after [TTL_MS].
 */
object TapConfirm {
    private const val CHANNEL = "confirm"
    private const val NOTIF_ID = 7
    private const val TTL_MS = 60_000L
    const val ACTION = "com.localagent.CONFIRM_TAP"

    @Volatile private var pending: Triple<String, Long, (Boolean) -> Unit>? = null

    fun request(ctx: Context, text: String, onAnswer: (Boolean) -> Unit) {
        val id = java.util.UUID.randomUUID().toString()
        pending = Triple(id, System.currentTimeMillis(), onAnswer)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Confirmations", NotificationManager.IMPORTANCE_HIGH))
        fun pi(yes: Boolean) = PendingIntent.getBroadcast(ctx, if (yes) 1 else 2,
            Intent(ctx, TapConfirmReceiver::class.java).setAction(ACTION).putExtra("id", id).putExtra("yes", yes),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(NOTIF_ID, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_friday).setContentTitle("Confirm with Friday").setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setTimeoutAfter(TTL_MS)
            .addAction(0, "Confirm", pi(true)).addAction(0, "Cancel", pi(false)).build())
        FridayLog.i("SEC", "tap confirmation requested")
    }

    fun cancel(ctx: Context) { pending = null; ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }

    internal fun answer(ctx: Context, id: String?, yes: Boolean) {
        val p = pending
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        if (p == null || p.first != id || System.currentTimeMillis() - p.second > TTL_MS) { FridayLog.w("SEC", "stale tap confirmation ignored"); return }
        pending = null
        FridayLog.i("SEC", "tap confirmation: ${if (yes) "confirmed" else "cancelled"}")
        p.third(yes)
    }
}

class TapConfirmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TapConfirm.ACTION) TapConfirm.answer(context, intent.getStringExtra("id"), intent.getBooleanExtra("yes", false))
    }
}
