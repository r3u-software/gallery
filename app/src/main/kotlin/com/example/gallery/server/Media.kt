package com.example.gallery.server

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.InputStream
import java.util.Locale

/** The two lists of the Media app. [key] is the URL segment. */
enum class MediaKind(val key: String) {
    AUDIO("music"),
    VIDEO("videos"),
    ;

    companion object {
        fun fromKey(key: String): MediaKind? = values().firstOrNull { it.key == key }
    }
}

data class MediaItem(
    /** The id of the row in the phone's media database. Never a path. */
    val id: Long,
    val kind: MediaKind,
    /** File name with extension, e.g. `song.mp3`. Used to decide whether the file is playable. */
    val name: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val size: Long,
    /** What the phone says it is; checked against [MediaTypes] before it is sent. */
    val mime: String,
    val added: Long,
)

/** Where music and videos come from. Implemented on the phone over MediaStore; nothing is copied. */
interface MediaProvider {
    /** False until the user grants the audio or video permission on the phone. */
    fun hasAccess(kind: MediaKind): Boolean
    fun list(kind: MediaKind): List<MediaItem>
    fun find(kind: MediaKind, id: Long): MediaItem?
    fun length(kind: MediaKind, id: Long): Long?
    fun open(kind: MediaKind, id: Long, offset: Long): InputStream?
    fun thumbnail(id: Long): ByteArray?
}

/** What counts as music or a video, and what content type is sent for it. */
object MediaTypes {
    private val AUDIO = mapOf(
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "wav" to "audio/wav",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
    )
    private val VIDEO = mapOf(
        "mp4" to "video/mp4",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "3gp" to "video/3gpp",
    )

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun kindOf(name: String): MediaKind? {
        val e = extension(name)
        return when {
            AUDIO.containsKey(e) -> MediaKind.AUDIO
            VIDEO.containsKey(e) -> MediaKind.VIDEO
            else -> null
        }
    }

    /** Content type by extension: never what the file claims, so a stored page can't be served as a page. */
    fun mime(name: String): String? = extension(name).let { AUDIO[it] ?: VIDEO[it] }
}

/**
 * The `/api/media/...` routes. GalleryServer has already checked the cookie, client address, passcode and the
 * Media feature switch.
 *
 *   GET /api/media/status                    -> {"music":bool,"videos":bool}  (permissions on the phone)
 *   GET /api/media/music | /api/media/videos -> {"items":[...]}
 *   GET /api/media/{music|videos}/{id}/stream  the file, with Range support
 *   GET /api/media/videos/{id}/thumb           a JPEG still
 *
 * Ids are numbers from the phone's media database, so there is no path to escape from.
 */
class MediaApi(private val provider: MediaProvider) {
    fun handle(session: IHTTPSession, uri: String, method: Method): Response {
        if (method != Method.GET) return json(Status.METHOD_NOT_ALLOWED, "{\"error\":\"method_not_allowed\"}")
        if (uri == "/api/media/status") {
            return json(
                Status.OK,
                "{\"music\":${provider.hasAccess(MediaKind.AUDIO)},\"videos\":${provider.hasAccess(MediaKind.VIDEO)}}",
            )
        }
        val m = ROUTE.matchEntire(uri) ?: return notFound()
        val kind = MediaKind.fromKey(m.groupValues[1]) ?: return notFound()
        val idText = m.groupValues[2]
        if (idText.isEmpty()) return list(kind)
        val id = idText.toLongOrNull() ?: return notFound()
        if (!provider.hasAccess(kind)) return noPermission()
        val item = provider.find(kind, id) ?: return notFound()
        // Only real music or video files: an id that points at anything else is treated as missing.
        if (MediaTypes.kindOf(item.name) != kind) return notFound()
        return when (m.groupValues[3]) {
            "stream" -> stream(session, item)
            "thumb" -> if (kind == MediaKind.VIDEO) thumb(item) else notFound()
            else -> notFound()
        }
    }

    private fun list(kind: MediaKind): Response {
        if (!provider.hasAccess(kind)) return noPermission()
        val items = provider.list(kind).filter { MediaTypes.kindOf(it.name) == kind }
        val sb = StringBuilder(items.size * 160 + 32)
        sb.append("{\"items\":[")
        items.forEachIndexed { i, it ->
            if (i > 0) sb.append(',')
            sb.append("{\"id\":").append(it.id)
                .append(",\"name\":").append(Json.str(it.name))
                .append(",\"title\":").append(Json.str(it.title))
                .append(",\"artist\":").append(Json.str(it.artist))
                .append(",\"album\":").append(Json.str(it.album))
                .append(",\"durationMs\":").append(it.durationMs)
                .append(",\"size\":").append(it.size)
                .append(",\"added\":").append(it.added)
                .append('}')
        }
        sb.append("]}")
        return json(Status.OK, sb.toString())
    }

    private fun stream(session: IHTTPSession, item: MediaItem): Response {
        val total = provider.length(item.kind, item.id) ?: return notFound()
        val mime = MediaTypes.mime(item.name) ?: return notFound()
        val resp: Response = when (val range = RangeParser.parse(session.headers["range"], total)) {
            is RangeResult.Unsatisfiable ->
                NanoHTTPD.newFixedLengthResponse(Status.RANGE_NOT_SATISFIABLE, "text/plain", "").apply {
                    addHeader("Content-Range", "bytes */$total")
                }
            is RangeResult.Ok -> {
                val ins = provider.open(item.kind, item.id, range.start) ?: return notFound()
                NanoHTTPD.newFixedLengthResponse(Status.PARTIAL_CONTENT, mime, LimitedInputStream(ins, range.length), range.length)
                    .apply { addHeader("Content-Range", "bytes ${range.start}-${range.end}/$total") }
            }
            RangeResult.None -> {
                val ins = provider.open(item.kind, item.id, 0) ?: return notFound()
                NanoHTTPD.newFixedLengthResponse(Status.OK, mime, ins, total)
            }
        }
        resp.addHeader("Accept-Ranges", "bytes")
        hardened(resp)
        return resp
    }

    private fun thumb(item: MediaItem): Response {
        val bytes = provider.thumbnail(item.id) ?: return notFound()
        return NanoHTTPD.newFixedLengthResponse(Status.OK, "image/jpeg", bytes.inputStream(), bytes.size.toLong()).apply {
            addHeader("Cache-Control", "private, max-age=86400")
            addHeader("X-Content-Type-Options", "nosniff")
        }
    }

    private fun hardened(resp: Response) {
        resp.addHeader("Cache-Control", "private, no-store")
        resp.addHeader("X-Content-Type-Options", "nosniff")
        resp.addHeader("Content-Security-Policy", "sandbox; default-src 'none'")
    }

    private fun noPermission() = json(
        Status.FORBIDDEN,
        "{\"error\":\"no_permission\",\"message\":\"Allow music and video access for ATD Link on the phone (open the app, then Features).\"}",
    )

    private fun notFound() = json(Status.NOT_FOUND, "{\"error\":\"not_found\"}")

    private fun json(status: Response.IStatus, body: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", body).apply {
            addHeader("Cache-Control", "no-store")
        }

    private companion object {
        /** group 1 = list name, group 2 = id (empty for the list), group 3 = what to serve. */
        val ROUTE = Regex("^/api/media/(music|videos)(?:/(\\d{1,18})/(stream|thumb))?$")
    }
}
