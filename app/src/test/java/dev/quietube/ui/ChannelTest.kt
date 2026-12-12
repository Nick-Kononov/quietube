package dev.quietube.ui

import androidx.lifecycle.SavedStateHandle
import dev.quietube.account.AccountPageParser
import dev.quietube.data.*
import dev.quietube.links.channelIdFromUrl
import dev.quietube.links.channelUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelTest {
    private val id = "UCabcdefghijklmnopqrstuv"

    @Test fun uploaderLinks() {
        assertEquals(id, channelIdFromUrl(channelUrl(id) + "/videos?x=1"))
        assertNull(channelIdFromUrl(channelUrl(id) + "a"))
        assertNull(channelIdFromUrl("https://example.org/channel/$id"))
        assertNull(channelIdFromUrl("https://www.youtube.com/@someone"))
    }

    @Test fun uploaderComesFromByline() {
        fun parse(value: String) = AccountPageParser.parse(Json.parseToJsonElement("""
            {"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Example"},
            "menu":{"browseEndpoint":{"browseId":"$id"}},
            "ownerText":{"runs":[{"text":"Creator","navigationEndpoint":{"browseEndpoint":{"browseId":"$value"}}}]}}}
        """).jsonObject).videos.single().channelId
        assertEquals(id, parse(id))
        assertNull(parse("invalid"))
    }

    @Test fun channelKeyPrefersCreatorAndFallsBackToVideo() {
        val video = Video("https://www.youtube.com/watch?v=abcdefghijk", "First", "Example", null, 30, 10, null)
        assertEquals(id, video.copy(channelId = id).channelKey())
        assertEquals("abcdefghijk", video.channelKey())
        assertNull(video.copy(url = "", channelId = "invalid").channelKey())
    }

    @Test fun retryPreservesHeaderAndDeduplicatesUploads() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val cursor = object : Continuation {}
            val channel = Channel(id, "Example", null, 42, null)
            val first = Video("first", "First", "Example", null, 30, 10, null)
            var calls = 0
            var lookups = 0
            val repo = object : VideoRepository {
                override suspend fun feed(feed: AccountFeed, continuation: Continuation?) = error("Unused")
                override suspend fun playlist(id: String, continuation: Continuation?) = error("Unused")
                override suspend fun playback(url: String): Outcome<PlaybackDetails> {
                    assertEquals("https://www.youtube.com/watch?v=abcdefghijk", url)
                    lookups++
                    return Outcome.Success(PlaybackDetails(first.copy(channelId = id), emptyList(), emptyList()))
                }
                override suspend fun search(query: String, continuation: Continuation?) = error("Unused")
                override suspend fun channel(id: String, continuation: Continuation?): Outcome<ChannelPage> {
                    assertEquals(channel.id, id)
                    calls++
                    if (calls == 1) return Outcome.Success(ChannelPage(channel, VideoPage(listOf(first), cursor)))
                    assertSame(cursor, continuation)
                    if (calls == 2) return Outcome.Failure(VideoError.Network)
                    return Outcome.Success(ChannelPage(null, VideoPage(listOf(first, first.copy(url = "second")))))
                }
            }
            val model = SearchViewModel(repo, SavedStateHandle(), FakeRecentSearches())
            model.loadChannel("abcdefghijk"); model.loadChannel("abcdefghijk"); runCurrent()
            assertEquals(1, calls)
            model.loadChannel("abcdefghijk"); runCurrent()
            assertEquals(VideoError.Network, model.channel.value.error)
            assertEquals(listOf(first), model.channel.value.videos)
            model.loadChannel("abcdefghijk"); runCurrent()
            assertEquals(channel, model.channel.value.channel)
            assertEquals(listOf("first", "second"), model.channel.value.videos.map { it.url })
            assertNull(model.channel.value.error)
            assertNull(model.channel.value.next)
            assertEquals(1, lookups)
        } finally { Dispatchers.resetMain() }
    }
}
