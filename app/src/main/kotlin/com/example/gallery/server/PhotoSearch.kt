package com.example.gallery.server

import java.util.Calendar
import java.util.TimeZone

/**
 * "Ask AI" photo search. The picture analysis runs on the phone (see android/PhotoIndexer); this file is the
 * pure, explainable part: what the index holds, which albums are left out, and how a typed query is turned
 * into matches. It is search, not chat: words are matched against labels and recognised text, nothing is generated.
 */

/** What the phone's on-device analysis found in one photo. */
class IndexedPhoto(val id: Long, val labels: List<String>, val text: String) {
    /** Lower-case, singular-ised words of every label, e.g. "Hot dog" -> hot, dog. */
    val labelWords: Set<String> by lazy { labels.flatMap { Words.split(it) }.map(Words::stem).toSet() }

    /** Same for the recognised text. */
    val textWords: Set<String> by lazy { Words.split(text).map(Words::stem).toSet() }

    val hasText: Boolean get() = text.count { it.isLetterOrDigit() } >= MIN_TEXT_CHARS

    companion object {
        const val MIN_TEXT_CHARS = 8
    }
}

/** How far the indexing has got. [waiting] says why it is not moving ("charger") or is null. */
data class AiStatus(val indexed: Int, val total: Int, val running: Boolean, val waiting: String? = null)

/** What the server needs from the phone: the index, its progress, and which albums are left out. */
interface PhotoSearch {
    fun status(): AiStatus

    /** Photo id -> analysis result, for every photo that has been indexed. */
    fun entries(): Map<Long, IndexedPhoto>

    fun albums(): AlbumPolicy
}

/**
 * Which albums are analysed. Albums the user ticked ([included]) or unticked ([excluded]) follow that choice;
 * for the rest, albums that usually hold payments, scans or documents are left out until the user ticks them.
 */
class AlbumPolicy(val included: Set<String> = emptySet(), val excluded: Set<String> = emptySet()) {
    fun isIndexed(bucket: String): Boolean {
        val name = bucket.ifBlank { "Other" }
        if (name in included) return true
        if (name in excluded) return false
        return !isSensitiveByDefault(name)
    }

    companion object {
        private val SENSITIVE = setOf(
            "gcash", "camscanner", "scanner", "paymaya", "maya", "bank", "banking", "wallet", "passport",
        )

        /** True when a whole word of the album name is on the list: "GCash" and "My CamScanner" yes, "Mayari" no. */
        fun isSensitiveByDefault(bucket: String): Boolean = Words.split(bucket).any { it in SENSITIVE }
    }
}

object Words {
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")

    fun split(s: String): List<String> = s.lowercase().split(SPLIT).filter { it.isNotEmpty() }

    /** Crude plural removal so "receipts" finds "receipt" and "dishes" finds "dish". */
    fun stem(w: String): String = when {
        w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
        w.length > 4 && (w.endsWith("ches") || w.endsWith("shes") || w.endsWith("sses") || w.endsWith("xes")) -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }
}

/** A date restriction found in the query, e.g. "march 2025" or "yesterday". */
class DateFilter(
    val label: String,
    private val from: Long? = null,
    private val to: Long? = null,
    private val month: Int? = null,
    private val year: Int? = null,
    private val zone: TimeZone = TimeZone.getDefault(),
) {
    fun matches(millis: Long): Boolean {
        if (from != null && millis < from) return false
        if (to != null && millis >= to) return false
        if (month != null || year != null) {
            val c = Calendar.getInstance(zone).apply { timeInMillis = millis }
            if (month != null && c.get(Calendar.MONTH) != month) return false
            if (year != null && c.get(Calendar.YEAR) != year) return false
        }
        return true
    }
}

/** One word of the query with the words that count as the same thing. */
class Term(val word: String, val variants: Set<String>, val kind: Kind = Kind.WORD) {
    enum class Kind { WORD, SCREENSHOT, HAS_TEXT }
}

class ParsedQuery(val terms: List<Term>, val date: DateFilter?)

object QueryParser {
    private val STOP = setOf(
        "a", "an", "the", "my", "me", "of", "with", "in", "on", "at", "from", "and", "or", "to", "for", "that", "are",
        "is", "was", "were", "i", "find", "show", "search", "get", "all", "any", "some", "photo", "photos", "picture",
        "pictures", "pic", "pics", "image", "images", "taken", "have", "has", "had", "containing", "about", "there",
        "it", "this", "last", "where", "which", "what", "please", "during", "since", "ago",
    )

    private val MONTHS = listOf(
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
    )
    private val MONTH_SHORT = mapOf("jan" to 0, "feb" to 1, "mar" to 2, "apr" to 3, "jun" to 5, "jul" to 6, "aug" to 7, "sep" to 8, "sept" to 8, "oct" to 9, "nov" to 10, "dec" to 11)

    /** Words that mean the same thing. Searching any one of them finds the others. */
    private val SYNONYMS: List<Set<String>> = listOf(
        setOf("receipt", "bill", "invoice", "voucher"),
        setOf("food", "meal", "dish", "cuisine", "snack", "dessert", "dinner", "lunch", "breakfast"),
        setOf("selfie", "portrait", "face", "smile"),
        setOf("person", "people", "man", "woman", "human"),
        setOf("car", "vehicle", "automobile"),
        setOf("dog", "puppy", "pet"),
        setOf("cat", "kitten", "pet"),
        setOf("beach", "sea", "ocean", "shore", "sand"),
        setOf("mountain", "hill", "peak"),
        setOf("flower", "plant", "blossom", "petal"),
        setOf("sunset", "sunrise", "dusk", "dawn"),
        setOf("baby", "infant", "toddler", "child"),
        setOf("document", "paper", "form", "letter"),
        setOf("building", "house", "architecture"),
        setOf("phone", "mobile", "smartphone"),
    ).map { g -> g.map(Words::stem).toSet() }

    private val SCREENSHOT_WORDS = setOf("screenshot", "screencap", "screengrab")
    private val TEXT_WORDS = setOf("text", "word", "writing", "written", "caption")

    fun parse(query: String, now: Long, zone: TimeZone = TimeZone.getDefault()): ParsedQuery {
        val words = Words.split(query.take(MAX_QUERY_CHARS))
        var date: DateFilter? = null
        var month: Int? = null
        var year: Int? = null
        val terms = LinkedHashMap<String, Term>()

        var i = 0
        while (i < words.size) {
            val w = words[i]
            val next = words.getOrNull(i + 1)
            when {
                w == "today" -> date = day(now, 0, "today", zone)
                w == "yesterday" -> date = day(now, -1, "yesterday", zone)
                (w == "last" || w == "this") && next in setOf("week", "month", "year") -> {
                    date = relative(now, w == "last", next!!, zone)
                    i++
                }
                monthIndex(w) != null -> month = monthIndex(w)
                w.length == 4 && w.all { it.isDigit() } && w.toInt() in 1990..2100 -> year = w.toInt()
                w in STOP -> Unit
                else -> addTerm(terms, w)
            }
            i++
        }
        if (date == null && (month != null || year != null)) {
            val label = listOfNotNull(month?.let { MONTHS[it].replaceFirstChar(Char::uppercase) }, year?.toString()).joinToString(" ")
            date = DateFilter(label, month = month, year = year, zone = zone)
        }
        return ParsedQuery(terms.values.toList(), date)
    }

    private fun monthIndex(w: String): Int? {
        val full = MONTHS.indexOf(w)
        return if (full >= 0) full else MONTH_SHORT[w]
    }

    private fun addTerm(out: MutableMap<String, Term>, raw: String) {
        val stem = Words.stem(raw)
        if (stem in out) return
        val kind = when {
            stem in SCREENSHOT_WORDS -> Term.Kind.SCREENSHOT
            stem in TEXT_WORDS -> Term.Kind.HAS_TEXT
            else -> Term.Kind.WORD
        }
        val variants = LinkedHashSet<String>().apply {
            add(stem)
            SYNONYMS.filter { stem in it }.forEach { addAll(it) }
        }
        out[stem] = Term(raw, variants, kind)
    }

    private fun startOfDay(millis: Long, zone: TimeZone, plusDays: Int = 0): Long =
        Calendar.getInstance(zone).apply {
            timeInMillis = millis
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, plusDays)
        }.timeInMillis

    private fun day(now: Long, offset: Int, label: String, zone: TimeZone) =
        DateFilter(label, from = startOfDay(now, zone, offset), to = startOfDay(now, zone, offset + 1), zone = zone)

    private fun relative(now: Long, last: Boolean, unit: String, zone: TimeZone): DateFilter {
        val cal = Calendar.getInstance(zone).apply {
            timeInMillis = startOfDay(now, zone)
            when (unit) {
                "week" -> { firstDayOfWeek = Calendar.MONDAY; set(Calendar.DAY_OF_WEEK, Calendar.MONDAY); if (last) add(Calendar.WEEK_OF_YEAR, -1) }
                "month" -> { set(Calendar.DAY_OF_MONTH, 1); if (last) add(Calendar.MONTH, -1) }
                else -> { set(Calendar.DAY_OF_YEAR, 1); if (last) add(Calendar.YEAR, -1) }
            }
        }
        val from = cal.timeInMillis
        when (unit) {
            "week" -> cal.add(Calendar.WEEK_OF_YEAR, 1)
            "month" -> cal.add(Calendar.MONTH, 1)
            else -> cal.add(Calendar.YEAR, 1)
        }
        return DateFilter("${if (last) "last" else "this"} $unit", from = from, to = cal.timeInMillis, zone = zone)
    }

    const val MAX_QUERY_CHARS = 200
}

class SearchHit(val photo: Photo, val matched: Int, val score: Int)

class SearchOutcome(val hits: List<SearchHit>, val total: Int, val terms: List<String>, val date: String?)

object SearchEngine {
    const val MAX_RESULTS = 300

    private const val LABEL_POINTS = 3
    private const val TEXT_POINTS = 2
    private const val NAME_POINTS = 1

    /**
     * Matches [query] against [photos]. A photo needs at least one word match (or, with only a date in the query,
     * to be inside it). More matched words rank first, then points (label 3, text 2, file or album name 1), then newest.
     * Photos in albums that [policy] leaves out never appear.
     */
    fun search(
        query: String,
        photos: List<Photo>,
        index: Map<Long, IndexedPhoto>,
        policy: AlbumPolicy,
        now: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): SearchOutcome {
        val q = QueryParser.parse(query, now, zone)
        val labels = q.terms.map { it.word }
        if (q.terms.isEmpty() && q.date == null) return SearchOutcome(emptyList(), 0, labels, null)

        val hits = ArrayList<SearchHit>()
        for (p in photos) {
            if (!policy.isIndexed(p.bucket)) continue
            if (q.date != null && !q.date.matches(p.dateTaken)) continue
            if (q.terms.isEmpty()) {
                hits.add(SearchHit(p, 0, 0))
                continue
            }
            val entry = index[p.id]
            val nameWords = lazy { (Words.split(p.name.substringBeforeLast('.')) + Words.split(p.bucket)).map(Words::stem).toSet() }
            var matched = 0
            var score = 0
            for (t in q.terms) {
                val pts = termPoints(t, p, entry, nameWords)
                if (pts > 0) { matched++; score += pts }
            }
            if (matched > 0) hits.add(SearchHit(p, matched, score))
        }
        hits.sortWith(compareByDescending<SearchHit> { it.matched }.thenByDescending { it.score }.thenByDescending { it.photo.dateTaken }.thenByDescending { it.photo.id })
        return SearchOutcome(hits.take(MAX_RESULTS), hits.size, labels, q.date?.label)
    }

    private fun termPoints(t: Term, p: Photo, e: IndexedPhoto?, nameWords: Lazy<Set<String>>): Int {
        when (t.kind) {
            Term.Kind.SCREENSHOT -> return if (p.isScreenshot) LABEL_POINTS else 0
            Term.Kind.HAS_TEXT -> return if (e != null && e.hasText) TEXT_POINTS else 0
            Term.Kind.WORD -> Unit
        }
        if (e != null && t.variants.any { it in e.labelWords }) return LABEL_POINTS
        if (e != null && t.variants.any { it in e.textWords }) return TEXT_POINTS
        if (t.variants.any { it in nameWords.value }) return NAME_POINTS
        return 0
    }

    fun toJson(o: SearchOutcome): String {
        val sb = StringBuilder(o.hits.size * 140 + 128)
        sb.append("{\"items\":[")
        o.hits.forEachIndexed { i, h ->
            if (i > 0) sb.append(',')
            sb.append(Json.photo(h.photo))
        }
        sb.append("],\"nextCursor\":null,\"total\":").append(o.total)
        sb.append(",\"terms\":[").append(o.terms.joinToString(",") { Json.str(it) }).append(']')
        sb.append(",\"date\":").append(o.date?.let { Json.str(it) } ?: "null")
        sb.append('}')
        return sb.toString()
    }

    fun statusJson(s: AiStatus, skippedAlbums: List<String>): String =
        "{\"indexed\":${s.indexed},\"total\":${s.total},\"running\":${s.running}," +
            "\"waiting\":${s.waiting?.let { Json.str(it) } ?: "null"}," +
            "\"skippedAlbums\":[" + skippedAlbums.joinToString(",") { Json.str(it) } + "]}"
}
