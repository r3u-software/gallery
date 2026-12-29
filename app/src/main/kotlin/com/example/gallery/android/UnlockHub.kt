package com.example.gallery.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.gallery.server.Feature
import com.example.gallery.server.IdleLock
import com.example.gallery.server.UnlockPrompter

/**
 * Bridges the server's idle lock to the phone. When a locked browser asks to be unlocked this posts a
 * "Unlock request from your browser" notification and publishes [pending]; MainActivity answers by showing the same
 * fingerprint / face / screen-lock prompt the app uses for its own lock, and then calls [approve] or [deny].
 */
object UnlockHub : UnlockPrompter {
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null

    @Volatile
    var lock: IdleLock = IdleLock(enabled = { false })
        private set

    /** The unlock request waiting for the user's answer on this phone, or null. Read from Compose. */
    var pending: String? by mutableStateOf(null)
        private set

    /** One idle lock per server run. Sessions live in memory only, like the server's token. */
    fun init(ctx: Context): IdleLock {
        val appCtx = ctx.applicationContext
        app = appCtx
        val features = FeaturePrefs(appCtx)
        val prefs = IdleLockPrefs(appCtx)
        val fresh = IdleLock(
            enabled = { features.isEnabled(Feature.IDLE_LOCK) },
            timeoutMs = { prefs.minutes * 60_000L },
            prompter = this,
        )
        lock = fresh
        main.post { pending = null }
        return fresh
    }

    /** The pending request, if it is still waiting (not expired, not answered). */
    fun currentPending(): String? = pending?.takeIf { lock.isPending(it) }

    override fun unlockRequested(requestId: String) {
        main.post { pending = requestId }
        app?.let { Notifications.postUnlockRequest(it) }
    }

    fun approve(requestId: String) {
        lock.approve(requestId)
        finish(requestId)
    }

    fun deny(requestId: String) {
        lock.deny(requestId)
        finish(requestId)
    }

    private fun finish(requestId: String) {
        main.post { if (pending == requestId) pending = null }
        app?.let { Notifications.cancelUnlockRequest(it) }
    }
}
