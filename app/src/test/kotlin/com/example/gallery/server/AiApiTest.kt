package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

class AiApiTest {
    private class FakeSearch(
        val index: Map<Long, IndexedPhoto> = emptyMap(),
        val policy: AlbumPolicy = AlbumPolicy(),
        val state: AiStatus = AiStatus(2, 3, true, null),
    ) : PhotoSearch {
        override fun status() = state
        override fun entries() = index
        override fun albums() = policy
    }

    private var srv: TestServer? = null

    @After
    fun tearDown() { srv?.stop() }

    private val photos = listOf(
        Photo(1, "a.jpg", 3000, 10, 1, 1, "Camera", "image/jpeg"),
        Photo(2, "b.jpg", 2000, 10, 1, 1, "GCash", "image/jpeg"),
        Photo(3, "c.jpg", 1000, 10, 1, 1, "Camera", "image/jpeg"),
    )
    private val index = mapOf(
        1L to IndexedPhoto(1, listOf("Receipt"), ""),
        2L to IndexedPhoto(2, listOf("Receipt"), ""),
        3L to IndexedPhoto(3, listOf("Sky"), ""),
    )

    private fun server(flags: FeatureFlags = FeatureFlags { true }, search: PhotoSearch? = FakeSearch(index)) =
        TestServer(photos, services = Services(search = search, features = flags)).also { srv = it }

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")

    @Test
    fun `search returns photos in the Photos page shape`() {
        val r = server().get("/api/ai/search?q=${q("find my receipts")}")
        assertEquals(200, r.code)
        assertTrue(r.text, r.text.startsWith("{\"items\":[{\"id\":1,"))
        assertTrue(r.text, r.text.contains("\"nextCursor\":null,\"total\":1"))
        assertFalse("the GCash album is left out", r.text.contains("\"id\":2,"))
        assertTrue(r.text.contains("\"terms\":[\"receipts\"]"))
    }

    @Test
    fun `status reports progress and the albums that are skipped`() {
        val r = server().get("/api/ai/status")
        assertEquals(200, r.code)
        assertTrue(r.text, r.text.contains("\"indexed\":2,\"total\":3,\"running\":true"))
        assertTrue(r.text, r.text.contains("\"skippedAlbums\":[\"GCash\"]"))
    }

    @Test
    fun `the Ask AI switch is enforced on both routes and is off in the session`() {
        val s = server(FeatureFlags { it != Feature.AI })
        for (p in listOf("/api/ai/status", "/api/ai/search?q=cat")) {
            val r = s.get(p)
            assertEquals(p, 403, r.code)
            assertTrue(r.text, r.text.contains("feature_disabled"))
        }
        assertTrue(s.get("/api/session").text.contains("\"ai\":false"))
    }

    @Test
    fun `search also needs the Photos switch because its results are photos`() {
        val r = server(FeatureFlags { it != Feature.PHOTOS }).get("/api/ai/search?q=receipt")
        assertEquals(403, r.code)
        assertTrue(r.text, r.text.contains("photos"))
    }

    @Test
    fun `without the session cookie both routes answer 401`() {
        val s = server()
        assertEquals(401, s.get("/api/ai/status", cookie = false).code)
        assertEquals(401, s.get("/api/ai/search?q=a", cookie = false).code)
    }

    @Test
    fun `an empty query is a bad request and a missing provider is 404`() {
        assertEquals(400, server().get("/api/ai/search?q=").code)
        val none = server(search = null)
        assertEquals(404, none.get("/api/ai/status").code)
        assertEquals(404, none.get("/api/ai/search?q=a").code)
    }
}
