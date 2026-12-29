package com.example.gallery.server

/**
 * When the browser session last did anything. The session cookie is one shared token per server start,
 * so there is one clock for it. The clock is injectable so tests need no sleeping.
 */
class SessionActivity(private val now: () -> Long = System::currentTimeMillis) {
    @Volatile
    private var last: Long = now()

    fun touch() {
        last = now()
    }

    /** Milliseconds since the last [touch]. */
    fun idleFor(): Long = maxOf(0L, now() - last)

    companion object {
        const val DEFAULT_IDLE_MS = 30 * 60_000L
    }
}

/** A browser that just connected. [keyHash] is the paired browser's key hash, or null for a link/QR session. */
class NewBrowser(val keyHash: String?, val time: Long)

/** Implemented on the phone to tell the owner. Must return quickly (do slow work on another thread). */
fun interface BrowserAlerts {
    fun newBrowser(event: NewBrowser)
}

/** Remembers which browsers were already announced since the server started. */
class SeenBrowsers {
    private val seen = HashSet<String>()

    /** True the first time [id] is offered, false afterwards. */
    @Synchronized
    fun firstTime(id: String): Boolean = seen.add(id)
}
