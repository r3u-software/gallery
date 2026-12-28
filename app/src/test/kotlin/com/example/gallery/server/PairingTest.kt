package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    private var srv: TestServer? = null
    private val key = "k3y-abcdefghijklmnopqrstuvwxyz-0123456789"

    @After
    fun tearDown() { srv?.stop() }

    private fun server(paired: PairedKeys? = PairedKeys().also { it.replace(listOf(PairingHash.sha256Hex(key))) }) =
        TestServer(
            listOf(photo(1)),
            assets = MapAssets(mapOf("index.html" to "<h1>hi</h1>", "pair.html" to "<p>pair</p>", "pair.js" to "console.log(2)")),
            services = Services(pairing = paired),
        ).also { srv = it }

    @Test
    fun `pairing page and script are reachable without a cookie`() {
        val s = server()
        assertEquals(200, s.get("/pair", cookie = false).code)
        assertEquals(200, s.get("/pair.js", cookie = false).code)
    }

    @Test
    fun `other routes still need the cookie`() {
        val s = server()
        assertEquals(401, s.get("/", cookie = false).code)
        assertEquals(401, s.get("/api/photos", cookie = false).code)
        assertEquals(401, s.get("/pair/other", cookie = false).code)
    }

    @Test
    fun `a paired key trades for the session cookie`() {
        val s = server()
        val r = s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false)
        assertEquals(200, r.code)
        val cookie = r.header("Set-Cookie")
        assertNotNull(cookie)
        assertTrue(cookie!!.startsWith("${GalleryServer.COOKIE_NAME}=$TEST_TOKEN"))
        assertTrue(cookie.contains("HttpOnly"))
        assertTrue(cookie.contains("SameSite=Strict"))
    }

    private fun sessionCookieFor(s: TestServer): String {
        val set = s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).header("Set-Cookie")!!
        return set.substringBefore(";")
    }

    @Test
    fun `a paired browser's session works while it is paired`() {
        val s = server()
        val cookie = sessionCookieFor(s)
        assertEquals(200, s.send("GET", "/api/photos", cookie).code)
    }

    @Test
    fun `unpairing a browser ends its session at once`() {
        val keys = PairedKeys().also { it.replace(listOf(PairingHash.sha256Hex(key))) }
        val s = server(keys)
        val cookie = sessionCookieFor(s)
        assertEquals(200, s.send("GET", "/api/photos", cookie).code)
        keys.replace(emptyList()) // the phone's list after the browser was unpaired
        assertEquals(401, s.send("GET", "/api/photos", cookie).code)
        assertEquals(403, s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).code)
    }

    @Test
    fun `unpairing one browser leaves another paired browser and the link session working`() {
        val other = "0ther-key-abcdefghijklmnopqrstuvwxyz-987654"
        val keys = PairedKeys().also { it.replace(listOf(PairingHash.sha256Hex(key), PairingHash.sha256Hex(other))) }
        val s = server(keys)
        val first = sessionCookieFor(s)
        val second = s.post("/pair/login", "{\"key\":\"$other\"}", cookie = false).header("Set-Cookie")!!.substringBefore(";")
        keys.replace(listOf(PairingHash.sha256Hex(other)))
        assertEquals(401, s.send("GET", "/api/photos", first).code)
        assertEquals(200, s.send("GET", "/api/photos", second).code)
        assertEquals(200, s.get("/api/photos").code) // the link / QR cookie is the bare token
    }

    @Test
    fun `a cookie with a made up key hash is refused`() {
        val s = server()
        val forged = "${GalleryServer.COOKIE_NAME}=$TEST_TOKEN:${"a".repeat(64)}"
        assertEquals(401, s.send("GET", "/api/photos", forged).code)
    }

    @Test
    fun `a paired key can also set the unlock cookie`() {
        val s = server()
        val r = s.post("/pair/unlock", "{\"key\":\"$key\"}", cookie = false)
        assertEquals(200, r.code)
        val cookie = r.header("Set-Cookie")
        assertNotNull(cookie)
        assertTrue(cookie!!.startsWith("${GalleryServer.UNLOCK_COOKIE}="))
        assertTrue(cookie.contains("HttpOnly"))
        assertEquals(403, s.post("/pair/unlock", "{\"key\":\"not-a-paired-key-at-all-1234\"}", cookie = false).code)
    }

    @Test
    fun `an unknown key is rejected and sets no cookie`() {
        val s = server()
        val r = s.post("/pair/login", "{\"key\":\"some-other-key-that-is-long-enough\"}", cookie = false)
        assertEquals(403, r.code)
        assertFalse(r.headers.containsKey("set-cookie"))
    }

    @Test
    fun `a missing or short key is rejected`() {
        val s = server()
        assertEquals(403, s.post("/pair/login", "{}", cookie = false).code)
        assertEquals(403, s.post("/pair/login", "{\"key\":\"short\"}", cookie = false).code)
    }

    @Test
    fun `the token itself is not accepted as a key`() {
        val s = server()
        assertEquals(403, s.post("/pair/login", "{\"key\":\"$TEST_TOKEN-$TEST_TOKEN\"}", cookie = false).code)
    }

    @Test
    fun `repeated wrong keys lock the client out`() {
        val s = server()
        repeat(4) { assertEquals(403, s.post("/pair/login", "{\"key\":\"wrong-key-number-$it-padding\"}", cookie = false).code) }
        assertEquals(429, s.post("/pair/login", "{\"key\":\"wrong-key-number-9-padding\"}", cookie = false).code)
        // Even the right key waits out the lockout.
        assertEquals(429, s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).code)
    }

    @Test
    fun `login is unavailable when pairing is not set up`() {
        val s = server(paired = null)
        assertEquals(404, s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).code)
    }

    @Test
    fun `a removed browser stops working`() {
        val paired = PairedKeys().also { it.replace(listOf(PairingHash.sha256Hex(key))) }
        val s = server(paired)
        assertEquals(200, s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).code)
        paired.replace(emptyList())
        assertEquals(403, s.post("/pair/login", "{\"key\":\"$key\"}", cookie = false).code)
    }

    @Test
    fun `sha256 hex matches the known value`() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", PairingHash.sha256Hex("abc"))
    }

    @Test
    fun `paired keys ignore malformed hashes and keep valid ones`() {
        val p = PairedKeys()
        p.replace(listOf("nothex", PairingHash.sha256Hex("abc").uppercase(), ""))
        assertEquals(1, p.count())
        assertTrue(p.accepts(PairingHash.sha256Hex("abc")))
        assertFalse(p.accepts(PairingHash.sha256Hex("abd")))
    }
}
