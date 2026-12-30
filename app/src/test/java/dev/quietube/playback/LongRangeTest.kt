package dev.quietube.playback

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class LongRangeTest {
    @Test fun refusedRangeIsReportedAndUnknownSizesAreNotProbed() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setResponseCode(206).setBody("data"))
            val url = server.url("/videoplayback").toString()
            assertFalse(acceptsLongRange(OkHttpClient(), url, 20L * 1024 * 1024))
            assertTrue(acceptsLongRange(OkHttpClient(), url, 100))
            assertTrue(acceptsLongRange(OkHttpClient(), url, null))
            assertEquals(2, server.requestCount)
            assertEquals("bytes=0-10485759", server.takeRequest().getHeader("Range"))
            assertEquals("bytes=0-99", server.takeRequest().getHeader("Range"))
        }
    }
}
