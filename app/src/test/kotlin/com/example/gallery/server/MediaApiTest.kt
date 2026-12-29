package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class MediaApiTest {
    private class FakeMedia : MediaProvider {
        var audioAccess = true
        var videoAccess = true
        val data = ByteArray(1000) { (it % 251).toByte() }
        val items = listOf(
            item(1, MediaKind.AUDIO, "song.mp3"),
            item(2, MediaKind.AUDIO, "voice.FLAC"),
            item(3, MediaKind.AUDIO, "evil.html"), // wrong type, must never be served
            item(4, MediaKind.VIDEO, "clip.mp4"),
            item(5, MediaKind.VIDEO, "movie.mkv"),
            item(6, MediaKind.VIDEO, "page.html"),
        )

        override fun hasAccess(kind: MediaKind) = if (kind == MediaKind.AUDIO) audioAccess else videoAccess
        override fun list(kind: MediaKind) = items.filter { it.kind == kind }
        override fun find(kind: MediaKind, id: Long) = items.firstOrNull { it.kind == kind && it.id == id }
        override fun length(kind: MediaKind, id: Long): Long? = find(kind, id)?.let { data.size.toLong() }
        override fun open(kind: MediaKind, id: Long, offset: Long): InputStream? =
            find(kind, id)?.let { ByteArrayInputStream(data, offset.toInt(), data.size - offset.toInt()) }
        override fun thumbnail(id: Long): ByteArray? = if (id == 4L) byteArrayOf(1, 2, 3) else null

        private fun item(id: Long, kind: MediaKind, name: String) =
            MediaItem(id, kind, name, name.substringBeforeLast('.'), "Artist \"Q\"", "Album", 61_000, 1000, "text/html", 5)
    }

    private val media = FakeMedia()
    private var srv: TestServer? = null

    @After
    fun tearDown() { srv?.stop() }

    private fun server(flags: FeatureFlags = FeatureFlags { true }, withMedia: Boolean = true) =
        TestServer(services = Services(media = if (withMedia) media else null, features = flags)).also { srv = it }

    @Test
    fun `the media switch is enforced on every route`() {
        val s = server(FeatureFlags { it != Feature.MEDIA })
        for (p in listOf("/api/media/status", "/api/media/music", "/api/media/videos", "/api/media/music/1/stream", "/api/media/videos/4/thumb")) {
            val r = s.get(p)
            assertEquals(p, 403, r.code)
            assertTrue(r.text.contains("feature_disabled"))
        }
        assertTrue(s.get("/api/session").text.contains("\"media\":false"))
    }

    @Test
    fun `requests without the cookie are refused`() {
        val s = server()
        assertEquals(401, s.get("/api/media/music", cookie = false).code)
        assertEquals(401, s.get("/api/media/music/1/stream", cookie = false).code)
    }

    @Test
    fun `clients outside the private network are refused`() {
        srv = TestServer(allowed = { false }, services = Services(media = media))
        assertEquals(403, srv!!.get("/api/media/music").code)
    }

    @Test
    fun `without a provider the routes answer 404`() {
        assertEquals(404, server(withMedia = false).get("/api/media/music").code)
    }

    @Test
    fun `lists only playable files of the right kind with escaped text`() {
        val s = server()
        val music = s.get("/api/media/music").text
        assertTrue(music.contains("song.mp3"))
        assertTrue(music.contains("voice.FLAC"))
        assertFalse(music.contains("evil.html"))
        assertFalse(music.contains("clip.mp4"))
        assertTrue(music.contains("Artist \\\"Q\\\""))
        assertTrue(music.contains("\"durationMs\":61000"))
        val videos = s.get("/api/media/videos").text
        assertTrue(videos.contains("clip.mp4") && videos.contains("movie.mkv"))
        assertFalse(videos.contains("page.html"))
    }

    @Test
    fun `missing permission answers 403 no_permission and status reports it`() {
        media.audioAccess = false
        val s = server()
        assertEquals(403, s.get("/api/media/music").code)
        assertTrue(s.get("/api/media/music").text.contains("no_permission"))
        assertEquals(403, s.get("/api/media/music/1/stream").code)
        assertEquals(200, s.get("/api/media/videos").code)
        assertTrue(s.get("/api/media/status").text.contains("{\"music\":false,\"videos\":true}"))
    }

    @Test
    fun `streams the whole file with the type from the extension, not from the phone`() {
        val r = server().get("/api/media/music/1/stream")
        assertEquals(200, r.code)
        assertEquals("audio/mpeg", r.header("content-type"))
        assertEquals("bytes", r.header("accept-ranges"))
        assertEquals("nosniff", r.header("x-content-type-options"))
        assertArrayEquals(media.data, r.body)
    }

    @Test
    fun `supports byte ranges for seeking`() {
        val s = server()
        val r = s.get("/api/media/videos/4/stream", headers = mapOf("Range" to "bytes=100-199"))
        assertEquals(206, r.code)
        assertEquals("bytes 100-199/1000", r.header("content-range"))
        assertEquals("video/mp4", r.header("content-type"))
        assertArrayEquals(media.data.copyOfRange(100, 200), r.body)

        val open = s.get("/api/media/videos/4/stream", headers = mapOf("Range" to "bytes=990-"))
        assertEquals(206, open.code)
        assertArrayEquals(media.data.copyOfRange(990, 1000), open.body)

        val suffix = s.get("/api/media/videos/4/stream", headers = mapOf("Range" to "bytes=-10"))
        assertArrayEquals(media.data.copyOfRange(990, 1000), suffix.body)

        val bad = s.get("/api/media/videos/4/stream", headers = mapOf("Range" to "bytes=5000-"))
        assertEquals(416, bad.code)
        assertEquals("bytes */1000", bad.header("content-range"))
    }

    @Test
    fun `ids that are not playable or not numeric are not served`() {
        val s = server()
        assertEquals(404, s.get("/api/media/music/3/stream").code) // .html stored as audio
        assertEquals(404, s.get("/api/media/videos/6/stream").code)
        assertEquals(404, s.get("/api/media/music/99/stream").code)
        assertEquals(404, s.get("/api/media/music/4/stream").code) // a video id on the music list
        assertEquals(404, s.get("/api/media/music/abc/stream").code)
        assertEquals(404, s.get("/api/media/music/..%2F..%2Fetc%2Fpasswd/stream").code)
        assertEquals(404, s.get("/api/media/music/1/../../browse/list/stream").code)
        assertEquals(404, s.get("/api/media/other").code)
    }

    @Test
    fun `thumbnails are for videos only`() {
        val s = server()
        val ok = s.get("/api/media/videos/4/thumb")
        assertEquals(200, ok.code)
        assertEquals("image/jpeg", ok.header("content-type"))
        assertEquals(404, s.get("/api/media/videos/5/thumb").code)
        assertEquals(404, s.get("/api/media/music/1/thumb").code)
    }

    @Test
    fun `only GET is allowed`() {
        assertEquals(405, server().post("/api/media/music", "{}").code)
    }

    @Test
    fun `media types by extension`() {
        assertEquals(MediaKind.AUDIO, MediaTypes.kindOf("A.M4A"))
        assertEquals(MediaKind.VIDEO, MediaTypes.kindOf("x.3gp"))
        assertNull(MediaTypes.kindOf("x.jpg"))
        assertNull(MediaTypes.kindOf("noext"))
        assertEquals("audio/ogg", MediaTypes.mime("a.ogg"))
    }
}
