package com.example.gallery.server

import java.security.SecureRandom

/** Told when a locked browser asks to be unlocked. The phone turns this into a notification and a biometric prompt. */
fun interface UnlockPrompter {
    fun unlockRequested(requestId: String)
}

enum class UnlockStatus(val key: String) {
    PENDING("pending"),
    APPROVED("approved"),
    DENIED("denied"),
    EXPIRED("expired"),
}

/**
 * Per-browser idle lock, enforced by the server (not only by the page).
 *
 * Each browser has its own session id (carried inside the session cookie, see GalleryServer). A session locks when
 * its page reports idle, or when [timeoutMs] passes without the page reporting activity. While locked, the server
 * refuses everything except the unlock-request endpoints. A locked browser asks to be unlocked; only the phone can
 * [approve] that request (after its own fingerprint / face / screen-lock prompt), and an approval unlocks only the
 * session that asked. Requests expire after [requestTtlMs]. No android.* here: the phone side is [UnlockPrompter].
 *
 * A request that arrives with no session, or one this server never issued, gets a brand-new session that starts
 * LOCKED, so clearing the cookie does not escape the lock. The link and pairing key mint unlocked sessions; they are
 * credentials in their own right (see docs/HANDOFF.md).
 */
class IdleLock(
    private val now: () -> Long = System::currentTimeMillis,
    private val enabled: () -> Boolean = { true },
    private val timeoutMs: () -> Long = { DEFAULT_TIMEOUT_MS },
    private val prompter: UnlockPrompter = UnlockPrompter { },
    private val newId: () -> String = { randomId() },
    private val requestTtlMs: Long = DEFAULT_REQUEST_TTL_MS,
    private val retryCooldownMs: Long = DEFAULT_RETRY_COOLDOWN_MS,
) {
    /** The session behind a request. [created] is true when the server just made it (the cookie must be set). */
    class Access(val sid: String, val locked: Boolean, val created: Boolean)

    class UnlockOutcome(val requestId: String?, val error: String?)

    private class Session(var lastActivity: Long, var locked: Boolean, val created: Long) {
        var lastRequestAt = 0L
        var pendingId: String? = null
    }

    private class Request(val id: String, val sid: String, val createdAt: Long) {
        var status = UnlockStatus.PENDING
    }

    private val sessions = LinkedHashMap<String, Session>()
    private val requests = HashMap<String, Request>()
    private var wasEnabled = true

    @Synchronized
    fun isEnabled(): Boolean {
        syncEnabled()
        return wasEnabled
    }

    fun timeoutMs(): Long = timeoutMs.invoke()

    /** A new unlocked session, or the caller's own when it is already known (a re-visit of the link keeps its state). */
    @Synchronized
    fun open(existing: String?): Access {
        if (existing != null && sessions.containsKey(existing)) return Access(existing, locked = evaluate(existing), created = false)
        val id = mint(locked = false)
        return Access(id, locked = false, created = true)
    }

    /** Looks up (and, when overdue, locks) the session for a request. Unknown or missing ids get a locked session. */
    @Synchronized
    fun resolve(sid: String?): Access {
        syncEnabled()
        if (sid != null && sessions.containsKey(sid)) return Access(sid, locked = evaluate(sid), created = false)
        val id = mint(locked = true)
        return Access(id, locked = true, created = true)
    }

    @Synchronized
    fun isLocked(sid: String): Boolean = sessions.containsKey(sid) && evaluate(sid)

    /** The page saw the user do something. Ignored while locked: only an approval unlocks. */
    @Synchronized
    fun activity(sid: String) {
        val s = sessions[sid] ?: return
        if (!evaluate(sid)) s.lastActivity = now()
    }

    /** The page's own timer ran out: lock now. */
    @Synchronized
    fun idle(sid: String) {
        sessions[sid]?.locked = true
    }

    /** A locked browser asks the phone to unlock it. One pending request per session; a quick retry is refused. */
    @Synchronized
    fun requestUnlock(sid: String): UnlockOutcome {
        val s = sessions[sid] ?: return UnlockOutcome(null, "unknown_session")
        if (!evaluate(sid)) return UnlockOutcome(null, "not_locked")
        expireOld()
        s.pendingId?.let { id ->
            if (requests[id]?.status == UnlockStatus.PENDING) return UnlockOutcome(id, null)
        }
        if (s.lastRequestAt != 0L && now() - s.lastRequestAt < retryCooldownMs) return UnlockOutcome(null, "too_soon")
        val req = Request(newId(), sid, now())
        requests[req.id] = req
        s.pendingId = req.id
        s.lastRequestAt = now()
        prompter.unlockRequested(req.id)
        return UnlockOutcome(req.id, null)
    }

    /** Status of a request, only for the session that made it. Null for anything else. */
    @Synchronized
    fun status(sid: String, requestId: String): UnlockStatus? {
        expireOld()
        val r = requests[requestId] ?: return null
        return if (r.sid == sid) r.status else null
    }

    @Synchronized
    fun isPending(requestId: String): Boolean {
        expireOld()
        return requests[requestId]?.status == UnlockStatus.PENDING
    }

    /** Phone side, after the user passed the phone's own lock. Unlocks exactly the session that asked. */
    @Synchronized
    fun approve(requestId: String): Boolean {
        expireOld()
        val r = requests[requestId] ?: return false
        if (r.status != UnlockStatus.PENDING) return false
        r.status = UnlockStatus.APPROVED
        sessions[r.sid]?.let {
            it.locked = false
            it.lastActivity = now()
            it.pendingId = null
        }
        return true
    }

    /** Phone side: failed or cancelled. The browser stays locked. */
    @Synchronized
    fun deny(requestId: String): Boolean {
        val r = requests[requestId] ?: return false
        if (r.status != UnlockStatus.PENDING) return false
        r.status = UnlockStatus.DENIED
        sessions[r.sid]?.pendingId = null
        return true
    }

    // ------------------------------------------------------------ internals

    private fun evaluate(sid: String): Boolean {
        val s = sessions[sid] ?: return true
        if (!s.locked && now() - s.lastActivity >= timeoutMs()) s.locked = true
        return s.locked
    }

    /** Switching the feature off and on again must not lock every browser at once: restart their clocks. */
    private fun syncEnabled() {
        val on = enabled()
        if (on && !wasEnabled) sessions.values.forEach { it.lastActivity = now() }
        wasEnabled = on
    }

    private fun expireOld() {
        val t = now()
        val it = requests.values.iterator()
        while (it.hasNext()) {
            val r = it.next()
            if (r.status == UnlockStatus.PENDING && t - r.createdAt >= requestTtlMs) {
                r.status = UnlockStatus.EXPIRED
                sessions[r.sid]?.pendingId = null
            }
            if (t - r.createdAt >= requestTtlMs * 5) it.remove()
        }
    }

    private fun mint(locked: Boolean): String {
        pruneSessions()
        val id = newId()
        sessions[id] = Session(lastActivity = now(), locked = locked, created = now())
        return id
    }

    private fun pruneSessions() {
        if (sessions.size < MAX_SESSIONS) return
        val oldest = sessions.entries.minByOrNull { it.value.lastActivity }?.key ?: return
        sessions.remove(oldest)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5 * 60_000L
        const val DEFAULT_REQUEST_TTL_MS = 2 * 60_000L
        const val DEFAULT_RETRY_COOLDOWN_MS = 2_000L
        private const val MAX_SESSIONS = 500
        private val rng = SecureRandom()

        fun randomId(): String {
            val b = ByteArray(16)
            rng.nextBytes(b)
            return b.joinToString("") { "%02x".format(it) }
        }

        /** Session ids are 32 hex characters; anything that is not a plain token in a cookie is ignored. */
        fun looksLikeId(s: String): Boolean = s.length in 1..64 && s.all { it.isLetterOrDigit() || it == '-' || it == '_' }
    }
}
