package com.example.gallery.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSessionTest {
    @Test
    fun decidingMovesThroughThePhotosInOrder() {
        val s = ReviewSession(listOf(1, 2, 3))
        assertEquals(1L, s.current)
        assertEquals(2L, s.upcoming)
        assertEquals(1L, s.decide(Decision.TRASH))
        assertEquals(2L, s.decide(Decision.KEEP))
        assertEquals(3L, s.current)
        assertEquals(listOf(1L), s.trashQueue)
        assertEquals(1, s.keptCount)
        assertFalse(s.isDone)
        s.decide(Decision.KEEP)
        assertTrue(s.isDone)
        assertNull(s.decide(Decision.TRASH))
    }

    @Test
    fun undoStepsBackAndForgetsTheDecision() {
        val s = ReviewSession(listOf(1, 2, 3))
        assertNull(s.undo())
        s.decide(Decision.TRASH)
        s.decide(Decision.KEEP)
        assertEquals(2L to Decision.KEEP, s.undo())
        assertEquals(2L, s.current)
        assertEquals(0, s.keptCount)
        assertEquals(1L to Decision.TRASH, s.undo())
        assertEquals(1L, s.current)
        assertTrue(s.trashQueue.isEmpty())
        assertFalse(s.canUndo)
    }

    @Test
    fun trashedRemovesMarkedPhotosAndKeepsTheRestInPlace() {
        val s = ReviewSession(listOf(1, 2, 3, 4, 5))
        s.decide(Decision.TRASH) // 1
        s.decide(Decision.KEEP) // 2
        s.decide(Decision.TRASH) // 3
        assertEquals(listOf(1L, 3L), s.trashQueue)

        s.trashed(moved = true)

        assertTrue(s.trashQueue.isEmpty())
        assertEquals(3, s.total)
        assertEquals(4L, s.current)
        assertEquals(1, s.position) // only the kept photo (2) is behind us
        assertEquals(1, s.keptCount)
        assertEquals(2L to Decision.KEEP, s.undo())
        assertEquals(2L, s.current)
    }

    @Test
    fun trashedWithFalseKeepsEverythingMarked() {
        val s = ReviewSession(listOf(1, 2))
        s.decide(Decision.TRASH)
        s.trashed(moved = false)
        assertEquals(listOf(1L), s.trashQueue)
        assertEquals(2, s.total)
        assertEquals(2L, s.current)
    }

    @Test
    fun trashedAtTheEndLeavesNothingToShow() {
        val s = ReviewSession(listOf(1, 2))
        s.decide(Decision.TRASH)
        s.decide(Decision.TRASH)
        assertTrue(s.isDone)
        s.trashed(moved = true)
        assertEquals(0, s.total)
        assertTrue(s.isDone)
        assertNull(s.current)
    }
}
