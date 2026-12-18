package com.brahmadeo.supertonic.tts.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test fun betaVersionsAndFinalVersionsAreOrdered() {
        assertTrue(UpdateChecker.isNewer("v4.1.0-beta6", "4.1.0-beta5"))
        assertTrue(UpdateChecker.isNewer("v4.1.0", "4.1.0-beta6"))
        assertFalse(UpdateChecker.isNewer("v4.1.0-beta6", "4.1.0"))
        assertFalse(UpdateChecker.isNewer("v4.1.0-beta6", "4.1.0-beta6"))
    }

    @Test fun modelAssetTagsCannotBecomeAppUpdates() {
        assertFalse(UpdateChecker.isNewer("assets-v1", "4.1.0-beta5"))
        assertFalse(UpdateChecker.isNewer("russian-v1.1", "4.1.0-beta5"))
    }

    @Test fun dottedBetaRevisionsCompareEveryNumericPart() {
        assertTrue(UpdateChecker.isNewer("v5.0.0-beta4.10","5.0.0-beta4.9.2"))
        assertTrue(UpdateChecker.isNewer("v5.0.0-beta4.10.1","5.0.0-beta4.10"))
        assertTrue(UpdateChecker.isNewer("v5.0.0-beta4.9.2","5.0.0-beta4.9"))
        assertFalse(UpdateChecker.isNewer("v5.0.0-beta4.9.2","5.0.0-beta4.10"))
        assertFalse(UpdateChecker.isNewer("v5.0.0-beta4.10","5.0.0-beta4.10.1"))
        assertFalse(UpdateChecker.isNewer("v5.0.0-beta4.10.0","5.0.0-beta4.10"))
        assertTrue(UpdateChecker.isNewer("v5.0.0","5.0.0-beta4.10.1"))
    }

    private val arm = arrayOf("arm64-v8a")
    private val hash = "a".repeat(64)
    private fun release(tag: String, extra: String = "") = """
        {"tag_name":"$tag","body":"Новые голоса","assets":[
          {"name":"Skaz-arm64-v8a.apk","digest":"sha256:$hash",
           "browser_download_url":"https://github.com/SVS696/supertonic-android/releases/download/$tag/Skaz-arm64-v8a.apk"}
        ]$extra}
    """.trimIndent()

    @Test fun picksHighestPublishedCompatibleApkAndPreservesNotes() {
        val releases = listOf(release("v5.0.13", ""","draft":true"""), release("v5.0.14", ""","prerelease":true"""),
            release("v5.0.12"), release("v5.0.11")).joinToString(",", "[", "]")
        val item = requireNotNull(UpdateChecker.latestRelease(releases, arm))
        org.junit.Assert.assertEquals("v5.0.12", item.tag)
        org.junit.Assert.assertEquals("Новые голоса", item.notes)
        org.junit.Assert.assertEquals(hash, item.apkSha256)
        org.junit.Assert.assertNull(UpdateChecker.latestRelease(releases, arrayOf("x86")))
    }

    @Test fun malformedResponsesAreNotNoUpdate() {
        org.junit.Assert.assertNull(UpdateChecker.latestRelease("[]", arm))
        for (invalid in listOf("not JSON", "[{}]", """[{"tag_name":"v9.0.0"}]""")) {
            assertTrue(runCatching { UpdateChecker.latestRelease(invalid, arm) }.isFailure)
        }
    }

    @Test fun badDigestDoesNotEnableInstaller() {
        val response = "[" + release("v5.0.12").replace(hash, "x".repeat(64)) + "]"
        val item = requireNotNull(UpdateChecker.latestRelease(response, arm))
        org.junit.Assert.assertNull(item.apkSha256)
    }
}
