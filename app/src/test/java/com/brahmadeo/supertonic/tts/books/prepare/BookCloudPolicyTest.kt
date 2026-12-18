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

    private val all = codex.copy(customModel = "other", ollamaModel = "cloud", ollamaKey = "test",
        apinexKey = "test", tokenharborKey = "test", deepseekKey = "test", priority = listOf("gemini", "custom"))

    @Test fun manualBookChoiceDoesNotInheritReadingBackups() {
        for (mode in listOf(LlmMode.CUSTOM, LlmMode.OLLAMA, LlmMode.GEMINI, LlmMode.DEEPSEEK,
            LlmMode.APINEX, LlmMode.TOKENHARBOR)) {
            val config = all.copy(mode = mode)
            assertEquals(listOf(mode.name.lowercase()), BookCloudPolicy.providers(config))
        }
    }

    @Test fun unconfiguredManualServerDoesNotPromoteAnotherProvider() {
        val missing = listOf(all.copy(customEndpoint = ""), all.copy(mode = LlmMode.OLLAMA, ollamaKey = ""),
            all.copy(mode = LlmMode.GEMINI, geminiModel = ""), all.copy(mode = LlmMode.DEEPSEEK, deepseekKey = ""),
            all.copy(mode = LlmMode.APINEX, apinexKey = ""), all.copy(mode = LlmMode.TOKENHARBOR, tokenharborKey = ""))
        val approved = BookCloudPolicy.consent(source(all.copy(mode = LlmMode.GEMINI)))
        for (config in missing) {
            assertTrue(BookCloudPolicy.providers(config).isEmpty())
            assertEquals("library", BookCloudPolicy.resolve(source(config), approved).provider)
        }
    }

    @Test fun automaticPriorityAndQueuedConsentRemainSeparate() {
        for (mode in listOf(LlmMode.AUTO, LlmMode.OFF, LlmMode.LOCAL)) {
            val config = all.copy(mode = mode)
            val selected = source(config)
            assertEquals(listOf("gemini", "custom"), selected.providers.take(2))
            val approved = BookCloudPolicy.consent(selected)
            assertEquals(listOf("gemini"), BookCloudPolicy.resolve(selected, approved).providers)
            val changed = source(config.copy(geminiKey = ""))
            assertEquals("custom", changed.provider)
            assertEquals("library", BookCloudPolicy.resolve(changed, approved).provider)
        }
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
