package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorQualityTest {
    private var srv: TestServer? = null

    @After
    fun tearDown() { srv?.stop() }

    private class Fake(var active: Boolean = true) : MirrorProvider {
        var q = MirrorQuality.BALANCED
        override fun isActive() = active
        override fun nextFrame(afterSeq: Long, timeoutMs: Long): MirrorFrame? = null
        override fun quality() = q
        override fun setQuality(q: MirrorQuality) { this.q = q }
    }

    private fun server(m: MirrorProvider?, flags: FeatureFlags = FeatureFlags { true }) =
        TestServer(services = Services(mirror = m, features = flags)).also { srv = it }

    @Test
    fun `presets parse and keep the documented numbers`() {
        assertEquals(MirrorQuality.LOW, MirrorQuality.parse("low"))
        assertEquals(MirrorQuality.HIGH, MirrorQuality.parse("high"))
        assertNull(MirrorQuality.parse("ultra"))
        assertNull(MirrorQuality.parse(null))
        assertEquals(720, MirrorQuality.DEFAULT.maxWidth)
        assertEquals(60, MirrorQuality.BALANCED.jpegQuality)
        assertEquals(480, MirrorQuality.LOW.maxWidth)
        assertEquals(1080, MirrorQuality.HIGH.maxWidth)
    }

    @Test
    fun `status includes the quality`() {
        val s = server(Fake())
        val text = s.get("/api/mirror/status").text
        assertTrue(text, text.contains("\"active\":true") && text.contains("\"quality\":\"balanced\""))
    }

    @Test
    fun `posting a level switches the preset`() {
        val m = Fake()
        val r = server(m).post("/api/mirror/quality", "{\"level\":\"high\"}")
        assertEquals(200, r.code)
        assertEquals(MirrorQuality.HIGH, m.q)
    }

    @Test
    fun `unknown level is 400 and an inactive mirror is 409`() {
        val m = Fake()
        val s = server(m)
        assertEquals(400, s.post("/api/mirror/quality", "{\"level\":\"ultra\"}").code)
        assertEquals(400, s.post("/api/mirror/quality", "{}").code)
        s.stop()
        val off = server(Fake(active = false))
        assertEquals(409, off.post("/api/mirror/quality", "{\"level\":\"low\"}").code)
    }

    @Test
    fun `the quality route needs the cookie and the feature switch`() {
        val s = server(Fake())
        assertEquals(401, s.post("/api/mirror/quality", "{\"level\":\"low\"}", cookie = false).code)
        s.stop()
        val off = server(Fake(), FeatureFlags { it != Feature.MIRROR })
        assertEquals(403, off.post("/api/mirror/quality", "{\"level\":\"low\"}").code)
        off.stop()
        assertEquals(404, server(null).post("/api/mirror/quality", "{\"level\":\"low\"}").code)
    }
}
