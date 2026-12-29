package com.example.gallery.android

import android.content.ClipData
import android.content.ClipboardManager
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.Settings
import com.example.gallery.server.ClipboardEntry
import com.example.gallery.server.ClipboardProvider
import com.example.gallery.server.DeviceStatus
import com.example.gallery.server.FindProvider
import com.example.gallery.server.IfaceAddress
import com.example.gallery.server.StatusProvider
import com.example.gallery.server.TetherAddress
import com.example.gallery.server.WallpaperProvider
import java.io.ByteArrayOutputStream
import java.net.NetworkInterface

/** Friendly device name: the user's own "device name" setting, else the model. */
fun deviceName(context: Context): String =
    Settings.Global.getString(context.contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL

class DeviceStatusProvider(
    private val context: Context,
    private val startedAt: Long = SystemClock.elapsedRealtime(),
) : StatusProvider {
    override fun status(): DeviceStatus {
        val bm = context.getSystemService(BatteryManager::class.java)
        val stat = StatFs(Environment.getDataDirectory().path)
        return DeviceStatus(
            name = deviceName(context),
            model = Build.MODEL,
            androidVersion = Build.VERSION.RELEASE,
            batteryPercent = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            charging = bm.isCharging,
            storageFreeBytes = stat.availableBytes,
            storageTotalBytes = stat.totalBytes,
            connection = connection(),
            uptimeSeconds = (SystemClock.elapsedRealtime() - startedAt) / 1000,
        )
    }

    /** Only a coarse kind of link, never an SSID, address or carrier. */
    private fun connection(): String = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val transports = cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
        when {
            transports.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } -> "wifi"
            transports.any { it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } -> "ethernet"
            hotspotUp() -> "hotspot"
            transports.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) } -> "mobile"
            else -> "none"
        }
    } catch (_: Throwable) {
        ""
    }

    private fun hotspotUp(): Boolean = try {
        val all = NetworkInterface.getNetworkInterfaces().toList().flatMap { ni ->
            ni.inetAddresses.toList().map { IfaceAddress(ni.name, ni.isUp, ni.isLoopback, it) }
        }
        TetherAddress.pick(all) != null
    } catch (_: Throwable) {
        false
    }
}

/**
 * The wallpaper as a small JPEG. Reading a custom wallpaper needs storage access on most versions (the app already
 * holds all-files access where the user granted it); every failure answers null so the page shows a gradient.
 */
class WallpaperProviderImpl(private val context: Context) : WallpaperProvider {
    private val lock = Any()
    private var cached: ByteArray? = null
    private var cachedAt = 0L
    private var cachedEdge = 0

    override fun jpeg(maxEdge: Int): ByteArray? {
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            if (cachedEdge == maxEdge && now - cachedAt < CACHE_MS) return cached
            val fresh = try { render(maxEdge) } catch (_: Throwable) { null }
            cached = fresh
            cachedAt = now
            cachedEdge = maxEdge
            return fresh
        }
    }

    private fun render(maxEdge: Int): ByteArray? {
        val wm = WallpaperManager.getInstance(context) ?: return null
        val drawable = try { wm.drawable } catch (_: Throwable) { null }
            ?: try { wm.peekDrawable() } catch (_: Throwable) { null }
            ?: return null
        val w = drawable.intrinsicWidth
        val h = drawable.intrinsicHeight
        if (w <= 0 || h <= 0) return null
        val scale = minOf(1f, maxEdge.toFloat() / maxOf(w, h))
        val bw = maxOf(1, (w * scale).toInt())
        val bh = maxOf(1, (h * scale).toInt())
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        try {
            drawable.setBounds(0, 0, bw, bh)
            drawable.draw(Canvas(bmp))
            val out = ByteArrayOutputStream()
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)) return null
            return out.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    private companion object {
        const val CACHE_MS = 30_000L
    }
}

/** Text shared from the phone to the computer arrives here (via the Share sheet). */
object ClipboardHub {
    @Volatile var latest: ClipboardEntry? = null
        private set

    fun push(text: String) {
        latest = ClipboardEntry(text.take(100_000), System.currentTimeMillis())
    }
}

class ClipboardHubProvider(context: Context) : ClipboardProvider {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    override fun latest(): ClipboardEntry? = ClipboardHub.latest

    override fun setPhoneClipboard(text: String): Boolean {
        main.post {
            val cm = app.getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("From computer", text))
        }
        return true
    }
}

/** Rings the phone at full alarm volume so it can be found; stops on request or after a minute. */
class RingProvider(context: Context) : FindProvider {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var previousVolume = -1
    private val autoStop = Runnable { stop() }

    @Synchronized
    override fun ring(): Boolean {
        if (player != null) return true
        return try {
            val audio = app.getSystemService(AudioManager::class.java)
            previousVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            try {
                audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            } catch (_: SecurityException) {
                // Do Not Disturb policy can block volume changes; ring at the current volume instead.
            }
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            mp.setDataSource(app, uri)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            player = mp
            main.postDelayed(autoStop, AUTO_STOP_MS)
            true
        } catch (_: Exception) {
            player?.release()
            player = null
            false
        }
    }

    @Synchronized
    override fun stop() {
        main.removeCallbacks(autoStop)
        player?.let {
            try { it.stop() } catch (_: IllegalStateException) {}
            it.release()
        }
        player = null
        if (previousVolume >= 0) {
            try {
                app.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, previousVolume, 0)
            } catch (_: SecurityException) {}
            previousVolume = -1
        }
    }

    @Synchronized
    override fun isRinging(): Boolean = player != null

    private companion object {
        const val AUTO_STOP_MS = 60_000L
    }
}
