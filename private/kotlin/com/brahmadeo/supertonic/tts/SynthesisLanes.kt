package com.brahmadeo.supertonic.tts

/**
 * Admission only; never hold the gate during inference, playback callbacks or engine disposal.
 * Native inference is cooperative: interrupt another phrase only at its next safe engine checkpoint.
 */
internal class SynthesisLanes {
    enum class Lane { TERA, POCKET, EXCLUSIVE }
    private class Ticket(val lane: Lane, val key: String?, val live: Boolean, val parallel: Boolean) {
        @Volatile var yieldRequested = false
        fun conflicts(other: Ticket) = lane == other.lane || !parallel || !other.parallel ||
            lane == Lane.EXCLUSIVE || other.lane == Lane.EXCLUSIVE
    }

    private val gate = Object()
    private val running = mutableListOf<Ticket>()
    private val foreground = mutableListOf<Ticket>()
    private val background = ThreadLocal<Ticket>()
    private val obsolete = ThreadLocal<() -> Boolean>()

    fun foregroundBusy() = synchronized(gate) { foreground.isNotEmpty() || running.any { it.live } }
    fun shouldStop() = background.get()?.yieldRequested == true || obsolete.get()?.invoke() == true

    fun <T> whilePreparing(stale: () -> Boolean, work: () -> T): T {
        val prior = obsolete.get()
        obsolete.set(stale)
        try { return work() } finally { if (prior == null) obsolete.remove() else obsolete.set(prior) }
    }

    fun <T> run(lane: Lane, key: String?, live: Boolean, parallel: Boolean,
                cancelled: () -> Boolean, work: () -> T): T? {
        val ticket = Ticket(lane, key, live, parallel)
        synchronized(gate) {
            if (live) {
                foreground.add(ticket)
                // Never abort the same PCM computation: after the wait, re-check the cache.
                for (other in running) if (!other.live && ticket.conflicts(other) &&
                    (key == null || key != other.key)) other.yieldRequested = true
            }
            try {
                while (running.any(ticket::conflicts) || (!live && foreground.any(ticket::conflicts))) {
                    if (cancelled()) return null
                    gate.wait(50)
                }
                if (cancelled()) return null
                running.add(ticket)
            } finally {
                if (live) { foreground.remove(ticket); gate.notifyAll() }
            }
        }
        if (!live) background.set(ticket)
        try {
            return work()
        } finally {
            if (!live) background.remove()
            synchronized(gate) { running.remove(ticket); gate.notifyAll() }
        }
    }

    companion object {
        // Leave headroom for native weights and one inference workspace beyond Android's low-memory mark.
        fun allowOverlap(cores: Int, heapFree: Long, available: Long, threshold: Long, low: Boolean): Boolean =
            !low && cores >= 6 && heapFree >= 64L * 1024 * 1024 && available - threshold >= 1024L * 1024 * 1024
    }
}
