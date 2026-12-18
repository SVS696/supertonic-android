package com.brahmadeo.supertonic.tts.books.prepare

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SceneBatchCacheTest {
    private val ps = (0..3).map { EpubBook.Paragraph(it, "Сцена $it") }
    private fun answer(first: Int) = """{"scenes":[{"from":$first,"place":"зал $first","sound":"quiet room tone"}],"events":[]}"""
    private fun inFolder(test: (File) -> Unit) {
        val dir = Files.createTempDirectory("scene-cache").toFile()
        try { test(dir) } finally { dir.deleteRecursively() }
    }

    @Test fun changingContextAfterFillingGapDoesNotRepurchaseLaterBatches() = inFolder { dir ->
        val paid = mutableListOf<Int>()
        var hits = 0
        val cache = SceneBatchCache(dir, "instruction", 4, true, { hits++ }) { prompt, slot ->
            paid += slot.first
            if (slot.first == 2) assertTrue(prompt.contains("зал 1"))
            answer(slot.first).also { slot.file.writeText(it) }
        }
        // Earlier sessions finished 1, 3 and 4. Their old prompts did not know about the second room.
        for (i in listOf(0, 2, 3)) cache.slot(ps, listOf(i), null).file.writeText(answer(i + 1))
        fun run() = SceneMarking.mark(ps, density = 4, cache = cache)
        assertEquals(4, run().marked)
        assertEquals(listOf(2), paid)
        assertEquals(3, hits)
        assertEquals(4, run().marked)
        assertEquals(listOf(2), paid)
        assertEquals(7, hits)
    }

    @Test fun settingsTextAndBoundsRemainPartOfIdentity() = inFolder { dir ->
        fun cache(system: String = "instruction", density: Int = 4, crowd: Boolean = true) =
            SceneBatchCache(dir, system, density, crowd, {}, { _, _ -> error("no network") })
        fun key(c: SceneBatchCache) = c.slot(ps, listOf(0), null).key
        val c = cache()
        val key = key(c)
        assertEquals(key, key(cache()))
        assertNotEquals(key, key(cache("new")))
        assertNotEquals(key, key(cache(density = 3)))
        assertNotEquals(key, key(cache(crowd = false)))
        assertNotEquals(key, c.slot(ps, listOf(0), "место").key)
        assertNotEquals(key, c.slot(ps, listOf(0,1), null).key)
        assertNotEquals(key, c.slot(listOf(EpubBook.Paragraph(0,"Другой текст")), listOf(0), null).key)
    }

    @Test fun verifiesMigratedAnswersBeforeAnyPaidRequest() = inFolder { dir ->
        var paid = 0
        fun open() = SceneBatchCache(dir, "system", 4, true, {}) { _, slot ->
            paid++
            answer(slot.first).also { slot.file.writeText(it) }
        }
        val cache = open()
        val slot = cache.slot(ps,listOf(2),null)
        val hash = SceneBatchCache.hash("old prompt")
        val file = File(dir, "scenes.$hash.json")
        file.writeText(answer(3))
        val ref = JSONObject().put("legacy",hash).put("sha256",SceneBatchCache.hash(answer(3)))
        val index = JSONObject().put("profile",cache.profile).put("count",1).put("entries",JSONObject().put(slot.key,ref))
        File(dir, SceneBatchCache.INDEX).writeText(index.toString())
        fun run() = SceneMarking.mark(ps, density = 4, cache = open())
        file.writeText(answer(4))
        assertTrue(runCatching { run() }.exceptionOrNull() is SceneBatchCache.Invalid)
        assertEquals(0,paid)
        file.writeText(answer(3))
        assertEquals(4,run().marked)
        assertEquals(3,paid)
        run()
        assertEquals(3,paid)
        assertEquals(answer(3),file.readText())
    }

    @Test fun badIndexCannotFallThroughToNetwork() = inFolder { dir ->
        File(dir,SceneBatchCache.INDEX).writeText("{}")
        assertTrue(runCatching {
            SceneBatchCache(dir, "system", 4, true, {}, { _, _ -> error("no network") })
        }.exceptionOrNull() is SceneBatchCache.Invalid)
    }
}
