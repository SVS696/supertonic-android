package com.brahmadeo.supertonic.tts.books.prepare

/** One service run, measured with elapsedRealtime, not the wall clock or UI timer. */
internal class PreparationGuard(private val started: Long, private val minutes: Int) {
    companion object {
        const val LIMIT_KEY = "book_limit_minutes"
        const val GLINER_KEY = "book_use_gliner"
        const val STALL_MINUTES = 15
        const val MINUTE = 60_000L
        fun parseMinutes(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it >= 0 }
    }

    // Do not include elapsed time, notification refreshes or the timestamp of a repeated callback.
    data class Progress(val stage: String, val done: Int, val sounds: String, val responses: Long, val modelEvents: Long = 0, val calls: Int = 0)
    enum class Stop { LIMIT, STALLED }
    private var last: Progress? = null
    private var advanced = started

    fun check(now: Long, progress: Progress): Stop? {
        if (minutes > 0 && now - started >= minutes * MINUTE) return Stop.LIMIT
        if (last != progress) {
            last = progress
            advanced = now
        }
        return if (now - advanced >= STALL_MINUTES * MINUTE) Stop.STALLED else null
    }
}
