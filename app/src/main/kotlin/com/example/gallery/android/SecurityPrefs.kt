package com.example.gallery.android

import android.content.Context
import com.example.gallery.server.Feature
import com.example.gallery.server.FeatureFlags

/** Per-feature switches. Photos, status and the idle browser lock are on by default; everything sensitive is opt-in. */
class FeaturePrefs(context: Context) : FeatureFlags {
    private val prefs = context.applicationContext.getSharedPreferences("features", Context.MODE_PRIVATE)

    override fun isEnabled(feature: Feature): Boolean =
        feature == Feature.BACKUP || // automatic: it has no switch, it simply runs once it has a script to talk to
            prefs.getBoolean(feature.key, feature == Feature.PHOTOS || feature == Feature.STATUS || feature == Feature.IDLE_LOCK)

    fun set(feature: Feature, enabled: Boolean) {
        prefs.edit().putBoolean(feature.key, enabled).apply()
    }
}

/** Whether the app's own screens are hidden from screenshots, screen recording and the recent-apps preview. On by default. */
class CapturePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("capture", Context.MODE_PRIVATE)

    var blocked: Boolean
        get() = prefs.getBoolean("blocked", true)
        set(value) {
            prefs.edit().putBoolean("blocked", value).apply()
        }
}

/** How long a browser session may sit idle before Auto-disconnect ends it (only used while that switch is on). */
class IdlePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("idle", Context.MODE_PRIVATE)

    var minutes: Int
        get() = prefs.getInt("minutes", DEFAULT_MINUTES).takeIf { it in CHOICES } ?: DEFAULT_MINUTES
        set(value) {
            prefs.edit().putInt("minutes", value).apply()
        }

    companion object {
        const val DEFAULT_MINUTES = 30
        val CHOICES = listOf(5, 15, 30, 60)
    }
}

/** How long a browser may sit idle before it locks. 5 minutes unless changed in Features. */
class IdleLockPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("idlelock", Context.MODE_PRIVATE)

    var minutes: Int
        get() = prefs.getInt("minutes", 5).takeIf { it in CHOICES } ?: 5
        set(value) {
            prefs.edit().putInt("minutes", if (value in CHOICES) value else 5).apply()
        }

    companion object {
        val CHOICES = listOf(1, 5, 15, 30)
    }
}
