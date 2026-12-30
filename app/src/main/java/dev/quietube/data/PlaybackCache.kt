package dev.quietube.data

import android.os.SystemClock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Caches playback details for videos the user asked for. Nothing is resolved ahead of a tap: each
 * video costs several anonymous requests, and too many of them make YouTube demand a bot check.
 */
@Singleton
class PlaybackCache(
    private val source: AnonymousSource,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {
    @Inject constructor(source: AnonymousSource) : this(source, CoroutineScope(SupervisorJob() + Dispatchers.IO), SystemClock::elapsedRealtime)

    private class Entry(val result: Deferred<Outcome<PlaybackDetails>>, val createdAt: Long)
    private val avatars = MutableStateFlow<Map<String, String>>(emptyMap())
    internal val channelAvatars = avatars.asStateFlow()
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) = size > MAX_ENTRIES
    }

    /** Shares a finished or in-flight result, so closing a video and tapping it again sends nothing new. */
    suspend fun get(url: String): Outcome<PlaybackDetails> =
        synchronized(lock) { entries[url]?.takeIf { clock() - it.createdAt < TTL_MS } ?: startLocked(url) }.result.await()

    /** Stream URLs were rejected (expired or bound to another network); the next get re-extracts. */
    fun invalidate(url: String) { synchronized(lock) { entries.remove(url) } }

    private fun startLocked(url: String): Entry {
        lateinit var entry: Entry
        entry = Entry(scope.async {
            val result = source.playback(url)
            when (result) {
                // Forgotten here rather than in get, whose caller may have been cancelled by then.
                is Outcome.Failure -> synchronized(lock) { if (entries[url] === entry) entries.remove(url) }
                // TV tiles often lack artwork. Reuse the public uploader image from an existing extraction.
                is Outcome.Success -> result.value.video.channelAvatar?.let { avatar ->
                    avatars.update { ((it - url) + (url to avatar)).entries.toList().takeLast(MAX_ENTRIES).associate { it.toPair() } }
                }
            }
            result
        }, clock())
        entries[url] = entry
        return entry
    }

    companion object {
        /** Signed stream URLs last about six hours; stay well inside that. */
        const val TTL_MS = 60 * 60 * 1000L
        const val MAX_ENTRIES = 40
    }
}
