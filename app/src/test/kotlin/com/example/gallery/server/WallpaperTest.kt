package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperTest {
    private var srv: TestServer? = null

    @After
    fun tearDown() { srv?.stop() }

    private fun server(wallpaper: WallpaperProvider?, flags: FeatureFlags = FeatureFlags { true }): TestServer {
        val status = object : StatusProvider {
            override fun status() = DeviceStatus("Phone", "Pixel", "14", 53, true, 1_000, 4_000, "wifi", 125)
        }
        return TestServer(listOf(photo(1)), services = Services(status = status, features = flags, wallpaper = wallpaper)).also { srv = it }
    }

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)

    @Test
    fun `needs the session cookie`() {
        val s = server(WallpaperProvider { jpeg })
        assertEquals(401, s.get("/api/wallpaper", cookie = false).code)
    }

    @Test
    fun `serves the jpeg with private short cache headers`() {
        var asked = 0
        val s = server(WallpaperProvider { edge -> asked = edge; jpeg })
        val r = s.get("/api/wallpaper")
        assertEquals(200, r.code)
        assertEquals(720, asked)
        assertTrue(r.body.contentEquals(jpeg))
        assertEquals("image/jpeg", r.header("Content-Type"))
        val cc = r.header("Cache-Control")!!
        assertTrue(cc.contains("private"))
        assertTrue(cc.contains("max-age=60"))
        assertEquals("nosniff", r.header("X-Content-Type-Options"))
    }

    @Test
    fun `no provider answers 404`() {
        assertEquals(404, server(null).get("/api/wallpaper").code)
    }

    @Test
    fun `unreadable wallpaper answers 204 and never caches`() {
        val s = server(WallpaperProvider { null })
        val r = s.get("/api/wallpaper")
        assertEquals(204, r.code)
        assertEquals(0, r.body.size)
        assertEquals("no-store", r.header("Cache-Control"))
    }

    @Test
    fun `a provider that throws answers 204 instead of crashing`() {
        val s = server(WallpaperProvider { throw SecurityException("no storage access") })
        assertEquals(204, s.get("/api/wallpaper").code)
        assertEquals(200, s.get("/api/status").code)
    }

    @Test
    fun `follows the status feature switch`() {
        val s = server(WallpaperProvider { jpeg }, FeatureFlags { it != Feature.STATUS })
        val r = s.get("/api/wallpaper")
        assertEquals(403, r.code)
        assertTrue(r.text.contains("feature_disabled"))
    }

    @Test
    fun `only get is served`() {
        assertEquals(404, server(WallpaperProvider { jpeg }).post("/api/wallpaper", "{}").code)
    }

    @Test
    fun `status adds only safe fields`() {
        val t = server(WallpaperProvider { jpeg }).get("/api/status").text
        assertTrue(t.contains("\"connection\":\"wifi\""))
        assertTrue(t.contains("\"uptimeSeconds\":125"))
        for (bad in listOf("imei", "serial", "phone", "account", "advertis", "ssid", "ip")) {
            assertFalse("status must not expose $bad", t.lowercase().replace("\"name\"", "").contains("\"$bad"))
        }
    }
}
