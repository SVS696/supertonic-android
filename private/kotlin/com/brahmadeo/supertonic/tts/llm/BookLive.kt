package com.brahmadeo.supertonic.tts.llm

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong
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
    val detail: String get() = "Запрос: $seconds с · событий: $events · без событий: $quiet с (порог $timeout с)"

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

/** Each line is a separate frame. Only a new event on this call can extend its idle window. */
internal class CodexActivity(
    private val now: () -> Long = { SystemClock.elapsedRealtime() },
    private val onProgress: (JSONObject) -> Unit = {}
) {
    companion object {
        // Allow the bridge to deliver its own idle error (300 s) before declaring the transport silent.
        const val SILENCE_MS = 330_000
        private const val MAX_FRAME = 512 * 1024
    }

    private var requestId: String? = null
    private var events = 0L
    @Volatile private var last = now()
    fun silent() = now() - last >= SILENCE_MS

    fun read(input: InputStream, checkCancelled: () -> Unit): JSONObject {
        val frame = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            checkCancelled()
            val n = input.read(buffer)
            checkCancelled()
            if (silent()) throw SocketTimeoutException("Нет активности модели")
            if (n < 0) throw EOFException("Сервер не прислал результат")
            var start = 0
            for (i in 0 until n) {
                if (buffer[i] != 10.toByte()) continue
                require(frame.size() + i - start <= MAX_FRAME) { "Слишком большой ответ" }
                frame.write(buffer, start, i - start)
                start = i + 1
                if (frame.size() == 0) continue
                val row = JSONObject(frame.toString("UTF-8"))
                frame.reset()
                if (row.has("error")) {
                    val code = row.optJSONObject("error")?.optInt("code", 502) ?: 502
                    throw IllegalStateException("API HTTP $code" + if (code == 504) ": нет активности модели" else "")
                }
                if (row.has("choices")) return row
                val active = row.optJSONObject("active") ?: continue
                val id = active.optString("id")
                val count = active.optLong("events", 0L)
                if (id.isBlank() || (requestId != null && id != requestId) || count <= events) continue
                requestId = id
                events = count
                last = now()
                onProgress(row)
            }
            require(frame.size() + n - start <= MAX_FRAME) { "Слишком большой ответ" }
            frame.write(buffer, start, n - start)
        }
    }
}

internal object BookLive {
    private val current = MutableStateFlow<BookLiveStatus?>(null)
    val status = current.asStateFlow()
    val activity = AtomicLong()
    @Volatile private var observedAt = 0L

    // The response and its progress share the very same connection. No polling, text or keys in UI state.
    fun <T> during(model: String, inputChars: Int, now: () -> Long = { SystemClock.elapsedRealtime() },
                   request: (CodexActivity) -> T): T {
        observedAt = now()
        current.value = BookLiveStatus("Ожидание первого события модели", timeout = CodexActivity.SILENCE_MS / 1000)
        val frames = CodexActivity(now) { row ->
            activity.incrementAndGet()
            BookLiveStatus.parse(row, model, inputChars, null)?.second?.let {
                observedAt = now()
                current.value = it
            }
        }
        try {
            return request(frames)
        } finally {
            current.value = null
        }
    }

    fun elapsed(status: BookLiveStatus, tick: Long): BookLiveStatus {
        val delta = ((tick - observedAt).coerceAtLeast(0) / 1000).toInt()
        return status.copy(seconds = status.seconds + delta, quiet = status.quiet + delta)
    }
}
