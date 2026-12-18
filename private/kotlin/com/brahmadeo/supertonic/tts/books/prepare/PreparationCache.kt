package com.brahmadeo.supertonic.tts.books.prepare

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Disk usage, not the number of hits in the active preparation. */
internal data class PreparationCache(val bytes: Long, val files: Int) {
    val label get() = "Кэш подготовки: ${size(bytes)} · файлов: $files"

    companion object {
        private val revision = MutableStateFlow(0L)
        val changes = revision.asStateFlow()
        fun changed() = revision.update { it + 1 }

        fun size(bytes: Long): String = when {
            bytes < 1024 -> "$bytes Б"
            bytes < 1048576 -> "%.1f КБ".format(bytes / 1024.0)
            else -> "%.2f МБ".format(bytes / 1048576.0)
        }

        fun read(root: File): PreparationCache {
            var bytes = 0L
            var files = 0
            root.walkTopDown().forEach { file ->
                if (!file.name.endsWith(".tmp") && file.isFile) {
                    bytes += file.length()
                    files++
                }
            }
            return PreparationCache(bytes, files)
        }
    }
}
