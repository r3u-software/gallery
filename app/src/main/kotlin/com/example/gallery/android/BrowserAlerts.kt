package com.example.gallery.android

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.example.gallery.R
import com.example.gallery.server.BrowserAlerts
import com.example.gallery.server.NewBrowser
import java.text.DateFormat
import java.util.Date

/** Posts "New browser connected". The server calls this at most once per browser per server start. */
class BrowserAlertNotifier(private val context: Context) : BrowserAlerts {
    override fun newBrowser(event: NewBrowser) {
        // The label lookup may need the network, so never do it on the server's request thread.
        Thread {
            val label = event.keyHash?.let { labelFor(it) }
            post(event, label)
        }.start()
    }

    private fun labelFor(keyHash: String): String? {
        fun find() = PairingHub.browsers.firstOrNull { it.keyHash == keyHash }?.label?.takeIf { it.isNotBlank() }
        find()?.let { return it }
        // A browser paired a moment ago may not be in the list yet.
        return try {
            PairingHub.refresh(context)
            find()
        } catch (_: Exception) {
            null
        }
    }

    private fun post(event: NewBrowser, label: String?) {
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(event.time))
        val who = label ?: "A browser"
        val id = (event.time and 0x3fffffff).toInt()
        val builder = NotificationCompat.Builder(context, Notifications.CHANNEL_BROWSER)
            .setSmallIcon(R.drawable.ic_stat_gallery)
            .setContentTitle("New browser connected")
            .setContentText("$who at $time. Not you? Unpair it.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (event.keyHash != null) {
            builder.addAction(0, "Unpair", action(id, BrowserAlertReceiver.ACTION_UNPAIR, event.keyHash))
        }
        builder.addAction(0, "It was me", action(id, BrowserAlertReceiver.ACTION_OK, event.keyHash))
        try {
            context.getSystemService(NotificationManager::class.java).notify(Notifications.ID_BROWSER + id, builder.build())
        } catch (_: SecurityException) {
            // Notification permission denied: nothing more we can do.
        }
    }

    private fun action(notificationId: Int, name: String, keyHash: String?): PendingIntent {
        val intent = Intent(context, BrowserAlertReceiver::class.java)
            .setAction(name)
            .putExtra(BrowserAlertReceiver.EXTRA_ID, Notifications.ID_BROWSER + notificationId)
        if (keyHash != null) intent.putExtra(BrowserAlertReceiver.EXTRA_HASH, keyHash)
        val request = (notificationId * 2 + if (name == BrowserAlertReceiver.ACTION_UNPAIR) 1 else 0)
        return PendingIntent.getBroadcast(context, request, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

/** The Unpair and "It was me" buttons. Unpair uses the same path as the Pair screen. */
class BrowserAlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val nid = intent.getIntExtra(EXTRA_ID, -1)
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nid >= 0) nm.cancel(nid)
        if (intent.action != ACTION_UNPAIR) return
        val hash = intent.getStringExtra(EXTRA_HASH) ?: return
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                PairingHub.unpair(app, hash)
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_UNPAIR = "com.example.gallery.action.UNPAIR_BROWSER"
        const val ACTION_OK = "com.example.gallery.action.BROWSER_OK"
        const val EXTRA_ID = "notification_id"
        const val EXTRA_HASH = "key_hash"
    }
}
