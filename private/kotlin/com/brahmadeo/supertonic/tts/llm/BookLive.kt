package com.brahmadeo.supertonic.tts.llm

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** Metadata for the currently pending book request. Never retain prompts or credentials in UI state. */
internal data class BookLiveStatus(
    val phase: String, val seconds: Int = 0, val timeout: Int = 0,
    val quiet: Int = 0, val events: Int = 0, val chars: Int = 0,
    val done: Int = 0, val total: Int = 0, val unit: String = "ID"
) {
    val progress: String get() = if (total > 0) "$unit: $done из $total · ${100L * done / total}%"
        else "Ответ: $chars зн."
    val notification: String get() = if (timeout == 0) phase else "$phase · $progress · ${seconds} с"
    val detail: String get() = "Запрос: $seconds из $timeout с · событий: $events · без событий: $quiet с"

    companion object {
        fun parse(snapshot: JSONObject, model: String, inputChars: Int, id: String?): Pair<String, BookLiveStatus>? {
            // The bridge admits one POST at a time. Ignore unrelated traffic and never switch IDs mid-request.
            val row = snapshot.optJSONObject("active") ?: return null
            val key = row.optString("id")
            if (key.isBlank() || (id != null && id != key) || row.optString("model") != model ||
                row.optInt("chars", -1) != inputChars) return null
            val phase = row.optString("phase").take(64).filterNot { it.isISOControl() }
            val timeout = row.optInt("timeout", 0)
            if (timeout <= 0 || phase.isBlank()) return null
            val done = row.optInt("done", -1)
            val total = row.optInt("total", 0).takeIf { it > 0 && done in 0..it } ?: 0
            val unit = when (row.optString("stage")) {
                "Состав персонажей" -> "Кандидаты"
                "Разметка реплик" -> "Абзацы"
                else -> "ID"
            }
            return key to BookLiveStatus(phase, row.optInt("seconds").coerceAtLeast(0), timeout,
                row.optInt("quiet_seconds").coerceAtLeast(0), row.optInt("events").coerceAtLeast(0),
                row.optInt("answer_chars").coerceAtLeast(0), if (total > 0) done else 0, total, unit)
        }
    }
}

internal object BookLive {
    private val current = MutableStateFlow<BookLiveStatus?>(null)
    val status = current.asStateFlow()

    // Scoped to the blocking call, not the Activity. Cancelling the poller never retries or cancels the POST.
    fun <T> during(model: String, inputChars: Int, read: () -> JSONObject, request: () -> T): T {
        val poll = CoroutineScope(Dispatchers.IO).launch {
            var id: String? = null
            var misses = 0
            delay(450)
            while (isActive) {
                val match = runCatching { BookLiveStatus.parse(read(), model, inputChars, id) }.getOrNull()
                synchronized(current) {
                    if (isActive) {
                        if (match != null) {
                            id = match.first
                            misses = 0
                            current.value = match.second
                        } else if (++misses >= 2) {
                            current.value = BookLiveStatus("Нет данных монитора. Ждём ответ LLM")
                        }
                    }
                }
                delay(2000)
            }
        }
        try {
            return request()
        } finally {
            poll.cancel()
            synchronized(current) { current.value = null }
        }
    }
}
