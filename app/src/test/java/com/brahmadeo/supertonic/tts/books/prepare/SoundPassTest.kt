package com.brahmadeo.supertonic.tts.books.prepare

import org.junit.Assert.*
import org.junit.Test

class SoundPassTest {
    private val base = (1..10).map { listOf(it) }

    @Test fun groupsOnlyContiguousMissesAndPreservesEmptyCachedBatches() {
        val paid = setOf(listOf(2), listOf(4,5,6), listOf(10))
        val result = SoundPass.plan(base, 3) { it in paid }
        assertEquals(listOf(listOf(1), listOf(2), listOf(3), listOf(4,5,6), listOf(7,8,9), listOf(10)), result)
        assertEquals(base.flatten(), result.flatten())
    }

    @Test fun restartAtAnyScaleKeepsAllPaidGroups() {
        for (old in 1..4) for (scale in 1..4) {
            val groups = SoundPass.plan(base, old, null)
            for (n in 0..groups.size) {
                val paid = groups.take(n)
                val result = SoundPass.plan(base, scale) { it in paid }
                assertEquals(paid, result.take(n))
                assertEquals(base.flatten(), result.flatten())
                assertTrue(result.drop(n).all { it.size <= scale })
            }
        }
    }

    @Test fun defaultTriplesAndLegacyStaysIdentical() {
        assertEquals(listOf(3,3,3,1), SoundPass.plan(base, SoundPass.DEFAULT_SCALE, null).map { it.size })
        assertEquals(base, SoundPass.plan(base, 1, null))
        assertTrue(SoundPass.plan(emptyList(), 3, null).isEmpty())
    }

    @Test fun sameCatalogLeadsBothRequestsWithoutMovingBookLines() {
        val line = "[123] Виды действий: оставь в тексте"
        val prompts = listOf(SceneMarking.fillPrompt(listOf(line),123),SceneMarking.dramaPrompt(listOf(line),""))
        val sent = prompts.map { SoundPass.sharedPrefix(it) }
        assertEquals(sent[0].lineSequence().first(), sent[1].lineSequence().first())
        for ((i,p) in sent.withIndex()) {
            assertTrue(p.startsWith("Виды действий: "))
            assertTrue(p.contains("Абзацы:\n$line"))
            assertEquals(prompts[i].lines().sorted(),p.lines().sorted())
        }
    }

    @Test fun resultsAreSeparateAndEmptyIsNotARejectedCandidate() {
        val results = SoundPass.Results()
        results.record("A",0,0)
        results.record("A",2,0)
        val rows=results.record("B",2,1).lines()
        assertTrue(rows[0].contains("пустых 1 (50%) · событий 0"))
        assertTrue(rows[1].contains("пустых 0 (0%) · событий 1"))
    }

    @Test fun onlySuccessfulCorrectionReplacesWarning() {
        val stats=BookRequestStats()
        stats.start("model",1,100,"off")
        stats.failed(SceneReply.Problem("синтаксис"))
        stats.cached()
        assertTrue(stats.status.value.contains("Последняя ошибка"))
        stats.start("model",2,100,"off")
        assertFalse(stats.status.value.contains("Исправлено"))
        stats.accepted(true)
        assertTrue(stats.status.value.contains("Исправлено повторной попыткой: №1 → №2"))
        stats.start("model",1,100,"off")
        stats.failed(null)
        assertFalse(stats.status.value.contains("Исправлено"))
    }
}
