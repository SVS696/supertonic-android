package com.brahmadeo.supertonic.tts.books.prepare

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.json.JSONObject

/** The parent directory is scoped to the source file SHA. Model-generated context is for the
 * network only: filling a gap must not invalidate previously paid batches later in the book. */
internal class SceneBatchCache(
    private val dir: File, system: String, density: Int, crowd: Boolean,
    private val hit: () -> Unit,
    private val fetch: (String, Slot) -> String
) {
    class Invalid : CancellationException("Индекс локаций не соответствует кэшу или настройкам")
    companion object {
        const val INDEX = "scene-index-v2.json"
        private val hex = Regex("[0-9a-f]{64}")
        fun digest(bytes: ByteArray): String {
            val alphabet = "0123456789abcdef"
            return buildString {
                for (b in MessageDigest.getInstance("SHA-256").digest(bytes)) {
                    append(alphabet[(b.toInt() ushr 4) and 15]); append(alphabet[b.toInt() and 15])
                }
            }
        }
        fun hash(value: String) = digest(value.toByteArray())
    }

    val profile = hash(listOf("scenes-v2", system, SceneMarking.SCHEMA_TEXT, density, crowd,
        SceneMarking.prompt(emptyList(), 1, "", null, emptyList(), density = density, crowd = crowd)
    ).joinToString("\u0000"))

    class Slot(val key: String, val file: File, val first: Int, val last: Int) {
        fun valid(raw: String): Boolean = runCatching {
            val scenes = SceneReply.document(raw).getJSONArray("scenes")
            scenes.length() > 0 && (0 until scenes.length()).all { i ->
                val row = scenes.getJSONObject(i)
                val from = row.get("from").toString().toIntOrNull()
                from != null && (if (i == 0) from == first else from in first..last) &&
                    row.has("place") && row.has("sound")
            }
        }.getOrDefault(false)
    }

    fun slot(paragraphs: List<EpubBook.Paragraph>, batch: List<Int>, hint: String?): Slot {
        val first = batch.first()
        val key = hash(buildString {
            append(profile).append(':').append(first).append(':').append(batch.last())
            fun field(s: String) { append(':').append(s.length).append(':').append(s) }
            field(hint.orEmpty())
            for (i in batch) {
                append(':').append(paragraphs[i].section)
                field(paragraphs[i].text)
            }
        })
        return Slot(key, File(dir, "scenes-v2.$key.json"), first + 1, batch.last() + 1)
    }

    // Only explicit, independently verified legacy mappings may bypass the old exact prompt key.
    private val index = File(dir, INDEX).let { file ->
        if (!file.exists()) null else try {
            val doc = JSONObject(file.readText())
            if (doc.getString("profile") != profile) throw Invalid()
            doc.getJSONObject("entries").also {
                if (it.length() != doc.getInt("count") || it.length() == 0) throw Invalid()
            }
        } catch (_: Exception) { throw Invalid() }
    }

    val migrated get() = index?.length() ?: 0
    private fun read(slot: Slot): String? {
        val ref = index?.optJSONObject(slot.key)
        if (ref == null) {
            if (index?.has(slot.key) == true) throw Invalid()
            return slot.file.takeIf { it.isFile && it.length() in 1..524288L }
                ?.readText()?.takeIf(slot::valid)
        }
        try {
            val old = ref.getString("legacy")
            if (!hex.matches(old)) throw Invalid()
            val file = File(dir, "scenes.$old.json")
            if (file.length() !in 1..524288L) throw Invalid()
            val bytes = file.readBytes()
            if (digest(bytes) != ref.getString("sha256")) throw Invalid()
            return bytes.toString(Charsets.UTF_8).takeIf(slot::valid) ?: throw Invalid()
        } catch (_: Exception) { throw Invalid() }
    }

    fun verify(slots: Collection<Slot>, check: () -> Unit): Set<String> {
        if (index == null) return emptySet()
        var matched = 0
        val ready = HashSet<String>()
        for (slot in slots) {
            check()
            if (index.has(slot.key)) matched++
            if (read(slot) != null) ready.add(slot.key)
        }
        if (matched != migrated) throw Invalid()
        return ready
    }

    fun request(slot: Slot, prompt: () -> String): String {
        read(slot)?.let { hit(); return it }
        return fetch(prompt(), slot)
    }
}
