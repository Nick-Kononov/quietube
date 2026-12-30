package dev.quietube.data

import dev.quietube.ui.preferredTitle
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class OriginalTitlesTest {
    private val id = "abcdefghijk"

    @Test fun keepsOriginalTextAndRejectsMalformedTitles() {
        assertEquals("Новый выпуск — 4K", embedTitle("""{"title":" Новый выпуск — 4K "}"""))
        assertEquals("An English original", embedTitle("""{"title":"An English original"}"""))
        listOf("{}", """{"title":null}""", """{"title":123}""", """{"title":" "}""",
            """{"title":"line\nbreak"}""", """{"title":"${"x".repeat(513)}"}""").forEach { assertNull(embedTitle(it)) }
    }

    @Test fun replacementCannotSwitchRussianToEnglishOrTheReverse() {
        assertEquals("Русское название", preferredTitle("Русское название", "English title"))
        assertEquals("English title", preferredTitle("English title", "Русское название"))
        assertEquals("Простой заголовок", preferredTitle("Громкое название!", "Простой заголовок"))
        assertEquals("English title", preferredTitle("English title", null))
    }

    @Test fun deduplicatesUsesOnlyCleanWatchLinkAndClearsOnSignOut() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"title":"Русское название"}"""))
            val source = OriginalTitles(OkHttpClient(), server.url("/oembed"), RateLimitPause { 0L }) { false }
            assertNull(source.get(id, speculative = true))
            assertNull(source.get("invalid"))
            assertEquals(0, server.requestCount)
            val answers = List(3) { async { source.get(id) } }.awaitAll()
            assertEquals(List(3) { "Русское название" }, answers)
            assertEquals(1, server.requestCount)
            val request = server.takeRequest()
            assertEquals("https://www.youtube.com/watch?v=$id", request.requestUrl?.queryParameter("url"))
            assertNull(request.getHeader("Cookie"))
            assertNull(request.getHeader("Authorization"))
            assertNull(request.requestUrl?.queryParameter("hl"))
            assertEquals("Русское название", source.cached(id))
            source.clear()
            assertNull(source.cached(id))
        }
    }

    @Test fun failedLookupsFallBackWithoutRedirectsAndBackOffOnRateLimits() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/redirect")))
            server.enqueue(MockResponse().setBody("not json"))
            server.enqueue(MockResponse().setBody("x".repeat(16_385)))
            server.enqueue(MockResponse().setResponseCode(429))
            val limit = RateLimitPause { 0L }
            val source = OriginalTitles(OkHttpClient(), server.url("/oembed"), limit) { true }
            repeat(5) { assertNull(source.get(id)) }
            assertEquals(4, server.requestCount)
            assertTrue("Other optional requests pause too", limit.active)
        }
    }
}
