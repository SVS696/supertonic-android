package com.brahmadeo.supertonic.tts.utils

import org.junit.Assert.*
import org.junit.Test

class SpeechAudioCacheTest {
    @Test fun durationTracksOnlyUniqueUnconsumedMonoPcmAtOutputRate() {
        val cache = SpeechAudioCache()
        cache.put("played", ByteArray(88_200), 400_000)
        assertEquals(0L, cache.readyMs(44_100))
        cache.put("voice", ByteArray(88_200), 400_000, true, "one")
        cache.get("voice", consumeAhead = false, aheadOwner = "one")
        assertEquals(1_000L, cache.readyMs(44_100))
        cache.put("voice", ByteArray(44_100), 400_000, true, "two")
        cache.releaseAhead("one")
        assertEquals(500L, cache.readyMs(44_100))
        cache.get("voice")
        assertEquals(0L, cache.readyMs(44_100))
        assertEquals(132_300L, cache.status().retainedBytes)
    }

    @Test fun seekDropsReservationButCanReusePcmLater() {
        val cache = SpeechAudioCache()
        cache.put("a", ByteArray(24_000), 48_000, true, "before")
        cache.put("b", ByteArray(24_000), 48_000, true)
        cache.put("rejected", ByteArray(24_000), 48_000, true)
        assertEquals(1_000L, cache.readyMs(24_000))
        assertEquals(0L, cache.readyMs(0))
        cache.clearAhead()
        assertEquals(0L, cache.readyMs(24_000))
        assertNotNull(cache.get("a", consumeAhead = false, aheadOwner = "after"))
        cache.releaseAhead("before")
        assertEquals(500L, cache.readyMs(24_000))
        cache.releaseAhead("after")
        assertEquals(0L, cache.readyMs(24_000))
        cache.clear()
        assertEquals(0L, cache.status().retainedBytes)
    }

    @Test fun foregroundFallbackReleasesOnlyItsOwnPrefetchedAudio() {
        val cache=SpeechAudioCache()
        cache.put("one",ByteArray(4),20,true,"request1")
        cache.put("two",ByteArray(4),20,true,"request1")
        cache.put("three",ByteArray(4),20,true,"request2")
        cache.releaseAhead("request1")
        assertEquals(4L,cache.status().aheadBytes)
        assertEquals(12L,cache.status().retainedBytes)
        assertNotNull(cache.get("one"))
    }
    @Test fun shortPhrasesUseByteBudgetBeyondOld256EntryLimit() {
        val cache=SpeechAudioCache()
        val budget=4*1024*1024L
        for(i in 1..512) cache.put("$i",ByteArray(8192),budget)
        assertEquals(512,cache.get("512")!!.entries)
        assertEquals(budget,cache.get("1")!!.retainedBytes)
        cache.put("513",ByteArray(8192),budget)
        assertNotNull(cache.get("1"));assertNull(cache.get("2"))
        assertEquals(budget,cache.status().retainedBytes)
    }
    @Test fun unplayedAheadAudioSurvivesEvictionAndConsumedAudioMakesRoom() {
        val cache=SpeechAudioCache()
        cache.put("next",ByteArray(4),8,true)
        cache.put("later",ByteArray(4),8,true)
        cache.put("tooFar",ByteArray(4),8,true)
        assertNull(cache.get("tooFar"));assertEquals(8L,cache.status().aheadBytes)
        assertNotNull(cache.get("next",consumeAhead=false));assertEquals(8L,cache.status().aheadBytes)
        assertNotNull(cache.get("next"));assertEquals(4L,cache.status().aheadBytes)
        cache.put("new",ByteArray(4),8,true)
        assertNull(cache.get("next"));assertNotNull(cache.get("later",consumeAhead=false))
        assertEquals(8L,cache.status().aheadBytes)
        cache.clear();assertEquals(0L,cache.status().aheadBytes)
    }
    @Test fun replacementDoesNotDoubleCountMemory() {
        val cache=SpeechAudioCache()
        cache.put("a",ByteArray(4),20)
        cache.put("a",ByteArray(7),20)
        assertEquals(7L,cache.get("a")!!.retainedBytes)
        assertEquals(1,cache.get("a")!!.entries)
    }
    @Test fun evictionUsesByteBudgetAndRecentAccess() {
        val cache=SpeechAudioCache()
        cache.put("a",ByteArray(4),8);cache.put("b",ByteArray(4),8)
        cache.get("a")
        cache.put("c",ByteArray(4),8)
        assertNull(cache.get("b"));assertNotNull(cache.get("a"));assertNotNull(cache.get("c"))
        assertEquals(8L,cache.get("c")!!.retainedBytes)
    }
    @Test fun oversizedAndEmptyAudioCannotDisplaceUsefulEntries() {
        val cache=SpeechAudioCache(maxEntryBytes=5)
        cache.put("a",ByteArray(4),20)
        cache.put("a",ByteArray(6),20);cache.put("b",ByteArray(0),20)
        assertEquals(4,cache.get("a")!!.pcm.size);assertNull(cache.get("b"))
        cache.put("c",ByteArray(5),4);assertNull(cache.get("c"))
    }
    @Test fun entryCountAndClearAreBounded() {
        val cache=SpeechAudioCache(maxEntries=2)
        for(i in 1..3) cache.put("$i",ByteArray(1),100)
        assertNull(cache.get("1"));assertEquals(2,cache.get("2")!!.entries)
        cache.clear();assertNull(cache.get("2"))
        cache.put("new",ByteArray(1),100);assertEquals(1L,cache.get("new")!!.retainedBytes)
    }
}
