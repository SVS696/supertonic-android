package com.brahmadeo.supertonic.tts.books

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class LargeBookJsonTest {
    private val source = """{"format":"mytts-book","version":2,
        "book":{"title":"Книга","content_sha256":"${"a".repeat(64)}"},
        "fingerprint":{"algorithm":"fnv1a64-48","min_letters":24},
        "sections":[{"id":"s","title":"Глава"}],"casts":[],"fingerprints":{"s":["123"]},
        "prepared":{"texts":{"ffffffffffffffff":"Гла́ва"},"algorithm":"fnv1a64-marks"},
        "voice_bundle":{"version":1},"smart":{"sections":[{"paragraphs":["Текст"],"summary":"Содержание"}]}}"""

    @Test fun streamAndLegacyAgreeAndRestartSkipsExtras() {
        val parsed = LargeBookJson.read(source.byteInputStream())
        val old = BookPackage.parse(source)
        assertEquals(old, parsed.book)
        assertEquals("Гла́ва", parsed.book.prepared[-1L])
        assertEquals("Содержание", parsed.smart!!.summaries[0])
        val restart = LargeBookJson.read(source.byteInputStream(), false)
        assertEquals(old, restart.book)
        assertNull(restart.smart)
        assertNull(restart.voices)
    }

    @Test fun exportUpdatesVoicesAndSummaries() {
        val parsed = LargeBookJson.read(source.byteInputStream())
        val updated = parsed.smart!!.copy(summaries = mapOf(0 to "Обновлено"))
        val output = ByteArrayOutputStream()
        LargeBookJson.export(source.byteInputStream(), output, JSONObject().put("version",2), updated)
        val again = LargeBookJson.read(output.toByteArray().inputStream())
        assertEquals(parsed.book, again.book)
        assertEquals(2, again.voices!!.getInt("version"))
        assertEquals(updated, again.smart)
    }

    @Test fun readAboveLegacyLimitWithoutBuildingAWholeString() {
        val file = java.io.File.createTempFile("book-test", ".json")
        try {
            file.bufferedWriter().use { writer ->
                writer.write(source.dropLast(1))
                writer.write(""","extension":[""")
                val item = "а".repeat(8192)
                repeat(2100) { i ->
                    if (i > 0) writer.write(",")
                    writer.write("\"" + item + "\"")
                }
                writer.write("]}")
            }
            assertTrue(file.length() > BookPackage.MAX_BYTES)
            val parsed = file.inputStream().use { LargeBookJson.read(it) }
            assertEquals("Гла́ва", parsed.book.prepared[-1L])
        } finally { file.delete() }
    }

    @Test fun rejectMalformedBooksBeforeWritingLibrary() {
        for (invalid in listOf(source.dropLast(1), source + "{}", source.replace("fnv1a64-48","invalid"),
                source.replace("123","xx"), source.replaceFirst("{","{\"format\":1,"))) {
            assertTrue(runCatching { LargeBookJson.read(invalid.byteInputStream()) }.isFailure)
        }
    }

    @Test fun chapterNarratorSurvivesStreamingAndShortCueConflictsFallBack() {
        val cue = BookFingerprint.hex(BookFingerprint.hash(BookFingerprint.letters("Я вздохнула.")))
        val json = source.replace("""{"id":"s","title":"Глава"}""",
            """{"id":"s","title":"Глава","cast":0,"narrator":"anna","narrator_cues":["$cue"]},{"id":"b","title":"Интерлюдия","cast":0}""")
            .replace(""""casts":[]""", """"casts":[{"sections":["s","b"],"characters":[{"id":"anna","name":"Анна","gender":"f"}]}]""")
        val pkg = LargeBookJson.read(json.byteInputStream(), false).book
        assertEquals("anna", pkg.narratorFor(pkg.sections[0], "Я посмотрела в окно."))
        assertNull(pkg.narratorFor(pkg.sections[1], "Он остановился."))
        assertEquals("anna", pkg.narratorFor(null, "Я вздохну́ла."))
        val conflict = pkg.copy(sections = pkg.sections + pkg.sections[0].copy(id = "c", narrator = null))
        assertNull(conflict.narratorFor(null, "Я вздохнула."))
        assertTrue(runCatching { BookPackage.parse(json.replace(""""narrator":"anna"""", """"narrator":"missing"""")) }.isFailure)
    }

    @Test fun onlyBooksWithDirectedSoundOptOutOfAutomaticEffects() {
        val layer = SceneIndex.EMPTY.toJson().put("directed", true)
        val json = JSONObject(source).put("ambience", layer).toString()
        val index = LargeBookJson.read(json.byteInputStream(), false).book.scenes
        assertTrue(index.directed)
        val copy = index.withMotorVehicles(true).withEvents(EventIndex.EMPTY)
        assertTrue(SceneIndex.parse(copy.toJson()).directed)
        assertFalse(BookPackage.parse(source).scenes.directed)
        assertFalse(SceneIndex.parse(SceneIndex.EMPTY.toJson()).directed)
    }
}
