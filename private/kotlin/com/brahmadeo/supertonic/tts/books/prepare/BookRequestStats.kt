package com.brahmadeo.supertonic.tts.books.prepare

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One sequential book worker. Do not retain prompts, responses, URLs or provider error messages. */
internal class BookRequestStats(private val log: (String) -> Unit = {}) {
    companion object { const val MAX_ATTEMPTS = 3 }

    private var attemptNumber = 0
    private val current = MutableStateFlow("")
    val status = current.asStateFlow()
    @Volatile var completed = 0L
        private set
    @Volatile private var sent = 0
    val started get() = sent
    private var hits = 0
    private var inputChars = 0L
    private var lastFailure = ""
    private var active = ""

    fun reset() {
        completed = 0L
        sent = 0; attemptNumber = 0; hits = 0; inputChars = 0; lastFailure = ""; active = ""
        current.value = ""
    }

    private fun show(detail: String) {
        current.value = "Состав и разметка: запросов $sent · из кэша $hits · записано ${completed - hits} · знаков на входе $inputChars\n$detail$lastFailure"
    }

    fun cached() {
        completed++
        hits++
        show("Готовый ответ из кэша")
    }

    fun start(model: String, attempt: Int, chars: Int, reasoning: String) {
        sent++; inputChars += chars
        attemptNumber = attempt
        active = "запрос №$sent · попытка $attempt/$MAX_ATTEMPTS · $model · $chars зн. · рассуждение: $reasoning"
        show("Ждём ответ: $active")
        log("request=$sent attempt=$attempt start")
    }

    fun accepted(corrected: Boolean = false) {
        if (corrected && attemptNumber > 1)
            lastFailure = "\nИсправлено повторной попыткой: №${sent - 1} → №$sent"
        completed++
        show("Ответ принят: $active")
    }

    fun failed(error: Throwable?) {
        val reason = when (error) {
            null -> "неполный или неверный JSON"
            is SceneReply.Problem -> error.reason
            else -> Regex("^API (HTTP [0-9]{3})").find(error.message.orEmpty())?.groupValues?.get(1)
                ?: error.javaClass.simpleName
        }
        lastFailure = "\nПоследняя ошибка: $reason (запрос №$sent)"
        show("Ответ не принят: $active")
        log("request=$sent attempt=$attemptNumber failed=$reason")
    }

    /** Both the cast and the scene/role requests back off for 4 s, then 8 s. */
    fun awaitRetry(error: Exception, attempt: Int, check: () -> Unit,
                   sleep: (Long) -> Unit = { Thread.sleep(it) }): Boolean {
        check()
        if (attempt >= MAX_ATTEMPTS) return false
        val message = error.message.orEmpty()
        if (error !is java.io.IOException && !message.startsWith("LLM превышен лимит запроса") &&
            !Regex("^API HTTP (429|5[0-9]{2})\\b").containsMatchIn(message)) return false
        val seconds = 4 * attempt
        log("request=$sent retry=${attempt + 1} delay=${seconds}s")
        for (left in seconds downTo 1) {
            show("Повтор через $left с · следующая попытка ${attempt + 1}/$MAX_ATTEMPTS")
            repeat(4) {
                check()
                sleep(250L)
            }
        }
        check()
        return true
    }
}
