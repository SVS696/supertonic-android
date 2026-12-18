package com.brahmadeo.supertonic.tts.llm

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BookLiveTest {
    private val model = "codex/gpt-6-luna@xhigh"
    private fun sample() = JSONObject("""{"active":{"id":"a","model":"$model","stage":"Состав персонажей",
        "phase":"Формирование ответа","chars":90656,"events":632,"answer_chars":1939,
        "seconds":70.9,"timeout":590,"quiet_seconds":0.2,"done":28,"total":200}}""")

    @Test fun liveCountIsForCurrentResponse() {
        val live = BookLiveStatus.parse(sample(), model, 90656, null)!!.second
        assertEquals("Кандидаты: 28 из 200 · 14%", live.progress)
        assertEquals(1939, live.chars)
        assertEquals(632, live.events)
        assertTrue(live.notification.contains("14%"))
    }
    @Test fun unrelatedJobsAndHistoryAreNeverDisplayed() {
        assertNull(BookLiveStatus.parse(sample(), model, 1, null))
        assertNull(BookLiveStatus.parse(sample(), "other", 90656, null))
        assertNull(BookLiveStatus.parse(sample(), model, 90656, "stale"))
        assertNull(BookLiveStatus.parse(JSONObject("""{"active":null,"recent":[]}"""), model, 90656, null))
    }
    @Test fun unknownTotalOrInvalidBoundsNeverShowPercent() {
        val json = sample()
        for (total in listOf(JSONObject.NULL, 0, 27)) {
            json.getJSONObject("active").put("total", total)
            val live = BookLiveStatus.parse(json, model, 90656, "a")!!.second
            assertEquals(0, live.total)
            assertFalse(live.notification.contains("%"))
        }
    }
    @Test fun monitorFailureCannotRepeatOrFailTheModelRequest() {
        val observed = CountDownLatch(1)
        var calls = 0
        val answer = BookLive.during(model, 90656, {
            observed.countDown()
            error("status offline")
        }) {
            calls++
            assertTrue(observed.await(5, TimeUnit.SECONDS))
            "ok"
        }
        assertEquals(1, calls)
        assertEquals("ok", answer)
        assertNull(BookLive.status.value)
    }
    @Test fun onlyPendingRequestCanPublish() {
        val answer = BookLive.during(model, 90656, { sample() }) {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (BookLive.status.value == null && System.nanoTime() < end) Thread.sleep(25)
            BookLive.status.value
        }
        assertEquals(28, answer?.done)
        assertNull(BookLive.status.value)
    }
}
