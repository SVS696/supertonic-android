package com.brahmadeo.supertonic.tts.books.prepare

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One sequential book worker. Do not retain prompts, responses, URLs or provider error messages. */
internal class BookRequestStats {
    private val current = MutableStateFlow("")
    val status = current.asStateFlow()
    @Volatile var completed = 0L
        private set
    private var sent = 0
    private var hits = 0
    private var inputChars = 0L
    private var lastFailure = ""
    private var active = ""

    fun reset() {
        completed = 0L
        sent = 0; hits = 0; inputChars = 0; lastFailure = ""; active = ""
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
        active = "$model · попытка $attempt/3 · $chars зн. · запрошено рассуждение: $reasoning"
        show("Ожидание: $active")
    }

    fun accepted() {
        completed++
        show("Ответ принят: $active")
    }

    fun failed(error: Throwable?) {
        val reason = when (error) {
            null -> "неполный или неверный JSON"
            else -> Regex("^API (HTTP [0-9]{3})").find(error.message.orEmpty())?.groupValues?.get(1)
                ?: error.javaClass.simpleName
        }
        lastFailure = "\nПоследняя ошибка: $reason · $active"
        show("Ответ не принят")
    }
}
