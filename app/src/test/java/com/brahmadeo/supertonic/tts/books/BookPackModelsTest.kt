package com.brahmadeo.supertonic.tts.books

import com.brahmadeo.supertonic.tts.utils.AssetManager
import org.junit.Assert.assertEquals
import org.junit.Test

class BookPackModelsTest {
    @Test fun importedPackActivatesShtormWithoutChangingManualSelection() {
        val saved = listOf("teratts_v2")
        val both = saved + AssetManager.POCKET_MODEL
        assertEquals(both, BookVoices.activeModels(saved, true))
        assertEquals(both, BookVoices.activeModels(both, true))
        assertEquals(saved, BookVoices.activeModels(saved, false))
        assertEquals(both, BookVoices.activeModels(both, false))
    }
}
