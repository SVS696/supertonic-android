package com.brahmadeo.supertonic.tts.utils

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal data class UpdateProgress(
    val label: String,
    val bytes: Long = 0,
    val total: Long = 0,
    val speed: Long? = null,
) {
    val percent: Int? get() = if (total > 0) ((bytes * 100 / total).toInt().coerceIn(0, 100)) else null
    fun detail(): String = buildString {
        percent?.let { append("$it% · ") }
        append("%.1f".format(bytes / 1e6))
        if (total > 0) append(" из %.1f".format(total / 1e6))
        append(" МБ")
        speed?.let { append(if (it < 100_000) " · %.1f КБ/с".format(it / 1e3) else " · %.2f МБ/с".format(it / 1e6)) }
    }
}

/** Only a complete, verified file can be handed to the package installer. */
internal class ReleaseTransfer(
    private val expected: String,
    private val report: (UpdateProgress) -> Unit,
    private val checkPackage: (File) -> Unit,
    private val active: () -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val maxBytes = 250L * 1024 * 1024

    fun cached(file: File): Boolean {
        if (!file.isFile || file.length() !in 1..maxBytes) return false
        report(UpdateProgress("Проверяю SHA-256 скачанного APK…"))
        if (!matches(file)) return false
        verifyPackage(file)
        return true
    }

    private fun matches(file: File): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                active()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.equals(expected, ignoreCase = true)
    }

    private fun verifyPackage(file: File) {
        report(UpdateProgress("Проверяю пакет приложения…"))
        checkPackage(file)
        active()
    }

    fun receive(input: InputStream, total: Long, part: File, target: File): File {
        var bytes = 0L
        var previous = 0L
        var stamp = now()
        fun emit(current: Long = now()) {
            val elapsed = current - stamp
            if (previous != 0L && bytes == previous) return
            val speed = if (elapsed > 0 && bytes > 0) (bytes - previous) * 1000 / elapsed else null
            report(UpdateProgress("Скачиваю обновление…", bytes, total, speed))
            stamp = current
            previous = bytes
        }
        try {
            check(total <= maxBytes) { "Размер APK превышает 250 МБ." }
            emit()
            part.outputStream().use { out ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    active()
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes += count
                    check(bytes <= maxBytes) { "Размер APK превышает 250 МБ." }
                    out.write(buffer, 0, count)
                    val current = now()
                    if (current - stamp >= 400L) emit(current)
                }
            }
            emit()
            check(bytes > 0 && (total <= 0 || bytes == total)) { "Загрузка прервалась. APK получен не полностью." }
            report(UpdateProgress("Проверяю SHA-256…"))
            check(matches(part)) { "Контрольная сумма SHA-256 не совпала. APK не установлен." }
            verifyPackage(part)
            check(part.renameTo(target)) { "Не удалось сохранить APK. Проверьте свободное место." }
            return target
        } finally {
            part.delete()
        }
    }
}
