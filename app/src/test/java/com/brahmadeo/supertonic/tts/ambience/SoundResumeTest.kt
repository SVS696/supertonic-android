package com.brahmadeo.supertonic.tts.ambience

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SoundResumeTest {
    @Test fun interruptedBankPassKeepsCompletedClipsButNotPartialFiles() {
        val dir = Files.createTempDirectory("sound-resume").toFile()
        try {
            val file = File(dir, "sounds.json")
            val jobs = (0..2).map { AmbienceBook.Job("l1_$it.m4a", "rain", 30f, 1L, "l1", "rain", "rain") }
            val old = JSONObject().put("l1", "snow").put("more:l1", 1).put("l2", "wind")
            file.writeText(old.toString())
            AmbienceBook.checkpoint(file, old, jobs)
            File(dir, jobs[0].file).writeText("clip")
            File(dir, jobs[1].file + ".part").writeText("incomplete")
            File(dir, jobs[2].file).createNewFile()
            val restored = JSONObject(file.readText())
            assertEquals("rain", restored.getString("l1"))
            assertEquals("wind", restored.getString("l2"))
            assertFalse(restored.has("more:l1"))
            assertEquals(jobs.drop(1), AmbienceBook.unfinished(dir, jobs))
            assertTrue(dir.listFiles()!!.none { it.extension == "tmp" })
        } finally { dir.deleteRecursively() }
    }

    @Test fun freesoundShowsAccessAndRateLimitSeparately() {
        assertTrue(FreesoundBank.rejection(401, 0).contains("ключ"))
        assertTrue(FreesoundBank.rejection(403, 0).contains("403"))
        assertTrue(FreesoundBank.rejection(429, 61).contains("2 мин"))
    }
}
