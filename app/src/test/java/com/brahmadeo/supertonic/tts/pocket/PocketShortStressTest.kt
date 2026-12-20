package com.brahmadeo.supertonic.tts.pocket

import org.junit.Assert.assertEquals
import org.junit.Test

/** Ударение на односложных словах короткой реплики для Shtorm (замер: «Так дашь?» без него звучало «Тогда же»). */
class PocketShortStressTest {
    @Test fun shortReplyGetsStress() {
        assertEquals("— Та́к да́шь?", PocketText.shortStress("— Так дашь?"))
        assertEquals("— Не́т, не да́м.", PocketText.shortStress("— Нет, не дам."))
    }

    @Test fun pronounsFunctionWordsAndMarkedStay() {
        assertEquals("— Я, — бы́л ответ.", PocketText.shortStress("— Я, — был ответ."))
        assertEquals("— Ещё раз.", PocketText.shortStress("— Ещё раз.").replace("ра́з", "раз"))
        assertEquals("— Да́шь?", PocketText.shortStress("— Да́шь?"))
    }

    @Test fun longPhraseUntouched() {
        val t = "Вот так и жил он с ней весь год."
        assertEquals(t, PocketText.shortStress(t))
    }

    @Test fun plusMarksBecomeAcuteToo() {
        assertEquals("— Та́к да́шь?", PocketText.prepare("— Так дашь?"))
    }

    @Test fun onlyFinalCommaChangesForShortDialogue() {
        assertEquals("— Зде́сь.", PocketText.modelPrompt("— Зде́сь,"))
        assertEquals("— Пло́хо то́лько то́.", PocketText.modelPrompt("— Пло́хо то́лько то́,"))
        val chunk = PocketText.chunks("— Хв+атит, К+оди,").single()
        assertEquals("— Хва́тит, Ко́ди,", chunk)
        assertEquals("— Хва́тит, Ко́ди.", PocketText.modelPrompt(chunk))
    }

    @Test fun preservesOtherPunctuationAndNarration() {
        for (text in listOf("", "Здесь,", "— Здесь?", "— Здесь!", "— Здесь…",
            "— Раз два три четыре пять шесть,", "— Здесь, — сказал он.")) {
            assertEquals(text, PocketText.modelPrompt(text))
        }
        assertEquals("– Раз два три четыре пять.", PocketText.modelPrompt("– Раз два три четыре пять,"))
    }
}
