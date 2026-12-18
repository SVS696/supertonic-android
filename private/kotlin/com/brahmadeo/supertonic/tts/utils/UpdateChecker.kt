package com.brahmadeo.supertonic.tts.utils

import android.content.Context
import com.brahmadeo.supertonic.tts.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Only published, stable APK releases from this fork; models still come from upstream. */
object UpdateChecker {
    internal const val REPO = "SVS696/supertonic-android"
    private const val RELEASES_API = "https://api.github.com/repos/$REPO/releases"
    private const val PREFS = "SupertonicPrefs"
    private const val KEY_LAST_CHECK = "update_last_check_ms"
    private const val KEY_SKIPPED_TAG = "update_skipped_tag"
    // At most one check per hour, even if the app is opened repeatedly.
    private const val CHECK_INTERVAL_MS = 60L * 60 * 1000

    data class Update(
        val tag: String,
        val name: String,
        val notes: String,
        val htmlUrl: String,
        /** Direct APK matching this device's primary ABI, or null if absent. */
        val apkUrl: String?,
        /** GitHub's SHA-256 digest of the selected APK. */
        val apkSha256: String?,
    )

    /** Manual checks ignore both the hourly throttle and skipped tags. Errors propagate to the UI. */
    suspend fun check(context: Context, force: Boolean = false): Update? = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong(KEY_LAST_CHECK, 0) < CHECK_INTERVAL_MS) return@withContext null

        val latest = fetchLatest()
        // Only successful checks count toward the hourly automatic limit.
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        latest?.takeIf { isNewer(it.tag, BuildConfig.VERSION_NAME) &&
            (force || it.tag != prefs.getString(KEY_SKIPPED_TAG, null)) }
    }

    fun skipVersion(context: Context, tag: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SKIPPED_TAG, tag).apply()
    }

    private fun fetchLatest(): Update? {
        val conn = (URL(RELEASES_API + "?per_page=10").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            useCaches = false
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 8000
            readTimeout = 8000
        }
        try {
            val status = conn.responseCode
            kotlin.check(status == 200) { "GitHub HTTP $status" }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return latestRelease(body, android.os.Build.SUPPORTED_ABIS)
        } finally {
            conn.disconnect()
        }
    }

    internal fun latestRelease(body: String, abis: Array<String>): Update? {
        val arr = org.json.JSONArray(body)
        var newest: Update? = null
        for (i in 0 until arr.length()) {
            val rel = arr.getJSONObject(i)
            if (rel.optBoolean("draft", false) || rel.optBoolean("prerelease", false)) continue
            val tag = rel.getString("tag_name")
            if (parse(tag) == null) continue
            val candidate = rel.toUpdate(abis)
            if (candidate.apkUrl == null) continue
            if (newest == null || isNewer(candidate.tag, newest.tag)) newest = candidate
        }
        return newest
    }

    private fun JSONObject.toUpdate(abis: Array<String>): Update {
        val tag = getString("tag_name")
        val assets = getJSONArray("assets")
        val apks = (0 until assets.length()).map { assets.getJSONObject(it) }
            .filter { it.getString("name").endsWith(".apk") }
        val selected = (abis.asList() + "universal").firstNotNullOfOrNull { abi ->
            apks.firstOrNull { it.getString("name").contains(abi) && !(abi == "x86" && it.getString("name").contains("x86_64")) }
        }
        val apkUrl = selected?.getString("browser_download_url")?.also {
            kotlin.check(it.startsWith("https://github.com/$REPO/releases/download/", ignoreCase = true))
        }
        val apkSha256 = selected?.optString("digest")?.removePrefix("sha256:")
            ?.takeIf { it.matches(Regex("[a-fA-F0-9]{64}")) }
        return Update(
            tag = tag,
            name = optString("name").ifEmpty { tag },
            notes = if (isNull("body")) "" else optString("body").trim(),
            htmlUrl = optString("html_url"),
            apkUrl = apkUrl,
            apkSha256 = apkSha256,
        )
    }

    /**
     * Semver-ish comparison that understands the project's `X.Y.Z-betaN`
     * scheme. A release with no pre-release suffix outranks the same X.Y.Z
     * with one (4.0.0 > 4.0.0-beta4 > 4.0.0-beta3). Leading "v" is ignored.
     */
    internal fun isNewer(remoteTag: String, localVersion: String): Boolean {
        val r = parse(remoteTag) ?: return false
        val l = parse(localVersion) ?: return false
        for (k in 0 until 3) {
            if (r.nums[k] != l.nums[k]) return r.nums[k] > l.nums[k]
        }
        // Equal X.Y.Z — compare pre-release. No suffix = final = highest.
        if (r.pre == null && l.pre == null) return false
        if (r.pre == null) return true   // remote final > local pre-release
        if (l.pre == null) return false  // remote pre-release < local final
        for (k in 0 until maxOf(r.pre.size,l.pre.size)) {
            val remote=r.pre.getOrElse(k) { 0 };val local=l.pre.getOrElse(k) { 0 }
            if(remote!=local) return remote>local
        }
        return false
    }

    private data class Parsed(val nums: IntArray, val pre: IntArray?)

    private fun parse(version: String): Parsed? {
        val v = version.trim().removePrefix("v").removePrefix("V")
        val dash = v.indexOf('-')
        val core = if (dash >= 0) v.substring(0, dash) else v
        if (!core.matches(Regex("\\d+(?:\\.\\d+){0,2}"))) return null
        val suffix = if (dash >= 0) v.substring(dash + 1) else null
        val parts = core.split('.')
        if (parts.isEmpty()) return null
        val nums = IntArray(3)
        for (k in 0 until 3) {
            nums[k] = parts.getOrNull(k)?.toIntOrNull() ?: 0
        }
        // Dotted beta revisions compare numerically: beta4.10 > beta4.9.2.
        // A suffix with no number (plain "beta") sorts as zero.
        val pre = suffix?.let { s ->
            val digits = s.dropWhile { !it.isDigit() }
            if (digits.isEmpty()) intArrayOf(0) else {
                val values=digits.split('.').map { it.toIntOrNull() ?: return null }
                values.toIntArray()
            }
        }
        return Parsed(nums, pre)
    }
}
