package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The idle lock through the real HTTP server: enforcement does not depend on the page. */
class IdleLockApiTest {
    private var srv: TestServer? = null
    private var t = 5_000_000L
    private val asked = ArrayList<String>()
    private var on = true
    private val lock = IdleLock(
        now = { t },
        enabled = { on },
        timeoutMs = { 5 * 60_000L },
        prompter = UnlockPrompter { asked += it },
    )
    private val key = "k3y-abcdefghijklmnopqrstuvwxyz-0123456789"

    @After
    fun tearDown() { srv?.stop() }

    private fun server(): TestServer =
        TestServer(
            listOf(photo(1)),
            services = Services(
                idleLock = lock,
                pairing = PairedKeys().also { it.replace(listOf(PairingHash.sha256Hex(key))) },
            ),
        ).also { srv = it }

    /** Signs a browser in through the link and returns its Cookie header. */
    private fun signIn(s: TestServer): String {
        val r = s.get("/?t=$TEST_TOKEN", cookie = false)
        assertEquals(303, r.code)
        return cookieOf(r)
    }

    private fun cookieOf(r: TestServer.Reply): String {
        val set = r.header("Set-Cookie")
        assertNotNull(set)
        return set!!.substringBefore(';')
    }

    private fun get(s: TestServer, cookie: String, path: String) = s.send("GET", path, cookie)
    private fun post(s: TestServer, cookie: String, path: String) = s.send("POST", path, cookie, "{}")

    @Test
    fun `the link gives each browser its own session id inside the session cookie`() {
        val s = server()
        val a = signIn(s)
        val b = signIn(s)
        assertTrue(a.startsWith("${GalleryServer.COOKIE_NAME}=$TEST_TOKEN."))
        assertTrue(a != b)
        assertEquals(200, get(s, a, "/api/photos").code)
    }

    @Test
    fun `an idle browser is refused by the server`() {
        val s = server()
        val c = signIn(s)
        assertEquals(200, get(s, c, "/api/photos").code)
        t += 5 * 60_000
        val r = get(s, c, "/api/photos")
        assertEquals(423, r.code)
        assertTrue(r.text.contains("idle_locked"))
        assertEquals(423, get(s, c, "/api/photos/1/thumb").code)
        assertEquals(423, post(s, c, "/api/trash").code)
        assertEquals(423, get(s, c, "/api/status").code)
        assertEquals(423, post(s, c, "/api/login").code)
    }

    @Test
    fun `activity reports keep a browser open and idle reports lock it`() {
        val s = server()
        val c = signIn(s)
        repeat(4) {
            t += 2 * 60_000
            assertEquals(200, post(s, c, "/api/lock/activity").code)
            assertEquals(200, get(s, c, "/api/photos").code)
        }
        assertEquals(200, post(s, c, "/api/lock/idle").code)
        assertEquals(423, get(s, c, "/api/photos").code)
    }

    @Test
    fun `ordinary requests do not count as activity`() {
        val s = server()
        val c = signIn(s)
        t += 4 * 60_000
        assertEquals(200, get(s, c, "/api/photos").code) // background polling
        t += 2 * 60_000
        assertEquals(423, get(s, c, "/api/photos").code)
    }

    @Test
    fun `a locked browser learns nothing about the phone from the session call`() {
        val s = server()
        val c = signIn(s)
        assertTrue(get(s, c, "/api/session").text.contains("\"idleLockMs\":300000"))
        post(s, c, "/api/lock/idle")
        val body = get(s, c, "/api/session").text
        assertTrue(body.contains("\"idleLocked\":true"))
        assertFalse(body.contains("\"photos\""))
    }

    @Test
    fun `dropping the browser id from the cookie gets a locked session, not an open one`() {
        val s = server()
        val bare = "${GalleryServer.COOKIE_NAME}=$TEST_TOKEN"
        val r = get(s, bare, "/api/photos")
        assertEquals(423, r.code)
        val fresh = cookieOf(r)
        assertTrue(fresh.startsWith("$bare."))
        assertEquals(423, get(s, fresh, "/api/photos").code)
    }

    @Test
    fun `unlock needs the phone to approve, and only the asking browser is unlocked`() {
        val s = server()
        val a = signIn(s)
        val b = signIn(s)
        post(s, a, "/api/lock/idle")
        post(s, b, "/api/lock/idle")

        val ask = post(s, a, "/api/lock/unlock")
        assertEquals(200, ask.code)
        val id = Regex("\"requestId\":\"([^\"]+)\"").find(ask.text)!!.groupValues[1]
        assertEquals(listOf(id), asked)
        assertTrue(get(s, a, "/api/lock/status?id=$id").text.contains("\"status\":\"pending\""))
        assertEquals(423, get(s, a, "/api/photos").code) // asking is not enough

        // The other browser cannot read or use a's request.
        assertEquals(404, get(s, b, "/api/lock/status?id=$id").code)

        assertTrue(lock.approve(id)) // the phone, after biometrics
        assertTrue(get(s, a, "/api/lock/status?id=$id").text.contains("\"status\":\"approved\""))
        assertEquals(200, get(s, a, "/api/photos").code)
        assertEquals(423, get(s, b, "/api/photos").code)
    }

    @Test
    fun `a denied or expired request leaves the browser locked`() {
        val s = server()
        val a = signIn(s)
        post(s, a, "/api/lock/idle")
        val id = Regex("\"requestId\":\"([^\"]+)\"").find(post(s, a, "/api/lock/unlock").text)!!.groupValues[1]
        lock.deny(id)
        assertTrue(get(s, a, "/api/lock/status?id=$id").text.contains("\"status\":\"denied\""))
        assertEquals(423, get(s, a, "/api/photos").code)

        t += 10_000
        val id2 = Regex("\"requestId\":\"([^\"]+)\"").find(post(s, a, "/api/lock/unlock").text)!!.groupValues[1]
        t += 2 * 60_000
        assertTrue(get(s, a, "/api/lock/status?id=$id2").text.contains("\"status\":\"expired\""))
        assertFalse(lock.approve(id2))
        assertEquals(423, get(s, a, "/api/photos").code)
    }

    @Test
    fun `an unlocked browser cannot start an unlock request`() {
        val s = server()
        val a = signIn(s)
        assertEquals(409, post(s, a, "/api/lock/unlock").code)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `the unlock endpoints still need the session cookie`() {
        val s = server()
        assertEquals(401, s.post("/api/lock/unlock", "{}", cookie = false).code)
        assertEquals(401, s.get("/api/lock/status", cookie = false).code)
    }

    @Test
    fun `pairing login also issues a browser id and unlock cookie flow still works`() {
        val s = server()
        val r = s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false)
        assertEquals(200, r.code)
        val c = cookieOf(r)
        assertTrue(c.startsWith("${GalleryServer.COOKIE_NAME}=$TEST_TOKEN."))
        assertEquals(200, get(s, c, "/api/photos").code)
        val u = s.post("/pair/unlock", "{\"key\":\"$key\"}", cookie = false)
        assertTrue(u.header("Set-Cookie")!!.startsWith("${GalleryServer.UNLOCK_COOKIE}="))
    }

    @Test
    fun `switched off, nothing locks and no browser id is issued`() {
        on = false
        val s = server()
        val r = s.get("/?t=$TEST_TOKEN", cookie = false)
        assertEquals("${GalleryServer.COOKIE_NAME}=$TEST_TOKEN", cookieOf(r))
        t += 60 * 60_000
        assertEquals(200, s.get("/api/photos").code)
        assertNull(s.get("/api/photos").header("Set-Cookie"))
        assertTrue(s.get("/api/session").text.contains("\"idleLockMs\":0"))
    }

    @Test
    fun `without an idle lock service everything behaves as before`() {
        val plain = TestServer(listOf(photo(1)), services = Services()).also { srv = it }
        assertEquals(200, plain.get("/api/photos").code)
        assertNull(plain.get("/api/photos").header("Set-Cookie"))
    }
}
