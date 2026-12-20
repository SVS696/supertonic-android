package com.brahmadeo.supertonic.tts.llm

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class AheadDispatchTest {
    @Test fun queuedRequestsOutrankPredictionsInFifoOrder() {
        val lane = AheadDispatch("priority-test")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(4)
        val calls = mutableListOf<Int>()
        lane.offer(true) { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        for (i in 0..3) assertTrue(lane.offer(i % 2 == 0) { calls.add(i); done.countDown() })
        release.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(1,3,0,2), calls)
    }

    @Test fun reservationIsRemovedAfterSeekOrConsumption() {
        val window = AheadWindow()
        assertTrue(window.claim("a"))
        assertFalse(window.claim("a"))
        assertTrue(window.claim("b"))
        assertTrue(window.claim("c"))
        assertTrue(window.release("a"))
        assertEquals(listOf("b"),window.retain(setOf("c","d")))
        assertTrue(window.contains("c"))
        assertFalse(window.claim("c"))
        assertEquals(listOf("c"),window.retain(emptySet()))
        assertTrue(window.claim("a"))
    }

    @Test fun stopDropsWaitingTasksButAllowsNewPlayback() {
        val lane = AheadDispatch("seek-test")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val calls = mutableListOf<String>()
        lane.offer(true) { entered.countDown(); release.await(5,TimeUnit.SECONDS) }
        assertTrue(entered.await(5,TimeUnit.SECONDS))
        repeat(48) { assertTrue(lane.offer(true) { calls.add("old") }) }
        assertFalse(lane.offer(true) { calls.add("overflow") })
        lane.clear()
        lane.offer(true) { calls.add("new");done.countDown() }
        release.countDown()
        assertTrue(done.await(5,TimeUnit.SECONDS))
        assertEquals(listOf("new"), calls)
    }
}
