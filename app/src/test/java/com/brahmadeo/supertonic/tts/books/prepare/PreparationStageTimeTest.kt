package com.brahmadeo.supertonic.tts.books.prepare

import org.junit.Assert.assertEquals
import org.junit.Test

class PreparationStageTimeTest {
    private fun state(label: String) = BookPreparation.State(true, label, startedAt = 123L, sounds = "")

    @Test fun stageTimeSurvivesPortionsTargetsAndSoundUpdates() {
        val first = state("Проверка обращений 1/1 · Книга · обращение 1/5 · пакет 1/120").copy(stageAt = 20L)
        val next = state("Проверка обращений 1/1 · Книга · обращение 1/5 · пакет 2/120")
            .copy(done = 1, total = 120).timedAfter(first, 200L)
        val sound = next.copy(sounds = "Фоновые звуки 10 из 20").timedAfter(next, 300L)
        val target = state("Проверка обращений 1/1 · Книга · обращение 2/5 · пакет 1/3")
            .timedAfter(sound, 400L)
        assertEquals(20L, target.stageAt)
        assertEquals(123L, target.startedAt)
        assertEquals(500L, target.copy(stage = "Проверка склеек 1/1 · Книга").timedAfter(target, 500L).stageAt)
        assertEquals(600L, target.copy(startedAt = 456L).timedAfter(target, 600L).stageAt)
    }

    @Test fun repeatedRequestsDoNotResetStage() {
        val first = state("LLM 1/1 · Книга · ответ облака 1").copy(stageAt = 17L)
        val retry = state("LLM 1/1 · Книга · ответ облака 2").timedAfter(first, 40L)
        assertEquals(17L, retry.stageAt)
        val drama = state("Звуки событий: спектакль · пакет 1/10").timedAfter(retry, 50L)
        val check = state("Звуки событий: спектакль · проверка · пакет 1/10").timedAfter(drama, 60L)
        assertEquals(50L, check.stageAt)
        assertEquals(50L, state("Звуки событий: спектакль · пакет 2/10").timedAfter(check, 70L).stageAt)
        assertEquals(90L, state("Звуки событий: проверка записей (облако)").timedAfter(check, 90L).stageAt)
    }
}
