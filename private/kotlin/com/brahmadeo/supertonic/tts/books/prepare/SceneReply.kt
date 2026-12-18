package com.brahmadeo.supertonic.tts.books.prepare

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.CancellationException

/** Normalize only complete scene answers. Never invent missing scenes, quotes or a truncated tail. */
internal object SceneReply {
    class Problem(val reason: String) : IllegalArgumentException(reason)
    class Rejected(val reason: String) : CancellationException(reason)

    /** Network-only reminder. The static prompt, slot key and existing migration index stay unchanged. */
    fun prompt(original: String, slot: SceneBatchCache.Slot, correction: String?): String = buildString {
        append(original)
        append("\nВерни один объект JSON без разметки Markdown и пояснений. ")
        append("Нужен непустой массив scenes. У каждой сцены обязательны from, place, sound. ")
        append("В этом пакете допустимы только номера ${slot.first}–${slot.last} для from и at. ")
        append("Нумерация как в тексте. Не копируй значения из образца. ")
        if (correction != null) append("Исправь ошибку предыдущей попытки: $correction. ")
        append("Первый элемент scenes должен начинаться с \"from\":${slot.first}.")
    }

    internal fun document(raw: String): JSONObject {
        val text = raw.trim().removePrefix("\uFEFF").trim()
        val start = text.indexOfAny(charArrayOf('{', '['))
        if (start < 0) throw Problem("нет объекта JSON")
        val end = text.lastIndexOf(if (text[start] == '{') '}' else ']')
        if (end < start) throw Problem("ответ JSON оборван")
        if (text.substring(end + 1).any { it in "[]{}" }) throw Problem("лишние данные после JSON")
        try {
            val parser = JSONTokener(text.substring(start, end + 1))
            val value = parser.nextValue()
            if (parser.nextClean() != '\u0000') throw Problem("несколько значений JSON")
            return when (value) {
                is JSONObject -> value
                is JSONArray -> JSONObject().put("scenes", value)
                else -> throw Problem("нет объекта JSON")
            }
        } catch (_: org.json.JSONException) {
            throw Problem("ошибка синтаксиса JSON")
        }
    }

    // A real response can contain "at:" instead of "at". Do not rewrite values or guess synonyms.
    private fun fixKey(row: JSONObject, field: String) {
        if (!row.has(field) && row.has("$field:")) row.put(field, row.remove("$field:"))
    }

    fun repairEventKeys(events: JSONArray): JSONArray {
        for (i in 0 until events.length()) events.optJSONObject(i)?.let { fixKey(it, "at") }
        return events
    }

    private fun number(row: JSONObject, field: String): Int {
        fixKey(row, field)
        val n = when (val v = row.opt(field)) {
            is Int -> v
            is Long -> v.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
        return n ?: throw Problem("поле $field должно быть целым числом")
    }

    fun normalize(raw: String, slot: SceneBatchCache.Slot): String {
        val root = document(raw)
        for (field in listOf("scenes", "events", "tension")) fixKey(root, field)
        val scenes = root.optJSONArray("scenes") ?: throw Problem("нет массива scenes")
        if (scenes.length() == 0) throw Problem("пустой массив scenes")
        val rows = (0 until scenes.length()).map { i ->
            val row = scenes.optJSONObject(i) ?: throw Problem("scenes[$i] не объект")
            for (field in listOf("place","sound")) {
                fixKey(row, field)
                if (!row.has(field) || (!row.isNull(field) && row.opt(field) !is String))
                    throw Problem("scenes[$i]: нужно поле $field (строка или null)")
            }
            row
        }
        val first = number(rows.first(), "from")
        val size = slot.last - slot.first + 1
        // Disjoint numbering only. A 0/1 start followed by absolute references is not a relative batch.
        val offset = when {
            first == slot.first -> 0
            first in 0..1 && first + size - 1 < slot.first -> slot.first - first
            else -> throw Problem("первый from = $first, нужен ${slot.first}")
        }
        val range = (slot.first - offset)..(slot.last - offset)
        for ((i, row) in rows.withIndex()) {
            val n = number(row, "from")
            if (n !in range) throw Problem("scenes[$i].from = $n вне диапазона ${slot.first}–${slot.last}")
            row.put("from", n + offset)
        }
        for ((key, field) in listOf("events" to "at", "tension" to "from")) {
            if (!root.has(key)) continue
            val array = root.optJSONArray(key) ?: throw Problem("$key должен быть массивом")
            val valid = JSONArray()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val n = try { number(obj, field) } catch (_: Problem) { continue }
                if (n !in range) {
                    if ((offset != 0 && n in slot.first..slot.last) ||
                        (offset == 0 && slot.first > size && n in 1..size))
                        throw Problem("смешаны номера абзацев в $key")
                    continue // A bad optional event must not force another paid request for the entire scene.
                }
                valid.put(obj.put(field, n + offset))
            }
            root.put(key, valid)
        }
        return root.toString()
    }
}
