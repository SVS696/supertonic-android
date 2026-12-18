package com.brahmadeo.supertonic.tts.books.prepare

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class BookRequestRetryTest {
    @Test fun previousFailureDoesNotLookLikeTheCurrentAttempt() {
        val log = mutableListOf<String>()
        val stats = BookRequestStats { log += it }
        val error = IllegalStateException("API HTTP 504: https://example.invalid/?key=secret")
        stats.start("private-model", 1, 200, "low")
        stats.failed(error)
        val frames = linkedSetOf<String>()
        var elapsed = 0L
        assertTrue(stats.awaitRetry(error, 1, {}) {
            elapsed += it
            frames += stats.status.value.lines()[1]
        })
        assertEquals(4000L, elapsed)
        assertEquals((4 downTo 1).map { "Повтор через $it с · следующая попытка 2/3" }, frames.toList())
        stats.start("private-model", 2, 200, "low")
        val current = stats.status.value
        assertTrue(current.contains("Ждём ответ: запрос №2 · попытка 2/3"))
        assertTrue(current.contains("Последняя ошибка: HTTP 504 (запрос №1)"))
        assertFalse(current.contains("1/3") || current.contains("secret"))
        assertTrue(log.contains("request=1 attempt=1 failed=HTTP 504"))
        assertTrue(log.none { "private-model" in it || "secret" in it })
        assertEquals(0L, stats.completed)
    }

    @Test fun ioRetryHasAnEightSecondSecondDelayAndNoFourthAttempt() {
        val stats = BookRequestStats()
        var elapsed = 0L
        val error = IOException()
        assertTrue(stats.awaitRetry(error, 2, {}) { elapsed += it })
        assertEquals(8000L, elapsed)
        assertFalse(stats.awaitRetry(error, 3, {}) { fail() })
        assertFalse(stats.awaitRetry(IllegalStateException("API HTTP 402"), 1, {}) { fail() })
    }

    @Test fun stopBeforeDuringAndAtEndOfDelayPreventsRetry() {
        for (stopAt in listOf(0L, 250L, 4000L)) {
            var elapsed = 0L
            val stats = BookRequestStats()
            val failure = runCatching {
                stats.awaitRetry(IOException(), 1, { if (elapsed >= stopAt) throw CancellationException() }) {
                    elapsed += it
                }
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertEquals(stopAt, elapsed)
        }
    }
}
