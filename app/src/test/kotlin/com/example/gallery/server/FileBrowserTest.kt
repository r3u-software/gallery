package com.example.gallery.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeNoException
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

class FileBrowserTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var fb: FileBrowser

    @Before
    fun setUp() {
        root = tmp.newFolder("sdcard")
        File(root, "Download").mkdirs()
        File(root, "Download/a.txt").writeText("alpha")
        File(root, "Download/b.txt").writeText("bravo")
        File(root, "DCIM/Camera").mkdirs()
        File(root, "DCIM/Camera/p.jpg").writeBytes(ByteArray(10) { it.toByte() })
        File(root, "Android/data/com.secret.app").mkdirs()
        File(root, "Android/data/com.secret.app/private.db").writeText("secret")
        File(root, "Android/obb/com.game").mkdirs()
        File(root, "Android/media/com.media").mkdirs()
        fb = FileBrowser(root, { true }, { 1_000L })
    }

    private fun assertKind(kind: BrowseError, block: () -> Unit) {
        try {
            block()
            fail("expected $kind")
        } catch (e: BrowseException) {
            assertEquals(e.message, kind, e.kind)
        }
    }

    private fun names(path: String) = fb.list(path).entries.map { it.name }

    private fun bytes(s: String) = ByteArrayInputStream(s.toByteArray())

    // ------------------------------------------------------------ listing

    @Test
    fun `listing puts folders first and sorts names without regard to case`() {
        File(root, "zeta.txt").writeText("z")
        File(root, "Alpha.txt").writeText("a")
        val l = fb.list("")
        assertEquals("", l.path)
        assertEquals(listOf("Android", "DCIM", "Download", "Alpha.txt", "zeta.txt"), l.entries.map { it.name })
        assertTrue(l.entries.first().dir)
        val a = fb.list("Download").entries.first { it.name == "a.txt" }
        assertEquals(5L, a.size)
        assertEquals("text/plain", a.mime)
        assertFalse(a.dir)
    }

    @Test
    fun `android data and obb are not listed and cannot be opened`() {
        assertEquals(listOf("media"), names("Android"))
        for (p in listOf("Android/data", "Android/obb", "android/DATA", "Android/data/com.secret.app", "Android/Obb/com.game")) {
            assertKind(BrowseError.FORBIDDEN) { fb.list(p) }
        }
        assertKind(BrowseError.FORBIDDEN) { fb.open("Android/data/com.secret.app/private.db") }
        assertKind(BrowseError.FORBIDDEN) { fb.mkdir("Android", "data") }
        assertKind(BrowseError.FORBIDDEN) { fb.rename("Android/media", "obb") }
        assertKind(BrowseError.FORBIDDEN) { fb.move(listOf("Download/a.txt"), "Android/data") }
        assertKind(BrowseError.FORBIDDEN) { fb.save("Android/data/com.secret.app", "x.txt", bytes("x")) }
        assertKind(BrowseError.FORBIDDEN) { fb.delete(listOf("Android/data/com.secret.app")) }
        assertTrue(File(root, "Android/data/com.secret.app/private.db").exists())
    }

    @Test
    fun `missing folders and files are 404, and a file is not a folder`() {
        assertKind(BrowseError.NOT_FOUND) { fb.list("Nope") }
        assertKind(BrowseError.BAD_REQUEST) { fb.list("Download/a.txt") }
        assertKind(BrowseError.NOT_FOUND) { fb.info("Download/zzz.txt") }
        assertKind(BrowseError.BAD_REQUEST) { fb.info("Download") }
    }

    // ------------------------------------------------------------ path safety

    @Test
    fun `traversal and malformed paths are rejected before touching the disk`() {
        val bad = listOf(
            "..", "../", "Download/..", "Download/../..", "../sdcard", "a/../../b", ".", "./Download", "Download/.",
            "/", "/etc", "/etc/passwd", "/sdcard", "Download//a.txt", "Download\\a.txt", "..\\..", "Download/a\u0000.txt",
            "Download/a\n.txt", "C:\\Windows", "a".repeat(5000),
        )
        for (p in bad) {
            assertKind(BrowseError.BAD_REQUEST) { fb.list(p) }
            assertKind(BrowseError.BAD_REQUEST) { fb.open(p) }
            assertKind(BrowseError.BAD_REQUEST) { fb.delete(listOf(p)) }
        }
        assertKind(BrowseError.BAD_REQUEST) { fb.move(listOf("Download/a.txt"), "..") }
        assertKind(BrowseError.BAD_REQUEST) { fb.move(listOf("../x"), "Download") }
        assertKind(BrowseError.BAD_REQUEST) { fb.mkdir("..", "x") }
        assertKind(BrowseError.BAD_REQUEST) { fb.save("..", "x.txt", bytes("x")) }
    }

    @Test
    fun `names may not carry separators or control characters`() {
        for (n in listOf("", "  ", ".", "..", "a/b", "a\\b", "a\u0000b", "a\tb", "x".repeat(201), "é".repeat(150))) {
            assertKind(BrowseError.BAD_REQUEST) { fb.mkdir("", n) }
            assertKind(BrowseError.BAD_REQUEST) { fb.rename("Download/a.txt", n) }
        }
        assertEquals("ok name", fb.checkName("  ok name  "))
    }

    @Test
    fun `a symlink that points outside the storage cannot be followed`() {
        val outside = tmp.newFolder("outside")
        File(outside, "stolen.txt").writeText("not yours")
        try {
            Files.createSymbolicLink(File(root, "escape").toPath(), outside.toPath())
        } catch (e: Exception) {
            assumeNoException("symbolic links are not available here", e)
        }
        assertKind(BrowseError.FORBIDDEN) { fb.list("escape") }
        assertKind(BrowseError.FORBIDDEN) { fb.open("escape/stolen.txt") }
        assertKind(BrowseError.FORBIDDEN) { fb.info("escape/stolen.txt") }
        assertKind(BrowseError.FORBIDDEN) { fb.delete(listOf("escape/stolen.txt")) }
        assertKind(BrowseError.FORBIDDEN) { fb.save("escape", "x.txt", bytes("x")) }
        assertKind(BrowseError.FORBIDDEN) { fb.move(listOf("Download/a.txt"), "escape") }
        assertFalse("the escaping link is not even listed", names("").contains("escape"))
        assertTrue(File(outside, "stolen.txt").exists())
        assertFalse(File(outside, "x.txt").exists())
    }

    @Test
    fun `a symlink to a forbidden folder inside the storage is refused too`() {
        try {
            Files.createSymbolicLink(File(root, "shortcut").toPath(), File(root, "Android/data").toPath())
        } catch (e: Exception) {
            assumeNoException("symbolic links are not available here", e)
        }
        assertKind(BrowseError.FORBIDDEN) { fb.list("shortcut") }
        assertKind(BrowseError.FORBIDDEN) { fb.open("shortcut/com.secret.app/private.db") }
        assertFalse(names("").contains("shortcut"))
    }

    @Test
    fun `the root itself cannot be renamed moved or deleted`() {
        assertKind(BrowseError.FORBIDDEN) { fb.delete(listOf("")) }
        assertKind(BrowseError.FORBIDDEN) { fb.rename("", "x") }
        assertKind(BrowseError.FORBIDDEN) { fb.move(listOf(""), "Download") }
        assertTrue(root.exists())
    }

    // ------------------------------------------------------------ mkdir, rename

    @Test
    fun `mkdir creates a folder and never reuses a name`() {
        assertEquals("Download/New", fb.mkdir("Download", "New"))
        assertTrue(File(root, "Download/New").isDirectory)
        assertKind(BrowseError.CONFLICT) { fb.mkdir("Download", "New") }
        assertKind(BrowseError.CONFLICT) { fb.mkdir("Download", "a.txt") }
        assertKind(BrowseError.NOT_FOUND) { fb.mkdir("Missing", "x") }
        assertKind(BrowseError.BAD_REQUEST) { fb.mkdir("Download/a.txt", "x") }
    }

    @Test
    fun `rename refuses to replace and allows a change of letter case`() {
        assertEquals("Download/c.txt", fb.rename("Download/a.txt", "c.txt"))
        assertEquals("alpha", File(root, "Download/c.txt").readText())
        assertKind(BrowseError.CONFLICT) { fb.rename("Download/c.txt", "b.txt") }
        assertEquals("bravo", File(root, "Download/b.txt").readText())
        assertKind(BrowseError.NOT_FOUND) { fb.rename("Download/gone.txt", "x") }
        assertEquals("Download/b.txt", fb.rename("Download/b.txt", "b.txt"))
        assertEquals("Download/B2.txt", fb.rename("Download/b.txt", " B2.txt "))
    }

    @Test
    fun `the trash folder name cannot be created or used as a rename target`() {
        assertKind(BrowseError.FORBIDDEN) { fb.mkdir("", FileBrowser.TRASH_NAME) }
        assertKind(BrowseError.FORBIDDEN) { fb.mkdir("", FileBrowser.TRASH_NAME.lowercase()) }
        assertKind(BrowseError.FORBIDDEN) { fb.rename("Download", FileBrowser.TRASH_NAME) }
        assertKind(BrowseError.FORBIDDEN) { fb.list(FileBrowser.TRASH_NAME) }
    }

    @Test
    fun `unicode and emoji names work everywhere`() {
        assumeTrue("needs a UTF-8 file system", System.getProperty("sun.jnu.encoding").orEmpty().contains("UTF", ignoreCase = true))
        val folder = fb.mkdir("Download", "Fête été 日本語")
        assertEquals("Download/Fête été 日本語", folder)
        val saved = fb.save(folder, "Ünï cødé 🎉.txt", bytes("hi"))
        assertEquals("Ünï cødé 🎉.txt", saved.name)
        assertEquals(listOf("Ünï cødé 🎉.txt"), names(folder))
        assertEquals("Download/Fête été 日本語/Привет.txt", fb.rename(saved.path, "Привет.txt"))
        assertEquals("hi", fb.open("Download/Fête été 日本語/Привет.txt").use { String(it.readBytes()) })
    }

    // ------------------------------------------------------------ move

    @Test
    fun `move puts items in the folder and refuses any clash before moving anything`() {
        fb.mkdir("", "Box")
        assertEquals(listOf("Box/a.txt", "Box/b.txt"), fb.move(listOf("Download/a.txt", "Download/b.txt"), "Box"))
        assertTrue(File(root, "Box/a.txt").exists())
        assertFalse(File(root, "Download/a.txt").exists())

        File(root, "Download/a.txt").writeText("new a")
        File(root, "Download/c.txt").writeText("c")
        assertKind(BrowseError.CONFLICT) { fb.move(listOf("Download/c.txt", "Download/a.txt"), "Box") }
        assertTrue("nothing moved after a clash", File(root, "Download/c.txt").exists())
        assertEquals("alpha", File(root, "Box/a.txt").readText())
    }

    @Test
    fun `a folder cannot be moved into itself or into its own child`() {
        fb.mkdir("Download", "Sub")
        assertKind(BrowseError.BAD_REQUEST) { fb.move(listOf("Download"), "Download") }
        assertKind(BrowseError.BAD_REQUEST) { fb.move(listOf("Download"), "Download/Sub") }
        assertTrue(File(root, "Download/Sub").isDirectory)
        assertKind(BrowseError.BAD_REQUEST) { fb.move(listOf("Download/a.txt"), "Download/b.txt") }
        assertKind(BrowseError.NOT_FOUND) { fb.move(listOf("Download/a.txt"), "Nowhere") }
    }

    // ------------------------------------------------------------ trash

    @Test
    fun `delete moves to the hidden trash and records where it came from`() {
        assertEquals(1, fb.delete(listOf("Download/a.txt")))
        assertFalse(File(root, "Download/a.txt").exists())
        assertFalse("trash folder is hidden from the tree", names("").contains(FileBrowser.TRASH_NAME))
        assertTrue(File(root, FileBrowser.TRASH_NAME).isDirectory)
        assertTrue("keeps trashed photos out of the gallery", File(root, "${FileBrowser.TRASH_NAME}/.nomedia").exists())
        val t = fb.listTrash()
        assertEquals(1, t.size)
        assertEquals("a.txt", t[0].name)
        assertEquals("Download", t[0].from)
        assertEquals(1_000L, t[0].deleted)
        assertEquals(5L, t[0].size)
        assertFalse(t[0].dir)
    }

    @Test
    fun `selecting a folder and something inside it deletes the folder once`() {
        assertEquals(1, fb.delete(listOf("Download/a.txt", "Download", "Download/b.txt")))
        assertEquals(1, fb.listTrash().size)
        assertTrue(fb.listTrash()[0].dir)
        assertFalse(File(root, "Download").exists())
    }

    @Test
    fun `delete validates everything before moving anything`() {
        assertKind(BrowseError.NOT_FOUND) { fb.delete(listOf("Download/a.txt", "Download/missing.txt")) }
        assertTrue(File(root, "Download/a.txt").exists())
        assertEquals(0, fb.listTrash().size)
        assertKind(BrowseError.BAD_REQUEST) { fb.delete(emptyList()) }
    }

    @Test
    fun `restore puts the item back and never overwrites`() {
        fb.delete(listOf("Download/a.txt"))
        File(root, "Download/a.txt").writeText("someone made a new a")
        val id = fb.listTrash().single().id
        assertEquals(listOf("Download/a (1).txt"), fb.restore(listOf(id)))
        assertEquals("alpha", File(root, "Download/a (1).txt").readText())
        assertEquals("someone made a new a", File(root, "Download/a.txt").readText())
        assertEquals(0, fb.listTrash().size)
        assertKind(BrowseError.NOT_FOUND) { fb.restore(listOf(id)) }
    }

    @Test
    fun `restore recreates a folder that was deleted too`() {
        fb.delete(listOf("DCIM/Camera/p.jpg"))
        fb.delete(listOf("DCIM"))
        val ids = fb.listTrash().sortedBy { it.name }.map { it.id }
        assertEquals(2, ids.size)
        val photo = fb.listTrash().first { it.name == "p.jpg" }
        assertEquals(listOf("DCIM/Camera/p.jpg"), fb.restore(listOf(photo.id)))
        assertTrue(File(root, "DCIM/Camera/p.jpg").exists())
    }

    @Test
    fun `purge deletes trash items for good and only trash items`() {
        fb.delete(listOf("Download"))
        val t = fb.listTrash().single()
        assertEquals(1, fb.purge(listOf(t.id)))
        assertEquals(0, fb.listTrash().size)
        assertFalse(File(root, "${FileBrowser.TRASH_NAME}/${t.id}").exists())
        assertKind(BrowseError.NOT_FOUND) { fb.purge(listOf(t.id)) }
        // Real paths are not trash ids, whatever they look like.
        for (bad in listOf("../DCIM", "DCIM", "..", "Download/a.txt", "", "ABCDEF12", "a".repeat(41))) {
            assertKind(BrowseError.BAD_REQUEST) { fb.purge(listOf(bad)) }
            assertKind(BrowseError.BAD_REQUEST) { fb.restore(listOf(bad)) }
        }
        assertTrue(File(root, "DCIM/Camera/p.jpg").exists())
    }

    @Test
    fun `the trash folder is only reachable through the trash operations`() {
        fb.delete(listOf("Download/a.txt"))
        val id = fb.listTrash().single().id
        val inside = "${FileBrowser.TRASH_NAME}/$id/payload"
        assertKind(BrowseError.FORBIDDEN) { fb.open(inside) }
        assertKind(BrowseError.FORBIDDEN) { fb.list("${FileBrowser.TRASH_NAME}/$id") }
        assertKind(BrowseError.FORBIDDEN) { fb.delete(listOf(inside)) }
        assertKind(BrowseError.FORBIDDEN) { fb.rename(inside, "x") }
        assertKind(BrowseError.FORBIDDEN) { fb.move(listOf(inside), "Download") }
        assertKind(BrowseError.FORBIDDEN) { fb.move(listOf("Download/b.txt"), FileBrowser.TRASH_NAME) }
        assertKind(BrowseError.FORBIDDEN) { fb.save(FileBrowser.TRASH_NAME, "x.txt", bytes("x")) }
        assertKind(BrowseError.FORBIDDEN) { fb.delete(listOf(FileBrowser.TRASH_NAME)) }
    }

    // ------------------------------------------------------------ files

    @Test
    fun `save keeps existing files and adds a number instead`() {
        val first = fb.save("Download", "report.pdf", bytes("one"))
        assertEquals("Download/report.pdf", first.path)
        assertEquals(3L, first.size)
        val second = fb.save("Download", "report.pdf", bytes("two!"))
        assertEquals("report (1).pdf", second.name)
        assertEquals("report (2).pdf", fb.save("Download", "report.pdf", bytes("3")).name)
        assertEquals("one", File(root, "Download/report.pdf").readText())
        fb.save("Download", "noext", bytes("a"))
        assertEquals("noext (1)", fb.save("Download", "noext", bytes("b")).name)
        assertNotNull(fb.info("Download/report (1).pdf"))
    }

    @Test
    fun `save cleans hostile upload names`() {
        assertEquals("passwd", fb.save("Download", "../../etc/passwd", bytes("x")).name)
        assertEquals("evil.txt", fb.save("Download", "C:\\temp\\evil.txt", bytes("x")).name)
        assertEquals("file", fb.save("Download", "..", bytes("x")).name)
        assertFalse(File(root.parentFile, "etc").exists())
    }

    @Test
    fun `open can start in the middle of a file`() {
        assertEquals("pha", fb.open("Download/a.txt", 2).use { String(it.readBytes()) })
        assertEquals("alpha", fb.open("Download/a.txt").use { String(it.readBytes()) })
        val info = fb.info("DCIM/Camera/p.jpg")
        assertEquals("p.jpg", info.name)
        assertEquals(10L, info.size)
        assertEquals("image/jpeg", info.mime)
    }

    @Test
    fun `access can be switched off`() {
        assertFalse(FileBrowser(root, { false }).accessGranted())
        assertTrue(fb.accessGranted())
    }

    // ------------------------------------------------------------ json reader

    @Test
    fun `mini json reads objects and rejects everything else`() {
        val o = MiniJson.parseObject("""{"path":"a/b","paths":["x","y\"z","\u00e9"],"n":3,"ok":true,"none":null,"nest":{"k":[1,2]}}""")
        assertEquals("a/b", o["path"])
        assertEquals(listOf("x", "y\"z", "é"), o["paths"])
        assertEquals(true, o["ok"])
        assertEquals(3L, (o["n"] as Number).toLong())
        for (bad in listOf("", "[]", "\"x\"", "{", "{\"a\":}", "{\"a\":1,}", "{\"a\":1} x", "{a:1}", "{\"a\":\"\\x\"}", "{\"a\":\"line\nbreak\"}")) {
            try {
                MiniJson.parseObject(bad)
                fail("should reject: $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        val deep = "{\"a\":" + "[".repeat(40) + "]".repeat(40) + "}"
        try {
            MiniJson.parseObject(deep)
            fail("depth limit")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
