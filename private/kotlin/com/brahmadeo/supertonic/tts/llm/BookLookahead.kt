package com.brahmadeo.supertonic.tts.llm

import android.content.Context
import com.brahmadeo.supertonic.tts.books.BookFingerprint
import com.brahmadeo.supertonic.tts.books.BookLibrary
import com.brahmadeo.supertonic.tts.books.PreparedText
import com.brahmadeo.supertonic.tts.books.ReplyIndex
import com.brahmadeo.supertonic.tts.books.smart.SmartLibrary
import com.brahmadeo.supertonic.tts.books.smart.SmartText
import com.brahmadeo.supertonic.tts.utils.BookTextSpacing
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference

/** Predict text only. Never advance the reader, record a playback position, or request an LLM. */
internal object BookLookahead {
    data class Line(val text: String, val before: List<String>, val section: String)

    // SmartLibrary owns the single cached book. Do not retain it after eviction. Replacing the token
    // also prevents a worker that was locating a sentence during Stop from restoring the old cursor.
    private class State(val book: Long = -1, text: SmartText? = null, val cursor: Cursor = Cursor()) {
        val source = WeakReference(text)
    }
    private val current = AtomicReference(State())
    fun clear() { current.set(State()) }

    fun next(ctx: Context, book: Long, text: String, limit: Int): List<Line> {
        if (limit <= 0 || text.isBlank() || text.length > 6000) return emptyList()
        val previous = current.get()
        return try {
            val pkg = BookLibrary.get(ctx, book) ?: return emptyList()
            val smart = SmartLibrary.plain(ctx, pkg.contentSha256) ?: return emptyList()
            if (pkg.sections.size != smart.sections.size) return emptyList()
            val cursor = if (previous.book == book && previous.source.get() === smart) previous.cursor.copy() else Cursor()
            val lines = cursor.follow(smart, text, limit, { pkg.sections[it].id }) { hash ->
                SmartLibrary.lookup(ctx, listOf(hash)).singleOrNull()?.takeIf { it.key == pkg.contentSha256 }?.paragraph
            }
            if (current.compareAndSet(previous, State(book, smart, cursor))) lines else emptyList()
        } catch (_: Exception) {
            current.compareAndSet(previous, State())
            emptyList()
        }
    }

    private const val MAX_PARAGRAPH = 16_384
    private val spaces = Regex("[\\s\\p{Z}]+")
    private fun canonical(s: String) = BookTextSpacing.canonical(s).replace("\u0301", "")
        .trim().trimStart('—','–','-').trimStart().lowercase().replace('ё','е').replace(spaces, " ")

    internal data class Cursor(private var paragraph: Int = -1, private var sentence: Int = 0) {
        /** A cold start or seek needs a unique database hit, confirmed against the complete sentence.
         * A short reply like «Да.» can continue the immediately preceding anchor, never seed one. */
        fun follow(book: SmartText, input: String, limit: Int, sectionId: (Int) -> String,
                   locate: (Long) -> Int?): List<Line> {
            fun source(p: Int): String {
                val section = book.sectionOf(p)
                return book.sections[section].paragraphs[p - book.starts[section]]
            }
            fun sentences(p: Int): List<String> {
                if (p !in 0 until book.paragraphs) return emptyList()
                val raw = source(p)
                if (raw.length > MAX_PARAGRAPH) return emptyList()
                return PreparedText.pieces(raw).map { it.text.trim() }.filter { it.isNotEmpty() }
            }
            val wanted = PreparedText.pieces(input).map { canonical(it.text) }.filter { it.isNotEmpty() }
            val oldParagraph = paragraph
            val oldSentence = sentence
            paragraph = -1; sentence = 0
            if (wanted.isEmpty() || limit <= 0) return emptyList()
            fun matches(lines: List<String>, index: Int) = index + wanted.size <= lines.size &&
                wanted.indices.all { j -> canonical(lines[index + j]) == wanted[j] }

            var p = oldParagraph
            var lines = sentences(p)
            var index = oldSentence
            if (!matches(lines, index)) {
                val hash = BookFingerprint.sentences(input).firstOrNull() ?: return emptyList()
                p = locate(hash) ?: return emptyList()
                lines = sentences(p)
                index = lines.indices.singleOrNull { matches(lines, it) } ?: return emptyList()
            }
            index += wanted.size
            val prior = ArrayDeque<String>()
            fun append(s: String) {
                for (word in ReplyIndex.words(s)) {
                    prior.addLast(word)
                    if (prior.size >= ReplyIndex.WINDOW) prior.removeFirst()
                }
            }
            for (i in 0 until index) append(lines[i])
            // Several one-word replies can span more than one paragraph.
            for (back in 1..minOf(p, ReplyIndex.WINDOW - 1)) {
                val need = ReplyIndex.WINDOW - 1 - prior.size
                if (need == 0) break
                for (word in ReplyIndex.words(source(p - back).takeLast(512)).takeLast(need).asReversed())
                    prior.addFirst(word)
            }
            val result = mutableListOf<Line>()
            var budget = 32_000
            while (result.size < minOf(limit, 128)) {
                if (index == lines.size) {
                    lines = sentences(++p)
                    if (lines.isEmpty()) break
                    index = 0
                }
                val next = lines[index]
                if (next.length > minOf(budget, 6000) || next.none { it.isLetterOrDigit() }) break
                if (result.isEmpty()) { paragraph = p; sentence = index }
                result.add(Line(next, prior.toList(), sectionId(book.sectionOf(p))))
                budget -= next.length
                append(next)
                index++
            }
            return result
        }
    }
}
