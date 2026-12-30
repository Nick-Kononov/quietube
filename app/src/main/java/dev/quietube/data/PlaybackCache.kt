package dev.quietube.data

import android.os.SystemClock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Caches playback details. On unmetered Wi-Fi the first few videos a list settles on get their streams ahead of a
 * tap, one request each and one at a time. Too many anonymous requests make YouTube demand a bot check, so preloading
 * also has an hourly budget and stops while [limit] is active; taps always go through.
 */
@Singleton
class PlaybackCache internal constructor(
    private val source: AnonymousSource,
    private val limit: RateLimitPause,
    private val preloadAllowed: () -> Boolean,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) {
    @Inject constructor(source: AnonymousSource, limit: RateLimitPause, network: NetworkStatus) :
        this(source, limit, network::onUnmeteredWifi, CoroutineScope(SupervisorJob() + Dispatchers.IO), SystemClock::elapsedRealtime)

    private class Entry(val result: Deferred<Outcome<PlaybackDetails>>, val createdAt: Long) {
        /** The newest version of a successful result: gains the extras once they load. */
        @Volatile var details: PlaybackDetails? = null
    }
    private val avatars = MutableStateFlow<Map<String, String>>(emptyMap())
    internal val channelAvatars = avatars.asStateFlow()
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) = size > MAX_ENTRIES
    }
    private var wanted = ArrayDeque<String>()
    private val preloadedAt = ArrayDeque<Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    init { scope.launch { while (true) { wake.receive(); preload() } } }

    /** Shares a finished or in-flight result, so closing a video and tapping it again sends nothing new. */
    suspend fun get(url: String): Outcome<PlaybackDetails> {
        val (entry, shared) = synchronized(lock) { freshLocked(url)?.let { it to true } ?: (startLocked(url) to false) }
        val result = entry.answer()
        // A shared preload may have failed transiently; a tap deserves its own attempt.
        if (!shared || result !is Outcome.Failure || result.error == VideoError.RateLimited) return result
        return synchronized(lock) { freshLocked(url) ?: startLocked(url) }.answer()
    }
    private suspend fun Entry.answer() = when (val answer = result.await()) {
        is Outcome.Failure -> answer
        is Outcome.Success -> details?.let { Outcome.Success(it) } ?: answer
    }

    /** Related videos, chapters and the other details that playback doesn't have to wait for. */
    suspend fun extras(details: PlaybackDetails): Outcome<PlaybackDetails> {
        val pending = details.pending ?: return Outcome.Success(details)
        return source.extras(details).also { result ->
            if (result !is Outcome.Success) return@also
            // TV tiles often lack artwork. Reuse the public uploader image from an existing extraction.
            result.value.video.channelAvatar?.let { avatar ->
                val url = result.value.video.url
                avatars.update { ((it - url) + (url to avatar)).entries.toList().takeLast(MAX_ENTRIES).associate { it.toPair() } }
            }
            synchronized(lock) { entries.values.firstOrNull { it.details?.pending === pending }?.details = result.value }
        }
    }

    /** Stream URLs were rejected (expired or bound to another network); the next get re-extracts. */
    fun invalidate(url: String) { synchronized(lock) { entries.remove(url) } }

    /** Replaces the queue: videos scrolled out of view before their turn are not resolved. */
    fun visible(urls: List<String>) {
        synchronized(lock) { wanted = ArrayDeque(urls.distinct().take(MAX_VISIBLE)) }
        if (urls.isNotEmpty()) wake.trySend(Unit)
    }

    private suspend fun preload() {
        while (true) {
            val allowed = preloadAllowed() && !limit.active
            val next = synchronized(lock) {
                while (preloadedAt.isNotEmpty() && clock() - preloadedAt.first() >= HOUR_MS) preloadedAt.removeFirst()
                if (!allowed || preloadedAt.size >= MAX_PER_HOUR) { wanted.clear(); return }
                val url = generateSequence { wanted.removeFirstOrNull() }.firstOrNull { freshLocked(it) == null } ?: return
                preloadedAt.addLast(clock())
                startLocked(url)
            }
            next.result.await()
        }
    }

    private fun freshLocked(url: String): Entry? = entries[url]?.takeIf { clock() - it.createdAt < TTL_MS }
    private fun startLocked(url: String): Entry {
        lateinit var entry: Entry
        entry = Entry(scope.async(start = CoroutineStart.LAZY) {
            source.playback(url).also { result ->
                when (result) {
                    // Forgotten here rather than in get, whose caller may have been cancelled by then.
                    is Outcome.Failure -> synchronized(lock) { if (entries[url] === entry) entries.remove(url) }
                    is Outcome.Success -> entry.details = result.value
                }
            }
        }, clock())
        entries[url] = entry
        entry.result.start()
        return entry
    }

    companion object {
        /** Signed stream URLs last about six hours; stay well inside that. */
        const val TTL_MS = 60 * 60 * 1000L
        const val MAX_ENTRIES = 40
        const val MAX_VISIBLE = 3
        /** YouTube publishes no limit; yt-dlp reports about 300 videos an hour for guests, and taps need room too. */
        const val MAX_PER_HOUR = 100
        private const val HOUR_MS = 60 * 60 * 1000L
    }
}
