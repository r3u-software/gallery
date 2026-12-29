package com.example.gallery.server

import java.io.InputStream

/**
 * Turns a [MirrorProvider]'s pictures into a multipart/x-mixed-replace (motion JPEG) body, which a browser
 * draws in a plain <img>. Blocks inside read() until the next picture is ready, and ends when mirroring stops.
 */
class MjpegInputStream(
    private val source: MirrorProvider,
    /** Return false to end the stream (the browser got locked). */
    private val keepGoing: () -> Boolean = { true },
) : InputStream() {
    private var buf = ByteArray(0)
    private var pos = 0
    private var seq = 0L
    private var closed = false

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xff
    }

    override fun read(out: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (pos >= buf.size) {
            if (closed || !fill()) return -1
        }
        val n = minOf(len, buf.size - pos)
        System.arraycopy(buf, pos, out, off, n)
        pos += n
        return n
    }

    private fun fill(): Boolean {
        while (!closed) {
            if (!source.isActive() || !keepGoing()) {
                closed = true
                return false
            }
            val frame = source.nextFrame(seq, WAIT_MS) ?: continue
            seq = frame.seq
            val head = "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.jpeg.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
            buf = head + frame.jpeg + "\r\n".toByteArray(Charsets.US_ASCII)
            pos = 0
            return true
        }
        return false
    }

    override fun close() {
        closed = true
    }

    private companion object {
        const val WAIT_MS = 1000L
    }
}
