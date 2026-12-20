package com.brahmadeo.supertonic.tts.llm

import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** One bounded backlog per engine. Actual reader requests outrank predictions, then preserve order.
 * Jobs are cache producers, never playback callbacks. No audio arrays are retained in these queues. */
internal class AheadDispatch(name: String) {
    internal class Work(val predicted: Boolean, val order: Long, val action: () -> Unit) : Runnable, Comparable<Work> {
        override fun run() = action()
        override fun compareTo(other: Work): Int =
            compareValuesBy(this, other, { it.predicted }, { it.order })
    }
    private val sequence = AtomicLong()
    private val executor = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, PriorityBlockingQueue<Runnable>(),
        { Thread(it, name).apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } },
        ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }

    @Synchronized fun offer(predicted: Boolean, action: () -> Unit): Boolean {
        if (executor.queue.size >= if (predicted) 48 else 256) return false
        executor.execute(Work(predicted, sequence.getAndIncrement(), action))
        return true
    }
    fun clear() = executor.queue.clear()
}

/** Keys refer to upcoming *text*, not playback position. A repeated short line never supplies
 * a voice directly: the foreground must still match the full PCM key, including style and gain. */
internal class AheadWindow {
    private val upcoming = linkedSetOf<String>()
    @Synchronized fun retain(window: Set<String>): List<String> {
        val removed = upcoming.filterNot { it in window }
        upcoming.retainAll(window)
        return removed
    }
    @Synchronized fun claim(id: String) = upcoming.add(id)
    @Synchronized fun contains(id: String) = id in upcoming
    @Synchronized fun release(id: String) = upcoming.remove(id)
}
