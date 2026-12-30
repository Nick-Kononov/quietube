package dev.quietube.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackCacheTest {
    private fun details(url: String) = PlaybackDetails(Video(url, url, "Channel", null, 60, 1, null), emptyList(), emptyList())
    private class Source(val handler: suspend (String) -> Outcome<PlaybackDetails>) : AnonymousSource {
        val calls = mutableListOf<String>()
        override suspend fun playback(url: String): Outcome<PlaybackDetails> { calls += url; return handler(url) }
        override suspend fun playlist(id: String, continuation: Continuation?): Outcome<VideoPage> = error("Unused")
        override suspend fun search(query: String, continuation: Continuation?): Outcome<VideoPage> = error("Unused")
    }
    private var now = 0L
    private fun TestScope.cache(source: Source) = PlaybackCache(source, backgroundScope) { now }

    @Test fun nothingIsResolvedBeforeATap() = runTest {
        val source = Source { Outcome.Success(details(it)) }
        val cache = cache(source); runCurrent()
        assertTrue(source.calls.isEmpty())
        assertEquals("a", (cache.get("a") as Outcome.Success).value.video.url)
        assertEquals(listOf("a"), source.calls)
    }
    @Test fun playedVideoSharesItsUploaderImage() = runTest {
        val avatar = "https://yt3.ggpht.com/example"
        val source = Source { url -> details(url).let { Outcome.Success(it.copy(video = it.video.copy(channelAvatar = avatar))) } }
        val cache = cache(source)
        cache.get("a")
        assertEquals(mapOf("a" to avatar), cache.channelAvatars.value)
    }
    @Test fun secondTapReusesTheRequestLeftByACancelledOne() = runTest {
        val source = Source { delay(1_000); Outcome.Success(details(it)) }
        val cache = cache(source)
        val first = launch { cache.get("a") }; runCurrent(); first.cancel()
        assertTrue(cache.get("a") is Outcome.Success)
        assertEquals(listOf("a"), source.calls)
    }
    @Test fun failuresAreNotCachedOrRetriedOnTheirOwn() = runTest {
        var fail = true
        val source = Source { if (fail) Outcome.Failure(VideoError.RateLimited) else Outcome.Success(details(it)) }
        val cache = cache(source)
        assertEquals(VideoError.RateLimited, (cache.get("a") as Outcome.Failure).error)
        assertEquals(1, source.calls.size)
        fail = false
        assertTrue(cache.get("a") is Outcome.Success)
        assertEquals(2, source.calls.size)
    }
    @Test fun failureAfterACancelledTapIsForgotten() = runTest {
        var fail = true
        val source = Source { delay(100); if (fail) Outcome.Failure(VideoError.Network) else Outcome.Success(details(it)) }
        val cache = cache(source)
        val first = launch { cache.get("a") }; runCurrent(); first.cancel()
        advanceTimeBy(101); fail = false
        assertTrue(cache.get("a") is Outcome.Success)
        assertEquals(2, source.calls.size)
    }
    @Test fun resultsExpireAndCanBeInvalidated() = runTest {
        val source = Source { Outcome.Success(details(it)) }
        val cache = cache(source)
        cache.get("a"); cache.get("a")
        assertEquals(1, source.calls.size)
        cache.invalidate("a"); cache.get("a")
        assertEquals(2, source.calls.size)
        now += PlaybackCache.TTL_MS; cache.get("a")
        assertEquals(3, source.calls.size)
    }
}
