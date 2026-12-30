package dev.quietube.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackCacheTest {
    private fun details(url: String) = PlaybackDetails(Video(url, url, "Channel", null, 60, 1, null), emptyList(), emptyList())
    private class Source(val more: (PlaybackDetails) -> Outcome<PlaybackDetails> = { Outcome.Success(it.copy(pending = null)) }, val handler: suspend (String) -> Outcome<PlaybackDetails>) : AnonymousSource {
        val calls = mutableListOf<String>()
        val extras = mutableListOf<String>()
        override suspend fun playback(url: String): Outcome<PlaybackDetails> { calls += url; return handler(url) }
        override suspend fun extras(details: PlaybackDetails): Outcome<PlaybackDetails> { extras += details.video.url; return more(details) }
        override suspend fun playlist(id: String, continuation: Continuation?): Outcome<VideoPage> = error("Unused")
        override suspend fun search(query: String, continuation: Continuation?): Outcome<VideoPage> = error("Unused")
    }
    private var now = 0L
    private var wifi = true
    private val limit = RateLimitPause { now }
    // The preloader runs in backgroundScope, which runCurrent() drives but advanceUntilIdle() does not.
    private fun TestScope.cache(source: Source) = PlaybackCache(source, limit, { wifi }, backgroundScope) { now }
    private fun waiting(url: String) = details(url).copy(pending = object : Continuation {})

    @Test fun preloadsTheFirstThreeOneAtATimeAndATapReusesThem() = runTest {
        val source = Source { delay(100); Outcome.Success(details(it)) }
        val cache = cache(source); runCurrent()
        assertTrue(source.calls.isEmpty())
        cache.visible(listOf("a", "b", "c", "d")); runCurrent()
        assertEquals(listOf("a"), source.calls)
        assertTrue(cache.get("a") is Outcome.Success)
        advanceTimeBy(500); runCurrent()
        assertEquals(listOf("a", "b", "c"), source.calls)
        assertTrue(cache.get("c") is Outcome.Success)
        assertEquals(3, source.calls.size)
        assertTrue("Extras wait for a tap", source.extras.isEmpty())
    }
    @Test fun videosScrolledAwayAreNotPreloaded() = runTest {
        val source = Source { delay(100); Outcome.Success(details(it)) }
        val cache = cache(source)
        cache.visible(listOf("a", "b")); runCurrent()
        cache.visible(emptyList()); advanceTimeBy(500); runCurrent()
        assertEquals(listOf("a"), source.calls)
        cache.visible(listOf("c")); runCurrent()
        assertEquals(listOf("a", "c"), source.calls)
    }
    @Test fun nothingIsPreloadedOffWifiButTapsResolve() = runTest {
        wifi = false
        val source = Source { Outcome.Success(details(it)) }
        val cache = cache(source)
        cache.visible(listOf("a")); runCurrent()
        assertTrue(source.calls.isEmpty())
        assertTrue(cache.get("a") is Outcome.Success)
    }
    @Test fun rateLimitPausesPreloadingButNotTaps() = runTest {
        val source = Source { Outcome.Success(details(it)) }
        val cache = cache(source)
        limit.trip()
        cache.visible(listOf("a")); runCurrent()
        assertTrue(source.calls.isEmpty())
        assertTrue(cache.get("b") is Outcome.Success)
        now += RATE_LIMIT_PAUSE_MS
        cache.visible(listOf("a")); runCurrent()
        assertEquals(listOf("b", "a"), source.calls)
    }
    @Test fun preloadingHasAnHourlyBudgetThatTapsDoNotShare() = runTest {
        val source = Source { Outcome.Success(details(it)) }
        val cache = cache(source)
        repeat(PlaybackCache.MAX_PER_HOUR + 5) { cache.visible(listOf("v$it")); runCurrent() }
        assertEquals(PlaybackCache.MAX_PER_HOUR, source.calls.size)
        assertTrue(cache.get("tap") is Outcome.Success)
        now += 60 * 60 * 1000L
        cache.visible(listOf("later")); runCurrent()
        assertEquals("later", source.calls.last())
    }
    @Test fun tapSharingAFailingPreloadGetsItsOwnAttempt() = runTest {
        var fail = true
        val source = Source { delay(100); if (fail) { fail = false; Outcome.Failure(VideoError.Network) } else Outcome.Success(details(it)) }
        val cache = cache(source)
        cache.visible(listOf("a")); runCurrent()
        assertTrue(cache.get("a") is Outcome.Success)
        assertEquals(listOf("a", "a"), source.calls)
    }
    @Test fun extrasAreKeptAndShareTheUploaderImage() = runTest {
        val avatar = "https://yt3.ggpht.com/example"
        val source = Source({ Outcome.Success(it.copy(video = it.video.copy(channelAvatar = avatar), description = "Full", pending = null)) }) { Outcome.Success(waiting(it)) }
        val cache = cache(source)
        val started = (cache.get("a") as Outcome.Success).value
        assertEquals("Full", (cache.extras(started) as Outcome.Success).value.description)
        assertEquals(mapOf("a" to avatar), cache.channelAvatars.value)
        val again = (cache.get("a") as Outcome.Success).value
        assertEquals("Full", again.description)
        cache.extras(again)
        assertEquals(listOf("a"), source.calls); assertEquals(listOf("a"), source.extras)
    }
    @Test fun failedExtrasLeavePlaybackCachedAndCanBeAskedForAgain() = runTest {
        var fail = true
        val source = Source({ if (fail) Outcome.Failure(VideoError.Network) else Outcome.Success(it.copy(pending = null)) }) { Outcome.Success(waiting(it)) }
        val cache = cache(source)
        assertTrue(cache.extras((cache.get("a") as Outcome.Success).value) is Outcome.Failure)
        fail = false
        assertTrue(cache.extras((cache.get("a") as Outcome.Success).value) is Outcome.Success)
        assertEquals(listOf("a"), source.calls)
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
