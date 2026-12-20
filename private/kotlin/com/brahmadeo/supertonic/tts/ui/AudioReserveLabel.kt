package com.brahmadeo.supertonic.tts.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.brahmadeo.supertonic.tts.SupertonicTTS
import kotlinx.coroutines.delay

/** Display only actual unplayed samples, not the configured target or queued text. */
@Composable
internal fun AudioReserveLabel(always: Boolean = false) {
    val owner = LocalView.current.findViewTreeLifecycleOwner() ?: return
    val millis by produceState(0L, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = SupertonicTTS.aheadMillis()
                delay(1_000L)
            }
        }
    }
    if (!always && millis == 0L) return
    val seconds = if (millis in 1..999) "< 1" else (millis / 1_000).toString()
    Text("Запас аудио: $seconds с", style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary, maxLines = 1)
}
