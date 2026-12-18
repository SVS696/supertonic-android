package com.brahmadeo.supertonic.tts.books.prepare

import com.brahmadeo.supertonic.tts.llm.LlmConfig
import com.brahmadeo.supertonic.tts.llm.LlmMode
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BookCloudPolicyTest {
    private val codex = LlmConfig(mode=LlmMode.CUSTOM, customEndpoint="https://home.invalid/v1",
        customModel="codex/gpt-6-luna@xhigh", geminiKey="not-real", geminiModel="gemini-3")
    private fun source(c: LlmConfig): BookPreparation.Source {
        val chain = BookCloudPolicy.providers(c)
        val provider = chain.firstOrNull() ?: "library"
        return BookPreparation.Source(c, provider=="gemini", provider, chain)
    }

    @Test fun lookupAloneNeverAllowsLlm() {
        for (c in listOf(codex, codex.copy(mode=LlmMode.GEMINI), LlmConfig())) {
            val selected = source(c)
            val read = BookCloudPolicy.resolve(selected, BookCloudPolicy.consent(selected.searchOnly()))
            assertEquals("library", read.provider)
            assertTrue(read.providers.isEmpty())
        }
    }

    @Test fun explicitChoiceNeverRequiresContributionAndDoesNotAddFallback() {
        for (c in listOf(codex, codex.copy(mode=LlmMode.GEMINI))) {
            val selected = source(c)
            val approved = BookCloudPolicy.resolve(selected, BookCloudPolicy.consent(selected))
            assertEquals(listOf(if (c.mode==LlmMode.CUSTOM) "custom" else "gemini"), approved.providers)
        }
        assertTrue(BookCloudPolicy.providers(LlmConfig()).isEmpty())
    }

    @Test fun approvalDoesNotFollowAChangedModelOrEndpoint() {
        val permission = BookCloudPolicy.consent(source(codex))
        for (changed in listOf(codex.copy(customEndpoint="https://other.invalid"),
            codex.copy(customModel="codex/gpt-6-luna@max"), codex.copy(mode=LlmMode.GEMINI))) {
            assertEquals("library", BookCloudPolicy.resolve(source(changed), permission).provider)
        }
    }

    @Test fun queuedLookupMissNeverAutoResumes() {
        val item=BookQueue.Entry("id","test",File("book"),true,false,false,false,0,
            pausedReason="retry",needsApproval="нет разметки")
        assertFalse(item.paused)
        assertFalse(item.canStart(false))
        assertFalse(item.canStart(true))
    }

    @Test fun distinguishMissingUnavailableAndDisabled() {
        val outcomes=setOf(BookCloudPolicy.missingMessage(true,true,true),
            BookCloudPolicy.missingMessage(true,false,true), BookCloudPolicy.missingMessage(false,false,true))
        assertEquals(3,outcomes.size)
        assertTrue(BookCloudPolicy.missingMessage(true,false,false).contains("настройте модель"))
    }
}
