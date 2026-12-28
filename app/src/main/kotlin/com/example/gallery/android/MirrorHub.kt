package com.example.gallery.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.gallery.server.MirrorFrame
import com.example.gallery.server.MirrorProvider

/** Holds the newest screen picture and wakes every waiting browser stream when a new one arrives. */
object MirrorHub : MirrorProvider {
    private val lock = Object()
    private var frame: MirrorFrame? = null
    private var counter = 0L

    /** Compose reads this to show "Start" or "Stop" on the phone. */
    var active by mutableStateOf(false)
        private set

    @Volatile private var running = false

    fun start() {
        synchronized(lock) {
            frame = null
            running = true
            lock.notifyAll()
        }
        active = true
    }

    fun stop() {
        synchronized(lock) {
            running = false
            frame = null
            lock.notifyAll()
        }
        active = false
        MirrorControl.onMirrorStopped() // computer control ends with the mirror
    }

    fun publish(jpeg: ByteArray) {
        synchronized(lock) {
            if (!running) return
            counter++
            frame = MirrorFrame(counter, jpeg)
            lock.notifyAll()
        }
    }

    override fun isActive(): Boolean = running

    override fun nextFrame(afterSeq: Long, timeoutMs: Long): MirrorFrame? {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        synchronized(lock) {
            while (running) {
                frame?.let { if (it.seq > afterSeq) return it }
                val leftMs = (end - System.nanoTime()) / 1_000_000
                if (leftMs <= 0) return null
                lock.wait(leftMs)
            }
        }
        return null
    }
}
