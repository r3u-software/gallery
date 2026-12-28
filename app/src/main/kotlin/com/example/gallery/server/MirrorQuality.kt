package com.example.gallery.server

/** Screen mirror presets: how big, how compressed and how often the phone sends pictures. */
enum class MirrorQuality(val key: String, val maxWidth: Int, val jpegQuality: Int, val frameGapMs: Long) {
    LOW("low", 480, 45, 160),
    BALANCED("balanced", 720, 60, 120),
    HIGH("high", 1080, 75, 80),
    ;

    companion object {
        val DEFAULT = BALANCED

        /** Null for anything but "low", "balanced" or "high". */
        fun parse(value: String?): MirrorQuality? = values().firstOrNull { it.key == value }
    }
}
