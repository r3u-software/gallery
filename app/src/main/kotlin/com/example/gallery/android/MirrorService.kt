package com.example.gallery.android

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import androidx.core.content.IntentCompat
import com.example.gallery.server.MirrorQuality
import java.io.ByteArrayOutputStream

/**
 * Captures the phone screen (after the user allowed it in Android's own screen-share dialog) and hands JPEG
 * pictures to [MirrorHub]. View only: nothing here can tap or type on the phone.
 */
class MirrorService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var lastFrameAt = 0L
    private var stopping = false
    @Volatile private var quality = MirrorQuality.DEFAULT
    private var curW = 0
    private var curH = 0
    private var displayListener: DisplayManager.DisplayListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        if (code == 0 || data == null) {
            stopMirror()
            return START_NOT_STICKY
        }
        Notifications.createChannels(this)
        val note = Notifications.server(this, "Sharing your screen with your computer")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Notifications.ID_MIRROR, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(Notifications.ID_MIRROR, note)
        }
        begin(code, data)
        return START_NOT_STICKY
    }

    private fun begin(code: Int, data: Intent) {
        stopping = false
        stopCapture()
        val t = HandlerThread("atd-mirror").also { it.start() }
        thread = t
        val handler = Handler(t.looper)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = try {
            mpm.getMediaProjection(code, data)
        } catch (_: SecurityException) {
            null
        }
        if (proj == null) {
            stopMirror()
            return
        }
        projection = proj
        // Android 14 requires a callback before the first virtual display; it also tells us when the user stops sharing.
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopMirror()
            }
        }, handler)

        val q = MirrorQuality.parse(getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_QUALITY, null)) ?: MirrorQuality.DEFAULT
        quality = q
        MirrorHub.restoreQuality(q)
        val (w, h, dpi) = captureSize(q)
        val r = newReader(w, h, handler)
        reader = r
        display = proj.createVirtualDisplay(
            "atd-mirror", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
        curW = w
        curH = h
        MirrorHub.onQualityChange = { level ->
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_QUALITY, level.key).apply()
            quality = level
            handler.post { reconfigure(handler) }
        }
        val dm = getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) reconfigure(handler)
            }
        }
        dm.registerDisplayListener(listener, handler)
        displayListener = listener
        MirrorHub.start()
    }

    /** Capture size for the phone's current orientation, scaled down to the preset's width cap (long edge = width in landscape). */
    private fun captureSize(q: MirrorQuality): Triple<Int, Int, Int> {
        val m = DisplayMetrics()
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        d.getRealMetrics(m)
        val scale = minOf(1f, q.maxWidth / minOf(m.widthPixels, m.heightPixels).toFloat())
        val w = maxOf(2, (m.widthPixels * scale).toInt() and 1.inv())
        val h = maxOf(2, (m.heightPixels * scale).toInt() and 1.inv())
        return Triple(w, h, m.densityDpi)
    }

    private fun newReader(w: Int, h: Int, handler: Handler): ImageReader {
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - lastFrameAt < quality.frameGapMs) return@setOnImageAvailableListener
                lastFrameAt = now
                val iw = image.width
                val ih = image.height
                val plane = image.planes[0]
                val padded = plane.rowStride / plane.pixelStride
                val full = Bitmap.createBitmap(padded, ih, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(plane.buffer)
                val shown = if (padded == iw) full else Bitmap.createBitmap(full, 0, 0, iw, ih).also { full.recycle() }
                val out = ByteArrayOutputStream(64 * 1024)
                shown.compress(Bitmap.CompressFormat.JPEG, quality.jpegQuality, out)
                shown.recycle()
                MirrorHub.publish(out.toByteArray())
            } finally {
                image.close()
            }
        }, handler)
        return r
    }

    /**
     * Applies a new preset or a rotation without a second createVirtualDisplay (Android 14 allows one per projection):
     * resize the existing display and point it at a fresh ImageReader surface.
     */
    private fun reconfigure(handler: Handler) {
        val d = display ?: return
        if (stopping) return
        val (w, h, dpi) = captureSize(quality)
        if (w == curW && h == curH) return // same size: JPEG quality and frame gap are read live
        try {
            val old = reader
            val r = newReader(w, h, handler)
            d.resize(w, h, dpi)
            d.surface = r.surface
            reader = r
            curW = w
            curH = h
            old?.setOnImageAvailableListener(null, null)
            old?.close()
        } catch (_: RuntimeException) {
            // The projection may be ending; onStop handles the cleanup.
        }
    }

    private fun stopCapture() {
        MirrorHub.onQualityChange = null
        displayListener?.let { getSystemService(DisplayManager::class.java).unregisterDisplayListener(it) }
        displayListener = null
        reader?.setOnImageAvailableListener(null, null)
        display?.release()
        display = null
        reader?.close()
        reader = null
        projection?.stop()
        projection = null
        thread?.quitSafely()
        thread = null
    }

    private fun stopMirror() {
        if (stopping) return
        stopping = true
        MirrorHub.stop()
        stopCapture()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        MirrorHub.stop()
        stopCapture()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val PREFS = "mirror"
        private const val KEY_QUALITY = "quality"

        fun start(context: Context, resultCode: Int, data: Intent) {
            context.startForegroundService(
                Intent(context, MirrorService::class.java).putExtra(EXTRA_CODE, resultCode).putExtra(EXTRA_DATA, data),
            )
        }

        /** stopService works from anywhere, including the background; the notification goes with the service. */
        fun stop(context: Context) {
            context.stopService(Intent(context, MirrorService::class.java))
        }
    }
}
