package com.brahmadeo.supertonic.tts.llm

import org.json.JSONObject

/** Counts reported usage only. Output includes reasoning where the provider includes it. */
internal class BookTokenUsage {
    private var input = 0L
    private var output = 0L
    private var reasoning = 0L
    private var reported = 0
    private var missing = 0

    @Synchronized fun record(response: JSONObject) {
        val gemini = response.optJSONObject("usageMetadata")
        val chat = response.optJSONObject("usage")
        when {
            gemini != null -> {
                input += gemini.optLong("promptTokenCount")
                val thought = gemini.optLong("thoughtsTokenCount")
                reasoning += thought
                output += gemini.optLong("candidatesTokenCount") + thought
            }
            chat != null -> {
                input += chat.optLong("prompt_tokens")
                output += chat.optLong("completion_tokens")
                reasoning += chat.optJSONObject("completion_tokens_details")?.optLong("reasoning_tokens") ?: 0L
            }
            response.has("eval_count") -> {
                input += response.optLong("prompt_eval_count")
                output += response.optLong("eval_count")
            }
            else -> { missing++; return }
        }
        reported++
    }

    @Synchronized fun summary(): String {
        if (reported + missing == 0) return ""
        val data = if (reported == 0) "" else "Токены за запуск: вход $input · выход $output" +
            (if (reasoning > 0) " (из них на размышление $reasoning)" else "")
        return listOfNotNull(data.takeIf { it.isNotEmpty() },
            if (missing > 0) "Ответов без счётчика: $missing" else null).joinToString("\n")
    }
}
