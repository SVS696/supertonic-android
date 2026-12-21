package com.brahmadeo.supertonic.tts.llm

import android.content.Context
import com.brahmadeo.supertonic.tts.SupertonicTTS
import com.brahmadeo.supertonic.tts.books.BookLibrary
import com.brahmadeo.supertonic.tts.books.BookMatcher
import com.brahmadeo.supertonic.tts.books.BookVoices
import com.brahmadeo.supertonic.tts.books.PreparedText
import com.brahmadeo.supertonic.tts.utils.AssetManager
import com.brahmadeo.supertonic.tts.utils.SpeechPreparationCache
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Only consume the imported book's own data. Do not feed BookMatcher, advance dialogue turns,
 * enqueue TTS requests, or send future paragraphs to a provider. */
internal object BookAudioAhead {
    private val worker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(1),
        { Thread(it, "BookLookahead").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } },
        ThreadPoolExecutor.DiscardOldestPolicy())
    private val generation = AtomicLong()
    private val sequence = AtomicLong()
    private val window = AheadWindow()
    private fun owner(text: String, stamp: Long) = "book:$stamp:" + SpeechTextTrace.fingerprint(text)

    fun clear() {
        generation.incrementAndGet()
        sequence.incrementAndGet()
        worker.queue.clear()
        BookLookahead.clear()
        window.retain(emptySet()).forEach(SupertonicTTS::releaseAheadCache)
    }

    fun consumed(text: String) {
        val key = owner(text, generation.get())
        if (window.release(key)) SupertonicTTS.releaseAheadCache(key)
    }

    fun advance(context: Context, book: Long?, text: String, voice: String, rate: Float, steps: Int, single: Boolean) {
        val ctx = context.applicationContext
        val prefs = ctx.getSharedPreferences("SupertonicPrefs", 0)
        if (book == null || !prefs.getBoolean("reader_early_prepare", true) ||
            !prefs.getBoolean("book_audio_ahead", true) || !AssetManager.isRussianModel(ctx)) {
            clear()
            return
        }
        val stamp = generation.get()
        val revision = SpeechPreparationCache.generation
        val turn = sequence.incrementAndGet()
        val target = if (prefs.getInt("book_audio_seconds", 30) == 60) 60_000L else 30_000L
        fun expired() = stamp != generation.get() || revision != SpeechPreparationCache.generation
        fun obsolete() = expired() || sequence.get() != turn
        worker.execute {
            try {
                if (obsolete()) return@execute
                val lines = BookLookahead.next(ctx, book, text, if (target == 60_000L) 40 else 24)
                if (obsolete()) return@execute
                val remaining = lines.mapTo(linkedSetOf()) { owner(it.text, stamp) }
                window.retain(remaining).forEach(SupertonicTTS::releaseAheadCache)
                if (lines.isEmpty()) return@execute
                val pkg = BookLibrary.get(ctx, book) ?: return@execute
                val multi = !single && LlmSettings.multiVoiceEnabled(ctx)
                for (line in lines) {
                    if (obsolete() || SupertonicTTS.aheadMillis() >= target) break
                    val spoken = PreparedText.prepare(pkg.prepared, line.text) ?: continue
                    val key = owner(line.text, stamp)
                    if (window.contains(key)) continue
                    val cast = if (multi) BookVoices.context(ctx, BookMatcher.Position(book, line.section), line.text) else null
                    val plan = if (cast == null) emptyList() else pkg.replies.resolve(spoken, line.before) { role, who ->
                        cast.voiceOf(role, who)
                    }.orEmpty()
                    // Uncertain dialogue may require live turn-taking. Never guess its speaker.
                    if (multi && plan.isEmpty() && com.brahmadeo.supertonic.tts.books.ReplyIndex.isDialogue(line.text)) continue
                    val voices = if (cast != null && plan.isEmpty())
                        listOf(VoiceRoleText(spoken, VoiceRole.AUTHOR, voice = cast.voiceOf(VoiceRole.AUTHOR, null))) else plan
                    if (obsolete() || !window.claim(key)) continue
                    if (expired()) { window.release(key); break }
                    // Preparing the first real line also warms its character's voice, with no dummy playback.
                    ReaderAudioAhead.predict(ctx, PreparedSpeechText(spoken, true, voices), voice, rate, steps,
                        single, key, target, ::expired, { window.contains(key) }, { window.release(key) })
                }
            } catch (e: Exception) {
                android.util.Log.w("BookAhead", "Prediction unavailable: ${e.javaClass.simpleName}")
            }
        }
    }
}
