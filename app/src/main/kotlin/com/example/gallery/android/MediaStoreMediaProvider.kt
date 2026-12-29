package com.example.gallery.android

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import com.example.gallery.server.MediaItem
import com.example.gallery.server.MediaKind
import com.example.gallery.server.MediaProvider
import com.example.gallery.server.MediaTypes
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.InputStream

/** [MediaProvider] over MediaStore audio and video. Files are read in place and streamed; nothing is copied. */
class MediaStoreMediaProvider(context: Context) : MediaProvider {
    private val ctx = context.applicationContext
    private val resolver: ContentResolver = ctx.contentResolver

    private val thumbCache = object : LruCache<Long, ByteArray>(THUMB_CACHE_BYTES) {
        override fun sizeOf(key: Long, value: ByteArray): Int = value.size
    }

    private fun collection(kind: MediaKind): Uri = when (kind) {
        MediaKind.AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    }

    override fun hasAccess(kind: MediaKind): Boolean = when (kind) {
        MediaKind.AUDIO -> Permissions.audioAccess(ctx)
        MediaKind.VIDEO -> Permissions.videoAccess(ctx)
    }

    private val projection = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.TITLE,
        MediaStore.MediaColumns.DURATION,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.MIME_TYPE,
        MediaStore.MediaColumns.DATE_ADDED,
        MediaStore.MediaColumns.ARTIST,
        MediaStore.MediaColumns.ALBUM,
    )

    private fun query(kind: MediaKind, extraSelection: String?, args: Array<String>?, order: String?): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val base = if (kind == MediaKind.AUDIO) {
            "${MediaStore.Audio.Media.IS_RINGTONE}=0 AND ${MediaStore.Audio.Media.IS_NOTIFICATION}=0 AND ${MediaStore.Audio.Media.IS_ALARM}=0"
        } else null
        val selection = listOfNotNull(base, extraSelection).joinToString(" AND ").ifEmpty { null }
        try {
            resolver.query(collection(kind), projection, selection, args, order)?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iTitle = c.getColumnIndexOrThrow(MediaStore.MediaColumns.TITLE)
                val iDur = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iAdded = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val iArtist = c.getColumnIndexOrThrow(MediaStore.MediaColumns.ARTIST)
                val iAlbum = c.getColumnIndexOrThrow(MediaStore.MediaColumns.ALBUM)
                while (c.moveToNext()) {
                    val name = c.getString(iName) ?: continue
                    if (MediaTypes.kindOf(name) != kind) continue // only the file types the Media app plays
                    out.add(
                        MediaItem(
                            id = c.getLong(iId),
                            kind = kind,
                            name = name,
                            title = c.getString(iTitle)?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.'),
                            artist = known(c.getString(iArtist)),
                            album = known(c.getString(iAlbum)),
                            durationMs = c.getLong(iDur),
                            size = c.getLong(iSize),
                            mime = c.getString(iMime) ?: "",
                            added = c.getLong(iAdded) * 1000,
                        ),
                    )
                }
            }
        } catch (_: SecurityException) {
            // permission revoked while running: behave as an empty library
        }
        return out
    }

    /** MediaStore writes "<unknown>" for a missing artist or album. */
    private fun known(s: String?): String = if (s.isNullOrBlank() || s == "<unknown>") "" else s

    override fun list(kind: MediaKind): List<MediaItem> =
        query(kind, null, null, "${MediaStore.MediaColumns.TITLE} COLLATE NOCASE ASC".takeIf { kind == MediaKind.AUDIO }
            ?: "${MediaStore.MediaColumns.DATE_ADDED} DESC")

    override fun find(kind: MediaKind, id: Long): MediaItem? =
        query(kind, "${MediaStore.MediaColumns._ID}=?", arrayOf(id.toString()), null).firstOrNull()

    private fun uriOf(kind: MediaKind, id: Long): Uri = ContentUris.withAppendedId(collection(kind), id)

    override fun length(kind: MediaKind, id: Long): Long? = try {
        resolver.openFileDescriptor(uriOf(kind, id), "r")?.use { it.statSize }
    } catch (_: Exception) {
        null
    }

    override fun open(kind: MediaKind, id: Long, offset: Long): InputStream? = try {
        val pfd = resolver.openFileDescriptor(uriOf(kind, id), "r")
        if (pfd == null) null else {
            val fis = ParcelFileDescriptor.AutoCloseInputStream(pfd)
            if (offset > 0) fis.channel.position(offset)
            BufferedInputStream(fis as FileInputStream, 64 * 1024)
        }
    } catch (_: Exception) {
        null
    }

    override fun thumbnail(id: Long): ByteArray? {
        thumbCache.get(id)?.let { return it }
        val bitmap: Bitmap = try {
            resolver.loadThumbnail(uriOf(MediaKind.VIDEO, id), Size(THUMB_SIZE, THUMB_SIZE), null)
        } catch (_: Exception) {
            return null
        }
        val out = ByteArrayOutputStream(32 * 1024)
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
        bitmap.recycle()
        val bytes = out.toByteArray()
        thumbCache.put(id, bytes)
        return bytes
    }

    private companion object {
        const val THUMB_SIZE = 480
        const val THUMB_CACHE_BYTES = 16 * 1024 * 1024
    }
}
