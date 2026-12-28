package com.example.gallery.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import com.example.gallery.R
import com.example.gallery.server.MirrorInput
import com.example.gallery.ui.MainActivity

/**
 * Lets the computer tap, swipe and type on this phone. Android only allows the user to switch an accessibility
 * service on (Settings > Accessibility); the app cannot do it. The server only forwards input while the
 * "Computer control" switch is on and the screen mirror is running.
 */
class MirrorControlService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        MirrorControl.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        MirrorControl.detach(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        MirrorControl.detach(this)
        super.onDestroy()
    }
}

/** Bridge between the pure-Kotlin server and the running accessibility service. */
object MirrorControl : MirrorInput {
    private const val ID_CONTROL = 5
    private const val TAP_MS = 50L
    private const val LONG_PRESS_MS = 700L

    @Volatile private var service: MirrorControlService? = null
    @Volatile private var noticeShown = false
    private val main = Handler(Looper.getMainLooper())

    fun attach(s: MirrorControlService) {
        service = s
    }

    fun detach(s: MirrorControlService) {
        if (service === s) {
            cancelNotice(s)
            service = null
        }
    }

    /** Called when screen mirroring ends: control ends with it, and so does the notice. */
    fun onMirrorStopped() {
        service?.let { cancelNotice(it) }
    }

    override fun isConnected(): Boolean = service != null

    override fun tap(x: Float, y: Float): Boolean {
        val s = service ?: return false
        return gesture(s, point(s, x, y), TAP_MS)
    }

    override fun longPress(x: Float, y: Float): Boolean {
        val s = service ?: return false
        return gesture(s, point(s, x, y), LONG_PRESS_MS)
    }

    override fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val s = service ?: return false
        val a = pixels(s, x1, y1)
        val b = pixels(s, x2, y2)
        val path = Path().apply {
            moveTo(a.first, a.second)
            lineTo(b.first, b.second)
        }
        return gesture(s, path, durationMs)
    }

    override fun key(key: String): Boolean {
        val s = service ?: return false
        showNotice(s)
        return when (key) {
            "back" -> s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            "recents" -> s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "enter" -> focusedEditable(s)?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) ?: false
            "backspace" -> editText(s) { cur, start, end ->
                when {
                    start != end -> Pair(cur.substring(0, start) + cur.substring(end), start)
                    start == 0 -> Pair(cur, 0)
                    else -> {
                        val cut = if (start >= 2 && Character.isLowSurrogate(cur[start - 1]) && Character.isHighSurrogate(cur[start - 2])) 2 else 1
                        Pair(cur.substring(0, start - cut) + cur.substring(end), start - cut)
                    }
                }
            }
            else -> false
        }
    }

    /** Inserts at the cursor of the focused editable field. Password fields are never touched. */
    override fun text(text: String): Boolean {
        val s = service ?: return false
        showNotice(s)
        return editText(s) { cur, start, end ->
            Pair(cur.substring(0, start) + text + cur.substring(end), start + text.length)
        }
    }

    private fun focusedEditable(s: MirrorControlService): AccessibilityNodeInfo? {
        val node = s.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        return if (node.isEditable && !node.isPassword) node else null
    }

    private fun editText(s: MirrorControlService, change: (String, Int, Int) -> Pair<String, Int>): Boolean {
        val node = focusedEditable(s) ?: return false
        val cur = if (node.isShowingHintText) "" else node.text?.toString() ?: ""
        var start = node.textSelectionStart
        var end = node.textSelectionEnd
        if (start < 0 || end < 0 || start > cur.length || end > cur.length) {
            start = cur.length
            end = cur.length
        }
        if (start > end) {
            val t = start
            start = end
            end = t
        }
        val (next, caret) = change(cur, start, end)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val sel = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        return true
    }

    private fun pixels(s: MirrorControlService, fx: Float, fy: Float): Pair<Float, Float> {
        val m = s.resources.displayMetrics
        return Pair(fx.coerceIn(0f, 1f) * (m.widthPixels - 1), fy.coerceIn(0f, 1f) * (m.heightPixels - 1))
    }

    private fun point(s: MirrorControlService, fx: Float, fy: Float): Path {
        val p = pixels(s, fx, fy)
        return Path().apply { moveTo(p.first, p.second) }
    }

    /** Queues the gesture on the main thread; true means it was handed to Android, not that an app reacted. */
    private fun gesture(s: MirrorControlService, path: Path, durationMs: Long): Boolean {
        val g = try {
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
        } catch (_: IllegalArgumentException) {
            return false
        }
        showNotice(s)
        main.post { s.dispatchGesture(g, null, null) }
        return true
    }

    /** Persistent notice while the computer is controlling the phone. Removed when mirroring stops. */
    private fun showNotice(s: MirrorControlService) {
        if (noticeShown) return
        noticeShown = true
        Notifications.createChannels(s)
        val open = PendingIntent.getActivity(
            s, 0, Intent(s, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val note = NotificationCompat.Builder(s, Notifications.CHANNEL_SERVER)
            .setSmallIcon(R.drawable.ic_stat_gallery)
            .setContentTitle("Computer control is on")
            .setContentText("Your computer can tap and type on this phone. Stop screen mirror to end it.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
        s.getSystemService(NotificationManager::class.java).notify(ID_CONTROL, note)
    }

    private fun cancelNotice(s: MirrorControlService) {
        noticeShown = false
        s.getSystemService(NotificationManager::class.java).cancel(ID_CONTROL)
    }
}
