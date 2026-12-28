package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.util.zip.ZipInputStream

class BrowseApiTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var root: File
    private var srv: TestServer? = null
    private var access = true

    @Before
    fun setUp() {
        root = tmp.newFolder("sdcard")
        File(root, "Download").mkdirs()
        File(root, "Download/a.txt").writeText("0123456789")
        File(root, "Download/b.txt").writeText("second")
        File(root, "Android/data/com.secret").mkdirs()
        File(root, "Android/data/com.secret/x.db").writeText("secret")
    }

    @After
    fun tearDown() { srv?.stop() }

    private fun server(flags: FeatureFlags = FeatureFlags { true }, withBrowser: Boolean = true): TestServer {
        val browser = if (withBrowser) FileBrowser(root, { access }, { 5_000L }) else null
        return TestServer(services = Services(browse = browser, features = flags)).also { srv = it }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun list(s: TestServer, path: String) = s.get("/api/browse/list?path=${enc(path)}")

    private fun post(s: TestServer, action: String, body: String) = s.post("/api/browse/$action", body)

    // ------------------------------------------------------------ gates

    @Test
    fun `the browse switch is enforced on every route and is off for the session`() {
        val off = server(FeatureFlags { it != Feature.BROWSE })
        for (p in listOf("/api/browse/list?path=", "/api/browse/status", "/api/browse/trash", "/api/browse/download?path=Download%2Fa.txt")) {
            val r = off.get(p)
            assertEquals(p, 403, r.code)
            assertTrue(r.text, r.text.contains("feature_disabled"))
        }
        assertEquals(403, post(off, "mkdir", """{"path":"","name":"x"}""").code)
        assertEquals(403, post(off, "delete", """{"paths":["Download/a.txt"]}""").code)
        assertEquals(403, post(off, "upload", "").code)
        assertTrue(off.get("/api/session").text.contains("\"browse\":false"))
        assertTrue(File(root, "Download/a.txt").exists())
        assertFalse(File(root, "x").exists())
    }

    @Test
    fun `a request without the session cookie is refused`() {
        val s = server()
        assertEquals(401, s.get("/api/browse/list?path=", cookie = false).code)
        assertEquals(401, s.post("/api/browse/delete", """{"paths":["Download/a.txt"]}""", cookie = false).code)
        assertTrue(File(root, "Download/a.txt").exists())
    }

    @Test
    fun `without a provider the routes answer 404`() {
        assertEquals(404, server(withBrowser = false).get("/api/browse/list?path=").code)
    }

    @Test
    fun `without all files access every route answers 403 with a clear message`() {
        access = false
        val s = server()
        val status = s.get("/api/browse/status")
        assertEquals(200, status.code)
        assertTrue(status.text.contains("\"access\":false"))
        val r = list(s, "")
        assertEquals(403, r.code)
        assertTrue(r.text, r.text.contains("no_access"))
        assertTrue(r.text, r.text.contains("All files access"))
        assertEquals(403, post(s, "delete", """{"paths":["Download/a.txt"]}""").code)
        assertEquals(403, s.get("/api/browse/download?path=Download%2Fa.txt").code)
        assertTrue(File(root, "Download/a.txt").exists())
        access = true
        assertEquals(200, list(s, "").code)
        assertTrue(s.get("/api/browse/status").text.contains("\"access\":true"))
    }

    // ------------------------------------------------------------ list

    @Test
    fun `list returns folders first and hides the private folders`() {
        val s = server()
        val r = list(s, "")
        assertEquals(200, r.code)
        assertTrue(r.text, r.text.startsWith("{\"path\":\"\""))
        assertTrue(r.text, r.text.contains("\"name\":\"Download\",\"dir\":true"))
        val android = list(s, "Android")
        assertEquals(200, android.code)
        assertFalse(android.text, android.text.contains("\"data\""))
        val files = list(s, "Download")
        assertTrue(files.text, files.text.contains("\"name\":\"a.txt\",\"dir\":false,\"size\":10"))
        assertTrue(files.text, files.text.contains("\"mime\":\"text/plain\""))
    }

    @Test
    fun `list answers 400 for bad paths 403 for forbidden 404 for missing`() {
        val s = server()
        assertEquals(400, list(s, "..").code)
        assertEquals(400, list(s, "Download/../..").code)
        assertEquals(400, list(s, "/etc").code)
        assertEquals(400, list(s, "Download\\a.txt").code)
        assertEquals(400, s.get("/api/browse/list?path=a%00b").code)
        assertEquals(400, list(s, "Download/a.txt").code)
        assertEquals(403, list(s, "Android/data").code)
        assertEquals(403, list(s, "android/DATA/com.secret").code)
        assertEquals(403, list(s, FileBrowser.TRASH_NAME).code)
        assertEquals(404, list(s, "Nope").code)
        val e = list(s, "..")
        assertTrue(e.text, e.text.contains("\"error\":\"bad_request\""))
    }

    // ------------------------------------------------------------ changes

    @Test
    fun `mkdir and rename work and report conflicts`() {
        val s = server()
        val ok = post(s, "mkdir", """{"path":"Download","name":"Photos"}""")
        assertEquals(200, ok.code)
        assertTrue(ok.text, ok.text.contains("Download/Photos"))
        assertTrue(File(root, "Download/Photos").isDirectory)
        assertEquals(409, post(s, "mkdir", """{"path":"Download","name":"Photos"}""").code)
        assertEquals(200, post(s, "rename", """{"path":"Download/b.txt","name":"c.txt"}""").code)
        assertTrue(File(root, "Download/c.txt").exists())
        assertEquals(409, post(s, "rename", """{"path":"Download/c.txt","name":"a.txt"}""").code)
        assertEquals("0123456789", File(root, "Download/a.txt").readText())
        assertEquals(404, post(s, "rename", """{"path":"Download/gone.txt","name":"z"}""").code)
        assertEquals(403, post(s, "mkdir", """{"path":"Android","name":"data"}""").code)
    }

    @Test
    fun `bad request bodies are refused with 400 and nothing changes`() {
        val s = server()
        val bodies = listOf(
            "mkdir" to "",
            "mkdir" to "not json",
            "mkdir" to "[]",
            "mkdir" to """{"path":"Download"}""",
            "mkdir" to """{"path":5,"name":"x"}""",
            "mkdir" to """{"path":"Download","name":"a/b"}""",
            "mkdir" to """{"path":"Download","name":".."}""",
            "mkdir" to """{"path":"..","name":"x"}""",
            "rename" to """{"path":"Download/a.txt"}""",
            "rename" to """{"path":"Download/a.txt","name":"${"x".repeat(300)}"}""",
            "move" to """{"paths":"Download/a.txt","to":"Download"}""",
            "move" to """{"paths":[],"to":"Download"}""",
            "move" to """{"paths":[1],"to":"Download"}""",
            "move" to """{"paths":["Download/a.txt"]}""",
            "delete" to """{"paths":[]}""",
            "delete" to """{"paths":["../x"]}""",
            "delete" to """{"path":"Download/a.txt"}""",
            "restore" to """{"ids":["../x"]}""",
            "purge" to """{"ids":["Download"]}""",
            "purge" to """{"ids":[]}""",
        )
        for ((action, body) in bodies) {
            val r = post(s, action, body)
            assertEquals("$action $body", 400, r.code)
        }
        val big = """{"paths":[""" + (1..2000).joinToString(",") { "\"Download/f$it\"" } + "]}"
        assertEquals(400, post(s, "delete", big).code)
        assertEquals(listOf("a.txt", "b.txt"), File(root, "Download").list()!!.sorted())
    }

    @Test
    fun `only the documented methods are accepted`() {
        val s = server()
        assertEquals(405, s.get("/api/browse/mkdir").code)
        assertEquals(405, s.get("/api/browse/delete").code)
        assertEquals(405, s.post("/api/browse/list", """{"path":""}""").code)
        assertEquals(405, s.post("/api/browse/download", "{}").code)
        assertEquals(404, s.get("/api/browse/unknown").code)
        assertEquals(404, s.get("/api/browse").code)
    }

    @Test
    fun `move reports a clash as 409 and moves nothing`() {
        val s = server()
        post(s, "mkdir", """{"path":"","name":"Box"}""")
        File(root, "Box/b.txt").writeText("already here")
        val clash = post(s, "move", """{"paths":["Download/a.txt","Download/b.txt"],"to":"Box"}""")
        assertEquals(409, clash.code)
        assertTrue(File(root, "Download/a.txt").exists())
        val ok = post(s, "move", """{"paths":["Download/a.txt"],"to":"Box"}""")
        assertEquals(200, ok.code)
        assertTrue(ok.text, ok.text.contains("Box/a.txt"))
        assertEquals(400, post(s, "move", """{"paths":["Box"],"to":"Box"}""").code)
        assertEquals(403, post(s, "move", """{"paths":["Box/a.txt"],"to":"Android/data"}""").code)
    }

    @Test
    fun `delete goes to the trash and restore and purge work through the api`() {
        val s = server()
        val d = post(s, "delete", """{"paths":["Download/a.txt","Download/b.txt"]}""")
        assertEquals(200, d.code)
        assertTrue(d.text, d.text.contains("\"count\":2"))
        assertFalse(File(root, "Download/a.txt").exists())
        assertFalse(list(s, "").text.contains(FileBrowser.TRASH_NAME))

        val t = s.get("/api/browse/trash")
        assertEquals(200, t.code)
        assertTrue(t.text, t.text.contains("\"name\":\"a.txt\""))
        assertTrue(t.text, t.text.contains("\"from\":\"Download\""))
        assertTrue(t.text, t.text.contains("\"deleted\":5000"))
        val ids = Regex("\"id\":\"([0-9a-f]+)\"").findAll(t.text).map { it.groupValues[1] }.toList()
        assertEquals(2, ids.size)

        val back = post(s, "restore", """{"ids":["${ids[0]}"]}""")
        assertEquals(200, back.code)
        assertEquals(1, File(root, "Download").list()!!.size)

        assertEquals(404, post(s, "restore", """{"ids":["${ids[0]}"]}""").code)
        val gone = post(s, "purge", """{"ids":["${ids[1]}"]}""")
        assertEquals(200, gone.code)
        assertTrue(s.get("/api/browse/trash").text.contains("\"items\":[]"))
        // Real files can only be deleted for good by way of the trash.
        assertEquals(400, post(s, "purge", """{"ids":["Download"]}""").code)
        assertEquals(1, File(root, "Download").list()!!.size)
    }

    // ------------------------------------------------------------ download

    @Test
    fun `a single file downloads as an attachment with range support`() {
        val s = server()
        val full = s.get("/api/browse/download?path=${enc("Download/a.txt")}")
        assertEquals(200, full.code)
        assertEquals("0123456789", full.text)
        assertEquals("bytes", full.header("Accept-Ranges"))
        assertTrue(full.header("Content-Disposition")!!.startsWith("attachment;"))
        assertTrue(full.header("Content-Disposition")!!.contains("a.txt"))
        assertEquals("nosniff", full.header("X-Content-Type-Options"))
        assertTrue(full.header("Content-Security-Policy")!!.contains("sandbox"))

        val part = s.get("/api/browse/download?path=${enc("Download/a.txt")}", headers = mapOf("Range" to "bytes=2-4"))
        assertEquals(206, part.code)
        assertEquals("234", part.text)
        assertEquals("bytes 2-4/10", part.header("Content-Range"))
        assertEquals(416, s.get("/api/browse/download?path=${enc("Download/a.txt")}", headers = mapOf("Range" to "bytes=99-")).code)

        val inline = s.get("/api/browse/download?path=${enc("Download/a.txt")}&inline=1")
        assertEquals(200, inline.code)
        assertNull(inline.header("Content-Disposition"))
    }

    @Test
    fun `active content is served as plain text`() {
        File(root, "Download/page.html").writeText("<script>alert(1)</script>")
        val r = server().get("/api/browse/download?path=${enc("Download/page.html")}&inline=1")
        assertEquals(200, r.code)
        assertTrue(r.header("Content-Type")!!.startsWith("text/plain"))
    }

    @Test
    fun `several files download as one zip and folders are refused`() {
        val s = server()
        val r = s.get("/api/browse/download?path=${enc("Download/a.txt")}&path=${enc("Download/b.txt")}")
        assertEquals(200, r.code)
        assertEquals("application/zip", r.header("Content-Type"))
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(r.body)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                entries[e.name] = z.readBytes()
            }
        }
        assertEquals(listOf("a.txt", "b.txt"), entries.keys.toList())
        assertArrayEquals("second".toByteArray(), entries["b.txt"])
        assertEquals(400, s.get("/api/browse/download?path=Download").code)
        assertEquals(400, s.get("/api/browse/download").code)
    }

    @Test
    fun `downloads cannot reach private or outside files`() {
        val s = server()
        assertEquals(403, s.get("/api/browse/download?path=${enc("Android/data/com.secret/x.db")}").code)
        assertEquals(400, s.get("/api/browse/download?path=${enc("../outside.txt")}").code)
        assertEquals(400, s.get("/api/browse/download?path=${enc("/etc/passwd")}").code)
        assertEquals(404, s.get("/api/browse/download?path=${enc("Download/missing.txt")}").code)
    }

    // ------------------------------------------------------------ upload

    private fun multipart(filename: String, content: String, boundary: String = "XyZ123") =
        "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n$content\r\n--$boundary--\r\n"

    @Test
    fun `upload saves into the chosen folder and never overwrites`() {
        val s = server()
        val ct = "multipart/form-data; boundary=XyZ123"
        val r = s.post("/api/browse/upload?path=${enc("Download")}", multipart("hello.txt", "HELLO"), contentType = ct)
        assertEquals(r.text, 200, r.code)
        assertEquals("HELLO", File(root, "Download/hello.txt").readText())
        val again = s.post("/api/browse/upload?path=${enc("Download")}", multipart("hello.txt", "AGAIN"), contentType = ct)
        assertEquals(200, again.code)
        assertTrue(again.text, again.text.contains("hello (1).txt"))
        assertEquals("HELLO", File(root, "Download/hello.txt").readText())
        assertEquals("AGAIN", File(root, "Download/hello (1).txt").readText())
    }

    @Test
    fun `upload refuses forbidden and missing folders and hostile names`() {
        val s = server()
        val ct = "multipart/form-data; boundary=XyZ123"
        assertEquals(403, s.post("/api/browse/upload?path=${enc("Android/data/com.secret")}", multipart("x.txt", "x"), contentType = ct).code)
        assertEquals(400, s.post("/api/browse/upload?path=${enc("..")}", multipart("x.txt", "x"), contentType = ct).code)
        assertEquals(404, s.post("/api/browse/upload?path=${enc("Nope")}", multipart("x.txt", "x"), contentType = ct).code)
        val r = s.post("/api/browse/upload?path=", multipart("../../evil.txt", "x"), contentType = ct)
        assertEquals(200, r.code)
        assertTrue(File(root, "evil.txt").exists())
        assertFalse(File(root.parentFile, "evil.txt").exists())
        assertEquals(400, s.post("/api/browse/upload?path=Download", "", contentType = ct).code)
    }
}
