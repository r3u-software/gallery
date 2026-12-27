package com.example.gallery.server

/** A set of photos that look like copies of each other. These are LIKELY duplicates, never proven ones. */
data class DuplicateGroup(
    /** Members ordered by id, oldest first. Always at least two. */
    val photos: List<Photo>,
    /** The photo suggested to keep. Always one of [photos]. */
    val keepId: Long,
)

data class DuplicateResult(
    val groups: List<DuplicateGroup>,
    /** Number of groups found before the response cap was applied. */
    val totalGroups: Int,
    val truncated: Boolean,
)

/**
 * Finds likely duplicates from metadata only (no file contents are read): photos with the identical byte size,
 * identical date taken (to the second) and identical width and height. Two different photos can share all of
 * these (a burst, or a missing date that fell back to the same file time), and the same picture re-saved by an
 * app will not match. That is why callers must present the result as "likely".
 */
object DuplicateFinder {
    const val MAX_GROUPS = 200
    const val MAX_PER_GROUP = 12

    private data class Key(val size: Long, val second: Long, val width: Int, val height: Int)

    // " (1)", "(2)" at the end
    private val PAREN_COUNTER = Regex("""\s*\(\d{1,3}\)$""")
    // "-copy", "_copy", " copy", " - Copy", "-copy2", " copy 3"
    private val COPY_WORD = Regex("""(?i)[\s_-]*copy(?:[\s_-]*\d{1,3})?$""")
    // a short counter after a separator: "photo-1", "photo 3". Underscores are excluded (IMG_1, IMG_0012 are camera numbers) and so are long runs.
    private val SHORT_COUNTER = Regex("""[\s-]\d{1,2}$""")

    private fun stem(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    /** True when the display name looks like a copy: " (1)", "-copy", " - Copy 2" or a short trailing counter. */
    fun hasCopyMarker(name: String): Boolean {
        val s = stem(name).trim()
        return PAREN_COUNTER.containsMatchIn(s) || COPY_WORD.containsMatchIn(s) || SHORT_COUNTER.containsMatchIn(s)
    }

    /** Default keeper: shortest name among the unmarked ones (ties: lowest id); if all look like copies, the lowest id. */
    fun suggestKeep(members: List<Photo>): Photo {
        val unmarked = members.filter { !hasCopyMarker(it.name) }
        if (unmarked.isNotEmpty()) {
            return unmarked.minWithOrNull(compareBy<Photo>({ it.name.length }, { it.id }))!!
        }
        return members.minByOrNull { it.id }!!
    }

    fun find(photos: List<Photo>, maxGroups: Int = MAX_GROUPS, maxPerGroup: Int = MAX_PER_GROUP): DuplicateResult {
        val buckets = HashMap<Key, MutableList<Photo>>()
        for (p in photos) {
            buckets.getOrPut(Key(p.size, Math.floorDiv(p.dateTaken, 1000L), p.width, p.height)) { ArrayList() }.add(p)
        }
        val all = buckets.values
            .filter { it.size >= 2 }
            .map { members ->
                val sorted = members.sortedBy { it.id }
                DuplicateGroup(sorted, suggestKeep(sorted).id)
            }
            // Newest groups first; the id breaks ties so the order never depends on hash iteration.
            .sortedWith(compareByDescending<DuplicateGroup> { it.photos.maxOf { p -> p.dateTaken } }.thenBy { it.photos.first().id })
        val capped = all.take(maxGroups).map { g ->
            if (g.photos.size <= maxPerGroup) g else {
                // Always keep the suggested keeper in the shown members.
                val shown = (listOf(g.photos.first { it.id == g.keepId }) + g.photos.filter { it.id != g.keepId })
                    .take(maxPerGroup).sortedBy { it.id }
                DuplicateGroup(shown, g.keepId)
            }
        }
        return DuplicateResult(capped, all.size, all.size > capped.size || all.any { it.photos.size > maxPerGroup })
    }

    fun toJson(r: DuplicateResult): String {
        val sb = StringBuilder(r.groups.size * 300 + 96)
        sb.append("{\"likely\":true,\"groups\":[")
        r.groups.forEachIndexed { gi, g ->
            if (gi > 0) sb.append(',')
            sb.append("{\"keepId\":").append(g.keepId).append(",\"items\":[")
            g.photos.forEachIndexed { i, p ->
                if (i > 0) sb.append(',')
                sb.append(Json.photo(p))
            }
            sb.append("]}")
        }
        sb.append("],\"totalGroups\":").append(r.totalGroups)
        sb.append(",\"truncated\":").append(r.truncated).append('}')
        return sb.toString()
    }
}
