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
import androidx.core.content.IntentCompat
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

        val metrics = resources.displayMetrics
        val scale = minOf(1f, MAX_WIDTH / metrics.widthPixels.toFloat())
        val w = (metrics.widthPixels * scale).toInt() and 1.inv()
        val h = (metrics.heightPixels * scale).toInt() and 1.inv()
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        display = proj.createVirtualDisplay(
            "atd-mirror", w, h, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
        r.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - lastFrameAt < FRAME_GAP_MS) return@setOnImageAvailableListener
                lastFrameAt = now
                val plane = image.planes[0]
                val padded = plane.rowStride / plane.pixelStride
                val full = Bitmap.createBitmap(padded, h, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(plane.buffer)
                val shown = if (padded == w) full else Bitmap.createBitmap(full, 0, 0, w, h).also { full.recycle() }
                val out = ByteArrayOutputStream(64 * 1024)
                shown.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                shown.recycle()
                MirrorHub.publish(out.toByteArray())
            } finally {
                image.close()
            }
        }, handler)
        MirrorHub.start()
    }

    private fun stopCapture() {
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
        private const val MAX_WIDTH = 720f
        private const val FRAME_GAP_MS = 120L
        private const val JPEG_QUALITY = 60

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
