package dev.quietube.data

import java.util.Collections
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

/** Runs the real extractor against synthetic answers, so an extractor update that needs more requests per tap fails here. */
class PlaybackRequestsTest {
    private val sent = Collections.synchronizedList(mutableListOf<String>())
    private var guests = 0
    private var botCheck = false
    private var nextFails = false
    private var now = 0L
    private val limit = RateLimitPause { now }
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
        val id = Regex("\"videoId\":\"([^\"]+)").find(body)?.groupValues?.get(1)
        val endpoint = request.url.encodedPath.substringAfterLast('/')
        // The client version is read once per process, whichever test comes first.
        if (endpoint != "sw.js_data") sent += endpoint
        val answer = when (endpoint) {
            "sw.js_data" -> """)]}'[["yt.sw.adr",null,[[["en","US","US","127.0.0.1",null,null,1,null,[],null,null,null,null,null,null,null,"2.20260101.00.00"]]]]]"""
            "visitor_id" -> """{"responseContext":{"visitorData":"FAKE_VISITOR_${++guests}"},"padding":"${"0".repeat(60)}"}"""
            "player" -> { assertTrue(body.contains("FAKE_VISITOR_$guests")); if (botCheck) BOT_CHECK else player(id!!) }
            "next" -> NEXT
            else -> error("Unexpected request to $endpoint")
        }
        val code = if (endpoint == "next" && nextFails) 503 else 200
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("").body(answer.toResponseBody("application/json".toMediaType())).build()
    }.build()
    private val source = NewPipeAnonymousSource(ExtractorDownloader(http) { now }, limit)
    private fun url(id: String) = "https://www.youtube.com/watch?v=$id"
    private suspend fun start(id: String) = source.playback(url(id)).let { assertTrue("$it", it is Outcome.Success); (it as Outcome.Success).value }

    @Test fun aTapNeedsOneRequestOnceTheGuestIsKnown() = runBlocking {
        val first = start("FAKEvideo01")
        assertEquals(listOf("visitor_id", "player"), sent.toList())
        assertEquals("Title FAKEvideo01", first.video.title)
        assertEquals("UCabcdefghijklmnopqrstuv", first.video.channelId)
        assertEquals(1080, StreamSelector.select(first, 1080)?.video?.height)
        assertNotNull(StreamSelector.select(first, 1080)?.audio)
        assertNotNull(first.pending)
        sent.clear()
        start("FAKEvideo02")
        assertEquals(listOf("player"), sent.toList())
    }
    @Test fun extrasReplayThePlayerAnswerAndKeepTheStreams() = runBlocking {
        val started = start("FAKEvideo01"); sent.clear()
        val full = (source.extras(started) as Outcome.Success).value
        assertEquals(listOf("next"), sent.toList())
        assertNull(full.pending)
        assertEquals(started.videoStreams, full.videoStreams); assertEquals(started.audioStreams, full.audioStreams)
        assertEquals("1 Jan 2020", full.video.published)
        sent.clear()
        assertEquals(full, (source.extras(full) as Outcome.Success).value)
        assertTrue(sent.isEmpty())
    }
    @Test fun failedExtrasDoNotPauseOrBreakPlayback() = runBlocking {
        val started = start("FAKEvideo01")
        nextFails = true
        assertEquals(VideoError.Network, (source.extras(started) as Outcome.Failure).error)
        assertFalse(limit.active)
    }
    @Test fun botCheckPausesOptionalRequestsAndDropsTheGuest() = runBlocking {
        start("FAKEvideo01"); assertEquals(1, guests)
        botCheck = true; sent.clear()
        assertEquals(VideoError.RateLimited, (source.playback(url("FAKEvideo02")) as Outcome.Failure).error)
        assertEquals("No retry on its own", listOf("player"), sent.toList())
        assertTrue(limit.active)
        botCheck = false
        start("FAKEvideo02"); assertEquals(2, guests)
        now += RATE_LIMIT_PAUSE_MS
        assertFalse(limit.active)
    }
    @Test fun guestExpiresAndIsForgottenOnRequest() = runBlocking {
        start("FAKEvideo01"); now += ExtractorDownloader.GUEST_MS; start("FAKEvideo02"); assertEquals(2, guests)
        source.forgetGuest(); start("FAKEvideo03"); assertEquals(3, guests)
    }

    private fun player(id: String) = """{"playabilityStatus":{"status":"OK"},
        "videoDetails":{"videoId":"$id","title":"Title $id","lengthSeconds":"60","channelId":"UCabcdefghijklmnopqrstuv","author":"Channel",
          "shortDescription":"Short","viewCount":"5","thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/$id/hqdefault.jpg","width":480,"height":360}]}},
        "streamingData":{"expiresInSeconds":"21540","adaptiveFormats":[
          {"itag":137,"url":"https://media.invalid/video","mimeType":"video/mp4; codecs=\"avc1.640028\"","bitrate":1000,"width":1920,"height":1080,"fps":30,"qualityLabel":"1080p",
            "initRange":{"start":"0","end":"9"},"indexRange":{"start":"10","end":"19"},"contentLength":"100","approxDurationMs":"60000"},
          {"itag":140,"url":"https://media.invalid/audio","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":128,"averageBitrate":128,"audioSampleRate":"44100","audioChannels":2,
            "initRange":{"start":"0","end":"9"},"indexRange":{"start":"10","end":"19"},"contentLength":"100","approxDurationMs":"60000"}]}}"""
    private companion object {
        const val BOT_CHECK = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"},"padding":"0000000000000000000000000000"}"""
        const val NEXT = """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
          {"videoPrimaryInfoRenderer":{"title":{"runs":[{"text":"Title"}]},"dateText":{"simpleText":"1 Jan 2020"}}},
          {"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"title":{"runs":[{"text":"Channel"}]}}}}}]}},
          "secondaryResults":{"secondaryResults":{"results":[]}}}}}"""
    }
}
