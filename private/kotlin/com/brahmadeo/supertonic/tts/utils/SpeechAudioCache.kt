package com.brahmadeo.supertonic.tts.utils

/** PCM ownership is independent of inference. Byte budget drives eviction;
 * a high metadata safeguard must not cap a 256 MB short-phrase cache at ~20 MB. */
internal class SpeechAudioCache(private val maxEntries: Int = 16_384, private val maxEntryBytes: Int = 16*1024*1024) {
    data class Hit(val pcm: ByteArray, val entries: Int, val retainedBytes: Long)
    data class Status(val entries: Int, val retainedBytes: Long, val aheadBytes: Long)
    private val entries=LinkedHashMap<String,ByteArray>(32,.75f,true)
    private val ahead = HashMap<String, Int>()
    private val owners = HashMap<String, String>()
    private var retainedBytes=0L
    private var aheadBytes=0L

    private fun reserve(key: String, size: Int, owner: String?) {
        aheadBytes += size - (ahead.put(key, size) ?: 0)
        if (owner != null) owners[key] = owner
    }

    private fun release(key: String) {
        aheadBytes -= ahead.remove(key) ?: 0
        owners.remove(key)
    }

    @Synchronized fun get(key: String, consumeAhead: Boolean = true, aheadOwner: String? = null): Hit? = entries[key]?.let {
        if (consumeAhead) release(key) else reserve(key, it.size, aheadOwner)
        Hit(it,entries.size,retainedBytes)
    }
    @Synchronized fun status() = Status(entries.size, retainedBytes, aheadBytes)

    /** Cached samples are mono PCM16 at the shared output rate, before spatial processing.
     * Count each unconsumed entry once. This is not a guarantee of contiguous coverage. */
    @Synchronized fun readyMs(rate: Int): Long =
        if (rate > 0) aheadBytes / 2 * 1000L / rate else 0L

    @Synchronized fun releaseAhead(owner: String) {
        owners.filterValues { it == owner }.keys.forEach(::release)
    }
    @Synchronized fun clearAhead() { ahead.clear(); owners.clear(); aheadBytes=0L }
    @Synchronized fun clear() { entries.clear(); clearAhead(); retainedBytes=0 }
    @Synchronized fun put(key: String, pcm: ByteArray, limitBytes: Long, preparedAhead: Boolean = false, aheadOwner: String? = null) {
        if(pcm.isEmpty() || pcm.size>maxEntryBytes || pcm.size>limitBytes) return
        entries.remove(key)?.let { retainedBytes-=it.size }
        entries[key]=pcm; retainedBytes+=pcm.size
        release(key)
        if (preparedAhead) reserve(key, pcm.size, aheadOwner)
        while(retainedBytes>limitBytes || entries.size>maxEntries) {
            // Keep imminent, unplayed audio. Played LRU entries make room first.
            // If all entries are future audio, reject newest instead of evicting the next phrase.
            val victim=entries.entries.firstOrNull { it.key !in ahead && it.key != key }
                ?: entries.entries.firstOrNull { it.key == key } ?: entries.entries.last()
            retainedBytes-=victim.value.size; release(victim.key); entries.remove(victim.key)
        }
    }
}
