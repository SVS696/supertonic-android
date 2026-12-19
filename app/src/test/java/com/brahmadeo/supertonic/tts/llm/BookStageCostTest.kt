package com.brahmadeo.supertonic.tts.llm

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class BookStageCostTest {
    private val flash = "deepseek-v4.1-flash"
    private val response = JSONObject("""{"prompt_eval_count":1000000,"eval_count":10000}""")
    private fun time(utc: String) = Instant.parse(utc).toEpochMilli()

    @Test fun weekdayPeakBoundariesAndWeekendUseRequestTimeUtc() {
        for ((instant, expected) in listOf(
            "2026-12-18T11:59:59Z" to "0.1560",
            "2026-12-18T12:00:00Z" to "0.3120",
            "2026-12-18T17:59:59Z" to "0.3120",
            "2026-12-18T18:00:00Z" to "0.1560",
            "2026-12-19T13:00:00Z" to "0.1560")) {
            val usage = BookTokenUsage()
            usage.record(response, "Локации", flash, time(instant))
            assertTrue(usage.stages().contains("до $expected USD"))
        }
    }

    @Test fun cachedDiscountIsOnlyForKnownProviderAndReportedHits() {
        val usage = BookTokenUsage()
        val timestamp = time("2026-12-18T13:00:00Z")
        usage.record(response.put("cached_tokens", 1000000), "Поиск", flash, timestamp)
        usage.record(response, "Поиск", "other", timestamp)
        usage.record(JSONObject(), "Поиск")
        usage.record(response, "Спектакль")
        val rows = usage.stages().lines()
        assertEquals(2, rows.size)
        assertEquals("Поиск: вход 2000000 · выход 20000 · ≈ 0.0180 USD · без цены: 1 · без счётчика: 1", rows[0])
        assertFalse(rows[1].contains("USD"))
        assertTrue(usage.summary().contains("вход 3000000 · выход 30000"))
    }

    @Test fun malformedHitCountDoesNotUnderestimateCost() {
        val usage = BookTokenUsage()
        usage.record(response.put("cached_tokens", 1000001), "Поиск", flash, time("2026-12-18T13:00:00Z"))
        assertTrue(usage.stages().contains("до 0.3120 USD"))
    }
}
