package com.example.gallery.android

import android.os.Environment
import com.example.gallery.server.FileBrowser

/**
 * The phone's shared storage for the dashboard's file manager. Android only lets an app see all of it after
 * the user grants "All files access" (a special switch in Settings, not a normal permission prompt).
 */
object PhoneFiles {
    fun hasAccess(): Boolean = Environment.isExternalStorageManager()

    fun browser(): FileBrowser = FileBrowser(Environment.getExternalStorageDirectory(), { hasAccess() })
}
