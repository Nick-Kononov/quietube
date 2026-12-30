package dev.quietube.data

import android.os.SystemClock
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response

class HttpFailure(val status: Int) : IOException("HTTP $status")

/** One playback extraction: without a [player] answer it asks YouTube only for streams, with one it replays it and asks for the rest. */
internal class PlaybackCall(var player: Response? = null) { val extras = player != null }

/** Dedicated, cookie-less client. No logging interceptor or account cookie jar. */
@Singleton
class ExtractorDownloader internal constructor(private val client: OkHttpClient, private val clock: () -> Long) : Downloader() {
    @Inject constructor(client: OkHttpClient) : this(client, SystemClock::elapsedRealtime)

    // The extractor calls back on the thread that started it, so concurrent extractions don't see each other's call.
    private val playback = ThreadLocal<PlaybackCall>()
    private val guestLock = Any()
    private var guest: Response? = null
    private var guestAt = 0L

    internal fun <T> during(call: PlaybackCall, extract: () -> T): T {
        playback.set(call)
        try { return extract() } finally { playback.remove() }
    }

    override fun execute(request: Request): Response {
        val call = playback.get() ?: return send(request)
        return when (request.url().substringBefore('?').substringAfterLast('/')) {
            // The extractor treats the web client's metadata as optional; everything we show comes with the other answers.
            "visitor_id" -> if (request.isWeb()) throw IOException("Web metadata skipped") else guest(request)
            "player" -> call.player ?: send(request).also { call.player = it }
            "next" -> if (call.extras) send(request) else NO_EXTRAS
            else -> send(request)
        }
    }

    /** The extractor asks for a new guest identity per video; one visitor keeps one for a while, in memory only. */
    private fun guest(request: Request): Response = synchronized(guestLock) {
        guest?.takeIf { clock() - guestAt < GUEST_MS } ?: send(request).also { guest = it; guestAt = clock() }
    }
    fun forgetGuest() = synchronized(guestLock) { guest = null }

    private fun Request.isWeb() = dataToSend()?.decodeToString()?.contains("\"clientName\":\"WEB\"") == true

    private fun send(request: Request): Response {
        val builder = okhttp3.Request.Builder().url(request.url())
            .header("User-Agent", USER_AGENT)
        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }
        val method = request.httpMethod()
        val body = request.dataToSend()?.toRequestBody()
            ?: if (method == "POST" || method == "PUT" || method == "PATCH") byteArrayOf().toRequestBody() else null
        return client.newCall(builder.method(method, body).build()).execute().use { response ->
            if (!response.isSuccessful) throw HttpFailure(response.code)
            Response(response.code, response.message, response.headers.toMultimap(),
                response.body.string(), response.request.url.toString())
        }
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36"
        internal const val GUEST_MS = 6 * 60 * 60 * 1000L
        // The extractor rejects JSON bodies shorter than 50 characters.
        private val NO_EXTRAS = Response(200, "", mapOf("Content-Type" to listOf("application/json")), """{"contents":{},"padding":"${"0".repeat(64)}"}""", "https://www.youtube.com/youtubei/v1/next")
    }
}
