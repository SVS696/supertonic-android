package com.brahmadeo.supertonic.tts.books.prepare

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Отказ облака (лимит, кончились средства, сеть, 5xx) ставит подготовку на паузу; неверный ключ и «ответ не уместился» — нет. */
class BookPreparationPauseTest {
    @Test fun limitsAndNetworkPause() {
        assertTrue(BookPreparation.outage(IllegalArgumentException("API HTTP 429: лимит запросов; повторите позже")))
        assertTrue(BookPreparation.outage(IllegalArgumentException("API HTTP 402: на счёте этого сервера закончились средства")))
        assertTrue(BookPreparation.outage(IllegalStateException("API HTTP 503")))
        assertTrue(BookPreparation.outage(java.net.SocketTimeoutException("timeout")))
        assertTrue(BookPreparation.outage(IllegalStateException("LLM превышен лимит запроса")))
    }

    @Test fun keyAndBookErrorsDoNotPause() {
        assertFalse(BookPreparation.outage(IllegalArgumentException("API HTTP 401: сервер отказал в доступе")))
        assertFalse(BookPreparation.outage(IllegalArgumentException("API HTTP 400")))
        assertFalse(BookPreparation.outage(IllegalStateException("LLM вернула ответ не в формате JSON")))
    }

    @Test fun aPauseIsACancellationSoBatchesDoNotSwallowIt() {
        val p = BookPreparation.pauseOr(IllegalArgumentException("API HTTP 429: лимит запросов"))
        assertTrue(p is java.util.concurrent.CancellationException)
        assertTrue(p is BookPreparation.CloudPause)
    }

    private val scene = """{"scenes":[{"from":1,"place":"гостиная","sound":"quiet room tone"}]}"""
    private val paragraphs = listOf(EpubBook.Paragraph(0, "Пётр закрыл дверь и медленно подошёл к окну. ".repeat(3)))

    @Test fun fillAndDramaKeepTheOriginalPauseAndReportBatch() {
        for (step in listOf("абзацы без событий", "спектакль", "спектакль · проверка")) {
            val pause = BookPreparation.pauseOr(IllegalArgumentException("API HTTP 402"))
            var progress = ""
            val failure = runCatching {
                SceneMarking.mark(paragraphs, { scene }, density = 4,
                    fill = { if (step == "абзацы без событий") throw pause else """{"events":[]}""" },
                    drama = {
                        if (step == "спектакль") throw pause
                        """{"events":[{"at":1,"quote":"закрыл дверь","kind":"door_close","sound":"closing door"}]}"""
                    },
                    dramaCheck = { throw pause },
                    eventProgress = { stage, done, all -> progress = "$stage $done/$all" })
            }.exceptionOrNull()
            org.junit.Assert.assertEquals("$step 0/1", progress)
            org.junit.Assert.assertSame(pause, failure)
        }
    }

    @Test fun requestStatsSeparateRetriesAndCacheAndDoNotPrintSecrets() {
        val stats = BookRequestStats()
        stats.start("Gemini", 1, 200, "none")
        stats.failed(IllegalStateException("API HTTP 429: https://test.invalid/?key=secret"))
        stats.start("Gemini", 2, 200, "none")
        stats.accepted()
        stats.cached()
        val message = stats.status.value
        assertTrue(message.contains("запросов 2") && message.contains("из кэша 1"))
        assertTrue(message.contains("HTTP 429"))
        assertFalse(message.contains("secret"))
        stats.reset()
        assertTrue(stats.status.value.isEmpty())
    }

    @Test fun reasoningUsesActualRequestAndCustomModelOverride() {
        val config = com.brahmadeo.supertonic.tts.llm.LlmConfig(geminiModel = "gemini-3-pro", customModel = "test@xhigh")
        val source = BookPreparation.Source(config, true)
        org.junit.Assert.assertEquals("thinkingLevel=LOW", source.reasoningFor("gemini", false))
        org.junit.Assert.assertEquals("thinkingLevel=HIGH", source.reasoningFor("gemini", true))
        org.junit.Assert.assertEquals("xhigh", source.reasoningFor("custom", false))
        org.junit.Assert.assertEquals("xhigh", source.reasoningFor("custom", true))
    }
}
