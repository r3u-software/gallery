package com.example.gallery.server

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.File

/**
 * The `/api/browse/...` routes of the phone file manager. GalleryServer has already checked the cookie, the
 * client address, the passcode and the Browse feature switch before it gets here.
 *
 * Reads are GET. Everything that changes something is POST with a small JSON body; bad input answers 400,
 * outside the storage or forbidden 403, missing 404, a name that is taken 409.
 */
class BrowseApi(private val browser: FileBrowser, private val zip: ZipStreamer) {

    fun handle(session: IHTTPSession, uri: String, method: Method, raw: String?, uploads: Map<String, String>): Response {
        return try {
            dispatch(session, uri, method, raw, uploads)
        } catch (e: BrowseException) {
            error(e)
        }
    }

    private fun dispatch(session: IHTTPSession, uri: String, method: Method, raw: String?, uploads: Map<String, String>): Response {
        val action = uri.removePrefix("/api/browse/")
        if (uri == "/api/browse/status") {
            if (method != Method.GET) return methodNotAllowed()
            return json(Status.OK, "{\"access\":${browser.accessGranted()}}")
        }
        if (!browser.accessGranted()) {
            return json(
                Status.FORBIDDEN,
                BrowseJson.error(
                    "no_access",
                    "Allow “All files access” for ATD Link in the phone's Android settings (open the app, then Features), then try again.",
                ),
            )
        }
        return when (action) {
            "list" -> get(method) { json(Status.OK, BrowseJson.listing(browser.list(param(session, "path")))) }
            "trash" -> get(method) { json(Status.OK, BrowseJson.trash(browser.listTrash())) }
            "download" -> get(method) { download(session) }
            "mkdir" -> post(method) {
                val b = body(raw)
                json(Status.OK, BrowseJson.paths(listOf(browser.mkdir(text(b, "path"), text(b, "name")))))
            }
            "rename" -> post(method) {
                val b = body(raw)
                json(Status.OK, BrowseJson.paths(listOf(browser.rename(text(b, "path"), text(b, "name")))))
            }
            "move" -> post(method) {
                val b = body(raw)
                json(Status.OK, BrowseJson.paths(browser.move(texts(b, "paths"), text(b, "to"))))
            }
            "delete" -> post(method) {
                val b = body(raw)
                json(Status.OK, "{\"ok\":true,\"count\":${browser.delete(texts(b, "paths"))}}")
            }
            "restore" -> post(method) {
                val b = body(raw)
                json(Status.OK, BrowseJson.paths(browser.restore(texts(b, "ids"))))
            }
            "purge" -> post(method) {
                val b = body(raw)
                json(Status.OK, "{\"ok\":true,\"count\":${browser.purge(texts(b, "ids"))}}")
            }
            "upload" -> post(method) { upload(session, uploads) }
            else -> json(Status.NOT_FOUND, BrowseJson.error("not_found", "Unknown request."))
        }
    }

    // ---------------------------------------------------------------- downloads

    /** One file (with Range support, so previews and big downloads work), or several files as a zip. */
    private fun download(session: IHTTPSession): Response {
        val paths = session.parameters["path"].orEmpty()
        if (paths.isEmpty()) fail(BrowseError.BAD_REQUEST, "Say which file to download.")
        if (paths.size > MAX_DOWNLOADS) fail(BrowseError.BAD_REQUEST, "Too many files at once.")
        val inline = session.parameters["inline"]?.firstOrNull() == "1"
        val infos = paths.map { it to browser.info(it) }

        if (infos.size == 1) {
            val (path, info) = infos[0]
            val range = RangeParser.parse(session.headers["range"], info.size)
            val resp: Response = when (range) {
                is RangeResult.Unsatisfiable ->
                    NanoHTTPD.newFixedLengthResponse(Status.RANGE_NOT_SATISFIABLE, "text/plain", "").apply {
                        addHeader("Content-Range", "bytes */${info.size}")
                    }
                is RangeResult.Ok ->
                    NanoHTTPD.newFixedLengthResponse(
                        Status.PARTIAL_CONTENT, info.mime, LimitedInputStream(browser.open(path, range.start), range.length), range.length,
                    ).apply { addHeader("Content-Range", "bytes ${range.start}-${range.end}/${info.size}") }
                RangeResult.None ->
                    NanoHTTPD.newFixedLengthResponse(Status.OK, info.mime, browser.open(path, 0), info.size)
            }
            resp.addHeader("Accept-Ranges", "bytes")
            if (!inline) resp.addHeader("Content-Disposition", GalleryServer.contentDisposition(info.name))
            hardenFileResponse(resp)
            return resp
        }

        val sources = infos.map { (path, info) -> ZipSource(info.name, info.modified) { browser.open(path, 0) } }
        return NanoHTTPD.newChunkedResponse(Status.OK, "application/zip", zip.stream(sources)).apply {
            addHeader("Content-Disposition", GalleryServer.contentDisposition("phone-files.zip"))
            hardenFileResponse(this)
        }
    }

    /** Files come from the whole phone: never let a browser run or sniff them as a page. */
    private fun hardenFileResponse(resp: Response) {
        resp.addHeader("Cache-Control", "private, no-store")
        resp.addHeader("X-Content-Type-Options", "nosniff")
        resp.addHeader("Content-Security-Policy", "sandbox; default-src 'none'")
    }

    // ---------------------------------------------------------------- upload

    private fun upload(session: IHTTPSession, uploads: Map<String, String>): Response {
        val dir = param(session, "path")
        val saved = ArrayList<SavedFile>()
        try {
            for ((field, tempPath) in uploads) {
                if (field == "postData") continue
                val original = session.parameters[field]?.firstOrNull() ?: continue
                File(tempPath).inputStream().use { saved.add(browser.save(dir, original, it)) }
            }
        } finally {
            for ((field, tempPath) in uploads) if (field != "postData") File(tempPath).delete()
        }
        if (saved.isEmpty()) fail(BrowseError.BAD_REQUEST, "No file was received.")
        return json(Status.OK, BrowseJson.saved(saved))
    }

    // ---------------------------------------------------------------- request helpers

    private inline fun get(method: Method, block: () -> Response): Response =
        if (method == Method.GET) block() else methodNotAllowed()

    private inline fun post(method: Method, block: () -> Response): Response =
        if (method == Method.POST) block() else methodNotAllowed()

    private fun fail(kind: BrowseError, message: String): Nothing = throw BrowseException(kind, message)

    private fun param(session: IHTTPSession, name: String): String = session.parameters[name]?.firstOrNull() ?: ""

    private fun body(raw: String?): Map<String, Any?> {
        if (raw.isNullOrBlank()) fail(BrowseError.BAD_REQUEST, "A JSON body is required.")
        if (raw.length > MAX_BODY) fail(BrowseError.BAD_REQUEST, "That request is too large.")
        return try {
            MiniJson.parseObject(raw)
        } catch (_: IllegalArgumentException) {
            fail(BrowseError.BAD_REQUEST, "That request is not valid JSON.")
        }
    }

    private fun text(b: Map<String, Any?>, key: String): String =
        b[key] as? String ?: fail(BrowseError.BAD_REQUEST, "“$key” is required.")

    private fun texts(b: Map<String, Any?>, key: String): List<String> {
        val list = b[key] as? List<*> ?: fail(BrowseError.BAD_REQUEST, "“$key” must be a list.")
        if (list.isEmpty() || list.size > FileBrowser.MAX_ITEMS) fail(BrowseError.BAD_REQUEST, "“$key” needs between 1 and ${FileBrowser.MAX_ITEMS} entries.")
        return list.map { it as? String ?: fail(BrowseError.BAD_REQUEST, "“$key” must only contain text.") }
    }

    // ---------------------------------------------------------------- responses

    private fun json(status: Response.IStatus, body: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", body).apply {
            addHeader("Cache-Control", "no-store")
        }

    private fun methodNotAllowed(): Response =
        json(Status.METHOD_NOT_ALLOWED, BrowseJson.error("method_not_allowed", "Method not allowed."))

    private fun error(e: BrowseException): Response {
        val (status, code) = when (e.kind) {
            BrowseError.BAD_REQUEST -> Status.BAD_REQUEST to "bad_request"
            BrowseError.FORBIDDEN -> Status.FORBIDDEN to "forbidden"
            BrowseError.NOT_FOUND -> Status.NOT_FOUND to "not_found"
            BrowseError.CONFLICT -> Status.CONFLICT to "conflict"
            BrowseError.FAILED -> Status.INTERNAL_ERROR to "failed"
        }
        return json(status, BrowseJson.error(code, e.message ?: code))
    }

    companion object {
        private const val MAX_BODY = 256 * 1024
        private const val MAX_DOWNLOADS = 200
    }
}
