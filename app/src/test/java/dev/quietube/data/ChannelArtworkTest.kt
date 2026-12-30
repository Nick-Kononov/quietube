package dev.quietube.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChannelArtworkTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "abcdefghijk"
    private val avatar = "https://yt3.ggpht.com/ytc/FAKE=s88-c-k-c0x00ffffff-no-rj"
    private val card = Video("https://www.youtube.com/watch?v=$id", "Example", "Creator", null, 30, 10, null)

    @Test fun selectsOnlyTheVideoOwnersPublicImage() {
        fun parse(url: String) = ownerImage(Json.parseToJsonElement("""
            {"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
             {"videoOwnerRenderer":{"thumbnail":{"thumbnails":[{"url":"$avatar"}]}}},
             {"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"thumbnail":{"thumbnails":[{"url":"$url"}]}}}}}
            ]}}}}}
        """).jsonObject)
        assertEquals(avatar, parse(avatar))
        assertNull(parse("https://yt3.ggpht.com.example.org/image"))
        assertNull(parse("https://yt3.ggpht.com/image?token=FAKE"))
        assertNull(parse("http://yt3.ggpht.com/image"))
    }

    @Test fun collaborativeUploadsUseTheFirstAvatar() {
        val result = Json.parseToJsonElement("""
            {"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
              {"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"avatarStack":{"avatarStackViewModel":{"avatars":[
                {"avatarViewModel":{"image":{"sources":[{"url":"$avatar"}]}}},
                {"avatarViewModel":{"image":{"sources":[{"url":"https://yt3.ggpht.com/other"}]}}}
              ]}}}}}}
            ]}}}}}
        """).jsonObject
        assertEquals(avatar, ownerImage(result))
    }

    @Test fun onlyVisibleCardsMayResolveOffWifiAndSignOutClearsBothCaches() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { folder.root.resolve("icons.preferences_pb") }
            val index = ArtworkIndex(store)
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""
                    {"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
                    {"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"thumbnail":{"thumbnails":[{"url":"$avatar"}]}}}}}
                    ]}}}}}
                """))
                val artwork = ChannelArtwork(index, OkHttpClient(), { 1L }, { false }, server.url("/next").toString(), RateLimitPause { 0L })
                artwork.resolve(card.url, speculative = true)
                artwork.resolve(card.url, session = 0L)
                assertEquals(0, server.requestCount)
                coroutineScope { repeat(2) { launch { artwork.resolve(card.url) } } }
                assertEquals(1, server.requestCount)
                val request = server.takeRequest()
                assertNull(request.getHeader("Cookie"))
                assertNull(request.getHeader("Authorization"))
                assertEquals(avatar, artwork.images.value[card.url])
                assertEquals(avatar, index.get(id))
                artwork.clear()
                assertTrue(artwork.images.value.isEmpty())
                assertNull(index.get(id))
            }
        } finally { scope.cancel() }
    }

    @Test fun restoresBeforeDisplayExpiresAndRejectsLateSignOutWrites() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { folder.root.resolve("test.preferences_pb") }
            var time = 1L
            val index = ArtworkIndex(store) { time }
            index.save(id, avatar) { true }
            assertFalse(store.data.first().asMap().keys.any { it.name.contains(id) })
            val restored = ArtworkIndex(store) { time }
            assertEquals(avatar, restored.restore(listOf(card)).single().channelAvatar)
            assertEquals("new", restored.restore(listOf(card.copy(channelAvatar = "new"))).single().channelAvatar)
            time += 86_400_000
            assertNull(restored.get(id))
            restored.clear()
            restored.save(id, avatar) { false }
            restored.save(id, "https://example.org/image") { true }
            assertTrue(store.data.first().asMap().isEmpty())
        } finally { scope.cancel() }
    }
}
