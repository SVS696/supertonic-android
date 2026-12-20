package com.brahmadeo.supertonic.tts

import com.brahmadeo.supertonic.tts.SynthesisLanes.Lane
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class SynthesisLanesTest {
    private val gate = SynthesisLanes()
    private fun CountDownLatch.waitForSignal() = check(await(5, TimeUnit.SECONDS))

    @Test fun liveVoiceCanOverlapDifferentEngineOnlyWithResources() {
        for (parallel in listOf(true, false)) {
            val pool = Executors.newSingleThreadExecutor()
            val active = CountDownLatch(1)
            val release = CountDownLatch(1)
            try {
                val job = pool.submit<Boolean> {
                    gate.run(Lane.POCKET, "ahead", false, parallel, { false }) {
                        active.countDown()
                        if (parallel) release.waitForSignal()
                        else while (!gate.shouldStop() && !Thread.currentThread().isInterrupted) Thread.sleep(1)
                        gate.shouldStop()
                    }!!
                }
                active.waitForSignal()
                assertFalse(gate.foregroundBusy())
                gate.run(Lane.TERA, "live", true, true, { false }) {
                    assertTrue(gate.foregroundBusy())
                    assertFalse(gate.shouldStop())
                    release.countDown()
                }
                assertEquals(!parallel, job.get(5, TimeUnit.SECONDS))
                assertFalse(gate.foregroundBusy())
            } finally { release.countDown(); pool.shutdownNow() }
        }
    }

    @Test(timeout = 10000) fun preemptOnlyObsoletePhraseAndDoNotLeakCancellationToNextRequest() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            for (key in listOf("other","same")) {
                val active = CountDownLatch(1)
                val job = pool.submit<Boolean> {
                    val cancelled = gate.run(Lane.TERA, key, false, true, { false }) {
                        active.countDown()
                        while (!gate.foregroundBusy() && !Thread.currentThread().isInterrupted) Thread.sleep(1)
                        gate.shouldStop()
                    }
                    assertFalse(gate.shouldStop())
                    cancelled!!
                }
                active.waitForSignal()
                gate.run(Lane.TERA, "same", true, true, { false }) { assertFalse(gate.shouldStop()) }
                assertEquals(key != "same", job.get(5,TimeUnit.SECONDS))
            }
        } finally { pool.shutdownNow() }
    }

    @Test fun cancelledQueueAndFailedWorkerReleaseGate() {
        gate.whilePreparing({true}) {
            assertNull(gate.run(Lane.POCKET, "stale", false, true, gate::shouldStop) { 1 })
        }
        assertFalse(gate.shouldStop())
        assertTrue(runCatching { gate.run<Unit>(Lane.EXCLUSIVE, null, true, false, { false }) { error("fail") } }.isFailure)
        assertFalse(gate.foregroundBusy())
        assertEquals(2, gate.run(Lane.TERA, "ok", true, true, { false }) { 2 })
    }

    @Test(timeout = 10000) fun abandonedQueueCannotEmitAfterSeekOrCancelActiveSpeech() {
        val stale = java.util.concurrent.atomic.AtomicBoolean()
        val waiting = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            gate.run(Lane.TERA, "current", true, true, { false }) {
                val queued = pool.submit<Boolean> {
                    gate.whilePreparing({ stale.get() }) {
                        gate.run(Lane.TERA, "next", false, true, {
                            waiting.countDown()
                            gate.shouldStop()
                        }) { error("obsolete work ran") }
                    }
                    !gate.shouldStop()
                }
                waiting.waitForSignal()
                stale.set(true)
                assertTrue(queued.get(5, TimeUnit.SECONDS))
                assertFalse(gate.shouldStop())
            }
        } finally { pool.shutdownNow() }
    }

    @Test fun lowResourcesForceSerialExecution() {
        val mb=1024L*1024
        assertTrue(SynthesisLanes.allowOverlap(8,128*mb,3000*mb,500*mb,false))
        assertFalse(SynthesisLanes.allowOverlap(4,128*mb,3000*mb,500*mb,false))
        assertFalse(SynthesisLanes.allowOverlap(8,48*mb,3000*mb,500*mb,false))
        assertFalse(SynthesisLanes.allowOverlap(8,128*mb,1200*mb,500*mb,false))
        assertFalse(SynthesisLanes.allowOverlap(8,128*mb,3000*mb,500*mb,true))
    }
}
