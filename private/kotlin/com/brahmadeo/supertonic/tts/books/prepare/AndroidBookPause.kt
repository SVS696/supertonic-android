package com.brahmadeo.supertonic.tts.books.prepare

import org.json.JSONObject

/** The queue keeps the original provider consent. Never infer an Android pause from an old stop. */
internal object AndroidBookPause {
    const val REASON = "Android ограничил фоновую работу"
    const val DELAY = 60_000L
    fun restricted(error: Throwable): Boolean = generateSequence(error) { it.cause }.any {
        it.javaClass.simpleName == "ForegroundServiceStartNotAllowedException" ||
            (it is IllegalStateException && it.message.orEmpty().contains("Time limit already exhausted"))
    }

    fun save(entry: JSONObject, now: Long, folders: List<String>): JSONObject = entry
        .put("stopped", false).put("paused", REASON).put("resume_at", now + DELAY)
        .put("android_pause", true).put("pinned", org.json.JSONArray(folders))

    fun manual(entry: JSONObject): JSONObject = entry.apply {
        remove("paused"); remove("resume_at"); remove("android_pause"); remove("pinned")
        put("stopped", true); put("chain", false)
    }

    fun eligible(entry: BookQueue.Entry) = entry.androidPause && entry.paused
}
