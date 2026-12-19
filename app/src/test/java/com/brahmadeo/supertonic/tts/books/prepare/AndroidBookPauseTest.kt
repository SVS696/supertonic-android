package com.brahmadeo.supertonic.tts.books.prepare

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AndroidBookPauseTest {
    private val book = BookQueue.Entry("123", "test.epub", File("test.epub"), true, true, true, false, 0,
        pausedReason = AndroidBookPause.REASON, androidPause = true)

    @Test fun onlyExplicitSystemPauseCanStartInBackground() {
        assertTrue(AndroidBookPause.eligible(book))
        assertFalse(AndroidBookPause.eligible(book.copy(stopped = true)))
        assertFalse(AndroidBookPause.eligible(book.copy(needsApproval = "Подтвердите модель")))
        assertFalse(AndroidBookPause.eligible(book.copy(androidPause = false)))
        assertFalse(AndroidBookPause.eligible(book.copy(pausedReason = null)))
        assertFalse(book.canStart(false))
        assertTrue(book.canStart(true))
    }

    @Test fun restartKeepsConsentOptionsAndBothCachesWithoutCloudBackoff() {
        val record = JSONObject().put("name","test.epub").put("permission","digest").put("thinking", false)
            .put("sounds", true).put("text",true).put("pauses",2).put("stopped",true)
        val saved = JSONObject(AndroidBookPause.save(record, 1000, listOf("markup-v3-a","b")).toString())
        assertEquals("digest",saved.getString("permission"))
        assertTrue(saved.getBoolean("text") && saved.getBoolean("sounds"))
        assertFalse(saved.getBoolean("thinking") || saved.getBoolean("stopped"))
        assertTrue(saved.getBoolean("android_pause"))
        assertEquals(2,saved.getInt("pauses"))
        assertEquals(61000L,saved.getLong("resume_at"))
        assertEquals("markup-v3-a",saved.getJSONArray("pinned").getString(0))
        assertEquals("b",saved.getJSONArray("pinned").getString(1))
    }

    @Test fun stopClearsEarlierAutomaticResumeWithoutDeletingBook() {
        val record = JSONObject().put("name","test.epub")
        AndroidBookPause.save(record, 1, listOf("a"))
        AndroidBookPause.manual(record)
        assertTrue(record.getBoolean("stopped"))
        assertEquals("test.epub",record.getString("name"))
        for (key in listOf("paused","resume_at","android_pause","pinned")) assertFalse(record.has(key))
    }

    @Test fun quotaFailureIsNotAnApiOrStorageFailure() {
        val cause = IllegalStateException("Time limit already exhausted for foreground service type dataSync")
        assertTrue(AndroidBookPause.restricted(RuntimeException(cause)))
        assertFalse(AndroidBookPause.restricted(IllegalStateException("API HTTP 402")))
        assertFalse(AndroidBookPause.restricted(java.io.IOException("No space left on device")))
    }
}
