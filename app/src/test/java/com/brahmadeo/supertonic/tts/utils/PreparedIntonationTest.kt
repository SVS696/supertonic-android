package com.brahmadeo.supertonic.tts.utils

import com.brahmadeo.supertonic.tts.books.PreparedText
import com.brahmadeo.supertonic.tts.tera.TeraTextPreparation
import org.junit.Assert.*
import org.junit.Test

class PreparedIntonationTest {
    // Exercise the real volatile preference without an Android SharedPreferences store.
    private fun withSetting(enabled: Boolean, block: () -> Unit) {
        val flag = PunctuationPrefs::class.java.getDeclaredField("strengthenIntonation")
        flag.isAccessible = true
        val old = PunctuationPrefs.strengthenIntonation
        try {
            flag.setBoolean(null, enabled)
            block()
        } finally {
            flag.setBoolean(null, old)
        }
    }

    @Test fun lookupUsesOriginalPunctuationAndSynthesisUsesCurrentSetting() {
        val source = "Тебе лучше?"
        val marked = "Тебе́ лу́чше?"
        val store = mapOf(PreparedText.key(source) to marked)
        val normalizer = TextNormalizer()
        for (on in listOf(false, true, false)) withSetting(on) {
            val text = requireNotNull(PreparedText.prepare(store, source))
            val audioInput = normalizer.normalize(text, "ru", skipStress = true)
            assertEquals(if (on) "Тебе́ лу́чше??" else marked, audioInput)
            assertEquals(audioInput, TeraTextPreparation.punctuation(audioInput))
            assertEquals(marked, store[PreparedText.key(source)])
        }
    }

    @Test fun dialogueAndAuthorTextKeepStressAndYo() = withSetting(true) {
        val text = "«Серьёзно?» — спроси́ла она́. Да!"
        assertEquals("«Серьёзно??» — спроси́ла она́. Да!!", TextNormalizer().normalize(text, "ru", skipStress = true))
    }

    @Test fun existingGroupsDoNotGrowOnRepeatedPreparation() = withSetting(true) {
        val text = "Да!! Что?! Нет!? Ты уверен?? Стой!!!"
        val normalizer = TextNormalizer()
        val once = normalizer.normalize(text, "ru", skipStress = true)
        assertEquals(text, once)
        assertEquals(once, normalizer.normalize(once, "ru", skipStress = true))
    }

    @Test fun noMarksOrDisabledLeaveInputAlone() {
        withSetting(true) { assertEquals("Всё…", PunctuationPrefs.applyIntonation("Всё…")) }
        withSetting(false) { assertEquals("Да! Ты?", PunctuationPrefs.applyIntonation("Да! Ты?")) }
    }
}
