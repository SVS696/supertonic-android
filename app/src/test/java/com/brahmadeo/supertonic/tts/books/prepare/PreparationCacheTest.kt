package com.brahmadeo.supertonic.tts.books.prepare

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class PreparationCacheTest {
    @Test fun smallWritesReplacementsAndDeletionsStayVisible() {
        val root = Files.createTempDirectory("skaz-cache").toFile()
        try {
            val book = root.resolve("book").apply { mkdirs() }
            val answer = book.resolve("reply.json")
            book.resolve("pending.json.tmp").writeText("incomplete")
            assertEquals(PreparationCache(0, 0), PreparationCache.read(root))
            val before = PreparationCache.changes.value
            BookPreparation.saveAnswer(answer, "да")
            assertTrue(PreparationCache.changes.value > before)
            assertEquals(PreparationCache(4, 1), PreparationCache.read(root))
            BookPreparation.saveAnswer(answer, "ok")
            assertEquals(PreparationCache(2, 1), PreparationCache.read(root))
            assertTrue(answer.delete())
            assertEquals(PreparationCache(0, 0), PreparationCache.read(root))
        } finally { root.deleteRecursively() }
    }

    @Test fun distinguishReadsFromNewWrites() {
        val stats = BookRequestStats()
        stats.cached()
        assertTrue(stats.status.value.contains("из кэша 1 · записано 0"))
        stats.accepted()
        assertTrue(stats.status.value.contains("из кэша 1 · записано 1"))
        assertEquals("35 Б", PreparationCache.size(35))
        assertTrue(PreparationCache.size(4000).endsWith("КБ"))
    }
}
