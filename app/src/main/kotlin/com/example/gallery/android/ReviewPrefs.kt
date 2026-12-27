package com.example.gallery.android

import android.content.Context

/** Remembers which photos were kept in the swipe review, so the next review skips them. Stays on this phone. */
class ReviewPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("swipe_review", Context.MODE_PRIVATE)

    fun kept(): Set<Long> =
        prefs.getStringSet(KEY, emptySet())?.mapNotNull { it.toLongOrNull() }?.toHashSet() ?: hashSetOf()

    fun markKept(id: Long) {
        val next = HashSet(prefs.getStringSet(KEY, emptySet()) ?: emptySet())
        next.add(id.toString())
        prefs.edit().putStringSet(KEY, next).apply()
    }

    fun unmarkKept(id: Long) {
        val next = HashSet(prefs.getStringSet(KEY, emptySet()) ?: emptySet())
        if (next.remove(id.toString())) prefs.edit().putStringSet(KEY, next).apply()
    }

    private companion object {
        const val KEY = "kept_ids"
    }
}
