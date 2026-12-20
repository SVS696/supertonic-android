package com.brahmadeo.supertonic.tts.utils

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Downloads and verifies a release APK before handing it to Android's installer. */
object UpdateInstaller {
    private const val TAG = "UpdateInstaller"

    /** Downloaded APKs already installed (or older): deleted at start, they were never removed before (~330 MB). */
    fun cleanup(context: Context) {
        val directory = File(context.cacheDir, "updates")
        val installed = runCatching { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(
            context.packageManager.getPackageInfo(context.packageName, 0)) }.getOrNull() ?: return
        directory.listFiles()?.forEach { file ->
            if (file.name.endsWith(".part.apk")) return@forEach
            val code = runCatching { context.packageManager.getPackageArchiveInfo(file.path, 0)
                ?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it) } }.getOrNull()
            if (code == null || code <= installed) file.delete()
        }
    }

    internal suspend fun download(context: Context, update: UpdateChecker.Update, report: (UpdateProgress) -> Unit): File = withContext(Dispatchers.IO) {
        val address = requireNotNull(update.apkUrl) { "Для этого устройства нет APK." }
        val expected = requireNotNull(update.apkSha256) { "У выпуска нет контрольной суммы SHA-256." }
        val parsed = URL(address)
        require(parsed.protocol == "https" && parsed.host == "github.com" &&
            parsed.path.startsWith("/${UpdateChecker.REPO}/releases/download/", ignoreCase = true)) { "Недопустимый адрес обновления." }
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val name = update.tag.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = File(directory, "Supertonic-$name.apk")
        val transfer = ReleaseTransfer(expected, report, { checkPackage(context, it) }, { ensureActive() })
        if (transfer.cached(target)) return@withContext target
        report(UpdateProgress("Подключаюсь к GitHub…"))
        val part = File(directory, "$name.part.apk")
        part.delete()
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
        }
        try {
            check(connection.responseCode == 200) { "Сервер загрузки вернул HTTP ${connection.responseCode}." }
            connection.inputStream.use { input ->
                transfer.receive(input, connection.contentLengthLong, part, target)
            }
            Log.i(TAG, "Verified release ${update.tag}")
            target
        } finally {
            connection.disconnect()
        }
    }

    @Suppress("DEPRECATION")
    private fun checkPackage(context: Context, file: File) {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageArchiveInfo(
                file.absolutePath, android.content.pm.PackageManager.PackageInfoFlags.of(0)
            )
        } else context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        check(info?.packageName == context.packageName) { "Не удалось подтвердить, что APK предназначен для Skaz SVS." }
    }
}
