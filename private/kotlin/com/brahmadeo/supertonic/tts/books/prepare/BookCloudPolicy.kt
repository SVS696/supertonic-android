package com.brahmadeo.supertonic.tts.books.prepare

import com.brahmadeo.supertonic.tts.llm.LlmConfig
import com.brahmadeo.supertonic.tts.llm.LlmMode
import com.brahmadeo.supertonic.tts.llm.cloudOrder
import com.brahmadeo.supertonic.tts.llm.cloudReady

/** A library search never grants permission to send book text or publish results. */
internal object BookCloudPolicy {
    const val SEARCH_ONLY = ""
    fun providers(c: LlmConfig): List<String> {
        val order = when (c.mode) {
            // These modes control live reading. Books keep their separate consent step.
            LlmMode.OFF, LlmMode.LOCAL -> c.copy(mode = LlmMode.AUTO).cloudOrder()
            LlmMode.AUTO -> c.cloudOrder()
            // In manual mode cloudOrder starts with the selected provider, even if not configured.
            // Restrict before filtering so a missing key cannot promote a paid backup.
            else -> c.cloudOrder().take(1)
        }
        return order.filter { provider ->
            if (provider == "ollama") {
                val url = runCatching { java.net.URI(c.ollamaEndpoint) }.getOrNull()
                c.ollamaModel.isNotBlank() && url?.scheme == "https" && !url.host.isNullOrBlank() &&
                    (c.ollamaKey.isNotBlank() || !url.host.equals("ollama.com", true))
            } else c.cloudReady(provider)
        }
    }

    /** Persist only a digest, never the API key or the address of a private server. */
    fun consent(source: BookPreparation.Source): String {
        if (source.provider == "library") return SEARCH_ONLY
        val endpoint = when(source.provider) {
            "custom" -> source.config.customEndpoint
            "ollama" -> source.config.ollamaEndpoint
            else -> ""
        }
        return BookPreparationPlan.hash("${source.provider}\n${source.label}\n$endpoint".toByteArray())
    }

    fun resolve(source: BookPreparation.Source, permission: String): BookPreparation.Source =
        if (permission.isNotEmpty() && permission == consent(source)) source.primaryOnly()
        else source.searchOnly()

    fun missingMessage(enabled: Boolean, failed: Boolean, hasModel: Boolean) = when {
        !enabled -> "Поиск в базе Skaz выключен."
        failed -> "Не удалось получить разметку из базы Skaz."
        else -> "В базе Skaz нет подходящей разметки."
    } + if (hasModel) " Можно подготовить книгу через LLM после подтверждения."
        else " Для самостоятельной подготовки настройте модель LLM."
}
