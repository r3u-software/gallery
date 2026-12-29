package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionIdleTest {
    private var srv: TestServer? = null
    private val key = "k3y-abcdefghijklmnopqrstuvwxyz-0123456789"
    private var now = 1_000_000L
    private val minute = 60_000L

    @After
    fun tearDown() { srv?.stop() }

    private fun server(autoDisconnect: Boolean, alerts: BrowserAlerts? = null, idleMs: Long = 30 * minute): TestServer {
        val keys = PairedKeys().also { it.replace(listOf(PairingHash.sha256Hex(key))) }
        return TestServer(
            listOf(photo(1)),
            assets = MapAssets(mapOf("index.html" to "<h1>hi</h1>")),
            services = Services(
                pairing = keys,
                features = FeatureFlags { it != Feature.AUTO_DISCONNECT || autoDisconnect },
                alerts = alerts,
                idleTimeoutMs = { idleMs },
            ),
            clock = { now },
        ).also { srv = it }
    }

    @Test
    fun `session expires after the idle period when auto-disconnect is on`() {
        val s = server(autoDisconnect = true)
        assertEquals(200, s.get("/api/photos").code)
        now += 29 * minute
        assertEquals(200, s.get("/api/photos").code) // still inside the window, and that request refreshes it
        now += 29 * minute
        assertEquals(200, s.get("/api/photos").code)
        now += 31 * minute
        assertEquals(401, s.get("/api/photos").code)
    }

    @Test
    fun `an expired session stays refused until the browser logs in again`() {
        val s = server(autoDisconnect = true)
        now += 31 * minute
        assertEquals(401, s.get("/api/photos").code)
        now += 1000
        assertEquals(401, s.get("/api/photos").code) // refused requests do not revive it
        assertEquals(403, s.post("/pair/login", "{\"key\":\"not-a-paired-key-at-all-1234\"}", cookie = false).code)
        assertEquals(401, s.get("/api/photos").code)
        assertEquals(200, s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).code)
        assertEquals(200, s.get("/api/photos").code)
    }

    @Test
    fun `nothing disconnects when auto-disconnect is off`() {
        val s = server(autoDisconnect = false)
        assertEquals(200, s.get("/api/photos").code)
        now += 24 * 60 * minute
        assertEquals(200, s.get("/api/photos").code)
    }

    @Test
    fun `the idle period is configurable`() {
        val s = server(autoDisconnect = true, idleMs = 5 * minute)
        now += 4 * minute
        assertEquals(200, s.get("/api/photos").code)
        now += 6 * minute
        assertEquals(401, s.get("/api/photos").code)
    }

    @Test
    fun `auto-disconnect is off by default in the session info`() {
        val s = server(autoDisconnect = false)
        assertTrue(s.get("/api/session").text.contains("\"autoDisconnect\":false"))
    }

    @Test
    fun `SessionActivity measures idle time with the injected clock`() {
        var t = 0L
        val a = SessionActivity { t }
        t = 5000
        assertEquals(5000, a.idleFor())
        a.touch()
        assertEquals(0, a.idleFor())
    }

    // ------------------------------------------------------------ new-browser alert

    private class Recorder : BrowserAlerts {
        val events = ArrayList<NewBrowser>()
        @Synchronized override fun newBrowser(event: NewBrowser) { events.add(event) }
    }

    @Test
    fun `the alert fires once per browser key`() {
        val rec = Recorder()
        val s = server(autoDisconnect = false, alerts = rec)
        assertEquals(200, s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).code)
        assertEquals(200, s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).code)
        assertEquals(200, s.post("/pair/unlock", "{\"key\":\"$key\"}", cookie = false).code)
        assertEquals(1, rec.events.size)
        assertEquals(PairingHash.sha256Hex(key), rec.events[0].keyHash)
        assertEquals(now, rec.events[0].time)
    }

    @Test
    fun `a failed login raises no alert`() {
        val rec = Recorder()
        val s = server(autoDisconnect = false, alerts = rec)
        assertEquals(403, s.post("/pair/login", "{\"key\":\"not-a-paired-key-at-all-1234\"}", cookie = false).code)
        assertTrue(rec.events.isEmpty())
    }

    @Test
    fun `a link session alerts once and carries no key hash`() {
        val rec = Recorder()
        val s = server(autoDisconnect = false, alerts = rec)
        assertEquals(303, s.get("/?t=$TEST_TOKEN", cookie = false).code)
        assertEquals(303, s.get("/?t=$TEST_TOKEN", cookie = false).code)
        assertEquals(401, s.get("/?t=wrong", cookie = false).code)
        assertEquals(1, rec.events.size)
        assertNull(rec.events[0].keyHash)
    }

    @Test
    fun `a failing alert does not stop the login`() {
        val s = server(autoDisconnect = false, alerts = BrowserAlerts { error("boom") })
        assertEquals(200, s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).code)
        assertFalse(s.get("/api/photos").code == 401)
    }
}
