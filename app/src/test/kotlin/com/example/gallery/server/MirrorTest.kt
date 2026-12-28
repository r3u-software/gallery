package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorTest {
    private var srv: TestServer? = null

    @After
    fun tearDown() { srv?.stop() }

    private class FakeMirror(var active: Boolean = true, val frames: MutableList<MirrorFrame> = mutableListOf()) : MirrorProvider {
        override fun isActive() = active
        override fun nextFrame(afterSeq: Long, timeoutMs: Long): MirrorFrame? {
            val f = frames.firstOrNull { it.seq > afterSeq }
            if (f == null) active = false // nothing more to send: end the stream
            return f
        }
    }

    private fun server(mirror: MirrorProvider?, flags: FeatureFlags = FeatureFlags { true }) =
        TestServer(services = Services(mirror = mirror, features = flags)).also { srv = it }

    @Test
    fun `the stream wraps each picture in a multipart part and ends when mirroring stops`() {
        val m = FakeMirror(frames = mutableListOf(MirrorFrame(1, byteArrayOf(1, 2, 3)), MirrorFrame(2, byteArrayOf(4, 5))))
        val bytes = MjpegInputStream(m).readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertEquals(2, Regex("--frame\r\nContent-Type: image/jpeg").findAll(text).count())
        assertTrue(text.contains("Content-Length: 3\r\n\r\n"))
        assertTrue(text.contains("Content-Length: 2\r\n\r\n"))
    }

    @Test
    fun `status reports whether the phone is mirroring`() {
        val on = server(FakeMirror(active = true))
        assertTrue(on.get("/api/mirror/status").text.contains("\"active\":true"))
        on.stop()
        val off = server(FakeMirror(active = false))
        assertTrue(off.get("/api/mirror/status").text.contains("\"active\":false"))
    }

    @Test
    fun `the stream answers 409 until the phone starts mirroring`() {
        assertEquals(409, server(FakeMirror(active = false)).get("/api/mirror/stream").code)
    }

    @Test
    fun `the feature switch, the cookie and a missing provider are enforced`() {
        val off = server(FakeMirror(), FeatureFlags { it != Feature.MIRROR })
        assertEquals(403, off.get("/api/mirror/status").code)
        assertEquals(403, off.get("/api/mirror/stream").code)
        assertTrue(off.get("/api/session").text.contains("\"mirror\":false"))
        off.stop()
        val on = server(FakeMirror())
        assertEquals(401, on.get("/api/mirror/status", cookie = false).code)
        on.stop()
        assertEquals(404, server(null).get("/api/mirror/status").code)
    }
}
