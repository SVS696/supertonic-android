package com.brahmadeo.supertonic.tts

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.brahmadeo.supertonic.tts.utils.UpdateChecker
import com.brahmadeo.supertonic.tts.utils.UpdateInstaller
import com.brahmadeo.supertonic.tts.utils.UpdateProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Retain the single in-flight transfer across activity recreation, not the activity itself. */
internal class UpdateDownloadModel : ViewModel() {
    data class State(val release: UpdateChecker.Update, val progress: UpdateProgress,
                     val ready: File? = null, val failed: Boolean = false)
    val state = MutableStateFlow<State?>(null)
    private var verified: File? = null

    fun start(context: Context, release: UpdateChecker.Update) {
        val initial = State(release, UpdateProgress("Подготовка загрузки…"))
        if (!state.compareAndSet(null, initial)) return
        val app = context.applicationContext
        viewModelScope.launch {
            try {
                val file = UpdateInstaller.download(app, release) { state.value = State(release, it) }
                verified = file
                state.value = State(release, UpdateProgress("Открываю установщик…"), file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(when (e) {
                    is java.net.SocketTimeoutException -> "Сервер не ответил вовремя. Повторите загрузку."
                    is java.net.UnknownHostException -> "Сервер недоступен. Проверьте подключение к интернету."
                    is java.io.IOException -> if (e.message.orEmpty().contains("ENOSPC")) "Не хватает места для APK."
                        else "Не удалось скачать APK. Проверьте соединение и свободное место."
                    is IllegalStateException, is IllegalArgumentException -> e.message ?: "Не удалось проверить APK."
                    else -> "Ошибка загрузки APK: ${e.javaClass.simpleName}"
                })
            }
        }
    }

    fun fail(reason: String) {
        verified = null
        state.value?.let { state.value = State(it.release, UpdateProgress(reason), failed = true) }
    }

    fun waitForPermission() {
        state.value?.let { state.value = State(it.release, UpdateProgress("Ожидаю разрешения на установку…")) }
    }

    fun permissionResult(granted: Boolean) {
        val file = verified ?: return
        if (!granted) fail("Android не разрешил установку из Skaz SVS.")
        else state.value?.let { state.value = State(it.release, UpdateProgress("Открываю установщик…"), file) }
    }

    fun clear() { verified = null; state.value = null }
}
