package com.example.gallery.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeClock(var t: Long = 1_000_000L) {
    fun now(): Long = t
    fun advance(ms: Long) { t += ms }
}

private class RecordingPrompter : UnlockPrompter {
    val asked = ArrayList<String>()
    override fun unlockRequested(requestId: String) { asked += requestId }
}

class IdleLockTest {
    private val clock = FakeClock()
    private val prompter = RecordingPrompter()
    private var on = true
    private var timeout = 5 * 60_000L
    private var counter = 0
    private val lock = IdleLock(
        now = clock::now,
        enabled = { on },
        timeoutMs = { timeout },
        prompter = prompter,
        newId = { "id${++counter}" },
    )

    private fun fresh(): String = lock.open(null).sid

    @Test
    fun `a session stays open while there is activity`() {
        val sid = fresh()
        repeat(10) {
            clock.advance(60_000)
            lock.activity(sid)
            assertFalse(lock.resolve(sid).locked)
        }
    }

    @Test
    fun `locks after the timeout with no activity`() {
        val sid = fresh()
        clock.advance(5 * 60_000 - 1)
        assertFalse(lock.resolve(sid).locked)
        clock.advance(1)
        assertTrue(lock.resolve(sid).locked)
    }

    @Test
    fun `activity cannot revive a locked session`() {
        val sid = fresh()
        clock.advance(6 * 60_000)
        assertTrue(lock.resolve(sid).locked)
        lock.activity(sid)
        assertTrue(lock.resolve(sid).locked)
    }

    @Test
    fun `the page reporting idle locks at once`() {
        val sid = fresh()
        lock.idle(sid)
        assertTrue(lock.resolve(sid).locked)
    }

    @Test
    fun `the timeout setting is honoured`() {
        timeout = 60_000
        val sid = fresh()
        clock.advance(61_000)
        assertTrue(lock.resolve(sid).locked)
    }

    @Test
    fun `unknown or missing session ids get a new locked session`() {
        val a = lock.resolve(null)
        assertTrue(a.locked)
        assertTrue(a.created)
        val b = lock.resolve("not-issued-by-us")
        assertTrue(b.locked)
        assertNotEquals("not-issued-by-us", b.sid)
        // the new session is remembered and stays locked
        val again = lock.resolve(a.sid)
        assertFalse(again.created)
        assertTrue(again.locked)
    }

    @Test
    fun `revisiting the link keeps the browsers own state`() {
        val sid = fresh()
        lock.idle(sid)
        val back = lock.open(sid)
        assertEquals(sid, back.sid)
        assertTrue(back.locked)
    }

    @Test
    fun `switched off nothing locks, and switching on again restarts the clocks`() {
        val sid = fresh()
        on = false
        assertFalse(lock.isEnabled())
        clock.advance(60 * 60_000)
        on = true
        assertTrue(lock.isEnabled())
        assertFalse(lock.resolve(sid).locked)
    }

    @Test
    fun `approve unlocks the asking session`() {
        val sid = fresh()
        lock.idle(sid)
        val out = lock.requestUnlock(sid)
        val id = out.requestId!!
        assertEquals(listOf(id), prompter.asked)
        assertEquals(UnlockStatus.PENDING, lock.status(sid, id))
        assertTrue(lock.approve(id))
        assertEquals(UnlockStatus.APPROVED, lock.status(sid, id))
        assertFalse(lock.resolve(sid).locked)
        // fresh clock after approval
        clock.advance(4 * 60_000)
        assertFalse(lock.resolve(sid).locked)
    }

    @Test
    fun `deny keeps it locked and allows a new request`() {
        val sid = fresh()
        lock.idle(sid)
        val id = lock.requestUnlock(sid).requestId!!
        assertTrue(lock.deny(id))
        assertEquals(UnlockStatus.DENIED, lock.status(sid, id))
        assertTrue(lock.resolve(sid).locked)
        assertFalse(lock.approve(id)) // a denied request cannot be approved afterwards
        assertTrue(lock.resolve(sid).locked)
        clock.advance(5_000)
        assertNotNull(lock.requestUnlock(sid).requestId)
    }

    @Test
    fun `requests expire after two minutes`() {
        val sid = fresh()
        lock.idle(sid)
        val id = lock.requestUnlock(sid).requestId!!
        clock.advance(2 * 60_000 - 1)
        assertEquals(UnlockStatus.PENDING, lock.status(sid, id))
        clock.advance(1)
        assertEquals(UnlockStatus.EXPIRED, lock.status(sid, id))
        assertFalse(lock.approve(id))
        assertTrue(lock.resolve(sid).locked)
        assertFalse(lock.isPending(id))
    }

    @Test
    fun `a request is bound to the session that asked`() {
        val a = fresh()
        val b = fresh()
        lock.idle(a)
        lock.idle(b)
        val idA = lock.requestUnlock(a).requestId!!
        // b cannot see or poll a's request
        assertNull(lock.status(b, idA))
        // approving a's request unlocks a and leaves b locked
        assertTrue(lock.approve(idA))
        assertFalse(lock.resolve(a).locked)
        assertTrue(lock.resolve(b).locked)
    }

    @Test
    fun `an unlocked session cannot ask to be unlocked`() {
        val sid = fresh()
        assertEquals("not_locked", lock.requestUnlock(sid).error)
        assertTrue(prompter.asked.isEmpty())
    }

    @Test
    fun `asking twice reuses the pending request and does not spam the phone`() {
        val sid = fresh()
        lock.idle(sid)
        val first = lock.requestUnlock(sid).requestId
        val second = lock.requestUnlock(sid).requestId
        assertEquals(first, second)
        assertEquals(1, prompter.asked.size)
    }

    @Test
    fun `a quick retry after a denial is refused`() {
        val sid = fresh()
        lock.idle(sid)
        lock.deny(lock.requestUnlock(sid).requestId!!)
        assertEquals("too_soon", lock.requestUnlock(sid).error)
    }

    @Test
    fun `unknown request ids are rejected`() {
        val sid = fresh()
        assertNull(lock.status(sid, "nope"))
        assertFalse(lock.approve("nope"))
        assertFalse(lock.deny("nope"))
    }
}
