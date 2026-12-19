package com.brahmadeo.supertonic.tts.books.prepare

/** Keep the old 12-paragraph boundaries. A cached group, including an empty reply, is indivisible.
 * Only contiguous misses may share a new request. This also handles a changed scale after a pause. */
internal object SoundPass {
    const val DEFAULT_SCALE = 3
    const val MAX_SCALE = 4

    // The catalog is identical in both passes. Move the complete fixed block, never book text.
    // Use this only for transport: lookup must still use the original prompt from 5.0.15.
    fun sharedPrefix(prompt: String): String {
        val start = prompt.indexOf("Виды действий: ")
        val end = prompt.indexOf('\n', start.coerceAtLeast(0))
        if (start < 0 || end < 0 || start > prompt.indexOf("Абзацы:\n")) return prompt
        return prompt.substring(start, end + 1) + prompt.removeRange(start, end + 1)
    }

    fun plan(base: List<List<Int>>, scale: Int, cached: ((List<Int>) -> Boolean)?): List<List<Int>> {
        val result = mutableListOf<List<Int>>()
        val pending = ArrayList<Int>()
        var count = 0
        fun flush() {
            if (pending.isNotEmpty()) result.add(pending.toList())
            pending.clear()
            count = 0
        }
        var i = 0
        while (i < base.size) {
            val hit = if (cached == null) null else (1..minOf(MAX_SCALE, base.size - i)).firstOrNull { width ->
                cached(base.subList(i, i + width).flatten())
            }
            if (hit != null) {
                flush()
                result.add(base.subList(i, i + hit).flatten())
                i += hit
            } else {
                pending.addAll(base[i++])
                if (++count == scale.coerceIn(1, MAX_SCALE)) flush()
            }
        }
        flush()
        return result
    }

    class Results {
        private data class Count(var replies: Int = 0, var empty: Int = 0, var found: Int = 0)
        private val counts = linkedMapOf<String, Count>()
        fun record(stage: String, offered: Int, kept: Int): String {
            val c = counts.getOrPut(stage) { Count() }
            c.replies++
            if (offered == 0) c.empty++
            c.found += kept
            return counts.entries.joinToString("\n") { (name, value) ->
                "$name: ответов ${value.replies} · пустых ${value.empty} (${100L * value.empty / value.replies}%) · событий ${value.found}"
            }
        }
    }
}
