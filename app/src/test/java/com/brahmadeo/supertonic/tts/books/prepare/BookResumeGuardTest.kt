package com.brahmadeo.supertonic.tts.books.prepare

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class BookResumeGuardTest {
    @Test fun stoppedBookNeedsManualLaunchEvenAfterPreviousCloudPause() {
        val entry = BookQueue.Entry("1", "book", File("book"), true, false, false, false, 0)
        assertTrue(entry.canStart(false))
        val paused = entry.copy(pausedReason = "HTTP 429")
        assertTrue(paused.paused)
        assertFalse(paused.canStart(false))
        val stopped = paused.copy(stopped = true)
        assertFalse(stopped.paused)
        assertFalse(stopped.canStart(false))
        assertTrue(stopped.canStart(true))
    }

    @Test fun localWriteFailureDoesNotRetryPaidCall() {
        val parent = File.createTempFile("cache", ".tmp")
        try {
            val failure = runCatching { BookPreparation.saveAnswer(File(parent, "reply"), "ok") }.exceptionOrNull()
            assertTrue(failure is BookPreparation.CacheWriteFailure)
            assertTrue(failure is java.util.concurrent.CancellationException)
            assertFalse(BookPreparation.outage(failure))
        } finally { parent.delete() }
    }

    @Test fun cacheOnlyCompleteRolePlans() {
        val prompt = """{"paragraphs":[{"text":"Привет"}]}"""
        val raw = """{"paragraphs":[{"id":0,"segments":[{"start":0,"end":1,"role":"male","confidence":"clear"}]}]}"""
        assertTrue(BookPreparation.validRoles(prompt, raw))
        assertFalse(BookPreparation.validRoles(prompt, """{"paragraphs":[]}"""))
        assertFalse(BookPreparation.validRoles(prompt, raw.replace("\"id\":0", "\"id\":1")))
        assertFalse(BookPreparation.validRoles(prompt, raw.replace("\"end\":1", "\"end\":2")))
    }
}
