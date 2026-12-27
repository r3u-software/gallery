package com.example.gallery.review

enum class Decision { TRASH, KEEP }

/**
 * The state of one swipe-review pass, with no Android types so it can be unit-tested on the JVM.
 *
 * Photos are shown in the order given. [decide] marks the current photo and moves on, [undo] steps back,
 * and nothing is removed from the phone here: the caller moves [trashQueue] to the system trash only when
 * the person finishes, then reports the outcome through [trashed].
 */
class ReviewSession(photoIds: List<Long>) {
    private val ids = photoIds.toMutableList()
    private val history = ArrayList<Pair<Long, Decision>>()

    var position: Int = 0
        private set

    val total: Int get() = ids.size

    /** The photo to show now, or null when every photo has been decided. */
    val current: Long? get() = ids.getOrNull(position)

    /** The photo after [current], for preloading. */
    val upcoming: Long? get() = ids.getOrNull(position + 1)

    val canUndo: Boolean get() = history.isNotEmpty()

    /** Ids marked for trash, in the order they were swiped. */
    val trashQueue: List<Long> get() = history.filter { it.second == Decision.TRASH }.map { it.first }

    val keptCount: Int get() = history.count { it.second == Decision.KEEP }

    val isDone: Boolean get() = current == null

    /** Marks the current photo and advances. Returns the id that was decided, or null if there was none. */
    fun decide(decision: Decision): Long? {
        val id = current ?: return null
        history.add(id to decision)
        position++
        return id
    }

    /** Steps back one photo and forgets its decision. Returns what was undone, or null if there is nothing to undo. */
    fun undo(): Pair<Long, Decision>? {
        if (history.isEmpty()) return null
        val last = history.removeAt(history.lastIndex)
        position = (position - 1).coerceAtLeast(0)
        return last
    }

    /**
     * Call after the system trash dialog is answered. When [moved] is true the trashed photos leave the
     * session and the trash queue empties; when false everything stays marked so the person can try again.
     */
    fun trashed(moved: Boolean) {
        if (!moved) return
        val gone = trashQueue.toHashSet()
        if (gone.isEmpty()) return
        val upNext = current
        ids.removeAll(gone)
        history.removeAll { it.second == Decision.TRASH }
        position = if (upNext == null) ids.size else ids.indexOf(upNext).coerceAtLeast(0)
    }
}
