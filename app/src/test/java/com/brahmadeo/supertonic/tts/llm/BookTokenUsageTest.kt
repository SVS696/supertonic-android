package com.brahmadeo.supertonic.tts.llm

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BookTokenUsageTest {
    @Test fun noDoubleCountingReasoning() {
        val usage = BookTokenUsage()
        assertTrue(usage.summary().isEmpty())
        usage.record(JSONObject("""{"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":3,"thoughtsTokenCount":2}}"""))
        usage.record(JSONObject("""{"usage":{"prompt_tokens":12,"completion_tokens":9,"completion_tokens_details":{"reasoning_tokens":5}}}"""))
        usage.record(JSONObject("""{"prompt_eval_count":5,"eval_count":11}"""))
        usage.record(JSONObject())
        assertEquals("Токены за запуск: вход 27 · выход 25 (из них на размышление 7)\nОтветов без счётчика: 1", usage.summary())
    }
}
