package com.brahmadeo.supertonic.tts.llm

import com.brahmadeo.supertonic.tts.books.smart.SmartText
import org.junit.Assert.*
import org.junit.Test

class BookLookaheadTest {
    private val first = "Рассказчик оглянулся и открыл дверь."
    private val second = "Из соседней комнаты донёсся шум."
    private val smart = SmartText("", "", listOf(
        SmartText.Section("I", listOf("$first Вошёл.", "— Да.", "— Нет!")),
        SmartText.Section("II", listOf(second, "— Да.", "Конец."))
    ))
    private val lookup = smart.fingerprints()
    private val cursor = BookLookahead.Cursor()
    private fun next(s: String, n: Int = 1) = cursor.follow(smart, s, n, { "s$it" }, lookup::get)

    @Test fun followsAnchoredDialogueWithContextAcrossSections() {
        assertTrue(next("Да.").isEmpty())
        val lines = next(first, 4)
        assertEquals(listOf("Вошёл.", "— Да.", "— Нет!", second), lines.map { it.text })
        assertEquals(listOf("и","открыл","дверь"), lines.first().before)
        assertEquals("s1", lines.last().section)
        assertEquals("— Да.", next("Воше́л.").single().text)
        assertEquals("— Нет!", next("Да.").single().text)
        assertEquals(listOf("вошел","да","нет"), next("Нет!").single().before)
    }

    @Test fun mismatchDropsShortContextAndSeekCanReanchor() {
        assertEquals("— Да.", next("$first Вошёл.").single().text)
        assertTrue(next("Другая книга.").isEmpty())
        assertTrue(next("— Да.").isEmpty())
        assertEquals("Конец.", next(second, 9).last().text)
        assertEquals("Конец.", next("Да.").single().text)
        assertTrue(next("Конец.").isEmpty())
        assertEquals("Вошёл.", next(first).single().text)
    }

    @Test fun duplicateHashAndTruncatedPrefixAreNotEnough() {
        val repeated = SmartText("", "", listOf(SmartText.Section("", listOf("$first $first Последнее."))))
        assertTrue(cursor.follow(repeated, first, 3, { "s" }, { 0 }).isEmpty())
        assertTrue(cursor.follow(smart, first, 3, { "s" }, { -1 }).isEmpty())
        assertTrue(cursor.follow(smart, first.dropLast(1) + "!", 3, { "s" }, { 0 }).isEmpty())
        assertTrue(cursor.follow(smart, first, 3, { "s" }, { 3 }).isEmpty())
    }

    @Test fun noCrossingOversizeInputAndFiniteHorizon() {
        val huge = SmartText("", "", listOf(SmartText.Section("", listOf(first, "А".repeat(6100), second))))
        assertTrue(cursor.follow(huge, first, 2, { "s" }, { 0 }).isEmpty())
        val many = SmartText("", "", listOf(SmartText.Section("", listOf(first) + List(500) { "Да." })))
        assertEquals(128, cursor.follow(many, first, Int.MAX_VALUE, { "s" }, { 0 }).size)
    }
}
