package com.brahmadeo.supertonic.tts.books

import com.brahmadeo.supertonic.tts.books.smart.SmartText
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.io.Writer

/** The wire format stays v1/v2. Never create a full UTF-16 book or a DOM containing all its layers. */
internal object LargeBookJson {
    const val LIMIT = 160L * 1024 * 1024
    data class Parsed(val book: BookPackage, val smart: SmartText?, val voices: JSONObject?)

    fun read(input: InputStream, extras: Boolean = true): Parsed {
        val root = JSONObject()
        var replies = ReplyIndex.EMPTY
        var scenes = SceneIndex.EMPTY
        var prepared: Map<Long, String> = emptyMap()
        var smart: SmartText? = null
        var voices: JSONObject? = null
        val seen = hashSetOf<String>()
        JsonReader(input.reader(Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                val name = r.nextName()
                require(seen.size < 256 && seen.add(name)) { "Повтор поля или слишком много полей книги" }
                if (r.peek() == JsonToken.NULL) { r.nextNull(); continue }
                when (name) {
                    "replies" -> replies = BookPackage.parseReplies(r.layer())
                    "ambience" -> scenes = SceneIndex.parse(r.layer())
                    "prepared" -> prepared = r.prepared()
                    "smart" -> if (extras) smart = SmartText.parse(r.layer()) else r.skipValue()
                    "voice_bundle" -> if (extras) voices = r.layer() else r.skipValue()
                    "format", "version", "fingerprint", "book", "sections", "casts", "fingerprints", "scope",
                    "entities", "voice_pack" -> root.put(name, r.value(0, Budget()))
                    else -> r.skipValue()
                }
            }
            r.endObject()
            require(r.peek() == JsonToken.END_DOCUMENT) { "Данные после конца книги" }
        }
        val book = BookPackage.parse(root).copy(replies = replies, scenes = scenes, prepared = prepared)
        require(Regex("[a-f0-9]{64}").matches(book.contentSha256)) { "Некорректный ключ книги" }
        return Parsed(book, smart, voices)
    }

    private fun JsonReader.prepared(): Map<Long, String> {
        val texts = HashMap<Long, String>()
        var algorithm = ""
        var chars = 0L
        beginObject()
        while (hasNext()) when (nextName()) {
            "algorithm" -> algorithm = nextString()
            "texts" -> {
                beginObject()
                while (hasNext()) {
                    val hash = nextName().toULongOrNull(16)?.toLong()
                    val text = nextString()
                    chars += text.length
                    require(texts.size < PreparedText.MAX_ENTRIES && chars <= PreparedText.MAX_CHARS) { "Слишком большой готовый текст" }
                    if (hash != null && text.isNotBlank()) texts[hash] = text
                }
                endObject()
            }
            else -> skipValue()
        }
        endObject()
        return if (algorithm == PreparedText.ALGORITHM) texts else emptyMap()
    }

    private class Budget(var nodes: Int = 0)
    private fun JsonReader.layer() = value(0, Budget()) as JSONObject

    // Reuse existing validation and compact index decoders for one layer at a time.
    private fun JsonReader.value(depth: Int, budget: Budget): Any {
        require(depth <= 32 && ++budget.nodes <= 1_100_000) { "Слишком сложная структура книги" }
        return when (peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().also {
                beginObject()
                while (hasNext()) it.put(nextName(), value(depth + 1, budget))
                endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().also {
                beginArray()
                while (hasNext()) it.put(value(depth + 1, budget))
                endArray()
            }
            JsonToken.NULL -> { nextNull(); JSONObject.NULL }
            JsonToken.BOOLEAN -> nextBoolean()
            JsonToken.NUMBER -> nextString().let { it.toLongOrNull() ?: it.toDouble() }
            else -> nextString()
        }
    }

    fun writeSmart(writer: Writer, text: SmartText) = writeSmart(JsonWriter(writer), text)

    private fun writeSmart(w: JsonWriter, text: SmartText) {
        w.beginObject().name("version").value(1L).name("title").value(text.title).name("author").value(text.author)
        w.name("sections").beginArray()
        text.sections.forEachIndexed { i, section ->
            w.beginObject().name("title").value(section.title).name("paragraphs").beginArray()
            for (p in section.paragraphs) w.value(p)
            w.endArray()
            text.summaries[i]?.let { w.name("summary").value(it) }
            w.endObject()
        }
        w.endArray().endObject().flush()
    }

    /** Share the original layers and current speaker references without joining all strings. */
    fun export(input: InputStream, output: OutputStream, voices: JSONObject, smart: SmartText?) {
        val writer = output.bufferedWriter()
        val w = JsonWriter(writer)
        JsonReader(input.reader()).use { r ->
            r.beginObject()
            w.beginObject()
            while (r.hasNext()) {
                val name = r.nextName()
                if (name == "voice_bundle" || name == "smart" && smart != null) r.skipValue()
                else { w.name(name); copy(r,w,0) }
            }
            r.endObject()
            if (smart != null) {
                writeSmart(w.name("smart"), smart)
            }
            w.name("voice_bundle").jsonValue(voices.toString()).endObject().flush()
        }
    }

    private fun copy(r: JsonReader, w: JsonWriter, depth: Int) {
        require(depth <= 32)
        when (r.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                r.beginObject(); w.beginObject()
                while (r.hasNext()) { w.name(r.nextName()); copy(r,w,depth+1) }
                r.endObject(); w.endObject()
            }
            JsonToken.BEGIN_ARRAY -> {
                r.beginArray(); w.beginArray()
                while (r.hasNext()) copy(r,w,depth+1)
                r.endArray(); w.endArray()
            }
            JsonToken.NULL -> { r.nextNull(); w.nullValue() }
            JsonToken.BOOLEAN -> w.value(r.nextBoolean())
            JsonToken.NUMBER -> w.jsonValue(r.nextString())
            else -> w.value(r.nextString())
        }
    }
}
