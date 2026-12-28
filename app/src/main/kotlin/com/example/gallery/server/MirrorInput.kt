package com.example.gallery.server

/**
 * Taps, swipes, keys and typed text sent to the phone. Implemented on Android by an accessibility service.
 * Coordinates are fractions (0..1) of the mirrored picture; the phone maps them to screen pixels.
 */
interface MirrorInput {
    /** True while the accessibility service is running. */
    fun isConnected(): Boolean
    fun tap(x: Float, y: Float): Boolean
    fun longPress(x: Float, y: Float): Boolean
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean

    /** One of [MirrorInputApi.KEYS]. */
    fun key(key: String): Boolean

    /** Types into the focused editable field. False when nothing editable is focused. */
    fun text(text: String): Boolean
}

/** Answer for `POST /api/mirror/input`. */
class InputResult(val code: Int, val body: String)

/** Validation, size cap and rate limit for remote input. The feature switch and cookie are checked before this. */
class MirrorInputApi(
    private val now: () -> Long = System::currentTimeMillis,
    private val maxPerSecond: Int = 40,
) {
    private var windowStart = 0L
    private var count = 0

    @Synchronized
    private fun allow(): Boolean {
        val t = now()
        if (t - windowStart >= 1000) {
            windowStart = t
            count = 0
        }
        count++
        return count <= maxPerSecond
    }

    fun handle(raw: String?, rawLength: Int, active: Boolean, input: MirrorInput): InputResult {
        if (!active) return InputResult(409, "{\"error\":\"not_active\"}")
        if (!input.isConnected()) return InputResult(409, "{\"error\":\"service_not_connected\"}")
        if (rawLength > MAX_BODY) return InputResult(413, "{\"error\":\"too_large\"}")
        if (!allow()) return InputResult(429, "{\"error\":\"too_many_requests\"}")
        val bad = InputResult(400, "{\"error\":\"bad_input\"}")
        if (raw.isNullOrBlank()) return bad
        val ok = when (JsonFields.string(raw, "type")) {
            "tap" -> {
                val x = frac(raw, "x") ?: return bad
                val y = frac(raw, "y") ?: return bad
                input.tap(x, y)
            }
            "longpress" -> {
                val x = frac(raw, "x") ?: return bad
                val y = frac(raw, "y") ?: return bad
                input.longPress(x, y)
            }
            "swipe" -> {
                val x1 = frac(raw, "x1") ?: return bad
                val y1 = frac(raw, "y1") ?: return bad
                val x2 = frac(raw, "x2") ?: return bad
                val y2 = frac(raw, "y2") ?: return bad
                val ms = number(raw, "ms")?.toLong() ?: 300L
                if (ms < MIN_SWIPE_MS || ms > MAX_SWIPE_MS) return bad
                input.swipe(x1, y1, x2, y2, ms)
            }
            "key" -> {
                val k = JsonFields.string(raw, "key") ?: return bad
                if (k !in KEYS) return bad
                input.key(k)
            }
            "text" -> {
                val t = JsonFields.string(raw, "text") ?: return bad
                if (t.isEmpty() || t.length > MAX_TEXT) return bad
                input.text(t)
            }
            else -> return bad
        }
        return if (ok) InputResult(200, "{\"ok\":true}") else InputResult(422, "{\"error\":\"not_applied\"}")
    }

    private fun number(raw: String, name: String): Double? {
        val m = Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][-+]?\\d+)?)").find(raw) ?: return null
        val v = m.groupValues[1].toDoubleOrNull() ?: return null
        return if (v.isNaN() || v.isInfinite()) null else v
    }

    private fun frac(raw: String, name: String): Float? {
        val v = number(raw, name) ?: return null
        return if (v < 0.0 || v > 1.0) null else v.toFloat()
    }

    companion object {
        val KEYS = setOf("back", "home", "recents", "enter", "backspace")
        const val MAX_BODY = 4096
        const val MAX_TEXT = 500
        const val MIN_SWIPE_MS = 50L
        const val MAX_SWIPE_MS = 2000L
    }
}
