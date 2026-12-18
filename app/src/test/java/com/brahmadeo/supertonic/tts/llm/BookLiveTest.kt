package com.brahmadeo.supertonic.tts.llm

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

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
    private val answer = """{"choices":[{"message":{"content":"готово"}}]}""" + "\n"

    @Test fun activityKeepsTheRequestAliveBeyondOldAbsoluteLimits() {
        var clock = 0L
        val frames = (1..15).joinToString("") { n ->
            sample().apply { getJSONObject("active").put("events", n).put("seconds", n * 100) }.toString() + "\n"
        }
        val count = BookLive.activity.get()
        BookLive.during(model, 90656, now = { clock }) { stream ->
            val result = stream.read((frames + answer).byteInputStream()) {}
            assertTrue(result.has("choices"))
            assertEquals(1500, BookLive.status.value?.seconds)
            assertEquals(15, BookLive.status.value?.events)
            assertEquals(15L, BookLive.activity.get() - count)
        }
        assertNull(BookLive.status.value)
        val lines = frames.lines().filter(String::isNotEmpty) + answer.trim()
        val timed = object : java.io.InputStream() {
            var next = 0
            override fun read(): Int = error("unused")
            override fun read(bytes: ByteArray, off: Int, len: Int): Int {
                clock += 100_000
                val data = (lines[next++] + "\n").toByteArray()
                data.copyInto(bytes, off)
                return data.size
            }
        }
        assertTrue(CodexActivity(now = { clock }).read(timed) {}.has("choices"))
        assertTrue(clock > 15 * 60_000L)
    }

    @Test fun staleOrUnrelatedFramesCannotExtendTheIdleWindow() {
        var now = 0L
        var updates = 0
        val stream = CodexActivity({ now }) { updates++ }
        val frames = listOf(sample(), sample(), sample().apply {
            getJSONObject("active").put("id", "another").put("events", 900)
        }).joinToString("\n", postfix="\n")
        stream.read((frames+answer).byteInputStream()) {}
        assertEquals(1, updates)
        now += CodexActivity.SILENCE_MS
        assertTrue(stream.silent())
    }

    @Test fun serverIdleIsRetryableAndDisconnectIsNotAValidAnswer() {
        fun read(data: String) = runCatching { CodexActivity(now = {0L}).read(data.byteInputStream()) {} }.exceptionOrNull()
        val failure = read("""{"error":{"code":504}}""" + "\n")
        assertTrue(failure?.message.orEmpty().startsWith("API HTTP 504"))
        assertTrue(read(sample().toString()+"\n") is java.io.EOFException)
        assertTrue(read(answer.trim()) is java.io.EOFException)
    }

    @Test fun cancellationClearsLiveState() {
        val result = runCatching {
            BookLive.during(model, 90656, now = {1L}) { stream ->
                stream.read(answer.byteInputStream()) { throw java.util.concurrent.CancellationException() }
            }
        }
        assertTrue(result.exceptionOrNull() is java.util.concurrent.CancellationException)
        assertNull(BookLive.status.value)
    }

    @Test fun brokenUtf8BoundariesAndManyFramesAreSafe() {
        val input = (sample().toString()+"\n").repeat(3000)+answer
        val chunks = object : java.io.ByteArrayInputStream(input.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b,off,minOf(len,37))
        }
        val result = CodexActivity(now = {0L}).read(chunks) {}
        assertEquals("готово",result.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content"))
    }
}
