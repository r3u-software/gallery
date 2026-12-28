package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorInputTest {
    private var srv: TestServer? = null

    @After
    fun tearDown() { srv?.stop() }

    private class FakeMirror(var active: Boolean = true) : MirrorProvider {
        override fun isActive() = active
        override fun nextFrame(afterSeq: Long, timeoutMs: Long): MirrorFrame? = null
    }

    private class FakeInput(var connected: Boolean = true, var result: Boolean = true) : MirrorInput {
        val calls = mutableListOf<String>()
        override fun isConnected() = connected
        override fun tap(x: Float, y: Float): Boolean { calls += "tap $x $y"; return result }
        override fun longPress(x: Float, y: Float): Boolean { calls += "long $x $y"; return result }
        override fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
            calls += "swipe $x1 $y1 $x2 $y2 $durationMs"; return result
        }
        override fun key(key: String): Boolean { calls += "key $key"; return result }
        override fun text(text: String): Boolean { calls += "text $text"; return result }
    }

    private fun server(
        mirror: FakeMirror = FakeMirror(),
        input: FakeInput? = FakeInput(),
        control: Boolean = true,
        mirrorOn: Boolean = true,
    ) = TestServer(
        services = Services(
            mirror = mirror,
            mirrorInput = input,
            features = FeatureFlags { if (it == Feature.CONTROL) control else if (it == Feature.MIRROR) mirrorOn else true },
        ),
    ).also { srv = it }

    private fun TestServer.input(body: String) = post("/api/mirror/input", body)

    @Test
    fun `valid input reaches the phone`() {
        val input = FakeInput()
        val s = server(input = input)
        assertEquals(200, s.input("""{"type":"tap","x":0.25,"y":0.5}""").code)
        assertEquals(200, s.input("""{"type":"longpress","x":0,"y":1}""").code)
        assertEquals(200, s.input("""{"type":"swipe","x1":0.5,"y1":0.8,"x2":0.5,"y2":0.2,"ms":250}""").code)
        assertEquals(200, s.input("""{"type":"key","key":"back"}""").code)
        assertEquals(200, s.input("""{"type":"text","text":"hi \"there\""}""").code)
        assertEquals(
            listOf("tap 0.25 0.5", "long 0.0 1.0", "swipe 0.5 0.8 0.5 0.2 250", "key back", "text hi \"there\""),
            input.calls,
        )
    }

    @Test
    fun `control off answers 403 and does nothing`() {
        val input = FakeInput()
        val s = server(input = input, control = false)
        val r = s.input("""{"type":"tap","x":0.5,"y":0.5}""")
        assertEquals(403, r.code)
        assertTrue(r.text.contains("feature_disabled"))
        assertTrue(input.calls.isEmpty())
    }

    @Test
    fun `screen mirror switched off also blocks control`() {
        assertEquals(403, server(mirrorOn = false).input("""{"type":"key","key":"home"}""").code)
    }

    @Test
    fun `needs the cookie and a provider`() {
        val s = server()
        assertEquals(401, s.post("/api/mirror/input", """{"type":"key","key":"home"}""", cookie = false).code)
        s.stop()
        assertEquals(404, server(input = null).input("""{"type":"key","key":"home"}""").code)
    }

    @Test
    fun `no mirror or no accessibility service answers 409`() {
        val input = FakeInput()
        assertEquals(409, server(mirror = FakeMirror(active = false), input = input).input("""{"type":"key","key":"home"}""").code)
        srv?.stop()
        input.connected = false
        val r = server(input = input).input("""{"type":"key","key":"home"}""")
        assertEquals(409, r.code)
        assertTrue(r.text.contains("service_not_connected"))
        assertTrue(input.calls.isEmpty())
    }

    @Test
    fun `bad input answers 400`() {
        val input = FakeInput()
        val s = server(input = input)
        listOf(
            "",
            "not json",
            """{"type":"launch"}""",
            """{"type":"tap","x":1.2,"y":0.5}""",
            """{"type":"tap","x":-0.1,"y":0.5}""",
            """{"type":"tap","x":0.5}""",
            """{"type":"swipe","x1":0.1,"y1":0.1,"x2":0.2,"y2":0.2,"ms":5}""",
            """{"type":"swipe","x1":0.1,"y1":0.1,"x2":0.2,"y2":0.2,"ms":99999}""",
            """{"type":"key","key":"power"}""",
            """{"type":"text","text":""}""",
            """{"type":"text","text":"${"a".repeat(501)}"}""",
        ).forEach { assertEquals(it, 400, s.input(it).code) }
        assertTrue(input.calls.isEmpty())
    }

    @Test
    fun `an oversized body answers 413`() {
        val s = server()
        val big = """{"type":"text","text":"${"a".repeat(5000)}"}"""
        assertEquals(413, s.input(big).code)
    }

    @Test
    fun `too many requests in a second answer 429`() {
        val api = MirrorInputApi(now = { 1_000L }, maxPerSecond = 3)
        val input = FakeInput()
        val codes = (1..5).map { api.handle("""{"type":"key","key":"back"}""", 30, true, input).code }
        assertEquals(listOf(200, 200, 200, 429, 429), codes)
        var clock = 1_000L
        val later = MirrorInputApi(now = { clock }, maxPerSecond = 1)
        assertEquals(200, later.handle("""{"type":"key","key":"back"}""", 30, true, input).code)
        assertEquals(429, later.handle("""{"type":"key","key":"back"}""", 30, true, input).code)
        clock += 1_100
        assertEquals(200, later.handle("""{"type":"key","key":"back"}""", 30, true, input).code)
    }

    @Test
    fun `a failed dispatch answers 422`() {
        assertEquals(422, server(input = FakeInput(result = false)).input("""{"type":"text","text":"x"}""").code)
    }

    @Test
    fun `status reports control only when switch, service and mirror all agree`() {
        assertTrue(server().get("/api/mirror/status").text.contains("\"control\":true"))
        srv?.stop()
        assertTrue(server(control = false).get("/api/mirror/status").text.contains("\"control\":false"))
        srv?.stop()
        assertTrue(server(input = FakeInput(connected = false)).get("/api/mirror/status").text.contains("\"control\":false"))
        srv?.stop()
        val off = server(mirror = FakeMirror(active = false)).get("/api/mirror/status").text
        assertTrue(off.contains("\"active\":false") && off.contains("\"control\":false"))
        srv?.stop()
        val noService = server(input = null).get("/api/mirror/status").text
        assertTrue(noService.contains("\"active\":true") && noService.contains("\"control\":false"))
    }

    @Test
    fun `control is a feature that appears in the session`() {
        assertTrue(server(control = false).get("/api/session").text.contains("\"control\":false"))
    }
}
