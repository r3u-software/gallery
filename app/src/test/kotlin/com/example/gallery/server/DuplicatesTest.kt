package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicatesTest {
    private var srv: TestServer? = null

    @After
    fun tearDown() { srv?.stop() }

    private fun p(id: Long, name: String, size: Long = 5000, date: Long = 1_700_000_000_000L, w: Int = 4000, h: Int = 3000) =
        Photo(id, name, date, size, w, h, "Camera", "image/jpeg")

    @Test
    fun `same size and same second are grouped`() {
        val r = DuplicateFinder.find(listOf(p(1, "a.jpg", date = 1_700_000_000_100L), p(2, "b.jpg", date = 1_700_000_000_900L), p(3, "c.jpg", size = 1)))
        assertEquals(1, r.groups.size)
        assertEquals(listOf(1L, 2L), r.groups[0].photos.map { it.id })
    }

    @Test
    fun `different size is not grouped`() {
        val r = DuplicateFinder.find(listOf(p(1, "a.jpg", size = 100), p(2, "a2.jpg", size = 101)))
        assertTrue(r.groups.isEmpty())
    }

    @Test
    fun `different second or dimensions are not grouped`() {
        assertTrue(DuplicateFinder.find(listOf(p(1, "a.jpg"), p(2, "b.jpg", date = 1_700_000_001_000L))).groups.isEmpty())
        assertTrue(DuplicateFinder.find(listOf(p(1, "a.jpg"), p(2, "b.jpg", w = 3000, h = 4000))).groups.isEmpty())
    }

    @Test
    fun `empty input gives no groups`() {
        val r = DuplicateFinder.find(emptyList())
        assertTrue(r.groups.isEmpty())
        assertEquals(0, r.totalGroups)
        assertFalse(r.truncated)
    }

    @Test
    fun `a single photo is ignored`() {
        assertTrue(DuplicateFinder.find(listOf(p(1, "a.jpg"))).groups.isEmpty())
    }

    @Test
    fun `copy marked names are not kept by default`() {
        for (copy in listOf("IMG_1 (1).jpg", "IMG_1-copy.jpg", "IMG_1 - Copy.jpg", "IMG_1_copy2.jpg", "IMG_1-2.jpg")) {
            val g = DuplicateFinder.find(listOf(p(1, copy), p(2, "IMG_1.jpg"))).groups.single()
            assertEquals(copy, 2L, g.keepId)
        }
    }

    @Test
    fun `camera numbers are not copy markers`() {
        assertFalse(DuplicateFinder.hasCopyMarker("IMG_1234.jpg"))
        assertFalse(DuplicateFinder.hasCopyMarker("PXL_20240101_123456.jpg"))
        assertTrue(DuplicateFinder.hasCopyMarker("IMG_1234 (2).jpg"))
    }

    @Test
    fun `shortest unmarked name wins, then lowest id`() {
        val g = DuplicateFinder.find(listOf(p(1, "holiday_long_name.jpg"), p(2, "holiday.jpg"), p(3, "holiday (1).jpg"))).groups.single()
        assertEquals(2L, g.keepId)
        val tie = DuplicateFinder.find(listOf(p(9, "b.jpg"), p(4, "a.jpg"))).groups.single()
        assertEquals(4L, tie.keepId)
    }

    @Test
    fun `when every name is a copy the lowest id is kept`() {
        val g = DuplicateFinder.find(listOf(p(7, "x (1).jpg"), p(3, "x (2).jpg"), p(5, "x-copy.jpg"))).groups.single()
        assertEquals(3L, g.keepId)
    }

    @Test
    fun `result is deterministic regardless of input order`() {
        val input = listOf(
            p(1, "a.jpg"), p(2, "a (1).jpg"),
            p(3, "b.jpg", size = 9, date = 1_800_000_000_000L), p(4, "b2.jpg", size = 9, date = 1_800_000_000_000L),
            p(5, "c.jpg", size = 7), p(6, "c-copy.jpg", size = 7), p(8, "c3.jpg", size = 7),
        )
        val a = DuplicateFinder.toJson(DuplicateFinder.find(input))
        assertEquals(a, DuplicateFinder.toJson(DuplicateFinder.find(input.reversed())))
        assertEquals(a, DuplicateFinder.toJson(DuplicateFinder.find(input.shuffled(java.util.Random(7)))))
    }

    @Test
    fun `caps limit groups and members and keep the keeper`() {
        val many = (1L..30L).map { p(it, if (it == 30L) "z.jpg" else "z (${it}).jpg") }
        val r = DuplicateFinder.find(many, maxGroups = 5, maxPerGroup = 4)
        assertEquals(1, r.groups.size)
        assertEquals(4, r.groups[0].photos.size)
        assertTrue(r.groups[0].photos.any { it.id == r.groups[0].keepId })
        assertTrue(r.truncated)
        val groups = (1L..20L).flatMap { g -> listOf(p(g * 2, "a.jpg", size = g), p(g * 2 + 1, "b.jpg", size = g)) }
        val r2 = DuplicateFinder.find(groups, maxGroups = 5)
        assertEquals(5, r2.groups.size)
        assertEquals(20, r2.totalGroups)
        assertTrue(r2.truncated)
    }

    @Test
    fun `endpoint needs the cookie and returns groups`() {
        val s = TestServer(listOf(p(1, "a.jpg"), p(2, "a (1).jpg"), p(3, "other.jpg", size = 1))).also { srv = it }
        assertEquals(401, s.get("/api/duplicates", cookie = false).code)
        val r = s.get("/api/duplicates")
        assertEquals(200, r.code)
        assertTrue(r.text.contains("\"likely\":true"))
        assertTrue(r.text.contains("\"keepId\":1"))
        assertFalse(r.text.contains("other.jpg"))
    }
}
