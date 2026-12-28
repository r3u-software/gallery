package com.example.gallery.android

import android.content.Context
import com.example.gallery.server.Feature
import com.example.gallery.server.FeatureFlags

/** Per-feature switches. Photos and status are on by default; everything sensitive is opt-in. */
class FeaturePrefs(context: Context) : FeatureFlags {
    private val prefs = context.applicationContext.getSharedPreferences("features", Context.MODE_PRIVATE)

    override fun isEnabled(feature: Feature): Boolean =
        feature == Feature.BACKUP || // automatic: it has no switch, it simply runs once it has a script to talk to
            prefs.getBoolean(feature.key, feature == Feature.PHOTOS || feature == Feature.STATUS)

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
