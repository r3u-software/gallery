package com.example.gallery.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class PhotoSearchTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun at(y: Int, m: Int, d: Int, h: Int = 12): Long =
        Calendar.getInstance(utc).apply { clear(); set(y, m - 1, d, h, 0, 0) }.timeInMillis

    /** "Now" is Wednesday 2026-12-30 15:00 UTC. */
    private val now = at(2026, 12, 30, 15)

    private fun p(id: Long, date: Long, bucket: String = "Camera", name: String = "IMG_$id.jpg", shot: Boolean = false) =
        Photo(id, name, date, 1000, 4000, 3000, bucket, "image/jpeg", shot)

    private fun idx(id: Long, labels: List<String> = emptyList(), text: String = "") = IndexedPhoto(id, labels, text)

    private fun ids(o: SearchOutcome) = o.hits.map { it.photo.id }

    private fun search(q: String, photos: List<Photo>, index: List<IndexedPhoto>, policy: AlbumPolicy = AlbumPolicy()) =
        SearchEngine.search(q, photos, index.associateBy { it.id }, policy, now, utc)

    // ------------------------------------------------------------ words and synonyms

    @Test
    fun `a receipt query finds labels, text and the synonyms bill and invoice`() {
        val photos = listOf(p(1, at(2026, 11, 1)), p(2, at(2026, 11, 2)), p(3, at(2026, 11, 3)), p(4, at(2026, 11, 4)))
        val index = listOf(
            idx(1, listOf("Receipt")),
            idx(2, text = "SM Supermarket INVOICE no. 4411 total 250.00"),
            idx(3, text = "Electricity bill for October"),
            idx(4, listOf("Sky")),
        )
        assertEquals(setOf(1L, 2L, 3L), ids(search("Find my receipts", photos, index)).toSet())
    }

    @Test
    fun `the food group matches meal and dish labels`() {
        val photos = listOf(p(1, 1000), p(2, 2000), p(3, 3000))
        val index = listOf(idx(1, listOf("Dish", "Tableware")), idx(2, listOf("Meal")), idx(3, listOf("Mountain")))
        assertEquals(setOf(1L, 2L), ids(search("Photos of food", photos, index)).toSet())
    }

    @Test
    fun `plural query words find singular labels and the reverse`() {
        val photos = listOf(p(1, 1000), p(2, 2000))
        val index = listOf(idx(1, listOf("Flower")), idx(2, listOf("Flowers")))
        assertEquals(setOf(1L, 2L), ids(search("flowers", photos, index)).toSet())
        assertEquals(setOf(1L, 2L), ids(search("flower", photos, index)).toSet())
    }

    @Test
    fun `filler words do not match anything`() {
        val photos = listOf(p(1, 1000, name = "photo of my pictures.jpg"))
        assertTrue(search("find my photos of the", photos, emptyList()).hits.isEmpty())
    }

    @Test
    fun `file and album names count a little, for photos that are not analysed yet`() {
        val photos = listOf(p(1, 1000, bucket = "Beach trip"), p(2, 2000, name = "sunset_001.jpg"), p(3, 3000))
        assertEquals(listOf(1L), ids(search("beach", photos, emptyList())))
        assertEquals(listOf(2L), ids(search("sunset", photos, emptyList())))
    }

    // ------------------------------------------------------------ ranking

    @Test
    fun `more matched words rank first, then label over text over name, then newest`() {
        val photos = listOf(
            p(1, at(2026, 1, 1)), // text only
            p(2, at(2026, 1, 2)), // label only
            p(3, at(2026, 1, 3)), // label + text for both words
            p(4, at(2026, 1, 4)), // text only, newer than 1
        )
        val index = listOf(
            idx(1, text = "pizza"),
            idx(2, listOf("Pizza")),
            idx(3, listOf("Pizza"), text = "receipt"),
            idx(4, text = "pizza"),
        )
        // 3 matches both words (2 matched); 2 beats 4 and 1 on label points; 4 beats 1 on date
        assertEquals(listOf(3L, 2L, 4L, 1L), ids(search("pizza receipt", photos, index)))
    }

    @Test
    fun `the explanation lists the words used`() {
        val o = search("Find my receipts from March", listOf(p(1, at(2026, 3, 5))), listOf(idx(1, listOf("Receipt"))))
        assertEquals(listOf("receipts"), o.terms)
        assertEquals("March", o.date)
    }

    @Test
    fun `screenshots with text uses the screenshot flag and recognised text`() {
        val photos = listOf(
            p(1, 3000, bucket = "Screenshots", shot = true),
            p(2, 2000, bucket = "Screenshots", shot = true),
            p(3, 1000),
        )
        val index = listOf(idx(1, text = "Order confirmed. Your parcel arrives Friday"), idx(2), idx(3, text = "A long caption about holidays"))
        val o = search("Screenshots with text", photos, index)
        assertEquals(1L, o.hits.first().photo.id)
        assertEquals(2, o.hits.first().matched)
        assertEquals(setOf(1L, 2L, 3L), ids(o).toSet())
    }

    @Test
    fun `an empty or all-filler query returns nothing`() {
        assertTrue(search("", listOf(p(1, 1000)), emptyList()).hits.isEmpty())
        assertTrue(search("show me all photos", listOf(p(1, 1000)), emptyList()).hits.isEmpty())
    }

    @Test
    fun `results are capped but the total is reported`() {
        val photos = (1L..400L).map { p(it, it * 1000) }
        val index = photos.map { idx(it.id, listOf("Cat")) }
        val o = search("cat", photos, index)
        assertEquals(SearchEngine.MAX_RESULTS, o.hits.size)
        assertEquals(400, o.total)
        assertEquals(400L, o.hits.first().photo.id)
    }

    // ------------------------------------------------------------ dates

    @Test
    fun `today and yesterday filter on date taken`() {
        val photos = listOf(p(1, at(2026, 12, 30, 9)), p(2, at(2026, 12, 29, 23)), p(3, at(2026, 12, 28)))
        assertEquals(listOf(1L), ids(search("today", photos, emptyList())))
        assertEquals(listOf(2L), ids(search("yesterday", photos, emptyList())))
    }

    @Test
    fun `a month name without a year matches that month in every year`() {
        val photos = listOf(p(1, at(2025, 3, 10)), p(2, at(2026, 3, 1)), p(3, at(2026, 4, 1)), p(4, at(2024, 3, 31, 23)))
        assertEquals(listOf(2L, 1L, 4L), ids(search("march", photos, emptyList())))
        assertEquals(listOf(2L, 1L, 4L), ids(search("photos from mar", photos, emptyList())))
    }

    @Test
    fun `a year and a month together narrow to that month`() {
        val photos = listOf(p(1, at(2025, 3, 10)), p(2, at(2026, 3, 1)))
        assertEquals(listOf(1L), ids(search("March 2025", photos, emptyList())))
        assertEquals(listOf(2L), ids(search("2025 2026", photos, emptyList()))) // two years: the last one wins
    }

    @Test
    fun `a year alone filters to that year`() {
        val photos = listOf(p(1, at(2025, 12, 31, 23)), p(2, at(2026, 1, 1, 0)))
        assertEquals(listOf(2L), ids(search("2026", photos, emptyList())))
    }

    @Test
    fun `date words combine with content words`() {
        val photos = listOf(p(1, at(2025, 3, 10)), p(2, at(2025, 4, 10)), p(3, at(2025, 3, 11)))
        val index = listOf(idx(1, listOf("Receipt")), idx(2, listOf("Receipt")), idx(3, listOf("Sky")))
        assertEquals(listOf(1L), ids(search("receipts in march", photos, index)))
    }

    @Test
    fun `last month and this year are relative to now`() {
        val photos = listOf(p(1, at(2026, 11, 15)), p(2, at(2026, 12, 2)), p(3, at(2025, 11, 15)))
        assertEquals(listOf(1L), ids(search("last month", photos, emptyList())))
        assertEquals(setOf(1L, 2L), ids(search("this year", photos, emptyList())).toSet())
        assertEquals(listOf(3L), ids(search("last year", photos, emptyList())))
    }

    @Test
    fun `last week starts on the Monday before this week`() {
        // now is Wednesday 2026-12-30, so this week starts Monday 28th and last week is 21st to 27th
        val photos = listOf(p(1, at(2026, 12, 22)), p(2, at(2026, 12, 29)), p(3, at(2026, 12, 20)))
        assertEquals(listOf(1L), ids(search("last week", photos, emptyList())))
        assertEquals(listOf(2L), ids(search("this week", photos, emptyList())))
    }

    @Test
    fun `a number that is not a plausible year is just a word`() {
        val photos = listOf(p(1, 1000), p(2, 2000))
        val index = listOf(idx(1, text = "Order 4411 confirmed"), idx(2, text = "Order 9999"))
        assertEquals(listOf(1L), ids(search("4411", photos, index)))
    }

    // ------------------------------------------------------------ albums left out

    @Test
    fun `gcash and camscanner albums are left out by default but not when ticked`() {
        val photos = listOf(p(1, 1000, bucket = "GCash"), p(2, 2000, bucket = "CamScanner"), p(3, 3000, bucket = "Camera"))
        val index = photos.map { idx(it.id, listOf("Receipt")) }
        assertEquals(listOf(3L), ids(search("receipt", photos, index)))
        assertEquals(setOf(1L, 3L), ids(search("receipt", photos, index, AlbumPolicy(included = setOf("GCash")))).toSet())
    }

    @Test
    fun `an album the user unticked is left out, and one the user ticked wins over the default`() {
        val policy = AlbumPolicy(included = setOf("CamScanner"), excluded = setOf("Camera"))
        assertTrue(policy.isIndexed("CamScanner"))
        assertFalse(policy.isIndexed("Camera"))
        assertTrue(policy.isIndexed("Downloads"))
        assertFalse(AlbumPolicy().isIndexed("GCash"))
        assertFalse(AlbumPolicy().isIndexed("My CamScanner"))
        assertTrue(AlbumPolicy().isIndexed("Mayari trip"))
    }

    @Test
    fun `date-only searches also skip albums that are left out`() {
        val photos = listOf(p(1, at(2026, 12, 30), bucket = "GCash"), p(2, at(2026, 12, 30)))
        assertEquals(listOf(2L), ids(search("today", photos, emptyList())))
    }

    // ------------------------------------------------------------ json

    @Test
    fun `json has the Photos page shape plus the explanation`() {
        val o = search("receipt march", listOf(p(7, at(2026, 3, 5))), listOf(idx(7, listOf("Receipt"))))
        val j = SearchEngine.toJson(o)
        assertTrue(j, j.startsWith("{\"items\":[{\"id\":7,"))
        assertTrue(j, j.contains("\"nextCursor\":null,\"total\":1"))
        assertTrue(j, j.contains("\"terms\":[\"receipt\"]"))
        assertTrue(j, j.contains("\"date\":\"March\""))
        assertTrue(SearchEngine.toJson(search("receipt", emptyList(), emptyList())).contains("\"date\":null"))
    }
}
