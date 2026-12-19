package com.brahmadeo.supertonic.tts.llm

import org.json.JSONObject
import java.util.Calendar
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.TimeZone

/** Counts reported usage only. Output includes reasoning where the provider includes it. */
internal class BookTokenUsage {
    private var input = 0L
    private var output = 0L
    private var reasoning = 0L
    private var reported = 0
    private var missing = 0

    private class Stage {
        var input = 0L
        var output = 0L
        var priced = 0
        var unknown = 0
        var missing = 0
        var nanoUsd = 0L
        var upper = false
    }
    private val byStage = linkedMapOf<String, Stage>()

    // https://ollama.com/pricing (2026-12-19): USD per million tokens, weekday peak 12–18 UTC.
    private fun peak(time: Long): Boolean {
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        utc.timeInMillis = time
        return utc.get(Calendar.DAY_OF_WEEK) in Calendar.MONDAY..Calendar.FRIDAY &&
            utc.get(Calendar.HOUR_OF_DAY) in 12..17
    }

    @Synchronized fun record(response: JSONObject, stage: String = "", ollamaCloudModel: String = "",
                             startedAt: Long = System.currentTimeMillis()) {
        val row = byStage.getOrPut(stage.ifBlank { "Прочее" }) { Stage() }
        val beforeInput = input
        val beforeOutput = output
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
            else -> { missing++; row.missing++; return }
        }
        reported++
        val sent = input - beforeInput
        val received = output - beforeOutput
        row.input += sent
        row.output += received
        val model = ollamaCloudModel.removeSuffix("-cloud").removeSuffix(":cloud")
        if (model !in setOf("deepseek-v4.1-flash", "deepseek-v4.1-flash:1214") ||
            response.isNull("prompt_eval_count") || response.isNull("eval_count")) {
            row.unknown++
            return
        }
        val cached = response.optLong("cached_tokens", -1L).takeIf { it in 0..sent }
        if (cached == null) row.upper = true
        val hits = cached ?: 0L
        row.nanoUsd += ((sent - hits) * 300 + hits * 6 + received * 1200) /
            (if (peak(startedAt)) 1 else 2)
        row.priced++
    }

    @Synchronized fun stages(): String = byStage.entries.joinToString("\n") { (name, row) ->
        buildString {
            append("$name: вход ${row.input} · выход ${row.output}")
            if (row.priced > 0) {
                val value = BigDecimal.valueOf(row.nanoUsd, 9)
                    .setScale(4, if (row.upper) RoundingMode.CEILING else RoundingMode.HALF_UP).toPlainString()
                append(if (row.upper) " · до $value USD (без скидки кэша)" else " · ≈ $value USD")
            }
            if (row.unknown > 0) append(" · без цены: ${row.unknown}")
            if (row.missing > 0) append(" · без счётчика: ${row.missing}")
        }
    }

    @Synchronized fun summary(): String {
        if (reported + missing == 0) return ""
        val data = if (reported == 0) "" else "Токены за запуск: вход $input · выход $output" +
            (if (reasoning > 0) " (из них на размышление $reasoning)" else "")
        return listOfNotNull(data.takeIf { it.isNotEmpty() },
            if (missing > 0) "Ответов без счётчика: $missing" else null).joinToString("\n")
    }
}
