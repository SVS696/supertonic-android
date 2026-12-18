package com.brahmadeo.supertonic.tts.books.prepare

import org.junit.Assert.*
import org.junit.Test
import com.brahmadeo.supertonic.tts.books.prepare.PreparationGuard.Companion.MINUTE
import com.brahmadeo.supertonic.tts.books.prepare.PreparationGuard.Stop

class PreparationGuardTest {
    private val initial = PreparationGuard.Progress("Персонажи", 0, "", 0)

    @Test fun zeroIsUnlimitedAndInvalidInputIsNotZero() {
        assertEquals(0, PreparationGuard.parseMinutes("0"))
        assertEquals(125, PreparationGuard.parseMinutes("125"))
        for (invalid in listOf("", "-5", "1.5", "2147483648", "one")) {
            assertNull(PreparationGuard.parseMinutes(invalid))
        }
        val guard = PreparationGuard(0, 0)
        for (n in 0..360) assertNull(guard.check(n * MINUTE, initial.copy(done = n)))
    }

    @Test fun deadlineIsPerRunEvenWhileMakingProgress() {
        val guard = PreparationGuard(5000, 90)
        for (n in 0..89) assertNull(guard.check(5000 + n * MINUTE, initial.copy(done = n)))
        assertEquals(Stop.LIMIT, guard.check(5000 + 90 * MINUTE, initial.copy(done = 90)))
        assertNull(PreparationGuard(0, Int.MAX_VALUE).check(1, initial))
    }

    @Test fun realModelEventsPreventBookStallButNotConfiguredLimit() {
        val guard = PreparationGuard(0, 0)
        val limited = PreparationGuard(0, 30)
        for (i in 0L..30L) {
            val p = initial.copy(modelEvents = i)
            assertNull(guard.check(i * MINUTE, p))
            assertEquals(if (i == 30L) Stop.LIMIT else null, limited.check(i * MINUTE, p))
        }
        assertEquals(Stop.STALLED, guard.check(45 * MINUTE, initial.copy(modelEvents = 30)))
    }

    @Test fun allThreeIdleWindowsCanFinishBeforeTheBookStallGuard() {
        val guard = PreparationGuard(0, 0)
        for (t in 0L..1002L) {
            val call = when { t < 334 -> 1; t < 672 -> 2; else -> 3 }
            assertNull(guard.check(t * 1000, initial.copy(calls = call)))
        }
    }

    @Test fun identicalCallbacksCannotHideAStall() {
        for (minutes in listOf(0, 90)) {
            val guard = PreparationGuard(0, minutes)
            for (n in 0..14) assertNull(guard.check(n * MINUTE, initial.copy()))
            assertEquals(Stop.STALLED, guard.check(15 * MINUTE, initial))
        }
    }

    @Test fun eachUsefulChangeResetsTheIdleClock() {
        val guard = PreparationGuard(0, 0)
        val audio = initial.copy(stage = "Сцены", done = 1, sounds = "3 из 10", responses = 1)
        listOf(initial, initial.copy(done = 1), audio.copy(sounds = "", responses = 0),
            audio.copy(sounds = ""), audio).forEachIndexed { index, p ->
            assertNull(guard.check(index * 14 * MINUTE, p))
        }
        assertEquals(Stop.STALLED, guard.check(71 * MINUTE, audio))
    }

    @Test fun cancellationIsImmediateAndLimitedToOneRun() {
        val old = com.brahmadeo.supertonic.tts.llm.LlmProviders.CloudCancellation()
        val next = com.brahmadeo.supertonic.tts.llm.LlmProviders.CloudCancellation()
        old.requestStop()
        assertTrue(old.isCancelled)
        assertTrue(runCatching { old.check() }.exceptionOrNull() is java.util.concurrent.CancellationException)
        old.cancel()
        next.check()
        assertFalse(next.isCancelled)
    }

    @Test fun onlyCachedAndAcceptedRepliesCountAsCompleted() {
        val stats = BookRequestStats()
        stats.start("model", 1, 150, "low")
        stats.failed(null)
        assertEquals(0L, stats.completed)
        stats.accepted()
        stats.cached()
        assertEquals(2L, stats.completed)
        stats.reset()
        assertEquals(0L, stats.completed)
    }
}
