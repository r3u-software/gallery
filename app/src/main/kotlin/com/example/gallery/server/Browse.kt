package com.example.gallery.server

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/** Why a browse operation was refused. The HTTP layer maps these to 400, 403, 404, 409 and 500. */
enum class BrowseError { BAD_REQUEST, FORBIDDEN, NOT_FOUND, CONFLICT, FAILED }

class BrowseException(val kind: BrowseError, message: String) : Exception(message)

data class BrowseEntry(val name: String, val dir: Boolean, val size: Long, val modified: Long, val mime: String)

data class BrowseListing(val path: String, val entries: List<BrowseEntry>, val truncated: Boolean)

data class BrowseFileInfo(val name: String, val size: Long, val modified: Long, val mime: String)

data class SavedFile(val path: String, val name: String, val size: Long)

data class TrashEntry(
    val id: String,
    val name: String,
    val dir: Boolean,
    val size: Long,
    /** When it was deleted, in milliseconds. */
    val deleted: Long,
    /** The folder it came from, relative to the storage root ("" for the root itself). */
    val from: String,
    val mime: String,
)

/**
 * The phone's shared storage as a folder tree, for the dashboard's file manager. Pure java.io / java.nio, so it
 * is unit-tested on the JVM; Android only supplies [root] and [hasAccess].
 *
 * Path safety is the point of this class. Every client path is relative to [root] and is cleaned first:
 * absolute paths, `..`, `.`, empty segments, NUL, control characters and backslashes are rejected. The result is
 * then resolved to its canonical form (which follows symlinks) and must still be inside [root]. `Android/data`,
 * `Android/obb` and the trash folder can never be reached through the normal operations.
 *
 * Nothing is ever overwritten silently: rename and move answer CONFLICT, uploads and restores pick "name (1)".
 * Delete only moves things into the trash folder; permanent deletion works on trash items only.
 */
class FileBrowser(
    private val root: File,
    private val hasAccess: () -> Boolean = { true },
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** False until the user grants Android's "All files access". */
    fun accessGranted(): Boolean = hasAccess()

    // ---------------------------------------------------------------- path safety

    private class Target(val segs: List<String>, val file: File) {
        val path: String get() = segs.joinToString("/")
    }

    private fun fail(kind: BrowseError, message: String): Nothing = throw BrowseException(kind, message)

    /** Splits a client path into clean segments. "" is the root. */
    private fun segments(raw: String): List<String> {
        if (raw.length > MAX_PATH) fail(BrowseError.BAD_REQUEST, "That path is too long.")
        if (raw.isEmpty()) return emptyList()
        if (raw.startsWith("/")) fail(BrowseError.BAD_REQUEST, "Paths must be relative to the phone's storage.")
        for (c in raw) {
            if (c == '\u0000' || c == '\\' || c.code < 32 || c.code == 127) {
                fail(BrowseError.BAD_REQUEST, "That path contains characters that are not allowed.")
            }
        }
        val trimmed = if (raw.endsWith("/")) raw.dropLast(1) else raw
        val segs = trimmed.split('/')
        for (s in segs) {
            if (s.isEmpty() || s == "." || s == "..") fail(BrowseError.BAD_REQUEST, "That path is not valid.")
            if (s.length > MAX_SEGMENT) fail(BrowseError.BAD_REQUEST, "A name in that path is too long.")
        }
        return segs
    }

    private fun checkAllowed(segs: List<String>) {
        if (segs.isEmpty()) return
        if (segs[0].equals(TRASH_NAME, ignoreCase = true)) {
            fail(BrowseError.FORBIDDEN, "That folder is managed by ATD Link. Use the Trash place instead.")
        }
        if (segs.size >= 2 && segs[0].equals("Android", ignoreCase = true) &&
            (segs[1].equals("data", ignoreCase = true) || segs[1].equals("obb", ignoreCase = true))
        ) {
            fail(BrowseError.FORBIDDEN, "Android keeps app data private, so it can't be opened from here.")
        }
    }

    private fun allowed(segs: List<String>): Boolean = try {
        checkAllowed(segs)
        true
    } catch (_: BrowseException) {
        false
    }

    private fun rootCanon(): File = try {
        root.canonicalFile
    } catch (_: IOException) {
        fail(BrowseError.FAILED, "The phone's storage is not available.")
    }

    private fun prefixOf(rc: File): String = if (rc.path.endsWith(File.separator)) rc.path else rc.path + File.separator

    private fun inside(canon: File, rc: File): Boolean = canon == rc || canon.path.startsWith(prefixOf(rc))

    private fun relSegs(canon: File, rc: File): List<String> =
        if (canon == rc) emptyList() else canon.path.substring(prefixOf(rc).length).split(File.separatorChar)

    private fun canonical(f: File): File = try {
        f.canonicalFile
    } catch (_: IOException) {
        fail(BrowseError.FAILED, "Couldn't read that location.")
    }

    /** Resolves a client path to a file inside the root (it does not have to exist). */
    private fun locate(path: String): Target {
        val segs = segments(path)
        checkAllowed(segs)
        val rc = rootCanon()
        val file = if (segs.isEmpty()) rc else File(rc, segs.joinToString(File.separator))
        val canon = canonical(file)
        if (!inside(canon, rc)) fail(BrowseError.FORBIDDEN, "That item is outside the phone's storage.")
        checkAllowed(relSegs(canon, rc))
        return Target(segs, file)
    }

    /** A child of an already located folder, for a name that was validated by [checkName]. */
    private fun child(dir: Target, name: String): Target {
        val segs = dir.segs + name
        checkAllowed(segs)
        val f = File(dir.file, name)
        val rc = rootCanon()
        val canon = canonical(f)
        if (!inside(canon, rc)) fail(BrowseError.FORBIDDEN, "That item is outside the phone's storage.")
        checkAllowed(relSegs(canon, rc))
        return Target(segs, f)
    }

    private fun exists(f: File): Boolean = Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun requireExists(t: Target) {
        if (!exists(t.file)) fail(BrowseError.NOT_FOUND, "That item no longer exists.")
    }

    private fun requireDir(t: Target) {
        requireExists(t)
        if (!t.file.isDirectory) fail(BrowseError.BAD_REQUEST, "That is not a folder.")
    }

    private fun requireNotRoot(t: Target) {
        if (t.segs.isEmpty()) fail(BrowseError.FORBIDDEN, "The phone's storage itself can't be changed.")
    }

    /** Validates a single file or folder name. Returns it trimmed. */
    fun checkName(raw: String): String {
        val n = raw.trim()
        if (n.isEmpty()) fail(BrowseError.BAD_REQUEST, "Type a name.")
        if (n == "." || n == "..") fail(BrowseError.BAD_REQUEST, "That name is not allowed.")
        for (c in n) {
            if (c == '/' || c == '\\' || c == '\u0000' || c.code < 32 || c.code == 127) {
                fail(BrowseError.BAD_REQUEST, "A name can't contain / \\ or control characters.")
            }
        }
        if (n.length > MAX_NAME || n.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) {
            fail(BrowseError.BAD_REQUEST, "That name is too long.")
        }
        return n
    }

    // ---------------------------------------------------------------- listing

    fun list(path: String): BrowseListing {
        val dir = locate(path)
        requireDir(dir)
        val rc = rootCanon()
        val kids = dir.file.listFiles() ?: fail(BrowseError.FORBIDDEN, "This folder can't be read.")
        val out = ArrayList<BrowseEntry>(minOf(kids.size, MAX_ENTRIES))
        for (f in kids) {
            val name = f.name
            if (!allowed(dir.segs + name)) continue
            val p = f.toPath()
            if (Files.isSymbolicLink(p)) {
                val canon = try { f.canonicalFile } catch (_: IOException) { continue }
                if (!inside(canon, rc) || !allowed(relSegs(canon, rc))) continue
            }
            val isDir = f.isDirectory
            out.add(BrowseEntry(name, isDir, if (isDir) 0L else f.length(), f.lastModified(), if (isDir) "" else BrowseMime.of(name)))
        }
        out.sortWith(compareBy<BrowseEntry>({ !it.dir }, { it.name.lowercase() }, { it.name }))
        val truncated = out.size > MAX_ENTRIES
        return BrowseListing(dir.path, if (truncated) out.subList(0, MAX_ENTRIES).toList() else out, truncated)
    }

    // ---------------------------------------------------------------- changes

    @Synchronized
    fun mkdir(parent: String, name: String): String {
        val dir = locate(parent)
        requireDir(dir)
        val n = checkName(name)
        val t = child(dir, n)
        try {
            Files.createDirectory(t.file.toPath())
        } catch (_: FileAlreadyExistsException) {
            fail(BrowseError.CONFLICT, "“$n” already exists here.")
        } catch (_: IOException) {
            fail(BrowseError.FAILED, "Couldn't create the folder.")
        }
        return t.path
    }

    @Synchronized
    fun rename(path: String, newName: String): String {
        val src = locate(path)
        requireNotRoot(src)
        requireExists(src)
        val n = checkName(newName)
        val parent = locate(src.segs.dropLast(1).joinToString("/"))
        val dst = child(parent, n)
        if (n == src.segs.last()) return src.path
        if (exists(dst.file)) {
            val sameFile = try { Files.isSameFile(src.file.toPath(), dst.file.toPath()) } catch (_: IOException) { false }
            if (!sameFile) fail(BrowseError.CONFLICT, "“$n” already exists here.")
        }
        moveOne(src.file, dst.file)
        return dst.path
    }

    @Synchronized
    fun move(paths: List<String>, to: String): List<String> {
        if (paths.isEmpty() || paths.size > MAX_ITEMS) fail(BrowseError.BAD_REQUEST, "Pick between 1 and $MAX_ITEMS items.")
        val dest = locate(to)
        requireDir(dest)
        val destCanon = canonical(dest.file)
        val sources = paths.map { locate(it) }.distinctBy { it.segs }
        val names = HashSet<String>()
        val plan = ArrayList<Pair<Target, Target>>()
        for (src in sources) {
            requireNotRoot(src)
            requireExists(src)
            val name = src.segs.last()
            if (src.file.isDirectory) {
                val srcCanon = canonical(src.file)
                if (destCanon == srcCanon || destCanon.path.startsWith(prefixOf(srcCanon))) {
                    fail(BrowseError.BAD_REQUEST, "A folder can't be moved into itself.")
                }
            }
            if (!names.add(name.lowercase())) fail(BrowseError.CONFLICT, "Two of the items are both called “$name”.")
            val dst = child(dest, name)
            if (exists(dst.file)) fail(BrowseError.CONFLICT, "“$name” already exists in that folder.")
            plan.add(src to dst)
        }
        val moved = ArrayList<String>()
        for ((src, dst) in plan) {
            moveOne(src.file, dst.file)
            moved.add(dst.path)
        }
        return moved
    }

    private fun moveOne(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath())
        } catch (_: FileAlreadyExistsException) {
            fail(BrowseError.CONFLICT, "“${to.name}” already exists.")
        } catch (_: IOException) {
            fail(BrowseError.FAILED, "Couldn't move “${from.name}”.")
        }
    }

    /**
     * Writes an uploaded file into [dirPath]. The name is cleaned, and if it is taken the file becomes
     * "name (1).ext" instead of replacing anything.
     */
    fun save(dirPath: String, rawName: String, input: InputStream): SavedFile {
        val dir = locate(dirPath)
        requireDir(dir)
        val base = checkName(GalleryServer.cleanFileName(rawName))
        var tries = 0
        while (true) {
            val name = uniqueIn(dir.file, base)
            val t = child(dir, name)
            try {
                val bytes = Files.copy(input, t.file.toPath())
                return SavedFile(t.path, name, bytes)
            } catch (_: FileAlreadyExistsException) {
                if (++tries > 20) fail(BrowseError.CONFLICT, "Couldn't find a free name for “$base”.")
            } catch (_: IOException) {
                try { Files.deleteIfExists(t.file.toPath()) } catch (_: IOException) { /* best effort */ }
                fail(BrowseError.FAILED, "Couldn't save “$base”.")
            }
        }
    }

    private fun uniqueIn(dir: File, name: String): String {
        if (!exists(File(dir, name))) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (n < 10_000) {
            val candidate = "$stem ($n)$ext"
            if (!exists(File(dir, candidate))) return candidate
            n++
        }
        fail(BrowseError.CONFLICT, "Couldn't find a free name for “$name”.")
    }

    // ---------------------------------------------------------------- reading files

    fun info(path: String): BrowseFileInfo {
        val t = locate(path)
        requireNotRoot(t)
        requireExists(t)
        if (!t.file.isFile) fail(BrowseError.BAD_REQUEST, "That is a folder, not a file.")
        val name = t.segs.last()
        return BrowseFileInfo(name, t.file.length(), t.file.lastModified(), BrowseMime.of(name))
    }

    /** Opens a file for reading, starting at [offset]. The caller closes the stream. */
    fun open(path: String, offset: Long = 0): InputStream {
        val t = locate(path)
        requireNotRoot(t)
        requireExists(t)
        if (!t.file.isFile) fail(BrowseError.BAD_REQUEST, "That is a folder, not a file.")
        try {
            val ins = FileInputStream(t.file)
            if (offset > 0) ins.channel.position(offset)
            return ins
        } catch (_: IOException) {
            fail(BrowseError.FAILED, "Couldn't open that file.")
        }
    }

    // ---------------------------------------------------------------- trash

    private fun trashDir(create: Boolean): File? {
        val rc = rootCanon()
        val dir = File(rc, TRASH_NAME)
        if (!exists(dir)) {
            if (!create) return null
            try {
                Files.createDirectory(dir.toPath())
                Files.createFile(File(dir, ".nomedia").toPath()) // keep trashed photos out of the gallery
            } catch (_: FileAlreadyExistsException) {
                // created by a parallel request
            } catch (_: IOException) {
                fail(BrowseError.FAILED, "Couldn't create the trash folder.")
            }
        }
        if (!dir.isDirectory || !inside(canonical(dir), rc)) fail(BrowseError.FORBIDDEN, "The trash folder is not usable.")
        return dir
    }

    /** Moves the items into the trash folder, remembering where they came from. Returns how many were moved. */
    @Synchronized
    fun delete(paths: List<String>): Int {
        if (paths.isEmpty() || paths.size > MAX_ITEMS) fail(BrowseError.BAD_REQUEST, "Pick between 1 and $MAX_ITEMS items.")
        val all = paths.map { locate(it) }.distinctBy { it.segs }
        for (t in all) {
            requireNotRoot(t)
            requireExists(t)
        }
        // An item inside another selected folder travels with that folder.
        val top = all.filter { t ->
            all.none { o -> o !== t && o.segs.size < t.segs.size && t.segs.subList(0, o.segs.size) == o.segs }
        }
        val trash = trashDir(create = true)!!
        var count = 0
        for (t in top) {
            val id = newId()
            val box = File(trash, id)
            val name = t.segs.last()
            val isDir = t.file.isDirectory
            val size = if (isDir) 0L else t.file.length()
            try {
                Files.createDirectory(box.toPath())
                val meta = "{\"name\":${Json.str(name)},\"from\":${Json.str(t.segs.dropLast(1).joinToString("/"))}," +
                    "\"deleted\":${now()},\"dir\":$isDir,\"size\":$size}"
                Files.write(File(box, META).toPath(), meta.toByteArray(Charsets.UTF_8))
                Files.move(t.file.toPath(), File(box, PAYLOAD).toPath())
                count++
            } catch (_: IOException) {
                deleteTree(box)
                fail(BrowseError.FAILED, "Couldn't move “$name” to the trash.")
            }
        }
        return count
    }

    fun listTrash(): List<TrashEntry> {
        val trash = trashDir(create = false) ?: return emptyList()
        val boxes = trash.listFiles() ?: return emptyList()
        val out = ArrayList<TrashEntry>()
        for (box in boxes) {
            if (!box.isDirectory || !ID_RE.matches(box.name)) continue
            val meta = readMeta(box)
            out.add(
                if (meta == null) {
                    TrashEntry(box.name, box.name, false, 0L, box.lastModified(), "", "application/octet-stream")
                } else {
                    TrashEntry(box.name, meta.name, meta.dir, meta.size, meta.deleted, meta.from, if (meta.dir) "" else BrowseMime.of(meta.name))
                },
            )
        }
        out.sortByDescending { it.deleted }
        return out
    }

    private class Meta(val name: String, val from: String, val deleted: Long, val dir: Boolean, val size: Long)

    private fun readMeta(box: File): Meta? = try {
        val obj = MiniJson.parseObject(String(Files.readAllBytes(File(box, META).toPath()), Charsets.UTF_8))
        val name = obj["name"] as? String
        if (name == null || name.isEmpty()) null
        else Meta(
            name = name,
            from = obj["from"] as? String ?: "",
            deleted = (obj["deleted"] as? Number)?.toLong() ?: 0L,
            dir = obj["dir"] as? Boolean ?: false,
            size = (obj["size"] as? Number)?.toLong() ?: 0L,
        )
    } catch (_: Exception) {
        null
    }

    private fun trashBox(id: String): File {
        if (!ID_RE.matches(id)) fail(BrowseError.BAD_REQUEST, "That trash item is not valid.")
        val trash = trashDir(create = false) ?: fail(BrowseError.NOT_FOUND, "The trash is empty.")
        val box = File(trash, id)
        if (!box.isDirectory) fail(BrowseError.NOT_FOUND, "That item is no longer in the trash.")
        return box
    }

    /** Puts trash items back where they were deleted from (the folder is recreated if needed). Returns the new paths. */
    @Synchronized
    fun restore(ids: List<String>): List<String> {
        if (ids.isEmpty() || ids.size > MAX_ITEMS) fail(BrowseError.BAD_REQUEST, "Pick between 1 and $MAX_ITEMS items.")
        val restored = ArrayList<String>()
        for (id in ids.distinct()) {
            val box = trashBox(id)
            val meta = readMeta(box) ?: fail(BrowseError.FAILED, "This trash item has lost its details and can only be deleted.")
            val payload = File(box, PAYLOAD)
            if (!exists(payload)) fail(BrowseError.NOT_FOUND, "That item is no longer in the trash.")
            val fromSegs = try { segments(meta.from) } catch (_: BrowseException) { emptyList() }
            val dir = ensureDirs(if (allowed(fromSegs)) fromSegs else emptyList())
            val name = uniqueIn(dir.file, checkName(meta.name))
            val dst = child(dir, name)
            try {
                Files.move(payload.toPath(), dst.file.toPath())
            } catch (_: IOException) {
                fail(BrowseError.FAILED, "Couldn't restore “${meta.name}”.")
            }
            deleteTree(box)
            restored.add(dst.path)
        }
        return restored
    }

    /** Deletes trash items for good. This is the only way anything is ever really deleted. Returns how many. */
    @Synchronized
    fun purge(ids: List<String>): Int {
        if (ids.isEmpty() || ids.size > MAX_ITEMS) fail(BrowseError.BAD_REQUEST, "Pick between 1 and $MAX_ITEMS items.")
        var count = 0
        for (id in ids.distinct()) {
            val box = trashBox(id)
            deleteTree(box)
            count++
        }
        return count
    }

    /** Creates the folders of [segs] one level at a time, checking each step stays inside the root. */
    private fun ensureDirs(segs: List<String>): Target {
        val rc = rootCanon()
        var cur = rc
        val acc = ArrayList<String>()
        for (s in segs) {
            acc.add(s)
            checkAllowed(acc)
            val next = File(cur, s)
            if (!exists(next)) {
                try {
                    Files.createDirectory(next.toPath())
                } catch (_: IOException) {
                    fail(BrowseError.FAILED, "Couldn't recreate the folder “$s”.")
                }
            } else if (!next.isDirectory) {
                fail(BrowseError.CONFLICT, "“$s” is a file, so the item can't be restored there.")
            }
            val canon = canonical(next)
            if (!inside(canon, rc)) fail(BrowseError.FORBIDDEN, "That item is outside the phone's storage.")
            checkAllowed(relSegs(canon, rc))
            cur = next
        }
        return Target(segs, cur)
    }

    /** Deletes a file or a whole tree without ever following symlinks out of it. */
    private fun deleteTree(f: File) {
        val start: Path = f.toPath()
        if (!Files.exists(start, LinkOption.NOFOLLOW_LINKS)) return
        try {
            Files.walkFileTree(
                start,
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        if (exc != null) throw exc
                        Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        } catch (_: IOException) {
            fail(BrowseError.FAILED, "Couldn't delete everything.")
        }
    }

    private fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(20)

    companion object {
        const val TRASH_NAME = ".ATD Link Trash"
        const val MAX_PATH = 4096
        const val MAX_SEGMENT = 255
        const val MAX_NAME = 200
        const val MAX_NAME_BYTES = 255
        const val MAX_ITEMS = 500
        const val MAX_ENTRIES = 5000
        private const val META = "meta.json"
        private const val PAYLOAD = "payload"
        private val ID_RE = Regex("[0-9a-f]{8,40}")
    }
}

/** Content types for the file manager. Anything that a browser could run is served as plain text. */
object BrowseMime {
    fun of(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "avif" -> "image/avif"
        "heic", "heif" -> "image/heic"
        "pdf" -> "application/pdf"
        "txt", "log", "md", "csv", "json", "xml", "html", "htm", "svg", "js", "css", "ini", "conf", "yml", "yaml", "kt", "java" -> "text/plain"
        "zip" -> "application/zip"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "3gp" -> "video/3gpp"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/aac"
        "ogg", "oga" -> "audio/ogg"
        "wav" -> "audio/wav"
        "opus" -> "audio/opus"
        "apk" -> "application/vnd.android.package-archive"
        "doc", "docx" -> "application/msword"
        else -> "application/octet-stream"
    }
}

/** A small strict JSON reader for request bodies: objects of strings, numbers, booleans, null and arrays. */
object MiniJson {
    private const val MAX_DEPTH = 6

    /** Parses [raw] as one JSON object. Throws [IllegalArgumentException] for anything else. */
    fun parseObject(raw: String): Map<String, Any?> {
        val p = Parser(raw)
        p.ws()
        require(p.startsObject()) { "not an object" }
        val v = p.obj(0)
        p.ws()
        require(p.atEnd()) { "trailing data" }
        return v
    }

    private class Parser(val s: String) {
        var i = 0

        fun atEnd() = i >= s.length

        fun startsObject() = i < s.length && s[i] == '{'

        fun ws() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(depth: Int): Any? {
            require(depth <= MAX_DEPTH) { "too deep" }
            require(i < s.length) { "unexpected end" }
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else throw IllegalArgumentException("unexpected character")
            }
        }

        private fun lit(word: String, v: Any?): Any? {
            require(s.startsWith(word, i)) { "bad literal" }
            i += word.length
            return v
        }

        private fun num(): Number {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i] in '0'..'9' || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            return s.substring(start, i).toDoubleOrNull() ?: throw IllegalArgumentException("bad number")
        }

        private fun str(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                require(i < s.length) { "unterminated string" }
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        require(i < s.length) { "bad escape" }
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            'r' -> sb.append('\r')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'u' -> {
                                require(i + 4 <= s.length) { "bad escape" }
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: throw IllegalArgumentException("bad escape")
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("bad escape")
                        }
                    }
                    c.code < 32 -> throw IllegalArgumentException("control character in string")
                    else -> sb.append(c)
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            ws()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                ws()
                out.add(value(depth + 1))
                ws()
                require(i < s.length) { "unterminated array" }
                val c = s[i++]
                if (c == ']') return out
                require(c == ',') { "expected comma" }
            }
        }

        fun obj(depth: Int): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                ws()
                require(i < s.length && s[i] == '"') { "expected key" }
                val k = str()
                ws()
                require(i < s.length && s[i] == ':') { "expected colon" }
                i++
                ws()
                out[k] = value(depth + 1)
                ws()
                require(i < s.length) { "unterminated object" }
                val c = s[i++]
                if (c == '}') return out
                require(c == ',') { "expected comma" }
            }
        }
    }
}

object BrowseJson {
    private fun entry(e: BrowseEntry): String =
        "{\"name\":${Json.str(e.name)},\"dir\":${e.dir},\"size\":${e.size},\"modified\":${e.modified},\"mime\":${Json.str(e.mime)}}"

    fun listing(l: BrowseListing): String =
        "{\"path\":${Json.str(l.path)},\"truncated\":${l.truncated},\"entries\":[" + l.entries.joinToString(",") { entry(it) } + "]}"

    fun trash(items: List<TrashEntry>): String =
        "{\"items\":[" + items.joinToString(",") {
            "{\"id\":${Json.str(it.id)},\"name\":${Json.str(it.name)},\"dir\":${it.dir},\"size\":${it.size}," +
                "\"deleted\":${it.deleted},\"from\":${Json.str(it.from)},\"mime\":${Json.str(it.mime)}}"
        } + "]}"

    fun paths(paths: List<String>): String = "{\"ok\":true,\"paths\":[" + paths.joinToString(",") { Json.str(it) } + "]}"

    fun saved(items: List<SavedFile>): String =
        "{\"ok\":true,\"items\":[" + items.joinToString(",") {
            "{\"path\":${Json.str(it.path)},\"name\":${Json.str(it.name)},\"size\":${it.size}}"
        } + "]}"

    fun error(code: String, message: String): String = "{\"error\":${Json.str(code)},\"message\":${Json.str(message)}}"
}
