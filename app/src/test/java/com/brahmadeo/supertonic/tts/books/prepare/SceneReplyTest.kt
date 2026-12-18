package com.brahmadeo.supertonic.tts.books.prepare

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SceneReplyTest {
    private val slot = SceneBatchCache.Slot("test", File("unused"), 36017, 36067)
    private fun scene(n: Int) = """{"from":$n,"place":"кухня","sound":"quiet kitchen with clock"}"""
    private fun normalize(raw: String) = JSONObject(SceneReply.normalize(raw, slot))
    private fun reject(raw: String, reason: String) {
        val error = runCatching { normalize(raw) }.exceptionOrNull()
        assertTrue("$error",error is SceneReply.Problem && error.reason.contains(reason))
    }

    @Test fun fencedArrayAndNumericStringsStayReadable() {
        val raw = "[${scene(36017)}]".replace("36017","\"36017\"")
        val response = SceneReply.normalize("\uFEFF```json\n$raw\n```", slot)
        assertTrue(slot.valid(response))
        assertEquals(36017, SceneMarking.scenes(response).getJSONObject(0).getInt("from"))
    }

    @Test fun relativeNumberingIsTranslatedAcrossAllArrays() {
        for (start in 0..1) {
            val result = normalize("""{"scenes":[${scene(start)},${scene(start+50)}],"events":[{"at":${start+2}}],"tension":[{"from":$start}]}""")
            assertEquals(36017, result.getJSONArray("scenes").getJSONObject(0).getInt("from"))
            assertEquals(36067, result.getJSONArray("scenes").getJSONObject(1).getInt("from"))
            assertEquals(36019, result.getJSONArray("events").getJSONObject(0).getInt("at"))
            assertEquals(36017, result.getJSONArray("tension").getJSONObject(0).getInt("from"))
        }
    }

    @Test fun cachedOtherArrayIsNotASceneAndFractionIsNotAnInteger() {
        assertFalse(slot.valid("""{"tension":[{"from":36017,"level":1}]}"""))
        assertFalse(slot.valid("""{"scenes":[{"from":36017.5,"place":null,"sound":null}]}"""))
    }

    @Test fun neverGuessMixedOrOffByOneRanges() {
        reject("""{"scenes":[${scene(36017)}],"events":[{"at":2}]}""","смешаны")
        reject("""{"scenes":[${scene(1)}],"events":[{"at":36018}]}""", "смешаны")
        reject("""{"scenes":[${scene(36018)}]}""","первый from")
        reject("""{"scenes":[${scene(36017)},${scene(36068)}]}""","вне диапазона")
        reject("""{"scenes":[${scene(36017).replace("36017","36017.9")}]}""","целым")
    }

    @Test fun knownTypoIsFixedAndBadOptionalEventDoesNotLoseBatch() {
        val raw = """{"scenes":[${scene(36017)}],"events":[{"at:":36018,"quote":"тест"},{"at:":0}]}"""
        val valid = normalize(raw).getJSONArray("events")
        assertEquals(1, valid.length())
        assertEquals(36018, valid.getJSONObject(0).getInt("at"))
        assertEquals(36018, SceneMarking.events(raw).getJSONObject(0).getInt("at"))
    }

    @Test fun neverTreatAnotherArrayOrPartialResponseAsScenes() {
        reject("""{"events":[${scene(36017)}]}""","нет массива")
        reject("""{"scenes":[]}""","пустой")
        reject("""{"scenes":[{"from":36017,"place":null}]}""","sound")
        reject("""{"scenes":[${scene(36017)}]""","лишние")
        reject("""{"scenes":[${scene(36017)}]}{}""","несколько")
    }

    @Test fun clearReasonDoesNotExposeRawBookOrChangeTheCacheKey() {
        val input = "secret-book-content"
        val error = runCatching { normalize(input) }.exceptionOrNull() as SceneReply.Problem
        val stats = BookRequestStats()
        stats.failed(error)
        assertFalse(stats.status.value.contains(input))
        val retry = SceneReply.prompt("prompt",slot,error.reason)
        assertTrue(retry.contains("36017–36067") && retry.contains(error.reason))
        assertFalse(retry.contains(input))
    }
}
